# Native pathfinding design and isolated proof

This isolated native Java proof of concept calculates a restricted GM
preview of one token's route over a single leg. MapTool 1.18.9
remains the supported runtime. The proof has its own source directory and
launcher, independent of the regular Java overlay and C# console. Route and
movement cost remain deferred for the connected adapter and MCP clients.

## Reuse decision

The 22 December 2026 compatibility assessment compared the standalone MapTool
1.18.9 JAR at revision
[`0016acbddd8958a588caa0c8faaee862420251e9`](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9)
with nightly-20261222 at revision
[`4b9450efb946528609d43d5d239c302e99178159`](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159).
Their verified SHA-256 digests were respectively
`23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9` and
`db2da31448cbebaab95474234adc25521c96d62dcb58a06f82a8ce06fca6543f`.

The source and bytecode assessment found that both versions of
`AbstractAStarWalker` dereference the desktop frame before checking for the
renderer. Simply bypassing that block loses movement topology and fog
preparation. Both versions also contain desktop debug-label mutations.
The A* implementation itself is largely stable. Eleven of the thirteen
reviewed sources match after normalizing license URLs and line endings.

The thirteen sources include the ten under `client/walker`,
`MovementBlockingTopology`, `RenderPathWorker` and `SelectionSet`.
Microsoft OpenJDK 21.0.13.1 was used for isolated `javac -proc:none -encoding
UTF-8` compilation with empty source search and output directories, and only
the named standalone JAR on the classpath.

| Source set | 1.18.9 JAR | Nightly JAR |
| --- | --- | --- |
| 1.18.9 pathfinding (13 files) | Pass, 18 classes | Fail, 3 errors |
| Nightly pathfinding (13 files) | Fail, 3 errors | Pass, 18 classes |
| Existing client (38 overlay, 26 main, 26 test files) | Pass, unchecked-operation note | Fail, 481 errors across 51 files |

All failures returned exit code 1, with cascading errors included. The
cross-version walker errors were in fog and footprint interfaces. Source
comparison also found the frame dependency in 1.19.0-rc.1. The assessment
ran no route searches and established no desktop parity. A version upgrade
would require extensive reconsideration of the client and host overlays,
protocol and security behavior while leaving the frame dependency in place.

