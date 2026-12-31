# Application-mode supervisor integration tests

This Windows harness compiles the production `NativeAdapterProcess` and
`NativeLifecycleLog` sources into a test executable. It uses the Headless
checkout's guarded native resource fixture and the pinned MapTool 1.18.9
JAR. It needs .NET 10, Python, Java 21, and the Headless Gradle
`headless-production.jar`.

Build this project and run `run.py` with these positional arguments in order.

1. Headless checkout
2. Headless Gradle `headless-production.jar`
3. Verified MapTool 1.18.9 JAR
4. Java 21 installation directory
5. Built `MapTool.NativeSupervisor.Tests.dll`
6. A new directory for lifecycle evidence

The runner creates disposable Java data directories. It preserves the
lifecycle logs and verifies that the temporary directories are removed.
The controller-exit case terminates only the test controller it started
and observes the Java process independently through a Windows process
handle.

## Independent owner reconnection

Run `reconnect.py` with the same positional arguments described above,
using the built `MapTool.RuntimeOwner.dll` in place of the test driver's
DLL. This exercises the actual owner over its protected Windows named
pipe. The test terminates one controller with a guarded native resource
lookup pending, attaches a new controller to the same JVM, and checks
campaign identity, reply suppression and owner-only shutdown. Separate
fixtures qualify an abnormal child exit and the supervisor's forced
process-tree termination. The Windows sandbox token may require
approved execution to access the same-user pipe. The Java test guard
continues to enforce offline isolation.

Pass `--mcp <built-MapTool.Console.dll>` to run the same held-lookup
fixture through two real MCP stdio hosts. Supply the existing packaged
Java JAR. The runner verifies both MCP and direct controller shutdown
denial, native campaign and library commands, session replacement,
reply isolation, and clean MCP EOF before owner shutdown.

Pass `--console-handoff` together with `--mcp <built-MapTool.Console.dll>`
to qualify sequential MCP, interactive console and MCP attachment. The
harness opens disposable console windows, verifies a no-window status
query, and exercises the same guarded campaign and library. It records
whether the host processed an automated window close and separately
verifies abrupt console process loss when needed.

## Manual Close-button acceptance

Run from the MCP checkout in a regular Windows desktop session. Use
the production console and owner builds, the previously qualified
Headless application JAR, the pinned standalone MapTool 1.18.9 JAR,
Python and Java 21. The launcher and fixtures already enforce the
offline guard. No live campaign, personal profile or registered MCP
deployment is needed.

This example uses the retained local builds. If any path has moved,
substitute the corresponding qualified build or verified JAR.

```powershell
$headless = (Resolve-Path '../Headless MapTool').Path
$appJar = Join-Path $headless 'artifacts/i20a3/build/libs/headless-production.jar'
$standalone = 'F:/Headless-Runtimes/maptool/1.18.9/assets/23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9/MapTool-1.18.9.jar'
$ownerDll = (Resolve-Path 'artifacts/i20a3-owner-final/MapTool.RuntimeOwner.dll').Path
$consoleDll = (Resolve-Path 'artifacts/i20a5-console/MapTool.Console.dll').Path
$evidence = 'artifacts/i20a6-manual-' + [guid]::NewGuid().ToString('N')
python -I tests/MapTool.NativeSupervisor.Tests/reconnect.py $headless $appJar $standalone $env:JAVA_HOME $ownerDll $evidence --mcp $consoleDll --console-handoff --manual-close
```

1. Wait for the runner's `MANUAL CLOSE` prompt. The runner starts the
   owner and Java, creates a disposable campaign through MCP, checks
   `ApplicationReady` through the console, and prints the fixture console
   PID, Java PID and campaign ID. The popup's input and output are
   redirected to the harness, so its display can be blank.
2. Click **X** on that newly opened disposable console window only.
   Leave the runner and all other terminals open. Do not type
   `detach` or use Task Manager for this step. The prompt allows up to
   120 seconds. The manual branch sends no automated close message.
3. Confirm to the operator recording the run that the button was
   clicked and the window disappeared. A process exit establishes
   exit and pipe closure. The operator identifies the action.
4. Wait for `PASS handoff`. The harness checks the owner detach record,
   starts a new production console with `-console`, and checks
   `ApplicationReady`, the same Java PID and campaign ID. A fresh MCP
   session checks the same maps and registered library. The harness
   then requests shutdown on the owner's private input and checks
   Java exit code 0. It verifies temporary fixture cleanup.
5. Retain `handoff.json`, `handoff.jsonl`, `native-exit.txt` and the
   operator's confirmation. In `handoff.json`, confirm
   `windowClose.manual: true`, `windowClose.closePosted: false` and
   `windowClose.exitObserved: true`. The owner log must show the
   retired session's detach before the verification console attaches,
   and only one Java startup followed by owner-initiated shutdown.
   A timeout or an abruptly killed console alone does not pass this
   manual acceptance.

Pass `--concurrent --mcp <built-MapTool.Console.dll>` with the concurrent
owner build to qualify two real controller sessions and one native slot.
The harness provisions a disposable operate grant through owner stdin
and keeps the other session observe-only. It qualifies busy replies,
private correlation, late reply suppression, denied authority changes,
fresh generations, independent detach and owner shutdown during a held
native operation. No event subscription is used.

Add `--runtime-events` to that invocation to qualify opt-in notifications.
The runner uses production MCP, console and RuntimeOwner with the guarded
offline Java fixture. It verifies private replies, a held native registration,
an explicit gap on an unread pipe while MCP completes 96 queries, snapshot
recovery, reattachment, campaign replacement and final stopping hints.
Separate fixtures on the same pipe name check that an old epoch requires
a snapshot and that a forced fixture JVM exit reports unavailability.
The evidence directory records the missed range, snapshot identities and
cleanup results.
