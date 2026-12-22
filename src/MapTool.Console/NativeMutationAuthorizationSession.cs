// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;

namespace MapTool.ConsoleApp;

// Values mirror the frozen Java proposal. ByteString owns immutable, value-compared bytes.
internal sealed record NativeMutationScope(string CampaignId, long CampaignGeneration, string MapId, string PlayerName,
    ByteString ServerPolicy, bool InitiativePanelButtonsDisabled, bool InitiativeOwnerPermissions, bool InitiativeMovementLock,
    long PolicyEpoch)
{
    public override string ToString() => nameof(NativeMutationScope);
}

internal sealed record NativeMutationProposal(Guid Id, Guid SessionId, NativeMutationScope Scope, string Operation,
    string Target, ByteString Expected, ByteString Proposed, long ExpiresAtEpochMillis)
{
    public override string ToString() => nameof(NativeMutationProposal);
}

internal sealed record NativeMutationApproval(NativeMutationProposal Proposal, bool Approved)
{
    public override string ToString() => nameof(NativeMutationApproval);
}

internal enum NativeMutationDisposition { Unsent, Verified, Uncertain }

internal sealed record NativeMutationResult(NativeMutationProposal Proposal, NativeMutationDisposition Disposition,
    bool ActivityCursorReset = false)
{
    public override string ToString() => $"{nameof(NativeMutationResult)} ({Disposition})";
}

/// <summary>
/// Host-side authorization for one native campaign generation. The owner approval and transport
/// are supplied by the trusted host, never by an MCP request. This offline boundary has no launcher
/// or callable mutation IPC. The native runtime is responsible for revalidation and verification.
/// </summary>
internal sealed class NativeMutationAuthorizationSession
{
    private readonly object gate = new();
    // Retain every consumed proposal for this campaign generation; never evict replay records.
    internal const int ProposalLimit = 128;
    private readonly Guid sessionId;
    private readonly long campaignGeneration;
    private readonly string gmIdentity;
    private readonly string campaignId;
    private readonly Func<NativeMutationProposal, CancellationToken, Task<bool>> requestOwnerApproval;
    private readonly Func<NativeMutationApproval, CancellationToken, Task<NativeMutationResult>> submitApproval;
    private readonly TimeProvider clock;
    private readonly TimeSpan verificationTimeout;
    private readonly CancellationTokenSource revokedSignal = new();
    private readonly Dictionary<Guid, NativeMutationResult?> dispositions = new();
    private bool active;
    private bool revoked;

    internal NativeMutationAuthorizationSession(Guid sessionId, long campaignGeneration, string gmIdentity, string campaignId,
        Func<NativeMutationProposal, CancellationToken, Task<bool>> requestOwnerApproval,
        Func<NativeMutationApproval, CancellationToken, Task<NativeMutationResult>> submitApproval,
        TimeProvider? clock = null, TimeSpan? verificationTimeout = null)
    {
        if (sessionId == Guid.Empty || campaignGeneration <= 0 || string.IsNullOrWhiteSpace(gmIdentity) ||
            string.IsNullOrWhiteSpace(campaignId))
            throw new ArgumentException("Invalid native session identity.");
        ArgumentNullException.ThrowIfNull(requestOwnerApproval);
        ArgumentNullException.ThrowIfNull(submitApproval);
        this.sessionId = sessionId;
        this.campaignGeneration = campaignGeneration;
        this.gmIdentity = gmIdentity;
        this.campaignId = campaignId;
        this.requestOwnerApproval = requestOwnerApproval;
        this.submitApproval = submitApproval;
        this.clock = clock ?? TimeProvider.System;
        this.verificationTimeout = verificationTimeout ?? TimeSpan.FromSeconds(30);
        if (this.verificationTimeout <= TimeSpan.Zero || this.verificationTimeout > TimeSpan.FromMinutes(2))
            throw new ArgumentOutOfRangeException(nameof(verificationTimeout));
    }

    /// <summary>Retire authorization on disconnect, role loss or campaign replacement.</summary>
    internal void Revoke()
    {
        lock (gate) revoked = true;
        _ = FinishCancellationAsync(revokedSignal.CancelAsync());
    }

    private static async Task FinishCancellationAsync(Task cancellation, CancellationTokenSource? dispose = null)
    {
        try { await cancellation; }
        catch (AggregateException) { /* A failed cancellation callback cannot restore authorization. */ }
        finally { dispose?.Dispose(); }
    }

    internal NativeMutationResult? GetDisposition(Guid proposalId)
    {
        lock (gate) return dispositions.GetValueOrDefault(proposalId);
    }

