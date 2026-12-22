// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using ModelContextProtocol;
using ModelContextProtocol.Protocol;
using ModelContextProtocol.Server;

namespace MapTool.ConsoleApp;

/// <summary>Read-only MCP access to the independent native session.</summary>
public static class NativeMcpServer
{
    private static readonly JsonElement NoArguments = JsonSerializer.SerializeToElement(new
    {
        type = "object", properties = new { }, additionalProperties = false
    });

    private static readonly JsonElement EncounterArguments = JsonSerializer.SerializeToElement(new
    {
        type = "object",
        properties = new { mapId = new { type = "string", minLength = 1 } },
        required = new[] { "mapId" }, additionalProperties = false
    });

    internal static async Task<int> RunConsoleAsync(string[] args)
    {
        // Only native target options are accepted. No credentials are read from command arguments.
        int nativeTimeoutSeconds = 60;
        for (int i = 0; i < args.Length; i += 2)
        {
            if (i + 1 >= args.Length || args[i] is not ("--host" or "--port" or "--username" or "--timeout") ||
                string.IsNullOrWhiteSpace(args[i + 1]) || args[i + 1].Any(char.IsControl))
            {
                Console.Error.WriteLine("Invalid MCP target options. Use --host, --port, --username or --timeout.");
                return 2;
            }
            if (args[i] == "--timeout" && (!int.TryParse(args[i + 1], out nativeTimeoutSeconds) ||
                nativeTimeoutSeconds is < 1 or > 600))
            {
                Console.Error.WriteLine("MCP native timeout must be between 1 and 600 seconds.");
                return 2;
            }
        }

        using var cancellation = new CancellationTokenSource();
        ConsoleCancelEventHandler handler = (_, e) => { e.Cancel = true; cancellation.Cancel(); };
        Console.CancelKeyPress += handler;
        try
        {
            await RunAsync(Console.OpenStandardInput(), Console.OpenStandardOutput(), () =>
            {
                var start = NativeConsole.CreateStartInfo(args, out _);
                return start is not null ? new NativeAdapterProcess(start) :
                    throw new InvalidOperationException("Native runtime unavailable.");
            }, cancellation.Token, TimeSpan.FromSeconds(nativeTimeoutSeconds + 60));
            return 0;
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { return 0; }
        catch (Exception)
        {
            Console.Error.WriteLine("MCP server failed.");
            return 1;
        }
        finally { Console.CancelKeyPress -= handler; }
    }

    public static async Task RunAsync(Stream input, Stream output, Func<NativeAdapterProcess> startAdapter,
        CancellationToken cancellationToken = default, TimeSpan? readinessTimeout = null)
    {
        var readyWithin = readinessTimeout ?? TimeSpan.FromMinutes(2);
        if (readyWithin <= TimeSpan.Zero || readyWithin > TimeSpan.FromMinutes(11))
            throw new ArgumentOutOfRangeException(nameof(readinessTimeout));
        using var sessionEnded = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        Task? readinessMonitor = null;
        int readinessExpired = 0;

        async Task MonitorReadinessAsync(NativeAdapterProcess native)
        {
            try { await native.Ready.WaitAsync(readyWithin, sessionEnded.Token); }
            catch (TimeoutException)
            {
                // The child may be stuck before its own initialization timeout starts.
                // Retire the session immediately; the existing disposal path closes or kills it.
                Interlocked.Exchange(ref readinessExpired, 1);
                await native.DisposeAsync();
            }
            catch (OperationCanceledException) when (sessionEnded.IsCancellationRequested) { }
            catch (Exception) { /* A terminal native failure is reported as unavailable. */ }
        }

        // MCP initialization and tool discovery do not start Java or wait for a campaign.
        // A failed session stays unavailable for the lifetime of this MCP connection.
        var adapter = new Lazy<NativeAdapterProcess?>(() =>
        {
            try
            {
                var native = startAdapter();
                readinessMonitor = MonitorReadinessAsync(native);
                return native;
            }
            catch (Exception) { return null; }
        });
        NativeAdapterProcess? GetAdapter()
        {
            var native = adapter.Value;
            return Volatile.Read(ref readinessExpired) == 0 ? native : null;
        }
        var options = new McpServerOptions
        {
            ServerInfo = new Implementation { Name = "MapTool", Version = "1.0.0" },
            Capabilities = new ServerCapabilities { Tools = new ToolsCapability() },
            Handlers = new McpServerHandlers
            {
                ListToolsHandler = (_, _) => ValueTask.FromResult(new ListToolsResult
                {
                    Tools =
                    [
                        DescribeTool("get_status", "Read the configured GM session and campaign synchronization status. The first valid tool call starts the GM connection. Poll get_status while state is Connecting.", NoArguments),
                        DescribeTool("list_maps", "List maps within the native GM session, including their identifiers and metadata. Use these identifiers as mapId in get_encounter.", NoArguments),
                        DescribeTool("get_encounter", "Read initiative for an explicitly identified map in the GM session. Obtain mapId from list_maps. The current field is a zero-based index or -1 for no current turn.", EncounterArguments)
                    ]
                }),
                CallToolHandler = (context, cancellation) => CallAsync(GetAdapter, context.Params, cancellation)
            }
        };

        try
        {
            await using var server = McpServer.Create(new StreamServerTransport(input, output, "MapTool"), options);
            await server.RunAsync(cancellationToken);
        }
        finally
        {
            sessionEnded.Cancel();
            if (adapter.IsValueCreated && adapter.Value is { } native)
            {
                // Wait for the monitor before disposing so cleanup has a single owner.
                if (readinessMonitor is not null) await readinessMonitor;
                if (Volatile.Read(ref readinessExpired) == 0) await native.DisposeAsync();
            }
        }
    }

    private static Tool DescribeTool(string name, string description, JsonElement inputSchema) => new()
    {
        Name = name,
        Description = description,
        InputSchema = inputSchema,
        Annotations = new ToolAnnotations { ReadOnlyHint = true, DestructiveHint = false, OpenWorldHint = false, IdempotentHint = true }
    };

    private static async ValueTask<CallToolResult> CallAsync(Func<NativeAdapterProcess?> getAdapter,
        CallToolRequestParams? request, CancellationToken cancellationToken)
    {
        var arguments = request?.Arguments;
        var name = request?.Name;
        object? parameters = null;
        string operation;
        switch (name)
        {
            case "get_status":
            case "list_maps":
                if (arguments is { Count: > 0 }) return Error("This tool takes no arguments.");
                operation = name == "get_status" ? "get_observer_status" : "list_maps";
                break;
            case "get_encounter":
                if (arguments is null || arguments.Count != 1 ||
                    !arguments.TryGetValue("mapId", out var mapId) || mapId.ValueKind != JsonValueKind.String ||
                    string.IsNullOrWhiteSpace(mapId.GetString()))
                    return Error("A non-empty mapId string is required, with no additional arguments.");
                operation = "get_encounter";
                parameters = new { mapId = mapId.GetString() };
                break;
            default:
                throw new McpProtocolException("Unknown tool.", McpErrorCode.InvalidParams);
        }

        cancellationToken.ThrowIfCancellationRequested();
        var native = getAdapter();
        if (native is null || native.Completion.IsCompleted || native.Ready.IsFaulted)
            return Unavailable(name, "Disconnected");
        if (!native.Ready.IsCompletedSuccessfully)
            return Unavailable(name, "Connecting");

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(30));
        try
        {
            var response = await native.RequestAsync(operation, parameters, timeout.Token);
            if (!response.GetProperty("success").GetBoolean())
            {
                // The native error message may contain internal information. Expose only fixed errors.
                var errorCode = response.GetProperty("error").GetProperty("code").GetString();
                return Error(errorCode == "state_unavailable" ? "Native campaign state is unavailable." :
                    "Invalid map identifier or native request rejected.");
            }

            var result = response.GetProperty("result");
            if (name == "list_maps" && result.ValueKind == JsonValueKind.Array)
                result = JsonSerializer.SerializeToElement(new { maps = result });
            else if (name == "list_maps" || result.ValueKind != JsonValueKind.Object)
                return Error("Native runtime returned an unexpected result.");
            return Success(result);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) { return Error("Native request timed out."); }
        catch (Exception error)
        {
            if (native.Completion.IsCompleted || error is IOException)
                return Unavailable(name, "Disconnected");
            return Error("Native request failed.");
        }
    }

    private static CallToolResult Unavailable(string? name, string state)
    {
        if (name != "get_status") return Error(state == "Connecting" ?
            "Native campaign is connecting." : "Native runtime is unavailable.");

        return Success(JsonSerializer.SerializeToElement(new
        {
            connected = false,
            role = (string?)null,
            state,
            synchronizing = false,
            passiveRuntimeReady = false,
            executionReady = false,
            gameDataStatus = (string?)null,
            campaign = (object?)null
        }));
    }

    private static CallToolResult Success(JsonElement result) => new()
    {
        StructuredContent = result,
        Content = [new TextContentBlock { Text = JsonSerializer.Serialize(result) }]
    };

    private static CallToolResult Error(string message) => new()
    {
        IsError = true,
        Content = [new TextContentBlock { Text = message }]
    };
}
