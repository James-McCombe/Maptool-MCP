// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private const int ReachabilityLimit = 512;
    private const int ReachabilityExpansionLimit = 20_000;
    private const int ReachabilityTotalDetailLimit = 4096;

    private static readonly JsonElement ReachabilityArguments = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"mapId":{"type":"string","minLength":1,"pattern":"\\S"},
         "tokenId":{"type":"string","minLength":1,"pattern":"\\S"},
         "movementBudget":{"type":"number","minimum":0,"description":"Externally established allowance in native map units."},
         "limit":{"type":"integer","minimum":1,"maximum":512,"default":512},
         "includeDetails":{"type":"boolean","default":false}},
         "required":["mapId","tokenId","movementBudget"],"additionalProperties":false}
        """);

    private static bool TryReadReachabilityQuery(IDictionary<string, JsonElement>? args,
        out Dictionary<string, JsonElement> parameters)
    {
        parameters = new(StringComparer.Ordinal);
        if (args is null || args.Keys.Any(key => key is not ("mapId" or "tokenId" or "movementBudget" or "limit" or "includeDetails")) ||
            !args.TryGetValue("mapId", out var mapId) || !NonBlankString(mapId) ||
            !args.TryGetValue("tokenId", out var tokenId) || !NonBlankString(tokenId) ||
            !args.TryGetValue("movementBudget", out var budget) || budget.ValueKind != JsonValueKind.Number ||
            !budget.TryGetDouble(out double allowance) || !double.IsFinite(allowance) || allowance < 0 ||
            (args.TryGetValue("limit", out var limit) && !ValidInt(limit, 1, ReachabilityLimit)) ||
            (args.TryGetValue("includeDetails", out var details) && details.ValueKind is not (JsonValueKind.True or JsonValueKind.False)))
            return false;

        parameters = new Dictionary<string, JsonElement>(args, StringComparer.Ordinal);
        parameters.TryAdd("limit", JsonSerializer.SerializeToElement(ReachabilityLimit));
        parameters.TryAdd("includeDetails", JsonSerializer.SerializeToElement(false));
        return true;
    }

    private static JsonElement ProjectReachabilityResult(JsonElement result, Dictionary<string, JsonElement> parameters)
    {
        string campaignId = ReadString(result.GetProperty("campaignId"));
        string mapId = ReadString(result.GetProperty("mapId"));
        string tokenId = ReadString(result.GetProperty("tokenId"));
        double movementBudget = ReadSpatialNumber(result.GetProperty("movementBudget"));
        if (string.IsNullOrWhiteSpace(campaignId) || movementBudget != parameters["movementBudget"].GetDouble())
            throw new JsonException("Unexpected native reachability context.");

        string status = ReadSpatialChoice(result, "status", "success", "timeout", "cancelled", "work_limit",
            "invalid_input", "geometry_error", "unsupported_grid", "unsnapped", "missing_policy", "astar_disabled",
            "unsupported_token", "invalid_geometry", "unsupported_geometry", "invalid_scale", "busy", "stale", "exhausted");
        bool searchComplete = result.GetProperty("searchComplete").GetBoolean();
        bool resultsTruncated = result.GetProperty("resultsTruncated").GetBoolean();
        bool detailsTruncated = result.GetProperty("detailsTruncated").GetBoolean();
        int reachableCount = result.GetProperty("reachableCount").GetInt32();
        int expandedNodes = result.GetProperty("expandedNodes").GetInt32();
        var destinations = result.GetProperty("destinations");
        int limit = parameters["limit"].GetInt32();
        bool includeDetails = parameters["includeDetails"].GetBoolean();
        int count = destinations.GetArrayLength();
        if (searchComplete != (status == "success") || expandedNodes is < 0 or > ReachabilityExpansionLimit ||
            reachableCount < 0 || reachableCount > expandedNodes || count != Math.Min(reachableCount, limit) ||
            resultsTruncated != (reachableCount > count) || (detailsTruncated && !includeDetails) ||
            (searchComplete && reachableCount == 0))
            throw new JsonException("Unexpected native reachability completeness or bounds.");

        var projected = new Dictionary<string, object>
        {
            ["campaignId"] = campaignId, ["mapId"] = mapId, ["tokenId"] = tokenId,
            ["movementBudget"] = movementBudget, ["status"] = status, ["searchComplete"] = searchComplete,
            ["resultsTruncated"] = resultsTruncated, ["detailsTruncated"] = detailsTruncated,
            ["reachableCount"] = reachableCount, ["expandedNodes"] = expandedNodes
        };
        if (status != "success")
        {
            string failureStage = ReadSpatialChoice(result, "failureStage", "snapshot_capture", "request_validation",
                "mask_validation", "mask_selection", "topology_preparation", "search", "worker", "publication");
            if (failureStage != "search" && expandedNodes != 0)
                throw new JsonException("Unexpected reachability expansions before search.");
            projected.Add("failureStage", failureStage);
        }
        else if (result.TryGetProperty("failureStage", out _))
            throw new JsonException("Unexpected failure stage for complete reachability search.");
        if (result.TryGetProperty("workLimit", out _))
        {
            if (status != "work_limit") throw new JsonException("Unexpected reachability work-limit reason.");
            projected.Add("workLimit", ReadSpatialChoice(result, "workLimit", "expanded_nodes", "cell_coordinate",
                "prepared_mask_points", "prepared_area_segments", "token_mask_segments", "selected_mask_segments",
                "input_mask_segments", "mask_scan_segments", "mask_index_pairs", "mask_construction_pairs",
                "tokens", "terrain_cells", "wall_vertices", "walls", "footprint_cells", "footprint_catalog",
                "snapshot_mask_segments"));
        }
        var projectedDestinations = new List<Dictionary<string, object>>();
        projected.Add("destinations", projectedDestinations);
        bool calculationAvailable = status == "success" ||
            ((status is "timeout" or "work_limit") && result.TryGetProperty("start", out _));
        if (!calculationAvailable)
        {
            if (reachableCount != 0 || detailsTruncated || ((status is "timeout" or "work_limit") && expandedNodes != 0) ||
                new[] { "start", "gridMetric", "unitsPerCell", "vblBlocksMovement", "rounding" }.Any(key => result.TryGetProperty(key, out _)))
                throw new JsonException("Unexpected route data for unsuccessful reachability calculation.");
            return JsonSerializer.SerializeToElement(projected);
        }

        var start = result.GetProperty("start");
        var origin = ReadPathCell(start, PathEndpointLimit);
        string gridMetric = ReadSpatialChoice(result, "gridMetric", "ONE_TWO_ONE", "ONE_ONE_ONE", "MANHATTAN", "NO_DIAGONALS");
        double unitsPerCell = ReadSpatialNumber(result.GetProperty("unitsPerCell"));
        bool vblBlocksMovement = result.GetProperty("vblBlocksMovement").GetBoolean();
        string rounding = ReadSpatialChoice(result, "rounding", "NONE", "CELL_UNIT", "INTEGER");
        if (unitsPerCell <= 0 || unitsPerCell > 10_000)
            throw new JsonException("Unexpected native reachability grid scale.");
        projected.Add("start", start);
        projected.Add("gridMetric", gridMetric);
        projected.Add("unitsPerCell", unitsPerCell);
        projected.Add("vblBlocksMovement", vblBlocksMovement);
        projected.Add("rounding", rounding);

        var seen = new HashSet<(int X, int Y)>();
        int remainingDetailCells = ReachabilityTotalDetailLimit;
        bool omittedDetails = false;
        double previousDistance = 0;
        foreach (var destination in destinations.EnumerateArray())
        {
            var cell = destination.GetProperty("cell");
            var goal = ReadPathCell(cell, PathEndpointLimit);
            double distance = ReadSpatialNumber(destination.GetProperty("distance"));
            int steps = destination.GetProperty("stepCount").GetInt32();
            int dx = Math.Abs(origin.X - goal.X);
            int dy = Math.Abs(origin.Y - goal.Y);
            int minimumSteps = gridMetric == "NO_DIAGONALS" ? dx + dy : Math.Max(dx, dy);
            if (!seen.Add(goal) || distance < previousDistance || distance > movementBudget ||
                steps < minimumSteps || steps >= expandedNodes || ((steps == 0) != (goal == origin)) ||
                (goal == origin && distance != 0) || (seen.Count == 1 && goal != origin))
                throw new JsonException("Unexpected native reachable destination.");
            previousDistance = distance;

            var entry = new Dictionary<string, object> { ["cell"] = cell, ["distance"] = distance, ["stepCount"] = steps };
            bool expectedDetails = includeDetails && steps < PathDetailLimit && steps + 1 <= remainingDetailCells;
            bool hasCells = destination.TryGetProperty("cells", out var cells);
            if (hasCells != expectedDetails)
                throw new JsonException("Unexpected native reachability detail availability.");
            if (hasCells)
            {
                ValidateReachabilityRoute(cells, origin, goal, steps, gridMetric);
                remainingDetailCells -= cells.GetArrayLength();
                entry.Add("cells", cells);
            }
            else if (includeDetails) omittedDetails = true;
            projectedDestinations.Add(entry);
        }
        if (detailsTruncated != omittedDetails)
            throw new JsonException("Unexpected native reachability detail truncation.");
        return JsonSerializer.SerializeToElement(projected);
    }

    private static void ValidateReachabilityRoute(JsonElement cells, (int X, int Y) origin,
        (int X, int Y) goal, int steps, string gridMetric)
    {
        if (cells.GetArrayLength() != steps + 1 || ReadPathCell(cells[0], PathEndpointLimit) != origin ||
            ReadPathCell(cells[steps], PathEndpointLimit) != goal)
            throw new JsonException("Unexpected native reachability route endpoints or length.");

        var previous = origin;
        for (int index = 1; index <= steps; index++)
        {
            var current = ReadPathCell(cells[index], PathEndpointLimit);
            int dx = Math.Abs(current.X - previous.X);
            int dy = Math.Abs(current.Y - previous.Y);
            if ((gridMetric == "NO_DIAGONALS" ? dx + dy : Math.Max(dx, dy)) != 1)
                throw new JsonException("Unexpected native reachability route step.");
            previous = current;
        }
    }
}
