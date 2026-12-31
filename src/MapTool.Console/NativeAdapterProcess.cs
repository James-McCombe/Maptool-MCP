// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Threading.Channels;

namespace MapTool.ConsoleApp;

// Only produced before any part of an approval frame begins writing to the native pipe.
internal sealed class NativeMutationApprovalNotSentException(CancellationToken token) :
    OperationCanceledException("Native mutation approval cancelled before writing.", token) { }

public sealed class NativeAdapterProcess : IAsyncDisposable
{
    private readonly Process process;
    private readonly int processId;
    private readonly string adapterInstanceId = Guid.NewGuid().ToString("N");
    internal NativeLifecycleLog? LifecycleLog { get; private set; }
    private bool shutdownRequestSent;
    private bool shutdownAcknowledged;
    private bool nativeDisconnected;
    private bool applicationMode;
    private bool nativeShutdownIncomplete;
    private bool nativeLateCleanupReported;
    private bool processExitObserved;
    private readonly ConcurrentDictionary<string, TaskCompletionSource<JsonElement>> pending = new();
    private readonly SemaphoreSlim writer = new(1);
    private readonly List<Task> cancellationWrites = [];
    private bool disposing;
    private readonly TaskCompletionSource ready = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly Action<JsonElement>? observeNativeEvent;
    private readonly Task reader;
    private readonly Task diagnostics;
    private readonly Channel<JsonElement> events = Channel.CreateUnbounded<JsonElement>(
        new UnboundedChannelOptions { SingleReader = true, SingleWriter = true });
    private readonly Task eventDelivery;
    private volatile Exception? terminalFailure;
    private volatile string? startupFailure;
    public event Action<JsonElement>? EventReceived;
    internal int ProcessId => processId;
    public Task Completion => reader;
    public Task Ready => ready.Task;
    internal string? StartupFailure => startupFailure;
    internal string? CleanupOutcome { get; private set; }
    internal bool CleanupVerified { get; private set; }
    internal int? ObservedExitCode { get; private set; }
    internal bool? ProcessRunning
    {
        get { try { return !process.HasExited; } catch (InvalidOperationException) { return processExitObserved ? false : null; } }
    }

    public NativeAdapterProcess(ProcessStartInfo startInfo, Action<JsonElement>? onEvent = null)
        : this(startInfo, onEvent, null) { }

    internal NativeAdapterProcess(ProcessStartInfo startInfo, Action<JsonElement>? onEvent, NativeLifecycleLog? lifecycleLog,
        Action<JsonElement>? observeNativeEvent = null)
    {
        LifecycleLog = lifecycleLog;
        this.observeNativeEvent = observeNativeEvent;
        startInfo.UseShellExecute = false;
        startInfo.RedirectStandardInput = true;
        startInfo.RedirectStandardOutput = true;
        startInfo.RedirectStandardError = true;
        startInfo.StandardInputEncoding = new UTF8Encoding(false);
        startInfo.StandardOutputEncoding = Encoding.UTF8;
        startInfo.StandardErrorEncoding = Encoding.UTF8;
        EventReceived = onEvent;
        process = Process.Start(startInfo) ?? throw new InvalidOperationException("Adapter failed to start.");
        processId = process.Id;
        if (lifecycleLog is not null) LogLifecycle("adapter_started", new { });
        eventDelivery = DeliverEventsAsync();
        reader = ReadAsync();
        diagnostics = DrainDiagnosticsAsync();
    }

    internal void AttachLifecycleLog(NativeLifecycleLog log)
    {
        LifecycleLog = log;
        LogLifecycle("adapter_started", new { });
    }

    private void LogLifecycle(string name, object details)
    {
        if (LifecycleLog is { } log)
        {
            log.Write(name, details, adapterInstanceId, processId);
            return;
        }
        WriteLifecycleStderr(JsonSerializer.Serialize(new { component = "maptool_lifecycle", timestamp = DateTimeOffset.UtcNow, @event = name, details }));
    }

    internal static void WriteLifecycleStderr(string record)
    {
        // Only fixed lifecycle names and explicitly selected metadata belong here.
        try { System.Console.Error.WriteLine(record); }
        catch (IOException) { /* Diagnostic output must not prevent cleanup. */ }
        catch (ObjectDisposedException) { }
    }

