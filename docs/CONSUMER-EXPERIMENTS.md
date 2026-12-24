# Consumer-driven capability and skill development

[Back to contents](README.md)

Use independent consumers to identify concrete improvements to the generic MCP.
An experiment requires owner approval for its target campaign, operations and
observation scope. Candidate experiments are read-only proposals. Completed
consumer observations are recorded separately below.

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

## Consumer Experiment 1C — Native reachability validation

The corrected read-only live retest on 2026-12-24 met the scenario's acceptance
criteria. Discovery reported 20 default tools, including `get_reachable_cells`,
and the query ran against the synchronized GM session on Drann Quays using the
Abandoned Zealot. The running assembly reported version `1.0.0`, build commit
`a53ac02c8eb05499f9d0fa592ce48c736c904ce1`, Release configuration and UTC build
timestamp `2026-12-24T01:46:11.5751874Z`.

| Observation | Verified result |
| --- | --- |
| Start | Grid cell `(54, 11)`, snapped one-cell footprint |
| Geometry | Square grid, 50 pixels per cell, `unitsPerCell = 5` |
| Native policy | `ONE_TWO_ONE`, rounding `NONE`, VBL movement blocking disabled |
| Request | Hypothetical `movementBudget: 40`, `limit: 512`, `includeDetails: false` |
| Search outcome | `status: success`, `searchComplete: true`, `resultsTruncated: false`, `detailsTruncated: false` |
| Reachable destinations | 118 distinct cells including the origin (117 movement destinations) |
| Expanded nodes | 218 |
| Initial request | Approximately 243 ms, measured by the consumer |
| Summary response | Approximately 7.6 KB of serialized result JSON |
| Detail request | `includeDetails: true`, same destinations, costs and step counts; 118 complete routes containing 703 ordered route cells with no truncation |
| Detailed response | Approximately 25.4 KB of serialized result JSON |

The timings and sizes describe the observed requests on this campaign snapshot.
The [offline open-grid reference](NATIVE-PATHFINDING.md#standalone-outward-reachability-proof)
contains 205 cells including the origin under the same scale, allowance and
metric. Drann Quays has movement topology and other campaign geometry. Its live
count of 118 is a separate observation under the native policy.

All six historical candidates were independently checked with
`preview_movement_path`. The complete reachability response included Candidate F
`(55, 19)` at 40 units and excluded Candidates A–D, whose repeated previews cost
70, 65, 75 and 75 units respectively. Candidate E `(57, 17)` was excluded from
the complete 40-unit region while its individual preview remained `exhausted`.
Candidate F's eight-step ordered route matched the independent preview.
The consumer also verified a newly discovered destination `(54, 18)` at 35 units
and seven steps, with an identical ordered route from each operation.

The earlier live attempt returned `work_limit` with zero expansions. The
documented bounded contour-selection correction was deployed before this retest.
Both summary and detailed requests completed successfully on the corrected build.
This is scenario-specific GM evidence. The hypothetical allowance does not
establish framework movement speed, movement-mode applicability or legality.
No campaign mutation was performed.

The resulting workflows are documented in
[Movement Budget and Grid-Scale Evaluation](SKILL-BIBLE.md#where-can-i-go-within-a-supplied-movement-budget)
and [Selecting the Closest Affordable Destination](SKILL-BIBLE.md#selecting-the-closest-affordable-destination).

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
