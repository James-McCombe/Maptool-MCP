# Milestone history and validation

## MVP 2H.12-R1–R3 isolated framework validation

The owner [paused regression testing](docs/MVP-2H.12-HANDOFF.md) on
23 December 2026. The separate Gameplay profile stopped before writer
admission. Datastore, Callback and Ordinary remain unverified in this pass.

MapTool 1.18.9 remains the baseline. Production writes still require a
vanilla session. There was no connected PF2E execution, player observation
or new stock-host comparison. The older 6C.3D outcome remains uncertain.

- Two [adaptive order proofs](docs/NATIVE-FRAMEWORK-COMPATIBILITY.md#offline-adaptive-order-proof-mvp-2h12-r1)
  used different datastore and image dictionary bytes. Each native producer
  supplied one target to two fresh offline consumers. Both consumers derived
  the same profile for their target. Each process matched all 23 writes.
  The results were `offlineQualified=true` and `eligible=false`. The runs
  took about 249 and 252 seconds including preparation. The fixed pair also
  matched all 23 writes in about 161 seconds. The first adaptive attempt
  exposed an object/string overlap, now handled using the verified native
  merge behavior.
- The [restricted pursuit](docs/NATIVE-MUTATION-ASSESSMENT.md#restricted-synthetic-pursuit-mvp-2h12-r2-and-r3)
  passed 36 offline Java cases, including 11 specific to the new profile.
  Review corrected the movement callback order before fog exposure. An
  injected callback failure left only the initial token update.
- The generated host verified both startup imports in 2,211 ms. Startup
  through prechecks took 3,358 ms. One persistent MCP writer completed ten
  moves and ten Next operations with individual test grants from round 2
  through the start of round 4. The 20 operations took 35.16 seconds
  including supervisor checks. Minimum, average and maximum MCP times were
  132, 177 and 338 ms for moves and 95, 135 and 234 ms for Next.
- All 148 gameplay messages matched, including 102 token deltas, six fog
  messages and 20 chat messages. The hosting GM received ten chat events
  after filtering. A fresh passive observer matched the three maps and
  datastore. Process exit, TCP closure and disposable stage cleanup passed.

## MVP 2H.10–12 Drann Quays readiness

This checkpoint keeps MapTool 1.18.9. The [runtime investigation](docs/HEADLESS-RUNTIME-INVESTIGATION.md#drann-quays-pursuit-readiness)
separates actual PF2E callback evidence from generated MCP gameplay.
Production writes remain limited to the individually approved vanilla
mode. The historical 6C.3D result remains uncertain.

- The [linked synthetic profile](docs/NATIVE-MUTATION-ASSESSMENT.md#linked-synthetic-registration-and-writes-mvp-2h10)
  verified two startup writes and six gameplay messages on one persistent
  MCP connection, including four ordered deltas across three maps. All
  six offline linked cases passed. Host-verified startup took 2,268 ms in
  the second trial, followed by a 408 ms move and a 274 ms Next.
- All nine earlier generated host profiles passed fresh passive readback
  and cleanup. The default, Chase, Framework and Combined encounters each
  completed ten moves and ten advances. Their operation times including
  host coordination were 33.08, 34.71, 38.13 and 34.94 seconds respectively.
  Combined startup took another 2,175 ms through host verification. Vanilla
  verified a move and Next. Gameplay verified the veto, reset, prefix move
  and Next. Datastore, Callback and Ordinary each verified one import.
- The Release build had zero warnings and errors. All 485 .NET tests
  passed with zero skips, including seven Java IPC cases. The normal
  Java test launcher exited successfully in 676 seconds with 142
  success-stream PASS markers. The focused offline gameplay suite
  passed 47 cases. The campaign suite passed its launcher checks, five
  pursuit evidence suites and 36 isolated Java scenarios in 154 seconds.
  The final rerun took 141 seconds after adding checks that immediate
  and deferred peer dispatch both leave the sender untouched after the
  event queue drains. These runs overlap in coverage.
- Two fresh pairs of socket-free native PF2E clients qualified all
  23 startup writes. The pairs took 228 and 174 seconds including
  preparation. The raw-order diagnostic and the intermediate two-subset
  qualification both rejected unequal bytes. See the [resource-order
  evidence](docs/NATIVE-FRAMEWORK-COMPATIBILITY.md#isolated-deterministic-resource-profile-mvp-2h10b).
- One separately authorized instrumented isolated PF2E initialization
  passed in 429 seconds including a further fresh two-process proof and
  builds. The host accepted the reviewed 40-path startup transition.
  Server, desktop and native importer each verified 23 of 23 messages.
  A fresh passive join matched the settled baseline. File hashes, process
  exit, TCP closure and disposable stage cleanup passed. The run used
  the staged resource profile and no connected gameplay.
- The two actual, socket-free PF2E rehearsals on the packed campaign
  and its native DTO reconstruction took 138 and 114 seconds including
  preparation. Both retained ordinary registration, reused 50 GM and
  one campaign button, and withheld one deferred UI request. Both
  completed ten movement decisions and ten advances from round 2 to
  round 4. Each verified 148 stock command encodings and replayed 122
  token and initiative frames on three independent map copies.
  The 40-unit pursuer took the valid extra eastward diagonal in the
  first round. All other final cells matched the manual GM reference.
  The additional DTO-mode fog receiver verified all six messages against
  its own native projections. Raw sender and receiver contours differed
  on both PC moves. No screen or peer observations were inferred.
- The [stock sandbox comparison](docs/NATIVE-FRAMEWORK-COMPATIBILITY.md#stock-host-comparison)
  matched all 228 scripts and 20 of 22 distinct startup fingerprints.
  Two read-only console visits took 80.92 and 71.14 seconds. Both
  exited with no remaining client TCP connection. No sandbox action,
  save, restoration or witnessed demonstration ran.

## MVP 2H.9 combined synthetic initialization and pursuit

The [combined trial](docs/NATIVE-MUTATION-ASSESSMENT.md#combined-synthetic-initialization-and-pursuit-mvp-2h9)
used one persistent MCP writer for ordinary initialization and two rounds
of gameplay on MapTool 1.18.9. The supervisor released gameplay only after
the writer completed initialization and the host verified the one expected
datastore import. A premature Next and a denied move left gameplay unchanged.
A fresh preview confirmed the baseline before the first approved move.

- All 20 individually approved actions passed. The registered JavaScript
  function returned 30 ordered gameplay receipts. The host verified 31
  writes in total, covering initialization, ten moves, ten callback updates
  and ten initiative advances. After the writer left, a fresh passive observer
  confirmed the final round 4 map and datastore with zero writes.
- Initialization through host verification took 2,156 ms in the first
  trial. Confirmation and gameplay prechecks brought the total to 3,291 ms.
  The 20 approved operations took 32.34 seconds including host checks.
  Individual MCP driver timings ranged from 56 to 309 ms (median 101 ms).
- A repeat on the same builds as the Framework regression confirmed
  initialization in 2,088 ms and finished prechecks at 3,168 ms. The
  combined pursuit took 31.96 seconds (driver median 85 ms). The earlier
  Framework profile took 36.06 seconds (driver median 260 ms). Most of
  the measured difference was in Next. The two profiles use different
  handlers, so these samples do not establish a general speedup. Both
  combined trials verified process exit, TCP closure and run file removal.
- All eight socket-free combined cases passed, including lost registration
  and failed datastore and token update sends. The offline combined profile
  passed all 18 Java cases and the supervisor checks. The integrated Java
  suite passed, including the 47 offline gameplay cases. The staging suite
  passed 34 synthetic cases and launcher checks.
- The Release build reported zero warnings and errors. All 485 .NET tests
  passed with zero skips, including all seven IPC cases. The separate
  gameplay regression passed 28 Java cases and the seven focused IPC checks.
- The existing Ordinary, Gameplay, Datastore and Callback trials passed.
  The standalone vanilla trial verified one advance and one move. The
  default, Chase and Framework encounters each verified ten advances
  and ten moves. Framework also verified the ten expected callback
  updates. All eight earlier profiles passed fresh passive verification,
  process and TCP closure checks and temporary stage cleanup.

The fixtures use generated data and isolated test permissions. Production
approvals and the pinned runtime overlay are unchanged. No actual PF2E
framework or personal campaign was used. The 6C.3D outcome remains
uncertain and the trial stays paused.

## MVP 2H.8 synthetic framework compatibility

The [source assessment](docs/NATIVE-FRAMEWORK-COMPATIBILITY.md) retained
MapTool 1.18.9. Narrow overlay changes support closed-frame and initiative
reads and guard explicitly addressed JavaScript string property and Boolean
state updates. No production framework grant or new MCP tool was added.

Two [isolated proofs](docs/NATIVE-MUTATION-ASSESSMENT.md#synthetic-framework-compatibility-mvp-2h8)
used separate generated fixtures.

- A connected ordinary initializer registered a JavaScript function and
  invoked it from MTScript. The host verified one exact native datastore
  update in 3,140 ms. A fresh passive client imported the changed value.
  This run also passed 28 offline Java cases and seven focused .NET tests.
- A single persistent MCP writer completed two rounds with ten approved
  moves and ten approved initiative advances. The host checked 30 ordered
  messages, including ten callback updates, and verified the settled map
  after each operation. A fresh observer matched the final map with zero
  writes. The repeat run with stricter supervisor checks passed. Its
  driver timings ranged from 108 to 1,645 ms per approved operation
  (median 235 ms). A separate offline partial-send test stopped the
  initiative send. Both hosted profiles verified process, TCP and
  temporary stage cleanup.
- The Release build reported zero warnings and errors. All 485 .NET tests
  passed with zero skips, including seven synthetic IPC tests. The isolated
  campaign suite passed 34 synthetic Java cases and the launcher checks.
  The integrated Java suite passed, including all 47 offline gameplay cases.
- Five existing isolated profiles passed with fresh passive verification
  and cleanup. Gameplay verified the veto, reset, path prefix and Next.
  Datastore and Callback verified their respective writes. Chase and the
  default vanilla encounter each verified all 20 operations.

At the 2H.8 checkpoint, automatic fog exposure, linked actors and combined
initialization and gameplay remained unverified. The [2H.9 trial](#mvp-2h9-combined-synthetic-initialization-and-pursuit)
subsequently covered the combination with a generated add-on only.
No real framework, campaign file, personal server or GM session was used.

## MVP 2H.7 framework readiness

The [readiness assessment](docs/NATIVE-MUTATION-ASSESSMENT.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7)
traces the saved encounter, linked actors and framework callbacks by
read-only archive inspection. The save matches the 2H.6 replay and differs
from the older host pin. The pin, runtime overlay, MCP tools and production
authorization remain unchanged.

- The [isolated Callback trial](src/MapTool.Headless.Java/README.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7)
  transferred one socket-free synthetic initializer result to a separate
  native writer. The host and fresh observer verified the change. The
  original Datastore trial also passed. The respective host data checks
  took 1,837 and 2,161 ms. Both runs verified process, TCP and stage cleanup.
- Five of eight synthetic first-write cases reproduced the historical
  counters through different mechanisms. The cause and server outcome
  of 6C.3D remain unknown. No PF2E initialization was attempted.
- Native movement polling returned no veto on a rejected frame query.
  Detached token property and state setters changed local data before
  renderer failure. The explicit-map overload encoded both expected
  updates into an offline capture sink. These findings block reliance on
  a veto result or local state alone for framework gameplay.
- Release build passed with zero warnings or errors. All 485 .NET tests
  passed with no skips. The integrated Java suite passed, including 40
  offline gameplay checks. The isolated campaign suite passed all 34
  synthetic Java cases and the staging and launcher checks. Each hosted
  profile also passed 23 offline Java checks, supervisor assertions and
  seven focused .NET tests.

No personal server, real framework execution, campaign changes or GM
validation were involved. The pursuit remains gated on compatibility
and separate authorization.

## MVP 2H.6 two-round pursuit

The [pursuit proof](docs/NATIVE-MUTATION-ASSESSMENT.md#isolated-two-round-pursuit-mvp-2h6)
uses the existing 1.18.9 path, movement and initiative tools. No production
tool, runtime overlay or approval policy changed.

- **Private offline replay.** The saved grid, five actors and turn order
  matched the earlier GM observation. Detached native searches reproduced
  the costs and ordered preview cells for all ten GM destinations. Five
  drag screenshots supplied an additional visual check. Independent pursuit
  used all 280 movement units over ten turns and matched eight landings.
  The fast pursuer ended each move one cell farther east. The alternate
  route was verified offline only.
- **Movement budgets.** Two moves initially stopped five units short of
  budget before a ten-unit diagonal. Rechecking a straight alternative
  reduced each remaining native route cost by five units. Repeated runs
  agreed on both adjustments and all final positions. Each run made 10
  reference previews, 76 automatic previews and 8 diagnostic queries.
- **Synthetic MCP trial.** On a separate in-memory layout, one writer
  completed ten movements and ten initiative advances with individual
  synthetic approvals. A fresh observer matched the final authoritative
  zone with no writes. The two completed runs took 37.17 and 31.68 seconds
  for the 20 operations including host checks. In the latter, driver steps
  averaged 195 ms for movement and 48 ms for initiative.
- **Admission safeguard.** Between those runs the supervisor rejected a TCP
  snapshot before admitting the writer. It recorded zero writes and verified
  process and TCP cleanup. The cause is unknown. A new diagnostic reports
  only category counts on rejection. Synthetic checks confirm the same
  strict admission rule still rejects unexpected rows.
- **Callback boundary.** All seven [ordinary callback cases](docs/NATIVE-MUTATION-ASSESSMENT.md#ordinary-callback-evidence)
  passed without a socket. The fixture needed a background paint for
  native serialization and the default one-argument connection method
  to route the encoded frame to the capture sink. Connected framework
  initialization remains unverified. No live GM session was used.

The Release build completed with zero warnings or errors. All 485 .NET
tests passed with no skips, including seven cross-language cases. The
integrated Java regression passed, including 39 gameplay cases. The isolated
pathfinding suite passed 46 successful and 18 unavailable reference cases,
16 adaptive versus broad window comparisons and the safety checks. The
original 2E and 2F synthetic scenarios also passed with fresh observer
verification and confirmed cleanup. All 21 isolated gameplay and datastore
Java checks passed, including the seven callback cases above. The 2H.4 and
2H.5 hosted trials again verified their expected effects, fresh observer
imports and cleanup.

## MVP 2H.4 and 2H.5 isolated synthetic validation

The [isolated launcher](src/MapTool.Headless.Java/README.md#isolated-gameplay-and-datastore-proofs-mvp-2h)
verified two in-memory MapTool 1.18.9 scenarios on separate loopback hosts.

- **Gameplay.** The MCP writer used four individual test approvals. A
  movement veto retained one property effect and blocked Next. Reset
  cleared the path, a fresh move recorded only the first two cells of
  travel to the pit, and Next preserved that path and the effect. The
  host verified all five native publications. A fresh read-only observer
  matched the final zone.
- **Datastore.** One fixed script changed a synthetic JSON value. The
  exact notification and frame, command return, host receipt and import
  all passed. A fresh observer imported the changed value without writing.
  The initiative list, tokens, unrelated data and initialization flag
  stayed unchanged.

The first gameplay host rejected its startup baseline before admitting a
writer. The first datastore script failed before sending an update. The
[assessment](docs/NATIVE-MUTATION-ASSESSMENT.md#isolated-mcp-gameplay-and-datastore-validation)
records the GM's empty exposure histories and the required top-level
parser context. Both corrected trials verified process and TCP cleanup.
These proofs grant no production callback or standing approval authority.
The earlier 6C.3D attempt remains unresolved.

The Release solution built with zero warnings and errors. All 485 .NET
tests passed without skips, including seven cross-language cases covering
the vanilla boundary, the full sequence, partial and conflicting readback.
The integrated Java suite passed, including all 39 offline gameplay cases.
All 14 isolated Java checks passed. The original two-operation vanilla
regression passed. The two-round MCP regression verified ten moves and
ten initiative advances in 31.70 seconds including host checks. Both
regressions confirmed final state from a new observer.

## MVP 2H offline synthetic gameplay proofs

Added [guarded 1.18.9 callback fixtures](docs/NATIVE-MUTATION-ASSESSMENT.md#offline-synthetic-gameplay-evidence-mvp-2h)
for initiative, movement, one-use approvals and first-write diagnostics.
The pit fixture verifies a reset followed by a freshly approved move along
the original route to the first crossing. The retained effect occurs once.
A separate Next in the same synthetic session preserves the shortened path.
Four MCP checks verify refusal of both tools under vanilla authorization when
handlers are present. At this checkpoint hosted execution had not been
verified and the connected 6C.3D outcome was unknown.

The integrated Java run passed all 70 existing top-level invocations and
the first 38 gameplay cases. The final [focused run](src/MapTool.Headless.Java/README.md#build-and-test)
passed all 39 gameplay cases, including the added pit-then-Next check,
and all four MCP cases. The Release solution build had no warnings or
errors. All 474 .NET tests passed with the four cross-language cases
enabled and no skips.

## MVP 2F.9 live vanilla GM validation

The production [scoped MCP launch](README.md#vanilla-mutation-readiness-mvp-2f)
used one persistent GM connection to a disposable MapTool 1.18.9 campaign.
Reading the saved campaign and map IDs offline avoided a discovery visit.
Live checks confirmed the target, both tokens, the fog-free square grid,
round 1 and the native two-cell route before the first dialog.

| Windows owner decision | Authoritative result |
| --- | --- |
| Deny the move | `unsent` with reason `denied`. Both positions and the active turn stayed unchanged. |
| Approve a fresh move proposal | `verified`. The active token moved two cells right (10 map units), including the expected previous position and ordered path. |
| Approve Next once | `verified`. The second token became active in round 1. Both positions and initiative order were preserved. |

The hosting GM confirmed the move, last path, availability of Revert Last
Move, final turn, one join and one departure with no unexpected effects.
A final authoritative refresh agreed. The MCP and Java processes exited
and Windows confirmed TCP disconnection. The saved baseline's SHA-256
remained unchanged. There was no desktop automation, macro execution,
revert or automatic restoration.

The owner did not observe initial button focus. This GM-only trial did
not cover a player view, frameworks or broader authorization.

## MVP 2F persistent vanilla encounter readiness

MVP 2F.1–8 introduced a [scoped MCP mode](README.md#vanilla-mutation-readiness-mvp-2f) with
`move_token` and `advance_initiative` on the existing native connection.
Both preview by default. An execution request needs a fresh, single-use
Windows owner decision for one exact proposal. Default MCP sessions retain
16 read-only tools. The [native control protocol](docs/PROTOCOL.md#native-mutation-ipc-mvp-2f-readiness)
rechecks scope and authoritative state, sends at most one update and
retires writes if the outcome is uncertain.

The [isolated encounter](src/MapTool.Headless.Java/README.md#isolated-mcp-encounter-readiness-mvp-2f)
used the MCP SDK client and server, the C# bridge and the Java adapter on
MapTool 1.18.9. Only the synthetic test driver supplied automated decisions.
One writer completed two five-token rounds, ending on the first entry in
round 3. The host checked all ten moves and ten advances against independent
expected states, including native A* route cells, endpoint waypoints and
previous positions. A fresh passive GM matched the final map with zero
writes. Owned processes, sockets and temporary run directories were cleared.
An earlier trial stopped after step 20 at the driver's shutdown check.
The driver now retains the JVM handle through exit and checks the final
writer record separately. Two fresh runs passed the full shutdown check.

| Isolated run | Movement in ms, mean (range) | Initiative in ms, mean (range) | All 20 steps with host coordination |
| --- | --- | --- | --- |
| First complete run | 132 (62–411) | 33 (26–44) | 29.89 s |
| Final cleanup regression | 104 (59–358) | 33 (26–45) | 30.47 s |

Step timings include MCP reads, preview, the fixture decision and verified
execution. They exclude human response time.

The .NET Release build had zero warnings or errors. All 61 focused Release
tests and all 470 tests in the full Debug suite passed with no skips.
All 70 top-level Java regression invocations passed, including 32 scripted
transport cases and 12 simulated sessions. Offline
checks covered denial, stale evidence, overlapping requests, cancellation
before and after handoff, and uncertain outcomes. The isolation suite and
original 2E hosted regression also passed.

[Read-only 2G research](docs/NATIVE-MUTATION-ASSESSMENT.md#framework-compatibility-research-mvp-2g)
confirmed the initiating desktop's framework hooks and fog effects require
separate handling. No framework execution or personal campaign was involved.
The [subsequent 2F.9 trial](#mvp-2f9-live-vanilla-gm-validation) covered the
production launch, real owner dialog and GM observation. Bounded production
authorization remains deferred.

## MVP 2E isolated vanilla mutation validation

One [isolated MapTool 1.18.9 run](docs/NATIVE-MUTATION-ASSESSMENT.md#mvp-2e-synthetic-only-validation)
verified both native writes over a single persistent synthetic GM connection.
Initiative advanced from the first entry to the second in round 1. The second
token moved from (2, 2) through (3, 2) to (4, 2). Its previous pixel position
was (100, 100), its final position was (200, 100), and the ordered path and
both endpoint waypoints matched. The writer and server agreed after each
operation. The host accepted exactly one initiative update and one token update.

The host accepted ten `GetZone` requests from the writer before it disconnected
and one from a new passive GM. That GM verified the initial campaign import
and fresh map response with zero writes. The final server state matched
after both departures. All test JVMs
exited, Windows TCP checks confirmed closure and temporary run files were
removed.

The offline supervisor, host policy, fixture and native round-trip tests
passed, along with the existing isolation suite and focused mutation safety,
initiative and movement regressions. This test adds no production MCP writes.
Personal campaigns, framework callbacks, desktop parity and MVP 2F remain
outside this validation.

## MVP 2D offline native token movement

The [movement proof](docs/PROTOCOL.md#offline-native-movement-proof-mvp-2d)
uses the existing MapTool 1.18.9 A* worker and native path format. The
approval coordinator now supports asynchronous proposals. A fresh read
and a second route calculation must confirm the approved change before
the scripted transport captures one full token update.

Synthetic checks cover a two-square move, a detour around movement
blocking topology, a blocked destination and the origin used by Revert
Last Move. They compare the full token, including prior coordinates and
ordered path history. A partial update with correct coordinates and
old history leaves the outcome uncertain. Tests also cover delayed
application without a sender broadcast, cancellation, stale geometry,
fog enabled during recheck and disconnect after possible dispatch.
The observer remains read-only. No live campaign, movement callback or
desktop action is part of the proof.

Java 21 compilation, the focused mutation safety, initiative and movement
actions, and all 68 top-level offline Java regression invocations passed.
The latter include 32 scripted transport cases and 12 simulated sessions.
After independent review the focused movement action also passed additional
pre-dispatch refusals for 129 tokens and a map over 16 MiB. No C# code
changed in 2D.

## MVP 2C offline native initiative advancement

Implemented a single [native Next operation](docs/PROTOCOL.md#offline-native-advancement-proof-mvp-2c)
for a known vanilla synthetic fixture on MapTool 1.18.9. The 2B coordinator
now requires an explicit eligibility check for each operation. The proof
captures one full-list update in memory and compares fresh initiative
snapshots before and after simulated delivery. Only the round and current
occurrence may change. No live sender, MCP tool or framework callbacks
were added.

The Java and legacy C# tests matched the same baseline, proposal and
update bytes. The first preservation check exposed three optional text
fields that MapTool loads as empty strings. The final test asserts that
exact conversion at baseline and compares full native token records by ID
and ordered wire records separately. The pinned heartbeat task ran on
demand during a pending read. The tests use separate approval fixtures
and do not exercise a cross-process approval exchange or heartbeat timer.

Both focused Java 21 scenarios and all 66 top-level offline Java
invocations passed, including 32 scripted transport cases and 12
simulated sessions. The .NET Release build and 43 targeted tests passed
with no skips. Independent review found no remaining material defects.

## MVP 2B offline mutation safeguards

Added an internal C# approval session and a Java coordinator for the
existing MapTool 1.18.9 client. Synthetic operations exercise fresh map
reads, single-use authorization, policy and state rechecks, cancellation
and uncertain outcomes. The [safety design](docs/ARCHITECTURE.md#offline-native-mutation-safety-foundation-mvp-2b)
records how the native path reuses the legacy C# verification sequence.
The observer retains its 16 read-only tools. No gameplay sender, mutation
IPC or live validation is included.

The Release build passed with zero warnings or errors. All 12 focused
checks and all 442 .NET regression tests passed with no skips. The
standalone Java 21 safeguards and all 64 top-level offline Java invocations
passed, including 32 scripted transport cases and 12 simulated sessions.
Review prompted tests for policy changes that later revert, cancellation
during validation and delayed or failed approval callbacks.

## MVP 1D.4D desktop validation

On 22 December 2026 the owner accepted the read-only movement preview
through MVP 1D.4D. The owner confirmed the starting square, destinations
and absence of waypoints. All five connected results matched the existing
GM screenshots on MapTool 1.18.9, including the loss of the path at the
blocked destination. See the [case results and movement policy](docs/NATIVE-PATHFINDING.md#connected-gm-desktop-validation).

The first visit stopped before any preview. A display filter in the
validation helper removed the token ID from its own comparison data.
An offline reproduction confirmed the cause. The corrected helper kept
the ID for comparison and continued to stop on genuine changes.

All eight previews ran over one owner-approved replacement connection.
The compact and detailed versions of the short route agreed. Repeating
the detour returned identical cells, and a same-cell control succeeded
with zero cost. The blocked destination returned `exhausted` without a
distance. The token, footprint, map geometry, initiative and activity
cursor matched the baseline at the final read.

The hosting GM confirmed one join and departure per visit, the usual
roster after disconnect and no unexpected effects. Both visits ended
with the observer processes stopped and their TCP connections closed.
The observer ran no macros, moved no tokens and saved no campaign.
The comparison covers these five GM cases only. Player views, other
movement policies and general route optimality remain unverified.

## MVP 1D.4A–C — Read-only native path preview

`preview_movement_path` adds a sixteenth read-only MCP tool to the persistent
GM observer. It previews a single leg from a snapped square-grid token to a
destination cell. The [path preview contract](docs/PROTOCOL.md#restricted-movement-path-preview-mvp-1d4)
describes the compact result, optional ordered cells and unavailable outcomes.
The [native design](docs/NATIVE-PATHFINDING.md) records the supported geometry
and the limits of the restricted GM view.

The adapter uses the same pinned 1.18.9 walker adaptation as the isolated
proof under separate class names. Snapshot capture preserves native mask
coordinates and avoids a campaign-wide property copy for each token.
One worker searches the detached model while the adapter processes native
events and other requests. The model thread checks the result again before
publication, including when the search found no route.

On 22 December 2026, the serial .NET Release build completed with zero warnings
and zero errors. All 34 focused MCP and adapter process tests passed, followed
by all 431 tests with no skips. The standalone and integrated Java 21 runs
passed 64 route cases (46 routes and 18 expected exhausted searches), safety
and adaptive checks and 16 comparisons of search windows. The full Java
regression run completed all 63 top-level invocations, including the harness
with 32 synthetic transport cases and 12 simulated sessions. The rehearsal
client also compiled, with the ordinary walkers still resolving from the
pinned JAR.

The first integrated run exposed a `GridChanged` event from native grid
construction. Cloning and detaching the grid passed the unchanged zero-event
requirement. Six detached searches and the worker lifecycle checks passed,
including concurrent ordinary reads, loss of GM access, stale negative
results, timeout, cancellation, shutdown and the 256-cell detail boundary.
In a separate synthetic timing check, capturing 128 movement-related tokens
and 16,375 mask segments took 105, 35 and 28 ms across three calls. These
measurements exclude search and do not establish desktop responsiveness.

An offline end-to-end check sent compact, same-cell, detailed and blocked
queries through the MCP SDK, C# adapter process and one persistent Java child
using a synthetic GM session. The MCP server rejected a fractional coordinate
before it reached Java. The campaign data, selection and status stayed
unchanged. There were no outbound MapTool commands, refreshes or windows,
and the Java process exited after cleanup.

The owner accepted this offline checkpoint before the separate
[1D.4D desktop comparison](#mvp-1d4d-desktop-validation). The preview
grants no authority to move a token, run a macro or change the campaign.

## Native topology correction and adaptive pathfinding — offline checkpoint

The Java adapter's existing movement and sight queries can now accept a
localized mask whose touching shells merge during reconstruction. Acceptance
requires [equal oriented boundaries](docs/PROTOCOL.md#movement-segment-contacts)
at all three precisions. The first work-limit diagnostic is preserved when
the retry cannot establish a result.

The [isolated 1.18.9 walker](docs/NATIVE-PATHFINDING.md#adaptive-search-and-mask-selection)
starts at 25 squares by default, covers at least the direct grid steps to the
target and widens by five as needed. It reuses prepared topology across
unchanged selections within a request. At that checkpoint the route preview
was isolated. MVP 1D.4A–C above adds the persistent adapter and MCP interface.

On 22 December 2026, Java 21 compiled both the adapter and isolated proof.
The four focused adapter checks passed and all 15 passive `StageOneTests`
scenarios passed in separate offline JVMs with in-memory preferences. Cases
include the 49,632-pair preflight, multi-input seams and an unchanged subset
near the selector limit. The original 64 isolated route cases passed
(46 successful, 18 expected exhausted), as did the safety and adaptive suites.
All 16 comparisons between adaptive and broad search windows agreed on status
and distance across the four native square-grid metrics.
Review led to checks for changing footprint offsets, cumulative polygon
preparation and unchanged subsets retaining their full work allowance.

A separate offline comparison reconstructed 410 movement-mask contours and
83 object rectangles from the owner-supplied map on a detached square grid.
Only numeric geometry passed into the test JVM. The native preview matched
the short and long references (10 and 50 units), the blocked destination
(no route or distance) and the left detour (30 units). For the inferred
longer destination, the search widened from 26 to 31 squares and returned
29 steps costing 155 units. Independent checks confirmed the step costs
and found no intersection with the original barriers on the returned routes.

The adapter's localized mask calculation was also exercised directly with
the 595 wall-vision contours and both masks on all 83 objects. All five
center-line checks and two repeats with padded selection bounds matched
the original geometry. The 30- and 155-unit routes both had blocked direct
lines. These were geometry checks only. No campaign was opened in MapTool,
and no connected preview or desktop responsiveness measurement was performed.

## MVP 1D–1F — Owner observation and corrective validation

One persistent read-only GM connection observed a disposable campaign.
Footprint, distance and spatial-configuration checks matched the GM display.
The movement and geometric sight probes reached work limits, leaving 1D partially
verified. The owner accepted 1E and 1F after observing movement, initiative and
vision configuration, stored-property transitions from zero to a nonzero value
and from absent to null, public chat and targeted whispers. The owner reported
no unexpected effects.

The corrective checkpoint adds compact work-limit diagnostics (1D-R1), exact
large stored-string comparisons within a shared work allowance (1E-R1), a
bounded full-contour movement retry (1D-R2), and a shape-wide native sight retry
on maps without graph walls (1D-R3). Activity retention and native solver limits
remain in force. See the [activity contract](docs/PROTOCOL.md#native-encounter-activity-ipc-mvp-1c)
and [spatial contract](docs/PROTOCOL.md#native-spatial-queries-ipc-mvp-1d).

The Release build passed with zero warnings or errors. All 428 .NET tests
passed with no skips. JDK 21.0.13 compiled the adapter and tests against
the pinned JAR and existing 38-file overlay, with an unchecked-operation
notice. The three focused Java scenarios passed, followed by all 20 passive
regression scenarios. The 41 other top-level scenarios belong to execution
and connected-harness suites and were excluded under the no-macro boundary.
Independent review led to tests for lost holes, shared edges, transitive
mask selection and uncertain comparisons. No blocking findings remain.

An offline stdio exercise used the production MCP server, process bridge and
native request handler with an inert transport. One JVM handled 33 calls
across eight tools, including exact retrieval of a 327,695-byte JSON string.
After a same-length edit changed the last character, activity retained the
name and omitted both large values. The default token response was 884 bytes.
The selected response was 656,366 bytes because MCP returned both structured
content and text.
With 1,640 distant rectangles and one local obstacle per test mask, the
observer distinguished blocked and clear segments and returned both sight
outcomes. Over-budget requests returned explicit limits and null answers.
The fixture recorded no transport or server-command attempts and shut down cleanly.

Warm synthetic timings on the JDK 21 model thread excluded fixture setup and
IPC serialization. Each property case had 50 warmups and 150 measurements.
Each geometry case had 10 warmups and 30 measurements. These are observations
on one machine, without live traffic.

| Operation | Median | p95 |
| --- | ---: | ---: |
| 1 MiB ASCII JSON, equal | 0.025 ms | 0.041 ms |
| 1 MiB ASCII JSON, last-character change | 0.030 ms | 0.045 ms |
| 512 keys, large Unicode value and a small change | 0.400 ms | 0.494 ms |
| Dense movement line | 17.946 ms | 25.123 ms |
| Dense movement sweep | 12.853 ms | 15.399 ms |
| Sight with 1,359 distant contours | 7.211 ms | 9.940 ms |
| Full-range dense sight, work limit | 15.368 ms | 19.655 ms |

Dense movement included 2,628 distant map contours and 83 distant token
masks. Full-range sight retained that geometry and stopped at the path limit.
A separate case with 103 in-range rectangles reached 515 noding inputs
against the limit of 512. Both returned unknown membership.

Static inspection of a disposable archive found 1,005 map contours. Both
double-precision and float-path reconstructions passed the contour checks.
The sampled short movement envelopes excluded the map contours, while the
full sight envelope retained all of them. These checks omit token transforms
and the live solver.

The owner accepted the offline checkpoint, property corrections and verified
spatial improvements. The [remaining geometry limitations](BACKLOG.md#read-only-spatial-geometry-follow-up)
are open. The first GM-only visit ended because the temporary validation
helper assumed a one-cell token filled its cell. Its bounds were 37 × 37 pixels
within a 50-pixel square. The owner approved one persistent replacement visit.

The GM moved the token one square, reducing the distance from 35 to 30 units.
Activity showed unchanged properties, then exactly one numeric edit from 1 to 2.
Three selected strings over 4,096 UTF-16 units stayed equal. Filtered and
unfiltered replay agreed without gaps or incomplete comparisons. Two round
notifications (2 → −1 → 2) left the GM display and final turn unchanged.
The adjacent line and sweep were clear. A longer diagonal and geometric sight
remained unknown. Both reported the initial `WALL_VBL` union estimate of 49,632
edge pairs against a limit of 32,768. Both visits ended cleanly, with no
observer writes, macro execution or unexpected GM-visible effects.

## MVP 1F — Local tool and guide discovery

The observer advertises 15 read-only tools through the SDK with categorized
titles, input schemas and short descriptions. Four optional static resources
explain session setup, spatial queries, activity and chat. Clients can
retrieve them through [standard MCP discovery](README.md#discover-tools-and-guides-mvp-1f).
No custom registry, procedural skill engine or additional connection is needed.

An offline stdio check initialized the server, listed tools and guides, read
each guide, rejected an unknown URI and exited cleanly without Java, MapTool
files or credentials. For the same 15 tools, the descriptions went from
5,133 to 2,318 characters. The compact UTF-8 `tools/list` result went from
14,919 to 12,568 bytes. The initialization instructions add 647 characters
once per session. Model token usage was not measured.

Independent review verified the resource allowlist and lazy session boundary.
Review follow-ups clarified synchronization and initial chat truncation and
added a check that guide examples cover every listed tool.

The final Release build passed with zero warnings or errors. Parallel
builds sometimes exited without diagnostics inside the sandbox. Both a
serialized build and the standard parallel build with command approval
succeeded. All 19 focused MCP cases and all 427 .NET regression tests
passed with no skips. VSTest reported its existing artifacts-directory
fallback. The Java implementation remained at the 61-case MVP 1E baseline.

An additional offline integration check exercised all 15 tools through
one Java process. The temporary fixture substituted a synthetic GM, an
in-memory map and a simulated connected transport. The production MCP
server, process bridge and native request handler handled the requests.
Checks covered spatial results, filtered property changes, independent
cursor reads, admitted and excluded chat, static button inspection and
shutdown. The fixture recorded zero attempts to open a connection or send
commands. No live session or campaign files were involved in that fixture. See
the [subsequent owner observation](#mvp-1d1f--owner-observation-and-corrective-validation).

## MVP 1E — Selective encounter awareness

`get_recent_activity` distinguishes actual stored property changes from
update notifications and uncertain comparisons. Callers can filter by
event kind, token and property changes and request selected previous and
current values. Independent cursors advance over irrelevant observations
while preserving pending matches and explicit history gaps.

An offline fixture reproduced the earlier nine-notification, two-change
pattern using synthetic properties. The new scenario, existing activity,
creature and default event scenarios all passed. All 17 focused MCP tests
passed after review corrections to page progress, retained name limits and
contradictory before/after values. Native property access copies the
stored name set before the comparison cap applies.

The separate `get_recent_chat` history retains 128 eligible GM messages per
campaign. It filters before assigning sequence numbers and returns bounded,
untrusted plain text through MCP. Review identified a cross-language mismatch
for whitespace-only sources that could block paging. Both sides now reject
ambiguous metadata while preserving accepted names for exact filtering.
The observer suppresses unsolicited raw chat events. The interactive native
console still receives them.

Both targeted Java chat scenarios passed. The serialized Release build
passed with zero warnings or errors. All 22 focused .NET cases and all 426
.NET regression tests passed with no skips. All 61 top-level Java offline
scenarios passed, including the new property and two chat scenarios.
Independent review confirmed consistent metadata checks and history guards.
Live verification was pending at that point. See the
[subsequent owner observation](#mvp-1d1f--owner-observation-and-corrective-validation).

## MVP 1D — Read-only spatial inspection

Offline development on MapTool 1.18.9. The GM observer can inspect native
zone coordinates, grid metadata, footprint bounds and occupied cells. It can
measure closest-cell, centre and bounds distances and search a radius or
rectangle. Map dimensions are stored metadata on an unbounded canvas.
The MCP JVM and spatial fixtures use two of MapTool's standard module
openings for the bundled footprint tables on Java 21. The native overlay
is unchanged.

Synthetic checks covered square, hexagonal, gridless, free-size and
unsupported grids, offsets, native movement metrics, filters, limits,
missing policy, invalid scale and preservation. Review led to checking
the map token count before copying candidates and rejecting out-of-radius
or self matches at the MCP boundary.

Segment checks report mask and wall contacts under the current movement
policy, plus terrain hints. Review found that crossing mask strips could
expand during union and that native rendering could normalize an unknown
token shape. The implementation now budgets potential intersections before
union and transforms a detached token. Both cases have regression fixtures.

Vision inspection separates stored fog, attached light metadata and a
geometric sight sample. An empty native visibility result can indicate a
solver failure and remains indeterminate. Native A* route cost needs the
desktop renderer. The complete illuminated view depends on native view
state, ownership and listener lifetime. Both remain deferred.

The locked restore and Release build passed with zero build warnings or
errors. All 16 focused MCP tests and all 424 .NET regression tests passed.
The pinned Java build and four targeted spatial scenarios passed, followed
by all 58 top-level offline scenarios. Independent review verified the
topology fixes and sight limitations. No live observation was performed at that
stage. See the [subsequent owner observation](#mvp-1d1f--owner-observation-and-corrective-validation).

## MVP 1C — Read-only encounter awareness

The [MCP observer](README.md#encounter-awareness-mvp-1c) now returns an
`activityCursor` with initiative. `get_recent_activity` uses the same
connection to report applied token and initiative updates since that
checkpoint. Java retains up to 128 observations per map in memory. A gap
signals when the consumer should refresh its view. An initiative reorder
can change the current index even if the same token remains active.

The locked restore and Release build succeeded with zero build warnings
or errors. All 20 targeted .NET tests passed. The Java build and six
offline scenarios passed (activity, default events, unknown, malformed,
selection and creature). A stdio check used one synthetic Java child
across all eight tools and 20 additional alternating encounter and
activity requests. The child shut down when input closed.

Independent review found no blocking issues. The owner accepted MVP 1C
after read-only live validation on a disposable PF2E campaign. One persistent
connection observed two owner moves and an initiative advance without gaps.
The owner confirmed a single join and departure. Repeated reads agreed.

In a separate session, another owner advance produced nine token update
notifications for the incoming creature. Comparing 66 stored properties
before and after found two changes, actions from 0 to 3 and reactions from
0 to 1. The owner also saw a turn announcement. The comparison used
explicit token reads. At MVP 1C the activity tool supplied neither property
differences nor chat. Both sessions closed cleanly without observer mutations or macro
execution.

## MVP 1B — Read-only creature inspection

The [observer](README.md#creature-inspection-mvp-1b) can list tokens on a map,
read a token's position and selected stored properties, list its macro
buttons and inspect an individual definition. Property values and macro
source require explicit requests. Inspection leaves selection unchanged
and reports static hints without establishing callable availability.

Review prompted two safeguards. The MCP server checks the target identifiers
returned by Java before exposing token details or source. Static hint
extraction handles long qualified function names without recursive matching
of each component.

The locked Release build passed with zero warnings and errors. All 19
targeted .NET tests passed. The native build and four offline Java scenarios
passed (creature, macros, default event synchronization and selection).
A separate stdio check exercised all seven tools against a synthetic child
and verified clean shutdown.

In the accepted read-only live check on a disposable PF2E campaign, the
observer matched the active initiative entry to its token, discovered 41
stored properties, read 31 values and inspected 32 button definitions.
Repeated reads agreed. The owner confirmed the sampled statistics, seven
action labels, button count and normal GM and player clients. The observer
exited and its TCP connection closed. No macro ran or campaign data changed.

## MVP 1A — Read-only MCP observer

The [local stdio server](README.md#read-only-mcp-observer-mvp-1a) exposes
`get_status`, `list_maps` and `get_encounter`. It uses one persistent native GM
session. The native adapter resolves participant names and ordered initiative
entries together on the event dispatch thread. Synchronization blocks map
and encounter queries. Independent review identified a missing startup bound.
The corrected server closes a stalled child and reports a disconnected
session. Follow-up review found no material defects.

Locked restore and the Release build passed with zero build warnings or
errors. All 415 .NET tests passed, including seven MCP integration tests.
The full offline Java suite passed. A subsequent Java rebuild and in-memory
observer scenario passed with an additional connected-status assertion.
A separate process test of the compiled DLL and a synthetic Java child
verified MCP discovery, all three tools, current participant lookup and
shutdown on input closure. In subsequent read-only live validation on a
disposable PF2E campaign, two matching encounter reads agreed with the
owner's GM panel on the round, active participant, order, values and holds.
The owner confirmed normal GM and player clients after disconnection.
The observer exited, its TCP connection closed and the owner accepted 1A.

## Native runtime increment 6C.3 — Isolated PF2E validation paused

Starting from `fee2abb`, the [passive observer](docs/HEADLESS-RUNTIME-INVESTIGATION.md#isolated-pf2e-passive-observer-6c3ab)
passed on a disposable PF2E host after the network guard correction. The host
returned to its settled baseline, both processes exited, TCP closed and the
campaign hashes matched. The [offline rehearsal](docs/HEADLESS-RUNTIME-INVESTIGATION.md#offline-pf2e-ordinary-initialization-6c3c)
verified 23 writes across 22 properties, exact enabled-source restoration
and reuse of 50 GM buttons and one campaign button. It withheld the deferred
UI call before queueing.

Through 6C.3C, the isolated helper checks and 21 Java scenarios passed.
The Release build had zero warnings and errors. All 408 C# tests passed.
The standard Java suite passed both before and after the shared D changes.

For 6C.3D, restoring LF line endings resolved the host patch failure. The
host now compares datastore properties by name across snapshots and checks
each transfer separately. The supervisor checks the fresh observer's imported
state and preserves available runner progress on failure. Independent review
found no remaining blocker before the run. The isolated helper checks and
all 25 Java scenarios passed after these corrections.

The single [connected initialization](docs/HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d)
attempt stopped at the first outbound update after the execution grant.
The runner reported one armed write, zero wire writes and an uncertain
outcome. The host reported a departure failure. Fresh observation did not
run. Both campaign hashes matched, owned processes exited, TCP connections
closed and temporary files were removed. No retry or restoration occurred.

## Native runtime increment 6B.2A — Restricted probe launcher and exporter

The restricted test-source launcher provides separate supervised observation,
ordinary-only execution and fresh verification phases for the fixed synthetic
probe. Its phase claims bind prior snapshot evidence and prevent phase replay.
The standalone exporter produces the deterministic archive with its MD5 asset
key and SHA-256. See the [6B.2A implementation and limitations](docs/HEADLESS-RUNTIME-INVESTIGATION.md#restricted-live-probe-launcher-increment-6b2a)
and [restricted launcher reference](src/MapTool.Headless.Java/README.md#restricted-probe-launcher-increment-6b2a).

Windows policy blocked the unsigned PowerShell launcher before compilation.
The equivalent direct pinned Java 21 compilation succeeded for 74 sources
(exit 0), with unchecked-operation notes only. The initial offline
`NativeProbeExporterTests` and `NativeLiveLauncherTests` passed. A single
isolated standalone export produced matching archive hashes. The first
sandboxed harness run encountered Windows Java Preferences access failure.
The command-level approved rerun passed all 45 child scenarios (exit 0),
including one snapshot, 32 transport and 12 session scenarios. The scripted
observer and runner evidence matched. All 48 earlier socket-free regressions
passed, including the 6A watchdog.

After expanding coverage of the supervisor pipe, a fresh 74-source build
and both focused test processes exited 0. Synthetic child JVMs exercised
the observation, run and verification handoffs and rejected a wrong parent
PID and truncated input. Across both builds, all 51 socket-free top-level
test cases passed. Independent review found no blocking defects.

The owner authorized offline implementation and testing only. Validation
excluded C# tests and the loopback `LifecycleTests`. No live commands,
owner credentials, campaign changes or Increment 6C work were involved.
Preparation and observation (6B.2B) require separate owner approval, as do
one ordinary run and a fresh verification (6B.2C).

## Native runtime increment 6B.1 — Offline connected-client harness

The offline harness drives native client startup and ordinary-only registration
of a fixed synthetic MTLib through an in-memory scripted connection. Independent
observer and runner JVMs compare synchronized campaign and datastore model
fingerprints. Review corrections strengthened original advertisement validation,
made the validated outbound frame private and added independent post-run
observer evidence. See the [6B.1 implementation and limitations](docs/HEADLESS-RUNTIME-INVESTIGATION.md#offline-connected-client-harness-increment-6b1).

Direct pinned Java 21 compilation succeeded (exit 0) for 70 sources, with only
the standard unchecked-operation notes. Fixture JVMs required command-level
approval for Windows Java Preferences. `NativeConnectedHarness` ran without
arguments and passed all 29 child scenarios (exit 0), including one snapshot,
19 transport and nine session scenarios with a fresh post-run observer.
All 48 existing socket-free regression cases also passed, including the 6A
watchdog. All 49 top-level JVMs exited 0 with explicit pass markers. The
integrated suite's separate loopback `LifecycleTests` case was omitted.
Reproduce the focused offline run using `-Action TestHarness` in the
[native adapter build and test instructions](src/MapTool.Headless.Java/README.md#build-and-test).

The owner authorized offline harness implementation and tests only. The harness
has no live launcher and uses no real TCP connection, campaign or credentials.
Server persistence, live validation and the C# suite remain unverified in this
increment.

## Native runtime increment 6A — Controlled synthetic scenarios

The ordinary-only synthetic grant now checks the native flag before registration
and at lifecycle boundaries. Controlled `execFunction` and `execLink` calls
retain their originating phase, targets and rejected outcome. The external
supervisor bounds isolated scenario execution and verifies child termination.
See the [6A implementation and limitations](docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-scenarios-increment-6a).

Direct compilation equivalent to the pinned Java 21 launcher succeeded
(exit 0) for 62 sources, including 38 upstream overlay files, with unchecked
operation notes. The first supervised ordinary case completed its assertions,
but trailing Log4j shutdown output caused the supervisor to report a false
invalid-result outcome. All 48 existing integrated Java cases passed. The two
new test sources were then revised to use dedicated exact result files and
cover flag drift and expired dispatch uncertainty following independent
review. Recompilation succeeded (exit 0), with unchecked-operation notes.
Fixture JVM runs required command-level approval for Windows Java Preferences,
as in previous validation. The revised supervisor passed all ten scenario
children and four result-checking probes, including verified
termination of the blocked callback JVM. Across the runs, all 49 integrated
top-level Java cases passed. The expected controlled deferred rejections did
not require an unhandled EDT exception.

To reproduce the focused supervisor run, use `-Action TestControlled` with
the pinned Java launcher settings in the
[native adapter build and test instructions](src/MapTool.Headless.Java/README.md#build-and-test).
The existing lifecycle suite uses isolated synthetic loopback connections.
No live campaign connection or mutation, C# regression suite, or real PF2E
execution was performed. The owner authorized 6A only.

## Native runtime correction — Campaign replacement grant boundary (M2)

Accepted campaign replacement now permanently prevents new synthetic execution
grants in the current JVM, including before a first grant and when campaign ID
and library advertisement are unchanged. Prepared grants expire. Passive
synchronization, selection and inspection remain available. See the
[controlled registration boundary](docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-registration-boundary-increment-4).

Both replacement regressions reproduced the previous inappropriate grant with
exit code 1. Direct pinned Java 21 compilation equivalent to the launcher
succeeded for 57 files (exit 0), with unchecked-operation notes. The final
targeted run passed all 21 isolated synthetic cases, covering two library asset tests,
12 registration lifecycle scenarios, four registration flag cases and three
`StageOneTests` cases (default, selection and game-data). The expected deferred
`execFunction` rejection appeared as an EDT exception, and the bounded timeout
child exited 2. No full Java suite, C# tests or live verification was run.

## Native runtime correction — Synthetic datastore completion (H1)

Controlled synthetic registration callbacks now await native `data.setData`
and `setLibProperty` write completion and retain failures even when caught by
script code. The socket-free fixture transport rejects outbound writes, and
timeout preserves uncertainty and requires a fresh JVM. See the
[H1 implementation and limitations](docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-synthetic-datastore-completion-h1).

Direct Java 21 compiler invocations equivalent to the launcher compiled the
pinned overlay and adapter (57 source files, exit 0), with unchecked-operation
notes. Windows Java Preferences required approved execution outside the
sandbox. After correcting exploratory scenario names and seeding the bridge
resolver for `js-caught`, the targeted batch passed all 38 processes (11
datastore, four registration, 12 registration lifecycle and 11 semantic).
The deliberate deferred `execFunction` rejection produced the expected EDT
exception. Independent review prompted an additional `js-caught-conversion`
scenario to isolate retained failure with zero attempted transmissions.
Recompilation succeeded and the final datastore suite passed all 12 processes.
Across these overlapping runs, 39 distinct targeted scenarios passed. No
integrated Java suite, C# tests, live operations or real framework registration
was performed. Successful shared datastore writes remain unverified.

## Native runtime correction — Timeout outcome preservation

Late native completion now preserves timeout uncertainty and the fresh-JVM
requirement. The synthetic `timeout-finish` regression reproduced the lost
uncertainty before the fix. It and `timeout-return` cover both orders of
native completion and queued invalidation. The existing non-returning
callback test also verified bounded child termination with exit code 2.

Java 21 compilation of the pinned overlay and adapter succeeded with
unchecked-operation notes. All 12 targeted `NativeRegistrationLifecycleTests`
scenarios passed in isolated JVMs. The deferred `execFunction` rejection
produced its expected EDT exception. The unsigned PowerShell launcher was
blocked, so validation used direct compiler and test invocations. Java
Preferences required approved execution outside the sandbox. No integrated
suite, C# tests, live connection or framework initialization ran.

## Native runtime implementation checkpoint

At the documentation handoff, local HEAD, local main and GitHub main were
verified at `cfeb11d5ad31267ae393a43f86ada8c6d9ac6939`. This is the
implementation baseline. A later documentation commit can change HEAD.
The earlier investigation `57b9073` and efficiency guidance
`eb641cc` preceded the nine synchronized native-runtime commits:

| Increment | Verified commit trail |
| --- | --- |
| 1 | `5cd62a5`, `ee1f797` |
| 2 | `74e300e` |
| 3 | `91cbfd1` |
| 4 | `5e76cf0`, `87cd659`, `abf735d` |
| 5 | `d8d72c9`, `cfeb11d` |

Prior read-only native inspection, reference discovery and archive inspection
were established by `672182c`, `1451745` and `33d406f`, respectively.
These are synchronized commits, with validation evidence historically recorded
below. Read-only handoff checks matched the seven schema hashes, pinned JAR
digest and every direct package version against its lock file. Historical
application results were retained without rerunning tests or live operations.
Independent documentation checks covered the recorded claims only. No
independent implementation review of completed Increments 4 and 5 is recorded.
The separate pre-PF2E readiness review is on hold. Increment 6 is unapproved.

## Native runtime increment 5 — Semantic and presentation adapters

The headless interpreter uses the existing native campaign, zone, token and
selection models for MTScript and JavaScript context access. Native local
GM/campaign macro-list operations retain allocation, ownership, argument and
trust semantics while graphical refreshes are omitted in headless mode.
Controlled callbacks capture local chat, native messages and HTML presentation
requests, including original HTML and scoped library resource content. Native
errors, unsupported synchronous prompts and unresolved interactions prevent
execution readiness. The passive default, exact-library authorization,
generation invalidation and recording/failing transport remain in effect.
See [implemented semantic and presentation adapters](docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-semantic-and-presentation-adapters-increment-5).

Checkpoint `d8d72c9` compiled externally and passed all nine initial
`Invoke-NativeClient.ps1 @native -Action TestSemantic` scenario processes in
the owner's PowerShell session. The extended targeted suite passed all 11
scenarios (exit 0), followed by external `-Action Test` (exit 0) with all 33
top-level scenario processes passing. Targeted counts overlap the integrated
suite and are not additive. This includes six StageOne processes,
one connection lifecycle process, one library asset process, four native
registration cases, ten registration lifecycle cases and 11 semantic cases.
The existing bounded timeout case verified its child process's uncertain
outcome and termination, and the deliberate deferred `execFunction`
rejection produced the expected EDT exception. The extended validation used
command-level approval outside the sandbox after the known Windows JAR
`AccessDeniedException` prevented native builtin initialization inside it.
Compiler unchecked-operation notes, Log4j configuration warnings and Graal
interpreted-mode warnings were present. The launcher verified the pinned
MapTool JAR SHA-256 and compiled the pinned source overlays before each run.

`dotnet build .\MapTool.slnx --configuration Release --no-restore --verbosity quiet`
succeeded with zero warnings and errors. `dotnet test .\MapTool.slnx
--configuration Release --no-build --no-restore --verbosity quiet` passed all
408 tests with zero failures or skips. `git diff --check` passed. No PF2E
initialization, live campaign connection or mutation, desktop GUI verification,
general macro evaluation API or form continuation was performed. Increment 6
remains an owner checkpoint.

## Native runtime increment 4 — Controlled native library registration

The owner-approved independent review requirements R1–R5 are recorded in the
[durable increment specification](docs/HEADLESS-RUNTIME-INVESTIGATION.md#incremental-implementation-specification-proposed).
The synthetic-only coordinator binds execution authorization to the exact prepared
library and campaign generation. Native registration, datastore writes, trusted JS
contexts, MTScript callbacks and actual completion are exercised with a socket-free
recording/failing fixture. Scoped asset conversions do not populate the global
cache. Failed, cancelled or stale active initialization requires a fresh JVM;
ordinary persistent operation remains passive. See the
[implemented boundary and limitations](docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-registration-boundary-increment-4).

Checkpoint 4A (`5e76cf0`) compiled externally and `NativeLibraryAssetTests`
passed (exit 0) after correcting two synthetic campaign fixture serialization
errors, including an unnamed synthetic Zone requiring valid serialization
metadata. These were synthetic fixture defects. No live evidence was obtained. Checkpoint 4B (`87cd659`) compiled externally and all four isolated
`NativeRegistrationTests` scenarios passed (exit 0 each). The owner ran the
integrated `Invoke-NativeClient.ps1 @native -Action Test` externally using
Java 21, MapTool 1.18.9 dependencies and pinned upstream revision
`0016acbddd8958a588caa0c8faaee862420251e9`: 22 scenario processes passed (exit 0),
including eight previous regression processes, four datastore cases and ten
lifecycle cases. The timeout case additionally verified a child JVM reporting
uncertain initialization and exiting with code 2. The deliberate deferred
`execFunction` rejection produced an EDT exception and the test confirmed failed
initialization. Existing compiler/Log4j warnings and Graal interpreted-mode warnings
were present. External validation was needed because the sandbox encounters the
known JAR `AccessDeniedException`. `git diff --check` passed and the application
JAR SHA-256 remains the pinned value. No live campaign, PF2E, desktop GUI or C#
regression validation was performed. Increment 5 was pending owner approval at
that checkpoint.


## Native runtime increment 3 — Verified native library preparation

The verified MTLib transfer now retains the original archive and prepares a
native AddOnLibrary using the pinned importer, isolated native Asset storage
and native resource lookup. All entries are checked for size and CRC before
import. Unknown binary resource types retain their original bytes as native
DATA assets. Storage is limited to 64 MiB transferred and 64 MiB expanded
per archive, four prepared libraries and 128 transfer identities per session.
Cancellation, reference replacement and shutdown invalidate the prepared
object and archive; late verification results are discarded. Terminal keys
require a new session for retry. Active registration and callbacks remain
outside this increment.

External PowerShell with the pinned Java 21 JDK, installed MapTool 1.18.9
app dependencies and upstream revision `0016acbddd8958a588caa0c8faaee862420251e9`
completed `Invoke-NativeClient.ps1 @native -Action Test` (eight native Java
scenario processes, exit 0). Following added cancellation, identity,
expanded-size and cleanup tests, `Invoke-NativeClient.ps1 @native -Action Build`
compiled successfully and direct isolated JVM runs of `NativeLibraryAssetTests`
and `LifecycleTests` both passed (exit 0). Synthetic fixtures verified original
archive bytes, native public macro source, text and binary resources, mismatch
rejection, cancellation and late-result discard, cleanup, and absence of
registration events, callback marker and outbound native commands. The normal
sandbox encountered the known JAR AccessDeniedException; external validation
succeeded. The application JAR SHA-256 remained pinned. No live campaign or
C# regression run was required for these Java-only changes.


## Native runtime increment 2 — Passive game data

The native handshake imports shared game data through GameDataImporter and
its remote-update datastore. The EDT dispatches all six native update and
removal messages, exposes synchronization status and clears local data at
shutdown. Uncached asset-valued game data cannot yet be imported passively
because waiting for its delivery would block the event dispatcher.

Owner-provided external PowerShell validation confirmed Java compilation,
PASS passive game data, all existing native Java regression scenarios and
exit code 0. The property-removal check uses native MemoryDataStore
semantics: hasProperty false and an undefined DataValue, preserving siblings.
Accepted without repeating the tests. No live validation was performed.


## Native runtime increment 1 - Passive services and build harness

Commits `5cd62a5` and `ee1f797` corrected the launcher to stop after javac
failure, installed isolated passive native services, and added tests for
native parser and bundled resource access, legacy library-token tracking
without callback execution, duplicate initialization rejection, removed-zone
tracking, zero windows and explicit test-process exit. The
[corrected builtin lifecycle](docs/HEADLESS-RUNTIME-INVESTIGATION.md#corrected-builtin-lifecycle-boundary)
explains why passive loading omits built-in stat-sheet initialization and
the active add-on callbacks. Passive runtime status is separate from
campaign and execution readiness. Later integrated suites include the
Increment 1 coverage. A standalone validation count for this checkpoint
is not recorded here.

## Native read-only MTLib asset and script inspection

Added `get_add_on_archive`, `inspect_add_on_script` and
`cancel_add_on_archive`. The adapter requests only advertised asset keys and
uses the native asset consumer for bounded asynchronous transfer. It verifies
the exact digest, archive identity, entry and text limits, indexes script
metadata and literal registration candidates, and returns specific source
text on demand. Library import, registration and execution remain deferred.
Java tests cover chunk assembly, duplicate requests, missing assets, invalid
size and digest, cancellation, stale identities, source and registration
candidates. Eleven focused C# IPC tests passed, followed by all 408 C#
regression tests with zero failures or skips. The Release build completed
with zero warnings and errors, and the original JAR retained its pinned
SHA-256 digest.

Live validation downloaded and verified the advertised PF2E archive of
13,858,950 bytes, indexed 228 scripts with 57 public MTScript qualified
names and 134 literal registration candidates, matched representative
MTScript and JavaScript source against the exact local archive, and retained the same
persistent native connection. Repeated macro inventory, campaign and map
summaries and adapter selection matched the baseline. Native initiative
updates and heartbeats continued during the transfer. Graceful disconnection
was verified. No macro or framework initialization was executed.

## Read-only framework dependency discovery (after 7.2g.2)

Added `list_add_on_libraries` to capture the server-advertised namespace,
version and asset key from the authenticated native handshake and subsequent
add/remove/clear messages. The Java adapter keeps these references on the
EDT without importing or registering an add-on. Native Java tests cover
initial advertisement, case-insensitive replacement, removal and clear.
Ten focused C# IPC tests passed. The complete C# regression run passed all
407 tests with zero failures or skips and the Release build returned zero
warnings and errors. The preceding inspection increment passed all 406 tests.

Live PF2E read-only discovery verified `ca.pz2e` version 0.16.0, with a
server-advertised MD5 matching the available local MTLib archive. The
archive contains 57 MTScript and 171 JavaScript files. Static analysis of
all 215 live button definitions found 211 with framework call hints, all
matching filename-derived MTScript or literal JS registration candidates;
139 mention `currentToken`. Repeated inventory and context queries matched
the baseline and the persistent session disconnected cleanly. Actual
registration and callable behavior remain unverified. See
[framework dependency discovery](docs/PROTOCOL.md#native-add-on-reference-and-framework-dependency-discovery).

## Milestone 7.2g.2 - Native macro inspection

Added `inspect_macro` to the persistent Java adapter and C# console. The
scoped lookup validates native identity and returns all 19 native button
definition fields, including source and execution flags, together with
token ownership, current adapter context and lexical dependency hints.
The native Java suite and nine focused C# IPC tests passed. Live inspection
of campaign, GM and token definitions returned all 19 fields, and repeat
queries confirmed unchanged macro inventory, map/campaign summaries and
adapter selection. The single persistent session shut down gracefully.
No macros or framework functions were invoked. See [inspection protocol](docs/PROTOCOL.md#native-macro-inspection-ipc-72g2).

## Milestone 7.2g.1 - Native macro enumeration

Added GM-only `list_macros` IPC and C# console support for campaign, GM,
token, library-token and selection-context inventories. Native getters run
on the existing EDT with campaign reconciliation guards. Metadata preserves
native identities and duplicate labels without returning command source.
Global preferences, add-on and built-in scripts, dynamic functions and
actual invocation context remain unavailable. See [protocol findings](docs/PROTOCOL.md#native-macro-enumeration-ipc-72g1).

The native Java regression suite, including enumeration scopes, duplicate
labels, distinct lookup and button indexes, empty campaign, invalid request,
and full synthetic campaign DTO/selection preservation, passed. All 405 C#
tests passed with zero failures or skips. The Release build succeeded with
zero warnings and errors. The original JAR retained the pinned SHA-256.

Live read-only validation used a single persistent GM connection to the
PF2E development campaign. Enumeration returned 1 campaign button, 50 GM
buttons and 164 ordinary token buttons, with zero library-token buttons.
The empty-selection context returned 51 entries and a selected-token context
returned 79. Repeated inventory, campaign and map summaries and adapter
selection matched the baseline. The owner confirmed the human GM map and
selection remained unchanged. Connected status and graceful disconnection
were verified. No macro was executed or campaign mutation performed.

## Milestone 7.2f - Native map and token selection

Added a Java-owned current map and native per-zone SelectionModel, with
selection IPC operations and ordered asynchronous selection_changed events.
Selection is client-local, with authoritative map/token validation and
invalidation on campaign events. A pinned SelectionModel overlay avoids
renderer-dependent fog checks for native GM ownership. C# exposes the five
operations through the persistent adapter process and console.

Java native selection and lifecycle scenarios and seven focused C# IPC tests
passed. All 404 C# regression tests passed with zero failures or skips; the
Release build succeeded with zero warnings or errors.

Live testing connected to the authorized development campaign with a single
Java-owned GM connection, switched between two maps, selected a single token,
selected two other tokens together, and cleared the selection.
Each selection was verified by a follow-up query; six selection events and
a heartbeat were received. The final status reported connected with zero
windows and campaign queries remained available. The owner observed that
the human GM's current map and selection remained unchanged. No live
campaign modifications were performed.

## Milestone 7.2e — Native campaign event synchronization

The persistent Java adapter now applies campaign, map, token, initiative
and roster events to the native models on the EDT. Map and token changes
emit compact IPC notifications. Drag previews remain renderer interaction.
Committed token positions arrive through native token updates. The native
overlay adapts renderer dependencies for light and fog updates. Existing
campaign queries expose current summaries, with focused token and
initiative queries added. C# delivers ordered asynchronous notifications
independently of request/response correlation.

A missing token update or ambiguous initiative occurrence requests an
authoritative native map replacement. Campaign queries are suspended until
reconciliation completes. Unresolvable or unsupported state changes and
targeted peer execution retain terminal guards. Native protocol events have
no sequence or revision identifier.

Six focused C# IPC tests and all 403 C# regression tests passed
with zero failures or skips. The Release build succeeded with zero warnings
and errors. The Java tests exercised native ordered event dispatch, map and
campaign replacement, token creation and deletion, movement, property
preservation, initiative, roster, chat, map reconciliation, unknown and
malformed event guards, cancellation and authentication rejection. The
original application JAR retains its pinned SHA-256 hash.

The designated development server was observed over separate bounded
read-only connections of 120, 300 and 60 seconds. During owner gameplay
in the five-minute window the native session received movement, token,
map, initiative and chat events while remaining connected. In the final
60-second gameplay window the IPC stream reported 2 token moves, 87 token
updates, 3 initiative updates, 3 map updates, 12 chat messages and 3
heartbeats. Follow-up queries reflected changed coordinates, token HP,
and initiative advancing from round 1/current index 4 to round 2/current
index 0. Each window confirmed one Java-owned client TCP connection,
successful shutdown and TCP disconnection. Live token/map creation and
removal and remote-player departures were unobserved in live sessions. Deterministic
fixtures cover these model operations. The owner performed all campaign
changes in the GUI. The last missing-map no-op adjustments were verified
in Java fixtures after the second gameplay window.

See the [native event investigation](docs/HEADLESS-RUNTIME-INVESTIGATION.md#milestone-72e--native-campaign-event-synchronization)
for source evidence, supported messages and remaining limitations. Owner
review is pending before selection context or macro execution work.

## Milestone 7.2d — Persistent native runtime and C#/Java integration

The console now defaults to the Java-owned persistent GM session. Added
an asynchronous NDJSON process boundary with correlated requests, native
read-only queries, readiness and event delivery, and graceful shutdown.
The existing C# protocol implementation is available via explicit legacy
mode. The native overlay, original JAR, and Stage 1 entry point are retained.
Incremental map/token updates and macro execution remain deferred.

Final validation passed the five focused C# IPC tests and all 402 C#
regression tests, with zero failures or skips. Release build succeeded
with zero warnings and errors. Java focused native initialization, query
and lifecycle tests passed. Read-only development validation confirmed
the native GM role, one map and five token summaries, two heartbeat events
during a 45-second observation, a single Java-owned TCP connection, and
clean process exit and TCP disconnection. The original application JAR
retains its pinned SHA-256 hash.

## Milestone 7.2c — Stage 1 native headless GM runtime (owner review)

Added a separate Java 21 adapter in `src/MapTool.Headless.Java` using the
existing pinned MapTool 1.18.9 JAR and installed dependencies. A targeted
source patch overlays only the native classes needed to bypass graphical
startup, authenticate, initialize the native campaign and close the session.
The original JAR remains byte-for-byte identical. C# implementation is unchanged.

Read-only development validation received GM authorization, confirmed the
server roster role, and received the same campaign, map and five token IDs
as the C# snapshot. Strict Java headless mode reported zero top-level windows.
The 45-second observation produced two native heartbeat submissions and two
outbound frame completions. Process exit and TCP disconnection were verified. No campaign mutations or macros were authorized or invoked.
Release C# build succeeded with zero warnings and errors. Full regression
passed 397 tests with zero failures or skips. Java focused tests covered
configuration, native initialization, initial campaign dispatch, absent
windows, shutdown, cancellation and native authentication rejection.
See the [Stage 1 results](docs/HEADLESS-RUNTIME-INVESTIGATION.md#stage-1-native-gm-runtime)
for the remaining runtime boundaries.

## Milestone 7.2b — Headless runtime and native interaction investigation

The pinned Java source and application bytecode establish native pre-render
HTML capture and macro-link submission boundaries, alongside a separate
synchronous input() path. The recommended next experiment is a dedicated
adapted Java GM process with isolated context and native execution, using
a harmless static HTML form and callback. Display-free initialization and
dynamic WebView compatibility remain unverified. See the
[7.2b investigation](docs/HEADLESS-RUNTIME-INVESTIGATION.md).

Validation: JAR hash verified, all seven embedded schemas match vendored
copies, eight native classes disassembled, Release build succeeded with
zero warnings and errors, and full regression passed 397 tests with zero
failures or skips. No runtime implementation or live campaign activity.


## Milestone 7.2 — Owner architecture decision and native context investigation

The owner accepted Phase A and approved the architectural direction of
adapting native MapTool client functionality for headless GM operations.
The [architecture decision](docs/ARCHITECTURE.md#native-client-functionality-preservation)
preserves the native macro interpreter, framework behaviour, independent
client selection and authoritative campaign state.

Pinned source and JAR inspection confirmed a reusable per-zone
`SelectionModel` with programmatic replace, add and remove operations, and
native MTScript functions for selection and current-map changes. The native
macro interpreter and JavaScript APIs obtain context from the executing
client's current renderer and variable resolver. The native Java client,
connection and interpreter provide reusable functionality, but the stock
startup, button execution and numerous runtime services depend on the
graphical frame. The existing C# protocol session has no local Java
interpreter. Candidate integration boundaries and remaining technical
questions are documented in [native headless execution context investigation](docs/PROTOCOL.md#native-headless-execution-context-investigation).

The implementation approach remains at the owner checkpoint. No runtime,
macro execution API, dependencies, live server connection or campaign
changes were introduced by this investigation.

Validation: Release solution build succeeded with zero warnings and errors;
`git diff --check` passed. No code or test changes were made at this checkpoint.

## Milestone 7.2 — Native macro execution (Phase A, owner review)

Investigated the pinned MapTool 1.18.9 GUI and peer execution paths, with
source, JAR bytecode and embedded schema verification. GUI macro buttons
execute using the client's native runtime. The native `ExecLinkMsg` and
`ExecFunctionMsg` are forwarded to other connected clients, which filter
recipients and may execute on their local runtime. The server forwards the
messages without executing their contents or returning a completion response.
Macro links resolve labels rather than button IDs and use the receiving
client's map and token context. The available local PF2E framework source
demonstrates dynamically registered functions, GUI forms and callbacks.

The existing session cannot establish the exact macro-button invocation and
receiving execution context through the native protocol alone. Owner selected
the Phase A review boundary. No execution implementation, live server
connection, macro creation or execution was performed for this investigation.
The technical findings and candidate execution architecture are documented in
[native macro execution investigation](docs/PROTOCOL.md#native-macro-execution-investigation).

Validation: four existing focused macro-discovery cases and the full
397-test regression baseline passed, with zero failures or skips. The
Release build succeeded with zero warnings and errors, and
`git diff --check` passed. No execution-specific automated tests were
introduced because the owner stopped the milestone before implementation.

## Milestone 7.1 — Token targeting and macro discovery

Pinned MapTool 1.18.9 source and schemas confirm that native token, campaign
and GM macro buttons include command definitions in the campaign snapshot.
The persistent session now supports session-local token selection by map and
token IDs, scoped macro summaries with label filtering, and individual native
definition inspection. Library-token candidates and advertised add-on library
references can also be listed. Native macro and add-on reference change
events update the working cache. Map reconciliation covers macro properties.
See [protocol findings](docs/PROTOCOL.md#token-targeting-and-macro-discovery).

Read-only validation on the shared GM development server used a distinct
GM identity and the existing environment credential. The campaign snapshot
contained one map and five tokens. Four
creature tokens exposed 32, 31, 28 and 32 native buttons respectively. One
library token had no macro buttons. The campaign and GM panels exposed one
and fifty buttons respectively, and the handshake advertised one add-on
library. Individual definitions were inspected from all four creature tokens
and both panels. Both validation sessions closed cleanly, and the validation
process and client TCP connections were absent afterward. No unexpected protocol
messages were reported. No macro execution or campaign mutation occurred.
GUI comparison is pending because no MapTool application window was visible
in the execution environment.

Validation passed all four focused cases and all 397 regression tests (393
baseline plus four), with zero failures or skips. The Release solution build
succeeded with zero warnings and errors, and `git diff --check` passed. A
temporary validation-project restore encountered an SSL error retrieving
NuGet vulnerability data. The solution was restored in locked mode with
NuGet auditing disabled for that invocation only, using the existing cached
packages. Dependency specifications and lock files were unchanged.

Add-on script assets, dynamic framework functions, input contracts, macro
execution and MCP transport remain deferred. GUI comparison and owner review
were pending at the original implementation boundary. The owner subsequently
confirmed 7.1 was validated in the Milestone 7.2 request.

## Milestone 6.4c — Receive-loop fairness and final integration verification

The original independent audit classified F7 as a low-severity reliability
risk. When a receive task and an operation request were both ready,
`Task.WhenAny` preferred the receive task. Continuously buffered input could
delay queued operations indefinitely, before their refresh deadline began.
The audit requested a simulated traffic reproduction, bounded scheduling
fairness with preserved event ordering, and refresh, chat and mutation
progress alongside heartbeat maintenance.

A deterministic simulated TCP burst reproduced the finding. Before the fix,
refresh, chat and property mutation requests waited for all 33 events;
cancellation during the burst stopped the session before the queued refresh
was sent. Ready receive and operation tasks now alternate when both are
eligible. Heartbeats keep priority, and cancellation and active refresh
deadlines are checked before processing another turn. One loop owns reads,
writes and ordered cache updates. A map replacement already decoded before
sending a refresh request is applied as an event and cannot prematurely
complete that request. No new native message semantics or correlation
mechanism are introduced. The internal heartbeat time provider allows tests
to trigger the existing 20-second tick deterministically.

Six new F7 cases exercise queued refresh, chat, differently cased property
mutation, cancellation, heartbeat priority and a pre-request buffered map
replacement. Requests progress during the burst, cache event order is
preserved, and authoritative refresh coordination remains serialized.
Scheduling fairness bounds receive-loop turns. Large frame decoding,
reconciliation, writes and synchronous observation or diagnostic callbacks
still take their existing processing time; callbacks must return promptly.
The existing terminal handling of callback and protocol exceptions remains.

F9 was the coverage finding for differently cased property authorization
and concurrency checks, historical results after disconnection or subsequent
changes, unexpected post-transmission failures, interruption between indexed
initiative writes, definite pre-write failures, cancellation versus timeouts,
recoverable validation errors, console input termination and sustained
inbound traffic. The earlier remediation tests cover these contracts:

- `PersistentPropertyLookupIsCaseInsensitiveAndRechecksConcurrentValue` and
  `PersistentPropertyRejectsConcurrentChangeDuringConfirmationWithDifferentNameCase`.
- `PersistentMutationClassifiesTransmissionFailures` covers size rejection,
  first and partial writes, verification write failures, and malformed
  protocol or application responses with local transmission progress retained.
- `PersistentMutationPreservesHistoricalObservation` covers movement, properties
  and initiative, including disconnection, intervening events, no-op and decline.
- `PersistentQueuedMutationCancellationPreventsFirstWrite`,
  `PersistentCancellationDuringMutationWriteRetainsUncertainty` and the
  persistent interrupted mutation tests exercise cancellation, timeout and
  disconnect across transmission and verification.
- `PersistentCombinedOperationsPreserveStateAndClassifyInterruption` exercises
  interleaved refresh, movement, chat, initiative and property operations,
  unrelated map updates, heartbeats and uncertain interruption.
- `InteractiveConsoleObservesTerminationAndDrainsPendingInput`,
  `InteractiveConsoleCtrlCCancelsOutstandingOperationAndDisposes` and
  `InteractiveConsoleDoesNotRecoverFromProtocolFailure` exercise the session
  and console lifecycle together.

Three additional F9 cases run the interactive console through an approved
simulated mutation, a concurrent incoming event and cancellation, remote
EOF or malformed protocol during verification. They assert preserved uncertainty,
cache invalidation, terminal completion and no subsequent command. The existing
console recovery test now continues from invalid targets through a cached query,
explicit refresh and successful mutation on the same session before clean quit.
No separate production defect was found in these integration paths.

Validation: 10 focused cases passed (nine new cases and one extended case). Milestone 6.4
is complete.
The complete regression suite passed all 393 tests (384 baseline plus nine),
with zero failures or skips. The Release solution build succeeded with zero
warnings and errors. `git diff --check` passed. The earlier broader focused
run passed 104 tests before the final pre-request map replacement guard was
added; the full regression suite includes the final guard and its test.

The channel-2 GM/player GUI visibility observation in 6.4b.4 remains the
owner-observed evidence. No additional live server work was needed or
performed. Native refresh correlation and atomicity limitations remain as
recorded in the [protocol documentation](docs/PROTOCOL.md#persistent-session-lifecycle).

## Milestone 6.4b.4 — Cancellation and interactive console lifecycle

Remediated reliability audit findings F4, F6 and F8. The persistent receive
loop previously treated cancellation of its linked refresh deadline as a
timeout even when the caller had cancelled. Requests now retain the original
caller token separately from linked deadlines. Cancellation before mutation
transmission remains definite, and cancellation during or after a possible
write retains the existing uncertainty exception and local transmission
progress. Actual deadlines retain timeout classification. A cancelled
outstanding refresh still invalidates the session. The console diagnostics
identify cancellation and timeout as causes of uncertain outcomes. Existing
verified and unconfirmed historical result contracts are preserved.

Interactive input now uses cancellable terminal key polling with basic
line entry and backspace editing. The lifecycle coordinates input with
session completion, cancels and drains pending input, observes failures
and awaits socket cleanup. Normal quit and Ctrl+C use the same shutdown
path. Command syntax and known map, token, index and target validation
failures permit subsequent commands. Protocol integrity failures,
disconnection, uncertainty and unexpected errors retain terminal handling.
Native terminal line history and cursor navigation are limitations of the
new basic input reader. Interactive mode continues to require a terminal.

Ten new deterministic loopback cases cover cancellation before baseline
completion and during a mutation write, pending console input on remote EOF
(including simultaneous input failure), invalid syntax and identifiers
followed by valid commands, Ctrl+C during a refresh, normal quit and
terminal protocol errors. The two existing queued-cancellation cases now
assert cancellation with the original token. Existing post-transmission
cancellation and timeout cases assert the retained cause and diagnostics.
The fixtures preserve F2 transmission tracking and F3 result observation
coverage. F7 remains a separate receive-loop fairness investigation.

Validation: 19 focused tests passed with zero failures or skips. The complete
regression suite passed all 384 tests (374 baseline plus 10 new cases), with
zero failures or skips. The Release solution build succeeded with zero
warnings and errors. `git diff --check` passed.

Separate live chat observation: the client authenticated as GM using
a distinct GM identity and transmitted one existing native channel-2
message, "Milestone 6.4b.4 channel 2 visibility test". The owner confirmed
the message appeared in the GM GUI and was absent from the independent player
GUI. The test client quit with exit code 0, reported TCP closure and its
local connection was observed in `TIME_WAIT`. Native delivery has no
acknowledgement, and GUI visibility does not establish confidentiality.
No channel changes, token or initiative mutations, campaign saves or
macro operations were performed.

## Milestone 6.4b.3 — Verified result preservation

Remediated reliability audit finding F3. Persistent token and initiative
mutation results previously read the current cache after authoritative
verification, allowing intervening events or session termination to replace
the result observation or prevent result construction. Mutation refresh
callbacks now capture independent campaign DTOs under the existing session
lock during reconciliation. Verification fields and result state use the
same observation; results remain accessible after session shutdown.
No-op and declined outcomes use the initial observation, and initiative
concurrency rejections use the pre-send recheck. Current-state queries
continue to reject inactive sessions.

The existing public result contracts are preserved. A full clone is captured
for each observation that may be returned, including token verification
polls that may supply the existing unconfirmed timeout result. Initiative
verification captures a full clone only on a matching response; token
pre-send rechecks still clone only the target token. Ordinary refresh and
query paths retain their existing allocation behavior. No new session
synchronization mechanism or native protocol behavior was introduced.

Twelve new loopback cases cover movement, property and initiative results
with deterministic continuation gating across verification followed by EOF,
incoming token changes before and after result construction, no-op followed
by EOF, and declined confirmation with cancellation. They also verify result
consistency, detached ownership and rejection of current queries after
closure. Existing F2 and F5 tests retain pre-transmission failure and
post-transmission uncertainty coverage. No outstanding audit finding was
required to resolve F3; findings F4, F6, F7 and F8 remain separate.

Validation: 70 focused tests passed, including the 12 new cases and
existing persistent and standalone transmission/uncertainty tests.
The complete regression suite passed all 374 tests (362 baseline plus
12 new cases), with zero failures or skips. The Release solution build
succeeded with zero warnings and errors, and `git diff --check` passed.
No live server or owner GUI verification was performed, and no live
campaign was mutated.

## Milestone 6.4b.2 — Transmission and uncertainty classification

Remediated reliability audit findings F2 and F5. Persistent token and
initiative mutations reuse the standalone initiative transmission tracker
and the frame stream's write-start notification. A failure before the
first mutation frame starts writing is definite. Persistent uncertainty
exceptions retain the original failure and report completed and planned
local mutation writes and uncertain delivery of an in-progress frame.
Authoritative verification still establishes the operation's result.
Missing mandatory zones are rejected explicitly, and unexpected comparison,
application-processing and observation exceptions during verification retain
the uncertain outcome. Terminal protocol failures invalidate the session
cache and no mutation is automatically retried.

Seventeen new deterministic cases exercise size rejection, queued
cancellation, first-frame and partial indexed-update failure, refresh
transmission failure after all mutation writes, malformed zones, duplicate
token identifiers, application frame failures and observation callback
exceptions. The loopback fixtures verify terminal cache inaccessibility,
expected frame counts and EOF without retries. The queued cancellation
fixture observes the existing request signal while holding the receive
loop at an established boundary. No production test hooks were added.
Findings F3 and F4 remain separate remediation work.

Validation: 19 focused tests passed, including two existing standalone
transmission cancellation tests. The complete regression suite passed all
362 tests (345 baseline plus 17 new cases). The Release build succeeded with
zero warnings and errors, and `git diff --check` passed. No live campaign
verification or mutations were performed. Serialization and compression
exceptions share the pre-write path with size rejection but were not
independently fault-injected. Native server application remains distinct
from local transmission progress.

## Milestone 6.4b.1 — Native property matching correctness

Remediated reliability audit finding F1. Persistent and standalone property
mutations now use native case-insensitive property-name matching for current
values, no-op detection, confirmation rechecks, results and authoritative
verification. The requested spelling is still sent to MapTool, absent and empty
properties remain distinct, and unrelated properties are preserved.

The persistent concurrency regression starts with `HP = 25`, requests
`hp = 20`, and synchronizes the simulated server change to `HP = 15` with
the confirmation callback. The post-confirmation authoritative refresh
causes `MutationTargetValidationException`, preserves `HP = 15` and unrelated
properties in the cache, and the server observes EOF without any mutation
frame. Earlier attempts added a second differently cased key to the protobuf
map instead of replacing the existing native property, leaving the original
value visible to the lookup. Closing the fixture or waiting for rejection
then caused cancellation or connection loss during attempted verification.
The corrected fixture requires no production changes or timing delays.

Validation: 10 focused property and related persistent-operation tests passed.
The complete regression suite passed all 345 tests. Release build succeeded
with zero warnings and errors, and `git diff --check` passed. No live campaign
mutations were performed.

Historical records describe the evidence available at each milestone. Later findings are identified where they supersede earlier observations. Current usage is in [README.md](README.md), native semantics in [docs/PROTOCOL.md](docs/PROTOCOL.md), and upcoming work in [BACKLOG.md](BACKLOG.md).

## Milestone index

- [4.1](#milestone-41--token-movement), [4.2](#milestone-42--token-property-update), [4.3 and child milestones](#milestone-43--initiative-management)
- [Message size limit correction](#message-size-limit-correction), [environment-variable authentication](#environment-variable-authentication)
- [5.1](#milestone-51--incoming-chat), [5.2a](#milestone-52a--authoritative-token-inspection), [5.2](#milestone-52--battlefield-synchronization), [5.3](#milestone-53--observation-and-diagnostics), [5.4](#milestone-54--cache-reconciliation-diagnostic)
- [6.1](#milestone-61--persistent-session-foundation), [6.2](#milestone-62--interactive-read-only-commands), [6.3a](#milestone-63a--persistent-token-mutations-and-outbound-chat), [6.3b](#milestone-63b--persistent-initiative-operations), [6.3c](#milestone-63c--combined-persistent-session-mutation-validation)
- [6.4 reliability audit](#milestone-64c--receive-loop-fairness-and-final-integration-verification), [F1](#milestone-64b1--native-property-matching-correctness), [F2/F5](#milestone-64b2--transmission-and-uncertainty-classification), [F3](#milestone-64b3--verified-result-preservation), [F4/F6/F8](#milestone-64b4--cancellation-and-interactive-console-lifecycle)
- [7.1](#milestone-71--token-targeting-and-macro-discovery), [7.2 Phase A](#milestone-72--native-macro-execution-phase-a-owner-review), [7.2b](#milestone-72b--headless-runtime-and-native-interaction-investigation), [7.2c](#milestone-72c--stage-1-native-headless-gm-runtime-owner-review), [7.2d](#milestone-72d--persistent-native-runtime-and-cjava-integration), [7.2e](#milestone-72e--native-campaign-event-synchronization), [7.2f](#milestone-72f---native-map-and-token-selection), [7.2g.1](#milestone-72g1---native-macro-enumeration), [7.2g.2](#milestone-72g2---native-macro-inspection)
- [Native runtime increments and commit trail](#native-runtime-implementation-checkpoint)
- [Codex-assisted live testing](#codex-assisted-live-testing-capability)

## Milestone 4.1 — Token movement

Recorded live test procedure:

The authorized MapTool 1.18.9 development-server check used the legacy
move command below. Historical command templates use the neutral
[connection variables](README.md#console-examples) and substituted campaign
identifiers. The original validation was owner-authorized.

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --move-token --map-id '<target-map-id>' --token-id '<movement-token-id>' --x 600 --y 500
```

Check the displayed map, token name and current/requested coordinates. Press
`Y` to send the move or `N`, Enter or Escape to cancel. The program reports
success only after the server returns the requested coordinates in a targeted
map refresh.

## Milestone 4.2 — Token property update

Milestone 4.2 passed owner live validation against MapTool 1.18.9. Participant B's `HP` property was changed from `40` to `25` using the native
`setProperty` command. The authoritative map refresh confirmed `25`, and the
owner independently verified the value in the MapTool UI.

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --set-token-property --map-id '<target-map-id>' --token-id '<participant-B-id>' --property-name HP --property-value 25
```

Check that the displayed token is participant B, the current raw value is `40`, and the
requested value is `25`. Press `Y` to apply it, or `N`, Enter or Escape to
cancel. MapTool treats the property name as a string key and this client treats
the value as an uninterpreted string.

## Milestone 4.3 — Initiative management

Milestone 4.3 — Initiative Management is complete. Automated regression
verification passed all 256 tests, and the Release solution build completed
with zero warnings or errors. The final controlled live protocol regression
passed all 15 authorized operations across the seven initiative operations,
including both repeated no-op cases. The original target-map initiative state
was restored and the unrelated map initiative state remained unchanged. The owner also
observed live MapTool GUI changes during development, including initiative
movement, holding and unholding, and connection and disconnection. Automated
failure scenarios were not all reproduced live; automated, live protocol and
owner GUI observations are separate evidence.

The final live regression logged a transient initiative round transition from
2 to -1 and back to 2 during descending sort. The final authoritative state was
correct; the cause of the intermediate transition remains unverified.

### 4.3.1 — Advancement

Milestone 4.3.1 passed owner live protocol validation on the authorized
target map. Participant A at round 1, entry 2 advanced to participant C at
round 2, entry 0. Participant C at round 2, entry 0 then advanced to
participant B at round 2, entry 1. Both operations received authoritative server confirmation,
and all three initiative entries were retained. This records protocol
validation only; no independent UI verification is claimed. The command used
for the first advancement was:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --advance-initiative --map-id '<target-map-id>'
```

Review the displayed current and proposed entries before pressing `Y` to
advance, or `N`, Enter or Escape to cancel. Success is reported only after the
authoritative refresh confirms the new initiative state.

### 4.3.2 — Entry management

Milestone 4.3.2 passed owner live server validation on the authorized target
map. The owner added an additional token with initiative value `10`.
Authoritative refresh confirmed the entry, holding `false`, and an increase
from three to four entries while round 2 and participant B at active index 1
remained unchanged. The owner then removed the additional token. Authoritative refresh confirmed
the count returned to three with round and active entry unchanged. Both
sessions disconnected cleanly. These results confirm server state; no
independent UI verification or live confirmation of the additional token's retained
properties was claimed from those operation sessions. In the owner's final
campaign snapshot, the additional token remained on the target map after removal from initiative. The
owner confirmed its token ID, coordinates and all raw properties were
unchanged: HP `55`, AC `20` and Dexterity `20`. Initiative contained the
original three entries, round remained 2, and participant B remained active
at index 1.
This snapshot confirms the retained token data and restored initiative state;
no independent UI verification is claimed.

First retrieve the campaign snapshot and identify the additional token ID on the target map:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60
```

Then replace `<additional-token-id>` with that token's ID to
add it with initiative value `10`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --add-to-initiative --map-id '<target-map-id>' --token-id '<additional-token-id>' --initiative-value 10
```

Remove that same entry (and any duplicate initiative occurrences) with:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --remove-from-initiative --map-id '<target-map-id>' --token-id '<additional-token-id>'
```

### 4.3.3 — Initiative value editing

Milestone 4.3.3 passed owner live protocol validation on MapTool 1.18.9. The
snapshot showed participant B at `13.11`; the owner changed the value to `13.2` and
restored it to `13.11`. Both mutations received authoritative server
confirmation. Fractional values were retained without rounding or
reformatting. Participant B remained active at index 1 in round 2, and initiative order,
unrelated values and holding flags were preserved. Token names and IDs
displayed correctly, and both sessions disconnected cleanly. This records
server and console verification; no independent UI verification or live
duplicate-entry testing is claimed.

To confirm participant B's current value, retrieve the snapshot:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60
```

Set participant B's value to `13.2`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --set-initiative-value --map-id '<target-map-id>' --token-id '<participant-B-id>' --initiative-value 13.2
```

Restore participant B's value to `13.11` with:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --set-initiative-value --map-id '<target-map-id>' --token-id '<participant-B-id>' --initiative-value 13.11
```

### 4.3.4a — Sorting

Milestone 4.3.4a passed owner live protocol validation against MapTool 1.18.9.
Ascending and descending sorting both succeeded. Two already-sorted requests
were recognized without sending an update. Fractional initiative `13.11` was
preserved, as were entry count, holding flags and round. Participant A remained the
active entry when ascending sorting moved it from index 2 to index 0. The
server authoritatively verified every mutation. This records protocol
validation; no separate UI verification is claimed. Manual initiative
reordering is covered separately under Milestone 4.3.4b.

### 4.3.4b — Manual reordering

Milestone 4.3.4b passed owner live protocol validation against MapTool 1.18.9.
The owner moved active participant A from index 0 down to index 1; participant B became active
at index 0 and the server confirmed the change. The owner then moved non-active
participant A from index 1 up to index 0; participant B remained active and moved to index 1,
again with server confirmation. Both moves preserved round 2, initiative
values, holding flags and entry count. Final order was participant A (`12`), participant B
(`13.11`, active) and participant C (`22`). This records owner live protocol
validation; no separate UI verification is claimed.

### 4.3.5 — Holding

Milestone 4.3.5 passed automated regression verification and the final
controlled live protocol regression against MapTool 1.18.9. Holding true,
repeated holding true (no-op), and holding false were authoritatively verified;
the complete initiative baseline was restored afterward. The owner observed
holding changes in the MapTool GUI during live development validation.

## Message size limit correction

MapTool 1.18.9 uses a four-byte big-endian compressed frame length followed by
Zstandard data. Its [`ConnectionSuccessfulMsg`](third_party/maptool/1.18.9/proto/handshake.proto)
includes game data and add-on
library metadata as well as the assigned role. A PF2E framework development
campaign produced an authentication response of approximately 8.1 MiB compressed
and a declared 53 MiB protobuf body, exceeding the original 16 MiB decompression
limit. The client now uses independent limits throughout authentication,
snapshots, watch mode and mutations:

Validation of this correction completed a Release solution build with zero
warnings or errors and passed all 261 automated regression tests. Synthetic
fixtures cover a successful authentication response above the former 16 MiB
limit, independent limits and exact boundaries, rejection diagnostics and
configuration validation. With the new defaults, a read-only snapshot of the
PF2E development campaign authenticated as GM, received `SetCampaignMsg`,
enumerated one map with zero tokens and closed cleanly (exit code 0). Nonempty
token enumeration in that campaign remains unverified. No live mutations or
owner GUI verification were performed for this correction.

## Environment-variable authentication

Environment-variable authentication has been live validated by the owner
against MapTool 1.18.9: the console authenticated as GM without prompting,
retrieved the campaign snapshot, and disconnected cleanly.

## Milestone 5.1 — Incoming chat

Milestone 5.1 passed four focused chat tests and the complete 265-test
regression suite. The Release build completed with zero warnings or errors and
`git diff --check` passed. In owner-observed live PF2E watch validation, HTML
combat cards rendered readable text with sender and numeric channel metadata.
Attack names, traits, dice calculations, damage types and additional effects
were preserved. Damage announcements were correlated with observed HP changes.
Identical combat cards and damage announcements arrived on channels 8 and 2.
Both are preserved. At this milestone native channel semantics still needed investigation before any filtering or deduplication. Milestone 6.3a later established the channel meanings and GUI-side filtering; see [chat delivery](docs/PROTOCOL.md#chat-delivery-and-confidentiality). The owner ended the manual watch with Ctrl+C and
confirmed TCP disconnection. Agent-driven watch process cleanup requires a
bounded run and verified process exit and disconnect.

## Milestone 5.2a — Authoritative token inspection

Live PF2E validation inspected two NPC tokens on the same map using one
request. The matching response was 31,321 bytes compressed and 227,787 bytes
decompressed, with an observed retrieval time of 8 ms. Authentication,
inspection and TCP closure succeeded, and the process exited with code 0.
Only token summary lines were retained from the live console output.
The owner accepted Milestone 5.2a and confirmed manual live inspection.
Milestone 5.2a passed nine focused inspection cases and all 274 automated
regression tests. The Release solution build completed with zero warnings
or errors.

## Milestone 5.2 — Battlefield synchronization

Milestone 5.2 uses hybrid synchronization: the watch cache maintains essential
battlefield information, and authoritative inspection provides complete current
token DTOs before gameplay decisions. Movement preview messages are recognized
as transient information and leave committed coordinates untouched. Subsequent
token replacements also reconcile movement reversions.

Milestone 5.2 completed 28 focused inspection, cache and watch tests and the
full 280-test regression suite. The Release build completed with zero warnings
or errors and `git diff --check` passed. The cache changes were validated using
synthetic protocol fixtures; live verification remains the accepted 5.2a
read-only inspection.

## Milestone 5.3 — Observation and diagnostics

Owner live validation of Milestone 5.3 passed in normal and verbose modes
against the PF2E development campaign. Normal mode summarized the initial
snapshot and large properties, preserved meaningful changes and intermediate
updates, suppressed unchanged assignments and movement previews, and showed
committed movement, framework chat and encounter lifecycle changes. Verbose
mode showed complete property values, unchanged assignments and transient
movement previews. Both modes sustained their connections and disconnected
cleanly with Ctrl+C. Temporary negative TempHP values were observed before
the framework returned TempHP to zero and reduced regular HP; these are
intermediate observations, not settled outcomes, and watch presentation does
not calculate game-specific damage.
Automated validation passed 39 focused cases and the full 287-test regression
suite. The Release build completed with zero warnings or errors and
`git diff --check` passed.

## Milestone 5.4 — Cache reconciliation diagnostic

Owner live validation passed against the PF2E development campaign. Five
authoritative refreshes completed within one authenticated connection:
the initial baseline reported zero differences; initiative advancement,
movement, Haste and active effects reported three; movement, attacks and
damage reported three; creature death and initiative removal reported zero;
and token editing, initiative changes and token deletion reported zero.
All six reported differences involved fields without incremental handlers:
notes, gm_notes and gm_name. For both affected tokens, the values
differed only between absent and empty string representations. The exact
cause is unverified, and the owner accepted these metadata differences as
non-blocking. No tracked gameplay-field discrepancies were reported.

Live observations confirmed committed movement including negative
coordinates, spell effects and large raw property changes, damage and
intermediate temporary HP updates, initiative advancement and removal,
creature death, token editing and deletion, repeated authoritative refreshes
within one authenticated connection, and clean disconnection. The results
support maintaining a working cache through native incoming events, fetching
authoritative map state when needed, comparing and reconciling that cache,
preserving complete underlying state, and leaving game-specific mechanics to
the existing MapTool framework. No incremental handlers are planned solely
to eliminate the observed metadata representation differences.

At Milestone 5.4, token creation, deliberate changes to populated GM metadata and consecutive
refreshes without intervening gameplay had not been explicitly demonstrated.
They remain additional validation opportunities, not completion blockers.

Subsequent Milestone 6.1 validation completed the quiet consecutive refresh scenario. Token creation and deliberate changes to populated GM metadata remain additional validation opportunities.

## Milestone 6.1 — Persistent session foundation

Automated verification passed 22 focused cases and all 301 regression tests,
including the eight new persistent session cases. The Release solution build
completed with zero warnings or errors and `git diff --check` passed.

Owner live validation passed for repeated authoritative reconciliation with intervening gameplay, zero differences on repeated quiet refreshes, verbose observations, heartbeat maintenance, graceful cancellation and remote disconnection. The accepted absent-to-empty differences for notes, gm_notes and gm_name remain non-blocking. Committed as `6edaead68a12f6af262986f15d15741e222d2178`.

The owner validation procedure used the [reconciliation commands](README.md#cache-reconciliation-diagnostic) against the PF2E development server.
Observe normal gameplay events, press R repeatedly (including twice during a
quiet interval), continue gameplay between requests, then press Q. Repeat
with Ctrl+C to check cancellation and append `--verbose` to exercise verbose
observations. For remote disconnection, use a fresh diagnostic connection and
disconnect that client from the native server, if available, while it is
waiting for input. The diagnostic reported connection loss and returned
control to PowerShell without manual termination. The protocol API rejects
snapshot and refresh requests after shutdown, as covered by simulated-server
tests. Repeated refreshes without intervening gameplay returned zero
differences, and gameplay continued between repeated reconciliations.

## Milestone 6.2 — Interactive read-only commands

Automated validation passed all 301 tests, including cache query independence,
partial token misses, empty/absent results, invalid query inputs and
inactive-session access. The focused persistent-session test also verifies
that reads observe an incoming event and the replacement from an authoritative
refresh. The Release build passed with zero warnings or errors and
`git diff --check` passed.

Codex autonomously performed and passed bounded live validation against
the authorized development server using a distinct GM username and the
existing session-scoped credential. One
authentication and one TCP connection served help, status, map and token
listing, single and multiple token inspection, initiative retrieval and an
explicit refresh. The refresh reported a match; subsequent token and
initiative queries worked. A missing token was reported with found tokens, an
unknown command and unknown map were rejected, and status confirmed the
session remained usable. `quit` produced the session's TCP-closed diagnostic
and the launched client process exited. No campaign mutation was sent. The
server also emitted unsupported `SetLiveTypingLabelMsg` traffic; existing
cache coverage limitations apply.

## Milestone 6.3a — Persistent token mutations and outbound chat

All 309 automated tests passed, with a zero-warning, zero-error Release build.
Controlled live verification used one authenticated GM session on the disposable
development campaign. Four token mutations were confirmed by authoritative map
responses (movement, property change and both restorations), followed by two
confirmed no-op requests. The final explicit refresh matched the cache. The
original coordinates and property value were restored. Four GM chat messages
were transmitted; GUI display was not independently confirmed. The session
maintained its heartbeat, quit successfully, and closed its TCP connection.
The test process exited with code zero and the socket was observed in TIME_WAIT.

Native channel meanings and GUI-side filtering were verified against pinned MapTool source and matching JAR. See [chat delivery](docs/PROTOCOL.md#chat-delivery-and-confidentiality).

## Milestone 6.3b — Persistent initiative operations

Automated validation passed 34 focused cases, including 30 new test cases, and
all 339 regression tests. The Release build completed with zero warnings or
errors and `git diff --check` passed.

Controlled live validation used one authenticated GM connection on the
development server. Ten mutations were authoritatively confirmed: one value
change, both sort directions, both movement directions, holding and its
restoration, participant removal and re-addition, and advancement. Two
repeated requests were confirmed as no-ops. All five original initiative
entries, their order, values and holding flags were restored; round 1 remained
unchanged and the active entry advanced from index 0 to index 1. The initial explicit refresh reported an unexplained difference. This is a
non-blocking observation for future integration and reliability validation.
Its cause has not been investigated. The final explicit refresh matched the cache.
Token listing confirmed all original tokens and coordinates remained present. Six test-action chat
announcements and one completion announcement were transmitted on the native
GM channel; GUI delivery was not independently confirmed. Heartbeat traffic
continued, the client quit with exit code zero, and the TCP connection was
observed in TIME_WAIT.

## Milestone 6.3c — Combined persistent session mutation validation

The original regression baseline passed all 339 tests. Both new focused cases
passed, and the complete regression suite passed all 341 tests. The Release
build completed with zero warnings or errors and `git diff --check` passed.

Two simulated-server integration cases exercise mixed token and initiative
mutations, cached queries, explicit refreshes, GM chat, heartbeat traffic,
an unrelated incoming map event, rejected overlapping chat, a declined property
proposal, a no-op, preservation of the full expected map, and cancellation after
property transmission. The latter confirms an uncertain outcome and cache
inaccessibility after shutdown, even after earlier successful mutations.

The owner authorized the specific target and reversible batch following a
separate read-only discovery connection. The combined validation used one
authenticated distinct GM connection to the development server and the
existing persistent-session API and confirmation callbacks. An initial
authoritative refresh matched the cache. Six mutations were verified in an
interleaved sequence: movement, initiative holding, property modification,
property restoration, holding restoration and movement restoration. Three
no-op requests were confirmed without mutation transmission. The original
coordinates, property value, initiative order, values, holding flags, round
and active entry were restored or preserved. All five tokens remained present.
Movement changed the target's previous X coordinate as observed in authoritative
responses, and the final value also matched its baseline. The final explicit
refresh matched the cache, and the field-level comparison against the original
authoritative map found zero differences.

Three GM chat announcements were transmitted, and two incoming initiative
update events were observed. The native GUI display of chat remains unverified.
The client sent a heartbeat and remained active until graceful disposal. The
authentication count was one, the process exited with code zero and its TCP
connection was observed in TIME_WAIT. No initiative advancement was performed.
The unexplained initial discrepancy from 6.3b did not recur in this batch.

## Codex-assisted live testing capability

- [x] Establish Codex execution of the existing console application against the running development MapTool server.
- [x] Support owner observation of live changes in the MapTool GUI.
- [x] Verify interactive terminal confirmation and owner-scoped mutation authorization.
- [x] Preserve explicit human authorization for campaign mutations.
- [x] Collect authoritative baseline and result snapshots.
- [x] Report protocol results separately from owner GUI observation.

The mandatory live-testing and separate command/campaign authorization requirements remain in [AGENTS.md](AGENTS.md#live-development-server-testing).


## Documentation restructuring maintenance

The documentation was reorganized into seven files to support selective context retrieval while preserving mandatory safeguards, technical findings and historical evidence. The original three files contained an estimated 31,045 tokens and now contain 11,302. Selective milestone initialization is estimated at approximately 3,710 tokens. All 18 unique pinned upstream references were preserved, and all 86 checked internal links and heading references were valid. No implementation changes were made. Token counts are estimates and do not establish measured model allowance savings.
