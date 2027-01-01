// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text;
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal sealed class ConsolePresentation(bool initialVerbose)
{
    private int verbose = initialVerbose ? 1 : 0;
    internal bool Verbose
    {
        get => Volatile.Read(ref verbose) != 0;
        set => Volatile.Write(ref verbose, value ? 1 : 0);
    }
}

// An attached Windows terminal merges stdout and stderr. Serialize complete
// records from this console's command, event and lifecycle writer threads.
// Redirected streams keep their existing independent output contracts.
internal sealed class InteractiveTerminalWriter(TextWriter inner, object gate) : TextWriter
{
    public override Encoding Encoding => inner.Encoding;

    public override void WriteLine(string? value)
    {
        lock (gate) inner.WriteLine(value);
    }

    public override void Write(string? value)
    {
        lock (gate) inner.Write(value);
    }

    public override void Write(char value)
    {
        lock (gate) inner.Write(value);
    }

    public override void Flush()
    {
        lock (gate) inner.Flush();
    }
}

internal static partial class NativeConsole
{
    private static async Task<int> RunOwnerAsync(string[] args)
    {
        if (!OperatingSystem.IsWindows() || args.Length < 2 || args[0] is not ("-console" or "-status") ||
            !OwnerControllerConnection.IsLocalName(args[1]) ||
            !TryOwnerConsoleOptions(args, out var runtimeEvents, out var monitorLog, out var verboseOverride))
        {
            Console.Error.WriteLine("Use -console <local-pipe-name> [--runtime-events] [--verbose|--normal-output] [--monitor-log <mcp-log>] or -status <local-pipe-name>. " +
                "Use -hide-console inside the attached console. Startup and shutdown belong to the runtime owner.");
            return 2;
        }

        if (args[0] == "-console" && !Console.IsOutputRedirected && !Console.IsErrorRedirected)
        {
            var gate = new object();
            Console.SetOut(new InteractiveTerminalWriter(Console.Out, gate));
            Console.SetError(new InteractiveTerminalWriter(Console.Error, gate));
        }
        var presentation = new ConsolePresentation(args[0] == "-status" ? true :
            verboseOverride ?? Console.IsOutputRedirected);
        var log = NativeLifecycleLog.Create(() => presentation.Verbose);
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
                if (presentation.Verbose)
                    Console.WriteLine(JsonSerializer.Serialize(new
                    {
                        @event = "controller_attached",
                        data = new { sessionId = owner.SessionId, javaPid = owner.JavaPid, generation = owner.Generation, permission = owner.Permission }
                    }));
                else Console.WriteLine($"Console attached ({owner.Permission}).");
                using var statusDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token);
                statusDeadline.CancelAfter(TimeSpan.FromSeconds(30));
                var status = await owner.RequestAsync("get_status", null, statusDeadline.Token);
                if (!WriteOwnerResponse(status, presentation, "get_status")) return 1;
                var initialCampaign = await owner.RequestAsync("get_campaign_info", null, statusDeadline.Token);
                if (presentation.Verbose || initialCampaign.GetProperty("success").GetBoolean() ||
                    initialCampaign.GetProperty("error").GetProperty("code").GetString() != "state_unavailable")
                    WriteOwnerResponse(initialCampaign, presentation, "get_campaign_info");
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
                            WriteRuntimeNotification(frame, presentation);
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
                        monitorLog: monitorLog, presentation: presentation);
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

    private static bool TryOwnerConsoleOptions(string[] args, out bool runtimeEvents, out string? monitorLog,
        out bool? verboseOverride)
    {
        runtimeEvents = false;
        monitorLog = null;
        verboseOverride = null;
        if (args[0] == "-status") return args.Length == 2;
        for (int index = 2; index < args.Length; index++)
        {
            if (args[index] == "--runtime-events" && !runtimeEvents)
                runtimeEvents = true;
            else if (args[index] == "--verbose" && verboseOverride is null)
                verboseOverride = true;
            else if (args[index] == "--normal-output" && verboseOverride is null)
                verboseOverride = false;
            else if (args[index] == "--monitor-log" && monitorLog is null && index + 1 < args.Length)
                monitorLog = args[++index];
            else return false;
        }
        return true;
    }

    private static bool WriteOwnerResponse(JsonElement response, ConsolePresentation? presentation = null,
        string? operation = null)
    {
        bool success = response.GetProperty("success").GetBoolean();
        if (presentation is { Verbose: false })
        {
            if (!success)
            {
                var error = OwnerControllerConnection.PublicError(response.GetProperty("error"));
                Console.Error.WriteLine(error.GetRawText());
                return false;
            }
            var result = response.GetProperty("result");
            if (operation == "get_campaign_info")
                Console.WriteLine($"Campaign: {result.GetProperty("name").GetString()} ({result.GetProperty("id").GetString()}), maps: {result.GetProperty("mapCount").GetInt32()}");
            else if (operation == "get_status")
            {
                var status = result.GetProperty("state").GetString();
                if (result.TryGetProperty("personalSessionState", out var personal))
                    Console.WriteLine($"{status}; campaign {result.GetProperty("campaignState").GetString()}; map {result.GetProperty("mapLoadState").GetString()}; personal GM {personal.GetString()}");
                else if (result.TryGetProperty("connectionState", out var connection))
                    Console.WriteLine($"{status}; connection {connection.GetString()}; role {(result.TryGetProperty("role", out var role) ? role.GetString() : "unavailable")}; campaign {(result.TryGetProperty("campaignState", out var campaign) ? campaign.GetString() : "unavailable")}; map {(result.TryGetProperty("mapLoadState", out var map) ? map.GetString() : "unavailable")}");
                else Console.WriteLine(status);
            }
            else if (operation == "file_connect_to_server")
                Console.WriteLine($"Connected as {result.GetProperty("username").GetString()} ({result.GetProperty("role").GetString()}) to {result.GetProperty("name").GetString()} ({result.GetProperty("id").GetString()}).");
            else if (operation is "file_new" or "file_open")
                Console.WriteLine($"{(operation == "file_new" ? "Created" : "Opened")} campaign {result.GetProperty("name").GetString()} ({result.GetProperty("id").GetString()}).");
            else Console.WriteLine(result.GetRawText());
            return true;
        }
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

    private static void WriteRuntimeNotification(JsonElement frame, ConsolePresentation presentation)
    {
        if (presentation.Verbose)
        {
            Console.WriteLine(JsonSerializer.Serialize(new { @event = "runtime_event", data = frame }));
            return;
        }
        var type = frame.GetProperty("type").GetString();
        var data = frame.GetProperty("data");
        if (type == "application_startup")
        {
            var state = data.GetProperty("state").GetString();
            var phase = data.TryGetProperty("campaignState", out var campaign) ? campaign.GetString() : null;
            if (state == "ApplicationFailed")
                Console.Error.WriteLine($"Application startup failed: {data.GetProperty("failureCode").GetString() ?? "unknown"}.");
            else if (phase is "Creating" or "Activating" or "Stopping")
                Console.WriteLine($"Application startup: {phase}.");
        }
        else if (type == "runtime_state_changed")
        {
            var state = data.GetProperty("state").GetString();
            if (state == "unavailable" && data.TryGetProperty("failureCode", out var failure))
                Console.Error.WriteLine($"ApplicationUnavailable ({failure.GetString()}).");
            else
                Console.WriteLine(state == "ready" ? "ApplicationReady (Java)." : $"Runtime state: {state}.");
        }
        else if (type == "operation_failed")
        {
            var operation = data.GetProperty("operation").GetString();
            var outcome = data.GetProperty("outcome").GetString();
            Console.Error.WriteLine($"Native operation {operation} {outcome}.");
        }
        else if (type == "event_gap") Console.Error.WriteLine("Runtime event gap; request a fresh status.");
        else if (type == "shutdown_started") Console.WriteLine("Application shutdown started.");
    }

    private static async Task RunFileNewAsync(Func<string, object?, CancellationToken, Task<JsonElement>> request,
        CancellationToken cancellation, ConsolePresentation? presentation = null)
    {
        using var preflight = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        preflight.CancelAfter(TimeSpan.FromSeconds(30));
        var status = await request("get_status", null, preflight.Token);
        if (!status.GetProperty("success").GetBoolean()) { WriteOwnerResponse(status, presentation); return; }
        var state = status.GetProperty("result");
        if (state.GetProperty("state").GetString() != "ApplicationReady" ||
            !state.TryGetProperty("personalSessionState", out var personal) ||
            personal.GetString() != "Established")
        {
            Console.Error.WriteLine("File New requires a ready personal GM session.");
            return;
        }
        var current = await request("get_campaign_info", null, preflight.Token);
        if (!current.GetProperty("success").GetBoolean()) { WriteOwnerResponse(current, presentation); return; }
        var campaign = current.GetProperty("result");
        var campaignId = campaign.GetProperty("id").GetString();
        var name = JsonSerializer.Serialize(campaign.GetProperty("name").GetString());
        Console.WriteLine($"File New will replace {name} ({campaignId}). Continue? [y/N]");
        var answer = await Task.Run(Console.ReadLine).WaitAsync(cancellation);
        if (answer?.Trim() is not ("y" or "Y" or "yes" or "YES" or "Yes"))
        {
            Console.WriteLine("File New cancelled; no replacement requested.");
            return;
        }
        // The native boundary validates the exact identity again after preparation.
        WriteOwnerResponse(await request("file_new", new { expectedCampaignId = campaignId }, cancellation),
            presentation, "file_new");
    }

    private static async Task RunFileOpenAsync(Func<string, object?, CancellationToken, Task<JsonElement>> request,
        string command, CancellationToken cancellation, ConsolePresentation? presentation = null)
    {
        var argument = command.TrimStart()["file_open".Length..].Trim();
        string? path = null;
        if (argument.Length >= 2 && argument[0] == '"' && argument[^1] == '"'
            && !argument[1..^1].Contains('"'))
            path = argument[1..^1];
        else if (argument.Length > 0 && !argument.Contains(' ') && !argument.Contains('"'))
            path = argument;
        if (string.IsNullOrWhiteSpace(path) || !Path.IsPathFullyQualified(path))
        {
            Console.Error.WriteLine("Usage: file_open \"absolute-path-to-campaign.cmpgn\"");
            return;
        }
        using var preflight = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        preflight.CancelAfter(TimeSpan.FromSeconds(30));
        var response = await request("file_open_preflight", null, preflight.Token);
        if (!response.GetProperty("success").GetBoolean()) { WriteOwnerResponse(response, presentation); return; }
        var campaign = response.GetProperty("result");
        var campaignId = campaign.GetProperty("campaignId").GetString();
        bool dirty = campaign.GetProperty("dirty").GetBoolean();
        if (dirty)
        {
            var name = JsonSerializer.Serialize(campaign.GetProperty("name").GetString());
            Console.WriteLine($"File Open will discard changes to {name} ({campaignId}). Continue? [y/N]");
            var answer = await Task.Run(Console.ReadLine).WaitAsync(cancellation);
            if (answer?.Trim() is not ("y" or "Y" or "yes" or "YES" or "Yes"))
            {
                Console.WriteLine("File Open cancelled; no replacement requested.");
                return;
            }
        }
        WriteOwnerResponse(await request("file_open", new { expectedCampaignId = campaignId,
            expectedDirty = dirty, path }, cancellation), presentation, "file_open");
    }

    private static async Task RunFileConnectAsync(Func<string, object?, CancellationToken, Task<JsonElement>> request,
        CancellationToken cancellation, ConsolePresentation? presentation = null)
    {
        using var preflight = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        preflight.CancelAfter(TimeSpan.FromSeconds(30));
        var response = await request("file_open_preflight", null, preflight.Token);
        if (!response.GetProperty("success").GetBoolean()) { WriteOwnerResponse(response, presentation); return; }
        var campaign = response.GetProperty("result");
        string? campaignId = campaign.GetProperty("campaignId").GetString();
        bool dirty = campaign.GetProperty("dirty").GetBoolean();
        if (dirty)
        {
            var name = JsonSerializer.Serialize(campaign.GetProperty("name").GetString());
            Console.WriteLine($"Connect will discard changes to {name} ({campaignId}). Continue? [y/N]");
            var answer = await Task.Run(Console.ReadLine).WaitAsync(cancellation);
            if (answer?.Trim() is not ("y" or "Y" or "yes" or "YES" or "Yes"))
            {
                Console.WriteLine("Connection cancelled; personal session unchanged.");
                return;
            }
        }
        Console.WriteLine("Connect to Server");
        Console.Write("Username (blank cancels): ");
        var username = (await Task.Run(Console.ReadLine).WaitAsync(cancellation))?.Trim();
        if (string.IsNullOrWhiteSpace(username)) { Console.WriteLine("Connection cancelled."); return; }
        Console.WriteLine("Password: enter it in the masked credential prompt.");
        var password = await NativeCredentialPrompt.RequestAsync(cancellation);
        if (password is null) { Console.WriteLine("Connection cancelled; personal session unchanged."); return; }
        try
        {
            Console.WriteLine("Connection method:\n  1. LAN (pending)\n  2. Direct\n  0. Cancel");
            Console.Write("Select [2]: ");
            var method = (await Task.Run(Console.ReadLine).WaitAsync(cancellation))?.Trim();
            if (method is null or "0") { Console.WriteLine("Connection cancelled."); return; }
            if (method == "1")
            {
                Console.WriteLine("Native LAN discovery is pending; use Direct for this increment.");
                return;
            }
            if (method is not ("" or "2"))
            {
                Console.Error.WriteLine("Select 1, 2 or 0.");
                return;
            }
            Console.Write("Address (blank cancels): ");
            var host = (await Task.Run(Console.ReadLine).WaitAsync(cancellation))?.Trim();
            if (string.IsNullOrWhiteSpace(host)) { Console.WriteLine("Connection cancelled."); return; }
            Console.Write("Port [51234]: ");
            var portText = (await Task.Run(Console.ReadLine).WaitAsync(cancellation))?.Trim();
            if (portText is null) { Console.WriteLine("Connection cancelled."); return; }
            int port;
            if (portText.Length == 0) port = 51234;
            else if (!int.TryParse(portText, System.Globalization.NumberStyles.None,
                System.Globalization.CultureInfo.InvariantCulture, out port) || port is < 1 or > 65535)
            {
                Console.Error.WriteLine("Port must be between 1 and 65535.");
                return;
            }
            WriteOwnerResponse(await request("file_connect_to_server", new
            {
                expectedCampaignId = campaignId, expectedDirty = dirty, username, password, host, port
            }, cancellation), presentation, "file_connect_to_server");
        }
        finally { password = null; }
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
