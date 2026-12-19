// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol;

public enum InitiativeEntryOperation { Add, Remove, SetValue }

public sealed record InitiativeEntryChangeConfirmation(string MapId, string MapName, string TokenId,
    string TokenName, InitiativeEntryOperation Operation, string? InitiativeValue,
    InitiativeListDto CurrentState, InitiativeListDto ProposedState,
    string? CurrentActiveTokenName, string? ProposedActiveTokenName, IReadOnlyList<TokenDto> MapTokens);

public sealed record InitiativeEntryChangeResult(MapTool.Protocol.Snapshots.CampaignStateCache Cache,
    InitiativeEntryChangeConfirmation Request, bool Confirmed, bool Cancelled, bool CommandSent,
    bool NoChange, bool ConcurrentChange);

/// <summary>Replicates MapTool 1.18.9 token-menu insertion and removal semantics.</summary>
public static class InitiativeEntryManagement
{
    /// <summary>Appends an entry; duplicate tokens are allowed, default hold is false, and state is a string.</summary>
    public static InitiativeListDto Add(InitiativeListDto source, string tokenId, string? initiativeValue = null)
    {
        ArgumentNullException.ThrowIfNull(source);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        var result = source.Clone();
        result.Tokens.Add(new TokenInitiativeDto
        {
            TokenId = tokenId,
            Holding = false,
            State = initiativeValue is null ? null : TrimNativeValue(initiativeValue)
        });
        // Native insertToken(-1, token) leaves the active entry and round unchanged.
        return result;
    }

    /// <summary>Removes every matching initiative occurrence, retaining the map token.</summary>
    public static InitiativeListDto Remove(InitiativeListDto source, string tokenId)
    {
        ArgumentNullException.ThrowIfNull(source);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        var result = source.Clone();
        var indices = result.Tokens.Select((entry, index) => (entry, index))
            .Where(item => string.Equals(item.entry.TokenId, tokenId, StringComparison.OrdinalIgnoreCase))
            .Select(item => item.index).OrderByDescending(index => index).ToArray();
        foreach (var index in indices) RemoveAtNativeIndex(result, index);
        return result;
    }

    /// <summary>Changes the string state on every matching entry, without sorting or changing list state.</summary>
    public static InitiativeListDto SetValue(InitiativeListDto source, string tokenId, string initiativeValue)
    {
        ArgumentNullException.ThrowIfNull(source);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentNullException.ThrowIfNull(initiativeValue);
        var result = source.Clone();
        var matches = result.Tokens.Where(entry => string.Equals(entry.TokenId, tokenId, StringComparison.OrdinalIgnoreCase)).ToArray();
        if (matches.Length == 0) throw new InvalidOperationException($"Token ID '{tokenId}' has no initiative entry.");
        var nativeValue = TrimNativeValue(initiativeValue);
        foreach (var entry in matches) entry.State = nativeValue;
        return result;
    }

    /// <summary>Creates native indexed updates matching MapTool's per-entry popup behavior.</summary>
    public static IReadOnlyList<Message> CreateValueUpdates(string zoneId, string tokenId,
        InitiativeListDto baseline, string initiativeValue)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(zoneId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentNullException.ThrowIfNull(baseline);
        ArgumentNullException.ThrowIfNull(initiativeValue);
        var state = TrimNativeValue(initiativeValue);
        return baseline.Tokens.Select((entry, index) => (entry, index))
            .Where(item => string.Equals(item.entry.TokenId, tokenId, StringComparison.OrdinalIgnoreCase))
            .OrderByDescending(item => item.index)
            .Select(item => new Message
            {
                UpdateTokenInitiativeMsg = new UpdateTokenInitiativeMsg
                {
                    ZoneGuid = zoneId,
                    TokenGuid = tokenId,
                    Index = item.index,
                    IsHolding = item.entry.Holding,
                    State = state
                }
            }).ToArray();
    }

    public static Message Create(InitiativeListDto initiative)
    {
        ArgumentNullException.ThrowIfNull(initiative);
        return new Message { UpdateInitiativeMsg = new UpdateInitiativeMsg { List = initiative.Clone() } };
    }

    public static bool Equivalent(InitiativeListDto left, InitiativeListDto right)
        => InitiativeAdvancement.Equivalent(left, right);

    public static string? ActiveTokenName(ZoneDto zone, InitiativeListDto list)
    {
        if (list.Current < 0 || list.Current >= list.Tokens.Count) return null;
        var tokenId = list.Tokens[list.Current].TokenId;
        return zone.Tokens.FirstOrDefault(token => string.Equals(token.Id, tokenId, StringComparison.OrdinalIgnoreCase))?.Name ?? tokenId;
    }

    private static void RemoveAtNativeIndex(InitiativeListDto list, int index)
    {
        var current = list.Current >= 0 && list.Current < list.Tokens.Count ? list.Tokens[list.Current] : null;
        TokenInitiativeDto? preservedCurrent;
        if (ReferenceEquals(current, list.Tokens[index]))
        {
            preservedCurrent = list.Tokens.Count == 1 ? null : index == 0 ? list.Tokens[1] : list.Tokens[index - 1];
        }
        else
        {
            preservedCurrent = current;
        }

        list.Tokens.RemoveAt(index);
        list.Current = preservedCurrent is null ? -1
            : list.Tokens.Select((entry, i) => (entry, i))
                .First(pair => ReferenceEquals(pair.entry, preservedCurrent)).i;
        // InitiativeList.removeToken does not change the round.
    }

    private static string TrimNativeValue(string value)
    {
        var start = 0;
        var end = value.Length - 1;
        while (start <= end && value[start] <= ' ') start++;
        while (end >= start && value[end] <= ' ') end--;
        return value.Substring(start, end - start + 1);
    }
}
