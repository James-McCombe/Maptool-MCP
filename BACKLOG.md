# MapTool MCP — Development Backlog

This document captures planned enhancements, deferred work, architectural considerations and long-term project goals.

Items are not commitments to implement immediately. Scope, priority and implementation details will be reviewed before development begins.

## 1. Project Vision

Develop an independent, headless MapTool client and MCP integration that enables AI-assisted tabletop roleplaying.

The long-term objective is to allow a human GM to participate as a player while an AI GM manages encounters, NPCs, narrative and game mechanics under human supervision.

### Progressive AI Delegation

1. **GM Assistant:** Retrieve game state and execute explicitly requested operations.
2. **Combat Assistant:** Recommend creature actions and tactics for human approval.
3. **Combat Controller:** Execute creature turns and manage initiative under supervision.
4. **Encounter GM:** Manage creature awareness, reinforcements and environmental interactions.
5. **Virtual GM:** Run prepared adventures, encounters, NPC interactions and campaign narrative.

Each stage should provide independently useful functionality.

## 2. Near-Term Development

### Initiative Management

- [x] Milestone 4.3 - Initiative management complete; 256 automated regression tests passed, Release build passed with zero warnings or errors, and final controlled live protocol regression passed 15/15 operations with the original initiative state restored.
- [x] 4.3.1 - Initiative advancement.
- [x] 4.3.2 - Initiative entry addition and removal.
- [x] 4.3.3 - Initiative value editing, including fractional values.
- [x] 4.3.4a - Initiative sorting.
- [x] 4.3.4b - Manual initiative reordering.
- [x] 4.3.5 - Holding state management.

#### Initiative Considerations

- Preserve fractional initiative values, including values such as 13.11.
- Support GM-controlled initiative tie-breaking.
- Preserve the active combatant when sorting.
- Investigate skipped or duplicate turns when initiative order changes during combat.
- Preserve intentional initiative order changes.
- Support native duplicate initiative entries while allowing higher-level safeguards.
- Keep initiative editing and sorting independently accessible.
- Investigate combining related initiative operations into a single verified update.

Holding, Delay and Ready mechanics should be interpreted by the game-system layer rather than the generic MapTool protocol library.

### Combat Protocol Observation

**Target:** Before choosing further outbound combat operations.

- [x] Milestone 5.2a - Authoritative token inspection using one map refresh per
  batch of token IDs. Owner accepted manual live validation; two PF2E tokens
  retrieved using one request (8 ms, 31,321 compressed bytes and 227,787
  decompressed bytes), with clean disconnection. All 274 automated tests passed.
- [x] Milestone 5.2 - Essential battlefield synchronization, native condition,
  property and position semantics, movement preview recognition, and detailed
  unsupported operation diagnostics. All 280 automated tests passed, with
  zero Release build warnings or errors and a clean diff check.
- [x] Milestone 5.3 - Observation and diagnostic improvements complete:
  normal and verbose watch presentation, large property summaries, unchanged
  notification filtering and preservation of all incoming cache updates.
  All 287 automated tests passed (39 focused cases), with zero Release build
  warnings or errors and a clean diff check. Owner live validation passed in
  both modes against the PF2E development campaign, including sustained watch
  and clean Ctrl+C disconnection.
- [x] Milestone 5.4 - Cache reconciliation diagnostic and owner live
  validation complete against the PF2E development campaign. Five
  authoritative map refreshes were completed within one authenticated
  connection. No discrepancies were reported in tracked gameplay fields.
  Six reported differences were limited to notes, gm_notes and gm_name,
  each absent versus empty string for Watchmage and Goblin Chef; the cause
  is unverified and accepted as non-blocking. Token creation, deliberate
  changes to populated GM metadata, and consecutive refreshes without
  intervening gameplay remain validation opportunities, not blockers.
  Retain the hybrid event-maintained cache and authoritative refresh,
  comparison and reconciliation approach; do not add incremental handlers
  solely to eliminate these metadata representation differences.

- [ ] Consider incoming chat channel filtering or duplicate-message suppression. Milestone 6.3a confirmed channel 8 is non-GM and channel 2 is GM, with native GUI-side filtering. Manual PF2E observation received identical combat cards and damage announcements on both channels. Preserve both in current diagnostics.
- [x] Improve watch diagnostics for large property values and assignments where the displayed value did not change (Milestone 5.3; owner live validation passed).
- [ ] Improve lifecycle management for agent-driven watch processes, including bounded execution and verified cleanup.

