// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using ValueKind = Maptool.TokenPropertyValueDto.ValueTypeOneofCase;

namespace MapTool.Protocol.Snapshots;

/// <summary>Maintains the supported, in-memory portion of the campaign snapshot.</summary>
public sealed class CampaignStateCache(CampaignDto campaign)
{
    public CampaignDto Campaign { get; } = campaign ?? throw new ArgumentNullException(nameof(campaign));
    internal Dictionary<string, AddOnLibrarySummary> AddOnLibraries { get; } = new(StringComparer.OrdinalIgnoreCase);

    /// <returns>A state-change description, or null for unsupported/non-state messages.</returns>
    public string? Apply(Message message) => Apply(message, out _);

    public string? Apply(Message message, out bool warning) => ApplyCore(message, out warning, true);

    /// <summary>Applies every message in order and reports change status without filtering it.</summary>
    public CampaignObservation Observe(Message message)
    {
        ArgumentNullException.ThrowIfNull(message);
        // The cache may retain DTOs from the incoming message and mutate them on later updates.
        // Keep the observation independent so a retained event still describes its original data.
        var original = message.Clone();
        // Only capture the affected record. Protobuf clones retain immutable property strings.
        var before = ObservationTarget(message) switch
        {
            TokenDto token => token.Clone(),
            InitiativeListDto initiative => initiative.Clone(),
            var target => target
        };
        var description = ApplyCore(message, out var warning, false);
        var after = ObservationTarget(message);
        var unchanged = !warning && before is not null && before.Equals(after);
        var properties = new List<ObservedProperty>();
        if (!warning && before is TokenDto previous && after is TokenDto current)
        {
            if (message.UpdateTokenPropertyMsg is { } update &&
                update.Property is TokenUpdateDto.SetProperty or TokenUpdateDto.ResetProperty &&
                update.Values.Count > 0)
            {
                var key = update.Values[0].StringValue;
                var oldKey = previous.Properties.Keys.FirstOrDefault(k => string.Equals(k, key, StringComparison.OrdinalIgnoreCase));
                var newKey = current.Properties.Keys.FirstOrDefault(k => string.Equals(k, key, StringComparison.OrdinalIgnoreCase));
                properties.Add(new ObservedProperty(key, oldKey is null ? null : previous.Properties[oldKey],
                    newKey is null ? null : current.Properties[newKey], oldKey));
            }
            else if (message.MessageTypeCase is Message.MessageTypeOneofCase.PutTokenMsg or Message.MessageTypeOneofCase.EditTokenMsg)
            {
                foreach (var key in previous.Properties.Keys.Union(current.Properties.Keys))
                {
                    var oldValue = previous.Properties.GetValueOrDefault(key);
                    var newValue = current.Properties.GetValueOrDefault(key);
                    if (oldValue != newValue) properties.Add(new ObservedProperty(key, oldValue, newValue));
                }
            }
        }
        return new CampaignObservation(original, description ??
            $"Unhandled {message.MessageTypeCase}; campaign cache may be incomplete for this operation.",
            warning || description is null, unchanged, properties);
    }

    private object? ObservationTarget(Message message)
    {
        switch (message.MessageTypeCase)
        {
            case Message.MessageTypeOneofCase.UpdateTokenPropertyMsg:
                var update = message.UpdateTokenPropertyMsg;
                return FindZone(update.ZoneGuid)?.Tokens.FirstOrDefault(t => t.Id == update.TokenGuid);
            case Message.MessageTypeOneofCase.PutTokenMsg:
                return FindZone(message.PutTokenMsg.ZoneGuid)?.Tokens.FirstOrDefault(t => t.Id == message.PutTokenMsg.Token.Id);
            case Message.MessageTypeOneofCase.EditTokenMsg:
                return FindZone(message.EditTokenMsg.ZoneGuid)?.Tokens.FirstOrDefault(t => t.Id == message.EditTokenMsg.Token.Id);
            case Message.MessageTypeOneofCase.UpdateInitiativeMsg:
                return FindZone(message.UpdateInitiativeMsg.List?.ZoneId ?? "")?.Initiative;
            case Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg:
                return FindZone(message.UpdateTokenInitiativeMsg.ZoneGuid)?.Initiative;
            case Message.MessageTypeOneofCase.RenameZoneMsg:
                return FindZone(message.RenameZoneMsg.ZoneGuid)?.Name;
            case Message.MessageTypeOneofCase.SetZoneVisibilityMsg:
                return FindZone(message.SetZoneVisibilityMsg.ZoneGuid)?.IsVisible;
            case Message.MessageTypeOneofCase.UpdateCampaignMsg:
                return Campaign.Properties;
            default:
                return null;
        }
    }

