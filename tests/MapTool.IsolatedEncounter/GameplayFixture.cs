// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Runtime.CompilerServices;
using System.Text.Json;
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;
using ModelContextProtocol.Client;

namespace MapTool.IsolatedEncounter;

internal sealed class GameplayCheckFailure(int line) : Exception($"Synthetic gameplay check failed at line {line}.")
{
    internal int Line { get; } = line;
}

/// <summary>One fixed synthetic trial, shared by the offline pipe test and the supervised writer.</summary>
internal sealed class GameplayFixture(Action<int>? verifyHost = null)
{
    private const string Campaign = "A0000000000000000000000000000001";
    private const string Map = "A0000000000000000000000000000002";
    private const string Actor = "A0000000000000000000000000000003";
    private const string Other = "A0000000000000000000000000000004";
    private const string Effect = "FixtureEffect";
    private const string Value = "veto-retained";
    internal const int Steps = 4;
    private int completed;
    private int prompts;
    private int allow;
    private NativeMutationProposal? lastApproval;
    internal int Approvals { get; private set; }
    internal string Outcome { get; private set; } = "unsent";
    internal NativeMutationOptions Options => new(Campaign, Map, RequestAsync) { FixturePreview = Preview };

    internal static string Phase(int step) => step switch
    {
        1 => "move", 2 => "reset", 3 => "prefix", 4 => "next", _ => throw new InvalidOperationException()
    };

    private static void Check(bool valid, [CallerLineNumber] int line = 0)
    {
        if (!valid) throw new GameplayCheckFailure(line);
    }

    internal static JsonElement Metadata(int step)
    {
        string handler = step switch
        {
            1 or 3 => "onTokenMove", 2 => "none", _ => "onInitiativeChangeRequest,onInitiativeChange"
        };
        string[] effects = step switch
        {
            1 => ["putToken", "putToken:FixtureEffect=veto-retained"], 2 or 3 => ["putToken"], _ => ["updateInitiative"]
        };
        return JsonSerializer.SerializeToElement(new { phase = Phase(step), handler, effects, expectedVeto = step == 1 });
    }

    private JsonElement Preview(NativeMutationProposal proposal)
    {
        int step = completed + 1;
        var scope = proposal.Scope;
        var policy = ServerPolicyDto.Parser.ParseFrom(scope.ServerPolicy);
        Check(scope.CampaignId == Campaign && scope.MapId == Map && scope.CampaignGeneration == 1 &&
            scope.PlayerName == "mvp2e-writer" && scope.PolicyEpoch > 0 && !scope.InitiativePanelButtonsDisabled &&
            !scope.InitiativeMovementLock && policy.UsingAstarPathfinding && Enum.IsDefined(policy.MovementMetric));
        var gameplay = Metadata(step);
        Check(proposal.Gameplay is { } actual && JsonElement.DeepEquals(gameplay, actual));
        if (step == Steps)
        {
            Check(proposal.Operation == "advance_initiative" && proposal.Target == Map);
            var list = InitiativeListDto.Parser.ParseFrom(proposal.Expected);
            Check(list.Current == 0 && list.Round == 1 && !list.HideNpc && list.Tokens.Count == 2 &&
                list.Tokens[0].TokenId == Actor && list.Tokens[0].State == "17" && !list.Tokens[0].Holding &&
                list.Tokens[1].TokenId == Other && list.Tokens[1].State == "11" && !list.Tokens[1].Holding);
            var next = NativeMutationBridge.CreatePreview(proposal with { Gameplay = null });
            return JsonSerializer.SerializeToElement(new { gameplay, before = next.GetProperty("before"), after = next.GetProperty("after") });
        }

        Check(proposal.Operation == "move_token" && proposal.Target == Actor &&
            proposal.Grid is { Size: 50, OffsetX: 0, OffsetY: 0 });
        var before = TokenDto.Parser.ParseFrom(proposal.Expected);
        Check(before.Id == Actor && before.X == (step == 2 ? 200 : 0) && before.Y == 0 &&
            before.Layer == "TOKEN" && before.IsVisible && before.SnapToGrid && before.SnapToScale &&
            before.Width == 50 && before.Height == 50 && before.MacroProperties.Count == 0 &&
            before.Properties["fixturemarker"] == "preserve Synthetic first");
        if (step == 1) Check(before.LastPath is null && before.Properties.Count == 1);
        else Check(before.Equals(TokenDto.Parser.ParseFrom(lastApproval!.Proposed)) && before.Properties[Effect] == Value);
        int end = step switch { 1 => 4, 2 => 0, _ => 2 };
        var expected = before.Clone();
        expected.X = end * 50;
        expected.LastX = expected.LastY = 0;
        expected.LastPath = null;
        if (step == 1) expected.Properties.Add(Effect, Value);
        if (step != 2)
        {
            var path = new PathDto();
            for (int x = 0; x <= end; x++) path.Cells.Add(new IntPointDto { X = x });
            path.Waypoints.Add(path.Cells[0]);
            path.Waypoints.Add(path.Cells[^1]);
            expected.LastPath = path;
        }
        Check(expected.Equals(TokenDto.Parser.ParseFrom(proposal.Proposed)));
        return JsonSerializer.SerializeToElement(new
        {
            gameplay, before = new { cellX = before.X / 50, cellY = 0 }, after = new { cellX = end, cellY = 0 },
            history = expected.LastPath?.Cells.Select(point => new { cellX = point.X, cellY = point.Y }).ToArray()
        });
    }