    private async Task DrainDiagnosticsAsync()
    {
        // Native logs can contain local campaign information. Keep them in the isolated native log directory.
        while (await process.StandardError.ReadLineAsync() is not null) { }
    }

    private async Task DeliverEventsAsync()
    {
        await foreach (var message in events.Reader.ReadAllAsync())
        {
            // Consumers may make requests while handling an event. Keep the pipe
            // reader independent of callbacks and deliver notifications in order.
            foreach (Action<JsonElement> callback in EventReceived?.GetInvocationList() ?? [])
            {
                try { callback(message); }
                catch (Exception) { /* A consumer exception must not corrupt the native session. */ }
            }
        }
    }

    private async Task ReadAsync()
    {
        Exception failure = new IOException("Native adapter exited.");
        try
        {
            while (await process.StandardOutput.ReadLineAsync() is { } line)
            {
                using var document = JsonDocument.Parse(line);
                var message = document.RootElement.Clone();
                if (message.TryGetProperty("event", out var name))
                {
                    // Record known startup failures before the queued callbacks or EOF can
                    // begin retirement. Never retain arbitrary native reason text here.
                    if (!ready.Task.IsCompleted && name.GetString() == "runtime_error" &&
                        message.TryGetProperty("data", out var details) && details.ValueKind == JsonValueKind.Object &&
                        details.TryGetProperty("reason", out var reason) && reason.ValueKind == JsonValueKind.String)
                    {
                        startupFailure ??= reason.GetString() switch
                        {
                            "Authentication rejected: INVALID_PASSWORD" => "password_rejected",
                            "Password challenges did not authenticate" => "password_challenge_failed",
                            "Server granted player role" => "gm_role_not_granted",
                            "Campaign initialization timeout" => "synchronization_failed",
                            _ => null
                        };
                    }
                    if (name.GetString() == "disconnected")
                    {
                        bool? transportAlive = message.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.Object &&
                            data.TryGetProperty("transportAlive", out var alive) && alive.ValueKind is JsonValueKind.True or JsonValueKind.False
                            ? alive.GetBoolean() : null;
                        nativeDisconnected = transportAlive == false;
                        LogLifecycle("native_disconnected", new { pid = processId, transportAlive });
                    }
                    if (name.GetString() == "ready" && !ready.Task.IsCompleted)
                    {
                        applicationMode = message.TryGetProperty("data", out var readyData) &&
                            readyData.ValueKind == JsonValueKind.Object &&
                            readyData.TryGetProperty("mode", out var mode) &&
                            mode.ValueKind == JsonValueKind.String && mode.GetString() == "application";
                    }
                    if (applicationMode && message.TryGetProperty("data", out var shutdownData) &&
                        shutdownData.ValueKind == JsonValueKind.Object &&
                        shutdownData.TryGetProperty("reason", out var shutdownReason) &&
                        shutdownReason.ValueKind == JsonValueKind.String)
                    {
                        if (name.GetString() == "shutdown_incomplete" &&
                            shutdownReason.GetString() == "registration_deadline_expired" && !nativeShutdownIncomplete)
                        {
                            nativeShutdownIncomplete = true;
                            LogLifecycle("java_shutdown_incomplete", new { reason = "registration_deadline_expired" });
                        }
                        if (nativeShutdownIncomplete && name.GetString() == "runtime_error" &&
                            shutdownReason.GetString() == "TimeoutException")
                            nativeLateCleanupReported = true;
                    }
                    // The owner observer only projects and enqueues fixed-size hints. Run it
                    // before correlating a later reply from the same native stdout stream.
                    observeNativeEvent?.Invoke(message);
                    if (observeNativeEvent is null || EventReceived is not null) events.Writer.TryWrite(message);
                    if (name.GetString() == "ready") ready.TrySetResult();
                    continue;
                }
                var id = message.GetProperty("id").GetString() ?? throw new JsonException("Missing response ID.");
                var success = message.GetProperty("success").GetBoolean();
                _ = message.GetProperty(success ? "result" : "error");
                if (pending.TryRemove(id, out var request)) request.TrySetResult(message);
            }
        }
        catch (Exception e) { failure = e; throw; }
        finally
        {
            events.Writer.TryComplete();
            terminalFailure = failure;
            ready.TrySetException(failure);
            foreach (var request in pending.Values) request.TrySetException(failure);
        }
    }

