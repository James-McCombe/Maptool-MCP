# Consumer-driven capability and skill development

[Back to contents](README.md)

Use independent consumers to identify concrete improvements to the generic MCP.
An experiment requires owner approval for its target campaign, operations and
observation scope. The candidate experiments below are read-only proposals;
none has been run as part of this guide.

## Feedback loop

1. Give an independent AI consumer a realistic task and the documentation entry point.
2. Observe which capabilities and chapters it discovers, and which operations it requests.
3. Ask what additional information, functions or skills would have helped.
4. Classify each finding as a missing capability, missing or incomplete skill,
   poor discoverability, unclear contract, inefficient response, or external
   game-system knowledge outside project scope.
5. Choose proportionate improvements, using existing native and MCP functionality first.
6. Validate the improvements with another independent consumer.

Record the source revision and embedded runtime identity for each experiment,
the actual tool calls and outcomes, whether the consumer needed help, payload
sizes where observable, missing or unavailable states and any remaining gaps.
Keep private campaign content and credentials out of published evidence. Treat
consumer suggestions as unverified until compared with authoritative contracts.
Maintain observations separately from implementation authorization. The
[Skill Bible](SKILL-BIBLE.md) grows from demonstrated usage.

## Candidate read-only experiments

| Experiment | Consumer task | What it evaluates |
| --- | --- | --- |
| 1. Spatial orientation and blocked route | Use the selected campaign and map to locate a designated token, identify nearby tokens, compare direct segment inspection with a route preview to an owner-supplied destination, and explain the result and limitations. | Documentation navigation, selecting IDs, spatial contract discovery, MBL versus vision, cost and route detail |
| 2. Encounter awareness | Identify the current participant on an owner-selected map and retrieve only relevant initiative, token and property observations. Explain unavailable or missing data without inferring rules. | Encounter workflow, selective property queries and generic state versus rules interpretation |
| 3. Independent change observation | Establish a cursor, then read a bounded activity or chat page after an owner-observed change. Report unchanged or missing evidence honestly; reconcile current state if a gap occurs. | Non-consuming cursors, filtering, chat metadata limitations and independent consumer observations |

The first experiment is recommended because native geometry and route preview
already have live evidence, yet the consumer must combine several tools and
understand their contracts. Give it a known token and destination derived from
the actual map. The owner authorizes connection and read-only queries; no token
movement, macros, initiative changes, chat commands, file writes, or lifecycle
transitions beyond explicitly authorized startup are part of the experiment.

Success means the consumer discovers the needed tools and procedures, retrieves
bounded relevant evidence, distinguishes a geometry contact from movement
legality, and reports a route or an accurately qualified unavailable result.
Compare the new consumer's findings with the earlier demonstration without
assuming identical map state. Stop on unexpected campaign identity or uncertainty.
