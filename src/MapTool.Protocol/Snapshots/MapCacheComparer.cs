// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using Maptool;

namespace MapTool.Protocol.Snapshots;

public sealed record CacheDifference(string Field, object? Cached, object? Authoritative, bool IncrementallyTracked);
public sealed record MapCacheComparison(string MapId, IReadOnlyList<CacheDifference> Differences)
{
    public bool Matches => Differences.Count == 0;
}

/// <summary>Compares stored DTO fields without interpreting game-system values.</summary>
public static class MapCacheComparer
{
    private const string TrackedTokenFields = "id name x y last_x last_y layer token_type token_shape property_type snap_to_grid snap_to_scale scale_x scale_y facing owner_list owner_type is_visible visible_only_to_owner is_always_visible has_sight sight_type terrain_modifier terrain_modifier_operation terrain_modifiers_ignored properties state macro_properties";

    public static MapCacheComparison Compare(ZoneDto? cached, ZoneDto authoritative)
    {
        ArgumentNullException.ThrowIfNull(authoritative);
        var differences = new List<CacheDifference>();
        // Keep results independent of later incoming updates.
        cached = cached?.Clone();
        authoritative = authoritative.Clone();
        void Add(string field, object? before, object? after, bool tracked = true)
        {
            if (!Equals(before, after)) differences.Add(new(field, before, after, tracked));
        }
        void Fields(string path, IMessage before, IMessage after, string tracked, params string[] excluded)
        {
            var trackedFields = tracked.Split(' ');
            foreach (var field in before.Descriptor.Fields.InFieldNumberOrder())
            {
                if (excluded.Contains(field.Name)) continue;
                Add(path + field.Name, field.Accessor.GetValue(before), field.Accessor.GetValue(after),
                    trackedFields.Contains(field.Name));
            }
        }
        if (cached is null)
        {
            Add("map", null, authoritative);
            return new(authoritative.Id, differences);
        }
        Fields("map.", cached, authoritative, "id name is_visible", "tokens", "initiative");
        var beforeTokens = cached.Tokens.ToDictionary(t => t.Id);
        var afterTokens = authoritative.Tokens.ToDictionary(t => t.Id);
        foreach (var id in beforeTokens.Keys.Union(afterTokens.Keys).Order(StringComparer.Ordinal))
        {
            var before = beforeTokens.GetValueOrDefault(id);
            var after = afterTokens.GetValueOrDefault(id);
            var path = $"token {id}.";
            if (before is null || after is null)
            {
                Add(path + "existence", before, after);
                continue;
            }
            // These native collections represent sets; compare normalized copies.
            foreach (var token in new[] { before, after })
            {
                var owners = token.OwnerList.Order(StringComparer.Ordinal).ToArray();
                token.OwnerList.Clear();
                token.OwnerList.Add(owners);
                var terrain = token.TerrainModifiersIgnored.Order().ToArray();
                token.TerrainModifiersIgnored.Clear();
                token.TerrainModifiersIgnored.Add(terrain);
            }
            Fields(path, before, after, TrackedTokenFields, "properties", "state");
            foreach (var key in before.Properties.Keys.Union(after.Properties.Keys).Order(StringComparer.Ordinal))
                Add(path + $"properties[{key}]", before.Properties.GetValueOrDefault(key), after.Properties.GetValueOrDefault(key));
            foreach (var key in before.State.Keys.Union(after.State.Keys).Order(StringComparer.Ordinal))
                Add(path + $"state[{key}]", before.State.GetValueOrDefault(key), after.State.GetValueOrDefault(key));
        }
        if (cached.Initiative is null || authoritative.Initiative is null)
            Add("initiative", cached.Initiative, authoritative.Initiative);
        else
        {
            Fields("initiative.", cached.Initiative, authoritative.Initiative, "current round zone_id hide_npc", "tokens");
            var before = cached.Initiative.Tokens;
            var after = authoritative.Initiative.Tokens;
            for (var i = 0; i < Math.Max(before.Count, after.Count); i++)
            {
                var oldEntry = before.ElementAtOrDefault(i);
                var newEntry = after.ElementAtOrDefault(i);
                if (oldEntry is null || newEntry is null) Add($"initiative[{i}]", oldEntry, newEntry);
                else Fields($"initiative[{i}].", oldEntry, newEntry, "token_id holding state");
            }
        }
        return new(authoritative.Id, differences);
    }
}
