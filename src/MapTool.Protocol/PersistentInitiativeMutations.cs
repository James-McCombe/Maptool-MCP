// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

public sealed record PersistentInitiativeConfirmation(string MapId, string MapName, string Operation,
    InitiativeListDto CurrentState, InitiativeListDto ProposedState, IReadOnlyList<TokenDto> MapTokens);

public sealed record PersistentInitiativeResult(CampaignStateCache Cache, bool Confirmed, bool Cancelled,
    bool CommandSent, bool NoChange, bool ConcurrentChange);

public sealed class PersistentInitiativeUncertainException(Exception inner)
    : IOException("Initiative mutation outcome is uncertain; reconcile authoritative state before retrying.", inner)
{
    internal PersistentInitiativeUncertainException(Exception inner, InitiativeMutationTransmission transmission,
        int plannedWrites) : this(inner)
    {
        CompletedWrites = transmission.CompletedWrites;
        PlannedWrites = plannedWrites;
        WriteInProgress = transmission.WriteInProgress;
    }

    /// <summary>Number of mutation frames fully written locally, without server acknowledgement.</summary>
    public int CompletedWrites { get; }

    /// <summary>Number of mutation frames planned for the operation, if supplied by the session.</summary>
    public int? PlannedWrites { get; }

    /// <summary>Whether the delivery of an additional mutation frame is uncertain.</summary>
    public bool WriteInProgress { get; }
}