    private string? ApplyCore(Message message, out bool warning, bool includePropertyDetails)
    {
        warning = false;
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
                return UpsertToken(update.ZoneGuid, update.Token, "created/replaced", includePropertyDetails);
            }
            case Message.MessageTypeOneofCase.EditTokenMsg:
            {
                var update = message.EditTokenMsg;
                return UpsertToken(update.ZoneGuid, update.Token, "edited/replaced", includePropertyDetails);
            }
            case Message.MessageTypeOneofCase.RemoveTokenMsg:
                return RemoveToken(message.RemoveTokenMsg.ZoneGuid, message.RemoveTokenMsg.TokenGuid);
            case Message.MessageTypeOneofCase.RemoveTokensMsg:
            {
                var update = message.RemoveTokensMsg;
                return string.Join(" ", update.TokenGuid.Select(id => RemoveToken(update.ZoneGuid, id)));
            }
            case Message.MessageTypeOneofCase.UpdateTokenPropertyMsg:
                return ApplyTokenUpdate(message.UpdateTokenPropertyMsg, out warning, includePropertyDetails);
            case Message.MessageTypeOneofCase.StartTokenMoveMsg:
            case Message.MessageTypeOneofCase.UpdateTokenMoveMsg:
            case Message.MessageTypeOneofCase.ToggleTokenMoveWaypointMsg:
            case Message.MessageTypeOneofCase.StopTokenMoveMsg:
                return $"Transient movement preview: {message.MessageTypeCase}.";
            case Message.MessageTypeOneofCase.UpdateCampaignMsg:
                if (message.UpdateCampaignMsg.Properties is null)
                {
                    warning = true;
                    return "Malformed UpdateCampaignMsg: campaign properties missing.";
                }
                Campaign.Properties = message.UpdateCampaignMsg.Properties;
                return "Campaign property definitions replaced.";
            case Message.MessageTypeOneofCase.UpdateCampaignMacrosMsg:
                Campaign.MacroButtonProperties.Clear();
                Campaign.MacroButtonProperties.Add(message.UpdateCampaignMacrosMsg.Macros.Select(m => m.Clone()));
                return "Campaign macros replaced.";
            case Message.MessageTypeOneofCase.UpdateGmMacrosMsg:
                Campaign.GmMacroButtonProperties.Clear();
                Campaign.GmMacroButtonProperties.Add(message.UpdateGmMacrosMsg.Macros.Select(m => m.Clone()));
                return "GM macros replaced.";
            case Message.MessageTypeOneofCase.AddAddOnLibraryMsg:
                foreach (var library in message.AddAddOnLibraryMsg.AddOns)
                    AddOnLibraries[library.Namespace] = new(library.Namespace, library.Version, library.AssetKey);
                return "Add-on library references updated.";
            case Message.MessageTypeOneofCase.RemoveAddOnLibraryMsg:
                foreach (var libraryNamespace in message.RemoveAddOnLibraryMsg.Namespaces)
                    AddOnLibraries.Remove(libraryNamespace);
                return "Add-on library references removed.";
            case Message.MessageTypeOneofCase.RemoveAllAddOnLibrariesMsg:
                AddOnLibraries.Clear();
                return "Add-on library references cleared.";
            case Message.MessageTypeOneofCase.SetZoneVisibilityMsg:
            {
                var update = message.SetZoneVisibilityMsg;
                var zone = FindZone(update.ZoneGuid);
                if (zone is null)
                {
                    warning = true;
                    return $"Map {update.ZoneGuid}: visibility update ignored because map is not cached.";
                }
                zone.IsVisible = update.IsVisible;
                return $"Map {zone.Id}: visibility set to {zone.IsVisible}.";
            }
            case Message.MessageTypeOneofCase.UpdateInitiativeMsg:
                return ApplyInitiative(message.UpdateInitiativeMsg);
            case Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg:
                return ApplyTokenInitiative(message.UpdateTokenInitiativeMsg, out warning);
            default:
                return null;
        }
    }

    private string UpsertToken(string mapId, TokenDto updated, string operation, bool includePropertyDetails)
    {
        var zone = FindZone(mapId);
        if (zone is null) return $"Map {mapId}: token {updated.Id} {operation} ignored because map is not cached.";
        var index = FindTokenIndex(zone, updated.Id);
        var previous = index >= 0 ? zone.Tokens[index] : null;
        if (index >= 0) zone.Tokens[index] = updated;
        else zone.Tokens.Add(updated);
        var details = $"name '{previous?.Name ?? "<none>"}' -> '{updated.Name}', position ({previous?.X.ToString() ?? "?"},{previous?.Y.ToString() ?? "?"}) -> ({updated.X},{updated.Y}), layer '{previous?.Layer ?? "?"}' -> '{updated.Layer}'";
        if (includePropertyDetails && previous is not null)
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

    private string ApplyTokenUpdate(UpdateTokenPropertyMsg message, out bool warning, bool includePropertyDetails)
    {
        var values = message.Values;
        var context = $"Map {message.ZoneGuid}, token {message.TokenGuid}";
        var operation = $"{Enum.GetName(message.Property) ?? "Unknown"} ({(int)message.Property})";
        var argumentTypes = string.Join(", ", values.Select(value => value.ValueTypeCase));
        bool Matches(params ValueKind[] kinds) =>
            values.Count == kinds.Length && values.Select(value => value.ValueTypeCase).SequenceEqual(kinds);
        bool StateValue(int index) =>
            values[index].ValueTypeCase == ValueKind.BoolValue ||
            (values[index].ValueTypeCase == ValueKind.DoubleValue && double.IsFinite(values[index].DoubleValue));

        // Validate the complete argument list before applying any part of a compound operation.
        bool? valid = message.Property switch
        {
            TokenUpdateDto.SaveMacro => Matches(ValueKind.Macros) && values[0].Macros.Macros.Count > 0,
            TokenUpdateDto.SaveMacroList => Matches(ValueKind.Macros, ValueKind.BoolValue),
            TokenUpdateDto.DeleteMacro => Matches(ValueKind.IntValue),
            TokenUpdateDto.SetProperty => Matches(ValueKind.StringValue, ValueKind.StringValue),
            TokenUpdateDto.ResetProperty or TokenUpdateDto.SetName or TokenUpdateDto.SetPropertyType or
                TokenUpdateDto.AddOwner or TokenUpdateDto.SetSightType => Matches(ValueKind.StringValue),
            TokenUpdateDto.SetState => values.Count == 2 && values[0].ValueTypeCase == ValueKind.StringValue && StateValue(1),
            TokenUpdateDto.SetAllStates => values.Count == 1 && StateValue(0),
            TokenUpdateDto.SetX or TokenUpdateDto.SetY or TokenUpdateDto.SetFacing => Matches(ValueKind.IntValue),
            TokenUpdateDto.SetXy => Matches(ValueKind.IntValue, ValueKind.IntValue),
            TokenUpdateDto.SetSnapToGridAndXy => Matches(ValueKind.BoolValue, ValueKind.IntValue, ValueKind.IntValue),
            TokenUpdateDto.SetPc or TokenUpdateDto.SetNpc or TokenUpdateDto.ClearAllOwners or
                TokenUpdateDto.RemoveFacing => Matches(),
            TokenUpdateDto.SetSnapToGrid or TokenUpdateDto.SetSnapToScale or TokenUpdateDto.SetOwnedByAll or
                TokenUpdateDto.SetVisible or TokenUpdateDto.SetVisibleOnlyToOwner or TokenUpdateDto.SetIsAlwaysVisible or
                TokenUpdateDto.SetHasSight => Matches(ValueKind.BoolValue),
            TokenUpdateDto.SetLayer => Matches(ValueKind.StringValue) && IsLayer(values[0].StringValue),
            TokenUpdateDto.SetShape => Matches(ValueKind.StringValue) && IsShape(values[0].StringValue),
            TokenUpdateDto.SetLayerShape => Matches(ValueKind.StringValue, ValueKind.StringValue) &&
                IsLayer(values[0].StringValue) && IsShape(values[1].StringValue),
            TokenUpdateDto.SetScaleX or TokenUpdateDto.SetScaleY or TokenUpdateDto.SetTerrainModifier =>
                Matches(ValueKind.DoubleValue) && double.IsFinite(values[0].DoubleValue),
            TokenUpdateDto.SetScaleXy => Matches(ValueKind.DoubleValue, ValueKind.DoubleValue) &&
                values.All(value => double.IsFinite(value.DoubleValue)),
            TokenUpdateDto.SetTerrainModifierOperation => Matches(ValueKind.StringValue) && IsTerrainOperation(values[0].StringValue),
            TokenUpdateDto.SetTerrainModifiersIgnored => Matches(ValueKind.StringValues) &&
                values[0].StringValues.Values.All(IsTerrainOperation),
            _ => null
        };
        warning = true;
        if (valid is null)
            return $"{context}: unsupported persistent token operation {operation}, argument types [{argumentTypes}]; cached attributes may be stale.";
        if (!valid.Value)
            return $"{context}: malformed token operation {operation}, argument types [{argumentTypes}]; update ignored, cached attributes may be stale.";

        var zone = FindZone(message.ZoneGuid);
        var token = zone?.Tokens.FirstOrDefault(item => item.Id == message.TokenGuid);
        if (zone is null || token is null)
            return $"{context}: {operation} update ignored because the target is not cached.";
        if (message.Property == TokenUpdateDto.SetAllStates && Campaign.Properties is null)
            return $"{context}: {operation} ignored because campaign state definitions are unavailable.";

        warning = false;
        switch (message.Property)
        {
            case TokenUpdateDto.SaveMacro:
                var macro = values[0].Macros.Macros[0];
                token.MacroProperties[macro.Index] = macro.Clone();
                break;
            case TokenUpdateDto.SaveMacroList:
                if (values[1].BoolValue) token.MacroProperties.Clear();
                foreach (var item in values[0].Macros.Macros)
                    // Java String.trim removes code units up to and including ASCII space.
                    if (item.Label.Any(c => c > ' ') && item.Command.Any(c => c > ' '))
                        token.MacroProperties[item.Index] = item.Clone();
                break;
            case TokenUpdateDto.DeleteMacro:
                token.MacroProperties.Remove(values[0].IntValue);
                break;
            case TokenUpdateDto.SetProperty:
            case TokenUpdateDto.ResetProperty:
            {
                var key = values[0].StringValue;
                var matchingKeys = token.Properties.Keys.Where(k => string.Equals(k, key, StringComparison.OrdinalIgnoreCase)).ToArray();
                var before = matchingKeys.Length == 0 ? "<absent>" : token.Properties[matchingKeys[0]];
                foreach (var existing in matchingKeys) token.Properties.Remove(existing);
                if (message.Property == TokenUpdateDto.ResetProperty)
                    return includePropertyDetails ? $"{context}, property {key}: '{before}' -> <absent>." : $"{context}, property update.";
                var after = values[1].StringValue;
                // Native CaseInsensitiveHashMap replaces the raw key spelling on assignment.
                token.Properties[key] = after;
                return includePropertyDetails ? $"{context}, property {key}: '{before}' -> '{after}'." : $"{context}, property update.";
            }
            case TokenUpdateDto.SetState:
            {
                var key = values[0].StringValue;
                var before = token.State.TryGetValue(key, out var oldState) ? StateText(oldState) : "<absent>";
                AssignState(token, key, values[1]);
                var after = token.State.TryGetValue(key, out var newState) ? StateText(newState) : "<absent>";
                return $"{context}, state {key}: '{before}' -> '{after}'.";
            }
            case TokenUpdateDto.SetAllStates:
                // The native operation visits campaign-defined Boolean overlays, including absent states.
                foreach (var state in Campaign.Properties.TokenStates)
                    if (state.Common is not null) AssignState(token, state.Common.Name, values[0]);
                break;
            case TokenUpdateDto.SetX:
                token.LastX = token.X;
                token.X = values[0].IntValue;
                return PositionLog(zone, token, token.LastX.ToString(), token.X.ToString(), "X");
            case TokenUpdateDto.SetY:
                token.LastY = token.Y;
                token.Y = values[0].IntValue;
                return PositionLog(zone, token, token.LastY.ToString(), token.Y.ToString(), "Y");
            case TokenUpdateDto.SetXy:
            case TokenUpdateDto.SetSnapToGridAndXy:
            {
                var offset = 0;
                if (message.Property == TokenUpdateDto.SetSnapToGridAndXy)
                {
                    token.SnapToGrid = values[0].BoolValue;
                    offset = 1;
                }
                token.LastX = token.X;
                token.LastY = token.Y;
                token.X = values[offset].IntValue;
                token.Y = values[offset + 1].IntValue;
                return $"{context}: {operation}, position ({token.LastX},{token.LastY}) -> ({token.X},{token.Y}).";
            }
            case TokenUpdateDto.SetLayer:
                var previousLayer = token.Layer;
                token.Layer = values[0].StringValue;
                return $"{context}: layer '{previousLayer}' -> '{token.Layer}'.";
            case TokenUpdateDto.SetName:
                var previousName = token.Name;
                token.Name = values[0].StringValue;
                return $"{context}: name '{previousName}' -> '{token.Name}'.";
            case TokenUpdateDto.SetPropertyType: token.PropertyType = values[0].StringValue; break;
            case TokenUpdateDto.SetPc:
                token.TokenType = "PC";
                token.HasSight = true;
                break;
            case TokenUpdateDto.SetNpc: token.TokenType = "NPC"; break;
            case TokenUpdateDto.SetLayerShape:
                token.Layer = values[0].StringValue;
                token.TokenShape = values[1].StringValue;
                break;
            case TokenUpdateDto.SetShape: token.TokenShape = values[0].StringValue; break;
            case TokenUpdateDto.SetSnapToGrid: token.SnapToGrid = values[0].BoolValue; break;
            case TokenUpdateDto.SetSnapToScale: token.SnapToScale = values[0].BoolValue; break;
            case TokenUpdateDto.SetScaleX:
                token.SnapToScale = false;
                token.ScaleX = values[0].DoubleValue;
                break;
            case TokenUpdateDto.SetScaleY:
                token.SnapToScale = false;
                token.ScaleY = values[0].DoubleValue;
                break;
            case TokenUpdateDto.SetScaleXy:
                token.SnapToScale = false;
                token.ScaleX = values[0].DoubleValue;
                token.ScaleY = values[1].DoubleValue;
                break;
            case TokenUpdateDto.SetFacing:
                var facing = values[0].IntValue % 360;
                token.Facing = facing > 180 ? facing - 360 : facing < -179 ? facing + 360 : facing;
                break;
            case TokenUpdateDto.RemoveFacing: token.Facing = null; break;
            case TokenUpdateDto.ClearAllOwners: token.OwnerList.Clear(); break;
            case TokenUpdateDto.SetOwnedByAll:
                token.OwnerType = values[0].BoolValue ? 1 : 0;
                if (values[0].BoolValue) token.OwnerList.Clear();
                break;
            case TokenUpdateDto.AddOwner:
                token.OwnerType = 0;
                if (!token.OwnerList.Contains(values[0].StringValue)) token.OwnerList.Add(values[0].StringValue);
                break;
            case TokenUpdateDto.SetVisible: token.IsVisible = values[0].BoolValue; break;
            case TokenUpdateDto.SetVisibleOnlyToOwner: token.VisibleOnlyToOwner = values[0].BoolValue; break;
            case TokenUpdateDto.SetIsAlwaysVisible: token.IsAlwaysVisible = values[0].BoolValue; break;
            case TokenUpdateDto.SetHasSight: token.HasSight = values[0].BoolValue; break;
            case TokenUpdateDto.SetSightType: token.SightType = values[0].StringValue; break;
            case TokenUpdateDto.SetTerrainModifier: token.TerrainModifier = values[0].DoubleValue; break;
            case TokenUpdateDto.SetTerrainModifierOperation:
                token.TerrainModifierOperation = Enum.Parse<TerrainModifierOperationDto>(values[0].StringValue, true);
                break;
            case TokenUpdateDto.SetTerrainModifiersIgnored:
                token.TerrainModifiersIgnored.Clear();
                // Native NONE supersedes all other ignored terrain operations.
                if (values[0].StringValues.Values.Contains("NONE"))
                    token.TerrainModifiersIgnored.Add(TerrainModifierOperationDto.None);
                else
                    token.TerrainModifiersIgnored.Add(values[0].StringValues.Values
                        .Select(value => Enum.Parse<TerrainModifierOperationDto>(value, true)).Distinct());
                break;
        }
        return $"{context}: {operation} applied.";
    }

    private static bool IsLayer(string value) => value is "TOKEN" or "GM" or "OBJECT" or "BACKGROUND";
    private static bool IsShape(string value) => value is "TOP_DOWN" or "CIRCLE" or "SQUARE" or "FIGURE";
    private static bool IsTerrainOperation(string value) => value is "NONE" or "MULTIPLY" or "ADD" or "BLOCK" or "FREE";

    private static void AssignState(TokenDto token, string key, TokenPropertyValueDto value)
    {
        if (value.ValueTypeCase == ValueKind.BoolValue && !value.BoolValue)
            token.State.Remove(key);
        else
            token.State[key] = ToTokenState(value);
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

    private string ApplyTokenInitiative(UpdateTokenInitiativeMsg message, out bool warning)
    {
        warning = true;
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
        warning = false;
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
