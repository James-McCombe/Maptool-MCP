// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

public sealed partial class PersistentMapToolSession
{
    private void BeginMutation()
    {
        lock (gate)
        {
            EnsureActive();
            if (pending is not null || mutationActive)
                throw new InvalidOperationException("Another session operation is outstanding.");
            mutationActive = true;
        }
    }

    private void EndMutation()
    {
        lock (gate) mutationActive = false;
    }

    private Task<MapCacheComparison> RequestAsync(string mapId, Message? command,
        Action<MapCacheComparison>? onComparison, CancellationToken cancellation, IReadOnlyList<Message>? commands = null,
        InitiativeMutationTransmission? transmission = null, CancellationToken callerCancellation = default)
    {
        lock (gate)
        {
            callerCancellation.ThrowIfCancellationRequested();
            EnsureActive();
            cancellation.ThrowIfCancellationRequested();
            pending = new RefreshRequest(mapId, new(TaskCreationOptions.RunContinuationsAsynchronously),
                onComparison, command, cancellation, commands, transmission, callerCancellation);
            nextRequest.SetResult(pending);
            return pending.Result.Task;
        }
    }

    private TokenDto? FindToken(string mapId, string tokenId)
    {
        lock (gate)
            return FindMap(mapId).Tokens.FirstOrDefault(t => string.Equals(t.Id, tokenId,
                StringComparison.OrdinalIgnoreCase))?.Clone();
    }

    private async Task<TokenDto?> ReadAuthoritativeTokenAsync(string mapId, string tokenId,
        CancellationToken cancellation, CancellationToken callerCancellation)
    {
        TokenDto? result = null;
        await RequestAsync(mapId, null, _ => result = FindToken(mapId, tokenId), cancellation, callerCancellation: callerCancellation);
        return result;
    }

    private static TokenDto? SnapshotToken(CampaignStateCache snapshot, string mapId, string tokenId)
        => snapshot.Campaign.Zones.First(z => z.Id == mapId).Tokens.FirstOrDefault(t =>
            string.Equals(t.Id, tokenId, StringComparison.OrdinalIgnoreCase));

