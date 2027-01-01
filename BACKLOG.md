# MapTool MCP — Active development backlog

Scope, priority and implementation details remain subject to owner approval. Completion history is in [CHANGELOG.md](CHANGELOG.md). Consult [architecture](docs/ARCHITECTURE.md) and relevant [roadmap](docs/ROADMAP.md) sections for future compatibility.

## Current checkpoint

The owner accepted MVP 1A–1C, 1E and 1F, including the property corrections.
MVP 1D acceptance covers the verified spatial improvements and the bounded
GM path preview through 1D.4D. The
[remaining geometry checks](#read-only-spatial-geometry-follow-up) are open.

- [x] MVP 1A — Status, map discovery and encounter inspection through one
  persistent native GM connection.
- [x] MVP 1B — Token discovery, focused property inspection and static token
  macro discovery and inspection.
- [x] MVP 1C — Read-only encounter awareness through bounded cursor polling.
  Live observation verified two owner-performed token moves and an initiative
  turn advance in one session.

The local stdio observer now exposes 16 read-only tools to a trusted GM
consumer. Activity and chat are bounded and process-local. Consumers poll
with their own cursors and refresh current state after an activity gap.
Missing chat cannot be recovered from a campaign snapshot. See the
[observer usage](README.md#read-only-mcp-observer-mvp-1a),
[encounter awareness](README.md#encounter-awareness-mvp-1c) and
[validation history](CHANGELOG.md).

The separate native runtime execution work remains paused at Increment 6C.3D.
Isolated passive observation and offline ordinary initialization passed. The
single authorized connected initialization stopped at the first outbound
update with an uncertain outcome and no fresh observer verification. Its
authorization is spent. Further execution work requires a separate owner
decision. The ordinary native execution gate remains closed. See
[6C.3 validation history](CHANGELOG.md#native-runtime-increment-6c3--isolated-pf2e-validation-paused)
and [the detailed runtime record](docs/HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition).
Historical Milestone 6 below concerns the legacy persistent C# client.

## Secure Multi-Agent Access and Credential Isolation

**High priority.** This independent infrastructure workstream is a prerequisite
for integrating local LLMs and specialized AI agents with MapTool MCP.

- [x] Provide read-only, authenticated loopback HTTP access to one persistent
  MapTool connection across Codex sessions. See
  [standalone HTTP owner acceptance](docs/CODEX-MCP-SETUP.md#standalone-http-owner-acceptance).
- [x] Deploy permanent standalone loopback HTTP and verify shared host access
  from local VS Code Codex and ChatGPT desktop local Codex. See
  [deployment and client acceptance](docs/CODEX-MCP-SETUP.md#everyday-http-deployment-and-client-acceptance).
- [x] Keep the GM password inside the trusted C# MCP host and connection
  component. At host startup, check the existing GM password environment
  variable first and preserve the existing Codex authentication workflow
  without modification. If the variable is absent, obtain the GM password
  through a secure masked dialog; retain it only in host-process memory and
  reuse it automatically across disconnects, reconnections and Java adapter
  restarts. Discard it when the host shuts down. Never persist a manually
  entered password to disk, configuration files or persistent environment
  variables, or expose it through MCP tools, model context, event payloads or
  diagnostic logging. Local LLMs and other MCP consumers must not provide or
  manage MapTool credentials. If authentication fails, allow the GM to retry
  through the masked dialog without disclosing the rejected value; cancellation
  aborts the pending connection attempt cleanly. In a non-interactive host,
  do not block waiting for input: fail the connection attempt with a
  credential-free diagnostic explaining that a password environment variable
  is required. This refines the [session-scoped credential management and
  connection lifecycle requirements](docs/ROADMAP.md#current-stage-reliable-maptool-mcp-api),
  including credential acquisition, use and retirement; keep that roadmap item
  as the lifecycle cross-reference rather than duplicating it here.
  See [owner-observed acceptance](docs/CODEX-MCP-SETUP.md#host-owned-credential-acceptance).
- [ ] Improve low-severity Win32 prompt diagnostics for native failures while
  keeping credential values out of diagnostics.
- [x] Return the structured `authorization_unavailable` result when an
  uncertain mutation blocks a subsequent write, preserving the mutation lockout.
  Accepted in `63cecbf`. See the
  [full C# regression evidence](docs/CODEX-MCP-SETUP.md#structured-mutation-authorization-regression).
- [ ] Investigate the older offline socket-constructor fixture's dependency on
  Microsoft OpenJDK and verify compatibility with the intended Temurin JDK.
- [ ] Update the registered stdio deployment to the current repository location
  through the [normal deployment procedure](docs/CODEX-MCP-SETUP.md#deploy-and-verify-a-registered-mcp-build).
  Confirm the restarted client inherits the user-configured `MAPTOOL_JAVA_HOME`.
- [ ] Establish per-agent tool permissions, data visibility restrictions,
  action authorization, and audit records attributable to each agent.
- [ ] Enforce these safeguards through deterministic code at the authorization
  boundary.
- [ ] Limit initial local LLM testing to restricted read-only capabilities.
- [ ] Evaluate [event subscriptions and consumer session requirements](docs/ROADMAP.md#following-step-event-driven-capabilities)
  separately from the accepted HTTP transport.

Preserve the existing host, Java adapter, campaign cache, event processing,
pathfinding, and tool implementations wherever practical.

Investigation, implementation, deployment, and live testing each require
separate owner authorization.

## Read-only MVP expansion

Keep MapTool 1.18.9, the existing overlay, GM-only stdio session and passive
runtime. This record grants no new implementation, live observation, hosting,
campaign access, compatibility testing, dependency or external code approvals.

| Increment | Scope and disposition |
| --- | --- |
| 1D.1–3 | Footprints, distance and nearby searches matched the GM display. The adjacent line and footprint sweep were clear. Dense topology still needs follow-up. |
| 1D.4A–C | Accepted bounded square-grid GM path preview through the persistent MCP session on MapTool 1.18.9. |
| 1D.4D | Accepted after all five [GM desktop references](CHANGELOG.md#mvp-1d4d-desktop-validation) matched. |
| 1D.5 | Sight and fog settings matched the GM display. The geometric sight sample was indeterminate. Full illumination and player views remain deferred. |
| 1E.1–3 | Accepted property comparisons, independent filtered activity pages and audience-filtered chat. Live checks covered a small edit alongside unchanged large values. The 120 KB and larger cases passed offline. |
| 1F | Accepted SDK discovery for the original 15 read-only tools and four optional guides. |

Reuse the [pinned native APIs](docs/REUSE-ASSESSMENT.md#native-capability-register)
and the existing native event and query paths. This avoids a second geometry
engine or campaign cache. Fixture work concentrates on native edge cases,
scope changes, incomplete information and safe MCP projections. Keep
game-system decisions and procedural skill execution outside the observer.

### Read-only spatial geometry follow-up

The [GM validation](CHANGELOG.md#mvp-1d1f--owner-observation-and-corrective-validation)
left a longer diagonal and a geometric sight sample unresolved. Both reported
`work_limit` for `WALL_VBL` with `union_pairs` estimating 49,632 edge pairs
against a 32,768 limit. This identifies the first exhausted budget. It does
not explain the outcome of any subsequent retry.

- [ ] Reproduce both cases offline with dense map and token masks. Determine
  which contours the movement and full-sight queries retain and where work
  stops. Preserve native wall, hole, boundary and movement-policy semantics.
  Keep processing bounded and return unknown when a result is incomplete.
- [ ] Compare clear and blocked segments, the longer diagonal and a clear
  center line whose swept footprint clips an obstacle against the desktop.
  Include a token spanning multiple cells. Verify geometric sight with known
  obstructed and unobstructed points. Keep movement legality, illumination and
  player perception separate from these geometric results.

Any live follow-up needs separate approval and a bounded read-only session.
Follow the [GM and player checks](AGENTS.md#live-development-server-testing).

## Reuse-first development priorities

The [reuse assessment](docs/REUSE-ASSESSMENT.md) records the native capabilities
and external source evidence behind these priorities. The assessment and this
backlog do not authorize implementation, code incorporation, dependency changes
or test execution. Retain MapTool 1.18.9 as the supported baseline.

### Native runtime prerequisites

- [ ] Complete a separately authorized isolated upstream compatibility
  assessment before substantial further native runtime development or overlay
  expansion. Compare a fixed upstream development revision against the pin,
  including library lifecycle, data storage and publication, model threading,
  schemas, handshake, Java dependencies and native desktop interoperability.
  Evaluate each overlay change for possible removal, continued need or changed
  semantics, preserving passive startup, explicit context and effect controls.
  Use a matched client/server pair in any separately approved connected tests.
  Compare with the existing baseline before seeking a decision on adoption or
  selective backports. See [upstream findings](docs/REUSE-UPSTREAM.md).
- [ ] If separately authorized, investigate the uncertain first outbound write
  in 6C.3D using existing evidence and an offline synthetic reproduction.
  Trace script write, notification pairing, encoded-frame comparison, dispatch
  and completion. The baseline flag was present and false. Compare absent
  namespace, missing flag, true and false cases independently. No fresh
  observer verified the outcome. Upstream changes do not establish the cause
  of this failure. No connected retry is authorized.

### Independent read-only spatial opportunities

- [x] Implement occupied-cell inspection using native grid and token footprint
  calculations. Cover square grids, both hex parities, offsets, negative
  coordinates, large and unsnapped tokens, gridless maps and unsupported grids.
- [x] Inspect straight segments and swept footprint rectangles for native
  mask, wall and terrain contacts. A clear segment cannot establish legal
  movement. See [spatial queries](README.md#spatial-queries-mvp-1d).
- [ ] Compare boundary contact, moving-token exclusion, wall changes and
  other movement policies with the desktop in a separately approved session. See
  [movement cases](docs/REUSE-BURGUER.md).
- [x] Preview a single route and its cost for a snapped square-grid token
  using the [adapted native A* walkers](docs/NATIVE-PATHFINDING.md#persistent-gm-observer).
  The GM preview takes explicit movement inputs and excludes fog.
- [ ] Evaluate other grids, viewpoints, waypoint legs and movement policies
  against independent desktop cases. Keep movement execution and rules
  interpretation separate from route preview.
- [ ] Assess [`get_reachable_cells(token, movement_budget)`](docs/ROADMAP.md#reachable-destinations-within-a-movement-budget)
  as an independent read-only search. Keep `preview_movement_path` for a
  known destination. Reuse native geometry and costs to list all reachable
  cells within a map-unit budget, with compact pages and paths on demand.
  Define occupancy and movement policies and flag stale or incomplete results.
  A fleeing agent could compare a distant square with a nearer one behind a
  wall, checking other threats, sight and possible cover separately. Tactical
  choices and permission to move remain outside the search.
- [x] Inspect native sight configuration, attached lights, separate global
  and token fog histories, and point samples of geometric token sight.
- [ ] Defer the illuminated view and player visibility. Resolve the native
  `ZoneView` listener lifetime, viewpoint, ownership and lighting workload
  first. Compare results with the desktop using explicit view inputs.

### Future environment authoring

- [ ] Evaluate native map, token, asset,
  drawing, mask and wall operations and the external door, portal and scene
  regression examples. Preserve unrelated state and verify individual effects,
  including partial failure. Keep layout plans, environmental simulation,
  encounter orchestration and external agents in separate integrations.
  See [native capability register](docs/REUSE-ASSESSMENT.md#native-capability-register)
  and [desktop MCP evidence](docs/REUSE-BURGUER.md).

## MCP forward compatibility

These considerations describe future direction and carry no implementation
authorization or change to milestone priorities.

- Keep one persistent connection responsive to native events and authorized
  tool requests. Support vanilla MapTool and campaigns using different
  frameworks without requiring a particular ruleset.
- **Push awareness, pull detail.** Explore compact, filtered notifications of
  relevant changes, with focused queries for further detail and complete
  native objects where supported and necessary. Keep campaign state and event
  processing independent of model activity and bound the information entering
  AI context.
- The current SDK lists tools and schemas and serves four optional guides.
  Consider a searchable catalog only if tool selection outgrows this approach.
  Keep future procedural skills and their execution with consumers.
- Explore independently tracked consumers sharing the same MapTool connection,
  including separate event filters, checkpoints and visibility
  boundaries. Distinguish retained observations from current authoritative
  state and provide explicit gap, reconnection and recovery behavior. The
  current trusted-GM stdio observer provides cursor polling, with future push
  delivery, consumer subscriptions and player-level filtering still deferred.
  See the [future subscription and consumer design](docs/ARCHITECTURE.md#future-event-subscriptions-and-independent-consumers)
  for delivery choices and open queue and replay decisions.
- Keep Robo-GM orchestration and agents, game-system rules providers and
  campaign memory independently accessible as separate future projects. See
  [MCP integration](docs/ROADMAP.md#mcp-integration) and
  [campaign memory](docs/ROADMAP.md#adventure-and-campaign-knowledge).

## Milestone 6 — Persistent interactive headless client

Milestone 6 was approved for incremental implementation and completed in 6.4c. Subsequent integration priorities remain subject to owner review.

- [x] 6.1 — Persistent session foundation.
- [x] 6.2 — Interactive read-only commands.
- [x] 6.3a — Persistent token mutations and outbound chat.
- [x] 6.3b — Persistent initiative mutations.
- [x] 6.3c — Combined live mutation validation (see [validation history](CHANGELOG.md#milestone-63c--combined-persistent-session-mutation-validation)).
- [x] 6.4 — Integration and reliability validation (completed in 6.4c).

Milestone 6.4b.1 remediation: audit finding F1 (case-insensitive native
property-name matching) is implemented and validated, including the persistent
authoritative concurrency rejection scenario. At that checkpoint Milestone 6.4 remained open for
its remaining reliability work. See [validation history](CHANGELOG.md#milestone-64b1--native-property-matching-correctness).

Milestone 6.4b.2 remediation: findings F2 (post-transmission uncertainty)
and F5 (pre-transmission failure classification) are implemented. Persistent
mutations retain local write progress and distinguish failures before any
write starts from uncertain outcomes after transmission may have begun.
See [validation history](CHANGELOG.md#milestone-64b2--transmission-and-uncertainty-classification).

Milestone 6.4b.3 remediation: finding F3 (verified result preservation) is
implemented and validated. Persistent mutation results retain detached campaign observations
captured during reconciliation, including no-op and declined outcomes.
Current-state queries still require an active session. Findings F4, F6, F7
and F8 remained outside that remediation and were completed in 6.4b.4/c. See
[validation history](CHANGELOG.md#milestone-64b3--verified-result-preservation).

Milestone 6.4b.4 remediation: findings F4 (cancellation versus timeout),
F6 (interactive session termination reporting) and F8 (recoverable command
validation) are implemented and validated. Caller cancellation retains its classification
and token, while actual deadlines retain timeout classification. Interactive
input is cancellable, terminal session failures are observed, and known
argument and target validation failures permit further commands. F7 remained
open at that checkpoint and was completed in 6.4c. See
[validation history](CHANGELOG.md#milestone-64b4--cancellation-and-interactive-console-lifecycle).

Milestone 6.4c completed F7 receive-loop fairness and F9 integration verification.
The existing channel-2 GUI visibility evidence applies to final integration
verification. See [validation history](CHANGELOG.md#milestone-64c--receive-loop-fairness-and-final-integration-verification).

The legacy C# client authenticates once and accepts interactive commands while
watching incoming events. Its persistent session supports explicitly identified
maps and tokens, inspection, movement, refresh, initiative and clean disconnect.
One-shot commands remain available. The read-only MCP observer uses the native
Java session separately.

Established operation requirements and completed milestone validation:

- Preserve the distinction between command transmission, observed effects and authoritative verification; serialize operations where response correlation requires it.
- [x] Validate interleaved mutation and query sequences against the disposable development campaign through one authenticated session.
- [x] Obtain owner confirmation of native GM/player chat visibility. The single channel-2 test in 6.4b.4 was visible in the GM GUI and absent from the player GUI.
- [x] Complete 6.4 integration verification using the existing owner-observed channel-2 evidence. Further GUI compatibility observations remain separate future work.

- [ ] Deferred candidate: classify `SetLiveTypingLabelMsg` as a transient
  event after verifying its native source behaviour.

The future capabilities in [roadmap](docs/ROADMAP.md) do not change the established
scope of Milestones 6.2, 6.3 or 6.4 and need separate owner approval before
implementation.

Milestone 6.3b recorded an unexplained initial cache difference accepted as non-blocking for that milestone. It did not recur in 6.3c, whose initial and final cache comparisons and final baseline comparison matched. Retain the earlier observation for future reliability validation because its cause remains unknown. Owner GUI chat visibility was subsequently observed in 6.4b.4.

## Initiative reliability considerations

Milestone 4.3 and its child milestones are complete. See [initiative validation](CHANGELOG.md#milestone-43--initiative-management).

- Preserve fractional initiative values, including values such as 13.11.
- Support GM-controlled initiative tie-breaking.
- Preserve the active combatant when sorting.
- Investigate skipped or duplicate turns when initiative order changes during combat.
- Preserve intentional initiative order changes.
- Support native duplicate initiative entries while allowing higher-level safeguards.
- Keep initiative editing and sorting independently accessible.
- Investigate combining related initiative operations into a single verified update, including possible orchestration of editing and sorting at the GM layer.

Holding, Delay and Ready mechanics should be interpreted by the game-system layer rather than the generic MapTool protocol library.

## Combat protocol observation

**Target:** Before choosing further outbound combat operations.

- [ ] Consider incoming chat channel filtering or duplicate-message suppression. Milestone 6.3a confirmed channel 8 is non-GM and channel 2 is GM, with native GUI-side filtering. Manual PF2E observation received identical combat cards and damage announcements on both channels. Preserve both in current diagnostics.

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

Milestone 5.4 accepted the absent-versus-empty GM metadata differences as non-blocking; retain the hybrid cache, comparison and reconciliation approach. Do not add handlers solely to eliminate those representation differences. Token creation and deliberate edits to populated GM metadata remain validation opportunities. Quiet consecutive refreshes were subsequently validated in 6.1.

## Protocol reliability and compatibility

### Concurrent modifications

- [ ] Investigate stronger concurrency protection if supported by future MapTool versions.
- [ ] Investigate operation coordination between multiple AI clients.
- [ ] Preserve authoritative verification and cache reconciliation.
- [ ] Clearly report uncertain mutation outcomes following timeouts or disconnections.

### Framework callbacks

- [ ] Investigate supported methods of invoking relevant framework callbacks.
- [ ] Investigate framework-specific integration mechanisms.
- [ ] Identify other direct protocol operations that bypass application-level behaviour.
- [ ] Document compatibility limitations.

Keep framework-specific behaviour outside the generic protocol library.

See [initiative operations](docs/PROTOCOL.md#initiative-operations) for the established callback and concurrency limitations.

### Campaign synchronization

- [ ] Expand incoming campaign updates as needed. Comprehensive incremental
  token operation coverage is deferred; footprint, topology, asset-dependent,
  lighting attachment and presentation updates can use authoritative
  retrieval until further support is justified.
- [ ] Investigate remaining unsupported message types when relevant to approved
  capabilities.
- [ ] Improve cache reconciliation and recovery.
- [ ] Investigate reconnection and authoritative state restoration.

### Synchronization and Execution Strategy

- [ ] Inspect native client source or protocol traces to determine when complete maps are requested and whether periodic reconciliation exists; live synchronization alone does not establish periodic refresh.
- [ ] Extend the established event-driven and authoritative reconciliation approach as needed. Consider refresh on reconnect, significant operations, uncertainty and a justified periodic cadence.
- [ ] Prioritize essential persistent changes; classify transient and unsupported events without requiring exhaustive incremental coverage before useful gameplay.
- [ ] Preserve chat and relevant transient events that cannot be recovered from a snapshot. Avoid automatic retries of mutations with uncertain outcomes.

The persistent bidirectional session and distinction between movement previews and committed positions are implemented. MVP 1A–1C provide initial selective, read-only MCP retrieval and activity polling. Broader retrieval and awareness remain future work. See [MCP integration](docs/ROADMAP.md#mcp-integration).

## Milestone 7 — Native macro capabilities

### Milestone 7.1 — Token Targeting and Macro Discovery

- [x] Extract native macroProperties from authoritative token DTOs, and expose focused token, campaign and GM macro discovery and inspection.
- [x] Support session-local token targeting, library token candidates and advertised add-on library references.
- [x] Validate discovery and individual definitions against the shared development server using read-only queries.
- [x] Owner validated Milestone 7.1, as confirmed in the Milestone 7.2 request. See [native macro discovery](docs/PROTOCOL.md#token-targeting-and-macro-discovery).

### Milestone 7.2 — Native Macro Execution

- [x] Phase A: investigate GUI macro execution, native peer execution messages, runtime context, framework dependencies and available outcome evidence.
- [x] Owner accepted Phase A and approved the [native client functionality preservation decision](docs/ARCHITECTURE.md#native-client-functionality-preservation).
- [x] Investigate native client-local selection, current map, macro ownership, execution context, interpreter and runtime reuse. Confirmed `SelectionModel` and native selection functions; the existing interpreter and client startup also depend on the renderer, frame and runtime services.
- [x] Owner approved Stage 1 of the separate native Java runtime proof of concept. See [native headless execution context investigation](docs/PROTOCOL.md#native-headless-execution-context-investigation).
- [x] Stage 1: initialize the pinned native runtime in an independent, display-free GM process and receive the initial campaign; validate the bounded read-only connection and shutdown against the development server. See [Stage 1 results](docs/HEADLESS-RUNTIME-INVESTIGATION.md#stage-1-native-gm-runtime).
- [x] Stage 1 owner review approved persistent C#/Java integration (7.2d).
- [x] 7.2d: persistent Java process, correlated NDJSON, read-only native queries, asynchronous event delivery and single-connection live validation.
- [x] 7.2d owner review approved native incremental campaign event synchronization (7.2e).
- [x] 7.2e implementation: native campaign/map/token and initiative updates, compact IPC notifications, focused token and initiative queries, and targeted map reconciliation.
- [x] 7.2e owner acceptance: approved 7.2f native map and selection scope.
- [x] 7.2f implementation: native per-map SelectionModel, independent map context, correlated selection requests and native selection events.
- [x] 7.2f live selection validation: verified map switching, single/multiple selection, clearing and owner-observed GUI independence.
- [x] 7.2f owner acceptance: approved 7.2g.1 read-only enumeration.
- [x] 7.2g.1: enumerate synchronized native campaign, GM and token macro buttons, including library-token candidates and selection context, through persistent Java/C# IPC. Automated and read-only live validation completed. See [native macro enumeration](docs/PROTOCOL.md#native-macro-enumeration-ipc-72g1).
- [x] 7.2g.1 owner acceptance: approved autonomous read-only macro discovery and inspection.
- [x] 7.2g.2: inspect a scoped native macro identity and return the complete synchronized button DTO, ownership, selection context and conservative source hints. Automated and read-only live validation completed.
- [x] Read-only framework dependency discovery: expose advertised add-on identities and synchronize reference changes. Match the live PF2E asset hash to the local MTLib archive, inspect its manifest and registration sources, and compare lexical dependencies from all 215 live buttons without registration or invocation.
- [x] Native read-only asset retrieval and script inspection: bounded asynchronous native transfer, identity/digest validation, static archive metadata and individual script source inspection without framework initialization. Validated against the PF2E development server.
- [x] Native runtime Increment 1: passive services and safe build harness.
- [x] Increment 2: passive game-data synchronization.
- [x] Increment 3: verified native library preparation and scoped assets.
- [x] Increment 4: controlled registration, native callback completion and failure lifecycle on synthetic socket-free fixtures.
- [x] Increment 5: semantic and presentation adapters on synthetic fixtures.
- [ ] Resolve real framework-registered functions, invocation context and actual shared effects under separate authorization. The synthetic fixture registry tests do not establish compatibility with real PF2E initialization.
- [x] Subsequent Increment 6A–6C.3C controlled synthetic and isolated PF2E preparation, passive observation and offline ordinary initialization. The earlier [runtime specification](docs/HEADLESS-RUNTIME-INVESTIGATION.md#incremental-implementation-specification-proposed) is historical. See the [validation history](CHANGELOG.md) for the individual approvals and results.
- [ ] Increment 6C.3D connected PF2E ordinary initialization verification remains paused after the single authorized attempt returned an uncertain outcome. See [current disposition](docs/HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition).
- [ ] Implement and test an authorized harmless macro in an independent native GM execution context, verifying token selection, native output and independence from the human GM's selection. Test macro creation/modification requires owner authorization.
- [ ] General execution API, real-execution authorization, result handling and further live validation remain pending an approved implementation design. The passive console and synthetic initialization gate are implemented. See [Phase A](docs/PROTOCOL.md#native-macro-execution-investigation).

## Deferred development candidates

### MCP-EXP-01 — AI operational helper guide

Start with searchable repository documentation. Use stable identifiers, versioned evidence, cross-references and explicit limits for operating boundaries, native function discovery and semantics, validated examples, MTScript recipes, gameplay scenarios, diagnostic alternatives, framework knowledge and GM, Player and companion roles. Teach agents to discover authoritative runtime information. Link to the [Headless canonical index](../Headless%20MapTool/docs/native-function-index/README.md) and [Headless exploratory backlog](../Headless%20MapTool/BACKLOG.md#deferred-native-geometry-and-exploratory-evidence) for native semantics and geometry. Use the [expedition porter evidence](docs/scenarios/AI-COMPANION-PORTER.md) as the first scenario candidate. Defer dedicated retrieval infrastructure until repository documentation proves insufficient.

### MCP-EXP-02 — Authenticated Player sessions and AI companions

Keep MCP v1 scoped to the GM helper. Reuse the existing native role and credential work for later authenticated Player and companion scenarios. Candidates include porters and hirelings with different levels, stats and daily wages, personality and survival decisions, loans and reuse of captured equipment, physical treasure containers and inventory transfers, abandoning gear under threat, uncontrolled mounts and pack animals reacting to danger, tethered animals attempting escape, persistent experiences and relationships, event-driven decisions, and AI Player characters for playtesting. The AI supplies intent. MapTool and the applicable game framework authorize actions and resolve mechanics under native ownership, visibility, macro trust and server permissions. AI-controlled participants receive only their authenticated role.

Keep native connectivity, connected-session acceptance, versioned development runtime packaging and credential improvements ahead of these candidates. Reuse [secure controller attachment and credential lifecycle](#secure-multi-agent-access-and-credential-isolation), including shared RuntimeOwner session observation. Track native password generation, password files, Easy Connect and public-key authentication under the existing Connect work. Keep remaining File menu operations, HM-07 function help and wildcard discovery, and predictive console autocomplete on the [Headless roadmap](../Headless%20MapTool/BACKLOG.md#near-term-native-application-follow-ups). Reuse [native macro discovery and execution](#milestone-7--native-macro-capabilities) for macro and library qualification and [existing upstream prerequisites](#native-runtime-prerequisites) for integrated Desktop and Headless compatibility. Regional travel depends on HL-EXP-03 and HL-EXP-04. MCP consumes native geometry and framework travel rules.

The following work remains deferred, with no authorization implied.

### Deferred candidate — Standalone MapTool MCP desktop launcher

- [ ] Explore a Windows desktop application and shortcut that let end users
  launch and operate MapTool MCP without Codex, PowerShell, or manual
  environment variable configuration. Provide basic MapTool connection
  settings and reuse [MCP-managed credential acquisition](#secure-multi-agent-access-and-credential-isolation).
- [ ] Provide connect, disconnect, reconnect, and graceful shutdown controls,
  an option to minimize to the Windows system tray, and current connection,
  synchronization, and listener status.
- [ ] Show a bounded, timestamped log of recent operational events, including
  host startup, connection attempts and successes, disconnects, reconnect
  requests, authentication outcomes, listener connections, and shutdown.
  Consume existing [structured lifecycle events](docs/CODEX-MCP-SETUP.md#durable-lifecycle-evidence)
  and show only safe event summaries that exclude credentials and sensitive
  payloads. Keep the launcher log separate from the deferred comprehensive
  MCP Activity Monitor. Both can use the same underlying activity infrastructure.
- [ ] Preserve the existing headless and Codex launch workflows. Investigate
  [shared consumer transport and access control](#secure-multi-agent-access-and-credential-isolation)
  when the launcher needs to serve multiple consumers. Consider installer and
  upgrade support as follow-up work.

UI framework and dependency decisions are deferred.

### Deferred candidate — Token Macro Discovery and Execution

- [x] Native archive assembly, verified import preparation and static script discovery completed. Actual real-framework registry, argument contracts and execution effects remain open.
- [ ] Observe manual macro execution and correlate chat output and state changes.
- [x] Investigate where the macro interpreter executes, token context, library dependencies, dialogs and input requirements. Synthetic context and presentation paths are validated. Broader renderer, asynchronous interaction and real-framework compatibility remain open.
- [ ] Validate one explicitly approved simple macro, then an existing PF2E attack macro; observe results and stop for human adjudication.
- [ ] Do not assume macro discovery implies remote execution support. Defer autonomous tactics and arbitrary macro execution until the mechanism and authority boundaries are understood.

### Developer testing and configuration

**Target:** Future developer workflow improvements.

#### Local development configuration

- [ ] Support an optional local `.env` configuration file.
- [ ] Support host, port, username and GM password configuration.
- [ ] Include a committed `.env.example` containing placeholders only.
- [ ] Exclude `.env` and `.env.local` from Git.
- [ ] Preserve environment variable support.
- [ ] Preserve masked interactive password entry.
- [ ] Ensure credentials are not exposed in logs, exceptions or command-line arguments.
- [ ] Keep configuration loading outside the protocol library.

The native console already accepts non-secret explicit connection arguments
and environment settings, with password from the environment. Legacy mode
retains its masked prompt and explicit arguments. The following is a future
.env proposal, subject to separate approval.

Proposed configuration precedence:

1. Explicit command-line arguments for non-secret settings.
2. Environment variables.
3. Local `.env` configuration.
4. Application defaults and interactive password entry.

Example configuration:

```ini
MAPTOOL_HOST=<server-host>
MAPTOOL_PORT=<server-port>
MAPTOOL_USERNAME=<distinct-gm-username>
MAPTOOL_GM_PASSWORD=
```

The `.env` file is intended for local development and testing. It contains plaintext credentials and must never be committed.

Development and normal gaming environments may use different hosts, campaigns and credentials.

### PowerShell Convenience Wrapper

- [ ] Investigate an `Invoke-MapTool.ps1` wrapper.
- [ ] Support session-scoped credential caching.
- [ ] Reduce repeated connection arguments.
- [ ] Forward operation-specific arguments to the console application.
- [ ] Provide a way to clear or replace cached credentials.

Review whether this remains necessary after local configuration support is implemented.

The repository already includes [Set-MapToolPassword.ps1](Set-MapToolPassword.ps1).
It uses masked input to set `MAPTOOL_GM_PASSWORD` for the current PowerShell
session. See the [password helper instructions](README.md#set-the-gm-password-for-a-powershell-session).

### Automated MapTool integration testing

Expand the existing opt-in Increment 6C isolated host and observer harness.
The Windows/Java 21 workflow accepts Java and MapTool application paths and
checks the pinned 1.18.9 JAR from the repository root. It stages reviewed
disposable campaign copies in separate fresh roots,
allocates a loopback listener, generates disposable credentials and checks
bounded readiness, owned connections, diagnostics, departure, cleanup and
unchanged campaign file hashes. Host startup still requires a desktop session.
See [6C.2 and 6C.3A–B usage](src/MapTool.Headless.Java/README.md#isolated-native-host-rehearsal-6c2).
Generalized integration tests remain future work.

- [ ] Generalize isolated startup and cleanup for approved synthetic scenarios,
  including configurable, verified JAR paths, unattended operation and desktop
  requirements across versions. Preserve isolation from personal instances.
- [ ] Expand beyond one paired observer to multiple independent clients and
  fresh joins. Use the [dwizard0 headless regression scenarios](docs/REUSE-HEADLESS.md)
  as evidence for campaign replacement, namespace and library additions and
  removals, assets, delayed registration, concurrent updates and restart.
  Compare connected peer, authoritative host and late-join observations
  independently. Restart/save tests require separate authorization.
- [ ] Preserve fixture and scenario isolation, deadlines, redacted diagnostics,
  verified cleanup and independence from ordinary unit tests as coverage grows.

#### Compatibility testing

- [ ] Support testing against multiple MapTool versions.
- [ ] Detect protocol compatibility regressions.
- [ ] Investigate Windows and Linux compatibility.
- [ ] Investigate GitHub Actions integration.

For [future version comparisons](docs/ROADMAP.md#maptool-and-framework-compatibility),
build on the Increment 6C [isolated campaign launcher](src/MapTool.Headless.Java/Invoke-IsolatedCampaign.ps1),
[pinned overlay build](src/MapTool.Headless.Java/Build-IsolatedHost.ps1) and
[paired passive observer](src/MapTool.Headless.Java/Invoke-IsolatedPf2ePassive.ps1).
Keep MapTool 1.18.9 as the known-good baseline. When investigating a regression,
hold the fixture and scenario constant and vary one of the headless client,
MapTool or framework versions at a time.

Do not distribute personal campaigns, credentials or the MapTool application JAR through the repository.

Keep integration harness infrastructure separate from production code. Keep tests opt-in, including real-server integration tests. Review Git exclusions as features are introduced, including personal campaigns, maps, tokens and assets, local configuration, credentials, and generated build/test artifacts. Maintain upstream schema provenance, supported version documentation, licensing and attribution. Consider release tags only when authorized. Mandatory repository hygiene and provenance requirements remain in [AGENTS.md](AGENTS.md).
