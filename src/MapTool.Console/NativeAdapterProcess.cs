// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text;
using System.Text.Json;

namespace MapTool.ConsoleApp;

public sealed class NativeAdapterProcess : IAsyncDisposable
{
    private readonly Process process;
    private readonly ConcurrentDictionary<string, TaskCompletionSource<JsonElement>> pending = new();
    private readonly SemaphoreSlim writer = new(1);
    private readonly TaskCompletionSource ready = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly Task reader;
    private readonly Task diagnostics;
    private volatile Exception? terminalFailure;
    public event Action<JsonElement>? EventReceived;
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
        reader = ReadAsync();
        diagnostics = DrainDiagnosticsAsync();
    }

    private async Task DrainDiagnosticsAsync()
    {
        // Native logs can contain local campaign information. Keep them in the isolated native log directory.
        while (await process.StandardError.ReadLineAsync() is not null) { }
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
                    EventReceived?.Invoke(message);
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
            terminalFailure = failure;
            ready.TrySetException(failure);
            foreach (var request in pending.Values) request.TrySetException(failure);
        }
    }

    public async Task<JsonElement> RequestAsync(string operation, object? parameters, CancellationToken cancellationToken)
    {
        var id = Guid.NewGuid().ToString("N");
        var response = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);
        if (!pending.TryAdd(id, response)) throw new InvalidOperationException("Duplicate request ID.");
        try
        {
            if (terminalFailure is { } failure) throw new IOException("Adapter is unavailable.", failure);
            await writer.WaitAsync(cancellationToken);
            try
            {
                // Finish an entire line once writing begins, even if the caller cancels.
                await process.StandardInput.WriteLineAsync(JsonSerializer.Serialize(new
                {
                    id, operation, parameters = parameters ?? new { }
                }));
                await process.StandardInput.FlushAsync();
            }
            finally { writer.Release(); }
            return await response.Task.WaitAsync(cancellationToken);
        }
        finally { pending.TryRemove(id, out _); }
    }

    public async Task ShutdownAsync(CancellationToken cancellationToken)
    {
        var response = await RequestAsync("shutdown", null, cancellationToken);
        if (!response.GetProperty("success").GetBoolean())
            throw new IOException("Adapter rejected shutdown.");
        await process.WaitForExitAsync(cancellationToken);
        await reader.WaitAsync(cancellationToken);
        if (process.ExitCode != 0) throw new IOException("Adapter shutdown failed.");
    }

    public async ValueTask DisposeAsync()
    {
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
        }
        finally
        {
            process.Dispose();
            writer.Dispose();
        }
    }
}
