# Native MapTool GM client

The ordinary C# console launches the persistent Java `NativeAdapter`. The
bounded `StageOne` proof remains available through the native launcher. Both
use the unmodified root `MapTool-1.18.9.jar` with the pinned source overlay
ahead of it. The Increment 6A patch touches 38 upstream Java source
files (36 at H1, 34 at Increment 5 and seven at Stage 1). The launcher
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
# Offline integrated suite (52 top-level processes)
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Test
```

The offline tests use native model, transport and socket-free registration
fixtures, including a simulated connection lifecycle. They require no live
campaign. Each action recompiles the overlay and adapter. A nonzero javac
exit stops that invocation before any JVM test runs.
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
dependency JARs excluding `MapTool.jar`. The first eight integrated test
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

Without `-CompareHostCopy`, the rehearsal entry point runs the approved
ordinary callback on the verified saved PF2E fixture. It stages a separate
fresh disposable copy and does not consume or export running host state.
Approval for 6C.2 A-D covers only verified ordinary startup, in-memory
datastore behavior, button handling and UI callbacks. It excludes first-init,
gameplay, external or peer delivery, saving, personal servers and 6C.3.
Any other campaign, actions or effects require separate authorization.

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
