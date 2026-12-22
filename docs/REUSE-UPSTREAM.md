# RPTools integration assessment

**Keep the 1.18.9 baseline. Test a matched upstream pair separately before
selecting any backport.** The biggest potential savings are in library and
model maintenance. The biggest migration risk is a change in what runs or
publishes during apparently local initialization.

Evidence compares [the pinned source](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9)
and [stage-one patch](../src/MapTool.Headless.Java/native-stage-one.patch)
with [RPTools/maptool develop at 4b9450e](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159).
All requested changes were merged to develop. The pin lacks the specific
changes below, including the earlier merges. Release dates alone are
misleading here. For example, pinned CampaignManager clears UI first and
ServerHandshake obtains both data and libraries from process managers.
Links identify PRs with file diffs and abbreviated merge commits. Named tests
are source evidence only. A dash means no test file changed in that PR.
Priorities and effort are estimates based on affected boundaries. Small means
a focused method and fixtures, medium spans several callers, large requires
revalidating runtime, wire or host behavior.

## Highest priority before any execution work

| Change and merge | Observed behavior and tests | Recommendation and local impact |
| --- | --- | --- |
| [#6278](https://github.com/RPTools/maptool/pull/6278/files) 894088e753 | AddOnLibraryData.initialize joins namespace creation before first property. Tests — | Already implemented for the controlled path. Our initializeControlled chains creation and flag writing asynchronously on the EDT. Preserve failure propagation and avoid blocking an executor that must make progress. Sending is no acknowledgement. Small ordering fixture, little benefit from importing this intermediate change. |
| [#6310](https://github.com/RPTools/maptool/pull/6310/files) f42b84a03b and [#6364](https://github.com/RPTools/maptool/pull/6364/files) ba49da3d0c | Namespace, MemoryDataStore, UpdateClientsProxyNamespace and synchronous Library.getLibraryInfo change the API underneath several overlays. MemoryDataStoreNamespaceTest, MemoryDataStoreTest and AddOnLibraryInitTest cover storage and first versus repeated initialization. | Upgrade together, large. Reassess DataFunctions, AddOnLibraryManager, importer, JS bridge and datastore completion assumptions. Keep passive loading, registration and execution distinct. Verify error paths independently. |
| [#6263](https://github.com/RPTools/maptool/pull/6263/files) 9b925c7ed3 | LibraryManager distinguishes local replay from publishing. Remote GMs can publish library changes including asset upload. ClientHandshake and ClientMessageHandler use local paths. Tests — | Upgrade, medium. Audit every register, replace and disconnect path. Test zero outbound writes during observation, no echo on replay and no stale registration after reconnect. Do not rely on GM status as permission. |
| [#6189](https://github.com/RPTools/maptool/pull/6189/files) 41dd6ad709 | MapTool.publishCampaignMacros sends the whole GM or campaign panel. MacroFunctions, MacroButtonProperties and panel/edit paths call it. Tests — | Upgrade, medium. Audit suppressed GUI paths and new sends against the frame allowlist. A whole-panel replacement risks lost concurrent edits. Require fresh panel comparison and independent readback for any future approved write. No benefit to static token macro discovery. |
| [#6344](https://github.com/RPTools/maptool/pull/6344/files) 0daa547f06 | MapToolServer owns compressed ServerGameData. ServerMessageHandler applies changes and ServerHandshake snapshots it. ServerGameDataTest, ServerGameDataMatchesClientsTest and ServerMessageHandlerGameDataTest cover round trips, equivalent updates and client-store isolation. | Upgrade host, large. A client patch cannot change join state on a vanilla pinned host. Compare host client, server snapshot and fresh joiner independently. No need to duplicate this store in C#. |
| [#6378](https://github.com/RPTools/maptool/pull/6378/files) 43eae3c43e | ServerAddOnLibraries maintains the list for handshakes without registering libraries. ServerAddOnLibrariesTest and ServerMessageHandlerAddOnTest cover message updates and process isolation. | Upgrade host with #6344, medium incremental effort. Check list, bytes and registration separately. A listed library proves neither successful transfer nor initialization. |

**A specific compatibility trap.** At the reviewed tip,
[AddOnLibraryData.initialize](https://github.com/RPTools/maptool/blob/4b9450efb946528609d43d5d239c302e99178159/src/main/java/net/rptools/maptool/model/library/addon/AddOnLibraryData.java)
sets a missing initialization flag to true. Our controlled overlay sets it to
false for an existing namespace missing that flag, true for a new namespace.
Exercise absent namespace, missing flag, explicit true and explicit false
offline, checking first-init dispatch and outbound effects. An existing
namespace could otherwise run additional framework code. This needs a
compatibility decision before adopting the changed behavior.

The [6C.3D record](HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d)
starts with an existing false flag. Namespace creation in #6278 is a poor
match for that observation. Neither later server state separation nor panel
publication demonstrates why the first outbound update ended uncertain.
Preserve the closed execution gate and spent authorization. First compare
synthetic message traces, including sender exclusion, duplicates, ordering
and dropped connections. Never infer receipt from a completed local future.

## Model ownership and graphical coupling

| Change and merge | Observed behavior and tests | Recommendation and local impact |
| --- | --- | --- |
| [#6300](https://github.com/RPTools/maptool/pull/6300/files) 48309f260f | ModelThread defaults to the EDT, allows dedicated execution and strict checks. ModelThreadTest checks order, installation and failure handling. | Upgrade with callers, large. Keep one owner for native state. Audit SwingUtilities continuations, message callbacks and snapshot barriers before opting in. Joining work scheduled on the blocked thread can deadlock. |
| [#6316](https://github.com/RPTools/maptool/pull/6316/files) ca23d8254f | ServerMessageHandler dispatches model work through ModelThread. ServerMessageHandlerModelThreadTest exercises map addition and label removal. | Host upgrade only, medium with #6300. This says nothing about client receive ordering. Test pending mutations versus handshake snapshots. |
| [#6317](https://github.com/RPTools/maptool/pull/6317/files) fb53359fb3 | Zone.setGrid and LibraryTokenManager defer model work through ModelThread. ZoneModelThreadTest checks grid notification. | Upgrade, medium. Reconcile library callbacks with our stage-one guards. Check unregister, cancellation and late callbacks after campaign replacement. GUI tasks remain. |
| [#6321](https://github.com/RPTools/maptool/pull/6321/files) 84b296d1b3 | Token retains its Zone and FunctionUtil and FindTokenFunctions carry the resolved zone. Multiple callers lose renderer lookups. Tests — | Upgrade, large standalone backport. Strong candidate to shrink Token and lookup overlays. Verify detached tokens, copies, removal, duplicate names and cross-map transfer before deleting guards. |
| [#6184](https://github.com/RPTools/maptool/pull/6184/files) 7d41fada22 | MapToolClient.getCurrentZone returns null without a renderer. TokenIdentity, ImpersonateMacro and related lookups use it. HeadlessIdentityTest exercises windowless paths. | Adapt as a lookup boundary, medium. Preserve explicit client map, selection and identity scope. Null safety alone cannot supply a current map, resolve ambiguity or authorize impersonation. |
| [#6054](https://github.com/RPTools/maptool/pull/6054/files) e93ac271f4 | Zone.exposeArea guards frame access and optimize moves status updates to PersistenceUtil. Tests — | Small targeted adaptation if exposed-fog loading fails. Exercise campaign copy and drawable collapse without a frame. The overlay also guards token view flushes elsewhere. UI-dependent persistence callers still need review. |
| [#6049](https://github.com/RPTools/maptool/pull/6049/files) 878b762be0 | CampaignManager.clearCampaignData releases script, library, store, function and alias state before panel cleanup. Tests — | Small regression reference for replacement and shutdown. Panel calls remain. Verify a second campaign inherits no registrations, aliases or data even if UI cleanup fails. |
| [#6381](https://github.com/RPTools/maptool/pull/6381/files) 4b9450efb9 | PersistenceUtil.loadGameData collects asset IDs from game data and loads them from the packed file before import. GameDataAssetLoadTest covers campaign loading. | Upgrade or small fixture reference for isolated file hosts. Test an asset referenced only by game data and a missing asset. Connected client downloads still require bounded retrieval and content verification. |

## Provenance and limits

The requested PRs were submitted by dwizard0 to RPTools. The
[repository license](https://github.com/RPTools/maptool/blob/4b9450efb946528609d43d5d239c302e99178159/LICENSE)
and RPTools Java notices on the reviewed tip support AGPL-3.0-or-later.
Checked the Java headers on the requested PR file lists at that tip, plus
the related PRs above where files remain. The removed JavaFX controller
was unavailable there and is excluded. For any selected earlier revision
recheck its actual file headers, retain contributor notices and record paths,
commit, modifications and dates in provenance linked from NOTICE.

For #6344 the [version catalog](https://github.com/RPTools/maptool/blob/4b9450efb946528609d43d5d239c302e99178159/gradle/libs.versions.toml)
pins zstd-jni 1.6.0-1. Preserve the [BSD-2-Clause binding notice](https://github.com/luben/zstd-jni/blob/v1.6.0-1/LICENSE)
and [bundled native BSD notice](https://github.com/luben/zstd-jni/blob/v1.6.0-1/src/main/native/LICENSE)
if distributed. This is separate from ZstdSharp.Port. No new distribution
or dependency is proposed here. A binary upgrade still needs a resolved
dependency and native-platform audit, protocol/schema comparison, JAR
verification and an isolated matched-version build.
