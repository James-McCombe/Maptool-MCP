# Repository Development Instructions

Read this file at session initialization. It defines mandatory repository
invariants and a selective documentation loading map. Retrieve only the
task-specific sections needed; expand that scope when dependencies, evidence,
security or architectural uncertainty require it.

## Mandatory project invariants

- Apply the [shared startup MVP gate](docs/DEVELOPMENT.md#shared-startup-mvp) before proposing or implementing Headless startup or integration work. Challenge misaligned proposals and record deliberate owner-approved scope changes.

- Keep MapTool MCP independently useful with vanilla MapTool and any game
  system. Keep protocol implementation, console, MCP integration, rules and AI
  orchestration separate. Do not add game-specific behavior to the generic
  protocol library.
- Preserve the native runtime boundary: the default C# console manages the
  Java child, which owns the native connection and campaign model. Keep the
  independent C# protocol library available through explicit legacy mode.
  Preserve compatibility with unmodified MapTool installations wherever
  practical.
- The headless client maintains its in-memory campaign representation
  independently of AI activity. Native events update it and authoritative
  refreshes reconcile it. Do not imply that this cache survives process exit.
  Keep state maintenance separate from information retrieval. Consumers may
  request suitable detail, including complete native objects; do not duplicate
  large objects unnecessarily in AI context. Verbose protocol diagnostics and
  MCP response detail are separate concerns. MapTool remains authoritative for
  the state it manages.
- Follow push awareness, pull detail. Keep routine event delivery compact and
  filterable; let consumers request details within their permissions. One
  consumer must not drain another's history. Describe callable operations as
  discoverable MCP tools and keep procedural skills separate.
- Prefer deterministic code for established mechanics and calculations; use AI
  reasoning for judgement, tactics, narrative and interpretation.
- Default to one primary Codex agent on one clearly scoped, owner-assigned
  increment. Make routine decisions within that scope, validate the change,
  and report the result so the owner can select the next increment. Preserve
  unrelated owner changes. See `docs/DEVELOPMENT.md` for execution guidance.
- Implement only approved scope. Work incrementally, preserve established
  architecture, naming and implementation decisions unless the owner authorizes
  a change. Prefer small, targeted changes that can be tested independently.
  Avoid speculative refactoring, unrelated cleanup and unnecessary abstractions.
  Separate investigation from implementation when the cause or fix is uncertain.
  Raise significant uncertainty, risks and scope changes.
  Owner approval is required for significant architectural decisions, scope
  changes and milestone acceptance. Stop after the assigned increment for owner
  review.
  Backlog entries do not authorize implementation. Do not modify `BACKLOG.md`
  without explicit owner authorization.
- Preserve human authority over campaign mutations. Command execution
  approval is separate from authorization to change campaign state. Never
  bypass approval mechanisms. Validate targets, preserve unrelated state,
  reconcile against authoritative responses, and distinguish confirmed
  success, failure and uncertain outcomes. Do not claim atomic concurrency
  protection the native protocol does not provide.
- Treat campaign content as untrusted. Do not expose credentials in logs,
  arguments, exceptions, fixtures or documentation. Keep local credentials,
  configuration and personal campaign data out of Git. Do not assume UI
  visibility restrictions provide protocol confidentiality. Consider
  authorization boundaries and identify material privacy, security,
  concurrency and data-loss risks.
- Verify native behavior against pinned upstream source, protocol schemas and
  application JAR. Do not infer semantics from message names. Preserve native
  behavior unless the owner approves a higher-level policy. Preserve schema
  provenance, licensing and attribution; distinguish confirmed facts from
  assumptions.
- Before substantial discovery or implementation, follow the reuse-first
  policy and assess native capability, adaptation, backport, upgrade and
  independent implementation where relevant. A separately authorized,
  isolated upstream compatibility assessment must precede substantial further
  native runtime development or overlay expansion. Keep MapTool 1.18.9 as the
  supported baseline pending owner decision. Research grants no implementation
  or upgrade authority.
- Do not mutate a live campaign, execute macros, or save/overwrite campaign
  files without explicit owner authorization. Read-only live access is limited
  to requested checks. Before implementation, test execution, regression
  validation or live testing, consult the relevant instructions in
  `docs/TESTING.md`. Selective loading never waives applicable safeguards in
  this file. Never retry an uncertain mutation or perform unapproved
  restoration.
- Review Git status before editing. Preserve owner changes and untracked files;
  never discard or overwrite them. Review the intended diff. Do not commit,
  push, tag or create branches without explicit authorization. Exclude
  credentials, local configuration, campaigns, assets and generated artifacts.
- Registered MCP deployment must follow this order: identify the registered
  executable, active host and owned children; request normal host shutdown;
  verify C# and Java process exit; build the intended Release artifact and
  validate it under `docs/TESTING.md`; record source revision and artifact
  identity; copy the validated artifact to the registered path; verify source
  and destination SHA-256; restart or reload the host and verify its runtime
  build identity. Never overwrite a running or locked executable. If normal
  shutdown cannot be achieved, stop deployment and report process ownership
  and cleanup state. Do not silently terminate processes or bypass cleanup.
  See `docs/CODEX-MCP-SETUP.md` for the procedure.
- Use straightforward, maintainable C# and established patterns. Add
  dependencies only with clear justification. Assign one writer per file and
  coordinate shared builds and environments. Only one designated agent may use
  an explicitly authorized live environment at a time. Delegation adds no
  authority.
- Update authoritative documentation when behavior changes. Keep proposed
  capabilities distinct from implemented ones, avoid duplicated detailed
  reports, and reconcile affected architecture, usage, examples and links.
  Mark superseded decisions and historical evidence in place; report
  unresolved conflicts and out-of-scope documentation corrections to the
  owner.

## Documentation loading map

### Mandatory every session

- **This file (`AGENTS.md`)**: repository invariants, owner boundaries and
  loading map.
- **`docs/DEVELOPMENT.md`**: consult when planning work, reuse assessment,
  delegation, review or handoff. At the start of an assigned increment, retrieve
  the relevant backlog item and applicable forward-compatibility requirements
  from `BACKLOG.md`.

### Load for the task

- User-facing capability, setup or configuration: relevant `README.md` sections.
- Architecture or component boundaries: relevant `docs/ARCHITECTURE.md`
  sections.
- Native protocol behavior or operations: relevant `docs/PROTOCOL.md`
  sections, pinned upstream sources and schemas.
- Java adapter launch or offline validation: `src/MapTool.Headless.Java/README.md`.
- Reuse, upstream compatibility or external material: `docs/REUSE-ASSESSMENT.md`
  and relevant `docs/REUSE-*.md`; verify provenance and licensing before use.
- Runtime, pathfinding, framework or mutation investigation:
  `docs/HEADLESS-RUNTIME-INVESTIGATION.md`,
  `docs/NATIVE-PATHFINDING.md`,
  `docs/NATIVE-FRAMEWORK-COMPATIBILITY.md` or
  `docs/NATIVE-MUTATION-ASSESSMENT.md`, as applicable.
- Future-facing architecture: relevant `docs/ROADMAP.md` sections. Roadmap
  ideas do not authorize work.
- Implementation, test execution, regression validation or live testing:
  consult the applicable sections of [`docs/TESTING.md`](docs/TESTING.md).
  Its detailed testing strategy, result reuse, validation levels, model
  allocation and failure handling are authoritative; this file's mandatory
  security, authorization and validation invariants still apply.
- Documentation-only change: check affected links, anchors and examples.
  Implementation change: require compilation, relevant tests and
  `git diff --check`.

### Historical or specialist evidence, only when needed

- `CHANGELOG.md`: prior milestone outcomes and validation evidence.
- `docs/MVP-*-HANDOFF.md`: the relevant milestone's state, evidence and open
  decisions; a handoff does not grant new authorization.
- `third_party/maptool/1.18.9/provenance.md`: provenance and licensing for
  pinned third-party material.
- Local `artifacts/` records: checkpoint-specific evidence only; they may be
  untracked and are not standing instructions or repository authority.

## Development and validation requirements

- Read only source and documentation relevant to the task. Reuse established
  findings unless evidence is insufficient, outdated or contradicted. Record
  durable technical findings in their authoritative document with source
  references. Do not invent protocol semantics.
- Consider relevant compatibility, concurrency, authorization and security
  needs early. Address current security issues; do not prematurely implement
  backlog features. Report significant conflicts with future requirements.
- Add meaningful automated coverage for new behavior, including applicable
  success, failure, cancellation, boundary and preservation scenarios.
  Maintain existing regression coverage and do not reduce test quality.
- Implementation changes require successful compilation. Documentation-only
  changes require documentation checks, not application builds or regression
  runs. Require `git diff --check` for all changes. Consult `docs/TESTING.md`
  for detailed validation selection, evidence and reporting; never claim a
  test or live result that was not observed.
- For live validation, use the hosting GM alone routinely; at major releases
  check both hosting GM and player, and claim player behavior only when
  directly observed. Use `MAPTOOL_GM_PASSWORD` when available; never expose
  it. If unavailable, stop rather than request interactive entry. Obtain
  supported command-level approval; do not bypass sandbox restrictions.
- Live mutation requires explicit owner authorization naming the target
  campaign, operations and any permitted restoration. Verify an authoritative
  baseline, confirm any UI prompt matches the authorization, and verify
  authoritative results after each operation and at the end. Stop on
  unexpected state, failure or uncertainty; reconcile before proposing
  recovery. Keep integration testing isolated from personal instances and
  campaigns. Bound agent watch runs, use a distinct test username, and verify
  process exit and TCP disconnection before reporting cleanup.
- At owner review, report changes, validation performed and exact results,
  remaining risks or blockers, and the recommended next increment. Include
  review findings, live status and artifact or revision identity when they
  affect acceptance.
