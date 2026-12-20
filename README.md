# MapTool MCP

An independent community project exploring a native, headless client for
MapTool and a future Model Context Protocol (MCP) interface. The goal is to let
AI agents interact with a MapTool campaign as independent multiplayer clients,
without screenshots or UI automation.

**The native MapTool protocol client is functional. The MCP interface is still
under development and is not included yet.** This project is not affiliated
with, endorsed by, or an official product of RPTools. MapTool is maintained by
RPTools; see the official [MapTool repository](https://github.com/RPTools/maptool).

## Current capabilities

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

Milestone 4.3 — Initiative Management is complete. Automated regression
verification passed all 256 tests, and the Release solution build completed
with zero warnings or errors. The final controlled live protocol regression
passed all 15 authorized operations across the seven initiative operations,
including both repeated no-op cases. The original target-map initiative state
was restored and Map2 initiative state remained unchanged. The owner also
observed live MapTool GUI changes during development, including initiative
movement, holding and unholding, and connection and disconnection. Automated
failure scenarios were not all reproduced live; automated, live protocol and
owner GUI observations are separate evidence.

The final live regression logged a transient initiative round transition from
2 to -1 and back to 2 during descending sort. The final authoritative state was
correct; the cause of the intermediate transition remains unverified.
The watch cache does not cover every campaign message; unsupported message
types are logged.

Watch mode receives MapTool `MessageMsg` values containing `TextMessageDto`
metadata and the original message string. It preserves that string unchanged
in the protocol event and displays a plain-text rendering in the console.
Available metadata includes numeric channel, source, optional target and
transforms. HTML presentation is reduced to text with entity decoding and
line breaks for common headings, paragraphs, lists, rows and cells. Images and
script/style contents are omitted. HTML, JavaScript and external resources are
never executed or retrieved. This small extractor is not a browser or a full
HTML parser, so unusual nesting and CSS layouts may not render exactly like
MapTool. Plain-text content is retained as written. Watch mode remains limited
to the supported incoming message subset.

Milestone 5.1 passed four focused chat tests and the complete 265-test
regression suite. The Release build completed with zero warnings or errors and
`git diff --check` passed. In owner-observed live PF2E watch validation, HTML
combat cards rendered readable text with sender and numeric channel metadata.
Attack names, traits, dice calculations, damage types and additional effects
were preserved. Damage announcements were correlated with observed HP changes.
Identical combat cards and damage announcements arrived on channels 8 and 2.
Both are preserved. Native channel semantics need investigation before any
filtering or deduplication. The owner ended the manual watch with Ctrl+C and
confirmed TCP disconnection. Agent-driven watch process cleanup requires a
bounded run and verified process exit and disconnect.

## Project direction

The long-term objective is a game-system-agnostic MCP integration that allows
AI agents to join MapTool as independent multiplayer clients. Potential uses
include an assistant or autonomous game master, AI-controlled player
characters, campaign and encounter construction, and connections to external
game-rules or campaign-memory MCP servers.

The native protocol library is kept separate from MCP and game-system-specific
functionality. Future MCP tools should build on this library rather than make
the protocol layer depend on a particular game system or agent framework.

The headless client maintains its working campaign state from incoming native
events and reconciles it with authoritative MapTool refreshes as needed,
independently of AI activity or conversation history. The client is the
custodian of this in-memory state; the AI requests current information when it
needs it and reasons over the returned information. MCP capabilities should
support efficient discovery and selective inspection while retaining access to
complete native objects when explicitly requested. This can reduce unnecessary
duplication of large objects in AI context. Protocol diagnostics and MCP
response detail are independent: verbose diagnostics do not require verbose
responses. The current cache exists only for the client process lifetime and
does not provide durable storage across restarts. Game-system integrations can
interpret framework-specific properties and provide meaningful summaries
without adding those semantics to the generic protocol library.

## Architecture

- `src/MapTool.Protocol` contains TCP framing, Zstandard compression,
  authentication, protobuf DTOs generated from the pinned upstream schemas,
  snapshot handling, the in-memory cache, persistent session lifecycle,
  and confirmed token and initiative mutation operations.
- `src/MapTool.Console` provides the console entry point, masked GM password
  prompt, command-line options, confirmation prompt and diagnostics.
- `tests/MapTool.Protocol.Tests` contains focused unit and simulated-TCP tests.
- `third_party/maptool/1.18.9` contains the unmodified upstream protobuf
  schemas, the upstream license, schema hashes and provenance record.

The client uses MapTool's standard framed TCP protocol directly. It does not
load or launch the MapTool JAR, initialize its graphical interface, or request
image assets. Campaign state is held in memory; there is no database or
persistent cache.

## Supported version

The protocol implementation is pinned to MapTool **1.18.9**, upstream commit
[`0016acbddd8958a588caa0c8faaee862420251e9`](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9).
Other versions are not claimed compatible until verified. The schemas in
`third_party/maptool/1.18.9/proto` are the source of truth for generated C# DTOs.

## Prerequisites

- Windows, Linux or macOS with the **.NET 10 SDK**. `global.json` pins SDK
  10.0.405 and allows later patch releases in the same feature band.
- A running MapTool 1.18.9 server reachable over TCP.
- Standard role-password authentication for GM login. Easy Connect is not
  supported by this client.
- An interactive terminal for the masked password prompt and mutation
  confirmation.

The standalone MapTool application is not a build or runtime dependency of this
project. The supplied local JAR and campaign files are intentionally excluded
from publication.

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

MapTool 1.18.9 uses a four-byte big-endian compressed frame length followed by
Zstandard data. Its [`ConnectionSuccessfulMsg`](third_party/maptool/1.18.9/proto/handshake.proto)
includes game data and add-on
library metadata as well as the assigned role. A PF2E framework development
campaign produced an authentication response of approximately 8.1 MiB compressed
and a declared 53 MiB protobuf body, exceeding the original 16 MiB decompression
limit. The client now uses independent limits throughout authentication,
snapshots, watch mode and mutations:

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

The client rejects oversized compressed lengths before allocating the frame
body and checks decompressed size incrementally before expanding the output
buffer. Size failures identify the applicable limit and observed or declared
size without including payload contents. These are per-message resource limits,
not a total process memory budget. Compressed buffers, decoder working memory,
decompressed buffers and protobuf objects may coexist, and parsing large
campaigns can consume considerably more memory than their serialized size.
Larger overrides increase resource exhaustion exposure, particularly when
multiple sessions operate concurrently. Use limits appropriate to trusted
development servers and available memory.

Validation of this correction completed a Release solution build with zero
warnings or errors and passed all 261 automated regression tests. Synthetic
fixtures cover a successful authentication response above the former 16 MiB
limit, independent limits and exact boundaries, rejection diagnostics and
configuration validation. With the new defaults, a read-only snapshot of the
PF2E development campaign authenticated as GM, received `SetCampaignMsg`,
enumerated one map with zero tokens and closed cleanly (exit code 0). Nonempty
token enumeration in that campaign remains unverified. No live mutations or
owner GUI verification were performed for this correction.

## Console examples

All commands use `MAPTOOL_GM_PASSWORD` from the current process environment
when it is non-empty. Otherwise, they prompt for the GM password without
exposing it as a command-line argument. Replace the sample host, port and
username with values for the local server.

### Set the GM password for a PowerShell session

From PowerShell 7 (`pwsh`), run the helper from the repository root. It prompts
for the password without echoing it and sets `MAPTOOL_GM_PASSWORD` only in that
PowerShell process:

```powershell
.\Set-MapToolPassword.ps1

# Run the console application in the same PowerShell session:
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --auth-only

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

Environment-variable authentication has been live validated by the owner
against MapTool 1.18.9: the console authenticated as GM without prompting,
retrieved the campaign snapshot, and disconnected cleanly.

Authenticate and retrieve the initial snapshot:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60
```

Test only GM authentication:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --auth-only
```

Watch supported campaign changes until Ctrl+C:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --watch
```

For detailed observation, including unchanged assignments and full property
values, add `--verbose`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --watch --verbose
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

Move a token after snapshot verification and interactive confirmation:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --move-token --map-id <map-id> --token-id <token-id> --x <x> --y <y>
```

Movement success is reported only after a targeted server map refresh shows the
requested coordinates. A sent message alone is not considered confirmation.
See the [Milestone 4.1 live test procedure](#token-movement-live-test) below for
the validated sample IDs and target coordinates.

### Token movement live test

With the test campaign open on a MapTool 1.18.9 server at `127.0.0.1:51234`, run
the following from an interactive PowerShell terminal:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --move-token --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id 4A84C3FB887A4C62BD112205FD92B531 --x 600 --y 500
```

Check the displayed map, token name and current/requested coordinates. Press
`Y` to send the move or `N`, Enter or Escape to cancel. The program reports
success only after the server returns the requested coordinates in a targeted
map refresh.

## Synchronization scope

### Authoritative token inspection

Use the read-only inspection command with a map ID and one or more repeated
`--token-id` arguments:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --inspect-tokens --map-id <map-id> --token-id <first-token-id> --token-id <second-token-id>
```

Replace the placeholder IDs with IDs obtained from a campaign snapshot.
The operation authenticates, reads the initial campaign and issues exactly one
`GetZoneMsg` for the selected map. The response is a complete `PutZoneMsg`,
which replaces that map in the operation's cache. Intervening supported
updates are applied in arrival order. The operation then extracts the requested
tokens, closes the connection and displays their native protobuf fields as
readable JSON, including raw properties, states, coordinates, classification
and optional attributes. Missing maps or token IDs produce a nonzero exit
code, with any found tokens still displayed. Duplicate token IDs are collapsed.
The protocol API `MapToolSession.InspectTokensAsync` returns the complete DTOs,
the refreshed map, the reconciled cache and missing token IDs.

MapTool 1.18.9 has no individual-token request. Batching tokens on the same map
saves redundant map transfers. Its
[server retrieval handler](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java#L811)
returns the full zone to the requesting connection. A same-map broadcast can
be indistinguishable from the response because the protocol has no request
identifier. Inspection accepts the first matching map replacement after the
request. This provides an authoritative observation with no atomicity or
guaranteed request-response correlation. Subsequent changes can make the data
stale. Stored properties may contain unevaluated expressions, and asset
references do not include image bytes. A GM inspection can also contain hidden
information. Apply game-specific perception and authorization separately.

The snapshot timeout also bounds the map refresh by default, and the existing
transport size limits apply. Diagnostics report compressed and decompressed
response sizes (excluding the frame header) and retrieval time without
printing the raw response. Each standalone inspection reauthenticates.

Live PF2E validation inspected two NPC tokens on the same map using one
request. The matching response was 31,321 bytes compressed and 227,787 bytes
decompressed, with an observed retrieval time of 8 ms. Authentication,
inspection and TCP closure succeeded, and the process exited with code 0.
Only token summary lines were retained from the live console output.
The owner accepted Milestone 5.2a and confirmed manual live inspection.
Milestone 5.2a passed nine focused inspection cases and all 274 automated
regression tests. The Release solution build completed with zero warnings
or errors.

### Watch cache

Watch mode applies token create/edit/remove, selected token property/state and
position updates, map create/rename/remove, and initiative-list/entry updates.
It sends MapTool's 20-second heartbeat and processes messages in arrival order.
Other message types are logged as unsupported because they may affect campaign
state outside this cache subset. A disconnect marks the cached state as stale;
automatic reconnection is not implemented.

MapTool's `StartTokenMoveMsg`, `UpdateTokenMoveMsg`,
`ToggleTokenMoveWaypointMsg`, and `StopTokenMoveMsg` represent transient move
selection and path previews, not committed token coordinates. Persistent
movement uses `UpdateTokenPropertyMsg` with `setXY`; MapTool's GUI drag
completion can also send a full `PutTokenMsg`. `SetTokenLocationMsg` carries a
screen location for the special `Table` client, which converts it to map
coordinates before sending a token update.

Milestone 5.2 uses hybrid synchronization: the watch cache maintains essential
battlefield information, and authoritative inspection provides complete current
token DTOs before gameplay decisions. Movement preview messages are recognized
as transient information and leave committed coordinates untouched. Subsequent
token replacements also reconcile movement reversions.

The following native token operations are supported (33 of the 56 defined in
MapTool 1.18.9):

| Category | Operations |
| --- | --- |
| Properties and conditions | `setProperty`, `resetProperty`, `setState`, `setAllStates`, `setPropertyType` |
| Identity and classification | `setName`, `setPC`, `setNPC` |
| Position, layer and shape | `setX`, `setY`, `setXY`, `setLayer`, `setLayerShape`, `setShape`, `setSnapToGrid`, `setSnapToGridAndXY` |
| Scale and facing | `setSnapToScale`, `setScaleX`, `setScaleY`, `setScaleXY`, `setFacing`, `removeFacing` |
| Ownership | `clearAllOwners`, `setOwnedByAll`, `addOwner` |
| Visibility and sight | `setVisible`, `setVisibleOnlyToOwner`, `setIsAlwaysVisible`, `setHasSight`, `setSightType` |
| Terrain | `setTerrainModifier`, `setTerrainModifierOperation`, `setTerrainModifiersIgnored` |

The cache removes Boolean-false state entries, applies bulk state updates to
campaign-defined Boolean states (including absent states), and preserves
unrelated numeric or Boolean health bar entries. Custom property names match
case-insensitively and assignments retain the latest key spelling. Coordinate
updates record prior coordinates even for repeated assignments. Native side
effects such as PC sight, scale snapping, ownership modes, facing normalization
and the terrain NONE override are preserved. Campaign property definition and
map visibility updates are also applied.

Unsupported persistent token operations and malformed supported arguments
produce warnings with enum name, numeric ID, map ID, token ID and argument
types. Argument values are omitted from these warnings. Malformed compound
updates are rejected before any field is changed. Unknown operations retain
their numeric identifier. Other unsupported message types continue to produce
the general cache warning.

Deferred operations include footprint, mask topology, image and portrait
assets, layout, Z-order, flips, labels, GM and speech names, notes, opacity,
halo colour, macro edits, and attached light source changes. Full map/token
replacements and authoritative inspection can refresh these stored attributes.
The cache does not calculate perception, pathfinding or framework mechanics.
See the pinned
[Token.updateProperty implementation](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java#L2707)
for the native operation semantics.

Milestones 5.3 and 5.4 passed owner live validation. Milestone 6.1
provides the reusable persistent session for watching and map reconciliation.
Interactive commands, persistent-session mutations and further
synchronization coverage remain deferred. Owner live validation passed for
repeated reconciliation during gameplay, authoritative cache comparison,
zero differences on repeated quiet refreshes, verbose observations,
heartbeat maintenance, graceful cancellation and remote disconnection. The
accepted absent-to-empty differences for notes, gm_notes and gm_name remain
non-blocking.

Milestone 5.2 completed 28 focused inspection, cache and watch tests and the
full 280-test regression suite. The Release build completed with zero warnings
or errors and `git diff --check` passed. The cache changes were validated using
synthetic protocol fixtures; live verification remains the accepted 5.2a
read-only inspection.

### Set one token property

Milestone 4.2 adds a game-system-agnostic operation for setting one raw string
property on an existing token. It sends MapTool 1.18.9's native
`UpdateTokenPropertyMsg` with `setProperty`, then requests a targeted map
refresh and reports success only when the returned token contains the exact
requested value. Other token properties are preserved. The owner must confirm
the displayed current and requested raw values before the command is sent; an
absent property is shown as `<absent>`, while an empty string is shown as `<>`.

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --set-token-property --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id E5F2BCD093844F008CCA6A2EF16FA665 --property-name HP --property-value 25
```

Check that the displayed token is Mage, the current raw value is `40`, and the
requested value is `25`. Press `Y` to apply it, or `N`, Enter or Escape to
cancel. MapTool treats the property name as a string key and this client treats
the value as an uninterpreted string.

### Token property live validation

Milestone 4.2 passed owner live validation against MapTool 1.18.9. The Mage
token's `HP` property was changed from `40` to `25` using the native
`setProperty` command. The authoritative map refresh confirmed `25`, and the
owner independently verified the value in the MapTool UI.

### Advance initiative

`--advance-initiative --map-id <id>` prompts with the map, current round and
active token, then the proposed round and next token. It reads an authoritative
map state before presenting the proposal and refreshes again after confirmation.
If the initiative list changed during confirmation, it aborts without sending
an update. On confirmation it sends `UpdateInitiativeMsg` with a cloned full
`InitiativeListDto`, changing only `current` and `round`, then verifies the
authoritative list and reconciles the campaign cache.

The pinned MapTool 1.18.9 [`InitiativeList`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java#L288)
and [`InitiativePanel`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/tokenpanel/InitiativePanel.java#L620)
implement these native advancement rules:

- An empty list is a no-op.
- For a non-empty list, round and current index are calculated independently
  from the original values.
- The round becomes 1 if it was negative. Otherwise, it increments when
  the next index would reach or exceed the list length, and stays unchanged
  in other cases.
- The current index becomes 0 if it was negative or the next index would
  reach or exceed the list length. Otherwise, it increments by one.
- With two entries, (round, current) transitions from (-1, -1) to (1, 0),
  from (5, -1) to (5, 0), and from (-1, 0) to (1, 1).
- An initialized single-entry list stays at index 0 and increments its round.
- Holding flags, entry state, ordering, NPC visibility and all other list data
  are retained; holding entries are not skipped by the Next action.

The UI Next action calls `InitiativeList.nextInitiative()`, which invokes the
`onInitiativeChangeRequest` veto callbacks and then `onInitiativeChange` commit
callbacks when a change proceeds. A headless `UpdateInitiativeMsg` replaces the
list directly and does not call that local advancement method, so these
framework callbacks are not triggered by this operation. In the pinned
[`ServerMessageHandler`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java#L331)
the update handler converts the DTO to an initiative list and assigns it to the
zone directly.

The protocol's initiative update is a full-list replacement and contains no
revision or compare-and-swap field. The client compares authoritative snapshots
before sending and aborts if it observes a change during confirmation, but a
change after the last refresh can still race with the replacement. No atomic
concurrency protection is claimed.

Milestone 4.3.1 passed owner live protocol validation on map `222`
(`22B77CB4EC7A45D09BFF5F847CCBB6B9`). Mystic at round 1, entry 2 advanced to
Troll at round 2, entry 0; then Troll at round 2, entry 0 advanced to Mage at
round 2, entry 1. Both operations received authoritative server confirmation,
and all three initiative entries were retained. This records protocol
validation only; no independent UI verification is claimed. The command used
for the first advancement was:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --advance-initiative --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9
```

Review the displayed current and proposed entries before pressing `Y` to
advance, or `N`, Enter or Escape to cancel. Success is reported only after the
authoritative refresh confirms the new initiative state.

### Initiative entry management

The console supports adding an existing map token with
`--add-to-initiative --map-id <id> --token-id <id> --initiative-value <value>`
and removing a token's initiative entry or entries with
`--remove-from-initiative --map-id <id> --token-id <id>`. Both operations show
the map and target token, current and proposed lists, active-entry and round
changes, and require confirmation. They update only the initiative list; token
objects and token properties remain unchanged.

The pinned MapTool 1.18.9 token popup appends a new initiative entry. It does
not check for an existing occurrence, so adding a token already listed appends
a duplicate. New entries default to `holding=false`. The initiative value is
the entry's optional string `state` (`TokenInitiativeDto.state`), not a numeric
field on the map token. The MapTool entry editor trims its input; this client
does the same and accepts the resulting value as a string.

The token popup's Remove action removes every initiative occurrence for that
token, processing duplicate indexes from last to first. Removing an entry
before the active entry keeps the active token and shifts its index down.
Removing the active entry selects the following entry when removing index 0,
or the preceding entry at other indexes. Removing an entry after the active
one leaves the active index unchanged. Removing the final active entry sets
the current index to `-1`. These operations do not change the round. Adding to
an empty or unstarted list appends the entry and leaves its current index and
round unchanged. Removing a token absent from initiative is an authoritative
no-op; a map token absent from the map is rejected.

As with advancement, the client gets an authoritative list before prompting
and again after confirmation. It aborts when it observes a change during the
confirmation pause, but the full-list `UpdateInitiativeMsg` has no revision or
compare-and-swap field, so a later race remains possible. Direct list updates
bypass the local UI add/remove path. `onInitiativeChangeRequest` and
`onInitiativeChange` are advancement callbacks and are not invoked by these
direct add/remove operations.

To edit an existing entry's value, use
`--set-initiative-value --map-id <id> --token-id <id> --initiative-value <value>`.
It requires that the token exist on the map and have at least one initiative
entry. The display includes the current and proposed value and both initiative
lists, with token names and IDs, and requires interactive confirmation.

In the pinned MapTool 1.18.9 [`InitiativeList`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java)
source, an entry's `state` is a string carried as an optional protobuf
`StringValue`. The [`TokenPopupMenu`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/TokenPopupMenu.java)
Set State action trims the entered text and stores it as-is; the client applies
Java's same `String.trim()` boundary behavior. The edit does not parse, round
or reformat the value, and does not sort the initiative list. MapTool's
comparator parses numeric-looking state strings as Java `Double` values while
sorting, but this edit operation does not invoke sorting. The client therefore
accepts the native string representation, including values such as `13.11`, `14.1`,
`14.11` and `14.2`; it does not impose integer-only validation or numeric
formatting. The native operation also permits empty and nonnumeric strings.

Milestone 4.3.3 passed owner live protocol validation on MapTool 1.18.9. The
snapshot showed Mage at `13.11`; the owner changed the value to `13.2` and
restored it to `13.11`. Both mutations received authoritative server
confirmation. Fractional values were retained without rounding or
reformatting. Mage remained active at index 1 in round 2, and initiative order,
unrelated values and holding flags were preserved. Token names and IDs
displayed correctly, and both sessions disconnected cleanly. This records
server and console verification; no independent UI verification or live
duplicate-entry testing is claimed.

The popup finds every initiative index for the selected token and sets the
state on each occurrence. This command follows that behavior: duplicate
entries for the token all receive the requested state, each through an indexed
`UpdateTokenInitiativeMsg` carrying that entry's existing holding flag. There
is no duplicate selector because the native action targets all occurrences.
Other entries, order, holding values, round and active index are preserved.
The pinned [`ServerMessageHandler`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java)
applies each message to its specified entry index. TokenInitiative state
changes do not invoke the initiative advancement callbacks
`onInitiativeChangeRequest` or `onInitiativeChange`.

The session gets fresh authoritative initiative state before prompting and
again after confirmation, and aborts if it observes a change during the pause.
The protocol has no compare-and-swap or revision field. It sends one native
indexed message per matching entry, so a race can still occur after the last
refresh, and a disconnect during a duplicate update may leave only some
occurrences changed. Success is reported only if the complete requested list
is confirmed by an authoritative map refresh.

Milestone 4.3.2 passed owner live server validation on map `222`
(`22B77CB4EC7A45D09BFF5F847CCBB6B9`). The owner added Elf with initiative
value `10`; authoritative refresh confirmed the entry, holding `false`, and an
increase from three to four entries while round 2 and Mage at active index 1
remained unchanged. The owner then removed Elf; authoritative refresh confirmed
the count returned to three with round and active entry unchanged. Both
sessions disconnected cleanly. These results confirm server state; no
independent UI verification or live confirmation of Elf's retained token
properties was claimed from those operation sessions. In the owner's final
campaign snapshot, Elf remained on map 222 after removal from initiative. The
owner confirmed its token ID, coordinates and all raw properties were
unchanged: HP `55`, AC `20` and Dexterity `20`. Initiative contained the
original three entries, round remained 2, and Mage remained active at index 1.
This snapshot confirms the retained token data and restored initiative state;
no independent UI verification is claimed.

The owner also reports from prior MapTool usage that fractional initiative
values are supported, including two decimal places such as `x.11`. The pinned
source confirms initiative values are stored as strings and the sorting
comparator attempts to parse numeric strings as doubles.

First retrieve the campaign snapshot and identify the Elf token ID on map 222:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60
```

Then replace `REPLACE_WITH_ELF_TOKEN_ID_FROM_SNAPSHOT` with that token's ID to
add it with initiative value `10`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --add-to-initiative --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id REPLACE_WITH_ELF_TOKEN_ID_FROM_SNAPSHOT --initiative-value 10
```

Remove that same entry (and any duplicate initiative occurrences) with:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --remove-from-initiative --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id REPLACE_WITH_ELF_TOKEN_ID_FROM_SNAPSHOT
```

### Sort initiative

Sort initiative explicitly, independently from editing initiative values:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --sort-initiative --map-id <map-id>
```

MapTool's default sort is descending. To request ascending order, add
`--sort-direction ascending`; `descending` is also accepted. The console shows
the current and proposed entries, token names and IDs, initiative state,
holding flag, active entry and round, and requires confirmation. An already
sorted list is reported without sending a mutation.

The operation follows MapTool 1.18.9 `InitiativeList.sort(boolean)`: numeric
strings compare as Java `double` values, other strings compare ordinally, and
null states sort below strings. Numeric/string category order follows the
native comparator. Equal values retain their original order. Original state
strings, duplicate entries, holding flags, round and the active entry are
preserved. Sorting does not edit initiative values or use the campaign's
reverse-sort preference. Editing a value remains a separate operation and
does not sort automatically.

The parser trims Java `String.trim()` boundary characters (U+0000 through
U+0020). It accepts `f`, `F`, `d` and `D` suffixes on validated decimal
numeric literals; hexadecimal suffixes are handled by the local hexadecimal
parser. Invalid text such as `NaNf` remains a string. This does not claim full
Java `Double.valueOf` equivalence: the hexadecimal parser accumulates its
significand in `double`, so extreme significands may round differently, and
hex exponents outside the `Int32` range remain strings. Exact decimal parsing
rounding parity has not been exhaustively verified.

The operation replaces the full list with `UpdateInitiativeMsg`, then verifies
the result through an authoritative map refresh. The protocol has no revision
or compare-and-swap field: a concurrent change after the final refresh can
still race with the replacement. Direct protocol updates also bypass the local
UI initiative callbacks.

Milestone 4.3.4a passed owner live protocol validation against MapTool 1.18.9.
Ascending and descending sorting both succeeded. Two already-sorted requests
were recognized without sending an update. Fractional initiative `13.11` was
preserved, as were entry count, holding flags and round. Mystic remained the
active entry when ascending sorting moved it from index 2 to index 0. The
server authoritatively verified every mutation. This records protocol
validation; no separate UI verification is claimed. Manual initiative
reordering is covered separately under Milestone 4.3.4b below.

The behavior is based on the pinned [`InitiativeList.sort(boolean)` source](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java).

### Move an initiative entry

Move one entry exactly one position without sorting the list. Select the
zero-based initiative entry index, so duplicate occurrences of the same token
can be moved independently. Use `up` or `down`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --move-initiative-entry --map-id <map-id> --entry-index <index> --direction up
```

The command displays the current and proposed lists, including entry indexes,
initiative values, holding flags, active entry and round, and asks for
confirmation. At the first/last entry boundary, the requested move is a no-op
and sends no update. MapTool 1.18.9's native Move Up/Move Down operations swap
the selected occurrence with its adjacent entry. Moving the active occurrence
selects the entry it crossed; moving another occurrence preserves the active
entry, adjusting its index if necessary. The round, values, holding flags,
entry count and other list metadata are retained. The operation accepts no
arbitrary destination index and never sorts automatically.

The client sends a full-list `UpdateInitiativeMsg`, refreshes authoritative
state before and after confirmation, aborts if it observes an intervening list
change, and reports success only after the server confirms the proposed list.
The protocol has no revision or compare-and-swap field, so a race after the
last pre-update refresh remains possible. Direct updates bypass native UI
initiative callbacks. These limits match the existing full-list initiative
operations; no atomic concurrency protection is claimed. Behavior follows the
pinned [`InitiativeList.moveToken(int, int)` source](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java).

Milestone 4.3.4b passed owner live protocol validation against MapTool 1.18.9.
The owner moved active Mystic from index 0 down to index 1; Mage became active
at index 0 and the server confirmed the change. The owner then moved non-active
Mystic from index 1 up to index 0; Mage remained active and moved to index 1,
again with server confirmation. Both moves preserved round 2, initiative
values, holding flags and entry count. Final order was Mystic (`12`), Mage
(`13.11`, active) and Troll (`22`). This records owner live protocol
validation; no separate UI verification is claimed.

### Set initiative holding

Set or clear the holding flag on one initiative occurrence by its zero-based
entry index. The command accepts only `true` or `false`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --set-initiative-holding --map-id <map-id> --entry-index <index> --holding true
```

Use `--holding false` to clear it. The console shows the current and proposed
initiative lists and asks for confirmation. If that entry already has the
requested value, it reports a no-op without prompting or sending an update.

This operation follows MapTool 1.18.9's [`InitiativePanel` Hold action](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/tokenpanel/InitiativePanel.java#L645),
which toggles the selected row. Each row represents one `TokenInitiative`
occurrence, so duplicate entries for a token can be changed independently by
index. The console accepts an explicit target value to make setting and
clearing repeatable. Native [`InitiativeList.TokenInitiative.setHolding(boolean)`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java#L912)
does nothing when the value already matches; otherwise it changes only the
holding flag. It does not change initiative values, order, active entry or
round. This is only the native holding flag; game-system Delay and Ready rules
are outside the generic protocol library.

The UI builds one indexed `UpdateTokenInitiativeMsg` with map ID, entry token
ID, index, holding value and the entry's optional state string in
[`ServerCommandClientImpl`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java#L514);
the pinned [protocol schema](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/proto/message_types.proto#L333)
defines those fields. The client preserves that entry's original optional
initiative state string. Preserving the state matters because the server update
handler applies both state and holding fields. The pinned
[`ServerMessageHandler`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java#L311)
uses the index when its token ID matches. If the index no longer matches, it
falls back by token only when there is exactly one occurrence; an ambiguous
duplicate is ignored. An out-of-range index is ignored and diagnosed by this
client, which does not attempt fallback for that case. The handler broadcasts the message to clients, but that
broadcast is not authoritative confirmation. This client refreshes the map
and verifies the complete proposed initiative state before reporting success.

The operation refreshes before confirmation and aborts if it observes an
intervening initiative change. The protocol has no revision or compare-and-swap
field, so a change after the last refresh can still race with the indexed
update. A concurrent reorder involving duplicate occurrences can therefore
make the same token ID at the target index refer to a different occurrence.
Direct protocol messages also bypass the native UI action's permission-based
enablement and do not invoke `onInitiativeChangeRequest` or
`onInitiativeChange`; explicit console confirmation remains required. This
operation does not add server-side authorization behavior. No atomic
concurrency protection is claimed.

All initiative mutations validate the embedded initiative map ID and required
token membership against the authoritative map before presenting a proposal
and again after approval. A missing target or inconsistent map identity
prevents transmission, even if the initiative entries otherwise match.
The initial refresh has a bounded timeout. Owner confirmation uses the caller's
cancellation token, and approval starts a fresh verification deadline covering
the pre-send refresh, transmission and authoritative verification.

Cancellation before a mutation frame starts transmission leaves the campaign
unchanged by that operation. If cancellation interrupts transmission or occurs
after a mutation write but before authoritative verification, the session raises
`InitiativeMutationInterruptedException`. Its `CompletedWrites` count describes
frames written locally, and `WriteInProgress` indicates uncertain delivery of
an additional frame. Neither indicates server acknowledgement. Duplicate value
updates can be partially applied. The console reports the uncertainty and
instructs the owner to reconcile authoritative state before retrying. The session closes the
connection without automatically retrying or attempting rollback. An already
verified result remains successful. Verification timeout and connection loss
after transmission also require reconciliation.

Console failures distinguish authentication, target validation, authoritative
refresh and interrupted or unverified mutation outcomes. Diagnostics use
controlled protocol messages and omit arbitrary exception content and credentials.

Milestone 4.3.5 passed automated regression verification and the final
controlled live protocol regression against MapTool 1.18.9. Holding true,
repeated holding true (no-op), and holding false were authoritatively verified;
the complete initiative baseline was restored afterward. The owner observed
holding changes in the MapTool GUI during live development validation.

### Initiative value editing

To confirm Mage's current value, retrieve the snapshot:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60
```

Set Mage's value to `13.2`:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --set-initiative-value --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id E5F2BCD093844F008CCA6A2EF16FA665 --initiative-value 13.2
```

Restore Mage's value to `13.11` with:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --set-initiative-value --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id E5F2BCD093844F008CCA6A2EF16FA665 --initiative-value 13.11
```

## Milestone 6.1 — Persistent session foundation

The protocol library exposes `MapToolSession.OpenPersistentSessionAsync`.
It authenticates once, receives the campaign snapshot and returns a
`PersistentMapToolSession` that owns the connection and its in-memory cache.
The existing watch and reconciliation diagnostic use this same session and
receive loop. One-shot inspection and mutation commands remain available.

- `GetCampaignSnapshot()` returns a detached, complete protobuf copy of the
  working cache, serialized with incoming cache updates. Existing incremental
  coverage limitations apply, and the working cache can differ from server state.
  Previously obtained copies represent historical observations.
- `RefreshMapAsync(mapId)` validates the cached map ID, requests a native
  map refresh and returns the existing field-level comparison after replacing
  the cached map. A second outstanding request is rejected.
- `Completion` reports normal shutdown or the terminal connection/protocol
  failure after socket cleanup. `IsActive` indicates whether operations can
  be accepted. Cancellation of the opening token also stops the active session.
- `DisposeAsync()` requests shutdown, waits for cleanup and is safe to repeat.
  Observe `Completion` for unexpected failures. New snapshot and refresh
  requests fail once cancellation or disconnection has been detected.

One loop coordinates reads, heartbeat writes and map requests. It processes
incoming events while awaiting a refresh response. There is no native response
correlation ID or synchronization barrier. Refresh timeout, target removal
during refresh, or connection failure ends the session to avoid reusing an
ambiguous response. No automatic reconnection or durable cache is provided.
Optional diagnostic and observation callbacks run synchronously on the session
loop and can begin before the opening method returns. They should return
promptly and avoid synchronously waiting for session operations. The legacy watch initialization callback
receives its existing cache reference for diagnostic compatibility; retained
references after shutdown describe historical state.

Automated verification passed 22 focused cases and all 301 regression tests,
including the eight new persistent session cases. The Release solution build
completed with zero warnings or errors and `git diff --check` passed.

## Milestone 6.3a — Persistent token mutations and outbound chat

The interactive session also accepts:

- `move <map-id> <token-id> <x> <y>`
- `set-property <map-id> <token-id> <property-name> <value>`
- `chat <message>`

Property values can contain spaces. Omit the value to set an empty string.
Token changes use native setXY and setProperty commands. The session refreshes
the map before proposing a change, skips an already satisfied request, and
rechecks the target after confirmation. It verifies the result against
authoritative map responses and reconciles the cache. Concurrent refreshes,
mutations and chat requests are rejected during an outstanding operation.
Heartbeats and incoming events share the connection and receive loop. An
interrupted write or verification may leave the outcome uncertain. Reconcile
before retrying. Native refreshes have no correlation ID or atomic compare-and-set.

Reusable operations on `PersistentMapToolSession` are `MoveTokenAsync`,
`SetTokenPropertyAsync`, and `SendChatAsync`. Chat uses native channel 2 (GM),
the authenticated username, no target or transform history, and HTML-escaped
text. Completion indicates local transmission. The server forwards the supplied
message to other clients, excluding the origin. Native GUI clients filter GM
messages locally. This channel is unsuitable for confidential information.
The server forwards the supplied sender field, so the session supplies its own
authenticated username. There is no delivery acknowledgement.

The native channel values are 0 (general), 1 (say), 2 (GM), 3 (self),
4 (group), 5 (whisper), 6 (GM and self), 7 (everyone except self),
8 (non-GM), and 9 (non-GM except self). Group and whisper carry a target;
the GUI applies the relevant channel and recipient filtering. The earlier
observations of channels 8 and 2 therefore represent distinct native channels.
This milestone preserves existing incoming chat handling.

Verified against the pinned MapTool 1.18.9 source and matching JAR:

- [TextMessage.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/TextMessage.java)
- [ServerCommandClientImpl.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java)
- [ServerMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java)
- [MapTool.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapTool.java)

All 309 automated tests passed, with a zero-warning, zero-error Release build.
Controlled live verification used one authenticated GM session on the disposable
development campaign. Four token mutations were confirmed by authoritative map
responses (movement, property change and both restorations), followed by two
confirmed no-op requests. The final explicit refresh matched the cache. The
original coordinates and property value were restored. Four GM chat messages
were transmitted; GUI display was not independently confirmed. The session
maintained its heartbeat, quit successfully, and closed its TCP connection.
The test process exited with code zero and the socket was observed in TIME_WAIT.

## Milestone 6.3b — Persistent initiative operations

The interactive session supports the following commands on its existing authenticated
connection:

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
The reusable session methods are `AdvanceInitiativeAsync`,
`AddTokenToInitiativeAsync`, `RemoveTokenFromInitiativeAsync`,
`SetInitiativeValueAsync`, `SortInitiativeAsync`, `MoveInitiativeEntryAsync`
and `SetInitiativeHoldingAsync`. They use the existing initiative planning
and native message builders from Milestone 4.3. The confirmation contains
detached current and proposed lists and map tokens. A fresh authoritative
map read precedes the proposal; a satisfied request returns without sending
a mutation. A further authoritative read after approval detects observable
initiative or target membership changes. The session sends native updates
through its existing single receive/write loop, then refreshes and verifies
the entire initiative list. Duplicate value updates send indexed native
messages in descending index order. Verification reconciles the cache.

The same native limitations documented for standalone initiative operations
apply, including framework callback bypasses, possible partial application
of multiple indexed updates, and lack of atomic compare-and-set or refresh
correlation. Interrupted or unsuccessful verification after submission is
reported as an uncertain outcome; reconcile before retrying. Concurrent
mutations, chat and explicit refreshes are rejected while an operation is
outstanding. The one-shot commands remain available.

Automated validation passed 34 focused cases, including 30 new test cases, and
all 339 regression tests. The Release build completed with zero warnings or
errors and `git diff --check` passed.

Controlled live validation used one authenticated GM connection on the
development server using one authenticated connection. Ten mutations were authoritatively confirmed: one value
change, both sort directions, both movement directions, holding and its
restoration, participant removal and re-addition, and advancement. Two
repeated requests were confirmed as no-ops. All five original initiative
entries, their order, values and holding flags were restored; round 1 remained
unchanged and the active entry advanced from index 0 (Big Boss Goblin) to
index 1 (Goblin Chef). The initial explicit refresh reported an unexplained difference. This is a
non-blocking observation for future integration and reliability validation.
Its cause has not been investigated. The final explicit refresh matched the cache.
Token listing confirmed all original tokens and coordinates remained present. Six test-action chat
announcements and one completion announcement were transmitted on the native
GM channel; GUI delivery was not independently confirmed. Heartbeat traffic
continued, the client quit with exit code zero, and the TCP connection was
observed in TIME_WAIT.

## Milestone 6.2 — Interactive read-only commands

Start one authenticated interactive session with:

```powershell
dotnet run --project .\src\MapTool.Console --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-ReadOnly --interactive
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
one-shot commands remain available.

Incremental cache coverage remains incomplete, so cached observations can be
incomplete as well as not fully current. `SetLiveTypingLabelMsg` is a deferred
candidate until its native source behaviour is verified. Refresh handling
still has no native response correlation ID or synchronization barrier; a
refresh timeout, target removal during refresh, or connection failure ends
the session to avoid reusing an ambiguous response.

Automated validation passed all 301 tests, including cache query independence,
partial token misses, empty/absent results, invalid query inputs and
inactive-session access. The focused persistent-session test also verifies
that reads observe an incoming event and the replacement from an authoritative
refresh. The Release build passed with zero warnings or errors and
`git diff --check` passed.

Codex autonomously performed and passed bounded live validation against
`127.0.0.1:51234` using the distinct
`MCP-ReadOnly` username and the existing session-scoped credential. One
authentication and one TCP connection served help, status, map and token
listing, single and multiple token inspection, initiative retrieval and an
explicit refresh. The refresh reported a match; subsequent token and
initiative queries worked. A missing token was reported with found tokens, an
unknown command and unknown map were rejected, and status confirmed the
session remained usable. `quit` produced the session's TCP-closed diagnostic
and the launched client process exited. No campaign mutation was sent. The
server also emitted unsupported `SetLiveTypingLabelMsg` traffic; existing
cache coverage limitations apply.

### Owner validation completed

Use the reconciliation commands below against the PF2E development server.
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

## Milestone 5.4 — Cache reconciliation diagnostic

Use an interactive PowerShell terminal from the repository root. Obtain the
map ID from the initial snapshot (use the existing GM password environment
variable or masked prompt).

```powershell
dotnet run --project .\src\MapTool.Console --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-Reconcile --snapshot-timeout 60
$mapId = Read-Host "Map ID from the snapshot"
dotnet run --project .\src\MapTool.Console --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-Reconcile --snapshot-timeout 60 --reconcile --map-id $mapId
```

After the initial snapshot, press R to compare and refresh the selected map.
Perform representative movement, attacks, damage, initiative advancement,
token creation/removal and selected token edits in the native MapTool client.
Wait for incoming observations, then press R again. Repeat for individual
actions or a sequence of gameplay actions. Q disconnects while awaiting
input, and Ctrl+C cancels at any time. The snapshot timeout also bounds each
refresh. Normal watch observations and chat continue during the diagnostic.
Append `--verbose` for verbose watch observations.

The diagnostic sends one native GetZoneMsg per request, accepts the first
matching PutZoneMsg and compares the cached zone immediately before applying
that response through the existing cache replacement mechanism. Unrelated
zones and intervening events are processed normally. Repeated comparisons
use the reconciled cache as their baseline. It sends only read-only map
requests and normal authentication/heartbeat traffic.

The comparison covers known stored zone and token protobuf fields at the
field level, with token identity matched by ID, individual raw property
and state/bar keys, position including previous coordinates, classification,
layer, ownership, visibility, sight, terrain modifiers, and initiative
metadata and ordered entries (including repeated occurrences). Raw values
are compared directly, preserving missing and empty values where represented
by the schema. Owner and ignored-terrain collections and token membership
are compared without regard to order. Protobuf maps use key/value equality.
Other nested DTOs are compared as complete values; ordering within nested
repeated fields remains significant and may require interpretation during
live validation. Unknown protobuf fields, campaign-level fields outside
the selected zone, transient movement previews, chat, external assets and
framework interpretations are outside the comparison.

Differences are labelled according to current incremental handler coverage.
A field with no incremental handler can still be refreshed through complete
token or map replacements. Large values are summarized in the console but
retained in the comparison result. For example (illustrative synthetic data):

```text
Map map-a: 2 differences; authoritative map reconciled.
  token token-a.x (tracked): "123" -> "999"
  token token-a.gm_name (no incremental handler): <absent> -> "GM"
```

Responses have no native request correlation ID or revision number, so an
unsolicited same-map PutZoneMsg can be indistinguishable from the requested
response. Only one refresh is outstanding. The comparison is against the
cache as of response processing, including intervening incoming events.
Concurrent gameplay can produce apparent mismatches or obscure a gap;
there is no atomic server snapshot or synchronization barrier. A timeout,
connection loss or removal of the selected map during refresh terminates
the diagnostic. Compare again after quiet periods when investigating gaps.
Existing pinned upstream GetZoneMsg/PutZoneMsg behavior and limitations are
documented in the token inspection section above.

Owner live validation passed against the PF2E development campaign. Five
authoritative refreshes completed within one authenticated connection:
the initial baseline reported zero differences; initiative advancement,
movement, Haste and active effects reported three; movement, attacks and
damage reported three; creature death and initiative removal reported zero;
and token editing, initiative changes and token deletion reported zero.
All six reported differences involved fields without incremental handlers:
notes, gm_notes and gm_name. For both Watchmage and Goblin Chef, the values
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

Token creation, deliberate changes to populated GM metadata and consecutive
refreshes without intervening gameplay were not explicitly demonstrated.
They remain additional validation opportunities, not completion blockers.

## Development roadmap

1. Continue testing the native protocol library against the pinned MapTool
   version and improve synchronization coverage where upstream semantics are
   confirmed.
2. Add further protocol operations as small, explicitly verified milestones,
   with authoritative server-state checks for mutations.
3. Design and implement a separate MCP server that exposes carefully scoped
   campaign inspection and control tools over the native protocol client.
4. Explore agent roles such as assistant GM, autonomous GM and AI-controlled
   player characters, plus optional adapters for external rules and campaign
   memory services.

### Deferred backlog

The following items are deferred and are not part of the current implementation.

1. **Self-contained automated integration testing**
   - Launch an isolated MapTool instance with a configurable JAR and Java
     runtime, and load a disposable campaign fixture.
   - Start a multiplayer server automatically with a random GM password and an
     available local port; run real-server integration tests only when opted in.
   - Support multiple clients and future MapTool version compatibility testing.
   - Capture diagnostics and reliably clean up test resources.
   - Investigate unattended startup, headless execution and application
     settings isolation.
   - Keep existing unit tests independent of MapTool, keep test infrastructure
     separate from production code, and never interfere with the owner's
     personal MapTool instance.
   - Do not distribute MapTool binaries or personal campaigns.
2. **Framework callback integration**
   - Investigate supported ways to invoke framework-specific initiative
     callbacks, accounting for direct `UpdateInitiativeMsg` operations bypassing
     `onInitiativeChangeRequest` and `onInitiativeChange`.
   - Keep game-specific behavior outside the generic protocol library.
3. **PowerShell convenience wrapper**
   - Prompt for the GM password only when needed, retain
     `MAPTOOL_GM_PASSWORD` in the current PowerShell session, and simplify
     repetitive console invocation arguments.

These are future directions, not current capabilities. No MCP interface,
pathfinding or game-system-specific behavior is implemented yet.

### Initiative roadmap status

Milestone 4.3 and child milestones 4.3.1 through 4.3.5 are complete. The full
initiative feature set passed automated regression verification and the final
controlled live protocol regression. The owner separately observed live GUI
changes during development. See the validation summary above for the final
baseline restoration and the transient descending-sort round diagnostic.

Future design should consider fractional initiative values for GM-controlled
tie-breaking; preserving the active combatant during sorting; preventing
skipped or duplicate turns when initiative order changes; game-system-specific
holding, delay and ready semantics; and combining initiative editing and
sorting at the GM orchestration layer where appropriate.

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
