// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static bool IsActivityType(string type) =>
        type is "token_added" or "token_removed" or "token_updated" or "token_moved" or "initiative_updated";

    private static bool TryReadActivityFilters(IDictionary<string, JsonElement> arguments,
        Dictionary<string, object> parameters)
    {
        foreach (var key in new[] { "types", "properties" })
        {
            if (!arguments.TryGetValue(key, out var value)) continue;
            if (value.ValueKind != JsonValueKind.Array ||
                value.GetArrayLength() < 1 || value.GetArrayLength() > (key == "types" ? 5 : 16))
                return false;
            var names = new HashSet<string>(StringComparer.Ordinal);
            foreach (var item in value.EnumerateArray())
            {
                if (!NonBlankString(item)) return false;
                string name = item.GetString()!;
                if ((key == "types" ? !IsActivityType(name) : name.Length > 256) || !names.Add(name))
                    return false;
            }
            parameters.Add(key, names.ToArray());
        }
        if (arguments.TryGetValue("tokenId", out var token))
        {
            if (!NonBlankString(token)) return false;
            parameters.Add("tokenId", token.GetString()!);
        }
        if (arguments.TryGetValue("propertyChangesOnly", out var changesOnly))
        {
            if (changesOnly.ValueKind is not (JsonValueKind.True or JsonValueKind.False)) return false;
            parameters.Add("propertyChangesOnly", changesOnly.GetBoolean());
        }
        return true;
    }

    private static void ProjectActivityPropertyChanges(JsonElement entry, Dictionary<string, JsonElement> observation,
        string type, Dictionary<string, object> parameters)
    {
        if (parameters.TryGetValue("types", out var types) &&
            !((string[])types).Contains(type, StringComparer.Ordinal))
            throw new JsonException("Unexpected activity type filter result.");
        if (parameters.TryGetValue("tokenId", out var token) &&
            !MatchesString(entry, "tokenId", (string)token) &&
            !(type == "initiative_updated" && MatchesString(entry, "previousTokenId", (string)token)))
            throw new JsonException("Unexpected activity token filter result.");

        bool changesOnly = parameters.TryGetValue("propertyChangesOnly", out var filter) && (bool)filter;
        if (type is not ("token_updated" or "token_moved"))
        {
            if (changesOnly) throw new JsonException("Unexpected activity property filter result.");
            return;
        }
        string comparison = ReadSpatialChoice(entry, "propertyComparison", "unchanged", "changed", "incomplete");
        var names = entry.GetProperty("changedProperties");
        if (names.GetArrayLength() > 32)
            throw new JsonException("Unexpected native property names.");
        var changed = names.EnumerateArray().Select(ReadString).ToArray();
        int size = changed.Sum(name => name.Length);
        if (changed.Any(name => name.Length is < 1 or > 256) || size > 4096 ||
            !changed.SequenceEqual(changed.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal)) ||
            (comparison == "changed" && changed.Length == 0) ||
            (comparison == "unchanged" && (changed.Length != 0 || changesOnly)))
            throw new JsonException("Unexpected native property comparison.");
        observation.Add("propertyComparison", JsonSerializer.SerializeToElement(comparison));
        observation.Add("changedProperties", JsonSerializer.SerializeToElement(changed));

        if (!parameters.TryGetValue("properties", out var properties)) return;
        var requested = new HashSet<string>((string[])properties, StringComparer.Ordinal);
        requested.IntersectWith(changed);
        var changes = new List<object>();
        var details = entry.GetProperty("propertyChanges");
        if (details.GetArrayLength() > 32) throw new JsonException("Unexpected native property detail count.");
        foreach (var detail in details.EnumerateArray())
        {
            string name = ReadString(detail.GetProperty("name"));
            if (!((string[])properties).Contains(name, StringComparer.Ordinal)) continue;
            if (!requested.Remove(name)) throw new JsonException("Unexpected native property detail name.");
            var previous = ProjectActivityPropertySide(detail.GetProperty("previous"), ref size);
            var current = ProjectActivityPropertySide(detail.GetProperty("current"), ref size);
            if (previous["state"] != "omitted" && previous.SequenceEqual(current))
                throw new JsonException("Unexpected unchanged native property detail.");
            changes.Add(new { name, previous, current });
        }
        if (requested.Count != 0 || size > 4096)
            throw new JsonException("Unexpected native property detail size or coverage.");
        observation.Add("propertyChanges", JsonSerializer.SerializeToElement(changes));
    }

    private static Dictionary<string, string> ProjectActivityPropertySide(JsonElement side, ref int size)
    {
        string state = ReadSpatialChoice(side, "state", "absent", "null", "value", "omitted");
        var projected = new Dictionary<string, string> { ["state"] = state };
        if (state == "value")
        {
            string value = ReadString(side.GetProperty("value"));
            if (value.Length > 512) throw new JsonException("Unexpected native property value size.");
            size += value.Length;
            projected.Add("value", value);
        }
        return projected;
    }

    private static void ValidateHistoryPage(Dictionary<string, JsonElement> projected, int count, int limit, string? after)
    {
        string cursor = ReadString(projected["nextCursor"]);
        bool hasMore = projected["hasMore"].GetBoolean();
        bool gap = projected["gap"].GetBoolean();
        string reason = ReadString(projected["gapReason"]);
        if (string.IsNullOrWhiteSpace(cursor) || cursor.Length > 200 ||
            reason is not ("none" or "initial_truncated" or "history_expired" or "cursor_reset") ||
            gap != (reason != "none") || count > limit ||
            (hasMore && (after is null || count != limit || cursor == after)) ||
            (reason == "initial_truncated" && after is not null) ||
            (reason is "history_expired" or "cursor_reset" && after is null) ||
            (reason == "cursor_reset" && (count != 0 || hasMore)))
            throw new JsonException("Unexpected native history page.");
    }
}
