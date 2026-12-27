// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Security.Cryptography;
using System.Text.Json;
using Google.Protobuf;
using Maptool;
using MapTool.Protocol;

namespace MapTool.ConsoleApp;

internal sealed record NativeMutationOptions(string CampaignId, string MapId,
    Func<NativeMutationProposal, CancellationToken, Task<bool>> RequestOwnerApproval)
{
    // Only the isolated test assemblies provide this validator. No launch flag or MCP
    // argument selects a different evidence contract in the console.
    internal Func<NativeMutationProposal, JsonElement>? FixturePreview { get; init; }
}

internal sealed record NativeMutationRequest(string Operation, string MapId, string? TokenId, int? X, int? Y, bool PreviewOnly);

/// <summary>Trusted host bridge for the privately owned native process and one explicitly scoped campaign.</summary>
internal sealed class NativeMutationBridge : IDisposable
{
    private const int CellLimit = 2048;
    private const int PathLimit = 256;
    private const int PayloadLimit = 1_048_576;
    private readonly NativeAdapterProcess? adapter;
    private readonly NativeMutationOptions options;
    private readonly Func<string, object, CancellationToken, string?, Task<JsonElement>> requestNative;
    private readonly object gate = new();
    private readonly HashSet<Guid> seenProposals = new();
    private readonly CancellationTokenSource retiredSignal = new();
    private NativeMutationAuthorizationSession? authorization;
    private Guid? sessionId;
    private long? generation;
    private string? playerName;
    private bool active;
    private bool retired;
    private Guid? activeProposalId;
    private string? activeRequestKey;