- [ ] Extend read-only watch diagnostics as needed to observe incoming message types, timestamps, sequence and decoded payloads, including unsupported messages.
- [ ] Connect as a GM to a small disposable PF2E framework campaign and observe one or two rounds of ordinary human-run combat.
- [ ] Correlate observed messages with actions such as attacks, damage, movement, conditions and initiative changes; record initial and final state where useful.
- [ ] Identify already supported, partially supported, unsupported and unobserved effects.
- [ ] Investigate whether existing framework macros can be invoked or only their effects observed.
- [ ] Choose subsequent development priorities from the actual trace rather than a predetermined combat operation list.

During the final 4.3 descending-sort regression, the console logged an
intermediate initiative round transition from 2 to -1 and back to 2. The final
authoritative state was correct, but the cause is unverified. If reproduced,
capture relevant protocol evidence and investigate it as part of this
observation work.

This is exploratory observation, not a formal PF2E test suite. Keep capture game-system independent, exclude authentication and credentials, and keep raw captures and private campaign data out of Git. Review capture visibility and retention before use.

### Proposed Next Integration Milestones

Milestone 6 is approved for incremental implementation. Later integration priorities remain subject to owner review.

#### Milestone 6 — Persistent Interactive Headless Client

- [x] 6.1 — Persistent session foundation. Implemented in the protocol library
  and reused by watch and reconciliation. All 301 regression tests passed
  (22 focused cases), with zero Release build warnings or errors and a clean
  diff check. Owner live validation passed for repeated authoritative
  reconciliation with intervening gameplay, zero differences on repeated
  quiet refreshes, verbose observations, heartbeat maintenance, graceful
  cancellation and remote disconnection. The accepted absent-to-empty
  differences for notes, gm_notes and gm_name remain non-blocking. Committed
  as `6edaead68a12f6af262986f15d15741e222d2178`.
- [x] 6.2 — Interactive read-only commands. Implemented detached map, token and
  initiative queries and an interactive console session with help, status,
  maps, tokens, inspect, initiative, explicit refresh and quit. All 301 tests
  passed, the Release build had zero warnings or errors, and diff check passed.
  Live validation used one `MCP-ReadOnly` authentication/connection for the
  complete read-only command sequence; refresh matched, invalid commands did
  not end the session, and quit closed the TCP connection and client process.
  No campaign mutations were sent.
- [x] 6.3a — Persistent token mutations and outbound chat. All 309 automated
  tests passed, Release build completed without warnings or errors, and the
  controlled live test confirmed four mutations and two no-ops on one session.
  Original coordinates and property value were restored. Four native GM chat
  messages were transmitted; owner GUI observation remains unverified.
  Final refresh matched and disconnect and process exit were confirmed.
- [x] 6.3b — Persistent initiative mutations. All 339 automated tests passed,
  including 34 focused persistent initiative and interactive parsing cases.
  Release build completed with zero warnings or errors and diff check passed.
  One authenticated live session confirmed all seven initiative operations,
  ten mutations and two no-ops, with seven GM chat transmissions. Original
  initiative membership, order, values and holding status were restored.
  Round 1 was unchanged; the active entry advanced from Big Boss Goblin to
  Goblin Chef. Final refresh matched the cache and TCP disconnect and process
  exit were confirmed. The unexplained initial cache difference is a non-blocking
  observation for future integration and reliability validation. Its cause was
  not investigated. Owner GUI chat delivery remains unverified.
- [ ] 6.3c — Combined live mutation validation.
- [ ] 6.4 — Integration and reliability validation.

- [ ] Authenticate once and accept interactive commands while continuously watching incoming events.
- [ ] Reuse MapToolSession operations for the console and eventual MCP interface; retain one-shot commands.
- [ ] Support explicit map/token identifiers, inspection, movement (e.g. move <token-id> 100 200), refresh, initiative operations and clean disconnect.
- [ ] Distinguish command transmission, observed effects and authoritative verification; serialize operations where response correlation requires it.
- [ ] Validate command sequences against a disposable campaign while the owner observes the native GUI.

- [ ] Deferred candidate: classify `SetLiveTypingLabelMsg` as a transient
  event after verifying its native source behaviour.

The future capabilities in later roadmap sections do not change the established
scope of Milestones 6.2, 6.3 or 6.4 and need separate owner approval before
implementation.

#### Deferred Candidate — Token Macro Discovery and Execution

