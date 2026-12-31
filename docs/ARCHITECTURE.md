# Architecture

## Product definition

MapTool MCP gives AI clients a persistent connection to MapTool. It works
independently of the game system, with or without an installed framework.
Using it requires no Robo-GM, procedural skill or rules provider.
MapTool remains authoritative for campaign state and execution.
The client maintains synchronized native state and bounded observations, performs
deterministic native calculations and exposes discoverable, composable operations.
Consumers own tactical, rules and narrative decisions. PF2E and other frameworks
are validation environments; their specific rules, library interpretation and
skills remain outside the generic product. Framework tests should identify generic
client deficiencies for correction where appropriate. The [Field Guide](README.md)
documents consumer-facing capabilities and procedures.
The C# application provides an interactive console and an opt-in MCP interface
over local standard input and output. MCP is read-only by default. An explicitly
scoped vanilla single-writer mode can request individual human approval for
initiative advancement and token movement.

The client implements operations and maintains operational state. Interfaces
expose client capabilities to AI applications and other consumers. AI
consumers choose and request supported, authorized operations, retrieve focused
information, interpret results and make decisions.

Established decisions and design rationale. Mandatory development constraints remain in [AGENTS.md](../AGENTS.md). See [PROTOCOL.md](PROTOCOL.md) for native behaviour and [ROADMAP.md](ROADMAP.md) for future proposals.

## Components and boundaries

- `src/MapTool.Protocol` contains TCP framing, Zstandard compression,
  authentication, protobuf DTOs generated from the pinned upstream schemas,
  snapshot handling, the in-memory cache, persistent session lifecycle,
  and confirmed token and initiative mutation operations.
- `src/MapTool.Console` provides the console entry point, process lifecycle,
  correlated consumer requests, legacy command validation and confirmations,
  and the trusted MCP mutation authorization boundary.
- `src/MapTool.Headless.Java` contains the native adapter, pinned source
  overlay, bounded StageOne entry point and isolated synthetic fixtures.
- `tests/MapTool.Protocol.Tests` contains focused unit and simulated-TCP tests.
- `third_party/maptool/1.18.9` contains the unmodified upstream protobuf
  schemas, the upstream license, schema hashes and provenance record.

The accepted native reuse decision below establishes Java as an internal
child of the default C# console. The original independent C# TCP client and
verified operations are preserved in explicit legacy mode, requiring no JAR.
The stock server and original JAR remain unmodified, and the pinned source overlay preserves
desktop paths. Each session owns process-local campaign state.

The headless MapTool client maintains an authenticated persistent connection,
monitors incoming events, caches the working campaign and token state, performs
authoritative refresh and reconciliation, and exposes native operations and
focused procedural queries. It can retrieve detailed native objects and
framework information on demand when the protocol supports it. The cache holds
operational state needed for efficient interaction. It is not a duplicate
database of every native object.

