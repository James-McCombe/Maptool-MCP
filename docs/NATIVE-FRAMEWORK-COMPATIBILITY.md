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

## Drann Quays compatibility extension (MVP 2H.10A)

**Retain MapTool 1.18.9 for the approved pursuit preparation.** Reuse the
same isolated comparison snapshots and the 2H.8–9 implementation. The
pinned source checkout still reports `0016acbddd8958a588caa0c8faaee862420251e9`;
the inspected movement, fog, chat, token and server sources are unchanged.
The develop revision remains `4b9450efb946528609d43d5d239c302e99178159`.
The following extends the earlier static assessment using those local
sources, the existing adapter and previously recorded framework findings.
It establishes adaptation choices and test obligations. It includes no
new campaign inspection, framework execution, build, hosting or live reads.

### Movement and exposure

The matched pursuit map has fog enabled according to the earlier
[campaign investigation](NATIVE-MUTATION-ASSESSMENT.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7).
`NativeTokenMovement` and `NativeMutationIpc` currently exclude it from
their production write path. Extend isolated rehearsal first and retain
those production restrictions until exposure and callback outcomes are
independently verified.

- Pin `client/tool/PointerTool.java` 1743–1753, 1864–1910 commits movement
  and its callback before final exposure, and processes explicit waypoint
  actions separately. The remote-server branch requires fog and evaluates
  three policy/ownership cases. Auto-reveal allows the current owner, or a
  GM moving a token with owners. A distinct GM policy controls unowned
  tokens. `AppUtil.playerOwns` 313–322 and `ZoneRenderer.getOwnedTokens`
  2069–2081 establish eligibility of the selected token first. Develop
  `PointerTool.java` 1772–1782, 1893–1938 retains this behavior. Personal
  server preferences are a separate path. Establish these inputs from the
  actual campaign, authenticated role and server policy, including the
  waypoint-exposure setting. Recheck at proposal and dispatch. GM route
  eligibility alone does not establish absence of fog effects.
- Pin `client/ui/zone/FogUtil.java` 188–275 and 357–449, develop 188–275 and
  355–447, compute visibility through `ZoneView`. With waypoint exposure
  disabled, the path branch uses every snapped path cell (final point for
  unsnapped movement), flushes cached visibility between samples, unions
  the visible areas, updates the token's exposed-area history, and sends
  both `exposeFoW` and `updateExposedAreaMeta`. Endpoint or waypoint exposure
  can send additional `exposeFoW` messages. The latter predicates check
  sight and owner-only visibility, whereas the path branch may create
  exposed-area metadata even for a token without sight. Preserve empty
  history creation and existing shared history associations. A position
  rollback cannot undo exposure automatically.
- Reuse `ZoneView.getVisibleArea(Token, PlayerView)` and `flush(Token)`
  (pin `client/ui/zone/ZoneView.java` 530–585, 764–785; develop 636 onward,
  835 onward) with an explicit native GM view and the detached owning map.
  The native visibility path intersects sight and per-token illumination.
  The existing [NativeVision](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeVision.java)
  sample bounds and topology checks are reusable, but its topology-only
  point result does not establish that intersection. `ZoneView` registers
  itself with the event bus in its constructor (pin 164–170, develop 213
  onward); unregister an isolated view on disposal, and avoid retaining a
  view into replaced campaign state. Bound the real route and visibility
  calculation, treat solver failure or ambiguous empty output separately,
  and prove geometry and cache parity with synthetic tests.
- Pin `ServerCommandClientImpl.java` 456–462, 590–599 and develop 449–455,
  586–595 provide the native exposure and metadata encoders. The exposure
  command applies its area locally before sending. `Zone.exposeArea` pin
  1185–1225 / develop 1312–1351 accounts for shared versus individual fog,
  strict token management and vision-off global accumulation. The existing
  `Zone` overlay removes unused frame accesses in that method. The pin's
  server (`ServerMessageHandler.java` 254–257, 279–286, 607–616) and desktop
  (`ClientMessageHandler.java` 197–205) apply separate messages on the EDT.
  The metadata command identifies an exposure GUID, which can be shared
  by different tokens. Authoritative verification must include both full
  global area and addressed history, all affected tokens and unrelated
  histories. Use the existing native DTO paths and
  [fog regression fixture](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeGameplayFogTests.java),
  including geometry rather than merely bounds or metadata counts.

