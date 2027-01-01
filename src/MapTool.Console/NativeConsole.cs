// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal static partial class NativeConsole
{
    internal static ProcessStartInfo? CreateStartInfo(string[] args, out string? error, bool enableMcpObserver = false,
        string? vanillaCampaignId = null, string? vanillaMapId = null, NativeHostCredential? credential = null)
    {
        if ((vanillaCampaignId is null) != (vanillaMapId is null) || (!enableMcpObserver && vanillaCampaignId is not null)
            || args.Contains("--mutation-control", StringComparer.Ordinal))
        {
            error = "MCP mutation mode requires a campaign and map scope.";
            return null;
        }
        // The Stage 1 launcher builds the isolated overlay before running the console.
        var root = Environment.GetEnvironmentVariable("MAPTOOL_REPO") ?? Directory.GetCurrentDirectory();
        var javaHome = Environment.GetEnvironmentVariable("MAPTOOL_JAVA_HOME") ??
            Environment.GetEnvironmentVariable("JAVA_HOME") ?? "";
        var app = Environment.GetEnvironmentVariable("MAPTOOL_APP") ?? @"C:\Program Files\Maptool 1.18.9\app";
        var build = Path.Combine(root, "artifacts", "native-headless");
        var classes = Path.Combine(build, "classes");
        var jar = Path.Combine(root, "MapTool-1.18.9.jar");
        var production = Environment.GetEnvironmentVariable("MAPTOOL_HEADLESS_PRODUCTION_ARTIFACT");
        var java = Path.Combine(javaHome, "bin", "java.exe");
        string classpath;
        if (!string.IsNullOrWhiteSpace(production))
        {
            if (vanillaCampaignId is not null)
            {
                error = "The external Headless artifact selection supports read-only sessions.";
                return null;
            }
            if (!File.Exists(java) || !NativeHeadlessArtifact.TryResolve(root, production, app, out classpath))
            {
                error = "The selected Headless production artifact could not be verified.";
                return null;
            }
        }
        else if (!Directory.Exists(classes) || !Directory.Exists(app) || !File.Exists(jar) || !File.Exists(java))
        {
            error = "Build the native adapter and configure MAPTOOL_JAVA_HOME, MAPTOOL_APP and MAPTOOL_REPO.";
            return null;
        }
        else
        {
            classpath = string.Join(Path.PathSeparator, new[] { classes, jar }.Concat(
                Directory.EnumerateFiles(app, "*.jar").Where(p => Path.GetFileName(p) != "MapTool.jar")));
        }
        var password = credential is null ? Environment.GetEnvironmentVariable(NativeHostCredential.Variable) : credential.Password;
        if (string.IsNullOrEmpty(password))
        {
            error = "MAPTOOL_GM_PASSWORD is required.";
            return null;
        }
        var data = Path.Combine(build, "session-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(data);
        var start = new ProcessStartInfo(java);
        if (!string.IsNullOrWhiteSpace(production))
            foreach (var name in new[] { "JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS" })
                start.Environment.Remove(name);
        if (enableMcpObserver)
        {
            start.ArgumentList.Add("-Dmaptool.mcpObserver=true");
            // MapTool 1.18.9's bundled footprint table is deserialized by XStream.
            // These two stock desktop JVM options allow that lookup on JDK 21.
            start.ArgumentList.Add("--add-opens=java.base/java.util=ALL-UNNAMED");
            start.ArgumentList.Add("--add-opens=java.desktop/java.awt=ALL-UNNAMED");
        }
        foreach (var value in new[] { "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
            "-DMAPTOOL_DATADIR=" + data, "-DMAPTOOL_LOGDIR=" + Path.Combine(data, "logs"),
            "-cp", classpath, "net.rptools.maptool.headless.NativeAdapter" }.Concat(args))
            start.ArgumentList.Add(value);
        if (vanillaCampaignId is not null)
        {
            start.ArgumentList.Add("--mutation-control");
            start.ArgumentList.Add($"{vanillaCampaignId}:{vanillaMapId}");
        }

        error = null;
        return start;
    }

    internal static NativeAdapterProcess StartMcpAdapter(ProcessStartInfo start, NativeHostCredential credential,
        NativeLifecycleLog? log = null)
    {
        var password = credential.Password ?? throw new InvalidOperationException("GM credential unavailable.");
        try
        {
            start.Environment[NativeHostCredential.Variable] = password;
            return new NativeAdapterProcess(start, null, log);
        }
        finally { start.Environment.Remove(NativeHostCredential.Variable); }
    }

    public static async Task<int> RunAsync(string[] args)
    {
        if (args.Any(arg => arg is "-console" or "-status" or "-hide-console" or "-start" or "-start-console" or "-shutdown"))
            return await RunOwnerAsync(args);
        if (args.Contains("--vanilla-single-writer", StringComparer.Ordinal))
        {
            Console.Error.WriteLine("--vanilla-single-writer is available only in --mcp mode.");
            return 2;
        }
        var start = CreateStartInfo(args, out var error);
        if (start is null)
        {
            Console.Error.WriteLine(error);
            return 2;
        }

        using var cancellation = new CancellationTokenSource();
        ConsoleCancelEventHandler handler = (_, e) => { e.Cancel = true; cancellation.Cancel(); };
        Console.CancelKeyPress += handler;
        try
        {
            await using var adapter = new NativeAdapterProcess(start, e => Console.WriteLine(e.GetRawText()));
            await adapter.Ready.WaitAsync(TimeSpan.FromMinutes(2), cancellation.Token);
            await RunCommandsAsync(adapter.RequestAsync, cancellation.Token, adapter.Completion);
            using var shutdownTimeout = new CancellationTokenSource(TimeSpan.FromSeconds(10));
            await adapter.ShutdownAsync(shutdownTimeout.Token);
            return 0;
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { return 0; }
        catch (Exception e)
        {
            Console.Error.WriteLine("Native runtime failed: " + e.GetType().Name);
            return 1;
        }
        finally { Console.CancelKeyPress -= handler; }
    }

    private static async Task RunCommandsAsync(Func<string, object?, CancellationToken, Task<JsonElement>> request,
        CancellationToken cancellation, Task? completion = null, OwnerControllerConnection? owner = null,
        string? monitorLog = null, ConsolePresentation? presentation = null)
    {
        Console.WriteLine(owner is not null
            ? "Commands: get_status, get_campaign_info, list_maps, list_tokens <mapId>, getTokens(), get_current_map, list_prepared_libraries, list_library_references, verbose [on|off], show_activity, detach, -hide-console" +
                (owner.Permission == "operate" ? ", expr <MTScript expression>, line <MTScript line>, file_new, file_open \"path-to-campaign.cmpgn\", file_connect_to_server" : "") +
                (owner.NotificationsEnabled ? ", runtime_snapshot" : "")
            : "Commands: get_status, get_campaign_info, get_runtime_info, list_maps, list_tokens <mapId>, get_token <mapId> <tokenId>, get_initiative <mapId>, get_current_map, set_current_map <mapId>, get_selected_tokens, select_tokens <mapId> [tokenIds...], clear_selection, list_macros <all|context|campaign|gm|token|library>, inspect_macro, list_add_on_libraries, get_add_on_archive <namespace> <assetKey>, cancel_add_on_archive <namespace> <assetKey>, inspect_add_on_script <namespace> <assetKey> <path>, shutdown");
        while (!cancellation.IsCancellationRequested)
        {
            var input = Task.Run(Console.ReadLine).WaitAsync(cancellation);
            if (completion is not null && await Task.WhenAny(input, completion) == completion)
                throw new IOException("Native runtime terminated unexpectedly.");
            var line = await input;
            if (line is null || (owner is null && line.Trim() == "shutdown")) break;
            var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
            if (parts.Length == 0) continue;
            if (owner is not null)
            {
                if (parts[0] == "verbose")
                {
                    if (parts.Length == 2 && parts[1] is "on" or "off")
                        presentation!.Verbose = parts[1] == "on";
                    else if (parts.Length != 1)
                    {
                        Console.Error.WriteLine("Usage: verbose [on|off]");
                        continue;
                    }
                    Console.WriteLine(presentation!.Verbose ? "Verbose output enabled." : "Verbose output disabled.");
                    continue;
                }
                var inputText = line.TrimStart();
                var openParen = inputText.IndexOf('(');
                bool bareCall = openParen > 0 &&
                    inputText[..openParen].TrimEnd().All(c => char.IsLetterOrDigit(c) || c is '_' or '.') &&
                    inputText.TrimEnd().EndsWith(')');
                bool fixedQuery = inputText.TrimEnd() == "getTokens()";
                string? mode = parts[0] is "expr" ? "expression" : parts[0] is "line" ? "line" :
                    inputText[0] is '[' or '{' ? "line" : bareCall ? "expression" : null;
                if (fixedQuery || mode is not null)
                {
                    bool prefixed = parts[0] is "expr" or "line";
                    if (prefixed && parts.Length == 1)
                    {
                        Console.Error.WriteLine("Supply an MTScript expression after expr or a native line after line.");
                        continue;
                    }
                    using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                    timeout.CancelAfter(TimeSpan.FromSeconds(30));
                    var result = fixedQuery
                        ? await request("get_tokens_function", null, timeout.Token)
                        : await request("execute_native_line",
                            new { mode, text = prefixed ? inputText[(parts[0].Length + 1)..] : line }, timeout.Token);
                    if (result.GetProperty("success").GetBoolean())
                    {
                        var value = result.GetProperty("result").GetProperty("value").GetString();
                        Console.WriteLine(fixedQuery && value == "" ? "(no tokens)" : value);
                    }
                    else
                    {
                        Console.Error.WriteLine(OwnerControllerConnection.PublicError(result.GetProperty("error")).GetRawText());
                    }
                    continue;
                }
                if (parts.Length == 1 && parts[0] is "detach" or "-hide-console") break;
                if (parts.Length == 1 && parts[0] == "show_activity")
                {
                    ShowOwnerActivity(monitorLog, owner.JavaPid);
                    continue;
                }
                if (parts[0] is "file" or "file_new" or "file_open" or "file_connect_to_server")
                {
                    if (parts[0] == "file")
                        Console.Error.WriteLine("Usage: file_new | file_open \"path-to-campaign.cmpgn\" | file_connect_to_server");
                    else if (owner.Permission != "operate")
                        Console.Error.WriteLine("permission_denied");
                    else if (parts.Length == 1 && parts[0] == "file_new")
                        await RunFileNewAsync(request, cancellation, presentation);
                    else if (parts.Length >= 2 && parts[0] == "file_open")
                        await RunFileOpenAsync(request, line, cancellation, presentation);
                    else if (parts.Length == 1 && parts[0] == "file_connect_to_server")
                        await RunFileConnectAsync(request, cancellation, presentation);
                    else
                        Console.Error.WriteLine("Usage: file_new | file_open \"path-to-campaign.cmpgn\" | file_connect_to_server");
                    continue;
                }
                if (parts[0] is not ("get_status" or "get_campaign_info" or "list_maps" or "list_tokens" or
                    "get_current_map" or "list_prepared_libraries" or "list_library_references") &&
                    !(parts[0] == "runtime_snapshot" && owner.NotificationsEnabled))
                {
                    Console.Error.WriteLine("operation_not_allowed");
                    continue;
                }
            }
            if (parts[0] == "inspect_macro")
            {
                bool panel = parts.Length >= 2 && parts[1] is "campaign" or "gm";
                bool token = parts.Length >= 2 && parts[1] is "token" or "library";
                int indexPosition = panel ? 2 : 4;
                if ((!panel && !token) || parts.Length < indexPosition + 1 ||
                    parts.Length > indexPosition + 2 || !int.TryParse(parts[indexPosition], out int index))
                {
                    Console.Error.WriteLine("Usage: inspect_macro <campaign|gm> <index> [id], or inspect_macro <token|library> <mapId> <tokenId> <index> [id]");
                    continue;
                }
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                timeout.CancelAfter(TimeSpan.FromSeconds(30));
                string id = parts.Length == indexPosition + 2 ? parts[indexPosition + 1] : "";
                var inspected = await request("inspect_macro", token
                    ? new { category = parts[1], index, id, mapId = parts[2], tokenId = parts[3] }
                    : (object)new { category = parts[1], index, id }, timeout.Token);
                Console.WriteLine(inspected.GetRawText());
                continue;
            }
            var expected = parts[0] switch
            {
                "get_status" or "get_campaign_info" or "get_runtime_info" or "list_maps" or "get_current_map" or "get_selected_tokens" or "clear_selection" or "list_add_on_libraries"
                    => 1,
                "list_prepared_libraries" or "list_library_references" or "runtime_snapshot" when owner is not null => 1,
                "list_tokens" or "get_initiative" or "set_current_map" or "list_macros" => 2,
                "get_token" or "get_add_on_archive" or "cancel_add_on_archive" => 3,
                "inspect_add_on_script" when parts.Length >= 4 => parts.Length,
                "select_tokens" when parts.Length >= 2 => parts.Length,
                _ => 0
            };
            if (parts.Length != expected)
            {
                Console.Error.WriteLine("Invalid command.");
                continue;
            }
            using var requestTimeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            requestTimeout.CancelAfter(TimeSpan.FromSeconds(30));
            object? parameters = parts[0] switch
            {
                "list_macros" => new { scope = parts[1] },
                "get_add_on_archive" or "cancel_add_on_archive" => new { @namespace = parts[1], assetKey = parts[2] },
                "inspect_add_on_script" => new { @namespace = parts[1], assetKey = parts[2],
                    path = line.Split(' ', 4, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)[3] },
                "select_tokens" => new { mapId = parts[1], tokenIds = parts.Skip(2).ToArray() },
                _ => parts.Length == 3 ? new { mapId = parts[1], tokenId = parts[2] } :
                    parts.Length == 2 ? new { mapId = parts[1] } : null
            };
            var response = await request(parts[0], parameters, requestTimeout.Token);
            if (owner is null) Console.WriteLine(response.GetRawText());
            else WriteOwnerResponse(response, presentation, parts[0]);
        }
    }
}
