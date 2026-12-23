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
    private readonly ConcurrentDictionary<string, TaskCompletionSource<JsonElement>> pending = new();
    private readonly SemaphoreSlim writer = new(1);
    private readonly List<Task> cancellationWrites = [];
    private bool disposing;
    private readonly TaskCompletionSource ready = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly Task reader;
    private readonly Task diagnostics;
    private readonly Channel<JsonElement> events = Channel.CreateUnbounded<JsonElement>(
        new UnboundedChannelOptions { SingleReader = true, SingleWriter = true });
    private readonly Task eventDelivery;
    private volatile Exception? terminalFailure;
    public event Action<JsonElement>? EventReceived;
    internal int ProcessId => process.Id;
    public Task Completion => reader;
    public Task Ready => ready.Task;

    public NativeAdapterProcess(ProcessStartInfo startInfo, Action<JsonElement>? onEvent = null)
    {
        startInfo.UseShellExecute = false;
        startInfo.RedirectStandardInput = true;
        startInfo.RedirectStandardOutput = true;
        startInfo.RedirectStandardError = true;
        startInfo.StandardInputEncoding = new UTF8Encoding(false);
        startInfo.StandardOutputEncoding = Encoding.UTF8;
        startInfo.StandardErrorEncoding = Encoding.UTF8;
        EventReceived = onEvent;
        process = Process.Start(startInfo) ?? throw new InvalidOperationException("Adapter failed to start.");
        eventDelivery = DeliverEventsAsync();
        reader = ReadAsync();
        diagnostics = DrainDiagnosticsAsync();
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
                    events.Writer.TryWrite(message);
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
            if (sent && operation == "preview_movement_path" && pending.TryRemove(id, out _))
            {
                // Only signal an outstanding preview whose request was actually written.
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

    public async Task ShutdownAsync(CancellationToken cancellationToken)
    {
        var response = await RequestAsync("shutdown", null, cancellationToken);
        if (!response.GetProperty("success").GetBoolean())
            throw new IOException("Adapter rejected shutdown.");
        await process.WaitForExitAsync(cancellationToken);
        await reader.WaitAsync(cancellationToken);
        await eventDelivery.WaitAsync(cancellationToken);
        if (process.ExitCode != 0) throw new IOException("Adapter shutdown failed.");
    }

    public async ValueTask DisposeAsync()
    {
        lock (cancellationWrites) disposing = true;
        try
        {
            if (!process.HasExited)
            {
                using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(10));
                try
                {
                    if (ready.Task.IsCompletedSuccessfully && !reader.IsCompleted)
                        await ShutdownAsync(timeout.Token);
                    process.StandardInput.Close();
                    await process.WaitForExitAsync(timeout.Token);
                }
                catch (Exception)
                {
                    if (!process.HasExited) process.Kill(entireProcessTree: true);
                    await process.WaitForExitAsync();
                }
            }
            try { await reader; } catch (Exception) { }
            await diagnostics;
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
                    await Task.WhenAll(cancellationWrites);
                    writer.Dispose();
                }
            }
        }
    }
}
