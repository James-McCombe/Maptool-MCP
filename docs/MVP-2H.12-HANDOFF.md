# MVP 2H.12-R1–R3 handoff

The owner paused testing and investigation at 17:14 UTC on 23 December 2026.
The two running processes finished normally. No further runs were launched.
The checkpoint is open for review.

## Where testing stopped

The **Gameplay** regression stopped once with exit 1 before writer admission.
`Invoke-IsolatedPf2ePassive.ps1` line 65 reported
`Unexpected live TCP connections for the isolated endpoint or process`
during `Assert-IsolatedPairTcpState Unconnected`. The host was ready and
the loopback listener was present. At least one additional TCP row matched
the process or endpoint. The guard did not retain the row's state or peer.
The cause is **inconclusive**. There is no evidence identifying another
client, a stale socket or a product defect.

The writer had not started. The host recorded `wireWrites=0`,
`moveCount=0` and `nextCount=0`. Process exit and TCP cleanup were verified.
Gameplay remains unverified. Datastore, Callback and Ordinary were never
started in this regression pass. No retry was made.

## Implementation and evidence

The pre-publication base on `main` was `35cff7710753149862e9612b6ea2586f6ae19188`.
MapTool 1.18.9 and production authorization are unchanged.

- R1 (`ef3d3b3a5ff34a69b11becff86240cb45420ad73`) adds the offline
  resource-order proof and its tests.
- R2–R3 (`aa71f4141c3faa2d07dcda355bc0edabd43a42b0`) adds test-only
  authorization, per-operation evidence, a synthetic pursuit driver and tests.

| Completed work | Recorded outcome |
| --- | --- |
| R1 fixed and two adaptive proofs | Exit 0. Each process matched 23 writes. Adaptive qualification is offline only. |
| R2–R3 restricted synthetic host | Exit 0. Ten moves and ten advances completed two full rounds, from the start of round 2 to the start of round 4. All 148 messages matched. A fresh observer verified three maps and the datastore. |
| Other hosted regressions | Default, Chase, Framework, Combined, Linked and Vanilla passed. These are distinct from Gameplay. |
| Offline PF2E packed and DTO rehearsals | Both exited 0 with 10 moves, 10 advances and 122 verified state frames each. The DTO run finished after the pause request. Campaign hashes matched. |
| Native and isolated suites | Native Java and isolated campaign suites exited 0. Restricted offline coverage included 11 targeted cases. |
| Release build and .NET tests | Zero build errors or warnings. The full run finished after the pause request with exit 0. All 503 passed, including seven IPC cases. No failures or skips. |

## Earlier failures and limits

- **Confirmed helper defects, corrected before the pause.** Adaptive order
  initially rejected an object/string glossary overlap. A detached fixture
  also tried to access a missing native campaign. Both exited 1. Subsequent
  runs of the affected cases passed.
- **Environment and reporting.** A shell policy blocked an early launch.
  An adaptive child later exited 0 but mixed diagnostics prevented reliable
  parsing. That attempt was inconclusive. Two separate adaptive proofs passed.
- **Timeouts.** The deliberate stalled-transfer case passed. No unresolved
  wall-clock timeout was reported for this checkpoint.
- **Still unverified.** There was no connected PF2E execution, stock-host
  comparison or witnessed pursuit. Repeated identical datastore replacements
  remain unconfirmed on a stock host. The earlier 6C.3D outcome remains
  uncertain. No personal server or production campaign was used.

The [milestone history](../CHANGELOG.md#mvp-2h12-r1r3-isolated-framework-validation)
records the successful runs. Local, Git-ignored evidence is in
`artifacts/mvp-2h12-handoff-20261223T1714Z/`. It contains a sanitized
run summary (`run-summary.log`), a SHA-256 inventory (`worktree-files.tsv`)
and a snapshot (`worktree.zip`) of the 28 modified and 11 untracked files
before this handoff and the changelog pause note. These local records
duplicate source or capture session-specific evidence and stay outside Git. Temporary
run stages were cleaned up. Full raw transcripts and the extra TCP row
are unavailable. Further investigation awaits a new owner request.
