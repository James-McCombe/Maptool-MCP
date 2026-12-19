// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol.Snapshots;

/// <summary>Maintains the supported, in-memory portion of the campaign snapshot.</summary>
public sealed class CampaignStateCache(CampaignDto campaign)
{
    public CampaignDto Campaign { get; } = campaign ?? throw new ArgumentNullException(nameof(campaign));

    /// <returns>A state-change description, or null for unsupported/non-state messages.</returns>
    public string? Apply(Message message)
    {
        ArgumentNullException.ThrowIfNull(message);
        switch (message.MessageTypeCase)
        {
            case Message.MessageTypeOneofCase.PutZoneMsg:
            {
                var updated = message.PutZoneMsg.Zone;
                var previous = FindZone(updated.Id);
                ReplaceZone(updated);
                return $"Map {updated.Id}: {(previous is null ? "created" : "replaced")}; name '{previous?.Name ?? "<none>"}' -> '{updated.Name}' ({updated.Tokens.Count} tokens).";
            }
            case Message.MessageTypeOneofCase.RemoveZoneMsg:
            {
                var removed = FindZone(message.RemoveZoneMsg.ZoneGuid);
                for (var i = Campaign.Zones.Count - 1; i >= 0; i--)
                    if (Campaign.Zones[i].Id == message.RemoveZoneMsg.ZoneGuid) Campaign.Zones.RemoveAt(i);
                return $"Map {message.RemoveZoneMsg.ZoneGuid}: {(removed is null ? "already absent" : $"removed '{removed.Name}' and its {removed.Tokens.Count} tokens")}.";
            }
            case Message.MessageTypeOneofCase.RenameZoneMsg:
            {
                var zone = FindZone(message.RenameZoneMsg.ZoneGuid);
                if (zone is null) return $"Map {message.RenameZoneMsg.ZoneGuid}: rename ignored because map is not cached.";
                var before = zone.Name;
                zone.Name = message.RenameZoneMsg.Name;
                return $"Map {zone.Id}: name '{before}' -> '{zone.Name}'.";
            }
            case Message.MessageTypeOneofCase.PutTokenMsg:
            {
                var update = message.PutTokenMsg;
                return UpsertToken(update.ZoneGuid, update.Token, "created/replaced");
            }
            case Message.MessageTypeOneofCase.EditTokenMsg:
            {
                var update = message.EditTokenMsg;
                return UpsertToken(update.ZoneGuid, update.Token, "edited/replaced");
            }
            case Message.MessageTypeOneofCase.RemoveTokenMsg:
                return RemoveToken(message.RemoveTokenMsg.ZoneGuid, message.RemoveTokenMsg.TokenGuid);
            case Message.MessageTypeOneofCase.RemoveTokensMsg:
            {
                var update = message.RemoveTokensMsg;
                return string.Join(" ", update.TokenGuid.Select(id => RemoveToken(update.ZoneGuid, id)));
            }
            case Message.MessageTypeOneofCase.UpdateTokenPropertyMsg:
                return ApplyTokenUpdate(message.UpdateTokenPropertyMsg);
            case Message.MessageTypeOneofCase.UpdateInitiativeMsg:
                return ApplyInitiative(message.UpdateInitiativeMsg);
            case Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg:
                return ApplyTokenInitiative(message.UpdateTokenInitiativeMsg);
            default:
                return null;
        }
    }

    private string UpsertToken(string mapId, TokenDto updated, string operation)
    {
        var zone = FindZone(mapId);
        if (zone is null) return $"Map {mapId}: token {updated.Id} {operation} ignored because map is not cached.";
        var index = FindTokenIndex(zone, updated.Id);
        var previous = index >= 0 ? zone.Tokens[index] : null;
        if (index >= 0) zone.Tokens[index] = updated;
        else zone.Tokens.Add(updated);
        var details = $"name '{previous?.Name ?? "<none>"}' -> '{updated.Name}', position ({previous?.X.ToString() ?? "?"},{previous?.Y.ToString() ?? "?"}) -> ({updated.X},{updated.Y}), layer '{previous?.Layer ?? "?"}' -> '{updated.Layer}'";
        if (previous is not null)
        {
            var propertyChanges = previous.Properties.Keys.Union(updated.Properties.Keys)
                .Where(key => previous.Properties.GetValueOrDefault(key) != updated.Properties.GetValueOrDefault(key))
                .Select(key => $"{key} '{previous.Properties.GetValueOrDefault(key, "<absent>")}' -> '{updated.Properties.GetValueOrDefault(key, "<absent>")}'")
                .ToArray();
            if (propertyChanges.Length > 0) details += ", properties: " + string.Join("; ", propertyChanges);
        }
        return $"Map {mapId}, token {updated.Id}: {operation}; {details}.";
    }

