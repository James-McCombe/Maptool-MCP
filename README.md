# MapTool MCP

An independent community project exploring a native, headless client for
MapTool and a future Model Context Protocol (MCP) interface. The goal is to let
AI agents interact with a MapTool campaign as independent multiplayer clients,
without screenshots or UI automation.

**The native MapTool protocol client is functional. The MCP interface is still
under development and is not included yet.** This project is not affiliated
with, endorsed by, or an official product of RPTools. MapTool is maintained by
RPTools; see the official [MapTool repository](https://github.com/RPTools/maptool).

## Current capabilities

Validated with a running, unmodified MapTool **1.18.9** server. The client
currently supports:

- Standard TCP role-password authentication and verification that the server
  assigned the GM role.
- Initial campaign snapshot retrieval and display of campaign, map, token,
  property and initiative data.
- Continuous watch mode for a documented subset of token, map and initiative
  updates, with a live in-memory cache and MapTool heartbeat traffic.
- A confirmed absolute token movement operation. It prompts before sending a
  move and verifies the resulting coordinates through an authoritative map
  refresh.
- A confirmed single token property update. It prompts before sending the
  native `setProperty` command and verifies the raw value through an
  authoritative map refresh.
- Authentication-only mode for handshake checks.

The latest recorded validation completed a Release build with zero warnings or
errors and passed all 48 automated tests. The owner live-validated Milestone
4.2 by changing the Mage token's HP from `40` to `25`; the authoritative map
refresh confirmed `25`, and the owner independently verified the change in the
MapTool UI. Milestone 4.1 movement was also live validated. The watch cache does
not cover every campaign message; unsupported message types are logged.

## Project direction

The long-term objective is a game-system-agnostic MCP integration that allows
AI agents to join MapTool as independent multiplayer clients. Potential uses
include an assistant or autonomous game master, AI-controlled player
characters, campaign and encounter construction, and connections to external
game-rules or campaign-memory MCP servers.

The native protocol library is kept separate from MCP and game-system-specific
functionality. Future MCP tools should build on this library rather than make
the protocol layer depend on a particular game system or agent framework.

## Architecture

- `src/MapTool.Protocol` contains TCP framing, Zstandard compression,
  authentication, protobuf DTOs generated from the pinned upstream schemas,
  snapshot handling, the in-memory cache, and confirmed token movement and
  property modification operations.
- `src/MapTool.Console` provides the console entry point, masked GM password
  prompt, command-line options, confirmation prompt and diagnostics.
- `tests/MapTool.Protocol.Tests` contains focused unit and simulated-TCP tests.
- `third_party/maptool/1.18.9` contains the unmodified upstream protobuf
  schemas, the upstream license, schema hashes and provenance record.

The client uses MapTool's standard framed TCP protocol directly. It does not
load or launch the MapTool JAR, initialize its graphical interface, or request
image assets. Campaign state is held in memory; there is no database or
persistent cache.

## Supported version

The protocol implementation is pinned to MapTool **1.18.9**, upstream commit
[`0016acbddd8958a588caa0c8faaee862420251e9`](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9).
Other versions are not claimed compatible until verified. The schemas in
`third_party/maptool/1.18.9/proto` are the source of truth for generated C# DTOs.

## Prerequisites

- Windows, Linux or macOS with the **.NET 10 SDK**. `global.json` pins SDK
  10.0.405 and allows later patch releases in the same feature band.
- A running MapTool 1.18.9 server reachable over TCP.
- Standard role-password authentication for GM login. Easy Connect is not
  supported by this client.
- An interactive terminal for the masked password prompt and mutation
  confirmation.

The standalone MapTool application is not a build or runtime dependency of this
project. The supplied local JAR and campaign files are intentionally excluded
from publication.

## Build and test

Run from the repository root:

```powershell
dotnet restore .\MapTool.slnx --locked-mode
dotnet build .\MapTool.slnx --configuration Release --no-restore
dotnet test .\MapTool.slnx --configuration Release --no-build --no-restore
```

Package versions and resolved dependencies are pinned in the project files and
`packages.lock.json` files. Protocol classes are generated during build from the
vendored schemas. `Grpc.Tools` is a build-time dependency; the client does not
use gRPC. NuGet packages are restored to the ignored `.packages/` directory.

## Console examples

All commands use `MAPTOOL_GM_PASSWORD` from the current process environment
when it is non-empty. Otherwise, they prompt for the GM password without
exposing it as a command-line argument. Replace the sample host, port and
username with values for the local server.

To enter the password without putting it in command history, set the variable
interactively for the current PowerShell session, run a console command in that
same session, then remove the variable:

```powershell
$securePassword = Read-Host 'MapTool GM password' -AsSecureString
$MAPTOOL_GM_PASSWORD = [System.Net.NetworkCredential]::new('', $securePassword).Password
$env:MAPTOOL_GM_PASSWORD = $MAPTOOL_GM_PASSWORD
Remove-Variable MAPTOOL_GM_PASSWORD, securePassword

# Run any MapTool console mode here, for example:
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --auth-only

Remove-Item Env:MAPTOOL_GM_PASSWORD
```

The environment value is read by the console process and is not written to
project files or configuration. Removing it at the end clears it from the
current PowerShell session. Close any child console process before cleanup.

Environment-variable authentication has been live validated by the owner
against MapTool 1.18.9: the console authenticated as GM without prompting,
retrieved the campaign snapshot, and disconnected cleanly.

Authenticate and retrieve the initial snapshot:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60
```

Test only GM authentication:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --auth-only
```

Watch supported campaign changes until Ctrl+C:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --watch
```

Move a token after snapshot verification and interactive confirmation:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --move-token --map-id <map-id> --token-id <token-id> --x <x> --y <y>
```

Movement success is reported only after a targeted server map refresh shows the
requested coordinates. A sent message alone is not considered confirmation.
See the [Milestone 4.1 live test procedure](#token-movement-live-test) below for
the validated sample IDs and target coordinates.

### Token movement live test

With the test campaign open on a MapTool 1.18.9 server at `127.0.0.1:51234`, run
the following from an interactive PowerShell terminal:

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --move-token --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id 4A84C3FB887A4C62BD112205FD92B531 --x 600 --y 500
```

Check the displayed map, token name and current/requested coordinates. Press
`Y` to send the move or `N`, Enter or Escape to cancel. The program reports
success only after the server returns the requested coordinates in a targeted
map refresh.

## Synchronization scope

Watch mode applies token create/edit/remove, selected token property/state and
position updates, map create/rename/remove, and initiative-list/entry updates.
It sends MapTool's 20-second heartbeat and processes messages in arrival order.
Other message types are logged as unsupported because they may affect campaign
state outside this cache subset. A disconnect marks the cached state as stale;
automatic reconnection is not implemented.

MapTool's `StartTokenMoveMsg`, `UpdateTokenMoveMsg`,
`ToggleTokenMoveWaypointMsg`, and `StopTokenMoveMsg` represent transient move
selection and path previews, not committed token coordinates. Persistent
movement uses `UpdateTokenPropertyMsg` with `setXY`; MapTool's GUI drag
completion can also send a full `PutTokenMsg`. `SetTokenLocationMsg` carries a
screen location for the special `Table` client, which converts it to map
coordinates before sending a token update.

### Set one token property

Milestone 4.2 adds a game-system-agnostic operation for setting one raw string
property on an existing token. It sends MapTool 1.18.9's native
`UpdateTokenPropertyMsg` with `setProperty`, then requests a targeted map
refresh and reports success only when the returned token contains the exact
requested value. Other token properties are preserved. The owner must confirm
the displayed current and requested raw values before the command is sent; an
absent property is shown as `<absent>`, while an empty string is shown as `<>`.

```powershell
dotnet run --project .\src\MapTool.Console\MapTool.Console.csproj --configuration Release -- --host 127.0.0.1 --port 51234 --username MCP-GM --snapshot-timeout 60 --set-token-property --map-id 22B77CB4EC7A45D09BFF5F847CCBB6B9 --token-id E5F2BCD093844F008CCA6A2EF16FA665 --property-name HP --property-value 25
```

Check that the displayed token is Mage, the current raw value is `40`, and the
requested value is `25`. Press `Y` to apply it, or `N`, Enter or Escape to
cancel. MapTool treats the property name as a string key and this client treats
the value as an uninterpreted string.

### Token property live validation

Milestone 4.2 passed owner live validation against MapTool 1.18.9. The Mage
token's `HP` property was changed from `40` to `25` using the native
`setProperty` command. The authoritative map refresh confirmed `25`, and the
owner independently verified the value in the MapTool UI.

## Development roadmap

1. Continue testing the native protocol library against the pinned MapTool
   version and improve synchronization coverage where upstream semantics are
   confirmed.
2. Add further protocol operations as small, explicitly verified milestones,
   with authoritative server-state checks for mutations.
3. Design and implement a separate MCP server that exposes carefully scoped
   campaign inspection and control tools over the native protocol client.
4. Explore agent roles such as assistant GM, autonomous GM and AI-controlled
   player characters, plus optional adapters for external rules and campaign
   memory services.

These are future directions, not current capabilities. No MCP interface,
pathfinding or game-system-specific behavior is implemented yet.

## Licensing and attribution

The root [`LICENSE`](LICENSE) preserves the repository's AGPL version 3 license
text. Project source headers and project metadata specify
`AGPL-3.0-or-later`; the later-version option in those notices is retained.
Protocol schemas and protocol behavior derive from RPTools MapTool 1.18.9.
Copyright belongs to RPTools and the respective contributors. The pinned
upstream license, schema hashes and retrieval details are preserved under
[`third_party/maptool/1.18.9`](third_party/maptool/1.18.9), and additional notices
are in [`NOTICE`](NOTICE).

NuGet dependencies retain their respective licenses and notices; the dependency
list is summarized in `NOTICE`, and exact versions are recorded in package
lock files. Preserve applicable third-party notices when distributing builds.
