# Independent Headless runtime owner

`MapTool.RuntimeOwner` runs the windowless Java application in a Windows user
session. It reuses the C# child supervisor and the existing Java JSON-lines
dispatcher. It requires no Windows service installation and has no
dependency on a console controller or an MCP transport.

Build with .NET 10. Start the executable with a local pipe name, `--`,
the absolute Java executable path, and the trusted JVM and Java adapter
arguments. Use a fresh owned data directory and the pinned Java
classpath as for the Headless Gradle application mode. With those inputs
provisioned by an owner launcher:

```powershell
dotnet build src/MapTool.RuntimeOwner/MapTool.RuntimeOwner.csproj
& dotnet src/MapTool.RuntimeOwner/bin/Debug/net10.0/MapTool.RuntimeOwner.dll 'maptool-local-runtime' -- $javaExe '-Djava.awt.headless=true' '-Dmaptool.stageOne=true' "-DMAPTOOL_DATADIR=$dataDirectory" '-cp' $classPath net.rptools.maptool.headless.NativeAdapter --mode application
```

Controllers can attach to the pipe while Java starts. The owner prints
the existing `owner_ready` line with the pipe name and Java PID after
Java emits application `ready`. Append `--startup blank-campaign` to
the Java arguments to launch directly into the native Grasslands session.
Headless also supports `--startup campaign-archive --campaign <absolute-path>`
for ordinary native archive startup. The historical hash-restricted
fixture uses the explicit `reviewed-campaign-archive` profile in offline
isolation. In both profiles, controllers can attach before readiness,
and archive failure reports an error without admitting campaign commands.
RuntimeOwner projects the selected profile and Java's activation progress
through the same notification and admission boundary. Failed startup
also reports `owner_startup_failed` with the classified code on owner stdout.

After blank startup, enter `getTokens()` in an attached interactive
`-console <local-pipe-name>` session. The adapter runs the fixed
zero-argument MTScript expression under MapTool's native typed-chat
context. The console prints the returned comma-delimited token IDs or
`(no tokens)` for an empty string.

