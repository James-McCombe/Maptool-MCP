# Architecture

## Product definition

This project is a **customized, headless MapTool client with extensible
features exposed through an API, designed to enable AI-assisted interaction
and control of MapTool**. It is intended to behave conceptually like a normal
MapTool client without requiring a graphical interface. MapTool remains
authoritative for campaign state and execution. MapTool MCP is the initial
integration interface, not the identity or limit of the product.

The client implements operations and maintains operational state. Interfaces
expose client capabilities to AI applications and other consumers. AI
consumers choose and request operations, retrieve focused information,
interpret results and make decisions.

Established decisions and design rationale. Mandatory development constraints remain in [AGENTS.md](../AGENTS.md). See [PROTOCOL.md](PROTOCOL.md) for native behaviour and [ROADMAP.md](ROADMAP.md) for future proposals.

## Components and boundaries

- `src/MapTool.Protocol` contains TCP framing, Zstandard compression,
  authentication, protobuf DTOs generated from the pinned upstream schemas,
  snapshot handling, the in-memory cache, persistent session lifecycle,
  and confirmed token and initiative mutation operations.
- `src/MapTool.Console` provides the console entry point, masked GM password
  prompt, command-line options, confirmation prompt and diagnostics.
- `tests/MapTool.Protocol.Tests` contains focused unit and simulated-TCP tests.
- `third_party/maptool/1.18.9` contains the unmodified upstream protobuf
  schemas, the upstream license, schema hashes and provenance record.

The current C# implementation uses MapTool's standard framed TCP protocol
directly, without loading the MapTool JAR, initializing its graphical
interface, or requesting image assets. Campaign state is held in memory;
there is no database or persistent cache. The execution runtime remains an
architectural decision for the next implementation checkpoint.

The headless MapTool client maintains authenticated persistent connections,
monitors incoming events, caches the working campaign and token state, performs
authoritative refresh and reconciliation, and exposes native operations and
focused procedural queries. It can retrieve detailed native objects and
framework information on demand when the protocol supports it. The cache holds
operational state needed for efficient interaction. It is not a duplicate
database of every native object.

The underlying client functionality remains independent of MCP transport as
practical. MCP is the initial interface through which AI applications discover
and invoke capabilities. Other applications and interfaces may consume the
same functionality in the future. This decision does not establish a new API
abstraction or implementation requirement.

AI applications should use focused queries and documented interfaces to
retrieve the information needed for a decision. They do not need to understand
protobuf messages, native protocol details or complete campaign JSON. The
client knows the campaign. The API exposes its capabilities. The AI decides
what to do with them.

The native protocol library and client remain independent of MCP and
game-system-specific functionality. MapTool remains authoritative for
mechanics and execution. Specialized integrations can interpret ruleset data.
Existing MapTool frameworks should execute their established mechanics where
possible. For example, PF2E MTLib already handles attack rolls, damage,
critical damage and resistance calculations. The project should not duplicate
those mechanics in a new rules engine.

Robo-GM is an eventual AI consumer of the client, alongside other AI assistants
and applications. It is not the headless client itself.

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
and seven-class source overlay. Milestone 7.2d makes the C# application
the lifecycle and API boundary. Java is an internal child process and owns
the single persistent native GM connection and campaign model. C# owns
request validation, correlation, result interpretation and consumer
authorization. MapTool remains authoritative for native campaign state.

The C# console launches Java and waits for readiness over UTF-8
newline-delimited JSON. Responses correlate by request ID; structured
events are accepted concurrently. The Java adapter holds the native
campaign in memory and provides compact query results on demand. C# does
not maintain a second campaign cache in this mode. Session state is
discarded on process exit.

The existing C# protocol library and standalone command paths are
preserved through explicit --legacy-protocol mode for transition and
regression testing. The default console path uses only Java. Neither
mode launches the other runtime.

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

Selection context, script callbacks, additional API migration and framework
initialization remain future milestones.
See [Stage 1 results](HEADLESS-RUNTIME-INVESTIGATION.md#stage-1-native-gm-runtime).

## Human authority and incremental development

- Preserve human GM authority to inspect, interrupt, correct and override AI
  actions. Keep AI decisions, deterministic calculations, framework mechanics
  and human adjudication distinguishable.
- Develop incrementally with testable milestones.
- Avoid unnecessary abstractions and speculative implementations.
- Apply proportional discovery and related-function testing during incremental work, with full regression testing at major milestone boundaries as defined in [AGENTS.md](../AGENTS.md#testing).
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
trust and runtime dependencies. Global preferences, add-on and built-in
library scripts, and dynamically defined functions are outside the current
native startup coverage. Enumeration uses neither library initialization
nor parser execution. C# forwards requests and returns correlated JSON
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

Server-advertised add-on references are tracked separately from the macro
button inventory. Java captures the initial handshake list before normal
framework initialization would begin, and applies subsequent changes on the
EDT. Reference discovery provides asset identity and version without loading
framework scripts. An archive matching the advertised asset key can provide
static source evidence; actual function registration remains a runtime
concern. Any future asset acquisition must preserve the persistent native
connection and avoid invoking registration or initialization callbacks.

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

Native initialization authorization is owned by the Java adapter, bound to the
exact prepared native object, advertised identity and current campaign/session
generation. The fixture client has recording/failing commands and no socket.
The existing native library manager, native data store, trusted add-on JS context
and MTScript interpreter own registration and callback semantics. Actual callback
completion determines execution readiness. Campaign replacement, cancellation,
stale references and failures invalidate eligibility; a possibly partial native
registration requires a fresh JVM. The ordinary persistent adapter is passive,
and the synthetic path provides no general execution IPC.
