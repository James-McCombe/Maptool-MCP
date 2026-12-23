# Native movement and initiative assessment (MVP 2A)

## Original MVP 2A decision

Keep MapTool 1.18.9 and one persistent Java GM client managed by the C# MCP application. Start with an offline authorization and verification proof, then one initiative advance in a known vanilla fixture. Keep the 16-tool observer read-only by default. Neither version provides a complete headless replacement for desktop movement and framework callbacks.

The [MVP 2F readiness checkpoint](../CHANGELOG.md#mvp-2f-persistent-vanilla-encounter-readiness)
records the subsequent isolated MCP trials. The separately authorized
[MVP 2F.9 live vanilla GM trial](../CHANGELOG.md#mvp-2f9-live-vanilla-gm-validation)
verified individual denial and approval through the production MCP connection.
Its scope excluded framework effects and fog exposure. The
[framework assessment](#framework-compatibility-research-mvp-2g) below covers
the remaining callback and fog risks.

## Evidence

Local main was `16920c1`. The [1.18.9 checkout](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9) and application JAR SHA-256 matched the [pathfinding assessment](NATIVE-PATHFINDING.md#reuse-decision). The [fixed develop snapshot](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159) came from the GitHub source archive with a matching revision comment. Java references below are relative to `net/rptools/maptool`.

This isolated comparison used static inspection, schema compilation and patch checks. The earlier cross-compilation results are historical. No application build, runtime test, desktop access or campaign interaction was performed. The earlier Drann Quays round used desktop controls with read-only MCP observation. At this 2A checkpoint, headless writes remained unverified.

### Build and protocol

Both target Java 21. The Gradle wrapper changes from 8.5 to 9.9.4, protobuf from 4.31.1 to 4.37.0 and JTS from 1.19.0 to 1.20.0. Protocol generation moves to the `messages` module. Both non-development servers check the client version. The comparison `server/ServerHandshake` explicitly returns on mismatch. Keep versions matched.

The same local `libprotoc 35.1` compiled descriptors for the seven [pinned schemas](../third_party/maptool/1.18.9/proto) and eight [comparison schemas](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159/messages/src/main/proto). Comparing direct fields by number, name, type and cardinality revealed the following changes.

- Envelope field 64 changes from `UpdateTokenPropertyMsg` (string IDs, enum and values) to `UpdateTokenMsg` (nested GUIDs and typed updates). The newer setter sends X and Y together. Neither incremental format sets the last path.
- `TokenDto` changes 18 field slots, including identity and images. It loses `last_x` and `last_y` but retains `last_path`. The outer `PutTokenMsg` and `PutZoneMsg` fields still match while their nested data changes.
- `PathDto`, `InitiativeListDto` and `TokenInitiativeDto` retain their direct fields. `UpdateInitiativeMsg` loses `owner_permission`. A migration would require reviewing generated Java and legacy C# bindings independently.

### Overlay review

`git apply --no-index --check` checked each patch separately on unmodified sources. The hunk comparison matched complete source-side and patched-side blocks including context, normalizing line endings.

| Patch | Files | Hunks | Pin files failing | Comparison files failing | Comparison hunks matching original / patched / neither |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Adapter](../src/MapTool.Headless.Java/native-stage-one.patch) | 38 | 147 | 0 | 27 | 78 / 2 / 67 |
| [Isolated host](../src/MapTool.Headless.Java/src/isolatedHost/host.patch) | 15 | 41 | 0 | 8 | 27 / 0 / 14 |
| [Pathfinder](../src/MapTool.Headless.Java/src/isolatedPathfinding/walker.patch) | 2 | 14 | 0 | 0 | 14 / 0 / 0 |

The two patched-side matches are in `FindTokenFunctions`. A clean textual match can still conceal API changes, as the earlier walker comparison found for footprints and fog. Keep the existing overlay intact. The following groups summarize the main decision for each adapter file on a future migration.

| Disposition | Classes |
| --- | --- |
| Retain isolation, passive loading, explicit selection and connection guards | AppPreferences, MapTool, ClientHandshake, MapToolConnection, MapToolClient, ClientMessageHandler, SelectionModel, BuiltInLibraryManager |
| Retain scoped assets, interaction restrictions and peer dispatch guards | AssetDataValue, DataValueFactory, InputFunction, MacroDialogFunctions, MapToolVariableResolver, HTMLFrameFactory, ExecFunction, MacroLinkFunction |
| Reassess local replay, registration, namespace storage, completion and publication | LibraryManager, LibraryTokenManager, AddOnLibraryImporter, AddOnLibrary, AddOnLibraryManager, AddOnLibraryData, DataFunctions, TokenPropertyFunctions, MacroFunctions |
| Recheck explicit context against newer model lookups | MapToolLineParser, MacroButtonProperties, JSAPITokens, JSAPIToken, TokenSelectionFunctions, FindTokenFunctions, FunctionUtil, MapFunctions, SwitchTokenFunction, TokenImage |
| Investigate narrower guards | Campaign drops the export dialog dependency. Token signals lighting via its zone. Zone guards one fog path but still accesses the frame for multiple tokens. |

## Operation findings

**Next.** Both versions of `model/InitiativeList.nextInitiative` (lines 288 and 298 respectively) preserve holds, advance by occurrence and wrap the round. The initiating client asks for vetoes and invokes the change callback before applying the new index and round. Direct full-list updates skip both hooks. The passive registry cannot prove their absence. Preserve all unrelated list fields including entry state, order and NPC visibility. Avoid peer invocation against another client's current map. See [advancement rules](PROTOCOL.md#advance-initiative).

The native Initiative panel can disable Next even for a GM. Recheck the campaign property separately from the map before proposing and sending. `GetZone` does not carry this policy. Reject unknown or changed permissions, including changes during approval. A preference can also produce a desktop notice for a visible non-NPC. Chat alone cannot prove callback execution.

**Movement.** Both versions of `client/ui/zone/renderer/ZoneRenderer.commitMoveSelectionSet` derive a native path, move the anchor and send a full token before a movement veto can revert it. `PointerTool` can expose fog. `TokenMoveFunctions` and fog calculations still depend on the renderer. The pin's `setXY` leaves the old path in place. Revert Last Move uses the first path cell and could return to the wrong square.

Reuse [native A*](NATIVE-PATHFINDING.md#persistent-gm-observer) and prove lossless updates against the fresh server representation. A token copy constructor can omit history. Verify ordered cells, waypoints, previous position, anchor and unrelated fields. A full token write can overwrite concurrent edits or recreate a deleted token. Require controlled single-writer conditions for initial trials. Start with a complete two-cell path for one aligned, single-cell token on a square grid without fog effects or handlers. Then test detours, obstructions and stale routes. Keep game rules external.

**Verification.** In `server/ServerMessageHandler`, 1.18.9 queues both writes but snapshots immediately for `GetZone` (811–815). A read may overtake a write. The newer host queues reads (739–751) and writes on `ModelThread`. Neither version provides a map request ID or atomic compare-and-swap. Token broadcasts exclude the sender, while initiative broadcasts include it. Neither broadcast nor the local update by `ServerCommandClientImpl.putToken` confirms server application.

**Outcome rules.** Use a controlled single writer for both initial operations. A GM login gives no exclusivity. An unsolicited same-map `PutZone` can satisfy the current refresh check. A timeout or unchanged baseline cannot disprove delayed application. Classify requests as unsent, verified against authoritative state or uncertain. Report any partial effect. After possible dispatch, freeze further writes on ambiguous evidence. Obtain independent settled server or fresh-session evidence and require owner review before resuming. Never resend or restore automatically.

## Recommended sequence

1. **2B, offline safeguards.** Reuse the [legacy verification contract](PROTOCOL.md#mutation-verification-cancellation-and-uncertain-outcomes) and [Java reconciliation](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeEvents.java). Bind trusted human approval outside agent arguments to one GM session, campaign generation, map, exact operation, target, expected state, proposed change and expiry. Reject replay. Refresh before proposing and after approval, revalidate permissions and inputs, then permit one send. Serialize refreshes without blocking model events. Repeat only bounded reads if the old baseline persists. Stop on unexpected changes or ambiguity. Preserve verified results across cancellation. Track possible transmission independently of the caller's request lifetime. Report cursor resets explicitly when map replacement clears activity.
2. **2C and 2D, separate synthetic proofs.** Exercise Next before movement. Reuse [initiative edge cases](../tests/MapTool.Protocol.Tests/InitiativeAdvancementTests.cs), scripted native transport and MCP fixtures. Cover empty and single lists, negative initialization, duplicate entries, holds, stale requests, cancellation, delayed application, unsolicited replacements, disconnect and heartbeat continuity. Test policy changes during approval and reject stale or unknown policy. Keep Next independent of movement. Return compact outcomes with details on demand.
3. **2E and 2F.1–8, vanilla readiness.** Use the disposable vanilla host first. Compare the sender's result with the host and a fresh join, including movement history. Establish default read-only operation, explicit vanilla single-writer opt-in, trusted approval for each exact change and bounded mutation verification.
4. **2F.9, separate live authorization.** Seek approval for exact operations on an identified live campaign with GM observation. Check both GM and player at major releases. Do not restore automatically.
5. **2G, read-only framework research.** Investigate hooks, vetoes, fog, callback completion and other effects against pinned source and existing evidence. Keep [6C.3D](HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d) paused. Hook-dependent operations remain ineligible pending separate execution and verification approval in 2H.

## MVP 2E: synthetic-only validation

The [test launcher](../src/MapTool.Headless.Java/Test-IsolatedMutation.ps1)
reuses the pinned host overlay and network guards. The isolated build replaces
the campaign loader with a [synthetic host](../src/MapTool.Headless.Java/src/isolatedMutation/host/IsolatedHost.java).
The host admits one writer, then one passive GM after the writer disconnects.
Both ends check the exact native messages against [independent expectations](../src/MapTool.Headless.Java/src/isolatedMutation/common/VanillaFixture.java).
The test supplies fixed approvals for this fixture only. It does not exercise
an interactive owner approval flow or expose a production write tool.

Stock campaign copying assigns new token exposure IDs. Validate these once
at startup and retain them for every comparison. Compare the complete map
using deterministic protobuf serialization and token ID order. Preserve
initiative order, path cells and waypoints exactly. Check the fresh GM's
initial campaign and imported model before requesting a map refresh so the
refresh cannot conceal missing history. This [single-writer result](../CHANGELOG.md#mvp-2e-isolated-vanilla-mutation-validation)
does not establish atomicity, desktop callback behavior or framework safety.
See the [launcher instructions](../src/MapTool.Headless.Java/README.md#isolated-synthetic-native-mutation-validation-mvp-2e)
for the separate hosting authorization.

## Framework compatibility research (MVP 2G)

This assessment inspected the pinned 1.18.9 source and existing project
evidence. No code changes, framework archives, campaign data, builds,
runtime tests or macro invocations were involved.

### Initiative hooks and movement vetoes

- [InitiativeList.nextInitiative](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java#L288-L309)
  computes the new round and index, polls `onInitiativeChangeRequest` and
  invokes `onInitiativeChange` before changing either value. The veto path
  calls every eligible handler even when an earlier one denies the change.
  The event arguments include old and new round, index, initiative value,
  holding status, token ID and direction. Finishing the unit of work can
  send an unchanged list even after a veto. See [the callback methods](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java#L652-L784)
  and [unit of work handling](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java#L394-L429).
- [ZoneRenderer.commitMoveSelectionSet](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/renderer/ZoneRenderer.java#L369-L495)
  derives the token path, updates movement history and anchor, then sends
  `putToken` before polling `onTokenMove` for each visible token on an eligible
  layer. For multiple eligible tokens it separately polls `onMultipleTokensMove`.
  [TokenMoveFunctions](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/TokenMoveFunctions.java#L427-L470)
  invokes only the first legacy handler, supplying the path JSON, token context,
  `tokens.moveCount` and `tokens.denyMove`. The [multi-token hook](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/TokenMoveFunctions.java#L542-L585)
  supplies token IDs. The selected handler order is unspecified.
  [denyMovement](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/renderer/ZoneRenderer.java#L503-L526)
  relocates the token to its first path point, writes the position twice,
  clears the path and submits another full update. A veto can therefore
  produce observable movement and a subsequent restoration, with arbitrary
  callback effects still present.
- [EventMacroUtil](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/util/EventMacroUtil.java#L87-L123)
  initializes the veto variable to zero and checks a `BigDecimal` value
  converted to integer one. Its [event dispatch](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/util/EventMacroUtil.java#L163-L218)
  returns the resolver after catching abort, assertion, parser and library
  retrieval failures. Native execution can proceed after errors. A compatible
  headless operation would need explicit failure and completion evidence in
  addition to the veto result. Direct DTO assimilation in
  [ClientMessageHandler](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java#L253-L267)
  and [PutToken handling](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java#L949-L958)
  does not invoke these initiating-client hooks.

### Fog and context dependencies

[PointerTool.TokenDragOp](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/tool/PointerTool.java#L1743-L1753)
can expose fog at a waypoint before movement commit and exposes fog again
after commit. [Its exposure method](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/tool/PointerTool.java#L1864-L1909)
depends on native ownership, selection, GM role and policy. [FogUtil](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/FogUtil.java#L188-L275)
uses the renderer's `PlayerView`, native visibility calculation and sight
checks. [exposeLastPath](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/FogUtil.java#L357-L445)
unions visible areas along the path and sends separate fog and exposed-area
history updates. A token position rollback cannot establish that fog or
other effects were reversed.

The [initiative script entry point](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/MiscInitiativeFunction.java#L69-L83)
and [movement distance functions](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/TokenMoveFunctions.java#L473-L519)
still depend on the current renderer. Native library event targets combine
add-ons and library tokens asynchronously through a `HashSet` in
[LibraryManager.getLegacyEventTargets](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/LibraryManager.java#L369-L384).
The [upstream assessment](REUSE-UPSTREAM.md) records a change in namespace
comparison. Duplicate dispatch and handler ordering require dedicated
synthetic coverage. Passive discovery cannot prove that a working, fully
initialized framework has no matching handlers.

### Verification boundary and possible next steps

[6C.3C](HEADLESS-RUNTIME-INVESTIGATION.md#offline-pf2e-ordinary-initialization-6c3c)
verified offline initialization writes and withheld a deferred UI request.
[6C.3D](HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d)
reported one armed and one accepted write, zero wire writes, zero completed
writes and a stale state. The host reported a departure failure and no fresh
observer ran. The cause and authoritative outcome remain unknown. Those
results establish neither connected framework readiness nor reliable
completion of movement or initiative hooks.

Subject to separate authorization, the smallest follow-up would be an offline
synthetic initiative event fixture. Reuse native event argument construction,
the existing [NativeContext](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeContext.java),
[NativeExecution](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeExecution.java)
callback observation and [NativeDispatch](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeDispatch.java)
tracking where their controlled initialization scope can be safely adapted.
Check no handler, multiple veto handlers including handlers after a denial,
correct old and new arguments and client map context, aborts and parser
failures, deferred calls, and locally observed effects. Require completion
evidence and explicit authorization for any permitted callback effects.

Later isolated tests would compare the authoritative host and fresh observer,
including initiative state, affected token state, datastore changes and
execution requests. Movement and fog need separate synthetic validation of
the exact ordered effects, veto recovery, ownership and historical exposure.
Matching initiative or token DTOs alone cannot establish framework completion.
No live experiment, framework support or change to the existing execution
authorization boundary is authorized by these findings.

## Offline synthetic gameplay evidence (MVP 2H)

The [focused launcher](../src/MapTool.Headless.Java/README.md#build-and-test)
runs fixed test scripts on 1.18.9 in headless JVMs with the existing offline
network guard and in-memory preferences. No production tool or overlay changed.

### Initiative and authority (2H.1–2H.2)

[NativeGameplayInitiativeTests](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayInitiativeTests.java)
calls `InitiativeList.nextInitiative()` with real synthetic Lib: token
handlers. All eligible request handlers ran even after a veto. A veto could
still produce an unchanged full-list command. The selected map could differ
from the list's map, and a parser failure or silent abort could still leave
the new turn active. The tests check callback entry, exit, arguments, local
errors and attempted commands separately from final state.

[NativeGameplayAuthority](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayAuthority.java)
is a test-only, single-use approval model. It binds a fixed callback and its
expected ordered effects to the proposed operation and snapshot. A denial
runs no handler. A stale map or selection blocks dispatch. Missing or extra
effects, reentrancy and uncertain results retire the fixture. The fixture can
detect its own completion markers and reject simulated deferred work. It
cannot observe arbitrary third-party script completion or constrain all
gameplay dispatch using the existing initialization guards.

### Pit entry and movement history (2H.3)

[NativeGameplayMovementTests](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayMovementTests.java)
captures the full move before a fixed `onTokenMove` script sets one property
and vetoes. A separately approved reset restores the start and clears the
path. After verifying that reset, a fresh approval moves the actor along the
original route through the first pit square. The final history contains
exactly that prefix, and the effect occurs once. The synthetic script
deliberately permits landing on the entry square. Other frameworks may
respond differently. The tests also cover off-path movement, multiple
intersections, denied follow-up and stale or inconsistent observations.
In the combined case, a separately approved native Next in the same
session advances initiative while preserving the exact shortened path,
selection and property effect.

The proof uses native grid conversion and `EventMacroUtil` with explicit map
context in place of the renderer-dependent entry point. It calls the pinned
private `TokenMoveFunctions.crossedPoints` geometry method by reflection in
tests only. A local command sink records token envelopes and applies the
single permitted property update. This does not establish desktop parity,
remote application, fog recovery or automatic rollback.

## Isolated MCP gameplay and datastore validation

The production Java observer queries check local encounter and token details
against the same synthetic models. [Four MCP cases](../tests/MapTool.Protocol.Tests/NativeMcpCallbackBoundaryTests.cs)
use the real C# client, server and Java responder over process pipes. On
a campaign with handlers, both tools reject preview and execution under
vanilla authorization, without prompting or changing state. Reads remain
available. Three further offline cases cover the full four-operation
sequence, a conflicting position and a partial write. Both fault cases
return `uncertain` and freeze further writes.

For 2H.4 the [isolated launcher](../src/MapTool.Headless.Java/README.md#isolated-gameplay-and-datastore-proofs-mvp-2h)
uses a fixed library local to the writer. The host contains no framework.
The MCP driver checks both paths against native A* and authorizes each
operation once. The initial move and retained property effect require two
full-token publications. The desktop property sender needs a renderer to
resolve the zone. The [synthetic handler](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedGameplayCallbacks.java)
applies the single allowed effect with `Token.updateProperty` and publishes
the resulting token. This leaves desktop property-delta delivery untested.
A held veto blocks Next. Reset, movement to the first crossing and Next
each require one more publication. The host checks
all five frames, the authoritative zone and the hosting GM model. A new
read-only observer verifies the final zone after the writer leaves.

In 1.18.9, `Campaign(Campaign)` invokes `Zone(Zone, true)`. Its call to
`getExposedAreaMetaData` creates an empty fog history on the GM source
for each token's original exposure GUID, even with fog off. Empty
areas are skipped on the server copy. The fixture requires exactly the
two original exposure keys with empty values on the GM and none on the
server. It checks movement history separately.

The 2H.5 trial isolates one synthetic `data.setData` call. The pinned
`MapToolLineParser.runMacroBlock` overload looks up the current macro
source on the context stack. For a top-level invocation, the
[writer](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedDatastoreClient.java)
uses `parseLine` with an explicit GM context and a fixed script. This
same entry point runs first without a socket. The trial checks the
asynchronous notification, exact encoded frame, native dispatch and
return, script completion, host import and a fresh observer's imported
value separately. The hosting GM and server share a JVM. This cannot
prove independent persistence, first-init behavior, desktop parity or
the outcome of 6C.3D. Production framework execution remains disabled.

[NativeGameplayReadinessTests](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayReadinessTests.java)
distinguishes success, rejection before the local write, a frame mismatch,
failure inside the simulated dispatch and failure after command return.
Reordered JSON can be equivalent as data yet fail an exact comparison after
the local write. The test retains byte checks and uses a capture-only sink.
This is one possible failure mechanism. The connected 6C.3D outcome is still
unknown and its authorization remains spent.

## Isolated two-round pursuit (MVP 2H.6)

The private replay and the [repeatable synthetic scenario](../src/MapTool.Headless.Java/README.md#isolated-two-round-pursuit-mvp-2h6)
answer different questions. The replay supplies detached numeric geometry,
footprints and turn order to the pinned A* walker without opening the save in
MapTool. It compares routes to the GM's recorded destinations and separately
plans from the initial state. The snapshot, extraction helper and private
coordinates stay out of Git. The GM's observed movement policy supplies
settings the archive alone cannot establish.

In the synthetic trial the [C# test driver](../tests/MapTool.IsolatedEncounter/PursuitFixture.cs)
reads all five positions and the active turn through MCP. The target moves
five cells east in round 2 and five north in round 3. Four pursuers know its
current position. They rank unoccupied neighboring cells by native path cost,
then by Y and X. A fast pursuer has 40 units and the other actors have 25.
All use the same barriers. The square grid uses `ONE_TWO_ONE`, five units
per cell, movement masks, no terrain costs and no vision-based blocking.

The driver stays within budget and stops before entering an occupied cell
or on first reaching a cell adjacent to the target. It previews the chosen
endpoint again from the actual origin. Native A* can
choose a different route to a shorter goal. Unsafe previews require a shorter
verified endpoint. When a ten-unit diagonal leaves five units unused, the
driver can check up to two straight alternatives toward the goal, starting
with the larger coordinate gap. Each alternative needs its own complete,
unoccupied, in-budget route. This bounded tactic makes no optimality claim.

The [Java fixture](../src/MapTool.Headless.Java/src/isolatedMutation/common/ChaseFixture.java)
independently fixes the ten expected paths and ten initiative transitions.
The writer and host check the ordered messages and authoritative state,
including previous positions and path history. The trial ends at the first
entry in round 4. A new observer checks the final state without writing.
The pursuit policy and individual synthetic approvals remain test-only.

### Ordinary callback evidence

[Seven socket-free cases](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedDatastoreCallbackTests.java)
run a fixed synthetic ordinary initializer with its first-init flag false.
The native encoder sends to a capture sink through the same exact-frame
checks used by the isolated datastore trial. Both identical and changed
values produce a notification. Semantic JSON equivalence cannot authorize
different bytes. The late case injects a command after completion, without
claiming to reproduce a timing race.

The original hosted Datastore trial uses a top-level script. The two proofs
leave connected ordinary callback completion unverified. The 6C.3D outcome
remains unknown and that work remains paused. Neither proof enables
framework campaigns for production movement or initiative writes. The
[later handoff test](#synthetic-callback-and-delivery-checks) connects
these stages while keeping their execution permissions separate.

## Framework readiness for a two-round pursuit (MVP 2H.7)

This section records the 2H.7 baseline. The [2H.8 synthetic trials](#synthetic-framework-compatibility-mvp-2h8)
subsequently addressed a subset of the native calls and delivery checks.

**Keep the framework writer closed.** The native pathfinder can plan this
pursuit. The initiating client still needs verified registration, callback
completion and permission for each affected object and recipient. A correct
landing or initiative index cannot establish those effects.

### Saved baseline and linked actors

Bounded, read-only ZIP, XML and JSON inspection matched the private 2H.6
save and embedded add-on with the earlier framework archive. The save's
SHA-256 differs from the older [isolated host pin](../src/MapTool.Headless.Java/src/isolatedHost/java/CampaignPreflight.java).
The pin was preserved. Revalidate the changed file, startup transitions,
asset and data identities, and expected hosted state before accepting a new
fixture. MapTool did not load the supplied save.

- One add-on, a single native Boolean false `internal:needsInit` and
  the ordinary callback declarations were present. The campaign also has
  macro buttons and a library token. All five initiative actors use
  `PZ2E_Character`. The saved order, first turn of round 2, absent holds,
  positions, grid and speed inputs matched the prior replay.
- The target has fog enabled and 88 token entries including 83 objects.
  The count fits the existing 128-entry movement limit. The 16 MiB zone and
  1 MiB per-token limits apply to serialized native messages. Archive and
  XML sizes cannot establish eligibility. Measure the real representations,
  check lossless token round trips and recheck the server's movement and fog
  policies when authorized.
- All five actors had empty condition and effect records. For the PC, the
  saved action counter was zero while the three-action state was on. The
  earlier GM-led observation saw the framework reset the counter to three
  on receiving initiative. Verify properties and state markers separately.
  The generic MCP has no rule that resets actions.
- Resolving `myID` and `pcTokens` against native GUIDs showed that the
  pursued PC points to a master on another map. The master lists a different
  copy on a third map and omits the pursued copy. Preserve those references.
  A later trial must account for all three tokens and their maps if that
  state-update branch runs. The saved links alone do not prove delivery.

### Static callback dependencies and native compatibility

The following findings trace the matched PF2E 0.16.0 archive, its
corresponding local source, pinned MapTool 1.18.9 and the 2H.7
[overlay](../src/MapTool.Headless.Java/native-stage-one.patch). The
additional framework entries examined matched the archive after line-ending
normalization. This is source evidence of reachable paths and native
dependencies. No framework callback was executed.

- **Registration.** The archive's `events.json` declares
  `onTokenMove`, `onInitiativeChange` and `onMouseOver`, with no
  initiative-request veto in this add-on. Other libraries can provide vetoes
  or additional handlers. `library/mtscript/public/onInit.mts` (lines 1–28)
  creates a named JS context, registers MTScript aliases and evaluates JS
  scripts. These registries are local to the executing client. Lines 40–46
  also write shared data, update macro panels and schedule a UI callback.
  The host's prior initialization cannot initialize the headless JVM.
  The [lifecycle investigation](HEADLESS-RUNTIME-INVESTIGATION.md#pf2e-registration-and-effects)
  identifies no verified registration-only entry point. Our ordinary
  initialization rehearsal requires a present native Boolean false
  first-init flag and its own reviewed effects and authorization.
- **Movement.** `onTokenMove.mts` queries the initiating client's inventory
  frame for the moved token and conditionally invokes the registered
  `view_inventory`. At 2H.7, the overlay's `MacroDialogFunctions` rejected
  `isFrameVisible` in headless mode before evaluating the native predicate.
  The 2H.8 overlay allows the closed-frame query. The inventory function itself (under
  `library/public/script/Inventory/view_inventory.js`, lines 59–105)
  reads inventory, theme data and ground items on the current map and
  builds a `frame5` with interactive forms. With no action argument the
  equip, pickup and drop branches do not run. Their invocation and the form
  callbacks would need separate authority. Captured HTML containing forms
  currently blocks readiness in
  [NativePresentation](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativePresentation.java).
- **Initiative.** `onInitiativeChange.mts` (lines 4–18) calls
  `isLibraryLoaded` and the registered JS round-begin function on each
  increasing round, including the two wraps in this pursuit. The round
  function is empty in the matched archive. The MTScript callback also
  optionally invokes the DateTime library to advance time. It invokes
  `Initiative/on_turn_begin.js` for a new initiative token with
  `PZ2E_Character` property type. The latter announces initiative,
  calculates regeneration/fast healing, may perform a recovery roll and
  change HP or conditions, handles stunned and slowed, sets action/reaction
  states, expires effects, and resets remaining actions, reactions and
  attacks. Effect expiry (`Effect/expire_effect_test.js`, lines 3–69)
  scans all relevant current-map actors, so the writable set can exceed
  the acting token. `Helper/states.js` (lines 3–56) can follow a PC's
  `myID` and fan out state changes via `pcTokens` to other maps.
  Conditional health/condition and effect helpers can synchronize linked
  tokens including properties, names and auras through
  `PC/update_my_tokens.js` and `PC/update_pc_token.js`.
  `Effect/toggle_named_effect.js` can also change attack macros and
  effect data. In particular,
  `Health/recovery_check.js` and `Health/zero_hp.js` can reach initiative
  edits, a native input request or removal of a dead actor.
- **Context and native setters.** The overlay already adapts JS token
  lookup, current-map tests, enumeration and MTScript token lookup through
  [NativeContext](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeContext.java).
  [JSAPIMTScript](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/script/javascript/api/JSAPIMTScript.java#L40-L118)
  uses the active bridge's resolver, token and native trust context.
  Native [JSAPIToken.setProperty and setState](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/script/javascript/api/JSAPIToken.java#L199-L297)
  change the local token first and then call
  `ServerCommandClientImpl.updateTokenProperty(Token, ...)`.
  The latter obtains the map from `Token.getZoneRenderer()` before
  encoding an update. At 2H.7 neither call was adapted in the overlay.
  A callback reaching either setter could fail after changing the local
  model, before dispatch. This is independent of the initialization
  transport failure. The 2H.8 synthetic writer reuses the native
  [explicit-map sender](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java#L235-L262),
  [token update semantics](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java#L2707-L2732)
  and authoritative verification. The isolated pit
  test's full-token publication does not prove this property-delta path.
  Effect expiry can call `toggle_named_effect`, which reads
  `getInitiativeToken`, `getInitiative` and `getInitiativeRound`. The
  pinned `CurrentInitiativeFunction`, `TokenInitFunction` and
  `InitiativeRoundFunction` retain renderer dependencies in stock MapTool.
  The 2H.8 overlay preserves reads of the old list and round during the
  commit callback, since [native Next](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java#L288-L309)
  calls the hook before changing the list's current entry or round.
- **Chat, visibility and deferred effects.** The turn-start announcement
  reads add-on glossary/theme data via `Helper/addon_data.js`.
  `Helper/get_token_visible.js` tests current-map membership and calls
  `getVisible`. Pinned
  [TokenVisibleFunction](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/TokenVisibleFunction.java#L56-L75)
  checks native trust, the token's visibility flag and owner-only
  eligibility of the executing player. `AppUtil.playerOwns` grants GMs
  ownership for this check. The framework's off-current-map branch
  returns true without this visibility check. This cannot establish
  per-player visibility through fog, other vision restrictions or the actual recipient's
  ownership. If the framework's visibility predicate is false,
  `Display/chat_display.js` returns HTML locally. When true it sends
  player and GM messages separately unless the content is GM-only. Native
  `JSAPIChat.broadcastTo` delegates to
  [MapTool.addGlobalMessage](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapTool.java#L817-L896).
  The overlay captures locally eligible chat presentation before the
  native send but does not replace the native outbound chat command.
  The pinned [server forwards](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java#L109-L132)
  `MESSAGE_MSG` to other clients, which perform audience filtering.
  Error handlers in these scripts can
  broadcast private values and return before completing mechanical work.
  Proof must check recipients, successful return and effects independently,
  including native errors and framework-caught failures. Condition or
  HP changes can invoke `updateUI.mts`, which requests an all-client
  `execLink`. `toggle_named_effect` can fetch an effect's `fileURL`
  through the REST helper and schedule a DateTime event if that add-on
  is loaded. These are possible effect branches, contingent
  on the actual data. The
  [NativeDispatch](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeDispatch.java)
  initialization guard does not authorize or observe arbitrary gameplay
  dispatch. The existing ordinary-init rehearsal withholds its single
  deferred UI request and leaves execution readiness false.

The native [movement/fog path](#fog-and-context-dependencies) also remains
a separate compatibility boundary.
Prior desktop observation of geometrical sight or existing exposure does
not establish the fog settings or effects of the next move. The current
[vanilla mutation admission](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeMutationIpc.java)
requires an unchanged empty add-on advertisement, absence of macros and
library tokens, and a fog-free target. Initialization success alone cannot
enable this scope for a real framework. Direct native token/initiative DTO
updates bypass the initiating-client callbacks.

### Synthetic callback and delivery checks

The [isolated launcher](../src/MapTool.Headless.Java/README.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7)
keeps callback execution and connected publication in separate JVMs.
The socket-free ordinary `onInit` produced one native datastore update
and withheld the deferred UI call. After producer cleanup, the supervisor
passed the exact synthetic frame over stdin. The connected writer accepted
only that fixture, decoded its typed value and applied it through the
native datastore. The new notification and encoded frame matched. The
loopback host received and imported the update, and a fresh passive client
imported the same value after the writer left. This verifies the handoff.
The 2H.8 Ordinary trial separately tested a connected synthetic callback.

Two offline probes illustrate why callback completion needs its own evidence.

- A [synthetic movement handler](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayMovementTests.java)
  queried `isFrameVisible` before setting a veto. Native polling returned
  **no veto** after the query failed. The probe caught the unsupported
  interaction and local parser error, with no movement or publication.
- The [direct setter probe](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/SyntheticTokenDeltaTests.java)
  called the Java methods behind `JSAPIToken.setProperty` and `setState`
  on a detached, owned token. Each changed the local token and failed in
  `Token.getZoneRenderer()` before any send. A separate capture-only
  client using the explicit-map overload encoded both expected deltas.
  It had no socket or receiver. The 2H.8 pursuit adds host and late-join
  checks for complete operations. Partial delivery remains unresolved.

### Synthetic first-write diagnostics

The [eight offline cases](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/SyntheticFirstWriteTests.java)
use an invented one-write library in fresh, socket-free JVMs. Only the field
names and namespace required by the existing `Pf2eEffects` and
`IsolatedPf2eWrites` contracts are shared with the framework. The test
checks native value conversion, a local write, its notification, the stock
encoder and a capture sink. It compares the following four counters in
the order used by the historical investigation.

| Synthetic case | Armed | Effect accepted | Capture returned | Write completed |
| --- | ---: | ---: | ---: | ---: |
| Exact expected bytes | 1 | 1 | 1 | 1 |
| Unapproved property target | 0 | 0 | 0 | 0 |
| Incompatible value type | 1 | 0 | 0 | 0 |
| Equivalent object with reordered keys | 1 | 1 | 0 | 0 |
| Changed object value | 1 | 1 | 0 | 0 |
| Encoded value differs from the accepted notification | 1 | 1 | 0 | 0 |
| Injected failure before encoding | 1 | 1 | 0 | 0 |
| Injected failure after delegate entry | 1 | 1 | 0 | 0 |

The capture-return column models the point at which the connected guard
increments its wire count. No network write occurs in these cases. An
existing JSON object rejects incompatible array text during native
conversion, before notification. A reordered object survives conversion
and compares equal as JSON, yet the exact frame guard rejects it after
the local change. A changed value fails at that same guard. The delegate
failure reached the capture sink after both exact comparisons passed.

Five cases share the [6C.3D counters](HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d).
They establish possible mechanisms only. Any future connected diagnostic
should distinguish notification pairing, exact baseline equality, delegate
entry, return, host receipt and import. Keep comparison of typed values
diagnostic only. Retain exact frame checks and report bounded stage evidence
without property contents. The historical cause and server outcome remain
unknown.

### Review boundary

Use the exact target campaign, library identities, callback set, selected
map, token types, linked tokens, conditions/effects, movement policy, fog,
and relevant data as the inputs to the first real-framework proof. Keep
offline and connected initialization, gameplay hook execution, chat and
peer execution, and campaign mutation authority distinct. First verify
callback context and completion, property-delta encoding and readback,
allowed writes on every affected object, visibility/recipient behavior,
and the absence or explicit handling of deferred work. Later live
authorization must identify the disposable campaign, allowed operations,
callback effects, recipients and observation window, with individual
approval and authoritative checks before and after each write. Reconcile
the host and fresh observer independently. An error, unexpected interaction
or effect, changed baseline, or uncertain result stops further writes.
Any recovery requires new owner authorization after authoritative
reconciliation. No further connected PF2E initialization, compatibility
upgrade, production callback admission or live pursuit is authorized by
these source findings. A separately authorized upstream compatibility
assessment remains a prerequisite for substantial runtime or overlay
development under [the reuse policy](REUSE-ASSESSMENT.md).

## Synthetic framework compatibility (MVP 2H.8)

**The two synthetic trials use separate hosts and writers.** One establishes
ordinary registration and delivery on the same connection. The other exercises
gameplay over MCP with a writer-local library. Neither runs PF2E. The production
vanilla-only checks and individual human approvals remain in force.
See the [isolated commands](../src/MapTool.Headless.Java/README.md#synthetic-framework-compatibility-mvp-2h8).

### Pinned runtime and initialization

The [2H.8A source comparison](NATIVE-FRAMEWORK-COMPATIBILITY.md) supports
retaining 1.18.9 and reusing its native event dispatch, list transitions,
frame predicate and explicit-map token sender. The newer token ownership
and model thread changes require a wider migration and leave UI dependencies.
The overlay now covers 41 pinned source files. No dependency or upstream
source revision changed.

For 2H.8B, the isolated host advertises one [generated library](../src/MapTool.Headless.Java/src/isolatedMutation/common/OrdinaryFixture.java)
on the initial handshake. Its bytes are supplied locally to the writer and
verified through the native asset preparation path. The native first-init
flag is explicitly false. JavaScript registers a function and ordinary
MTScript checks its result before writing one fixed JSON property. The
[connected writer](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedOrdinaryWriter.java)
checks authorization, completion and the exact notification and command.
General execution readiness remains false at both measurements. The host
checks receipt and import. A new passive client verifies the changed value
after writer departure. Only the staged test builds include the advertisement
and ordinary authorization patches. This proof excludes asset download,
first initialization, deferred UI delivery and arbitrary libraries.

### Callback and movement evidence

The 2H.8C–D checks exercise `isFrameVisible` with no window, preserve native
argument validation and keep unsupported interactions closed. Native
initiative readers resolve the selected map and owning token without a
renderer. The change callback can read the old list and round, including
on wrap. [NativeTokenDeltas](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeTokenDeltas.java)
requires one preauthorized string property or Boolean state change on a
unique attached token. Unscoped, stale, ambiguous or repeated effects fail.
After a possible send there is no atomic rollback. An offline injected error
after capturing the token update prevents the initiative send and retires
the callback session, even when the local model may have changed.

The [fog probe](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayFogTests.java)
checks explicit native exposure areas, ownership, retained history and
serialization. It does not compute desktop visibility or establish automatic
movement exposure. The hosted pursuit uses a fog-free synthetic map.

For 2H.8E–F, the [MCP driver](../tests/MapTool.IsolatedEncounter/PursuitFixture.cs)
reuses the [2H.6 route policy](#isolated-two-round-pursuit-mvp-2h6) and
one persistent writer. A premature Next request and a denied move leave
the baseline unchanged. The writer recomputes the route after approval.
Its [fixed local handlers](../src/MapTool.Headless.Java/src/isolatedMutation/client/FrameworkPursuitCallbacks.java)
check native movement, initiative request and change callbacks. Marker
messages stay local. Ten separately approved moves send ten full token
updates. Ten separately approved Next operations each send an incoming
actor update followed by the initiative list. The first five set a string
property and the last five set a Boolean state. These are invented effects.

The [fixture oracle](../src/MapTool.Headless.Java/src/isolatedMutation/common/FrameworkPursuitFixture.java)
fixes the order of all 30 messages. The host checks the settled map after
each of the 20 operations, including path history and unrelated state.
A fresh read-only client verifies the final map at the first entry of round
4. There is no independent intermediate host snapshot between the two
messages in a Next. Connected partial delivery remains unproven.

### Remaining gates at the 2H.8 boundary

Connecting these two proofs required a reviewed lifecycle and effect list
for the same client, the subject of [2H.9](#combined-synthetic-initialization-and-pursuit-mvp-2h9).
Before any real-framework trial, requalify the changed
snapshot and account for linked actors, multi-object updates, actual fog
policy, callback order, recipients, deferred work and failure recovery.
The historical [6C.3D outcome](HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d)
remains uncertain. These trials confer no authority to retry it, execute a
real framework, automate production approval or mutate a campaign.

## Combined synthetic initialization and pursuit (MVP 2H.9)

The [combined profile](../src/MapTool.Headless.Java/README.md#combined-synthetic-initialization-and-pursuit-mvp-2h9)
runs ordinary initialization and the pursuit on a single persistent writer
connection. It reuses the pinned MapTool 1.18.9 asset preparation,
registration, native MTScript and JavaScript dispatch, movement and
initiative transitions, and the 2H.8 transport and effect restrictions.
The host advertises one generated [add-on archive](../src/MapTool.Headless.Java/src/isolatedMutation/common/CombinedFixture.java)
with first initialization explicitly disabled. The writer receives the bytes locally.
The initializer registers a JavaScript closure, calls it once from MTScript
and writes one fixed datastore property. Subsequent native movement,
initiative request and initiative change events call that same closure
through MTScript. The closure counts calls and checks phase and round in
order. The writer verifies each receipt against the expected phase, actor,
round and counter. The commit path uses the native JavaScript token API
to apply one string property or Boolean state change to the incoming actor.

[CombinedInitialization](../src/MapTool.Headless.Java/src/isolatedMutation/client/CombinedInitialization.java)
scopes admission to the exact archive, isolated GM writer, campaign object
and generation, roster, selected map and authoritative baseline. The staged
[execution patch](../src/MapTool.Headless.Java/src/isolatedMutation/client/ordinary-execution.patch)
retires the single initialization authorization after local completion
while retaining the registered library. The
[transport](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedFrameworkPursuitTransport.java)
requires separate confirmation of server import before enabling gameplay.
[Callback admission](../src/MapTool.Headless.Java/src/isolatedMutation/client/FrameworkPursuitCallbacks.java)
rechecks library identity, event targets and handler bodies after map reads.
The execution patch and
[adapter patch](../src/MapTool.Headless.Java/src/isolatedMutation/client/combined-adapter.patch)
introduce conditional authority only in the staged isolated builds.
The production vanilla-only guards and general execution lock remain in
force. No upstream dependency or source revision changes.

The [MCP driver](../tests/MapTool.IsolatedEncounter/Program.cs) has two
isolated startup gates for the host-armed data write and independent host
confirmation of import. It then uses the established per-operation approval
path in [PursuitFixture](../tests/MapTool.IsolatedEncounter/PursuitFixture.cs).
The prechecks include a rejected early Next and a denied move followed by
an authoritative preview with no gameplay effects or callback advances.
The [host](../src/MapTool.Headless.Java/src/isolatedMutation/host/IsolatedHost.java)
expects one data message followed by ten pairs of moves and initiative
advances. Each advance sends the incoming actor update before the initiative
list. The host checks receipt and datastore import, then compares its server
and desktop models after each operation. It verifies the datastore and
unrelated campaign state remain unchanged throughout the pursuit. The writer
checks the registered function's response at each callback and reads its
native datastore again before shutdown. After the writer departs, a
[fresh passive observer](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedEncounterClient.java)
checks the final round 4 map and datastore without writing or executing the library.

The [socket-free cases](../src/MapTool.Headless.Java/src/isolatedMutation/client/IsolatedCombinedTests.java)
check that gameplay remains unavailable before confirmation. They cover
duplicate initialization attempts, stale campaign generation, lost
registration, repeated data messages and injected transport failures.
If sending the startup write fails after dispatch begins, initialization
remains uncertain and gameplay stays blocked. If the local token setter
runs and sending its update fails, the writer stops without sending the
initiative list. The token update remains uncertain. The confirmed startup
write and earlier verified move retain their separate results. These tests
provide no atomic rollback guarantee. Partial delivery on a real connection
remains untested.

This exercise uses an invented fixed library, five generated actors and
a fog-free map. Real PF2E initialization, first initialization, remote asset
download, deferred UI work, linked actors, multi-object updates, recipients
and real-framework movement exposure remain separate gates. Any extension
requires reviewed lifecycle, effects, authority and recovery evidence for
the intended framework and snapshot. The historical 6C.3D uncertain outcome
and pause remain in effect, with the existing authorization boundaries and
upstream assessment prerequisites for further substantial runtime work.

## Linked synthetic registration and writes (MVP 2H.10)

The [Linked fixture](../src/MapTool.Headless.Java/src/isolatedMutation/common/LinkedFixture.java)
extends the 2H.9 synthetic library with a master token, a linked copy and
an unrelated decoy on two additional maps. One writer retains registration
after two ordinary datastore messages. The host verifies both imports before
gameplay. One approved move sends a token with its movement history. One
approved Next produces four ordered property and state changes on the
incoming actor and linked tokens, then publishes the initiative list.
The host checks eight frames in total and verifies both server and desktop
models. A fresh passive observer verifies the final maps and datastore.

The [writer](../src/MapTool.Headless.Java/src/isolatedMutation/client/LinkedRefreshSource.java)
reads the master, copy and active maps in groups of three, up to 510 reads.
Sequential reads cannot establish an atomic snapshot. A known partial
prefix allows only bounded readback. Cancellation, a late response, a
regression to a previous map version or partial delivery cannot authorize
the next operation. A local sender return cannot establish host import.
The six socket-free cases cover success, a mixed prefix, a partial update,
a failed second startup write, cancellation and stale state.

Two hosted trials took 4.01 and 3.79 seconds for the move and Next including
host coordination. In the second trial, host-confirmed initialization took
2,268 ms and prechecks finished at 3,465 ms. The MCP move took 408 ms and
Next took 274 ms. Both trials verified process exit and TCP closure.
Automatic approvals remain confined to generated fixtures. For the actual
PF2E archive, see the separate [resource order assessment](NATIVE-FRAMEWORK-COMPATIBILITY.md#resource-enumeration-and-exact-ordinary-frames).

## Restricted synthetic pursuit (MVP 2H.12-R2 and R3)

The [test launcher](../src/MapTool.Headless.Java/README.md#isolated-pursuit-rehearsal-mvp-2h)
selects a generated library and three generated maps. The driver binds the
host's expected effects before initialization. Two ordered datastore imports
and retained registration must be confirmed before the first gameplay grant.
The driver previews and separately approves each move and Next on the same
MCP connection. C# checks the actor, typed effects, fog identity and chat
recipients against the host schedule. The Java writer rechecks the three
maps, approved target and native route before dispatch.

Over two rounds `RestrictedFixture` expects 148 gameplay messages. Ten
moves publish full tokens with path history. On each PC move the movement
callback must succeed before the three fog commands. The ten advances
include 48 state writes and 30 counter writes on the encounter map, 12
state writes on the master and 12 on the linked copy. The decoy receives
none. Each advance also sends NOTGM then GM chat and one initiative
update. Equal assignments count even when the final map digest stays equal.

`RestrictedHostEvidence` and `RestrictedEncounterEvidence.ps1` compare
ordered receipts, hosting-GM presentation and receiver-specific state.
The detached fog expectation is specific to the generated one-cell,
unobstructed daylight case. The writer uses native `ZoneView`. The fresh
observer checks settled state after the writer leaves. This supplies no
player display evidence. An unexpected prefix stops further publication.
Neither this test nor [offline resource-order qualification](NATIVE-FRAMEWORK-COMPATIBILITY.md#isolated-compatibility-decision-mvp-2h12-r1r3)
opens a production framework writer.

## Reuse trade-off

Adapting pinned primitives is moderate work and avoids another protocol stack or pathfinder. A client-only backport cannot change server ordering. A matched upgrade is substantially larger and leaves callbacks coupled to the UI. Upstream `ServerMessageHandlerModelThreadTest` covers map and label events. `InitiativeListTest` covers current-entry handling during edits. Reuse these patterns and add direct write/read cases. A dedicated server still needs independent verification because `InitiativeList.getZone()` can consult the global client campaign. Verify licensing and provenance before adapting external material.

Before migration, revisit [upstream lifecycle findings](REUSE-UPSTREAM.md). Local registration can run initialization, remote GM publication can upload assets, and an absent flag in an existing namespace may become true where the controlled overlay would set false. Test passive replacement, absent and explicit flags, late join and shutdown separately. Test overlapping library names too. The pin's `LibraryManager.getLegacyEventTargets` compares distinct namespace futures, while the newer API compares strings. Duplicate dispatch is a hypothesis requiring a fixture before considering a narrow fix.