For a no-exposure move, require evidence that the complete native
eligibility branch is closed for the specific token, or a verified native
exposure sequence with no observable change. A fog-free copy alone supplies
no such evidence. Where exposure is due, capture the ordered token move,
callback and exposure effects on a disposable copy and compare each local
and authoritative effect. Reuse the current native path metric, topology,
movement history and initiative transition checks. A route or sight query
does not grant movement or fog-write authority.

### Framework read paths, linked effects and delivery

The prior matched-archive findings for these callbacks are recorded under
[2H.7](NATIVE-MUTATION-ASSESSMENT.md#framework-readiness-for-a-two-round-pursuit-mvp-2h7).
No framework-specific semantics need to move into the generic MCP.

| Native path | Pin and develop findings, adaptation |
| --- | --- |
| Frame query and token visibility | PF2E's movement callback queries its initiating inventory frame. The existing `MacroDialogFunctions` overlay allows `isFrameVisible`, retaining native argument validation and closed-frame behavior. The framework's visibility helper invokes MTScript `getVisible` for current-map objects. `TokenVisibleFunction.java` 56–75, 152–174 / 55–74, 151 onward checks trust, token visibility and owner-only eligibility of the executing player. GM ownership succeeds and the result contains no fog geometry. The framework's off-map branch is documented to return true. Preserve native reads and review actual broadcast recipients rather than treating this predicate as authorization. |
| Token enumeration and lookup | Pin `JSAPITokens.java` 33–57, 94–129 requires the renderer, while develop 33–57 uses explicit zones for enumeration and 97–133 retains renderer use for ID lookup. The existing overlay resolves both enumeration forms, selections and ID lookup through `NativeContext`, preserving trust and owner filtering. Pin `JSAPIToken.java` 269–272 / develop 264–267 tests current-map membership via object identity. The existing overlay retains that identity test with an explicit current map. Keep current-map priority for reads. Require a unique attached map/token for every separately approved linked write. |
| Several token/property/state changes | Keep the native typed `Token.updateProperty` and the explicit-map sender reused by [NativeTokenDeltas](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeTokenDeltas.java). Extend the isolated one-call scope into an ordered, bounded set of reviewed effects with exact map, token, operation, value and expected prior observations. Recheck current client, campaign generation and unique attachment before each local mutation and send. Reject extra, missing, stale, ambiguous, nested, out-of-thread and unreviewed effects, even when the script catches the rejection. Native setters can publish intermediate changes and native deltas have no atomic rollback. Refresh all affected maps before approval and after delivery, comparing unrelated token/map fields. |
| Chat and recipients | Pin and develop `JSAPIChat.java` 29–44 call `MapTool.addGlobalMessage`. Pin `MapTool.java` 781–824, 866–896 / develop 798–841, 883 onward filter locally and emit non-ME messages through `ServerCommandClientImpl.message` (pin 328–331, develop 326–329). The pin server relays `MESSAGE_MSG` to other connections (109–132); the receiver performs audience filtering. `NativePresentation.chat` records only the locally eligible presentation. The actual `MessageMsg` tuple and declared audience therefore need separate capture, admission and verification. In particular `gm` and `not-gm` can produce separate frames even if the local GM only sees one. Delivery and recipient visibility are different, and the protocol relay is not confidentiality. |
| Deferred and peer execution | Both revisions retain native `ExecFunction.java` 116–154 and `MacroLinkFunction.java` 191–223 scheduling via `EventQueue.invokeLater`. The actual sender (pin `ServerCommandClientImpl.java` 334–357 / develop 332–355) may invoke local self before constructing an outbound frame. Retain the existing [NativeDispatch](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeDispatch.java) interception before either queueing or immediate execution and extend isolated callback accounting as needed. Observe and withhold the one reviewed ordinary self-call only. Reject unreviewed requests, peer calls and late/cross-thread effects; a socket filter alone cannot prevent local execution. Preserve `NativeEvents` inbound targeted execution failure behavior. |

### Ordinary initialization and readiness

Reuse the instrumentable ordinary lifecycle and authorized callback scope
described in [6C.3C–D](HEADLESS-RUNTIME-INVESTIGATION.md#offline-pf2e-ordinary-initialization-6c3c).
It already establishes the expected prior fixture's 23 native writes, 22
properties, exact enabled-source restoration, generated-button reuse and
one deferred self-request withheld before its queue. Requalify the actual
archive, datastore types, prior values, flag, source/button inventory,
native target identity and connection before a new attempt. Registration
must retain the JS context on the same acting client through movement and
initiative. Readiness depends on local terminal observations and matching
native transport and authoritative effects; keep general execution closed.
The historical uninstrumented 6C.3D uncertain outcome remains unresolved.

The pinned host queues native token, fog and initiative effects, and
forwards ordinary data and chat messages. The develop model-thread and
server-owned storage changes increase migration scope and do not remove
the separate effect, visibility and dispatch authorization requirements.
Continue with one writer, per-operation human approval where required,
native proposal revalidation, explicit expected ordered callbacks and
bounded authoritative readback. Stop on unexpected, incomplete or uncertain
effects without automatic retry or restoration.

The existing isolated harnesses, native model calls and pinned adapters
offer the narrowest implementation and regression cost. An upgrade or
selective token-ownership/model-thread backport would add lifecycle,
wire compatibility and host testing without eliminating these gates. An
independent fog or script interpreter would duplicate native algorithms
and require new parity proof. No dependency upgrade, copied external code
or attribution changes are needed for this extension. The same AGPL
notices and pinned provenance remain applicable. Offline actual-framework,
isolated connected and owner-authorized sandbox validation remain separate
milestone evidence.

### Resource enumeration and exact ordinary frames

This additional isolated source comparison concerns the ordering of
add-on resources during ordinary initialization. The local 1.18.9 checkout
remains at `0016acbddd8958a588caa0c8faaee862420251e9`, and the inspected
library enumeration and JSON sources match that checkout. The comparison
uses the same fixed develop snapshot (`4b9450efb946528609d43d5d239c302e99178159`).
The reviewed embedded PF2E 0.16.0 archive matched its existing SHA-256 pin.
No framework or native code was changed or executed for this comparison.

- Pin `model/library/addon/AddOnLibrary.java` 190, 388–389 stores resource
  paths in an immutable `Map.copyOf` and returns its key set as an unsorted
  list. `client/functions/LibraryFunctions.java` 97–109 appends those paths
  to the native `library.getContents` JSON array in the returned order.
  The ordering of this immutable map is unspecified and may differ between
  JVMs, even for identical add-on assets. Develop `AddOnLibrary.java` 167,
  331–343 explicitly addresses cross-start variability by sorting the
  returned paths. Develop `LibraryFunctions.java` 98–109 retains the
  direct iteration of the resulting list.
- PF2E `library/mtscript/public/onInit.mts` 5–19 collects scripts and PNG
  paths from that enumeration, registers or evaluates the scripts at
  21–28, and inserts the PNG paths into `image_dict` at 30–38 before the
  first `setLibProperty` at line 40. The matched archive has 83 PNG paths
  and 83 distinct filename prefixes under the initializer's key derivation.
  Thus a resource-order change can change the JSON member order without
  changing which image key resolves to which archive resource. The separate
  `Load_Addon_JSON.mts` 1–14 walks the enumeration again for static imports
  and then loads glossary and themes. The existing ordinary guard permits
  the 19 distinct static import targets to occur in varying order.
- Pin `client/functions/json/JSONMacroFunctions.java` 248–263 dispatches
  `json.set` to the native JSON object implementation for this value.
  `client/functions/json/JsonObjectFunctions.java` 187–201 copies the
  object and adds the requested members. `model/gamedata/MTScriptDataConversion.java`
  80–95, 122–126 converts applicable values to native JSON objects, and
  `model/gamedata/MemoryDataStore.java` 402–407 encodes the object as Gson
  JSON text in its DTO. `client/ServerCommandClientImpl.java` 640–642 places
  that typed value into the native `UpdateDataMsg`. These paths do not
  establish canonical member order. The existing [synthetic first-write
  probes](NATIVE-MUTATION-ASSESSMENT.md#synthetic-first-write-diagnostics)
  show that reordered members can compare equal as objects while producing
  different exact encoded frames.

This is a concrete mechanism consistent with the historical 6C.3D
counter sequence. It does not establish which frame was generated or
whether the old host received a write. Confirmation for the current
fixture requires independently captured native notification and frame
fingerprints for all 23 ordinary writes, including both enabled-source
writes, and comparison of the settled native datastore across fresh
processes. Keep typed semantic comparison diagnostic only. An attempted
frame must still equal the authorized exact native frame. A host whose
settled datastore differs from the qualifying offline representation
cannot be admitted for the same-value ordinary trial on that evidence.

An independently written, isolated resource-order adapter could use a
stable enumeration on both an isolated host and its fresh writer. This is
a small change in the existing `AddOnLibrary` adapter boundary, but the
order also governs script registration and resource traversal. Validate
terminal registration, script dependencies, the two-pass static import,
all exact ordinary frames and unchanged unrelated data. A stable order on
the writer alone cannot guarantee the same bytes as an already initialized
stock host.

For a stock host, another isolated option is an explicit reviewed ordering
of the PNG resource subsequence for the exact prepared `ca.pz2e` instance.
The authoritative native `image_dict` must first establish a complete
one-to-one mapping of its member order to the 83 verified archive paths.
Preserve the native order of other resources and reject missing, duplicate,
unknown or mismatched entries. This could reproduce the host's existing
image JSON bytes without modifying the framework or substituting a
datastore value. It still changes the observed resource enumeration and
requires separate narrow compatibility, authority and repeated exact-frame
proof. It cannot assume that other properties are order-independent.
Reordering a generated outbound JSON value after callback evaluation would
instead change the requested bytes and defeat the existing exact
notification-to-frame comparison.

A matched migration to the newer runtime would supply stable resource
order while adding the previously identified overlay, protocol and server
compatibility costs. A selective adaptation confined to resource enumeration
has a smaller test surface, but does not change an unmodified 1.18.9 host's
existing datastore. Retain the pin, and do not import upstream implementation
code or infer authorization from this comparison. Neither deterministic
ordering intervention nor a different representation-update policy is
established by this research.

### Isolated deterministic resource profile (MVP 2H.10B)

The first two-process native ordinary rehearsal completed both callbacks,
matched the private datastore handoff, and captured every expected frame.
The second process produced a changed settled datastore despite matching
its own final native frame fingerprints. Cross-process comparison identified
two differing properties, `image_dict` and `pz2e_glossary`. These results
are specific to the reviewed disposable fixture. The old connected outcome
remains unresolved.

PF2E's `library/public/script/Foundry/load_glossary.js` 4–29 walks the
same resource enumeration, merging the four non-SF2E language resources
via `Helper/merge_dict.js` 7–28. It then writes the result through
`Helper/addon_data.js` 3–6. Pin `client/functions/MacroJavaScriptBridge.java`
280–287, 319–342 recursively converts JavaScript objects to Java `HashMap`
objects and serializes the converted maps with Gson before the MTScript
datastore conversion. The local develop bridge still uses `HashMap`
(339–345). Glossary order therefore cannot be inferred just from ordinary
JavaScript JSON member order.

Static examination of the four reviewed language files found string
leaves and no conflicting scalar values. The R1 check also identified a
single key shared by an object and a nonempty string. In
`Helper/merge_dict.js`, `mergeDeep` 7–29 recurses when both operands are
objects and assigns incoming strings. An existing nonempty string survives
an incoming object, so the string wins in either order. All 24 modeled merge orders
produced the same semantic glossary. Modeling the pinned bridge's string
hash and map iteration, followed by compact JSON serialization, identified
two language resource orders reproducing the saved native glossary JSON
text exactly. This model requires actual native frame comparison before
it can support an initialization grant.

The next two-process rehearsal with the image and language ordering
adapter also completed locally and matched its datastore handoff. The
`image_dict` and `pz2e_glossary` frames matched across processes. The only
remaining mismatch was `pz2e_themes`. PF2E's
`library/public/script/Display/setup_themes.js` 4–16 reads the four theme
resources in `library.getContents` order and inserts each object under its
distinct `themeName`, then calls the same native `write_data` bridge.
The reviewed resources contain four unique names with string leaves.
All 24 modeled merge orders have identical semantic content and two
distinct modeled native JSON orders. Lexical resource order reproduces
the saved theme JSON text in this static model.

The ordinary source scan finds three enumeration-dependent aggregate
properties (`image_dict`, `pz2e_glossary`, `pz2e_themes`). The 19 static data
imports have 19 distinct derived property names. The other enumeration
calls are in the disabled first-initialization path and generic helper
functions outside the traced ordinary callback. Script registration still
uses the native script traversal and requires its own terminal evidence.

For the new isolated test profile, the separate [staged resource-order
patch](../src/MapTool.Headless.Java/src/isolatedHost/resource-order.patch)
and [helper](../src/MapTool.Headless.Java/src/isolatedHost/java/PursuitResourceOrder.java)
are applied only to non-synthetic campaign host and rehearsal outputs.
They require the guarded `pf2e-pursuit` profile, the exact library identity,
the complete 361-resource membership, and independently fingerprinted
subsets of 83 PNG, four language and four theme resources. Numeric
permutations of the sorted, verified subsets reproduce the reviewed saved
image member order and one modeled saved-compatible glossary and theme
order. All other resource slots, including scripts, retain their order. The
framework still evaluates its normal callbacks and passes its native typed
values through the unchanged exact guards. No stock JAR, production overlay
or framework archive is modified.

The [offline eligibility launcher](../src/MapTool.Headless.Java/Invoke-PursuitFrameEligibility.ps1)
supports `-NativeResourceOrder` to measure the original enumeration in
fresh isolated processes. Evidence from that diagnostic never qualifies
a connected grant, even if its exact frames happen to match. A stable-order
proof still requires complete independent native frame fingerprints and an
identical settled host datastore before granting ordinary initialization.
An already initialized unmodified desktop host may retain another exact
ordering and fail this gate. The historical 6C.3D outcome remains uncertain.

### Stock host comparison

Two independent pairs of socket-free native processes passed with the
three-subset profile. Each pair matched all 23 frames including the final
restoration. Both pairs produced the same 22 distinct frame fingerprints
and settled native datastore digest. Each process still allowed only
the reviewed 19 static imports between the fixed boundary writes.

A separate passive visit compared the unmodified sandbox's handshake
against those fingerprints. Reconstructing the typed update envelopes
locally from its current values produced **20 exact matches out of 22**.
`image_dict` and `pz2e_themes` differed. The complete normalized store
digest also differed. An independent comparison with the saved data
matched the nested keys and string leaves in all three aggregate objects.
These observations are consistent with ordering differences but do not
identify the original traversal or prove ordering was the only difference.
No live update was sent. The fixed profile cannot qualify this host.

The [R1 rehearsal](#offline-adaptive-order-proof-mvp-2h12-r1) tests this
approach against an independent offline producer. A stock session still
requires its own exact comparison and authorization. A fresh GM reload
can change resource order. A previously measured order cannot authorize
the next session. Even exact equality leaves the [stock host's import
verification limit](HEADLESS-RUNTIME-INVESTIGATION.md#drann-quays-pursuit-readiness)
unresolved.

## Isolated compatibility decision (MVP 2H.12-R1–R3)

**Retain 1.18.9 for the following isolated work.** This pre-implementation
review at `35cff77` confirmed the [pinned checkout](#comparison-boundary)
and clean inspected sources, the [application JAR digest](../third_party/maptool/1.18.9/provenance.md)
and the presence of 14 relevant native classes. All seven protocol schema
hashes matched across the checkout, JAR and repository. These static checks
do not establish source-to-binary equivalence. The review reused the fixed
develop comparison and involved no build, execution or campaign access.

**R1 — Adaptive resource order.** Reuse the [three verified resource subsets](#isolated-deterministic-resource-profile-mvp-2h10b)
and native encoders. Bind any candidate to the supplied offline datastore
DTO and verified library. Require a complete, unique mapping of image keys
to PNG paths. For each four-file subset, at most 24 orders need examination.
The JavaScript bridge's `HashMap` conversion can give several orders the
same output. A reproducible candidate cannot identify the host's original
traversal. Reject invalid or unmatched inputs and preserve every other slot,
including scripts. A modeled match alone cannot qualify startup. Keep
independent fresh-process checks of all 23 exact native frames and the
complete settled store. Never rewrite outbound JSON to match a target.

**R2 — Restricted authorization tests.** Keep startup and individual gameplay
grants separate. Bind them to the acting client, campaign generation,
framework identity and reviewed effects. Require terminal registration and
independent import evidence before gameplay. Pinned
`server/ServerMessageHandler.java` 109–132
relays data and chat. `client/ClientMessageHandler.java` 451–458 imports
without replying. `server/ServerHandshake.java` 321–330 exports values
without import history. Distinguishing every equal-value replacement from a
skipped write requires a witness at the importer. Keep synthetic evidence
isolated from production grants.

**R3 — Generated synthetic MCP integration.** Extend the [linked fixture](NATIVE-MUTATION-ASSESSMENT.md#linked-synthetic-registration-and-writes-mvp-2h10)
to retain registration through callbacks, movement, fog and initiative on
one persistent client. Map writes queue on the EDT while `GetZone` can
overtake them (server handler 280–286, 331–345, 396–405, 607–625, 811–815).
Check ordered effects and complete receiver-specific map projections,
including global exposure, addressed history and unrelated entries
(`model/Zone.java` 2327–2337). Sequential reads cannot certify an atomic
multi-map change. Check chat envelopes and audience separately from
delivery or display. Stop on partial, stale or uncertain evidence.

**Cost.** Adapting these fixtures is moderate work. A small sorting
backport cannot reproduce arbitrary existing host orders. A matched
[develop upgrade](NATIVE-MUTATION-ASSESSMENT.md#build-and-protocol) requires
substantial wire, overlay and lifecycle revalidation. Its server-owned store
still cannot attest desktop imports. Independent serializers or fog engines
would add parity work. No upstream code, dependency or production overlay
change is needed for this decision.

### Offline adaptive order proof (MVP 2H.12-R1)

The [launcher](../src/MapTool.Headless.Java/Invoke-PursuitFrameEligibility.ps1)
uses a fresh native producer with its original resource enumeration. It
passes the same bounded, digest-checked datastore packet privately to two
fresh JVMs. Neither consumer receives the producer's resource order.
Each [derives a candidate](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/Pf2eAdaptiveResourceOrder.java)
from the target image dictionary and the pinned archive. Both four-file
searches use the native JavaScript bridge and datastore conversion to
select the first exact candidate. Only the three reviewed subsets can move.

Each consumer imports the target, runs the ordinary initializer and must
preserve the complete settled store. Qualification requires a different PNG
order from the fixed profile, two matching derived profiles, registration
and all 23 exact native writes in each process, including both enabled-source
writes. The profile fingerprint binds the archive, path membership, subset
orders and target digest. The observed and derived fingerprints can differ
because multiple orders can produce identical native values.

The [offline report](../src/MapTool.Headless.Java/PursuitFrameEligibility.ps1)
keeps `eligible=false` even when `offlineQualified=true`. No historical
stock snapshot is replayed. No desktop import is inferred from this result.
