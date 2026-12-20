# Architecture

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

The client uses MapTool's standard framed TCP protocol directly. It does not
load or launch the MapTool JAR, initialize its graphical interface, or request
image assets. Campaign state is held in memory; there is no database or
persistent cache.

The native protocol library is kept separate from MCP and game-system-specific
functionality. Future MCP tools should build on this library rather than make
the protocol layer depend on a particular game system or agent framework.

## Campaign state and information retrieval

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
