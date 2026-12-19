// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

public sealed record InitiativeAdvanceConfirmation(string MapId, string MapName, int CurrentRound,
    int CurrentEntry, string? CurrentTokenName, int ProposedRound, int ProposedEntry, string? ProposedTokenName);

public sealed record InitiativeAdvanceResult(CampaignStateCache Cache, InitiativeAdvanceConfirmation? Request,
    bool Confirmed, bool Cancelled, bool CommandSent, bool NoEntries, bool ConcurrentChange, int? ServerRound,
    int? ServerCurrent, string? ServerTokenName);

/// <summary>Replicates MapTool 1.18.9 InitiativeList.nextInitiative index and round changes.</summary>
public static class InitiativeAdvancement
{
    public static InitiativeListDto Advance(InitiativeListDto source)
    {
        ArgumentNullException.ThrowIfNull(source);
        var result = source.Clone();
        if (result.Tokens.Count == 0) return result;
        var current = source.Current;
        var round = source.Round < 0
            ? 1
            : current + 1 >= source.Tokens.Count ? source.Round + 1 : source.Round;
        var next = current < 0 || current + 1 >= source.Tokens.Count ? 0 : current + 1;
        result.Current = next;
        result.Round = round;
        return result;
    }

    public static Message Create(InitiativeListDto initiative)
    {
        ArgumentNullException.ThrowIfNull(initiative);
        return new Message { UpdateInitiativeMsg = new UpdateInitiativeMsg { List = initiative.Clone() } };
    }

    public static bool Equivalent(InitiativeListDto left, InitiativeListDto right)
        => left.ZoneId == right.ZoneId && left.Current == right.Current && left.Round == right.Round &&
           left.HideNpc == right.HideNpc && left.Tokens.Count == right.Tokens.Count &&
           left.Tokens.Zip(right.Tokens).All(pair => pair.First.TokenId == pair.Second.TokenId &&
               pair.First.Holding == pair.Second.Holding && pair.First.State == pair.Second.State);

    public static string? TokenName(ZoneDto zone, int index)
    {
        if (zone.Initiative is null || index < 0 || index >= zone.Initiative.Tokens.Count) return null;
        var id = zone.Initiative.Tokens[index].TokenId;
        return zone.Tokens.FirstOrDefault(token => token.Id == id)?.Name ?? id;
    }
}