With an operate session, enter `getTokens(',')`, `[r: getTokens(',')]`,
or `[h: getTokens('json')]`. Use `expr <expression>` to select expression
mode explicitly, and `line <native line>` when a complete line starts
with ordinary text. Java wraps expressions and evaluates both modes with
MapTool's native line parser. The console prints the resulting text
locally. A hidden expression emits no ordinary result text. See
[concurrent profile permissions](#concurrent-profile-permissions) for
the existing operate grant.

In a ready personal GM session, an operate console also accepts `file_new`.
It displays the current campaign identity and always asks `Continue? [y/N]`,
including for a clean default campaign. Enter `y` or `yes` to replace it;
Enter or any other answer cancels without a mutation request. Java checks the
expected campaign identity and native GM/personal-session state, prepares a
native basic campaign, and uses the established live replacement path. The
reply follows client, personal-server, map image and player-loaded settlement.
Services-only and other unqualified modes are rejected. A connection loss
after replacement starts reports `campaign_replacement_uncertain`; inspect
native state before attempting another operation. `create_campaign` retains
its detached-campaign semantics.

The same operate console accepts `file_open "<absolute-path-to-campaign.cmpgn>"`.
Application console commands use snake_case. The prior space-separated File
forms are rejected with usage guidance; native MTScript names are unchanged.
Quoted Windows paths may contain spaces. On a clean campaign the selected
archive is opened directly; when MapTool's native dirty predicate is true,
the console asks `Continue? [y/N]` before any replacement request. Enter or
No cancels. Java rechecks campaign identity and dirty state, then uses native
MapTool archive decoding, embedded library registration and personal-session
replacement without a Headless archive hash gate. The reply confirms native
campaign-file association and recent-file ordering after loaded-player
settlement. A disposable Pathfinder archive with an embedded add-on passed
focused same-GUID reopening, and attached MCP `list_maps` observed the opened
campaign. Services-only and connected File Open remain unqualified. An uncertain native
replacement requires state inspection before another mutation. This command
does not grant archive save, overwrite or backup-file writes.

The operate console also recognizes `file_connect_to_server` with no arguments.
It prompts for username, a masked host-owned password, connection method and,
for Direct, address and port (default 51234). LAN discovery is shown as pending
and does not connect. A dirty personal campaign gets a default-No confirmation
before any connection request. RuntimeOwner forwards one private operation to
the existing Java child and keeps its execution slot until native GM campaign,
map and image settlement. MCP controllers can observe the same connected
session status and read-only campaign operations without credentials or a
second connection. Remote GM settlement now awaits advertised native add-on
acquisition, registration and initialization. An archive or callback failure
reports `remote_library_failed` and keeps campaign operations unavailable.
In an authenticated remote GM session, the existing console native line
operation supports windowless slash-command preprocessing and the native
JavaScript registered-macro bridge with the caller's token and resolver.
The attached MCP catalog and permissions are unchanged. General asynchronous
callbacks, Player authentication and File Disconnect remain unqualified.
HM-06.9 verified that MCP map reads agree with the ordinary launcher after
Pathfinder campaign startup and after interactive Direct remote GM settlement
with a native add-on. Native console property and movement writes were
verified on the disposable server. They used the console's existing operate
permission. An attached observe controller receives no credential material
and gains no mutation permission from the GM session.
Native connection loss
marks application state unavailable; a failed transition after personal
teardown does not claim restoration. The installed dev.4 package is unchanged.

After startup, a fatal Java event-processing failure or transport loss moves
the application to `ApplicationUnavailable`. Console and attached MCP
`get_status` expose the same fixed `failureCode`. `connected` and
`executionReady` are false in this application state, even if the socket
remains open for cleanup. The owner publishes `runtime_state_changed` with
state `unavailable` and rejects further campaign operations with
`state_unavailable`. Status and ordinary shutdown remain available.
An already dispatched native line whose outcome cannot be confirmed when
the session fails returns `native_execution_uncertain`. Ordinary parser
errors remain recoverable.

While startup is pending, `get_status` reads owner-local progress with
`state: ApplicationStarting`. Campaign operations and `runtime_snapshot`
return `state_unavailable` until the Java readiness event. The same
observe and operate permissions apply on either side of that event.
An active notification subscriber can observe `application_startup`
frames and an `ApplicationFailed` terminal state. The owner retains
Java's classified failure code and distinguishes cancellation
(`startup_cancelled`) from premature JVM exit (`unexpected_jvm_exit`).
Before readiness, an owner stop uses Java stdin EOF rather than a
shutdown request. The cancellation frame and JVM exit code are recorded
separately from shutdown acknowledgment in the lifecycle log.
Keep the owner control handle separate from any controller. Send a
`shutdown` line on that handle to stop the runtime. Ctrl+C is the owner
console equivalent. EOF on the owner command handle leaves the owner
running. Losing the owner process closes its writer to Java's private
stdin and invokes the existing Java EOF cleanup path.

## Controller protocol

Connect to the named pipe on the local Windows machine with a duplex client.
The pipe allows the owner's Windows user SID and rejects remote clients at
the operating-system boundary. The name can contain ASCII letters, digits,
underscores and hyphens. Use a name provisioned by the owner. Same-user
processes share the controller trust boundary. The session ID identifies
the connection and carries no authority.

The first line is a `controller_attached` event with version 1, a fresh
`sessionId` and the running `javaPid`. Send one UTF-8 JSON request at a
time and wait for its response.

```json
{"id":"status-1","operation":"get_status","parameters":{}}
```

Replies use the controller's ID and the Java success/result or failure/error
envelope. Java request IDs stay internal to the owner. Available operations
are `get_status`, `create_campaign`, `file_new`, `get_campaign_info`, `list_maps`,
`list_tokens`, `get_current_map`, `list_library_references`, `prepare_library`,
`list_prepared_libraries` and `register_prepared_library`. Java still
checks campaign identity and launcher-supplied library authorization.
Other operations, including `shutdown`, receive `operation_not_allowed`.

Controller EOF releases its session. A submitted Java request keeps its
native ownership. The owner drops the old reply route and records a bounded
completion outcome without logging the request or result. A replacement
controller can connect while the operation is pending. Allowed commands
then receive `runtime_busy` until settlement. The owner never replays an
earlier response. Pipelining can end the controller session.

The default owner still accepts one attached controller. The opt-in
`--concurrent` profile reserves two controller instances and keeps one
shared execution slot. A third attachment is busy.

## Concurrent profile permissions

Start the owner with `<pipe-name> --concurrent -- <absolute-java-path> ...`.
Use the same MCP or interactive console invocation as for a single
controller. Both retain their own connections and receive new session
IDs and generations on reattach. The Windows owner SID and remote-client
rejection continue to apply. The client also checks the local server
owner.

The concurrent profile defaults to **observe**, which enables the
application and campaign queries. **Operate** also enables the existing
campaign creation, authorized archive preparation and prepared library
registration operations. Only Java can validate campaign identity and
authorize the reviewed library. Neither permission includes shutdown.

An owner launcher that retains redirected owner stdin can generate a
fresh 32-byte random value and encode it as 64 hex digits. Send
`grant-operate <hex>` on the private owner input. Wait for
`operate_grant_ready` on owner stdout, then pass that value in
`MAPTOOL_CONTROLLER_OPERATE_GRANT` to one controller process using its
child-only environment. The controller consumes the variable at launch.
The owner accepts a grant only once, within two minutes of provisioning.
Provisioning another grant replaces the pending grant. An invalid or
replayed value fails attachment. Closing a controller drops its
permission, and a new attachment must present a fresh grant for operate.
Use a private launcher handle for provisioning. Do not put the value on a
command line, type it at a terminal prompt, or record it in a log.

The same-account processes remain within the Windows trust boundary.
A controller role is enforced by the pipe protocol. It does not isolate
other processes running under the same Windows account from the
owner process or its launcher. The default single-controller profile
retains its prior permission behavior. The MCP stdio host supports
`--mcp --runtime-owner <local-pipe-name>` as an explicit attachment mode.
Use the same Windows account and elevation for the owner and MCP host.
The interactive console also supports explicit `-console <local-pipe-name>`
attachment and `-status <local-pipe-name>` for a one-shot query. Use
`-hide-console` inside an attached console to detach. The installed
connected-mode defaults remain available.

An attached terminal defaults to concise presentation. `verbose on`,
`verbose off`, and `verbose` change or report only this console's display;
`-console <pipe> --verbose` enables detailed diagnostics from attachment.
Redirected console output keeps its established JSON format unless
`--normal-output` is specified. Native expression values, including JSON
returned by MTScript, are printed unchanged. Lifecycle records still go to
the session's JSONL files, and other controllers receive their usual events.

## Opt-in runtime notifications

With a concurrent owner, add `--runtime-events` to either controller.

```powershell
dotnet run --project src/MapTool.Console -- --mcp --runtime-owner maptool-local-runtime --runtime-events
dotnet run --project src/MapTool.Console -- -console maptool-local-runtime --runtime-events
```

Both observe and operate sessions can subscribe. The console prints
`runtime_event` JSON lines in verbose mode; concise mode displays readiness
and failure notices while suppressing routine operation events. MCP clients that support custom stdio
notifications can listen for `notifications/maptool/runtime`. Command
replies stay with the originating session. Use the `runtime_snapshot`
command or tool at initial attachment and after a gap. If it returns
`runtime_busy`, retry after the active command settles. The opt-in flag
belongs to the controller. The launcher's `--concurrent` selects the
owner profile. See the [wire protocol](../../docs/PROTOCOL.md#runtime-notifications).

See the [integration runner](../../tests/MapTool.NativeSupervisor.Tests/README.md)
and [architecture](../../docs/ARCHITECTURE.md#independent-local-application-owner).