The underlying client functionality stays independent of MCP transport.
The accepted C# read-only MCP interface includes the
[MVP 1A observer](../README.md#read-only-mcp-observer-mvp-1a)
for status, map discovery and encounter inspection, plus
[MVP 1B creature inspection](../README.md#creature-inspection-mvp-1b) for token
summaries, selected stored properties and token macro metadata, and
[MVP 1C encounter awareness](../README.md#encounter-awareness-mvp-1c) for
bounded activity polling. [MVP 1D spatial queries](../README.md#spatial-queries-mvp-1d)
extend the same observer with geometry, distance, topology contacts
and vision context. [MVP 1E focused activity and chat](../README.md#focused-activity-and-chat-mvp-1e)
adds stored property observations, activity filters and received chat paging.
[MVP 1F discovery](../README.md#discover-tools-and-guides-mvp-1f) adds SDK
server instructions, concise tool titles and four optional static Markdown guides
to the 15-tool interface at that milestone. The owner accepted 1E and 1F after
live observation. The original 1D spatial queries remain partially verified
after the [corrective GM checks](../CHANGELOG.md). MVP 1D.4 adds a sixteenth tool
and is accepted through [five GM desktop comparisons](../CHANGELOG.md#mvp-1d4d-desktop-validation).
Broader desktop parity remains open. The opt-in loopback HTTP host supports
read-only consumer attachment to one shared connection. Filtered event
notifications, a progressive capability registry and procedural AI skills
remain future proposals.
Java resolves each inspection target against the synchronized native model.
C# checks returned identities and explicitly projects the creature responses,
including property values and native macro definitions only on request.
Campaign-derived values and source are untrusted GM data. Inspection establishes
no macro execution context or authority to perform campaign mutations.

AI applications should use focused queries and documented interfaces to
retrieve the information needed for a decision. They do not need to understand
protobuf messages, native protocol details or complete campaign JSON. The
client maintains the working campaign state continuously while connected,
including when no AI consumer is requesting information.

The native protocol library and client remain independent of MCP and
game-system-specific functionality. MapTool remains authoritative for
mechanics and execution. Specialized integrations can interpret ruleset data.
Existing MapTool frameworks should execute their established mechanics where
possible. For example, PF2E MTLib already handles attack rolls, damage,
critical damage and resistance calculations. The project should not duplicate
those mechanics in a new rules engine.

Framework integrations own ruleset-specific discovery, initialization and
execution requirements within the generic client's authorization boundaries.
A future independent event orchestrator could subscribe to relevant awareness
signals and schedule AI work. The proposed external Robo-GM would consume
client capabilities for game decisions, specialized agent coordination and
persistent campaign knowledge. The
[development orchestrator](DEVELOPMENT.md) coordinates repository work only.

## Campaign state and information retrieval

The headless client maintains its working campaign state from incoming native
events and reconciles it with authoritative MapTool refreshes as needed,
independently of AI activity or conversation history. The client is the
custodian of this in-memory state; the AI requests current information when it
needs it and reasons over the returned information. Client interfaces should
support efficient discovery and selective inspection while retaining access to
complete native objects when explicitly requested. This can reduce unnecessary
duplication of large objects in AI context. Protocol diagnostics and MCP
response detail are independent: verbose diagnostics do not require verbose
responses. The current cache exists only for the client process lifetime and
does not provide durable storage across restarts. Game-system integrations can
interpret framework-specific properties and provide meaningful summaries
without adding those semantics to the generic protocol library.

- Preserve the distinction between persistent mechanical state and transient
  events that cannot be reconstructed through authoritative refreshes.
- Candidate focused queries include available maps and tokens, current
  initiative participant, creatures within a specified distance, selected
  token properties/conditions/abilities/macro metadata, relevant changes since
  a prior observation, and complete native token details on explicit request.

- Prefer native synchronization capabilities before adding custom synchronization mechanisms.
- Maintain the distinction between process-local native state and durable campaign or behavioural storage.
- Perform deterministic filtering, searching, extraction and aggregation in software.

MVP 1C adds bounded per-map encounter observations owned by Java's native EDT.
`NativeEvents` captures compact token and initiative changes when applying
native messages. `NativeActivity` retains up to 128 observations per map,
independent of MCP requests, and supplies non-consuming cursor-based reads.
Each MCP server process retains one native connection across requests,
including observer activity polling and the opt-in mutation requests.
The encounter query captures an initiative snapshot and current activity
cursor on the same EDT operation. C# projects the documented fields for the
trusted GM consumer without maintaining another history.

Map and campaign replacement invalidate the corresponding cursor scope.
Eviction and scope changes have explicit query indicators. The buffer is
process-local and covers only supported observed events. It provides no
native revision, detection of every missed upstream event, or durable audit
record. Recovery uses current synchronized model queries. See the
[activity IPC contract](PROTOCOL.md#native-encounter-activity-ipc-mvp-1c).

MVP 1E extends the same bounded per-map history with selective raw property
comparisons and combined event filters. Java observes native applied changes
independently of AI activity and retains bounded before/after strings. Explicit
property requests select values, and C# projects only those requested details.
Comparison work and retained detail have separate budgets. Exact comparisons of
large strings can use shared work without consuming the allowance for ordinary
comparisons. Selective current-property queries use the raw stored values.
The native raw key-set copy occurs before caps apply. A separate bounded history
of received chat shares the native EDT and common `NativeHistory` paging logic,
with its own campaign and GM identity scope. C# returns sanitized text and
untrusted peer metadata. The MCP JVM suppresses unsolicited raw chat IPC events.
Independent filter and chat cursors leave histories intact for other readers.
Received framework-generated messages remain inspectable when supported and
retained, without interpreting their game-specific meaning. Configurable
retention is a future proposal and would require memory and payload limits.
The [chat IPC contract](PROTOCOL.md#native-recent-chat-ipc-mvp-1e) describes
audience restrictions and gaps. Neither observation history persists across
process termination.

MVP 1D performs focused geometric queries on the native EDT under the trusted
GM session. Java uses pinned native grid, footprint, wall, mask and sight
calculations on the synchronized model, and C# validates and projects results.
Bounded work and explicit unavailable statuses limit expensive or ambiguous
geometry. A bounded retry may select complete relevant legacy mask contours
for a segment or sweep. A sight retry requires a map without graph walls and
considers the full vision bounds. Both use the existing native algorithms
and preserve the original work limit if a full result cannot be established.
The native campaign catalogue getters can allocate before query caps
apply. Queries retain no independent spatial history or separate campaign model.
Stored fog exposure and geometric sight are separate from current illumination,
player visibility and creature perception. The read-only `preview_movement_path`
computes one bounded trusted GM leg on a detached snapshot, with compact cost
and step count on success and optional complete cells. The model thread captures
inputs and owns publication. One compute worker uses a five-second cooperative
search window after capture. Cancellation is best effort. Observed relevant
events and changes to campaign, map or token lifetime invalidate the result.
The tool requires snapped square-grid input and enabled native A*. Local
freshness detection has no authoritative server revision. Five connected
GM desktop cases agreed on the restricted square-grid preview in the accepted
MVP 1D.4D milestone. Legal movement, route optimality and broader desktop
parity remain pending. `get_reachable_cells` shares the detached snapshot,
single worker slot, cancellation and publication checks with the goal-directed
preview. Its cost-ordered outward search reuses native movement evaluation and
reports frontier completeness separately from response truncation. The
consumer supplies its allowance in native map units. Consumer Experiment 1C
confirmed the connected integration returned a complete, untruncated set of
118 cells including the origin on Drann Quays at 40 map units. The allowance
does not supply game-system interpretation, and the result does not guarantee
movement legality, player visibility or optimal tactical choice. See the
[spatial query contracts](PROTOCOL.md#native-spatial-queries-ipc-mvp-1d) and
[recorded consumer evidence](CONSUMER-EXPERIMENTS.md#consumer-experiment-1c--native-reachability-validation).

### Event awareness and information delivery

#### Future event subscriptions and independent consumers

MapTool MCP should be a persistent, framework-agnostic integration platform.
It provides communication, access to authoritative MapTool state, tools and
event distribution. Independent consumers discover capabilities and choose
their workflows. Keep AI reasoning, orchestration, scheduling and inference
management outside the core wherever practical.

Consumers should be able to connect without subscribing, discover event
categories and schemas, subscribe or unsubscribe by category, and change
delivery preferences during a session. Pull consumers can retrieve queued
events periodically or on demand. Push consumers can receive notifications
where the client and transport support them. Keep notifications compact and
use existing tools to retrieve authoritative detail within consumer permissions.

Connectivity, subscription state and processing availability are separate.
A connected consumer may be busy, idle or waiting. Push delivery must not
require interrupting active inference. Event delivery frequency, inference
frequency and model residency are independent. A lightweight client can stay
connected and retain event awareness while its model is inactive or unloaded.
Consumers choose polling intervals and inference schedules. They may poll
infrequently when idle, poll more often in exploration or combat, switch
between push and pull, suspend inference or process queued events when there
is meaningful work.

An optional external orchestrator may send authorized wakeup or task-available
messages to specialized consumers. Keep coordination messages separate from
authoritative MapTool events, with attributable origin metadata and controls
on who may send and receive them. The MCP may route messages. Workflow and
inference decisions stay external.

Open design decisions include:

- Queue ownership, ordering, limits and overflow.
- Acknowledgements and delivery guarantees.
- Consumer identity and authorization.
- Disconnection, reconnection and event replay.
- Backpressure and handling busy consumers.
- Coordination message routing.
- Transport support for push and pull.
- Subscription lifetime and persistence.

The shared consumer transport investigation should assess future compatibility
with these requirements within its initial implementation scope. Protocols,
queue implementations, public API names and scheduling mechanisms remain open.
See the [capability index](FIELD-GUIDE-CAPABILITIES.md#future-consumer-discovery)
and [workflow guidance](SKILL-BIBLE.md#future-role-based-workflows).

#### Delivery and shared session boundaries

The delivery principle is **push awareness, pull detail**. Keep native state
maintenance independent of how or when consumers receive information. Future
delivery interfaces should allow consumers to receive targeted, compact event
notifications and request relevant detail, including complete native objects
where supported and authorized. Consumers can use the awareness signals to
decide when further state is useful. Current MCP encounter awareness uses
bounded client polling as described above.
Future delivery should deterministically filter routine native events before
notifying consumers. Actionable GM requests may eventually have acknowledgment
and processing state outside rolling chat history; that and a separate event
listener are proposals in the [administration chapter](FIELD-GUIDE-ADMINISTRATION.md#future-gm-facing-commands-and-ai-assistance).

Future shared-session interfaces should allow multiple consumers to access the
same native connection and synchronized state, each with independent filters
and observation progress. Slow or inactive consumers must be able to recognize
gaps and resynchronize from current authoritative state. Apply authorization
and visibility controls to both events and queries before exposing information
to consumers with differing privileges. Subscriptions, access to a tool's
description and receipt of events confer no execution or mutation authority.
Per-consumer visibility enforcement and shared notification delivery remain
future work. Existing MCP modes serve trusted GM consumers through local
stdio or authenticated loopback HTTP. Each C# MCP host owns at most one active
Java native connection at a time. The HTTP host owns the adapter and credential
across consumer detachment. Only the GM terminal controls its lifecycle.
Stdio retains its initial lazy startup and retires its adapter at EOF.
Explicit connect, disconnect and reconnect operations use the same ownership
boundary as initial lazy startup. Retirement stops new campaign requests,
cancels outstanding requests and revokes the connection's mutation bridge.
Replacement requires verified child cleanup and fresh native authentication
and synchronization. An uncertain mutation outcome blocks further mutations
for the host session pending owner review. Normal host transport termination is
intended to retire the owned adapter; live active-host graceful disposal remains
inconclusive. Persistence across conversations depends on the MCP host remaining
active. Status inspection can lazily start Java. Connection, disconnection,
reconnection, host shutdown, deployment and reload have distinct authorization
and verification boundaries.

## Native mechanics and integration boundaries

- Do not treat conversation history as authoritative mechanical campaign state
  or imply that the in-memory cache survives client process termination.
- Maintain an independent native MapTool protocol library.
- Treat the headless client as a bridge to MapTool, not a replacement execution
  engine. Prefer native synchronization, observation, existing framework
  operations and authoritative reconciliation over duplicating framework
  behaviour or inventing synchronization mechanisms.
- Keep protocol implementation, MCP capabilities, game-system rules, future
  procedural skills, campaign memory and AI orchestration separate.
- Treat MapTool as authoritative for mechanical state it manages.
- Verify mutations against authoritative server responses.
- Prefer deterministic code for calculations and established rules.
- Use AI for judgement, tactics, narrative and interpretation.

Use existing framework operations where supported. Keep rules providers, procedural skills, campaign memory and AI orchestration independently accessible. See the [framework-first roadmap](ROADMAP.md#framework-first-mechanical-execution) for prospective workflows.

Standard MCP discovery already describes the available operations and their
input contracts. Static guides and server instructions provide concise examples
and boundaries from C# without starting the native session or accessing campaign
data. Future progressive tool discovery could expand operation and permission
metadata. Procedural AI skills teach consumers
how to use available tools together in workflows. An optional external rules
provider interprets game-system mechanics and options using its own rules
references and any authorized data obtained through MapTool MCP or other
sources. These independently usable capabilities also support future Robo-GM
and event-driven orchestration without moving rules interpretation or gameplay
decisions into the generic native client. Neither discovery nor workflow guidance
grants authority for the operations described.

### Native Client Functionality Preservation

The headless client adapts existing MapTool client functionality for operation
without a graphical interface. It should reuse native MapTool client behaviour,
protocol operations, macro execution and framework integrations wherever
possible. Functionality that MapTool or its installed frameworks already
provide must remain with those native implementations.

Where graphical interaction is normally required, the headless client should
reproduce the underlying client-side state and operations programmatically.
Examples include maintaining an independent token selection, establishing the
appropriate map and macro execution context, and invoking the native macro
interpreter. The objective is functional equivalence with a normal MapTool GM
client for supported operations.

Execution context belongs to the headless GM client. It must establish and
verify that context immediately before execution, independently of the human
GM's GUI selection. Native MapTool and the installed framework remain
responsible for macro interpretation, mechanics and their resulting chat and
campaign operations. Preserve the existing protocol client, authoritative
state reconciliation and human approval mechanisms.

The owner accepted this direction following the Milestone 7.2 Phase A
investigation. Stage 1 subsequently approved the separate native Java
runtime proof of concept. Further execution integration requires owner review. See [native headless execution
context](PROTOCOL.md#native-headless-execution-context-investigation) for the
confirmed native dependencies and candidate approaches.

### Independent native Java runtime

Stage 1 demonstrated native startup using the pinned MapTool 1.18.9 JAR
and seven-class source overlay. Since Milestone 7.2d, Java has owned the
single persistent native GM connection and campaign model in default mode.
`NativeConsole` manages the child process, checks command syntax and prints
JSON results and events. `NativeAdapterProcess` checks response envelopes and
correlates requests. Consumer-specific result interpretation and authorization
belong at the C# application boundary. The local MCP consumer must be trusted
with GM information. The application has no per-consumer player visibility policy.

The C# console launches Java and waits for readiness over UTF-8
newline-delimited JSON. Responses correlate by request ID; structured
events are accepted concurrently. The Java adapter holds the native
campaign in memory and provides compact query results on demand. C# does
not maintain a second campaign cache in this mode. Session state is
discarded on process exit.

The existing C# protocol library and standalone command paths are
preserved through explicit --legacy-protocol mode for transition and
regression testing. The default C# console delegates MapTool communication to Java without a
second C# socket or per-operation login. Legacy mode uses only the C#
protocol client.

The headless event adapter uses the same native Campaign, Zone, Token and
InitiativeList model methods as the graphical client. The native receiver
enqueues decoded messages on the EDT, which also serves IPC state queries.
This serializes ordered model updates and reads. The compatibility overlay
removes renderer dependencies from model operations where necessary. C#
delivers compact notifications on an ordered asynchronous consumer task,
independent of request correlation.

Native map replacement is also the reconciliation mechanism. A missing token
or ambiguous initiative update requests a native GetZone; state queries are
unavailable while that request is outstanding. A timeout, map removal or
campaign replacement during reconciliation invalidates the session. Unknown
campaign-changing messages and targeted peer execution still fail closed.
The native protocol has no event sequence or revision identifier, so the
session cannot detect every lost, duplicated or reordered application-level
update. A fresh session obtains the initial authoritative campaign.

Selection context, passive runtime services, game-data synchronization,
verified archive preparation and synthetic controlled initialization are
implemented through Increment 5. Ordinary native operation remains passive.
Additional API migration, real framework initialization and general callback
completion require separate approval. See [current runtime disposition](HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition).

#### Application-mode child shutdown

`NativeAdapterProcess` owns the Java process and its redirected stdin,
stdout and stderr. Disposal sends shutdown when the adapter is ready
and waits for actual process exit and reader completion. The response
acknowledges receipt of the request. For connected mode the existing
10-second disposal budget and native disconnection check apply.

If the ready event identifies application mode, the successful
acknowledgement starts a 25-second exit budget. This gives Java's
15-second registration wait the existing 10-second supervisor allowance
for EDT scheduling, cleanup and exit. An acknowledgement may arrive
before the EDT can admit shutdown. If the EDT stays blocked, Java may
emit no deadline diagnostic. The exit budget still bounds the
supervisor's wait before it attempts whole-process termination.

The lifecycle log records the fixed Java deadline reason, the child exit
code and whether the supervisor initiated process-tree termination.
It also records whether Java reported the timeout after late cleanup.
Application mode requires exit code 0 for a graceful shutdown and has
no multiplayer disconnect event. The supervisor's reader and process
verification establishes that the child was reaped and its streams
closed. The outcome and termination metadata describe native cleanup
separately. The supervisor writes selected lifecycle metadata to its
local JSON-lines log and forwards it to stderr. Raw child stderr is
drained without copying arbitrary native messages into the log.

The installed MCP launcher still starts connected mode. The application-mode
integration test uses the same supervisor class and the packaged Java
adapter without building the console. Closing the MCP transport can
trigger disposal through a surviving host. Losing the process that owns
the last writer to Java stdin produces EOF, which starts Java cleanup.
A console detaching while that pipe remains owned does not produce EOF.
A future independent runtime needs a durable owner of the Java process
and a separate attachable control channel for individual controllers.

#### Independent local application owner

[MapTool.RuntimeOwner](../src/MapTool.RuntimeOwner/README.md) is a separate
Windows user-session process that owns an application-mode Java child.
The owner retains the Java stdin, stdout and stderr handles for the entire
application lifetime. A protected same-user named pipe supplies one active
controller session at a time by default. Controller disconnect revokes only that
session. An already dispatched operation retains native ownership and
its previous reply route is discarded. A subsequent controller uses a
fresh session ID and the same Java process. The controller pipe cannot
issue application shutdown. The owner requests shutdown on its private
Java channel and reuses the existing drain and process-exit supervision.

Desktop MapTool also separates application exit from remote connection
loss. Its application frame owns the lifecycle. Headless uses a separate
process owner to preserve that distinction across local controllers.
The production MCP stdio host can attach with `--mcp --runtime-owner`.
It uses its existing tool registration, validation and result projection
with a serial named-pipe request transport. MCP transport EOF or process
exit closes the controller session. The owner keeps Java's private
stdin and handles, and drops any reply for the retired session.
The installed connected-mode launchers continue to own their own Java
children. The interactive console can instead attach with `-console`
and uses the same owner-pipe transport as MCP. Hiding, closing or
leaving an attached console releases only its controller session. The
independent owner and Java can run while no console is open. A subsequent
console or MCP connection gets a fresh session ID. This remains the default sequential handoff. The owner can opt into
two independent controller sessions using `--concurrent`. Controllers
can attach while Java starts and read the owner's latest startup phase.
The Java readiness task gates native requests. Each controller owns its handle and reply route, and
the owner binds observe or operate permission at attachment. There is
one owner-wide command slot with immediate busy responses. Detaching
revokes only that route and does not free native work that has already
been dispatched. Owner shutdown closes admission to both routes before
starting the existing native drain.

A controller can opt into redacted runtime hints with its own bounded
buffer. RuntimeOwner observes native startup phases, campaign events and
confirmed library operations, then sends hints over the attached pipe.
MCP and the console relay them independently of private responses.
After a sequence gap, a controller can read a fresh snapshot through
the same native slot. See the [notification contract](PROTOCOL.md#runtime-notifications)
and [concurrent controller design](CONCURRENT-CONTROLLER-DESIGN.md).

### Offline native mutation safety foundation (MVP 2B)

The default MCP observer remains read-only. MVP 2B established internal
authorization and verification components using synthetic operations against
the pinned 1.18.9 runtime. The foundation at that milestone had no production
mutation IPC, concrete mutation sender, owner interaction workflow or
connected proof.

Use native MapTool operations on the Java connection first. Reuse the
[legacy C# verification sequence](PROTOCOL.md#mutation-verification-cancellation-and-uncertain-outcomes)
from [persistent initiative](../src/MapTool.Protocol/PersistentInitiativeMutations.cs)
and [token operations](../src/MapTool.Protocol/PersistentTokenMutations.cs).
Their transport, frame counters and cache belong to the legacy connection.
Passing a grant to Java alone cannot establish whether a MapTool frame
was written.

The C# host owns the authority to request human approval. Its internal
authorization session binds the approval and handoff callbacks independently
of consumer arguments. A grant is tied to a single immutable proposal,
including session and campaign generation, GM identity, campaign, map,
operation, target, expected state, proposed change, policy inputs and expiry.
The host tracks consumption and outcome and rejects replay or a grant for
another session. The host retains up to 128 proposal records per session
and refuses new grants at capacity to preserve replay protection. Approval
expires after two minutes. The host waits up to 30 seconds for a result
after handoff.

Java owns the native scope and model state. The foundation captures a fresh
map before proposing and refreshes it again after approval, rechecking the
scope, available policy and expected state. Missing policy data or observed
policy changes invalidate approval even if the old values return.
The refresh shares the existing reconciliation boundary and serializes
reads while allowing model events to continue on the EDT. A matching,
current proposal allows one simulated dispatch. Verification compares
subsequent native snapshots with the proposal and distinguishes unsent, verified and
uncertain. As in the C# client, verification allows ten seconds with
200 ms between reads. Repeat a read only while the baseline persists.
Cancellation before dispatch prevents it. After possible dispatch, the
verification result is retained independently of the caller's lifetime.
Ambiguous evidence freezes further grants or dispatches in the affected
session. The result reports activity cursor resets observed before completion.
A late reply can still reset history after cancellation or timeout. Check
the cursor again on the next activity read.

`GetZone` has no request identifier or atomic compare-and-swap. Its snapshot
can precede an already-submitted write. An unsolicited same-map response can
be ambiguous. The map does not establish fresh campaign policy or prove
which client caused a change. Keep initial trials to a single writer and
require independent settled evidence and owner review of uncertainty.
The original internal coordinator cancels its current operation. MVP 2F
binds cross-process cancellation to an individual request.
Framework-dependent movement and initiative operations require separate
approval and validation of operation-specific callbacks and preservation.
See the [native mutation assessment](NATIVE-MUTATION-ASSESSMENT.md#operation-findings)
and [offline safety tests](../src/MapTool.Headless.Java/README.md#offline-native-mutation-safeguards-mvp-2b).

### Isolated synthetic native mutation validation (MVP 2E)

The standalone launcher keeps default offline tests separate from isolated
host validation. The latter exercises two initiative entries at round one
and a synthetic token move, then checks host and fresh passive-client state.
The host uses a hidden desktop runtime without controlling the user's desktop
or verifying a GM GUI. See the [Java adapter README](../src/MapTool.Headless.Java/README.md#isolated-synthetic-native-mutation-validation-mvp-2e)
for invocation and the [mutation assessment](NATIVE-MUTATION-ASSESSMENT.md#mvp-2e-synthetic-only-validation)
for boundaries.

### Offline movement planning (MVP 2D)

Movement shares the approval coordinator with initiative. Proposal
calculation can complete asynchronously, so the model thread stays
available for event processing while [native pathfinding](NATIVE-PATHFINDING.md#persistent-gm-observer)
runs. Each calculation has a six-second deadline, including the worker's
five-second search window. Rechecking after approval cannot extend the
grant. Cancellation retires the pending plan before signalling its worker.
Late results cannot dispatch a move or complete a different request.
The preview slot remains busy until the worker exits.

The [synthetic movement proof](PROTOCOL.md#offline-native-movement-proof-mvp-2d)
retains the original map snapshot locally for revalidation. Approval binds
the target and full before/after token records. At MVP 2D only the test
harness captured movement messages. The default read-only observer still
offers only route preview and inspection.

### Scoped native mutation control (MVP 2F readiness)

The owner can explicitly select a known vanilla, single-writer campaign and
map on a local 1.18.9 host. The C# launch option is
`--mcp --host 127.0.0.1 --port <port> --username <name> --vanilla-single-writer CAMPAIGNID/MAPID`.
The C# application passes the scope to its native child as a private
`--mutation-control CAMPAIGNID:MAPID` argument, requiring MCP observer mode
and the literal loopback host. The IDs are canonical 32-character uppercase
hexadecimal native GUIDs.

Opt-in attests the operating conditions and exposes two additional tools.
Each tool previews by default. A separate execution request obtains a fresh
proposal for one operation. The C# bridge checks the full native evidence and
requests approval in a local interactive Windows dialog. Authority is bound
to the immutable, expiring proposal, including the campaign, map, GM,
operation, exact baseline and proposed state. The child holds that proposal
and consumes the matching grant once. MCP arguments, earlier previews,
observer access and launch attestation convey no individual write authority.
Java sends the approved native message on the existing connection and owns
authoritative verification. C# projects compact evidence and the disposition
to MCP without exposing the private grant exchange or maintaining a separate
campaign cache.

Java pins the initial campaign instance and generation, local GM identity,
map and roster. Eligibility requires present native policy and an explicitly
empty initial add-on advertisement, no later add-on changes, no campaign,
GM or token macro buttons or library tokens, and a fog-free target map.
The roster comprises the local GM and at most one other GM. The owner must
establish the host's agreement to remain passive and the absence of framework
callbacks and other writers. These observable guards cannot establish
exclusivity or detect hidden server behaviour. Permanent scope loss retires
the mutation coordinator. Temporary reconciliation can instead return an
unsent result while the existing uncorrelated read slot drains.

Advancement and movement reuse the 2C and 2D operation implementations.
The bounded native reads and before/after evidence, private control contract,
cursor resets, cancellation and terminal dispositions are described in
[native mutation IPC](PROTOCOL.md#native-mutation-ipc-mvp-2f-readiness).
Cancellation before possible dispatch prevents transmission. After possible
dispatch, independent verification continues while the connection remains
available. An uncertain result retires further writes and requires settled
authoritative evidence and owner review. The native protocol still lacks an
atomic compare-and-swap. Direct updates bypass MapTool's desktop initiative
and movement callbacks. This scope does not authorize framework operations,
fog effects, rule interpretation, automatic retries or restoration.

The isolated end-to-end test path uses the production adapter and private
control protocol through a restricted synthetic loopback transport, with
fixture-specific permissions, independent host observations and fresh join
checks. Its test approval mechanism is outside the production console's
interactive authorization path.

The [2H.8 fixtures](NATIVE-MUTATION-ASSESSMENT.md#synthetic-framework-compatibility-mvp-2h8)
isolate ordinary initialization and gameplay in separate clients. The
[combined fixture](NATIVE-MUTATION-ASSESSMENT.md#combined-synthetic-initialization-and-pursuit-mvp-2h9)
uses one writer for both. It retires the one-time initialization grant
while retaining the exact registered library and its JavaScript state.
The supervisor requires independent host confirmation of the datastore
write before enabling individual gameplay requests. An authoritative map
refresh must preserve that registration. Loss of registration or a change
of campaign invalidates the writer. These controls exist only in the isolated
build. The production adapter keeps its empty add-on requirement for mutations.

The shared native overlay supplies selected-map initiative reads and a closed
frame query. Only isolated fixtures grant headless JavaScript string property
and Boolean state changes. Each scope binds the client, campaign generation
and model thread to an ordered list of up to 128 exact effects. Each effect
checks the map, token, operation, prior value and expected typed value.
The [linked trial](NATIVE-MUTATION-ASSESSMENT.md#linked-synthetic-registration-and-writes-mvp-2h10)
checks changes across several maps. Sequential refreshes can detect stale or
partial results but cannot make these separate messages atomic. A failed or
uncertain effect stops publication. No rollback is implied.

For the [isolated pursuit profile](NATIVE-FRAMEWORK-COMPATIBILITY.md#isolated-deterministic-resource-profile-mvp-2h10b),
resource ordering and exact startup imports are separate checks. The former
is limited to three fingerprinted resource subsets in staged test builds.
The latter requires evidence from the host at each import. Successful
encoding, transport return and a late join with the expected final values
cannot distinguish repeated equal-value imports from an unchanged baseline.
The ordinary connected adapter grants neither initialization nor gameplay
on a framework campaign.

The [adaptive order check](NATIVE-FRAMEWORK-COMPATIBILITY.md#isolated-compatibility-decision-mvp-2h12-r1r3)
hands the same private native datastore snapshot to two fresh offline
consumers. Each derives and tests its own candidate order. The result can
set `offlineQualified` only. It cannot satisfy the connected startup gate.

In the [restricted synthetic pursuit](NATIVE-MUTATION-ASSESSMENT.md#restricted-synthetic-pursuit-mvp-2h12-r2-and-r3),
the test driver compares each proposal with the generated host's independent
expectations before granting one operation. This covers the linked tokens,
fog history key and chat audiences alongside the move or turn. The host
checks the effects before the next grant. This authority exists only in the
isolated test build. The production writer still requires a vanilla session.

## Human authority and incremental development

- Preserve human GM authority to inspect, interrupt, correct and override AI
  actions. Keep AI decisions, deterministic calculations, framework mechanics
  and human adjudication distinguishable.
- Develop incrementally with testable milestones.
- Avoid unnecessary abstractions and speculative implementations.
- Apply proportional discovery and related-function testing during incremental work, with full regression testing at major milestone boundaries as defined in [TESTING.md](TESTING.md#validation-levels).
- Keep MapTool, rules and campaign knowledge capabilities independently
  accessible; persist durable state outside AI conversation context.
- Preserve compatibility with unmodified MapTool installations wherever practical.

Human GM authority and progressive delegation are durable principles. Future
delegation may grow from explicit commands to supervised creature turns,
individual objectives, coordinated encounters and broader campaign activities;
the GM can inspect, interrupt, correct, revoke or take over.

## Future creature awareness and persistence

Future creature awareness and behavioural plans should be recoverable across
initiative rounds, AI context resets and model changes without relying on the
conversation transcript. The storage authority and representation remain open:
MapTool properties, external campaign memory and synchronization between them
must be assessed against persistence, native transmission visibility,
confidentiality, human inspection and override requirements before selection.
Do not assume token UI visibility provides a confidentiality boundary or
choose property names/schema before that investigation.

## Native client map and selection context (7.2f)

The Java adapter owns a current native Zone and lazily constructs one native
SelectionModel per visited Zone instance, on the same EDT as campaign updates
and IPC requests. It initializes the current map from the campaign landing map
or the first available map. Switching maps preserves each surviving zone's
selection. A removed current map leaves an empty context; a replaced zone
gets a fresh model, and replacing the campaign reinitializes the context.
Token IDs remain selected across token updates with the same ID and are
removed when the native token disappears.

C# requests the current context and selection via correlated JSON IPC. The
adapter publishes selection_changed with mapId and tokenIds using the native
SelectionChanged event and context reconciliation. Selections are local to
this process and are not transmitted as campaign mutations. Map switching
uses the native Zone identity without constructing a ZoneRenderer or sending
player map-readiness messages. The adapter's GM-only selection path uses a
small pinned source overlay to avoid a renderer-dependent visibility check
when native ownership already guarantees selection eligibility.

## Native macro inventory (7.2g.1)

Java reads macro buttons directly from the synchronized native Campaign and
Token models on the EDT, under the existing reconciliation and GM-session
guards. The inventory includes campaign and GM panel definitions, token
buttons on all maps, and library-token candidates. The context scope uses
the current map and native selection maintained by the adapter. It includes
campaign and GM buttons, selected-token buttons, and library-token candidates.
The response preserves token ownership, native lookup indexes and button IDs,
including duplicate labels. It omits macro source text and includes explicit
coverage information for unavailable runtime sources.

Selection identifies candidate buttons for a future invocation. An actual
macro invocation also requires a resolver context token, macro location,
trust and runtime dependencies. Global preferences, add-on and built-in library scripts and dynamic functions
remain outside the button inventory. Passive built-in metadata and verified
add-on preparation now have separate coverage. Enumeration invokes neither
active library initialization nor parser execution. C# forwards requests and returns correlated JSON
through the existing persistent IPC channel.

## Native macro inspection (7.2g.2)

The Java adapter resolves an individual macro using its enumerated category,
native lookup index and macro ID, with map and token IDs for token-backed
definitions. Panel ambiguity and stale identities are rejected. Native
button metadata and complete protobuf definitions are detached on the EDT,
including the command text and default-valued fields. Ownership and client
selection are captured from the same synchronized state. The request does
not establish a resolver or initialize the interpreter. Source hints are
lexical candidates and may include comments, strings and generated names.
They support investigation without asserting a complete dependency graph
or conclusive argument, trust or execution requirements.

MVP 1B adds token-scoped inventory and inspection IPC, independent of current
map and selection. These reuse the native lookup index and ID checks and the
source hint scan. Advertised library namespace and version are context for
further investigation without resolving dependencies or loading scripts.
The MCP response includes the full native definition only when requested.

Server-advertised add-on references are tracked separately from the macro
button inventory. Java captures the initial handshake list before normal
framework initialization would begin, and applies subsequent changes on the
EDT. Reference discovery provides asset identity and version without loading
framework scripts. An archive matching the advertised asset key can provide
static source evidence; actual function registration remains a runtime
concern. The implemented asset acquisition preserves the persistent connection and
prepares native resources without invoking registration or initialization callbacks.

## Read-only native add-on asset inspection

Java owns on-demand acquisition of the currently advertised add-on asset.
The request and native asset messages share the EDT, allowing unrelated
campaign events and requests to proceed between chunks. The adapter permits
one active transfer, reuses the native AssetConsumer in the isolated
session directory, and validates size before accepting each chunk. A virtual
thread verifies the native asset digest, archive identity, entry CRCs and
bounded expanded size, indexes text and prepares the native library from
the original file. Completion returns to the EDT. Archive entries remain
in native Asset objects in an isolated, bounded per-library store. The
native AddOnLibrary resource methods resolve those assets through the
scoped lookup. Desktop imports continue using the native global AssetManager.
This avoids publishing assets to existing cache listeners during preparation
and preserves unrelated campaign assets. The temporary assembly is removed.
Prepared objects expire on cancellation, removal, replacement or shutdown.
Terminal asset keys remain recorded for the session to discard delayed
chunks safely; verification must finish before another transfer begins.

C# exposes the correlated request, polling, cancellation and focused script
inspection through the existing persistent IPC. The manifest provides native
public MTScript qualified names and literal registration candidates. Actual
registry state, computed function names and invocation semantics require
runtime evidence. The passive native importer constructs library metadata,
resource mappings and event definitions. The synthetic-only native registration
boundary is described in [controlled registration](HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-registration-boundary-increment-4).

## Execution and interaction authority

The ordinary adapter always reports `executionReady: false`. Its native
selection is client-local and its resolver context, native trust and
impersonation are separate concerns. Java's synthetic coordinator binds
authorization to the exact prepared object, advertised identity, fixture
client, campaign and generation. The native registry, datastore, trusted
add-on JS context and MTScript interpreter provide registration and callback
semantics. The coordinator preserves callback order and waits for completion.
Each synthetic grant requires explicit library approval. In Increment 6A,
its default scope permits ordinary initialization only and requires an
existing native Boolean false first-init flag before registry insertion.
A distinct explicit synthetic lifecycle scope permits the existing lifecycle
failure fixtures. Scope is part of the grant, and a duplicate request cannot
expand it. The local flag is checked through the native datastore at
preflight and native lifecycle boundaries. These checks provide no atomic
guarantee against concurrent change.

The socket-free fixture records and rejects outbound commands. Controlled
native `execFunction` and `execLink` attempts retain phase and target evidence
across EDT scheduling, recheck the grant before dispatch, and prevent readiness.
An external test supervisor bounds isolated JVM execution. Errors and
unresolved interactions block readiness. Campaign replacement, cancellation,
stale references and failures invalidate eligibility. A possibly partial
registration requires a fresh JVM.
Any accepted campaign replacement requires a new JVM for execution, even
before registration begins.
Native local macro-list changes in these tests establish local semantics only.
See the [implemented checkpoints](HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition)
for source locations and evidence.

Read-only queries, local selection, synthetic callbacks, real framework
initialization, peer execution, shared mutations and recovery have distinct
authorization boundaries. Native registration may have shared effects even
when first-init is false. Human authority governs real execution, recipients,
mutation and cleanup. No approved ordinary initialization IPC exists.
Increment 6B.1 permits a connected synthetic fixture to register one fixed
probe archive under ordinary-only authority. The fixture drives the native
client over an in-memory scripted connection. Its transport and server-command
guards restrict outbound traffic to the approved synthetic startup, heartbeat
and runner asset request. Separate observer and runner processes compare
synchronized native campaign and datastore snapshots under repeated synthetic
inputs. This provides evidence of client-model preservation. Server persistence
and live traffic remain unverified. At the 6B.1 checkpoint the fixture had
no ordinary adapter IPC or live launcher.
See [Increment 6B.1](HEADLESS-RUNTIME-INVESTIGATION.md#offline-connected-client-harness-increment-6b1).
Increment 6B.2A adds a restricted test launcher for offline validation and
fixed archive exporter, outside ordinary adapter IPC. Each live action
would use one fresh supervised child, the same guarded native fixture and a
loopback TCP endpoint. Explicit predecessor evidence binds an attempt to the
target, fixed archive and snapshot fingerprint. Local evidence and checksums
are operator-controlled records and provide no independent authentication.
The owner must authorize and review each phase, and OS-level disconnection
must be checked before proceeding. See
[Increment 6B.2A](HEADLESS-RUNTIME-INVESTIGATION.md#restricted-live-probe-launcher-increment-6b2a).
At the 6B.2A checkpoint, authorization excluded live verification, real
framework execution, peer execution, shared mutations and Increment 6C.
The owner separately authorized and accepted 6B.2B and 6B.2C. See the
[current runtime disposition](HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition)
for the historical 6C.3D result and the separately instrumented pursuit test.
