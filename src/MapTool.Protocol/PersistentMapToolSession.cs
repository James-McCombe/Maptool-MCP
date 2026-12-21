// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net.Sockets;
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Chat;
using MapTool.Protocol.Snapshots;
using MapTool.Protocol.Transport;

namespace MapTool.Protocol;

/// <summary>Owns one authenticated connection and its event-maintained campaign cache.</summary>
public sealed partial class PersistentMapToolSession : IAsyncDisposable
{
    private sealed record RefreshRequest(string MapId, TaskCompletionSource<MapCacheComparison> Result,
        Action<MapCacheComparison>? OnComparison, Message? Command = null, CancellationToken Cancellation = default, IReadOnlyList<Message>? Commands = null,
        InitiativeMutationTransmission? Transmission = null, CancellationToken CallerCancellation = default);

    private readonly object gate = new();
    private readonly TcpClient client;
    private readonly CampaignStateCache cache;
    private readonly CancellationTokenSource lifetime;
    private readonly CancellationToken token;
    private readonly TimeSpan refreshTimeout;
    private readonly Action<string>? diagnostic;
    private TaskCompletionSource<RefreshRequest> nextRequest = NewRequestSignal();
    private RefreshRequest? pending;
    private bool closed;
    private readonly string username;
    private bool mutationActive;

    internal PersistentMapToolSession(TcpClient client, MapToolFrameStream frames, string username,
        CampaignStateCache cache, TimeSpan refreshTimeout, CancellationToken cancellationToken,
        Action<string>? diagnostic, Action<string>? onStateChange, Action<string>? onUnhandled,
        Action<IncomingChatMessage>? onChatMessage, Action<CampaignObservation>? onObservation,
        TimeProvider? heartbeatTimeProvider = null)
    {
        this.client = client;
        this.username = username;
        this.cache = cache;
        this.refreshTimeout = refreshTimeout;
        this.diagnostic = diagnostic;
        lifetime = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        token = lifetime.Token;
        Completion = RunAsync(frames, username, onStateChange, onUnhandled, onChatMessage, onObservation,
            heartbeatTimeProvider ?? TimeProvider.System);
    }

    /// <summary>Completes after socket cleanup; faults on unexpected disconnection or protocol failure.</summary>
    public Task Completion { get; }

    public bool IsActive
    {
        get { lock (gate) return !closed && !token.IsCancellationRequested; }
    }

    /// <summary>Returns an independent copy of the working cache while connected.</summary>
    public CampaignDto GetCampaignSnapshot()
    {
        lock (gate)
        {
            EnsureActive();
            return cache.Campaign.Clone();
        }
    }

    /// <summary>Returns independent map summaries from the synchronized cache.</summary>
    public IReadOnlyList<MapSummary> GetMaps()
    {
        lock (gate)
        {
            EnsureActive();
            return cache.Campaign.Zones.Select(z => new MapSummary(z.Id, z.Name)).ToArray();
        }
    }

