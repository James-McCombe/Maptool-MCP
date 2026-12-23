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
Consumers receive compact, ordered awareness signals and retrieve relevant
details on demand. Avoid placing complete campaign snapshots or large token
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
game-system framework. PF2E, D&D, Savage Worlds and other frameworks are
optional integrations. Keep their rules, macros, callbacks and mechanics out
of generic operations unless a capability explicitly depends on an optional
integration.

### Model-independent consumers

Different models and applications use the same discoverable capabilities.
The MCP does not need to know whether a request comes from the main
orchestrator, a combat agent, an NPC agent or another application. The MCP
owns centralized authorization and synchronized state. Consumers own
judgement and decisions about when to call capabilities.

## Current Stage: Reliable MapTool MCP API

The current lifecycle implementation has passed focused automated validation.
Live acceptance phases A and B passed: conversation changes retained the same
C# host, Java adapter and TCP connection; explicit disconnect and reconnect
retained the host and replaced the adapter; unexpected MapTool shutdown
retired Java and explicit reconnection obtained fresh synchronized state.
Phase C confirmed process exit and TCP closure after normal Codex exit, including
with durable logging enabled. The journal preserved startup records but no
shutdown records for the active host, so graceful shutdown remains inconclusive.
Embedded runtime build identity has passed focused offline validation; deployment
and live verification remain outstanding.

Keep this stage active until its outstanding acceptance criteria are resolved.
A future separately approved requirement is session-scoped GM credential
management: support credentials scoped to a connection or session, with safe
acquisition, use and retirement. Existing connections use inherited credentials;
this future requirement does not authorize implementation or storage changes.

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

After lifecycle acceptance, inventory existing generic capabilities, organize
them into useful categories, identify missing functions, and develop reusable
procedural skills for common workflows. Prefer native MapTool functionality
and reuse existing implementations. Keep this stage exploratory until the
capability inventory identifies concrete priorities.

