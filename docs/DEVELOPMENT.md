# Development orchestration

The development orchestrator coordinates repository work under
[AGENTS.md](../AGENTS.md). This role has no authority over gameplay. Future
Robo-GM orchestration belongs to a separate consumer of the headless client.

When reviewing a proposed MCP capability, identify the native information or
operation, the smallest useful result and how a caller can request more.
Check that the tool works independently of a particular ruleset or AI
workflow. Keep guidance for combining tools in separate procedural skills.

## Reuse assessment

Before substantial discovery or implementation, apply the
[reuse-first policy](../AGENTS.md#reuse-first-development) in the milestone
plan. Keep the assessment brief when the evidence settles the choice.

1. **Find existing work.** Start with the [reuse assessment](REUSE-ASSESSMENT.md)
   and the relevant source records. Identify what the pinned Java runtime
   already provides, what changed upstream and which implementations,
   algorithms and regression scenarios apply. Flag gaps in the evidence.
2. **Recommend an approach.** Compare direct exposure, adaptation, a narrow
   backport, an upgrade and independent implementation where viable. Estimate
   investigation, implementation, testing and ongoing maintenance for each.
   Explain likely savings, uncertainty and any effect on milestone priority.
3. **Delegate the gaps.** Give contributors the relevant revisions, paths,
   tests and open questions. Ask reviewers to check compatibility, licensing,
   attribution and provenance, distinguish source findings from observed
   results and verify that independent tests cover adaptations and preserve
   existing coverage.

The isolated upstream comparison requires separate approval and must precede
substantial further native runtime development or overlay expansion. Planning
alone authorizes no implementation, compatibility testing or upgrade.

## Assign and review work

The primary orchestrator leads architectural reasoning and significant technical
decisions within the owner's approved scope. It coordinates dependencies,
oversees quality, integrates results and communicates with the owner.

1. Confirm the approved scope, baseline, existing changes and acceptance criteria. Divide the
   work at independently testable boundaries. Consider the whole assignment,
   including investigation, implementation, validation and documentation.
   Delegate execution by default where practical. Handle small inspections,
   quick commands, final verification and tasks with disproportionate delegation
   overhead directly.
2. Give each agent the objective, minimum context, permitted files and operations,
   dependencies, deliverable, checks and conditions for stopping or escalating.
   Start investigations read-only. Assign sequential tasks as prerequisites
   finish and parallelize independent work when useful. Serialize conflicting
   edits and builds. Assign one owner at a time to each shared resource,
   including build artifacts and test environments.
3. Have each contributor report changes, evidence, exact checks and outcomes,
   limitations and open questions. Track active, waiting, blocked and completed
   work. Coordinate independent tasks or wait without busy polling or duplicating
   work. Reuse agents when their context helps and close completed assignments.
4. Use an independent read-only reviewer for significant cross-system or
   authority changes within scope. Ask for material defects separately from
   optional edits, with source references. Escalate unresolved risks, changes
   of scope and architectural decisions to the owner.
5. Review the combined diff and verify acceptance evidence, including the
   [required tests](../AGENTS.md#testing) and [documentation](../AGENTS.md#documentation).
   Record durable findings in their authoritative document. Cross-reference
   them elsewhere so a new session can resume without agent history. Report
   gaps and stop at the [owner checkpoint](../AGENTS.md#owner-review).

## Model selection

Check available models and reasoning settings before delegating. Use agents
when they add value, never just to fill available slots. Choose by task complexity,
context needs and consequences of error. Effective division of responsibility,
quality and reliability take priority over cost. The assignments below are
preferences. Relative token weights are planning estimates only.

| Preferred model | Typical work and effort | Input | Cached input | Output |
| --- | --- | ---: | ---: | ---: |
| GPT-6 Luna | Routine inspection and implementation, known-cause fixes, straightforward test development, builds, test execution, diagnostics and documentation updates and checks, low | 1× | 1× | 1× |
| GPT-6.1 Terra | Optional intermediate choice when routine work needs more reasoning | 10× | 5× | 10× |
| GPT-6.2 Sol | Investigations, uncertain debugging, moderately complex implementation and regression test design, medium. Difficult native runtime investigations, high | 20× | 10× | 20× |
| GPT-6.3 Astra | Independent technical review, medium. Primary orchestration of complex decisions and particularly demanding architectural or cross-system investigations, high | 80× | 40× | 80× |
| GPT-6.2 Astra | If GPT-6.3 Astra is unavailable, use medium for independent review and high for complex decisions or investigations | 80× | 40× | 80× |

Reassess after a failed approach, unexplained native behaviour or a substantial
review finding. Increase effort or change models when uncertainty, concurrency,
security or reliability warrants it. Use the closest supported setting and
report material substitutions. Report only confirmed selections and measured
usage or savings. Model preferences grant no permission to reconfigure tools
or access.
