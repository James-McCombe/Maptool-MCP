// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text;
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal static partial class NativeConsole
{
    private static async Task<int> RunOwnerAsync(string[] args)
    {
        if (!OperatingSystem.IsWindows() || args.Length < 2 || args[0] is not ("-console" or "-status") ||
            !OwnerControllerConnection.IsLocalName(args[1]) ||
            !TryOwnerConsoleOptions(args, out var runtimeEvents, out var monitorLog))
        {
            Console.Error.WriteLine("Use -console <local-pipe-name> [--runtime-events] [--monitor-log <mcp-log>] or -status <local-pipe-name>. " +
                "Use -hide-console inside the attached console. Startup and shutdown belong to the runtime owner.");
            return 2;
        }

        var log = NativeLifecycleLog.Create();
        using var cancellation = new CancellationTokenSource();
        ConsoleCancelEventHandler handler = (_, e) => { e.Cancel = true; cancellation.Cancel(); };
        Console.CancelKeyPress += handler;
        try
        {
            using var owner = await OwnerControllerConnection.ConnectAsync(args[1], log, "console", cancellation.Token);
            using var detach = cancellation.Token.Register(owner.Dispose);
            log.Write("console_owner_attached", new { owner.SessionId }, javaProcessId: owner.JavaPid);
            try
            {
                Console.WriteLine(JsonSerializer.Serialize(new
                {
                    @event = "controller_attached",
                    data = new { sessionId = owner.SessionId, javaPid = owner.JavaPid, generation = owner.Generation, permission = owner.Permission }
                }));
                using var statusDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token);
                statusDeadline.CancelAfter(TimeSpan.FromSeconds(30));
                var status = await owner.RequestAsync("get_status", null, statusDeadline.Token);
                if (!WriteOwnerResponse(status)) return 1;
                WriteOwnerResponse(await owner.RequestAsync("get_campaign_info", null, statusDeadline.Token));
                if (args[0] == "-status") return 0;
                if (monitorLog is not null) ShowOwnerActivity(monitorLog, owner.JavaPid);
                if (runtimeEvents) await owner.SubscribeAsync(statusDeadline.Token);
                using var displayStop = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token);
                async Task DisplayAsync()
                {
                    try
                    {
                        await owner.DeliverNotificationsAsync((frame, _) =>
                        {
                            Console.WriteLine(JsonSerializer.Serialize(new { @event = "runtime_event", data = frame }));
                            return ValueTask.CompletedTask;
                        }, displayStop.Token);
                    }
                    catch (OperationCanceledException) when (displayStop.IsCancellationRequested) { }
                    catch (Exception) { Console.Error.WriteLine("Runtime notification output failed."); }
                }

                if (runtimeEvents) _ = Task.Run(DisplayAsync);
                try
                {
                    await RunCommandsAsync(owner.RequestAsync, cancellation.Token, owner: owner,
                        monitorLog: monitorLog);
                }
                finally { displayStop.Cancel(); }
                return 0;
            }
            finally
            {
                owner.Dispose();
                log.Write("console_owner_detached", new { owner.SessionId }, javaProcessId: owner.JavaPid);
            }
        }
        catch (Exception) when (cancellation.IsCancellationRequested) { return 0; }
        catch (OwnerControllerAttachmentDeniedException)
        {
            Console.Error.WriteLine("attachment_denied");
            return 1;
        }
        catch (OwnerControllerBusyException)
        {
            Console.Error.WriteLine("runtime_busy");
            return 1;
        }
        catch (Exception)
        {
            Console.Error.WriteLine("Runtime owner console session failed.");
            return 1;
        }
        finally { Console.CancelKeyPress -= handler; }
    }

    private static bool TryOwnerConsoleOptions(string[] args, out bool runtimeEvents, out string? monitorLog)
    {
        runtimeEvents = false;
        monitorLog = null;
        if (args[0] == "-status") return args.Length == 2;
        for (int index = 2; index < args.Length; index++)
        {
            if (args[index] == "--runtime-events" && !runtimeEvents)
                runtimeEvents = true;
            else if (args[index] == "--monitor-log" && monitorLog is null && index + 1 < args.Length)
                monitorLog = args[++index];
            else return false;
        }
        return true;
    }

    private static bool WriteOwnerResponse(JsonElement response)
    {
        bool success = response.GetProperty("success").GetBoolean();
        object safe = success ? response
            : new
            {
                id = response.GetProperty("id"),
                success = false,
                error = OwnerControllerConnection.PublicError(response.GetProperty("error"))
            };
        Console.WriteLine(JsonSerializer.Serialize(safe));
        return success;
    }

    private static void ShowOwnerActivity(string? path, int javaPid)
    {
        if (path is null)
        {
            Console.Error.WriteLine("Set --monitor-log to an MCP lifecycle log to view activity.");
            return;
        }
        try
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            const int maxBytes = 64 * 1024;
            var size = (int)Math.Min(stream.Length, maxBytes);
            var start = stream.Length - size;
            stream.Position = start;
            var bytes = new byte[size];
            stream.ReadExactly(bytes);
            var lines = Encoding.UTF8.GetString(bytes).Split('\n');
            var activity = lines.Skip(start == 0 ? 0 : 1)
                .Select(line => ReadOwnerActivity(line, javaPid)).OfType<object>().TakeLast(20);
            Console.WriteLine(JsonSerializer.Serialize(new { @event = "mcp_activity", data = activity }));
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or ArgumentException)
        {
            Console.Error.WriteLine("MCP activity log unavailable.");
        }
    }

    private static object? ReadOwnerActivity(string line, int javaPid)
    {
        try
        {
            using var document = JsonDocument.Parse(line);
            var entry = document.RootElement;
            if (entry.GetProperty("event").GetString() != "owner_controller_command" ||
                entry.GetProperty("javaProcessId").GetInt32() != javaPid) return null;
            var details = entry.GetProperty("details");
            var operation = details.GetProperty("operation").GetString();
            var outcome = details.GetProperty("outcome").GetString();
            if (details.GetProperty("origin").GetString() != "mcp" ||
                !OwnerControllerConnection.IsAuditedOperation(operation) ||
                outcome is not ("succeeded" or "rejected" or "unconfirmed") ||
                !Guid.TryParseExact(details.GetProperty("sessionId").GetString(), "N", out var sessionId) ||
                !Guid.TryParseExact(details.GetProperty("executionId").GetString(), "N", out var executionId) ||
                !details.GetProperty("durationMs").TryGetInt64(out long durationMs) || durationMs < 0)
                return null;
            return new
            {
                origin = "mcp", sessionId = sessionId.ToString("N"), executionId = executionId.ToString("N"),
                operation, outcome, durationMs,
                error = outcome == "rejected" ? OwnerControllerConnection.SafeErrorCode(details.GetProperty("error").GetString()) : null
            };
        }
        catch (Exception error) when (error is JsonException or InvalidOperationException or KeyNotFoundException or FormatException)
        {
            // A final partial record may be concurrently appended.
            return null;
        }
    }
}
