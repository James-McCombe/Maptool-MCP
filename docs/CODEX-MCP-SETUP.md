# Codex MapTool MCP development setup and operations

This is an operations reference for the existing MapTool 1.18.9 development setup. It records verified repository commands and historical results. Read [AGENTS.md](../AGENTS.md) for authorization and testing rules before using a live server. The [MVP 2H.12 handoff](MVP-2H.12-HANDOFF.md) records the last validation boundary.

## What runs where

The default C# console serves MCP over standard input/output. Its first valid campaign-data tool request starts a Java child. That child connects to MapTool as a GM, owns the native campaign model, and remains connected across requests. Discovery, tool listing and static guide reads do not start Java. The separate `--legacy-protocol` C# mode is documented in the [README](../README.md#legacy-c-capabilities). The MCP path uses the independent native adapter.

The last session confirmed these local inputs. Confirm their presence again after moving to another machine.

| Input | Location or requirement | Status |
| --- | --- | --- |
| C# Release DLL | `src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll` | Locally verified by the next orchestrator |
| Native adapter classes | `artifacts/native-headless/classes` | Locally verified, generated and ignored |
| Native application JAR | Repository-root `MapTool-1.18.9.jar` | Locally verified, excluded from Git |
| Installed dependencies | Other JARs in MapTool 1.18.9 `app` directory | Locally verified, machine-specific |
| Pinned source | MapTool revision `0016acbddd8958a588caa0c8faaee862420251e9`, with `src/main/java` | Build prerequisite, location is machine-specific |
| JDK | Java 21, with `java.exe` and `javac.exe` | Microsoft OpenJDK 21.0.13.1 used historically |
| .NET | .NET 10 SDK, `global.json` feature band 10.0.405 | Repository prerequisite |

The root JAR's pinned SHA-256 is `23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9`. [The Java adapter guide](../src/MapTool.Headless.Java/README.md#windows-prerequisites) records its source and dependency rules. An isolation guard has a specific `21.0.13.1+2-LTS` expectation. Check that guard before changing JDK builds.

## Prerequisites by operation

### Connect with an existing build

Use a verified Release DLL, compiled adapter classes, pinned JAR, installed app
JARs and a Java 21 runtime. Builds with host-owned credential support accept
`MAPTOOL_GM_PASSWORD` at startup or prompt on the first connection request
from an interactive Windows desktop. Without an interactive desktop, supply
the environment credential. Set the working directory to the repository root
or supply `MAPTOOL_REPO`. Confirm the server address, port, campaign and
distinct GM login locally. The pinned upstream checkout and `javac` are needed
to rebuild the adapter.

### Host-owned credential acceptance

The owner accepted the core milestone after observing live validation with the
isolated staged host and compiled demonstration driver. Both the inherited
environment credential and native masked dialog led to GM authentication and
campaign synchronization. The owner observed graceful disconnect, credential
reuse on reconnection and explicit Java adapter replacement, fresh acquisition
after C# host restart, and native dialog cancellation. This evidence applies
to the staged build. Registered deployment and independent Codex attachment
have separate acceptance boundaries.

### Local Streamable HTTP transport

The opt-in launch form is `--mcp-http --listen-port <local-port> --host <MapTool-host> --port <MapTool-port> --username <GM-session-name>`.
The endpoint is `http://127.0.0.1:<local-port>/mcp`. Before launch, provision
`MAPTOOL_MCP_HTTP_TOKEN` locally as 32 random bytes encoded in hexadecimal.
Supply it to the authorized client as a bearer token. Keep it separate from
`MAPTOOL_GM_PASSWORD`, which is reserved for native MapTool authentication.
The endpoint accepts the exact loopback Host and requests without an Origin
header. The token grants trusted GM read access, including hidden data.

The GM launches the executable from an interactive Windows terminal. After
binding the listener, startup requests the native connection. An inherited
`MAPTOOL_GM_PASSWORD` takes precedence, otherwise the GM uses the native masked
dialog. Type `disconnect` to retire Java and `connect` to reconnect with the
retained credential or retry credential acquisition. Type `exit` or press
Ctrl+C to stop the host and clear its credential.

HTTP initialization and discovery are available while the host is connecting.
Use `get_status` to check readiness. HTTP clients share the host's native
connection and cannot start, replace or retire it or invoke mutation tools.
Ending an initialize-era stateful MCP session leaves the Java adapter and
credential in the host for the next authorized session. The existing stdio
workflow retains its launch and EOF behavior.

### Standalone HTTP owner acceptance

The owner accepted the standalone HTTP milestone on the isolated Release
build from the working tree based on `3f1a275`. The staged console DLL SHA-256
was `5460A2BFF8C33B498F0817DEC16BD99EA27D8F8A0CF636570F574E2BAAFADA74`.
The GM independently launched the authenticated loopback host. Codex attached
using a separate bearer-token configuration. `get_status` reported GM role,
a connected and ready session, and completed synchronization. `list_maps`
returned Grasslands.