    public Task<JsonElement> RequestAsync(string operation, object? parameters, CancellationToken cancellationToken)
    {
        if (IsMutationOperation(operation))
            throw new InvalidOperationException("Native mutation requests require the trusted authorization bridge.");
        return RequestCoreAsync(operation, parameters, cancellationToken);
    }

    private static bool IsMutationOperation(string operation) => operation is
        "prepare_mutation" or "approve_mutation" or "cancel_mutation";

    internal Task<JsonElement> RequestMutationAsync(string operation, object parameters, CancellationToken cancellationToken,
        string? approvalRequestKey = null)
    {
        if (!IsMutationOperation(operation) || (operation == "approve_mutation") != (approvalRequestKey is not null))
            throw new ArgumentException("Invalid native mutation request.");
        return RequestCoreAsync(operation, parameters, cancellationToken, approvalRequestKey);
    }

    private async Task<JsonElement> RequestCoreAsync(string operation, object? parameters, CancellationToken cancellationToken,
        string? approvalRequestKey = null)
    {
        var id = Guid.NewGuid().ToString("N");
        var response = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);
        if (!pending.TryAdd(id, response)) throw new InvalidOperationException("Duplicate request ID.");
        bool sent = false;
        try
        {
            if (terminalFailure is { } failure) throw new IOException("Adapter is unavailable.", failure);
            await SendRequestAsync(id, operation, parameters, cancellationToken);
            sent = true;
            if (operation == "shutdown")
            {
                shutdownRequestSent = true;
                LogLifecycle("java_shutdown_request_sent", new { pid = processId });
            }
            if (approvalRequestKey is not null)
            {
                // Cancellation before the approval frame is sent stops it. After the frame is sent,
                // send cancellation intent separately and keep the correlated verification alive.
                using var registration = cancellationToken.Register(() =>
                    _ = TrySignalCancellationAsync("cancel_mutation", new { requestKey = approvalRequestKey }));
                return await response.Task;
            }
            return await response.Task.WaitAsync(cancellationToken);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            if (sent && (operation is "preview_movement_path" or "get_reachable_cells") && pending.TryRemove(id, out _))
            {
                // Only signal an outstanding path calculation whose request was actually written.
                // The separate acknowledgement cannot reopen the abandoned request.
                await TrySignalCancellationAsync("cancel_movement_path", new { requestId = id });
            }
            throw;
        }
        finally { pending.TryRemove(id, out _); }
    }

    private async Task TrySignalCancellationAsync(string operation, object parameters)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        Task send;
        lock (cancellationWrites)
        {
            if (disposing || terminalFailure is not null) return;
            cancellationWrites.RemoveAll(task => task.IsCompleted);
            var cancelToken = deadline.Token;
            send = Task.Run(() => SendCancellationSignalAsync(operation, parameters, cancelToken));
            cancellationWrites.Add(send);
        }

        // A stuck pipe cannot keep the caller waiting for best-effort cancellation.
        // If the frame started writing, its task retains the writer gate until completion.
        try { await send.WaitAsync(deadline.Token); }
        catch (OperationCanceledException) { }
    }

    private async Task SendCancellationSignalAsync(string operation, object parameters, CancellationToken cancellationToken)
    {
        try
        {
            await SendRequestAsync(Guid.NewGuid().ToString("N"), operation, parameters, cancellationToken);
        }
        catch (Exception) { /* The original cancellation remains the caller's outcome. */ }
    }

    private async Task SendRequestAsync(string id, string operation, object? parameters, CancellationToken cancellationToken)
    {
        try { await writer.WaitAsync(cancellationToken); }
        catch (OperationCanceledException) when (operation == "approve_mutation" && cancellationToken.IsCancellationRequested)
        {
            throw new NativeMutationApprovalNotSentException(cancellationToken);
        }
        try
        {
            var line = JsonSerializer.Serialize(new
            {
                id, operation, parameters = parameters ?? new { }
            });
            if (operation == "approve_mutation")
            {
                if (cancellationToken.IsCancellationRequested)
                    throw new NativeMutationApprovalNotSentException(cancellationToken);
            }
            else cancellationToken.ThrowIfCancellationRequested();
            // Finish an entire line once writing begins. Exceptions from writing or flushing
            // cannot establish that an approval frame was unsent.
            await process.StandardInput.WriteLineAsync(line);
            await process.StandardInput.FlushAsync();
        }
        finally { writer.Release(); }
    }

    public Task<JsonElement> GetCurrentMapAsync(CancellationToken cancellationToken)
        => RequestAsync("get_current_map", null, cancellationToken);

    public Task<JsonElement> ListMacrosAsync(string scope, CancellationToken cancellationToken)
        => RequestAsync("list_macros", new { scope }, cancellationToken);

    public Task<JsonElement> ListAddOnLibrariesAsync(CancellationToken cancellationToken)
        => RequestAsync("list_add_on_libraries", null, cancellationToken);

    public Task<JsonElement> GetAddOnArchiveAsync(string @namespace, string assetKey, CancellationToken cancellationToken)
        => RequestAsync("get_add_on_archive", new { @namespace, assetKey }, cancellationToken);

    public Task<JsonElement> CancelAddOnArchiveAsync(string @namespace, string assetKey, CancellationToken cancellationToken)
        => RequestAsync("cancel_add_on_archive", new { @namespace, assetKey }, cancellationToken);

    public Task<JsonElement> InspectAddOnScriptAsync(string @namespace, string assetKey, string path,
        CancellationToken cancellationToken)
        => RequestAsync("inspect_add_on_script", new { @namespace, assetKey, path }, cancellationToken);

    public Task<JsonElement> InspectMacroAsync(string category, int index, string id,
        string? mapId, string? tokenId, CancellationToken cancellationToken)
        => RequestAsync("inspect_macro", mapId is null && tokenId is null
            ? new { category, index, id }
            : (object)new { category, index, id, mapId, tokenId }, cancellationToken);

    public Task<JsonElement> SetCurrentMapAsync(string mapId, CancellationToken cancellationToken)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        return RequestAsync("set_current_map", new { mapId }, cancellationToken);
    }

    public Task<JsonElement> GetSelectedTokensAsync(CancellationToken cancellationToken)
        => RequestAsync("get_selected_tokens", null, cancellationToken);

    public Task<JsonElement> SelectTokensAsync(string mapId, IEnumerable<string> tokenIds, CancellationToken cancellationToken)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(tokenIds);
        var ids = tokenIds.ToArray();
        if (ids.Any(string.IsNullOrWhiteSpace)) throw new ArgumentException("Invalid token identifier.", nameof(tokenIds));
        return RequestAsync("select_tokens", new { mapId, tokenIds = ids }, cancellationToken);
    }

    public Task<JsonElement> ClearSelectionAsync(CancellationToken cancellationToken)
        => RequestAsync("clear_selection", null, cancellationToken);

    public Task ShutdownAsync(CancellationToken cancellationToken)
        => ShutdownAsync(cancellationToken, null);

    private async Task ShutdownAsync(CancellationToken cancellationToken, Action? onAcknowledged)
    {
        var response = await RequestAsync("shutdown", null, cancellationToken);
        shutdownAcknowledged = response.GetProperty("success").GetBoolean();
        if (shutdownAcknowledged) onAcknowledged?.Invoke();
        LogLifecycle("java_shutdown_acknowledgment", new { pid = processId, success = shutdownAcknowledged });
        if (!shutdownAcknowledged)
            throw new IOException("Adapter rejected shutdown.");
        await process.WaitForExitAsync(cancellationToken);
        await reader.WaitAsync(cancellationToken);
        await eventDelivery.WaitAsync(cancellationToken);
        if (process.ExitCode != 0) throw new IOException("Adapter shutdown failed.");
    }

    public async ValueTask DisposeAsync()
    {
        var elapsed = Stopwatch.StartNew();
        bool deadlineReached = false, fallbackInvoked = false, shutdownFailed = false, completed = false;
        bool childAlreadyExited = false, supervisorTerminationInitiated = false;
        Task? shutdown = null;
        int? exitCode = null;
        LogLifecycle("adapter_disposal_started", new { pid = processId });
        lock (cancellationWrites) disposing = true;
        try
        {
            try
            {
                childAlreadyExited = process.HasExited;
                if (!childAlreadyExited)
                {
                    const int requestBudgetSeconds = 10;
                    // Allow Java's 15-second registration wait plus the existing 10-second
                    // supervisor allowance for EDT admission, worker cleanup and process exit.
                    const int applicationExitBudgetSeconds = 15 + requestBudgetSeconds;
                    int budgetSeconds = requestBudgetSeconds;
                    using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(requestBudgetSeconds));
                    try
                    {
                        if (ready.Task.IsCompletedSuccessfully && !reader.IsCompleted)
                        {
                            shutdown = ShutdownAsync(timeout.Token, applicationMode ? () =>
                            {
                                Volatile.Write(ref budgetSeconds, applicationExitBudgetSeconds);
                                timeout.CancelAfter(TimeSpan.FromSeconds(applicationExitBudgetSeconds));
                            } : null);
                            await shutdown.WaitAsync(timeout.Token);
                        }
                        process.StandardInput.Close();
                        await process.WaitForExitAsync(timeout.Token);
                    }
                    catch (Exception)
                    {
                        shutdownFailed = true;
                        if (!process.HasExited)
                        {
                            fallbackInvoked = true;
                            LogLifecycle("java_process_tree_fallback_invoked", new { pid = processId, deadlineReached = timeout.IsCancellationRequested });
                            process.Kill(entireProcessTree: true);
                            supervisorTerminationInitiated = true;
                        }
                        await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(10));
                    }
                    finally
                    {
                        deadlineReached = timeout.IsCancellationRequested;
                        if (deadlineReached) LogLifecycle("adapter_disposal_deadline_reached",
                            new { pid = processId, seconds = Volatile.Read(ref budgetSeconds) });
                    }
                }
                exitCode = process.ExitCode;
                ObservedExitCode = exitCode;
                processExitObserved = true;
                LogLifecycle("java_process_exited", new { pid = processId, exitCode });
                if (shutdown is not null)
                {
                    try { await shutdown.WaitAsync(TimeSpan.FromSeconds(10)); }
                    catch (Exception) when (shutdown.IsCompleted) { }
                }
                try { await reader.WaitAsync(TimeSpan.FromSeconds(10)); } catch (Exception) when (reader.IsCompleted) { }
                await diagnostics.WaitAsync(TimeSpan.FromSeconds(10));
                await eventDelivery.WaitAsync(TimeSpan.FromSeconds(10));
            }
            finally
            {
                // Close the pipe itself to release any write still in flight, even if the
                // writer could not complete its flush after child termination.
                try
                {
                    if (cancellationWrites.Any(task => !task.IsCompleted))
                        process.StandardInput.BaseStream?.Dispose();
                }
                finally
                {
                    try { process.Dispose(); }
                    finally
                    {
                        await Task.WhenAll(cancellationWrites).WaitAsync(TimeSpan.FromSeconds(10));
                        writer.Dispose();
                    }
                }
            }
            completed = true;
        }
        finally
        {
            LogLifecycle("adapter_readers_completed", new { pid = processId, stdout = reader.Status.ToString(), stderr = diagnostics.Status.ToString(), events = eventDelivery.Status.ToString() });
            string outcome = !completed || !reader.IsCompletedSuccessfully || !diagnostics.IsCompletedSuccessfully || !eventDelivery.IsCompletedSuccessfully
                ? "incomplete_cleanup"
                : supervisorTerminationInitiated ? (deadlineReached ? "timeout_fallback" : "forced_termination")
                : applicationMode && nativeShutdownIncomplete ? "incomplete_cleanup"
                : !shutdownRequestSent && childAlreadyExited ? "unexpected_child_exit"
                : shutdownRequestSent && !shutdownAcknowledged ? "shutdown_unacknowledged"
                : shutdownAcknowledged && !applicationMode && !nativeDisconnected ? "native_disconnection_unconfirmed"
                : shutdownFailed || deadlineReached ? "shutdown_failed"
                : shutdownAcknowledged && (applicationMode || nativeDisconnected) && exitCode == 0 ? "graceful_shutdown" : "shutdown_unconfirmed";
            CleanupOutcome = outcome;
            CleanupVerified = completed && exitCode.HasValue && reader.IsCompletedSuccessfully &&
                diagnostics.IsCompletedSuccessfully && eventDelivery.IsCompletedSuccessfully;
            LogLifecycle("adapter_cleanup_complete", new { pid = processId, outcome, elapsedMs = elapsed.ElapsedMilliseconds, exitCode, deadlineReached, fallbackInvoked, shutdownRequestSent, shutdownAcknowledged, nativeDisconnected,
                applicationMode, nativeShutdownIncomplete, nativeLateCleanupReported, supervisorTerminationInitiated });
        }
    }
}
