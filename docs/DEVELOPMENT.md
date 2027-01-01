# Owner-directed development

The owner assigns one clearly scoped increment to one primary Codex agent.
The agent completes and validates that increment and reports the result for
owner review. The owner chooses the next increment and decides significant
changes to scope, architecture and milestone acceptance. Routine decisions
within the assignment proceed without separate approval. The agent has no
authority over gameplay. Future Robo-GM orchestration belongs to a separate
consumer of the headless client.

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

## Shared startup MVP

Headless MapTool owns the [authoritative objective and MVP](../../Headless%20MapTool/docs/DEVELOPMENT-DIRECTION-2026-12.md#authoritative-startup-objective-and-mvp), the [mandatory alignment, pushback and evidence rules](../../Headless%20MapTool/docs/DEVELOPMENT.md#mandatory-mvp-alignment-and-constructive-pushback), and the cumulative startup map. These links assume sibling checkouts. In an independent checkout, consult the same paths in the Headless MapTool repository.

Classify each MCP proposal against the shared startup MVP. Apply the
shared gate and response requirements to startup-related MCP, console
and RuntimeOwner work. Record independent connected-mode work as a
separate track when it does not advance the startup MVP. Headless owns native startup and state.
MCP owns the controller interfaces and supervision. Inspect both
repositories before proposing changes, including existing lifecycle
contracts, authorization and acceptance evidence. Classify controller
and monitoring infrastructure separately from native startup parity.
Preserve MCP's independent vanilla MapTool and connected-mode goals.
For application-owned native connections, MCP observes and uses the same
authenticated Java session through RuntimeOwner; it does not receive the
console credential or establish a second MapTool connection.

## Reuse assessment

Before substantial discovery or implementation, apply the
[reuse-first policy](../AGENTS.md#mandatory-project-invariants) for the
assigned increment. Keep the assessment brief when the evidence settles the choice.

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

## Working on an assigned increment

- Prefer small changes that can be tested on their own. Preserve existing
  architecture, naming and implementation decisions unless the owner authorizes
  a change. Avoid speculative refactoring, unrelated cleanup and unnecessary
  abstractions.
- When the cause or required change is uncertain, investigate first. Report
  the evidence and propose a scoped implementation for owner review before
  editing.
- Complete the assigned increment, validate the affected behavior and report
  the result. Resolve routine issues within scope and raise material risks or
  scope decisions.
- Stop for owner review after the increment. The owner chooses whether to
  continue, revise the approach or move on. A milestone or backlog item does
  not by itself authorize subsequent increments.

## Delegation

The primary agent directly handles routine implementation, builds, tests,
documentation and validation. Delegate only when the benefit can be assessed
against the coordination cost, such as independent security review or parallel
investigations with distinct evidence and deliverables. Four concurrent
agents, including the primary agent, is the maximum.

- Give each contributor a bounded task, relevant context, permitted operations
  and a clear stopping point. Verify findings against primary evidence.
- Assign one writer per file and one owner per shared build or test resource.
  Only one designated agent may use an explicitly authorized live environment.
  Delegation grants no additional permissions.
- Use completion notifications and coordinate at dependency boundaries. Avoid
  routine polling, repeated supervision and overlapping assignments.

## Progress and owner checkpoints

Give brief updates when findings or blockers materially affect the increment.
At completion, report the changes made, validation and exact results,
remaining risks or blockers, and the recommended next increment. Include
the evidence the owner needs for acceptance.

## Model selection

| Model | Intended responsibilities |
| --- | --- |
| GPT-6.2 Sol — Light | Routine development, straightforward implementation and focused validation. |
| GPT-6.2 Sol — Medium | Default for substantive implementation, debugging, investigations and cross-component changes. |
| GPT-6 Luna — Light | Explicitly scoped mechanical updates, simple documentation changes and tasks requiring minimal reasoning. |
| GPT-6 Astra — Medium | Exceptional complexity, architectural investigations and independent high-risk reviews. |

Choose the model based on expected total task completion cost, including
retries, context consumption, supervision overhead and owner time. Do not
default to Luna solely because it is less expensive. Prefer Sol when it is
more likely to complete the assigned increment reliably. Split larger
assignments into smaller increments before escalating model capability. Model
preferences grant no permission to change tooling, access or approved scope.

## Integration, validation and handoff

Review the combined diff and verify acceptance evidence in accordance with
[AGENTS.md mandatory invariants and validation requirements](../AGENTS.md#development-and-validation-requirements).
Use change-appropriate validation and preserve all security, authorization,
reliability, testing and live-environment restrictions there. Record durable
findings in their authoritative document and cross-reference them so work can
resume without agent history. Report gaps and stop for owner review at the end of
the assigned increment.
