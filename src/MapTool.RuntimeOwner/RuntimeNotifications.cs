// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using System.Threading.Channels;

internal sealed class RuntimeNotifications(string? startupProfile)
{
    internal const int Capacity = 32;
    private readonly object gate = new();
    private readonly HashSet<Subscription> subscribers = [];
    private long sequence, campaignGeneration;
    private string? campaignId, preparedAsset, registeredAsset, campaignOperation;
    private StartupStatus startup = new("ApplicationStarting", startupProfile);
    internal string RuntimeId { get; } = Guid.NewGuid().ToString("N");

    internal sealed record StartupStatus(string state, string? startupProfile, string? campaignState = null,
        string? failureCode = null)
    {
        public string mode => "application";
        public bool connected => false;
        public bool executionReady => false;
    }

    internal StartupStatus Startup
    {
        get { lock (gate) return startup; }
    }

    internal sealed record Frame(int version, string runtimeId, long sequence, string type, DateTimeOffset timestamp,
        string? campaignId, string? operationId, object data);

    internal sealed record UnavailableState(string state = "unavailable");

    internal sealed class Subscription(long baseline, bool needsSnapshot)
    {
        internal long Baseline { get; } = baseline;
        internal bool NeedsSnapshot { get; } = needsSnapshot;
        internal Channel<Frame> Frames { get; } = Channel.CreateBounded<Frame>(new BoundedChannelOptions(Capacity)
        {
            FullMode = BoundedChannelFullMode.DropOldest,
            SingleReader = true
        });
        internal TaskCompletionSource FinalHintDelivered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }

    internal Subscription Subscribe(string? previousRuntime, long previousSequence)
    {
        lock (gate)
        {
            var subscriber = new Subscription(sequence, previousRuntime is not null &&
                (previousRuntime != RuntimeId || previousSequence != sequence));
            subscribers.Add(subscriber);
            return subscriber;
        }
    }

    internal void Unsubscribe(Subscription subscription)
    {
        lock (gate)
        {
            subscribers.Remove(subscription);
            subscription.Frames.Writer.TryComplete();
            subscription.FinalHintDelivered.TrySetResult();
        }
    }

    internal Frame Gap(long from, long to) => new(1, RuntimeId, to, "event_gap", DateTimeOffset.UtcNow,
        null, null, new { fromSequence = from, toSequence = to, reason = "owner_buffer_overflow" });

    internal void NativeEvent(JsonElement frame)
    {
        string? name = StringField(frame, "event");
        lock (gate)
        {
            switch (name)
            {
                case "application_startup":
                    if (startup.state != "ApplicationStarting" || !frame.TryGetProperty("data", out var progress) ||
                        startup.startupProfile is null || StringField(progress, "startupProfile") != startup.startupProfile) break;
                    var phase = StringField(progress, "campaignState");
                    if (phase is "Pending" or "Creating" or "Activating" or "Stopping")
                    {
                        startup = startup with { campaignState = phase };
                        Publish("application_startup", null, startup);
                    }
                    else if (phase == "Cancelled") FailStartupLocked("startup_cancelled", phase);
                    else if (phase == "Failed")
                    {
                        var code = StringField(progress, "failureCode");
                        FailStartupLocked(code is "campaign_preparation_failed" or "campaign_installation_failed" or
                            "map_load_failed" or "personal_session_start_failed" or "personal_roster_failed" or
                            "personal_player_zone_failed" or "startup_interrupted" or "archive_unavailable" or
                            "archive_malformed" or "archive_not_reviewed" or "archive_read_failed" or
                            "archive_activation_failed" or "archive_datastore_failed" ? code : "startup_failed", phase);
                    }
                    break;
                case "ready":
                    if (startup.state != "ApplicationStarting") break;
                    if (frame.TryGetProperty("data", out var ready) &&
                        StringField(ready, "mode") == "application" && StringField(ready, "state") == "ApplicationReady" &&
                        (startup.startupProfile is null || (StringField(ready, "startupProfile") == startup.startupProfile &&
                            StringField(ready, "campaignState") == "Installed" && StringField(ready, "mapLoadState") == "Loaded" &&
                            StringField(ready, "personalSessionState") == "Established")))
                    {
                        startup = startup with
                        {
                            state = "ApplicationReady",
                            campaignState = startup.startupProfile is null ? null : "Installed"
                        };
                        Publish("runtime_state_changed", null, new { state = "ready" });
                    }
                    else FailStartupLocked("invalid_application_ready", "Failed");
                    break;
                case "campaign_initialized":
                case "campaign_changed":
                    if (!frame.TryGetProperty("data", out var data) || StringField(data, "id") is not { } id ||
                        !Guid.TryParseExact(id, "N", out _)) break;
                    if (registeredAsset is not null)
                        Publish("library_disposed", campaignOperation, new { reason = "campaign_replaced" });
                    preparedAsset = registeredAsset = null;
                    campaignId = id;
                    ++campaignGeneration;
                    Publish(name == "campaign_initialized" ? "campaign_created" : "campaign_replaced", campaignOperation,
                        new { campaignGeneration });
                    break;
                case "connection_started":
                    Publish("connection_state_changed", campaignOperation, new { state = "Connecting" });
                    break;
                case "connection_established":
                    Publish("connection_state_changed", campaignOperation, new { state = "Established", role = "GM" });
                    break;
                case "connection_failed":
                    Publish("connection_state_changed", campaignOperation, new { state = "Failed" });
                    var connectionFailure = frame.TryGetProperty("data", out var failure) ? StringField(failure, "code") : null;
                    MarkUnavailable(connectionFailure is "native_state_failed" or "remote_library_failed"
                        ? connectionFailure : "connection_failed");
                    break;
                case "connection_lost":
                    Publish("connection_state_changed", null, new { state = "Lost" });
                    MarkUnavailable("connection_lost");
                    break;
                case "runtime_error":
                    if (startup.state == "ApplicationReady") MarkUnavailable("native_state_failed");
                    else if (startup.state == "ApplicationStarting") FailStartupLocked("startup_failed", "Failed");
                    break;
            }
        }
    }

