# Development orchestration

The primary orchestrator coordinates repository work under
[AGENTS.md](../AGENTS.md). The orchestrator has no authority over gameplay.
Future Robo-GM orchestration belongs to a separate consumer of the headless
client. The owner authorizes scope and decides significant architectural
direction, scope changes and milestone acceptance. Within approved scope,
routine work proceeds without individual approval for each implementation
step.

When reviewing a proposed MCP capability, identify the native information or
operation, the smallest useful result and how a caller can request more. Check
that the tool works independently of a particular ruleset or AI workflow.
Keep guidance for combining tools in separate procedural skills.

Use the [Field Guide and Skill Bible](README.md) as consumer documentation and
the [consumer feedback loop](CONSUMER-EXPERIMENTS.md) for future capability and skill
development. Classify observed gaps before proposing implementation. Framework
testing should expose generic client deficiencies; game-specific rules and
interpretation remain external. Obtain separate approval for live experiments
and any subsequent implementation.

## Reuse assessment

Before substantial discovery or implementation, apply the
[reuse-first policy](../AGENTS.md#mandatory-project-invariants) in the
milestone plan. Keep the assessment brief when the evidence settles the choice.

1. **Find existing work.** Start with the [reuse assessment](REUSE-ASSESSMENT.md)
   and relevant source records. Identify what the pinned Java runtime already
   provides, what changed upstream, and which implementations, algorithms and
   regression scenarios apply. Flag gaps in the evidence.
2. **Recommend an approach.** Compare direct exposure, adaptation, a narrow
   backport, an upgrade and independent implementation where viable. Estimate
   investigation, implementation, testing and ongoing maintenance. Explain
   likely savings, uncertainty and effects on milestone priority.
3. **Delegate evidence gaps only when useful.** Give contributors relevant
   revisions, paths, tests and open questions. Ask reviewers to check
   compatibility, licensing, attribution and provenance; distinguish source
   findings from observed results; and verify that independent tests cover
   adaptations without reducing existing coverage.

The isolated upstream comparison requires separate owner authorization and
must precede substantial further native runtime development or overlay
expansion. Planning alone authorizes no implementation, compatibility testing
or upgrade.

## Orchestration and delegation

The orchestrator owns scope, dependencies, quality, integration, validation
and communication with the owner. Execute approved work semi-autonomously and
continue through related authorized tasks. Stop and raise significant
architectural decisions, scope changes, unexpected risks and authorization
questions.

- Never exceed four concurrent agents, including the primary orchestrator.
  Four is a maximum, not a target. Do not spawn agents simply because
  capacity is available.
- Delegate only when parallel execution provides meaningful benefit after
  accounting for context loading, coordination and integration. Prefer direct
  execution for small, sequential, routine or tightly coupled work. Delegate
  independent testing when parallel execution provides meaningful benefit.
- Give each agent a distinct objective and deliverable, minimum relevant
  context, permitted files and operations, dependencies, required checks and
  stop/escalation conditions. Start investigations read-only. Use sequential
  assignments for dependent work and parallelize independent work when useful.
- Assign one writer per file and one owner at a time to each shared resource,
  including build artifacts and test environments. Only one designated agent
  may use an explicitly authorized live environment at a time. Delegation
  grants no additional permissions.
- Reuse agents when their existing context is useful. Do not spawn a
  replacement merely because another agent finished.
- Avoid routine polling, repeated status requests and repeated retrieval of
  unchanged logs, repository state or test results. Let agents complete clear
  assignments independently; use completion notifications and wait mechanisms.
  Do not interrupt long-running operations just to obtain status. Coordinate
  when dependencies, integration decisions or unexpected findings require it.
- Verify results in proportion to risk and impact. Have contributors report
  changes, evidence, exact checks and outcomes, limitations and open
  questions. Verify delegated findings against primary evidence and resolve
  conflicts before integration.
- Use an independent read-only reviewer for significant cross-system,
  security, authority or integration changes when the review benefit warrants
  its cost. Request material defects separately from optional improvements,
  with source references. Escalate unresolved risks to the owner.

### Execution autonomy and judgement

The orchestrator is expected to exercise engineering judgement and complete
explicitly authorized assignments independently.

- Plan in proportion to the task. Do not reopen settled decisions or add
  planning work when the next useful action is clear.
- Treat scope restrictions as boundaries, not reasons to avoid authorized
  work. Apply each restriction to the operations it names; it does not block
  unrelated authorized work.
- Resolve minor implementation details independently using established
  architecture and repository conventions.
- Inspect relevant documentation, source files and dependencies as needed to
  complete the assignment. Investigate missing capabilities and supported
  alternatives before declaring the work blocked. If a tool or execution
  capability is unavailable, identify the specific limitation and continue
  independent work when safe.
- Preserve unrelated owner changes and existing work without avoiding
  authorized modifications.
- Prefer completing the requested objective over producing additional
  planning documents or repeatedly reassessing settled decisions.
- Distinguish genuine blockers from uncertainty that can be resolved through
  proportionate investigation.
- Escalate significant architectural decisions, scope changes, material
  risks, security concerns and authorization questions.

Restrictions on live campaign mutations, credentials, Git publication and
other explicitly protected operations remain mandatory. Execution autonomy
does not grant additional authority beyond the approved scope.

### Parallel testing and regression delegation

Use lower-cost child agents for independent, deterministic testing when parallel execution provides meaningful benefit.

- Keep test selection and coordination with the primary orchestrator.
- Delegate independent C# and Java test suites or isolated regression scopes where useful.
- Give each testing agent a defined scope, exact commands, relevant revision and reporting requirements.
- Coordinate build outputs, test environments and shared resources to prevent interference.
- Reuse valid passing results rather than repeating unchanged suites.
- Have the primary orchestrator assess combined results, failures and milestone acceptance.
- Do not delegate deterministic testing when setup and integration overhead exceeds the benefit.

Testing agents report evidence; they do not independently expand testing scope or authorize live campaign operations.

## Progress and owner checkpoints

Provide concise progress reports at meaningful implementation checkpoints,
not after every small action and not only at milestone completion. Report
completed work, current status, blockers, validation and next steps. Avoid
unnecessary status updates. At the requested owner checkpoint, summarize
acceptance evidence, documentation, unresolved discrepancies and remaining
work; stop for owner review when requested. The owner accepts milestones and
decides significant architecture and scope changes.

## Model selection

Sol Medium is the preferred MapTool MCP primary orchestrator, including
when subagents are active.
Choose models based on uncertainty, complexity and consequences of error, not
task length alone. Do not use expensive reasoning for routine coordination or
deterministic execution, and do not escalate merely because work takes time.

| Model | Intended responsibilities |
| --- | --- |
| GPT-6 Luna — Light | Bounded implementation, documentation, diagnostics and deterministic testing/reporting. |
| GPT-6.2 Sol — Medium | Preferred primary orchestrator; integration, uncertain investigations, difficult debugging and complex test design. |
| GPT-6 Astra — Medium | Selective independent architectural, security and integration reviews. |
| GPT-6.3 Astra — High | Exceptional architectural problems and large persistent multi-stage objectives. |

Use Astra selectively for genuinely demanding objectives; it is not a
permanent orchestrator. Reassess model/effort after a failed approach,
unexplained native behavior or substantial review finding. Report material
substitutions. Do not claim measured usage or savings without evidence. Model
preferences grant no permission to reconfigure tools or access.

## Integration, validation and handoff

Review the combined diff and verify acceptance evidence in accordance with
[AGENTS.md mandatory invariants and validation requirements](../AGENTS.md#development-and-validation-requirements).
Use change-appropriate validation and preserve all security, authorization,
reliability, testing and live-environment restrictions there. Record durable
findings in their authoritative document and cross-reference them so work can
resume without agent history. Report gaps and stop at the requested owner
checkpoint.