    private bool MatchesSession(NativeMutationProposal proposal) => proposal.Id != Guid.Empty &&
        proposal.SessionId == sessionId && proposal.Scope is { } scope &&
        scope.CampaignGeneration == campaignGeneration && scope.PlayerName == gmIdentity && scope.CampaignId == campaignId &&
        !string.IsNullOrWhiteSpace(scope.MapId) && scope.ServerPolicy is { IsEmpty: false } && scope.PolicyEpoch >= 0 &&
        !string.IsNullOrWhiteSpace(proposal.Operation) && !string.IsNullOrWhiteSpace(proposal.Target) &&
        proposal.Expected is { IsEmpty: false } && proposal.Proposed is { IsEmpty: false } &&
        !proposal.Expected.Equals(proposal.Proposed);

    /// <summary>
    /// Approve and hand off a frozen proposal at most once. Cancellation applies until handoff.
    /// After handoff, the independently owned verification result must be retained, even if a
    /// caller disconnects or stops awaiting this task. Transport failure leaves the session retired.
    /// </summary>
    internal async Task<NativeMutationResult> AuthorizeAsync(NativeMutationProposal proposal,
        CancellationToken callerCancellation = default)
    {
        ArgumentNullException.ThrowIfNull(proposal);
        var unsent = new NativeMutationResult(proposal, NativeMutationDisposition.Unsent);
        lock (gate)
        {
            if (revoked || active || dispositions.Count >= ProposalLimit || !MatchesSession(proposal) ||
                dispositions.ContainsKey(proposal.Id))
                return unsent;
            active = true;
            dispositions.Add(proposal.Id, null);
        }

        var result = unsent;
        CancellationTokenSource? approvalCancellation = null;
        Task cancellationDelivery = Task.CompletedTask;
        try
        {
            approvalCancellation = CancellationTokenSource.CreateLinkedTokenSource(
                callerCancellation, revokedSignal.Token);
            var intent = approvalCancellation.Token;
            var now = clock.GetUtcNow().ToUnixTimeMilliseconds();
            if (proposal.ExpiresAtEpochMillis <= now ||
                proposal.ExpiresAtEpochMillis > DateTimeOffset.MaxValue.ToUnixTimeMilliseconds() ||
                approvalCancellation.IsCancellationRequested) return result;
            var remaining = proposal.ExpiresAtEpochMillis - now;
            if (remaining > TimeSpan.FromMinutes(2).TotalMilliseconds) return result;

            bool approved;
            try
            {
                approved = await Task.Run(() => requestOwnerApproval(proposal, intent), intent)
                    .WaitAsync(TimeSpan.FromMilliseconds(remaining), clock, intent);
            }
            catch (Exception)
            {
                // Approval unavailable, denied by cancellation, or failed to complete before expiry.
                // No grant is sent. Java must retire this pending proposal explicitly or by its TTL.
                cancellationDelivery = approvalCancellation.CancelAsync();
                return result;
            }

            lock (gate)
            {
                if (!approved || revoked || callerCancellation.IsCancellationRequested ||
                    clock.GetUtcNow().ToUnixTimeMilliseconds() >= proposal.ExpiresAtEpochMillis)
                    return result;

                // From here an approval may have reached Java. The token conveys cancellation
                // intent only. Keep awaiting Java's final disposition rather than cancelling
                // that wait; transport failures cannot establish that a mutation was unsent.
                result = new(proposal, NativeMutationDisposition.Uncertain);
                dispositions[proposal.Id] = result;
            }

            // Do not invoke external code while holding the session gate. Start the deadline
            // even if a trusted callback blocks before returning its asynchronous task.
            var verification = Task.Run(() =>
            {
                lock (gate)
                {
                    if (revoked || intent.IsCancellationRequested ||
                        clock.GetUtcNow().ToUnixTimeMilliseconds() >= proposal.ExpiresAtEpochMillis)
                        return Task.FromResult(unsent);
                }
                return submitApproval(new(proposal, true), intent);
            });
            NativeMutationResult reported;
            try
            {
                reported = await verification.WaitAsync(verificationTimeout, clock);
            }
            catch (TimeoutException)
            {
                cancellationDelivery = approvalCancellation.CancelAsync();
                return result;
            }
            if (reported.Proposal == proposal && Enum.IsDefined(reported.Disposition))
                result = reported;
            return result;
        }
        catch (Exception) when (result.Disposition == NativeMutationDisposition.Uncertain)
        {
            return result;
        }
        finally
        {
            // Do not wait for a blocked cancellation callback to retire the session. Keep the
            // token source alive until that notification finishes.
            if (approvalCancellation is not null) _ = FinishCancellationAsync(cancellationDelivery, approvalCancellation);
            lock (gate)
            {
                dispositions[proposal.Id] = result;
                if (result.Disposition == NativeMutationDisposition.Uncertain) revoked = true;
                active = false;
            }
        }
    }
}
