// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static JsonElement ProjectSpatialResult(string name, JsonElement result)
    {
        string campaignId = ReadString(result.GetProperty("campaignId"));
        string mapId = ReadString(result.GetProperty("mapId"));
        string coordinateSpace = ReadSpatialChoice(result, "coordinateSpace", "zone_pixels");
        if (string.IsNullOrWhiteSpace(campaignId)) throw new JsonException("Expected campaign identifier.");

        if (name == "get_map_geometry")
        {
            var mapDimensions = result.GetProperty("mapDimensions");
            var board = result.GetProperty("board");
            var grid = result.GetProperty("grid");
            return JsonSerializer.SerializeToElement(new
            {
                campaignId, mapId, coordinateSpace,
                mapDimensions = new
                {
                    status = ReadSpatialChoice(mapDimensions, "status", "unbounded"),
                    storedWidth = mapDimensions.GetProperty("storedWidth").GetInt32(),
                    storedHeight = mapDimensions.GetProperty("storedHeight").GetInt32()
                },
                board = new
                {
                    x = board.GetProperty("x").GetInt32(),
                    y = board.GetProperty("y").GetInt32(),
                    imagePresent = board.GetProperty("imagePresent").GetBoolean()
                },
                grid = new
                {
                    type = ReadGridType(grid, "type"),
                    size = grid.GetProperty("size").GetInt32(),
                    offsetX = grid.GetProperty("offsetX").GetInt32(),
                    offsetY = grid.GetProperty("offsetY").GetInt32(),
                    unitsPerCell = ReadNullableSpatialNumber(grid, "unitsPerCell"),
                    cellWidth = ReadNullableSpatialNumber(grid, "cellWidth"),
                    cellHeight = ReadNullableSpatialNumber(grid, "cellHeight"),
                    occupiedCellsSupported = grid.GetProperty("occupiedCellsSupported").GetBoolean()
                }
            });
        }

        var footprint = result.GetProperty("footprint");
        var dimensions = result.GetProperty("dimensions");
        var occupied = result.GetProperty("occupiedCells");
        var cells = occupied.GetProperty("cells");
        var countValue = occupied.GetProperty("count");
        int? count = countValue.ValueKind == JsonValueKind.Null ? null : countValue.GetInt32();
        bool truncated = occupied.GetProperty("truncated").GetBoolean();
        string status = ReadSpatialChoice(occupied, "status", "available", "unsnapped", "gridless", "unsupported_grid", "invalid_geometry");
        var occupiedBounds = ReadSpatialBounds(occupied.GetProperty("bounds"));
        var footprintBounds = ReadSpatialBounds(result.GetProperty("footprintBounds"));
        string footprintBoundsStatus = ReadSpatialChoice(result, "footprintBoundsStatus", "available", "unsupported_grid", "invalid_geometry");
        int cellCount = cells.GetArrayLength();
        if (cellCount > 256 || (status == "available"
            ? count is null || cellCount == 0 || count < cellCount || truncated != (count > cellCount) || (truncated && cellCount != 256)
            : count is not null || cellCount != 0 || truncated))
            throw new JsonException("Unexpected native occupied cell count.");
        if ((status == "available") != (occupiedBounds is not null) ||
            (footprintBoundsStatus == "available") != (footprintBounds is not null))
            throw new JsonException("Unexpected native bounds availability.");

        return JsonSerializer.SerializeToElement(new
        {
            campaignId, mapId, coordinateSpace,
            tokenId = ReadString(result.GetProperty("tokenId")),
            gridType = ReadGridType(result, "gridType"),
            position = ReadSpatialPoint(result.GetProperty("position")),
            snapToGrid = result.GetProperty("snapToGrid").GetBoolean(),
            snapToScale = result.GetProperty("snapToScale").GetBoolean(),
            dimensions = new
            {
                width = dimensions.GetProperty("width").GetInt32(),
                height = dimensions.GetProperty("height").GetInt32()
            },
            footprint = footprint.ValueKind == JsonValueKind.Null ? null : new
            {
                name = ReadString(footprint.GetProperty("name")),
                scale = ReadSpatialNumber(footprint.GetProperty("scale"))
            },
            footprintBounds, footprintBoundsStatus,
            occupiedCells = new
            {
                status, count, truncated,
                cells = cells.EnumerateArray().Select(ReadSpatialPoint).ToArray(),
                bounds = occupiedBounds
            }
        });
    }

    private static string ReadGridType(JsonElement source, string key) =>
        ReadSpatialChoice(source, key, "square", "hex_horizontal", "hex_vertical", "gridless", "isometric", "unsupported");

    private static string ReadSpatialChoice(JsonElement source, string key, params string[] choices)
    {
        string value = ReadString(source.GetProperty(key));
        return choices.Contains(value, StringComparer.Ordinal) ? value : throw new JsonException("Unexpected native spatial status.");
    }

    private static double ReadSpatialNumber(JsonElement value)
    {
        double number = value.GetDouble();
        return double.IsFinite(number) ? number : throw new JsonException("Expected finite native number.");
    }

    private static double? ReadNullableSpatialNumber(JsonElement source, string key)
    {
        var value = source.GetProperty(key);
        return value.ValueKind == JsonValueKind.Null ? null : ReadSpatialNumber(value);
    }

    private static object ReadSpatialPoint(JsonElement point) => new
    {
        x = point.GetProperty("x").GetInt32(),
        y = point.GetProperty("y").GetInt32()
    };

    private static object? ReadSpatialBounds(JsonElement bounds) => bounds.ValueKind == JsonValueKind.Null ? null : new
    {
        x = bounds.GetProperty("x").GetInt32(),
        y = bounds.GetProperty("y").GetInt32(),
        width = bounds.GetProperty("width").GetInt32(),
        height = bounds.GetProperty("height").GetInt32()
    };
}
