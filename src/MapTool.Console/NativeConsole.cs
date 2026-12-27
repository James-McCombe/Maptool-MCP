// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal static class NativeConsole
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
        if (!Directory.Exists(classes) || !Directory.Exists(app) || !File.Exists(jar) ||
            !File.Exists(Path.Combine(javaHome, "bin", "java.exe")))
        {
            error = "Build the native adapter and configure MAPTOOL_JAVA_HOME, MAPTOOL_APP and MAPTOOL_REPO.";
            return null;
        }
        var password = credential is null ? Environment.GetEnvironmentVariable(NativeHostCredential.Variable) : credential.Password;
        if (string.IsNullOrEmpty(password))
        {
            error = "MAPTOOL_GM_PASSWORD is required.";
            return null;
        }
        var data = Path.Combine(build, "session-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(data);
        var start = new ProcessStartInfo(Path.Combine(javaHome, "bin", "java.exe"));
        var classpath = string.Join(Path.PathSeparator, new[] { classes, jar }.Concat(
            Directory.EnumerateFiles(app, "*.jar").Where(p => Path.GetFileName(p) != "MapTool.jar")));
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
            Console.WriteLine("Commands: get_status, get_campaign_info, get_runtime_info, list_maps, list_tokens <mapId>, get_token <mapId> <tokenId>, get_initiative <mapId>, get_current_map, set_current_map <mapId>, get_selected_tokens, select_tokens <mapId> [tokenIds...], clear_selection, list_macros <all|context|campaign|gm|token|library>, inspect_macro, list_add_on_libraries, get_add_on_archive <namespace> <assetKey>, cancel_add_on_archive <namespace> <assetKey>, inspect_add_on_script <namespace> <assetKey> <path>, shutdown");
            while (!cancellation.IsCancellationRequested)
            {
                var input = Task.Run(Console.ReadLine).WaitAsync(cancellation.Token);
                if (await Task.WhenAny(input, adapter.Completion) == adapter.Completion)
                    throw new IOException("Native runtime terminated unexpectedly.");
                var line = await input;
                if (line is null || line.Trim() == "shutdown") break;
                var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
                if (parts.Length == 0) continue;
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
                    using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token);
                    timeout.CancelAfter(TimeSpan.FromSeconds(30));
                    var inspected = await adapter.InspectMacroAsync(parts[1], index,
                        parts.Length == indexPosition + 2 ? parts[indexPosition + 1] : "",
                        token ? parts[2] : null, token ? parts[3] : null, timeout.Token);
                    Console.WriteLine(inspected.GetRawText());
                    continue;
                }
                var expected = parts[0] switch
                {
                    "get_status" or "get_campaign_info" or "get_runtime_info" or "list_maps" or "get_current_map" or "get_selected_tokens" or "clear_selection" or "list_add_on_libraries" => 1,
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
                using var requestTimeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token);
                requestTimeout.CancelAfter(TimeSpan.FromSeconds(30));
                var response = parts[0] switch
                {
                    "list_macros" => await adapter.ListMacrosAsync(parts[1], requestTimeout.Token),
                    "get_add_on_archive" => await adapter.GetAddOnArchiveAsync(parts[1], parts[2], requestTimeout.Token),
                    "cancel_add_on_archive" => await adapter.CancelAddOnArchiveAsync(parts[1], parts[2], requestTimeout.Token),
                    "inspect_add_on_script" => await adapter.InspectAddOnScriptAsync(parts[1], parts[2],
                        line.Split(' ', 4, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)[3],
                        requestTimeout.Token),
                    _ => await adapter.RequestAsync(parts[0],
                    parts[0] == "select_tokens" ? new { mapId = parts[1], tokenIds = parts.Skip(2).ToArray() } :
                    parts.Length == 3 ? new { mapId = parts[1], tokenId = parts[2] } :
                    parts.Length == 2 ? new { mapId = parts[1] } : null, requestTimeout.Token)
                };
                Console.WriteLine(response.GetRawText());
            }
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
}
