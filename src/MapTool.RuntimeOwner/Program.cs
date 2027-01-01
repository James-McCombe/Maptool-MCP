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
    string? startupProfile = args.Length > mode + 3 && args[mode + 2] == "--startup" ? args[mode + 3] : null;
    var notifications = new RuntimeNotifications(startupProfile);
    var adapter = new NativeAdapterProcess(start, null, log, notifications.NativeEvent);
    bool explicitStop = false;
    bool nativeCancellation = false;
    Task? disposal = null;
    Task DisposeAdapterAsync() => disposal ??= adapter.DisposeAsync().AsTask();
    var controllers = new ControllerSessions(adapter, log, concurrent, notifications);
    try
    {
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
            var sessions = controllers.RunAsync(pipe, otherPipe, stop.Token);
            log.Write("runtime_available", new { }, javaProcessId: adapter.ProcessId);
            var startup = adapter.Ready.WaitAsync(TimeSpan.FromSeconds(30), stop.Token);
            try
            {
                var finished = await Task.WhenAny(sessions, ownerStop.Task, adapter.Completion, startup);
                if (finished == startup && startup.IsCompletedSuccessfully &&
                    notifications.Startup.state == "ApplicationReady" &&
                    !ownerStop.Task.IsCompleted && !adapter.Completion.IsCompleted)
                {
                    Console.WriteLine(JsonSerializer.Serialize(new { @event = "owner_ready", pipe = args[0], javaPid = adapter.ProcessId }));
                    finished = await Task.WhenAny(sessions, ownerStop.Task, adapter.Completion);
                }
                explicitStop = ownerStop.Task.IsCompleted;
                controllers.CloseAdmission();
                if (explicitStop && !adapter.Ready.IsCompletedSuccessfully)
                {
                    // Before ready, the existing adapter disposal closes Java stdin and waits
                    // for the native cancellation and cleanup frames. Keep controller delivery open.
                    await DisposeAdapterAsync();
                    nativeCancellation = notifications.Startup.campaignState == "Cancelled";
                }
                if (notifications.Startup.state != "ApplicationReady")
                {
                    var timedOut = startup.Exception?.InnerException is TimeoutException;
                    var code = explicitStop ? "startup_cancelled" : timedOut ? "startup_timeout" :
                        startup.IsFaulted || adapter.Completion.IsCompleted ? "unexpected_jvm_exit" : "startup_failed";
                    notifications.FailStartup(code, explicitStop);
                    var outcome = notifications.Startup;
                    if (!explicitStop)
                        Console.WriteLine(JsonSerializer.Serialize(new { @event = "owner_startup_failed", outcome.failureCode }));
                    log.Write("application_startup_failed", new { outcome.campaignState, outcome.failureCode },
                        javaProcessId: adapter.ProcessId);
                }
                if (finished == adapter.Completion)
                    log.Write("runtime_control_stream_closed", new { });
                if (concurrent)
                    await notifications.EndAsync(explicitStop);
            }
            finally
            {
                controllers.CloseAdmission();
                await stop.CancelAsync();
                _ = startup.Exception;
                try { await sessions; }
                catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
            }
        }
        finally { Console.CancelKeyPress -= cancel; }
    }
    finally
    {
        await DisposeAdapterAsync();
        await controllers.DetachedObservation;
    }
    return explicitStop && (adapter.CleanupOutcome == "graceful_shutdown" ||
        (nativeCancellation && adapter.CleanupVerified && adapter.ObservedExitCode == 0)) ? 0 : 1;
}
catch (Exception error)
{
    log.Write("runtime_owner_failure", new { failureType = error.GetType().Name });
    return 1;
}
