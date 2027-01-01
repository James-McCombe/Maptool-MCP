// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Threading.Channels;

namespace MapTool.ConsoleApp;

/// <summary>One controller session on the local owner pipe.</summary>
internal sealed class OwnerControllerConnection : IDisposable
{
    private readonly NamedPipeClientStream pipe;
    private readonly StreamReader reader;
    private readonly SemaphoreSlim requests = new(1);
    private readonly NativeLifecycleLog log;
    private readonly string origin;
    private int closed;
    private Channel<JsonElement>? notifications;
    private PendingReply? pending;
    private RuntimeEventCursor? cursor;

    private sealed record PendingReply(string Id, TaskCompletionSource<JsonElement> Response);

    private OwnerControllerConnection(NamedPipeClientStream pipe, NativeLifecycleLog log, string origin)
    {
        this.pipe = pipe;
        this.log = log;
        this.origin = origin;
        reader = new StreamReader(pipe, Encoding.UTF8, false, leaveOpen: true);
    }

    internal string SessionId { get; private set; } = "";
    internal int JavaPid { get; private set; }
    internal long? Generation { get; private set; }
    internal string Permission { get; private set; } = "operate";
    internal bool NotificationsEnabled => cursor is not null;

    internal async Task SubscribeAsync(CancellationToken cancellation)
    {
        if (Generation is null || notifications is not null)
            throw new IOException("Runtime notifications require a concurrent owner and a fresh subscription.");

        // This reader only demultiplexes. A slow MCP or console output cannot stop
        // the reader from delivering the private response to a pending command.
        notifications = Channel.CreateBounded<JsonElement>(new BoundedChannelOptions(32)
        {
            FullMode = BoundedChannelFullMode.DropOldest,
            SingleReader = true,
            SingleWriter = true
        });
        _ = ReadSubscribedAsync(notifications.Writer);
        var reply = await RequestAsync("subscribe_runtime", null, cancellation);
        if (!reply.GetProperty("success").GetBoolean())
            throw new IOException("Runtime notification subscription rejected.");
        var result = reply.GetProperty("result");
        cursor = new RuntimeEventCursor(result.GetProperty("runtimeId").GetString()!, result.GetProperty("sequence").GetInt64());
    }

    internal async Task DeliverNotificationsAsync(Func<JsonElement, CancellationToken, ValueTask> deliver,
        CancellationToken cancellation)
    {
        var sequence = cursor ?? throw new InvalidOperationException("Runtime notifications are disabled.");
        await foreach (var frame in notifications!.Reader.ReadAllAsync(cancellation))
        {
            cancellation.ThrowIfCancellationRequested();
            foreach (var notification in sequence.Accept(frame))
                await deliver(notification, cancellation);
        }
    }

    private async Task ReadSubscribedAsync(ChannelWriter<JsonElement> events)
    {
        try
        {
            while (true)
            {
                var message = await ReadAsync(CancellationToken.None);
                if (message.TryGetProperty("event", out var kind) && kind.GetString() == "runtime_event")
                {
                    events.TryWrite(message.GetProperty("data"));
                    continue;
                }
                var reply = Volatile.Read(ref pending);
                if (reply is null || message.GetProperty("id").GetString() != reply.Id ||
                    !reply.Response.TrySetResult(message))
                    throw new IOException("Mismatched controller response.");
            }
        }
        catch (Exception)
        {
            Dispose();
            Volatile.Read(ref pending)?.Response.TrySetException(new IOException("Runtime owner route closed."));
            events.TryComplete();
        }
    }

    internal static bool IsLocalName(string name) => name.Length is >= 1 and <= 64 &&
        name.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_');

