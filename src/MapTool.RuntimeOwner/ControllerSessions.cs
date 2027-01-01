// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.IO.Pipes;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using MapTool.ConsoleApp;

internal sealed class ControllerSessions(NativeAdapterProcess adapter, NativeLifecycleLog log, bool concurrent,
    RuntimeNotifications notifications)
{
    private readonly object admission = new();
    private Task<JsonElement>? outstanding;
    private string? outstandingOperation;
    private Task detachedObservation = Task.CompletedTask;
    private byte[]? operateGrant;
    private long provisionedAt;
    private bool closed;
    private long currentGeneration;
    private string? lastDetachedOutcome;

    internal Task DetachedObservation => detachedObservation;

    private sealed record Session(string Id, long Generation, bool CanOperate);

    internal bool ProvisionOperate(string grant)
    {
        if (!IsGrant(grant)) return false;
        lock (admission)
        {
            if (closed) return false;
            ClearGrant();
            operateGrant = Convert.FromHexString(grant);
            provisionedAt = Stopwatch.GetTimestamp();
            return true;
        }
    }

    internal void CloseAdmission()
    {
        lock (admission)
        {
            closed = true;
            ClearGrant();
        }
    }

    private static bool IsGrant(string? grant) => grant is { Length: 64 } && grant.All(char.IsAsciiHexDigit);

    private void ClearGrant()
    {
        if (operateGrant is null) return;
        CryptographicOperations.ZeroMemory(operateGrant);
        operateGrant = null;
    }

    private bool ClaimOperate(string? grant)
    {
        if (!IsGrant(grant)) return false;
        var supplied = Convert.FromHexString(grant!);
        try
        {
            lock (admission)
            {
                if (operateGrant is not null && Stopwatch.GetElapsedTime(provisionedAt) >= TimeSpan.FromMinutes(2))
                    ClearGrant();
                if (closed || operateGrant is null || !CryptographicOperations.FixedTimeEquals(supplied, operateGrant))
                    return false;
                ClearGrant();
                return true;
            }
        }
        finally { CryptographicOperations.ZeroMemory(supplied); }
    }

    internal async Task RunAsync(NamedPipeServerStream pipe, NamedPipeServerStream? otherPipe, CancellationToken stop)
    {
        if (otherPipe is null)
        {
            await ListenAsync(pipe, stop);
            return;
        }

        using var listening = CancellationTokenSource.CreateLinkedTokenSource(stop);
        var first = ListenAsync(pipe, listening.Token);
        var second = ListenAsync(otherPipe, listening.Token);
        try { await Task.WhenAny(first, second); }
        finally
        {
            CloseAdmission();
            await listening.CancelAsync();
            await Task.WhenAll(first, second);
        }
    }

    private async Task ListenAsync(NamedPipeServerStream pipe, CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            try { await pipe.WaitForConnectionAsync(stop); }
            catch (IOException error) when (OperatingSystem.IsWindows() &&
                error.HResult == unchecked((int)0x800700E8)) // ERROR_NO_DATA
            {
                LocalControllerPipe.ResetAbandonedConnection(pipe);
                log.Write("controller_connection_abandoned", new { });
                continue;
            }

            try { await ServeAsync(pipe, stop); }
            catch (IOException) { /* Only this controller's route ended. */ }
            catch (OperationCanceledException) when (!stop.IsCancellationRequested) { /* Attachment expired. */ }
            finally { pipe.Disconnect(); }
        }
    }

    private async Task ServeAsync(NamedPipeServerStream pipe, CancellationToken stop)
    {
        using var reader = new StreamReader(pipe, Encoding.UTF8, false, leaveOpen: true);
        var session = await AttachAsync(pipe, reader, stop);
        if (session is null) return;

        using var lifetime = CancellationTokenSource.CreateLinkedTokenSource(stop);
        using var writer = new SemaphoreSlim(1);
        async Task WriteFrameAsync(object frame)
        {
            await writer.WaitAsync(lifetime.Token);
            try { await WriteAsync(pipe, frame, lifetime.Token); }
            finally { writer.Release(); }
        }
        RuntimeNotifications.Subscription? subscription = null;
        Task? eventDelivery = null;
        bool beginEvents = false;

        async Task DeliverEventsAsync(RuntimeNotifications.Subscription active)
        {
            long last = active.Baseline;
            try
            {
                await foreach (var frame in active.Frames.Reader.ReadAllAsync(lifetime.Token))
                {
                    if (frame.sequence > last + 1)
                        await WriteFrameAsync(new { @event = "runtime_event", data = notifications.Gap(last + 1, frame.sequence - 1) });
                    await WriteFrameAsync(new { @event = "runtime_event", data = frame });
                    last = frame.sequence;
                    if (frame.type == "shutdown_started" ||
                        (frame.type == "runtime_state_changed" &&
                            frame.data is RuntimeNotifications.UnavailableState or RuntimeNotifications.StartupStatus))
                        active.FinalHintDelivered.TrySetResult();
                }
            }
            catch (IOException) { await lifetime.CancelAsync(); }
            catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        }
        Task<string?> ReadAsync() => concurrent ? ReadBoundedAsync(reader, 64 * 1024, lifetime.Token)
            : reader.ReadLineAsync(lifetime.Token).AsTask();
        var read = ReadAsync();
        Task<JsonElement>? undelivered = null;
        try
        {
            while (await read is { } line)
            {
                read = ReadAsync();
                string? id = null;
                object response;
                try
                {
                    using var document = JsonDocument.Parse(line);
                    var request = document.RootElement;
                    id = request.GetProperty("id").GetString();
                    var operation = request.GetProperty("operation").GetString();
                    var parameters = request.GetProperty("parameters");
                    var startup = notifications.Startup;
                    if (string.IsNullOrWhiteSpace(id) || id.Length > 128 || parameters.ValueKind != JsonValueKind.Object ||
                        (concurrent && request.EnumerateObject().Count() != 3))
                        throw new JsonException();

                    if (concurrent && operation == "subscribe_runtime")
                    {
                        if (subscription is not null)
                            response = Error(id, "already_subscribed");
                        else
                        {
                            string? previousRuntime = null;
                            long previousSequence = 0;
                            if (parameters.EnumerateObject().Any())
                            {
                                previousRuntime = parameters.GetProperty("runtimeId").GetString();
                                if (parameters.EnumerateObject().Count() != 2 ||
                                    !Guid.TryParseExact(previousRuntime, "N", out _) ||
                                    !parameters.GetProperty("afterSequence").TryGetInt64(out previousSequence) || previousSequence < 0)
                                    throw new JsonException();
                            }
                            subscription = notifications.Subscribe(previousRuntime, previousSequence);
                            beginEvents = true;
                            response = new { id, success = true, result = new { runtimeId = notifications.RuntimeId,
                                sequence = subscription.Baseline, requiresSnapshot = subscription.NeedsSnapshot } };
                        }
                    }
                    else if (!(concurrent && operation == "runtime_snapshot") && operation is not ("get_status" or "create_campaign" or "file_new" or "file_open_preflight" or "file_open" or "file_connect_to_server" or "get_campaign_info" or "list_maps" or
                        "list_tokens" or "get_tokens_function" or "execute_native_line" or "get_current_map" or "prepare_library" or "register_prepared_library" or
                        "list_library_references" or "list_prepared_libraries"))
                        response = Error(id, "operation_not_allowed");
                    else if (!session.CanOperate && operation is "create_campaign" or "file_new" or "file_open_preflight" or "file_open" or "file_connect_to_server" or "prepare_library" or "register_prepared_library" or "execute_native_line")
                        response = Error(id, "permission_denied");
                    else if (stop.IsCancellationRequested || read.IsCompleted)
                        return;
                    else if (!adapter.Ready.IsCompletedSuccessfully || startup.state != "ApplicationReady")
                    {
                        // Startup queries are owner-local, even before Java begins reading stdin.
                        // The stdout observer validates the frame just before the readiness task completes.
                        if (startup.state == "ApplicationReady")
                            startup = startup with { state = "ApplicationStarting", campaignState = null };
                        response = operation == "get_status"
                            ? new { id, success = true, result = ProjectResult(operation, JsonSerializer.SerializeToElement(startup)) }
                            : new { id, success = false, error = new { code = "state_unavailable", startup.state } };
                    }
                    else
                    {
                        Task<JsonElement>? command;
                        string? busyOperation;
                        if (operation == "runtime_snapshot" && parameters.EnumerateObject().Any())
                            throw new JsonException();
                        lock (admission)
                        {
                            if (closed || stop.IsCancellationRequested || read.IsCompleted) return;
                            // Reserve and initiate dispatch together, including against owner shutdown.
                            // Neither a controller's lifetime nor its response writer owns this slot.
                            busyOperation = outstanding is { IsCompleted: false } ? outstandingOperation : null;
                            command = outstanding is { IsCompleted: false } ? null :
                                outstanding = StartCommand(session, operation, parameters.Clone());
                            undelivered = command;
                        }
                        if (command is null)
                            response = operation == "runtime_snapshot"
                                ? new { id, success = false, error = new { code = "runtime_busy", busy = true, operationId = busyOperation } }
                                : Error(id, "runtime_busy");
                        else
                        {
                            if (await Task.WhenAny(command, read) == read || read.IsCompleted || stop.IsCancellationRequested)
                                return;
                            try
                            {
                                var reply = await command;
                                bool success = reply.GetProperty("success").GetBoolean();
                                response = success
                                    ? new { id, success, result = ProjectResult(operation, reply.GetProperty("result")) }
                                    : new { id, success, error = reply.GetProperty("error") };
                            }
                            catch (Exception)
                            {
                                response = Error(id, "runtime_unavailable");
                            }
                        }
                    }
                }
                catch (Exception error) when (error is JsonException or KeyNotFoundException or InvalidOperationException)
                {
                    response = Error(id, "invalid_request");
                }

                if (read.IsCompleted || stop.IsCancellationRequested) return;
                await WriteFrameAsync(response);
                undelivered = null;
                if (beginEvents)
                {
                    beginEvents = false;
                    eventDelivery = DeliverEventsAsync(subscription!);
                }
            }
        }
        finally
        {
            if (undelivered is not null)
            {
                var observation = ObserveDetachedAsync(undelivered, session);
                lock (admission)
                    detachedObservation = detachedObservation.IsCompletedSuccessfully ? observation
                        : Task.WhenAll(detachedObservation, observation);
            }
            if (subscription is not null) notifications.Unsubscribe(subscription);
            await lifetime.CancelAsync();
            if (eventDelivery is not null) await eventDelivery;
            try { await read; }
            catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
            catch (IOException) { }
            finally { log.Write("controller_detached", new { sessionId = session.Id, session.Generation }); }
        }
    }

    private Task<JsonElement> StartCommand(Session session, string operation, JsonElement parameters)
    {
        if (!concurrent) return adapter.RequestAsync(operation, parameters, CancellationToken.None);
        outstandingOperation = operation == "runtime_snapshot" ? null : Guid.NewGuid().ToString("N");
        if (operation == "runtime_snapshot") return ReadSnapshotAsync();
        var executionId = outstandingOperation!;
        notifications.Start(executionId, session.Id, session.Generation, operation);
        return ExecuteAsync();

        async Task<JsonElement> ExecuteAsync()
        {
            JsonElement? reply = null;
            try
            {
                reply = await adapter.RequestAsync(operation, parameters, CancellationToken.None);
                return reply.Value;
            }
            finally { notifications.Finish(executionId, session.Id, session.Generation, operation, reply); }
        }
    }

    private async Task<JsonElement> ReadSnapshotAsync()
    {
        async Task<JsonElement?> ReadAsync(string operation, bool allowNoCampaign = false)
        {
            var reply = await adapter.RequestAsync(operation, null, CancellationToken.None);
            if (reply.GetProperty("success").GetBoolean()) return reply.GetProperty("result");
            if (allowNoCampaign && reply.GetProperty("error").GetProperty("code").GetString() == "unsupported_operation")
                return null;
            throw new IOException("Native state is unavailable.");
        }

        var status = await ReadAsync("get_status");
        var campaign = await ReadAsync("get_campaign_info", allowNoCampaign: true);
        var maps = campaign is null ? JsonSerializer.SerializeToElement(Array.Empty<object>()) : (await ReadAsync("list_maps"))!.Value;
        var prepared = campaign is null ? [] : (await ReadAsync("list_prepared_libraries"))!.Value.EnumerateArray().ToArray();
        var libraries = prepared.Where(library => library.GetProperty("registered").GetBoolean())
            .Select(library => new { @namespace = library.GetProperty("namespace"), version = library.GetProperty("version") })
            .ToArray();
        bool registrationUncertain = prepared.Any(library => library.GetProperty("state").GetString() == "uncertain");
        var checkpoint = notifications.Checkpoint();
        return JsonSerializer.SerializeToElement(new { success = true, result = new
        {
            runtimeId = notifications.RuntimeId, sequence = checkpoint.Sequence, campaignGeneration = checkpoint.CampaignGeneration,
            status, campaign, maps, registeredLibraries = libraries, registrationUncertain, busy = false, operationId = (string?)null
        } });
    }

    private async Task<Session?> AttachAsync(NamedPipeServerStream pipe, StreamReader reader, CancellationToken stop)
    {
        bool operate = !concurrent;
        if (concurrent)
        {
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop);
            deadline.CancelAfter(TimeSpan.FromSeconds(5));
            try
            {
                await WriteAsync(pipe, new { @event = "controller_auth_required", version = 2 }, deadline.Token);
                var line = await ReadBoundedAsync(reader, 256, deadline.Token);
                if (line is null) return null;
                using var document = JsonDocument.Parse(line);
                var message = document.RootElement;
                if (message.GetProperty("operation").GetString() != "attach")
                    throw new JsonException();
                bool hasGrant = message.TryGetProperty("operateGrant", out var grant);
                if (message.EnumerateObject().Count() != (hasGrant ? 2 : 1))
                    throw new JsonException();
                if (hasGrant && !(operate = ClaimOperate(grant.GetString())))
                    throw new JsonException();
            }
            catch (Exception error) when (error is JsonException or KeyNotFoundException or InvalidOperationException ||
                (error is OperationCanceledException && !stop.IsCancellationRequested))
            {
                log.Write("controller_attachment_denied", new { });
                if (!deadline.IsCancellationRequested)
                    await WriteAsync(pipe, new { @event = "controller_rejected", version = 2,
                        data = new { code = "attachment_denied" } }, deadline.Token);
                return null;
            }
        }

        var session = new Session(Guid.NewGuid().ToString("N"), Interlocked.Increment(ref currentGeneration), operate);
        var permission = operate ? "operate" : "observe";
        await WriteAsync(pipe, concurrent
            ? new { @event = "controller_attached", version = 2,
                data = new { sessionId = session.Id, generation = session.Generation, javaPid = adapter.ProcessId, permission } }
            : (object)new { @event = "controller_attached", version = 1,
                data = new { sessionId = session.Id, javaPid = adapter.ProcessId } }, stop);
        log.Write("controller_attached", new { sessionId = session.Id, session.Generation, permission });
        return session;
    }

    private JsonElement ProjectResult(string operation, JsonElement result)
    {
        if (!concurrent || operation != "get_status") return result;
        var status = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(result)!;
        // Coarse state only. Other controllers receive no result, target, or request identity.
        status["lastDetachedOutcome"] = JsonSerializer.SerializeToElement(Volatile.Read(ref lastDetachedOutcome));
        return JsonSerializer.SerializeToElement(status);
    }

    private async Task ObserveDetachedAsync(Task<JsonElement> command, Session session)
    {
        string outcome;
        try { outcome = (await command).GetProperty("success").GetBoolean() ? "succeeded" : "rejected"; }
        catch (Exception) { outcome = "unconfirmed"; }
        Volatile.Write(ref lastDetachedOutcome, outcome);
        log.Write("detached_command_completed", new { sessionId = session.Id, outcome });
    }

    private static async Task<string?> ReadBoundedAsync(StreamReader reader, int limit, CancellationToken cancellation)
    {
        var frame = new StringBuilder();
        var character = new char[1];
        while (await reader.ReadAsync(character.AsMemory(), cancellation) != 0)
        {
            if (character[0] == '\n') return frame.ToString();
            if (frame.Length == limit) throw new IOException("Controller frame exceeds limit.");
            frame.Append(character[0]);
        }
        return null;
    }

    private static async ValueTask WriteAsync(NamedPipeServerStream pipe, object value, CancellationToken stop)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        try { await pipe.WriteAsync(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(value) + "\n"), deadline.Token); }
        catch (OperationCanceledException) when (!stop.IsCancellationRequested)
        {
            throw new IOException("Controller write deadline expired.");
        }
    }

    private static object Error(string? id, string code) => new { id, success = false, error = new { code } };
}
