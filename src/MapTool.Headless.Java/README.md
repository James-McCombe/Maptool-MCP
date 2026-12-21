# Native MapTool GM client — Stage 1

This bounded read-only proof of concept uses the repository's existing
`MapTool-1.18.9.jar` as the runtime. The JAR is verified by SHA-256 before
compilation. The source patch supplies the necessary GUI-dependent native
class adaptations on the Java classpath ahead of the original JAR.
The application JAR itself is unmodified.

## Windows prerequisites

- Java 21 JDK, including java and javac.
- The pinned MapTool application JAR in the repository root.
- The dependencies in the installed MapTool 1.18.9 app directory.
- MapTool source at revision `0016acbddd8958a588caa0c8faaee862420251e9`.
- PowerShell and Git.

From the repository root, set the paths to the available JDK, installed
application dependencies and pinned source checkout.

```powershell
$javaHome = 'C:\path\to\jdk-21'
$mapToolApp = 'C:\Program Files\Maptool 1.18.9\app'
$upstreamSource = 'C:\path\to\maptool-upstream-0016acbddd8958a588caa0c8faaee862420251e9'
$native = @{
    JavaHome = $javaHome
    MapToolApp = $mapToolApp
    UpstreamSource = $upstreamSource
}
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Test
```

Use the established password environment variable and choose a distinct
GM username. The development-server example uses the existing documented
loopback TCP endpoint.

```powershell
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action Run -ClientArguments @(
    '--host', '127.0.0.1',
    '--port', '51234',
    '--username', 'MCP-Stage1-Java',
    '--observe', '45',
    '--timeout', '60'
)
```

The password is retrieved from `MAPTOOL_GM_PASSWORD`. Host, port and
username may also be set through `MAPTOOL_HOST`, `MAPTOOL_PORT` and
`MAPTOOL_USERNAME`; arguments take precedence. Observation and initial
campaign timeout values are in seconds, between 1 and 600.

The program reports INITIALIZED, READY, campaign/map/token identities,
native session activity and DISCONNECTED. Send a line containing STOP
on standard input for graceful cancellation. Successful completion or
cancellation returns zero, failure returns a nonzero process status.
Output contains campaign metadata; treat captures as local campaign data.

The launcher keeps generated source, compiled classes and isolated process
data under ignored `artifacts/native-headless`. It compiles only the
adapted native classes and the small adapter/test sources using the pinned
runtime and its existing dependencies. The original source and JAR remain
untouched. See [the investigation](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#stage-1-native-gm-runtime)
for the validated scope and remaining runtime limitations.


## Persistent C# console (7.2e)

Run the launcher with -Action Build first, using the prerequisites above.
From the repository root set MAPTOOL_JAVA_HOME to the Java 21 JDK,
MAPTOOL_APP to the installed dependency directory if it differs from
C:/Program Files/Maptool 1.18.9/app, and MAPTOOL_GM_PASSWORD in the
environment. The root defaults to the working directory (override with
MAPTOOL_REPO).

```powershell
dotnet run --project src/MapTool.Console -- --host 127.0.0.1 --port 51234 --username MCP-Stage1-Java
```

Enter get_status, get_runtime_info, get_campaign_info, list_maps,
list_tokens or get_initiative followed by a map ID, get_token followed by
a map ID and token ID, or shutdown. Each result and native
event is printed as JSON. The adapter remains connected between requests.
`get_status` includes `gameDataStatus` (`pending`, `missing`, `malformed`,
`failed` or `ready`). The native handshake imports shared game data before
campaign readiness, and subsequent datastore messages are applied in EDT
order using the native remote-update store. Initial import failures clear
partial local data. An uncached asset-valued property cannot be imported
passively yet and reports failed synchronization, since the native importer
would otherwise wait for asset delivery on the same event path.
The existing C# standalone commands require --legacy-protocol as their
first argument during the transition.

Use `list_macros all`, `list_macros campaign`, `list_macros gm`,
`list_macros token`, `list_macros library` or `list_macros context` to
enumerate native macro metadata. The context scope includes selected tokens
from the adapter's own map context, campaign/GM buttons and library-token
candidates. See [scope and runtime coverage](../../docs/PROTOCOL.md#native-macro-enumeration-ipc-72g1).

Inspect one returned identity with `inspect_macro campaign <index> [id]`,
`inspect_macro gm <index> [id]`, or
`inspect_macro <token|library> <mapId> <tokenId> <index> [id]`.
Supply the inventory's ID when nonempty; an omitted ID represents an empty
native ID. The full native definition, command text, ownership, context and
lexical dependency candidates are returned as JSON. Treat source text as
local campaign data.

`list_add_on_libraries` lists the currently advertised add-on namespaces,
versions and asset keys. Reference updates are published as
`add_on_libraries_changed`. Script sources still require the matching MTLib
archive; this query does not retrieve assets or initialize libraries.

Use `get_add_on_archive <namespace> <assetKey>` with an advertised identity
to request and poll the native read-only MTLib download. When state is
`ready`, the result includes the verified metadata and script inventory.
`prepared: true` indicates that the original MTLib and its native resources
are retained in the isolated session. Preparation uses the native importer
and resource lookup without registration. The transfer limit is 64 MiB,
expanded archive content is limited to 64 MiB, and at most four prepared
libraries and 128 transfer identities are retained per session.
Use `inspect_add_on_script <namespace> <assetKey> <path>` with an exact
manifest path to retrieve source and lexical dependency hints. A pending
download or prepared library can be cancelled locally with
`cancel_add_on_archive <namespace> <assetKey>`. Cancellation, changed
advertisements and shutdown invalidate prepared resources.
The ordinary persistent client remains passive and reports `executionReady: false`.
Controlled native registration is available internally only to isolated synthetic
Java fixtures. It uses the native registry, shared datastore semantics and actual
JS/MTScript callback completion through a recording/failing, socket-free client.
The existing `-Action Test` runner exercises the four datastore flag cases,
registration and lifecycle failures, stale authorization and bounded process
shutdown. See [controlled registration](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-controlled-registration-boundary-increment-4).
Live registration and general macro execution remain deferred.

The isolated increment 5 fixtures adapt native MTScript and JavaScript map,
token, resolver and selection access to the synchronized native models.
They exercise local GM/campaign macro list operations, native trust and
argument semantics, structured presentation and error capture, and explicit
failure of unsupported input or deferred interaction paths. HTML is
captured with its original content and native options; scoped resource
requests remain restricted to the approved synthetic add-on. Captures do
not create windows or submit forms. The ordinary persistent adapter keeps
its passive execution boundary. Use `-Action TestSemantic` with the same
launcher parameters to run the targeted isolated fixture scenarios, or
`-Action Test` for the integrated Java regression suite. See
[semantic and presentation adapters](../../docs/HEADLESS-RUNTIME-INVESTIGATION.md#implemented-semantic-and-presentation-adapters-increment-5).
