// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net.Sockets;
using System.Text;
using MapTool.Protocol;
using Maptool;
using MapTool.Protocol.Authentication;
using MapTool.Protocol.Snapshots;
using MapTool.ConsoleApp;

if (args.Length == 1 && args[0] is "--help" or "-h")
{
    PrintUsage();
    return 0;
}
var snapshotTimeoutSeconds = 30;
var authOnly = false;
var watch = false;
var moveToken = false;
var setTokenProperty = false;
var advanceInitiative = false;
string host = "";
string username = "";
string mapId = "";
string tokenId = "";
string propertyName = "";
string propertyValue = "";
var port = 0;
var x = 0;
var y = 0;
var hasX = false;
var hasY = false;
var hasPropertyValue = false;
var valid = true;
for (var i = 0; i < args.Length; i++)
{
    switch (args[i])
    {
        case "--host" when i + 1 < args.Length: host = args[++i]; break;
        case "--port" when i + 1 < args.Length: valid &= int.TryParse(args[++i], out port); break;
        case "--username" when i + 1 < args.Length: username = args[++i]; break;
        case "--map-id" when i + 1 < args.Length: mapId = args[++i]; break;
        case "--token-id" when i + 1 < args.Length: tokenId = args[++i]; break;
        case "--property-name" when i + 1 < args.Length: propertyName = args[++i]; break;
        case "--property-value" when i + 1 < args.Length: hasPropertyValue = true; propertyValue = args[++i]; break;
        case "--x" when i + 1 < args.Length: hasX = int.TryParse(args[++i], out x); valid &= hasX; break;
        case "--y" when i + 1 < args.Length: hasY = int.TryParse(args[++i], out y); valid &= hasY; break;
        case "--auth-only": authOnly = true; break;
        case "--watch": watch = true; break;
        case "--move-token": moveToken = true; break;
        case "--set-token-property": setTokenProperty = true; break;
        case "--advance-initiative": advanceInitiative = true; break;
        case "--snapshot-timeout" when i + 1 < args.Length:
            valid &= int.TryParse(args[++i], out snapshotTimeoutSeconds) && snapshotTimeoutSeconds is > 0 and <= 3600;
            break;
        default: valid = false; break;
    }
}
if (!valid || (authOnly && watch) || (new[] { moveToken, setTokenProperty, advanceInitiative }.Count(mode => mode) > 1) || (advanceInitiative && (authOnly || watch || string.IsNullOrWhiteSpace(mapId))) ||
    (moveToken && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || !hasX || !hasY)) ||
    (setTokenProperty && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || string.IsNullOrWhiteSpace(propertyName) || !hasPropertyValue)) ||
    (moveToken && (!string.IsNullOrEmpty(propertyName) || hasPropertyValue)) ||
    (setTokenProperty && (hasX || hasY)) ||
    (advanceInitiative && (!string.IsNullOrEmpty(tokenId) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue)) ||
    (!moveToken && !setTokenProperty && !advanceInitiative && (!string.IsNullOrEmpty(mapId) || !string.IsNullOrEmpty(tokenId) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue)) ||
    string.IsNullOrWhiteSpace(host) || port is < 1 or > 65535 || string.IsNullOrWhiteSpace(username) ||
    args.Any(a => a.Any(char.IsControl)))
{
    PrintUsage();
    return 2;
}
var environmentPassword = Environment.GetEnvironmentVariable("MAPTOOL_GM_PASSWORD");
if (string.IsNullOrEmpty(environmentPassword) && Console.IsInputRedirected)
{
    Console.Error.WriteLine("An interactive terminal is required for masked password input.");
    return 2;
}

