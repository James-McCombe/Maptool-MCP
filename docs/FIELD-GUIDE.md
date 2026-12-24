# Part I — Understanding MapTool MCP

[Back to contents](README.md)

## Purpose and responsibilities

MapTool MCP maintains an authenticated, persistent native connection and a
synchronized campaign model. Its discoverable tools expose focused information,
native calculations, bounded observation histories and authorized operations.
MapTool remains authoritative for the state and mechanics it manages. The C# MCP
host serves requests through local stdio, manages the replaceable Java adapter
and enforces the consumer authorization boundary. The Java adapter owns the
native connection and its in-memory model. The independent legacy C# protocol
library remains available through explicit legacy mode.

Consumers choose objectives, reason about tactics, interpret rules and narrative,
and request appropriate capabilities. PF2E and other frameworks are optional
validation environments. A framework finding becomes project work when it
identifies a generic client deficiency. Rules engines, framework-specific modules,
library interpretation and game-specific skills belong to separate products.
Native macro discovery and inspection are generic operations; framework macro
execution is outside the current public MCP contract.

## Connection lifecycle and authentication

The registered C# host can exist without Java. Tool and guide discovery is offline.
The first valid campaign-data request (including `get_status`) may lazily start
Java. `connect_maptool` explicitly starts the configured connection;
`disconnect_maptool` retires Java while leaving C# available;
`reconnect_maptool` replaces Java after verified cleanup. After explicit or
unexpected disconnection, ordinary campaign calls do not start another adapter.
A `Faulted` cleanup state blocks replacement. No unlimited automatic retries occur.

Poll `get_status` through `Connecting` or `Synchronizing` until
`connectionReady=true`, and verify GM role and campaign identity before using
data. The native adapter authenticates again and receives a fresh campaign model
after replacement. Existing credentials are inherited through the authorized
environment and endpoint configuration. Session-scoped credential management is
a future roadmap item. A password or login name never grants mutation authority.

The default catalogue is intended for trusted GM consumers, including hidden
campaign data. It includes connection operations in addition to read-only
queries. The optional scoped vanilla mode exposes two individually approved
mutation tools. A framework campaign is read-only in production MCP use.

See [current operational authorization](FIELD-GUIDE-ADMINISTRATION.md#current-operational-actions-and-authorization)
and [setup](CODEX-MCP-SETUP.md#mcp-connection-lifecycle).

## Runtime identity and deployment

The `runtime` object in `get_status` reports embedded assembly version, full Git
commit when available, build configuration, UTC timestamp, C# PID and host
session ID. The first four values describe the running compiled assembly. The
host identity remains stable across Java replacements and correlates with the
durable lifecycle journal. A new host receives a new session ID. Missing build
metadata is null. A Git checkout can change while the running assembly stays
the same, so reading Git alone cannot establish deployed identity.

For deployment follow the mandatory [procedure](CODEX-MCP-SETUP.md#deploy-and-verify-a-registered-mcp-build):
normal host exit, verified process and TCP cleanup and released file handles,
validated Release artifact, matching source/destination SHA-256, then reload and
confirm runtime identity. Host shutdown and MapTool disconnect are distinct
operations. Durable JSONL records provide local cleanup evidence when available;
missing final events leave the graceful shutdown outcome inconclusive. Live
phases A/B passed and runtime identity deployment was verified. Phase C confirmed
process exit and TCP closure, while its graceful path remains unverified.

## State, caching and information retrieval

The Java client maintains current state from native events independently of AI
activity or conversation history. Authoritative refreshes reconcile changes as
needed. The process-local cache and histories are invalidated on session loss;
they are not durable across native adapter exit. Consumers should refresh IDs,
state and cursors after reconnection or a history gap.

**Push awareness, pull detail.** Existing activity history retains up to 128
observations per map. Received chat history retains up to 128 campaign-wide
records in memory. Each reader maintains independent cursors and filters, and
reads do not consume history. Query focused results first; request stored raw
properties, macro definitions or path details only when needed. Full native
objects remain a design goal where supported and authorized. Current tools have
specific limits and unavailable states described in their contracts.

Framework-generated chat can be inspected when delivered to and retained by the
GM session. Its meaning belongs to the consumer or an independent rules provider.
The current MCP provides bounded polling and deterministic filters. Future
notification delivery should filter routine events before reaching consumers
and emit concise awareness signals, allowing detail retrieval on demand. Future
configurable retention must preserve memory and payload budgets, and separate
observation histories from durable processing records for actionable requests.

See [architecture](ARCHITECTURE.md#campaign-state-and-information-retrieval) and
[event awareness](ARCHITECTURE.md#event-awareness-and-information-delivery).
