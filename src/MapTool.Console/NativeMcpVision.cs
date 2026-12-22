// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text;
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static readonly JsonElement VisionArguments = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"mapId":{"type":"string","minLength":1},"tokenId":{"type":"string","minLength":1},
        "point":{"type":"object","properties":{"x":{"type":"integer","minimum":-1000000,"maximum":1000000},
        "y":{"type":"integer","minimum":-1000000,"maximum":1000000}},"required":["x","y"],"additionalProperties":false}},
        "required":["mapId"],"additionalProperties":false}
        """);

    private static bool ValidVisionPoint(JsonElement point) => point.ValueKind == JsonValueKind.Object &&
        point.EnumerateObject().Count() == 2 && ValidCoordinate(point, "x") && ValidCoordinate(point, "y");

    private static bool TryReadVisionQuery(IDictionary<string, JsonElement>? args, out Dictionary<string, JsonElement> parameters)
    {
        parameters = new(StringComparer.Ordinal);
        if (args is null || args.Keys.Any(key => key is not ("mapId" or "tokenId" or "point")) ||
            !args.TryGetValue("mapId", out var mapId) || !NonBlankString(mapId) ||
            (args.TryGetValue("tokenId", out var tokenId) && !NonBlankString(tokenId)) ||
            (args.TryGetValue("point", out var point) && !ValidVisionPoint(point))) return false;
        parameters = new Dictionary<string, JsonElement>(args, StringComparer.Ordinal);
        return true;
    }

    private static JsonElement ProjectVisionResult(JsonElement result, Dictionary<string, JsonElement> parameters)
    {
        string campaignId = ReadString(result.GetProperty("campaignId"));
        string mapId = ReadString(result.GetProperty("mapId"));
        var point = result.GetProperty("point");
        var token = result.GetProperty("token");
        bool hasPoint = parameters.TryGetValue("point", out var expectedPoint);
        bool hasToken = parameters.TryGetValue("tokenId", out var expectedToken);
        if (string.IsNullOrWhiteSpace(campaignId) ||
            (hasPoint ? !ValidVisionPoint(point) || !MatchEndpoint(point, expectedPoint) : point.ValueKind != JsonValueKind.Null) ||
            (hasToken ? !MatchesString(token, "tokenId", expectedToken.GetString()!) : token.ValueKind != JsonValueKind.Null))
            throw new JsonException("Unexpected native vision target.");

        var policy = result.GetProperty("policy");
        string visionMode = ReadSpatialChoice(result, "visionMode", "OFF", "DAY", "NIGHT");
        return JsonSerializer.SerializeToElement(new
        {
            campaignId, mapId,
            coordinateSpace = ReadSpatialChoice(result, "coordinateSpace", "zone_pixels"),
            visionMode,
            visionRange = result.GetProperty("visionRange").GetInt32(),
            unitsPerCell = ReadNullableSpatialNumber(result, "unitsPerCell"),
            hasFog = result.GetProperty("hasFog").GetBoolean(),
            lightingStyle = ReadSpatialChoice(result, "lightingStyle", "ENVIRONMENTAL", "OVERTOP"),
            policy = new
            {
                individualFog = ReadNullableBoolean(policy.GetProperty("individualFog")),
                individualViews = ReadNullableBoolean(policy.GetProperty("individualViews"))
            },
            point,
            globalFog = ProjectFog(result.GetProperty("globalFog"), hasPoint, false),
            token = hasToken ? ProjectVisionToken(token, hasPoint, visionMode) : null
        });
    }

    private static object ProjectFog(JsonElement fog, bool hasPoint, bool historical)
    {
        string status = historical ? ReadSpatialChoice(fog, "status", "available", "missing_history", "work_limit", "invalid_geometry") :
            ReadSpatialChoice(fog, "status", "available", "work_limit", "invalid_geometry");
        bool? empty = ReadNullableBoolean(fog.GetProperty("empty"));
        bool? containsPoint = ReadNullableBoolean(fog.GetProperty("containsPoint"));
        bool available = status == "available";
        if (available != empty.HasValue || (available && hasPoint) != containsPoint.HasValue || (empty == true && containsPoint == true))
            throw new JsonException("Unexpected native fog availability.");
        return new { status, empty, containsPoint };
    }

    private static object ProjectVisionToken(JsonElement token, bool hasPoint, string visionMode)
    {
        var sight = token.GetProperty("sight");
        var sample = token.GetProperty("sightSample");
        string status = ReadSpatialChoice(sample, "status", "not_requested", "vision_off", "no_sight", "missing_sight", "unsupported_grid",
            "unsupported_shape", "invalid_scale", "invalid_geometry", "work_limit", "empty_or_indeterminate", "available");
        var workLimit = ProjectWorkLimit(sample, status, sightSample: true);
        var center = ReadSegmentPoint(sample.GetProperty("center"));
        bool? containsPoint = ReadNullableBoolean(sample.GetProperty("containsPoint"));
        bool hasSight = token.GetProperty("hasSight").GetBoolean();
        if ((status == "not_requested") == hasPoint || (status == "available") != containsPoint.HasValue ||
            (status == "available" && center is null) ||
            ((status == "available" || workLimit is not null) && (visionMode == "OFF" || !hasSight || sight.ValueKind == JsonValueKind.Null)) ||
            (status == "not_requested" && center is not null))
            throw new JsonException("Unexpected native sight sample availability.");

        return new
        {
            tokenId = ReadString(token.GetProperty("tokenId")),
            layer = ReadSpatialChoice(token, "layer", "TOKEN", "GM", "OBJECT", "BACKGROUND"),
            visible = token.GetProperty("visible").GetBoolean(),
            visibleOnlyToOwner = token.GetProperty("visibleOnlyToOwner").GetBoolean(),
            alwaysVisible = token.GetProperty("alwaysVisible").GetBoolean(),
            hasSight,
            sightType = ReadBoundedVisionName(token.GetProperty("sightType")),
            sight = sight.ValueKind == JsonValueKind.Null ? null : new
            {
                name = ReadBoundedVisionName(sight.GetProperty("name")) ?? throw new JsonException("Expected sight name."),
                shape = ReadSpatialChoice(sight, "shape", "CIRCLE", "CONE", "GRID", "HEX", "BEAM", "SQUARE"),
                distance = ReadNullableSpatialNumber(sight, "distance"),
                width = ReadNullableSpatialNumber(sight, "width"),
                arc = sight.GetProperty("arc").GetInt32(),
                offset = sight.GetProperty("offset").GetInt32(),
                multiplier = ReadNullableSpatialNumber(sight, "multiplier"),
                scaleWithToken = sight.GetProperty("scaleWithToken").GetBoolean(),
                personalLight = sight.GetProperty("personalLight").GetBoolean()
            },
            historicalFog = ProjectFog(token.GetProperty("historicalFog"), hasPoint, true),
            attachedLights = ProjectAttachedLights(token.GetProperty("attachedLights")),
            sightSample = new { status, center, containsPoint, workLimit }
        };
    }

    private static object ProjectAttachedLights(JsonElement attached)
    {
        string status = ReadSpatialChoice(attached, "status", "available", "work_limit");
        int count = attached.GetProperty("count").GetInt32();
        bool truncated = attached.GetProperty("truncated").GetBoolean();
        var entries = attached.GetProperty("lights");
        int returned = entries.GetArrayLength();
        if (count < 0 || (status == "available" ? returned != Math.Min(count, 32) || truncated != (count > 32) :
                returned != 0 || truncated != (count > 0)))
            throw new JsonException("Unexpected native light count.");
        var lights = entries.EnumerateArray().Select(entry => new
        {
            id = ReadString(entry.GetProperty("id")),
            status = ReadSpatialChoice(entry, "status", "available", "missing_reference", "work_limit", "invalid_geometry"),
            name = ReadBoundedVisionName(entry.GetProperty("name")),
            type = entry.GetProperty("type").ValueKind == JsonValueKind.Null ? null : ReadSpatialChoice(entry, "type", "NORMAL", "AURA"),
            range = ReadNullableSpatialNumber(entry, "range"),
            hasDarkness = ReadNullableBoolean(entry.GetProperty("hasDarkness")),
            scaleWithToken = ReadNullableBoolean(entry.GetProperty("scaleWithToken")),
            ignoresVbl = ReadNullableBoolean(entry.GetProperty("ignoresVbl"))
        }).ToArray();
        foreach (var light in lights)
        {
            bool resolved = light.status != "missing_reference";
            bool available = light.status == "available";
            if (string.IsNullOrWhiteSpace(light.id) || (!resolved && light.name is not null) || resolved != (light.type is not null) ||
                resolved != light.scaleWithToken.HasValue || resolved != light.ignoresVbl.HasValue ||
                available != light.range.HasValue || available != light.hasDarkness.HasValue)
                throw new JsonException("Unexpected native light metadata availability.");
        }
        return new { count, truncated, status, lights };
    }

    private static string? ReadBoundedVisionName(JsonElement value)
    {
        var name = ReadNullableString(value);
        if (name is not null && name.EnumerateRunes().Count() > 256) throw new JsonException("Unexpected native vision name length.");
        return name;
    }
}