The first Codex session exited while C# and Java remained running. A second
Codex session attached and repeated both read-only requests successfully. The
host PID `2600`, Java PID `2372`, host session ID
`ad7594c2791e4118ac9863846362189a`, and adapter instance ID
`91480847e50a42e1ab36846ac2ac9cdd` remained unchanged.

The GM then issued `exit` in the host terminal. Java acknowledged shutdown,
disconnected natively, exited with code `0`, and completed all adapter
readers. Cleanup reported `graceful_shutdown` in 637 ms, with neither a
deadline overrun nor a forced fallback.

This UAT covers read-only loopback HTTP with the tested Codex client and
explicit exit from the GM terminal. The separate
[credential acceptance](#host-owned-credential-acceptance) covers both
credential acquisition methods in the staged demo. This HTTP run did not
identify which credential source it used, so direct live inheritance of an
already configured GM password in standalone HTTP is not independently
established by this record. Existing stdio behavior has focused offline
coverage. This run did not revalidate the registered stdio deployment or its
live EOF shutdown, and did not time idle HTTP session expiry.

The pinned SDK treats initialize-era stateful HTTP as a compatibility mode.
Recheck client negotiation and session behavior when upgrading the SDK or
Codex. Access remains local and read-only with one shared attachment token
for trusted GM consumers. Low-severity Win32 prompt diagnostic improvements,
consumer-specific authorization, and
[event subscriptions](ROADMAP.md#following-step-event-driven-capabilities)
remain open.

### Everyday HTTP deployment and client acceptance

The owner accepted the permanent deployment of
`63cecbfe11ce20cce0199793a1087b345e9e88b8` in
`%LOCALAPPDATA%\MapToolMCP\releases\63cecbf`. The user-scoped attachment
token was provisioned without exposing its value. The persistent
`maptool_http` entry points to `http://127.0.0.1:51783/mcp` and references
the token by environment variable name. The existing stdio entry was
disabled and preserved.

The GM launched the host independently. VS Code Codex and ChatGPT desktop
local Codex both returned Grasslands through `list_maps`. Their `get_status`
calls reported GM role, a ready connection, completed synchronization,
host PID `39672`, host session ID `c7c842f3b7a7489c8e567cd5a7622829`, and
the installed build commit. Both attached to that same host without starting
separate MCP processes. The [earlier standalone UAT](#standalone-http-owner-acceptance)
establishes CLI compatibility, detach and reattach, and graceful shutdown.

Use an interactive Windows terminal to start the installed release. Supply
the confirmed native MapTool target and a distinct GM session username:

```powershell
$release = Join-Path $env:LOCALAPPDATA 'MapToolMCP\releases\63cecbf'
$env:MAPTOOL_REPO = $release
$env:MAPTOOL_APP = 'C:\Program Files\Maptool 1.18.9\app'
$mapHost = Read-Host 'MapTool server host'
$mapPort = [int](Read-Host 'MapTool server port')
$gmName = Read-Host 'Distinct MapTool GM session username'
Set-Location -LiteralPath $release
& "$release\host\MapTool.Console.exe" --mcp-http --listen-port 51783 `
    --host $mapHost --port $mapPort --username $gmName --timeout 60
```

Start from a terminal that inherited the configured `MAPTOOL_JAVA_HOME`
and attachment token. The GM password is separate. The host uses an
inherited GM credential or opens its masked dialog. Open a local Codex
session and use `get_status` to check readiness. Type `exit` in the GM
terminal and verify Java exits for normal shutdown. A host restart can reuse
the same token and registration. See the
[launcher acceptance](#standalone-launcher-and-desktop-shortcut-acceptance)
for the client refresh behavior observed after a restart.

To rotate the token, stop the host, replace the user-scoped value with 32
fresh random bytes encoded as 64 hexadecimal characters, and fully restart
the host and clients to inherit it. To revoke it, stop the host, remove the
user value and close processes retaining copies. Removing the user value
alone does not revoke a token held by a running host. Keep values out of
commands, logs, config files and model context.

HTTP remains loopback-only and read-only. The shared bearer token grants
trusted GM reads, including hidden data. The Windows user environment is
readable by software running as that user. Shell environment exclusions
reduce accidental inheritance and do not provide vault protection or
consumer-specific authorization. This registration applies to local Codex
sessions. Regular cloud-hosted ChatGPT conversations cannot reach the
Windows loopback endpoint.

### Standalone launcher and desktop shortcut acceptance

The owner accepted the locally authored
`%LOCALAPPDATA%\MapToolMCP\Start-MapToolMCP.ps1` after static validation
and a successful run in Windows PowerShell 5.1 under the existing
`RemoteSigned` policy. The script was unsigned. No execution policy or
certificate changes were required.

The owner gracefully stopped the previous host and used the desktop shortcut
to start C# host PID `42900` and Java adapter PID `35528`. The native masked
GM password dialog appeared and MapTool connected. The persistent attachment
token and `maptool_http` registration were reused without reprovisioning.

For everyday use, start MapTool, launch the GM host from the desktop
shortcut, and complete GM authentication before opening VS Code and Codex.
Use `maptool_http` to check readiness with `get_status`. To stop the host,
type `exit` in the GM terminal and verify Java exits before relaunching.

After the observed host restart, a new Codex conversation in the still-running
VS Code client could not discover `maptool_http`. Fully restarting VS Code
restored tool discovery, GM readiness and live Grasslands map access. If tools
are missing after a host restart, wait for the host to connect, then fully
restart VS Code and open Codex again. Token rotation is unnecessary for this
recovery. This observation establishes a client refresh limitation in the
tested workflow. Its cause has not been isolated to the MapTool MCP server.

Low-priority operational follow-up: investigate a client-accessible MCP reload
or reconnection operation that refreshes discovery after a host restart
without restarting the editor.

### Structured mutation authorization regression

The owner accepted `63cecbf` after locked restore and a clean Release build
of candidate tree `57eb0f21a2b52e82d2ee41896aaf773ef65e0671`. The full C#
suite passed 552 tests with zero failures or skips, using Eclipse Temurin
21.0.13.1+2 and the existing guarded offline Java callback fixtures.
Both `mismatch` and `partial` passed. After an uncertain mutation, the
host still blocks subsequent writes before dispatch and now returns the
structured `authorization_unavailable` error. This evidence is offline.

### Rebuild the native Java adapter

Use a Java 21 **JDK** with `java` and `javac`, the pinned upstream source checkout, the repository-root JAR, installed MapTool 1.18.9 dependency JARs, PowerShell and Git. Set the three local paths below. Rebuild after relevant Java source, overlay or dependency changes, or when compiled classes are missing or incompatible. The native launcher checks its pinned application JAR.

### Run isolated automated tests

Select the scenario first. Java suites need the rebuild prerequisites because their launchers compile fresh classes. C# tests need the .NET 10 SDK and restored packages. Tests that exercise Java IPC also need the native inputs and the test fixture environment described by their launcher. Campaign rehearsals additionally need the private fixture files. Synthetic hosts create isolated data roots and loopback endpoints. They do not use the owner's live server or its password. See [automated tests](#automated-tests-and-fixtures) for commands and authorization boundaries.

## Build and prepare

Run from the repository root. The three assignments below are placeholders for paths on the current machine. They are **examples**, not known local paths.

```powershell
$javaHome = 'C:\path\to\jdk-21'
$mapToolApp = 'C:\path\to\installed-maptool-app'
$upstreamSource = 'C:\path\to\maptool-upstream-0016acbddd8958a588caa0c8faaee862420251e9'
$native = @{
    JavaHome = $javaHome
    MapToolApp = $mapToolApp
    UpstreamSource = $upstreamSource
}
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Build
dotnet restore .\MapTool.slnx --locked-mode
dotnet build .\MapTool.slnx --configuration Release --no-restore
```

`Invoke-NativeClient.ps1` verifies the root JAR, applies the pinned source overlay into ignored `artifacts/native-headless`, and compiles with Java 21. Its classpath is compiled classes, root JAR, then the installed app's dependency JARs, excluding its own `MapTool.jar`. The ordinary C# launch checks that classes, Java, the root JAR and dependencies exist. It does not compile Java at first request. Build instructions and test-only overlays are in the [adapter README](../src/MapTool.Headless.Java/README.md#build-and-test).

## Environment variables

| Name | Purpose | Required or fallback |
| --- | --- | --- |
| `MAPTOOL_GM_PASSWORD` | GM authentication, inherited by the C# MCP process and its Java child | Required for a connected native session. Never put the value in arguments, files or logs |
| `MAPTOOL_JAVA_HOME` | Java 21 JDK root for C# child launch | Preferred over `JAVA_HOME` |
| `JAVA_HOME` | JDK root fallback | Used when `MAPTOOL_JAVA_HOME` is absent |
| `MAPTOOL_APP` | Installed MapTool 1.18.9 `app` directory | Falls back to `C:\Program Files\Maptool 1.18.9\app`. Verify that directory locally |
| `MAPTOOL_REPO` | Repository root used by the native child | Falls back to process working directory |
| `MAPTOOL_HOST`, `MAPTOOL_PORT`, `MAPTOOL_USERNAME` | StageOne connection defaults | Optional. Explicit connection arguments take precedence |

`MAPTOOL_DATADIR` and `MAPTOOL_LOGDIR` are **Java system properties set by launchers** for an isolated per-session data and log directory. They are not passwords or ordinary shell configuration. `Set-MapToolPassword.ps1` is an interactive masked helper for a human PowerShell session. An agent must use an already inherited `MAPTOOL_GM_PASSWORD` and stop if it is absent. Restarting a desktop app from the authenticated PowerShell was historically needed for inheritance. A variable set in a different PowerShell process does not update an already-running MCP process.

## Deploy and verify a registered MCP build

Follow the deployment rule in [AGENTS.md](../AGENTS.md#mandatory-project-invariants)
before replacing a registered executable. Identify the host from its registered
command and DLL path, then record its PID and the PIDs of its owned Java children.
Coordinate normal host shutdown with the owner. Verify both host and children
have exited and their TCP connections have closed. If shutdown is incomplete,
stop deployment and report the remaining processes and cleanup evidence.
Never overwrite a running or locked DLL.

Build the intended Release artifact after shutdown and validate it according to
[TESTING.md](TESTING.md). For example, from the repository root:

```powershell
git rev-parse HEAD
git status --short
dotnet build tests/MapTool.Protocol.Tests/MapTool.Protocol.Tests.csproj -c Release --no-restore -o artifacts/deployment/release
```

Select the affected tests and run them against this exact output. Record the
source revision, worktree state, configuration, build result and artifact hash.
An embedded commit identifies the checked-out commit at compilation, not
uncommitted source changes. Retain the worktree diff or other source evidence
when validating a dirty build. The SHA-256 identifies the exact compiled DLL.

Once validation passes and the registered process remains stopped, deploy the
validated output. The following example assumes the console's other runtime
dependencies are unchanged and have matching hashes. If dependencies changed,
deploy the corresponding validated runtime files as a set.

```powershell
$source = 'artifacts/deployment/release/MapTool.Console.dll'
$destination = 'src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll'
$expected = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash
Copy-Item -LiteralPath $source -Destination $destination -ErrorAction Stop
if ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash -ne $expected) {
    throw 'Deployed DLL hash does not match the validated artifact.'
}
```

Restart or reload the MCP host normally and inspect `get_status` using the
existing registered connection. Its `runtime` object describes the running C#
assembly and host, independently of the Java connection:

| Field | Meaning |
| --- | --- |
| `version` | SDK application version embedded at build time |
| `buildCommit` | Full embedded Git commit SHA, or null when unavailable |
| `buildConfiguration` | Embedded assembly configuration, such as Release |
| `buildTimestampUtc` | Embedded UTC build timestamp, or null if unavailable |
| `hostProcessId` | Running C# MCP process ID |
| `hostSessionId` | Host identity shared with the lifecycle journal |

Compare these values to the recorded build metadata and the observed process.
The DLL hash check establishes artifact integrity. Runtime metadata establishes
which build is executing. A new host has a new session ID, while adapter
replacement within the same host preserves it. Status also reports runtime
identity while disconnected. For an idle fresh host, an explicitly authorized
`disconnect_maptool` before `get_status` suppresses lazy startup and allows
verification without joining MapTool. A live connection still requires its own
authorization.

The .NET SDK supplies `Version`, `Configuration` and `SourceRevisionId`; the
console embeds these through assembly attributes. The build timestamp defaults
to the UTC clock at compilation. For reproducible builds supply the same
explicit UTC `-p:MapToolBuildTimestampUtc=2026-12-23T00:00:00.0000000Z` along
with identical source, SDK, dependencies and settings. Normal builds include a
changing timestamp. Missing Git metadata is reported as null, never filled from
the runtime checkout. Fixed timestamps must represent an intentional build
input, and should be recorded with the artifact.

## MCP connection lifecycle

The following JSON is the repository's **generic MCP host example**. The endpoint and observer name were also used in a historically verified disposable GM session. It is not a record of the current Codex configuration.

```json
{
  "mcpServers": {
    "maptool": {
      "command": "dotnet",
      "args": [
        "./src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll",
        "--mcp", "--host", "127.0.0.1", "--port", "51234",
        "--username", "mcp-observer", "--timeout", "60"
      ]
    }
  }
}
```

For Codex, use the following `config.toml` **example**. The path reflects the repository location in this development session. Confirm the path and endpoint on the machine running Codex before using it. `env_vars` forwards names from that Codex process's local environment. The password value must already be present there. Codex's [current configuration reference](https://developers.openai.com/codex/config-reference) documents `command`, `args`, `cwd` and `env_vars` for a stdio MCP server.

```toml
[mcp_servers.maptool]
command = "dotnet"
args = [
  "./src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll",
  "--mcp", "--host", "127.0.0.1", "--port", "51234",
  "--username", "mcp-observer", "--timeout", "60"
]
cwd = 'C:\Users\souls\OneDrive\Documents\GitHub\Maptool MCP'
env_vars = ["MAPTOOL_GM_PASSWORD", "MAPTOOL_JAVA_HOME", "JAVA_HOME", "MAPTOOL_APP", "MAPTOOL_REPO"]
```

At the time of the earlier setup attempt, this proposed TOML entry had not yet been registered. The verified subsequent registration is recorded below. Select `MAPTOOL_JAVA_HOME` or its `JAVA_HOME` fallback based on the installed JDK. `MAPTOOL_APP` and `MAPTOOL_REPO` may use their documented defaults when appropriate. Do not add the password as a literal `env` value. Restart Codex after changing its inherited environment so the MCP child receives the intended variables.

Set the MCP process working directory to the repository root and ensure it inherits the environment variables above. Confirm its tool discovery with `tools/list`. A campaign-data request starts Java. Poll `get_status` until `connected=true`, `synchronizing=false` and a campaign is present. Verify the campaign identity, then call `list_maps` and use a returned map ID for `get_encounter` or other queries. The persistent process remains connected for subsequent calls. The [README](../README.md#read-only-mcp-observer-mvp-1a) documents the request sequence and timeout range of 1–600 seconds, default 60. Large campaigns can take longer to transfer.

Closing the MCP host is intended to shut down its Java child through the C# disposal path; end-to-end Codex shutdown remains unverified as described below. The ordinary interactive native console accepts `shutdown`. StageOne accepts a line containing `STOP` on standard input. After any isolated or live session, verify the owned process exits and the TCP connection closes before reporting cleanup. For a disconnected native session, use `connect_maptool` or `reconnect_maptool` on the existing MCP host after verified cleanup. Use `disconnect_maptool` to retire Java without closing C#. Poll `get_status` until `connectionReady=true` and confirm the campaign identity again. A `Faulted` state blocks replacement when cleanup is incomplete. Preserve uncertain write outcomes and inspect authoritative state before proposing any recovery. Avoid reconnect loops.

The live and synthetic identities serve different roles. Confirm the current roster before connecting.

| Role | Historical or example identity | What is established |
| --- | --- | --- |
| Hosting GM on the owner's desktop server | `EPRock` | Verified in earlier disposable sessions on `127.0.0.1:51234`. This is the server's GM client, not the MCP login |
| MCP observer joining that server | `mcp-observer` | Historically verified distinct GM connection and the name in repository examples. It must be free on the current server |
| Other historical GM name | `MCP-GM` | Mentioned in development context. Its current role, connection and equivalence to `EPRock` are **unverified**. Do not substitute it without checking locally |
| Player | `Player` | Historically connected in some trials. Routine GM-only checks do not assume it is present |
| Synthetic host and clients | Generated host with `mvp2e-writer` / `mvp2e-observer` in encounter fixtures | Test-only identities. Their endpoint and disposable campaign are selected by isolated launchers, independently of `EPRock` and `mcp-observer` |

The hosting GM's desktop process is the authoritative live server. An MCP observer joins as an additional GM client. `mcp-observer` is a historically verified observer identity, while `MCP-GM` remains unverified. Historical names and port are not permanent defaults. Current server availability, campaign and observer login require local confirmation, along with the owner GM name and credential inheritance. Live reads and mutations require the distinct authorizations in [AGENTS.md](../AGENTS.md#development-and-validation-requirements).

### Verified Codex connection and generic geometry demonstration

In the subsequent Codex session, the owner confirmed the running endpoint as
`127.0.0.1:51234`, with hosting GM `EPRock` and the separate GM observer
`mcp-observer`. The working Codex registration used the Release console from
 the repository root and forwarded environment variable names (never values):

```toml
[mcp_servers.maptool]
command = "dotnet"
args = ["./src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll", "--mcp", "--host", "127.0.0.1", "--port", "51234", "--username", "mcp-observer", "--timeout", "60"]
cwd = 'C:\Users\souls\OneDrive\Documents\GitHub\Maptool MCP'
env_vars = ["MAPTOOL_GM_PASSWORD", "MAPTOOL_JAVA_HOME", "JAVA_HOME", "MAPTOOL_APP", "MAPTOOL_REPO"]
```

Codex was restarted to load the registration. Environment inheritance is from
the Codex parent process: if `MAPTOOL_GM_PASSWORD` or Java/app/repository
settings change in another shell, restart Codex before reconnecting so the MCP
child inherits them. The first `get_status` returned `state=Connecting`,
`connected=false`. This was a startup state, not a confirmed failure. After a
five-second wait, the next status returned `connected=true`, `role=GM`,
`synchronizing=false`, `gameDataStatus=ready`, and campaign
`pf2eTestCampaign` (`334CA76EFFC4438180C4CD63A08E3DBA`). The Java child was
started by the existing C# MCP process on the first campaign-data request.

The read-only demonstration then called `list_maps`; it returned four maps.
Drann Quays (`F33174B65B1B4562836BE58D7F6509DD`) reported a square 50-pixel
grid and five units per cell. `list_tokens` returned its token and object
inventory. `get_token` and `get_token_footprint` inspected Abandoned Zealot
(`F448B7B22EBA41CBA74445EDEA771C8F`): position `(2700,550)` pixels, cell
`(54,11)`, snapped Medium footprint of 50 by 50 pixels, occupying one cell.

For the requested destination eight cells downward and one right, the derived
pixel position was `(2750,950)`, cell `(55,19)`. `check_movement_segment` in
`sweep` mode reported `status=available`, `blocked=true`, an MBL contact with
`blocksMovement=true`, and a `WALL_VBL` contact with `blocksMovement=false`.
The result reported `vblBlocksMovement=false`. Thus the observed blocking
contact was MBL; the WALL_VBL contact was reported but did not block movement
under the reported policy. This is a segment geometry result, not a general
movement legality guarantee.

`preview_movement_path` returned `status=success`, start `(54,11)`, destination
`(55,19)`, `stepCount=8`, distance `40` map units, and metric `ONE_TWO_ONE`.
The returned cells were:

```text
(54,11) -> (54,12) -> (54,13) -> (54,14) -> (54,15)
         -> (54,16) -> (54,17) -> (54,18) -> (55,19)
```

The direct sweep was blocked by MBL, while native pathfinding returned the
eight-step route around it. This demonstrates the existing generic MapTool
geometry/path preview against actual campaign geometry; no token was moved,
initiative advanced, macro executed, or campaign state modified.

### Graceful shutdown and operational status

**Source-verified Codex MCP lifecycle.** Termination of the registered Codex MCP
stdio transport is intended to cancel the host session and retire the adapter.
`NativeMcpServer.RunCoreAsync` in `src/MapTool.Console/NativeMcpServer.cs`
observes the transport completion, cancels the session and awaits
`McpConnections.CloseAsync` in its `finally` block. `NativeMcpConnections.cs`
serializes connection retirement and replacement; C# owns the Java child.
Normal Codex application exit has been owner-exercised, but the active host
entering this disposal path has not been observed live.

`NativeAdapterProcess.DisposeAsync()` in
`src/MapTool.Console/NativeAdapterProcess.cs` sends the private Java IPC
`shutdown` request when the child is ready and its output reader is active.
Java returns an acknowledgment (`accepted=true`, correlated by C# as
`success=true`), clears session chat and signals the adapter stop latch. In
`src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeAdapter.java`,
shutdown enters the adapter cleanup path: it closes native helper resources,
drains pending preview and asset verification cleanup, closes the native
MapTool client, then emits `disconnected` with the transport-alive state. A
clean native disconnect is expected to report `transportAlive=false`; the
observer should depart from the hosting GM's roster and its TCP connection
should close.

C# `ShutdownAsync()` awaits Java process exit, stdout reader completion and
event delivery, then checks for exit code zero. `DisposeAsync()` applies a
ten-second cancellation deadline to the shutdown request and process wait. If
the shutdown path fails or exceeds that deadline, it kills the owned process
tree and waits for process exit. This is a fallback, not normal graceful
shutdown. The implementation then awaits reader/diagnostic cleanup. Verify
owned C# and Java process exits and TCP disconnection before reporting cleanup.

**Other source-verified mechanisms (different session types, not public MCP
tools):**

- The interactive C# console accepts `shutdown` or standard-input EOF. Its
  disposal path calls `NativeAdapterProcess.ShutdownAsync()` when ready; see
  `src/MapTool.Console/NativeConsole.cs` and
  `src/MapTool.Console/NativeAdapterProcess.cs`.
- StageOne accepts `STOP` on stdin. Its cancellation/finally path closes the
  native client and reports `DISCONNECTED`; see
  `src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/StageOne.java`
  and the “Bounded StageOne observation” section of
  `src/MapTool.Headless.Java/README.md`.
- The isolated encounter harness uses its private `stop` control, then closes
  the MCP client input pipe and awaits server completion. See
  `tests/MapTool.IsolatedEncounter/Program.cs`.

**Historically exercised lifecycle tests.**
`tests/MapTool.Protocol.Tests/NativeMcpServerTests.cs` covers MCP session
completion/disposal and verifies that the fixture adapter receives shutdown
and exits, including the relevant pipe/EOF paths. The isolated encounter
scenario in `tests/MapTool.IsolatedEncounter/Program.cs` records the adapter
PID, disposes the MCP client, closes its input pipe, awaits server completion
and checks child exit. These are fixture tests, not a live Codex shutdown
observation. `src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/LifecycleTests.java`
also exercises StageOne cancellation and checks its disconnected output and
exit status.

**TCP cleanup verification.** The isolated PF2E passive supervisor's
`Get-IsolatedPairTcpRows` and `Assert-IsolatedPairTcpState` functions in
`src/MapTool.Headless.Java/Invoke-IsolatedPf2ePassive.ps1` correlate socket
rows to the host/client PIDs and expected endpoint states. Its client departure
sequence checks the departed state after process exit; it then checks final
host shutdown. This is isolated harness evidence and the method to use for
owned process/endpoint verification in that harness, not proof that a live
Codex MCP session was closed.

**Previously observed live behaviour.** During the live demonstration session,
no shutdown/disconnect operation appeared in the MCP tool list. Process
identity and TCP cleanup could not be inspected in that session, and no forced
termination occurred. Therefore live graceful shutdown was not demonstrated.
Source code does establish an MCP disposal path.

**Later live lifecycle acceptance.** Phase A passed: conversation changes
retained the original host, adapter and TCP connection; explicit disconnect
reported `graceful_shutdown`, and a new adapter authenticated and synchronized
under the same host. Phase B passed: unexpected MapTool shutdown produced
`native_connection_lost` and `shutdown_unacknowledged`, followed by verified
Java exit, TCP closure and explicit reconnection with fresh synchronization.
Phase C twice verified disappearance of the original C# and Java processes
and closure of their TCP connection after normal Codex exit. The second attempt
used the deployed durable journal build and retained only startup records.
Graceful active-host shutdown remains inconclusive: request, acknowledgment,
reader completion, exit codes and fallback status were not established.
Runtime build identity subsequently passed focused offline validation and P0
deployment verification from published source. All three changed runtime files
matched their validated SHA-256 hashes, the running `get_status.runtime`
returned the expected embedded commit, Release configuration and UTC timestamp,
and the consumer authenticated as GM and successfully inspected the synchronized
campaign's maps and tokens. The first status was returned during initial native
startup; the settled disconnected identity check retained offline evidence
because the live pre-connection disconnect was denied by automatic review.
Graceful active-host shutdown remains inconclusive independently of P0.

For a compact description of distinct operational authorizations and future
GM-facing proposals, see [human interaction and administration](FIELD-GUIDE-ADMINISTRATION.md).

### Durable lifecycle evidence

Each C# MCP host writes a sanitized JSONL journal under
`artifacts/native-headless/lifecycle/`, named `mcp-<host PID>-<host session ID>.jsonl`.
The host session ID stays fixed across Java replacements. Each adapter has a
unique `adapterInstanceId` and a `javaProcessId`. Host records have null adapter
fields. Each record includes `component`, UTC `timestamp`, `event`,
`hostSessionId`, `hostProcessId`, adapter identifiers and `details`. The
`adapter_cleanup_complete` details include elapsed milliseconds, exit code,
shutdown request and acknowledgment flags, native disconnection, deadline,
fallback and final outcome. Existing stderr records are forwarded after the
local write and flush. The journal is local and excluded from Git.

To inspect the latest journal from the repository root:

```powershell
$latest = Get-ChildItem artifacts/native-headless/lifecycle/mcp-*.jsonl -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
Get-Content -LiteralPath $latest.FullName | ForEach-Object { $_ | ConvertFrom-Json } |
    Format-Table timestamp,event,hostProcessId,javaProcessId,adapterInstanceId
Get-Content -LiteralPath $latest.FullName | ForEach-Object { $_ | ConvertFrom-Json } |
    Where-Object event -eq adapter_cleanup_complete | ConvertTo-Json -Depth 6
```

After a Codex restart, a newer discovery-only journal may exist. Select the
journal matching the original host PID and session ID instead of relying solely
on modification time. Match the adapter ID and Java PID across startup, shutdown
request, acknowledgment, native disconnect, process exit and reader completion.
`graceful_shutdown` requires acknowledgment, native disconnection, zero child
exit code and successful reader completion. Other cleanup classifications retain
their existing meanings. A host disposal completion record indicates that the
host returned from connection retirement. Check the adapter outcome and owned
process/TCP state independently. A missing final record, partial JSONL line or
missing journal is inconclusive. The logger bounds each local write and stderr forwarding wait to one second.
A stalled destination is disabled for that host. A stalled stderr pipe does
not disable local persistence. Storage failures cannot prevent cleanup. This mechanism does not provide an
external observation of the C# process exit code.

## Automated tests and fixtures

The C# test project is `tests/MapTool.Protocol.Tests`; integration drivers also live under `tests/MapTool.IsolatedEncounter`. Reuse existing valid build outputs when relevant source and dependencies are unchanged. Restore or build when outputs are missing, stale or invalidated by relevant changes. For a focused C# test, use `dotnet test .\tests\MapTool.Protocol.Tests\MapTool.Protocol.Tests.csproj --configuration Release --no-restore --filter '<test filter>'` with a filter selected from the project. The complete solution command is:

```powershell
dotnet test .\MapTool.slnx --configuration Release --no-build --no-restore
```

The Java launcher's `-Action` values include `TestSemantic`, `TestDatastore`, `TestControlled`, `TestHarness`, `TestLauncher`, `TestMutationSafety`, `TestInitiativeAdvance`, `TestTokenMovement`, `TestGameplay`, `TestPathfinding` and integrated `Test`. Select a focused action after a relevant change. For example:

```powershell
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestGameplay
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Test
```

`TestGameplay` includes Java callback fixtures and four cross-language MCP checks. The integrated `Test` action covers the Java scenarios. It does not replace the full .NET solution test. See [Java test descriptions](../src/MapTool.Headless.Java/README.md#build-and-test).

For generated campaigns, `Test-IsolatedCampaign.ps1 @native` runs synthetic checks. `Test-IsolatedEncounter.ps1 @native` selects the default offline profile. Add **one** of `-Chase`, `-Framework`, `-Combined`, `-Linked` or `-Restricted` to select a specific profile. `-HostValidation` runs the selected scenario against an isolated synthetic loopback host when separately authorized. The restricted profile exercises individual test grants and two rounds through a persistent MCP connection. The generated host has independent expected effects. A fresh observer compares settled state. See [restricted pursuit](NATIVE-MUTATION-ASSESSMENT.md#restricted-synthetic-pursuit-mvp-2h12-r2-and-r3).

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedCampaign.ps1 @native
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native -Restricted
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native -Restricted -HostValidation
```

The supplied `TestCampaign.cmpgn` and `pf2eTestCampaign.cmpgn` are private local fixtures, excluded from Git. Their presence and exact location need local confirmation. `Invoke-IsolatedCampaign.ps1 @native -CampaignName pf2eTestCampaign.cmpgn` defaults to static `Preflight` on a disposable copy. `-Action Host` starts the isolated host and runs campaign code, so it has a distinct approval boundary. `Invoke-IsolatedRehearsal.ps1 @native -CompareHostCopy pf2eTestCampaign.cmpgn` compares native copy behavior offline. These operations do not save the source campaign. The [isolation guide](../src/MapTool.Headless.Java/README.md#isolated-native-host-rehearsal-6c2) explains fog-history and host-copy limitations.

The offline PF2E pursuit rehearsal reads the pinned disposable campaign without a connected PF2E client. The packed and DTO forms are separate commands. Both were historically verified to exit 0. The adaptive resource-order command performs a native producer and two fresh offline consumer comparisons, with `offlineQualified` distinct from connected eligibility.

```powershell
.\src\MapTool.Headless.Java\Invoke-IsolatedRehearsal.ps1 @native -PursuitProfile -PursuitGameplay
.\src\MapTool.Headless.Java\Invoke-IsolatedRehearsal.ps1 @native -PursuitProfile -PursuitGameplay -CampaignDtoRoundTrip
.\src\MapTool.Headless.Java\Invoke-PursuitFrameEligibility.ps1 @native -AdaptiveResourceOrder
```

Connected isolated PF2E profiles such as `Invoke-IsolatedPf2ePassive.ps1` and `Invoke-IsolatedPf2eOrdinary.ps1` have separate gates. Consult the [native adapter guide](../src/MapTool.Headless.Java/README.md#isolated-pf2e-passive-observer-6c3ab) and the owner authorization before using them. Never infer permission from the presence of a script.

## Selecting and assessing tests

Use focused C# tests for MCP contract, serialization or authorization changes. Use a focused Java action for a native subsystem change. Use offline encounter profiles for fixture, callback or pursuit logic. Use `-HostValidation` when TCP synchronization, persistent connection or hosted state is affected and the owner has authorized isolated hosting. Reserve integrated Java and full solution suites for shared infrastructure, uncertain impact or milestone gates, as described in [AGENTS.md](../AGENTS.md#development-and-validation-requirements) and [TESTING.md](TESTING.md#choose-validation-by-change). Reuse existing passing evidence when relevant source and environment are unchanged. Record failures before deciding whether a rerun would resolve a specific uncertainty.

The last [MVP 2H.12 handoff](MVP-2H.12-HANDOFF.md) records a Release build with zero errors or warnings, 503 passing .NET tests, passing native Java tests, both passing offline PF2E rehearsals, and a passing restricted synthetic two-round pursuit. Six other hosted profiles passed. A separate Gameplay regression was **inconclusive** because a TCP guard saw an additional entry before writer admission. The cause is unknown and there were zero campaign writes. Datastore, Callback and Ordinary were not started in that regression pass. Connected PF2E pursuit and stock-host verification remain open. Earlier milestone results in [CHANGELOG.md](../CHANGELOG.md) are historical and may reflect earlier source.

## Cleanup and common failures

Launchers place compiled classes, private process data, logs and disposable stages under ignored `artifacts/` or fresh temporary roots. The host scripts supervise child processes and verify cleanup where documented. Check the script result, owned process exit and TCP closure before claiming success. Keep private campaign data, credential material and run artifacts out of Git. The sanitized handoff evidence is in `artifacts/mvp-2h12-handoff-20261223T1714Z/run-summary.log` only on the original development machine. It is absent from a fresh checkout.

| Symptom | First check |
| --- | --- |
| Native launch reports missing adapter | Build with `Invoke-NativeClient.ps1 @native -Action Build`, then confirm Java, classes, JAR and app dependency paths |
| MCP discovers tools but cannot read campaign | Confirm the MapTool server, inherited `MAPTOOL_GM_PASSWORD`, endpoint, distinct username and synchronization status |
| Password works in PowerShell but not MCP | Confirm the MCP process was started from that environment. Restart the MCP process after restoring inheritance |
| Slow initial connection | Check campaign/library transfer and the documented `--timeout` range before changing limits |
| A PowerShell launch is blocked by policy | Use the supported shell and existing local execution policy. Do not weaken security configuration as a test workaround |
| Unexpected TCP state or uncertain operation | Preserve the exact stage, exit code, sanitized diagnostics and authoritative state. Stop further writes pending review |
| Isolated process leaves an endpoint or TCP pair | Verify the owned process and connection state before another hosted run. Avoid manual removal until its origin is known |

`9e1e984ef553bb39342e5ba5c45bf621b9fd8427` published the MVP 2H.12 implementation. The subsequent documentation governance publication is `5ff248572e9fb02a596f18727a87fb0e9a926893`, a historical governance checkpoint. This document is an operations reference, not evidence of a new run.
