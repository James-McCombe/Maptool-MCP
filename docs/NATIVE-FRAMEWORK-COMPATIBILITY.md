# Native framework compatibility (MVP 2H.8A)

**Retain MapTool 1.18.9.** This pre-implementation assessment selected narrow
native adaptations for isolated synthetic validation. The production framework
writer remains closed pending callback, effect and delivery proof. Neither the existing
pin nor the compared develop snapshot establishes headless framework parity.

## Comparison boundary

Compared local source for [1.18.9, revision 0016acb](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9)
and the isolated [develop revision 4b9450e](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159)
under `artifacts/mvp2a-4b9450e/comparison`. The pinned checkout reported the
expected revision, and its reviewed movement and initiative files had no local
Git changes. The develop snapshot identity comes from the earlier
[2A archive and schema comparison](NATIVE-MUTATION-ASSESSMENT.md#evidence).
Source references in this review are relative to `net/rptools/maptool`, with
line numbers for the unmodified source of the indicated revision.

The earlier patch checks found that 27 of 38 adapter files failed to apply to
develop, with 78 original-side hunk matches, two patched-side matches and 67
neither-side matches. The token-delta envelope and nested token schema changed.
Those checks are historical evidence. This extension inspects the specific
callback dependencies identified in [2H.7](NATIVE-MUTATION-ASSESSMENT.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7)
against the same source snapshots. No new build, schema compilation, test,
hosting, network, personal campaign or framework access was performed.

## Native dependencies and overlay disposition

| Dependency | Pinned and comparison evidence | Disposition on 1.18.9 |
| --- | --- | --- |
| Frame visibility | `client/functions/MacroDialogFunctions.java` 74–94 (pin), 77–97 (develop) both validate reserved names and parameter count. `client/ui/htmlframe/HTMLFrame.java` 89–94 / 93–98 returns false when the frame map has no matching name. `HTMLFrameFactory.java` 264–270 / 280–286 delegates to the predicate. | Exempt only `isFrameVisible` from the blanket interaction rejection in the [overlay](../src/MapTool.Headless.Java/native-stage-one.patch), retaining parameter validation and desktop behavior. Reuse the closed-frame predicate if the no-window test confirms it is safe. Headless HTML requests remain captured, with no registered interactive frame. Preserve all other interaction restrictions. |
| JS property and state deltas | Pin `client/script/javascript/api/JSAPIToken.java` 199–207, 290–297 mutates locally before the renderer-dependent `client/ServerCommandClientImpl.java` 253–262 overload. Its explicit-map sender at 235–250 already encodes native typed updates. Develop `JSAPIToken.java` 195–202, 285–292 still mutates before sending. Develop `ServerCommandClientImpl.java` 237–259 resolves `Token.getZone()` and updates locally even when there is no zone to identify remotely. | Resolve the exact attached token and its unique owning map and authorize the intended effect before mutation. Reuse native setter and explicit-map encoding semantics while preserving the pinned wire contract and ordinary desktop call paths. Reject detached, stale or ambiguous objects. The newer detached-token behavior cannot establish publication. Keep unsupported gameplay effects outside the approved scope. |
| Explicit map and token lookup | Develop `model/Token.java` 538–565 and `model/Zone.java` 474, 1632–1726, 2211–2213, 2374–2400 retain the owning zone across model operations (#6321). Develop `client/MapToolClient.java` 251–273 returns null without a desktop map (#6184), while `util/FunctionUtil.java` 155–217, 239 carries a resolved zone or uses that current-map lookup. | Keep [NativeContext](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeContext.java) and the existing FunctionUtil, FindTokenFunctions and JS token lookup overlays. A lookup returning the first matching GUID is inadequate for write admission. Avoid introducing a second ownership index or backporting the token/zone lifecycle. |
| Initiative reads | Pin `model/Token.java` 2445–2469 obtains initiative occurrences through the renderer. Develop 2189–2219 reads the token's owning zone and returns an empty result when detached. Both versions of `client/functions/CurrentInitiativeFunction.java` 79–103 and `InitiativeRoundFunction.java` 74–85 still dereference the current renderer. `TokenInitFunction.java` 82–90 / 84–92 formats all occurrences. | Adapt only required read paths to explicit current/owning map context. Retain native occurrence ordering, state formatting, permissions and no-entry behavior. Preserve the old list state during the change callback. Leave initiative edit branches closed. Reject missing or inconsistent callback context. |
| Fog and movement | `client/tool/PointerTool.java` 1864–1910 / 1893–1938 retains the same ownership, GM, policy, waypoint and end-of-move exposure decisions. Both `client/ui/zone/FogUtil.java` 224, 234, 265 and 357 onward (355 onward in develop) use renderer view inputs and send exposure-related updates. Develop `model/Zone.java` 1328, 1383, 1421 still uses frame objects. | Keep the existing Token lighting and Zone fog flush guards. Those guards and native pathfinding do not prove native fog effects. If authorized policy and token ownership establish that exposure does not run, test that restriction and recheck it at proposal and dispatch. Otherwise require separate exposure parity proof before headless movement on that map. |

Native initiative advancement retains its callback ordering in both revisions
(`model/InitiativeList.java` 288–309 / 298–319). Movement still publishes the
token before evaluating its hook (`client/ui/zone/renderer/ZoneRenderer.java`
369–526 / 351–508). Both `util/EventMacroUtil.java` 87–123, 204–208 /
86–123, 179–183 catch script failures. Keep independent completion evidence.
A native no-veto result or a locally completed call cannot establish a
successful callback or related server effects.

## Registration, storage and model ownership

The existing [upstream assessment](REUSE-UPSTREAM.md) remains applicable.
Specific lifecycle checks against the fixed develop source add the following
constraints for the synthetic readiness work.

- Develop `model/library/addon/AddOnLibraryData.java` 83–95 sets a missing
  flag true, and `AddOnLibrary.java` 347–352 ensures the namespace. The pinned
  controlled overlay instead distinguishes an absent namespace from an existing
  namespace with a missing flag and validates the flag's native Boolean type.
  An explicitly false flag enters ordinary initialization in both versions.
  Keep that verified baseline separate from missing or true flag tests.
- Develop `AddOnLibrary.java` 507–554 composes asynchronous initialization
  steps without returning their terminal future. Lines 578–598 can queue
  MTScript on the EDT, and 607–614 use the trusted regular JS context.
  Lines 404–409 remove the add-on context only. `AddOnLibraryInitTest.java`
  214–350 covers regular/add-on context separation and initialization errors.
  Retain the controlled overlay lifecycle and terminal observations. An added
  library or completed registration request cannot establish script readiness.
- Develop `model/library/LibraryManager.java` 160–200, 247–249 can publish
  library changes and upload assets as a remote GM. `ClientMessageHandler.java`
  461–500 imports remote changes using local registration. Maintain passive,
  no-echo registration, explicit grants and zero unsolicited outbound effects.
- Develop `server/ServerMessageHandler.java` 119–155 stores its own library and
  data state before relaying updates, whereas the pin's host relies on client
  data handling for the corresponding behavior. Develop model operations routed
  through `ModelThread` include the map snapshot at 739–751. The pinned read
  can overtake a queued write. Keep the current single-owner EDT runtime and
  distinguish local mutation, dispatch, host receipt, application and fresh
  observer readback. Neither snapshot scheme supplies atomic compare-and-swap.

The historical 6C.3D attempt began with a present false flag. Changes to
missing-flag initialization and newer server storage do not establish the
cause or authoritative outcome of that failure. Develop
`model/gamedata/UpdateClientsProxyNamespace.java` 58–81 catches notification
failures and still returns the local value. `ServerCommandClientImpl.java`
549–559 conditionally sends when connected with no acknowledgement, and
`model/gamedata/data/JsonObjectDataValue.java` 150–160 uses Gson serialization
without establishing canonical key order. Exact frame and independent server
application checks remain necessary. The historical authorization remains spent.

## Verification required before expansion

- Reuse `NativeGameplayMovementTests` for the closed-frame query, successful
  terminal marker, explicit veto, wrong argument count and reserved names.
  Verify no window, deferred request or unintended presentation effect.
- Extend `SyntheticTokenDeltaTests` beyond its current detached setter failure
  and separate exact encoder capture. Check attached cross-map objects,
  ambiguous or stale identity, typed property and state values, rejected effects
  before mutation, failure after local mutation, preservation of unrelated
  fields, and no automatic retry. Connected proof needs the host, peer and
  fresh observer to agree on each affected map and token.
- Extend `NativeGameplayInitiativeTests` and `NativeGameplayAuthorityTests`
  for old state during callbacks, new state afterward, round wraps, repeated
  entries, holds, native formatted values, absent context and callback failures.
  Require explicit expected effects, allowed recipients, terminal completion and
  refusal of deferred, late and cross-thread effects even if script catches
  the failure. Retain existing movement veto/reset chronology and effect
  preservation tests. Verify fog policy and exposure history independently.
- Exercise absent namespace, absent flag, explicit true and explicit false,
  passive replacement, registration without publication, reconnect and shutdown.
  Compare local notification, exact typed frame and effect acknowledgement.
  Preserve exact byte review and stop on ambiguous delivery.

Develop `HeadlessIdentityTest` covers current-map absence, lookup and identity
without a window. `InitiativeListTest` covers no-current-entry edits and
preservation of the current occurrence. `ServerMessageHandlerModelThreadTest`
covers map addition and label removal on the model thread. These are useful
regression references with narrower coverage than the required callback and
delivery proofs. No test from either revision ran in this assessment.

## Alternatives and provenance

Direct native calls plus small pinned adapters have the lowest current
investigation and regression cost. They reuse the stock protocol and callback
algorithms. A selective #6321 backport would affect token lifecycle, copies,
removal and lookup, and its develop sender depends on the changed token
protocol. A #6184 backport alone supplies no headless selected-map context.
A matched upgrade requires materially larger testing of overlays, lifecycle,
schemas, server storage, thread ownership and desktop interoperability.
Neither choice removes the remaining frame, effect-control or fog requirements.
An independent callback interpreter or fog engine introduces parity and
maintenance risks without evidence of an advantage for this milestone.

The reviewed upstream Java sources retain the RPTools AGPL-3.0-or-later
headers. Preserve the existing [NOTICE](../NOTICE) and
[pinned provenance](../third_party/maptool/1.18.9/provenance.md). Any future
external incorporation must record the selected immutable revision, paths,
notices, modifications and dependency licenses. No external code was
incorporated here.

On 23 December 2026 the [2H.8 implementation](NATIVE-MUTATION-ASSESSMENT.md#synthetic-framework-compatibility-mvp-2h8)
updated the existing pinned `JSAPIToken` and `MacroDialogFunctions` overlays
and added the three initiative classes listed above. The isolated host alone
adds a synthetic advertisement in `server/ServerHandshake.java`. The extra
writer grant patches this project's `NativeExecution.java` in the isolated
build directory. The stock JAR and upstream checkout remain unchanged.
Real campaign or framework trials, production admission and any migration
remain subject to their own approvals.
