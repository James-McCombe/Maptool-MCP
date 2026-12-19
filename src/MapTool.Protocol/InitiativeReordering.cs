// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol;

public enum InitiativeMoveDirection { Up, Down }

public sealed record InitiativeMoveConfirmation(string MapId, string MapName, int EntryIndex,
    InitiativeMoveDirection Direction, InitiativeListDto CurrentState, InitiativeListDto ProposedState,
    string? CurrentActiveTokenName, string? ProposedActiveTokenName, IReadOnlyList<TokenDto> MapTokens);

public sealed record InitiativeMoveResult(MapTool.Protocol.Snapshots.CampaignStateCache Cache,
    InitiativeMoveConfirmation Request, bool Confirmed, bool Cancelled, bool CommandSent,
    bool NoChange, bool ConcurrentChange);

/// <summary>Replicates adjacent MapTool 1.18.9 InitiativeList.moveToken operations.</summary>
public static class InitiativeReordering
{
    public static InitiativeListDto Move(InitiativeListDto source, int entryIndex, InitiativeMoveDirection direction)
    {
        ArgumentNullException.ThrowIfNull(source);
        if (!Enum.IsDefined(direction)) throw new ArgumentOutOfRangeException(nameof(direction));
        if (entryIndex < 0 || entryIndex >= source.Tokens.Count) throw new ArgumentOutOfRangeException(nameof(entryIndex));

        var result = source.Clone();
        var adjacentIndex = direction == InitiativeMoveDirection.Up ? entryIndex - 1 : entryIndex + 1;
        if (adjacentIndex < 0 || adjacentIndex >= source.Tokens.Count) return result;

        // Native moveToken keeps the current initiative entry when another entry moves.
        // When the active entry moves, the entry it crosses becomes active.
        var activeOriginalIndex = source.Current >= 0 && source.Current < source.Tokens.Count
            ? source.Current == entryIndex ? adjacentIndex : source.Current
            : -1;
        (result.Tokens[entryIndex], result.Tokens[adjacentIndex]) =
            (result.Tokens[adjacentIndex], result.Tokens[entryIndex]);
        result.Current = activeOriginalIndex < 0 ? -1
            : activeOriginalIndex == entryIndex ? adjacentIndex
            : activeOriginalIndex == adjacentIndex ? entryIndex
            : activeOriginalIndex;
        return result;
    }
}
