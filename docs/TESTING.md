# Testing and validation

Use this guide to choose validation from the changes made, reuse valid results,
and report evidence precisely. It complements the mandatory safeguards in
[AGENTS.md](../AGENTS.md#development-and-validation-requirements). AGENTS.md
remains authoritative for mandatory repository invariants.

## Choose validation by change

Start with the changed files and behavior, then identify affected components,
dependencies, runtime configuration and shared infrastructure. Run the
narrowest checks that establish the change's correctness. Expand coverage when
effects cross boundaries, test impact is uncertain, or an integration or
milestone boundary is reached.

| Change | Minimum appropriate validation |
| --- | --- |
| Documentation only | Check changed links, anchors, examples and consistency. Run `git diff --check`. Do not build or run application tests. |
| Isolated C# change | Compile the affected C# project/configuration and run new and directly affected C# tests. Add related regression coverage when behavior may be affected. Do not run Java suites unless Java code, dependencies, environment or shared behavior is affected. |
| Isolated Java change | Compile the affected Java module/configuration and run new and directly affected Java tests. Add related regression coverage when behavior may be affected. Do not run C# suites unless C# code, dependencies, environment or shared behavior is affected. |
| Shared infrastructure change | Validate each affected consumer and use integration testing. Run full regression when shared effects are broad, impact is uncertain, or the change reaches an integration/milestone boundary. |
| Protocol or native runtime change | Verify semantics against pinned upstream source, schemas and application JAR. Run targeted protocol/native tests and affected component regressions; use integration or full regression when cross-component behavior or impact warrants it. Separate source inspection, automated results and live observations in reports. |
| Security or authorization change | Test allowed and denied paths, cancellation, boundary and preservation cases as applicable. Include affected component regressions and independent review when cross-system authority or risk warrants it. Live mutation remains separately authorized. |
| Integration or milestone change | Run integration checks across affected components. Run full regression at major integration and milestone boundaries, before releases, after shared infrastructure changes, or when impact is uncertain. |

All implementation changes require successful compilation. New behavior needs
meaningful automated coverage for applicable success, failure, cancellation,
boundary and preservation scenarios. Maintain existing regression coverage and
do not reduce quality or coverage. Prefer representative protocol fixtures and
confirmed upstream semantics. Require `git diff --check` for every change.

## Validation levels

1. **Targeted tests** cover the changed behavior and directly affected cases.
   Use after an individual implementation change and when confirming a
   specific defect or boundary.
2. **Component regression** covers the relevant C# or Java component and
   nearby behavior. Use when a change can affect existing component behavior,
   beyond the directly changed case.
3. **Integration testing** verifies interactions across affected components,
   processes or protocol boundaries. Use for cross-component changes,
   shared infrastructure and milestone integration.
4. **Full regression** runs the project's complete relevant regression suites.
   Use at major milestone revisions and integration boundaries, before
   releases, after shared infrastructure changes, or when impact is uncertain.
   It is not an automatic requirement after every implementation increment.

Minor increments such as `.01`, `.02`, `.1` and `.2` do not by themselves
require full regression. Run targeted tests and affected component regression
appropriate to each increment. Full relevant C# and Java suites are expected at
major milestone revisions and integration boundaries. Release candidates
require comprehensive regression and integration validation. Shared
infrastructure, protocol boundary, security or authorization changes may
warrant broader testing regardless of increment numbering. Do not interpret
every completed sub-increment as a new full-regression requirement.

Choose only the level needed by the change. An unchanged component does not
need its suite rerun merely because another implementation increment finished.

## Reuse passing results

Reuse a prior passing result when the source files, dependencies, configuration, test data, runtime and relevant environment within that test's impact scope remain unchanged. Record the repository revision, test scope, relevant environment, result and whether evidence was reused or newly executed.

A change elsewhere in the repository does not automatically invalidate unrelated passing test results. Invalidate only the affected test scope when relevant dependencies or conditions change.

Do not rerun hundreds of C# tests solely because another implementation
increment completed. Do not rerun Java suites when no relevant Java code,
dependencies or environment changed. Reuse does not remove required targeted
checks for newly changed behavior.

Invalidate affected results when relevant source, dependencies, configuration,
runtime, test data or shared infrastructure changes; when the environment
differs materially; or when prior evidence is incomplete, ambiguous or
contradicted. Re-run only the invalidated scope unless the wider change calls
for broader validation.

## Model allocation

The primary agent directly performs routine builds, tests, evidence checks
and reporting. Delegate only when there is a clear benefit, such as independent
review of a high-risk change. See the [development guidance](DEVELOPMENT.md#delegation).

- **GPT-6.2 Sol — Light** handles routine compilation, focused validation and
  straightforward implementation.
- **GPT-6.2 Sol — Medium** is the default for substantive implementation,
  debugging, investigations and validation across components.
- **GPT-6 Luna — Light** handles explicitly scoped mechanical checks, simple
  documentation and tasks requiring minimal reasoning.
- **GPT-6 Astra — Medium** handles exceptional complexity, architectural
  investigations and independent high-risk reviews.

Choose based on expected total completion cost, including retries, context,
supervision overhead and owner time. Do not select Luna solely for lower
individual request cost. Prefer Sol when it is more likely to complete the
assigned increment reliably. Prefer isolating a failing case or narrowing the
increment before escalating capability. Preserve evidence and follow the
failure handling guidance below.

## Failure handling

For each failure, capture the command or test scope, exit code, source
revision, relevant environment and concise diagnostic output. Classify the
result as an implementation defect, environment failure, timeout or
inconclusive when evidence supports that classification. State uncertainty
when cause is not established.

A failed test is evidence to assess, not permission or a requirement for
unlimited troubleshooting. Capture the outcome and assess its relevance. When
investigation is within the approved scope, investigate proportionately;
continue unrelated authorized work when safe. Escalate genuine defects,
unresolved uncertainty and material risks with the relevant logs, source
revision and affected tests. Do not automatically retry failed operations or
repeat passing tests without an invalidation reason. Distinguish newly
executed checks from reused evidence and report limitations without claiming
more than was observed.

## Native and live validation safeguards

Native behavior must be checked against pinned MapTool source, protocol
schemas and application JAR. Do not infer semantics from message names.
Distinguish upstream source inspection, automated tests, live protocol checks
and owner UI observation. Report targeted and full regression results
separately.

Live development server checks follow these safeguards:

- Use the hosting GM client alone for routine live validation. At major
  milestone releases, check both hosting GM and player; claim player behavior
  only when directly observed.
- Use `MAPTOOL_GM_PASSWORD` when available and never display, log or otherwise
  expose its value. If unavailable, stop rather than requesting interactive
  password entry. Obtain supported command-level approval; do not bypass
  sandbox restrictions.
- Read-only authorization permits only requested read-only checks; it does
  not authorize campaign mutations. Live mutation requires explicit owner
  authorization naming the target campaign, approved operations and any
  permitted restoration. Never save or overwrite campaign files without
  explicit authorization.
- Verify an authoritative baseline before an authorized mutation. Affirm an
  application prompt only after verifying its displayed proposal matches the
  authorization. Verify authoritative results after each operation and at the
  end. Stop on unexpected state, failure or uncertain outcome; reconcile
  before proposing recovery. Never automatically retry an uncertain mutation
  or perform unapproved restoration.
- Keep automated integration testing isolated from personal MapTool instances
  and campaigns. Bound agent-driven watch runs to an explicit observation
  window, use a distinct test username, and verify each launched process exited
  and TCP disconnection completed before reporting cleanup.

Report exactly what was compiled, tested, inspected or observed. Do not claim
tests, live verification or cleanup that did not occur. At milestone review,
include validation scope, reused evidence, failures, limitations and unresolved
risks.