    private string RemoveToken(string mapId, string tokenId)
    {
        var zone = FindZone(mapId);
        var index = zone is null ? -1 : FindTokenIndex(zone, tokenId);
        if (zone is null || index < 0) return $"Map {mapId}, token {tokenId}: removal ignored because it is not cached.";
        var token = zone.Tokens[index];
        zone.Tokens.RemoveAt(index);
        return $"Map {mapId}, token {tokenId}: removed '{token.Name}'.";
    }

    private string? ApplyTokenUpdate(UpdateTokenPropertyMsg message)
    {
        var zone = FindZone(message.ZoneGuid);
        var token = zone?.Tokens.FirstOrDefault(item => item.Id == message.TokenGuid);
        if (zone is null || token is null)
            return $"Map {message.ZoneGuid}, token {message.TokenGuid}: {message.Property} update ignored because the target is not cached.";

        var values = message.Values;
        string? before;
        string? after;
        switch (message.Property)
        {
            case TokenUpdateDto.SetProperty when values.Count >= 2:
            {
                var key = values[0].StringValue;
                before = token.Properties.GetValueOrDefault(key, "<absent>");
                after = values[1].StringValue;
                token.Properties[key] = after;
                return $"Map {zone.Id}, token {token.Id}, property {key}: '{before}' -> '{after}'.";
            }
            case TokenUpdateDto.ResetProperty when values.Count >= 1:
            {
                var key = values[0].StringValue;
                before = token.Properties.GetValueOrDefault(key, "<absent>");
                token.Properties.Remove(key);
                return $"Map {zone.Id}, token {token.Id}, property {key}: '{before}' -> <absent>.";
            }
            case TokenUpdateDto.SetState when values.Count >= 2:
            {
                var key = values[0].StringValue;
                before = token.State.TryGetValue(key, out var oldState) ? StateText(oldState) : "<absent>";
                var newState = ToTokenState(values[1]);
                token.State[key] = newState;
                return $"Map {zone.Id}, token {token.Id}, state {key}: '{before}' -> '{StateText(newState)}'.";
            }
            case TokenUpdateDto.SetAllStates when values.Count >= 1:
            {
                before = string.Join(", ", token.State.Select(pair => $"{pair.Key}={StateText(pair.Value)}"));
                var newState = ToTokenState(values[0]);
                foreach (var key in token.State.Keys.ToArray()) token.State[key] = newState.Clone();
                after = string.Join(", ", token.State.Select(pair => $"{pair.Key}={StateText(pair.Value)}"));
                return $"Map {zone.Id}, token {token.Id}: all states '{before}' -> '{after}'.";
            }
            case TokenUpdateDto.SetX when values.Count >= 1:
                before = token.X.ToString(); token.X = values[0].IntValue;
                return PositionLog(zone, token, before, token.X.ToString(), "X");
            case TokenUpdateDto.SetY when values.Count >= 1:
                before = token.Y.ToString(); token.Y = values[0].IntValue;
                return PositionLog(zone, token, before, token.Y.ToString(), "Y");
            case TokenUpdateDto.SetXy when values.Count >= 2:
                before = $"({token.X},{token.Y})"; token.X = values[0].IntValue; token.Y = values[1].IntValue;
                after = $"({token.X},{token.Y})";
                return $"Map {zone.Id}, token {token.Id}: position {before} -> {after}.";
            case TokenUpdateDto.SetLayer when values.Count >= 1:
                before = token.Layer; token.Layer = values[0].StringValue;
                return $"Map {zone.Id}, token {token.Id}: layer '{before}' -> '{token.Layer}'.";
            case TokenUpdateDto.SetName when values.Count >= 1:
                before = token.Name; token.Name = values[0].StringValue;
                return $"Map {zone.Id}, token {token.Id}: name '{before}' -> '{token.Name}'.";
            default:
                return null;
        }
    }

