// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text;
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private const string EndpointSchema = """
        {"oneOf":[
          {"type":"object","properties":{"tokenId":{"type":"string","minLength":1,"pattern":"\\S"}},"required":["tokenId"],"additionalProperties":false},
          {"type":"object","properties":{"x":{"type":"integer","minimum":-1000000,"maximum":1000000},"y":{"type":"integer","minimum":-1000000,"maximum":1000000}},"required":["x","y"],"additionalProperties":false},
          {"type":"object","properties":{"cellX":{"type":"integer","minimum":-1000000,"maximum":1000000},"cellY":{"type":"integer","minimum":-1000000,"maximum":1000000}},"required":["cellX","cellY"],"additionalProperties":false}
        ]}
        """;

    private static readonly JsonElement DistanceArguments = JsonSerializer.Deserialize<JsonElement>($$$$"""
        {"type":"object","properties":{"mapId":{"type":"string","minLength":1},"from":{{{{EndpointSchema}}}},"to":{{{{EndpointSchema}}}},
          "metric":{"enum":["grid","center","bounds"],"default":"grid"}},"required":["mapId","from","to"],"additionalProperties":false}
        """);

    private static readonly JsonElement AreaArguments = JsonSerializer.Deserialize<JsonElement>($$$$"""
        {"type":"object","properties":{"mapId":{"type":"string","minLength":1},"origin":{{{{EndpointSchema}}}},
          "radius":{"type":"number","minimum":0},"metric":{"enum":["grid","center","bounds"],"default":"grid"},
          "rectangle":{"type":"object","properties":{"x":{"type":"integer","minimum":-1000000,"maximum":1000000},"y":{"type":"integer","minimum":-1000000,"maximum":1000000},
          "width":{"type":"integer","minimum":1,"maximum":1000000},"height":{"type":"integer","minimum":1,"maximum":1000000}},"required":["x","y","width","height"],"additionalProperties":false},
          "layer":{"enum":["TOKEN","GM","OBJECT","BACKGROUND"]},"visible":{"type":"boolean"},
          "limit":{"type":"integer","minimum":1,"maximum":50,"default":20},"includeDetails":{"type":"boolean","default":false}},
          "required":["mapId"],"additionalProperties":false,"oneOf":[{"required":["origin","radius"],"not":{"required":["rectangle"]}},
          {"required":["rectangle"],"not":{"anyOf":[{"required":["origin"]},{"required":["radius"]},{"required":["metric"]}]}}]}
        """);

    private static bool TryReadSpatialQuery(string name, IDictionary<string, JsonElement>? args, out Dictionary<string, JsonElement> parameters)
    {
        parameters = new(StringComparer.Ordinal);
        if (args is null || !args.TryGetValue("mapId", out var mapId) || !NonBlankString(mapId)) return false;

        string[] allowed = name == "get_distance" ? ["mapId", "from", "to", "metric"] :
            ["mapId", "origin", "radius", "metric", "rectangle", "layer", "visible", "limit", "includeDetails"];
        if (args.Keys.Any(key => !allowed.Contains(key, StringComparer.Ordinal))) return false;
        if (args.TryGetValue("metric", out var metric) && !IsChoice(metric, "grid", "center", "bounds")) return false;

        if (name == "get_distance")
        {
            if (!args.TryGetValue("from", out var from) || !ValidEndpoint(from) ||
                !args.TryGetValue("to", out var to) || !ValidEndpoint(to)) return false;
        }
        else
        {
            if (args.TryGetValue("rectangle", out var rectangle))
            {
                if (!ValidRectangle(rectangle) || args.ContainsKey("origin") || args.ContainsKey("radius") || args.ContainsKey("metric")) return false;
            }
            else if (!args.TryGetValue("origin", out var origin) || !ValidEndpoint(origin) ||
                !args.TryGetValue("radius", out var radius) || radius.ValueKind != JsonValueKind.Number ||
                !radius.TryGetDouble(out var distance) || !double.IsFinite(distance) || distance < 0) return false;

            if (args.TryGetValue("layer", out var layer) && !IsChoice(layer, "TOKEN", "GM", "OBJECT", "BACKGROUND")) return false;
            foreach (var key in new[] { "visible", "includeDetails" })
                if (args.TryGetValue(key, out var flag) && flag.ValueKind is not (JsonValueKind.True or JsonValueKind.False)) return false;
            if (args.TryGetValue("limit", out var limit) && !ValidInt(limit, 1, 50)) return false;
        }

        parameters = new Dictionary<string, JsonElement>(args, StringComparer.Ordinal);
        if (!args.ContainsKey("rectangle")) parameters.TryAdd("metric", JsonSerializer.SerializeToElement("grid"));
        if (name == "find_tokens_in_area")
        {
            parameters.TryAdd("limit", JsonSerializer.SerializeToElement(20));
            parameters.TryAdd("includeDetails", JsonSerializer.SerializeToElement(false));
        }
        return true;
    }

    private static bool NonBlankString(JsonElement value) => value.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(value.GetString());

    private static bool IsChoice(JsonElement value, params string[] choices) => value.ValueKind == JsonValueKind.String && choices.Contains(value.GetString(), StringComparer.Ordinal);

    private static bool ValidInt(JsonElement value, int minimum, int maximum) => value.ValueKind == JsonValueKind.Number &&
        value.TryGetInt32(out var number) && number >= minimum && number <= maximum;

    private static bool ValidCoordinate(JsonElement source, string key) => source.TryGetProperty(key, out var value) && ValidInt(value, -1_000_000, 1_000_000);

    private static bool ValidEndpoint(JsonElement value)
    {
        if (value.ValueKind != JsonValueKind.Object) return false;
        int count = value.EnumerateObject().Count();
        if (count == 1) return value.TryGetProperty("tokenId", out var id) && NonBlankString(id);
        return count == 2 && ((ValidCoordinate(value, "x") && ValidCoordinate(value, "y")) ||
            (ValidCoordinate(value, "cellX") && ValidCoordinate(value, "cellY")));
    }

    private static bool ValidRectangle(JsonElement value) => value.ValueKind == JsonValueKind.Object && value.EnumerateObject().Count() == 4 &&
        ValidCoordinate(value, "x") && ValidCoordinate(value, "y") &&
        value.TryGetProperty("width", out var width) && ValidInt(width, 1, 1_000_000) &&
        value.TryGetProperty("height", out var height) && ValidInt(height, 1, 1_000_000);

    private static bool MatchEndpoint(JsonElement returned, JsonElement expected) => ValidEndpoint(returned) &&
        returned.EnumerateObject().Count() == expected.EnumerateObject().Count() &&
        expected.EnumerateObject().All(field => returned.TryGetProperty(field.Name, out var value) && JsonElement.DeepEquals(value, field.Value));

    private static JsonElement ProjectSpatialQuery(string name, JsonElement result, Dictionary<string, JsonElement> parameters)
    {
        var campaignId = ReadString(result.GetProperty("campaignId"));
        var mapId = ReadString(result.GetProperty("mapId"));
        var metric = parameters.TryGetValue("metric", out var metricParameter) ? ReadString(metricParameter) : "rectangle";
        var status = ReadSpatialChoice(result, "status", "available", "unsupported_grid", "unsnapped", "gridless", "invalid_geometry", "missing_policy", "invalid_scale", "work_limit");
        var gridType = ReadGridType(result, "gridType");
        var gridMetricValue = result.GetProperty("gridMetric");
        string? gridMetric = gridMetricValue.ValueKind == JsonValueKind.Null ? null :
            ReadSpatialChoice(result, "gridMetric", "ONE_TWO_ONE", "ONE_ONE_ONE", "MANHATTAN", "NO_DIAGONALS", "hex");
        var unitsPerCell = ReadNullableSpatialNumber(result, "unitsPerCell");
        bool available = status == "available";
        if (string.IsNullOrWhiteSpace(campaignId) || !MatchesString(result, "metric", metric) ||
            (metric != "grid" && gridMetric is not null) || (available && metric == "grid" && gridMetric is null))
            throw new JsonException("Unexpected native spatial query context.");

        if (name == "get_distance")
        {
            var from = result.GetProperty("from");
            var to = result.GetProperty("to");
            if (!MatchEndpoint(from, parameters["from"]) || !MatchEndpoint(to, parameters["to"]))
                throw new JsonException("Unexpected native endpoints.");
            var cells = ReadNullableSpatialNumber(result, "cells");
            var distance = ReadNullableSpatialNumber(result, "distance");
            if (available != (distance is >= 0) || (!available && distance is not null) ||
                (available && metric == "grid" ? cells is null || cells < 0 : cells is not null))
                throw new JsonException("Unexpected native distance availability.");
            return JsonSerializer.SerializeToElement(new { campaignId, mapId, from, to, metric, status, gridType, gridMetric, unitsPerCell, cells, distance });
        }

        var matched = result.GetProperty("matched").GetInt32();
        var unavailable = result.GetProperty("unavailable").GetInt32();
        var truncated = result.GetProperty("truncated").GetBoolean();
        var entries = result.GetProperty("tokens");
        int count = entries.GetArrayLength();
        int limit = parameters["limit"].GetInt32();
        bool includeDetails = parameters["includeDetails"].GetBoolean();
        if (matched < 0 || unavailable < 0 || count != Math.Min(matched, limit) || truncated != (matched > limit) ||
            (!available && (matched != 0 || unavailable != 0)))
            throw new JsonException("Unexpected native area result count.");

        var tokens = new List<Dictionary<string, object?>>();
        double? radius = parameters.TryGetValue("radius", out var radiusValue) ? radiusValue.GetDouble() : null;
        string? originToken = parameters.TryGetValue("origin", out var origin) && origin.TryGetProperty("tokenId", out var originId)
            ? originId.GetString() : null;
        foreach (var entry in entries.EnumerateArray())
        {
            var tokenId = ReadString(entry.GetProperty("tokenId"));
            var tokenName = ReadString(entry.GetProperty("name"));
            var distance = ReadNullableSpatialNumber(entry, "distance");
            if (string.IsNullOrWhiteSpace(tokenId) || tokenName.EnumerateRunes().Count() > 256 ||
                (metric == "rectangle" ? distance is not null : distance is null || distance < 0 || distance > radius || tokenId == originToken))
                throw new JsonException("Unexpected native area token.");
            var token = new Dictionary<string, object?> { ["tokenId"] = tokenId, ["name"] = tokenName, ["distance"] = distance };
            if (includeDetails)
            {
                token.Add("x", entry.GetProperty("x").GetInt32());
                token.Add("y", entry.GetProperty("y").GetInt32());
                token.Add("layer", ReadSpatialChoice(entry, "layer", "TOKEN", "GM", "OBJECT", "BACKGROUND"));
                token.Add("visible", entry.GetProperty("visible").GetBoolean());
            }
            tokens.Add(token);
        }
        return JsonSerializer.SerializeToElement(new { campaignId, mapId, metric, status, gridType, gridMetric, unitsPerCell, matched, unavailable, truncated, tokens });
    }
}
