# Repository Development Instructions

## Project architecture

- Keep MapTool MCP independently useful with vanilla MapTool and with any
  game system or framework. The persistent client handles native events and
  authorized tool requests. Rules interpretation, campaign memory and Robo-GM
  orchestration belong to separate integrations and future projects.
- Follow **push awareness, pull detail** when designing event delivery.
  Keep routine observations compact and filterable. Let consumers request
  details within their permissions. Preserve the ability to share one native
  connection without one consumer draining another's history.
- Describe callable operations as MCP tools with discoverable contracts.
  Keep procedural skills separate so AI clients can learn a workflow on
  demand without loading every tool description or the campaign dataset.
- The headless MapTool client maintains its working representation of native
  campaign state independently of AI activity, conversation history, model
  selection and information requests. Incoming events update the cache, and
  authoritative refreshes reconcile it when needed; the AI consumes current
  information rather than serving as the custodian of mechanical state.
- Keep client state maintenance separate from MCP information retrieval.
  Consumers should be able to request suitable levels of detail, including
  complete native objects when needed, without unnecessarily duplicating large
  objects in AI context. Verbose protocol diagnostics and MCP response detail
  are separate concerns.
- Do not imply that the in-memory cache survives client process termination.
- Preserve the [native runtime boundary](docs/ARCHITECTURE.md#independent-native-java-runtime).
  The default C# console manages the Java child, which owns the connection and
  native campaign model. Keep the independent C# protocol library available
  through explicit legacy mode.
- Preserve compatibility with unmodified MapTool installations wherever practical.
- Keep protocol implementation, console application, MCP integration, game-system rules, and AI orchestration separate.
- Treat MapTool as authoritative for mechanical and campaign state it manages.
- Prefer deterministic code for established mechanics and calculations.
- Reserve AI reasoning for judgement, tactics, narrative, and interpretation.
- Do not introduce game-system-specific behaviour into the generic protocol library.

## Development scope

- Implement only the currently approved milestone.
- Work incrementally with independently testable changes.
- Preserve existing architecture, naming, and design decisions unless changes are approved.
- Prefer minimal, targeted changes over broad refactoring.
- Avoid speculative abstractions, unused infrastructure, and unnecessary defensive code.
- Stop for owner review at the requested milestone boundary.
- Raise significant architectural uncertainties rather than silently deciding them.
- Continue through related authorized tasks without routine owner approval. Pause for
  significant architectural decisions, unexpected risks, or work outside the authorized
  scope.

## Development orchestration

- The development orchestrator enforces the approved scope and is accountable
  for integration, verification and reporting.
  The owner decides architectural direction, authorizes work and accepts milestones.
  Delegation within an approved assignment grants no additional permissions.
- Follow the [development guide](docs/DEVELOPMENT.md) for delegation, model
  selection, independent review and handoff. Before undertaking substantial
  work directly, assess the full workload and delegate execution where practical.
  Use deterministic checks where possible.
- Assign one writer per file and coordinate builds and shared artifacts. Only one
  designated agent may use an explicitly authorized live environment at a time.
- Verify delegated findings against primary evidence. Resolve conflicting findings
  before integration and escalate significant uncertainty to the owner.

## Reuse-first development

- Before substantial discovery or implementation, consult the relevant
  [reuse assessment](docs/REUSE-ASSESSMENT.md) and follow the
  [planning workflow](docs/DEVELOPMENT.md#reuse-assessment). Revisit completed
  research only when evidence is insufficient, outdated or contradicted.
- First check what the Java adapter can expose directly from pinned MapTool.
  Look for existing algorithms, implementations, regression tests and upstream
  fixes. Compare adaptation, selective backporting, upgrading and independent
  development on future cost, compatibility and risk. Account for likely
  investigation and testing savings when estimating and prioritizing work.
  Prior investment alone is no reason to retain a weaker solution.
- Complete a separately authorized, isolated upstream compatibility assessment
  before substantial further native runtime development or overlay expansion.
  Keep MapTool 1.18.9 as the supported baseline pending an owner decision.
- Before incorporating external material, verify compatibility, licensing,
  provenance and attribution for the selected revision and files, including
  tests and dependencies. Preserve required notices, record modifications
  and independently validate adaptations without reducing regression coverage.
  Research and planning confer no implementation or upgrade authority.

## Discovery and implementation

- Read only documentation and source files relevant to the active task. Avoid
  repository-wide reviews for isolated changes.
- Reuse established protocol knowledge and upstream findings.
- Record reusable technical findings in the appropriate project documentation, including
  relevant source files, classes, methods, and dependencies.
- Combine targeted discovery with implementation when native behaviour is sufficiently understood.
- Reserve dedicated discovery steps for unfamiliar subsystems, significant uncertainty, or high-risk changes.
- Escalate unexpected findings to the owner when they materially affect the approved implementation.

## Backlog awareness and forward compatibility

- At the beginning of a milestone, review the active milestone and relevant forward-compatibility requirements in `BACKLOG.md`. When making significant architectural decisions, review the relevant backlog and roadmap sections and established architectural decisions.
- Use the backlog and relevant roadmap sections to understand future capabilities, security requirements, safety controls, and deferred work.
- Avoid design decisions that unnecessarily obstruct future capabilities.
- Identify relevant compatibility, concurrency, authorization, and security considerations early.
- Accommodate future requirements through simple, proportionate design decisions where appropriate.
- Backlog entries do not authorize implementation.
- Do not prematurely implement backlog features.
- Explain significant conflicts between current design decisions and known future requirements.
- Address security and safety issues affecting the current implementation rather than automatically deferring them.
- Distinguish current requirements, architectural considerations, and deferred capabilities.
- Do not modify `BACKLOG.md` without explicit owner authorization.

## Upstream compatibility

- Verify native MapTool behaviour against the pinned upstream source, protocol schemas, and application JAR.
- Do not invent protocol semantics or assume behaviour based solely on message names.
- Preserve native behaviour unless the owner explicitly approves a higher-level policy.
- Document relevant upstream source references.
- Maintain protocol schema provenance and licensing.
- Distinguish confirmed behaviour from assumptions.

## Security and safety

- Preserve human authority over campaign mutations.
- Keep command execution approval separate from authorization of campaign changes.
- Do not bypass existing approval mechanisms.
- Do not expose credentials in logs, command arguments, exceptions, test fixtures, or documentation.
- Keep local credentials, configuration, and personal campaign data out of Git.
- Do not assume UI visibility restrictions guarantee protocol-level confidentiality.
- Consider future player-versus-GM authorization boundaries.
- Identify significant security, privacy, concurrency, and data-loss risks early.
- Keep security measures proportionate to the approved implementation scope.

## Protocol reliability

- Validate operation targets.
- Preserve unrelated campaign state.
- Reuse established authoritative refresh and verification mechanisms.
- Reconcile cached state with authoritative server responses.
- Detect observable concurrent modifications where practical.
- Do not claim atomic concurrency protection where the native protocol does not provide it.
- Distinguish confirmed success, confirmed failure, and uncertain outcomes.
- Document callback bypasses, partial-update risks, and other native protocol limitations.

## Testing

- Add meaningful automated tests for new behaviour.
- Cover relevant success, failure, cancellation, boundary, and preservation scenarios.
- Maintain existing regression coverage.
- After incremental implementation changes, run new tests and tests directly affected by
  the change. Run related regression tests when existing functionality may be affected.
- Run the complete regression suite at major child milestone boundaries, such as 4.1, 4.2, and 4.3, and at major milestone boundaries.
- Run full regression suites at major integration milestones, before releases, after
  changes to shared infrastructure, or when impact is uncertain. Do not automatically run
  complete Java and C# regression suites after every increment.
- Require successful compilation for implementation changes. Documentation-only
  changes need documentation checks, with no application build or regression run.
- Require `git diff --check` for all changes.
- Do not reduce the quality or coverage of newly implemented functionality.
- Distinguish targeted test results from full regression results in reports.
- Prefer representative protocol fixtures and confirmed upstream semantics.
- Distinguish upstream source inspection, automated tests, live server verification, and owner UI verification.
- Do not claim tests or live verification that were not performed.
- Do not mutate a live campaign without explicit owner authorization.
- Keep future automated integration testing isolated from personal MapTool instances and campaigns.
- Report exact build and test results.

### Live Development Server Testing

- Use the hosting GM client alone for routine live validation. At major milestone
  releases, check both the hosting GM and a player client. Report player behavior
  as verified only when directly observed.
- Codex may perform read-only connectivity checks and campaign snapshot reads against the designated local development MapTool server when the owner requests them.
- Use `MAPTOOL_GM_PASSWORD` when available. Never display, log or otherwise expose credential values. If it is unavailable, stop rather than requesting interactive password entry.
- Request supported command-level approval when required; do not bypass sandbox restrictions.
- Read-only authorization does not authorize campaign mutations.
- Live mutation testing requires explicit owner authorization that identifies the target campaign, approved operations and any permitted restoration.
- Affirm an application mutation prompt only after verifying that its displayed proposal matches the explicitly authorized operation.
- Verify an authoritative baseline before mutation and authoritative results after each operation and at the end.
- Stop on unexpected state, failure or an uncertain mutation outcome. Do not automatically retry an uncertain mutation or perform unapproved restoration. Reconcile authoritative state before proposing recovery.
- Distinguish live protocol verification from owner GUI observation.
- Do not save or overwrite campaign files without explicit authorization.
- Bound agent-driven live watch runs with an explicit observation window.
- Use a distinct test username for agent-driven watch sessions so they can be identified separately from owner sessions.
- Verify that each agent-launched watch process exited and that TCP disconnection completed before reporting cleanup.

## Code quality

- Prefer straightforward, readable, and maintainable C#.
- The owner is an experienced VB.NET developer developing familiarity with modern C#.
- Avoid unnecessary abstractions and overly clever implementations.
- Preserve established patterns where they remain appropriate.
- Add comments where protocol behaviour or design intent is not obvious.
- Do not add dependencies without a clear justification.

## Documentation

- `AGENTS.md` defines mandatory repository development instructions. Read it at session initialization.
- [README.md](README.md) describes current capabilities, setup, configuration and usage. Retrieve relevant usage sections.
- [BACKLOG.md](BACKLOG.md) describes active and upcoming development work and relevant forward-compatibility requirements.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) records durable design decisions and rationale. Retrieve decisions relevant to the work.
- [docs/PROTOCOL.md](docs/PROTOCOL.md) records established native behaviour, source references and limitations. Retrieve relevant sections for protocol implementation or investigation.
- [Runtime investigation](docs/HEADLESS-RUNTIME-INVESTIGATION.md#current-disposition) records native source findings, implemented boundaries and open questions.
- [Native adapter README](src/MapTool.Headless.Java/README.md) covers Java prerequisites, launch and offline validation.
- [CHANGELOG.md](CHANGELOG.md) records completed milestones and historical validation. Retrieve the relevant milestone entries when reviewing evidence.
- [docs/ROADMAP.md](docs/ROADMAP.md) contains long-term direction and exploratory ideas. Review relevant sections when planning future architecture.
- Use headings and cross-references to retrieve relevant material selectively. Retrieve additional relevant sections when dependencies, safety considerations or unexpected findings require them.
- Keep these responsibilities distinct.
- Update documentation when implemented behaviour changes.
- Documentation consistency is a milestone acceptance condition. When architecture
  changes, reconcile affected decisions, instructions, usage, examples and
  references with the implementation.
  Mark superseded decisions and historical evidence in place. Check relative links,
  anchors and example syntax. Report unresolved conflicts and any required backlog
  corrections to the owner if edits are outside the approved scope.
- Do not describe proposed capabilities as implemented.
- Do not duplicate the entire backlog into other documents.
- Record durable technical findings in the appropriate project documentation. Avoid
  duplicating detailed implementation reports across multiple files.

## Git workflow

- Review existing Git status before making changes.
- Preserve unrelated owner changes and untracked files.
- Never discard or overwrite owner work.
- Review the intended diff before staging.
- Do not commit, push, tag, or create branches without explicit owner authorization.
- Exclude credentials, local configuration, personal campaigns, assets, and generated artifacts.
- Keep commits focused on logically related changes.
- Preserve incremental implementation and use logically separated commits for related
  authorized tasks.

## Command output and reporting

- Prefer concise build and test output. Inspect detailed logs when failures or unexpected
  warnings occur.
- Avoid repeatedly retrieving unchanged command output or repository state.
- Use deterministic scripts and existing tooling for routine operations.
- Keep milestone reports concise. Report changed functionality, validation results,
  limitations, and commit identifiers.
- Keep macro execution and campaign mutations as separate authorization boundaries.

## Owner review

At milestone completion, report:

- Implemented behaviour.
- Changed files.
- Build and test results.
- Documentation checks, independent review findings and unresolved discrepancies.
- Live verification status.
- Known limitations and risks.
- Assumptions and decisions made without explicit guidance.
- Remaining work and final Git status.
- Commit identifiers for commits made during the milestone.

Stop for owner review when requested.
