# MapTool MCP â€” Long-term roadmap

Future directions and exploratory ideas require separate owner approval before implementation. See [active backlog](../BACKLOG.md) for near-term priorities and [architecture](ARCHITECTURE.md) for established design decisions.

## Project Vision

MapTool MCP is a generic, game-system-independent API that translates native
MapTool capabilities into discoverable, reusable MCP tools for AI models and
applications. It works with vanilla MapTool and with installations that have
optional frameworks. MapTool remains authoritative for campaign state and
execution.

MapTool MCP provides capabilities. Consumers decide when and why to use them.
It is not a Robo-GM, combat engine or game-system rules implementation.
Robo-GM, combat and NPC decision-making, event listening, world history and
optional rules assistance are possible consumers of the same generic API.
They do not define the MCP product or establish a fixed implementation
milestone.

## Enduring Design Principles

### Push awareness, pull detail

The native client maintains campaign state independently of consumer activity.
Current consumers query bounded, independently readable activity and chat
histories. Future filtered event delivery should provide compact, ordered
awareness signals and allow consumers to retrieve relevant details on demand.
Retention may become configurable within memory and payload limits. Avoid placing complete campaign snapshots or large token
objects in AI context for a small state change. Detect missed events and use
authoritative refreshes when required. A map with hundreds of tokens should
not send all token data merely because one token moved.

### Reuse before rebuilding

Before implementing a capability, inspect MapTool's native functionality,
existing MCP and Java code, and compatible external projects and libraries.
Consider adaptation, backporting and reuse before an independent
implementation. Preserve source provenance, licensing and attribution.

### Generic capabilities before game-specific behaviour

Core MCP capabilities must remain useful with vanilla MapTool and no
game-system framework. PF2E and other frameworks are optional validation
environments. Keep their rules, library interpretation, callbacks and mechanics
out of generic operations. Where a framework test exposes a generic deficiency,
address that deficiency rather than implementing framework-specific behaviour.

### Model-independent consumers

Different models and applications use the same discoverable capabilities.
The MCP does not need to know whether a request comes from the main
orchestrator, a combat agent, an NPC agent or another application. The MCP
owns centralized authorization and synchronized state. Consumers own
judgement and decisions about when to call capabilities.

## Headless integration priority

