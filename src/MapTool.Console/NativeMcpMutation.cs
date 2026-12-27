// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Globalization;
using System.Text.Json;
using ModelContextProtocol.Protocol;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static readonly JsonElement AdvanceArguments = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"mapId":{"type":"string","pattern":"^[0-9A-F]{32}$"},
          "previewOnly":{"type":"boolean","default":true}},"required":["mapId"],"additionalProperties":false}
        """);

    private static readonly JsonElement MoveArguments = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"mapId":{"type":"string","pattern":"^[0-9A-F]{32}$"},
          "tokenId":{"type":"string","pattern":"^[0-9A-F]{32}$"},
          "to":{"type":"object","properties":{"cellX":{"type":"integer","minimum":-2048,"maximum":2048},
          "cellY":{"type":"integer","minimum":-2048,"maximum":2048}},"required":["cellX","cellY"],"additionalProperties":false},
          "previewOnly":{"type":"boolean","default":true}},"required":["mapId","tokenId","to"],"additionalProperties":false}
        """);

    private static readonly Tool[] MutationTools =
    [
        DescribeMutation("advance_initiative", "Initiative | Advance", "Preview native Next on the authorized vanilla map. Set previewOnly=false to request individual human approval for a fresh proposal. Do not retry an uncertain outcome.", AdvanceArguments),
        DescribeMutation("move_token", "Tokens | Move", "Preview native movement of one token to square-grid cell coordinates cellX and cellY. Set previewOnly=false to request individual human approval for a fresh proposal. Does not establish rules legality.", MoveArguments)
    ];

    private static Tool DescribeMutation(string name, string title, string description, JsonElement schema) => new()
    {
        Name = name,
        Title = title,
        Description = description,
        InputSchema = schema,
        Annotations = new ToolAnnotations { ReadOnlyHint = false, DestructiveHint = true, OpenWorldHint = false, IdempotentHint = false }
    };

    private static bool IsMutationId(string? value) => value is { Length: 32 } &&
        value.All(c => c is >= '0' and <= '9' or >= 'A' and <= 'F');

    // Opt-in is a launch-time attestation of a known vanilla, single-writer map, not
    // permission to write. An entirely separate owner interaction approves each proposal.
    internal static bool TryReadMcpLaunchOptions(string[] args, out string[] targetArgs,
        out int nativeTimeoutSeconds, out string? campaignId, out string? mapId, out string? error)
    {
        nativeTimeoutSeconds = 60;
        campaignId = null;
        mapId = null;
        targetArgs = [];
        error = "Invalid MCP target options. Use --host, --port, --username or --timeout.";
        var nativeArgs = new List<string>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        bool duplicate = false;
        string? host = null, port = null, username = null;
        for (int i = 0; i < args.Length; i += 2)
        {
            string flag = args[i];
            if (i + 1 >= args.Length || flag is not ("--host" or "--port" or "--username" or "--timeout" or "--vanilla-single-writer") ||
                string.IsNullOrWhiteSpace(args[i + 1]) || args[i + 1].Any(char.IsControl)) return false;
            string value = args[i + 1];
            duplicate |= !seen.Add(flag);
            switch (flag)
            {
                case "--host": host = value; break;
                case "--port": port = value; break;
                case "--username": username = value; break;
                case "--timeout":
                    if (!int.TryParse(value, out nativeTimeoutSeconds) || nativeTimeoutSeconds is < 1 or > 600)
                    {
                        error = "MCP native timeout must be between 1 and 600 seconds.";
                        return false;
                    }
                    break;
                case "--vanilla-single-writer":
                    var scope = value.Split('/');
                    if (scope.Length != 2 || !IsMutationId(scope[0]) || !IsMutationId(scope[1]))
                    {
                        error = "Use --vanilla-single-writer CAMPAIGNID/MAPID, with two 32-character uppercase hexadecimal IDs.";
                        return false;
                    }
                    campaignId = scope[0];
                    mapId = scope[1];
                    continue;
            }
            nativeArgs.Add(flag);
            nativeArgs.Add(value);
        }
        if (campaignId is not null && (duplicate || host != "127.0.0.1" ||
            !int.TryParse(port, NumberStyles.None, CultureInfo.InvariantCulture, out int portNumber) ||
            portNumber is < 1 or > 65535 || string.IsNullOrWhiteSpace(username) || username.StartsWith("--", StringComparison.Ordinal)))
        {
            error = "MCP mutation mode requires explicit --host 127.0.0.1, --port and --username, with no repeated options.";
            return false;
        }
        targetArgs = nativeArgs.ToArray();
        error = null;
        return true;
    }

    private static bool TryReadMutationRequest(CallToolRequestParams? call, NativeMutationOptions options,
        out NativeMutationRequest? request)
    {
        request = null;
        var args = call?.Arguments;
        bool move = call?.Name == "move_token";
        if (args is null || args.Keys.Any(key => key is not ("mapId" or "previewOnly") &&
                (!move || key is not ("tokenId" or "to"))) ||
            !args.TryGetValue("mapId", out var map) || map.ValueKind != JsonValueKind.String ||
            !IsMutationId(map.GetString()) || map.GetString() != options.MapId) return false;
        bool previewOnly = true;
        if (args.TryGetValue("previewOnly", out var previewValue))
        {
            if (previewValue.ValueKind is not (JsonValueKind.True or JsonValueKind.False)) return false;
            previewOnly = previewValue.GetBoolean();
        }
        if (move)
        {
            if (!args.TryGetValue("tokenId", out var token) || token.ValueKind != JsonValueKind.String ||
                !IsMutationId(token.GetString()) || !args.TryGetValue("to", out var to) ||
                !ValidPathCell(to, PathEndpointLimit)) return false;
            var (x, y) = ReadPathCell(to, PathEndpointLimit);
            request = new("move_token", options.MapId, token.GetString(), x, y, previewOnly);
        }
        else
            request = new("advance_initiative", options.MapId, null, null, null, previewOnly);
        return true;
    }

    private static async ValueTask<CallToolResult> CallMutationAsync(Func<NativeAdapterProcess?> getAdapter,
        Func<NativeAdapterProcess, NativeMutationBridge> bridge, NativeMutationOptions options, CallToolRequestParams? call,
        CancellationToken sessionCancellation, CancellationToken callerCancellation)
    {
        if (!TryReadMutationRequest(call, options, out var request))
            return Error("Use the authorized mapId, documented token and destination cell coordinates (when moving), and optional previewOnly boolean.");
        using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(sessionCancellation, callerCancellation);
        cancellation.Token.ThrowIfCancellationRequested();
        var native = getAdapter();
        if (native is null || native.Completion.IsCompleted || native.Ready.IsFaulted)
            return Unavailable(call!.Name, "Disconnected");
        if (!native.Ready.IsCompletedSuccessfully)
            return Unavailable(call!.Name, "Connecting");

        NativeMutationBridge coordinator;
        try { coordinator = bridge(native); }
        catch (Exception)
        {
            var blocked = NativeMutationBridge.Project(request!, "unsent", "authorization_unavailable", false);
            return new CallToolResult
            {
                IsError = true,
                StructuredContent = blocked,
                Content = [new TextContentBlock { Text = "Native mutation authorization is unavailable." }]
            };
        }

        JsonElement result;
        bool isError;
        try
        {
            // Do not impose a caller-side response timeout. The bridge retains the actual
            // disposition after possible dispatch even when this MCP call is cancelled.
            result = await coordinator.ExecuteAsync(request!, cancellation.Token);
            var outcome = ReadString(result.GetProperty("outcome"));
            if (outcome is not ("preview" or "verified" or "unsent" or "uncertain") &&
                !(outcome == "veto_held" && options.FixturePreview is not null))
                throw new JsonException("Unexpected native mutation outcome.");
            isError = outcome is "unsent" or "uncertain" or "veto_held";
        }
        catch (Exception)
        {
            // The bridge normally classifies errors. If its contract fails, retire it and
            // report conservative uncertainty for an execution request.
            coordinator.Dispose();
            result = JsonSerializer.SerializeToElement(new
            {
                outcome = request!.PreviewOnly ? "unsent" : "uncertain",
                operation = request.Operation, mapId = request.MapId,
                target = request.TokenId ?? request.MapId, activityCursorReset = false,
                reason = "mutation_bridge_failure", summary = "Mutation result unavailable. Review authoritative state before proceeding."
            });
            isError = true;
        }
        return new CallToolResult
        {
            IsError = isError,
            StructuredContent = result,
            Content = [new TextContentBlock { Text = JsonSerializer.Serialize(result) }]
        };
    }
}
