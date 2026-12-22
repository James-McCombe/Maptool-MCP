// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private const int PathEndpointLimit = 2048;
    private const int PathDetailLimit = 256;

    private static readonly JsonElement PathArguments = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"mapId":{"type":"string","minLength":1,"pattern":"\\S"},
         "tokenId":{"type":"string","minLength":1,"pattern":"\\S"},
         "to":{"type":"object","properties":{"cellX":{"type":"integer","minimum":-2048,"maximum":2048},
          "cellY":{"type":"integer","minimum":-2048,"maximum":2048}},"required":["cellX","cellY"],"additionalProperties":false},
         "includeDetails":{"type":"boolean","default":false}},"required":["mapId","tokenId","to"],"additionalProperties":false}
        """);

    private static bool TryReadPathQuery(IDictionary<string, JsonElement>? args, out Dictionary<string, JsonElement> parameters)
    {
        parameters = new(StringComparer.Ordinal);
        if (args is null || args.Keys.Any(key => key is not ("mapId" or "tokenId" or "to" or "includeDetails")) ||
            !args.TryGetValue("mapId", out var mapId) || !NonBlankString(mapId) ||
            !args.TryGetValue("tokenId", out var tokenId) || !NonBlankString(tokenId) ||
            !args.TryGetValue("to", out var destination) || !ValidPathCell(destination, PathEndpointLimit) ||
            (args.TryGetValue("includeDetails", out var details) && details.ValueKind is not (JsonValueKind.True or JsonValueKind.False)))
            return false;

        parameters = new Dictionary<string, JsonElement>(args, StringComparer.Ordinal);
        parameters.TryAdd("includeDetails", JsonSerializer.SerializeToElement(false));
        return true;
    }

    private static bool ValidPathCell(JsonElement cell, int limit) =>
        cell.ValueKind == JsonValueKind.Object && cell.EnumerateObject().Count() == 2 &&
        cell.TryGetProperty("cellX", out var x) && ValidInt(x, -limit, limit) &&
        cell.TryGetProperty("cellY", out var y) && ValidInt(y, -limit, limit);

    private static (int X, int Y) ReadPathCell(JsonElement cell, int limit)
    {
        if (!ValidPathCell(cell, limit)) throw new JsonException("Unexpected native path cell.");
        return (cell.GetProperty("cellX").GetInt32(), cell.GetProperty("cellY").GetInt32());
    }

    private static JsonElement ProjectPathResult(JsonElement result, Dictionary<string, JsonElement> parameters)
    {
        string campaignId = ReadString(result.GetProperty("campaignId"));
        string mapId = ReadString(result.GetProperty("mapId"));
        string tokenId = ReadString(result.GetProperty("tokenId"));
        var to = result.GetProperty("to");
        var goal = ReadPathCell(to, PathEndpointLimit);
        if (string.IsNullOrWhiteSpace(campaignId) || goal != ReadPathCell(parameters["to"], PathEndpointLimit))
            throw new JsonException("Unexpected native path context.");

        string status = ReadSpatialChoice(result, "status", "success", "exhausted", "timeout", "cancelled", "work_limit",
            "invalid_input", "geometry_error", "unsupported_grid", "unsnapped", "missing_policy", "astar_disabled",
            "unsupported_token", "invalid_geometry", "unsupported_geometry", "invalid_scale", "busy", "stale");
        if (status != "success")
        {
            if (new[] { "start", "gridMetric", "unitsPerCell", "vblBlocksMovement", "rounding", "distance", "stepCount", "detailsStatus", "cells" }
                .Any(key => result.TryGetProperty(key, out _)))
                throw new JsonException("Unexpected native path data for unsuccessful preview.");
            return JsonSerializer.SerializeToElement(new { campaignId, mapId, tokenId, to, status });
        }

        var start = result.GetProperty("start");
        var origin = ReadPathCell(start, PathEndpointLimit);
        string gridMetric = ReadSpatialChoice(result, "gridMetric", "ONE_TWO_ONE", "ONE_ONE_ONE", "MANHATTAN", "NO_DIAGONALS");
        double unitsPerCell = ReadSpatialNumber(result.GetProperty("unitsPerCell"));
        bool vblBlocksMovement = result.GetProperty("vblBlocksMovement").GetBoolean();
        string rounding = ReadSpatialChoice(result, "rounding", "NONE", "CELL_UNIT", "INTEGER");
        double distance = ReadSpatialNumber(result.GetProperty("distance"));
        int stepCount = result.GetProperty("stepCount").GetInt32();
        int dx = Math.Abs(origin.X - goal.X);
        int dy = Math.Abs(origin.Y - goal.Y);
        int minimumSteps = gridMetric == "NO_DIAGONALS" ? dx + dy : Math.Max(dx, dy);
        if (unitsPerCell <= 0 || unitsPerCell > 10_000 || distance < 0 || stepCount < minimumSteps || stepCount > 20_000 ||
            ((stepCount == 0) != (origin == goal)) || (stepCount == 0 && distance != 0))
            throw new JsonException("Unexpected native path cost or step count.");

        string detailsStatus = ReadSpatialChoice(result, "detailsStatus", "not_requested", "available", "too_long");
        string expectedDetails = !parameters["includeDetails"].GetBoolean() ? "not_requested" :
            stepCount < PathDetailLimit ? "available" : "too_long";
        bool hasCells = result.TryGetProperty("cells", out var cells);
        if (detailsStatus != expectedDetails || hasCells != (detailsStatus == "available"))
            throw new JsonException("Unexpected native path detail availability.");

        var projected = new Dictionary<string, object>
        {
            ["campaignId"] = campaignId, ["mapId"] = mapId, ["tokenId"] = tokenId, ["to"] = to, ["status"] = status,
            ["start"] = start, ["gridMetric"] = gridMetric, ["unitsPerCell"] = unitsPerCell, ["vblBlocksMovement"] = vblBlocksMovement,
            ["rounding"] = rounding, ["distance"] = distance, ["stepCount"] = stepCount, ["detailsStatus"] = detailsStatus
        };
        if (hasCells)
        {
            if (cells.GetArrayLength() != stepCount + 1)
                throw new JsonException("Unexpected native path detail count.");
            var previous = ReadPathCell(cells[0], PathEndpointLimit);
            if (previous != origin || ReadPathCell(cells[stepCount], PathEndpointLimit) != goal)
                throw new JsonException("Unexpected native path detail endpoints.");
            for (int index = 1; index <= stepCount; index++)
            {
                var current = ReadPathCell(cells[index], 1_000_000);
                int stepX = Math.Abs(current.X - previous.X);
                int stepY = Math.Abs(current.Y - previous.Y);
                int step = gridMetric == "NO_DIAGONALS" ? stepX + stepY : Math.Max(stepX, stepY);
                if (step != 1) throw new JsonException("Unexpected native path detail step.");
                previous = current;
            }
            projected.Add("cells", cells);
        }
        return JsonSerializer.SerializeToElement(projected);
    }
}
