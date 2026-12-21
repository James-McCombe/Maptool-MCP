# Development orchestration

The development orchestrator coordinates repository work under
[AGENTS.md](../AGENTS.md). This role has no authority over gameplay. Future
Robo-GM orchestration belongs to a separate consumer of the headless client.

## Assign and review work

1. Establish the approved increment, baseline, existing changes and acceptance
   evidence. Divide work at independently testable boundaries. Delegate when
   specialization, parallel work or an independent check justifies the overhead.
2. Give each agent the objective, minimum context, permitted files and operations,
   dependencies, deliverable, checks and conditions for stopping or escalating.
   Start investigations read-only. Track active, waiting, blocked and completed
   work. Serialize conflicting edits, builds and access to shared resources.
3. Have each contributor report changes, evidence, exact checks and outcomes,
   limitations and open questions. Resume agents only for needed follow-up.
   Close completed assignments and avoid busy polling or duplicate investigations.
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

Check available models and reasoning settings before delegating. Use the least
expensive suitable option, considering context size, output, likely rework and
the consequences of error. Prefer the newer generation at comparable cost and
capability. The owner's provisional preferences and relative token weights
below are planning estimates. They do not establish availability or billing.

| Preferred model | Typical work and effort | Input | Cached input | Output |
| --- | --- | ---: | ---: | ---: |
| GPT-6 Luna | Bounded edits, known fixes, routine tests and documentation, light | 1× | 1× | 1× |
| GPT-6.1 Terra | Optional intermediate choice when routine work needs more reasoning | 10× | 5× | 10× |
| GPT-6.2 Sol | Cross-file investigation and moderate implementation, medium. Native Java, protocol, regression diagnosis and document reconciliation, medium to high | 20× | 10× | 20× |
| GPT-6.3 Astra | Independent technical review, medium. Primary orchestration, architecture and difficult cross-system problems, high | 80× | 40× | 80× |
| GPT-6.2 Astra | Fallback for the same responsibilities when GPT-6.3 Astra is unavailable | 80× | 40× | 80× |

Reassess after a failed approach, unexplained native behaviour or a substantial
review finding. Increase effort or change models when uncertainty, concurrency,
security or reliability warrants it. Use the closest supported setting and
report material substitutions. Report only confirmed selections and measured
usage. Where light effort is unavailable, use low for routine work.
Model preferences grant no permission to reconfigure tools or access.
