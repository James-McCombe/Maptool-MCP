# Native MapTool GM client

The ordinary C# console launches the persistent Java `NativeAdapter`. The
bounded `StageOne` proof remains available through the native launcher. Both
use the unmodified root `MapTool-1.18.9.jar` with the pinned source overlay
ahead of it. The MVP 2H.8 patch touches 41 upstream Java source
files (38 at Increment 6A, 36 at H1 and 34 at Increment 5). The launcher
verifies SHA-256
`23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9`
before compilation. It assumes the supplied source tree is at the specified
revision and checks patch application, while the C# launcher checks that the
classes directory, Java executable, JAR and dependency directory exist. It does
not recompile or rehash the JAR. Preserve the source pin and original JAR.
The restricted probe actions additionally verify a digest of the normalized
UTF-8 upstream source inputs in patch order and compile into fresh build
directories.

## Windows prerequisites

- Java 21 JDK, including java and javac. Microsoft OpenJDK 21.0.13.1 was
  used in the earlier validation.
- Supply the application JAR locally as `MapTool-1.18.9.jar` in the repository
  root. Use a copy of an installed `MapTool.jar` only if its SHA-256 matches
  the pin above. Keep the other dependency JARs in the installed MapTool
  1.18.9 `app` directory. The launcher does not verify the dependency JARs.
- Use a clean checkout or extracted source tree from [MapTool revision
  `0016acbddd8958a588caa0c8faaee862420251e9`](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9).
  Set `$upstreamSource` to the directory containing `src/main/java`.
- PowerShell and Git. The masked password helper uses PowerShell 7.
- For the persistent C# console, also follow the [.NET SDK prerequisites](../../README.md#prerequisites).

## Build and test

From the repository root, set the paths to the available JDK, installed
application dependencies and pinned source checkout.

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
# Offline focused Increment 5 suite (11 processes):
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestSemantic
# Offline focused H1 datastore suite (12 processes):
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestDatastore
# Offline focused Increment 6A controlled scenario supervisor
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestControlled
# Offline focused Increment 6B.1 connected-client harness
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestHarness
# Offline focused Increment 6B.2A exporter and restricted launcher tests
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestLauncher
# Offline focused MVP 2B mutation safeguards
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestMutationSafety
# Offline focused MVP 2C native initiative advancement
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestInitiativeAdvance
# Offline focused MVP 2D native token movement
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestTokenMovement
# Offline MVP 2H gameplay fixtures and cross-language MCP checks
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestGameplay
# Integrated Java suite, including the offline gameplay fixtures
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Test
```

`TestGameplay` takes no client arguments. It runs the [synthetic callback
proofs](../../docs/NATIVE-MUTATION-ASSESSMENT.md#offline-synthetic-gameplay-evidence-mvp-2h)
with isolated preferences and the Java 21 offline network guard. It then
runs four C# MCP checks against a synthetic Java process over stdio.
These require the [.NET SDK](../../README.md#prerequisites) and previously
restored test dependencies. The launcher uses `dotnet test --no-restore`.
The integrated Java `Test` action includes the Java cases only. A standalone
.NET run without the fixture reports the four cross-language rows and three
isolated approval rows as skipped. The four vanilla rows cover preview and
execution for movement and initiative. The isolated cases cover the full
sequence, conflicting readback and a partial write.
The synthetic movement frame-query case checks that the native
`isFrameVisible` rejection blocks callback readiness even when native veto
polling returns no veto. It also verifies the local parser error and
unchanged model and outbound publication state.
No server, campaign file or credentials are needed.

The offline tests use native model, transport and socket-free registration
fixtures, including a simulated connection lifecycle. They require no live
campaign. Each action recompiles the overlay and adapter. A nonzero javac
exit stops that invocation before any JVM test runs.
The integrated suite includes `StageOneTests creature` and `StageOneTests
activity` scenarios for token inspection and encounter activity queries.
The 12 registration lifecycle scenarios include `timeout-return` (timeout
during an MTScript callback), `timeout-finish` (native completion queued
ahead of timeout invalidation), the bounded child-process timeout case
and the deliberate rejected outbound `execFunction`. The `TestControlled`
supervisor runs separate scenario children and result-checking probes,
with separate logs and process deadlines. See
[historical validation](../../CHANGELOG.md#native-runtime-increment-5--semantic-and-presentation-adapters).
`TestHarness` uses separate, supervised JVMs with an in-memory scripted
connection to exercise the native handshake, model synchronization and a
fixed ordinary-init synthetic library. Its observer and runner snapshots
compare synchronized native campaign and datastore data from repeated
synthetic inputs. It tests no real TCP connection or server persistence.
The integrated `Test` action includes this harness as one top-level process.
See [Increment 6B.1](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#offline-connected-client-harness-increment-6b1).
`TestLauncher` exercises the exporter and restricted launcher in two offline
top-level JVM processes, also included in the integrated `Test` action.

## Offline native mutation safeguards (MVP 2B)

`TestMutationSafety` runs `NativeMutationTests` in a separate JVM with a
fresh data directory and scripted, in-memory transport and operation
fixtures. The action accepts no client arguments and is included in `Test`.
It exercises proposal preparation, scope and approval validation, serialized
map refresh, one simulated dispatch, bounded verification, cancellation and
the freeze on an uncertain result.

The MVP 2B internal Java safeguards use the existing model-thread reconciliation
boundary and preserve detached native state for comparison. Map replacement
can reset the activity cursor, which the verification result records. At that
checkpoint, MCP exposed the existing observer tools. Mutation IPC, owner
interaction and concrete native transmission were introduced in later milestones.
See the [internal safety boundary](../../docs/ARCHITECTURE.md#offline-native-mutation-safety-foundation-mvp-2b)
and [native mutation assessment](../../docs/NATIVE-MUTATION-ASSESSMENT.md)
for the authorization model and protocol limitations. Connected validation
and gameplay operations require later milestones and separate approval.

## Offline native initiative advancement (MVP 2C)

`TestInitiativeAdvance` uses two isolated JVMs so an ambiguous reply and
a disconnect can each retire a fresh synthetic session. It takes no client
arguments and also runs under `Test`. The Java and C# tests compare the
baseline, proposed list and full message against a [shared synthetic fixture](../../tests/fixtures/native-initiative-1.18.9.txt).
The [native Next proof](../../docs/PROTOCOL.md#offline-native-advancement-proof-mvp-2c)
captures requests in memory. It adds no production MCP tool or mutation IPC.

## Offline native token movement (MVP 2D)

`TestTokenMovement` uses the native pathfinding worker and a scripted
single-writer fixture. It runs movement and disconnect scenarios in
separate JVMs, accepts no client arguments and also runs under `Test`.
The fixture captures a full token update in memory and checks its ordered
path, previous coordinates and unrelated fields. The legacy C# `setXY`
command leaves the old path in place. See the [movement proof and limits](../../docs/PROTOCOL.md#offline-native-movement-proof-mvp-2d).
There is no live server or MCP write tool in this proof.

## Isolated synthetic native mutation validation (MVP 2E)

`Test-IsolatedMutation.ps1` is separate from `Invoke-NativeClient.ps1`, its
ordinary build and integrated offline suite. The default mode runs offline
tests only and starts no host. `-HostValidation` starts an isolated vanilla
1.18.9 host with a synthetic GM. The scenario has two initiative entries
with round fixed at one. It advances from the first entry to the second, then
moves the second token from (2,2) to (4,2) through (3,2). It compares sender
state with the actual host, waits for the writer to exit and checks settled
state from one fresh passive GM session. The host uses an isolated
desktop runtime. The test does not control the user's desktop or verify a GM
GUI. It uses no owner credentials, real campaign input, personal server or
production MCP write. Framework and macro behavior are outside this proof.

The isolated clients run headless. The host still initializes Swing and
JavaFX. Its [startup patch](src/isolatedHost/host.patch) keeps the main
frame and splash hidden. A brief window flash was reported during 2H.8
testing. The process responsible was not identified. An unexpected AWT
dialog causes the host to abort.

The default offline checks use the pinned Java, dependencies and source
paths assigned above.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedMutation.ps1 @native
```