    /// <summary>Returns independent compact token records from the synchronized cache.</summary>
    public IReadOnlyList<TokenSummary> GetTokens(string mapId)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        lock (gate)
        {
            EnsureActive();
            var map = FindMap(mapId);
            return map.Tokens.Select(t => new TokenSummary(t.Id, t.Name, t.X, t.Y)).ToArray();
        }
    }

    /// <summary>Returns independent full native token DTOs; missing identifiers are reported separately.</summary>
    public CachedTokenInspectionResult InspectTokens(string mapId, IEnumerable<string> tokenIds)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentNullException.ThrowIfNull(tokenIds);
        var ids = tokenIds.ToArray();
        if (ids.Length == 0 || ids.Any(string.IsNullOrWhiteSpace)) throw new ArgumentException("At least one non-empty token identifier is required.", nameof(tokenIds));
        lock (gate)
        {
            EnsureActive();
            var map = FindMap(mapId);
            var tokens = ids.Select(id => map.Tokens.FirstOrDefault(t => string.Equals(t.Id, id, StringComparison.OrdinalIgnoreCase)))
                .Where(t => t is not null).Select(t => t!.Clone()).ToArray();
            var missing = ids.Where(id => !map.Tokens.Any(t => string.Equals(t.Id, id, StringComparison.OrdinalIgnoreCase))).ToArray();
            return new CachedTokenInspectionResult(new MapSummary(map.Id, map.Name), tokens, missing);
        }
    }

    /// <summary>Returns a detached initiative list from the synchronized cache, preserving absent versus empty.</summary>
    public InitiativeListDto? GetInitiative(string mapId)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        lock (gate) { EnsureActive(); return FindMap(mapId).Initiative?.Clone(); }
    }

    private ZoneDto FindMap(string mapId) => cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase))
        ?? throw new ArgumentException("The requested map is not cached.", nameof(mapId));

    /// <summary>Requests one refresh. Concurrent requests are rejected; session cancellation stops the operation.</summary>
    public Task<MapCacheComparison> RefreshMapAsync(string mapId) => RefreshMapAsync(mapId, null);

    internal Task<MapCacheComparison> RefreshMapAsync(string mapId, Action<MapCacheComparison>? onComparison)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        lock (gate)
        {
            EnsureActive();
            if (pending is not null || mutationActive)
                throw new InvalidOperationException("A map refresh is already outstanding.");
            var map = cache.Campaign.Zones.FirstOrDefault(z => string.Equals(z.Id, mapId, StringComparison.OrdinalIgnoreCase))
                ?? throw new ArgumentException("The selected reconciliation map is not cached.", nameof(mapId));
            pending = new RefreshRequest(map.Id, new(TaskCreationOptions.RunContinuationsAsynchronously), onComparison);
            nextRequest.SetResult(pending);
            return pending.Result.Task;
        }
    }

    // The refresh callback runs under the session gate immediately after reconciliation.
    // Capture result ownership there, before the receive loop can apply another event
    // or invalidate the session. Current-state queries still require an active session.
    private async Task<CampaignStateCache?> ReadMutationSnapshotAsync(string mapId, Message? command,
        CancellationToken cancellation, IReadOnlyList<Message>? commands = null,
        InitiativeMutationTransmission? transmission = null, Func<ZoneDto, bool>? capture = null,
        CancellationToken callerCancellation = default)
    {
        CampaignStateCache? result = null;
        await RequestAsync(mapId, command, _ =>
        {
            if (capture is null || capture(FindMap(mapId)))
                result = new CampaignStateCache(cache.Campaign.Clone());
        }, cancellation, commands, transmission, callerCancellation);
        return result;
    }

    private void EnsureActive()
    {
        if (!IsActive) throw new InvalidOperationException("The session is closed or stopping; cached state is no longer current.");
    }

    private static TaskCompletionSource<RefreshRequest> NewRequestSignal()
        => new(TaskCreationOptions.RunContinuationsAsynchronously);

    private async Task RunAsync(MapToolFrameStream frames, string username,
        Action<string>? onStateChange, Action<string>? onUnhandled,
        Action<IncomingChatMessage>? onChatMessage, Action<CampaignObservation>? onObservation,
        TimeProvider heartbeatTimeProvider)
    {
        Exception? failure = null;
        try
        {
            await WatchMessagesAsync(frames, username, onStateChange, onUnhandled, onChatMessage, onObservation, heartbeatTimeProvider);
        }
        catch (OperationCanceledException e)
        {
            failure = pending?.CallerCancellation.IsCancellationRequested == true && e.CancellationToken != pending.CallerCancellation
                ? new OperationCanceledException(e.Message, e, pending.CallerCancellation) : e;
            diagnostic?.Invoke("Watch cancelled; closing the TCP connection.");
        }
        catch (Exception e)
        {
            failure = e switch
            {
                EndOfStreamException => new MapToolSession.MapToolConnectionLostException(
                    "The server closed the connection; the campaign cache is no longer current.", e),
                IOException or SocketException => new MapToolSession.MapToolConnectionLostException(
                    "The connection was lost; the campaign cache is no longer current.", e),
                _ => e
            };
            throw failure;
        }
        finally
        {
            lock (gate)
            {
                closed = true;
                lifetime.Cancel();
                CloseClient(client);
                if (pending is not null)
                {
                    if (failure is null || failure is OperationCanceledException && !pending.CallerCancellation.IsCancellationRequested)
                        pending.Result.TrySetCanceled(token);
                    else pending.Result.TrySetException(failure);
                    pending = null;
                }
                lifetime.Dispose();
            }
            diagnostic?.Invoke("TCP connection closed.");
        }
    }

    private async Task WatchMessagesAsync(MapToolFrameStream frames, string username,
        Action<string>? onStateChange, Action<string>? onUnhandled,
        Action<IncomingChatMessage>? onChatMessage, Action<CampaignObservation>? onObservation,
        TimeProvider heartbeatTimeProvider)
    {
        using var heartbeat = new PeriodicTimer(TimeSpan.FromSeconds(20), heartbeatTimeProvider);
        var receive = CampaignSnapshotReader.ReadMessageAsync(frames, token);
        var tick = heartbeat.WaitForNextTickAsync(token).AsTask();
        var idle = Task.Delay(Timeout.Infinite, token);
        RefreshRequest? refresh = null;
        CancellationTokenSource? refreshDeadline = null;
        Task? deadline = null;
        var preferRequest = false;
        var receivePredatesRefresh = false;
        try
        {
            diagnostic?.Invoke("Campaign watch active; sending MapTool keepalive every 20 seconds.");
            while (true)
            {
                // This loop alone writes frames and reads responses. The request signal carries no protocol traffic.
                var request = nextRequest.Task;
                var availableRequest = refresh is null ? request : idle;
                // When both are ready, alternate between incoming messages and queued
                // operations. Heartbeats retain priority and an already failed read
                // must be observed before another operation is sent.
                var ready = preferRequest && !receive.IsFaulted && !receive.IsCanceled
                    ? await Task.WhenAny(tick, availableRequest, receive, deadline ?? idle)
                    : await Task.WhenAny(tick, receive, availableRequest, deadline ?? idle);
                token.ThrowIfCancellationRequested();
                if (deadline is { IsCompleted: true })
                    throw RefreshCancellation(refresh!, new OperationCanceledException(refreshDeadline!.Token));
                if (ready == request)
                {
                    preferRequest = false;
                    refresh = await request;
                    lock (gate)
                    {
                        if (refresh.MapId.Length != 0 && !cache.Campaign.Zones.Any(z => z.Id == refresh.MapId))
                            throw new InvalidDataException("The selected reconciliation map is no longer cached.");
                    }
                    refreshDeadline = CancellationTokenSource.CreateLinkedTokenSource(token, refresh.Cancellation);
                    refreshDeadline.CancelAfter(refreshTimeout);
                    deadline = Task.Delay(Timeout.Infinite, refreshDeadline.Token);
                    try
                    {
                        if (refresh.Command is not null)
                        {
                            if (refresh.Transmission is not null)
                                await refresh.Transmission.WriteFrameAsync(frames, refresh.Command, refreshDeadline.Token);
                            else
                                await frames.WriteAsync(refresh.Command.ToByteArray(), refreshDeadline.Token);
                        }
                        if (refresh.Commands is not null)
                            foreach (var command in refresh.Commands)
                                await refresh.Transmission!.WriteFrameAsync(frames, command, refreshDeadline.Token);
                        if (refresh.MapId.Length == 0)
                        {
                            lock (gate)
                            {
                                pending = null;
                                nextRequest = NewRequestSignal();
                                refresh.Result.SetResult(new MapCacheComparison(string.Empty, []));
                                refresh = null;
                            }
                            refreshDeadline.Dispose();
                            refreshDeadline = null;
                            deadline = null;
                            continue;
                        }
                        // A frame already decoded before the request cannot be its response.
                        // Process it in order as an event, even if it is a same-map PutZone.
                        receivePredatesRefresh = receive.IsCompletedSuccessfully;
                        await frames.WriteAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = refresh.MapId } }.ToByteArray(),
                            refreshDeadline.Token);
                    }
                    catch (OperationCanceledException e) when (!token.IsCancellationRequested && refresh is not null && refreshDeadline?.IsCancellationRequested == true)
                    {
                        throw RefreshCancellation(refresh, e);
                    }
                    diagnostic?.Invoke($"Requested authoritative map {refresh.MapId}.");
                    continue;
                }
                if (ready == receive)
                {
                    var message = await receive;
                    preferRequest = true;
                    if (message.MessageTypeCase == Message.MessageTypeOneofCase.PutZoneMsg && message.PutZoneMsg.Zone is null)
                        throw new InvalidDataException("Received a PutZoneMsg without a zone.");
                    lock (gate)
                    {
                        if (refresh is not null && !receivePredatesRefresh && message.PutZoneMsg?.Zone is { } zone && zone.Id == refresh.MapId)
                        {
                            token.ThrowIfCancellationRequested();
                            if (refreshDeadline!.IsCancellationRequested)
                                throw RefreshCancellation(refresh, new OperationCanceledException(refreshDeadline.Token));
                            var comparison = MapCacheComparer.Compare(cache.Campaign.Zones.FirstOrDefault(z => z.Id == refresh.MapId), zone);
                            cache.Apply(message);
                            ReconcileSelection();
                            refreshDeadline!.Cancel();
                            refreshDeadline.Dispose();
                            refreshDeadline = null;
                            deadline = null;
                            refresh.OnComparison?.Invoke(comparison);
                            pending = null;
                            nextRequest = NewRequestSignal();
                            refresh.Result.SetResult(comparison);
                            refresh = null;
                        }
                        else if (refresh is not null && message.RemoveZoneMsg?.ZoneGuid == refresh.MapId)
                        {
                            cache.Apply(message);
                            ReconcileSelection();
                            throw new InvalidDataException("The selected map was removed while awaiting reconciliation.");
                        }
                        else
                        {
                            HandleMessage(message, onStateChange, onUnhandled, onChatMessage, onObservation);
                            ReconcileSelection();
                        }
                    }
                    receivePredatesRefresh = false;
                    receive = CampaignSnapshotReader.ReadMessageAsync(frames, token);
                }
                else
                {
                    if (!await tick) return;
                    try
                    {
                        await frames.WriteAsync(new Message
                        {
                            HeartbeatMsg = new HeartbeatMsg { Data = username }
                        }.ToByteArray(), refreshDeadline?.Token ?? token);
                    }
                    catch (OperationCanceledException e) when (!token.IsCancellationRequested && refresh is not null && refreshDeadline?.IsCancellationRequested == true)
                    {
                        throw RefreshCancellation(refresh, e);
                    }
                    diagnostic?.Invoke("Heartbeat sent.");
                    tick = heartbeat.WaitForNextTickAsync(token).AsTask();
                }
            }
        }
        catch (OperationCanceledException e) when (!token.IsCancellationRequested && refresh?.CallerCancellation.IsCancellationRequested != true)
        {
            throw new InvalidOperationException("Unexpected cancellation in the session receive loop.", e);
        }
        finally
        {
            lock (gate)
            {
                closed = true;
                lifetime.Cancel();
            }
            refreshDeadline?.Dispose();
            try { await receive; }
            catch (Exception) when (token.IsCancellationRequested) { }
        }
    }

    private Exception RefreshCancellation(RefreshRequest refresh, OperationCanceledException error)
    {
        if (refresh.CallerCancellation.IsCancellationRequested)
            return new OperationCanceledException("The caller cancelled the refresh.", error, refresh.CallerCancellation);
        if (token.IsCancellationRequested)
            return new OperationCanceledException("The session is stopping.", error, token);
        return new TimeoutException("Timed out awaiting the targeted map refresh; closing the session.", error);
    }

    private void HandleMessage(Message message, Action<string>? onStateChange, Action<string>? onUnhandled,
        Action<IncomingChatMessage>? onChatMessage, Action<CampaignObservation>? onObservation)
    {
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
                var chat = IncomingChatMessage.Decode(message.MessageMsg.Message);
                if (onChatMessage is null) diagnostic?.Invoke("Chat message received.");
                else onChatMessage(chat);
                break;
            default:
                if (onObservation is not null)
                {
                    var observation = cache.Observe(message);
                    if (observation.Warning) (onUnhandled ?? diagnostic)?.Invoke(observation.Description);
                    else onObservation(observation);
                    break;
                }
                var change = cache.Apply(message, out var warning);
                if (change is null)
                    (onUnhandled ?? diagnostic)?.Invoke($"Unhandled {message.MessageTypeCase}; campaign cache may be incomplete for this operation.");
                else if (warning)
                    (onUnhandled ?? diagnostic)?.Invoke(change);
                else
                    onStateChange?.Invoke(change);
                break;
        }
    }

    /// <summary>Stops the session and awaits cleanup. Inspect Completion for unexpected failures.</summary>
    public async ValueTask DisposeAsync()
    {
        lock (gate)
        {
            if (!closed) lifetime.Cancel();
        }
        try { await Completion; }
        catch when (Completion.IsFaulted) { } // Completion retains the terminal error.
    }

    internal static void CloseClient(TcpClient client)
    {
        try { client.Client.Shutdown(SocketShutdown.Both); }
        catch (SocketException) { }
        catch (ObjectDisposedException) { }
        client.Dispose();
    }
}