using var cancelled = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; cancelled.Cancel(); };
try
{
    var password = PasswordResolver.Resolve(environmentPassword, () => ReadPassword(cancelled.Token));
    var session = new MapToolSession(message => Console.Error.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] {message}"));
    if (moveToken)
    {
        var result = await session.MoveTokenAsync(host, port, username, password, mapId, tokenId, x, y,
            (request, token) =>
            {
                Console.WriteLine($"Map {request.MapId}; token {request.TokenName} ({request.TokenId})");
                Console.WriteLine($"Current coordinates: X={request.CurrentX}, Y={request.CurrentY}");
                Console.WriteLine($"Requested coordinates: X={request.RequestedX}, Y={request.RequestedY}");
                return Task.FromResult(ReadConfirmation(token));
            }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Cancelled)
        {
            Console.WriteLine("Move cancelled. No movement command was sent.");
            return 0;
        }
        if (result.Confirmed)
        {
            Console.WriteLine($"Server confirmed {result.Request.TokenName} at X={result.ServerX}, Y={result.ServerY}.");
            return 0;
        }
        Console.Error.WriteLine($"Move not confirmed. Latest authoritative server coordinates: X={result.ServerX?.ToString() ?? "unknown"}, Y={result.ServerY?.ToString() ?? "unknown"}.");
        return 1;
    }
    if (setTokenProperty)
    {
        var result = await session.SetTokenPropertyAsync(host, port, username, password, mapId, tokenId,
            propertyName, propertyValue,
            (request, token) =>
            {
                Console.WriteLine($"Map {request.MapId}; token {request.TokenName} ({request.TokenId})");
                Console.WriteLine($"Property: {request.PropertyName}");
                Console.WriteLine($"Current raw value: {(request.CurrentValueExists ? $"<{request.CurrentRawValue}>" : "<absent>")}");
                Console.WriteLine($"Requested raw value: <{request.RequestedRawValue}>");
                return Task.FromResult(ReadConfirmation(token));
            }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Cancelled)
        {
            Console.WriteLine("Property update cancelled. No modification command was sent.");
            return 0;
        }
        if (result.Confirmed)
        {
            Console.WriteLine($"Server confirmed token {result.Request.TokenName} property '{result.Request.PropertyName}' = '{result.ServerRawValue}'.");
            return 0;
        }
        Console.Error.WriteLine($"Property update not confirmed. Latest authoritative raw value: {(result.ServerValueExists ? $"'{result.ServerRawValue}'" : "<absent>")}.");
        return 1;
    }
    if (advanceInitiative)
    {
        var result = await session.AdvanceInitiativeAsync(host, port, username, password, mapId,
            (request, token) =>
            {
                Console.WriteLine($"Map {request.MapName} (ID: {request.MapId})");
                Console.WriteLine($"Current: round {request.CurrentRound}, entry {request.CurrentEntry}, active token {request.CurrentTokenName ?? "<none>"}");
                Console.WriteLine($"Proposed: round {request.ProposedRound}, entry {request.ProposedEntry}, active token {request.ProposedTokenName ?? "<none>"}");
                return Task.FromResult(ReadConfirmation(token));
            }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.NoEntries)
        {
            Console.WriteLine("The initiative list is empty; there is nothing to advance.");
            return 0;
        }
        if (result.Cancelled)
        {
            Console.WriteLine("Initiative advancement cancelled. No update was sent.");
            return 0;
        }
        if (result.ConcurrentChange)
        {
            Console.Error.WriteLine("Initiative changed while awaiting confirmation. No update was sent; review the current initiative state and retry.");
            return 1;
        }
        if (result.Confirmed)
        {
            Console.WriteLine($"Server confirmed round {result.ServerRound}, entry {result.ServerCurrent}, active token {result.ServerTokenName ?? "<none>"}.");
            return 0;
        }
        Console.Error.WriteLine($"Initiative advancement not confirmed. Latest authoritative state: round {result.ServerRound}, entry {result.ServerCurrent}, active token {result.ServerTokenName ?? "<none>"}.");
        return 1;
    }
    if (watch)
    {
        await session.WatchCampaignAsync(host, port, username, password,
            cache =>
            {
                CampaignSnapshotPrinter.Print(cache.Campaign, Console.Out);
                Console.WriteLine("Campaign cache initialized. Monitoring changes; press Ctrl+C to disconnect.");
            },
            change => Console.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] {change}"),
            warning => Console.Error.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] WARNING: {warning}"),
            cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        Console.WriteLine("Watch stopped. Connection closed.");
        return 0;
    }

    var campaign = await session.AuthenticateGmAsync(host, port, username, password, cancelled.Token,
        receiveSnapshot: !authOnly, snapshotTimeout: TimeSpan.FromSeconds(snapshotTimeoutSeconds));
    if (authOnly)
        Console.WriteLine("Authenticated as GM. Connection closed.");
    else
    {
        if (campaign is null) throw new MapToolAuthenticationException("Campaign snapshot was not returned.");
        CampaignSnapshotPrinter.Print(campaign, Console.Out);
        Console.WriteLine("Campaign snapshot received. Connection closed.");
    }
    return 0;
}
catch (OperationCanceledException)
{
    Console.Error.WriteLine("Cancelled.");
    return 1;
}
catch (MapToolAuthenticationException e)
{
    Console.Error.WriteLine($"Authentication failed: {e.Message}");
    return 1;
}
catch (TimeoutException e)
{
    Console.Error.WriteLine(e.Message);
    return 1;
}
catch (MapToolSession.MapToolConnectionLostException e)
{
    Console.Error.WriteLine($"Connection lost. {e.Message}");
    return 1;
}
catch (SocketException e)
{
    Console.Error.WriteLine($"TCP connection failed ({e.SocketErrorCode}). Check the host, port and server TCP settings.");
    return 1;
}
catch (EndOfStreamException)
{
    Console.Error.WriteLine("The server closed the connection before authentication completed.");
    return 1;
}
catch (IOException)
{
    Console.Error.WriteLine("The connection or message framing failed before authentication completed.");
    return 1;
}
catch (Exception)
{
    // Never echo arbitrary exception text: external libraries may include sensitive payloads.
    Console.Error.WriteLine("Authentication could not complete because of a local or protocol error.");
    return 1;
}