    private string? ApplyInitiative(UpdateInitiativeMsg message)
    {
        if (message.List is null) return null;
        var list = message.List;
        var zone = FindZone(list.ZoneId);
        if (zone is null) return $"Initiative for map {list.ZoneId}: ignored because map is not cached.";
        var before = zone.Initiative is null ? "<none>" : $"round {zone.Initiative.Round}, current {zone.Initiative.Current}, {zone.Initiative.Tokens.Count} entries";
        zone.Initiative = list;
        var after = $"round {list.Round}, current {list.Current}, {list.Tokens.Count} entries";
        return $"Map {zone.Id}: initiative {before} -> {after}.";
    }

    private string ApplyTokenInitiative(UpdateTokenInitiativeMsg message)
    {
        var zone = FindZone(message.ZoneGuid);
        var initiative = zone?.Initiative;
        if (zone is null || initiative is null) return $"Map {message.ZoneGuid}, token {message.TokenGuid}: initiative update ignored because no list is cached.";
        var index = message.Index;
        if (index < 0 || index >= initiative.Tokens.Count)
            return $"Map {zone.Id}, token {message.TokenGuid}: initiative update ignored because index {index} is out of range.";
        if (!string.Equals(initiative.Tokens[index].TokenId, message.TokenGuid, StringComparison.OrdinalIgnoreCase))
        {
            var matches = initiative.Tokens.Select((entry, i) => (entry, i))
                .Where(pair => string.Equals(pair.entry.TokenId, message.TokenGuid, StringComparison.OrdinalIgnoreCase))
                .Select(pair => pair.i).ToArray();
            if (matches.Length != 1) return $"Map {zone.Id}, token {message.TokenGuid}: initiative update ignored because entry identity is ambiguous or missing.";
            index = matches[0];
        }
        var entry = initiative.Tokens[index];
        var before = $"holding={entry.Holding}, state='{entry.State ?? "<none>"}'";
        entry.Holding = message.IsHolding;
        entry.State = message.State;
        return $"Map {zone.Id}, token {message.TokenGuid}: initiative entry {before} -> holding={entry.Holding}, state='{entry.State ?? "<none>"}'.";
    }

    private string PositionLog(ZoneDto zone, TokenDto token, string before, string after, string axis)
        => $"Map {zone.Id}, token {token.Id}: {axis} {before} -> {after}; position now ({token.X},{token.Y}).";

    private static TokenDto.Types.State ToTokenState(TokenPropertyValueDto value)
        => value.ValueTypeCase switch
        {
            TokenPropertyValueDto.ValueTypeOneofCase.BoolValue => new TokenDto.Types.State { BoolValue = value.BoolValue },
            TokenPropertyValueDto.ValueTypeOneofCase.DoubleValue => new TokenDto.Types.State { DoubleValue = value.DoubleValue },
            _ => throw new InvalidDataException("MapTool sent an invalid state value.")
        };

    private static string StateText(TokenDto.Types.State state)
        => state.StateTypeCase switch
        {
            TokenDto.Types.State.StateTypeOneofCase.BoolValue => state.BoolValue.ToString(),
            TokenDto.Types.State.StateTypeOneofCase.DoubleValue => state.DoubleValue.ToString(System.Globalization.CultureInfo.InvariantCulture),
            _ => "<unset>"
        };

    private ZoneDto? FindZone(string id) => Campaign.Zones.FirstOrDefault(zone => zone.Id == id);
    private static int FindTokenIndex(ZoneDto zone, string id)
    {
        for (var i = 0; i < zone.Tokens.Count; i++)
            if (zone.Tokens[i].Id == id) return i;
        return -1;
    }

    private void ReplaceZone(ZoneDto zone)
    {
        var index = -1;
        for (var i = 0; i < Campaign.Zones.Count; i++)
            if (Campaign.Zones[i].Id == zone.Id) { index = i; break; }
        if (index < 0) Campaign.Zones.Add(zone);
        else Campaign.Zones[index] = zone;
    }
}
