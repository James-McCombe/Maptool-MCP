// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Text.Json;
using MapTool.ConsoleApp;

if (!OperatingSystem.IsWindows()) return 2;
bool concurrent = args.Length >= 2 && args[1] == "--concurrent";
int separator = concurrent ? 2 : 1;
int javaIndex = separator + 1;
int mode = Array.IndexOf(args, "--mode", Math.Min(javaIndex + 1, args.Length));
if (args.Length < javaIndex + 3 || args[separator] != "--" || !Path.IsPathFullyQualified(args[javaIndex]) ||
    args[0].Length is < 1 or > 64 ||
    args[0].Any(c => !char.IsAsciiLetterOrDigit(c) && c is not '-' and not '_') ||
    mode < 0 || mode + 1 >= args.Length || args[mode + 1] != "application")
{
    Console.Error.WriteLine("Usage: MapTool.RuntimeOwner <pipe-name> [--concurrent] -- <absolute-java-path> <JVM and application-mode arguments>");
    return 2;
}

var start = new ProcessStartInfo(args[javaIndex]) { CreateNoWindow = true };
foreach (var argument in args.Skip(javaIndex + 1)) start.ArgumentList.Add(argument);
start.Environment.Remove("MAPTOOL_CONTROLLER_OPERATE_GRANT");
var log = NativeLifecycleLog.Create();
try
{
    uint instances = concurrent ? 2u : 1u;
    using var pipe = LocalControllerPipe.Create(args[0], instances, first: true);
    using var otherPipe = concurrent ? LocalControllerPipe.Create(args[0], instances, first: false) : null;
    var notifications = new RuntimeNotifications();
    var adapter = new NativeAdapterProcess(start, null, log, concurrent ? notifications.NativeEvent : null);
    bool explicitStop = false;
    var controllers = new ControllerSessions(adapter, log, concurrent, notifications);
    try
    {
        await adapter.Ready.WaitAsync(TimeSpan.FromSeconds(30));
        var status = await adapter.RequestAsync("get_status", null, CancellationToken.None)
            .WaitAsync(TimeSpan.FromSeconds(10));
        if (!status.GetProperty("success").GetBoolean() ||
            status.GetProperty("result").GetProperty("state").GetString() != "ApplicationReady" ||
            status.GetProperty("result").GetProperty("mode").GetString() != "application")
            throw new InvalidOperationException("Expected Java application mode.");

        using var stop = new CancellationTokenSource();
        var ownerStop = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        ConsoleCancelEventHandler cancel = (_, eventArgs) =>
        {
            eventArgs.Cancel = true;
            controllers.CloseAdmission();
            ownerStop.TrySetResult();
        };
        Console.CancelKeyPress += cancel;
        try
        {
            // This is the owner's inherited control handle, separate from the controller pipe.
            _ = Task.Run(() =>
            {
                try
                {
                    for (string? line; (line = Console.ReadLine()) is not null;)
                    {
                        if (line == "shutdown")
                        {
                            controllers.CloseAdmission();
                            ownerStop.TrySetResult();
                            break;
                        }
                        const string provision = "grant-operate ";
                        if (concurrent && Console.IsInputRedirected && line.StartsWith(provision, StringComparison.Ordinal))
                        {
                            bool ready = controllers.ProvisionOperate(line[provision.Length..]);
                            Console.WriteLine(JsonSerializer.Serialize(new { @event = ready
                                ? "operate_grant_ready" : "operate_grant_rejected" }));
                        }
                    }
                }
                catch (IOException) { }
            });
            Console.WriteLine(JsonSerializer.Serialize(new { @event = "owner_ready", pipe = args[0], javaPid = adapter.ProcessId }));
            var sessions = controllers.RunAsync(pipe, otherPipe, stop.Token);
            try
            {
                var finished = await Task.WhenAny(sessions, ownerStop.Task, adapter.Completion);
                explicitStop = finished == ownerStop.Task;
                if (finished == adapter.Completion)
                {
                    controllers.CloseAdmission();
                    log.Write("runtime_control_stream_closed", new { });
                }
                if (concurrent && (explicitStop || finished == adapter.Completion))
                    await notifications.EndAsync(explicitStop);
            }
            finally
            {
                controllers.CloseAdmission();
                await stop.CancelAsync();
                try { await sessions; }
                catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
            }
        }
        finally { Console.CancelKeyPress -= cancel; }
    }
    finally
    {
        await adapter.DisposeAsync();
        await controllers.DetachedObservation;
    }
    return explicitStop && adapter.CleanupOutcome == "graceful_shutdown" ? 0 : 1;
}
catch (Exception error)
{
    log.Write("runtime_owner_failure", new { failureType = error.GetType().Name });
    return 1;
}
