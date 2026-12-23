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

The hosted datastore trial still uses a top-level script. The two proofs
leave connected ordinary callback completion unverified. The 6C.3D outcome
remains unknown and that work remains paused. Neither proof enables
framework campaigns for production movement or initiative writes.

## Reuse trade-off

Adapting pinned primitives is moderate work and avoids another protocol stack or pathfinder. A client-only backport cannot change server ordering. A matched upgrade is substantially larger and leaves callbacks coupled to the UI. Upstream `ServerMessageHandlerModelThreadTest` covers map and label events. `InitiativeListTest` covers current-entry handling during edits. Reuse these patterns and add direct write/read cases. A dedicated server still needs independent verification because `InitiativeList.getZone()` can consult the global client campaign. Verify licensing and provenance before adapting external material.

Before migration, revisit [upstream lifecycle findings](REUSE-UPSTREAM.md). Local registration can run initialization, remote GM publication can upload assets, and an absent flag in an existing namespace may become true where the controlled overlay would set false. Test passive replacement, absent and explicit flags, late join and shutdown separately. Test overlapping library names too. The pin's `LibraryManager.getLegacyEventTargets` compares distinct namespace futures, while the newer API compares strings. Duplicate dispatch is a hypothesis requiring a fixture before considering a narrow fix.