The accepted implementation history remains relevant. This includes macro
discovery and inspection, the native Java runtime and legacy protocol
boundary, read-only observation, token and spatial queries, bounded path
preview, activity and chat retrieval, and static MCP tool guides. See the
[read-only MCP observer](../README.md#read-only-mcp-observer-mvp-1a) and the
[reuse assessment](REUSE-ASSESSMENT.md). Further native runtime development
or overlay expansion retains the separate upstream compatibility assessment
prerequisite. Existing fixtures do not establish real-framework readiness.

## Following Step: Event-Driven Capabilities

Explore native event subscription, deterministic filtering and coalescing,
compact notifications, event-listener consumers, multiple independent
subscribers, on-demand detail retrieval, sequencing and freshness. Do not
pre-plan a large implementation sequence before capability needs and
constraints are better understood.

## Future Direction: Independent AI Consumers

Possible consumers include a main orchestrator, combat AI, NPC AI, an event
listener, a world historian and optional game-system assistants. Robo-GM may
consume the generic MCP API as one future product. No fixed Robo-GM
implementation milestone is established here.

The [reuse assessment](REUSE-ASSESSMENT.md) identifies existing native
capabilities and opportunities to reduce implementation and maintenance work.
An isolated upstream compatibility assessment is a prerequisite to substantial
further native runtime development or overlay expansion. Independent read-only
spatial queries have an offline implementation on the current runtime. Live
verification and subsequent milestones require separate owner authorization. The research records provide source and
test-design references for future decisions.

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

The existing read-only `preview_movement_path` finds a route to a known
destination. A separate read-only `get_reachable_cells(token, movement_budget)`
would let an agent explore options before choosing a destination. It would
return all reachable cells and their costs in compact pages, with paths
available on demand from the same snapshot. Neither query authorizes a move.

For example, a fleeing creature might reach a distant square down a corridor
or a nearer square around a corner. Its agent could compare separation from
all known threats and check whether either route brings it closer to another
enemy. Separate sight observations could help it judge whether the wall breaks
line of sight. The game rules determine cover. The agent chooses the best
escape route. The same search could support pursuit, following, flanking,
retreat and general repositioning.

MapTool 1.18.9's [native A* walker](NATIVE-PATHFINDING.md) searches toward a
specified goal. Assess one bounded outward search sharing the native grid,
footprint, barrier and step-cost calculations. Preserve alternating diagonal
costs and discounted or zero-cost terrain. Define budget rounding, occupancy
and movement policies. Report stale snapshots and incomplete searches
explicitly so an agent can distinguish missing results from unreachable cells.

## Creature Awareness and Perception

The AI GM may have complete knowledge of the map, but individual creatures should only act on information they could reasonably possess.

Creature awareness must be independent of MapTool token sight settings. Enemy token sight may be disabled to prevent revealing areas to players.

### Awareness Model

Potential awareness states:

- Unaware
- Suspicious
- Investigating
- Alerted
- Engaged

These are conceptual states rather than a finalized implementation.

Creatures may transition between states, skip states, retreat or return to normal activities.

### Perception and Environmental Events

- [ ] Passive perception or equivalent derived values.
- [ ] Active perception and searching.
- [ ] Hearing and sound propagation.
- [ ] Visual detection.
- [ ] Creature-specific senses.
- [ ] Noise generated by combat, spells and environmental interactions.
- [ ] Alarm bells, bugles and other deliberate warnings.
- [ ] Effects of distance, walls and closed doors.
- [ ] Communication between creatures.
- [ ] Last known threat positions.
- [ ] Creature-specific knowledge and memory.

Use deterministic calculations to identify potentially affected creatures before involving the AI in behavioural decisions.

### Creature Behaviour

Creature responses should consider:

- Intelligence and instincts.
- Training and discipline.
- Available abilities.
- Current objectives.
- Relationships with other creatures.
- Awareness of threats.
- Self-preservation.
- Environmental circumstances.

Awareness does not automatically imply hostility or combat participation.

### Individual and Faction Knowledge

- [ ] Distinguish GM world knowledge, individual observations and shared faction knowledge.
- [ ] Track territory, relationships, morale, objectives and communication between creatures.
- [ ] Propagate information only through plausible observation or communication; a fleeing scout must actually reach allies to report.
- [ ] Allow intelligent creatures to adapt tactics, retreat, warn allies or prepare defences using existing resources and terrain.
- [ ] Verify that hidden token properties are not exposed through player-client protocol data; UI visibility alone is not a confidentiality boundary.

### Individual Behavioural State (Exploratory)

Future Robo-GM workflows may need active, per-creature behavioural information
that survives initiative rounds, context resets and model changes without
retaining the full conversation. Potential information includes motivations,
current objectives, awareness and known threats, last known threat locations,
and active or unfinished plans with progress or completion status. For
example, a creature with a cooking objective might pursue recovering a defeated opponent
after combat while still prioritizing immediate survival.

Keep three concepts distinct: mechanical state maintained by MapTool and its
framework; creature definitions and capabilities; and individual behavioural
state maintained by the Robo-GM or human GM. Preserve human inspection,
correction and override. Do not choose property names, define a schema or
implement this now. Before placing confidential GM-only information in token
properties, investigate native player-client data transmission and visibility;
UI visibility is not proof of protocol confidentiality.

## Dynamic Encounters and Reinforcements

Allow creatures outside initiative to continue participating in the simulated world.

- [ ] Detect creatures potentially affected by nearby encounters.
- [ ] Allow creatures to investigate disturbances.
- [ ] Allow creatures to warn allies, flee, hide or prepare defences.
- [ ] Support planned and unexpected reinforcements.
- [ ] Track creatures pending entry into combat.
- [ ] Support configurable combat entry policies.

### Proposed Default for Unexpected Combatants

When a creature becomes aware of combat and commits to joining:

1. Determine its response and initiative value.
2. Register it as a pending combatant.
3. Insert it into initiative at the beginning of the next round.
4. Preserve existing combatants' intentional initiative ordering.

This avoids penalizing high initiative rolls when a creature joins after its rolled position has passed.

This is a proposed GM policy, not a universal tabletop rules requirement.

### Time-Based World Simulation

- [ ] Advance off-screen creature activities by explicit in-game elapsed time during rests, searches and other party activities.
- [ ] Persist objectives, pending actions and elapsed time independently of AI conversation context.
- [ ] Interrupt advancement when a player-facing event requires adjudication; do not interrupt merely because an undetected creature observes or waits.
- [ ] Preserve unfinished activities and resume from the actual simulated time.
- [ ] Constrain reinforcements and preparations by established populations, travel time, resources, faction knowledge and terrain rather than spawning opposition arbitrarily.

Prefer event-driven simulation and deterministic eligibility checks over continuous real-time AI processing.

For future independent integrations, the BurguerJohn research includes door
interactions, environmental simulations, follower movement, location layouts and
portals. Layout previews and event-driven NPC behaviour could use authorized
native queries and operations while the consumer retains simulation and campaign
policy. Portal and follower transfers would require verification across both maps
and explicit handling of partial outcomes. Keep the persistent client useful
across game systems and frameworks.

## Game-System Integration

Keep the native MapTool protocol library independent of specific tabletop rulesets.

Potential game-system integrations:

- Pathfinder Second Edition.
- Savage Worlds.
- Additional systems as required.

### Rules and Mechanics

- [ ] Creature and character statistics.
- [ ] Derived statistics.
- [ ] Initiative rules.
- [ ] Action economy.
- [ ] Attack and damage resolution.
- [ ] Saving throws and skill checks.
- [ ] Conditions and status effects.
- [ ] Movement and terrain rules.
- [ ] Spellcasting.
- [ ] Ability usage and resource tracking.
- [ ] Holding, Delay and Ready mechanics.
- [ ] Encounter difficulty evaluation.

Prefer deterministic implementations of established mechanics where practical. Use AI reasoning for decisions requiring judgement, creativity or interpretation.

### Framework-First Mechanical Execution

Prefer invoking existing MapTool/framework operations over duplicating their mechanics. Where available, delegate attack rolls, multiple attack penalties, action consumption, typed damage, resistance and condition processing to the existing framework. Test the integration contract and resulting state rather than reimplementing the framework's rule tests. Keep independent rules providers for interpretation, legal options and mechanics not supplied by the framework. Investigate reusable community rules MCPs before building replacements.

Future framework-first workflows may discover available token macros, inspect
relevant metadata, determine execution contexts and required inputs, execute
appropriate existing macros, observe resulting chat and mechanical changes,
and reconcile authoritative state when needed. Stock MapTool has native peer
macro execution messages, whose invocation context, dependencies and outcome
evidence need further validation before any authorized use by the adapter. Avoid direct property
manipulation when an appropriate framework operation exists.

The [native client functionality preservation decision](ARCHITECTURE.md#native-client-functionality-preservation)
establishes independent programmatic map, selection and macro context as the
direction for supported GM operations. The implemented Java child provides an independent selection model, native
interpreter services and controlled synthetic execution. Real framework effects,
invocation and interactive or combat workflows remain prospective. The accepted
process and connection boundaries are recorded in the architecture. See
[native headless execution context](PROTOCOL.md#native-headless-execution-context-investigation).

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
- [x] Explicit generic connect, disconnect and reconnect operations with a persistent C# MCP host (implemented; focused offline validation and live phases A/B passed; graceful host shutdown acceptance outstanding).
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

The advanced registry design, any additional discovery operations beyond standard
MCP listing and resource reading, and supporting procedural skills or subscriptions
remain future proposals requiring separate owner approval.

## AI Combat Controller

Develop AI-assisted creature turns using authoritative MapTool state and game-system rules.

- [ ] Identify the active creature.
- [ ] Retrieve available actions and abilities.
- [ ] Evaluate visible and known targets.
- [ ] Calculate legal movement options.
- [ ] Evaluate tactical decisions based on creature intelligence and behaviour.
- [ ] Propose actions for human approval.
- [ ] Execute approved actions.
- [ ] Update authoritative mechanical state.
- [ ] Advance initiative.
- [ ] Support manual intervention and recovery.

Initially, the human GM should remain closely involved. Increase autonomy progressively as capabilities become reliable.

### Initial Supervised Combat Loop

- [ ] Observe current initiative, creature state, available macros and relevant spatial information.
- [ ] Select an action within the creature's knowledge and delegated authority.
- [ ] Invoke an existing framework operation where supported; observe chat and refresh authoritative state.
- [ ] Pause for human adjudication of attacks, reactions and damage as required; avoid direct HP edits that bypass typed damage handling.
- [ ] Retain encounter-local observations (e.g. observed resistance) for intelligent tactical adaptation without granting creatures omniscient knowledge.

### Future Procedural AI Skills

Treat AI skills as a future procedural knowledge layer. The client maintains
state, MCP exposes capabilities, frameworks execute mechanics, skills provide
procedural knowledge, and the AI makes decisions. Skills should teach when and
how to use reliable MCP capabilities rather than ask the AI to independently
simulate MapTool, its frameworks or game mechanics.

A future PF2E combat skill could guide a turn through identifying the active
initiative participant; assessing relevant battlefield information; retrieving
individual motivations and active plans; identifying movement, abilities and
macros; selecting actions; executing movement and framework macros; observing
mechanical and chat results; requesting human adjudication when needed; and
continuing or completing the turn. PF2E and Savage Worlds skills may share MCP
capabilities while following different procedures.

Keep compatibility in mind through predictable inputs/structured outputs,
stable identifiers, focused composable operations, compact responses with
optional detail, explicit outcome states and game-system-independent
primitives where practical. Reduced context use, more consistent workflows and
use of smaller or less expensive models for routine play are hypotheses that
require gameplay validation. Do not add skill implementation, loaders, workflow
engines, model routing or skill-specific MCP interfaces to current milestones.

## Adventure and Campaign Knowledge

Maintain narrative and adventure information independently of the native MapTool protocol.

- [ ] Adventure document ingestion.
- [ ] Structured adventure locations and encounters.
- [ ] NPC descriptions and motivations.
- [ ] Secrets and hidden information.
- [ ] Quest objectives.
- [ ] Encounter preparation.
- [ ] Persistent campaign history.
- [ ] NPC-specific knowledge and memories.
- [ ] Player decisions and consequences.
- [ ] Session summaries.
- [ ] Investigate structured campaign memory formats, including Hjarni-style templates.

MapTool remains authoritative for supported mechanical state. External storage maintains narrative and campaign information not represented directly in MapTool.

Treat AI conversation as a reasoning workspace rather than the authoritative
campaign database. Reconstruct relevant working context with focused queries
and persisted active objectives. Keep these conceptual boundaries:

- MapTool MCP exposes the active environment, tokens, mechanical state,
  initiative, macros and any plan data represented in native campaign state.
- Future NPC MCP: persistent identities, personalities, relationships,
  knowledge and individual histories.
- Future campaign memory: narrative events, factions, locations, quests and
  longer-term world state.
- Future game-system integration: rules and interpretation not already handled
  by existing frameworks.
- Robo-GM coordinates human-supervised gameplay, reasons about the situation
  and decides how to act on plans.

Active tokens may represent persistent NPCs while they are in play, but need
not become the permanent repository for all NPC history. Defer cross-system
identity, synchronization, persistence and conflict-resolution design.

### Progressive NPC Development and Persistence

- [ ] Develop initially generic NPCs only as player interaction makes additional detail useful.
- [ ] Persist established names, motivations, attitudes, relationships, favourability, knowledge, promises and other narrative facts as campaign canon.
- [ ] Distinguish temporary attitude from longer-term relationships; exact representation remains open.
- [ ] Retrieve NPC-specific knowledge without granting access to unrelated GM secrets.
- [ ] Investigate stable campaign NPC identifiers independent of MapTool token instance IDs.
- [ ] Persist relevant active token properties to external campaign storage when NPCs leave the active scene and rehydrate them when they return.
- [ ] Define ownership, synchronization and conflict handling between active MapTool state and external campaign records.

Keep frequently needed active state accessible without repeatedly retrieving extensive narrative history. Avoid pre-generating full biographies for every NPC.

### Separate Campaign Memory and Object Management (Exploratory)

- [ ] Experiment with Hjarni-style campaign notes using a small disposable campaign; evaluate useful memory structure, compression and epistemic distinctions before designing an independent local-first campaign memory MCP/repository.
- [ ] Consider human-editable Markdown with structured metadata, stable IDs and rebuildable indexes; do not assume a database is necessary. Distinguish established facts, NPC claims, hypotheses, secrets and retcons.
- [ ] Support selective GM-directed memory capture, contextual reminders and recaps rather than recording every conversation. Human GM determines canon.
- [ ] Model logical locations hierarchically, independently of visual maps; distinguish party location from the GM's inspected map.
- [ ] Explore persistent NPC/object instances, definition versus instance, ownership versus location, parent/child relationships and object-specific lifecycle state (e.g. independently tracked planted bulbs).
- [ ] Keep campaign memory, rules providers, MapTool MCP and Robo-GM orchestration independently accessible. Review persistence, visibility, referential integrity and checkpoint consistency before implementation.

These are future exploration items, not dependencies for the initial combat assistant.

## Human Supervision and Virtual GM

### Supervision Modes

- [ ] Explicit command execution.
- [ ] AI recommendations with individual approval.
- [ ] Supervised automatic creature turns.
- [ ] Supervised automatic encounters.
- [ ] Manual correction of AI decisions.
- [ ] Temporary human takeover.
- [ ] Return control to the AI.
- [ ] Pause and resume automated gameplay.

### Selective Delegation

- [ ] Delegate an individual creature, group, faction or encounter without surrendering control of the entire game.
- [ ] Assign persistent objectives (for example, a surviving patrol member returning to its encampment).
- [ ] Allow delegated creatures to adapt within their knowledge, legal capabilities and assigned authority.
- [ ] Report objective completion, failure or events requiring human intervention.
- [ ] Allow the GM to revoke delegation, change objectives or take over at any time.

### Player and GM Information Separation

- [ ] Separate player-facing information from GM-only information.
- [ ] Avoid unnecessarily revealing adventure secrets to the supervising GM when participating as a player.
- [ ] Allow access to additional information when intervention is required.
- [ ] Maintain appropriate visibility boundaries for AI-controlled players and NPCs.

### Long-Term Gameplay

Allow the human owner to prepare adventures, configure rules and guide the AI GM while participating in the game as a player.

The objective is not to eliminate human involvement. It is to make GM responsibilities progressively delegable.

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
- [ ] Investigate game-system-specific summaries in separate integrations,
  interpreting framework properties without duplicating existing framework
  mechanics in the generic protocol library.

The native persistent session, selective read-only interactive and MCP queries,
and bounded encounter activity polling are available. The accepted 1E extensions
add focused history filtering, property comparisons and recent chat. Additional
projections, filtered push notifications and game-system-specific summaries remain prospective.
Keep transient events and persistent mechanical state distinct.

## Deferred macro discovery and execution

Macro button discovery, inspection and verified archive preparation are
implemented. For remaining real-framework execution requirements and
authorization, see the [deferred candidate in the backlog](../BACKLOG.md#deferred-candidate--token-macro-discovery-and-execution).