    internal static async Task<OwnerControllerConnection> ConnectAsync(string name, NativeLifecycleLog log, string origin,
        CancellationToken cancellation)
    {
        const string grantVariable = "MAPTOOL_CONTROLLER_OPERATE_GRANT";
        var grant = Environment.GetEnvironmentVariable(grantVariable);
        Environment.SetEnvironmentVariable(grantVariable, null);
        // CurrentUserOnly also checks the server owner. A pipe with the requested name
        // belonging to a different Windows account cannot impersonate the runtime owner.
        var connection = new OwnerControllerConnection(new NamedPipeClientStream(".", name, PipeDirection.InOut,
            PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly), log, origin);
        try
        {
            using (var attach = CancellationTokenSource.CreateLinkedTokenSource(cancellation))
            {
                attach.CancelAfter(TimeSpan.FromSeconds(10));
                try { await connection.pipe.ConnectAsync(attach.Token); }
                catch (OperationCanceledException) when (!cancellation.IsCancellationRequested && IsBusy(name))
                {
                    throw new OwnerControllerBusyException();
                }
            }
            using var greeting = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            greeting.CancelAfter(TimeSpan.FromSeconds(10));
            var hello = await connection.ReadAsync(greeting.Token);
            bool authenticated = hello.GetProperty("event").GetString() == "controller_auth_required" &&
                hello.GetProperty("version").GetInt32() == 2;
            if (authenticated)
            {
                var attach = grant is null ? new { operation = "attach" } : (object)new { operation = "attach", operateGrant = grant };
                await connection.pipe.WriteAsync(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(attach) + "\n"), greeting.Token);
                hello = await connection.ReadAsync(greeting.Token);
            }
            else if (grant is not null)
                throw new IOException("The owner does not support operate grants.");

            if (hello.GetProperty("event").GetString() == "controller_rejected")
                throw new OwnerControllerAttachmentDeniedException();
            var data = hello.GetProperty("data");
            if (hello.GetProperty("event").GetString() != "controller_attached" ||
                hello.GetProperty("version").GetInt32() != (authenticated ? 2 : 1) ||
                !Guid.TryParseExact(data.GetProperty("sessionId").GetString(), "N", out var sessionId) ||
                !data.GetProperty("javaPid").TryGetInt32(out var pid) || pid <= 0)
                throw new IOException("Invalid runtime owner greeting.");
            if (authenticated)
            {
                if (!data.GetProperty("generation").TryGetInt64(out var generation) || generation <= 0 ||
                    data.GetProperty("permission").GetString() != (grant is null ? "observe" : "operate"))
                    throw new IOException("Invalid runtime owner authorization.");
                connection.Generation = generation;
                connection.Permission = grant is null ? "observe" : "operate";
            }
            connection.SessionId = sessionId.ToString("N");
            connection.JavaPid = pid;
            return connection;
        }
        catch
        {
            connection.Dispose();
            throw;
        }
    }

    internal async Task<JsonElement> RequestAsync(string operation, object? parameters, CancellationToken cancellation)
    {
        await requests.WaitAsync(cancellation);
        try
        {
            cancellation.ThrowIfCancellationRequested();
            if (Volatile.Read(ref closed) != 0) throw new IOException("Controller connection closed.");
            var id = Guid.NewGuid().ToString("N");
            var request = JsonSerializer.Serialize(new { id, operation, parameters = parameters ?? new { } });
            var elapsed = Stopwatch.StartNew();
            string outcome = "unconfirmed";
            string? error = null;
            try
            {
                var reply = notifications is null ? null :
                    new PendingReply(id, new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously));
                Volatile.Write(ref pending, reply);
                await pipe.WriteAsync(Encoding.UTF8.GetBytes(request + "\n"), cancellation);
                var response = reply is null ? await ReadAsync(cancellation) :
                    await reply.Response.Task.WaitAsync(cancellation);
                if (response.GetProperty("id").GetString() != id)
                    throw new IOException("Mismatched controller response.");
                if (response.GetProperty("success").GetBoolean())
                {
                    _ = response.GetProperty("result");
                    outcome = "succeeded";
                }
                else
                {
                    error = SafeErrorCode(response.GetProperty("error").GetProperty("code").GetString());
                    outcome = "rejected";
                }
                return response;
            }
            catch
            {
                // Once any bytes may have been sent, retire the route. Java may still own
                // the operation and a later controller must never inherit its response.
                Dispose();
                throw;
            }
            finally
            {
                Volatile.Write(ref pending, null);
                log.Write("owner_controller_command", new
                {
                    origin, sessionId = SessionId, executionId = id,
                    operation = IsAuditedOperation(operation) ? operation : "unknown",
                    outcome, error, durationMs = elapsed.ElapsedMilliseconds
                }, javaProcessId: JavaPid);
            }
        }
        finally { requests.Release(); }
    }

    internal static bool IsAuditedOperation(string? operation) => operation is
        "get_status" or "get_campaign_info" or "list_maps" or "list_tokens" or "get_tokens_function" or "execute_native_line" or "get_current_map" or
        "create_campaign" or "file_new" or "file_open_preflight" or "file_open" or "file_connect_to_server" or "list_library_references" or "prepare_library" or "register_prepared_library" or
        "list_prepared_libraries" or "runtime_snapshot" or "subscribe_runtime";

    internal static string SafeErrorCode(string? code) => code is
        "runtime_busy" or "permission_denied" or "state_unavailable" or "operation_not_allowed" or "runtime_unavailable" or
        "library_not_authorized" or "library_not_prepared" or "registration_uncertain" or "preparation_failed" or
        "registration_failed" or "invalid_request" or "archive_unavailable" or "archive_malformed" or "archive_not_reviewed" or "archive_read_failed" or "archive_activation_failed" or "archive_datastore_failed" or "campaign_preparation_failed" or "preparation_in_progress" or
        "registration_in_progress" or "native_function_failed" or "native_execution_uncertain" or "native_state_failed" or
        "campaign_replacement_uncertain" or "connection_failed" or "remote_library_failed" ? code : "native_request_rejected";

    internal static JsonElement PublicError(JsonElement error)
    {
        var code = SafeErrorCode(error.GetProperty("code").GetString());
        if (code == "native_function_failed" && error.TryGetProperty("message", out var message) &&
            message.ValueKind == JsonValueKind.String)
            return JsonSerializer.SerializeToElement(new { code, message = message.GetString() });
        if (code == "state_unavailable" && error.TryGetProperty("state", out var state) &&
            state.ValueKind == JsonValueKind.String && state.GetString() is "ApplicationStarting" or "ApplicationFailed" or "ApplicationUnavailable")
            return JsonSerializer.SerializeToElement(new { code, state = state.GetString() });
        if (code == "runtime_busy" && error.TryGetProperty("busy", out var busy) && busy.ValueKind == JsonValueKind.True)
        {
            var id = error.GetProperty("operationId").GetString();
            return JsonSerializer.SerializeToElement(new { code, busy = true,
                operationId = Guid.TryParseExact(id, "N", out _) ? id : null });
        }
        return JsonSerializer.SerializeToElement(new { code });
    }

    private static bool IsBusy(string name) =>
        !WaitNamedPipe($@"\\.\pipe\{name}", 1) && Marshal.GetLastPInvokeError() == 121; // ERROR_SEM_TIMEOUT

    [DllImport("kernel32.dll", EntryPoint = "WaitNamedPipeW", CharSet = CharSet.Unicode, ExactSpelling = true,
        SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool WaitNamedPipe(string name, uint timeout);

    private async Task<JsonElement> ReadAsync(CancellationToken cancellation)
    {
        var line = await reader.ReadLineAsync(cancellation) ?? throw new IOException("Controller connection closed.");
        using var document = JsonDocument.Parse(line);
        return document.RootElement.Clone();
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref closed, 1) == 0) pipe.Dispose();
    }
}

internal sealed class OwnerControllerBusyException() : IOException("runtime_busy");

internal sealed class OwnerControllerAttachmentDeniedException() : IOException("attachment_denied");