Host validation requires separate authorization and uses the same command
with `-HostValidation`. See the [verification design](../../docs/NATIVE-MUTATION-ASSESSMENT.md#mvp-2e-synthetic-only-validation)
and [recorded result](../../CHANGELOG.md#mvp-2e-isolated-vanilla-mutation-validation).

## Isolated MCP encounter readiness (MVP 2F)

The production MCP launch and tool arguments for the two conditional
mutation tools are documented in [vanilla mutation readiness](../../README.md#vanilla-mutation-readiness-mvp-2f).
The ordinary native console and default MCP observer retain their passive
mode. The C# MCP host privately enables Java mutation control for the one
attested campaign and map, validates each native proposal, and handles
approval on the local interactive Windows desktop. Java performs the
authoritative refreshes, scope checks, proposal expiry, one dispatch and
bounded verification. Scope loss retires mutation control.

`TestMutationSafety` and the integrated `Test` action include focused native
mutation IPC scenarios. The separate `Test-IsolatedEncounter.ps1` launcher
exercises the MVP 2F synthetic encounter. Its default mode tests the
supervisors, builds the pinned isolated host and client, tests the synthetic
fixtures and builds the .NET MCP driver. It starts no host. Use the Windows,
Java 21 and pinned MapTool 1.18.9 prerequisites above, along with PowerShell,
.NET 10 SDK and the locked NuGet dependencies for the test project.

From the repository root, after assigning the `$native` paths shown above,
restore the test driver dependencies and run the default mode.

```powershell
dotnet restore .\tests\MapTool.IsolatedEncounter\MapTool.IsolatedEncounter.csproj --locked-mode
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native
```

A separately authorized `-HostValidation` run adds a disposable native host
and synthetic fixture. The design exercises MCP default previews, blocked
movement, denied approval, alternating movement and initiative writes through
ten turns, and an independent observer joined after the writer disconnects.
The supervisor compares step counts, native writes and state digests from the
writer, host and fresh observer, then checks owned process and TCP closure and
removes the isolated run directories. The host and clients are supervised
with synthetic inputs and an internal test approval provider. They require no
owner credentials, campaign files or personal MapTool server. The
[validation history](../../CHANGELOG.md#mvp-2f-persistent-vanilla-encounter-readiness)
records both full runs and their timings. The hidden
desktop runtime and test approvals do not establish that the actual Windows
owner dialog or the hosting GM/player UI behaves as intended.

The separate [MVP 2F.9 GM trial](../../CHANGELOG.md#mvp-2f9-live-vanilla-gm-validation)
verified the production Windows approval dialog and native writes on one
connection. The [launch instructions](../../README.md#vanilla-mutation-readiness-mvp-2f)
describe how to obtain IDs from a disposable save and verify the live target.

For any future trial, arrange an identified,
disposable vanilla campaign with no macro, add-on, fog or concurrent editing
dependencies, an active Windows owner desktop, and an independent settled
server or fresh-session verification method. Explicit approval must name
each operation and any permitted restoration before live testing. Stop on
unexpected state, failure or uncertainty. Record the owner's observations
separately from protocol verification, verify the authoritative baseline and
results, and obtain direct player observation when validating a major release.
Do not save the campaign or restore automatically. See the
[mutation assessment](../../docs/NATIVE-MUTATION-ASSESSMENT.md) for the
operation risks and scope.

## Isolated gameplay and datastore proofs (MVP 2H)

`Test-IsolatedGameplay.ps1` runs the offline synthetic checks by default. It
builds the pinned isolated host and client, checks guarded Java transport and
fixture behavior, and runs four vanilla MCP callback-boundary cases plus
three C# synthetic approval cases. Seven additional socket-free cases run a
fixed synthetic ordinary callback through the native datastore encoder.
They check changed and identical values, a wrong target, reordered JSON,
duplicate and late attempts and a simulated dispatch failure. Socket-free
callback transfer checks exercise the canonical handoff and its completion
evidence and reject malformed controls, wrong roles, altered frames and
premature completion. Restore the isolated driver dependencies first.

```powershell
dotnet restore .\tests\MapTool.IsolatedEncounter\MapTool.IsolatedEncounter.csproj --locked-mode
.\src\MapTool.Headless.Java\Test-IsolatedGameplay.ps1 @native
```

For a separately authorized synthetic host run, add `-HostValidation` and
select `-Trial Gameplay`, `Datastore`, `Both`, `Callback` or `Ordinary`. The default
`Both` runs Gameplay and Datastore. Callback and Ordinary each require explicit
selection. Each trial uses a fresh disposable synthetic host, writer and
late observer. The Gameplay trial runs five native
frames across four individual synthetic approvals. A fixed handler in the
writer's local library vetoes the first move after one property effect.
Reset clears the path and retains the effect. The next move records the
original path through the first pit crossing. The final approval advances
initiative. Both routes are checked against native A*. Production callback
execution remains disabled.

The Datastore trial changes one synthetic JSON value. It checks native
asynchronous notification, exact frame, dispatch, native delegate return and
script completion as separate evidence, then compares the imported value at
the fresh observer. This does not establish first-initialization behavior,
independent server persistence or the outcome of 6C.3D. None of these
trials tests the desktop initiative panel or requires personal campaign data.
See the [2H assessment](../../docs/NATIVE-MUTATION-ASSESSMENT.md#isolated-mcp-gameplay-and-datastore-validation)
and [validation record](../../CHANGELOG.md#mvp-2h4-and-2h5-isolated-synthetic-validation).

## Isolated two-round pursuit (MVP 2H.6)

Use the [encounter prerequisites](#isolated-mcp-encounter-readiness-mvp-2f)
and the same pinned paths. The following command builds the driver and
checks the supervisor, both fixtures and transport restrictions offline.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native -Chase
```

With separate authorization, append `-HostValidation` to run the pursuit on
an ephemeral loopback host. One persistent MCP writer plans ten moves and
advances initiative after each. A fresh read-only observer verifies the
final state after the writer disconnects. All inputs are fixed synthetic
data. The launcher accepts no campaign file, server address or owner
credential. Each synthetic approval applies to one operation.

The [pursuit assessment](../../docs/NATIVE-MUTATION-ASSESSMENT.md#isolated-two-round-pursuit-mvp-2h6)
describes the movement policy, the separate offline replay and the limits
of the callback tests.

## Framework readiness for a two-round pursuit (MVP 2H.7)

For a separately authorized Callback trial on a disposable synthetic host,
use the pinned paths and isolated driver prerequisites above.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedGameplay.ps1 @native -HostValidation -Trial Callback
```

A socket-free ordinary callback produces one exact native datastore update
frame. The producer exits, its TCP cleanup is checked and its isolated files
are removed before hosting starts. The supervisor validates the canonical
synthetic frame and passes it in memory over stdin to a separately guarded
writer after host and writer readiness. The writer independently validates the
frame and applies its JSON using the native default datastore API. The host
checks exact publication and native import, and a fresh passive observer
checks the changed data after writer departure. The connected writer has no
library execution grant. All inputs are fixed synthetic data.

The following offline command also runs eight synthetic first-write cases
under the native rehearsal guards. They cover identical bytes, permuted
object members, changed values, wrong native type, wrong target, notification
mismatch, pre-delegate failure and delegate failure. The offline suite also
checks the direct native token setter and explicit-map sender boundary under
the same socket-free guard. This synthetic diagnostic exercises the native
methods without real framework callbacks or network delivery.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedCampaign.ps1 @native
```

These commands use no real campaign and leave the 6C.3D connected outcome
unknown. See the [2H.7 framework readiness assessment](../../docs/NATIVE-MUTATION-ASSESSMENT.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7)
for the callback dependencies and outstanding compatibility boundaries.

## Synthetic framework compatibility (MVP 2H.8)

The two profiles below require separate isolated runs. Use the pinned
paths and restored driver above. Omit `-HostValidation` for offline checks.
The framework pursuit and the earlier `-Chase` profile are mutually exclusive.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedGameplay.ps1 @native -HostValidation -Trial Ordinary
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native -HostValidation -Framework
```

Ordinary advertises one generated add-on. The writer verifies locally
supplied test bytes, runs its ordinary JavaScript and MTScript initialization
and emits one expected native datastore update on that connection. The
host and a fresh passive client verify the result. No library download or
first initialization is exercised.

Framework runs ten approved moves and ten approved Next operations through
one MCP writer. A separate writer-local synthetic library checks movement
and initiative callbacks. Each Next requires one exact string property or
Boolean state update before the initiative update. The host and a fresh
observer check the resulting state.
Both profiles use fixed inputs and test-only permissions. See the
[proof boundaries](../../docs/NATIVE-MUTATION-ASSESSMENT.md#synthetic-framework-compatibility-mvp-2h8)
before interpreting the results. See the later
[instrumented PF2E result](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#drann-quays-pursuit-readiness).

## Combined synthetic initialization and pursuit (MVP 2H.9)

The combined profile is a separate opt-in trial. It joins synthetic add-on
initialization and framework pursuit in one isolated run. It is mutually
exclusive with `-Chase` and `-Framework`, and does not replace the separate
2H.8 trials above.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native -Combined
.\src\MapTool.Headless.Java\Test-IsolatedEncounter.ps1 @native -HostValidation -Combined
```

Use the pinned Java 21, MapTool 1.18.9 JAR and upstream source prerequisites
above, with the restored isolated driver dependencies. The launcher prepares
the generated synthetic add-on locally. Startup registers a JavaScript
closure. MTScript invokes that closure and makes one separate ordinary
initialization data write. The host verifies the imported write, separately
from the client's registration state. One MCP writer then performs 20
individual actions, with a grant for each action and no reconnect. After that
writer departs, a fresh separate passive observer joins to inspect the state.

This profile uses only generated disposable synthetic data, with no player,
real PF2E campaign, 6C.3D trial, campaign files or external access. See the
[combined trial boundaries](../../docs/NATIVE-MUTATION-ASSESSMENT.md#combined-synthetic-initialization-and-pursuit-mvp-2h9).

## Isolated native pathfinding proof

The isolated pathfinding test launcher requires the pinned standalone
MapTool JAR, the pinned source checkout or archive, Java 21 JDK, Git
and Windows PowerShell 5.1 or later. The installed MapTool dependency
directory is unnecessary for this launcher.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedPathfinding.ps1 -UpstreamSource $upstreamSource -JavaHome $javaHome
```

The launcher builds and tests the isolated native walker adaptation with
synthetic GM single-leg inputs, adaptive search and cumulative work limits.
The isolated Java API accepts an optional initial step window, defaulting to
25 and increasing as needed within the native domain and request budgets.
Each invocation has fresh build and runtime directories. The regular client
and host overlays are outside the standalone launcher's classpath.
The integrated client also runs the route fixtures and connected preview
lifecycle tests offline through the following action.

```powershell
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action TestPathfinding
```

The normal and rehearsal-client builds reuse the same source preparation for
`PreviewAbstractAStarWalker` and `PreviewAStarSquareEuclideanWalker`, derived
from the pinned 1.18.9 sources. Those classes coexist with the ordinary
`AbstractAStarWalker` and `AStarSquareEuclideanWalker` in the pinned JAR.
The ordinary host continues to use its existing build and native walkers.
See the [native pathfinding design](../../docs/NATIVE-PATHFINDING.md) for
the supported inputs and limits. Focused MVP 1D.4 desktop evidence is recorded
in the [validation history](../../CHANGELOG.md#mvp-1d4d-desktop-validation).

## Restricted probe launcher (increment 6B.2A)

Current authorization covers offline implementation and testing only. The
standalone exporter takes no client arguments or credentials and needs no
server. The following action writes `fixture.sixb.mtlib` to a fresh isolated
data directory and reports the path, MD5 asset key and SHA-256 of the fixed
archive.

```powershell
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action ExportProbe
```

The launcher also defines the following **future live action contracts**
for separate owner authorization. These positional `-ClientArguments`
lists are provided as a reference for reviewing the implementation.

| Action | Positional `-ClientArguments` values, in order |
| --- | --- |
| `LiveObserve` | Port, campaign ID, owner GM name, owner player name |
| `LiveRun` | Port, campaign ID, owner GM name, owner player name, attempt ID, baseline SHA-256, `--ordinary-only` |
| `LiveVerify` | Port, campaign ID, owner GM name, owner player name, attempt ID, baseline SHA-256 |

All use `127.0.0.1`, a decimal port from 1 to 65535 without leading zeros,
an uppercase 32-hex-character native campaign GUID and the exact owner GM
and player names. The names must be distinct ignoring case, nonblank, at most
128 characters, free of control characters or surrounding whitespace and
distinct from `sixb-observer` and `sixb-runner`. The attempt ID is a canonical
UUID generated by observation. The baseline is its 64-character lowercase
SHA-256 fingerprint. Extra arguments and Java argument-file syntax are
rejected. The only session usernames are `sixb-observer` for both observations
and `sixb-runner` for the runner.

The three actions are independent manual invocations, each supervising a
fresh isolated JVM for one session. The runner and fresh post-observer
require successful predecessor evidence with the same target and fingerprint.
An exclusive claim consumes each phase even if it fails. Evidence files are
under `artifacts/native-headless/live-probe`. They contain operator-controlled
metadata and digests and confer no independent authentication or approval.
**Keep attempt directories private.** Even with password authentication,
MapTool can create a private key in each isolated client's `config` folder.
Share only the required status, attempt ID and fingerprints.
Only the isolated child reads the inherited `MAPTOOL_GM_PASSWORD`, which
must be present for a live action. Keep it out of arguments and captures.
The supervisor reports the child PID and enforces a 90-second deadline.
Child output is suppressed. An unsuccessful runner outcome is uncertain.
Stop on failure or uncertainty, with no automatic retry or restoration.

Separate owner authorization is required for 6B.2B (preparation and
observation) and 6B.2C (one runner and fresh post-observer). Review and obtain
owner approval between phases. Verify child process exit and TCP disconnection
with OS-level checks before proceeding. No live action has been verified in
6B.2A. The [runtime record](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#restricted-live-probe-launcher-increment-6b2a)
describes the pinned source findings and observational limits.

## Bounded StageOne observation

Only for a separately authorized read-only connectivity check. Set the
connection variables and the GM password through the masked helper from
PowerShell 7 (`pwsh`). Choose a
distinct GM username for this client. The helper is for human operators.
Agents must stop if the password variable is unavailable, as required by
[live testing instructions](../../AGENTS.md#live-development-server-testing).

```powershell
.\Set-MapToolPassword.ps1
$serverHost = Read-Host "Authorized server host"
$serverPort = [int](Read-Host "Server port")
$gmUsername = Read-Host "Distinct GM username"
```

```powershell
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Run -ClientArguments @(
    '--host', $serverHost,
    '--port', [string]$serverPort,
    '--username', $gmUsername,
    '--observe', '45',
    '--timeout', '60'
)
```

The password is retrieved from `MAPTOOL_GM_PASSWORD`. Host, port and
username may also be set through `MAPTOOL_HOST`, `MAPTOOL_PORT` and
`MAPTOOL_USERNAME`; arguments take precedence. Observation and initial
campaign timeout values are in seconds, between 1 and 600 (defaults 30 and 60).
The observation limit applies to StageOne; the persistent adapter remains active
until shutdown or failure.

The program reports INITIALIZED, READY, campaign/map/token identities,
native session activity and DISCONNECTED. Send a line containing STOP
on standard input for graceful cancellation. Successful completion or
cancellation returns zero, failure returns a nonzero process status.
Output contains campaign metadata; treat captures as local campaign data.

The launcher keeps generated source, compiled classes and isolated process
data under ignored `artifacts/native-headless`. It compiles the patched
native files and all adapter/test sources. Both launchers use
`-Djava.awt.headless=true`, `-Dmaptool.stageOne=true`, an isolated
`-DMAPTOOL_DATADIR=<session>` and `-DMAPTOOL_LOGDIR=<session>/logs`.
Classpath order is generated classes, root pinned JAR, then installed app
dependency JARs excluding `MapTool.jar`. The initial integrated test
processes share a generated test-session directory, while registration and
semantic scenarios receive separate directories. This is isolated from the
human GM's application home. The original source and JAR remain
untouched. See [the investigation](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#stage-1-native-gm-runtime)
for the validated scope and remaining runtime limitations.


## Persistent C# console (7.2e)

Run the launcher with `-Action Build` first. The C# console uses
`MAPTOOL_JAVA_HOME` in preference to `JAVA_HOME`, `MAPTOOL_APP` in preference
to the installed default `C:/Program Files/Maptool 1.18.9/app` and `MAPTOOL_REPO` in preference to
the current working directory. It requires `MAPTOOL_GM_PASSWORD` in the
environment and does not ask interactively for it. For an authorized live
session, set the connection variables and password as shown under
[bounded observation](#bounded-stageone-observation). Run the following
without launching StageOne:

```powershell
$env:MAPTOOL_JAVA_HOME = $javaHome
$env:MAPTOOL_APP = $mapToolApp
$env:MAPTOOL_REPO = (Get-Location).Path
dotnet run --project .\src\MapTool.Console -- --host $serverHost --port $serverPort --username $gmUsername
```

Enter `get_status`, `get_runtime_info`, `get_campaign_info` or `list_maps`.
Use a returned map ID with `list_tokens <mapId>` or `get_initiative <mapId>`,
then `get_token <mapId> <tokenId>` for a specific token. Results and events
print as JSON. The adapter stays connected between requests. Enter
`shutdown` to close the session.
The console `get_token` retains its full stored properties response.
[MVP 1B creature inspection](../../README.md#creature-inspection-mvp-1b)
uses the narrower internal `get_token_details` IPC through MCP, alongside
token inventory and token-scoped macro queries. Property values and macro
definitions are returned there only on explicit request. These inspection
queries perform no expression evaluation or macro execution.
[MVP 1C encounter awareness](../../README.md#encounter-awareness-mvp-1c)
uses internal `get_encounter` and `get_recent_activity` IPC through MCP.
The native adapter retains up to 128 observations per map, gathered on the
EDT independently of queries. Its history and cursors are session-local.
See [activity IPC](../../docs/PROTOCOL.md#native-encounter-activity-ipc-mvp-1c)
for event fields, paging and reset behavior.
[MVP 1E focused activity and chat](../../README.md#focused-activity-and-chat-mvp-1e)
adds selective property comparisons and filters to the same activity history,
and a separate campaign-scoped, 128-message received chat history for the GM.
The integrated test runner includes `activity-properties`, `chat` and
`chat-observer` scenarios. The MCP child receives `-Dmaptool.mcpObserver=true`,
which suppresses unsolicited raw chat IPC events only in MCP mode. The ordinary
console keeps its existing chat event stream. Recent chat uses explicit paging and
returns bounded, sanitized plain text. See [recent chat IPC](../../docs/PROTOCOL.md#native-recent-chat-ipc-mvp-1e)
for audiences, limits and recovery. The owner accepted this activity and chat
interface after live observation. Large-string comparisons now share a bounded
comparison-work allowance while preserving existing retention limits. See the
[validation history](../../CHANGELOG.md) for GM checks and offline large-value tests.
[MVP 1F tool discovery and guides](../../README.md#discover-tools-and-guides-mvp-1f)
are implemented entirely in C#. Standard MCP initialization, `tools/list`,
`resources/list` and `resources/read` require no Java adapter or GM credentials.
The first valid native data tool call starts a Java session using the existing
prerequisites and launch configuration.
[MVP 1D spatial queries](../../README.md#spatial-queries-mvp-1d) use native
grid and footprint geometry, distance and area measurements, bounded
movement-segment topology contacts, and GM vision context through MCP. The
adapter reports work limits and supports bounded whole-contour retries.
GM checks confirmed nearby line and sweep results. A longer diagonal and
geometric sight reached work limits. The read-only `preview_movement_path`
adds a single snapped square-grid GM leg with bounded native movement cost and
optional complete cell details. Focused desktop evidence is recorded in the
[1D.4D validation history](../../CHANGELOG.md#mvp-1d4d-desktop-validation).
The `--mcp` launcher, the integrated `spatial`, `distances`, `obstruction` and
`vision` scenarios and `NativePathPreviewTests` use the two stock desktop JVM
options needed for XStream to deserialize the pinned footprint table on JDK 21.

```text
--add-opens=java.base/java.util=ALL-UNNAMED
--add-opens=java.desktop/java.awt=ALL-UNNAMED
```

The isolated walker fixtures use additional test-only options. The ordinary
console and StageOne retain their existing JVM flags. See the
[spatial IPC contract](../../docs/PROTOCOL.md#native-spatial-queries-ipc-mvp-1d)
for status values, bounds and limitations. The preview reports a route and
cost without deciding movement legality.
The console waits up to two minutes for native readiness, uses 30-second
request deadlines and a ten-second shutdown request deadline.
Use `get_current_map`, `set_current_map <mapId>`, `get_selected_tokens`,
`select_tokens <mapId> [tokenIds...]` and `clear_selection` for local map and
selection. See the [complete IPC command index](../../docs/PROTOCOL.md#persistent-native-adapter-ipc-72d).
`get_status` includes `gameDataStatus` (`pending`, `missing`, `malformed`,
`failed` or `ready`). The native handshake imports shared game data before campaign readiness. See
[passive game data](../../docs/PROTOCOL.md#passive-game-data) for status and
failure semantics.
The existing C# standalone commands require --legacy-protocol as their
first application argument after `--`. They launch independent C# sessions.

Use `list_macros all`, `list_macros campaign`, `list_macros gm`,
`list_macros token`, `list_macros library` or `list_macros context` to
enumerate native macro metadata. The context scope includes selected tokens
from the adapter's own map context, campaign/GM buttons and library-token
candidates. See [scope and runtime coverage](../../docs/PROTOCOL.md#native-macro-enumeration-ipc-72g1).

Inspect one returned identity with `inspect_macro campaign <index> [id]`,
`inspect_macro gm <index> [id]`, or
`inspect_macro <token|library> <mapId> <tokenId> <index> [id]`.
Supply the inventory's ID when nonempty; an omitted ID represents an empty
native ID. The full native definition, command text, ownership, context and
lexical dependency candidates are returned as JSON. Treat source text as
local campaign data.

`list_add_on_libraries` lists the currently advertised add-on namespaces,
versions and asset keys. Reference updates are published as
`add_on_libraries_changed`. Script sources still require the matching MTLib
archive; this query does not retrieve assets or initialize libraries.

Use `get_add_on_archive <namespace> <assetKey>` with an advertised identity
to request and poll the native read-only MTLib download. When state is
`ready`, the result includes the verified metadata and script inventory.
`prepared: true` indicates that the original MTLib and its native resources
are retained in the isolated session. Preparation uses the native importer
and resource lookup without registration. The transfer limit is 64 MiB,
expanded archive content is limited to 64 MiB, and at most four prepared
libraries and 128 transfer identities are retained per session.
Use `inspect_add_on_script <namespace> <assetKey> <path>` with an exact
manifest path to retrieve source and lexical dependency hints. A pending
download or prepared library can be cancelled locally with
`cancel_add_on_archive <namespace> <assetKey>`. Cancellation, changed
advertisements and shutdown invalidate prepared resources.
The ordinary persistent client remains passive and reports `executionReady: false`.
Controlled native registration is available internally only to isolated synthetic
Java fixtures. It uses the native registry, shared datastore semantics and actual
JS/MTScript callback completion through a recording/failing, socket-free client.
The existing `-Action Test` runner exercises the four datastore flag cases,
registration and lifecycle failures, stale authorization and bounded process
shutdown. It also tests campaign replacement before the first grant and with a
prepared grant. See [controlled registration](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-registration-boundary-increment-4).
Live registration and general macro execution remain deferred.

The isolated increment 5 fixtures adapt native MTScript and JavaScript map,
token, resolver and selection access to the synchronized native models.
They exercise local GM/campaign macro list operations, native trust and
argument semantics, structured presentation and error capture, and explicit
failure of unsupported input or deferred interaction paths. HTML is
captured with its original content and native options; scoped resource
requests remain restricted to the approved synthetic add-on. Captures do
not create windows or submit forms. The ordinary persistent adapter keeps
its passive execution boundary. Use `-Action TestSemantic` with the same
launcher parameters to run the targeted isolated fixture scenarios, or
`-Action Test` for the integrated Java regression suite. See
[semantic and presentation adapters](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-semantic-and-presentation-adapters-increment-5).

H1 extends the controlled synthetic callbacks to await the native completion
of `data.setData` and `setLibProperty`. A caught failure blocks further writes
through these functions and later callback phases, though unrelated statements
may run. `asset://` values are unsupported in these writes.
The five-second future wait begins after the supplier returns, and the
callback can block the event-dispatch thread. A timeout leaves the outcome
uncertain and requires a fresh JVM. `-Action TestDatastore` selects the 12
isolated scenarios, also included in `-Action Test`. Successful sequencing
uses controlled helper futures, and live write success remains unverified.
See [H1 datastore completion](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-synthetic-datastore-completion-h1)
for scope and limitations.

Increment 6A introduces ordinary-only preflight and a separate explicit
synthetic lifecycle scope. The ordinary fixture requires a native Boolean
false initialization flag before registration and checks again at subsequent
native lifecycle boundaries. These local checks provide no atomic guarantee
against concurrent changes. The actual native `execFunction` and `execLink`
dispatch paths record requests and rejected outcomes, with eligibility
rechecked before sending. All attempts block readiness. External supervision
bounds the synthetic child JVMs and classifies a timed-out callback outcome
as uncertain. The process must be replaced after failure or uncertain
completion. The ordinary adapter exposes no new operation for these fixtures.
See [Increment 6A](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-scenarios-increment-6a)
for scope and limitations. Increment 6B.1 added the offline-only harness;
6B.2A adds the restricted test-source exporter and launcher. Ordinary adapter
IPC remains passive. Live 6B validation, credentials, campaign preparation,
real PF2E, peer execution, shared mutations and 6C remain subject to separate
owner authorization.

## Isolated native host rehearsal (6C.2)

The test-only isolated host builds a pinned native overlay and stages only the
exact `TestCampaign.cmpgn` or `pf2eTestCampaign.cmpgn` fixture into a fresh
temporary directory. Use Windows PowerShell 5.1 with Java 21 and the
`$native` hashtable shown above. The first command runs synthetic tests
only. The second statically checks a disposable copy.

```powershell
.\src\MapTool.Headless.Java\Test-IsolatedCampaign.ps1 @native
.\src\MapTool.Headless.Java\Invoke-IsolatedCampaign.ps1 @native -CampaignName pf2eTestCampaign.cmpgn
```

Use `Test-IsolatedCampaign.ps1 @native -DesktopCheck` to verify graphical
startup in isolation and exit before opening a campaign or starting multiplayer.
To compare the native copy constructors offline, use
`Invoke-IsolatedRehearsal.ps1 @native -CompareHostCopy TestCampaign.cmpgn`
or select `pf2eTestCampaign.cmpgn`. This mode operates on a disposable copy
with no campaign callback execution. It reports schema fields, counts and
preservation checks. The offline constructor lacks the desktop context
needed to preserve individual fog histories. A successful diagnostic run
only establishes that the comparison completed. Review the fog counts and
`detachedFogDifferenceVerified` before hosting. The desktop host must
independently preserve each current token's nonempty history.
The comparison discards only the pinned zone constructor's initiative requests.

For a fog rejection, compare the offline `nativeFogUnion` and desktop
`fogEvidence` source digests first. If they match, compare the hosted
digest with the two offline copy steps. The digests cover token histories
and exclude regenerated fog IDs. A byte difference alone cannot establish
a visible change. Global fog and vision-blocking geometry have separate
checks. Diagnostic matches never override a rejection.

For the pinned PF2E save, `hostTransitionPolicyAccepted` should remain
false on the detached copy because its active histories are missing.
`projectedDesktopFogMappingVerified` and `projectedDesktopFogPolicyAccepted`
check a separate in-memory copy with those histories supplied by the
native replay. Neither result establishes desktop readiness. Only the
reviewed 88-to-86-segment re-encoding is permitted during PF2E startup.
The final comparison to the settled host remains exact.

See the [6C.2 findings](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#isolated-native-host-and-rehearsal-boundary-6c2)
for the reviewed startup differences. The strict regression comparison
uses the settled multiplayer state as its baseline.

Run the following actions individually only under the relevant owner approval.
Both host commands load trusted campaign code. The final command rehearses
ordinary registration with the socket-free headless client.

```powershell
.\src\MapTool.Headless.Java\Invoke-IsolatedCampaign.ps1 @native -CampaignName TestCampaign.cmpgn -Action Host
.\src\MapTool.Headless.Java\Invoke-IsolatedCampaign.ps1 @native -CampaignName pf2eTestCampaign.cmpgn -Action Host
.\src\MapTool.Headless.Java\Invoke-IsolatedRehearsal.ps1 @native
```

`-Action Preflight` is the default and performs static archive checks before
any native startup. `-Action Host` performs the isolated startup observation.
`Build-IsolatedHost.ps1` is also available for build-only use. This does not
launch the regular adapter or connect to a MapTool server. The isolated host
uses a loopback overlay and ephemeral listener, rejects remote connections and
blocks peer delivery. There is no observer client. Hosting requires a desktop
session even though input and the normal frame are disabled. The Java 21
Security Manager is deprecated. Its test-only guard restricts Java operations
and cannot sandbox arbitrary native code. Never substitute unreviewed archives.
The host blocks the deferred PF2E UI self-call before dispatch. Readiness
measures stable host observations for the bounded window (`-RunSeconds`
defaults to 30), without establishing full framework or overlay completion.

With neither optional mode selected, the rehearsal still expects a controlled
rejection on the first `image_dict` write. It stages a separate
fresh disposable copy and does not consume or export running host state.
Approval for 6C.2 A-D covers only verified ordinary startup, in-memory
datastore behavior, button handling and UI callbacks. It excludes first-init,
gameplay, external or peer delivery, saving, personal servers and 6C.3.
Any other campaign, actions or effects require separate authorization.

## Isolated PF2E passive observer (6C.3A–B)

The separate opt-in launcher pairs the isolated PF2E host with one native
headless GM observer, `sixc-observer`. Run it only with explicit approval
for connected passive validation of the pinned disposable
`pf2eTestCampaign.cmpgn` fixture. The existing 6C.2 host action retains its
host-only behavior.

```powershell
.\src\MapTool.Headless.Java\Invoke-IsolatedPf2ePassive.ps1 @native -ObservationSeconds 5
```

The launcher reuses the Java 21 build, static preflight and reviewed host
startup checks. The host and observer have separate fresh temporary roots.
It checks host readiness and listener ownership before arming one observer
admission. Both processes use the test-only Java network guard. The observer
can open one connection to the assigned IPv4 loopback port and has no
listener access. Fresh disposable credentials pass through child standard
input. The launcher checks the owned TCP pair, ordered readiness and
departure evidence, process exit, connection closure and unchanged campaign
file hashes.

The observer uses the native StageOne client with a guarded fixture
transport. It checks the received campaign, game data and GM roster, then
requests the single approved `ca.pz2e` 0.16.0 asset and verifies the complete
archive against the host digest using passive preparation. The observer
checks the native Boolean initialization flag and absence of registration,
and compares its snapshots before preparation and through shutdown. The
connected observation defaults to five seconds (range 1–15). Startup and
asset transfer have separate bounded deadlines. The host compares its
final state against the same settled startup baseline used in 6C.2.

If startup reports `native-connect (rejected)`, retain the reported stage
and category along with any `connectionFailure` or `cleanupFailure` details.
These diagnostics identify a connection or cleanup subphase, an allowlisted
exception type, a known code location and an optional cause. A line of zero
means source line information is unavailable. Cleanup evidence is secondary
to the original failure. Messages, stack traces, credentials and campaign
payloads are excluded, and malformed diagnostic details are suppressed.
Verify process and TCP cleanup, stop after the failed attempt and obtain
owner approval before another connected run.

The test-only transport constrains native wire traffic and has no ordinary
client execution grant. The host continues to run the approved startup
callbacks and blocks the deferred PF2E UI self-call. Connected framework
registration, execution, gameplay and peer effects remain outside this
passive action. The Java guard provides limited test isolation and requires
trusted pinned inputs. See the [runtime implementation notes](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#isolated-pf2e-passive-observer-6c3ab).

The guard admits the nested JDK destination checks for one native
connection to the assigned loopback listener and then closes client access.
It blocks proxies, alternate socket constructors and socket factory replacement.
The offline `IsolationTests` client case calls the real JDK socket constructor
and forces it to stop before dialing. Only that case requires Microsoft
OpenJDK `21.0.13.1+2-LTS`, the build verified to make both checks before
opening a TCP connection.

## Offline PF2E ordinary initialization (6C.3C)

With explicit approval, run the ordinary callback on a fresh disposable copy
of the pinned PF2E save. This action and `-CompareHostCopy` are mutually exclusive.

```powershell
.\src\MapTool.Headless.Java\Invoke-IsolatedRehearsal.ps1 @native -OrdinaryInitialization
```

The socket-free fixture checks the framework writes, enabled-source restoration,
generated buttons and preservation of unrelated state. It withholds the one
expected deferred UI request before scheduling. Completion grants no further
execution. Stop on any failure or uncertain outcome. The synthetic tests run
under `Test-IsolatedCampaign.ps1 @native`. See the
[effect checks](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#offline-pf2e-ordinary-initialization-6c3c).

## Isolated pursuit rehearsal (MVP 2H)

With separate permission to rehearse the actual framework on the pinned
disposable campaign, use the [build paths](#build-and-test) and one of these
socket-free commands. The third selects the native campaign DTO round trip
and requires both pursuit switches.

```powershell
.\src\MapTool.Headless.Java\Invoke-PursuitFrameEligibility.ps1 @native
.\src\MapTool.Headless.Java\Invoke-IsolatedRehearsal.ps1 @native -PursuitProfile -PursuitGameplay
.\src\MapTool.Headless.Java\Invoke-IsolatedRehearsal.ps1 @native -PursuitProfile -PursuitGameplay -CampaignDtoRoundTrip
```

The first command compares 23 native writes across fresh processes using
the [staged resource order](../../docs/NATIVE-FRAMEWORK-COMPATIBILITY.md#isolated-deterministic-resource-profile-mvp-2h10b).
Adding `-AdaptiveResourceOrder` runs a producer with native resource ordering
and hands its settled datastore privately to two fresh offline processes.
Each derives a candidate order and checks the native writes against that
same target. Inspect `offlineQualified` in the returned JSON. An exit code
of zero also allows a completed comparison with mismatches. The adaptive
result always has `eligible=false`. `-NativeResourceOrder` remains
diagnostic only. A separately authorized
`Invoke-IsolatedPf2eOrdinary.ps1 @native -PursuitProfile` invocation runs a
new proof internally and checks the new host and writer before granting
one isolated ordinary initialization. No saved report grants execution.
These commands allow no connected PF2E gameplay. The historical 6C.3D
authorization and the later single-attempt authorization cannot be reused.

`Test-IsolatedCampaign.ps1` includes the five synthetic evidence suites.
The separate [linked multi-map trial](../../docs/NATIVE-MUTATION-ASSESSMENT.md#linked-synthetic-registration-and-writes-mvp-2h10)
uses generated data. `Test-IsolatedEncounter.ps1 @native -Linked` runs
offline checks. `Test-IsolatedEncounter.ps1 @native -Restricted` runs the
restricted synthetic schedule offline. Add `-HostValidation` only with
explicit authorization for the generated synthetic loopback host trial.
Production, personal campaigns and connected PF2E play remain outside this trial.
See the [isolated compatibility decision](../../docs/NATIVE-FRAMEWORK-COMPATIBILITY.md#isolated-compatibility-decision-mvp-2h12-r1r3)
and the [restricted synthetic pursuit](../../docs/NATIVE-MUTATION-ASSESSMENT.md#restricted-synthetic-pursuit-mvp-2h12-r2-and-r3).

## Connected PF2E ordinary initialization (6C.3D)

The isolated test suite passed before the single authorized connected run.
That attempt stopped with an uncertain outbound failure after the ordinary
grant. The fresh verifier was never reached. Process and TCP cleanup, file
hash checks and removal of temporary files passed. The attempt authorization
was consumed. No retry or restoration was performed. A separately authorized
pursuit-profile run later verified all 23 imports and a fresh passive join
without resolving that historical outcome. See the
[runtime findings](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d).

The separate opt-in launcher requires explicit approval for one connected
ordinary initialization against the isolated host of the pinned disposable
`pf2eTestCampaign.cmpgn` fixture, followed by fresh passive verification.
The command below records the historical profile. It lacks the pursuit
profile's mandatory fresh two-process proof and cannot qualify that fixture.
Use the pinned build paths from the [build instructions](#build-and-test).

```powershell
.\src\MapTool.Headless.Java\Invoke-IsolatedPf2eOrdinary.ps1 @native -ObservationSeconds 5
```

The host, `sixc-runner` and `sixc-observer` use three fresh temporary roots.
After readiness, baseline, archive, native Boolean false flag and owned TCP
pair checks, the supervisor grants the runner one ordinary callback. The
guard admits 23 exact native updates matching the settled host baseline,
including both enabled-source writes. It requires 50 reused local GM buttons,
one reused local campaign button and one deferred UI self-call withheld before
queueing.

After runner exit, TCP closure and settled host comparison, a fresh passive
observer checks the campaign and game data received over the native wire,
its own stable model, absence of registration and normalized imported
datastore equality with the settled host. Observation defaults to five
seconds (range 1–15). Final host state, file hashes, process exit, TCP closure
and cleanup must also pass. Stop on failure or uncertainty. Once granted, the
callback cannot be retried and restoration is outside this action. The scope grants no general
execution authority. See the [native propagation and effect checks](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d).

## Troubleshooting and evidence boundaries

Earlier Java discovery selected Java 11 or 18. Use the explicit Java 21 JDK
and pinned source paths. Windows sandbox runs encountered JAR
`AccessDeniedException` during javap, javac or native loading. External
PowerShell and authorized command-level validation succeeded. The cause
was undetermined. Report environment failure distinctly from a failed test,
and use supported approval for the same isolated test command when required.

Historical validation reported unchecked-operation compiler notes, Log4j
configuration warnings, Graal interpreted-mode warnings and native
Socket closed/Stream closed diagnostics during normal disconnect. The earlier
deferred-exec lifecycle test produced an expected EDT exception.
The controlled dispatch hook now retains the rejection without that routine
unhandled exception. The earlier timeout child reports uncertain outcome and
exits with code 2. In Increment 6A the external supervisor classifies and
terminates a child blocked in a native callback.
Unexpected occurrences still require investigation. Retain scenario counts,
exit status and scope in reports, with raw logs outside Git.