The current shared startup milestone is HM-02.4. Headless owns
native personal-session startup, GM and roster settlement and final
readiness. MCP integration supports that milestone where a demonstrated
dependency requires it. Additional controller and monitoring capabilities
are deferred for the startup MVP. See the [shared MVP gate](DEVELOPMENT.md#shared-startup-mvp).

## Current Stage: Reliable MapTool MCP API

The current lifecycle implementation has passed focused automated validation.
Live acceptance phases A and B passed: conversation changes retained the same
C# host, Java adapter and TCP connection; explicit disconnect and reconnect
retained the host and replaced the adapter; unexpected MapTool shutdown
retired Java and explicit reconnection obtained fresh synchronized state.
Phase C confirmed process exit and TCP closure after normal Codex exit, including
with durable logging enabled. The journal preserved startup records but no
shutdown records for the active host, so graceful shutdown remains inconclusive.
Embedded runtime build identity passed focused offline validation and P0 live
deployment verification from the published revision. Initial consumer onboarding
succeeded, including runtime identity, GM readiness, map and token inspection.
Graceful shutdown on Codex-owned stdio EOF remains inconclusive in live testing.

Keep this stage active until its outstanding acceptance criteria are resolved.
The core host-scoped GM credential milestone is accepted. See the
[owner-observed acceptance evidence](CODEX-MCP-SETUP.md#host-owned-credential-acceptance).
The owner accepted independent Codex attachment and reattachment to the
same read-only loopback HTTP host and native adapter, including graceful
shutdown from the GM terminal. See
[standalone HTTP owner acceptance](CODEX-MCP-SETUP.md#standalone-http-owner-acceptance)
for evidence and remaining compatibility and validation limits.
The permanent deployment and multi-client milestone is also accepted.
See [everyday HTTP deployment and client acceptance](CODEX-MCP-SETUP.md#everyday-http-deployment-and-client-acceptance)
for the VS Code and desktop local Codex evidence and operating procedure.

The C# MCP host is the persistent API process. Its Java adapter is a replaceable MapTool
connection. Conversation changes should not intentionally disconnect the
native client. A MapTool restart requires fresh authentication and complete
campaign synchronization. Keep the MCP host and MapTool connection lifecycles
separate, serialize transitions, cancel outstanding requests on retirement
and require verified cleanup before replacement.

See the [architecture](ARCHITECTURE.md) and the [native runtime investigation](HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition)
for current implementation and evidence. Automated fixtures do not establish
live acceptance.

## Next Major Step: Capability Development

The [Field Guide and Skill Bible](README.md) inventory existing generic
capabilities, organize them by purpose and document reusable procedures.
Continue with the [consumer feedback loop](CONSUMER-EXPERIMENTS.md): observe
realistic independent consumer tasks, classify concrete gaps, make proportionate
improvements and validate them with another consumer. Prefer native MapTool
functionality and reuse existing implementations. Each experiment and further
implementation requires owner approval. Live shutdown of the Codex-owned
stdio host remains tracked separately from the accepted HTTP terminal exit.

The accepted implementation history remains relevant. This includes macro
discovery and inspection, the native Java runtime and legacy protocol
boundary, read-only observation, token and spatial queries, bounded path
preview, activity and chat retrieval, and static MCP tool guides. See the
[read-only MCP observer](../README.md#read-only-mcp-observer-mvp-1a) and the
[reuse assessment](REUSE-ASSESSMENT.md). Further native runtime development
or overlay expansion retains the separate upstream compatibility assessment
prerequisite. Existing fixtures do not establish real-framework readiness.

## Following Step: Event-Driven Capabilities

The [event subscription and consumer design](ARCHITECTURE.md#future-event-subscriptions-and-independent-consumers)
guides future delivery and external coordination. Evaluate compatibility in the
shared consumer transport investigation without expanding its initial implementation scope.

Explore native event subscription, deterministic filtering and coalescing,
compact notifications, event-listener consumers, multiple independent
subscribers, on-demand detail retrieval, sequencing and freshness. Do not
pre-plan a large implementation sequence before capability needs and
constraints are better understood. Future configurable chat and activity retention must
respect memory and payload limits.

### Future GM administration and assistance

Explore authorized deterministic GM chat or private whisper commands, a common
command registry, discoverable descriptions (`!help`, `!list`, `!status`,
`!version`, `!disconnect`, `!shutdown`), and GM-originated assistance requests.
An independent event listener may route important observations and authorized
requests to interested consumers. Actionable requests need acknowledgment and
processing state independent of rolling chat history. Peer metadata cannot
establish sender authority. Codex conversation waking and automatic host restart
require investigation. These are proposals only; see the
[administration chapter](FIELD-GUIDE-ADMINISTRATION.md#future-gm-facing-commands-and-ai-assistance).

## Future Direction: Independent AI Consumers

Possible consumers include a main orchestrator, combat AI, NPC AI, an event
listener, a world historian and optional game-system assistants. Robo-GM may
consume the generic MCP API as one future product. No fixed Robo-GM
implementation milestone is established here.

The [reuse assessment](REUSE-ASSESSMENT.md) identifies existing native
capabilities and opportunities to reduce implementation and maintenance work.
An isolated upstream compatibility assessment is a prerequisite to substantial
further native runtime development or overlay expansion. Independent read-only
spatial queries have offline and bounded live evidence on the current runtime.
Additional live verification and subsequent milestones require separate owner
authorization. The research records provide source and test-design references
for future decisions.

The headless client implements operations and maintains the working campaign
state needed for efficient interaction. Interfaces expose these capabilities.
AI consumers retrieve focused information and make decisions. Complete native
objects can be retrieved on demand when supported. Consumers need not receive
or retain the full campaign state. Diagnostic logging remains independent from
information returned through AI interfaces.

The client remains independent of MCP transport as practical. Other
applications may eventually use the same client functionality. This direction
does not require a new API abstraction.

## Integration direction

1. Preserve the native Java adapter and independent legacy protocol library,
   with focused compatibility and synchronization work when authorized.
2. Add generic client capabilities as small, explicitly verified increments
   with authoritative server-state checks for mutations.
3. Keep capability discovery, procedural skills, rules integrations and AI
   consumers as separate layers around the generic API.
4. Explore other transports only when a concrete requirement emerges.

### MapTool and framework compatibility

The [Increment 6C wrapper](HEADLESS-RUNTIME-INVESTIGATION.md#isolated-pf2e-passive-observer-6c3ab)
can host a disposable campaign, connect a native client and verify cleanup.
It could support testing newer MapTool releases alongside the known-good
1.18.9 baseline without disturbing existing implementations. Where practical,
keep test orchestration, version-specific runtime configuration and
behavioural scenarios separate so the same scenarios can check authentication,
protocol behaviour, campaign synchronization, framework initialization and
macro execution across versions.

[Controlled comparisons](../BACKLOG.md#compatibility-testing) could isolate
regressions in the headless client, upstream MapTool or a framework. Holding
the client and MapTool versions fixed could also support independent framework
regression testing. Keep 1.18.9 as the supported baseline. A separately authorized
assessment should begin offline with registration and first-write propagation.
Then compare matched client and host versions using the same scenarios and
identify which overlay changes each version still requires.
The [RPTools integration assessment](REUSE-UPSTREAM.md) identifies candidate
changes in model ownership, registration and synchronization. The
[dwizard0 headless assessment](REUSE-HEADLESS.md) provides test-design references
for peer observation, fresh joins and campaign replacement using the existing
isolated wrapper. The ordinary execution gate remains closed and the 6C.3D
connected initialization authorization is spent, so its uncertain write must
not be retried. Any connected comparison, code adoption or runtime upgrade
requires separate approval.

## Spatial Awareness and Movement

Deterministic spatial capabilities allow AI clients to understand the map without
relying on screenshots. The [corrective GM checks](../CHANGELOG.md) confirmed
nearby line and footprint queries. A longer diagonal and geometric sight still
reached work limits. The bounded trusted GM path preview is implemented for
snapped square-grid tokens with native A* enabled through the persistent MCP
session on MapTool 1.18.9. The owner confirmed agreement with
[five GM desktop references](../CHANGELOG.md#mvp-1d4d-desktop-validation).

- [x] Grid size and geometric distance calculations (offline).
- [x] Radius and proximity queries (offline).
- [ ] Gridless movement support.
- [ ] Game-specific diagonal movement rules.
- [x] Token size and supported occupied footprint queries (offline).
- [ ] Movement range calculations.
- [ ] [Reachable destinations within a movement budget](#reachable-destinations-within-a-movement-budget).
- [x] Bounded single-leg square-grid GM path preview.
- [ ] Wider pathfinding support, including other grid types and viewpoints.
- [x] Native terrain, topology and movement cost within the restricted GM preview.
- [ ] Broader movement cost and legality verification.
- [x] Vision-blocking and movement-blocking topology contacts (offline geometric queries).
- [ ] Walls and doors.
- [ ] Full line of sight and player view (offline geometric sight point sample available).
- [ ] Lighting and darkness.
- [ ] Cover and concealment.
- [ ] Reach and attack range.
- [ ] Area-of-effect calculations.

Keep game-specific movement rules separate from generic spatial calculations.
Creature awareness and perception must remain distinct from GM-level spatial
knowledge. Use deterministic calculations to identify relevant candidates;
game-system integrations may interpret movement and perception rules.

The independent spatial milestone provides read-only occupied footprint queries,
geometric distances and areas, segment obstruction checks using native grid, wall
and mask geometry from 1.18.9, and vision context with a bounded geometric sight
sample. A segment result describes geometric obstruction under the current native
policy. A separate [native A* preview](NATIVE-PATHFINDING.md) can find a detour
and report its movement cost. Movement legality, illumination and creature
knowledge remain separate questions.
See [spatial queries](../README.md#spatial-queries-mvp-1d) for the current scope. The
[BurguerJohn assessment](REUSE-BURGUER.md) provides movement and door regression
references, including footprint sweep and topology preservation cases.
This direction also provides native primitives for prospective map, token,
drawing and asset operations, subject to individual authorization and authoritative
verification of each write.

### Reachable destinations within a movement budget

The read-only `preview_movement_path` finds a route to a known destination.
The implemented and live-accepted `get_reachable_cells` operation lets an agent
explore options within a supplied movement allowance, returning bounded
destinations, native costs, optional complete routes and explicit completeness
indicators. Consumer Experiment 1C found 118 affordable cells including the
origin in the Drann Quays scenario. See the [contract](PROTOCOL.md#reachable-cells)
and [consumer evidence](CONSUMER-EXPERIMENTS.md#consumer-experiment-1c--native-reachability-validation).
Neither query authorizes a move. Snapshot paging remains a possible extension.

For example, a fleeing creature might reach a distant square down a corridor
or a nearer square around a corner. Its agent could compare separation from
all known threats and check whether either route brings it closer to another
enemy. Separate sight observations could help it judge whether the wall breaks
line of sight. The game rules determine cover. The agent chooses the best
escape route. The same search could support pursuit, following, flanking,
retreat and general repositioning.

MapTool 1.18.9's [native A* walker](NATIVE-PATHFINDING.md) searches toward a
specified goal. The bounded outward search shares native grid, footprint,
barrier and step-cost calculations, including alternating diagonal costs and
discounted or zero-cost terrain. Stale snapshots and incomplete searches are
reported explicitly so an agent can distinguish missing results from proven
reachable cells. Scenario-specific live consumer validation is complete.
Performance characterization across varied campaign snapshots remains future work.

## Creature Awareness and Perception

Generic distance, topology and observed state can support independent consumer
reasoning. Creature perception, individual knowledge, morale, behaviour and
combat entry policy belong to consumers or rules providers. See the preserved
[external consumer concepts](EXTERNAL-CONSUMER-CONCEPTS.md#creature-awareness-and-perception).

## Dynamic Encounters and Reinforcements

Independent consumers may use authorized native movement, initiative and event
observations to coordinate encounters. World simulation and reinforcement policy
remain external. Generic portal or follower transfers would need native contract
verification across maps and explicit handling of partial outcomes; no such
capability is approved here.

## Game-System Integration

Frameworks are optional validation environments. PF2E tests can expose generic
MapTool deficiencies in connection, state, geometry, macro discovery or native
operation verification. Address the generic deficiency. Game-specific modules,
rules engines, library interpretation, mechanics and skills are outside this
project's roadmap.

### Framework-First Mechanical Execution

Existing native operations remain authoritative. Generic macro discovery and
inspection can expose metadata and raw definitions under authorization, allowing
independent consumers to interpret their meaning. General native execution would
require separate approval and evidence for invocation context, dependencies,
authorization and authoritative outcomes. The historical native selection model,
interpreter services and controlled synthetic execution are recorded in the
[native client decision](ARCHITECTURE.md#native-client-functionality-preservation)
and [native headless execution context](PROTOCOL.md#native-headless-execution-context-investigation).
Real framework effects and public macro execution remain unverified or deferred.

## MCP Integration

The C# MCP process is the API host and owns the Java adapter process. The Java
adapter owns the native MapTool connection and maintains its in-memory
campaign state. Explicit connection management and lazy initial connection
are generic MCP capabilities. They do not depend on a rules framework.

The accepted read-only MCP server, partially verified MVP 1D spatial tools and
accepted MVP 1E focused history tools share one persistent native GM session.
MVP 1F introduced local discovery metadata for 15 read-only tools and
four optional guides. The movement preview extends the catalogue to 16 tools.
The adapter discards a preview if it observes a relevant change during the
search. See [observer usage](../README.md#read-only-mcp-observer-mvp-1a).
The list below includes both established capabilities and potential extensions.

- [x] Campaign and map discovery.
- [x] Token discovery and selective inspection.
- [ ] Token movement.
- [ ] Token property modifications.
- [ ] Initiative management.
- [x] Focused spatial queries (partial live verification).
- [x] Restricted square-grid GM movement path preview ([desktop evidence](../CHANGELOG.md#mvp-1d4d-desktop-validation)).
- [x] Bounded encounter activity retrieval through cursor polling.
- [x] Focused activity filters, observed raw property changes and recent GM chat retrieval (offline).
- [x] Standard MCP tool metadata, server instructions and optional static guide resources (offline).
- [x] Explicit generic connect, disconnect and reconnect operations with a persistent C# MCP host (focused offline validation and live phases A/B passed; live Codex-owned stdio EOF shutdown remains inconclusive).
- [x] Standalone authenticated loopback HTTP with host-owned credentials and adapter lifetime. [Owner UAT](CODEX-MCP-SETUP.md#standalone-http-owner-acceptance) verified Codex attachment, reattachment, and graceful GM terminal shutdown.
- [x] Token macro discovery and inspection.
- [ ] Approved execution using the shared persistent session.
- [x] Encounter state inspection.
- [ ] Clear mutation results and authoritative verification.
- [ ] Appropriate authorization and safety controls.

The MCP server exposes focused native capabilities through the existing C#
application, preserving runtime and authority boundaries. The independent
protocol library continues serving its legacy clients. The current observer
requires an authorized trusted GM consumer and exposes no player-level
filtering or mutation tools.

Keep operations predictable and composable, with stable identifiers, compact
structured outputs and optional detail, and explicit success, failure or
uncertain outcomes. Prefer game-system-independent primitives where practical.

Future event awareness should follow **push awareness, pull detail**. Explore
filtered notifications that convey relevant changes and prompt an authorized
consumer to request focused details on demand. Routine combat observations
should remain compact across many turns. The existing bounded cursor polling
provides a starting point. A consumer refreshes its current view when its
cursor reports a gap. Native state synchronization continues independently
of consumer observations. Future support for multiple authorized consumers
sharing one login should preserve independent observation progress, recovery
and information visibility. Notification delivery, consumer isolation and
shared-login authorization remain design work requiring separate approval.

### Capability Discovery and Registry (Future proposal)

Current discovery lists 16 read-only capabilities and three connection-management tools, with their purpose-grouped titles,
descriptions and input schemas. MVP 1F also provides four static guides through
standard MCP resource discovery and reading. See [tool and guide discovery](../README.md#discover-tools-and-guides-mvp-1f)
for the offline implementation. The guides can be loaded individually without
starting Java. As the catalog grows, an AI should be able to find a relevant tool
by purpose and request its full contract only when needed. A **skill** would
teach a workflow using available tools. Clients could load that guidance on
demand and reuse it across turns.

Capabilities are individual callable operations. Categories group related
capabilities. Skills are reusable procedures for combining capabilities.
Consumers are models and applications that decide when to use capabilities
and skills. For example, `preview_movement_path` is a generic token movement
capability. A `FindBestPath` skill can combine it with target selection,
reachable destination evaluation, authorized movement and authoritative
position verification. Combat, NPC or other consumers can use the same tools
for different goals.

For example, an encounter monitoring skill could obtain a checkpoint from
`get_encounter`, poll `get_recent_activity` using relevant filters, and request
selected properties with `get_token` only when a relevant token changes or
observed value details are incomplete. It could also poll recent chat using
an independent cursor. An activity gap would prompt a fresh encounter read.
This keeps repeated campaign snapshots and unrelated
tool descriptions out of the orchestrator's context.

Illustrative discovery operations include the following.

- List capabilities by category.
- Describe a capability.
- Retrieve its argument and result contract.
- Discover related capabilities.

Future AI skills could reference the registry and explain how to combine
capabilities into reusable workflows. The proposal assigns responsibilities
as follows, including capabilities that remain deferred.

- **MapTool MCP** handles native MapTool connectivity, campaign state and cache,
  focused information retrieval, protocol operations, mutation verification,
  and framework and add-on discovery.
- **Specialized MCPs** handle domain-specific interpretation where appropriate.
  A future independent Rules MCP could consult its own reference sources and
  optionally retrieve authorized, scoped MapTool information to interpret a
  situation. An independent NPC or campaign memory MCP could serve its own
  domain and consumers.
- **AI skills** provide guidance on which capabilities to discover, when and
  how to use them, and workflows and orchestration patterns.

The existing MapTool framework remains responsible for its established
mechanics. Keep PF2E rules engine functionality outside MapTool MCP.

> The MCP owns operational knowledge and capability execution. AI consumers
> discover and orchestrate those capabilities through focused interfaces and
> reusable skills. Detailed native information is retrieved only when required.

The advanced registry design and additional runtime discovery operations or
subscriptions beyond standard MCP listing and resource reading remain future
proposals requiring separate owner approval. The repository Skill Bible is
current documentation, independent of these proposed runtime additions.

## Independent consumer workflows

The [Skill Bible](SKILL-BIBLE.md) documents procedures for combining existing
generic capabilities. The independent consumer owns its intent, rules and tactical
judgment. The previous AI combat controller and supervised GM concepts are
preserved as [external consumer concepts](EXTERNAL-CONSUMER-CONCEPTS.md#ai-combat-controller).

## Adventure and Campaign Knowledge

Durable campaign memory, NPC behavior and narrative knowledge are possible
independent products. The MapTool client retains current synchronized state and
bounded observations during a native session. The earlier campaign knowledge,
NPC persistence and memory proposals are preserved in the
[external concepts archive](EXTERNAL-CONSUMER-CONCEPTS.md#adventure-and-campaign-knowledge).

## Human Supervision and Virtual GM

Human authorization remains mandatory for campaign operations. A future virtual
GM may use the generic API, but its policies, autonomy levels and narrative
supervision are external consumer concerns. See [historical external concepts](EXTERNAL-CONSUMER-CONCEPTS.md#human-supervision-and-virtual-gm).

## Selective information retrieval and synchronization

- [ ] Continue adding selective information retrieval and response
  projections as concrete MCP requirements emerge. Offer compact awareness
  summaries, targeted queries and complete native details on explicit request.
  Perform deterministic filtering, searching, extraction and aggregation in
  software; avoid requiring the AI to process complete campaign or token
  objects for routine questions. Keep response detail independent of protocol
  diagnostics.

- Candidate focused queries include available maps and tokens, current
  initiative participant, creatures within a specified distance, selected
  token properties/conditions/abilities/macro metadata, relevant changes since
  a prior observation, and complete native token details on explicit request.
- Game-specific summaries are external consumer work. Framework-generated
  messages are generic data available for inspection where delivered and retained.

The native persistent session, selective read-only interactive and MCP queries,
and bounded encounter activity polling are available. The accepted 1E extensions
add focused history filtering, property comparisons and recent chat. Additional
generic projections and filtered push notifications remain prospective.
Keep transient events and persistent mechanical state distinct.

## Deferred macro discovery and execution

Macro button discovery, inspection and verified archive preparation are
implemented. For remaining real-framework execution requirements and
authorization, see the [deferred candidate in the backlog](../BACKLOG.md#deferred-candidate--token-macro-discovery-and-execution).
