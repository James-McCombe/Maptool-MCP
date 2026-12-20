// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net.Sockets;
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Authentication;
using MapTool.Protocol.Transport;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

public sealed class MapToolSession(Action<string>? diagnostic = null)
{
    public const string SupportedVersion = "1.18.9";

    private readonly MapToolMessageLimits messageLimits = new();

    public MapToolSession(Action<string>? diagnostic, MapToolMessageLimits messageLimits) : this(diagnostic)
    {
        ArgumentNullException.ThrowIfNull(messageLimits);
        this.messageLimits = messageLimits;
    }

    public event Action? Authenticated;

    /// <summary>Reads one map and extracts requested tokens. Native responses have no correlation ID.</summary>
    public async Task<TokenInspectionResult> InspectTokensAsync(string host, int port, string username, string password,
        string mapId, IEnumerable<string> tokenIds, CancellationToken cancellationToken = default,
        TimeSpan? snapshotTimeout = null, TimeSpan? refreshTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(tokenIds);
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var ids = tokenIds.Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        if (ids.Length == 0 || ids.Any(string.IsNullOrWhiteSpace))
            throw new ArgumentException("At least one nonempty token ID is required.", nameof(tokenIds));
        var timeout = refreshTimeout ?? snapshotTimeout ?? TimeSpan.FromSeconds(30);
        if (timeout <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(refreshTimeout));

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            diagnostic?.Invoke("TCP connected.");
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            var cache = new CampaignStateCache(campaign);
            var map = campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (map is null) return new TokenInspectionResult(cache, null, [], ids);

            var frames = new MapToolFrameStream(stream, messageLimits);
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            deadline.CancelAfter(timeout);
            var elapsed = System.Diagnostics.Stopwatch.StartNew();
            try
            {
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = map.Id } }.ToByteArray(), deadline.Token);
                diagnostic?.Invoke("GetZoneMsg sent for token inspection.");
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, deadline.Token);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Authoritative map refresh returned a PutZoneMsg without a zone.");
                    // Apply intervening updates in arrival order. Avoid printing unrelated token data.
                    cache.Apply(message);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.RemoveZoneMsg &&
                        string.Equals(message.RemoveZoneMsg.ZoneGuid, map.Id, StringComparison.OrdinalIgnoreCase))
                        return new TokenInspectionResult(cache, null, [], ids);
                    if (message.MessageTypeCase != Message.MessageTypeOneofCase.PutZoneMsg ||
                        !string.Equals(message.PutZoneMsg.Zone.Id, map.Id, StringComparison.OrdinalIgnoreCase))
                        continue;

                    var refreshed = message.PutZoneMsg.Zone;
                    diagnostic?.Invoke($"Matching PutZoneMsg received: compressed {frames.LastCompressedBytes} bytes, decompressed {frames.LastDecompressedBytes} bytes, elapsed {elapsed.Elapsed.TotalMilliseconds:F0} ms.");
                    var found = new List<TokenDto>();
                    var missing = new List<string>();
                    foreach (var id in ids)
                    {
                        var token = refreshed.Tokens.FirstOrDefault(t => string.Equals(t.Id, id, StringComparison.OrdinalIgnoreCase));
                        if (token is null) missing.Add(id);
                        else found.Add(token);
                    }
                    return new TokenInspectionResult(cache, refreshed, found, missing);
                }
            }
            catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                throw new TimeoutException($"Timed out waiting for a matching map response after {timeout}.");
            }
        }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    private static bool HasMapToken(ZoneDto zone, string tokenId)
        => zone.Tokens.Any(token => string.Equals(token.Id, tokenId, StringComparison.OrdinalIgnoreCase));

    // An inactive index or an adjacent index beyond the list boundary has no token target.
    private static bool HasInitiativeTokenAt(ZoneDto zone, int index)
        => index < 0 || index >= zone.Initiative.Tokens.Count ||
            HasMapToken(zone, zone.Initiative.Tokens[index].TokenId);

    /// <summary>Sets holding for one initiative occurrence and verifies the authoritative list.</summary>
    public async Task<InitiativeHoldingResult> SetInitiativeHoldingAsync(string host, int port, string username, string password,
        string mapId, int entryIndex, bool holding,
        Func<InitiativeHoldingConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(confirm);
        if (entryIndex < 0) throw new ArgumentOutOfRangeException(nameof(entryIndex));
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));

        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var transmission = new InitiativeMutationTransmission();
        var refreshing = false;
        CampaignStateCache? cache = null;
        InitiativeListDto? expected = null;
        InitiativeHoldingConfirmation? request = null;
        try
        {
            await client.ConnectAsync(host, port, cancellationToken);
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            cache = new CampaignStateCache(campaign);
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            if (zone.Initiative is null) throw new MutationTargetValidationException("The selected map has no initiative list in the campaign snapshot.");
            if (entryIndex >= zone.Initiative.Tokens.Count)
                throw new ArgumentOutOfRangeException(nameof(entryIndex), "The entry index is outside the initiative list.");

            var frames = new MapToolFrameStream(stream, messageLimits);
            using var initialDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            initialDeadline.CancelAfter(verifyFor);
            var latestZone = await RefreshZoneAsync(zone.Id, initialDeadline.Token);
            initialDeadline.CancelAfter(Timeout.InfiniteTimeSpan);
            if (latestZone.Initiative is null) throw new MutationTargetValidationException("The selected map has no authoritative initiative list.");
            if (!string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase))
                throw new MutationTargetValidationException("The authoritative initiative list belongs to a different map.");
            var baseline = latestZone.Initiative.Clone();
            if (entryIndex >= baseline.Tokens.Count)
                throw new MutationTargetValidationException("The requested initiative entry index no longer exists in the authoritative list.");
            if (!HasMapToken(latestZone, baseline.Tokens[entryIndex].TokenId))
                throw new MutationTargetValidationException("A required initiative target token is missing from the authoritative map.");
            expected = InitiativeHoldingManagement.SetHolding(baseline, entryIndex, holding);
            request = CreateRequest(latestZone, baseline, expected);
            if (InitiativeEntryManagement.Equivalent(baseline, expected))
                return new InitiativeHoldingResult(cache, request, true, false, false, true, false);
            if (!await confirm(request, cancellationToken))
                return new InitiativeHoldingResult(cache, request, false, true, false, false, false);

            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            deadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
            if (latestZone.Initiative is null ||
                !string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase) ||
                !InitiativeEntryManagement.Equivalent(baseline, latestZone.Initiative) ||
                !HasMapToken(latestZone, baseline.Tokens[entryIndex].TokenId))
                return new InitiativeHoldingResult(cache, request, false, false, false, false, true);

            expected = InitiativeHoldingManagement.SetHolding(latestZone.Initiative, entryIndex, holding);
            if (InitiativeEntryManagement.Equivalent(latestZone.Initiative, expected))
                return new InitiativeHoldingResult(cache, request, true, false, false, true, false);
            var message = InitiativeHoldingManagement.CreateUpdate(zone.Id, latestZone.Initiative, entryIndex, holding);
            await transmission.WriteAsync(frames, message, deadline.Token);
            while (true)
            {
                latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
                if (latestZone.Initiative is not null && InitiativeEntryManagement.Equivalent(expected, latestZone.Initiative))
                    return new InitiativeHoldingResult(cache, request, true, false, true, false, false);
                await Task.Delay(TimeSpan.FromMilliseconds(200), deadline.Token);
            }

            InitiativeHoldingConfirmation CreateRequest(ZoneDto sourceZone, InitiativeListDto current, InitiativeListDto next)
                => new(sourceZone.Id, sourceZone.Name, entryIndex, holding, current.Clone(), next.Clone(),
                    InitiativeEntryManagement.ActiveTokenName(sourceZone, current), InitiativeEntryManagement.ActiveTokenName(sourceZone, next),
                    sourceZone.Tokens.Select(t => t.Clone()).ToArray());

            async Task<ZoneDto> RefreshZoneAsync(string id, CancellationToken refreshToken)
            {
                refreshing = true;
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = id } }.ToByteArray(), refreshToken);
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, refreshToken);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Authoritative map refresh returned a PutZoneMsg without a zone.");
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && string.Equals(message.PutZoneMsg.Zone.Id, id, StringComparison.OrdinalIgnoreCase))
                    { cache.Apply(message); refreshing = false; return message.PutZoneMsg.Zone; }
                    var change = cache.Apply(message); if (change is not null) diagnostic?.Invoke(change);
                }
            }
        }
        catch (InitiativeMutationInterruptedException) { throw; }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && transmission.MayHaveTransmitted)
        { throw new InitiativeMutationInterruptedException(transmission.CompletedWrites, transmission.WriteInProgress, e); }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) when (transmission.CompletedWrites > 0 && cache is not null && request is not null)
        { return new InitiativeHoldingResult(cache, request, false, false, true, false, false); }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        { throw new InitiativeRefreshTimeoutException(verifyFor); }
        catch (EndOfStreamException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The server disconnected before initiative holding could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (IOException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The connection was lost before initiative holding could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (SocketException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The connection was lost before initiative holding could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (transmission.MayHaveTransmitted && e is (InvalidDataException or ZstdSharp.ZstdException))
        { throw new MapToolConnectionLostException("Authoritative initiative verification failed; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (refreshing && e is (IOException or SocketException or InvalidDataException or ZstdSharp.ZstdException))
        { throw new InitiativeRefreshException(e); }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); } catch (SocketException) { } catch (ObjectDisposedException) { }
            client.Dispose();
        }
    }

    /// <summary>Moves one initiative entry by one position using MapTool 1.18.9 semantics.</summary>
    public async Task<InitiativeMoveResult> MoveInitiativeEntryAsync(string host, int port, string username, string password,
        string mapId, int entryIndex, InitiativeMoveDirection direction,
        Func<InitiativeMoveConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(confirm);
        if (!Enum.IsDefined(direction)) throw new ArgumentOutOfRangeException(nameof(direction));
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));

        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var transmission = new InitiativeMutationTransmission();
        var refreshing = false;
        CampaignStateCache? cache = null;
        InitiativeListDto? expected = null;
        InitiativeMoveConfirmation? request = null;
        ZoneDto? latestZone = null;
        try
        {
            await client.ConnectAsync(host, port, cancellationToken);
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            cache = new CampaignStateCache(campaign);
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            if (zone.Initiative is null) throw new MutationTargetValidationException("The selected map has no initiative list in the campaign snapshot.");
            if (entryIndex < 0 || entryIndex >= zone.Initiative.Tokens.Count)
                throw new ArgumentOutOfRangeException(nameof(entryIndex), "The entry index is outside the initiative list.");

            var frames = new MapToolFrameStream(stream, messageLimits);
            using var initialDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            initialDeadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, initialDeadline.Token);
            initialDeadline.CancelAfter(Timeout.InfiniteTimeSpan);
            if (latestZone.Initiative is null) throw new MutationTargetValidationException("The selected map has no authoritative initiative list.");
            if (!string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase))
                throw new MutationTargetValidationException("The authoritative initiative list belongs to a different map.");
            var baseline = latestZone.Initiative.Clone();
            if (entryIndex >= baseline.Tokens.Count)
                throw new MutationTargetValidationException("The requested initiative entry index no longer exists in the authoritative list.");
            if (!HasMapToken(latestZone, baseline.Tokens[entryIndex].TokenId) ||
                !HasInitiativeTokenAt(latestZone, entryIndex + (direction == InitiativeMoveDirection.Up ? -1 : 1)))
                throw new MutationTargetValidationException("A required initiative target token is missing from the authoritative map.");
            expected = InitiativeReordering.Move(baseline, entryIndex, direction);
            request = CreateRequest(latestZone, baseline, expected);
            if (InitiativeEntryManagement.Equivalent(baseline, expected))
                return new InitiativeMoveResult(cache, request, true, false, false, true, false);
            if (!await confirm(request, cancellationToken))
                return new InitiativeMoveResult(cache, request, false, true, false, false, false);

            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            deadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
            if (latestZone.Initiative is null ||
                !string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase) ||
                !InitiativeEntryManagement.Equivalent(baseline, latestZone.Initiative) ||
                !HasMapToken(latestZone, baseline.Tokens[entryIndex].TokenId) ||
                !HasInitiativeTokenAt(latestZone, entryIndex + (direction == InitiativeMoveDirection.Up ? -1 : 1)))
                return new InitiativeMoveResult(cache, request, false, false, false, false, true);

            expected = InitiativeReordering.Move(latestZone.Initiative, entryIndex, direction);
            if (InitiativeEntryManagement.Equivalent(latestZone.Initiative, expected))
                return new InitiativeMoveResult(cache, request, true, false, false, true, false);
            await transmission.WriteAsync(frames, InitiativeEntryManagement.Create(expected), deadline.Token);
            while (true)
            {
                latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
                if (latestZone.Initiative is not null && InitiativeEntryManagement.Equivalent(expected, latestZone.Initiative))
                    return new InitiativeMoveResult(cache, request, true, false, true, false, false);
                await Task.Delay(TimeSpan.FromMilliseconds(200), deadline.Token);
            }

            InitiativeMoveConfirmation CreateRequest(ZoneDto sourceZone, InitiativeListDto current, InitiativeListDto next)
                => new(sourceZone.Id, sourceZone.Name, entryIndex, direction, current.Clone(), next.Clone(),
                    InitiativeEntryManagement.ActiveTokenName(sourceZone, current), InitiativeEntryManagement.ActiveTokenName(sourceZone, next),
                    sourceZone.Tokens.Select(t => t.Clone()).ToArray());

            async Task<ZoneDto> RefreshZoneAsync(string id, CancellationToken refreshToken)
            {
                refreshing = true;
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = id } }.ToByteArray(), refreshToken);
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, refreshToken);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Authoritative map refresh returned a PutZoneMsg without a zone.");
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && string.Equals(message.PutZoneMsg.Zone.Id, id, StringComparison.OrdinalIgnoreCase))
                    { cache.Apply(message); refreshing = false; return message.PutZoneMsg.Zone; }
                    var change = cache.Apply(message); if (change is not null) diagnostic?.Invoke(change);
                }
            }
        }
        catch (InitiativeMutationInterruptedException) { throw; }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && transmission.MayHaveTransmitted)
        { throw new InitiativeMutationInterruptedException(transmission.CompletedWrites, transmission.WriteInProgress, e); }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) when (transmission.CompletedWrites > 0 && cache is not null && request is not null)
        { return new InitiativeMoveResult(cache, request, false, false, true, false, false); }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        { throw new InitiativeRefreshTimeoutException(verifyFor); }
        catch (EndOfStreamException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The server disconnected before initiative movement could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (IOException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The connection was lost before initiative movement could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (SocketException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The connection was lost before initiative movement could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (transmission.MayHaveTransmitted && e is (InvalidDataException or ZstdSharp.ZstdException))
        { throw new MapToolConnectionLostException("Authoritative initiative verification failed; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (refreshing && e is (IOException or SocketException or InvalidDataException or ZstdSharp.ZstdException))
        { throw new InitiativeRefreshException(e); }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); } catch (SocketException) { } catch (ObjectDisposedException) { }
            client.Dispose();
        }
    }

    /// <summary>Sorts initiative using MapTool 1.18.9 ordering and verifies the authoritative list.</summary>
    public async Task<InitiativeSortResult> SortInitiativeAsync(string host, int port, string username, string password,
        string mapId, InitiativeSortDirection direction,
        Func<InitiativeSortConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(confirm);
        if (!Enum.IsDefined(direction)) throw new ArgumentOutOfRangeException(nameof(direction));
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var transmission = new InitiativeMutationTransmission();
        var refreshing = false;
        CampaignStateCache? cache = null;
        InitiativeListDto? expected = null;
        InitiativeSortConfirmation? request = null;
        ZoneDto? latestZone = null;
        try
        {
            await client.ConnectAsync(host, port, cancellationToken);
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            cache = new CampaignStateCache(campaign);
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            if (zone.Initiative is null) throw new MutationTargetValidationException("The selected map has no initiative list in the campaign snapshot.");
            var frames = new MapToolFrameStream(stream, messageLimits);
            using var initialDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            initialDeadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, initialDeadline.Token);
            initialDeadline.CancelAfter(Timeout.InfiniteTimeSpan);
            if (latestZone.Initiative is null) throw new MutationTargetValidationException("The selected map has no authoritative initiative list.");
            if (!string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase))
                throw new MutationTargetValidationException("The authoritative initiative list belongs to a different map.");
            var baseline = latestZone.Initiative.Clone();
            if (baseline.Tokens.Any(entry => !HasMapToken(latestZone, entry.TokenId)))
                throw new MutationTargetValidationException("A required initiative target token is missing from the authoritative map.");
            var proposed = InitiativeSorting.Sort(baseline, direction);
            request = CreateRequest(latestZone, baseline, proposed);
            if (InitiativeEntryManagement.Equivalent(baseline, proposed))
                return new InitiativeSortResult(cache, request, true, false, false, true, false);
            if (!await confirm(request, cancellationToken))
                return new InitiativeSortResult(cache, request, false, true, false, false, false);

            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            deadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
            if (latestZone.Initiative is null ||
                !string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase) ||
                !InitiativeEntryManagement.Equivalent(baseline, latestZone.Initiative) ||
                baseline.Tokens.Any(entry => !HasMapToken(latestZone, entry.TokenId)))
                return new InitiativeSortResult(cache, request, false, false, false, false, true);

            expected = InitiativeSorting.Sort(latestZone.Initiative, direction);
            if (InitiativeEntryManagement.Equivalent(latestZone.Initiative, expected))
                return new InitiativeSortResult(cache, request, true, false, false, true, false);
            await transmission.WriteAsync(frames, InitiativeEntryManagement.Create(expected), deadline.Token);
            while (true)
            {
                latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
                if (latestZone.Initiative is not null && InitiativeEntryManagement.Equivalent(expected, latestZone.Initiative))
                    return new InitiativeSortResult(cache, request, true, false, true, false, false);
                await Task.Delay(TimeSpan.FromMilliseconds(200), deadline.Token);
            }

            InitiativeSortConfirmation CreateRequest(ZoneDto sourceZone, InitiativeListDto current, InitiativeListDto next)
            {
                string? ActiveName(InitiativeListDto state) => state.Current < 0 || state.Current >= state.Tokens.Count ? null :
                    sourceZone.Tokens.FirstOrDefault(t => string.Equals(t.Id, state.Tokens[state.Current].TokenId, StringComparison.OrdinalIgnoreCase))?.Name ?? state.Tokens[state.Current].TokenId;
                return new InitiativeSortConfirmation(sourceZone.Id, sourceZone.Name, direction,
                    current.Clone(), next.Clone(), ActiveName(current), ActiveName(next), sourceZone.Tokens.Select(t => t.Clone()).ToArray());
            }

            async Task<ZoneDto> RefreshZoneAsync(string id, CancellationToken refreshToken)
            {
                refreshing = true;
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = id } }.ToByteArray(), refreshToken);
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, refreshToken);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Authoritative map refresh returned a PutZoneMsg without a zone.");
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && string.Equals(message.PutZoneMsg.Zone.Id, id, StringComparison.OrdinalIgnoreCase))
                    { cache.Apply(message); refreshing = false; return message.PutZoneMsg.Zone; }
                    var change = cache.Apply(message); if (change is not null) diagnostic?.Invoke(change);
                }
            }
        }
        catch (InitiativeMutationInterruptedException) { throw; }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && transmission.MayHaveTransmitted)
        { throw new InitiativeMutationInterruptedException(transmission.CompletedWrites, transmission.WriteInProgress, e); }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) when (transmission.CompletedWrites > 0 && cache is not null && request is not null)
        { return new InitiativeSortResult(cache, request, false, false, true, false, false); }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        { throw new InitiativeRefreshTimeoutException(verifyFor); }
        catch (EndOfStreamException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The server disconnected before initiative sorting could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (IOException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The connection was lost before initiative sorting could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (SocketException e) when (transmission.MayHaveTransmitted)
        { throw new MapToolConnectionLostException("The connection was lost before initiative sorting could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (transmission.MayHaveTransmitted && e is (InvalidDataException or ZstdSharp.ZstdException))
        { throw new MapToolConnectionLostException("Authoritative initiative verification failed; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (refreshing && e is (IOException or SocketException or InvalidDataException or ZstdSharp.ZstdException))
        { throw new InitiativeRefreshException(e); }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); } catch (SocketException) { } catch (ObjectDisposedException) { }
            client.Dispose();
        }
    }

    /// <summary>Adds an existing map token to the initiative list using MapTool 1.18.9 semantics.</summary>
    public Task<InitiativeEntryChangeResult> AddTokenToInitiativeAsync(string host, int port, string username,
        string password, string mapId, string tokenId, string? initiativeValue,
        Func<InitiativeEntryChangeConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
        => ChangeInitiativeEntryAsync(host, port, username, password, mapId, tokenId,
            InitiativeEntryOperation.Add, initiativeValue, confirm, cancellationToken, snapshotTimeout, verificationTimeout);

    /// <summary>Removes all initiative entries for a token without changing the map token.</summary>
    public Task<InitiativeEntryChangeResult> RemoveTokenFromInitiativeAsync(string host, int port, string username,
        string password, string mapId, string tokenId,
        Func<InitiativeEntryChangeConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
        => ChangeInitiativeEntryAsync(host, port, username, password, mapId, tokenId,
            InitiativeEntryOperation.Remove, null, confirm, cancellationToken, snapshotTimeout, verificationTimeout);

    /// <summary>Sets the initiative state string for every occurrence of a token without sorting the list.</summary>
    public Task<InitiativeEntryChangeResult> SetInitiativeValueAsync(string host, int port, string username,
        string password, string mapId, string tokenId, string initiativeValue,
        Func<InitiativeEntryChangeConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
        => ChangeInitiativeEntryAsync(host, port, username, password, mapId, tokenId,
            InitiativeEntryOperation.SetValue, initiativeValue, confirm, cancellationToken, snapshotTimeout, verificationTimeout);

    private async Task<InitiativeEntryChangeResult> ChangeInitiativeEntryAsync(string host, int port, string username,
        string password, string mapId, string tokenId, InitiativeEntryOperation operation, string? initiativeValue,
        Func<InitiativeEntryChangeConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken, TimeSpan? snapshotTimeout, TimeSpan? verificationTimeout)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        if (operation == InitiativeEntryOperation.SetValue) ArgumentNullException.ThrowIfNull(initiativeValue);
        ArgumentNullException.ThrowIfNull(confirm);
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var transmission = new InitiativeMutationTransmission();
        var refreshing = false;
        CampaignStateCache? cache = null;
        InitiativeListDto? expected = null;
        InitiativeEntryChangeConfirmation? request = null;
        ZoneDto? latestZone = null;
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            cache = new CampaignStateCache(campaign);
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            var token = zone.Tokens.FirstOrDefault(t => string.Equals(t.Id, tokenId, StringComparison.OrdinalIgnoreCase));
            if (token is null) throw new MutationTargetValidationException("The requested token was not present on the selected map.");
            if (zone.Initiative is null) throw new MutationTargetValidationException("The selected map has no initiative list in the campaign snapshot.");

            var frames = new MapToolFrameStream(stream, messageLimits);
            using var initialDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            initialDeadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, initialDeadline.Token);
            initialDeadline.CancelAfter(Timeout.InfiniteTimeSpan);
            if (latestZone.Initiative is null) throw new MutationTargetValidationException("The selected map has no authoritative initiative list.");
            if (!string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase))
                throw new MutationTargetValidationException("The authoritative initiative list belongs to a different map.");
            var baseline = latestZone.Initiative.Clone();
            var authoritativeToken = latestZone.Tokens.FirstOrDefault(t => string.Equals(t.Id, token.Id, StringComparison.OrdinalIgnoreCase));
            if (authoritativeToken is null)
                throw new MutationTargetValidationException("A required initiative target token is missing from the authoritative map.");
            if (operation == InitiativeEntryOperation.SetValue &&
                !baseline.Tokens.Any(entry => string.Equals(entry.TokenId, token.Id, StringComparison.OrdinalIgnoreCase)))
                throw new MutationTargetValidationException("The requested token has no authoritative initiative entry.");
            var proposed = Apply(baseline);
            request = CreateRequest(latestZone, authoritativeToken.Name, baseline, proposed);
            if (!await confirm(request, cancellationToken))
                return new InitiativeEntryChangeResult(cache, request, false, true, false, false, false);

            // As with advancement, refresh again after the interactive pause and abort on any observable change.
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            deadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
            if (latestZone.Initiative is null ||
                !string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase) ||
                !InitiativeEntryManagement.Equivalent(baseline, latestZone.Initiative) ||
                !HasMapToken(latestZone, token.Id))
            {
                diagnostic?.Invoke("Initiative state or target membership changed while awaiting confirmation; no update was sent.");
                return new InitiativeEntryChangeResult(cache, request, false, false, false, false, true);
            }

            expected = Apply(latestZone.Initiative);
            if (InitiativeEntryManagement.Equivalent(latestZone.Initiative, expected))
            {
                diagnostic?.Invoke("The requested initiative change has no effect; authoritative state already matches.");
                return new InitiativeEntryChangeResult(cache, request, true, false, false, true, false);
            }

            if (operation == InitiativeEntryOperation.SetValue)
            {
                var updates = InitiativeEntryManagement.CreateValueUpdates(zone.Id, token.Id, latestZone.Initiative, initiativeValue!);
                foreach (var update in updates)
                {
                    await transmission.WriteAsync(frames, update, deadline.Token);
                    diagnostic?.Invoke($"Initiative value update {transmission.CompletedWrites} of {updates.Count} written; awaiting authoritative verification.");
                }
                var suffix = updates.Count == 1 ? "entry" : "entries";
                diagnostic?.Invoke($"UpdateTokenInitiativeMsg sent for {updates.Count} matching initiative {suffix} of token {token.Id} on map {zone.Id}; requesting authoritative verification.");
            }
            else
            {
                await transmission.WriteAsync(frames, InitiativeEntryManagement.Create(expected), deadline.Token);
                diagnostic?.Invoke($"UpdateInitiativeMsg sent for {operation} of token {token.Id} on map {zone.Id}; requesting authoritative verification.");
            }
            while (true)
            {
                latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
                if (latestZone.Initiative is not null && InitiativeEntryManagement.Equivalent(expected, latestZone.Initiative))
                {
                    diagnostic?.Invoke($"Authoritative initiative state confirms {operation} for token {token.Id}.");
                    return new InitiativeEntryChangeResult(cache, request, true, false, true, false, false);
                }
                diagnostic?.Invoke("Authoritative initiative state does not yet match the requested entry change; retrying verification.");
                await Task.Delay(TimeSpan.FromMilliseconds(200), deadline.Token);
            }

            InitiativeListDto Apply(InitiativeListDto source) => operation switch
            {
                InitiativeEntryOperation.Add => InitiativeEntryManagement.Add(source, token.Id, initiativeValue),
                InitiativeEntryOperation.Remove => InitiativeEntryManagement.Remove(source, token.Id),
                InitiativeEntryOperation.SetValue => InitiativeEntryManagement.SetValue(source, token.Id, initiativeValue!),
                _ => throw new ArgumentOutOfRangeException(nameof(operation))
            };

            InitiativeEntryChangeConfirmation CreateRequest(ZoneDto sourceZone, string tokenName,
                InitiativeListDto current, InitiativeListDto next)
                => new(sourceZone.Id, sourceZone.Name, token.Id, tokenName, operation, initiativeValue,
                    current.Clone(), next.Clone(), InitiativeEntryManagement.ActiveTokenName(sourceZone, current),
                    InitiativeEntryManagement.ActiveTokenName(sourceZone, next),
                    sourceZone.Tokens.Select(mapToken => mapToken.Clone()).ToArray());

            async Task<ZoneDto> RefreshZoneAsync(string id, CancellationToken refreshToken)
            {
                refreshing = true;
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = id } }.ToByteArray(), refreshToken);
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, refreshToken);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Authoritative map refresh returned a PutZoneMsg without a zone.");
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg &&
                        string.Equals(message.PutZoneMsg.Zone.Id, id, StringComparison.OrdinalIgnoreCase))
                    {
                        cache.Apply(message);
                        refreshing = false;
                        return message.PutZoneMsg.Zone;
                    }
                    var change = cache.Apply(message);
                    if (change is not null) diagnostic?.Invoke(change);
                    else diagnostic?.Invoke($"Ignoring {message.MessageTypeCase} while awaiting authoritative map refresh.");
                }
            }
        }
        catch (InitiativeMutationInterruptedException) { throw; }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && transmission.MayHaveTransmitted)
        { throw new InitiativeMutationInterruptedException(transmission.CompletedWrites, transmission.WriteInProgress, e); }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) when (transmission.CompletedWrites > 0 && latestZone is not null && cache is not null && request is not null && expected is not null)
        {
            diagnostic?.Invoke("Initiative entry verification deadline expired; latest authoritative state does not confirm the requested change.");
            return new InitiativeEntryChangeResult(cache, request, false, false, true, false, false);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw new InitiativeRefreshTimeoutException(verifyFor);
        }
        catch (EndOfStreamException e) when (transmission.MayHaveTransmitted)
        {
            throw new MapToolConnectionLostException("The server disconnected before the initiative entry change could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e);
        }
        catch (IOException e) when (transmission.MayHaveTransmitted)
        {
            throw new MapToolConnectionLostException("The connection was lost before the initiative entry change could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e);
        }
        catch (SocketException e) when (transmission.MayHaveTransmitted)
        {
            throw new MapToolConnectionLostException("The connection was lost before the initiative entry change could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e);
        }
        catch (Exception e) when (transmission.MayHaveTransmitted && e is (InvalidDataException or ZstdSharp.ZstdException))
        { throw new MapToolConnectionLostException("Authoritative initiative verification failed; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (refreshing && e is (IOException or SocketException or InvalidDataException or ZstdSharp.ZstdException))
        { throw new InitiativeRefreshException(e); }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    /// <summary>Advances MapTool 1.18.9 initiative order and verifies the authoritative list.</summary>
    public async Task<InitiativeAdvanceResult> AdvanceInitiativeAsync(string host, int port, string username, string password,
        string mapId, Func<InitiativeAdvanceConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(confirm);
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var transmission = new InitiativeMutationTransmission();
        var refreshing = false;
        CampaignStateCache? cache = null;
        InitiativeListDto? expected = null;
        InitiativeAdvanceConfirmation? request = null;
        ZoneDto? latestZone = null;
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            cache = new CampaignStateCache(campaign);
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            if (zone.Initiative is null) throw new MutationTargetValidationException("The selected map has no initiative list in the campaign snapshot.");

            var frames = new MapToolFrameStream(stream, messageLimits);
            using var initialDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            initialDeadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, initialDeadline.Token);
            initialDeadline.CancelAfter(Timeout.InfiniteTimeSpan);
            if (latestZone.Initiative is null) throw new MutationTargetValidationException("The selected map has no authoritative initiative list.");
            if (!string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase))
                throw new MutationTargetValidationException("The authoritative initiative list belongs to a different map.");
            var baseline = latestZone.Initiative.Clone();
            if (baseline.Tokens.Count == 0)
            {
                diagnostic?.Invoke($"Map {zone.Id} has an empty initiative list; native next initiative is a no-op.");
                return new InitiativeAdvanceResult(cache, null, true, false, false, true, false,
                    baseline.Round, baseline.Current, null);
            }

            var proposed = InitiativeAdvancement.Advance(baseline);
            if (!HasInitiativeTokenAt(latestZone, baseline.Current) || !HasInitiativeTokenAt(latestZone, proposed.Current))
                throw new MutationTargetValidationException("A required initiative target token is missing from the authoritative map.");
            request = new InitiativeAdvanceConfirmation(zone.Id, zone.Name, baseline.Round, baseline.Current,
                InitiativeAdvancement.TokenName(latestZone, baseline.Current), proposed.Round, proposed.Current,
                InitiativeAdvancement.TokenName(latestZone, proposed.Current));
            diagnostic?.Invoke($"Fresh initiative state: map {zone.Id}, round {baseline.Round}, current index {baseline.Current}; proposed round {proposed.Round}, index {proposed.Current}.");
            if (!await confirm(request, cancellationToken))
                return new InitiativeAdvanceResult(cache, request, false, true, false, false, false,
                    baseline.Round, baseline.Current, request.CurrentTokenName);

            // Refresh again after the interactive pause; abort if the list changed while the owner reviewed it.
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            deadline.CancelAfter(verifyFor);
            latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
            if (latestZone.Initiative is null ||
                !string.Equals(latestZone.Initiative.ZoneId, latestZone.Id, StringComparison.OrdinalIgnoreCase) ||
                !InitiativeAdvancement.Equivalent(baseline, latestZone.Initiative) ||
                !HasInitiativeTokenAt(latestZone, baseline.Current) || !HasInitiativeTokenAt(latestZone, proposed.Current))
            {
                diagnostic?.Invoke("Initiative state or target membership changed while awaiting confirmation; no replacement was sent.");
                return new InitiativeAdvanceResult(cache, request, false, false, false, false, true,
                    latestZone.Initiative?.Round, latestZone.Initiative?.Current,
                    latestZone.Initiative is null ? null : InitiativeAdvancement.TokenName(latestZone, latestZone.Initiative.Current));
            }

            // Construct from the just-refreshed authoritative DTO so all other fields and entries survive.
            expected = InitiativeAdvancement.Advance(latestZone.Initiative);
            await transmission.WriteAsync(frames, InitiativeAdvancement.Create(expected), deadline.Token);
            diagnostic?.Invoke($"UpdateInitiativeMsg sent for map {zone.Id}; requesting authoritative verification.");
            while (true)
            {
                latestZone = await RefreshZoneAsync(zone.Id, deadline.Token);
                if (latestZone.Initiative is not null && InitiativeAdvancement.Equivalent(expected, latestZone.Initiative))
                {
                    diagnostic?.Invoke($"Authoritative initiative list confirms round {expected.Round}, index {expected.Current}.");
                    return new InitiativeAdvanceResult(cache, request, true, false, true, false, false,
                        latestZone.Initiative.Round, latestZone.Initiative.Current,
                        InitiativeAdvancement.TokenName(latestZone, latestZone.Initiative.Current));
                }
                diagnostic?.Invoke("Authoritative initiative state does not yet match the requested advancement; retrying verification.");
                await Task.Delay(TimeSpan.FromMilliseconds(200), deadline.Token);
            }

            async Task<ZoneDto> RefreshZoneAsync(string id, CancellationToken refreshToken)
            {
                refreshing = true;
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = id } }.ToByteArray(), refreshToken);
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, refreshToken);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Authoritative map refresh returned a PutZoneMsg without a zone.");
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg &&
                        string.Equals(message.PutZoneMsg.Zone.Id, id, StringComparison.OrdinalIgnoreCase))
                    {
                        cache.Apply(message);
                        refreshing = false;
                        return message.PutZoneMsg.Zone;
                    }
                    var change = cache.Apply(message);
                    if (change is not null) diagnostic?.Invoke(change);
                    else diagnostic?.Invoke($"Ignoring {message.MessageTypeCase} while awaiting authoritative map refresh.");
                }
            }
        }
        catch (InitiativeMutationInterruptedException) { throw; }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested && transmission.MayHaveTransmitted)
        { throw new InitiativeMutationInterruptedException(transmission.CompletedWrites, transmission.WriteInProgress, e); }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) when (transmission.CompletedWrites > 0 && latestZone is not null && cache is not null && request is not null && expected is not null)
        {
            var initiative = latestZone.Initiative;
            diagnostic?.Invoke("Initiative verification deadline expired; latest authoritative state does not confirm the requested advancement.");
            return new InitiativeAdvanceResult(cache, request, false, false, true, false, false,
                initiative?.Round, initiative?.Current,
                initiative is null ? null : InitiativeAdvancement.TokenName(latestZone, initiative.Current));
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw new InitiativeRefreshTimeoutException(verifyFor);
        }
        catch (EndOfStreamException e) when (transmission.MayHaveTransmitted)
        {
            throw new MapToolConnectionLostException("The server disconnected before initiative advancement could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e);
        }
        catch (IOException e) when (transmission.MayHaveTransmitted)
        {
            throw new MapToolConnectionLostException("The connection was lost before initiative advancement could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e);
        }
        catch (SocketException e) when (transmission.MayHaveTransmitted)
        {
            throw new MapToolConnectionLostException("The connection was lost before initiative advancement could be verified; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e);
        }
        catch (Exception e) when (transmission.MayHaveTransmitted && e is (InvalidDataException or ZstdSharp.ZstdException))
        { throw new MapToolConnectionLostException("Authoritative initiative verification failed; campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.", e); }
        catch (Exception e) when (refreshing && e is (IOException or SocketException or InvalidDataException or ZstdSharp.ZstdException))
        { throw new InitiativeRefreshException(e); }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    /// <summary>Sets one raw token property and confirms it from an authoritative map refresh.</summary>
    public async Task<TokenPropertyResult> SetTokenPropertyAsync(string host, int port, string username, string password,
        string mapId, string tokenId, string propertyName, string propertyValue,
        Func<TokenPropertyConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentException.ThrowIfNullOrWhiteSpace(propertyName);
        ArgumentNullException.ThrowIfNull(propertyValue);
        ArgumentNullException.ThrowIfNull(confirm);
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var commandSent = false;
        CampaignStateCache? cache = null;
        TokenPropertyConfirmation? request = null;
        ZoneDto? latestZone = null;
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            diagnostic?.Invoke("TCP connected.");
            var campaign = await AuthenticateAsync(client.GetStream(), username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");
            cache = new CampaignStateCache(campaign);
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            var token = zone.Tokens.FirstOrDefault(t => string.Equals(t.Id, tokenId, StringComparison.OrdinalIgnoreCase));
            if (token is null) throw new MutationTargetValidationException("The requested token was not present on the selected map.");
            var exists = token.Properties.TryGetValue(propertyName, out var currentValue);
            request = new TokenPropertyConfirmation(zone.Id, token.Id, token.Name, propertyName,
                exists, currentValue, propertyValue);
            diagnostic?.Invoke($"Validated map {zone.Id} and token {token.Id} ({token.Name}); property '{propertyName}' {(exists ? "exists" : "is absent")}.");
            if (!await confirm(request, cancellationToken))
            {
                diagnostic?.Invoke("Property update cancelled by owner; no campaign command was sent.");
                return new TokenPropertyResult(cache, request, false, true, false, exists, currentValue);
            }

            var frames = new MapToolFrameStream(client.GetStream(), messageLimits);
            await frames.WriteAsync(TokenPropertyCommand.Create(zone.Id, token.Id, propertyName, propertyValue).ToByteArray(), cancellationToken);
            commandSent = true;
            diagnostic?.Invoke($"setProperty command sent for map {zone.Id}, token {token.Id}; requesting authoritative map state.");
            using var verifyDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            verifyDeadline.CancelAfter(verifyFor);
            while (true)
            {
                await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = zone.Id } }.ToByteArray(), verifyDeadline.Token);
                diagnostic?.Invoke($"Requested authoritative map refresh for {zone.Id}.");
                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, verifyDeadline.Token);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg &&
                        string.Equals(message.PutZoneMsg.Zone.Id, zone.Id, StringComparison.OrdinalIgnoreCase))
                    {
                        latestZone = message.PutZoneMsg.Zone;
                        cache.Apply(message);
                        var serverToken = latestZone.Tokens.FirstOrDefault(t => string.Equals(t.Id, token.Id, StringComparison.OrdinalIgnoreCase));
                        if (serverToken is not null && serverToken.Properties.TryGetValue(propertyName, out var serverValue) &&
                            string.Equals(serverValue, propertyValue, StringComparison.Ordinal))
                        {
                            diagnostic?.Invoke($"Authoritative map refresh confirms property '{propertyName}' for token {token.Id}.");
                            return new TokenPropertyResult(cache, request, true, false, true, true, serverValue);
                        }
                        diagnostic?.Invoke("Authoritative map refresh does not yet contain the requested property value; retrying verification.");
                        break;
                    }
                    var change = cache.Apply(message);
                    if (change is not null) diagnostic?.Invoke(change);
                    else diagnostic?.Invoke($"Ignoring {message.MessageTypeCase} while awaiting authoritative map refresh.");
                }
                await Task.Delay(TimeSpan.FromMilliseconds(200), verifyDeadline.Token);
            }
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (OperationCanceledException) when (commandSent)
        {
            if (latestZone is not null && cache is not null && request is not null)
            {
                var serverToken = latestZone.Tokens.FirstOrDefault(t => string.Equals(t.Id, request.TokenId, StringComparison.OrdinalIgnoreCase));
                string? value = null;
                var exists = serverToken is not null && serverToken.Properties.TryGetValue(request.PropertyName, out value);
                diagnostic?.Invoke("Verification deadline expired; the most recent authoritative map state does not confirm the requested property.");
                return new TokenPropertyResult(cache, request, false, false, true, exists, exists ? value : null);
            }
            throw new TimeoutException("Timed out waiting for the authoritative map refresh after the token property command.");
        }
        catch (EndOfStreamException e) when (commandSent)
        {
            throw new MapToolConnectionLostException("The server disconnected before the token property could be verified; the campaign cache may be stale.", e);
        }
        catch (IOException e) when (commandSent)
        {
            throw new MapToolConnectionLostException("The connection was lost before the token property could be verified; the campaign cache may be stale.", e);
        }
        catch (SocketException e) when (commandSent)
        {
            throw new MapToolConnectionLostException("The connection was lost before the token property could be verified; the campaign cache may be stale.", e);
        }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    /// <summary>Moves an existing token and confirms the server's resulting map through GetZone/PutZone.</summary>
    public async Task<TokenMoveResult> MoveTokenAsync(string host, int port, string username, string password,
        string mapId, string tokenId, int x, int y,
        Func<TokenMoveConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken cancellationToken = default, TimeSpan? snapshotTimeout = null,
        TimeSpan? verificationTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentNullException.ThrowIfNull(confirm);
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));
        var verifyFor = verificationTimeout ?? TimeSpan.FromSeconds(10);
        if (verifyFor <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(verificationTimeout));

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var commandSent = false;
        CampaignStateCache? movementCache = null;
        TokenMoveConfirmation? movementRequest = null;
        ZoneDto? latestZone = null;
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            diagnostic?.Invoke("TCP connected.");
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");

            var cache = new CampaignStateCache(campaign);
            movementCache = cache;
            var zone = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase));
            if (zone is null) throw new MutationTargetValidationException("The selected map was not present in the campaign snapshot.");
            var token = zone.Tokens.FirstOrDefault(t => string.Equals(t.Id, tokenId, StringComparison.OrdinalIgnoreCase));
            if (token is null) throw new MutationTargetValidationException("The requested token was not present on the selected map.");

            var request = new TokenMoveConfirmation(zone.Id, token.Id, token.Name, token.X, token.Y, x, y);
            movementRequest = request;
            diagnostic?.Invoke($"Validated map {zone.Id} and token {token.Id} ({token.Name}) at ({token.X},{token.Y}).");
            if (!await confirm(request, cancellationToken))
            {
                diagnostic?.Invoke("Move cancelled by owner; no campaign command was sent.");
                return new TokenMoveResult(cache, request, token.X, token.Y, false, true, false);
            }

            var frames = new MapToolFrameStream(stream, messageLimits);
            await frames.WriteAsync(TokenMovementCommand.Create(zone.Id, token.Id, x, y).ToByteArray(), cancellationToken);
            commandSent = true;
            diagnostic?.Invoke($"Persistent setXY command sent for map {zone.Id}, token {token.Id}, target ({x},{y}); requesting authoritative map state.");

            using var verifyDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            verifyDeadline.CancelAfter(verifyFor);
            while (true)
            {
                await frames.WriteAsync(new Message
                {
                    GetZoneMsg = new GetZoneMsg { ZoneGuid = zone.Id }
                }.ToByteArray(), verifyDeadline.Token);
                diagnostic?.Invoke($"Requested authoritative map refresh for {zone.Id}.");

                while (true)
                {
                    var message = await CampaignSnapshotReader.ReadMessageAsync(frames, verifyDeadline.Token);
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg &&
                        string.Equals(message.PutZoneMsg.Zone.Id, zone.Id, StringComparison.OrdinalIgnoreCase))
                    {
                        latestZone = message.PutZoneMsg.Zone;
                        cache.Apply(message);
                        var serverToken = latestZone.Tokens.FirstOrDefault(t => string.Equals(t.Id, token.Id, StringComparison.OrdinalIgnoreCase));
                        if (serverToken is not null && serverToken.X == x && serverToken.Y == y)
                        {
                            diagnostic?.Invoke($"Authoritative map refresh confirms token {token.Id} at ({x},{y}).");
                            return new TokenMoveResult(cache, request, serverToken.X, serverToken.Y, true, false, true);
                        }
                        diagnostic?.Invoke(serverToken is null
                            ? $"Authoritative map refresh did not contain token {token.Id}; retrying verification."
                            : $"Server still reports token {token.Id} at ({serverToken.X},{serverToken.Y}); retrying verification.");
                        break;
                    }

                    var change = cache.Apply(message);
                    if (change is not null) diagnostic?.Invoke(change);
                    else diagnostic?.Invoke($"Ignoring {message.MessageTypeCase} while awaiting authoritative map refresh.");
                }
                await Task.Delay(TimeSpan.FromMilliseconds(200), verifyDeadline.Token);
            }
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (OperationCanceledException) when (commandSent)
        {
            // A map response containing old coordinates is an authoritative, unconfirmed result.
            // No response at all is instead a verification timeout.
            if (latestZone is not null && movementCache is not null && movementRequest is not null)
            {
                var lastToken = latestZone.Tokens.FirstOrDefault(t => string.Equals(t.Id, movementRequest.TokenId, StringComparison.OrdinalIgnoreCase));
                diagnostic?.Invoke("Verification deadline expired; the most recent authoritative map state does not confirm the requested coordinates.");
                return new TokenMoveResult(movementCache, movementRequest, lastToken?.X, lastToken?.Y, false, false, true);
            }
            throw new TimeoutException("Timed out waiting for the authoritative map refresh after the token move command.");
        }
        catch (EndOfStreamException e) when (commandSent)
        {
            throw new MapToolConnectionLostException("The server disconnected before movement could be verified; the campaign cache may be stale.", e);
        }
        catch (IOException e) when (commandSent)
        {
            throw new MapToolConnectionLostException("The connection was lost before movement could be verified; the campaign cache may be stale.", e);
        }
        catch (SocketException e) when (commandSent)
        {
            throw new MapToolConnectionLostException("The connection was lost before movement could be verified; the campaign cache may be stale.", e);
        }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    /// <summary>Authenticates and monitors the initial campaign until cancellation or connection loss.</summary>
    /// <remarks>When supplied, onObservation replaces the legacy text state-change callback.
    /// Warnings and chat continue through their dedicated callbacks.</remarks>
    public async Task WatchCampaignAsync(string host, int port, string username, string password,
        Action<CampaignStateCache> onInitialized, Action<string> onStateChange,
        Action<string> onUnhandled, CancellationToken cancellationToken = default,
        TimeSpan? snapshotTimeout = null,
        Action<MapTool.Protocol.Chat.IncomingChatMessage>? onChatMessage = null,
        Action<CampaignObservation>? onObservation = null,
        string? reconciliationMapId = null,
        Func<CancellationToken, Task<bool>>? requestReconciliation = null,
        Action<MapCacheComparison>? onComparison = null)
    {
        ArgumentNullException.ThrowIfNull(onInitialized);
        ArgumentNullException.ThrowIfNull(onStateChange);
        ArgumentNullException.ThrowIfNull(onUnhandled);
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        if (port is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(port));

        if (reconciliationMapId is not null)
        {
            ArgumentException.ThrowIfNullOrWhiteSpace(reconciliationMapId);
            ArgumentNullException.ThrowIfNull(requestReconciliation);
            ArgumentNullException.ThrowIfNull(onComparison);
        }

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        var cacheInitialized = false;
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            diagnostic?.Invoke("TCP connected.");
            var stream = client.GetStream();
            var campaign = await AuthenticateAsync(stream, username, password, fingerprint,
                cancellationToken, receiveSnapshot: true, snapshotTimeout);
            if (campaign is null) throw new InvalidDataException("No campaign snapshot was returned.");

            var cache = new CampaignStateCache(campaign);
            cacheInitialized = true;
            if (reconciliationMapId is not null)
                reconciliationMapId = campaign.Zones.FirstOrDefault(z =>
                    string.Equals(z.Id, reconciliationMapId, StringComparison.OrdinalIgnoreCase))?.Id
                    ?? throw new ArgumentException("Reconciliation map is absent from the initial campaign.");
            onInitialized(cache);
            await WatchMessagesAsync(stream, username, cache, onStateChange, onUnhandled, cancellationToken, onChatMessage, onObservation,
                reconciliationMapId, requestReconciliation, onComparison, snapshotTimeout ?? TimeSpan.FromSeconds(30));
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            diagnostic?.Invoke("Watch cancelled; closing the TCP connection.");
        }
        catch (EndOfStreamException e) when (cacheInitialized)
        {
            throw new MapToolConnectionLostException("The server closed the connection; the campaign cache is no longer current.", e);
        }
        catch (IOException e) when (cacheInitialized)
        {
            throw new MapToolConnectionLostException("The connection was lost; the campaign cache is no longer current.", e);
        }
        catch (SocketException e) when (cacheInitialized)
        {
            throw new MapToolConnectionLostException("The connection was lost; the campaign cache is no longer current.", e);
        }
        finally
        {
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    private async Task WatchMessagesAsync(Stream stream, string username, CampaignStateCache cache,
        Action<string> onStateChange, Action<string> onUnhandled, CancellationToken cancellationToken,
        Action<MapTool.Protocol.Chat.IncomingChatMessage>? onChatMessage,
        Action<CampaignObservation>? onObservation, string? mapId,
        Func<CancellationToken, Task<bool>>? requestReconciliation,
        Action<MapCacheComparison>? onComparison, TimeSpan refreshTimeout)
    {
        using var lifetime = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        cancellationToken = lifetime.Token;
        var frames = new MapToolFrameStream(stream, messageLimits);
        using var heartbeat = new PeriodicTimer(TimeSpan.FromSeconds(20));
        var receive = CampaignSnapshotReader.ReadMessageAsync(frames, cancellationToken);
        var tick = heartbeat.WaitForNextTickAsync(cancellationToken).AsTask();
        diagnostic?.Invoke("Campaign watch active; sending MapTool keepalive every 20 seconds.");
        Task<bool>? request = null;
        var idle = Task.Delay(Timeout.Infinite, cancellationToken);
        Task? deadline = null;
        CancellationTokenSource? refreshDeadline = null;
        try
        {
            request = mapId is null ? null : requestReconciliation!(cancellationToken);
            while (true)
            {
                var ready = await Task.WhenAny(receive, tick, (Task?)request ?? idle, deadline ?? idle);
                cancellationToken.ThrowIfCancellationRequested();
                if (deadline is { IsCompleted: true })
                    throw new TimeoutException("Timed out awaiting the targeted map refresh; closing the diagnostic.");
                if (ready == request)
                {
                    if (!await request!) return;
                    if (!cache.Campaign.Zones.Any(z => z.Id == mapId))
                        throw new InvalidDataException("The selected reconciliation map is no longer cached.");
                    request = null;
                    refreshDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
                    refreshDeadline.CancelAfter(refreshTimeout);
                    deadline = Task.Delay(Timeout.Infinite, refreshDeadline.Token);
                    try
                    {
                        await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = mapId! } }.ToByteArray(),
                            refreshDeadline.Token);
                    }
                    catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
                    {
                        throw new TimeoutException("Timed out sending the targeted map refresh.");
                    }
                    diagnostic?.Invoke($"Requested authoritative map {mapId}.");
                    continue;
                }
                if (ready == receive)
                {
                    var message = await receive;
                    if (deadline is not null && message.PutZoneMsg?.Zone is { } zone && zone.Id == mapId)
                    {
                        var comparison = MapCacheComparer.Compare(cache.Campaign.Zones.FirstOrDefault(z => z.Id == mapId), zone);
                        cache.Apply(message);
                        refreshDeadline!.Cancel();
                        refreshDeadline.Dispose();
                        refreshDeadline = null;
                        deadline = null;
                        onComparison!(comparison);
                        request = requestReconciliation!(cancellationToken);
                        receive = CampaignSnapshotReader.ReadMessageAsync(frames, cancellationToken);
                        continue;
                    }
                    if (deadline is not null && message.RemoveZoneMsg?.ZoneGuid == mapId)
                    {
                        cache.Apply(message);
                        throw new InvalidDataException("The selected map was removed while awaiting reconciliation.");
                    }
                    switch (message.MessageTypeCase)
                    {
                        case Message.MessageTypeOneofCase.HeartbeatMsg:
                            diagnostic?.Invoke("Heartbeat received.");
                            break;
                        case Message.MessageTypeOneofCase.PlayerConnectedMsg:
                            diagnostic?.Invoke($"Player connected: {message.PlayerConnectedMsg.Player.Name}.");
                            break;
                        case Message.MessageTypeOneofCase.PlayerDisconnectedMsg:
                            diagnostic?.Invoke($"Player disconnected: {message.PlayerDisconnectedMsg.Player.Name}.");
                            break;
                        case Message.MessageTypeOneofCase.MessageMsg:
                            var chat = MapTool.Protocol.Chat.IncomingChatMessage.Decode(message.MessageMsg.Message);
                            if (onChatMessage is null) diagnostic?.Invoke("Chat message received.");
                            else onChatMessage(chat);
                            break;
                        default:
                            if (onObservation is not null)
                            {
                                var observation = cache.Observe(message);
                                if (observation.Warning) onUnhandled(observation.Description);
                                else onObservation(observation);
                                break;
                            }
                            var change = cache.Apply(message, out var warning);
                            if (change is null)
                                onUnhandled($"Unhandled {message.MessageTypeCase}; campaign cache may be incomplete for this operation.");
                            else if (warning)
                                onUnhandled(change);
                            else
                                onStateChange(change);
                            break;
                    }
                    receive = CampaignSnapshotReader.ReadMessageAsync(frames, cancellationToken);
                }
                else
                {
                    if (!await tick) return;
                    await frames.WriteAsync(new Message
                    {
                        HeartbeatMsg = new HeartbeatMsg { Data = username }
                    }.ToByteArray(), cancellationToken);
                    diagnostic?.Invoke("Heartbeat sent.");
                    tick = heartbeat.WaitForNextTickAsync(cancellationToken).AsTask();
                }
            }
        }
        finally
        {
            lifetime.Cancel();
            refreshDeadline?.Dispose();
            // Observe the outstanding read before the stream is closed.
            try { await receive; }
            catch (Exception) when (cancellationToken.IsCancellationRequested) { }
        }
    }

    /// <summary>Authenticates as GM, receives the initial snapshot, then closes the connection.</summary>
    public async Task<CampaignDto?> AuthenticateGmAsync(string host, int port, string username, string password,
        CancellationToken cancellationToken = default, bool receiveSnapshot = true,
        TimeSpan? snapshotTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(host);
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentNullException.ThrowIfNull(password);
        if (port is < 1 or > 65535)
            throw new ArgumentOutOfRangeException(nameof(port));

        diagnostic?.Invoke("Preparing an ephemeral client identity.");
        var fingerprint = ClientIdentity.CreateEphemeralFingerprint();
        using var client = new TcpClient { NoDelay = true };
        try
        {
            diagnostic?.Invoke("Opening the TCP connection.");
            await client.ConnectAsync(host, port, cancellationToken);
            diagnostic?.Invoke("TCP connected.");
            var campaign = await AuthenticateAsync(client.GetStream(), username, password, fingerprint,
                cancellationToken, receiveSnapshot, snapshotTimeout);
            if (campaign is not null) return campaign;
            return null;
        }
        finally
        {
            // No application-level disconnect message exists. Shut down the socket, then release it.
            // A failed connection may never have reached the connected state.
            try { client.Client.Shutdown(SocketShutdown.Both); }
            catch (SocketException) { }
            catch (ObjectDisposedException) { }
            client.Dispose();
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    internal async Task<CampaignDto?> AuthenticateAsync(Stream stream, string username, string password,
        string fingerprint, CancellationToken cancellationToken, bool receiveSnapshot = true,
        TimeSpan? snapshotTimeout = null)
    {
        var frames = new MapToolFrameStream(stream, messageLimits);
        using var authenticationDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        authenticationDeadline.CancelAfter(TimeSpan.FromSeconds(30));
        try
        {
        await SendAsync(new HandshakeMsg
        {
            ClientInitMsg = new ClientInitMsg
            {
                PlayerName = username,
                Version = SupportedVersion,
                PublicKeyMd5 = fingerprint
            }
        });
        diagnostic?.Invoke("ClientInitMsg sent; awaiting the authentication method.");

        var method = await ReceiveAsync();
        if (method.MessageTypeCase != HandshakeMsg.MessageTypeOneofCase.UseAuthTypeMsg)
            throw UnexpectedMessage();
        diagnostic?.Invoke("Authentication-method message received.");
        var response = PasswordChallenge.CreateResponse(username, password, method.UseAuthTypeMsg);
        await SendAsync(new HandshakeMsg { ClientAuthMessage = response });
        diagnostic?.Invoke("ClientAuthMsg sent; awaiting the server's authentication result.");

        var result = await ReceiveAsync();
        if (result.MessageTypeCase != HandshakeMsg.MessageTypeOneofCase.ConnectionSuccessfulMsg)
            throw UnexpectedMessage();
        if (result.ConnectionSuccessfulMsg.RoleDto != RoleDto.Gm)
            throw MapToolAuthenticationException.FromProtocol("The server authenticated this client without the GM role.");
        Authenticated?.Invoke();
        diagnostic?.Invoke("Server confirmed authentication and assigned the GM role.");
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw new TimeoutException("Timed out waiting for the MapTool authentication handshake after 30 seconds.");
        }
        if (!receiveSnapshot) return null;

        var timeout = snapshotTimeout ?? TimeSpan.FromSeconds(30);
        if (timeout <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(snapshotTimeout));
        using var snapshotDeadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        snapshotDeadline.CancelAfter(timeout);
        var snapshotFrames = new MapToolFrameStream(stream, messageLimits);
        var reader = new CampaignSnapshotReader(snapshotFrames, diagnostic);
        try
        {
            var campaign = await reader.ReceiveAsync(snapshotDeadline.Token);
            diagnostic?.Invoke("Initial campaign snapshot received.");
            return campaign;
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw new TimeoutException($"Timed out waiting for the campaign snapshot after {timeout}.");
        }

        async Task SendAsync(HandshakeMsg message)
            => await frames.WriteAsync(message.ToByteArray(), authenticationDeadline.Token);

        async Task<HandshakeMsg> ReceiveAsync()
        {
            var bytes = await frames.ReadAsync(authenticationDeadline.Token);
            HandshakeMsg message;
            try { message = HandshakeMsg.Parser.ParseFrom(bytes); }
            catch (InvalidProtocolBufferException)
            {
                throw MapToolAuthenticationException.FromProtocol("The server sent an invalid protobuf handshake message.");
            }
            if (message.MessageTypeCase == HandshakeMsg.MessageTypeOneofCase.HandshakeResponseCodeMsg)
                throw ServerError(message.HandshakeResponseCodeMsg);
            if (message.MessageTypeCase == HandshakeMsg.MessageTypeOneofCase.PlayerBlockedMsg)
                throw MapToolAuthenticationException.FromProtocol("The server blocked this player.");
            if (message.MessageTypeCase == HandshakeMsg.MessageTypeOneofCase.RequestPublicKeyMsg)
                throw MapToolAuthenticationException.FromProtocol("The server requested Easy Connect enrollment; disable Easy Connect for this milestone.");
            return message;
        }
    }

    public sealed class MapToolConnectionLostException(string message, Exception innerException)
        : IOException(message, innerException);

    private static MapToolAuthenticationException UnexpectedMessage()
        => MapToolAuthenticationException.FromProtocol("The server sent a handshake message that is invalid at this stage.");

    private static MapToolAuthenticationException ServerError(HandshakeResponseCodeMsg code) => MapToolAuthenticationException.FromProtocol(code switch
    {
        HandshakeResponseCodeMsg.InvalidPassword => "The server rejected the password.",
        HandshakeResponseCodeMsg.InvalidPublicKey => "The server rejected the client identity.",
        HandshakeResponseCodeMsg.PlayerAlreadyConnected => "This client username is already connected.",
        HandshakeResponseCodeMsg.WrongVersion => "The server requires a different MapTool version; this client supports 1.18.9.",
        HandshakeResponseCodeMsg.ServerDenied => "The server denied the connection.",
        _ => "The server rejected the authentication handshake."
    });
}
