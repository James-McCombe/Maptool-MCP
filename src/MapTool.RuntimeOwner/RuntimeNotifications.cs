// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using System.Threading.Channels;

internal sealed class RuntimeNotifications
{
    internal const int Capacity = 32;
    private readonly object gate = new();
    private readonly HashSet<Subscription> subscribers = [];
    private long sequence, campaignGeneration;
    private string? campaignId, preparedAsset, registeredAsset, campaignOperation;
    internal string RuntimeId { get; } = Guid.NewGuid().ToString("N");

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
                case "ready":
                    Publish("runtime_state_changed", null, new { state = "ready" });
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
                case "runtime_error":
                    Publish("runtime_state_changed", null, new { state = "error" });
                    break;
            }
        }
    }

    internal void Start(string id, string origin, long generation, string operation)
    {
        lock (gate)
        {
            if (operation == "create_campaign") campaignOperation = id;
            Publish("operation_started", id, new { origin, generation, operation, busy = true });
        }
    }

    internal void Finish(string id, string origin, long generation, string operation, JsonElement? reply)
    {
        lock (gate)
        {
            if (operation == "create_campaign") campaignOperation = null;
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
                    outcome = succeeded ? "succeeded" : reply is null ? "unconfirmed" : "rejected" });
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
            else Publish("runtime_state_changed", null, new UnavailableState());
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
