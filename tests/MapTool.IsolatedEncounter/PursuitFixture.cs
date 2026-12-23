// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;
using ModelContextProtocol.Client;

namespace MapTool.IsolatedEncounter;

internal static partial class Program
{
    /// <summary>Policy and approval for the disposable five-actor chase only.</summary>
    private sealed class PursuitFixture(Action<int> verifyHost, bool framework = false, bool combined = false, bool linked = false,
        RestrictedEvidence? restricted = null)
    {
        private const int Hero = 1;
        private const int Units = 5;
        private static readonly int[] MovementBudgets = [40, 25, 25, 25, 25];
        private static readonly string[] Names = ["Fast pursuer", "Lead hero", "Pursuer 2", "Pursuer 3", "Pursuer 4"];
        private static readonly Cell[] StartingCells = [new(14, 5), new(20, 15), new(14, 23), new(3, 16), new(2, 18)];
        private readonly Cell[] positions = (Cell[])StartingCells.Clone();
        private readonly TokenDto?[] priorTokens = new TokenDto?[Actors.Length];
        private readonly HashSet<Guid> proposals = [];
        private Guid? session;
        private int completed;
        private int expectedStep;
        private int failureLine;
        private int denials;
        private bool deny;
        private MovementPlan? expectedMove;
        private TokenDto? approvedRestrictedMove;

        public int Approvals { get; private set; }
        public bool IsFramework => framework;
        public bool IsCombined => combined;
        public bool IsLinked => linked;
        public bool IsRestricted => restricted is not null;
        public int OperationCount => IsRestricted ? RestrictedEvidence.Operations : linked ? 2 : Steps;
        public bool PostDenialVerified { get; private set; }
        public object? LastMovement { get; private set; }
        public JsonElement? LastGameplay { get; private set; }
        public NativeMutationOptions Options => framework
            ? new(CampaignId, MapId, RequestAsync) { FixturePreview = Preview }
            : new(CampaignId, MapId, RequestAsync);

        public async Task GrantRestrictedInitializationAsync(CancellationToken token)
        {
            if (restricted is null) return;
            await CheckRestrictedOwnerPathAsync(false, token);
            restricted.GrantInitialization();
        }
        public void ConfirmRestrictedInitialization() => restricted?.ConfirmInitialization();
        public void RetireRestricted() => restricted?.Retire();
        public Task WaitForRestrictedInitializationAsync(CancellationToken cancellationToken) =>
            restricted?.Confirmation.WaitAsync(cancellationToken) ?? Task.CompletedTask;

        private JsonElement Metadata(int number)
        {
            if (restricted is not null) return restricted.ExpectedFor(number);
            bool move = number % 2 == 1;
            int turns = number / 2;
            string actor = Actors[turns % Actors.Length];
            string[] effects = move ? ["putToken"] : linked
                ? [$"setProperty:{MapId}:{actor}:FixtureCounter=ready", $"setState:{MapId}:{actor}:FixtureAlert=true",
                    $"setProperty:{MasterMapId}:{MasterId}:FixtureCounter=ready", $"setState:{CopyMapId}:{CopyId}:FixtureAlert=false",
                    "updateInitiative"] :
                [turns <= Actors.Length ? $"setProperty:{actor}:FixtureCounter=ready" : $"setState:{actor}:FixtureAlert=true", "updateInitiative"];
            return JsonSerializer.SerializeToElement(new
            {
                phase = move ? "move" : "next",
                handler = move ? "onTokenMove" : "onInitiativeChangeRequest,onInitiativeChange",
                effects, expectedVeto = false
            });
        }

        private JsonElement Preview(NativeMutationProposal proposal)
        {
            Require(proposal.Gameplay is not null && ValidGameplay(proposal.Gameplay.Value, completed + 1));
            if (restricted is not null && completed + 1 is 3 or 13)
                Require(restricted.MatchesExposure(completed + 1, TokenDto.Parser.ParseFrom(proposal.Expected).ExposedAreaGuid,
                    TokenDto.Parser.ParseFrom(proposal.Proposed).ExposedAreaGuid));
            var gameplay = proposal.Gameplay.Value;
            var summary = NativeMutationBridge.CreatePreview(proposal with { Gameplay = null });
            var fields = summary.EnumerateObject().ToDictionary(field => field.Name, field => field.Value);
            fields.Add("gameplay", gameplay);
            return JsonSerializer.SerializeToElement(fields);
        }

        private bool ValidGameplay(JsonElement gameplay, int number) => restricted is not null
            ? restricted.Authorizes(gameplay, number) : JsonElement.DeepEquals(gameplay, Metadata(number));

        private readonly record struct Cell(int X, int Y)
        {
            public bool Adjacent(Cell other) => Math.Max(Math.Abs(X - other.X), Math.Abs(Y - other.Y)) == 1;
            public object Summary => new { cellX = X, cellY = Y };
        }

        private sealed record Route(Cell[] Cells, int Cost);
        private sealed record Candidate(Cell Destination, Route? Route);
        private sealed record MovementPlan(int Actor, int Budget, Cell Target, int TargetCost, Route Actual,
            Candidate[] Candidates);

        private static Cell ReadCell(JsonElement value) => new(Int(value, "cellX"), Int(value, "cellY"));
        private static Cell ReadPosition(JsonElement value) => new(Int(value, "x"), Int(value, "y"));

        private static bool ValidCell(Cell cell) => cell is { X: >= -2 and <= 32, Y: >= -2 and <= 30 };

        // This fixture has no terrain modifiers and uses the alternating diagonal metric.
        // The native preview remains authoritative for the cost of the selected endpoint.
        private static int[] PrefixCosts(IReadOnlyList<Cell> cells)
        {
            Require(cells.Count > 0 && cells.All(ValidCell) && cells.Distinct().Count() == cells.Count);
            var costs = new int[cells.Count];
            int diagonals = 0;
            for (int i = 1; i < cells.Count; i++)
            {
                var previous = cells[i - 1];
                var current = cells[i];
                Require(previous.Adjacent(current));
                bool diagonal = previous.X != current.X && previous.Y != current.Y;
                if (diagonal) diagonals++;
                costs[i] = costs[i - 1] + Units * (diagonal && diagonals % 2 == 0 ? 2 : 1);
            }
            return costs;
        }

        private static int LastAffordableIndex(Route route, int budget, HashSet<Cell> occupied, Cell? target = null)
        {
            var costs = PrefixCosts(route.Cells);
            Require(route.Cost == costs[^1] && !occupied.Contains(route.Cells[0]));
            int index = 0;
            while (index + 1 < costs.Length && costs[index + 1] <= budget && !occupied.Contains(route.Cells[index + 1]) &&
                !(target is { } pursued && route.Cells[index].Adjacent(pursued)))
                index++;
            return index;
        }

        private static Candidate? BestCandidate(IEnumerable<Candidate> candidates) =>
            candidates.Where(candidate => candidate.Route is not null).OrderBy(candidate => candidate.Route!.Cost)
                .ThenBy(candidate => candidate.Destination.Y).ThenBy(candidate => candidate.Destination.X).FirstOrDefault();

        private static async Task<Route?> RepreviewPrefixAsync(Route candidate, int budget, HashSet<Cell> occupied,
            Cell target, Func<Cell, Task<Route?>> preview)
        {
            // Native A* can choose another route to a shorter endpoint. Retreat if it
            // spends too much, crosses an occupied cell or continues after first adjacency.
            int initial = LastAffordableIndex(candidate, budget, occupied, target);
            for (int index = initial; index > 0; index--)
            {
                var shorter = await preview(candidate.Cells[index]);
                if (shorter is null) continue;
                Require(shorter.Cells.Length > 1 && shorter.Cells[0] == candidate.Cells[0] &&
                    shorter.Cells[^1] == candidate.Cells[index]);
                if (LastAffordableIndex(shorter, budget, occupied, target) == shorter.Cells.Length - 1)
                    return index == initial
                        ? await TrySpendRemainderAsync(candidate, index, shorter, budget, occupied, target, preview)
                        : shorter;
            }
            return null;
        }

        private static async Task<Route> TrySpendRemainderAsync(Route candidate, int index, Route prefix, int budget,
            HashSet<Cell> occupied, Cell target, Func<Cell, Task<Route?>> preview)
        {
            var from = prefix.Cells[^1];
            if (prefix.Cost != budget - Units || from.Adjacent(target) || index + 1 >= candidate.Cells.Length)
                return prefix;
            var costs = PrefixCosts(candidate.Cells);
            if (costs[index] != prefix.Cost || costs[index + 1] - costs[index] != 2 * Units)
                return prefix;
            var next = candidate.Cells[index + 1];
            if (next.X == from.X || next.Y == from.Y) return prefix;

            // Use the remaining five units only for an orthogonal component of the
            // unaffordable diagonal. Prefer the axis farther from the selected goal,
            // breaking ties in favour of X. Future route availability is unknown.
            var goal = candidate.Cells[^1];
            var components = new[]
            {
                (Cell: new Cell(next.X, from.Y), Gap: Math.Abs(goal.X - from.X), NextGap: Math.Abs(goal.X - next.X)),
                (Cell: new Cell(from.X, next.Y), Gap: Math.Abs(goal.Y - from.Y), NextGap: Math.Abs(goal.Y - next.Y))
            };
            foreach (var component in components.OrderByDescending(component => component.Gap))
            {
                if (component.NextGap >= component.Gap || occupied.Contains(component.Cell)) continue;
                var improved = await preview(component.Cell);
                if (improved is null) continue;
                Require(improved.Cells.Length > 1 && improved.Cells[0] == candidate.Cells[0] &&
                    improved.Cells[^1] == component.Cell);
                if (improved.Cost == budget &&
                    LastAffordableIndex(improved, budget, occupied, target) == improved.Cells.Length - 1)
                    return improved;
            }
            return prefix;
        }

        private static async Task SelfChecksAsync()
        {
            // Two diagonals interspersed with a cardinal step cost 5, 5, 10.
            var path = new Route([new(0, 0), new(1, 1), new(2, 1), new(3, 2), new(4, 2)], 25);
            Require(PrefixCosts(path.Cells).SequenceEqual([0, 5, 10, 20, 25]));
            Require(LastAffordableIndex(path, 15, []) == 2);
            Require(LastAffordableIndex(path, 25, [new(2, 1)]) == 1);
            Require(LastAffordableIndex(path, 25, [new(1, 1)]) == 0);
            var tied = new Route([new(0, 0), new(1, 1)], 5);
            Candidate[] choices = [new(new(3, 2), path), new(new(0, -1), null),
                new(new(1, 1), tied), new(new(2, 0), tied), new(new(1, 0), tied)];
            Require(BestCandidate(choices)?.Destination == new Cell(1, 0));
            Require(BestCandidate([new(new(0, -1), null)]) is null);

            // A cheaper direct candidate is clear. Its endpoint re-preview may still
            // travel through an occupied cell, even when that alternate route is affordable.
            var direct = new Route([new(0, 0), new(1, 0), new(2, 0), new(3, 0), new(4, 0)], 20);
            var hero = new Cell(5, 0);
            HashSet<Cell> occupied = [new(1, 1), hero];
            var requests = new List<Cell>();
            Route UnsafeRoute(Cell endpoint)
            {
                var cells = new[] { direct.Cells[0], new Cell(1, 1) }.Concat(direct.Cells.Skip(1).Take(endpoint.X)).ToArray();
                return new(cells, (endpoint.X + 1) * Units);
            }
            Task<Route?> Preview(Cell endpoint)
            {
                requests.Add(endpoint);
                return Task.FromResult<Route?>(endpoint.X == 4 ? UnsafeRoute(endpoint) :
                    new Route(direct.Cells.Take(endpoint.X + 1).ToArray(), endpoint.X * Units));
            }
            var retreated = await RepreviewPrefixAsync(direct, 25, occupied, hero, Preview);
            Require(retreated is not null && retreated.Cells.SequenceEqual(direct.Cells.Take(4)) &&
                requests.SequenceEqual([new Cell(4, 0), new Cell(3, 0)]));
            requests.Clear();
            var noProgress = await RepreviewPrefixAsync(direct, 25, occupied, hero, endpoint =>
            {
                requests.Add(endpoint);
                return Task.FromResult<Route?>(UnsafeRoute(endpoint));
            });
            Require(noProgress is null && requests.SequenceEqual(direct.Cells.Skip(1).Reverse()));
            Require(LastAffordableIndex(direct, 25, [], new Cell(2, 1)) == 1);

            // The second diagonal costs ten. With only five left, try the X component
            // first because it reduces the larger coordinate gap to the selected goal.
            var diagonal = new Route([new(0, 0), new(1, 1), new(2, 1), new(3, 2), new(4, 3), new(5, 3)], 30);
            var diagonalPrefix = new Route(diagonal.Cells.Take(3).ToArray(), 10);
            var goalX = new Cell(3, 1);
            var goalY = new Cell(2, 2);
            var distantHero = new Cell(6, 3);
            var improvedRoute = new Route([new(0, 0), new(1, 1), new(2, 1), goalX], 15);
            requests.Clear();
            var improved = await RepreviewPrefixAsync(diagonal, 15, [distantHero], distantHero, endpoint =>
            {
                requests.Add(endpoint);
                return Task.FromResult<Route?>(endpoint == goalX ? improvedRoute : diagonalPrefix);
            });
            Require(improved is not null && improved.Cells.SequenceEqual(improvedRoute.Cells) &&
                requests.SequenceEqual([diagonalPrefix.Cells[^1], goalX]));

            // If the preferred X route crosses an occupied cell, take the verified Y
            // component when it uses the full budget and remains clear.
            var occupiedXRoute = new Route([new(0, 0), new(1, 0), new(2, 1), goalX], 15);
            var yRoute = new Route([new(0, 0), new(0, 1), new(1, 2), goalY], 15);
            requests.Clear();
            var improvedY = await RepreviewPrefixAsync(diagonal, 15, [distantHero, new(1, 0)], distantHero, endpoint =>
            {
                requests.Add(endpoint);
                return Task.FromResult<Route?>(endpoint == goalX ? occupiedXRoute : endpoint == goalY ? yRoute : diagonalPrefix);
            });
            Require(improvedY is not null && improvedY.Cells.SequenceEqual(yRoute.Cells) &&
                requests.SequenceEqual([diagonalPrefix.Cells[^1], goalX, goalY]));

            // Skip the occupied X component, reject an affordable Y route that crosses
            // a different occupied cell, and retain the original safe prefix.
            requests.Clear();
            var unchanged = await RepreviewPrefixAsync(diagonal, 15, [distantHero, goalX, new(1, 2)], distantHero, endpoint =>
            {
                requests.Add(endpoint);
                return Task.FromResult<Route?>(endpoint == goalY ? yRoute : diagonalPrefix);
            });
            Require(unchanged is not null && unchanged.Cells.SequenceEqual(diagonalPrefix.Cells) &&
                requests.SequenceEqual([diagonalPrefix.Cells[^1], goalY]));

            // The full route reaches its affordable endpoint with no units left, but a
            // new native preview to that endpoint can have a lower cost. Its diagonal
            // cost history differs, so the remainder policy must not extend this route.
            var detour = new Route([new(0, 0), new(1, -1), new(1, 0), new(2, 0),
                new(3, 1), new(4, 2), new(5, 2)], 35);
            var cheaper = new Route([new(0, 0), new(1, 0), new(2, 0)], 10);
            var otherHero = new Cell(6, 2);
            requests.Clear();
            var cheaperPrefix = await RepreviewPrefixAsync(detour, 15, [otherHero], otherHero, endpoint =>
            {
                requests.Add(endpoint);
                Require(endpoint == cheaper.Cells[^1]);
                return Task.FromResult<Route?>(cheaper);
            });
            Require(cheaperPrefix is not null && cheaperPrefix.Cells.SequenceEqual(cheaper.Cells) &&
                requests.SequenceEqual([cheaper.Cells[^1]]));
        }

        public async Task PrechecksAsync(McpClient client, CancellationToken token)
        {
            if (restricted is not null) await CheckRestrictedOwnerPathAsync(true, token);
            await SelfChecksAsync();
            var maps = await QueryAsync(client, "list_maps", null, token);
            VerifyMaps(maps, linked);
            var geometry = await QueryAsync(client, "get_map_geometry", MapArgs(), token);
            var grid = geometry.GetProperty("grid");
            Require(String(geometry, "campaignId") == CampaignId && String(geometry, "mapId") == MapId &&
                String(grid, "type") == "square" && Int(grid, "size") == CellSize && Int(grid, "offsetX") == 0 &&
                Int(grid, "offsetY") == 0 && grid.GetProperty("unitsPerCell").GetDouble() == Units);

            await VerifyStateAsync(client, 0, token);
            foreach (var actor in Actors)
            {
                var macros = await QueryAsync(client, "list_token_macros", TokenArgs(actor), token);
                Require(macros.GetProperty("macros").GetArrayLength() == 0);
            }
            // A route segment crossing each rectangular MBL must report contact, and
            // the central passage between those rectangles must report no contact.
            await VerifySegmentAsync(client, new(14, 5), new(15, 5), true, token);
            await VerifySegmentAsync(client, new(14, 23), new(15, 23), true, token);
            await VerifySegmentAsync(client, new(14, 15), new(25, 15), false, token);

            stage = "rejected_arguments";
            var extra = MapArgs();
            extra["approved"] = true;
            var wrongScope = new Dictionary<string, object?> { ["mapId"] = CampaignId, ["previewOnly"] = false };
            Require((await client.CallToolAsync("advance_initiative", extra, cancellationToken: token)).IsError == true &&
                (await client.CallToolAsync("advance_initiative", wrongScope, cancellationToken: token)).IsError == true);

            stage = "denied_approval";
            if (framework)
            {
                var wrongPhase = MapArgs();
                wrongPhase["previewOnly"] = false;
                await MutationAsync(client, "advance_initiative", wrongPhase, "unsent", MapId, token, execution: true);
                var plan = await PlanAsync(client, 0, token);
                var destination = plan.Actual.Cells[^1];
                var denied = MoveArgs(Actors[0], destination.X, destination.Y);
                Expect(1, plan, denied: true);
                denied["previewOnly"] = false;
                await MutationAsync(client, "move_token", denied, "unsent", Actors[0], token, execution: true);
                if (combined)
                {
                    // A new preview refreshes from the host and checks the retained
                    // registry and zero gameplay writes/callbacks before planning.
                    denied["previewOnly"] = true;
                    var preview = await MutationAsync(client, "move_token", denied, "preview", Actors[0], token);
                    Require(String(preview, "reason") == "preview_only" && preview.GetProperty("activityCursorReset").GetBoolean());
                    VerifyMoveSummary(preview, plan);
                    VerifyGameplaySummary(preview, 1);
                    PostDenialVerified = true;
                }
            }
            else
            {
                Expect(2, null, denied: true);
                var denied = MapArgs();
                denied["previewOnly"] = false;
                await MutationAsync(client, "advance_initiative", denied, "unsent", MapId, token, execution: true);
            }
            ConfirmFinished();
            Require(denials == 1 && Approvals == 0);
            await VerifyStateAsync(client, 0, token);
        }

        private const string MasterMapId = "A0000000000000000000000000000010";
        private const string CopyMapId = "A0000000000000000000000000000011";
        private const string MasterId = "A0000000000000000000000000000012";
        private const string CopyId = "A0000000000000000000000000000013";
        private const string DecoyId = "A0000000000000000000000000000014";

        private static void VerifyMaps(JsonElement result, bool linked)
        {
            var maps = result.GetProperty("maps").EnumerateArray().ToDictionary(map => String(map, "id")!);
            Require(maps.Count == (linked ? 3 : 1) && maps.ContainsKey(MapId) &&
                String(maps[MapId], "name") == "Synthetic pursuit map");
            if (linked)
                Require(maps.ContainsKey(MasterMapId) && maps.ContainsKey(CopyMapId) &&
                    String(maps[MasterMapId], "name") == "Synthetic master map" &&
                    String(maps[CopyMapId], "name") == "Synthetic copy map");
        }

        private async Task VerifyLinkedMapsAsync(McpClient client, int completedOperations, CancellationToken token)
        {
            VerifyMaps(await QueryAsync(client, "list_maps", null, token), true);
            await VerifyMapAsync(MasterMapId, [MasterId]);
            await VerifyMapAsync(CopyMapId, [CopyId, DecoyId]);
            await VerifyTokenAsync(MasterMapId, MasterId, "Synthetic master", 50, 50,
                !IsRestricted && completedOperations == 2 ? "ready" : "prior");
            await VerifyTokenAsync(CopyMapId, CopyId, "Synthetic copy", 100, 50, null);
            await VerifyTokenAsync(CopyMapId, DecoyId, "Synthetic decoy", 200, 50, "decoy");

            async Task VerifyMapAsync(string mapId, string[] expectedTokens)
            {
                var args = new Dictionary<string, object?> { ["mapId"] = mapId };
                var listed = await QueryAsync(client, "list_tokens", args, token);
                Require(String(listed, "mapId") == mapId &&
                    listed.GetProperty("tokens").EnumerateArray().Select(item => String(item, "id"))
                        .Order().SequenceEqual(expectedTokens.Order()));
                var encounter = await QueryAsync(client, "get_encounter", args, token);
                Require(String(encounter, "campaignId") == CampaignId && String(encounter, "mapId") == mapId &&
                    Int(encounter, "round") == 1 && Int(encounter, "current") == -1 &&
                    encounter.GetProperty("entries").GetArrayLength() == 0);
            }

            async Task VerifyTokenAsync(string mapId, string id, string name, int x, int y, string? counter)
            {
                var args = new Dictionary<string, object?> { ["mapId"] = mapId, ["tokenId"] = id,
                    ["properties"] = new[] { "fixturemarker", "FixtureCounter" } };
                var details = await QueryAsync(client, "get_token", args, token);
                Require(String(details, "campaignId") == CampaignId && String(details, "mapId") == mapId &&
                    String(details, "tokenId") == id && String(details, "name") == name &&
                    ReadPosition(details) == new Cell(x, y) && details.GetProperty("visible").GetBoolean() &&
                    String(details, "layer") == "TOKEN");
                var properties = details.GetProperty("properties");
                Require(String(properties, "fixturemarker") == "preserve " + name &&
                    (counter is null ? !properties.TryGetProperty("FixtureCounter", out _) : String(properties, "FixtureCounter") == counter));
                // The existing MCP token details omit native states. Complete native token
                // contents (including FixtureAlert) are validated by the isolated host and writer.
            }
        }

        private static async Task VerifySegmentAsync(McpClient client, Cell from, Cell to, bool blocked, CancellationToken token)
        {
            var segment = await QueryAsync(client, "check_movement_segment", new()
            {
                ["mapId"] = MapId, ["from"] = from.Summary, ["to"] = to.Summary
            }, token);
            Require(String(segment, "status") == "available" && segment.GetProperty("blocked").GetBoolean() == blocked &&
                !segment.GetProperty("vblBlocksMovement").GetBoolean());
            if (blocked)
                Require(segment.GetProperty("maskContacts").EnumerateArray().Any(mask =>
                    String(mask, "type") == "MBL" && mask.GetProperty("blocksMovement").GetBoolean()));
        }

        public async Task VerifyStateAsync(McpClient client, int completedOperations, CancellationToken token)
        {
            Require(completed == completedOperations && Approvals == completedOperations);
            int turns = completedOperations / 2;
            var encounter = await QueryAsync(client, "get_encounter", MapArgs(), token);
            Require(String(encounter, "campaignId") == CampaignId && String(encounter, "mapId") == MapId &&
                Int(encounter, "round") == 2 + turns / Actors.Length && Int(encounter, "current") == turns % Actors.Length);
            var entries = encounter.GetProperty("entries");
            Require(entries.GetArrayLength() == Actors.Length);
            for (int i = 0; i < Actors.Length; i++)
                Require(Int(entries[i], "index") == i && String(entries[i], "tokenId") == Actors[i] &&
                    !entries[i].GetProperty("holding").GetBoolean() && String(entries[i], "state") == (17 - i).ToString(CultureInfo.InvariantCulture));

            var listed = await QueryAsync(client, "list_tokens", MapArgs(), token);
            Require(String(listed, "mapId") == MapId && listed.GetProperty("tokens").GetArrayLength() == Actors.Length);
            var summary = listed.GetProperty("tokens").EnumerateArray().ToDictionary(value => String(value, "id")!);
            for (int actor = 0; actor < Actors.Length; actor++)
            {
                Require(summary.TryGetValue(Actors[actor], out var item));
                Require(String(item, "name") == Names[actor] && String(item, "layer") == "TOKEN" &&
                    item.GetProperty("visible").GetBoolean() && ReadPosition(item) == new Cell(positions[actor].X * CellSize, positions[actor].Y * CellSize));
                var args = TokenArgs(Actors[actor]);
                args["properties"] = IsRestricted ? new[] { "fixturemarker" }.Concat(RestrictedEvidence.Counters).ToArray()
                    : framework ? new[] { "fixturemarker", "FixtureCounter" } : new[] { "fixturemarker" };
                var details = await QueryAsync(client, "get_token", args, token);
                Require(String(details, "campaignId") == CampaignId && String(details, "mapId") == MapId &&
                    String(details, "tokenId") == Actors[actor] && String(details, "name") == Names[actor] &&
                    ReadPosition(details) == ReadPosition(item) && String(details.GetProperty("properties"), "fixturemarker") == "preserve " + Names[actor]);
                if (IsRestricted)
                {
                    bool hasCounters = turns >= (actor == 0 ? Actors.Length : actor);
                    var properties = details.GetProperty("properties");
                    for (int index = 0; index < RestrictedEvidence.Counters.Length; index++)
                    {
                        string name = RestrictedEvidence.Counters[index];
                        Require(hasCounters ? String(properties, name) == RestrictedEvidence.CounterValues[index]
                            : !properties.TryGetProperty(name, out _));
                    }
                }
                else if (framework)
                {
                    bool hasCounter = turns >= (actor == 0 ? Actors.Length : actor);
                    var properties = details.GetProperty("properties");
                    Require(hasCounter ? String(properties, "FixtureCounter") == "ready" : !properties.TryGetProperty("FixtureCounter", out _));
                }
                var footprint = await QueryAsync(client, "get_token_footprint", TokenArgs(Actors[actor]), token);
                var occupied = footprint.GetProperty("occupiedCells");
                Require(String(footprint, "campaignId") == CampaignId && String(footprint, "mapId") == MapId &&
                    String(footprint, "tokenId") == Actors[actor] && String(footprint, "gridType") == "square" &&
                    footprint.GetProperty("snapToGrid").GetBoolean() && footprint.GetProperty("snapToScale").GetBoolean() &&
                    String(occupied, "status") == "available" && Int(occupied, "count") == 1 && !occupied.GetProperty("truncated").GetBoolean());
                var cells = occupied.GetProperty("cells");
                Require(cells.GetArrayLength() == 1 && ReadPosition(cells[0]) == positions[actor]);
                // Use fresh native occupancy when planning, following equality checks against
                // the synthetic initial or last independently approved state.
                positions[actor] = ReadPosition(cells[0]);
            }
            Require(positions.Distinct().Count() == Actors.Length);
            if (linked) await VerifyLinkedMapsAsync(client, completedOperations, token);
        }

        private async Task<Route?> PreviewPathAsync(McpClient client, int actor, Cell destination, CancellationToken token)
        {
            var args = MoveArgs(Actors[actor], destination.X, destination.Y);
            args["includeDetails"] = true;
            var result = await QueryAsync(client, "preview_movement_path", args, token);
            Require(String(result, "campaignId") == CampaignId && String(result, "mapId") == MapId &&
                String(result, "tokenId") == Actors[actor] && ReadCell(result.GetProperty("to")) == destination);
            string? status = String(result, "status");
            if (status == "exhausted") return null;
            // A work limit or timeout, cancellation, stale state or unsupported metric
            // cannot certify either an affordable route or an unreachable candidate.
            Require(status == "success" && String(result, "detailsStatus") == "available" &&
                String(result, "gridMetric") == "ONE_TWO_ONE" && result.GetProperty("unitsPerCell").GetDouble() == Units &&
                String(result, "rounding") == "NONE" && !result.GetProperty("vblBlocksMovement").GetBoolean());
            var cells = result.GetProperty("cells").EnumerateArray().Select(ReadCell).ToArray();
            Require(cells.Length > 0 && cells.Length == Int(result, "stepCount") + 1 &&
                cells[0] == positions[actor] && cells[^1] == destination && ReadCell(result.GetProperty("start")) == positions[actor]);
            int cost = PrefixCosts(cells)[^1];
            Require(result.GetProperty("distance").GetDouble() == cost);
            return new(cells, cost);
        }

        private async Task<MovementPlan> PlanAsync(McpClient client, int turn, CancellationToken token)
        {
            int actor = turn % Actors.Length;
            int budget = MovementBudgets[actor];
            var occupied = positions.Where((_, index) => index != actor).ToHashSet();
            if (actor == Hero)
            {
                Cell expectedOrigin = turn < Actors.Length ? new(20, 15) : new(25, 15);
                Cell target = turn < Actors.Length ? new(25, 15) : new(25, 10);
                Require(positions[Hero] == expectedOrigin && !occupied.Contains(target));
                var route = await PreviewPathAsync(client, actor, target, token);
                Require(route is not null && route.Cost == budget &&
                    LastAffordableIndex(route, budget, occupied) == 5 &&
                    route.Cells.Length == 6);
                return new(actor, budget, target, route.Cost, route, []);
            }

            var hero = positions[Hero];
            Require(!positions[actor].Adjacent(hero));
            var candidates = new List<Candidate>();
            for (int y = hero.Y - 1; y <= hero.Y + 1; y++)
            for (int x = hero.X - 1; x <= hero.X + 1; x++)
            {
                var cell = new Cell(x, y);
                if (cell == hero || occupied.Contains(cell)) continue;
                var route = await PreviewPathAsync(client, actor, cell, token);
                candidates.Add(new(cell, route));
            }
            var selected = BestCandidate(candidates);
            Require(selected?.Route is not null);
            var selectedRoute = selected.Route;
            var shorter = await RepreviewPrefixAsync(selectedRoute, budget, occupied, hero,
                endpoint => PreviewPathAsync(client, actor, endpoint, token));
            // The fixed ten-move trial cannot proceed without a positive, certified move.
            Require(shorter is not null);
            return new(actor, budget, selected.Destination, selectedRoute.Cost, shorter, candidates.ToArray());
        }

        private void Expect(int requestedStep, MovementPlan? move, bool denied = false)
        {
            Require(expectedStep == 0 && failureLine == 0 && (requestedStep % 2 == 1) == (move is not null));
            expectedStep = requestedStep;
            expectedMove = move;
            deny = denied;
        }

        private void ConfirmFinished()
        {
            if (failureLine != 0) throw new CheckFailure(failureLine);
            Require(expectedStep == 0);
        }

        private Task<bool> RequestAsync(NativeMutationProposal proposal, CancellationToken token)
        {
            try
            {
                Require(expectedStep >= 1 && expectedStep <= OperationCount && !token.IsCancellationRequested &&
                    proposal.Id != Guid.Empty && proposal.SessionId != Guid.Empty && proposals.Add(proposal.Id) &&
                    (session is null || session == proposal.SessionId) && (framework
                        ? proposal.Gameplay is { } gameplay && ValidGameplay(gameplay, expectedStep)
                        : proposal.Gameplay is null));
                session = proposal.SessionId;
                var scope = proposal.Scope;
                var policy = ServerPolicyDto.Parser.ParseFrom(scope.ServerPolicy);
                Require(scope.CampaignId == CampaignId && scope.MapId == MapId && scope.CampaignGeneration == 1 &&
                    scope.PlayerName == Writer && scope.PolicyEpoch > 0 && !scope.InitiativePanelButtonsDisabled &&
                    !scope.InitiativeMovementLock && policy.UsingAstarPathfinding && !policy.VblBlocksMove &&
                    policy.MovementMetric == WalkerMetricDto.OneTwoOne &&
                    proposal.ExpiresAtEpochMillis > DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                int turn = (expectedStep - 1) / 2;
                TokenDto? proposedToken = null;
                if (expectedMove is { } plan)
                    proposedToken = VerifyMoveApproval(proposal, turn, plan);
                else
                    VerifyNextApproval(proposal, turn);
                if (!deny)
                {
                    Require(expectedStep == completed + 1 && Approvals == completed);
                    verifyHost(expectedStep);
                    if (IsRestricted) approvedRestrictedMove = proposedToken;
                    else if (proposedToken is not null) priorTokens[turn % Actors.Length] = proposedToken;
                    if (framework && !IsRestricted && proposedToken is null)
                    {
                        int incoming = (turn + 1) % Actors.Length;
                        if (priorTokens[incoming] is { } prior)
                        {
                            if (turn < Actors.Length) prior.Properties.Add("FixtureCounter", "ready");
                            else prior.State.Add("FixtureAlert", new TokenDto.Types.State { BoolValue = true });
                        }
                    }
                    Approvals++;
                }
                else
                {
                    Require(completed == 0 && Approvals == 0 && denials == 0);
                    denials++;
                }
                expectedStep = 0;
                expectedMove = null;
                return Task.FromResult(!deny);
            }
            catch (Exception failure)
            {
                failureLine = failure is CheckFailure check ? check.Line : -1;
                expectedStep = 0;
                expectedMove = null;
                return Task.FromResult(false);
            }
        }

        private async Task CheckRestrictedOwnerPathAsync(bool registered, CancellationToken token)
        {
            Require(restricted is not null && restricted.Ready == registered);
            var id = Guid.NewGuid();
            var scope = new NativeMutationScope(CampaignId, 1, MapId, Writer,
                new ServerPolicyDto { UsingAstarPathfinding = true, MovementMetric = WalkerMetricDto.OneTwoOne }.ToByteString(),
                false, false, false, 1);
            var before = new InitiativeListDto { ZoneId = MapId, Current = 0, Round = 2 };
            for (int index = 0; index < Actors.Length; index++)
                before.Tokens.Add(new TokenInitiativeDto { TokenId = Actors[index], State = (17 - index).ToString(CultureInfo.InvariantCulture) });
            var after = before.Clone();
            after.Current = 1;
            var valid = new NativeMutationProposal(Guid.NewGuid(), id, scope, "advance_initiative", MapId,
                before.ToByteString(), after.ToByteString(), DateTimeOffset.UtcNow.AddMinutes(1).ToUnixTimeMilliseconds())
                { Gameplay = restricted.ExpectedFor(2) };

            // The throwaway fixture uses the real driver callback and authorization session,
            // but neither an armed host nor a native pipe. Submission can only increment this counter.
            async Task Probe(NativeMutationProposal proposal, int intendedStep, bool approve, bool identityValid = true)
            {
                int arms = 0, callbacks = 0, submissions = 0;
                var probe = new PursuitFixture(_ => arms++, true, true, true, restricted)
                { completed = intendedStep - 1, Approvals = intendedStep - 1, session = id };
                probe.Expect(intendedStep, null);
                var authority = new NativeMutationAuthorizationSession(id, 1, Writer, CampaignId,
                    (candidate, intent) => { callbacks++; return probe.Options.RequestOwnerApproval(candidate, intent); },
                    (grant, _) =>
                    {
                        submissions++;
                        return Task.FromResult(new NativeMutationResult(grant.Proposal, NativeMutationDisposition.Verified));
                    });
                var result = await authority.AuthorizeAsync(proposal, token);
                Require(result.Disposition == (approve ? NativeMutationDisposition.Verified : NativeMutationDisposition.Unsent) &&
                    callbacks == (identityValid ? 1 : 0) && arms == (approve ? 1 : 0) && submissions == (approve ? 1 : 0));
                // Also exercise the fixture callback itself when the outer session rejects identity first.
                if (!identityValid) Require(!await probe.Options.RequestOwnerApproval(proposal, token));
                if (approve) probe.ConfirmFinished();
                else Require(probe.failureLine != 0 && arms == 0 && submissions == 0 && probe.Approvals == intendedStep - 1);
            }

            if (!registered) await Probe(valid, 2, false);
            else
            {
                await Probe(valid, 2, true);
                // The callback effect values are exactly the same in the second round.
                // Stale round/initiative evidence must still fail despite that matching manifest.
                Require(RestrictedEvidence.Matches(restricted.ExpectedFor(12), valid.Gameplay!.Value));
                await Probe(valid, 12, false);
                await Probe(valid with { SessionId = Guid.NewGuid() }, 2, false, identityValid: false);
                await Probe(valid with { Scope = scope with { PlayerName = "other-fixture-gm" } }, 2, false, identityValid: false);
            }
        }

        private static PathDto AsPath(Route route)
        {
            var path = new PathDto { PointType = PathDto.Types.PointType.CellPoint };
            foreach (var cell in route.Cells) path.Cells.Add(new IntPointDto { X = cell.X, Y = cell.Y });
            path.Waypoints.Add(path.Cells[0]);
            path.Waypoints.Add(path.Cells[^1]);
            return path;
        }

        private TokenDto VerifyMoveApproval(NativeMutationProposal proposal, int turn, MovementPlan plan)
        {
            int actor = turn % Actors.Length;
            Require(proposal.Operation == "move_token" && proposal.Target == Actors[actor] && plan.Actor == actor &&
                proposal.Grid is { Size: CellSize, OffsetX: 0, OffsetY: 0 });
            var route = plan.Actual;
            var start = route.Cells[0];
            var endpoint = route.Cells[^1];
            var occupied = positions.Where((_, index) => index != actor).ToHashSet();
            Require(start == positions[actor] && route.Cost > 0 &&
                LastAffordableIndex(route, MovementBudgets[actor], occupied, actor == Hero ? null : positions[Hero]) == route.Cells.Length - 1);
            var before = TokenDto.Parser.ParseFrom(proposal.Expected);
            var after = TokenDto.Parser.ParseFrom(proposal.Proposed);
            Require(before.Id == Actors[actor] && before.Name == Names[actor] &&
                before.X == start.X * CellSize && before.Y == start.Y * CellSize && before.IsVisible &&
                before.Layer == "TOKEN" && before.SnapToGrid && before.SnapToScale &&
                before.Width == CellSize && before.Height == CellSize && before.MacroProperties.Count == 0 &&
                before.Properties["fixturemarker"] == "preserve " + Names[actor]);
            bool counter = framework && turn >= (actor == 0 ? Actors.Length : actor);
            bool alert = framework && turn >= Actors.Length + (actor == 0 ? Actors.Length : actor);
            if (IsRestricted)
            {
                if (actor == Hero)
                    Require(restricted!.MatchesExposure(turn * 2 + 1, before.ExposedAreaGuid, after.ExposedAreaGuid));
                Require(before.Properties.Count == (counter ? 4 : 1));
                if (counter)
                    for (int index = 0; index < RestrictedEvidence.Counters.Length; index++)
                        Require(before.Properties[RestrictedEvidence.Counters[index]] == RestrictedEvidence.CounterValues[index]);
                bool hasStates = counter && actor != Hero;
                Require(before.State.Count == (hasStates ? 2 : 0));
                if (hasStates)
                    foreach (string name in RestrictedEvidence.States.Where(RestrictedEvidence.IsStateEnabled))
                        Require(before.State[name].Equals(new TokenDto.Types.State { BoolValue = true }));
            }
            else
            {
                Require(before.Properties.Count == (counter ? 2 : 1) &&
                    (!counter || before.Properties["FixtureCounter"] == "ready"));
                if (framework) Require(before.State.Count == (alert ? 1 : 0) &&
                    (!alert || before.State["FixtureAlert"].Equals(new TokenDto.Types.State { BoolValue = true })));
            }
            if (priorTokens[actor] is { } previous)
                Require(previous.Equals(before));
            else
                Require(before.LastPath is null && before.LastX == 0 && before.LastY == 0);
            var expected = before.Clone();
            expected.X = endpoint.X * CellSize;
            expected.Y = endpoint.Y * CellSize;
            expected.LastX = before.X;
            expected.LastY = before.Y;
            expected.LastPath = AsPath(route);
            Require(expected.Equals(after));
            return after;
        }

        private static void VerifyNextApproval(NativeMutationProposal proposal, int turn)
        {
            Require(proposal.Operation == "advance_initiative" && proposal.Target == MapId && proposal.Grid is null);
            var before = InitiativeListDto.Parser.ParseFrom(proposal.Expected);
            var after = InitiativeListDto.Parser.ParseFrom(proposal.Proposed);
            int current = turn % Actors.Length;
            Require(before.ZoneId == MapId && before.Round == 2 + turn / Actors.Length && before.Current == current &&
                before.Tokens.Count == Actors.Length && !before.HideNpc);
            for (int index = 0; index < Actors.Length; index++)
                Require(before.Tokens[index].TokenId == Actors[index] && !before.Tokens[index].Holding &&
                    before.Tokens[index].State == (17 - index).ToString(CultureInfo.InvariantCulture));
            var expected = before.Clone();
            expected.Current = (current + 1) % Actors.Length;
            if (expected.Current == 0) expected.Round++;
            Require(expected.Equals(after));
        }

        private void VerifyGameplaySummary(JsonElement data, int number)
        {
            if (!framework) return;
            var gameplay = data.GetProperty("summary").GetProperty("gameplay");
            Require(ValidGameplay(gameplay, number));
            LastGameplay = gameplay;
        }

        private static void VerifyMoveSummary(JsonElement data, MovementPlan plan)
        {
            var summary = data.GetProperty("summary");
            var before = summary.GetProperty("before");
            var after = summary.GetProperty("after");
            var route = plan.Actual;
            var start = route.Cells[0];
            var endpoint = route.Cells[^1];
            Require(ReadCell(before) == start && ReadCell(after) == endpoint &&
                ReadPosition(before) == new Cell(start.X * CellSize, start.Y * CellSize) &&
                ReadPosition(after) == new Cell(endpoint.X * CellSize, endpoint.Y * CellSize) &&
                Int(summary, "stepCount") == route.Cells.Length - 1 &&
                String(summary, "routeSha256") == Convert.ToHexString(SHA256.HashData(AsPath(route).ToByteArray())));
            var first = summary.GetProperty("firstCells").EnumerateArray().Select(ReadCell);
            var last = summary.GetProperty("lastCells").EnumerateArray().Select(ReadCell);
            Require(first.SequenceEqual(route.Cells.Take(4)) && last.SequenceEqual(route.Cells.Skip(Math.Max(4, route.Cells.Length - 4))));
        }

        private static void VerifyNextSummary(JsonElement data, int turn)
        {
            var summary = data.GetProperty("summary");
            var before = summary.GetProperty("before");
            var after = summary.GetProperty("after");
            int index = turn % Actors.Length;
            int next = (index + 1) % Actors.Length;
            int round = 2 + turn / Actors.Length;
            Require(Int(summary, "entryCount") == Actors.Length && Int(before, "round") == round &&
                Int(before, "index") == index && String(before, "tokenId") == Actors[index] &&
                Int(after, "round") == round + (next == 0 ? 1 : 0) && Int(after, "index") == next &&
                String(after, "tokenId") == Actors[next]);
        }

        public async Task ExecuteStepAsync(McpClient client, int number, CancellationToken token)
        {
            Require(number == completed + 1);
            LastMovement = null;
            LastGameplay = null;
            int turn = (number - 1) / 2;
            stage = "before_step";
            await VerifyStateAsync(client, completed, token);
            if (number % 2 == 1)
            {
                stage = "path_preview";
                var plan = await PlanAsync(client, turn, token);
                var endpoint = plan.Actual.Cells[^1];
                var args = MoveArgs(Actors[plan.Actor], endpoint.X, endpoint.Y);
                stage = "move_preview";
                var preview = await MutationAsync(client, "move_token", args, "preview", Actors[plan.Actor], token);
                VerifyMoveSummary(preview, plan);
                VerifyGameplaySummary(preview, number);
                stage = "move_approval";
                Expect(number, plan);
                args["previewOnly"] = false;
                var verified = await MutationAsync(client, "move_token", args, "verified", Actors[plan.Actor], token, execution: true);
                VerifyMoveSummary(verified, plan);
                VerifyGameplaySummary(verified, number);
                positions[plan.Actor] = endpoint;
                LastMovement = new
                {
                    actor = Actors[plan.Actor], budget = plan.Budget,
                    candidateCosts = plan.Candidates.Select(candidate => new
                    {
                        cellX = candidate.Destination.X, cellY = candidate.Destination.Y,
                        distance = candidate.Route?.Cost, status = candidate.Route is null ? "exhausted" : "success"
                    }).ToArray(),
                    target = plan.Target.Summary, targetCost = plan.TargetCost, spent = plan.Actual.Cost,
                    cells = plan.Actual.Cells.Select(cell => cell.Summary).ToArray()
                };
            }
            else
            {
                stage = "next_preview";
                var preview = await MutationAsync(client, "advance_initiative", MapArgs(), "preview", MapId, token);
                VerifyNextSummary(preview, turn);
                VerifyGameplaySummary(preview, number);
                stage = "next_approval";
                Expect(number, null);
                var args = MapArgs();
                args["previewOnly"] = false;
                var verified = await MutationAsync(client, "advance_initiative", args, "verified", MapId, token, execution: true);
                VerifyNextSummary(verified, turn);
                VerifyGameplaySummary(verified, number);
            }
            ConfirmFinished();
            if (IsRestricted) ApplyRestrictedVerified(number, turn);
            completed = number;
            stage = "after_step";
            await VerifyStateAsync(client, completed, token);
        }

        private void ApplyRestrictedVerified(int number, int turn)
        {
            if (number % 2 == 1)
            {
                priorTokens[turn % Actors.Length] = approvedRestrictedMove ?? throw new InvalidOperationException("Missing approved movement.");
                approvedRestrictedMove = null;
                return;
            }
            Require(approvedRestrictedMove is null);
            int incoming = (turn + 1) % Actors.Length;
            if (priorTokens[incoming] is not { } prior) return;
            for (int index = 0; index < RestrictedEvidence.Counters.Length; index++)
                prior.Properties[RestrictedEvidence.Counters[index]] = RestrictedEvidence.CounterValues[index];
            if (incoming == Hero) return;
            foreach (string name in RestrictedEvidence.States)
            {
                if (RestrictedEvidence.IsStateEnabled(name)) prior.State[name] = new() { BoolValue = true };
                else prior.State.Remove(name);
            }
        }
    }
}
