// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static readonly JsonElement SegmentArguments = JsonSerializer.Deserialize<JsonElement>($$$$"""
        {"type":"object","properties":{"mapId":{"type":"string","minLength":1},"from":{{{{EndpointSchema}}}},"to":{{{{EndpointSchema}}}},
          "mode":{"enum":["line","sweep"],"default":"line"}},"required":["mapId","from","to"],"additionalProperties":false,
          "oneOf":[{"properties":{"mode":{"const":"line"}}},
          {"required":["mode"],"properties":{"mode":{"const":"sweep"},"from":{"required":["tokenId"]}}}]}
        """);

    private static bool TryReadSegmentQuery(IDictionary<string, JsonElement>? args, out Dictionary<string, JsonElement> parameters)
    {
        parameters = new(StringComparer.Ordinal);
        if (args is null || args.Keys.Any(key => key is not ("mapId" or "from" or "to" or "mode")) ||
            !args.TryGetValue("mapId", out var mapId) || !NonBlankString(mapId) ||
            !args.TryGetValue("from", out var from) || !ValidEndpoint(from) ||
            !args.TryGetValue("to", out var to) || !ValidEndpoint(to) ||
            (args.TryGetValue("mode", out var mode) && (!IsChoice(mode, "line", "sweep") ||
                (mode.GetString() == "sweep" && !from.TryGetProperty("tokenId", out _))))) return false;

        parameters = new Dictionary<string, JsonElement>(args, StringComparer.Ordinal);
        parameters.TryAdd("mode", JsonSerializer.SerializeToElement("line"));
        return true;
    }

    private static JsonElement ProjectSegmentResult(JsonElement result, Dictionary<string, JsonElement> parameters)
    {
        string campaignId = ReadString(result.GetProperty("campaignId"));
        string mapId = ReadString(result.GetProperty("mapId"));
        string mode = ReadString(parameters["mode"]);
        var from = result.GetProperty("from");
        var to = result.GetProperty("to");
        string? excludedTokenId = ReadNullableString(result.GetProperty("excludedTokenId"));
        string? expectedExcludedToken = parameters["from"].TryGetProperty("tokenId", out var tokenId) ? tokenId.GetString() : null;
        if (string.IsNullOrWhiteSpace(campaignId) || !MatchesString(result, "mode", mode) ||
            !MatchEndpoint(from, parameters["from"]) || !MatchEndpoint(to, parameters["to"]) || excludedTokenId != expectedExcludedToken)
            throw new JsonException("Unexpected native segment context.");

        string gridType = ReadGridType(result, "gridType");
        string status = ReadSpatialChoice(result, "status", "available", "missing_policy", "unsupported_grid", "gridless", "invalid_geometry", "work_limit");
        var workLimit = ProjectWorkLimit(result, status, sightSample: false);
        string coordinateSpace = ReadSpatialChoice(result, "coordinateSpace", "zone_pixels");
        var start = ReadSegmentPoint(result.GetProperty("start"));
        var end = ReadSegmentPoint(result.GetProperty("end"));
        var geometryBounds = ReadSegmentBounds(result.GetProperty("geometryBounds"));
        bool? vblBlocksMovement = ReadNullableBoolean(result.GetProperty("vblBlocksMovement"));
        bool? blocked = ReadNullableBoolean(result.GetProperty("blocked"));
        bool available = status == "available";
        if (available != blocked.HasValue || (available && (start is null || end is null || geometryBounds is null || !vblBlocksMovement.HasValue)))
            throw new JsonException("Unexpected native segment availability.");

        var maskEntries = result.GetProperty("maskContacts");
        var wallEntries = result.GetProperty("wallContacts");
        var terrainEntries = result.GetProperty("terrainHints");
        int wallContactCount = result.GetProperty("wallContactCount").GetInt32();
        bool wallContactsTruncated = result.GetProperty("wallContactsTruncated").GetBoolean();
        int terrainHintCount = result.GetProperty("terrainHintCount").GetInt32();
        int terrainUnavailable = result.GetProperty("terrainUnavailable").GetInt32();
        bool terrainHintsTruncated = result.GetProperty("terrainHintsTruncated").GetBoolean();
        if (maskEntries.GetArrayLength() > 5 || terrainUnavailable < 0 ||
            !ValidSegmentCount(wallContactCount, wallEntries.GetArrayLength(), wallContactsTruncated) ||
            !ValidSegmentCount(terrainHintCount, terrainEntries.GetArrayLength(), terrainHintsTruncated) ||
            (!available && (maskEntries.GetArrayLength() != 0 || wallContactCount != 0 || terrainHintCount != 0 || terrainUnavailable != 0)))
            throw new JsonException("Unexpected native segment contact count.");

        var masks = maskEntries.EnumerateArray().Select(entry => new
        {
            type = ReadSpatialChoice(entry, "type", "MBL", "WALL_VBL", "HILL_VBL", "PIT_VBL", "COVER_VBL"),
            blocksMovement = entry.GetProperty("blocksMovement").GetBoolean()
        }).ToArray();
        if (masks.Select(mask => mask.type).Distinct(StringComparer.Ordinal).Count() != masks.Length)
            throw new JsonException("Duplicate native mask kind.");
        if (available && masks.Any(mask => mask.blocksMovement != (mask.type == "MBL" || vblBlocksMovement == true)))
            throw new JsonException("Unexpected native mask movement policy.");

        var walls = wallEntries.EnumerateArray().Select(entry => new
        {
            fromId = ReadString(entry.GetProperty("fromId")),
            toId = ReadString(entry.GetProperty("toId")),
            from = ReadSegmentPoint(entry.GetProperty("from")) ?? throw new JsonException("Expected wall endpoint."),
            to = ReadSegmentPoint(entry.GetProperty("to")) ?? throw new JsonException("Expected wall endpoint."),
            movementModifier = ReadSpatialChoice(entry, "movementModifier", "ForceBoth", "Disabled"),
            direction = ReadSpatialChoice(entry, "direction", "Both", "Left", "Right"),
            sightModifier = ReadWallModifier(entry, "sightModifier"),
            lightModifier = ReadWallModifier(entry, "lightModifier"),
            auraModifier = ReadWallModifier(entry, "auraModifier")
        }).ToArray();
        if (available && blocked != (masks.Any(mask => mask.blocksMovement) || walls.Any(wall => wall.movementModifier == "ForceBoth")))
            throw new JsonException("Unexpected native segment obstruction status.");

        var terrain = terrainEntries.EnumerateArray().Select(entry => new
        {
            tokenId = ReadString(entry.GetProperty("tokenId")),
            operation = ReadSpatialChoice(entry, "operation", "ADD", "BLOCK", "MULTIPLY", "FREE"),
            value = ReadNullableSpatialNumber(entry, "value")
        }).ToArray();
        if (terrain.Any(hint => string.IsNullOrWhiteSpace(hint.tokenId) ||
            ((hint.operation is "ADD" or "MULTIPLY") != hint.value.HasValue)))
            throw new JsonException("Unexpected native terrain hint.");

        return JsonSerializer.SerializeToElement(new
        {
            campaignId, mapId, from, to, mode, gridType, status, workLimit, coordinateSpace, start, end, geometryBounds,
            excludedTokenId, vblBlocksMovement, blocked, maskContacts = masks, wallContactCount, wallContactsTruncated,
            wallContacts = walls, terrainHintCount, terrainUnavailable, terrainHintsTruncated, terrainHints = terrain
        });
    }

    private static object? ProjectWorkLimit(JsonElement source, string status, bool sightSample)
    {
        if (!source.TryGetProperty("workLimit", out var detail) || detail.ValueKind == JsonValueKind.Null)
            return null; // Older adapters report only the work_limit status.
        if (status != "work_limit" || detail.ValueKind != JsonValueKind.Object || detail.EnumerateObject().Count() != 4)
            throw new JsonException("Unexpected native work limit detail.");

        string reason = ReadString(detail.GetProperty("reason"));
        bool requiresTopology = reason switch
        {
            "token_count" or "wall_count" => false,
            "map_path" or "token_path" or "transformed_path" or "union_pairs" or "union_path" => true,
            "vision_extent" or "vision_path" or "visible_path" when sightSample => false,
            "noding_points" when sightSample => true,
            _ => throw new JsonException("Unexpected native work limit reason.")
        };
        string? topologyType = detail.GetProperty("topologyType").ValueKind == JsonValueKind.Null ? null :
            ReadSpatialChoice(detail, "topologyType", "MBL", "WALL_VBL", "HILL_VBL", "PIT_VBL", "COVER_VBL");
        long limit = detail.GetProperty("limit").GetInt64();
        long attempted = detail.GetProperty("attempted").GetInt64();
        if (requiresTopology != (topologyType is not null) || limit <= 0 || attempted <= limit)
            throw new JsonException("Unexpected native work limit values.");

        return new { reason, topologyType, limit, attempted };
    }

    private static bool ValidSegmentCount(int total, int returned, bool truncated) => total >= 0 &&
        returned == Math.Min(total, 64) && truncated == (total > 64);

    private static string ReadWallModifier(JsonElement source, string key) =>
        ReadSpatialChoice(source, key, "SameDirection", "ReverseDirection", "ForceBoth", "Disabled");

    private static string? ReadNullableString(JsonElement value) => value.ValueKind == JsonValueKind.Null ? null : ReadString(value);

    private static bool? ReadNullableBoolean(JsonElement value) => value.ValueKind == JsonValueKind.Null ? null : value.GetBoolean();

    private static object? ReadSegmentPoint(JsonElement point) => point.ValueKind == JsonValueKind.Null ? null : new
    {
        x = ReadSpatialNumber(point.GetProperty("x")),
        y = ReadSpatialNumber(point.GetProperty("y"))
    };

    private static object? ReadSegmentBounds(JsonElement bounds)
    {
        if (bounds.ValueKind == JsonValueKind.Null) return null;
        var width = ReadSpatialNumber(bounds.GetProperty("width"));
        var height = ReadSpatialNumber(bounds.GetProperty("height"));
        if (width < 0 || height < 0) throw new JsonException("Unexpected negative segment bounds.");
        return new { x = ReadSpatialNumber(bounds.GetProperty("x")), y = ReadSpatialNumber(bounds.GetProperty("y")), width, height };
    }
}
