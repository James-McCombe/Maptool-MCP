// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal sealed class NativeLifecycleLog(string path, string hostSessionId, int hostProcessId,
    Func<bool>? forwardStderr = null)
{
    private readonly object writeGate = new();
    private readonly object stderrGate = new();
    private int storageStalled;
    private int stderrStalled;

    internal string Path => path;
    internal string HostSessionId => hostSessionId;

    internal static NativeLifecycleLog Create(Func<bool>? forwardStderr = null)
    {
        var id = Guid.NewGuid().ToString("N");
        var root = Environment.GetEnvironmentVariable("MAPTOOL_REPO") ?? Directory.GetCurrentDirectory();
        return new NativeLifecycleLog(System.IO.Path.Combine(root, "artifacts", "native-headless", "lifecycle",
            $"mcp-{Environment.ProcessId}-{id}.jsonl"), id, Environment.ProcessId, forwardStderr);
    }

    internal void Write(string eventName, object details, string? adapterInstanceId = null, int? javaProcessId = null)
    {
        // Only the fixed lifecycle events and selected metadata are passed here.
        var record = JsonSerializer.Serialize(new
        {
            component = "maptool_lifecycle",
            timestamp = DateTimeOffset.UtcNow,
            @event = eventName,
            hostSessionId,
            hostProcessId,
            adapterInstanceId,
            javaProcessId,
            details
        });
        WriteLocal(record);
        ForwardStderr(record);
    }

    private void WriteLocal(string record)
    {
        if (Volatile.Read(ref storageStalled) != 0) return;
        var task = Task.Factory.StartNew(() =>
        {
            lock (writeGate)
            {
                if (Volatile.Read(ref storageStalled) != 0) return;
                try
                {
                    Directory.CreateDirectory(System.IO.Path.GetDirectoryName(path)!);
                    using var stream = new FileStream(path, FileMode.Append, FileAccess.Write, FileShare.Read);
                    using var writer = new StreamWriter(stream);
                    writer.WriteLine(record);
                    writer.Flush();
                    stream.Flush(flushToDisk: true);
                }
                catch (Exception) { /* Diagnostic storage failures must not prevent cleanup. */ }
            }
        }, CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
        try
        {
            if (!task.Wait(TimeSpan.FromSeconds(1))) Interlocked.Exchange(ref storageStalled, 1);
        }
        catch (Exception) { Interlocked.Exchange(ref storageStalled, 1); }
    }

    private void ForwardStderr(string record)
    {
        if (forwardStderr is not null && !forwardStderr()) return;
        // Codex may stop reading stderr during closure. Retain local evidence
        // independently and stop attempting a stalled pipe for this host.
        if (Volatile.Read(ref stderrStalled) != 0) return;
        var task = Task.Factory.StartNew(() =>
        {
            lock (stderrGate)
            {
                if (Volatile.Read(ref stderrStalled) == 0) NativeAdapterProcess.WriteLifecycleStderr(record);
            }
        }, CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
        try
        {
            if (!task.Wait(TimeSpan.FromSeconds(1))) Interlocked.Exchange(ref stderrStalled, 1);
        }
        catch (Exception) { Interlocked.Exchange(ref stderrStalled, 1); }
    }
}
