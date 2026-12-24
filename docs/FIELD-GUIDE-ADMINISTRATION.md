# Part IV — Human interaction and administration

[Back to contents](README.md)

## Current operational actions and authorization

An owner assignment must name the permitted operations. A successful status
query, GM login or previous connection authorization does not grant permission
for a later lifecycle transition, campaign write or host shutdown.

| Action | Effect | Authorization and evidence |
| --- | --- | --- |
| Discover tools or static guides | C# serves metadata without starting Java | Read-only discovery; no native connection needed |
| `get_status` | Reads readiness, runtime identity and cleanup state; first valid call can initiate lazy startup | Authorize potential initial connection when the host has never connected; inspect readiness and confirm campaign identity |
| `connect_maptool` | Starts configured Java adapter when disconnected; reuses active adapter | Explicit connection authorization; verify fresh GM login and complete synchronization |
| `disconnect_maptool` | Retires the Java adapter and clears native campaign state while keeping C# available | Explicit disconnect authorization; verify cleanup classification, adapter exit and TCP closure |
| `reconnect_maptool` | Replaces Java after verified cleanup and fresh authentication | Explicit reconnect authorization; stop on incomplete cleanup, refresh state and cursors |
| End registered MCP host session | Intended to cancel transport and dispose owned Java; Codex normal app exit has removed both processes | Separate host shutdown authorization and owner coordination; verify actual records, process exits and TCP closure |
| Deploy validated binaries | Replace executable and dependencies after process exit and release of file handles | Separate deployment authorization; follow mandatory [deployment procedure](CODEX-MCP-SETUP.md#deploy-and-verify-a-registered-mcp-build) |
| Reload host and verify identity | New C# session with embedded build metadata | Separate restart/reload authorization; verify deployed SHA-256, runtime version, commit, configuration, timestamp, host PID and session ID |

To inspect identity before native startup in a fresh idle host, an explicitly
authorized `disconnect_maptool` can suppress lazy startup. Then `get_status`
reports the disconnected host. The call itself is a lifecycle operation, and
must not be used against an active connection without authorization. Where the
host is already disconnected after retirement, status reads do not restart Java.
The mandatory deployment and shutdown procedure is maintained in
[CODEX-MCP-SETUP.md](CODEX-MCP-SETUP.md). Exact tool contracts are in the
[capability index](FIELD-GUIDE-CAPABILITIES.md) and
[protocol reference](PROTOCOL.md#mcp-tool-and-guide-discovery-mvp-1f).

## Future GM-facing commands and AI assistance

Everything in this section is a **proposal requiring separate implementation
approval**. The current MCP receives bounded, inert chat for inspection. It does
not execute commands received through chat, expose a public host shutdown tool,
or route GM requests to AI automatically.

An authorized GM could eventually send administrative commands through GM chat
or private whispers. A common command registry could describe command names,
argument contracts, effects and authorization, and generate discoverable help.
The command parser and administrative actions should be deterministic; no AI
interpretation is needed to dispatch a recognized command.

| Proposed command | Intended effect |
| --- | --- |
| `!help` | Describe commands and usage |
| `!list` | List discoverable commands or capabilities |
| `!status` | Return a compact session status |
| `!version` | Return embedded runtime identity |
| `!disconnect` | Request native Java connection retirement |
| `!shutdown` | Request host shutdown through a supported ownership boundary |

These names are illustrative. Authority, authentication, private delivery,
argument validation, confirmation boundaries and result handling require design
and validation first. Peer-supplied chat source, target or channel labels cannot
establish sender authority. The proposed `!shutdown` must respect host ownership;
it must not abruptly kill C# or bypass cleanup. Investigate supported host
lifecycle integration before choosing a command contract.

### GM requests and event routing

An independent event listener could receive filtered observations and authorized
GM-originated assistance requests, then route them to interested AI consumers.
The MCP would provide generic event information and authorized operations; the
consumer would interpret the assistance request and game context. Actionable
requests need a distinct acknowledgment and processing state, for example pending,
accepted, completed or failed, independent of the rolling chat buffer. The
future design must address duplicate delivery, expiry, authorization, cancellation
and restart behavior before claiming reliable processing.

Whether Codex can wake an idle conversation or automatically restart a terminated
registered MCP host is an investigation question. No such capability is assumed.
Event subscription, routing, command handling and processing records are outside
the current implementation and this documentation assignment.
