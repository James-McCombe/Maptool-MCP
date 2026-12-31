# Console close acceptance and concurrent controller design

Increment 20A.6 proposed this design. Increment 20A.7 implements the
opt-in two-session command and authorization slice. Increment 20A.8
adds opt-in notifications, per-session gaps and snapshot recovery for
the concurrent profile. The default profile still accepts one controller.
See the [notification contract](PROTOCOL.md#runtime-notifications).

## Before the concurrent profile

[The attached console](../src/MapTool.Console/NativeConsoleOwner.cs) owns
only its controller pipe. Its managed cancellation hook handles Ctrl+C
and its exit path disposes that pipe. The [shared command loop](../src/MapTool.Console/NativeConsole.cs)
treats EOF, `detach` and in-session `-hide-console` as local exit in owner
mode. The terminal host creates and owns the window. The attached console
does not register a Windows Close handler or redirect the Close button to
the hide command. Windows console close normally delivers
[`CTRL_CLOSE_EVENT`](https://learn.microsoft.com/windows/console/ctrl-close-signal).
The expected fallback when the controller process exits is operating-system
pipe closure, even if managed detach logging never runs. The actual owner
`controller_detached` record is the relevant evidence.

Increment 20A.5 observed a visible popup, hide-and-detach, no-window status
and abrupt controller process loss. The automated Close message was sent
and the process did not exit. Those observations establish neither
terminal Close-button behavior nor a special hide mapping.

[RuntimeOwner](../src/MapTool.RuntimeOwner/Program.cs) retains the Java
process and its private streams. It receives shutdown only from its own
control handle or owner-console cancellation. Loss of that owner process
closes Java's owned stdin and leaves the existing Java EOF cleanup in
effect. Losing an ordinary console or MCP controller closes only the
controller pipe. Desktop MapTool's application frame closes the
application and ultimately exits the JVM. A remote-session disconnect
is a separate desktop action. The separate RuntimeOwner provides that
distinction for the headless application and its operator windows.

[The local named pipe](../src/MapTool.RuntimeOwner/LocalControllerPipe.cs)
is same-user, remote-rejecting, duplex and limited to a single instance.
[ControllerSessions](../src/MapTool.RuntimeOwner/ControllerSessions.cs)
reserves the instance across attachments and assigns a fresh session ID
each time. Its global outstanding task remains active after detach.
A new controller can get `runtime_busy` until that task settles. The
session's write route is discarded and no previous response is replayed.
The [MCP transport](../src/MapTool.Console/NativeMcpOwner.cs) and attached
console already use [the same pipe client](../src/MapTool.Console/OwnerControllerConnection.cs).
That client serializes requests and correlates replies. The owner holds
another request correlation layer in the [Java supervisor](../src/MapTool.Console/NativeAdapterProcess.cs).
The supervisor already demultiplexes native events from replies, but the
application owner does not currently publish that event stream to
controllers. The console's opt-in MCP activity projection reads a
selected local lifecycle file.

## Verified manual close

The operator clicked the Close button on fixture console PID `27168`
during the 20A.6 guarded handoff. The harness observed the visible
console process exit without sending a close message or taking the
automated fallback. RuntimeOwner logged detach for session
`1ba2bc73199e4f69b6ebd4ef5f832013`. A fresh production console
session verified `ApplicationReady`, Java PID `49608` and campaign
`257E37341B7045758E6C3BDC69368E0E`. The subsequent MCP session verified
the same campaign, map and registered library. One Java process was
started. Owner shutdown exited Java with code 0, released native
resources and removed the disposable fixture. Evidence is retained in
`artifacts/i20a6-manual-attempt/`.

## Implemented in Increment 20A.7

- RuntimeOwner reserves both local pipe instances before reporting ready
  and recycles each independently. The existing SID restriction and
  remote rejection flags apply to both instances.
- The private owner input provisions a single pending operate grant. A
  valid claim consumes it, and a pending grant expires after two minutes.
  Attachment without a grant uses observe. Permission and generation
  are bound to the accepted route.
- An atomic owner gate covers command admission and private shutdown.
  One Java reply future holds the slot through settlement even if its
  controller detaches. The originating session handles its own reply.
  The owner records a coarse detached outcome without the private result.
- Version 2 describes concurrent attachments. The existing clients can
  still attach with the default version 1 path. See the
  [owner grant procedure](../src/MapTool.RuntimeOwner/README.md#concurrent-profile-permissions).

## Session and event design

### Admission and transport

Reserve exactly two protected pipe instances before announcing readiness
and recycle each instance independently. Only the first creation uses
the first-instance flag. Keep Windows same-user access and remote-client
rejection. Check every instance before publishing the endpoint and fail
closed if any required reservation or replacement fails. Windows generic
pipe write also grants pipe-instance creation because
[`FILE_APPEND_DATA` and `FILE_CREATE_PIPE_INSTANCE` share a bit](https://learn.microsoft.com/windows/win32/ipc/named-pipe-security-and-access-rights).
Do not raise the instance limit and leave an unreserved slot. Review the
same-user pipe creation and server identity assumptions before implementing
the accept loop.

Accept each transport in its own session loop. Reuse the existing command
validation, Java adapter, and client framing. Each session gets one
bounded input reader and a serialized output path. Bound frame size,
handshake duration and output drain. Exceeding a session limit closes
that session. A third attachment stays busy. One controller may still
send only one request at a time. Java's existing execution and model
ownership stay in place.

### Session identity and authorization

| Item | Rule |
|---|---|
| Windows user and endpoint | The owner SID is the transport principal and the initial trust boundary. Keep the client's local server and same-user validation. A session ID and a claimed console or MCP label grant no authority. |
| Controller identity | An owner-issued controller grant identifies the allowed capability set. Start with one observe grant and one operate grant. An attach validates the grant bound to this owner instance. A client-supplied origin label can aid diagnostics only. |
| Session generation | Mint a fresh session ID after authentication. Bind immutable scopes, subscription selection and a private output route to the accepted handle. Reattach requires a fresh session. In the authorized profile, the owner must allow a replacement use of the grant or issue a fresh attach credential. |
| Permission check | Authorize the command and target against the bound scope before attempting native admission. Observe can query permitted campaign state. Operate can submit the existing explicitly enabled application operations. Java still enforces campaign identity, reviewed library authorization and native ownership. |
| Owner authority | The private owner control handle remains the only application shutdown route. Sessions cannot disconnect peers, edit grants, request application shutdown, or access the owner input or Java stdin through the protocol. |
| Request correlation | The client request ID belongs to its own session generation. Use a separate owner execution ID and retain the Java adapter's independent request ID. Identical client IDs in two sessions are valid. Repeated IDs within an outstanding session request are rejected. Only the originating session can receive the response. |
| Explicit revocation | EOF, transport failure or owner revocation closes that route and drops subscriptions and pending delivery. Once native dispatch commits, the command remains Java-owned. Revoking one session does not affect a different session or cancel its work. |

The concurrent profile uses an expiring, owner-issued attachment grant
provisioned through a private launcher handle. It uses no command-line
secret, echoed input, diagnostic copy or disk persistence. Requests
requiring operate permission are refused on an observe session. Same-account clients that can inspect peer process
memory or read its files share the OS trust boundary. Session authorization
protects the protocol. Strong isolation from arbitrary same-user processes
would need stronger Windows identity or process isolation and a separate
decision.

### One native execution slot

1. Read and validate a complete frame, then check the session grant,
   generation and owner admission state.
2. Atomically reserve one owner-wide slot using a small gate and record
   the session and execution ID before dispatch. If it is occupied,
   respond immediately with `runtime_busy`. The first valid reservation
   wins. Keep no application command queue in this slice.
3. Commit dispatch through the existing Java request path. Before commit,
   revocation can release the reservation. After commit, a disconnect or
   client timeout cuts off delivery only. Preserve the slot until native
   completion or confirmed runtime loss. A request that may have been sent
   remains unconfirmed until reconciliation. Never replay a mutation.
4. Once the native operation settles, release the slot independently of
   any controller write. Deliver the response only to the original live
   generation. A stalled writer must not hold the execution slot.
5. Owner shutdown closes admission atomically against dispatch. Run the
   existing private shutdown path and Java drain even when the ordinary
   slot is occupied. A controller cannot keep the process alive by
   withholding reads. Keep the existing deadline and supervisor fallback
   behavior.

Busy responses are preferable to a queue while the system lacks
cancellation and revalidation semantics for stale commands. In particular,
queued campaign or library changes could apply after a controller loses
interest or its authorization. Callers can retry read queries explicitly
after settlement. They should reconcile uncertain writes before deciding
whether to issue another command.

### Event classes and delivery

| Class | Audience | Minimum payload and behavior |
|---|---|---|
| Command response | Originating live generation only | Existing success or safe error envelope, with that client's ID. Never fan out or replay results. |
| Runtime state hints | Authorized subscribers | Compact readiness, campaign-change and library-change hints. Use real native events or confirmed owner results. Preparation and callback progress are included only where the native path reports them. Fetch authoritative details with existing queries. |
| Optional monitoring | Explicit monitor scope | Operation category, opaque execution ID, phase or outcome and duration. No command arguments, response bodies, script text, credentials or raw native error strings. Use a coarse event for other controllers' work, without their private result or request ID. |
| Owner lifecycle | Private control and owner diagnostics | Process start, exit code, drain deadline and process-tree termination metadata. An optional controller-facing stopping hint can use a fixed code. It carries neither shutdown authority nor raw diagnostics. |

Keep one owner-lifetime native event tap. The tap enqueues small safe
hints without waiting on a controller. Use independent, bounded
per-session delivery buffers and serialize frames on each connection.
If a subscriber falls behind, drop the oldest queued hints and signal
the missed range. A fresh snapshot reestablishes current state. If a reliable response cannot be
delivered within the session's output policy, close that route and treat
delivery as unconfirmed. A subscriber cannot consume another subscriber's
history or slow native reply processing. Disconnect removes only its
subscription and output buffer. Keep the existing local MCP activity
file as an operator diagnostic, not as a controller event stream.

Give subscribable events an owner runtime epoch and monotonically
increasing sequence. Advertise event capability explicitly so existing
request/reply-only clients never see unsolicited frames. A reconnecting
controller first obtains fresh readiness, campaign and library state
using existing authorized queries. If events are enabled, establish the
subscription and snapshot boundary explicitly. Buffer hints during
snapshot reads or refresh on a sequence change. The first slice needs
no durable replay log or general event broker.

## Original implementation and qualification plan

1. Finish the [manual Close-button acceptance](../tests/MapTool.NativeSupervisor.Tests/README.md#manual-close-button-acceptance)
   and confirm recovery into the same runtime before changing admission.
2. Agree on owner-issued grant provisioning, the initial observe and
   operate capability sets, and the limited event payload. Preserve the
   current single-controller profile by default during rollout.
3. Prototype two protected pipe reservations and two isolated session
   loops over one owner-wide execution slot. Preserve the current Java
   protocol and shutdown coordinator. Qualify ACLs, remote rejection,
   ownership of all instances, and cleanup on partial setup failure.
4. Qualify request/reply isolation and independent detach before enabling
   opt-in event hints. Add the minimal fan-out and visibility filtering
   only after that boundary passes.

| Test | Evidence required |
|---|---|
| Manual console Close, hide and ordinary detach | Distinct controller generations, owner detach record for each, same Java PID and campaign identity after `-console`, owner-only graceful exit and no orphan. Record the actual manual click separately from an automated close message or process kill. |
| Two simultaneous actual controllers | Production MCP and console attach concurrently to the same owner, receive distinct session IDs and observe the same application and campaign. Third attachment is busy. |
| Authorization | Exercise observe and operate capabilities, missing or expired grants, cross-session revocation attempts, forged origin, controller shutdown denial, and owner shutdown. Recheck same-user access and remote rejection. |
| Serialization and outcome uncertainty | Hold the existing guarded native library operation. Admit only one command, return busy to the other controller, and verify no automatic execution after the held command settles. Test both pre-dispatch detach and post-dispatch detach. |
| Response isolation | Reuse a client request ID across sessions. Disconnect A mid-command and reconnect as A2 while B stays connected. A2 and B must not receive A's late response. B's next query must still work. |
| Events and privacy | Subscribe both, opt one out, disconnect one and stall another. Verify independent delivery, safe hint contents, bounded backlog or gap recovery, and available current-state queries after reattach. Run credentials and payload canaries through logs and both subscriber paths. |
| Lifecycle | Stop the owner with a pending command, verify admission closure, Java's existing drain and forced-termination metadata where applicable. Confirm process and temporary-fixture cleanup. |

Reuse the 20A.3 abrupt disconnect, 20A.4 MCP crash/reconnect and 20A.5
sequential handoff results as baselines. Run the guarded Java suites only
as relevant to changed boundaries and keep the known connected-tool
catalog failures separate. The simultaneous-session command and authorization tests ran in
20A.7. The event-delivery cases are deferred until a subscription
implementation is accepted.