    internal NativeMutationBridge(NativeAdapterProcess adapter, NativeMutationOptions options)
        : this(options, adapter.RequestMutationAsync)
    {
        this.adapter = adapter;
        adapter.EventReceived += OnNativeEvent;
        _ = adapter.Completion.ContinueWith(_ => Retire(), CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
    }

    // Inject the trusted transport for deterministic bridge tests without a subprocess.
    internal NativeMutationBridge(NativeMutationOptions options,
        Func<string, object, CancellationToken, string?, Task<JsonElement>> requestNative)
    {
        ArgumentNullException.ThrowIfNull(options);
        ArgumentNullException.ThrowIfNull(options.RequestOwnerApproval);
        ArgumentNullException.ThrowIfNull(requestNative);
        if (!IsNativeId(options.CampaignId) || !IsNativeId(options.MapId))
            throw new ArgumentException("Invalid native mutation scope.");
        this.options = options;
        this.requestNative = requestNative;
    }

    private void OnNativeEvent(JsonElement message)
    {
        if (message.GetProperty("event").GetString() is "mutation_session_invalidated" or "connection_lost" or
            "runtime_error" or "disconnected") Retire();
    }

    private void Retire()
    {
        lock (gate)
        {
            if (retired) return;
            retired = true;
            authorization?.Revoke();
        }
        // Cancellation callbacks cannot delay retirement or reauthorize this session.
        _ = CompleteRetirementAsync(retiredSignal.CancelAsync());
    }

    private static async Task CompleteRetirementAsync(Task cancellation)
    {
        try { await cancellation; }
        catch (AggregateException) { /* A failed notification cannot restore authorization. */ }
    }

    public void Dispose()
    {
        if (adapter is not null) adapter.EventReceived -= OnNativeEvent;
        Retire();
    }

    private static bool IsIdentifier(string? value) => !string.IsNullOrWhiteSpace(value) && value.Length <= 128 &&
        !value.Any(char.IsControl);

    private static bool IsNativeId(string? value) => value is { Length: 32 } &&
        value.All(c => c is >= '0' and <= '9' or >= 'A' and <= 'F');

    private bool ValidRequest(NativeMutationRequest request) => request.MapId == options.MapId && (request.Operation switch
    {
        "advance_initiative" => request.TokenId is null && request.X is null && request.Y is null,
        "move_token" => IsNativeId(request.TokenId) && request.X is >= -CellLimit and <= CellLimit &&
            request.Y is >= -CellLimit and <= CellLimit,
        _ => false
    });

    internal static JsonElement Project(NativeMutationRequest request, string outcome, string reason, bool activityCursorReset,
        JsonElement? summary = null) => JsonSerializer.SerializeToElement(new
    {
        outcome, reason, operation = request.Operation, mapId = request.MapId,
        target = request.TokenId ?? request.MapId, activityCursorReset, summary
    });

    internal async Task<JsonElement> ExecuteAsync(NativeMutationRequest request, CancellationToken cancellationToken)
    {
        if (!ValidRequest(request)) return Project(request, "unsent", "invalid_scope_or_request", false);
        lock (gate)
        {
            if (retired || seenProposals.Count >= NativeMutationAuthorizationSession.ProposalLimit)
                return Project(request, "unsent", "authorization_unavailable", false);
            if (active) return Project(request, "unsent", "busy", false);
            if (adapter is not null && !adapter.Ready.IsCompletedSuccessfully)
                return Project(request, "unsent", "native_unavailable", false);
            active = true;
            activeRequestKey = Guid.NewGuid().ToString("D");
        }

        string requestKey = activeRequestKey!;
        bool cursorReset = false;
        bool possibleApproval = false;
        NativeMutationProposal? proposal = null;
        JsonElement? summary = null;
        using var intent = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, retiredSignal.Token);
        try
        {
            if (intent.IsCancellationRequested) return Project(request, "unsent", "cancelled", false);
            object parameters = request.Operation == "move_token"
                ? new { requestKey, operation = request.Operation, mapId = request.MapId, tokenId = request.TokenId,
                    to = new { x = request.X, y = request.Y } }
                : new { requestKey, operation = request.Operation, mapId = request.MapId };
            using var preparationDeadline = CancellationTokenSource.CreateLinkedTokenSource(intent.Token);
            preparationDeadline.CancelAfter(TimeSpan.FromSeconds(25));
            var prepared = ResultOf(await requestNative("prepare_mutation", parameters, preparationDeadline.Token, null)
                .WaitAsync(preparationDeadline.Token));
            cursorReset = prepared.GetProperty("activityCursorReset").GetBoolean();
            if (prepared.TryGetProperty("outcome", out _))
            {
                if (prepared.GetProperty("id").ValueKind != JsonValueKind.Null) throw InvalidEvidence();
                var terminal = ReadTerminal(prepared, null);
                if (terminal.Outcome != NativeMutationDisposition.Unsent) throw InvalidEvidence();
                return Project(request, "unsent", terminal.Reason, cursorReset);
            }

            proposal = ReadProposal(prepared);
            if (proposal.Operation != request.Operation || proposal.Target != (request.TokenId ?? request.MapId) ||
                proposal.Scope.MapId != request.MapId || proposal.Scope.CampaignId != options.CampaignId ||
                proposal.Scope.CampaignGeneration <= 0 || proposal.Scope.PolicyEpoch <= 0)
                throw InvalidEvidence();
            if (options.FixturePreview is { } validate)
            {
                if (proposal.Gameplay is null) throw InvalidEvidence();
                summary = validate(proposal);
            }
            else summary = CreatePreview(proposal);
            if (request.Operation == "move_token")
            {
                var destination = summary.Value.GetProperty("after");
                if (destination.GetProperty("cellX").GetInt32() != request.X ||
                    destination.GetProperty("cellY").GetInt32() != request.Y) throw InvalidEvidence();
            }
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (proposal.ExpiresAtEpochMillis <= now || proposal.ExpiresAtEpochMillis - now > 120_000)
                throw InvalidEvidence();

            lock (gate)
            {
                if (retired || intent.IsCancellationRequested) throw new OperationCanceledException();
                if ((sessionId is not null && sessionId != proposal.SessionId) ||
                    (generation is not null && generation != proposal.Scope.CampaignGeneration) ||
                    (playerName is not null && playerName != proposal.Scope.PlayerName) || !seenProposals.Add(proposal.Id))
                    throw InvalidEvidence();
                sessionId = proposal.SessionId;
                generation = proposal.Scope.CampaignGeneration;
                playerName = proposal.Scope.PlayerName;
                activeProposalId = proposal.Id;
                authorization ??= new NativeMutationAuthorizationSession(proposal.SessionId, generation.Value, playerName,
                    options.CampaignId, options.RequestOwnerApproval, SubmitApprovalAsync);
            }

            if (request.PreviewOnly)
            {
                cursorReset |= await CancelAsync(requestKey, proposal);
                return Project(request, "preview", "preview_only", cursorReset, summary);
            }

            possibleApproval = true;
            var decision = await authorization!.AuthorizeAsync(proposal, intent.Token);
            possibleApproval = decision.Disposition != NativeMutationDisposition.Unsent;
            cursorReset |= decision.ActivityCursorReset;
            if (decision.Disposition == NativeMutationDisposition.Uncertain)
            {
                Retire();
                // A possible dispatch is never retried or reclassified from a cancellation acknowledgement.
                return Project(request, "uncertain", decision.Reason, true, summary);
            }
            if (decision.Disposition == NativeMutationDisposition.Verified)
                return Project(request, decision.Reason == "veto_held" ? "veto_held" : "verified",
                    decision.Reason, cursorReset, summary);

            cursorReset |= await CancelAsync(requestKey, proposal);
            return Project(request, "unsent", decision.Reason, cursorReset, summary);
        }
        catch (Exception failure)
        {
            if (possibleApproval)
            {
                Retire();
                return Project(request, "uncertain", "verification_unavailable", true, summary);
            }
            if (failure is not OperationCanceledException) Retire();
            // Before any grant was submitted, failure cannot result in a campaign mutation.
            // The cancellation may reveal a refresh that cleared the activity cursor.
            cursorReset |= await CancelAsync(requestKey, proposal);
            return Project(request, "unsent", failure is OperationCanceledException ? "cancelled" : "invalid_or_unavailable_evidence",
                cursorReset);
        }
        finally
        {
            lock (gate)
            {
                activeProposalId = null;
                activeRequestKey = null;
                active = false;
            }
        }
    }