    private async Task<CampaignStateCache> VerifyTokenAsync(string mapId, string tokenId, Message command,
        Func<TokenDto?, bool> matches, CancellationToken cancellation, CancellationToken callerCancellation)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation, token);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        cancellation.ThrowIfCancellationRequested();
        var transmission = new InitiativeMutationTransmission();
        try
        {
            var server = (await ReadMutationSnapshotAsync(mapId, command, deadline.Token, transmission: transmission, callerCancellation: callerCancellation))!;
            while (!matches(SnapshotToken(server, mapId, tokenId)))
            {
                try { await Task.Delay(200, deadline.Token); }
                catch (OperationCanceledException) when (!callerCancellation.IsCancellationRequested && !cancellation.IsCancellationRequested && IsActive)
                { return server; }
                server = (await ReadMutationSnapshotAsync(mapId, null, deadline.Token, callerCancellation: callerCancellation))!;
            }
            return server;
        }
        catch (Exception e) when (transmission.MayHaveTransmitted)
        {
            throw new TokenMutationUncertainException(ClassifyVerificationCancellation(e, callerCancellation, cancellation, deadline.Token), transmission);
        }
        catch (OperationCanceledException e) when (!callerCancellation.IsCancellationRequested && !cancellation.IsCancellationRequested && deadline.IsCancellationRequested)
        {
            throw new MutationTransmissionFailedException(new TimeoutException("Timed out before mutation transmission.", e));
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            throw new MutationTransmissionFailedException(e);
        }
    }
    private static Exception ClassifyVerificationCancellation(Exception error, CancellationToken caller,
        CancellationToken operation, CancellationToken deadline)
    {
        if (error is not OperationCanceledException cancelled) return error;
        if (caller.IsCancellationRequested)
            return cancelled.CancellationToken == caller ? cancelled : new OperationCanceledException(cancelled.Message, cancelled, caller);
        if (!operation.IsCancellationRequested && deadline.IsCancellationRequested)
            return new TimeoutException("Timed out verifying the mutation.", cancelled);
        return error;
    }

    public async Task<TokenMoveResult> MoveTokenAsync(string mapId, string tokenId, int x, int y,
        Func<TokenMoveConfirmation, CancellationToken, Task<bool>> confirm, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentNullException.ThrowIfNull(confirm);
        cancellationToken.ThrowIfCancellationRequested();
        BeginMutation();
        try
        {
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token, cancellationToken);
            lock (gate) mapId = FindMap(mapId).Id;
            var baseline = (await ReadMutationSnapshotAsync(mapId, null, cancellation.Token, callerCancellation: cancellationToken))!;
            var before = SnapshotToken(baseline, mapId, tokenId)
                ?? throw new ArgumentException("The requested token was not present on the selected map.", nameof(tokenId));
            var request = new TokenMoveConfirmation(mapId, before.Id, before.Name, before.X, before.Y, x, y);
            bool Matches(TokenDto? t) => t is not null && t.X == x && t.Y == y;
            if (Matches(before)) return new(baseline, request, x, y, true, false, false);
            if (!await confirm(request, cancellation.Token))
                return new(baseline, request, before.X, before.Y, false, true, false);
            var latest = await ReadAuthoritativeTokenAsync(mapId, before.Id, cancellation.Token, cancellationToken);
            if (latest is null || latest.X != before.X || latest.Y != before.Y)
                throw new MutationTargetValidationException("Token coordinates changed during confirmation; no command sent.");
            var server = await VerifyTokenAsync(mapId, before.Id, TokenMovementCommand.Create(mapId, before.Id, x, y),
                Matches, cancellation.Token, cancellationToken);
            var verified = SnapshotToken(server, mapId, before.Id);
            return new(server, request, verified?.X, verified?.Y, Matches(verified), false, true);
        }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && e.CancellationToken != cancellationToken)
        {
            throw new OperationCanceledException(e.Message, e, cancellationToken);
        }
        finally { EndMutation(); }
    }

    public async Task<TokenPropertyResult> SetTokenPropertyAsync(string mapId, string tokenId,
        string propertyName, string propertyValue, Func<TokenPropertyConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentException.ThrowIfNullOrWhiteSpace(propertyName);
        ArgumentNullException.ThrowIfNull(propertyValue);
        ArgumentNullException.ThrowIfNull(confirm);
        cancellationToken.ThrowIfCancellationRequested();
        BeginMutation();
        try
        {
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token, cancellationToken);
            lock (gate) mapId = FindMap(mapId).Id;
            var baseline = (await ReadMutationSnapshotAsync(mapId, null, cancellation.Token, callerCancellation: cancellationToken))!;
            var before = SnapshotToken(baseline, mapId, tokenId)
                ?? throw new ArgumentException("The requested token was not present on the selected map.", nameof(tokenId));
            var exists = TokenPropertyLookup.TryGetValue(before.Properties, propertyName, out var value);
            var request = new TokenPropertyConfirmation(mapId, before.Id, before.Name, propertyName, exists, value, propertyValue);
            bool Matches(TokenDto? t) => t is not null && TokenPropertyLookup.TryGetValue(t.Properties, propertyName, out var v) && v == propertyValue;
            TokenPropertyResult Result(CampaignStateCache snapshot, bool cancelled, bool sent)
            {
                var t = SnapshotToken(snapshot, mapId, before.Id);
                string? raw = null;
                var found = t is not null && TokenPropertyLookup.TryGetValue(t.Properties, propertyName, out raw);
                return new(snapshot, request, Matches(t), cancelled, sent, found, raw);
            }
            if (Matches(before)) return Result(baseline, false, false);
            if (!await confirm(request, cancellation.Token)) return Result(baseline, true, false);
            var latest = await ReadAuthoritativeTokenAsync(mapId, before.Id, cancellation.Token, cancellationToken);
            if (latest is null || TokenPropertyLookup.TryGetValue(latest.Properties, propertyName, out var current) != exists || current != value)
                throw new MutationTargetValidationException("Token property changed during confirmation; no command sent.");
            var server = await VerifyTokenAsync(mapId, before.Id,
                TokenPropertyCommand.Create(mapId, before.Id, propertyName, propertyValue), Matches, cancellation.Token, cancellationToken);
            return Result(server, false, true);
        }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && e.CancellationToken != cancellationToken)
        {
            throw new OperationCanceledException(e.Message, e, cancellationToken);
        }
        finally { EndMutation(); }
    }

    /// <summary>Sends a native GM-channel message. Completion confirms transmission only.</summary>
    public async Task SendChatAsync(string message, CancellationToken cancellationToken = default)
    {
        var command = Chat.OutboundChatMessage.Create(username, message);
        cancellationToken.ThrowIfCancellationRequested();
        BeginMutation();
        try { await RequestAsync(string.Empty, command, null, cancellationToken, callerCancellation: cancellationToken); }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && e.CancellationToken != cancellationToken)
        {
            throw new OperationCanceledException(e.Message, e, cancellationToken);
        }
        finally { EndMutation(); }
    }
}
