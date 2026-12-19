// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol;

public sealed record InitiativeHoldingConfirmation(string MapId, string MapName, int EntryIndex,
    bool Holding, InitiativeListDto CurrentState, InitiativeListDto ProposedState,
    string? CurrentActiveTokenName, string? ProposedActiveTokenName, IReadOnlyList<TokenDto> MapTokens);

public sealed record InitiativeHoldingResult(MapTool.Protocol.Snapshots.CampaignStateCache Cache,
    InitiativeHoldingConfirmation Request, bool Confirmed, bool Cancelled, bool CommandSent,
    bool NoChange, bool ConcurrentChange);

/// <summary>Changes one initiative occurrence's holding flag using MapTool 1.18.9 semantics.</summary>
public static class InitiativeHoldingManagement
{
    public static InitiativeListDto SetHolding(InitiativeListDto source, int entryIndex, bool holding)
    {
        ArgumentNullException.ThrowIfNull(source);
        ValidateIndex(source, entryIndex);
        var result = source.Clone();
        result.Tokens[entryIndex].Holding = holding;
        return result;
    }

    /// <summary>Creates the native indexed message, retaining the entry's optional state string.</summary>
    public static Message CreateUpdate(string zoneId, InitiativeListDto baseline, int entryIndex, bool holding)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(zoneId);
        ArgumentNullException.ThrowIfNull(baseline);
        ValidateIndex(baseline, entryIndex);
        var entry = baseline.Tokens[entryIndex];
        var update = new UpdateTokenInitiativeMsg
        {
            ZoneGuid = zoneId,
            TokenGuid = entry.TokenId,
            Index = entryIndex,
            IsHolding = holding
        };
        if (entry.State is not null) update.State = entry.State;
        return new Message { UpdateTokenInitiativeMsg = update };
    }

    private static void ValidateIndex(InitiativeListDto source, int entryIndex)
    {
        if (entryIndex < 0 || entryIndex >= source.Tokens.Count)
            throw new ArgumentOutOfRangeException(nameof(entryIndex));
    }
}