    private async Task<NativeMutationResult> SubmitApprovalAsync(NativeMutationApproval approval, CancellationToken intent)
    {
        string requestKey;
        lock (gate)
        {
            if (retired || intent.IsCancellationRequested || activeProposalId != approval.Proposal.Id ||
                activeRequestKey is null || !approval.Approved)
                return new(approval.Proposal, NativeMutationDisposition.Unsent, Reason: "cancelled");
            requestKey = activeRequestKey;
        }

        var proposal = approval.Proposal;
        long remaining = proposal.ExpiresAtEpochMillis - DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        if (remaining <= 0) return new(proposal, NativeMutationDisposition.Unsent, Reason: "expired");
        using var handoffDeadline = CancellationTokenSource.CreateLinkedTokenSource(intent);
        handoffDeadline.CancelAfter(TimeSpan.FromMilliseconds(remaining));
        JsonElement result;
        try
        {
            result = ResultOf(await requestNative("approve_mutation", new
            {
                requestKey, id = proposal.Id.ToString("D"), sessionId = proposal.SessionId.ToString("D")
            }, handoffDeadline.Token, requestKey));
        }
        catch (NativeMutationApprovalNotSentException)
        {
            return new(proposal, NativeMutationDisposition.Unsent,
                Reason: intent.IsCancellationRequested ? "cancelled" : "expired");
        }
        var terminal = ReadTerminal(result, proposal);
        return new(proposal, terminal.Outcome, terminal.CursorReset, terminal.Reason);
    }

