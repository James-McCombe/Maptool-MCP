# Native MapTool protocol reference

Established behaviour and limitations for MapTool 1.18.9. See [supported version](../README.md#supported-version), [architecture](ARCHITECTURE.md), [historical validation](../CHANGELOG.md) and [schema provenance](../third_party/maptool/1.18.9/provenance.md).

## Contents

- [Authentication and session modes](#authentication-and-session-modes)
- [Framing and message limits](#framing-and-message-limits)
- [Runtime owner MCP stdio attachment](#runtime-owner-mcp-stdio-attachment)
- [Runtime owner console attachment](#runtime-owner-console-attachment)
- [Authoritative token inspection](#authoritative-token-inspection)
- [Watch cache and transient events](#watch-cache-and-transient-events)
- [Persistent session lifecycle](#persistent-session-lifecycle)
- [Token targeting and macro discovery](#token-targeting-and-macro-discovery)
- [Native macro execution investigation](#native-macro-execution-investigation)
- [Persistent native adapter IPC (7.2d)](#persistent-native-adapter-ipc-72d)
- [Native mutation IPC (MVP 2F readiness)](#native-mutation-ipc-mvp-2f-readiness)
- [Native campaign event synchronization (7.2e)](#native-campaign-event-synchronization-72e)
- [Native encounter activity IPC (MVP 1C)](#native-encounter-activity-ipc-mvp-1c)
- [Native spatial queries IPC (MVP 1D)](#native-spatial-queries-ipc-mvp-1d)
- [Native recent chat IPC (MVP 1E)](#native-recent-chat-ipc-mvp-1e)
- [MCP tool and guide discovery (MVP 1F)](#mcp-tool-and-guide-discovery-mvp-1f)
- [Native selection IPC (7.2f)](#native-selection-ipc-72f)
- [Passive game data](#passive-game-data)
- [Native macro enumeration IPC (7.2g.1)](#native-macro-enumeration-ipc-72g1)
- [Native macro inspection IPC (7.2g.2)](#native-macro-inspection-ipc-72g2)
- [Native add-on reference and framework dependency discovery](#native-add-on-reference-and-framework-dependency-discovery)
- [Native read-only MTLib asset inspection](#native-read-only-mtlib-asset-inspection)
- [Native headless execution context investigation](#native-headless-execution-context-investigation)
- [Map reconciliation](#map-reconciliation)
- [Token mutations](#token-mutations)
- [Initiative operations](#initiative-operations)
  - [Shared verification and concurrency](#shared-verification-and-concurrency-limits)
  - [Advance](#advance-initiative), [entry management](#initiative-entry-management), [value editing](#initiative-value-editing), [sorting](#sort-initiative), [reordering](#move-an-initiative-entry), [holding](#set-initiative-holding)
  - [Cancellation and uncertain outcomes](#mutation-verification-cancellation-and-uncertain-outcomes), [persistent operations](#persistent-initiative-operations)
- [Chat delivery and confidentiality](#chat-delivery-and-confidentiality)

## Authentication and session modes

The native framed wire protocol is shared by the default Java and explicit
legacy C# modes. Standard role-password authentication uses native challenge
handling, a player identity and key fingerprint, followed by the server's
assigned role and policy. Both paths require a server-assigned GM role.
The initial `ConnectionSuccessfulMsg` carries shared game data and advertised
library references, followed by normal roster and `SetCampaignMsg` delivery.
Authentication alone does not establish native campaign readiness or library
execution authorization. Easy Connect is outside the supported role-password
scope. The pinned Java handshake rejects public-key enrollment in headless
StageOne/NativeAdapter. See the [source provenance](../third_party/maptool/1.18.9/provenance.md)
for the legacy authentication implementation's cryptographic and framing
sources.

Native heartbeats maintain the open TCP session. The server discards them
without acknowledging them, so a local heartbeat notification or write does
not prove subsequent server processing. Separate authoritative observations,
terminal error status and cleanup evidence establish the state of a session.
Legacy C# session procedures are described under
[persistent session lifecycle](#persistent-session-lifecycle). The default
native child protocol is described under [adapter IPC](#persistent-native-adapter-ipc-72d).
Legacy inspection and mutation sections describe the explicit C# mode,
and the source investigations retain historical findings about the native
desktop and peer execution paths.

## Runtime owner MCP stdio attachment

`--mcp --runtime-owner <local-pipe-name>` attaches to an already-running
[Windows application owner](../src/MapTool.RuntimeOwner/README.md). It accepts
only a local pipe name and cannot be combined with connected target or
mutation options. Owner mode uses MCP stdio and a separate named-pipe
controller connection. Java still uses the original application IPC
over the owner's private standard streams.

`get_status` reads cached owner status during startup and Java application
status after `ready`. It adds `javaPid` and `controllerSessionId` from the
owner greeting. During startup, campaign tools return `state_unavailable`
with `state: ApplicationStarting` and stay outside Java dispatch. The available tools are
`get_status`, `list_maps`, `list_tokens`, `get_campaign_info`,
`create_campaign`, `prepare_library`, `register_prepared_library` and
`list_prepared_libraries`. Campaign creation takes no arguments and only
installs the first campaign. Library operations use the exact
launcher-authorized archive identity. The registration tool also requires
the prepared asset's key. Discovery advertises this subset in owner mode.

Close the MCP session to detach, then start another MCP controller with
the same endpoint. A submitted operation remains Java-owned when MCP
disconnects. Its old reply is discarded. A newly attached controller
receives `runtime_busy` until it settles. If an MCP request times out
after sending, the controller closes its pipe to prevent a late reply
from contaminating later requests. Reattach and inspect state before
retrying. Owner mode exposes no shutdown or connected-session controls.

## Runtime owner concurrent sessions

The owner option `--concurrent` reserves two Windows-local, same-user
pipe instances. Default owner invocations still use the original
single-controller protocol with a version 1 greeting.

In concurrent mode the owner first emits `controller_auth_required`
with version 2. The client sends a JSON line with `operation: attach`
and optionally `operateGrant`. The owner emits `controller_attached`
with version 2 and `data.sessionId`, `data.generation`, `data.javaPid`
and `data.permission`. The generation increases for each attachment in
that owner process. Session identity and permission come only from the
server. MCP and the interactive console perform this handshake
automatically. For provisioning, see the
[runtime owner grant contract](../src/MapTool.RuntimeOwner/README.md#concurrent-profile-permissions).

An observe session can read application and campaign state, including the
fixed `get_tokens_function` query. The operate grant additionally enables
campaign and authorized library commands and the console's
`execute_native_line` request. The latter carries string `mode`
(`expression` or `line`) and `text` parameters. Java returns the native
processed string in `result.value` or returns `native_function_failed`
with the parser message. Java applies the authenticated player's native
permissions during execution. An operate-only command submitted by an
observer receives `permission_denied`. Requests
still contain only `id`, `operation` and `parameters`. Attempts to grant
permission, revoke a peer or shut down the runtime are outside the
controller command set.

Both sessions share one execution slot. A competing valid command
receives `runtime_busy` without queuing. A disconnected session loses
its response route while already dispatched work stays in the slot
until native settlement. A raw request ID may be reused across different
sessions. Neither the reply nor its correlation is transferred to
another session. `get_status` exposes only the latest coarse
`lastDetachedOutcome` and excludes the detached command's private result.
RuntimeOwner shutdown closes command admission. After readiness it
offers a final stopping hint and closes both routes before the existing
Java drain. During startup it closes Java input using the existing
supervisor cleanup path and keeps the routes available for the resulting
cancellation status and final stopping hint.

### Runtime notifications

An attached version 2 observer or operator can send
`subscribe_runtime` with empty `parameters`. It receives an ordinary private
reply with `runtimeId`, the current `sequence` and `requiresSnapshot` before
the first unsolicited frame. Every opted-in session owns its own cursor
and delivery buffer. Further subscription attempts on that session
return `already_subscribed`. Controllers cannot request another session's
subscription or response stream. Version 1 and version 2 sessions without
a subscription receive only their request replies.

A notification on the owner pipe has this shape. The console prints
the same envelope. The MCP stdio host sends its `data` as the parameters of
`notifications/maptool/runtime` after the MCP initialized notification.

```json
{"event":"runtime_event","data":{"version":1,"runtimeId":"6724c6b6481742f0a6d10857e2599871","sequence":42,"type":"operation_started","timestamp":"2026-12-30T18:00:00Z","campaignId":"D6217243E558499CA8B1A73FD7B78A71","operationId":"9fabed92f36a40deabc9c5e263e8e4a1","data":{"origin":"a9559e732b1c4e5f8a82bf56a80a9d4e","generation":2,"operation":"list_maps","busy":true}}}
```

| Type | Source and data |
|---|---|
| `application_startup` | Safe native startup phase and classified failure code when present. Controllers can read the latest phase through `get_status` before Java is ready. |
| `runtime_state_changed` | Native readiness or error, or owner-observed loss of Java. An exit before readiness can carry `ApplicationFailed` and the startup failure code. Use `get_status` during startup and `runtime_snapshot` after readiness. |
| `campaign_created`, `campaign_replaced` | Native application IPC after campaign installation on the EDT. Includes `campaignGeneration`. |
| `library_prepared`, `library_registered` | First confirmed preparation or registration for the current campaign and asset. Use authorized queries for identity and state. |
| `library_disposed` | The previous campaign's confirmed library was retired before successful replacement. Carries the old campaign ID and `reason: campaign_replaced`. |
| `operation_started`, `operation_completed`, `operation_failed` | Owner dispatch and settlement. Includes originating session ID, attachment generation, allowed operation name and busy status. Settlement adds a coarse outcome. |
| `shutdown_started` | Owner-only shutdown was requested and command admission is closed. The shared hint is best effort and carries `state: stopping`. |
| `event_gap` | Inclusive `fromSequence` and `toSequence` with reason `owner_buffer_overflow` or `controller_buffer_overflow`. The envelope sequence is `toSequence`. This is a delivery notice. |

A runtime ID identifies a single owner lifetime. The owner generates one
increasing sequence for published events. Nullable campaign and operation
IDs apply when an event has that context. Operation IDs are owner-generated
and independent of client request IDs. The payload contains no arguments,
result bodies, credentials, raw errors, archive contents or script source.

Each owner subscription and opted-in frontend relay buffers up to 32 queued
events. A full queue drops the oldest pending hints and reports their range
before the next retained event. The pipe writer serializes that session's
frames. If the session cannot deliver within the existing write deadline,
that route closes independently. Snapshot reads and events share no event
queue with other sessions. Terminal hints have a 150 ms best-effort window
before the owner closes the pipes. Delivery does not establish native cleanup.

Clients can reattach and subscribe with
`{"runtimeId":"6724c6b6481742f0a6d10857e2599871","afterSequence":42}`.
A different epoch or a sequence different from the new baseline sets
`requiresSnapshot`. There is no replay. After attachment, a gap or a
changed epoch, call `runtime_snapshot` with empty parameters. This read uses
the single native slot to return application `status`, current `campaign`,
`campaignGeneration`, `maps`, `registeredLibraries` (namespace and version),
`registrationUncertain`, `runtimeId`, `sequence`, `busy: false` and a null
`operationId`. Java can report uncertain registration after a partial failure.
In that case the registered list contains confirmed entries only. If a command holds the slot, the request returns `runtime_busy` with `busy: true` and
the outstanding operation ID when available. Retry after settlement.
After a successful snapshot, discard hints through its sequence and use
newer hints to decide when to refresh. The snapshot cannot recreate
events or reconcile a private command result.

## Runtime owner console attachment

On Windows, use `-console <local-pipe-name> [--runtime-events] [--monitor-log <mcp-lifecycle.jsonl>]`
to start an interactive owner session or `-status <local-pipe-name>` for
a one-shot status and campaign query. Both use the same named-pipe
transport and request correlation as MCP. The console displays the
session ID and Java PID from the owner greeting. A second controller
that cannot attach because the sole pipe instance is occupied receives
`runtime_busy` after its attach wait.

The attached console accepts the existing read commands supported by the
application owner. These include `get_status`, `get_campaign_info`,
`list_maps`, `list_tokens <mapId>`, `get_current_map`,
`list_library_references` and `list_prepared_libraries`.
`detach`, in-session `-hide-console`, and console EOF release the pipe.
A dedicated console closes when the controller exits. Closing its window
also releases its process-owned pipe. The application remains active.
`shutdown` is unavailable to the attached console. The reserved
`-start`, `-start-console` and `-shutdown` launcher operations are outside
the attachment path. Use the runtime owner's existing control channel
for application shutdown.

When a monitor log is supplied, `show_activity` projects up to 20 recent
MCP records for the current Java PID from that file. It displays origin,
session and execution IDs, operation, outcome, a bounded error code
and duration. It omits request arguments, response payloads and raw
native error messages. Attached sessions take no password. Existing
connected workflows handle credentials separately from command text.

## Framing and message limits

MapTool 1.18.9 uses a four-byte big-endian compressed frame length followed by
Zstandard data. Its [`ConnectionSuccessfulMsg`](../third_party/maptool/1.18.9/proto/handshake.proto)
includes game data and add-on
library metadata as well as the assigned role. A PF2E framework development
campaign produced an authentication response of approximately 8.1 MiB compressed
and a declared 53 MiB protobuf body, exceeding the original 16 MiB decompression
limit. The legacy C# client now uses independent limits throughout authentication,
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

## Authoritative token inspection

The standalone inspection operation authenticates, reads the initial campaign and issues exactly one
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

## Watch cache and transient events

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

Deferred legacy C# cache operations include footprint, mask topology, image and portrait
assets, layout, Z-order, flips, labels, GM and speech names, notes, opacity,
halo colour, and attached light source changes. Full map/token
replacements and authoritative inspection can refresh these stored attributes.
The cache does not calculate perception, pathfinding or framework mechanics.
See the pinned
[Token.updateProperty implementation](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java#L2707)
for the native operation semantics.

The reusable persistent session supports watch, reconciliation, interactive reads and mutations. Further incremental message coverage remains deferred. `SetLiveTypingLabelMsg` remains a deferred classification candidate pending native source verification.

## Token targeting and macro discovery

The investigation used the pinned 1.18.9 schema, source revision
`0016acbddd8958a588caa0c8faaee862420251e9`, and the application JAR.
The native macro button representations are available through the existing
authenticated GM connection.

| Source | Native storage and retrieval |
| --- | --- |
| Token | `TokenDto.macro_properties` maps integer indexes to `MacroButtonPropertiesDto`. The initial `SetCampaignMsg`, `PutTokenMsg`, `EditTokenMsg` and `PutZoneMsg` contain these records. `GetZoneMsg` requests the existing authoritative map response. |
| Campaign | `CampaignDto.macro_button_properties`, a repeated list of button definitions. The initial campaign includes the list. `UpdateCampaignMacrosMsg` replaces it. |
| GM panel | `CampaignDto.gm_macro_button_properties`, a separate list in the initial campaign. `UpdateGmMacrosMsg` replaces it. |
| Library token | MapTool's library-token manager finds tokens with a `Lib:` name across maps. Their macro definitions are ordinary token macro records. Discovery identifies the token candidates by name and exposes their native buttons through the same token query. |
| Add-on library | `ConnectionSuccessfulMsg.add_on_library_list_dto` advertises library details and MD5 asset keys. Add/remove/remove-all library messages convey namespace references during the session. Individual scripts reside in assets. |
| Global panel | The native client stores global buttons in local preferences (`MacroButtonPrefs`). They are outside the campaign snapshot. |

Pinned source references include [Token.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java),
[Campaign.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Campaign.java),
[MacroButtonProperties.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/MacroButtonProperties.java),
[ServerMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java),
[ClientMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java),
[LibraryTokenManager.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/token/LibraryTokenManager.java),
[ClientHandshake.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ClientHandshake.java),
[ZoneRenderer.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/renderer/ZoneRenderer.java),
[AddOnLibraryImporter.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/addon/AddOnLibraryImporter.java),
and [AddOnLibrary.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/addon/AddOnLibrary.java).
The schema sources are `data_transfer_objects.proto`, `message_types.proto`,
`message.proto`, `handshake.proto`, and `library.proto` in the pinned schema directory.

The following cache and targeting operations describe the legacy C# session.
The Java adapter has separate [per-map selection](#native-selection-ipc-72f)
and [button inventory](#native-macro-enumeration-ipc-72g1) operations.

Token macro updates use `UpdateTokenPropertyMsg` with `saveMacro`,
`saveMacroList`, or `deleteMacro`. The first saves the first supplied button
at its index. The list operation optionally clears old buttons and skips
buttons with blank Java-trimmed labels or commands. Delete removes an index.
The cache applies these operations and campaign/GM list replacements in
receive order. Malformed arguments are rejected with the existing cache
warning. An authoritative map refresh reconciles token definitions. Campaign
and GM panel lists have no corresponding targeted read request in the schema.
Reconnect to obtain a fresh initial campaign if their cache is uncertain.

`SelectToken(mapId, tokenId)` records a session-local interaction target using
canonical cached identifiers. It sends no message. `GetSelectedToken()`
returns the current names and IDs, or null when no target is selected. Removal
of the token or map clears the target, including after reconciliation. Select
again to work with a token moved to a different map. Inactive sessions reject
queries. Selection is independent of the GUI's renderer selection set.
An unsupported whole-campaign replacement during an open session still
requires reconnection, as with the other existing cache coverage limitations.

`ListMacros(scope, labelFilter)` returns compact summaries for token,
campaign or GM scope. Filtering is a case-insensitive label substring match.
The native index is scoped to the selected token or panel. The original
macro ID is also returned, including an empty ID if the DTO provides none.
For a token macro, the lookup index is the native map key even if the button's
own index metadata is inconsistent.
Duplicate labels are preserved. `InspectMacro(scope, index)` returns one
detached `MacroButtonPropertiesDto` with its original command and execution
flags. Missing or ambiguous indexes fail explicitly. Proto3 string fields
cannot distinguish an omitted command from an empty one. Tooltips are native
text, and the schema contains no typed parameter or argument contract.
The selected token is required only for token scope. Campaign and GM buttons
may use token context depending on their native `apply_to_tokens` flag and
their source. Their presence does not establish a selected-token capability.

`GetLibraryTokens()` lists the native naming candidates. `GetAddOnLibraries()`
lists advertised namespace, version and asset key references. A reference
does not establish that an add-on has loaded successfully or which scripts
are callable. The native client retrieves library assets via `GetAssetMsg`,
`StartAssetTransferMsg` and `UpdateAssetTransferMsg`, imports the asset with
`AddOnLibraryImporter`, and resolves scripts via library namespaces. The
importer builds `MTScriptPropertiesDto` records from the add-on files. Their
filename, description and auto-execution fields are outside the handshake list.
Legacy C# discovery stops at advertised references. The default Java adapter
supports [verified archive assembly and passive import](#native-read-only-mtlib-asset-inspection).
There is no dedicated
macro definition request or peer macro definition query identified in these
schemas. Native button execution occurs in the client via
`MacroButtonProperties.executeMacro` and `executeCommand`. The separate
native peer execution messages are documented in the following investigation.
Both discovery paths expose source without evaluating it. Framework
functions registered dynamically and required arguments need additional
investigation. GM authentication is required by the existing client; these
queries do not define a player-facing authorization policy.

## Native macro execution investigation

Historical Phase A source findings. See the [current runtime disposition](HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition) for the implemented synthetic boundary.

Milestone 7.2 Phase A investigated MapTool 1.18.9 at pinned revision
`0016acbddd8958a588caa0c8faaee862420251e9`. The application JAR's SHA-256
matches the provenance record. Its embedded `message.proto`,
`message_types.proto` and `data_transfer_objects.proto` match the repository
copies byte for byte. Disassembly of the relevant JAR classes corroborates
the source-level execution and forwarding paths below.

### GUI button execution

1. `MacroButton.mouseReleased` invokes `MacroButtonProperties.executeMacro`.
   Shift, `applyToTokens` and common macro buttons can use the renderer's
   selected token list. Otherwise the button's associated token is used.
2. `executeCommand` obtains the current renderer, builds a temporary token
   impersonation command when applicable, optionally outputs the label, and
   splits command text at newline boundaries followed by a slash command.
   Buttons without `autoExecute` populate the command input for later use.
3. Auto-executing buttons construct `MapToolMacroContext` with the native
   label, location, trust and index. Campaign, GM, global, token and library
   token locations have distinct context and trust rules. The native
   impersonation command enforces the receiver's impersonation policy.
4. `CommandPanel.commitCommand` preprocesses the command and invokes
   `MacroManager.executeMacro`. The client's parser evaluates inline rolls,
   macro calls and native functions through the current variable resolver.
5. Native functions may send ordinary server commands while executing, such
   as `UpdateTokenPropertyMsg`, `UpdateInitiativeMsg`, `PutTokenMsg`, or
   `MessageMsg`. The server applies campaign operations and forwards events
   according to their existing semantics. The macro interpreter runs in the
   client process. Precise effects depend on the macro and its dependencies.

Parser and assertion errors normally appear locally on the executing client.
The initiating GUI can display an error and macro stack trace, while aborts
and returns may end execution silently. Regular outbound chat messages
contain rendered output. Sending `MessageMsg` from the headless session
delivers rendered message content to native chat recipients without invoking
the recipient's command-input parser.

### Native peer execution messages

The schema has two execution-related messages in the `Message` oneof.

| Message | Oneof field | Native fields and purpose |
| --- | --- | --- |
| `ExecLinkMsg` | 13 | `link` (1), `target` (2), `source` (3), all strings. Invokes a macro link in the addressed client. |
| `ExecFunctionMsg` | 12 | `target` (1), `source` (2), `function_name` (3), `argument` (4, repeated `ScriptTypeDto`). Invokes a registered parser function in the addressed client. Argument variants are double, string and JSON string. |

The trusted MTScript functions `execLink` and `execFunction` call
`ServerCommandClientImpl.execLink` and `execFunction`. Native senders process
the local recipient first and forward the message when a remote recipient is
required. `ServerMessageHandler.handleMessage` forwards either message to
all other connected clients (`sendToClients` excludes the sending connection).
It performs no interpreter execution, targeted recipient dispatch or
execution-specific role check in that branch. The payload includes the
sender's asserted name and the handler forwards it without rebinding it to
the connection identity.

On each receiving client, `ClientMessageHandler` schedules delivery on the
Swing event queue. `ExecFunction.isMessageForMe` performs the recipient
filter, including named players and reserved values such as `gm`, `all`,
`self` and `not-self`. A group recipient can execute on multiple clients.
There is no request ID, exact-once guarantee or execution response. The
existing C# session has no native parser and would require an explicitly
designated cooperating MapTool executor. Its own connection cannot receive
an echo of its outbound execution request as a completion signal.

`MacroLinkFunction.receiveExecLink` invokes `runMacroLink` when addressed.
The native link grammar contains a qualified macro name, output audience,
token context selector and optional URL-encoded argument text. The player
recipient in `ExecLinkMsg.target` is distinct from the token context selector.
The receiver resolves the latter against its current renderer. It supports
explicit token identifiers, the receiver's impersonated token, and the
receiver's selected tokens. A token GUID on another map will not be found
through this lookup. Campaign and library calls may still proceed with a null
token context. The link contains no map ID or selection precondition.

The native `PlayerDto` in `PlayerConnectedMsg` includes the name, role,
zone GUID and loaded status. `PlayerZoneListener` sends `UpdatePlayerStatusMsg`
when a map is loading or loaded. These fields could support an observed
recipient readiness check. The current C# client discards initial roster
records and logs subsequent connections/disconnections. Advertised map state
is asynchronous and does not lock the receiver's renderer or ensure that it
will execute from that map when its event queue processes the link.

### Source and context differences

`MapToolLineParser.runMacro` resolves the qualified name and creates a native
variable resolver and macro context. It exposes the supplied argument text as
`macro.args`, and JSON arrays expose numbered argument variables. There is no
universal argument schema or required-argument metadata in macro buttons.

| Source | Native link resolution and limitation |
| --- | --- |
| Token | A label qualified with `@token` resolves through `Token.getMacro(label, false)` on the receiver's context token. Duplicate labels can select the first matching button. Neither discovered UUID nor index identifies the invocation. |
| Campaign / GM | `@campaign` or `@gm` selects the first exact matching label from the respective button list. Context and trust differ from GUI button execution. |
| Library token | `@Lib:` resolves a namespace via `LibraryManager`, with source/trust from the library implementation. `LibraryToken.getMTScriptMacroInfo` can fall back to its unknown-macro handler. |
| Add-on | `@Lib:` and native URI resolution use the receiver's imported library and script registration. A handshake reference alone does not prove that its scripts loaded. |
| Global | `@global` uses the receiving client's local preferences. |

The macro link path invokes `runMacroBlock` directly. It does not reproduce
the button's command-panel behavior, including `autoExecute`, label output,
slash-command splitting or the button index in the macro context. A cached
button definition can change after inspection and before peer execution.
Consequently a discovered native button ID cannot currently establish the
identity or full GUI semantics of a remote link invocation.

`ExecFunction` is a different path. Its receiver resolves a registered
function, enters a trusted execution context, and supplies a variable resolver
with no token context. It discards the return value and logs parser failures
locally. Registered functions may have broad side effects. Exposing arbitrary
function names or dynamic code evaluation through this message would expand
the execution authority beyond the existing macro-discovery contract. The
native trusted-function gate on the sending GUI is not an authorization check
on raw protocol frames. Future execution must preserve explicit human
authorization and verify the cooperating executor's role and context.

### Framework compatibility and outcomes

The available local PF2E MTLib source (`ca.pz2e`, library version 0.16.0)
provides concrete examples. `library/mtscript/public/onInit.mts` registers
MTScript functions and loads JavaScript into a namespace. Token buttons
generated by `library/public/script/Token/add_common_macros.js` invoke these
functions using the native current token. For example, Change HP delegates
to `library/public/script/Health/change_hp.js`. Without its optional data,
the function opens a modal form. The form submits to the separate
`Change_HP_Form_To_JS.mts` callback. `Condition_Set_Basic.mts` uses the GUI's
selected token set, while `onInitiativeChange.mts` consumes old/new event data
and invokes round and turn callbacks. The add-on's `events.json` declares
initialization, initiative, movement and mouse-over hooks. These examples
demonstrate receiving-client state, dynamic function registration, dialogs,
callback arguments and potentially additional side effects. The local source
version is illustrative; the exact live installed add-on content was not
verified in Phase A.

Native chat can be broadcast or directed to an audience. A macro link can
also display output only on the executor or suppress it entirely. The
executor's parser errors are ordinarily local (`MapTool.addErrorMessage`
calls `addLocalMessage`, which uses the local-only chat channel). Token and
initiative changes can be observed and reconciled by the existing session,
but can also originate from other clients or callbacks. Neither a matching
event nor the absence of an event proves general macro completion. A silent
macro can succeed, fail, wait for input, or partially change state.

### Phase A design recommendation and owner review boundary

Phase A establishes peer execution, but does not establish an authoritative
macro-button invocation by the discovered ID and map/token context through
the standalone persistent connection. The owner elected to stop for review.
No execution API, command, protocol transmission or live test was added.

A candidate next increment is a dedicated, explicitly authorized GM
executor using MapTool's native runtime. Investigate a narrow cooperating
execution entry point that validates the requested map/token and exact macro
identity locally before invoking an approved macro, and can report correlated
completion or error evidence. This may require an owner-approved MapTool or
campaign-side integration. A smaller native-link proof of concept could
target a single consenting GM client and a known harmless, uniquely named
macro, with the executor's map and output audience explicitly established.
That experiment would validate only peer link behavior. Neither design is
implemented or approved by this investigation.

An eventual execution operation should retain the existing persistent
session and mutation serialization, use explicit context and confirmation,
recheck observable target changes before transmission, and preserve the
F2/F3 transmission and exception contracts. Report rejected/no write,
write started (delivery uncertain), and fully written locally (execution
unknown) independently of correlated execution success or failure. A refresh
can establish observed state only. Never retry an uncertain execution
automatically. Live mutation, dedicated test macro creation and any permitted
restoration require the separate owner authorization specified in AGENTS.md.

The owner subsequently accepted the Phase A findings and clarified that the
headless client must reproduce native GM execution context independently of
the human GM's GUI. The follow-up investigation below addresses that decision.

Pinned source references (all at the revision above):

- [MacroButton.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/macrobuttons/buttons/MacroButton.java), [MacroButtonProperties.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/MacroButtonProperties.java), [CommandPanel.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/commandpanel/CommandPanel.java), [MacroManager.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/macro/MacroManager.java), [ImpersonateMacro.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/macro/impl/ImpersonateMacro.java).
- [ServerCommandClientImpl.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java), [ServerMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java), [ClientMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java), [MapToolServer.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/MapToolServer.java).
- [MacroLinkFunction.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/MacroLinkFunction.java), [ExecFunction.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/ExecFunction.java), [MapToolLineParser.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapToolLineParser.java), [MacroLocation.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/macro/MacroLocation.java).
- [Zone.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Zone.java), [PlayerZoneListener.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/player/PlayerZoneListener.java), [LibraryToken.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/token/LibraryToken.java), [MapTool.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapTool.java).

## Native headless execution context investigation

Historical 7.2 source findings and alternatives leading to the [accepted native runtime decision](ARCHITECTURE.md#independent-native-java-runtime).

See the [Milestone 7.2b runtime and native interaction investigation](HEADLESS-RUNTIME-INVESTIGATION.md) for the follow-up findings and proposed proof of concept.

The owner accepted Phase A and approved investigation of native client-side
selection and execution context. The scope remains discovery and architecture.
The findings below use the pinned 1.18.9 source and the supplied application
JAR. Its hash matches provenance; three relevant embedded schemas match the
repository copies. Disassembly of 14 native classes corroborated the
selection, map, runtime and GUI dependencies. No MapTool client or macro was
launched for this investigation.

### Native selection and current map

`ZoneRenderer` constructs one `SelectionModel` for its `Zone`. The model
stores a `HashSet<GUID>` of current token IDs and a local history of previous
selections. It is a Java model class with no Swing component superclass.
The native programmatic methods are:

| Method | Behaviour |
| --- | --- |
| `replaceSelection(Collection<GUID>)` | Saves prior selection, clears it and adds selectable IDs. An empty collection clears the selection. |
| `addTokensToSelection(Collection<GUID>)` | Adds selectable tokens to the existing set. |
| `removeTokensFromSelection(Collection<GUID>)` | Removes the specified IDs. |
| `getSelectedTokenIds()` | Returns an unmodifiable view of the current set. The caller must account for removed tokens. |
| `undoSelection(Zone.Layer)` | Restores a prior eligible selection on the specified layer. |

The model permits multiple IDs, deduplicates them and validates existence on
its zone plus visibility or ownership. `AppUtil.playerOwns` allows the native
GM to own any token for selection purposes. The methods post a local
`SelectionChanged` event; they do not send a selection protocol frame. Local
listeners update panels and can notify HTML frames, so the complete event
contract still matters when adapting the client. `ZoneViewModel` resolves
the IDs to tokens that still exist. Selection is client-local and per map.
The schema's `ZoneDto.token_selection` enum describes PC/NPC/all/GM map
selection settings; `selected_tokens` in `SetFowMsg` and `StartTokenMoveMsg`
identifies participants in those operations. None is a generic set-selection
request.

`TokenSelectionFunctions` exposes trusted MTScript functions `selectTokens`
and `deselectTokens`. They operate on the executing client's current
renderer and call the same model methods. The native functions support a
single identifier, or a list/JSON array with explicit replacement or append
semantics. `deselectTokens()` clears the selection. Calling the model or
functions programmatically requires no mouse click. A model can be
instantiated independently of a renderer, but the deployed application uses
the renderer-owned instance, the native zone, the player/policy context and
the local event bus. A separate model alone would not be visible to the
unmodified interpreter functions.

The executing map is held in `MapToolFrame.currentRenderer`. `MapTool.setCampaign`
installs renderers for the campaign's native zones and chooses the initial map.
The trusted native `setCurrentMap` function resolves a map name or GUID via
`FunctionUtil.getZoneRenderer` and calls `setCurrentZoneRenderer`. That method
updates the current renderer, zone lifecycle events, assets and view state.
`PlayerZoneListener` publishes the map/loading status of this client, as
described in Phase A. Another client can observe the status; selecting or
switching a map in an independent executor remains separate from human GM
selection. Map changes can trigger local framework listeners.

### Selection, impersonation and macro invocation

Three pieces of native state are required. The map is the current renderer's
zone, the selection is the model's token set, and the current macro token is
the `MapToolVariableResolver`/temporary impersonation context. They are
distinct. `FindTokenFunctions.getSelected` and the JavaScript
`JSAPITokens.getSelectedTokens` resolve the renderer's selected-token list;
`currentToken()` uses the resolver's context token. A macro link with an
explicit token can establish a resolver context while leaving the receiver's
selection set as it was. This explains why an `ExecLinkMsg` alone cannot
reproduce the normal GUI workflow.

Native `MacroButton` construction associates its `MacroButtonProperties`
with a token ID and panel save location. `MacroButtonProperties.fromDto`
restores the serialized definition and flags, but the DTO has no owning
token ID field. The owner can be determined from the token's macro map or
the campaign/GM panel list. The native button methods can be called directly
with a token GUID or a collection of `Token` objects in the Java runtime.
For multiple selections, button invocation must preserve the native
`applyToTokens`/common-button/context rules instead of running the same
macro indiscriminately against every selected token. The native `/tmacro`
command also executes button objects from the current selection, but looks
them up by label, with the same ambiguity noted in Phase A.

A proposed programmatic operation should establish the executor's current
map and replace its native selection immediately before invocation, verify
that the resulting selections exactly match the requested IDs, resolve the
requested native macro object by its scoped index and definition identity,
and establish its explicit ownership and token context. The same executor
should then invoke the native entry point and process its output/events.
Map, selection and identity checks belong on that runtime's serialized
execution path. Separate peer messages for map selection, token selection
and execution have no shared precondition or completion acknowledgement.
In the existing C# session, `SelectToken` is the interaction target used for
discovery. It neither initializes the Java model nor establishes the native
selection of a remote executor.

### Native runtime reuse and graphical dependencies

`MapToolClient` already encapsulates the native Java connection, handshake,
campaign, authenticated player, server policy, roster and server command
implementation. It has a public remote-client constructor. This is useful
existing functionality, but the stock implementation registers
`ClientMessageHandler`; authentication completion, campaign installation and
disconnect handling also call `MapTool.getFrame()`. The `MapTool` facade
owns a static client, parser and frame. Its ordinary initialization creates
a personal server/client, libraries, assets and a `MapToolFrame`; `main`
initializes JavaFX, displays a splash, initializes the application and makes
the frame visible. No stock headless GM execution startup mode was found in
the pinned entry point or command-line options.

The native parser is Java code. `MapToolLineParser.runMacro` can be called
with a resolver, token, qualified source and argument string, and
`MacroButtonProperties.executeMacro` provides the native button operation.
Calling the parser in isolation is insufficient for the supported GM
workflow: many parser functions and JavaScript APIs depend on the singleton
client, its renderer, native token objects, server command implementation,
library/JS registration, event bus, asset handling and UI services. The
button route also uses the existing command panel, impersonation and chat
paths. `MapToolVariableResolver` defaults to prompting for undefined inputs;
native dialogs and framework form callbacks require further handling.

The JAR's `MapToolFrame` extends JIDE `DefaultDockableHolder`, which extends
`javax.swing.JFrame`. `ZoneRenderer` extends `JComponent` and initializes
rendering and drag-and-drop services. Even a hidden stock frame requires
graphical runtime resources. A true no-display Java runtime requires an
adaptation of the native context/UI boundaries. Merely loading the JAR in a
JVM or instantiating `MapToolClient` does not establish that environment.
The independent .NET 10 protocol library has no Java execution engine.
Its cache and DTOs cannot directly invoke those Java classes. The default
console now uses [a separate Java process](#persistent-native-adapter-ipc-72d).

### Smallest candidate approaches

These alternatives and the recommendation below predate the
[accepted process boundary](ARCHITECTURE.md#independent-native-java-runtime).

| Approach | Assessment |
| --- | --- |
| C# protocol session alone | Retains current discovery, targeting and observation capabilities. The native server has no interpreter and no generic remote selection operation. It requires access to a native executing runtime for macros. |
| Native cooperating GM client | Smallest experimental route to existing execution. A dedicated native client can use `setCurrentMap`, `selectTokens` and native macro calls under its own identity. A narrow coordinated entry point would need to establish context and validate the exact approved definition locally. The stock runtime has graphical dependencies, and native peer messages alone lack atomic context checks, exact button identity and acknowledgements. |
| Adapt the native Java client runtime for a headless execution context | Best fit for the approved long-term behaviour. Reuse `MapToolClient`, `SelectionModel`, native interpreter, framework loading and server commands. Extract or adapt the runtime's dependencies on current renderer, UI services and interaction callbacks as required. The amount of required adaptation and the interface with the existing C# session remain unverified. |

Recommendation: first investigate a minimal native runtime context adapter
using the existing Java client classes and the smallest cooperating entry
point necessary to prove native selection and invocation. Retain the C# wire
client for its existing operations. If a Java runtime must be integrated,
compare use within one application with a cooperating native client before
choosing a process boundary, transport or deployment model. A distinct native
GM connection is necessary for peer dispatch when the C# session has no local
interpreter. It is not established that the final product requires a second
executable or a separate session if a native execution runtime can be
adapted as the headless client's own authenticated connection. Avoid sharing
the human GM's runtime, because its map, selection, impersonation and GUI
services are independent of the headless client's authorized context.

Open questions include the minimum set of native services for initialization
without a display; exact button invocation after context preparation; preserving
native callbacks, framework and asset loading; handling dialogs and interactive
inputs; serialized execution with concurrent events; and correlated outcome
reporting where possible. An owner-approved harmless proof of concept should
connect as the headless GM, select a test token in its own native map context,
invoke a known macro, observe GM chat on other connected clients, and verify
the human GM's selection remained unchanged. Test-macro creation or modification
requires separate authorization. No execution implementation is approved at
this checkpoint.

Pinned source references:

- [SelectionModel.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/SelectionModel.java), [ZoneViewModel.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/ZoneViewModel.java), [ZoneRenderer.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/renderer/ZoneRenderer.java).
- [TokenSelectionFunctions.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/TokenSelectionFunctions.java), [FindTokenFunctions.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/FindTokenFunctions.java), [JSAPITokens.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/script/javascript/api/JSAPITokens.java), [MapFunctions.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/MapFunctions.java), [FunctionUtil.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/util/FunctionUtil.java).
- [MapTool.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapTool.java), [MapToolClient.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapToolClient.java), [MapToolFrame.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/MapToolFrame.java), [MapToolVariableResolver.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapToolVariableResolver.java), [ClientHandshake.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ClientHandshake.java).
- [MacroButton.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/macrobuttons/buttons/MacroButton.java), [MacroButtonProperties.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/MacroButtonProperties.java), [RunTokenMacroMacro.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/macro/impl/RunTokenMacroMacro.java), [HTMLFrameFactory.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/htmlframe/HTMLFrameFactory.java).

## Persistent session lifecycle

Explicit legacy C# mode. The protocol library exposes `MapToolSession.OpenPersistentSessionAsync`.
It authenticates once, receives the campaign snapshot and returns a
`PersistentMapToolSession` that owns the connection and its in-memory cache.
The existing watch and reconciliation diagnostic use this same session and
receive loop. One-shot inspection and mutation commands remain available.

- `GetCampaignSnapshot()` returns a detached, complete protobuf copy of the
  working cache, serialized with incoming cache updates. Existing incremental
  coverage limitations apply, and the working cache can differ from server state.
  Previously obtained copies represent historical observations.
- Persistent mutation results contain detached campaign observations captured
  under the session lock when the corresponding authoritative map response
  is reconciled. Verification fields and result state describe that same
  observation, including a no-op or declined proposal's initial observation
  and an initiative concurrency rejection's pre-send observation. Later
  events and session termination do not change these results. Current-state
  queries still require an active session; a historical result does not
  establish current connection status or server state.
- `RefreshMapAsync(mapId)` validates the cached map ID, requests a native
  map refresh and returns the existing field-level comparison after replacing
  the cached map. A second outstanding request is rejected.
- `Completion` reports normal shutdown or the terminal connection/protocol
  failure after socket cleanup. `IsActive` indicates whether operations can
  be accepted. Cancellation of the opening token also stops the active session.
- `DisposeAsync()` requests shutdown, waits for cleanup and is safe to repeat.
  Observe `Completion` for unexpected failures. New snapshot and refresh
  requests fail once cancellation or disconnection has been detected.
- Operation cancellation is distinguished from a refresh or verification
  deadline. A caller-cancelled outstanding refresh ends the session, preserving
  the caller token in the operation failure. Cancellation before queuing a
  request can leave the session active. Session shutdown invalidates the cache.

One loop coordinates reads, heartbeat writes and map requests. When incoming
frames and a queued operation are both ready, it alternates between them,
with heartbeat priority and cancellation and active refresh deadline checks.
Cache events remain in arrival order. An already decoded message preceding a
refresh request is processed as an event, including a same-map replacement.
Incoming events continue while awaiting a refresh response. There is no native
response correlation ID or synchronization barrier. Refresh timeout, target
removal during refresh, or connection failure ends the session to avoid reusing an
ambiguous response. No automatic reconnection or durable cache is provided.
Optional diagnostic and observation callbacks run synchronously on the session
loop and can begin before the opening method returns. They should return
promptly and avoid synchronously waiting for session operations. The scheduling
guarantee is measured in loop turns; decoding, cache reconciliation, writes and
synchronous callbacks must complete before another turn can run. The legacy
watch initialization callback receives its existing cache reference for
diagnostic compatibility; retained references after shutdown describe historical state.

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

## Map reconciliation

The diagnostic sends one native GetZoneMsg per request, accepts the first
matching PutZoneMsg eligible to be its response and compares the cached zone
immediately before applying that response through the existing cache replacement
mechanism. Unrelated zones and intervening events are processed normally. Repeated comparisons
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
documented in [authoritative token inspection](#authoritative-token-inspection).

## Token mutations

Legacy C# movement uses `setXY` and verifies the requested coordinates on
a fresh map read. MapTool 1.18.9's `Token.updateProperty` calls `setX` and
`setY`, which record the previous coordinates. The old `lastPath` remains
in place, so Revert Last Move may still point to a different origin.

The client provides a game-system-agnostic operation for setting one raw string
property on an existing token. It sends MapTool 1.18.9's native
`UpdateTokenPropertyMsg` with `setProperty`, then requests a targeted map
refresh and reports success only when the returned token contains the exact
requested value. Other token properties are preserved. The owner must confirm
the displayed current and requested raw values before the command is sent; an
absent property is shown as `<absent>`, while an empty string is shown as `<>`.

MapTool matches property names case-insensitively and replaces the stored key
spelling with the spelling supplied by `setProperty`. The client uses the same
case-insensitive matching for proposals, no-op checks, confirmation rechecks
and authoritative verification; values remain uninterpreted strings.

Property values can contain spaces. Omit the value to set an empty string.
Token changes use native setXY and setProperty commands. The session refreshes
the map before proposing a change, skips an already satisfied request, and
rechecks the target after confirmation. It verifies the result against
authoritative map responses and reconciles the cache. Concurrent refreshes,
mutations and chat requests are rejected during an outstanding operation.
Heartbeats and incoming events share the connection and receive loop. An
interrupted write or verification may leave the outcome uncertain. Reconcile
before retrying. Native refreshes have no correlation ID or atomic compare-and-set.

Reusable token mutation operations on `PersistentMapToolSession` are `MoveTokenAsync` and `SetTokenPropertyAsync`.

### Offline native movement proof (MVP 2D)

The [movement operation](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeTokenMovement.java)
requires a known vanilla synthetic fixture, one writer and a GM. It handles
one aligned, snapped, single-cell token on a fog-free square grid. It runs
the [native A* worker](NATIVE-PATHFINDING.md#persistent-gm-observer) after
the first map refresh and again after approval. The second raw map must
equal the first, so even an unrelated change can invalidate the proposal.
The target must survive native model conversion without field loss.
The proof limits inputs to 128 map tokens, a 16 MiB map, a 1 MiB token
and a complete route of at most 256 cells including both endpoints.

As in `AbstractZoneWalker.getPath` and `ZoneRenderer.commitMoveSelectionSet`,
the [builder](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeMoveToken.java)
records the ordered cells, the start and end waypoints and the previous
pixel coordinates. It changes only the position and movement history on
the fresh token. The fixture captures a full `PutTokenMsg` in memory.
Verification compares the complete token on fresh reads. The server
normally excludes the sender from the token broadcast.

An actual full replacement can overwrite concurrent edits or recreate a
deleted token. MapTool has no atomic revision check. The
[approval coordinator](ARCHITECTURE.md#offline-native-mutation-safety-foundation-mvp-2b)
freezes on uncertain delivery without resending or restoring. This proof
does not run movement hooks, expose fog, enforce game rules or establish
server persistence.

## Initiative operations

### Shared verification and concurrency limits

The client obtains authoritative initiative state before presenting a proposal and again after approval. It aborts without transmitting if it observes an intervening change, then verifies the complete proposed list by authoritative map refresh and reconciles the cache after sending. Full-list updates (`UpdateInitiativeMsg`) replace the initiative list. Indexed updates (`UpdateTokenInitiativeMsg`) target occurrences, and multiple indexed writes can be partially applied. The native protocol has no revision or compare-and-swap field, so concurrent changes after the final pre-send refresh can still race with either update type. Direct updates bypass the local UI initiative paths and do not invoke `onInitiativeChangeRequest` or `onInitiativeChange`; operation-specific consequences are detailed below. No atomic concurrency protection is claimed.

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

The [shared verification and concurrency limits](#shared-verification-and-concurrency-limits) apply to advancement.

#### Offline native advancement proof (MVP 2C)

The [Java operation](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeInitiativeAdvance.java)
uses the pinned rules above on a detached native list. The test harness
must explicitly identify a vanilla synthetic fixture. Passive registration
cannot establish the absence of veto or change hooks. A direct full-list
update bypasses those hooks and the desktop notice.

The [approval coordinator](ARCHITECTURE.md#offline-native-mutation-safety-foundation-mvp-2b)
checks the GM session and campaign policy, including the Initiative panel
disable flag. Each read checks map identity and token membership. A fresh
list must match the approved baseline exactly before capture. Duplicate
initiative occurrences are valid. Duplicate map token IDs and unknown
initiative fields that the pinned model would discard prevent advancement.

The [offline tests](../src/MapTool.Headless.Java/README.md#offline-native-initiative-advancement-mvp-2c)
capture the same message shape as `ServerCommandClientImpl.updateInitiative(list, null)`.
They check the entire list after simulated delivery. Server persistence and
connected framework behavior remain unverified. The existing C# command
above remains available in explicit legacy mode.

For preservation checks, compare wire snapshots separately from native
objects. In the pinned [Token conversion](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java#L3063-L3065),
missing `notes`, `gm_notes` and `gm_name` become empty strings. `Token.toDto()`
then emits those fields. This difference already exists on the first
read, before any initiative update.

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

Add/remove use full-list `UpdateInitiativeMsg` updates and follow the shared verification and concurrency limits. Direct list updates bypass the local UI add/remove path.

### Initiative value editing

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

It sends one native indexed message per matching entry. A disconnect during a duplicate update may leave only some occurrences changed; the shared verification and concurrency limits apply.

The owner also reports from prior MapTool usage that fractional initiative
values are supported, including two decimal places such as `x.11`. The pinned
source confirms initiative values are stored as strings and the sorting
comparator attempts to parse numeric strings as doubles.

### Sort initiative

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

Sorting uses full-list `UpdateInitiativeMsg` and follows the shared verification and concurrency limits.

The behavior is based on the pinned [`InitiativeList.sort(boolean)` source](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java).

### Move an initiative entry

At the first or last entry boundary, the requested move is a no-op and sends no update. MapTool 1.18.9's native Move Up/Move Down operations swap
the selected occurrence with its adjacent entry. Moving the active occurrence
selects the entry it crossed; moving another occurrence preserves the active
entry, adjusting its index if necessary. The round, values, holding flags,
entry count and other list metadata are retained. The operation accepts no
arbitrary destination index and never sorts automatically.

Reordering uses full-list `UpdateInitiativeMsg` and follows the shared verification and concurrency limits. Behavior follows the
pinned [`InitiativeList.moveToken(int, int)` source](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java).

### Set initiative holding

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

The shared verification and concurrency limits apply to holding. A concurrent reorder involving duplicate occurrences can make the same token ID at the target index refer to a different occurrence. Direct protocol messages also bypass the native UI action's permission-based enablement; explicit console confirmation remains required. This operation does not add server-side authorization behavior.

### Mutation verification, cancellation and uncertain outcomes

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

### Persistent initiative operations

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

The same native limitations documented for the standalone initiative operations above
apply, including framework callback bypasses, possible partial application
of multiple indexed updates, and lack of atomic compare-and-set or refresh
correlation. Persistent token and initiative mutations track native mutation
frames through serialization, compression and frame-size validation to the
transport's write-start notification. Failures before the first write starts
are definite pre-transmission failures. A queued operation that fails before
writing raises `MutationTransmissionFailedException` (ordinary cancellation
may propagate directly). Once a write starts, exceptions preventing
authoritative verification raise `TokenMutationUncertainException` or
`PersistentInitiativeUncertainException` with the original failure retained
in the exception chain. Caller cancellation before the first mutation write
propagates as cancellation. After possible transmission, the uncertainty
exception retains cancellation or timeout as its cause. Cancellation while
awaiting authoritative verification cannot establish a confirmed result.
A previously captured verified result retains the existing result contract,
as does the token verification path that returns its last unconfirmed
authoritative observation when its polling deadline expires.

`CompletedWrites` counts fully written local mutation frames, `PlannedWrites`
describes the total planned frames, and `WriteInProgress` indicates uncertain
delivery of an additional frame. A partial sequence may have completed local
writes even when no further frame started. Completion of every local write
does not establish server acknowledgement or application. Authoritative
verification remains required. Refresh frames and chat do not count as
mutation writes. Protocol processing failures terminate the session and make
its cache inaccessible. Reconcile before retrying uncertain outcomes. Concurrent
mutations, chat and explicit refreshes are rejected while an operation is
outstanding. The one-shot commands remain available.

## Chat delivery and confidentiality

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

`PersistentMapToolSession.SendChatAsync` uses native channel 2 (GM),
the authenticated username, no target or transform history, and HTML-escaped
text. Completion indicates local transmission. The server forwards the supplied
message to other clients, excluding the origin. Native GUI clients filter GM
messages locally. This channel is unsuitable for confidential information.
The server forwards the supplied sender field, so the session supplies its own
authenticated username. There is no delivery acknowledgement. The owner
observed one channel-2 test in Milestone 6.4b.4 in the GM GUI and confirmed
its absence in an independent player GUI. This is a visibility observation
under the tested conditions. See [validation history](../CHANGELOG.md#milestone-64b4--cancellation-and-interactive-console-lifecycle).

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


## Persistent native adapter IPC (7.2d)

`Program.cs` dispatches to `NativeConsole` by default. A first argument of
`--mcp` selects the MCP observer, read-only by default. Explicitly scoped
mutation mode is described below. A first argument of
`--legacy-protocol` selects the independent C# client. Both native modes
reuse `NativeAdapterProcess`, which correlates requests, delivers asynchronous
events in order and bounds child shutdown. `NativeAdapter` owns the native
session and model; `StageOne` provides shared initialization and the historical
bounded observation entry point. `NativeEvents` serializes incoming model
changes with queries on the EDT. `NativeSelection` maintains independent
per-map native selection.

The internal local transport is UTF-8 newline-delimited JSON over the child
process streams. C# creates a unique ID per request and matches responses
using that ID, independently of unsolicited events. Writes are serialized.
Every request includes a nonblank string `id`, a string `operation` and a
`parameters` object (use `{}` for operations without arguments).
Java dispatches requests on the native event dispatch thread (EDT). Each complete outbound message
is serialized under a common writer lock. Diagnostics use standard error.

Example request:
```json
{"id":"request-001","operation":"get_status","parameters":{}}
```

Example successful response:
```json
{"id":"request-001","success":true,"result":{"connected":true,"role":"GM","state":"Connected","windows":0,"synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready"}}
```

Example error:
```json
{"id":"request-002","success":false,"error":{"code":"invalid_request","message":"Invalid or unsupported request"}}
```

Example asynchronous event:
```json
{"event":"heartbeat","version":1,"data":{"queued":true}}
```

The native IPC dispatch index includes the MVP 1A observer, MVP 1B creature
inspection, MVP 1C encounter activity, MVP 1D spatial queries and MVP 1E
focused activity and chat queries.

| Request | IPC parameters |
| --- | --- |
| `get_status`, `get_runtime_info`, `get_campaign_info`, `list_maps` | none |
| `get_observer_status` | none |
| `get_encounter` | mapId |
| `get_recent_activity` | mapId, optional after, limit, types, tokenId, propertyChangesOnly, properties |
| `get_recent_chat` | optional after, limit, channels, source |
| `list_tokens`, `get_initiative` | mapId |
| `get_token` | mapId, tokenId |
| `get_token_details` | mapId, tokenId, optional properties array |
| `get_map_geometry` | mapId |
| `get_token_footprint` | mapId, tokenId |
| `get_distance` | mapId, from, to, optional metric |
| `find_tokens_in_area` | mapId, origin and radius with optional metric, or rectangle, optional layer, visible, limit, includeDetails |
| `check_movement_segment` | mapId, from, to, optional mode |
| `get_vision_context` | mapId, optional tokenId, optional point |
| `list_token_macros` | mapId, tokenId |
| `inspect_token_macro` | mapId, tokenId, index, id, optional includeSource |
| `get_current_map`, `get_selected_tokens`, `clear_selection` | none |
| `set_current_map` | mapId |
| `select_tokens` | mapId, tokenIds array |
| `list_macros` | scope |
| `inspect_macro` | category, index, id, mapId/tokenId only for token or library |
| `list_add_on_libraries` | none |
| `get_add_on_archive`, `cancel_add_on_archive` | namespace, assetKey |
| `inspect_add_on_script` | namespace, assetKey, path |
| `shutdown` | none |

The original [MVP 1A MCP observer](../README.md#read-only-mcp-observer-mvp-1a)
introduced three tools. Its `get_status` uses the internal `get_observer_status` query
to capture connection health and campaign identity together. Java returns
a null campaign during reconciliation or transport loss. The other two tools
use `list_maps` and `get_encounter`. Both reject reads during reconciliation.
[MVP 1B creature inspection](../README.md#creature-inspection-mvp-1b) adds
`list_tokens`, `get_token`, `list_token_macros` and `inspect_token_macro`.
The MCP `get_token` calls the internal `get_token_details` query. The existing
console `get_token` continues to call IPC `get_token` for all stored properties.
The MCP token summaries and details expose native `tokenType` as `PC`, `NPC`
or JSON null when missing or unsupported. The Java adapter reads the pinned
native stored token type without calling the getter that normalizes malformed
values. C# validates the classification and returns null for absent or
unrecognized values, including older adapter responses. The field is additive.
MVP 1C exposes `get_recent_activity` and adds `activityCursor` to the
encounter result.
MVP 1D exposes the [spatial queries](#native-spatial-queries-ipc-mvp-1d)
with compact native response projections.
MVP 1E adds property comparisons and filters to the existing activity query
and exposes [recent chat](#native-recent-chat-ipc-mvp-1e) with a separate cursor.
MVP 1F adds [standard MCP discovery metadata and static guides](#mcp-tool-and-guide-discovery-mvp-1f)
in C#, outside the native IPC dispatch interface.
MCP consumers receive tool results, never the unsolicited native event stream.

`NativeAdapter.encounter` looks up the exact map ID and reads the initiative
list and participant names in one EDT operation. `current` is the zero-based
entry index, or `-1` when no participant is active. Multiple entries may
share a token ID. A missing map is an invalid request. An unresolved token
or invalid current index makes the encounter unavailable. This is a view of
the synchronized local model at query time. It carries no server revision
or guarantee of consistency across separate calls.

Map and token results contain identifiers and basic metadata. The console
renders results and events as JSON, with commands detailed in the
[native launcher README](../src/MapTool.Headless.Java/README.md#persistent-c-console-72e).
The table contains inspection and client-local context operations. The private
mutation control requests described below require a separate launch scope.
General runtime initialization, macro execution and peer execution remain
outside this interface. Java owns the native model. C# retains the evidence
needed for responses and any pending approvals. Unexpected process exit
or malformed output fails pending requests. Cancelling a read stops waiting
for its result, although the submitted operation may still complete. A possible
mutation dispatch requires independent verification as described below. Shutdown
acknowledgement precedes native close and the disconnected event. C# checks
process exit status and bounds shutdown duration.

Status distinguishes connected transport, reconciliation, infrastructure
`passiveRuntimeReady`, `gameDataStatus` and the ordinary adapter's fixed
`executionReady: false`. A connected GM session can still have unavailable
game data or pending reconciliation. The execution field describes
authorization for controlled execution in the internal synthetic
coordinator. For RuntimeOwner application sessions, Java's
`ApplicationReady` state governs command admission alongside controller
permissions and command availability.

Version-1 asynchronous events from the dispatcher are:

| Group | Events |
| --- | --- |
| Startup and termination | connection_established, campaign_initialized, ready, connection_lost, runtime_error, disconnected, heartbeat |
| Campaign and maps | campaign_changed, map_added, map_removed, map_updated, map_view_requested, map_sync_pending, map_reconciled |
| Tokens and initiative | token_added, token_removed, token_moved, token_updated, initiative_updated |
| Roster/chat | player_connected, player_disconnected, player_status_changed, chat (ordinary native console only) |
| Local context | selection_changed |
| Library resources | add_on_libraries_changed, add_on_archive_changed |
| Runtime observations | game_data_status, presentation |
| Mutation authorization | mutation_session_invalidated (private, on permanent scope loss) |

Presentation observations outside a controlled callback scope use the
`presentation` event. Controlled observations are retained with their
initialization in memory for fixture verification. Native source provenance
and limitations remain in the runtime investigation. Chat uses the confirmed
MessageMsg/TextMessageDto contract and EDT dispatch.

## Native mutation IPC (MVP 2F readiness)

The [scoped mode](ARCHITECTURE.md#scoped-native-mutation-control-mvp-2f-readiness)
adds `advance_initiative` and `move_token` to the MCP catalogue only when
the owner explicitly launches an attested vanilla, single-writer campaign
and map. Each call accepts `mapId` and optional `previewOnly` (default
`true`). Movement also requires `tokenId` and `to: {cellX, cellY}` in
square-grid cells, with both coordinates in -2048 through 2048. Native IDs
must be 32-character uppercase hexadecimal strings. Preview completes a fresh
read and proposal, then cancels that proposal without dispatch. Execution
requires a new proposal and independent human approval in the local Windows
dialog. The result projects `outcome`, `reason`, `operation`, `mapId`,
`target`, `activityCursorReset` and a bounded `summary` when available.
Outcomes are `preview`, `unsent`, `verified` and `uncertain`. The movement
summary contains before/after native position and cell coordinates, step count,
route SHA-256 and bounded endpoint cell samples. Initiative summary contains
before/after round, occurrence index and token ID, and entry count.

The C# host and Java child use the following private requests over their
existing line-delimited JSON channel. The C# launch implementation supplies
`--mutation-control CAMPAIGNID:MAPID` to the child alongside MCP observer mode.
The child rejects a scoped launch outside that mode or the literal
`127.0.0.1` host. It does not enable mutation control from environment
or inherited vanilla-scope JVM properties.

| Private request | Parameters |
| --- | --- |
| `prepare_mutation` | requestKey, operation, mapId, plus tokenId and to (x, y cell coordinates) for movement |
| `approve_mutation` | requestKey, id, sessionId |
| `cancel_mutation` | requestKey |

`requestKey` is a unique C# request UUID. Proposal IDs and session IDs are
Java-generated UUIDs. All use canonical lowercase hyphenated form. The
proposal response carries `id`, `sessionId`, `operation`, `target`,
`expected`, `proposed`, `expiresAtEpochMillis`, `activityCursorReset`
and a `scope` object with campaign and map IDs, campaign generation, GM
name, server policy, the Initiative panel, owner permission and movement-lock
flags, and policy epoch. The full before/after protobuf records (`expected`
and `proposed`) and server policy are base64 encoded. Movement includes a
`grid` object with size and offsets. These records remain in the private
child/host exchange. C# independently validates the native DTO change and
projects the human prompt and the compact MCP result. An approval request
references only the exact proposal retained in Java. The interface excludes
caller-supplied grants and replacement protobuf data.

`NativeMutationIpc` validates the explicit campaign/map scope, unchanged
native campaign generation and GM roster, known policy, absence of add-on
changes, library tokens and macro buttons, and disabled target-map fog.
It accepts only the local GM and at most one hosting GM. The original
handshake must explicitly include the empty add-on list. The pinned
[ServerHandshake](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerHandshake.java)
provides that field through the library manager. The owner attestation
remains necessary for absence of hidden callbacks and other writers.
The catalogue guard rejects campaigns exceeding 128 maps and 4,096 tokens
across them. Native collection getters can allocate before these bounds
apply. Mutation snapshots are limited to 16 MiB per map and initiative
lists to 1,024 entries and 1 MiB. Movement also retains the
[2D operation bounds](#offline-native-movement-proof-mvp-2d).

Java uses `NativeMutation` and the established map-replacement barrier.
Each authoritative read is bounded to five seconds and the planning
deadline is six seconds, including the movement worker's five-second
search window. Grants expire after two minutes. The second read and
planning pass may not extend the approval. On dispatch, Java sends one
`UpdateInitiativeMsg` or `PutTokenMsg` using the pinned native connection.
It does not perform the initiating desktop's local model update. Native
verification compares the exact approved complete initiative list or token
against authoritative reads. The Java verification window is ten seconds,
with a 200 ms interval between reads while only the old baseline persists.
C# allows 25 seconds for preparation and 30 seconds for the post-handoff
disposition. No write retry or automated restoration is authorized.

Private terminal responses carry `id` (null if preparation did not produce
a proposal), `sessionId`, uppercase `outcome` and `reason`, and
`activityCursorReset`. Possible outcomes are `UNSENT`, `VERIFIED`
and `UNCERTAIN`. Cancellation is bound to its request key and prevents
dispatch when possible. For a potentially sent operation, cancellation
preserves the independent verification task and its terminal result.
A cancelled map read retains the uncorrelated `GetZone` slot until drained.
During this interval a new preparation receives a temporary unsent refresh
failure. The bounded drain may terminate the native session if its response
does not arrive. A cursor reset observed before result completion is
reported. A late authoritative map replacement can still invalidate the
cursor after a terminal unsent result. Subsequent activity reads expose
that scope change.

The native protocol supplies no request identifier for `GetZone`, revision
check, or atomic compare-and-swap. A read can overtake the queued server
write. An unsolicited same-map replacement can be ambiguous. The initiating
client cannot prove native application from its send or a heartbeat.
Movement's full-token replacement can overwrite concurrent edits or recreate
a deleted token. Advancing initiative bypasses native veto and commit hooks.
Moving a token bypasses movement hooks and fog exposure. Framework-dependent
operations and game-rule adjudication remain outside the supported scope.
Uncertain verification freezes further mutation requests. The owner needs
independent settled authoritative evidence before deciding how to recover.
The isolated supervised fixture uses a restricted loopback transport,
fixture-specific operation allowlist, host observations and a fresh join
for validation.

The [2H gameplay fixture](NATIVE-MUTATION-ASSESSMENT.md#isolated-mcp-gameplay-and-datastore-validation)
adds a private `gameplay` object with `phase`, `handler`, ordered `effects`
and `expectedVeto` to the proposal. The test driver checks these fields
before approval and requires matching evidence on a verified result.
`VERIFIED` with reason `VETO_HELD` confirms the interrupted move and its
retained effect. MCP reports `veto_held` as an error. Next stays blocked
until a separately approved reset and a fresh move to the first crossing
both verify. Production sessions reject this evidence and expose no
callback approval mode.

## MCP tool and guide discovery (MVP 1F)

`NativeMcpServer` uses the MCP SDK over stdio. Its `ServerInstructions` provide
concise guidance on trusted GM access, readiness, native IDs, untrusted campaign
content and the discovery interface. MVP 1F introduced 15 read-only tools.
The movement preview extends the default SDK `tools/list` catalogue to 16 tools, each
with a stable name, descriptive title, short description,
input schema and read-only/idempotent annotations. Title groups are Session,
Tokens, Spatial and History. Invocations continue to use the stable names.
The three connection tools extended the default catalogue to 19 tools.
Reachable-cell enumeration brought the total to 20 tools.
[Native macro and function discovery](NATIVE-MACRO-DISCOVERY.md) adds four
read-only tools to the default catalogue.
`connect_maptool`, `disconnect_maptool` and `reconnect_maptool` take empty
arguments and operate on the configured native connection. Their results use
the `get_status` schema, which retains native fields and adds `adapterRunning`,
`connectionReady`, `lastCleanup` and `lastFailure`. The latter two contain
sanitized outcome codes or null. The `runtime` object also contains the embedded
`version`, `buildCommit`, `buildConfiguration`, `buildTimestampUtc`, and the
running C# `hostProcessId` and `hostSessionId`. It remains present when
disconnected; missing build metadata is null. The host identity is retained
across adapter replacements.

Startup remains lazy for the first valid
campaign request, but subsequent connection attempts are explicit. Poll status
through `Connecting` and `Synchronizing`. `connectionReady` requires a GM,
settled campaign and passive runtime, with ready game data or a missing optional
datastore. `Disconnecting` and `Reconnecting` indicate an ongoing retirement;
`Faulted` blocks replacement when cleanup cannot be verified. A successful
native disconnect leaves the C# MCP host available. Host closure also retires
the current adapter. Connection and campaign mutation authority are separate.
The explicitly scoped 2F mode adds two individually approved mutation tools
and a static mutation guide to this catalogue (22 tools total).

`NativeMcpDiscovery` serves four static resource entries through the standard
SDK `resources/list` and `resources/read` handlers. Each entry has name, title,
description, exact URI and `text/markdown` MIME type. They are
`maptool://guide/session`, `maptool://guide/spatial`, `maptool://guide/activity`
and `maptool://guide/chat`. Reading returns a single text resource with unchanged
URI and MIME type. For example, send `resources/read` with parameters
`{"uri":"maptool://guide/session"}`. Unknown or altered URI strings return the
MCP `InvalidParams` error. URI lookup uses exact string equality without
normalization or external resolution.

Initialization, tool listing, and resource listing and reading all remain local to
the C# process. They require neither Java nor campaign or credential access. The
first valid native data tool call triggers the lazy Java startup, and subsequent
calls share that session. Discovery and optional static guides remain available
before startup and after native failure. These guides are authored examples and
operation limitations, independent of campaign content. No dynamic registry,
resource subscription or procedural skill infrastructure is supplied. The owner
accepted MVP 1F after live GM client verification.

## Native campaign event synchronization (7.2e)

Verified against the pinned upstream revision
`0016acbddd8958a588caa0c8faaee862420251e9`, the vendored protobuf schemas
and the matching application JAR. The original native
[ClientMessageHandler](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java)
enqueues campaign/model updates on the EDT. The headless receiver dispatches
each decoded message once to the same EDT used by queries. The headless
adapter invokes the underlying native model methods and omits GUI effects.
See the [investigation](HEADLESS-RUNTIME-INVESTIGATION.md#milestone-72e--native-campaign-event-synchronization)
for message semantics and source references.

IPC event names remain version 1. Existing `campaign_changed`, `chat`,
`heartbeat`, `ready`, and `disconnected` are preserved. New map notifications
(`map_added`, `map_removed`, `map_updated`, `map_view_requested`,
`map_sync_pending`, `map_reconciled`) contain mapId. Token notifications
(`token_added`, `token_removed`, `token_moved`, `token_updated`) contain
mapId and tokenId. `initiative_updated` identifies the map. Roster
notifications contain player name and role; `player_status_changed` also
identifies the player's map and loaded status. `connection_lost` reports
transport loss. Notifications describe an applied event, and a later query may
observe subsequent events. Audit and mutation confirmation require separate evidence.

Map and token summaries include basic map settings, token visibility and
layer. The focused `get_token` operation accepts mapId and tokenId and returns
token coordinates, name, visibility, layer and raw stored properties.
`get_initiative` accepts mapId and returns round, current index and ordered
entries. `get_status.synchronizing` is true while reconciliation is pending.
Campaign-dependent queries then return `state_unavailable`. Native message
data and IPC query results can contain GM-only campaign information.

MVP 1B `list_tokens` and the three token-specific inspection queries require
an active GM session. `NativeAdapter` checks exact map and token IDs against
the synchronized model on the EDT and rejects unavailable state. Token-specific
responses include campaignId, mapId and tokenId. The MCP projection exposes
only the documented response fields.

`get_token_details` returns basic token metadata, sorted `propertyNames`,
`properties` for up to 32 distinct requested names, and `missingProperties`
for requested names absent from storage. The pinned native model
[`Token`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java)
provides `getPropertyNamesRaw()` and `getProperty(name)`. Although the native
property map is case-insensitive, this query matches exact stored spellings,
then uses string conversion as in `Token.toDto()` (null becomes the empty
string). It neither resolves token-type defaults nor evaluates expressions.
With no names requested, `properties` is empty. Stored property values are
untrusted campaign data and may contain expressions or sensitive GM text.

The native GetZone request produces a PutZone response containing the entire
map. A missing token update or unresolvable indexed initiative update triggers
one native GetZone for the affected map. The matching PutZone replaces the
native map and clears the pending condition. Requests are uncorrelated at the
native protocol level, so any same-map PutZone is authoritative replacement
evidence. Concurrent removal, campaign replacement, multiple different maps
needing refresh or a 15-second timeout invalidates the session. Subsequent
native events continue to be processed in receive order. No revision,
sequence or compare-and-swap protection exists. TCP provides ordered
transport, but silent upstream application omissions and duplicate toggle
operations cannot be detected from message bytes alone. An unexpected unknown map,
invalid message or unsupported state-changing event remains terminal.
Native no-op cases such as a late grid update during map removal are preserved.
A new adapter session obtains a full campaign snapshot. There is no automatic
reconnection or second cache alongside the Java native campaign model.

## Native encounter activity IPC (MVP 1C)

`NativeActivity` records compact observations on the native EDT, after
`NativeEvents` applies supported token and initiative notifications to the
synchronized campaign model. Its per-map ring retains up to 128 observations.
The initial campaign/map snapshot generates no synthetic activity. A missing
token or ambiguous indexed initiative notification that requires reconciliation
is handled by the existing map refresh mechanism.

The `get_recent_activity` IPC request accepts an exact `mapId`, optional
opaque cursor `after` (at most 200 characters) and integer `limit` (1–50,
default 25). The active GM transport and synchronized map are prerequisites
for this query. `get_encounter.activityCursor` is the map's history tip,
captured on the same EDT operation as its initiative snapshot.
MVP 1E extends the query with optional filters, all combined by conjunction.

- `types` contains 1–5 distinct exact event types from the table below.
- `tokenId` matches exactly the event token ID or previous initiative token ID.
  A token can match even after removal.
- `propertyChangesOnly: true` returns token updates or moves with
  `propertyComparison` equal to `changed` or `incomplete`.
- `properties` contains 1–16 distinct nonblank exact stored property names,
  each up to 256 UTF-16 code units. It selects requested value detail and leaves
  event filtering and the reported changed names unchanged.

The response includes `campaignId`, `mapId`, `nextCursor`, `hasMore`, `gap`,
`gapReason` and an `events` array in observation sequence order. Without a
cursor, the latest matching page is selected. With a current-scope cursor,
matching results start after it, or at the oldest retained event if it expired.
When more matches remain, the next cursor is the last returned sequence.
Otherwise it advances to the current history tip, even for an empty page or
one followed by nonmatching events. `hasMore` concerns the same filter set.
Reads never consume observations. Maintain independent cursors for different
filter sets and keep filters stable while paging. A malformed or future
current-scope cursor is an invalid request.

| `gapReason` | Meaning |
| --- | --- |
| `none` | Requested observations are available up to the returned page. |
| `initial_truncated` | The initial latest-page read omits earlier matching observations or earlier history has already been evicted. |
| `history_expired` | Some observations after the supplied cursor have been evicted. |
| `cursor_reset` | Cursor scope differs from the current map history. The result is empty, `hasMore` is false and `nextCursor` is the new tip. |

`gap` is true for every reason except `none`. On a gap, reconcile using a
fresh encounter and relevant token queries. Campaign replacement, map
replacement/removal (including reconciliation), or a new adapter process
invalidate the corresponding history scope. The cursor is local to that
scope; it carries no native server revision or cross-session ordering.

Every observation includes `sequence` (increasing within its history),
`observedAt` (local UTC observation timestamp) and `type`.

| Type | Additional fields |
| --- | --- |
| `token_added`, `token_removed` | tokenId, name, x, y |
| `token_updated` | tokenId, name, x, y, propertyComparison, changedProperties, optional propertyChanges |
| `token_moved` | tokenId, name, x, y, fromX, fromY, propertyComparison, changedProperties, optional propertyChanges |
| `initiative_updated` | previousRound, previousCurrent, round, current, turnChanged, optional previousTokenId, tokenId and name |

Token additions and updates use the applied token's position. Removal uses
the previous position; movement includes its previous coordinates.
`turnChanged` compares round, current index and current token ID before and
after applying the initiative notification. An initiative reorder can change
the index while the active token stays the same, so `turnChanged` also covers
such reorders. Initiative token IDs and name
are included when available. Token names are capped at 256 Unicode code points.
The C# MCP projection bounds the page and exposes only documented event
fields. Results include hidden GM token information and untrusted names.

These observations cover the native put/edit/remove token, token property
update, initiative list and indexed initiative updates handled by `NativeEvents`.
`NativePropertyChanges` compares the stored properties of replaced tokens and
captures native `setProperty`/`resetProperty` transitions around in-place updates.
Other supported in-place setters record `unchanged` for raw stored properties.
No comparison is made for token additions, removals or initiative observations.

In the pinned [TokenDto schema](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/proto/data_transfer_objects.proto#L361),
properties are a string map without a declared per-value length limit.
[`Token.toDto`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java#L3220)
encodes stored null as an empty string, which
[`Token.fromDto`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java#L3081)
restores as null. A missing key stays absent. The native
[token editor](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/token/dialog/edit/EditTokenDialog.java#L2217-L2225)
applies every configured field and can store null for defaults. An editor save
can therefore produce several genuine absent-to-null changes alongside one edit.

`propertyComparison` is `changed` when stored differences were established,
`unchanged` when none were established with a complete comparison, or `incomplete`
when comparison or retained changed names cannot be completed within supported
types and limits. `changedProperties` lists observed exact stored names in ordinal
order, including spelling changes as removal and addition. It can be empty
when the comparison is incomplete. An optional `propertyChanges` array contains
only requested changed names. Each entry has `name`, `previous` and `current`.
Each side has `state` of `absent`, `null`, `value` (with raw string `value`), or
`omitted` (known side whose content exceeded retention limits or could not be
represented). A known change can have omitted value detail even when the comparison
is complete. Campaign defaults and expressions are never evaluated.

The property comparison caps each native key set at 512 entries and names at
256 UTF-16 code units. Distinct equal-length strings are compared exactly within
a shared allowance of 2,097,152 UTF-16 code units per observation. Actual
comparison lengths for ordinary strings (up to 4,096 code units each) are
reserved before large comparisons. Reference equality and different lengths
require no character comparison. If the remaining work cannot cover a pair,
its comparison is incomplete and other known differences remain reportable.
History retains at most 32 changed names,
512 code units per value and 4,096 code units total across retained names and
values per observation. The native raw key-set accessor copies the complete set
before these caps can be applied. The caps therefore provide no guarantee on
total native allocation. No raw property values cross MCP unless explicitly
selected. A selective `get_token` read can retrieve a longer current raw string
under the existing request and transport limits, independently of activity
retention. Names, values and chat metadata are untrusted campaign data.

The observation history supplies no actor attribution or framework interpretation.
Absence of an observation
cannot establish that no change occurred, and locally assigned timestamps and
sequences supply no protection against lost or duplicated native updates.

## Native recent chat IPC (MVP 1E)

`NativeChat` records received `TextMessageDto` values after readiness while a
native GM transport is connected and healthy. It uses `NativeHistory` on the EDT
with an independent campaign- and authenticated-username-scoped history of 128
messages. Campaign replacement, role or connection loss, and shutdown invalidate
the history. There is no recovery of prior chat from MapTool. Scope and sequence
are separate from activity cursors. The owner accepted MVP 1E after live GM
verification. See the [validation history](../CHANGELOG.md) for the separate
property comparison checks.

The query accepts optional `after` and `limit` (1–50, default 10) with the same
history paging and gap semantics as activity. Optional `channels` is an array
of 1–6 distinct native audience numbers from the table below. Optional `source`
matches exact source spelling, with a nonblank string of at most 256 UTF-16 code
units. Filters combine, and cursors advance past nonmatching events when no more
matches remain. For `initial_truncated`, another initial read with a larger
`limit` (up to 50) may include more retained messages. Continue with the
returned cursor. Evicted messages and messages from a previous campaign
scope cannot be retrieved through this history.

| Channel | MCP category | Received audience rule |
| --- | --- | --- |
| 0 | `general` | GM receipt |
| 1 | `say` | GM receipt |
| 2 | `gm` | GM receipt |
| 5 | `whisper` | Target equals authenticated GM username, ignoring case |
| 6 | `gm_and_self` | GM receipt |
| 7 | `except_self` | Source differs from authenticated GM username, ignoring case |

Other channels and unexpected target fields are excluded. A whisper requires
a valid target. Source and target must be nonblank and at most 256 UTF-16 code
units, without ISO controls or bidi control characters. Sender metadata comes
from the peer and provides no authenticated attribution. See
[native chat delivery and confidentiality](#chat-delivery-and-confidentiality).
GUI visibility restrictions provide no guarantee of protocol confidentiality.

Java retains up to 2,048 UTF-16 code units of raw body per accepted message,
avoiding a split surrogate pair at truncation. C# reuses the legacy plain-text
extractor. It removes common markup, images and script/style contents on a
best-effort basis. Incomplete tags and decoded angle brackets may remain as
inert text. C# normalizes line endings and replaces unsafe controls and bidi
formatting characters with U+FFFD, retaining LF and tab. It never evaluates
markup, follows links or fetches external resources.
The MCP result includes `campaignId`, `nextCursor`, `hasMore`, `gap`, `gapReason`,
`untrusted: true`, and chronological `messages` with `sequence`, `observedAt`,
`channel`, category, source, optional whisper target, `truncated` and sanitized
`text`. Treat all chat as untrusted content. The `-Dmaptool.mcpObserver=true`
launch option suppresses unsolicited raw Java-to-C# chat events in MCP mode only.
The ordinary native console retains its existing raw chat event stream.

## Native spatial queries IPC (MVP 1D)

The native Java adapter reads the synchronized local GM model on the EDT for
each query. It requires a connected transport and a reconciled, exact map ID.
Token identifiers resolve only in that map. Every result identifies the campaign
and map. The tools do not fetch board or token images, change selection, evaluate
macros or mutate campaign state. The GM perspective can disclose hidden tokens
and geometry. Layer and visibility filters are data filters. Native spatial
queries have offline evidence and partial GM verification. A work limit leaves
the corresponding result unknown. Separate queries have no shared server
revision or authoritative freshness guarantee.

### Map geometry and footprint

`get_map_geometry` returns `coordinateSpace: zone_pixels`, native grid type,
size, offsets, units per cell, cell dimensions and occupied-cell support. The board
position and image presence describe stored metadata. `mapDimensions.status` is
`unbounded`, with stored width and height retained for reference. Cell dimensions
are nullable for gridless geometry, and unavailable scale is nullable.

`get_token_footprint` returns the stored token position and dimensions, snap-to-grid
and snap-to-scale flags, native footprint name and scale when available, and zone-pixel
`footprintBounds` plus its status. `occupiedCells` returns its own status, total
count, bounds in zone pixels, truncation flag and up to 256 cells ordered by grid
X then Y. The cells themselves are grid coordinates. Occupied-cell support covers
square, horizontal hex and vertical hex grids with valid geometry and both snap
flags. Freely positioned or freely sized tokens report `unsnapped`. Gridless tokens
report `gridless` for occupied cells but may have valid bounds. Isometric and
unrecognized grids report `unsupported_grid`. Invalid native dimensions or
coordinate arithmetic produce `invalid_geometry` when geometry cannot be established.
Unavailable bounds and counts are null, with an empty cell list when occupancy
is unavailable.

`NativeSpatial` uses the pinned native `Token.getFootprint`,
[`Token.getOccupiedCells`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java),
[`TokenFootprint.getOccupiedCells`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/TokenFootprint.java)
and [`Grid`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Grid.java)
conversion and cell bounds. It checks geometry and arithmetic before using native
calculations.

### Distance and area searches

All endpoints have exactly one of the shapes `{"tokenId":"<token>"}`,
`{"x":100,"y":200}` or `{"cellX":2,"cellY":4}`. Coordinates are integers from
−1,000,000 through +1,000,000. Zone-pixel points convert to native cells for the
`grid` metric. Explicit cell endpoints convert to cell centers for geometric metrics.

`get_distance` returns both endpoint identities, `metric`, `status`, `gridType`,
`gridMetric`, `unitsPerCell`, `cells` and `distance`. The supported metrics are

- `grid` (default) measures the minimum native `Grid.cellDistance` over the occupied
  cell pairs, multiplied by units per cell. Square grids use the current server
  movement metric. Hex grids use their native metric. The `cells` value is available
  only for this measurement. Unsnapped and gridless token occupancy is unavailable.
- `center` measures Euclidean separation between points or footprint-bound centers.
- `bounds` measures the minimum Euclidean gap between points or the token footprint
  rectangles, including zero for touching or overlapping bounds.

Geometric distances convert pixels using pixels / grid size × units per cell.
The calculations yield geometric separation, with no terrain, fog or path search.
Unavailable measurements have a null `distance`. Additional statuses include
`missing_policy`, `invalid_scale` and `work_limit`.

`find_tokens_in_area` accepts either `origin` and finite nonnegative `radius` in
map units, with optional metric, or a `rectangle` with integer `x`, `y`, `width`
and `height` in zone pixels. Rectangle dimensions range from 1 through 1,000,000.
Rectangle queries match token footprint bounds including boundary contact. Radius
queries include exact-radius matches, exclude the origin token and sort by distance
then ID. Rectangles sort by ID and return null distance. Both accept an optional
native layer (`TOKEN`, `GM`, `OBJECT`, `BACKGROUND`) and Boolean `visible` filter.
The `limit` defaults to 20 and ranges from 1 to 50. Results contain ID, name
(at most 256 Unicode code points) and distance. `includeDetails: true` adds stored
position, layer and visibility. Results distinguish total `matched`, candidates with
unavailable geometry and `truncated`. At most 4,096 candidate tokens and 262,144
cell-pair evaluations are allowed per query. Work-limit exhaustion yields an
unavailable result without partial matches.

### Movement segment contacts

`check_movement_segment` accepts the same endpoint forms and an optional `mode`.
`line` (default) connects endpoint centers or points. `sweep` requires a token
source and builds the convex hull of its footprint bounding rectangle translated
from source center to destination center. The conservative rectangle may overstate
contacts for irregular or rotated footprints. Zero-length segments check the point
or stationary source rectangle. Both modes include boundary contacts and exclude
source-token mask topology, identified by `excludedTokenId`. The segment does not
establish token collision, terrain cost, movement permissions, fog or perception.

An available result includes the resolved `start`, `end`, `geometryBounds`,
`vblBlocksMovement` and Boolean `blocked`. Contact with MBL or a wall whose native
movement modifier is `ForceBoth` sets `blocked`. Other mask types block only when
the current server policy enables VBL movement blocking. Disabled wall contacts and
nonblocking mask contacts remain visible. Mask results identify the contacted type
and blocking status. Wall results identify endpoint IDs and coordinates, native
direction, and movement, sight, light and aura modifiers. Terrain hints contain
token ID and native `ADD`, `MULTIPLY`, `BLOCK` or `FREE` operation, with value only
for numeric modifiers. The hints concern intersection with bounding rectangles.
They do not resolve terrain immunity or apply movement rules.

Wall contacts and terrain hints report totals and truncation with up to 64 entries
each. Blocking wall contacts are ordered before nonblocking contacts, then by
endpoint IDs. The query checks at most 4,096 tokens, 4,096 walls and 16,384 native mask path
segments, including transformation, flattening and union preflight. A separate
budget of 32,768 potential cross-area edge pairs is charged before native union. Invalid or
collapsed geometry yields `invalid_geometry`. Missing policy, unsupported geometry
and exhausted work can also make the result unavailable, with null `blocked`.

On mask work exhaustion, `NativeMaskSelection` permits one bounded retry of
the native mask-contact calculation. It selects complete linear contours whose
precision-padded envelopes intersect the segment or sweep envelope, including
transitive overlapping envelopes of the same topology type. This keeps enclosing
contours, holes and touching boundaries together and preserves winding. The
retry screens the contours of each source and transformed mask, including distant
contours, and declines curved or precision-ambiguous geometry. Selection shares an extra
16,384-path-segment allowance and 32,768-pair allowance for contour validation,
envelope selection and reconstruction. Selected masks then receive one fresh
ordinary path and union budget and use the original native intersection rules.
Token and wall count limits remain in effect. Dense connected contours may still
exceed those budgets. A failed retry preserves the initial work limit, with no
partial contacts or blocked conclusion.

The selector uses the installed JTS `STRtree` index. Pinned
[`GeometryUtil.toJtsPolygons`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/lib/GeometryUtil.java#L140-L236)
assigns holes to shells and reduces each island separately. For an input with
only clockwise shells, existing horizontal seams can survive selection when
both edges are stationary under both precision models. On the tested JDK 21,
`AreaOp` can split a large area along these seams when flushing intermediate
contours. Rebuilding a smaller `Area` can merge them again. For a topology
type with one original input, the native union only copies that area. A
selected subset therefore passes its complete paths to the same native
polygon conversion and `MaskTopology.create` without renormalizing them.
With multiple inputs, the selector normally reconstructs each selected subset
as an `Area` for native union. A reduction in ring count is accepted only when
both sets contain clockwise shells exclusively, the rebuilt rings pass the
same precision validation, and an exact signed boundary comparison proves
equal winding coverage at the original, fine and coarse native precisions.
Directed segment endpoint contributions cancel along each supporting line,
including coincident internal seams and collinear subdivisions. Collinearity
uses exact coordinate arithmetic for non-axis-aligned edges. Any residual
boundary contribution, hole, ring-count increase or failed validation in this
merge case aborts the retry. The additional path reads and comparisons share
the existing selector allowances, and native union and noding retain their
original budgets. These checks do not certify the full union of discarded
inputs or guarantee latency.

See [`NativeMaskSelection`](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeMaskSelection.java),
[`NativeObstructionTests`](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeObstructionTests.java)
and [`NativeVisionTests`](../src/MapTool.Headless.Java/src/test/java/net/rptools/maptool/headless/NativeVisionTests.java)
for the shared segment and sight implementation and synthetic dense-seam
comparisons against smaller reference geometry.

When provided, segment `workLimit` describes the first exhausted budget, for
example `{"reason":"map_path","topologyType":"MBL","limit":16384,"attempted":16385}`.
`reason` can be `token_count`, `wall_count`, `map_path`, `token_path`,
`transformed_path`, `union_pairs` or `union_path`. `topologyType` is the native
mask type for mask work and null for count limits. `attempted` exceeds `limit`
and records the observed overrun, which may be an intermediate count. The MCP
projection accepts older status-only results and returns null detail when absent.
Successful and other unavailable statuses have null `workLimit`.

`NativeTopology` uses the native model's wall graph and transformed token masks,
`GeometryUtil.union`, `MaskTopology.createFromLegacy`, and JTS intersections.
Native shallow token clones keep scalar normalization of unknown token shapes
detached from the synchronized token during topology and terrain inspection.
The pinned [`MovementBlockingTopology`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/vbl/MovementBlockingTopology.java#L49-L92)
and [`AbstractAStarWalker`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/walker/astar/AbstractAStarWalker.java#L218-L239)
establish native movement wall and mask selection. The segment query uses a direct
GM geometry check. Five connected GM desktop route comparisons use the
separate path preview described below. Broader desktop movement parity
remains unverified.

### Vision context and geometric point samples

`get_vision_context` accepts `mapId`, optional `tokenId` and optional `point`
with integer zone-pixel `x` and `y` in the same coordinate range as distance
queries. With only the map ID, it returns vision mode (`OFF`, `DAY`, `NIGHT`),
vision range, units per cell, fog presence, lighting style and the individual fog
and view policy flags (nullable when policy is absent).

`globalFog` summarizes the stored global exposure area. A token ID adds stored
visibility flags, layer, sight configuration, `historicalFog`, `attachedLights`
and `sightSample`. The native sight resolver uses the campaign default for a null
sight name, with an unresolved non-null name yielding null sight metadata. Token
historical fog uses the existing exposed-area entry without creating history.
When a point is supplied, each available fog result has `containsPoint` based on
native area membership. Without a point it reports `empty` with null membership.
Missing history reports `missing_history`. Invalid geometry and over-budget paths
report `invalid_geometry` and `work_limit` with null membership and null `empty`.
These fields describe stored exposure history independently of current sight.

`attachedLights` lists up to 32 references, with total count, truncation and
status. Resolved entries contain the native name, type, maximum range, darkness
presence, scale-with-token and ignores-VBL flags. A missing definition reports
`missing_reference`, invalid component geometry reports `invalid_geometry`, and
oversized component lists report `work_limit`. Lookup follows native token-local
definitions first, then the campaign catalogue. Caps include 64 components per
light, 256 categories, 4,096 definitions, and 256 Unicode code points for names.
The native campaign sight and lighting accessors can still make a full catalogue
copy before these caps apply. The limits therefore provide no guarantee on total
allocation.

With both token and point supplied, `sightSample` measures direct geometric sight
membership within the native sight shape under current masks and walls. Native
`FogUtil.calculateVisionCenter`, `SightType.getVisionShape`, `NodedTopology.prepare`
and `FogUtil.calculateVisibility` follow the topology-only path of pinned
[`ZoneView.getTokenVisibleArea`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/ZoneView.java).
See also pinned [`FogUtil`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/FogUtil.java),
[`SightType`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/SightType.java),
[`NodedTopology`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/vbl/NodedTopology.java)
and [`Campaign`](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Campaign.java).
The source token's own mask participates in sight topology. The native solver is
bounded by path and union budgets, 4,096 tokens, 512 noding inputs (wall count
plus polygon point counts, including closing points) and a 1,000,000-pixel
vision geometry range. Native empty visibility is ambiguous because
the solver also returns empty on caught failure. The query reports
`empty_or_indeterminate` and null membership for that case.

On mask preparation or noding work exhaustion, a map without graph walls can
receive one retry using the whole native vision shape's bounding envelope,
including the origin. Selection uses the same validation and allowances described
for movement, but closes over overlapping contours across all topology types.
The source token's mask remains included. Native noding and visibility then run
under the original limits with a fresh path and union budget. This preserves the
shape-wide geometry required by the native solver. Vision extent, token and wall
counts, and visibility-output exhaustion outside a retry remain unavailable.
Maps with graph walls use the full topology preparation only. An empty visibility
result or a failed retry preserves the original work-limit witness and null
membership. `sightSample.workLimit` uses the segment diagnostic contract and also
allows `vision_extent`, `vision_path`, `noding_points` and `visible_path`. Only
`noding_points` of these four includes a topology type. For `vision_extent`,
`attempted` rounds up to whole pixels and saturates at the signed 64-bit maximum.
Historical fog and light limits retain their status-only contracts.

The sample can be `available` with Boolean membership, or return null membership
with `not_requested`, `vision_off`, `no_sight`, `missing_sight`, `unsupported_grid`,
`unsupported_shape` (native `GRID` sight), `invalid_scale`, `invalid_geometry`,
`work_limit` or `empty_or_indeterminate`. `center` is returned when resolved.
Current illumination, lighting and darkness composition, player-view permissions,
individual fog composition, perception and desktop parity remain deferred.

<a id="deferred-route-and-movement-cost"></a>

### Restricted movement path preview (MVP 1D.4)

`preview_movement_path` accepts
`mapId`, `tokenId`, a `to` object with integer `cellX` and `cellY` from −2,048
through +2,048, and optional Boolean `includeDetails` (default false). It is
available only to the trusted GM when native A* is enabled. The token must be
on the requested map, on the token layer, snapped to both grid and scale, and
anchored exactly to a native square grid cell. Other grid types, unsnapped
tokens and unsupported native geometry return explicit statuses. The preview
uses the server movement metric, rounding, movement blocking layers and current
VBL movement policy, native walls, token masks, terrain modifiers, footprint
and terrain exemptions. Fog is excluded. It previews one leg from the token's
current anchor. The result contains only the requested token and path context,
with no hidden blocker details. Movement execution and manual GM positioning
remain independent of the preview.

The Java model thread captures bounded inputs in a detached native zone.
One worker searches that snapshot while the adapter handles other reads and
incoming events. A second preview returns `busy`. The cooperative five-second
search budget starts after capture. If the caller cancels or times out, C#
sends a best-effort internal `cancel_movement_path` request with the original
request ID. Cancellation never frees the slot before the worker exits.

The model thread rechecks GM access, session health and model identity before
publishing a result. Map reconciliation and observed changes to tokens, grids,
walls, masks, policy, campaign or roster can invalidate even a negative result.
This conservative check may report `stale` for changes on another map. The
native protocol provides no atomic server revision. A caller can request a new
preview once the session is synchronized.

Result statuses include `success`, `exhausted`,
`timeout`, `cancelled`, `work_limit`, `invalid_input`, `geometry_error`,
`unsupported_grid`, `unsnapped`, `missing_policy`, `astar_disabled`,
`unsupported_token`, `invalid_geometry`, `unsupported_geometry`,
`invalid_scale`, `busy` and `stale`. Every preview result contains `campaignId`,
`mapId`, `tokenId`, `to` and `status`. Successful results also contain `start`,
`gridMetric` (`ONE_TWO_ONE`, `ONE_ONE_ONE`, `MANHATTAN`, `NO_DIAGONALS`),
`unitsPerCell`, `vblBlocksMovement`, `rounding` (`NONE`, `CELL_UNIT`, `INTEGER`),
`distance`, `stepCount` and `detailsStatus`. Distance is native rounded cost in
map units. `stepCount` counts transitions between cells. A same-cell preview
can succeed with zero steps and zero cost. Only `success` carries a distance.

| `detailsStatus` | Response |
| --- | --- |
| `not_requested` | The default summary omits `cells`. |
| `available` | The requested `cells` array contains the complete route as ordered `cellX` and `cellY` pairs, including both endpoints. |
| `too_long` | The requested route exceeds 256 cells including endpoints. The summary omits the array. |

Invalid arguments, unknown targets and unavailable native state can return
MCP or IPC errors without a preview result.

Exhaustion is relative to the native search envelope. Adaptive bounded search
can still miss a cheaper route because the pinned heuristic may overestimate
remaining cost on discounted or free terrain. Connected GM desktop
comparison on 1.18.9 established agreement for five reference cases with a
snapped one-cell token on a native square grid under `ONE_TWO_ONE` and VBL
movement blocking disabled. The blocked reference displayed zero on the desktop
after losing its path. Its MCP result was `exhausted` without cells or distance.
Broader parity across configurations, fog, waypoint legs and player views
remains unverified. See the
[MVP 1D.4D validation record](../CHANGELOG.md#mvp-1d4d-desktop-validation).

`AbstractAStarWalker` in the pinned runtime dereferences the desktop frame at line
218 before checking the renderer. It also depends on renderer view, server policy,
fog and desktop debug-label removal. The adapted preview classes accept explicit
movement inputs and bypass desktop-only operations. A geometric distance or a
segment with no topology contact cannot establish actual movement cost or route
legality. See the [reuse assessment](REUSE-ASSESSMENT.md#native-capability-register)
for the native A* adaptation decision.

The [isolated native pathfinding design](NATIVE-PATHFINDING.md) records
the synthetic proof, adaptive two-end search window,
bounded mask selection and native topology reuse, pinned compatibility
evidence and the limited connected GM desktop comparison.

### Reachable cells

`get_reachable_cells` is a read-only native GM query with required `mapId`,
`tokenId`, and finite nonnegative `movementBudget` in map units. Optional
`limit` is an integer from 1 through 512 (default 512); optional
`includeDetails` is Boolean (default false). The allowance comes from the
consumer or GM. The adapter does not read framework speed or action properties.
The preview's token, grid, movement policy and detached capture requirements
also apply. Both operations share one worker slot, the existing private
`cancel_movement_path` cancellation request, observed-event invalidation and
the publication-time GM, connection, campaign, map and token identity checks.

Each result carries `campaignId`, `mapId`, `tokenId`, `movementBudget`,
`status`, `searchComplete`, `resultsTruncated`, `detailsTruncated`,
`reachableCount`, `expandedNodes` and `destinations`. Calculated results also
carry `start`, `gridMetric`, `unitsPerCell`, `vblBlocksMovement` and `rounding`.
Incomplete or unavailable calculation results also carry `failureStage`,
one of `snapshot_capture`, `request_validation`, `mask_validation`,
`mask_selection`, `topology_preparation`, `search`, `worker` or `publication`.
An identified resource limit includes `workLimit`, such as
`selected_mask_segments`, `prepared_mask_points`, `expanded_nodes` or
`cell_coordinate`. These codes describe where the failure occurred without
revealing geometry, campaign payloads or exception details. Timeouts and
cancellations retain their own statuses. Response truncation does not create
a failure stage.
Each destination contains `cell` (`cellX`, `cellY`), native rounded `distance`
in map units and `stepCount`. Requested complete routes may include `cells`
from origin through destination. Routes are limited to 256 cells each and
4,096 cells in total. Destination order is deterministic by settled native
cost, with origin included; the result limit only affects response projection.

| Status or indicator | Interpretation |
| --- | --- |
| `success`, `searchComplete: true` | The affordable search frontier was exhausted under the supported detached model. |
| `work_limit` or `timeout` | Search incomplete; returned settled destinations are proven reachable, and `reachableCount` is a lower bound. Capture failure may have no grid metadata or destinations. |
| `resultsTruncated: true` | Some settled destinations are omitted, even when the search itself completed. The response is not exhaustive. |
| `detailsTruncated: true` | Requested route cells are omitted for at least one returned destination. |
| `busy`, `stale`, `cancelled`, other unsupported or invalid geometry statuses | No destination evidence; completeness is false. |

Only a completed search with `resultsTruncated: false` provides a complete
destination list under this model. The origin is included at zero cost, so
`reachableCount` includes the origin when returned. Invalid arguments or target
and unavailable campaign state can return an MCP or IPC error. The existing five-second
cooperative budget, 20,000 expansion limit, coordinate and geometry bounds
apply; no movement legality or player-view guarantee is made. See the
[native outward search design](NATIVE-PATHFINDING.md#standalone-outward-reachability-proof).
Consumer Experiment 1C validated this operation on Drann Quays using a
hypothetical 40-map-unit allowance. The complete, untruncated result contained
118 cells including the origin. See the
[recorded observations](CONSUMER-EXPERIMENTS.md#consumer-experiment-1c--native-reachability-validation).

## Native selection IPC (7.2f)

| Request | Parameters |
| --- | --- |
| get_current_map | none |
| set_current_map | mapId |
| get_selected_tokens | none |
| select_tokens | mapId, tokenIds array |
| clear_selection | none |

All five operations return `mapId` and `tokenIds`. An empty `mapId`
means there is no current map. The token IDs are the current native
selection, including for `get_current_map` in application mode. Use
`list_maps` for available map IDs and `list_tokens <mapId>` in the console
for map inventory. `select_tokens` requires the specified map to be current and validates every
requested token before calling SelectionModel.replaceSelection. Duplicate
IDs collapse naturally in the native set; an empty array clears it. The
adapter returns invalid_request for invalid or unavailable IDs, and
state_unavailable during map reconciliation. The native model publishes
SelectionModel.SelectionChanged through MapToolEventBus, which the adapter
bridges to selection_changed. The IPC token ID array is sorted for stable
output; native selection has no inherent order.

The stock TokenSelectionFunctions delegates to SelectionModel and the stock
MapFunctions.setCurrentMap calls MapToolFrame.setCurrentZoneRenderer. The
latter requires rendering and GUI resources. The adapter instead binds the
native SelectionModel to the authoritative current Zone. There is no native
selection wire message. See the pinned selection sources linked above and
[the investigation](HEADLESS-RUNTIME-INVESTIGATION.md).

## Passive game data

The patched `ClientHandshake` passes `ConnectionSuccessfulMsg` game data to
`NativeGameData.receiveHandshake`. The adapter validates/imports it on the EDT
through native `GameDataImporter` and
`DataStoreManager.getDefaultDataStoreForRemoteUpdate`, before the initial
campaign is ready. `NativeGameData.report` emits `game_data_status` for
handshake outcomes and synchronization failures. `clear` resets the status
to `pending` without an event. Successful incremental updates leave the
initial synchronization status unchanged. The states
are pending (initial/reset), missing (no DTO), malformed (invalid DTO),
failed (import/synchronization error), and ready (successful import).
Failure clears partial initial state. An uncached asset-valued property
fails passively instead of waiting on the dispatcher needed to deliver it.

Incoming `UpdateDataStoreMsg`, `UpdateDataNamespaceMsg`, `UpdateDataMsg`,
`RemoveDataStoreMsg`, `RemoveDataNamespaceMsg` and `RemoveDataMsg` go
through `NativeEvents` and the same native remote-update datastore. Updates
and removal preserve EDT ordering and do not echo local write commands.
An invalid subsequent update fails the session. On shutdown the local
store is cleared. Removal evidence is `hasProperty == false` and an
undefined native DataValue, with unrelated properties intact. See [Increment 2 evidence](../CHANGELOG.md#native-runtime-increment-2--passive-game-data).

## Native macro enumeration IPC (7.2g.1)

`NativeMacros.list` reads the synchronized native buttons; `NativeMacros.inspect`
resolves the individual scoped identity. `list_macros` accepts a required
string `scope` parameter. The response
contains `scope`, `context` (mapId and tokenIds), `macros` and `coverage`.

| Scope | Included native macro buttons |
| --- | --- |
| all | Campaign, GM and all token buttons across maps |
| campaign | Campaign panel |
| gm | GM panel |
| token | All token buttons, including library tokens |
| library | Buttons on tokens with nonempty `Lib:` names, across maps |
| context | Campaign, GM, selected-token and library-token buttons |

Each entry includes category (`campaign`, `gm`, `token`, or `library`),
mapId, tokenId, tokenName, selected, index, buttonIndex, id, label, group,
sortBy, autoExecute, applyToTokens, allowPlayerEdits and includeLabel.
Non-token identities are empty strings. Token index is the native map key;
buttonIndex is the index stored in the definition. Duplicate labels and
empty native IDs are preserved. Invalid or missing scopes return
`invalid_request`. Reconciliation or a non-GM session returns
`state_unavailable`.

Pinned MapTool 1.18.9 source and JAR inspection confirms that
`Campaign.getMacroButtonPropertiesArray`,
`Campaign.getGmMacroButtonPropertiesArray` and
`Token.getMacroPropertiesMap(false)` expose native definitions without a
renderer. The token getter can migrate obsolete local macro maps, but
network `Token.fromDto` constructs modern macro properties directly.
`MacroButtonProperties.toDto` copies fields for detached metadata extraction.
The existing native campaign and token update events refresh these same
collections. The query sends no protocol messages and uses no parser calls.

MVP 1B `list_token_macros` restricts inventory to one explicit map/token
identity. Entries use the same native index, buttonIndex, ID and button
metadata, sorted by lookup index. Their owning token is identified by the
outer response. Duplicate labels and empty native IDs remain supported.
The result omits raw command text, and current selection has no bearing on
the inventory.

Framework macros can be ordinary panel/token buttons, library-token macros,
add-on scripts or dynamically registered functions. `LibraryTokenManager`
finds `Lib:` names across maps and `LibraryToken.getMTScriptMacroInfo` resolves
named macros and unknown-macro fallback. The inventory reports library-token
candidates, including duplicates, without resolving namespace precedence.
`LibraryManager` manages token, add-on and built-in libraries, while
`AddOnLibrary` resolves public and private script names. Initializing active libraries can introduce runtime dependencies and event
handlers. Passive built-in resources and library-token tracking are initialized,
and verified add-on resources can be prepared separately. The button inventory
coverage still excludes add-on scripts, built-in scripts and dynamic functions.
Global buttons use `MacroButtonPrefs` backed by user preferences, which are
excluded from the isolated inventory. The coverage object explicitly reports
these limitations. A zero count of library-token buttons does not establish
that the framework has no library scripts.

`MapToolLineParser.runMacro` resolves `@token` using the resolver context
token, and campaign/GM/global labels through their respective definitions.
`MacroLocation` handles `@this`, libraries and URI sources. Selection alone
cannot establish actual callable availability or macro arguments, trust,
common-button grouping or required runtime services. The context scope is
therefore an inventory of candidate definitions relevant to the adapter's
selection. Execution context is reported as unestablished.

Pinned source references:

- [Campaign.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Campaign.java), [Token.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java), [MacroButtonProperties.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/MacroButtonProperties.java).
- [LibraryTokenManager.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/token/LibraryTokenManager.java), [LibraryManager.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/LibraryManager.java), [AddOnLibrary.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/addon/AddOnLibrary.java).
- [MapToolLineParser.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapToolLineParser.java), [MacroLocation.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/macro/MacroLocation.java), [MacroButtonPrefs.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/macrobuttons/buttons/MacroButtonPrefs.java).

## Native macro inspection IPC (7.2g.2)

`inspect_macro` requires `category`, integer `index`, and string `id` from
an inventory entry. For `token` or `library` it also requires `mapId` and
`tokenId`. For `campaign` and `gm` those parameters must be omitted. Empty
native IDs are valid. The token lookup uses the map key and verifies the
native ID, while a panel lookup must match exactly one index and ID. A
removed, ambiguous or changed identity produces `invalid_request`.
The result includes the current `identity`, complete `definition` (all 19
fields of MacroButtonPropertiesDto in protobuf JSON including defaults),
`context`, `requirements` and `sourceHints`. Token owners and owned-by-all
are captured when applicable. The definition includes raw command text.
Source text is campaign data and may include sensitive information.

Native `MacroButton.mouseReleased` applies a button to selected tokens if
Shift, applyToTokens or common-button handling is active; with no selected
tokens that GUI branch performs no invocation. Otherwise the button uses
its associated token, if any. `MacroButtonProperties.executeCommand`
establishes context using the current renderer's map and supplied token ID,
splits slash commands at newline boundaries, optionally commits the label,
and either commits the command or populates the chat area according to
autoExecute. The parser's qualified macro path separately resolves labels,
requiring a resolver token for `@token`; `@this` depends on caller location.
Trust varies by entry path, GM role, panel and allowPlayerEdits. A definition
does not provide a universal argument or context contract. The returned
selection and current map therefore describe the observed adapter context,
and button flags describe native GUI invocation behavior. No invocation is
performed or actual invocation context established.

`sourceHints` reports unique sorted call-name and qualified-location lexical
candidates and whether the command mentions `macro.args`. This simple scan
does not parse MTScript or JavaScript, and can include comments, quoted text,
or miss computed names. The result explicitly marks dependencies unresolved.
MVP 1B `inspect_token_macro` uses the token macro map's lookup index and
`MacroButtonProperties.getMacroUUID()` to verify the supplied ID, returning
button metadata and the same lexical `sourceHints`. It also returns
`advertisedLibraries` using the currently advertised namespace and version
pairs, with no asset retrieval or relationship inferred between the macro and
those libraries. `includeSource` defaults to false. When explicitly true,
the result also includes the full native `definition` with raw command text.
These values are untrusted GM data. Inspection neither initializes libraries
nor invokes the interpreter, and does not authorize macro execution.
See the pinned [MacroButton.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/macrobuttons/buttons/MacroButton.java)
and the native model and parser sources above.

The available local PF2E framework source version 0.16.0 demonstrates why
these limits matter. `library/mtscript/public/onInit.mts` enumerates library
contents, defines `ca.pz2e.*` functions from MTScript filenames, evaluates
JavaScript URI scripts in its namespace, sets library properties and invokes
creation of GM/campaign macros and UI updates. `events.json` registers
initialization and legacy initiative/movement/mouse events. At the time of inspection the local source was illustrative. Subsequent
[read-only archive discovery](#native-add-on-reference-and-framework-dependency-discovery)
matched that asset hash to the server advertisement.
The native button DTO contains neither these script assets nor the dynamic
registry. Inspecting their definitions requires the corresponding MTLib
archive; confirming actual registration requires runtime evidence.

## Native add-on reference and framework dependency discovery

`list_add_on_libraries` returns `libraries` containing namespace, version
and assetKey, along with registration and script availability. Java captures
`ConnectionSuccessfulMsg.add_on_library_list_dto` before the deferred normal
initialization branch, then applies `AddAddOnLibraryMsg`,
`RemoveAddOnLibraryMsg` and `RemoveAllAddOnLibrariesMsg` on the EDT.
The case-insensitive namespace index follows native add-on management.
Subsequent updates emit `add_on_libraries_changed`. This is an inventory of
advertised identities; `list_macros` still reports add-on script coverage
unavailable. No asset request, import, library registration or callback
execution occurs on this path.

The designated development server advertised `ca.pz2e` version `0.16.0`,
asset MD5 `c6708ef88cbd167a4f45a29d880d75b4`. This matched the locally
available PF2E MTLib archive byte-content digest. Read-only ZIP inspection
found 57 public MTScript files and 171 JavaScript files, including two
HTML-directory scripts. The archive's root metadata contains `library.json`
and `events.json`; no `mts_properties.json` is present. Its initialization
event enumerates files, derives MTScript function names with the `ca.pz2e.`
prefix, evaluates JavaScript URIs in the namespace, and invokes macro/GUI
setup. The archive contains 57 filename-derived MTScript function candidates
and 134 distinct literal `MTScript.registerMacro` names in the script
directory. Static inspection of the 215 live button definitions found 211
with `ca.pz2e.*` or `js.ca.pz2e.*` call candidates; all candidates matched
these archive-derived names. 139 buttons contained the `currentToken` call
candidate. These counts are lexical observations and do not prove all
runtime dependencies, successful registration or valid arguments.

Native `AddOnLibraryImporter` reads ZIP metadata, script properties and
events, builds path-to-asset mappings and constructs an `AddOnLibrary`.
Its public MTScript lookup resolves `mtscript/public/<name>.mts` and uses
per-script properties where present. `AddOnLibraryManager.registerLibrary`
calls `initialize`, which can run initialization scripts. The matching
archive permits static analysis without using this initialization path.
During the original discovery checkpoint, a future acquisition path was
identified. Without an exact local archive, the transport needed to request
the advertised asset key via `GetAssetMsg`, receive a `StartAssetTransferMsg`
header and `UpdateAssetTransferMsg` chunks (or a `PutAssetMsg` broken-asset
response), assemble and verify the bytes. `AssetConsumer` considers a
transfer complete when received bytes reach the announced size; the adapter
therefore enforces expected identity, size and digest and keeps incomplete
files isolated. The read-only acquisition and native preparation path detailed
below implements this finding asynchronously on the persistent session.

Pinned source references:

- [ClientHandshake.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ClientHandshake.java), [ClientMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java), [AddOnLibraryManager.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/library/addon/AddOnLibraryManager.java).
- [AssetTransferManager.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/transfer/AssetTransferManager.java), [AssetConsumer.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/transfer/AssetConsumer.java), [ServerMessageHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java).

## Native read-only MTLib asset inspection

`NativeAddOns` tracks the advertised reference list. `NativeLibraryAssets`
coordinates bounded transfer, verification, preparation, cancellation and
expiry. `NativeLibraryArchive` validates archive metadata and indexes static
script evidence. `get_add_on_archive` requires the advertised `namespace`
and `assetKey`.
The first request sends native `GetAssetMsg`. Subsequent requests for the
same identity return its current state and coalesce while pending. The
response includes namespace, version, assetKey, state, receivedBytes, size,
reason, registration and prepared. States are `requested`, `receiving`,
`verifying`, `ready`, `failed`, `cancelled` and `expired`. A ready result
also includes `manifest` and indicates native preparation with `prepared: true`.
Native state transitions emit `add_on_archive_changed`; poll for byte counts.
Only one transfer can be active. Other campaign queries continue on the
same connection under the existing reconciliation guards.

`cancel_add_on_archive` accepts the same identity, ends local processing and
discards subsequent chunks for that key. Cancelling a ready library releases
its prepared assets and source inventory. Native transfer messages do not
provide a cancellation request or per-request ID. Terminal
keys cannot be retried within the same session. A missing or replaced
advertisement invalidates inspection of that identity, terminates an active
transfer and expires its cached source. Late messages for terminal transfers
are discarded; unrelated unsolicited asset messages retain the adapter's
unsupported-event guard.

The receiver uses the pinned native AssetConsumer, validates each message's
asset identity, positive announced size and exact chunk byte bounds, and
checks the final size and native MD5 asset digest. The maximum transferred
asset is 64 MiB, with a two-minute deadline. Native MapTool sends 5 KiB chunks
and uses `PutAssetMsg` containing a broken image for unavailable assets.
The adapter recognizes that failure without importing the received asset.
Verification and ZIP parsing take place off the EDT. The parser requires
matching `library.json` namespace and version, rejects duplicate entry names,
and limits the archive to 10,000 entries, each inspected text entry to 1 MiB,
and total inspected text to 16 MiB. All entries are checked for declared
size and CRC, with a 64 MiB expanded content limit. Files are never extracted
from the ZIP. The importer consumes the verified original file and preserves
its native MTLIB Asset along with text and binary resources. The passive
importer overlay uses native Asset objects and native AddOnLibrary lookup
with an isolated per-library asset map. Unsupported media types whose native
factory would discard bytes are represented as native DATA assets to retain
the original contents. The normal desktop importer continues using AssetManager.
At most four prepared libraries and 128 transfer identities are retained
per session, with one verification worker at a time. These bounds constrain
transfer and expanded content. Total heap usage also includes native objects
and other retained state.
Cleanup removes the temporary assembly on completion or transfer failure.
An interrupted process or filesystem error can leave isolated session files,
which are never reused as verified content. Verified metadata and scripts
are retained in memory within the session together with original archive
bytes and native resource mappings. The exact advertised namespace, version
and asset key govern access; identity changes invalidate both archive and
prepared resource storage. In ordinary passive mode the native add-on manager contains no active
registrations of those prepared objects, so global lib:// resolution of add-ons
remains unavailable. Controlled synthetic registration uses the native registry
only within its separate authorization boundary.
The internal prepared native object's resource and macro lookup methods are
available for controlled preparation validation.

The manifest includes the available JSON metadata files (`library.json`,
`events.json`, `mts_properties.json`, `slash_commands.json`,
`stat_sheets.json`) and compact `scripts` entries with path, language,
visibility, bytes, qualifiedMacroName and literalRegistrationCandidates.
Public MTScript paths are mapped to their native `name@lib:namespace`
form. Literal `defineFunction` and JavaScript `MTScript.registerMacro`
call candidates are reported lexically; the native JavaScript API adds
the `js.` prefix to registered macro names. Computed registration names
and execution-dependent effects remain unknown. The supplied `path` in
`inspect_add_on_script` must exactly match a verified script entry. Its
response includes source text decoded as UTF-8 (optional BOM removed),
metadata and lexical source hints. No asset path or external file path is
accepted from the consumer. Text can include private framework and campaign
data and is exposed only through the existing GM session guard.

Pinned source references:

- [ServerCommandClientImpl.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java), [MapToolServer.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/MapToolServer.java), [AssetTransferHandler.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/AssetTransferHandler.java).
- [JSAPIRegisteredMacro.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/script/javascript/api/JSAPIRegisteredMacro.java), [DefineMacroFunction.java](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/DefineMacroFunction.java).