    private Task<bool> RequestAsync(NativeMutationProposal proposal, CancellationToken token)
    {
        Interlocked.Increment(ref prompts);
        token.ThrowIfCancellationRequested();
        Preview(proposal);
        if (Interlocked.Exchange(ref allow, 0) != completed + 1) return Task.FromResult(false);
        Check(Approvals == completed && proposal.ExpiresAtEpochMillis > DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        verifyHost?.Invoke(completed + 1);
        lastApproval = proposal;
        Approvals++;
        Outcome = "uncertain";
        return Task.FromResult(true);
    }

    private static Dictionary<string, object?> Move(int x) =>
        new() { ["mapId"] = Map, ["tokenId"] = Actor, ["to"] = new { cellX = x, cellY = 0 } };

    private async Task<JsonElement> CallAsync(McpClient client, int step, string expected, CancellationToken token)
    {
        bool next = step == Steps;
        string operation = next ? "advance_initiative" : "move_token";
        var args = next ? new Dictionary<string, object?> { ["mapId"] = Map } : Move(step switch { 1 => 4, 2 => 0, _ => 2 });
        if (expected != "preview") args["previewOnly"] = false;
        int prior = prompts;
        bool approve = expected is "veto_held" or "verified" or "uncertain";
        if (approve) Interlocked.Exchange(ref allow, step);
        var result = await client.CallToolAsync(operation, args, cancellationToken: token);
        Check(prompts == prior + (approve || expected == "denied" ? 1 : 0) && allow == 0);
        var data = result.StructuredContent!.Value;
        var disposition = data.GetProperty("outcome").GetString();
        Check((result.IsError == true) == (expected is not ("preview" or "verified")) &&
            data.GetProperty("operation").GetString() == operation && data.GetProperty("mapId").GetString() == Map &&
            data.GetProperty("target").GetString() == (next ? Map : Actor));
        if (approve && disposition is "unsent" or "veto_held" or "verified" or "uncertain") Outcome = disposition;
        Check(disposition == (expected is "denied" or "stale" ? "unsent" : expected));
        Check(data.GetProperty("reason").GetString() == (expected switch
        {
            "preview" => "preview_only", "uncertain" => "verification_mismatch", _ => expected
        }));
        var summary = data.GetProperty("summary");
        if (expected == "stale") Check(summary.ValueKind == JsonValueKind.Null);
        else Check(JsonElement.DeepEquals(Metadata(step), summary.GetProperty("gameplay")));
        return summary;
    }

    internal async Task PrechecksAsync(McpClient client, CancellationToken token)
    {
        await VerifyStateAsync(client, 0, token);
        var forged = Move(4);
        forged["gameplay"] = Metadata(1);
        forged["previewOnly"] = false;
        Check((await client.CallToolAsync("move_token", forged, cancellationToken: token)).IsError == true && prompts == 0);
        await CallAsync(client, 1, "denied", token);
        Check(Approvals == 0 && prompts == 1);
        await VerifyStateAsync(client, 0, token);
    }

    internal async Task CheckMismatchAsync(McpClient client, CancellationToken token)
    {
        await CallAsync(client, 1, "uncertain", token);
        var next = await client.CallToolAsync("advance_initiative", new Dictionary<string, object?>
            { ["mapId"] = Map, ["previewOnly"] = false }, cancellationToken: token);
        Check(next.IsError == true && next.StructuredContent is not null);
        var blocked = next.StructuredContent!.Value;
        Check(blocked.GetProperty("reason").GetString() == "authorization_unavailable" &&
            blocked.GetProperty("outcome").GetString() == "unsent" &&
            blocked.GetProperty("operation").GetString() == "advance_initiative" &&
            blocked.GetProperty("mapId").GetString() == Map &&
            blocked.GetProperty("target").GetString() == Map &&
            !blocked.GetProperty("activityCursorReset").GetBoolean());
        Check(next.Content.OfType<ModelContextProtocol.Protocol.TextContentBlock>()
            .Any(block => block.Text.Contains("authorization", StringComparison.Ordinal)));
        Check(Approvals == 1 && prompts == 2);
    }

    internal async Task<string> ExecuteStepAsync(McpClient client, int step, CancellationToken token)
    {
        Outcome = "unsent";
        Check(step == completed + 1);
        var preview = await CallAsync(client, step, "preview", token);
        if (step is 1 or 3)
        {
            int end = step == 1 ? 4 : 2;
            var args = Move(end);
            args["includeDetails"] = true;
            var route = await client.CallToolAsync("preview_movement_path", args, cancellationToken: token);
            var path = route.StructuredContent!.Value;
            Check(route.IsError != true && path.GetProperty("status").GetString() == "success" &&
                path.GetProperty("stepCount").GetInt32() == end && path.GetProperty("distance").GetDouble() == end * 5 &&
                path.GetProperty("detailsStatus").GetString() == "available" &&
                JsonElement.DeepEquals(path.GetProperty("cells"), preview.GetProperty("history")));
        }
        await VerifyStateAsync(client, completed, token);
        string outcome = step == 1 ? "veto_held" : "verified";
        var summary = await CallAsync(client, step, outcome, token);
        Check(JsonElement.DeepEquals(preview, summary) && Approvals == step);
        completed = step;
        if (step == 1)
        {
            await CallAsync(client, Steps, "stale", token);
            await CallAsync(client, 3, "stale", token);
            await CallAsync(client, 2, "denied", token);
        }
        if (step == 2) await CallAsync(client, Steps, "stale", token);
        await VerifyStateAsync(client, step, token);
        return outcome;
    }

    internal async Task VerifyStateAsync(McpClient client, int step, CancellationToken token)
    {
        Check(Approvals == step && completed == step);
        var encounter = await client.CallToolAsync("get_encounter", new Dictionary<string, object?> { ["mapId"] = Map },
            cancellationToken: token);
        var list = encounter.StructuredContent!.Value;
        var entries = list.GetProperty("entries");
        Check(encounter.IsError != true && list.GetProperty("campaignId").GetString() == Campaign &&
            list.GetProperty("mapId").GetString() == Map && list.GetProperty("round").GetInt32() == 1 &&
            list.GetProperty("current").GetInt32() == (step == Steps ? 1 : 0) && entries.GetArrayLength() == 2 &&
            entries[0].GetProperty("tokenId").GetString() == Actor && entries[1].GetProperty("tokenId").GetString() == Other);
        var actor = await client.CallToolAsync("get_token", new Dictionary<string, object?>
            { ["mapId"] = Map, ["tokenId"] = Actor, ["properties"] = new[] { Effect } }, cancellationToken: token);
        var details = actor.StructuredContent!.Value;
        Check(actor.IsError != true && details.GetProperty("tokenId").GetString() == Actor &&
            details.GetProperty("x").GetInt32() == (step switch { 1 => 200, 3 or 4 => 100, _ => 0 }) &&
            details.GetProperty("y").GetInt32() == 0);
        var properties = details.GetProperty("properties");
        Check(step == 0 ? !properties.EnumerateObject().Any() &&
            details.GetProperty("missingProperties")[0].GetString() == Effect : properties.GetProperty(Effect).GetString() == Value);
    }
}
