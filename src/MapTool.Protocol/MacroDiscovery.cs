// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol;

public sealed record TokenTarget(string MapId, string MapName, string TokenId, string TokenName);
public enum MacroScope { Token, Campaign, Gm }
public sealed record MacroSummary(MacroScope Scope, int Index, string MacroId, string Label, string Group,
    string ToolTip, bool ApplyToTokens);
public sealed record AddOnLibrarySummary(string Namespace, string Version, string AssetKey);

public sealed partial class PersistentMapToolSession
{
    private TokenTarget? selectedToken;

    public TokenTarget SelectToken(string mapId, string tokenId)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        lock (gate)
        {
            EnsureActive();
            var map = FindMap(mapId);
            var target = map.Tokens.FirstOrDefault(t => string.Equals(t.Id, tokenId, StringComparison.OrdinalIgnoreCase))
                ?? throw new ArgumentException("The requested token is not cached on this map.", nameof(tokenId));
            return selectedToken = new(map.Id, map.Name, target.Id, target.Name);
        }
    }

    public TokenTarget? GetSelectedToken()
    {
        lock (gate)
        {
            EnsureActive();
            ReconcileSelection();
            return selectedToken;
        }
    }

    private void ReconcileSelection()
    {
        if (selectedToken is not { } selected) return;
        var map = cache.Campaign.Zones.FirstOrDefault(z => z.Id == selected.MapId);
        var target = map?.Tokens.FirstOrDefault(t => t.Id == selected.TokenId);
        selectedToken = target is null ? null : new(map!.Id, map.Name, target.Id, target.Name);
    }

    public IReadOnlyList<TokenTarget> GetLibraryTokens()
    {
        lock (gate)
        {
            EnsureActive();
            return cache.Campaign.Zones.SelectMany(map => map.Tokens
                .Where(t => t.Name.Length > 4 && t.Name.StartsWith("Lib:", StringComparison.OrdinalIgnoreCase))
                .Select(t => new TokenTarget(map.Id, map.Name, t.Id, t.Name))).ToArray();
        }
    }

    public IReadOnlyList<AddOnLibrarySummary> GetAddOnLibraries()
    {
        lock (gate)
        {
            EnsureActive();
            return cache.AddOnLibraries.Values.OrderBy(library => library.Namespace, StringComparer.OrdinalIgnoreCase).ToArray();
        }
    }

    public IReadOnlyList<MacroSummary> ListMacros(MacroScope scope, string? labelFilter = null)
    {
        lock (gate)
        {
            EnsureActive();
            return GetMacroEntries(scope)
                .Where(entry => labelFilter is null || entry.Value.Label.Contains(labelFilter, StringComparison.OrdinalIgnoreCase))
                .OrderBy(entry => entry.Key)
                .Select(entry => new MacroSummary(scope, entry.Key, entry.Value.MacroId, entry.Value.Label,
                    entry.Value.Group, entry.Value.ToolTip, entry.Value.ApplyToTokens)).ToArray();
        }
    }

    /// <summary>Returns a detached native definition, including its unmodified command text.</summary>
    public MacroButtonPropertiesDto InspectMacro(MacroScope scope, int index)
    {
        lock (gate)
        {
            EnsureActive();
            var matches = GetMacroEntries(scope).Where(entry => entry.Key == index).ToArray();
            if (matches.Length != 1)
                throw new ArgumentException(matches.Length == 0 ? "Macro index not found in this scope." : "Macro index is ambiguous in this scope.", nameof(index));
            return matches[0].Value.Clone();
        }
    }

    private IEnumerable<KeyValuePair<int, MacroButtonPropertiesDto>> GetMacroEntries(MacroScope scope)
    {
        switch (scope)
        {
            case MacroScope.Token:
                ReconcileSelection();
                var selected = selectedToken ?? throw new ArgumentException("Select an existing token first.", nameof(scope));
                return FindMap(selected.MapId).Tokens.First(t => t.Id == selected.TokenId).MacroProperties;
            case MacroScope.Campaign:
                return cache.Campaign.MacroButtonProperties.Select(m => KeyValuePair.Create(m.Index, m));
            case MacroScope.Gm:
                return cache.Campaign.GmMacroButtonProperties.Select(m => KeyValuePair.Create(m.Index, m));
            default:
                throw new ArgumentOutOfRangeException(nameof(scope));
        }
    }
}