    private async Task<bool> CancelAsync(string requestKey, NativeMutationProposal? proposal)
    {
        try
        {
            using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(6));
            var result = ResultOf(await requestNative("cancel_mutation", new { requestKey }, deadline.Token, null)
                .WaitAsync(deadline.Token));
            var terminal = ReadTerminal(result, proposal);
            if (terminal.Outcome != NativeMutationDisposition.Unsent) throw InvalidEvidence();
            return terminal.CursorReset;
        }
        catch (Exception)
        {
            // An abandoned proposal must never allow this bridge to start a different operation.
            Retire();
            return true;
        }
    }

    private (NativeMutationDisposition Outcome, string Reason, bool CursorReset) ReadTerminal(JsonElement result,
        NativeMutationProposal? proposal)
    {
        Guid replySession = ReadGuid(result, "sessionId");
        lock (gate)
        {
            if (sessionId is not null && sessionId != replySession) throw InvalidEvidence();
            sessionId = replySession;
        }
        if (proposal is not null && (proposal.SessionId != replySession || ReadGuid(result, "id") != proposal.Id))
            throw InvalidEvidence();

        NativeMutationDisposition outcome = result.GetProperty("outcome").GetString() switch
        {
            "UNSENT" => NativeMutationDisposition.Unsent,
            "VERIFIED" => NativeMutationDisposition.Verified,
            "UNCERTAIN" => NativeMutationDisposition.Uncertain,
            _ => throw InvalidEvidence()
        };
        bool veto = false;
        var gameplay = ReadGameplay(result);
        if (outcome == NativeMutationDisposition.Verified && proposal?.Gameplay is { } approved)
        {
            if (options.FixturePreview is null || gameplay is null ||
                !JsonElement.DeepEquals(approved, gameplay.Value)) throw InvalidEvidence();
            veto = approved.GetProperty("expectedVeto").GetBoolean();
        }
        else if (gameplay is not null) throw InvalidEvidence();
        var reason = result.GetProperty("reason").GetString() switch
        {
            "DENIED" => "denied", "REJECTED_APPROVAL" => "rejected_approval", "CANCELLED" => "cancelled",
            "EXPIRED" => "expired", "STALE" => "stale", "NO_CHANGE" => "no_change", "REFRESH_FAILED" => "refresh_failed",
            "PROPOSAL_TIMEOUT" => "proposal_timeout", "DISPATCH_FAILED" => "dispatch_failed",
            "VERIFICATION_TIMEOUT" => "verification_timeout", "VERIFICATION_MISMATCH" => "verification_mismatch",
            "CLOSED" => "closed", "VERIFIED" => "verified", "VETO_HELD" when veto => "veto_held",
            _ => throw InvalidEvidence()
        };
        // Only the coordinator's actual outcome/reason pairs can establish whether the
        // operation was unsent. In particular, a post-dispatch failure must remain uncertain.
        bool consistent = outcome switch
        {
            NativeMutationDisposition.Unsent => reason is "denied" or "rejected_approval" or "cancelled" or "expired" or
                "stale" or "no_change" or "refresh_failed" or "proposal_timeout" or "closed",
            NativeMutationDisposition.Verified => reason == (veto ? "veto_held" : "verified"),
            NativeMutationDisposition.Uncertain => reason is "stale" or "refresh_failed" or "dispatch_failed" or
                "verification_timeout" or "verification_mismatch" or "closed",
            _ => false
        };
        if (!consistent) throw InvalidEvidence();
        return (outcome, reason, result.GetProperty("activityCursorReset").GetBoolean());
    }

    private static JsonElement ResultOf(JsonElement response) => response.GetProperty("success").GetBoolean()
        ? response.GetProperty("result") : throw InvalidEvidence();

    private static JsonException InvalidEvidence() => new("Unexpected native mutation evidence.");

    private static Guid ReadGuid(JsonElement data, string key)
    {
        string? value = data.GetProperty(key).GetString();
        if (!Guid.TryParseExact(value, "D", out var id) || id == Guid.Empty || id.ToString("D") != value)
            throw InvalidEvidence();
        return id;
    }

    private static string ReadIdentifier(JsonElement data, string key)
    {
        var value = data.GetProperty(key).GetString();
        return IsIdentifier(value) ? value! : throw InvalidEvidence();
    }

    private static ByteString ReadBytes(JsonElement data, string key, int limit)
    {
        var encoded = data.GetProperty(key).GetString();
        if (string.IsNullOrEmpty(encoded) || encoded.Length > ((limit + 2) / 3) * 4) throw InvalidEvidence();
        var bytes = Convert.FromBase64String(encoded);
        if (bytes.Length == 0 || bytes.Length > limit || Convert.ToBase64String(bytes) != encoded) throw InvalidEvidence();
        return ByteString.CopyFrom(bytes);
    }

    private static JsonElement? ReadGameplay(JsonElement data)
    {
        if (!data.TryGetProperty("gameplay", out var gameplay)) return null;
        if (gameplay.ValueKind != JsonValueKind.Object ||
            data.EnumerateObject().Count(field => field.NameEquals("gameplay")) != 1) throw InvalidEvidence();
        return gameplay.Clone();
    }

    private static NativeMutationProposal ReadProposal(JsonElement data)
    {
        var scope = data.GetProperty("scope");
        var nativeScope = new NativeMutationScope(ReadIdentifier(scope, "campaignId"), scope.GetProperty("campaignGeneration").GetInt64(),
            ReadIdentifier(scope, "mapId"), ReadIdentifier(scope, "playerName"), ReadBytes(scope, "serverPolicy", 4096),
            scope.GetProperty("initiativePanelButtonsDisabled").GetBoolean(), scope.GetProperty("initiativeOwnerPermissions").GetBoolean(),
            scope.GetProperty("initiativeMovementLock").GetBoolean(), scope.GetProperty("policyEpoch").GetInt64());
        NativeMutationGrid? grid = data.TryGetProperty("grid", out var gridData)
            ? new(gridData.GetProperty("size").GetInt32(), gridData.GetProperty("offsetX").GetInt32(),
                gridData.GetProperty("offsetY").GetInt32()) : null;
        return new(ReadGuid(data, "id"), ReadGuid(data, "sessionId"), nativeScope, ReadIdentifier(data, "operation"),
            ReadIdentifier(data, "target"), ReadBytes(data, "expected", PayloadLimit), ReadBytes(data, "proposed", PayloadLimit),
            data.GetProperty("expiresAtEpochMillis").GetInt64(), grid) { Gameplay = ReadGameplay(data) };
    }

    /// <summary>Validate the actual native DTOs and project only bounded human-readable evidence.</summary>
    internal static JsonElement CreatePreview(NativeMutationProposal proposal)
    {
        if (proposal.Gameplay is not null || proposal.Expected.Equals(proposal.Proposed)) throw InvalidEvidence();
        var policy = ServerPolicyDto.Parser.ParseFrom(proposal.Scope.ServerPolicy);
        return proposal.Operation switch
        {
            "advance_initiative" => InitiativePreview(proposal),
            "move_token" => MovementPreview(proposal, policy),
            _ => throw InvalidEvidence()
        };
    }

    private static JsonElement InitiativePreview(NativeMutationProposal proposal)
    {
        var before = InitiativeListDto.Parser.ParseFrom(proposal.Expected);
        var after = InitiativeListDto.Parser.ParseFrom(proposal.Proposed);
        if (proposal.Grid is not null || proposal.Scope.InitiativePanelButtonsDisabled || proposal.Target != proposal.Scope.MapId ||
            before.ZoneId != proposal.Target || before.Tokens.Count is < 1 or > 1024 || before.Current >= before.Tokens.Count ||
            !before.Tokens.All(token => IsNativeId(token.TokenId)) || !InitiativeAdvancement.Advance(before).Equals(after))
            throw InvalidEvidence();
        // The pinned Java server drops unknown initiative fields during import. Refuse them
        // independently, including unknown wrapper fields lost when C# materializes state.
        var known = new InitiativeListDto { ZoneId = before.ZoneId, Current = before.Current, Round = before.Round, HideNpc = before.HideNpc };
        foreach (var entry in before.Tokens)
            known.Tokens.Add(new TokenInitiativeDto { TokenId = entry.TokenId, Holding = entry.Holding, State = entry.State });
        if (!known.Equals(before) || !before.ToByteString().Equals(proposal.Expected) ||
            !after.ToByteString().Equals(proposal.Proposed)) throw InvalidEvidence();
        static object Point(InitiativeListDto list) => new
        {
            round = list.Round, index = list.Current,
            tokenId = list.Current >= 0 ? list.Tokens[list.Current].TokenId : null
        };
        return JsonSerializer.SerializeToElement(new { before = Point(before), after = Point(after), entryCount = before.Tokens.Count });
    }

    private static JsonElement MovementPreview(NativeMutationProposal proposal, ServerPolicyDto policy)
    {
        var before = TokenDto.Parser.ParseFrom(proposal.Expected);
        var after = TokenDto.Parser.ParseFrom(proposal.Proposed);
        var grid = proposal.Grid;
        var path = after.LastPath;
        if (grid is null || grid.Size is < 9 or > 350 || Math.Abs((long)grid.OffsetX) > 100_000 ||
            Math.Abs((long)grid.OffsetY) > 100_000 || !policy.UsingAstarPathfinding || !Enum.IsDefined(policy.MovementMetric) ||
            before.Id != proposal.Target || !before.SnapToGrid || !before.SnapToScale || before.Layer != "TOKEN" ||
            path is null || path.PointType != PathDto.Types.PointType.CellPoint || path.Cells.Count is < 2 or > PathLimit ||
            path.Waypoints.Count != 2 || !path.Waypoints[0].Equals(path.Cells[0]) || !path.Waypoints[1].Equals(path.Cells[^1]))
            throw InvalidEvidence();

        var expected = before.Clone();
        expected.X = after.X;
        expected.Y = after.Y;
        expected.LastX = before.X;
        expected.LastY = before.Y;
        expected.LastPath = path;
        if (!expected.Equals(after)) throw InvalidEvidence();

        var visited = new HashSet<(int, int)>();
        IntPointDto? previous = null;
        foreach (var point in path.Cells)
        {
            if (point.X is < -CellLimit or > CellLimit || point.Y is < -CellLimit or > CellLimit ||
                !visited.Add((point.X, point.Y))) throw InvalidEvidence();
            if (previous is not null)
            {
                int dx = Math.Abs(point.X - previous.X), dy = Math.Abs(point.Y - previous.Y);
                if ((policy.MovementMetric == WalkerMetricDto.NoDiagonals ? dx + dy : Math.Max(dx, dy)) != 1)
                    throw InvalidEvidence();
            }
            previous = point;
        }

        var start = path.Cells[0];
        var goal = path.Cells[^1];
        if (start.X * grid.Size + grid.OffsetX != before.X || start.Y * grid.Size + grid.OffsetY != before.Y ||
            goal.X * grid.Size + grid.OffsetX != after.X || goal.Y * grid.Size + grid.OffsetY != after.Y) throw InvalidEvidence();
        static object Position(TokenDto token, IntPointDto point) => new { x = token.X, y = token.Y, cellX = point.X, cellY = point.Y };
        static object Cell(IntPointDto point) => new { cellX = point.X, cellY = point.Y };
        return JsonSerializer.SerializeToElement(new
        {
            before = Position(before, start), after = Position(after, goal), stepCount = path.Cells.Count - 1,
            routeSha256 = Convert.ToHexString(SHA256.HashData(path.ToByteArray())),
            firstCells = path.Cells.Take(4).Select(Cell).ToArray(), lastCells = path.Cells.Skip(Math.Max(4, path.Cells.Count - 4)).Select(Cell).ToArray()
        });
    }
}
