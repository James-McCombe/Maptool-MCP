# Native movement and initiative assessment (MVP 2A)

## Decision for owner review

Keep MapTool 1.18.9 and one persistent Java GM client managed by the C# MCP application. Start with an offline authorization and verification proof, then one initiative advance in a known vanilla fixture. Keep the 16-tool observer read-only by default. Neither version provides a complete headless replacement for desktop movement and framework callbacks.

## Evidence

Local main was `16920c1`. The [1.18.9 checkout](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9) and application JAR SHA-256 matched the [pathfinding assessment](NATIVE-PATHFINDING.md#reuse-decision). The [fixed develop snapshot](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159) came from the GitHub source archive with a matching revision comment. Java references below are relative to `net/rptools/maptool`.

This isolated comparison used static inspection, schema compilation and patch checks. The earlier cross-compilation results are historical. No application build, runtime test, desktop access or campaign interaction was performed. The earlier Drann Quays round used desktop controls with read-only MCP observation. Headless writes remain unverified.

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
3. **2E and 2F, separate approvals.** Use the disposable vanilla host first. Compare the sender's result with the host and a fresh join, including movement history. Then seek authorization for exact live operations with GM observation. No automated restoration. Check both GM and player at major releases.
4. **2G and 2H, separate framework decision.** Deny unknown or hook-dependent cases until veto, fog, completion and other effects can be demonstrated. Keep [6C.3D](HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d) paused. Require separate authorization for a PF2E round.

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

## Reuse trade-off

Adapting pinned primitives is moderate work and avoids another protocol stack or pathfinder. A client-only backport cannot change server ordering. A matched upgrade is substantially larger and leaves callbacks coupled to the UI. Upstream `ServerMessageHandlerModelThreadTest` covers map and label events. `InitiativeListTest` covers current-entry handling during edits. Reuse these patterns and add direct write/read cases. A dedicated server still needs independent verification because `InitiativeList.getZone()` can consult the global client campaign. Verify licensing and provenance before adapting external material.

Before migration, revisit [upstream lifecycle findings](REUSE-UPSTREAM.md). Local registration can run initialization, remote GM publication can upload assets, and an absent flag in an existing namespace may become true where the controlled overlay would set false. Test passive replacement, absent and explicit flags, late join and shutdown separately. Test overlapping library names too. The pin's `LibraryManager.getLegacyEventTargets` compares distinct namespace futures, while the newer API compares strings. Duplicate dispatch is a hypothesis requiring a fixture before considering a narrow fix.