- [ ] Extract native macroProperties from authoritative token DTOs. Live PF2E inspection already exposed macro IDs, indexes, labels, groups, command bodies, tooltips and execution flags.
- [ ] Present available token macros without requiring GUI selection where possible; investigate whether selection is client-local.
- [ ] Observe manual macro execution and correlate chat output and state changes.
- [ ] Investigate where the macro interpreter executes, token context, library dependencies, dialogs and input requirements.
- [ ] Validate one explicitly approved simple macro, then an existing PF2E attack macro; observe results and stop for human adjudication.
- [ ] Do not assume macro discovery implies remote execution support. Defer autonomous tactics and arbitrary macro execution until the mechanism and authority boundaries are understood.

## 3. Developer Testing and Configuration

**Target:** Future developer workflow improvements.

### Local Development Configuration

- [ ] Support an optional local `.env` configuration file.
- [ ] Support host, port, username and GM password configuration.
- [ ] Include a committed `.env.example` containing placeholders only.
- [ ] Exclude `.env` and `.env.local` from Git.
- [ ] Preserve environment variable support.
- [ ] Preserve masked interactive password entry.
- [ ] Ensure credentials are not exposed in logs, exceptions or command-line arguments.
- [ ] Keep configuration loading outside the protocol library.

Proposed configuration precedence:

1. Explicit command-line arguments for non-secret settings.
2. Environment variables.
3. Local `.env` configuration.
4. Application defaults and interactive password entry.

Example configuration:

```ini
MAPTOOL_HOST=127.0.0.1
MAPTOOL_PORT=51234
MAPTOOL_USERNAME=MCP-GM
MAPTOOL_GM_PASSWORD=
```

The `.env` file is intended for local development and testing. It contains plaintext credentials and must never be committed.

Development and normal gaming environments may use different hosts, campaigns and credentials.

### Codex-Assisted Live Testing

- [x] Establish Codex execution of the existing console application against the running development MapTool server.
- [x] Support owner observation of live changes in the MapTool GUI.
- [x] Verify interactive terminal confirmation and owner-scoped mutation authorization.
- [x] Preserve explicit human authorization for campaign mutations.
- [x] Collect authoritative baseline and result snapshots.
- [x] Report protocol results separately from owner GUI observation.

Command execution approval and campaign mutation approval are separate responsibilities.

Do not assume that permission to execute the application authorizes arbitrary campaign modifications.

### PowerShell Convenience Wrapper

- [ ] Investigate an `Invoke-MapTool.ps1` wrapper.
- [ ] Support session-scoped credential caching.
- [ ] Reduce repeated connection arguments.
- [ ] Forward operation-specific arguments to the console application.
- [ ] Provide a way to clear or replace cached credentials.

Review whether this remains necessary after local configuration support is implemented.

The owner currently uses a local `Set-MapToolPassword.ps1` helper to populate the session environment variable through masked input. Review whether to retain or publish a credential-free helper separately.

## 4. Automated MapTool Integration Testing

Develop an opt-in integration test harness that launches a disposable MapTool instance and validates the native protocol against a real server.

- [ ] Support configurable MapTool JAR and Java runtime paths.
- [ ] Investigate unattended server startup.
- [ ] Investigate headless operation and GUI requirements.
- [ ] Use isolated application settings and temporary directories.
- [ ] Use a disposable synthetic campaign.
- [ ] Generate temporary GM credentials.
- [ ] Allocate an available server port.
- [ ] Detect server readiness with appropriate timeouts.
- [ ] Support multiple simultaneous clients.
- [ ] Capture diagnostic output.
- [ ] Clean up processes and temporary files after testing.
- [ ] Ensure the harness cannot interfere with an existing personal MapTool instance.
- [ ] Keep ordinary unit tests independent of the integration harness.

### Compatibility Testing

- [ ] Support testing against multiple MapTool versions.
- [ ] Detect protocol compatibility regressions.
- [ ] Investigate Windows and Linux compatibility.
- [ ] Investigate GitHub Actions integration.

Do not distribute personal campaigns, credentials or the MapTool application JAR through the repository.

## 5. Protocol Reliability and Compatibility

### Concurrent Modifications

Initiative entry/list operations such as sorting replace the complete initiative list with `UpdateInitiativeMsg`; initiative value editing uses indexed `UpdateTokenInitiativeMsg` updates.

The protocol does not currently provide atomic revision or compare-and-swap protection for these operations. Authoritative refreshes detect observable changes before sending, but a residual race remains possible.

