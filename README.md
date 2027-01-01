# MapTool MCP

A launchable C# application providing headless MapTool client capabilities
for AI-assisted interaction and control. Its default console and opt-in
read-only MCP observer each manage a persistent native GM session. MapTool
remains authoritative for shared campaign state and mechanics. This independent
project is licensed under the AGPL and is
unaffiliated with [RPTools](https://github.com/RPTools/maptool).

## Start here

The [Field Guide and Skill Bible](docs/README.md) provides a consumer-facing
entry point organized by product scope, capability purpose, reusable workflows,
operational administration and technical reference.

The accepted [read-only MCP observer](#read-only-mcp-observer-mvp-1a) now
includes [creature inspection](#creature-inspection-mvp-1b) and
[encounter awareness](#encounter-awareness-mvp-1c). The independent
[spatial queries](#spatial-queries-mvp-1d) and [focused activity and chat](#focused-activity-and-chat-mvp-1e)
extend that observer and use the same persistent connection per MCP server
process. Default [tool discovery](#discover-tools-and-guides-mvp-1f) lists 16
read-only tools, three connection management tools and four optional guides. The [vanilla mutation readiness
mode](#vanilla-mutation-readiness-mvp-2f) adds two conditional tools for an
explicitly scoped map with individual Windows owner approval. The
[live vanilla GM trial](CHANGELOG.md#mvp-2f9-live-vanilla-gm-validation)
verified denial, movement and initiative advancement. The movement preview matched
[five GM desktop cases](CHANGELOG.md#mvp-1d4d-desktop-validation).
Separate diagonal segment and geometric sight checks reached work limits,
so broader spatial verification remains open.

**Framework campaigns remain read-only in production.** The
[Drann Quays rehearsal](src/MapTool.Headless.Java/README.md#isolated-pursuit-rehearsal-mvp-2h)
exercises ordinary PF2E startup and two rounds of movement and initiative
on disposable in-memory models. A separate instrumented isolated host
verified all 23 startup imports and a fresh passive join. See the
[current evidence and limits](docs/HEADLESS-RUNTIME-INVESTIGATION.md#drann-quays-pursuit-readiness).
The first [6C.3D attempt](docs/HEADLESS-RUNTIME-INVESTIGATION.md#connected-pf2e-ordinary-initialization-6c3d)
stopped on the first outbound update. Its outcome remains uncertain.

The [isolated test profiles](src/MapTool.Headless.Java/README.md#combined-synthetic-initialization-and-pursuit-mvp-2h9)
can exercise ordinary add-on initialization and two rounds of movement and
initiative on one persistent MCP writer. These trials use generated data
and test-only permissions. Production mutations remain limited to explicitly
authorized vanilla sessions.

| Mode | Established capabilities |
| --- | --- |
| Default C# console | Launches one persistent Java `NativeAdapter` GM session. Passive campaign/map/token/initiative and game-data synchronization, local map and token selection, macro definition discovery/inspection, verified MTLib preparation and script inspection. |
| [`--mcp` observer](#read-only-mcp-observer-mvp-1a) | Read-only status, maps, initiative, [creature inspection](#creature-inspection-mvp-1b), [encounter awareness](#encounter-awareness-mvp-1c), [spatial queries](#spatial-queries-mvp-1d), and [focused activity and chat](#focused-activity-and-chat-mvp-1e) for a trusted local MCP consumer. |
| [Explicit vanilla mutation readiness](#vanilla-mutation-readiness-mvp-2f) | Conditional initiative advance and single-token movement in a declared vanilla single-writer map. Owner approval and live validation boundaries apply. |
| Explicit `--legacy-protocol` | Independent C# TCP client. Snapshot, watch, inspection, targeting, confirmed token/initiative operations and outbound GM chat. |
| Java `StageOne` | Historical bounded native GM connectivity and observation entry point, still available with the native launcher. |
| Isolated Java fixtures | Synthetic controlled registration, semantic/presentation callbacks, ordinary-init preflight and rejected native peer dispatch. Includes a supervised in-memory connected-client probe and synchronized model comparison. |
| Restricted probe launcher | Test-source launcher for one fixed synthetic archive, with separate export, observer, runner and fresh verification entry points. Each live use requires owner authorization. |

## Read-only MCP observer (MVP 1A)

Use only with a consumer trusted to receive GM information. Map names and
initiative entries can include hidden information. The observer provides
no player-level filtering, macro execution or campaign mutation tools.

Build the [Release console](#build-and-test) first. Discovery can run with this
console build alone. For an authorized native session, build the
[native adapter](src/MapTool.Headless.Java/README.md#build-and-test), use
the [native environment settings](src/MapTool.Headless.Java/README.md#persistent-c-console-72e)
and securely pass `MAPTOOL_GM_PASSWORD` through the environment inherited by
the server. Keep passwords out of arguments and configuration files.

Configure a local stdio client to launch the compiled DLL. This example
assumes the repository root as its working directory. Adapt the settings
format, endpoint and distinct GM login to your client and server.

```json
{
  "mcpServers": {
    "maptool": {
      "command": "dotnet",
      "args": [
        "./src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll", "--mcp",
        "--host", "127.0.0.1", "--port", "51234", "--username", "mcp-observer",
        "--timeout", "60"
      ]
    }
  }
}
```

Initialization, tool discovery and static guide reads are local to C# and
work without Java or a configured GM session. The first valid native data tool
call starts one Java connection.
The MCP server keeps that observer connection across tool requests, including
activity polling, without joining and leaving MapTool for each query.
For larger campaigns increase `--timeout` (1–600 seconds, default 60).
The MCP startup deadline allows another 60 seconds for setup.

1. Poll `get_status` until `connected` is true, `synchronizing` is false
   and `campaign` is present. Confirm its identity before reading the map.
   You can also explicitly start the configured connection with `connect_maptool`.
   `disconnect_maptool` closes the native connection while keeping the MCP host
   available. `reconnect_maptool` replaces the connection after verified cleanup.
   These tools take no arguments and use the configured endpoint and credentials.
   After disconnection, ordinary campaign calls do not restart Java. Use an
   explicit connection tool and poll `get_status` until `connectionReady` is true.
   The `runtime` object reports embedded C# build identity and host PID/session
   ID even when disconnected. See the [deployment procedure](docs/CODEX-MCP-SETUP.md#deploy-and-verify-a-registered-mcp-build).
   Confirm the new campaign identity and refresh IDs and observation cursors.
   `Faulted` means cleanup could not be verified and replacement is blocked.
2. Call `list_maps` and choose the desired map by ID.
3. Call `get_encounter` with `{"mapId":"<returned ID>"}`. Read the round
   and ordered participants. `entries[current]` identifies the current turn
   when `current` is nonnegative. A value of `-1` means no active turn.

### Attach MCP to an existing application owner

On Windows, launch [MapTool.RuntimeOwner](src/MapTool.RuntimeOwner/README.md)
independently and wait for its `owner_ready` event. Start the MCP stdio
host with `--mcp --runtime-owner <local-pipe-name>` using the same Windows
account and elevation as the owner. For example:

```powershell
dotnet run --project src/MapTool.Console -- --mcp --runtime-owner maptool-local-runtime
```

The standard connected launcher still uses `--mcp` and its existing target
options. Owner attachment uses a separate, explicit mode. Use
`get_status` to verify `ApplicationReady`, the Java PID and the controller
session ID. To detach, close the MCP session. Start a new MCP host with
the same pipe name to reconnect to the in-memory campaign. Only the
runtime owner controls application shutdown.

See the [owner-mode tool contract](docs/PROTOCOL.md#runtime-owner-mcp-stdio-attachment).

### Attach the interactive console

Wait for the Windows [runtime owner](src/MapTool.RuntimeOwner/README.md)
and detach any active MCP controller. Run the existing console with
`-console <local-pipe-name>`. In an interactive terminal it presents concise
application status and campaign information. Enter `verbose on`, `verbose off`,
or `verbose` to control or inspect diagnostic output for this attachment.
Pass `--verbose` with `-console` for detailed output from startup. Redirected
output retains the existing JSON format; `--normal-output` explicitly requests
concise output for a captured session. Use `-status <local-pipe-name>`
for a one-shot query and detach. These commands use the same owner pipe
as MCP and require the same Windows account and elevation.

For a ready personal GM campaign, an operate console accepts `file_new`.
It always asks for confirmation with No as the default, then uses native
basic campaign creation and settled personal-server replacement. Cancel
with Enter or `n`. The command is unavailable in services-only mode;
see the [File New contract](src/MapTool.RuntimeOwner/README.md)
for the supported scope and partial-failure result.

The same console accepts `file_open "<absolute-path-to-campaign.cmpgn>"`
with native archive validation. It confirms replacement when
the current campaign is dirty. See the [File Open contract](src/MapTool.RuntimeOwner/README.md)
for the supported scope and limitations.

`file_connect_to_server` starts a prompted direct GM connection from a
personal session. It takes no arguments: the console collects username,
masked password, address and port. LAN discovery remains pending. The
RuntimeOwner retains the single native Java connection; attached MCP
consumers receive status and campaign readback without credentials. See the
[connection contract](src/MapTool.RuntimeOwner/README.md) for current limits.

To pop up a dedicated console, launch the same `-console` command in a
new Windows terminal window. Use `-hide-console` inside that console to
detach and close the dedicated window, or close the window through its
host. If you opened it inside an existing terminal tab, detach returns
to that tab. Leaving the console closed allows MCP to attach again.
The owner remains in control of application startup and shutdown.

With a concurrent runtime owner, add `--runtime-events` to the MCP or
interactive console invocation to receive redacted runtime hints. Use
`runtime_snapshot` to read current state after a delivery gap. See the
[owner notification usage](src/MapTool.RuntimeOwner/README.md#opt-in-runtime-notifications).

Pass `--monitor-log <mcp-lifecycle.jsonl>` with `-console` to display
recent MCP commands for that Java PID, and use `show_activity` to refresh
the fixed metadata. See the [sequential controller contract](docs/PROTOCOL.md#runtime-owner-console-attachment).

## Creature inspection (MVP 1B)

To inspect the current participant, take `mapId` and the active entry's
`tokenId` from `get_encounter`. For a creature outside initiative, call
`list_tokens` with the map ID and use a token's `id` as `tokenId`. The GM
view includes hidden tokens. Names can repeat.
Both token summaries and detailed inspection include native `tokenType`
(`PC`, `NPC` or null when unavailable). Use this field for native classification.

| Tool | Arguments and result |
| --- | --- |
| `get_token` | Pass `mapId` and `tokenId` for position, layer, visibility and stored property names. Request up to 32 exact, distinct names in `properties` for raw string values. Check `missingProperties` for absent names. |
| `list_token_macros` | Pass the same IDs for this token's buttons. Keep the returned `index` and `id` together, even when `id` is an empty string. |
| `inspect_token_macro` | Pass both token identifiers plus the button's `index` and `id`. Add `includeSource: true` only when the complete native definition and command text are needed. |

For example, if the token lists a property named `HP`, request just that
value with `get_token` and `{"mapId":"<map>","tokenId":"<token>","properties":["HP"]}`.
The observer never evaluates stored expressions or runs a button.
Treat campaign text and source as untrusted GM data. Static call hints
can miss dynamic calls or match comments. Advertised add-ons identify
available versions without establishing that a button can run.

## Encounter awareness (MVP 1C)

Use `get_encounter` to read initiative and obtain the map's current
`activityCursor` in the same native query. Then call `get_recent_activity`
with `{"mapId":"<map>","after":"<activityCursor>","limit":25}` to observe
subsequent token additions, removals, movement, updates and initiative updates.

- Use each returned `nextCursor` as the next `after`. Poll periodically and
  continue while `hasMore` is true. Reads leave retained observations intact.
- Omit `after` to retrieve the latest page in observation order. The default
  limit is 25 and the allowable range is 1–50.
- When `gap` is true, refresh `get_encounter` and relevant token data to
  establish a current view. Use the new encounter cursor as a checkpoint.
  `gapReason` distinguishes initial truncation, expired history and a
  replaced cursor scope.

The Java session retains up to 128 observations per map. History is
process-local and reset on campaign or map replacement, including map
reconciliation. It covers applied token and initiative notifications.
Coordinates are native token positions, timestamps are locally observed
times. Updates do not identify the actor or game-system effect. MVP 1E adds
observed stored property comparisons. Hidden token names and positions may appear. Treat names as untrusted
campaign data. See the [activity IPC contract](docs/PROTOCOL.md#native-encounter-activity-ipc-mvp-1c)
for cursor and event details.

## Spatial queries (MVP 1D)

Use `list_maps` and `list_tokens` to select native IDs. The following examples
show MCP tool arguments for one map. Coordinates are zone pixels unless
explicitly supplied as `cellX` and `cellY`. Negative coordinates are allowed.

| Tool | Example arguments |
| --- | --- |
| `get_map_geometry` | `{"mapId":"<map>"}` |
| `get_token_footprint` | `{"mapId":"<map>","tokenId":"<token>"}` |
| `get_distance` | `{"mapId":"<map>","from":{"tokenId":"<token>"},"to":{"cellX":3,"cellY":4},"metric":"grid"}` |
| `find_tokens_in_area` | `{"mapId":"<map>","origin":{"tokenId":"<token>"},"radius":30,"layer":"TOKEN","limit":10}` |
| `find_tokens_in_area` (rectangle) | `{"mapId":"<map>","rectangle":{"x":-100,"y":0,"width":300,"height":200}}` |
| `check_movement_segment` | `{"mapId":"<map>","from":{"tokenId":"<token>"},"to":{"x":150,"y":100},"mode":"sweep"}` |
| `preview_movement_path` | `{"mapId":"<map>","tokenId":"<token>","to":{"cellX":3,"cellY":4},"includeDetails":false}` |
| `get_reachable_cells` | `{"mapId":"<map>","tokenId":"<token>","movementBudget":40,"limit":100,"includeDetails":false}` |
| `get_vision_context` | `{"mapId":"<map>","tokenId":"<token>","point":{"x":150,"y":100}}` |

- Map geometry exposes grid size, units, offsets and board position. Stored map
  dimensions are metadata and the map is unbounded.
- Footprints report position, snap settings, native bounds and up to 256 occupied
  cells on supported snapped square and hex grids. Check availability and truncation.
- Distances and radius searches use map units. The default `grid` metric measures
  the minimum occupied-cell separation under the native grid metric. Use `center`
  or `bounds` for geometric separation. Rectangle searches include boundary contact.
- Segment checks report topology contacts, current VBL movement policy and terrain
  hints. A `line` joins endpoint centers, while a `sweep` moves the source token's
  bounding rectangle conservatively. A clear result concerns topology alone.
- [Path preview](docs/PROTOCOL.md#restricted-movement-path-preview-mvp-1d4)
  uses native A* from the token's current anchor to the destination cell.
  It requires a square grid, both snap settings and enabled A*. The GM preview
  accounts for movement policy, barriers, terrain and footprint, excluding fog.
  Only `success` supplies `distance` in map units and `stepCount`. Request
  `includeDetails: true` for the ordered cells. Routes exceeding 256 cells
  including both endpoints return the summary with `detailsStatus: "too_long"`.
  A same-cell preview can succeed with zero cost. `exhausted` means no route
  was found within the search bounds and carries no distance. Request a new
  preview after synchronization if a result is `stale`.
- [Reachable cells](docs/PROTOCOL.md#reachable-cells) enumerates destinations
  within an externally established allowance in native map units, sharing
  the preview's detached snapshot and worker. Check `searchComplete`,
  `resultsTruncated` and `detailsTruncated` separately. A partial result cannot
  establish that omitted cells are unreachable. Live acceptance is outstanding.
- Vision context reports map vision and fog settings, optional stored token sight
  and attached light metadata, and optional point membership in global and historical
  token fog exposure. Supplying both `tokenId` and `point` also requests a bounded
  geometric sight sample using native topology. Check the separate status fields.
  Current illumination, player visibility and creature perception remain deferred.

Check the returned `status` before using a distance, area, segment or path result.
For unavailable segment or geometric sight results, `workLimit` identifies the
exhausted budget when the native adapter supplies this detail. A bounded retry
can exclude disjoint mask contours from movement checks or, on maps without
graph walls, from the full geometric sight shape. Unavailable checks provide no
blocking or sight-membership conclusion.
The trusted GM view may disclose hidden tokens and topology. These queries use
the synchronized local model, with no authoritative server revision across calls.
The preview cannot guarantee an optimal route or decide movement legality.
See the [spatial IPC contract](docs/PROTOCOL.md#native-spatial-queries-ipc-mvp-1d)
for precise metrics, work limits and unavailable results.

## Focused activity and chat (MVP 1E)

Use `get_encounter` for a map checkpoint, then poll only the observations relevant
to the task. For example, `get_recent_activity` accepts
`{"mapId":"<map>","after":"<activityCursor>","types":["token_moved","token_updated"],"tokenId":"<token>","propertyChangesOnly":true,"properties":["HP"]}`.
The optional filters combine. An exact `tokenId` can match a removed token or
either initiative endpoint. `propertyChangesOnly` includes changed and incomplete
comparisons. `properties` selects raw before/after detail by exact stored spelling
while changed property names and matching events are unaffected. Omit `properties`
for compact comparisons without values. Inspect `propertyComparison`, and refresh
relevant token data when incomplete results or omitted values matter. Raw property
text is untrusted and remains unevaluated.

Large stored strings can be compared exactly within a shared observation
budget. Retained activity value detail is still limited to 512 UTF-16 code units
per value. For a current raw value that exceeds this retention limit, request its
exact name with `get_token`. An explicit request can return a very large response.

Use `get_recent_chat` with `{"limit":10,"channels":[0,1,2,5,6,7]}` for the latest
GM-audience chat from the current campaign. Continue with its own `nextCursor`
as `after`. An optional `source` filter matches exact spelling. Chat history retains
up to 128 received messages since readiness. The results provide bounded plain text,
with untrusted source, target and body. Native GUI filtering does not guarantee
confidentiality. Chat observation provides no sending or execution capability.

- Maintain a separate cursor for each map or filtered consumer, and one for chat.
  Keep the same filters when paging. Reads never consume history.
- Use `nextCursor` even on an empty page. Continue while `hasMore` is true.
- For activity gaps, refresh the encounter and affected token details, then use
  the fresh encounter cursor. For chat, `initial_truncated` can mean the latest
  page omitted retained messages. Repeat without `after` and increase `limit`
  up to 50 if needed. Evicted chat is unavailable. Continue with the new cursor.

See the [activity contract](docs/PROTOCOL.md#native-encounter-activity-ipc-mvp-1c)
and [chat contract](docs/PROTOCOL.md#native-recent-chat-ipc-mvp-1e) for limits and
gap semantics. Live checks confirmed unchanged selected values over 4,096 UTF-16
units and an exact small numeric change. Tests with values of 120 KB and above
were conducted offline.

## Discover tools and guides (MVP 1F)

The default `--mcp` server exposes 20 tools, including three connection management tools. During initialization it provides
short server instructions describing GM authority, session readiness and untrusted
campaign content. Standard `tools/list` returns stable tool names, descriptive
titles grouped by purpose, input schemas and operation annotations. Use the
tool names when invoking operations.

Clients supporting standard MCP resources can optionally call `resources/list`
and use `resources/read` with an exact URI to retrieve one short Markdown guide.

| Resource URI | Guide |
| --- | --- |
| `maptool://guide/session` | Connect, select a map, inspect tokens and buttons |
| `maptool://guide/spatial` | Coordinates, measurements, topology and sight |
| `maptool://guide/activity` | Filter activity, select values, page and recover |
| `maptool://guide/chat` | Received chat, audience and independent paging |

For example, call `resources/read` with `{"uri":"maptool://guide/activity"}`,
then use `tools/list` for the input schema of `get_recent_activity` and call the
tool after establishing a native session. The guides contain static example
arguments and practical limitations. Reading them does not access a campaign,
initialize Java or consume history. For clients without resource support, the
tool list and documented arguments remain sufficient. These guides are part of
the current observer's discovery interface. See the
[MCP discovery contract](docs/PROTOCOL.md#mcp-tool-and-guide-discovery-mvp-1f).

## Vanilla mutation readiness (MVP 2F)

MVP 2F.1–8 provides an opt-in native write path for a trusted local MCP
consumer and an interactive Windows owner. Keep normal MCP operation read-only.
The [MVP 2F.9 trial](CHANGELOG.md#mvp-2f9-live-vanilla-gm-validation) exercised
the production approval dialog on one persistent connection. Each future
operation requires its own authorization.

For an authorized isolated, disposable vanilla session, build the console and
native adapter as described above. Configure the same inherited native settings
and GM credential. Use the explicitly authorized endpoint. Identify the campaign
and map before launching the scoped session using either method below.

- For a single connection, read the IDs offline from the owner's saved
  disposable campaign, as in MVP 2F.9.
- With a separately authorized observer visit, read `campaign.id` from the
  settled `get_status` result and the matching map ID from `list_maps`. Close
  that observer before starting the scoped session.

Substitute the IDs in the command below. Verify the live campaign ID, map,
tokens, positions and initiative against the intended baseline before any mutation.

```text
dotnet ./src/MapTool.Console/bin/Release/net10.0/MapTool.Console.dll --mcp --host 127.0.0.1 --port <isolated-port> --username <distinct-gm> --vanilla-single-writer <CAMPAIGNID>/<MAPID>
```

Both IDs must be exactly 32 uppercase hexadecimal characters. The flag attests
to one known vanilla campaign and map, with a controlled single writer and no
other GM editing. It requires an explicit IPv4 loopback address, port and GM
username, with each option supplied at most once. It requires an active,
unlocked interactive Windows desktop. A GM login alone establishes neither
exclusivity nor permission to change the campaign. The native adapter checks
campaign identity, policy, readiness, a stable GM-only roster, empty advertised
add-ons, absence of campaign, GM and token macros or library tokens, and no fog
on the selected map. The owner must independently ensure vanilla and
single-writer conditions.

`tools/list` contains 22 tools in this opted-in session. Two of these tools
have a preview mode, used by default when `previewOnly` is omitted or true.
The following are schematic **preview arguments**, using placeholders for IDs
obtained from the authorized campaign, `list_maps` and token inspection.

| Tool | Preview arguments |
| --- | --- |
| `advance_initiative` | `{"mapId":"<MAPID>"}` |
| `move_token` | `{"mapId":"<MAPID>","tokenId":"<TOKENID>","to":{"cellX":4,"cellY":2}}` |

The first follows native Next semantics for holds, round and current index.
The second requires an aligned single-cell token on the token layer with snap
to grid and snap to scale enabled, a square grid, native A* pathfinding and
a complete eligible route to the specified cell. Movement cell
coordinates range from −2048 to 2048, independently on each axis. Further
limits include a 256-cell route, 128 tokens on a movement map, a 1 MiB token,
a 16 MiB map, 128 campaign maps, 4096 campaign tokens and 1024 initiative
entries (1 MiB initiative data). A session permits up to 128 distinct
proposals, including previews. Gameplay and movement allowances remain the
owner's responsibility.

Each preview prepares a fresh proposal and releases it. Setting `previewOnly`
to `false` requests a new proposal and a separate local Windows dialog for
one exact operation. Review the campaign, map, target, before and after state,
and full route for movement. Use **Approve once** only if that proposal matches
the authorized operation. Deny, close or expiry rejects approval. The grant
expires within two minutes. Deny is the default dialog action. Approval cannot
be supplied in MCP arguments. Automated decisions are restricted to the
isolated synthetic test driver.

The native adapter refreshes and rechecks state and scope before sending one
update, then performs bounded verification reads. Interpret the outcome as
follows.

| Outcome | Meaning |
| --- | --- |
| `preview` | Fresh proposal for review, with no update sent. |
| `unsent` | No update sent, including stale or ineligible state, denial, cancellation, expiry or a no-op. Stop and review the reason. |
| `verified` | The authoritative read matched the proposed native update. |
| `uncertain` | A possible transfer could not be conclusively verified. Further mutations are retired. Stop, reconcile through independent settled evidence and obtain owner review before resuming. |

Map refresh may reset the activity cursor (`activityCursorReset`). Scope loss,
unexpected state, transport failure, verification mismatch or timeout require
stopping the trial. Cancellation after possible dispatch cannot undo an update.
The native host can defer writes behind a read, and exposes no atomic
compare-and-swap or request-correlated map refresh. Full token and initiative
updates can overwrite concurrent edits or recreate a deleted token. The direct
native writes bypass initiating-client vetoes, callbacks, desktop presentation
and fog effects. Framework-dependent operations and concurrent writers remain
ineligible. Never automatically retry an uncertain update or restore state.

See the [isolated encounter launcher](src/MapTool.Headless.Java/README.md#isolated-mcp-encounter-readiness-mvp-2f)
for validation instructions. A future live trial requires separate owner
authorization identifying the disposable campaign, exact operations, and any
permitted restoration, with an authoritative baseline, per-operation and final
checks and direct owner observation. Command execution approval alone carries
no campaign mutation permission.

## Validation and references

The Increment 5 integration passed 33 native Java scenario processes and
408 C# tests with a clean Release build. The subsequent M1, H1 and M2
corrections received targeted Java validation recorded in the [changelog](CHANGELOG.md).
Earlier native live validation established one distinct GM connection, matching
campaign data and independent selection. The ordinary native adapter reports
`executionReady: false`. The isolated PF2E tests use the pinned disposable
copy. Actual PF2E gameplay runs only in socket-free rehearsal. The connected
test scope excludes gameplay, first initialization, deferred UI delivery,
peer macro execution and saving.
Shell approval confers no campaign permissions.

| Need | Read |
| --- | --- |
| Operating constraints and backlog | [AGENTS.md](AGENTS.md), [development guide](docs/DEVELOPMENT.md), [BACKLOG.md](BACKLOG.md#current-checkpoint) |
| Build, launch and offline validation | [Native adapter README](src/MapTool.Headless.Java/README.md), [C# build](#build-and-test) |
| Process ownership and design decisions | [Architecture](docs/ARCHITECTURE.md) |
| Wire, native IPC and legacy contracts | [Protocol reference](docs/PROTOCOL.md) |
| Source findings, synthetic execution and interaction limits | [Runtime investigation](docs/HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition) |
| Commits and validation evidence | [Changelog](CHANGELOG.md) |
| Future product direction | [Roadmap](docs/ROADMAP.md) |

## Persistent native console (Milestone 7.2e)

Build and configure the Java adapter using the
[native adapter README](src/MapTool.Headless.Java/README.md). The default
console maintains one authenticated connection and exposes the commands in
[the IPC reference](docs/PROTOCOL.md#persistent-native-adapter-ipc-72d).
Preparation of advertised MTLib resources is passive. The fixture-only
initialization coordinator has no ordinary console command.

The established C# capabilities and examples below use explicit legacy mode.
Place `--legacy-protocol` first after the application argument separator.

## Legacy C# capabilities

The client targets unmodified MapTool **1.18.9** and currently supports:

- Standard TCP role-password authentication and verification that the server
  assigned the GM role.
- Initial campaign snapshot retrieval and display of campaign, map, token,
  property and initiative data.
- Read-only inspection of one or more tokens on the same map using one
  authoritative map refresh, with complete native token DTOs.
- Continuous watch mode for a documented subset of token, map and initiative
  updates, with a live in-memory cache and MapTool heartbeat traffic.
- A reusable authenticated persistent session with continuous cache updates,
  explicit map reconciliation and clean shutdown.
- Incoming chat content in watch mode, with sender, channel and optional
  recipient metadata plus an inert readable text view of HTML messages.
- Native outbound GM-channel plain-text chat from the authenticated persistent
  session, with local transmission status.
- A confirmed absolute token movement operation. It prompts before sending a
  move and verifies the resulting coordinates through an authoritative map
  refresh. Available in standalone and persistent sessions.
- A confirmed single token property update. It prompts before sending the
  native `setProperty` command and verifies the raw value through an
  authoritative map refresh. Available in standalone and persistent sessions.
- A confirmed initiative advancement operation. It sends a native full-list
  `UpdateInitiativeMsg` and verifies the resulting round and active entry from
  an authoritative map refresh.
- Confirmed initiative entry add and remove operations. They preserve the map
  token, reconcile a full initiative list, and verify the authoritative state.
- A confirmed initiative value edit using native indexed
  `UpdateTokenInitiativeMsg` operations. It supports fractional string values,
  preserves entry order and active state, and verifies an authoritative refresh.
- Confirmed initiative sorting and adjacent entry reordering using full-list
  `UpdateInitiativeMsg` operations with authoritative verification.
- Confirmed initiative holding changes for a single indexed occurrence using
  `UpdateTokenInitiativeMsg`, preserving its initiative value and verifying
  the authoritative list.
- Authentication-only mode for handshake checks.

Watch cache coverage is incomplete. Unsupported message types are logged.
Detailed native objects can be retrieved through supported inspection and
refresh operations. Token targeting, native macro button discovery and
inspection, and add-on library reference discovery are available in the legacy
persistent session. The default native console also supports read-only add-on
archive retrieval and script inspection. General macro execution,
movement execution and game-system-specific interpretation remain future work. See [native protocol behaviour](docs/PROTOCOL.md)
for supported retrieval and its limitations.

## Project direction

The headless client maintains the working campaign state needed for efficient
interaction. AI consumers ask focused procedural questions and retrieve the
information needed for decisions. Complete native objects remain available
when explicitly requested and supported. Consumers do not need to receive or
retain the entire campaign state. Diagnostic logging remains independent of
information returned through an AI interface.

The client implements capabilities and the API exposes them. Capability
discovery describes available operations, arguments, results, permissions and
limitations. AI skills teach models when and how to combine available
capabilities. Standard MCP tool discovery and optional static guides provide
the current discovery interface. More advanced capability indexing, external
API interfaces and reusable procedural skills remain future work requiring
separate owner approval. Skills should reference available capabilities.
See [architecture decisions](docs/ARCHITECTURE.md)
and the [roadmap](docs/ROADMAP.md).

The core client remains game-system independent. Specialized integrations can
interpret ruleset-specific information, while existing MapTool frameworks
continue executing their established mechanics wherever possible. Robo-GM is
one eventual AI consumer alongside other assistants and applications.

## Architecture

See [architectural decisions](docs/ARCHITECTURE.md) for detailed rationale.

- `src/MapTool.Protocol` contains TCP framing, Zstandard compression,
  authentication, protobuf DTOs generated from the pinned upstream schemas,
  snapshot handling, the in-memory cache, persistent session lifecycle,
  and confirmed token and initiative mutation operations.
- `src/MapTool.Console` provides the console entry point, native child-process
  lifecycle, IPC correlation and legacy command validation/confirmation.
- `src/MapTool.Headless.Java` contains the pinned native classpath overlay,
  persistent adapter, bounded StageOne entry point and synthetic fixtures.
- `tests/MapTool.Protocol.Tests` contains focused unit and simulated-TCP tests.
- `third_party/maptool/1.18.9` contains the unmodified upstream protobuf
  schemas, the upstream license, schema hashes and provenance record.

Both modes use the native framed TCP wire protocol. The default Java child
loads the pinned application JAR and dependencies with the overlay ahead of
them. The legacy C# mode works independently of Java and the application JAR.
Each mode holds its campaign state in memory for the process lifetime.

## Supported version

The protocol implementation is pinned to MapTool **1.18.9**, upstream commit
[`0016acbddd8958a588caa0c8faaee862420251e9`](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9).
Other versions are not claimed compatible until verified. The seven unmodified schemas in
`third_party/maptool/1.18.9/proto` are the source of truth for generated C# DTOs.
Their SHA-256 hashes are recorded in `schema-sha256.json`, with the pinned
application JAR and source identity recorded in [provenance](third_party/maptool/1.18.9/provenance.md).

## Prerequisites

- Both console modes use the **.NET 10 SDK** (`net10.0`). The legacy path
  is portable to Windows, Linux and macOS. `global.json` pins SDK 10.0.405
  and allows later patch releases in the same feature band.
- For a separately authorized live session, a running MapTool 1.18.9 server
  reachable over TCP. The offline test suites use synthetic fixtures.
- Standard role-password authentication for GM login. Easy Connect is not
  supported by this client.
- The native Windows path also requires Java 21 (including javac), PowerShell,
  Git, the pinned source checkout, root application JAR and installed dependency
  JARs. See [native setup](src/MapTool.Headless.Java/README.md#windows-prerequisites).
- An interactive terminal for legacy password prompting and mutation confirmation.

The native JAR and private campaign files are local inputs excluded from Git.
The legacy C# build and tests do not require the installed MapTool application.

## Build and test

Run from the repository root:

```powershell
dotnet restore .\MapTool.slnx --locked-mode
dotnet build .\MapTool.slnx --configuration Release --no-restore
dotnet test .\MapTool.slnx --configuration Release --no-build --no-restore
```

Package versions and resolved dependencies are pinned in the project files and
`packages.lock.json` files. Protocol classes are generated during build from the
vendored schemas. `Grpc.Tools` is a build-time dependency; the client does not
use gRPC. NuGet packages are restored to the ignored `.packages/` directory.

## Message size limits

These options apply to explicit legacy C# mode.

| Limit | Default | Console option |
| --- | --- | --- |
| Compressed frame | 64 MiB | `--max-compressed-mib` |
| Decompressed message | 128 MiB | `--max-decompressed-mib` |

These defaults provide headroom for larger native campaign and game data
messages. Both options accept whole MiB values from 1 to 256 and apply per
connection, including outgoing payload checks. For example, append
`--max-compressed-mib 96 --max-decompressed-mib 192` to a console command if
the campaign requires larger limits. Library callers can pass a
`MapToolMessageLimits` instance with byte values to `MapToolSession` or
`MapToolFrameStream`. The existing explicit single-limit frame constructor
continues to apply its supplied limit to both sizes. The authentication and
snapshot timeout defaults are unchanged.

See [framing and message limits](docs/PROTOCOL.md#framing-and-message-limits) for native framing, resource exhaustion considerations and validation boundaries.

## Console examples

The following are legacy C# examples. The native console setup is in the
[native adapter README](src/MapTool.Headless.Java/README.md#persistent-c-console-72e).
Legacy commands use `MAPTOOL_GM_PASSWORD` when nonempty, otherwise a masked
password prompt. The native path requires the environment variable. Only
use live commands with the owner-authorized target and scope.

Set connection parameters in the current PowerShell session. Replace quoted
map/token IDs and numeric placeholders in the examples with actual values
from the authorized target:

```powershell
$serverHost = Read-Host "Authorized server host"
$serverPort = [int](Read-Host "Server port")
$gmUsername = Read-Host "Distinct GM username"
```

### Set the GM password for a PowerShell session

From PowerShell 7 (`pwsh`), run the helper from the repository root. It prompts
for the password without echoing it and sets `MAPTOOL_GM_PASSWORD` only in that
PowerShell process:

```powershell
.\Set-MapToolPassword.ps1

# Run the console application in the same PowerShell session:
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --auth-only

# Or launch VS Code from this session:
code .

# Clear the variable from this PowerShell session when finished:
Remove-Item Env:MAPTOOL_GM_PASSWORD -ErrorAction SilentlyContinue
```

Child processes inherit the environment when they start, so a console app or
VS Code launched from this session can read the variable. Launch a new VS Code
process from this session if an existing one was started earlier. Environment
variables are not encrypted secret storage. Clearing the variable here affects
future child processes; it does not erase copies already inherited by running
child processes, which should be closed when finished.

Authenticate and retrieve the initial snapshot:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60
```

Test only GM authentication:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --auth-only
```

Watch supported campaign changes until Ctrl+C:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --watch
```

For detailed observation, including unchanged assignments and full property
values, add `--verbose`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --watch --verbose
```

Normal watch mode summarizes stored property strings longer than 256 UTF-16
code units, both in the initial watch snapshot and subsequent property
updates or token replacements. Each summary reports the property name and
original size. Short values remain readable, and verbose mode displays the
complete strings. For example, a property change may be displayed as:

```text
Map map-a, token token-a, property update. HP "17" -> "10"
Map map-a, token token-a, property update. Data [large value: 2048 UTF-16 code units] -> [large value: 2050 UTF-16 code units]
```

Unchanged supported token and initiative assignments, identical token
replacements, and unchanged map name, visibility or campaign property
definition assignments are omitted in normal mode. Verbose mode includes
them with an `(unchanged)` marker. Missing properties are displayed as
`<absent>`, while empty strings are displayed as `""`. A change in stored
property key spelling or previous coordinates remains observable. Movement
previews are informational in verbose mode and leave committed coordinates
untouched in both modes. Warnings, connection lifecycle events and incoming
chat remain visible, including duplicate chat announcements.

Presentation uses the result of applying each incoming message to the cache.
The cache retains full raw values, including JSON, and authoritative token
inspection and standalone snapshots continue to display complete stored
values. Every supported update is applied in arrival order. Temporary
negative HP, adjustments, or intermediate initiative entries can occur
during a framework action. They describe state observed at that moment and
may differ from the settled gameplay outcome. There is no settling delay or
game-specific interpretation.

Move a token after snapshot verification and interactive confirmation:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --move-token --map-id '<map-id>' --token-id '<token-id>' --x '<x>' --y '<y>'
```

Movement success is reported only after a targeted server map refresh shows the
requested coordinates. A sent message alone is not considered confirmation. See the [recorded Milestone 4.1 procedure](CHANGELOG.md#milestone-41--token-movement) for the historical example.

## One-shot operations

Legacy C# mode only.

Obtain map and token IDs from a campaign snapshot. All campaign mutations require explicit owner authorization and interactive confirmation. Review the displayed proposal before pressing `Y`; `N`, Enter or Escape cancels. Successful mutation results require authoritative verification. Reconcile uncertain outcomes before retrying.

### Authoritative token inspection

Use the read-only inspection command with a map ID and one or more repeated
`--token-id` arguments:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --inspect-tokens --map-id '<map-id>' --token-id '<first-token-id>' --token-id '<second-token-id>'
```

Replace quoted placeholders with actual IDs or values from an authorized campaign snapshot.

### Set one token property

Use `--set-token-property --map-id <map-id> --token-id <token-id> --property-name <name> --property-value <value>`. The raw string value is verified, and unrelated properties are preserved. Quote property values containing spaces in the shell. An absent property is shown as `<absent>`, while an empty string is shown as `<>`.

### Advance initiative

`--advance-initiative --map-id <id>` prompts with the map, current round and
active token, then the proposed round and next token. It reads an authoritative
map state before presenting the proposal and refreshes again after confirmation.
If the initiative list changed during confirmation, it aborts without sending
an update. On confirmation it sends `UpdateInitiativeMsg` with a cloned full
`InitiativeListDto`, changing only `current` and `round`, then verifies the
authoritative list and reconciles the campaign cache.

### Initiative entry management

The console supports adding an existing map token with
`--add-to-initiative --map-id <id> --token-id <id> --initiative-value <value>`
(omit `--initiative-value` to leave it unset) and removing a token's initiative entry or entries with
`--remove-from-initiative --map-id <id> --token-id <id>`. Both operations show
the map and target token, current and proposed lists, active-entry and round
changes, and require confirmation. They update only the initiative list; token
objects and token properties remain unchanged.

To edit an existing entry's value, use
`--set-initiative-value --map-id <id> --token-id <id> --initiative-value <value>`.
It requires that the token exist on the map and have at least one initiative
entry. The display includes the current and proposed value and both initiative
lists, with token names and IDs, and requires interactive confirmation.

### Sort initiative

Sort initiative explicitly, independently from editing initiative values:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --sort-initiative --map-id '<map-id>'
```

MapTool's default sort is descending. To request ascending order, add
`--sort-direction ascending`; `descending` is also accepted. The console shows
the current and proposed entries, token names and IDs, initiative state,
holding flag, active entry and round, and requires confirmation. An already
sorted list is reported without sending a mutation.

### Move an initiative entry

Move one entry exactly one position without sorting the list. Select the
zero-based initiative entry index, so duplicate occurrences of the same token
can be moved independently. Use `up` or `down`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --move-initiative-entry --map-id '<map-id>' --entry-index '<index>' --direction up
```

The command displays the current and proposed lists, including entry indexes,
initiative values, holding flags, active entry and round, and asks for
confirmation. At the first or last entry boundary, the requested move is a no-op and sends no update.

### Set initiative holding

Set or clear the holding flag on one initiative occurrence by its zero-based
entry index. The command accepts only `true` or `false`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --set-initiative-holding --map-id '<map-id>' --entry-index '<index>' --holding true
```

Use `--holding false` to clear it. The console shows the current and proposed
initiative lists and asks for confirmation. If that entry already has the
requested value, it reports a no-op without prompting or sending an update.

See [initiative protocol semantics](docs/PROTOCOL.md#initiative-operations) for native duplicates, indexed updates, sorting, callback bypasses, concurrency and cancellation limitations.

## Interactive session

Legacy C# mode only.

Start one authenticated interactive session with:

```powershell
dotnet run --project .\src\MapTool.Console --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --interactive
```

The password comes from `MAPTOOL_GM_PASSWORD` or the existing masked prompt.
At `maptool>`, use `help`, `status`, `maps`, `tokens <map-id>`,
`inspect <map-id> <token-id> [token-id ...]`, `initiative <map-id>`,
`refresh <map-id>`, or `quit`. Run `maps` first and use an identifier it
returns in later commands.

Map, token and initiative commands read synchronized process-local cached
observations. They do not automatically refresh and cached observations may
not be fully current. `refresh` explicitly requests MapTool's authoritative
map response, reconciles that map in the cache, and reports the field-level
comparison. Query results are independent; inspection returns complete native
token DTO copies and reports missing IDs alongside found tokens. Absent
initiative data remains distinct from an empty initiative list. Interactive
mode uses the persistent session's single receive loop and heartbeat. Existing
one-shot commands remain available. Invalid command syntax, missing identifiers
and recoverable target validation errors are reported at the prompt so another
command can be entered. Protocol failures and uncertain mutation outcomes end
the interactive operation. Remote disconnection is reported while waiting
for input. Ctrl+C cancels the session, and `quit` disconnects cleanly.
Interactive mode requires a terminal.

### Token targeting and macro discovery

Use `maps` and `tokens <map-id>` to obtain native IDs, then run:

```text
select-token <map-id> <token-id>
selected-token
macros token
macros token attack
inspect-macro token <index>
macros campaign
macros gm
inspect-macro campaign <index>
library-tokens
add-on-libraries
```

Selection is local to this session and clears if the target disappears from
its map. Macro summaries include the native index, ID, label, group,
tooltip and apply-to-tokens flag; use the index within the relevant scope
to inspect a single native definition as JSON. `library-tokens` lists
`Lib:` token candidates, which can be selected by map and token ID.
`add-on-libraries` lists advertised library references. These are cached
reads. Use `refresh <map-id>` to reconcile token data when needed.
See [native macro storage and limitations](docs/PROTOCOL.md#token-targeting-and-macro-discovery).

The session also supports these token mutations and outbound chat commands:

- `move <map-id> <token-id> <x> <y>`
- `set-property <map-id> <token-id> <property-name> <value>`
- `chat <message>`

Property values can contain spaces. Omit the value to set an empty string.
Token changes use native `setXY` and `setProperty` commands with authoritative verification.

Chat transmits plain text on native GM channel 2. GUI clients filter locally, so this channel is unsuitable for confidential information. Transmission status does not establish delivery. See [chat delivery](docs/PROTOCOL.md#chat-delivery-and-confidentiality).

### Initiative commands

- `advance-initiative <map-id>`
- `add-to-initiative <map-id> <token-id> [initiative-value]`
- `remove-from-initiative <map-id> <token-id>`
- `set-initiative-value <map-id> <token-id> [initiative-value]`
- `sort-initiative <map-id> <ascending|descending>`
- `move-initiative-entry <map-id> <entry-index> <up|down>`
- `set-initiative-holding <map-id> <entry-index> <true|false>`

Entry indices are zero-based. Initiative values retain native string semantics.
Omit the value when adding a token to leave its initiative unset, or when
setting initiative to assign an empty string.

All mutations retain the authorization and verification requirements above. See [persistent initiative operations](docs/PROTOCOL.md#persistent-initiative-operations).

## Cache reconciliation diagnostic

Legacy C# mode only.

Use an interactive PowerShell terminal from the repository root. Obtain the
map ID from the initial snapshot (use the existing GM password environment
variable or masked prompt).

```powershell
dotnet run --project .\src\MapTool.Console --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60
$mapId = Read-Host "Map ID from the snapshot"
dotnet run --project .\src\MapTool.Console --configuration Release -- --legacy-protocol --host $serverHost --port $serverPort --username $gmUsername --snapshot-timeout 60 --reconcile --map-id $mapId
```

After the initial snapshot, press R to compare and refresh the selected map.
Perform representative movement, attacks, damage, initiative advancement,
token creation/removal and selected token edits in the native MapTool client.
Wait for incoming observations, then press R again. Repeat for individual
actions or a sequence of gameplay actions. Q disconnects while awaiting
input, and Ctrl+C cancels at any time. The snapshot timeout also bounds each
refresh. Normal watch observations and chat continue during the diagnostic.
Append `--verbose` for verbose watch observations.

The diagnostic sends read-only map requests and normal authentication/heartbeat traffic. See [map reconciliation](docs/PROTOCOL.md#map-reconciliation) for comparison coverage and limitations.

## Development documentation

- [AGENTS.md](AGENTS.md) — mandatory development instructions.
- [BACKLOG.md](BACKLOG.md) — active and upcoming work.
- [Architecture](docs/ARCHITECTURE.md) — design decisions.
- [Protocol reference](docs/PROTOCOL.md) — native behaviour and limitations.
- [CHANGELOG.md](CHANGELOG.md) — milestone and validation history, including historical validation evidence.
- [Roadmap](docs/ROADMAP.md) — long-term direction and exploratory ideas.

## Licensing and attribution

The root [`LICENSE`](LICENSE) preserves the repository's AGPL version 3 license
text. Project source headers and project metadata specify
`AGPL-3.0-or-later`; the later-version option in those notices is retained.
Protocol schemas and protocol behavior derive from RPTools MapTool 1.18.9.
Copyright belongs to RPTools and the respective contributors. The pinned
upstream license, schema hashes and retrieval details are preserved under
[`third_party/maptool/1.18.9`](third_party/maptool/1.18.9), and additional notices
are in [`NOTICE`](NOTICE).

NuGet dependencies retain their respective licenses and notices; the dependency
list is summarized in `NOTICE`, and exact versions are recorded in package
lock files. Preserve applicable third-party notices when distributing builds.