public sealed partial class PersistentMapToolSession
{
    public Task<PersistentInitiativeResult> AdvanceInitiativeAsync(string mapId,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
        => ChangeInitiativeAsync(mapId, "Advance initiative", zone =>
        {
            var next = InitiativeAdvancement.Advance(zone.Initiative);
            RequireEntryToken(zone, zone.Initiative.Current);
            RequireEntryToken(zone, next.Current);
            return next;
        }, null, confirm, cancellationToken);

    public Task<PersistentInitiativeResult> SortInitiativeAsync(string mapId, InitiativeSortDirection direction,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
        => ChangeInitiativeAsync(mapId, $"Sort initiative {direction}", zone =>
        {
            foreach (var entry in zone.Initiative.Tokens) RequireToken(zone, entry.TokenId);
            return InitiativeSorting.Sort(zone.Initiative, direction);
        }, null, confirm, cancellationToken);

    public Task<PersistentInitiativeResult> MoveInitiativeEntryAsync(string mapId, int entryIndex, InitiativeMoveDirection direction,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
        => ChangeInitiativeAsync(mapId, $"Move entry {entryIndex} {direction}", zone =>
        {
            var next = InitiativeReordering.Move(zone.Initiative, entryIndex, direction);
            RequireEntryToken(zone, entryIndex);
            RequireEntryToken(zone, entryIndex + (direction == InitiativeMoveDirection.Up ? -1 : 1));
            return next;
        }, null, confirm, cancellationToken);

    public Task<PersistentInitiativeResult> SetInitiativeHoldingAsync(string mapId, int entryIndex, bool holding,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
        => ChangeInitiativeAsync(mapId, $"Set entry {entryIndex} holding to {holding}", zone =>
        {
            var next = InitiativeHoldingManagement.SetHolding(zone.Initiative, entryIndex, holding);
            RequireEntryToken(zone, entryIndex);
            return next;
        }, zone => [InitiativeHoldingManagement.CreateUpdate(zone.Id, zone.Initiative, entryIndex, holding)],
            confirm, cancellationToken);

    public Task<PersistentInitiativeResult> AddTokenToInitiativeAsync(string mapId, string tokenId, string? initiativeValue,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
        => ChangeInitiativeAsync(mapId, $"Add token {tokenId} to initiative",
            zone => InitiativeEntryManagement.Add(zone.Initiative, RequireToken(zone, tokenId).Id, initiativeValue),
            null, confirm, cancellationToken);

    public Task<PersistentInitiativeResult> RemoveTokenFromInitiativeAsync(string mapId, string tokenId,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
        => ChangeInitiativeAsync(mapId, $"Remove token {tokenId} from initiative",
            zone => InitiativeEntryManagement.Remove(zone.Initiative, RequireToken(zone, tokenId).Id),
            null, confirm, cancellationToken);

    public Task<PersistentInitiativeResult> SetInitiativeValueAsync(string mapId, string tokenId, string initiativeValue,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(initiativeValue);
        return ChangeInitiativeAsync(mapId, $"Set initiative value for token {tokenId}", zone =>
        {
            var id = RequireToken(zone, tokenId).Id;
            if (!zone.Initiative.Tokens.Any(entry => string.Equals(entry.TokenId, id, StringComparison.OrdinalIgnoreCase)))
                throw new MutationTargetValidationException("The requested token has no authoritative initiative entry.");
            return InitiativeEntryManagement.SetValue(zone.Initiative, id, initiativeValue);
        }, zone => InitiativeEntryManagement.CreateValueUpdates(zone.Id, RequireToken(zone, tokenId).Id,
            zone.Initiative, initiativeValue), confirm, cancellationToken);
    }

    private static TokenDto RequireToken(ZoneDto zone, string tokenId)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        return zone.Tokens.FirstOrDefault(t => string.Equals(t.Id, tokenId, StringComparison.OrdinalIgnoreCase))
            ?? throw new MutationTargetValidationException("A required initiative target token is missing from the authoritative map.");
    }

    private static void RequireEntryToken(ZoneDto zone, int index)
    {
        if (index >= 0 && index < zone.Initiative.Tokens.Count)
            RequireToken(zone, zone.Initiative.Tokens[index].TokenId);
    }

    private async Task<ZoneDto> ReadAuthoritativeZoneAsync(string mapId, IReadOnlyList<Message>? commands,
        CancellationToken cancellation, InitiativeMutationTransmission? transmission = null)
    {
        ZoneDto? result = null;
        await RequestAsync(mapId, null, _ => result = FindMap(mapId).Clone(), cancellation, commands, transmission);
        return result!;
    }

    private static bool HasValidInitiative(ZoneDto zone) => zone.Initiative is not null &&
        string.Equals(zone.Id, zone.Initiative.ZoneId, StringComparison.OrdinalIgnoreCase);

    private async Task<PersistentInitiativeResult> ChangeInitiativeAsync(string mapId, string operation,
        Func<ZoneDto, InitiativeListDto> plan, Func<ZoneDto, IReadOnlyList<Message>>? createCommands,
        Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(confirm);
        BeginMutation();
        try
        {
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token, cancellationToken);
            lock (gate) mapId = FindMap(mapId).Id;
            var before = await ReadAuthoritativeZoneAsync(mapId, null, cancellation.Token);
            if (!HasValidInitiative(before))
                throw new MutationTargetValidationException("The map has no valid authoritative initiative list.");
            var proposed = plan(before);
            bool Matches(InitiativeListDto? state) => state is not null && InitiativeAdvancement.Equivalent(proposed, state);
            PersistentInitiativeResult Result(bool confirmed, bool cancelled, bool sent, bool noChange, bool concurrent)
                => new(DetachedCache(), confirmed, cancelled, sent, noChange, concurrent);

            if (Matches(before.Initiative)) return Result(true, false, false, true, false);
            var request = new PersistentInitiativeConfirmation(mapId, before.Name, operation,
                before.Initiative.Clone(), proposed.Clone(), before.Tokens.Select(t => t.Clone()).ToArray());
            if (!await confirm(request, cancellation.Token)) return Result(false, true, false, false, false);
            var latest = await ReadAuthoritativeZoneAsync(mapId, null, cancellation.Token);
            if (!HasValidInitiative(latest) || !InitiativeAdvancement.Equivalent(before.Initiative, latest.Initiative))
                return Result(false, false, false, false, true);
            try { proposed = plan(latest); }
            catch (MutationTargetValidationException) { return Result(false, false, false, false, true); }

            var commands = createCommands?.Invoke(latest) ?? [InitiativeAdvancement.Create(proposed)];
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token);
            deadline.CancelAfter(TimeSpan.FromSeconds(10));
            cancellation.Token.ThrowIfCancellationRequested();
            var transmission = new InitiativeMutationTransmission();
            try
            {
                var server = await ReadAuthoritativeZoneAsync(mapId, commands, deadline.Token, transmission);
                while (!Matches(server.Initiative))
                {
                    await Task.Delay(200, deadline.Token);
                    server = await ReadAuthoritativeZoneAsync(mapId, null, deadline.Token);
                }
                return Result(true, false, true, false, false);
            }
            catch (Exception e) when (transmission.MayHaveTransmitted)
            {
                throw new PersistentInitiativeUncertainException(e, transmission, commands.Count);
            }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                throw new MutationTransmissionFailedException(e);
            }
        }
        finally { EndMutation(); }
    }
}