- [ ] Investigate stronger concurrency protection if supported by future MapTool versions.
- [ ] Investigate operation coordination between multiple AI clients.
- [ ] Preserve authoritative verification and cache reconciliation.
- [ ] Clearly report uncertain mutation outcomes following timeouts or disconnections.

### Framework Callbacks

Direct protocol initiative updates bypass native UI initiative callbacks.

- [ ] Investigate supported methods of invoking relevant framework callbacks.
- [ ] Investigate framework-specific integration mechanisms.
- [ ] Identify other direct protocol operations that bypass application-level behaviour.
- [ ] Document compatibility limitations.

Keep framework-specific behaviour outside the generic protocol library.

### Campaign Synchronization

- Refresh the client cache, not the AI context: the MCP should know what is
  happening without requiring the AI to know everything that is happening.
  Maintain comprehensive native campaign state in the headless client's
  process-local cache by combining incremental observations with authoritative
  reconciliation. Prefer native synchronization capabilities before adding
  custom synchronization mechanisms. Do not imply durable cache persistence
  across process restarts.
- [ ] Incrementally add selective information retrieval and response
  projections as concrete MCP requirements emerge. Offer compact awareness
  summaries, targeted queries and complete native details on explicit request.
  Perform deterministic filtering, searching, extraction and aggregation in
  software; avoid requiring the AI to process complete campaign or token
  objects for routine questions. Keep response detail independent of protocol
  diagnostics.
- Preserve the distinction between persistent mechanical state and transient
  events that cannot be reconstructed through authoritative refreshes.
- Candidate focused queries include available maps and tokens, current
  initiative participant, creatures within a specified distance, selected
  token properties/conditions/abilities/macro metadata, relevant changes since
  a prior observation, and complete native token details on explicit request.
- [ ] Investigate game-system-specific summaries in separate integrations,
  interpreting framework properties without duplicating existing framework
  mechanics in the generic protocol library.
- [ ] Support persistent bidirectional MapTool sessions that authenticate once and maintain a connection across multiple commands. Combine continuous incoming-message processing with outbound operations, maintain synchronized campaign state, and coordinate mutation execution with authoritative verification. Handle disconnection, stale state and uncertain outcomes while retaining the existing one-shot console commands.
- [ ] Expand incoming campaign updates as needed. Comprehensive incremental
  token operation coverage is deferred; footprint, topology, asset-dependent,
  lighting attachment, macro and presentation updates can use authoritative
  retrieval until further support is justified.
- [ ] Investigate remaining unsupported message types when relevant to approved
  capabilities.
- [ ] Improve cache reconciliation and recovery.
- [ ] Investigate reconnection and authoritative state restoration.
- [x] Distinguish temporary movement previews from committed token positions.

### Synchronization and Execution Strategy

- [ ] Inspect native client source or protocol traces to determine when complete maps are requested and whether periodic reconciliation exists; live synchronization alone does not establish periodic refresh.
- [ ] Use live events for continuity and causality, and authoritative refreshes for resulting state. Consider refresh on reconnect, significant operations, uncertainty and a justified periodic cadence.
- [ ] Prioritize essential persistent changes; classify transient and unsupported events without requiring exhaustive incremental coverage before useful gameplay.
- [ ] Preserve chat and relevant transient events that cannot be recovered from a snapshot. Avoid automatic retries of mutations with uncertain outcomes.

## 6. Spatial Awareness and Movement

Future capability: develop deterministic spatial capabilities that allow AI
clients to understand the map without relying on screenshots. These are not
requirements for Milestone 6.2, 6.3 or 6.4 without subsequent owner approval.

- [ ] Grid size and distance calculations.
- [ ] Radius and proximity queries.
- [ ] Gridless movement support.
- [ ] Game-specific diagonal movement rules.
- [ ] Token size and occupied footprint.
- [ ] Movement range calculations.
- [ ] Reachability and movement options.
- [ ] Pathfinding.
- [ ] Terrain, topology, obstacles and movement costs.
- [ ] Vision-blocking topology.
- [ ] Movement-blocking topology.
- [ ] Walls and doors.
- [ ] Line of sight.
- [ ] Lighting and darkness.
- [ ] Cover and concealment.
- [ ] Reach and attack range.
- [ ] Area-of-effect calculations.

Keep game-specific movement rules separate from generic spatial calculations.
Creature awareness and perception must remain distinct from GM-level spatial
knowledge. Use deterministic calculations to identify relevant candidates;
game-system integrations may interpret movement and perception rules.

