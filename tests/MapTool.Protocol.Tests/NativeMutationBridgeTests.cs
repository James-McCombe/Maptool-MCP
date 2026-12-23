// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Diagnostics;
using System.Text;
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;
using MapTool.IsolatedEncounter;
using MapTool.Protocol;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class NativeMutationBridgeTests
{
    private const string Campaign = "A0000000000000000000000000000001";
    private const string Map = "A0000000000000000000000000000002";
    private const string Token = "A0000000000000000000000000000003";
    private const string OtherToken = "A0000000000000000000000000000004";
    private static readonly Guid Session = Guid.NewGuid();
    private static readonly NativeMutationScope Scope = new(Campaign, 1, Map, "fixture-gm",
        new ServerPolicyDto { UsingAstarPathfinding = true }.ToByteString(), false, false, false, 1);
    private static readonly NativeMutationRequest Next = new("advance_initiative", Map, null, null, null, false);
    private static readonly NativeMutationRequest Move = new("move_token", Map, Token, 4, 2, false);

    internal static NativeMutationProposal Initiative()
    {
        var before = new InitiativeListDto { ZoneId = Map, Current = 0, Round = 1, HideNpc = true };
        before.Tokens.Add(new TokenInitiativeDto { TokenId = Token, State = "fixture-secret", Holding = true });
        before.Tokens.Add(new TokenInitiativeDto { TokenId = OtherToken });
        return new(Guid.NewGuid(), Session, Scope, "advance_initiative", Map, before.ToByteString(),
            InitiativeAdvancement.Advance(before).ToByteString(), DateTimeOffset.UtcNow.AddMinutes(1).ToUnixTimeMilliseconds());
    }

    private static NativeMutationProposal Movement()
    {
        var before = new TokenDto { Id = Token, Name = "fixture-secret", X = 100, Y = 100, Layer = "TOKEN",
            SnapToGrid = true, SnapToScale = true };
        before.Properties.Add("Description", "fixture-secret");
        var after = before.Clone();
        after.LastX = before.X;
        after.LastY = before.Y;
        after.X = 200;
        after.Y = 100;
        after.LastPath = new PathDto();
        after.LastPath.Cells.Add(new IntPointDto { X = 2, Y = 2 });
        after.LastPath.Cells.Add(new IntPointDto { X = 3, Y = 2 });
        after.LastPath.Cells.Add(new IntPointDto { X = 4, Y = 2 });
        after.LastPath.Waypoints.Add(after.LastPath.Cells[0].Clone());
        after.LastPath.Waypoints.Add(after.LastPath.Cells[^1].Clone());
        return new(Guid.NewGuid(), Session, Scope, "move_token", Token, before.ToByteString(), after.ToByteString(),
            DateTimeOffset.UtcNow.AddMinutes(1).ToUnixTimeMilliseconds(), new(50, 0, 0));
    }

    private static JsonElement Envelope(object result) => JsonSerializer.SerializeToElement(new { success = true, result });

    internal static JsonElement Preparation(NativeMutationProposal proposal)
    {
        var result = new Dictionary<string, object>
        {
            ["id"] = proposal.Id.ToString("D"), ["sessionId"] = proposal.SessionId.ToString("D"),
            ["scope"] = new
            {
                campaignId = proposal.Scope.CampaignId, campaignGeneration = proposal.Scope.CampaignGeneration,
                mapId = proposal.Scope.MapId, playerName = proposal.Scope.PlayerName,
                serverPolicy = proposal.Scope.ServerPolicy.ToBase64(), proposal.Scope.InitiativePanelButtonsDisabled,
                proposal.Scope.InitiativeOwnerPermissions, proposal.Scope.InitiativeMovementLock, policyEpoch = proposal.Scope.PolicyEpoch
            },
            ["operation"] = proposal.Operation, ["target"] = proposal.Target, ["expected"] = proposal.Expected.ToBase64(),
            ["proposed"] = proposal.Proposed.ToBase64(), ["expiresAtEpochMillis"] = proposal.ExpiresAtEpochMillis,
            ["activityCursorReset"] = false
        };
        // Serialize exactly the Java contract's camel-case policy and grid field names.
        if (proposal.Grid is { } grid) result.Add("grid", grid);
        return JsonSerializer.SerializeToElement(new { success = true, result },
            new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.CamelCase });
    }

    internal static JsonElement Terminal(NativeMutationProposal proposal, string outcome, string reason, bool reset = false) =>
        Envelope(new { id = proposal.Id.ToString("D"), sessionId = proposal.SessionId.ToString("D"), outcome, reason,
            activityCursorReset = reset });

    private static string Outcome(JsonElement result) => result.GetProperty("outcome").GetString()!;

    private static JsonElement WithGameplay(JsonElement message, JsonElement metadata)
    {
        var copy = JsonNode.Parse(message.GetRawText())!;
        copy["result"]!["gameplay"] = JsonNode.Parse(metadata.GetRawText());
        return JsonSerializer.SerializeToElement(copy);
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task VanillaRejectsGameplayOnProposalOrTerminal(bool terminal)
    {
        var proposal = Initiative();
        int prompts = 0;
        var preparation = terminal ? Preparation(proposal) : WithGameplay(Preparation(proposal), GameplayFixture.Metadata(4));
        var verified = WithGameplay(Terminal(proposal, "VERIFIED", "VERIFIED"), GameplayFixture.Metadata(4));
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) =>
        {
            prompts++;
            return Task.FromResult(true);
        }), (operation, _, _, _) => Task.FromResult(operation switch
        {
            "prepare_mutation" => preparation,
            "cancel_mutation" => Terminal(proposal, "UNSENT", "CANCELLED"),
            _ => verified
        }));
        Assert.AreEqual(terminal ? "uncertain" : "unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(terminal ? 1 : 0, prompts);
        var again = await bridge.ExecuteAsync(Next, CancellationToken.None);
        Assert.AreEqual("authorization_unavailable", again.GetProperty("reason").GetString());
    }

    [TestMethod]
    [DataRow("missing")]
    [DataRow("extra_effect")]
    [DataRow("unrelated_change")]
    [DataRow("wrong_terminal")]
    [DataRow("missing_terminal")]
    [DataRow("hidden_veto")]
    public async Task GameplayRequiresExactOrderedEvidenceAndDisposition(string fault)
    {
        var before = new TokenDto { Id = Token, Layer = "TOKEN", SnapToGrid = true, SnapToScale = true,
            IsVisible = true, Width = 50, Height = 50 };
        before.Properties.Add("fixturemarker", "preserve Synthetic first");
        var after = before.Clone();
        after.X = 200;
        after.LastPath = new PathDto();
        for (int i = 0; i <= 4; i++) after.LastPath.Cells.Add(new IntPointDto { X = i });
        after.LastPath.Waypoints.Add(after.LastPath.Cells[0]);
        after.LastPath.Waypoints.Add(after.LastPath.Cells[^1]);
        after.Properties.Add("FixtureEffect", "veto-retained");
        if (fault == "unrelated_change") after.Name = "not approved";
        var proposal = Movement() with { Scope = Scope with { PlayerName = "mvp2e-writer" },
            Expected = before.ToByteString(), Proposed = after.ToByteString() };
        var metadata = GameplayFixture.Metadata(1);
        var preparation = Preparation(proposal);
        if (fault != "missing")
            preparation = WithGameplay(preparation, fault == "extra_effect" ? JsonSerializer.SerializeToElement(new
            {
                phase = "move", handler = "onTokenMove", effects = new[] { "putToken", "putToken:FixtureEffect=veto-retained", "putToken" },
                expectedVeto = true
            }) : metadata);
        int prompts = 0;
        var options = new GameplayFixture().Options with { RequestOwnerApproval = (_, _) =>
        {
            prompts++;
            return Task.FromResult(true);
        }};
        using var bridge = new NativeMutationBridge(options, (operation, _, _, _) => Task.FromResult(operation switch
        {
            "prepare_mutation" => preparation,
            "cancel_mutation" => Terminal(proposal, "UNSENT", "CANCELLED"),
            _ when fault == "missing_terminal" => Terminal(proposal, "VERIFIED", "VETO_HELD"),
            _ => WithGameplay(Terminal(proposal, "VERIFIED", fault == "hidden_veto" ? "VERIFIED" : "VETO_HELD"),
                fault == "wrong_terminal" ? GameplayFixture.Metadata(2) : metadata)
        }));
        bool submitted = fault is "wrong_terminal" or "missing_terminal" or "hidden_veto";
        var result = await bridge.ExecuteAsync(Move with { Y = 0 }, CancellationToken.None);
        Assert.AreEqual(submitted ? "uncertain" : "unsent", Outcome(result));
        Assert.AreEqual(submitted ? 1 : 0, prompts);
        var again = await bridge.ExecuteAsync(Next, CancellationToken.None);
        Assert.AreEqual("authorization_unavailable", again.GetProperty("reason").GetString());
    }

    [TestMethod]
    public async Task ApprovalSeesExactProposalAndOnlyPrivateCorrelationIsSent()
    {
        var proposal = Initiative();
        string? requestKey = null;
        int approvals = 0, sends = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (received, _) =>
        {
            Assert.AreEqual(proposal, received);
            approvals++;
            return Task.FromResult(true);
        }), (operation, parameters, intent, handoff) =>
        {
            var data = JsonSerializer.SerializeToElement(parameters);
            if (operation == "prepare_mutation")
            {
                requestKey = data.GetProperty("requestKey").GetString();
                Assert.IsTrue(Guid.TryParseExact(requestKey, "D", out _));
                Assert.AreEqual(Map, data.GetProperty("mapId").GetString());
                return Task.FromResult(Preparation(proposal));
            }
            Assert.AreEqual("approve_mutation", operation);
            Assert.AreEqual(requestKey, handoff);
            Assert.AreEqual(requestKey, data.GetProperty("requestKey").GetString());
            Assert.AreEqual(proposal.Id.ToString("D"), data.GetProperty("id").GetString());
            Assert.AreEqual(Session.ToString("D"), data.GetProperty("sessionId").GetString());
            Assert.HasCount(3, data.EnumerateObject().ToArray());
            sends++;
            return Task.FromResult(Terminal(proposal, "VERIFIED", "VERIFIED", reset: true));
        });

        var result = await bridge.ExecuteAsync(Next, CancellationToken.None);
        Assert.AreEqual("verified", Outcome(result));
        Assert.IsTrue(result.GetProperty("activityCursorReset").GetBoolean());
        Assert.AreEqual(OtherToken, result.GetProperty("summary").GetProperty("after").GetProperty("tokenId").GetString());
        Assert.DoesNotContain("fixture-secret", result.GetRawText());
        Assert.DoesNotContain(proposal.Expected.ToBase64(), result.GetRawText());
        Assert.AreEqual(1, approvals);
        Assert.AreEqual(1, sends);
    }

    [TestMethod]
    public async Task PreviewAndDenialCancelWithoutGrantAndNeverExposePayload()
    {
        var proposal = Movement();
        int prompts = 0, cancellations = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) =>
        { prompts++; return Task.FromResult(false); }), (operation, _, _, _) =>
        {
            if (operation == "prepare_mutation") return Task.FromResult(Preparation(proposal));
            Assert.AreEqual("cancel_mutation", operation);
            cancellations++;
            return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED", reset: true));
        });
        var preview = await bridge.ExecuteAsync(Move with { PreviewOnly = true }, CancellationToken.None);
        Assert.AreEqual("preview", Outcome(preview));
        Assert.AreEqual(2, preview.GetProperty("summary").GetProperty("stepCount").GetInt32());
        Assert.DoesNotContain("fixture-secret", preview.GetRawText());
        Assert.IsTrue(preview.GetProperty("activityCursorReset").GetBoolean());
        Assert.AreEqual(0, prompts);
        proposal = Movement();
        var denied = await bridge.ExecuteAsync(Move, CancellationToken.None);
        Assert.AreEqual("unsent", Outcome(denied));
        Assert.AreEqual("denied", denied.GetProperty("reason").GetString());
        Assert.AreEqual(1, prompts);
        Assert.AreEqual(2, cancellations);
    }

    [TestMethod]
    public async Task ConcurrentExecutionAndPreviewStayBusyUntilDenialIsSettled()
    {
        var proposal = Initiative();
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var decision = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        int prompts = 0, prepares = 0, cancels = 0, sends = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) =>
        {
            if (++prompts > 1) return Task.FromResult(true);
            entered.SetResult();
            return decision.Task;
        }), (operation, _, _, _) =>
        {
            if (operation == "prepare_mutation") { prepares++; return Task.FromResult(Preparation(proposal)); }
            if (operation == "cancel_mutation")
            {
                cancels++;
                return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED", reset: true));
            }
            Assert.AreEqual("approve_mutation", operation);
            sends++;
            return Task.FromResult(Terminal(proposal, "VERIFIED", "VERIFIED"));
        });

        var pending = bridge.ExecuteAsync(Next, CancellationToken.None);
        try
        {
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            foreach (var concurrent in new[] { Next, Move with { PreviewOnly = true } })
            {
                var busy = await bridge.ExecuteAsync(concurrent, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
                Assert.AreEqual("unsent", Outcome(busy));
                Assert.AreEqual("busy", busy.GetProperty("reason").GetString());
                Assert.IsFalse(busy.GetProperty("activityCursorReset").GetBoolean());
            }
            Assert.AreEqual(1, prepares);
            Assert.AreEqual(1, prompts);
            Assert.AreEqual(0, cancels);
            Assert.AreEqual(0, sends);
        }
        finally { decision.TrySetResult(false); }

        var denied = await pending.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.AreEqual("unsent", Outcome(denied));
        Assert.AreEqual("denied", denied.GetProperty("reason").GetString());
        Assert.IsTrue(denied.GetProperty("activityCursorReset").GetBoolean());
        Assert.AreEqual(1, cancels);
        Assert.AreEqual(0, sends);

        proposal = Initiative();
        Assert.AreEqual("verified", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5))));
        Assert.AreEqual(2, prepares);
        Assert.AreEqual(2, prompts);
        Assert.AreEqual(1, sends);
    }

    [TestMethod]
    [DataRow(true)]
    [DataRow(false)]
    public async Task CancellationWhileOwnerDecidesRejectsLateApprovalAndRequiresConfirmedCleanup(bool cleanupConfirmed)
    {
        var proposal = Initiative();
        var entered = new TaskCompletionSource<CancellationToken>(TaskCreationOptions.RunContinuationsAsynchronously);
        var decision = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var lateAnswer = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var cancellation = new CancellationTokenSource();
        int prompts = 0, prepares = 0, cancels = 0, sends = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, async (_, intent) =>
        {
            if (++prompts > 1) return true;
            entered.SetResult(intent);
            bool approved = await decision.Task;
            lateAnswer.SetResult(approved);
            return approved;
        }), (operation, _, _, _) =>
        {
            if (operation == "prepare_mutation") { prepares++; return Task.FromResult(Preparation(proposal)); }
            if (operation == "cancel_mutation")
            {
                cancels++;
                if (!cleanupConfirmed) throw new IOException("Fixture cancellation response unavailable.");
                return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED"));
            }
            Assert.AreEqual("approve_mutation", operation);
            sends++;
            return Task.FromResult(Terminal(proposal, "VERIFIED", "VERIFIED"));
        });

        var pending = bridge.ExecuteAsync(Next, cancellation.Token);
        try
        {
            var intent = await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            cancellation.Cancel();
            Assert.IsTrue(intent.IsCancellationRequested);
            var cancelled = await pending.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.AreEqual("unsent", Outcome(cancelled));
            Assert.AreEqual("cancelled", cancelled.GetProperty("reason").GetString());
            Assert.AreEqual(!cleanupConfirmed, cancelled.GetProperty("activityCursorReset").GetBoolean());
            Assert.AreEqual(1, cancels);
            Assert.AreEqual(0, sends);
        }
        finally { decision.TrySetResult(true); }

        Assert.IsTrue(await lateAnswer.Task.WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.AreEqual(0, sends);
        proposal = Initiative();
        var next = await bridge.ExecuteAsync(Next, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.AreEqual(cleanupConfirmed ? "verified" : "unsent", Outcome(next));
        if (!cleanupConfirmed) Assert.AreEqual("authorization_unavailable", next.GetProperty("reason").GetString());
        Assert.AreEqual(cleanupConfirmed ? 2 : 1, prepares);
        Assert.AreEqual(cleanupConfirmed ? 2 : 1, prompts);
        Assert.AreEqual(cleanupConfirmed ? 1 : 0, sends);
    }

    [TestMethod]
    public async Task MalformedProposalNeverReachesOwnerAndRetiresBridge()
    {
        var move = Movement();
        var changed = TokenDto.Parser.ParseFrom(move.Proposed);
        changed.Properties["Description"] = "injected";
        var initiative = Initiative();
        var changedInitiative = InitiativeListDto.Parser.ParseFrom(initiative.Proposed);
        changedInitiative.Tokens[0].Holding = false;

        foreach (var (request, proposal) in new[]
        {
            (Move, move with { Proposed = changed.ToByteString() }),
            (Move, move with { Grid = new(25, 0, 0) }),
            (Move with { X = 5 }, move),
            (Move, move with { Scope = Scope with { CampaignId = "wrong-campaign" } }),
            (Next, initiative with { Proposed = changedInitiative.ToByteString() }),
            (Next, initiative with { Scope = Scope with { InitiativePanelButtonsDisabled = true } })
        })
        {
            int prepares = 0, prompts = 0;
            using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) =>
                { prompts++; return Task.FromResult(false); }), (operation, _, _, _) =>
            {
                if (operation == "prepare_mutation") { prepares++; return Task.FromResult(Preparation(proposal)); }
                Assert.AreEqual("cancel_mutation", operation);
                return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED"));
            });
            Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(request, CancellationToken.None)));
            Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(request, CancellationToken.None)));
            Assert.AreEqual(1, prepares);
            Assert.AreEqual(0, prompts);
        }
    }

    [TestMethod]
    public async Task ReplayedPreviewAndScopeMismatchCannotReachOwner()
    {
        var proposal = Initiative();
        int prepares = 0, prompts = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) =>
            { prompts++; return Task.FromResult(false); }), (operation, _, _, _) =>
        {
            if (operation == "prepare_mutation") { prepares++; return Task.FromResult(Preparation(proposal)); }
            Assert.AreEqual("cancel_mutation", operation);
            return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED"));
        });
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next with { MapId = "other" }, CancellationToken.None)));
        Assert.AreEqual(0, prepares);
        Assert.AreEqual("preview", Outcome(await bridge.ExecuteAsync(Next with { PreviewOnly = true }, CancellationToken.None)));
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(2, prepares);
        Assert.AreEqual(0, prompts);
    }

    [TestMethod]
    public async Task CancellationAfterPossibleDispatchRetainsVerifiedOutcome()
    {
        var proposal = Initiative();
        using var cancellation = new CancellationTokenSource();
        var started = new TaskCompletionSource<CancellationToken>(TaskCreationOptions.RunContinuationsAsynchronously);
        var verified = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) => Task.FromResult(true)),
            (operation, _, intent, _) =>
            {
                if (operation == "prepare_mutation") return Task.FromResult(Preparation(proposal));
                Assert.AreEqual("approve_mutation", operation);
                started.SetResult(intent);
                return verified.Task;
            });
        var result = bridge.ExecuteAsync(Next, cancellation.Token);
        var token = await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        cancellation.Cancel();
        Assert.IsTrue(token.IsCancellationRequested);
        Assert.IsFalse(result.IsCompleted);
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        verified.SetResult(Terminal(proposal, "VERIFIED", "VERIFIED"));
        Assert.AreEqual("verified", Outcome(await result.WaitAsync(TimeSpan.FromSeconds(5))));
    }

    [TestMethod]
    public async Task MismatchedGrantResultIsUncertainAndFurtherWritesStayRetired()
    {
        var proposal = Initiative();
        int sends = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) => Task.FromResult(true)),
            (operation, _, _, _) =>
            {
                if (operation == "prepare_mutation") return Task.FromResult(Preparation(proposal));
                Assert.AreEqual("approve_mutation", operation);
                sends++;
                return Task.FromResult(Terminal(proposal with { Id = Guid.NewGuid() }, "VERIFIED", "VERIFIED"));
            });
        var result = await bridge.ExecuteAsync(Next, CancellationToken.None);
        Assert.AreEqual("uncertain", Outcome(result));
        Assert.IsTrue(result.GetProperty("activityCursorReset").GetBoolean());
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(1, sends);
    }

    [TestMethod]
    [DataRow("DISPATCH_FAILED")]
    [DataRow("VERIFICATION_TIMEOUT")]
    [DataRow("VERIFICATION_MISMATCH")]
    public async Task PostDispatchFailureCannotBeRepresentedAsUnsent(string reason)
    {
        var proposal = Initiative();
        int sends = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) => Task.FromResult(true)),
            (operation, _, _, _) =>
            {
                if (operation == "prepare_mutation") return Task.FromResult(Preparation(proposal));
                Assert.AreEqual("approve_mutation", operation);
                sends++;
                return Task.FromResult(Terminal(proposal, "UNSENT", reason));
            });
        var result = await bridge.ExecuteAsync(Next, CancellationToken.None);
        Assert.AreEqual("uncertain", Outcome(result));
        Assert.IsTrue(result.GetProperty("activityCursorReset").GetBoolean());
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(1, sends);
    }

    [TestMethod]
    public async Task CancellationConfirmedBeforeWriteIsUnsentAndPermitsFreshProposal()
    {
        var proposal = Initiative();
        using var cancellation = new CancellationTokenSource();
        int sends = 0, cancels = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) => Task.FromResult(true)),
            (operation, _, intent, _) =>
            {
                if (operation == "prepare_mutation") return Task.FromResult(Preparation(proposal));
                if (operation == "cancel_mutation")
                {
                    cancels++;
                    return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED"));
                }
                Assert.AreEqual("approve_mutation", operation);
                if (++sends == 1)
                {
                    cancellation.Cancel();
                    throw new NativeMutationApprovalNotSentException(intent);
                }
                return Task.FromResult(Terminal(proposal, "VERIFIED", "VERIFIED"));
            });
        var result = await bridge.ExecuteAsync(Next, cancellation.Token);
        Assert.AreEqual("unsent", Outcome(result));
        Assert.AreEqual("cancelled", result.GetProperty("reason").GetString());
        Assert.AreEqual(1, cancels);
        proposal = Initiative();
        Assert.AreEqual("verified", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(2, sends);
    }

    [TestMethod]
    public async Task CancellationWithoutBeforeWriteEvidenceRemainsUncertain()
    {
        var proposal = Initiative();
        using var cancellation = new CancellationTokenSource();
        int sends = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) => Task.FromResult(true)),
            (operation, _, intent, _) =>
            {
                if (operation == "prepare_mutation") return Task.FromResult(Preparation(proposal));
                Assert.AreEqual("approve_mutation", operation);
                sends++;
                cancellation.Cancel();
                throw new OperationCanceledException(intent);
            });
        Assert.AreEqual("uncertain", Outcome(await bridge.ExecuteAsync(Next, cancellation.Token)));
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(1, sends);
    }

    [TestMethod]
    public async Task PreviewIdsRemainConsumedAtReplayHistoryLimit()
    {
        var proposal = Initiative();
        int prepares = 0, prompts = 0;
        using var bridge = new NativeMutationBridge(new(Campaign, Map, (_, _) =>
            { prompts++; return Task.FromResult(false); }), (operation, _, _, _) =>
            {
                if (operation == "prepare_mutation")
                {
                    prepares++;
                    proposal = Initiative();
                    return Task.FromResult(Preparation(proposal));
                }
                Assert.AreEqual("cancel_mutation", operation);
                return Task.FromResult(Terminal(proposal, "UNSENT", "CANCELLED"));
            });
        for (int n = 0; n < NativeMutationAuthorizationSession.ProposalLimit; n++)
            Assert.AreEqual("preview", Outcome(await bridge.ExecuteAsync(Next with { PreviewOnly = true }, CancellationToken.None)));
        Assert.AreEqual("unsent", Outcome(await bridge.ExecuteAsync(Next, CancellationToken.None)));
        Assert.AreEqual(NativeMutationAuthorizationSession.ProposalLimit, prepares);
        Assert.AreEqual(0, prompts);
    }

    private static ProcessStartInfo AdapterFixture(string body)
    {
        var start = new ProcessStartInfo("powershell.exe");
        start.ArgumentList.Add("-NoProfile");
        start.ArgumentList.Add("-EncodedCommand");
        start.ArgumentList.Add(Convert.ToBase64String(Encoding.Unicode.GetBytes(body)));
        return start;
    }

    [TestMethod]
    public async Task AdapterPreCancelledApprovalNeverWritesGrantFrame()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(AdapterFixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $request = $line | ConvertFrom-Json
              if ($request.operation -notin @('get_status','shutdown')) { exit 1 }
              [Console]::WriteLine((@{id=$request.id;success=$true;result=@{operation=$request.operation}} | ConvertTo-Json -Compress))
              if ($request.operation -eq 'shutdown') { break }
            }
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        using var cancelled = new CancellationTokenSource();
        cancelled.Cancel();
        string requestKey = Guid.NewGuid().ToString("D");
        await Assert.ThrowsExactlyAsync<NativeMutationApprovalNotSentException>(() => adapter.RequestMutationAsync(
            "approve_mutation", new { requestKey }, cancelled.Token, requestKey));
        var response = await adapter.RequestAsync("get_status", null, deadline.Token);
        Assert.AreEqual("get_status", response.GetProperty("result").GetProperty("operation").GetString());
        await adapter.ShutdownAsync(deadline.Token);
    }

    [TestMethod]
    public async Task AdapterCancellationAfterFrameKeepsAwaitingCorrelatedResult()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        using var cancelled = new CancellationTokenSource();
        var frameObserved = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await using var adapter = new NativeAdapterProcess(AdapterFixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $grant = [Console]::ReadLine() | ConvertFrom-Json
            if ($grant.operation -ne 'approve_mutation') { exit 1 }
            [Console]::WriteLine('{"event":"grant_received","data":{},"version":1}')
            $cancel = [Console]::ReadLine() | ConvertFrom-Json
            if ($cancel.operation -ne 'cancel_mutation' -or $cancel.parameters.requestKey -ne $grant.parameters.requestKey) { exit 1 }
            [Console]::WriteLine((@{id=$cancel.id;success=$true;result=@{cancelled=$true}} | ConvertTo-Json -Compress))
            [Console]::WriteLine((@{id=$grant.id;success=$true;result=@{outcome='VERIFIED'}} | ConvertTo-Json -Compress))
            $shutdown = [Console]::ReadLine() | ConvertFrom-Json
            if ($shutdown.operation -ne 'shutdown') { exit 1 }
            [Console]::WriteLine((@{id=$shutdown.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
            """), message =>
        {
            if (message.GetProperty("event").GetString() == "grant_received") frameObserved.TrySetResult();
        });
        await adapter.Ready.WaitAsync(deadline.Token);
        string requestKey = Guid.NewGuid().ToString("D");
        var pending = adapter.RequestMutationAsync("approve_mutation", new { requestKey }, cancelled.Token, requestKey);
        await frameObserved.Task.WaitAsync(deadline.Token);
        cancelled.Cancel();
        var response = await pending.WaitAsync(deadline.Token);
        Assert.AreEqual("VERIFIED", response.GetProperty("result").GetProperty("outcome").GetString());
        await adapter.ShutdownAsync(deadline.Token);
    }
}