    private void MarkUnavailable(string code)
    {
        if (startup.state != "ApplicationReady") return;
        startup = startup with { state = "ApplicationUnavailable", campaignState = null, failureCode = code };
        Publish("runtime_state_changed", null, new { state = "unavailable", failureCode = code });
    }

    internal void FailStartup(string code, bool cancelled = false)
    {
        lock (gate) FailStartupLocked(code, cancelled ? "Cancelled" : "Failed");
    }

    private void FailStartupLocked(string code, string phase)
    {
        if (startup.state != "ApplicationStarting") return;
        startup = startup with { state = "ApplicationFailed", campaignState = phase, failureCode = code };
        Publish("application_startup", null, startup);
    }

    internal void Start(string id, string origin, long generation, string operation)
    {
        lock (gate)
        {
            if (operation is "create_campaign" or "file_new" or "file_open" or "file_connect_to_server") campaignOperation = id;
            Publish("operation_started", id, new { origin, generation, operation, busy = true });
        }
    }

    internal void Finish(string id, string origin, long generation, string operation, JsonElement? reply)
    {
        lock (gate)
        {
            if (operation is "create_campaign" or "file_new" or "file_open" or "file_connect_to_server") campaignOperation = null;
            var succeeded = reply is { } response && response.TryGetProperty("success", out var success) &&
                success.ValueKind == JsonValueKind.True;
            if (succeeded && reply!.Value.TryGetProperty("result", out var result) &&
                StringField(result, "assetKey") is { } asset)
            {
                if (operation == "prepare_library" && preparedAsset != asset)
                {
                    preparedAsset = asset;
                    Publish("library_prepared", id, new { });
                }
                else if (operation == "register_prepared_library" && registeredAsset != asset)
                {
                    registeredAsset = asset;
                    Publish("library_registered", id, new { });
                }
            }
            Publish(succeeded ? "operation_completed" : "operation_failed", id,
                new { origin, generation, operation, busy = false,
                outcome = succeeded ? "succeeded" :
                    reply is null || (reply.Value.TryGetProperty("error", out var error) &&
                        StringField(error, "code") is "native_execution_uncertain" or "campaign_replacement_uncertain")
                    ? "unconfirmed" : "rejected" });
        }
    }

    // A small best-effort delivery window for final state. This never holds admission
    // or waits for native work, and an unavailable subscriber cannot hold shutdown open.
    internal async Task EndAsync(bool requested)
    {
        Task[] pending;
        lock (gate)
        {
            if (requested) Publish("shutdown_started", null, new { state = "stopping" });
            else Publish("runtime_state_changed", null,
                startup.state == "ApplicationFailed" ? startup : new UnavailableState());
            pending = subscribers.Select(subscriber => subscriber.FinalHintDelivered.Task).ToArray();
        }
        try { await Task.WhenAll(pending).WaitAsync(TimeSpan.FromMilliseconds(150)); }
        catch (TimeoutException) { }
    }

    internal (long Sequence, long CampaignGeneration) Checkpoint()
    {
        lock (gate) return (sequence, campaignGeneration);
    }

    private void Publish(string type, string? operation, object data)
    {
        var frame = new Frame(1, RuntimeId, ++sequence, type, DateTimeOffset.UtcNow, campaignId, operation, data);
        foreach (var subscriber in subscribers) subscriber.Frames.Writer.TryWrite(frame);
    }

    private static string? StringField(JsonElement value, string field) =>
        value.ValueKind == JsonValueKind.Object && value.TryGetProperty(field, out var property) &&
        property.ValueKind == JsonValueKind.String ? property.GetString() : null;
}