## 7. Creature Awareness and Perception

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
example, a Goblin Chef might pursue recovering and cooking a defeated Watchmage
after combat while still prioritizing immediate survival.

Keep three concepts distinct: mechanical state maintained by MapTool and its
framework; creature definitions and capabilities; and individual behavioural
state maintained by the Robo-GM or human GM. Preserve human inspection,
correction and override. Do not choose property names, define a schema or
implement this now. Before placing confidential GM-only information in token
properties, investigate native player-client data transmission and visibility;
UI visibility is not proof of protocol confidentiality.

## 8. Dynamic Encounters and Reinforcements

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

## 9. Game-System Integration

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
and reconcile authoritative state when needed. Macro discovery does not prove
remote execution is supported: investigate native execution semantics,
dependencies and limitations before implementation. Avoid direct property
manipulation when an appropriate framework operation exists.

## 10. MCP Integration

Expose reusable MapTool capabilities through an MCP server.

- [ ] Campaign and map discovery.
- [ ] Token discovery and inspection.
- [ ] Token movement.
- [ ] Token property modifications.
- [ ] Initiative management.
- [ ] Spatial queries.
- [ ] Campaign event retrieval.
- [ ] Token macro discovery and approved execution using the shared persistent session.
- [ ] Encounter state inspection.
- [ ] Clear mutation results and authoritative verification.
- [ ] Appropriate authorization and safety controls.

The MCP server should consume the independent protocol library rather than contain native protocol implementation details.

Keep operations predictable and composable, with stable identifiers, compact
structured outputs and optional detail, and explicit success, failure or
uncertain outcomes. Prefer game-system-independent primitives where practical.

## 11. AI Combat Controller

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

## 12. Adventure and Campaign Knowledge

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

- MapTool MCP: active environment, tokens, mechanical state, initiative,
  macros and active token-associated plans.
- Future NPC MCP: persistent identities, personalities, relationships,
  knowledge and individual histories.
- Future campaign memory: narrative events, factions, locations, quests and
  longer-term world state.
- Future game-system integration: rules and interpretation not already handled
  by existing frameworks.
- Robo-GM: reasoning, decisions, orchestration and human-supervised gameplay.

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

## 13. Human Supervision and Virtual GM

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

## 14. Repository Hygiene

- [ ] Review Git exclusions as new development features are introduced.
- [ ] Exclude personal campaigns, maps, tokens and assets.
- [ ] Exclude local configuration and credentials.
- [ ] Exclude generated build and test artifacts.
- [ ] Maintain upstream protocol schema provenance.
- [ ] Document supported MapTool versions.
- [ ] Maintain licensing and attribution.
- [ ] Introduce release tags when appropriate.

## Architectural Principles

- Refresh the client cache, not the AI context. The headless client maintains
  comprehensive process-local native state independently of AI activity,
  conversation history, model selection or retrieval requests, combining
  incremental observations with authoritative reconciliation.
- MCP exposes compact awareness, targeted queries and complete native details
  on explicit request. Deterministic filtering, searching, extraction and
  aggregation belong in software. Keep protocol diagnostic verbosity
  independent of MCP response detail.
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
- Preserve human GM authority to inspect, interrupt, correct and override AI
  actions. Keep AI decisions, deterministic calculations, framework mechanics
  and human adjudication distinguishable.
- Develop incrementally with testable milestones.
- Avoid unnecessary abstractions and speculative implementations.
- Apply proportional discovery and related-function testing during incremental work, with full regression testing at major milestone boundaries as defined in AGENTS.md.
- Keep MapTool, rules and campaign knowledge capabilities independently
  accessible; persist durable state outside AI conversation context.
- Preserve compatibility with unmodified MapTool installations wherever practical.

### Persistent Creature Awareness

Future creature awareness and behavioural plans should be recoverable across
initiative rounds, AI context resets and model changes without relying on the
conversation transcript. The storage authority and representation remain open:
MapTool properties, external campaign memory and synchronization between them
must be assessed against persistence, native transmission visibility,
confidentiality, human inspection and override requirements before selection.
Do not assume token UI visibility provides a confidentiality boundary or
choose property names/schema before that investigation.

Human GM authority and progressive delegation are durable principles. Future
delegation may grow from explicit commands to supervised creature turns,
individual objectives, coordinated encounters and broader campaign activities;
the GM can inspect, interrupt, correct, revoke or take over.
