// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using ModelContextProtocol.Protocol;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private sealed class McpConnections(Func<NativeAdapterProcess> startAdapter,
        NativeMutationOptions? mutationOptions, TimeSpan readinessTimeout, CancellationToken sessionToken,
        string hostSessionId, NativeCredentialInput? credentialInput, bool startOnRead = true)
    {
        private sealed class Connection(NativeAdapterProcess adapter)
        {
            public NativeAdapterProcess Adapter { get; } = adapter;
            public CancellationTokenSource Ended { get; } = new();
            public TaskCompletionSource Drained { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
            public Task Monitor = Task.CompletedTask;
            public NativeMutationBridge? Bridge;
            public int Requests;
            public bool Retiring;
            public bool Failed;
        }

        private readonly object gate = new();
        private readonly JsonElement runtime = NativeBuildIdentity.Current.RuntimeStatus(hostSessionId);
        private Connection? current;
        private Task? transition;
        private Task? credentialPrompt;
        private CancellationTokenSource? cancelPrompt;
        private bool lazyStart = startOnRead, closed, cleanupFault, mutationUncertain, everStarted;
        private string? lastCleanup, lastFailure;
        private string? transitionState;
        public bool AdapterStarted { get { lock (gate) return everStarted; } }

        // All admission, replacement and retirement decisions share this lock. The
        // actual shutdown runs outside it so status and cancellation remain responsive.
        private void StartLocked()
        {
            lazyStart = false;
            if (credentialPrompt is not null) return;
            lastFailure = null;
            if (credentialInput is { Credential.Password: null } input)
            {
                if (!input.IsAvailable())
                {
                    lastFailure = "gm_password_environment_required";
                    return;
                }
                var stopped = new CancellationTokenSource();
                cancelPrompt = stopped;
                credentialPrompt = Task.Run(() => AcquireCredentialAsync(input, stopped));
                return;
            }
            StartAdapterLocked();
        }

        private async Task AcquireCredentialAsync(NativeCredentialInput input, CancellationTokenSource stopped)
        {
            using var deadline = new CancellationTokenSource(input.Timeout);
            using var attempt = CancellationTokenSource.CreateLinkedTokenSource(stopped.Token, deadline.Token, sessionToken);
            string? password = null;
            bool promptFailed = false;
            try
            {
                if (!attempt.IsCancellationRequested) password = await input.RequestAsync(attempt.Token);
            }
            catch (OperationCanceledException) when (attempt.IsCancellationRequested) { }
            catch (Exception) { promptFailed = true; }

            lock (gate)
            {
                credentialPrompt = null;
                cancelPrompt = null;
                bool cancelled = stopped.IsCancellationRequested;
                stopped.Dispose();
                if (closed || sessionToken.IsCancellationRequested || cancelled) return;
                if (deadline.IsCancellationRequested) lastFailure = "credential_prompt_timeout";
                else if (promptFailed) lastFailure = "credential_prompt_failed";
                else if (string.IsNullOrEmpty(password)) lastFailure = "credential_prompt_cancelled";
                else
                {
                    input.Credential.SetManual(password);
                    StartAdapterLocked();
                }
            }
        }

        private void StartAdapterLocked()
        {
            try
            {
                var connection = new Connection(startAdapter());
                everStarted = true;
                current = connection;
                connection.Adapter.EventReceived += message =>
                {
                    var name = message.GetProperty("event").GetString();
                    if (name is "connection_lost" or "disconnected") RetireLost(connection, "native_connection_lost");
                    else if (name == "runtime_error")
                    {
                        string? nativeReason = message.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.Object &&
                            data.TryGetProperty("reason", out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() : null;
                        string reason = nativeReason switch
                        {
                            "Campaign initialization timeout" or "Native map refresh did not drain" or "Map reconciliation timed out" => "synchronization_failed",
                            "Native GM readiness verification failed" => "gm_verification_failed",
                            _ => "native_runtime_failed"
                        };
                        RetireLost(connection, reason);
                    }
                };
                connection.Monitor = Task.Run(() => MonitorAsync(connection));
            }
            catch (Exception) { lastFailure = "adapter_start_failed"; }
        }

        private async Task MonitorAsync(Connection connection)
        {
            try
            {
                await connection.Adapter.Ready.WaitAsync(readinessTimeout, connection.Ended.Token);
                await connection.Adapter.Completion.WaitAsync(connection.Ended.Token);
                RetireLost(connection, "unexpected_adapter_exit");
            }
            catch (OperationCanceledException) when (connection.Ended.IsCancellationRequested) { }
            catch (TimeoutException) { RetireLost(connection, "startup_timeout"); }
            catch (Exception) { RetireLost(connection, "native_adapter_failed"); }
        }

        private void RetireLost(Connection connection, string reason)
        {
            lock (gate)
            {
                if (current != connection || connection.Retiring) return;
                connection.Failed = true;
                lastFailure = reason;
                BeginStopLocked(connection, reconnect: false);
            }
        }

        private Task BeginStopLocked(Connection connection, bool reconnect)
        {
            connection.Retiring = true;
            transitionState = reconnect ? "Reconnecting" : "Disconnecting";
            connection.Bridge?.Dispose();
            if (connection.Requests == 0) connection.Drained.TrySetResult();
            transition = Task.Run(() => StopAsync(connection, reconnect));
            return transition;
        }

        private async Task StopAsync(Connection connection, bool reconnect)
        {
            bool verified = false;
            try
            {
                // Retire approvals and cancel reads before shutting down the child.
                var cancellation = connection.Ended.CancelAsync();
                try { await cancellation.WaitAsync(TimeSpan.FromSeconds(5)); }
                catch (Exception) { /* Continue to disposal even if cancellation callbacks fail. */ }
                try { await connection.Drained.Task.WaitAsync(TimeSpan.FromSeconds(5)); }
                catch (TimeoutException) { /* Child disposal releases pending native responses. */ }
                await connection.Adapter.DisposeAsync();
                await connection.Drained.Task.WaitAsync(TimeSpan.FromSeconds(10));
                await cancellation.WaitAsync(TimeSpan.FromSeconds(5));
                await connection.Monitor.WaitAsync(TimeSpan.FromSeconds(5));
                verified = connection.Adapter.CleanupVerified;
                if (verified) connection.Ended.Dispose();
            }
            catch (Exception) { /* A failed cleanup blocks replacement below. */ }
            lock (gate)
            {
                lastCleanup = verified ? connection.Adapter.CleanupOutcome : "incomplete_cleanup";
                cleanupFault = !verified;
                if (!verified) lastFailure = "cleanup_incomplete";
                else
                {
                    // Verified cleanup drains stdout even if a disconnect started retirement
                    // before the adapter reported the credential rejection.
                    var failure = connection.Adapter.StartupFailure;
                    if (failure is "password_rejected" or "password_challenge_failed" or "gm_role_not_granted")
                    {
                        lastFailure = failure;
                        credentialInput?.Credential.ClearManual();
                    }
                    else if (connection.Failed && failure is not null) lastFailure = failure;
                    current = null;
                }
                transitionState = null;
                if (verified && reconnect && !closed && !sessionToken.IsCancellationRequested) StartLocked();
                transition = null;
            }
        }

        public async Task CloseAsync()
        {
            Task? pending;
            lock (gate)
            {
                closed = true;
                lazyStart = false;
                cancelPrompt?.Cancel();
                pending = transition ?? credentialPrompt;
                if (pending is null && current is { Retiring: false } connection)
                    pending = BeginStopLocked(connection, reconnect: false);
            }
            if (pending is not null) await pending;
        }

        private CallToolResult StatusLocked(JsonElement? nativeStatus = null)
        {
            var state = cleanupFault ? "Faulted" : transitionState ?? (credentialPrompt is not null
                ? "AwaitingCredential" : current is null ? "Disconnected" : "Connecting");
            var status = nativeStatus is { ValueKind: JsonValueKind.Object } result && !cleanupFault && transitionState is null && current is not null
                ? result : Unavailable("get_status", state).StructuredContent!.Value;
            var fields = status.EnumerateObject().ToDictionary(p => p.Name, p => p.Value);
            bool connected = fields.TryGetValue("connected", out var connectedValue) && connectedValue.ValueKind == JsonValueKind.True;
            bool synchronizing = fields.TryGetValue("synchronizing", out var syncValue) && syncValue.ValueKind == JsonValueKind.True;
            bool ready = connected && !synchronizing && MatchesString(status, "role", "GM") &&
                fields.TryGetValue("passiveRuntimeReady", out var passive) && passive.ValueKind == JsonValueKind.True &&
                fields.TryGetValue("campaign", out var campaign) && campaign.ValueKind == JsonValueKind.Object &&
                (MatchesString(status, "gameDataStatus", "ready") || MatchesString(status, "gameDataStatus", "missing"));
            if (connected && synchronizing) fields["state"] = JsonSerializer.SerializeToElement("Synchronizing");
            fields["connectionReady"] = JsonSerializer.SerializeToElement(ready);
            fields["adapterRunning"] = JsonSerializer.SerializeToElement(current is null ? false : current.Adapter.ProcessRunning);
            fields["lastCleanup"] = JsonSerializer.SerializeToElement(lastCleanup);
            fields["lastFailure"] = JsonSerializer.SerializeToElement(lastFailure);
            fields["runtime"] = runtime;
            return Success(JsonSerializer.SerializeToElement(fields));
        }

        public async ValueTask<CallToolResult> CallAsync(CallToolRequestParams? call, CancellationToken callerToken)
        {
            using var requestCancellation = CancellationTokenSource.CreateLinkedTokenSource(sessionToken, callerToken);
            var name = call?.Name;
            if (name is "connect_maptool" or "disconnect_maptool" or "reconnect_maptool")
            {
                if (call!.Arguments is { Count: > 0 }) return Error("This tool takes no arguments.");
                Task? pending = null;
                lock (gate)
                {
                    requestCancellation.Token.ThrowIfCancellationRequested();
                    if (closed || cleanupFault) return Error("Connection cleanup is incomplete or the MCP session is closing.");
                    if (transition is not null) return Error("A connection transition is already in progress.");
                    lazyStart = false;
                    if (name == "disconnect_maptool")
                    {
                        cancelPrompt?.Cancel();
                        pending = credentialPrompt;
                        if (current is not null) pending = BeginStopLocked(current, reconnect: false);
                    }
                    else if (current is null) StartLocked();
                    else if (name == "reconnect_maptool")
                    {
                        if (!current.Adapter.Ready.IsCompletedSuccessfully) return Error("Connection startup is still in progress.");
                        pending = BeginStopLocked(current, reconnect: true);
                    }
                }
                // An accepted transition belongs to the host, even if its caller leaves.
                if (pending is not null) await pending.WaitAsync(requestCancellation.Token);
                return await CallAsync(new CallToolRequestParams { Name = "get_status" }, callerToken);
            }

            Connection? lease = null;
            CancellationTokenRegistration registration = default;
            NativeAdapterProcess? Acquire()
            {
                lock (gate)
                {
                    if (closed || cleanupFault || transition is not null || sessionToken.IsCancellationRequested) return null;
                    if (current is null && lazyStart) StartLocked();
                    if (current is null || current.Retiring) return null;
                    lease = current;
                    lease.Requests++;
                    registration = lease.Ended.Token.Register(() => requestCancellation.Cancel());
                    return lease.Adapter;
                }
            }
            NativeMutationBridge GetBridge(NativeAdapterProcess adapter)
            {
                lock (gate)
                {
                    if (lease is null || lease != current || lease.Retiring || lease.Adapter != adapter || mutationUncertain)
                        throw new InvalidOperationException("Mutation connection unavailable.");
                    return lease.Bridge ??= new NativeMutationBridge(adapter, mutationOptions!);
                }
            }

            bool mutation = name is "advance_initiative" or "move_token" && mutationOptions is not null;
            try
            {
                var response = mutation
                    ? await CallMutationAsync(Acquire, GetBridge, mutationOptions!, call, sessionToken, requestCancellation.Token)
                    : await NativeMcpServer.CallAsync(Acquire, call, requestCancellation.Token);
                lock (gate)
                {
                    if (mutation && response.StructuredContent is { } content && MatchesString(content, "outcome", "uncertain"))
                        mutationUncertain = true;
                    if (name == "get_status" && call?.Arguments is not { Count: > 0 })
                    {
                        if (lease is not null && (lease.Retiring || lease != current)) return StatusLocked();
                        if (response.IsError == true)
                        {
                            lastFailure = "native_status_unavailable";
                            return StatusLocked();
                        }
                        if (lease is not null && lease.Adapter.Ready.IsCompletedSuccessfully &&
                            response.StructuredContent is { } status && MatchesString(status, "state", "Disconnected"))
                        {
                            RetireLost(lease, "native_connection_lost");
                            return StatusLocked();
                        }
                        return StatusLocked(lease is null ? null : response.StructuredContent);
                    }
                    if (!mutation && lease is not null && (lease.Retiring || lease != current)) return Error("Native connection has ended.");
                    return response;
                }
            }
            catch (OperationCanceledException) when (lease is { Retiring: true } && !callerToken.IsCancellationRequested && !sessionToken.IsCancellationRequested)
            {
                lock (gate) return name == "get_status" ? StatusLocked() : Error("Native connection has ended.");
            }
            finally
            {
                registration.Dispose();
                lock (gate)
                    if (lease is not null && --lease.Requests == 0 && lease.Retiring) lease.Drained.TrySetResult();
            }
        }
    }
}