The design adapts the pinned native walker and reuses native search,
movement topology, terrain cost and footprint behavior.
The extraction is independent of MCP and follows the direction suggested
in the [upstream walker API discussion](https://github.com/RPTools/maptool/issues/4619#issuecomment-2457930417).
That discussion proposes explicit inputs captured at a stable model boundary,
then calculation serialized against updates for each walker. Desktop waypoint
generation and the separate race in issue #4619 remain outside this change.

## Isolated native contract

The reusable Java parts are the
[two-class walker patch](../src/MapTool.Headless.Java/src/isolatedPathfinding/walker.patch)
and its companion
[`PathPreview.java`](../src/MapTool.Headless.Java/src/isolatedPathfinding/java/net/rptools/maptool/client/walker/astar/PathPreview.java).
They compile together against the pin and share the desktop walker's
existing A* search loop. Neither depends on the MCP application, C#,
the test launcher or the isolation guards. The patch alone is incomplete.

`net.rptools.maptool.client.walker.astar.PathPreview.compute` operates on
an explicitly supplied, exclusively owned synthetic zone, square-grid start
and goal cells, a token footprint, an optional moving-token identifier,
terrain exemptions, native walker metric, a VBL movement policy and work
limits. The caller must detach the zone from any live model and keep the
zone and footprint stable through the synchronous call. Native legacy
getters may normalize local values and caches, so a detached model is
required even when only requesting a preview.

The proof uses restricted movement and a GM viewpoint with fog excluded.
Movement blocking layers (MBL) apply. The caller explicitly selects whether
vision blocking layers (VBL) also block movement. Preparation excludes
the supplied moving token's own masks. Native walls, terrain and footprint
rules remain applicable. Each call owns and closes a fresh walker with
zero initial leg distance and diagonal parity. Existing distance and
cancellation flags on caller points are discarded. The detached walker
omits desktop debug labels and event-bus registration.
The API receives cell coordinates directly and provides no conversion
from unsnapped token positions or desktop selection state. The preview
does not constrain a GM's ability to reposition tokens manually.

The result distinguishes `SUCCESS`, `EXHAUSTED`, `TIMEOUT`, `CANCELLED`,
`WORK_LIMIT`, `INVALID_INPUT` and `GEOMETRY_ERROR`. Only success returns
ordered immutable cells and the native rounded distance in zone units.
Exhaustion is relative to the native search envelope. Pinned native A* can
otherwise return a fallback containing the endpoints and zero distance for
cancellation, timeout or search exhaustion. The search outcome is therefore
captured directly. A valid same-cell zero distance is a separate case.

The proof restricts both search input and search work.

| Input | Supported bounds |
| --- | --- |
| Deadline, expanded nodes | 1–5,000 ms, 1–20,000 nodes |
| Grid, zone scale | Native square with 9–350 pixel cells, absolute offsets ≤100,000 pixels, positive units/cell ≤10,000 |
| Endpoints and world geometry | Absolute cell coordinates ≤2,048 relative to grid offset |
| Footprints | Scale >0 and ≤16, at most 64 occupied cells, absolute cell offsets ≤16 |
| Models and terrain | At most 128 tokens and 1,024 aggregate terrain cells, finite terrain values with magnitude ≤10,000 and nonnegative ADD |
| Walls | At most 128 walls and 256 vertices |
| Masks | Straight polygon paths only, at most 512 aggregate raw path segments and 512 per transformed mask or union, at most 2,048 prepared polygon points |
| Token mask data | Positive dimensions ≤1,000,000, positive X/Y/size scales ≤16, absolute local and anchor coordinates ≤1,000,000 |

Unsupported grid types, invalid scales, unknown moving token IDs, invalid
coordinates or curved paths produce invalid input. Materializing a native
footprint precedes the occupied-cell check. An individual native geometry
operation may also run beyond the cooperative deadline. These limits apply
to trusted synthetic inputs and do not constitute hard bounds on all native
allocation or runtime work.

Native mask conversion can silently omit invalid or precision-collapsed
polygons. The preview compares the reconstructed mask areas by topology type
against the source unions and rejects invalid polygons or any mismatch with
`GEOMETRY_ERROR`. The externally bounded test JVM provides an additional
deadline. The patch retains the desktop entry path and policy preparation.
The detached restricted profile still requires a desktop GM comparison,
including snap-to-grid behavior and policy selection, before claiming parity.

## Offline validation

The dedicated [offline launcher](../src/MapTool.Headless.Java/README.md#isolated-native-pathfinding-proof)
uses the original standalone JAR and pinned source files with Java 21.
It runs synthetic fixtures only, with a separate classpath and no ordinary
client or host overlay. It verifies the JAR digest and the normalized digests
of the two pinned upstream walker files. The launcher allowlists text patch
paths and uses Git for forward and reverse applicability checks. It prints
the patch digest. Each run has separate build, data, home and temporary directories
under `artifacts/isolated-pathfinding`. The launcher bounds compilation to
120 seconds and the fixture JVM to 90 seconds. The child uses a restricted
environment and existing test-only preference and network guards in offline
mode. The Java 21 Security Manager provides limited test isolation and
requires trusted pinned inputs.

The test token uses the JAR's XStream deserializer on a constant XML literal,
with native `readResolve` supplying the legacy defaults. No consumer,
campaign or user-provided data is accepted.

On 22 December 2026, Windows PowerShell 5.1 and Microsoft OpenJDK 21.0.13.1
compiled the proof without diagnostics. All 64 synthetic route checks passed,
with 46 successes and 18 expected `EXHAUSTED` outcomes. The separate safety
suite passed. The JVM trace confirmed initialization of the native square
walker without initialization of MapTool, its client, server, desktop frame
or zone renderer. The JVM emitted the expected Java 21 Security Manager
warnings. A separate run with a mismatched source file stopped before
compilation.

The five Drann Quays screenshots informed these synthetic cases. They use
50-pixel cells, five units per cell, alternating diagonal costs and a start
at (0, 0). The fixtures do not load the campaign or recreate its exact geometry.

| Reference | Synthetic result |
| --- | --- |
| Short move | (-1, -2) costs 10 units. |
| Long move | (-9, -2) costs 50 units. Creature speed is outside the calculation. |
| Destination inside MBL | (0, -3) yields no route or distance. A separate same-cell query succeeds with one cell and zero distance. |
| Detour | (0, 4) costs 20 in the clear and 30 around either an enabled wall or a movement mask. Each detour step clears the barrier. |
| Mixed MBL and VBL | All eight neighbors were checked with VBL blocking off, on, then off again. MBL and combined masks always blocked. Only the VBL-only target changed with the policy. |

[Other route checks](../src/MapTool.Headless.Java/src/isolatedPathfinding/test/net/rptools/maptool/client/walker/astar/PathPreviewTests.java)
cover all four square metrics, stacked terrain and exemptions,
own and other token masks, larger footprints, polygon holes and disjoint
parts. [Safety cases](../src/MapTool.Headless.Java/src/isolatedPathfinding/test/net/rptools/maptool/client/walker/astar/PathPreviewSafetyTests.java)
cover precision loss, work limits, deterministic timeout,
interruption during search, invalid inputs, repeatability, immutable results
and preservation of caller inputs and synthetic zone state including labels.

## Remaining limits

The owner review gate precedes any connected route work. A future connected
preview would need to capture consistent model inputs on the model owner
thread, including all relevant barriers, terrain, exemption,
footprint, metric, role, policy and visibility information. It must avoid
native getters with mutation side effects, discard results after relevant
state changes, bound geometry preparation and search, and release walker
resources. Whole-route detours may require geometry outside a segment's
local masks. A stale, incomplete or unavailable view must yield an explicit
unavailable outcome.

Further grid types, player viewpoints, fog composition, waypoint handling
and desktop behavior require independent parity cases. Cumulative native
cost and diagonal parity need preservation across any future waypoint legs.
The pinned native empty-fog behavior also needs independent characterization.
Desktop comparison would require the same geometry, cells, scale, metric,
footprint, policy and waypoints on both sides.
Any geometry backport requires separate reproduction of the upstream defect
and validation against the pin.

The proof is a calculation on synthetic data. Connected route preview,
a public MCP contract, server authorization, movement execution,
callbacks, framework rules and inference of crossed cells remain separate
future work. Existing `Path` serialization omits search distance and
cancellation, so its endpoints alone cannot establish a successful calculation.

See the [protocol record](PROTOCOL.md#deferred-route-and-movement-cost) and
[upstream provenance](../third_party/maptool/1.18.9/provenance.md).
