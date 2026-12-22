// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public class NativeMutationAuthorizationTests
{
    private static readonly Guid SessionId = Guid.NewGuid();
    private static readonly NativeMutationScope Scope = new("campaign-fixture", 1, "map-fixture", "gm-fixture",
        ByteString.CopyFromUtf8("policy"), false, false, false, 1);

    private static NativeMutationProposal Proposal() => new(Guid.NewGuid(), SessionId, Scope, "fixture_operation", "target-fixture",
        ByteString.CopyFromUtf8("expected"), ByteString.CopyFromUtf8("proposed"),
        DateTimeOffset.UtcNow.AddMinutes(1).ToUnixTimeMilliseconds());

    private static NativeMutationAuthorizationSession Session(Func<NativeMutationProposal, CancellationToken, Task<bool>> approve,
        Func<NativeMutationApproval, CancellationToken, Task<NativeMutationResult>> send, TimeSpan? timeout = null) =>
        new(SessionId, Scope.CampaignGeneration, Scope.PlayerName, Scope.CampaignId, approve, send,
            verificationTimeout: timeout);

    private static Task<NativeMutationResult> Verified(NativeMutationApproval grant, CancellationToken _) =>
        Task.FromResult(new NativeMutationResult(grant.Proposal, NativeMutationDisposition.Verified));

    [TestMethod]
    public async Task IndependentApprovalBindsExactProposalAndRejectsReplay()
    {
        var proposal = Proposal();
        var approvals = 0;
        var sends = 0;
        var session = Session((requested, _) =>
        {
            Assert.AreEqual(proposal, requested);
            approvals++;
            return Task.FromResult(true);
        }, (grant, token) =>
        {
            Assert.IsTrue(grant.Approved);
            Assert.AreEqual(proposal, grant.Proposal);
            sends++;
            return Verified(grant, token);
        });

        Assert.AreEqual(NativeMutationDisposition.Verified, (await session.AuthorizeAsync(proposal)).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(proposal)).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(proposal with
        { Proposed = ByteString.CopyFromUtf8("changed") })).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(proposal with
        { Scope = proposal.Scope with { PolicyEpoch = Scope.PolicyEpoch + 1 } })).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Verified, session.GetDisposition(proposal.Id)?.Disposition);
        Assert.AreEqual(1, approvals);
        Assert.AreEqual(1, sends);
        Assert.DoesNotContain("target-fixture", proposal.ToString());
        Assert.DoesNotContain("campaign-fixture", Scope.ToString());
    }

    [TestMethod]
    public async Task WrongSessionGenerationIdentityOrMissingEvidenceNeverReachesOwnerOrTransport()
    {
        var proposal = Proposal();
        var approvals = 0;
        var sends = 0;
        var session = Session((_, _) => { approvals++; return Task.FromResult(true); },
            (grant, token) => { sends++; return Verified(grant, token); });
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(proposal with { SessionId = Guid.NewGuid() })).Disposition);
        foreach (var scope in new[] { Scope with { CampaignGeneration = 2 },
            Scope with { PlayerName = "other" }, Scope with { CampaignId = "other" }, Scope with { MapId = "" },
            Scope with { ServerPolicy = ByteString.Empty }, Scope with { PolicyEpoch = -1 } })
            Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(proposal with { Scope = scope })).Disposition);
        Assert.IsNull(session.GetDisposition(proposal.Id));
        foreach (var invalid in new[] { proposal with { Expected = ByteString.Empty },
            proposal with { Proposed = ByteString.Empty }, proposal with { Proposed = proposal.Expected } })
            Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(invalid)).Disposition);
        Assert.AreEqual(0, approvals);
        Assert.AreEqual(0, sends);
    }

    [TestMethod]
    public async Task DeniedExpiredOrCancelledProposalCannotSendOrBeReplayed()
    {
        var calls = 0;
        var sends = 0;
        var session = Session((_, _) => { calls++; return Task.FromResult(false); },
            (_, _) => { sends++; throw new AssertFailedException("Unexpected handoff"); });
        var denied = Proposal();
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(denied)).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(denied)).Disposition);
        foreach (var expiry in new[] { long.MinValue, long.MaxValue, DateTimeOffset.UtcNow.AddSeconds(-1).ToUnixTimeMilliseconds() })
            Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal() with
            { ExpiresAtEpochMillis = expiry })).Disposition);
        using var cancelled = new CancellationTokenSource();
        cancelled.Cancel();
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal(), cancelled.Token)).Disposition);
        Assert.AreEqual(1, calls);
        Assert.AreEqual(0, sends);
    }

    [TestMethod]
    public async Task RevokeWhileOwnerIsDecidingPreventsHandoff()
    {
        var decision = new TaskCompletionSource<bool>();
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var sends = 0;
        var session = Session((_, _) => { started.SetResult(); return decision.Task; },
            (_, _) => { sends++; throw new InvalidOperationException(); });
        var pending = session.AuthorizeAsync(Proposal());
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        session.Revoke();
        decision.TrySetResult(true);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await pending).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
        Assert.AreEqual(0, sends);
    }

    [TestMethod]
    public async Task CancellationAfterHandoffConveysIntentAndRetainsVerifiedResult()
    {
        using var cancelled = new CancellationTokenSource();
        var resultSource = new TaskCompletionSource<NativeMutationResult>();
        var started = new TaskCompletionSource<CancellationToken>(TaskCreationOptions.RunContinuationsAsynchronously);
        var proposal = Proposal();
        var session = Session((_, _) => Task.FromResult(true), (_, token) => { started.SetResult(token); return resultSource.Task; });
        var pending = session.AuthorizeAsync(proposal, cancelled.Token);
        var intent = await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        cancelled.Cancel();
        Assert.IsTrue(intent.IsCancellationRequested);
        Assert.IsFalse(pending.IsCompleted);
        Assert.AreEqual(NativeMutationDisposition.Uncertain, session.GetDisposition(proposal.Id)?.Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
        resultSource.SetResult(new(proposal, NativeMutationDisposition.Verified, ActivityCursorReset: true));
        Assert.AreEqual(NativeMutationDisposition.Verified, (await pending).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Verified, session.GetDisposition(proposal.Id)?.Disposition);
        Assert.IsTrue(session.GetDisposition(proposal.Id)?.ActivityCursorReset);
    }

    [TestMethod]
    public async Task HandoffFailureOrMismatchedEvidenceRetiresSession()
    {
        var proposal = Proposal();
        foreach (var send in new Func<NativeMutationApproval, CancellationToken, Task<NativeMutationResult>>[]
        {
            (_, _) => throw new IOException("fixture IPC failed"),
            (_, _) => Task.FromException<NativeMutationResult>(new IOException("fixture IPC disconnected")),
            (grant, _) => Task.FromResult(new NativeMutationResult(grant.Proposal with { Target = "wrong" }, NativeMutationDisposition.Verified)),
            (grant, _) => Task.FromResult(new NativeMutationResult(grant.Proposal with
            { Scope = grant.Proposal.Scope with { PolicyEpoch = Scope.PolicyEpoch + 1 } }, NativeMutationDisposition.Verified))
        })
        {
            var session = Session((_, _) => Task.FromResult(true), send);
            Assert.AreEqual(NativeMutationDisposition.Uncertain, (await session.AuthorizeAsync(proposal)).Disposition);
            Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
            Assert.AreEqual(NativeMutationDisposition.Uncertain, session.GetDisposition(proposal.Id)?.Disposition);
        }
    }

    [TestMethod]
    public async Task HungHandoffExpiresConservativelyAndSessionCannotResume()
    {
        var proposal = Proposal();
        var never = new TaskCompletionSource<NativeMutationResult>();
        var started = new TaskCompletionSource<CancellationToken>(TaskCreationOptions.RunContinuationsAsynchronously);
        var session = Session((_, _) => Task.FromResult(true), (_, token) =>
        { started.SetResult(token); return never.Task; }, TimeSpan.FromSeconds(1));
        var pending = session.AuthorizeAsync(proposal);
        var intent = await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.AreEqual(NativeMutationDisposition.Uncertain, (await pending).Disposition);
        Assert.IsTrue(intent.IsCancellationRequested);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Uncertain, session.GetDisposition(proposal.Id)?.Disposition);
    }

    [TestMethod]
    public async Task ApprovalTimeoutSignalsCancellationAndCannotSendLateApproval()
    {
        var started = new TaskCompletionSource<CancellationToken>(TaskCreationOptions.RunContinuationsAsynchronously);
        var decision = new TaskCompletionSource<bool>();
        var sent = 0;
        var session = Session((_, token) => { started.SetResult(token); return decision.Task; },
            (grant, token) => { sent++; return Verified(grant, token); });
        var proposal = Proposal() with { ExpiresAtEpochMillis = DateTimeOffset.UtcNow.AddSeconds(1).ToUnixTimeMilliseconds() };
        var pending = session.AuthorizeAsync(proposal);
        var intent = await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await pending).Disposition);
        Assert.IsTrue(intent.IsCancellationRequested);
        decision.SetResult(true);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(proposal)).Disposition);
        Assert.AreEqual(0, sent);
    }

    [TestMethod]
    public async Task ApprovalTimeoutDoesNotWaitForOrExposeFailingCancellationCallback()
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var decision = new TaskCompletionSource<bool>();
        var session = Session((_, token) =>
        {
            token.Register(() =>
            {
                entered.SetResult();
                release.Task.GetAwaiter().GetResult();
                throw new InvalidOperationException("fixture-private");
            });
            return decision.Task;
        }, Verified);
        try
        {
            var proposal = Proposal() with { ExpiresAtEpochMillis = DateTimeOffset.UtcNow.AddSeconds(1).ToUnixTimeMilliseconds() };
            var pending = session.AuthorizeAsync(proposal);
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.AreEqual(NativeMutationDisposition.Unsent, (await pending.WaitAsync(TimeSpan.FromSeconds(5))).Disposition);
            Assert.AreEqual(NativeMutationDisposition.Unsent, session.GetDisposition(proposal.Id)?.Disposition);
        }
        finally
        {
            release.TrySetResult();
            decision.TrySetResult(true);
        }
    }

    [TestMethod]
    public async Task SynchronousTransportDelayCannotHoldGateOrEscapeDeadline()
    {
        var started = new TaskCompletionSource<CancellationToken>(TaskCreationOptions.RunContinuationsAsynchronously);
        var proposal = Proposal();
        var session = Session((_, _) => Task.FromResult(true), (grant, token) =>
        {
            started.SetResult(token);
            token.WaitHandle.WaitOne(TimeSpan.FromSeconds(5));
            return Verified(grant, token);
        }, TimeSpan.FromSeconds(1));
        var pending = session.AuthorizeAsync(proposal);
        var intent = await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Uncertain, (await pending).Disposition);
        Assert.IsTrue(intent.IsCancellationRequested);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
    }

    [TestMethod]
    public async Task BoundedReplayHistoryNeverReopensConsumedIds()
    {
        var calls = 0;
        var session = Session((_, _) => { calls++; return Task.FromResult(false); }, Verified);
        var first = Proposal();
        await session.AuthorizeAsync(first);
        for (var index = 1; index < NativeMutationAuthorizationSession.ProposalLimit; index++)
            await session.AuthorizeAsync(Proposal());
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(first)).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await session.AuthorizeAsync(Proposal())).Disposition);
        Assert.AreEqual(NativeMutationAuthorizationSession.ProposalLimit, calls);
    }
}