static void PrintUsage() => Console.Error.WriteLine(
    "Usage: dotnet run --project src/MapTool.Console -- --host <host> --port <port> --username <name> [--snapshot-timeout <seconds>] [--auth-only | --watch | --advance-initiative --map-id <id> | --move-token --map-id <id> --token-id <id> --x <int> --y <int> | --set-token-property --map-id <id> --token-id <id> --property-name <name> --property-value <value>]\n" +
    "Set MAPTOOL_GM_PASSWORD in the process environment or enter the GM password interactively. Snapshot mode is default; --auth-only preserves authentication mode; --watch monitors supported changes; mutation modes request confirmation then verify authoritative server state.");

static string ReadPassword(CancellationToken cancellationToken)
{
    Console.Write("GM password: ");
    var password = new StringBuilder();
    try
    {
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            // Poll so Ctrl+C can cancel even while waiting for a key.
            if (!Console.KeyAvailable) { Thread.Sleep(25); continue; }
            var key = Console.ReadKey(intercept: true);
            if (key.Key == ConsoleKey.Enter)
                return password.ToString();
            if (key.Key == ConsoleKey.Backspace && password.Length > 0)
            {
                password.Length--;
                Console.Write("\b \b");
            }
            else if (!char.IsControl(key.KeyChar))
            {
                password.Append(key.KeyChar);
                Console.Write('*');
            }
        }
    }
    finally { password.Clear(); Console.WriteLine(); }
}

static bool ReadConfirmation(CancellationToken cancellationToken)
{
    Console.Write("Send this change to MapTool? [y/N] ");
    while (true)
    {
        cancellationToken.ThrowIfCancellationRequested();
        if (!Console.KeyAvailable) { Thread.Sleep(25); continue; }
        var key = Console.ReadKey(intercept: true).Key;
        if (key is ConsoleKey.Enter or ConsoleKey.N or ConsoleKey.Escape)
        {
            Console.WriteLine("No");
            return false;
        }
        if (key == ConsoleKey.Y)
        {
            Console.WriteLine("Yes");
            return true;
        }
    }
}
