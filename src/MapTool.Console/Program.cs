// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text;
using MapTool.Protocol;
using Maptool;
using MapTool.Protocol.Snapshots;
using MapTool.Protocol.Transport;
using MapTool.ConsoleApp;

if (args.Length == 1 && args[0] is "--help" or "-h")
{
    PrintUsage();
    return 0;
}
var snapshotTimeoutSeconds = 30;
const int MiB = 1024 * 1024;
var compressedLimitMiB = MapToolMessageLimits.DefaultCompressedBytes / MiB;
var decompressedLimitMiB = MapToolMessageLimits.DefaultDecompressedBytes / MiB;
var authOnly = false;
var watch = false;
var interactive = false;
var reconcile = false;
var verbose = false;
var inspectTokens = false;
var tokenIds = new List<string>();
var moveToken = false;
var setTokenProperty = false;
var advanceInitiative = false;
var addToInitiative = false;
var removeFromInitiative = false;
var setInitiativeValue = false;
var sortInitiative = false;
var sortDirection = InitiativeSortDirection.Descending;
var hasSortDirection = false;
var moveInitiativeEntry = false;
var initiativeEntryIndex = -1;
var hasInitiativeEntryIndex = false;
var moveDirection = InitiativeMoveDirection.Up;
var hasMoveDirection = false;
var setInitiativeHolding = false;
var holding = false;
var hasHolding = false;
string host = "";
string username = "";
string mapId = "";
string tokenId = "";
string propertyName = "";
string propertyValue = "";
string initiativeValue = "";
var port = 0;
var x = 0;
var y = 0;
var hasX = false;
var hasY = false;
var hasPropertyValue = false;
var hasInitiativeValue = false;
var valid = true;
for (var i = 0; i < args.Length; i++)
{
    switch (args[i])
    {
        case "--host" when i + 1 < args.Length: host = args[++i]; break;
        case "--port" when i + 1 < args.Length: valid &= int.TryParse(args[++i], out port); break;
        case "--username" when i + 1 < args.Length: username = args[++i]; break;
        case "--map-id" when i + 1 < args.Length: mapId = args[++i]; break;
        case "--token-id" when i + 1 < args.Length:
            tokenId = args[++i];
            tokenIds.Add(tokenId);
            break;
        case "--property-name" when i + 1 < args.Length: propertyName = args[++i]; break;
        case "--property-value" when i + 1 < args.Length: hasPropertyValue = true; propertyValue = args[++i]; break;
        case "--initiative-value" when i + 1 < args.Length: hasInitiativeValue = true; initiativeValue = args[++i]; break;
        case "--sort-direction" when i + 1 < args.Length:
            hasSortDirection = true;
            var direction = args[++i];
            if (direction.Equals("descending", StringComparison.OrdinalIgnoreCase)) sortDirection = InitiativeSortDirection.Descending;
            else if (direction.Equals("ascending", StringComparison.OrdinalIgnoreCase)) sortDirection = InitiativeSortDirection.Ascending;
            else valid = false;
            break;
        case "--entry-index" when i + 1 < args.Length:
            hasInitiativeEntryIndex = int.TryParse(args[++i], out initiativeEntryIndex) && initiativeEntryIndex >= 0;
            valid &= hasInitiativeEntryIndex;
            break;
        case "--direction" when i + 1 < args.Length:
            hasMoveDirection = true;
            var moveDirectionText = args[++i];
            if (moveDirectionText.Equals("up", StringComparison.OrdinalIgnoreCase)) moveDirection = InitiativeMoveDirection.Up;
            else if (moveDirectionText.Equals("down", StringComparison.OrdinalIgnoreCase)) moveDirection = InitiativeMoveDirection.Down;
            else valid = false;
            break;
        case "--holding" when i + 1 < args.Length:
            hasHolding = true;
            var holdingText = args[++i];
            if (holdingText.Equals("true", StringComparison.OrdinalIgnoreCase)) holding = true;
            else if (holdingText.Equals("false", StringComparison.OrdinalIgnoreCase)) holding = false;
            else valid = false;
            break;
        case "--x" when i + 1 < args.Length: hasX = int.TryParse(args[++i], out x); valid &= hasX; break;
        case "--y" when i + 1 < args.Length: hasY = int.TryParse(args[++i], out y); valid &= hasY; break;
        case "--auth-only": authOnly = true; break;
        case "--watch": watch = true; break;
        case "--interactive": interactive = true; break;
        case "--reconcile": reconcile = true; watch = true; break;
        case "--verbose": verbose = true; break;
        case "--inspect-tokens": inspectTokens = true; break;
        case "--move-token": moveToken = true; break;
        case "--set-token-property": setTokenProperty = true; break;
        case "--advance-initiative": advanceInitiative = true; break;
        case "--add-to-initiative": addToInitiative = true; break;
        case "--remove-from-initiative": removeFromInitiative = true; break;
        case "--set-initiative-value": setInitiativeValue = true; break;
        case "--sort-initiative": sortInitiative = true; break;
        case "--move-initiative-entry": moveInitiativeEntry = true; break;
        case "--set-initiative-holding": setInitiativeHolding = true; break;
        case "--max-compressed-mib" when i + 1 < args.Length:
            valid &= int.TryParse(args[++i], out compressedLimitMiB) && compressedLimitMiB is > 0 and <= MapToolMessageLimits.MaximumSupportedBytes / MiB;
            break;
        case "--max-decompressed-mib" when i + 1 < args.Length:
            valid &= int.TryParse(args[++i], out decompressedLimitMiB) && decompressedLimitMiB is > 0 and <= MapToolMessageLimits.MaximumSupportedBytes / MiB;
            break;
        case "--snapshot-timeout" when i + 1 < args.Length:
            valid &= int.TryParse(args[++i], out snapshotTimeoutSeconds) && snapshotTimeoutSeconds is > 0 and <= 3600;
            break;
        default: valid = false; break;
    }
}
if (!valid || (interactive && (watch || authOnly || reconcile || Console.IsInputRedirected)) || (reconcile && (Console.IsInputRedirected || string.IsNullOrWhiteSpace(mapId) || !string.IsNullOrEmpty(tokenId) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue || hasInitiativeValue)) || (verbose && !watch) || (authOnly && watch) || (new[] { inspectTokens, moveToken, setTokenProperty, advanceInitiative, addToInitiative, removeFromInitiative, setInitiativeValue, sortInitiative, moveInitiativeEntry, setInitiativeHolding }.Count(mode => mode) > 1) ||
    (inspectTokens && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || tokenIds.Count == 0 ||
        tokenIds.Any(string.IsNullOrWhiteSpace) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue || hasInitiativeValue)) ||
    (sortInitiative && (authOnly || watch || string.IsNullOrWhiteSpace(mapId))) ||
    (!sortInitiative && hasSortDirection) ||
    (moveInitiativeEntry && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || !hasInitiativeEntryIndex || !hasMoveDirection)) ||
    (!moveInitiativeEntry && !setInitiativeHolding && hasInitiativeEntryIndex) ||
    (!moveInitiativeEntry && hasMoveDirection) ||
    (setInitiativeHolding && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || !hasInitiativeEntryIndex || !hasHolding || hasMoveDirection)) ||
    (!setInitiativeHolding && hasHolding) ||
    (advanceInitiative && (authOnly || watch || string.IsNullOrWhiteSpace(mapId))) ||
    (addToInitiative && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || !hasInitiativeValue)) ||
    (removeFromInitiative && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || hasInitiativeValue)) ||
    (setInitiativeValue && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || !hasInitiativeValue)) ||
    (moveToken && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || !hasX || !hasY)) ||
    (setTokenProperty && (authOnly || watch || string.IsNullOrWhiteSpace(mapId) || string.IsNullOrWhiteSpace(tokenId) || string.IsNullOrWhiteSpace(propertyName) || !hasPropertyValue)) ||
    (moveToken && (!string.IsNullOrEmpty(propertyName) || hasPropertyValue)) ||
    (setTokenProperty && (hasX || hasY)) ||
    ((moveToken || setTokenProperty || advanceInitiative || removeFromInitiative) && hasInitiativeValue) ||
    (advanceInitiative && (!string.IsNullOrEmpty(tokenId) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue || hasInitiativeValue)) ||
    ((addToInitiative || removeFromInitiative || setInitiativeValue) && (hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue)) ||
    ((moveInitiativeEntry || setInitiativeHolding || sortInitiative || advanceInitiative) && (!string.IsNullOrEmpty(tokenId) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue || hasInitiativeValue)) ||
    (!interactive && !reconcile && !inspectTokens && !moveToken && !setTokenProperty && !advanceInitiative && !addToInitiative && !removeFromInitiative && !setInitiativeValue && !sortInitiative && !moveInitiativeEntry && !setInitiativeHolding && (!string.IsNullOrEmpty(mapId) || !string.IsNullOrEmpty(tokenId) || hasX || hasY || !string.IsNullOrEmpty(propertyName) || hasPropertyValue || hasInitiativeValue)) ||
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

var authenticated = false;
var initiativeOperation = advanceInitiative || sortInitiative || moveInitiativeEntry || setInitiativeHolding ||
    addToInitiative || removeFromInitiative || setInitiativeValue;
using var cancelled = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; cancelled.Cancel(); };
try
{
    var password = PasswordResolver.Resolve(environmentPassword, () => ReadPassword(cancelled.Token));
    var limits = new MapToolMessageLimits(compressedLimitMiB * MiB, decompressedLimitMiB * MiB);
    var session = new MapToolSession(message => Console.Error.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] {message}"), limits);
    session.Authenticated += () => authenticated = true;
    if (inspectTokens)
    {
        var result = await session.InspectTokensAsync(host, port, username, password, mapId, tokenIds,
            cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Map is null)
        {
            Console.Error.WriteLine($"Map {mapId} was absent or removed during inspection.");
            return 1;
        }
        Console.WriteLine($"Map: {result.Map.Name} (ID: {result.Map.Id})");
        foreach (var token in result.Tokens)
            TokenInspectionPrinter.Print(token, Console.Out);
        foreach (var missing in result.MissingTokenIds)
            Console.Error.WriteLine($"Token {missing} was missing from the refreshed map.");
        return result.MissingTokenIds.Count == 0 ? 0 : 1;
    }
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
            Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeTargetChanged);
            return 1;
        }
        if (result.Confirmed)
        {
            Console.WriteLine($"Server confirmed round {result.ServerRound}, entry {result.ServerCurrent}, active token {result.ServerTokenName ?? "<none>"}.");
            return 0;
        }
        Console.Error.WriteLine($"Initiative advancement not confirmed. Latest authoritative state: round {result.ServerRound}, entry {result.ServerCurrent}, active token {result.ServerTokenName ?? "<none>"}.");
        Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeUnverified);
        return 1;
    }
    if (sortInitiative)
    {
        var result = await session.SortInitiativeAsync(host, port, username, password, mapId, sortDirection,
            (request, token) =>
            {
                PrintInitiativeSortState("Current", request.CurrentState, request.MapTokens);
                PrintInitiativeSortState("Proposed", request.ProposedState, request.MapTokens);
                return Task.FromResult(ReadConfirmation(token));
            }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Cancelled) { Console.WriteLine("Initiative sorting cancelled. No update was sent."); return 0; }
        if (result.ConcurrentChange) { Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeTargetChanged); return 1; }
        if (result.Confirmed) { Console.WriteLine(result.NoChange ? "Initiative is already in the requested order; no update was sent." : $"Server confirmed initiative sorted {sortDirection.ToString().ToLowerInvariant()}."); return 0; }
        Console.Error.WriteLine("Initiative sorting was not confirmed by authoritative server state.");
        Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeUnverified);
        return 1;
    }
    if (moveInitiativeEntry)
    {
        var result = await session.MoveInitiativeEntryAsync(host, port, username, password, mapId, initiativeEntryIndex, moveDirection,
            (request, token) =>
            {
                Console.WriteLine($"Map {request.MapName} (ID: {request.MapId}); moving entry {request.EntryIndex} {request.Direction.ToString().ToLowerInvariant()}");
                PrintInitiativeSortState("Current", request.CurrentState, request.MapTokens);
                PrintInitiativeSortState("Proposed", request.ProposedState, request.MapTokens);
                return Task.FromResult(ReadConfirmation(token));
            }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Cancelled) { Console.WriteLine("Initiative entry movement cancelled. No update was sent."); return 0; }
        if (result.ConcurrentChange) { Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeTargetChanged); return 1; }
        if (result.Confirmed) { Console.WriteLine(result.NoChange ? "Entry is already at that boundary; no update was sent." : $"Server confirmed initiative entry moved {moveDirection.ToString().ToLowerInvariant()}."); return 0; }
        Console.Error.WriteLine("Initiative entry movement was not confirmed by authoritative server state.");
        Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeUnverified);
        return 1;
    }
    if (setInitiativeHolding)
    {
        var result = await session.SetInitiativeHoldingAsync(host, port, username, password, mapId, initiativeEntryIndex, holding,
            (request, token) =>
            {
                Console.WriteLine($"Map {request.MapName} (ID: {request.MapId}); setting holding for entry {request.EntryIndex} to {request.Holding.ToString().ToLowerInvariant()}");
                PrintInitiativeSortState("Current", request.CurrentState, request.MapTokens);
                PrintInitiativeSortState("Proposed", request.ProposedState, request.MapTokens);
                return Task.FromResult(ReadConfirmation(token));
            }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Cancelled) { Console.WriteLine("Initiative holding change cancelled. No update was sent."); return 0; }
        if (result.ConcurrentChange) { Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeTargetChanged); return 1; }
        if (result.Confirmed) { Console.WriteLine(result.NoChange ? "Initiative entry already has the requested holding state; no update was sent." : $"Server confirmed holding={holding.ToString().ToLowerInvariant()} for initiative entry {initiativeEntryIndex}."); return 0; }
        Console.Error.WriteLine("Initiative holding state was not confirmed by authoritative server state.");
        Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeUnverified);
        return 1;
    }
    if (addToInitiative || removeFromInitiative || setInitiativeValue)
    {
        var result = addToInitiative
            ? await session.AddTokenToInitiativeAsync(host, port, username, password, mapId, tokenId, initiativeValue,
                (request, token) =>
                {
                    PrintInitiativeChange(request);
                    return Task.FromResult(ReadConfirmation(token));
                }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds))
            : setInitiativeValue
            ? await session.SetInitiativeValueAsync(host, port, username, password, mapId, tokenId, initiativeValue,
                (request, token) =>
                {
                    PrintInitiativeChange(request);
                    return Task.FromResult(ReadConfirmation(token));
                }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds))
            : await session.RemoveTokenFromInitiativeAsync(host, port, username, password, mapId, tokenId,
                (request, token) =>
                {
                    PrintInitiativeChange(request);
                    return Task.FromResult(ReadConfirmation(token));
                }, cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds));
        if (result.Cancelled)
        {
            Console.WriteLine("Initiative entry change cancelled. No update was sent.");
            return 0;
        }
        if (result.ConcurrentChange)
        {
            Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeTargetChanged);
            return 1;
        }
        if (result.Confirmed)
        {
            Console.WriteLine(result.NoChange
                ? "Authoritative initiative state already reflects the requested operation; no update was needed."
                : addToInitiative
                    ? $"Server confirmed {result.Request.TokenName} was added to initiative."
                    : setInitiativeValue
                        ? $"Server confirmed {result.Request.TokenName} initiative value was set to '{result.Request.ProposedState.Tokens.First(entry => string.Equals(entry.TokenId, tokenId, StringComparison.OrdinalIgnoreCase)).State}'."
                        : $"Server confirmed {result.Request.TokenName} was removed from initiative.");
            return 0;
        }
        Console.Error.WriteLine("Initiative entry change was not confirmed by authoritative server state.");
        Console.Error.WriteLine(OperationFailureDiagnostics.InitiativeUnverified);
        return 1;
    }
    if (watch)
    {
        var formatter = new WatchConsoleFormatter(verbose);
        await session.WatchCampaignAsync(host, port, username, password,
            cache =>
            {
                formatter.PrintInitialSnapshot(cache.Campaign, Console.Out);
                Console.WriteLine("Campaign cache initialized. Monitoring changes; press Ctrl+C to disconnect.");
            },
            change => Console.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] {change}"),
            warning => Console.Error.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] WARNING: {warning}"),
            cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds),
            chat => Console.WriteLine(ChatConsoleFormatter.Format(chat)),
            observation =>
            {
                var line = formatter.Format(observation);
                if (line is not null) Console.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss}] {line}");
            }, reconciliationMapId: reconcile ? mapId : null,
            requestReconciliation: reconcile ? WaitForRefreshKeyAsync : null,
            onComparison: reconcile ? ReconciliationConsolePrinter.Print : null);
        Console.WriteLine("Watch stopped. Connection closed.");
        return 0;
    }

    if (interactive)
    {
        await using var persistent = await session.OpenPersistentSessionAsync(host, port, username, password,
            cancelled.Token, TimeSpan.FromSeconds(snapshotTimeoutSeconds),
            onUnhandled: warning => Console.Error.WriteLine($"WARNING: {warning}"));
        authenticated = true;
        Console.WriteLine("Interactive session ready. Type help for commands; quit to disconnect.");
        while (persistent.IsActive)
        {
            Console.Write("maptool> ");
            var input = Console.In.ReadLineAsync(cancelled.Token).AsTask();
            if (await Task.WhenAny(input, persistent.Completion) != input)
                await persistent.Completion;
            var line = await input;
            if (line is null) return 0;
            var parts = line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length == 0) continue;
            try
            {
                switch (parts[0].ToLowerInvariant())
                {
                    case "help" when parts.Length == 1:
                        Console.WriteLine("help | status | maps | tokens <map-id> | inspect <map-id> <token-id> [token-id ...] | initiative <map-id> | refresh <map-id> | move <map-id> <token-id> <x> <y> | set-property <map-id> <token-id> <property-name> <value> | chat <message> | quit");
                        Console.WriteLine("advance-initiative <map-id> | add-to-initiative <map-id> <token-id> [initiative-value] | remove-from-initiative <map-id> <token-id> | set-initiative-value <map-id> <token-id> [initiative-value] | sort-initiative <map-id> <ascending|descending> | move-initiative-entry <map-id> <entry-index> <up|down> | set-initiative-holding <map-id> <entry-index> <true|false>"); break;
                    case "status" when parts.Length == 1:
                        Console.WriteLine($"Connected; cache available: {persistent.IsActive}; cached observations may not be fully current."); break;
                    case "maps" when parts.Length == 1:
                        foreach (var map in persistent.GetMaps()) Console.WriteLine($"{map.Name} (ID: {map.Id})"); break;
                    case "tokens" when parts.Length == 2:
                        foreach (var token in persistent.GetTokens(parts[1])) Console.WriteLine($"{token.Name} (ID: {token.Id}) at ({token.X}, {token.Y})"); break;
                    case "inspect" when parts.Length >= 3:
                        var result = persistent.InspectTokens(parts[1], parts.Skip(2));
                        foreach (var token in result.Tokens) TokenInspectionPrinter.Print(token, Console.Out);
                        foreach (var missing in result.MissingTokenIds) Console.Error.WriteLine($"Token {missing} was not found in cached map {parts[1]}."); break;
                    case "initiative" when parts.Length == 2:
                        var initiative = persistent.GetInitiative(parts[1]);
                        if (initiative is null) Console.WriteLine("No initiative list is present."); else PrintInitiative(initiative);
                        break;
                    case "refresh" when parts.Length == 2:
                        var comparison = await persistent.RefreshMapAsync(parts[1]);
                        Console.WriteLine($"Authoritative map refresh completed. {comparison}"); break;
                    case "move" when parts.Length == 5 && int.TryParse(parts[3], out var moveX) && int.TryParse(parts[4], out var moveY):
                        var move = await persistent.MoveTokenAsync(parts[1], parts[2], moveX, moveY,
                            async (proposal, token) =>
                            {
                                Console.WriteLine($"Map {proposal.MapId}; token {proposal.TokenName} ({proposal.TokenId})");
                                Console.WriteLine($"Current coordinates: ({proposal.CurrentX}, {proposal.CurrentY}); requested: ({proposal.RequestedX}, {proposal.RequestedY})");
                                return await ConfirmInteractiveAsync(token);
                            }, cancelled.Token);
                        Console.WriteLine(move.Cancelled ? "Move cancelled." :
                            move.Confirmed ? $"Server confirmed coordinates ({move.ServerX}, {move.ServerY}); command sent: {move.CommandSent}." :
                            $"Move unconfirmed; latest authoritative coordinates ({move.ServerX}, {move.ServerY}).");
                        if (!move.Confirmed && !move.Cancelled) return 1;
                        break;
                    case "set-property" when parts.Length >= 4:
                        var property = InteractiveCommandParser.Tail(line, 4);
                        var changed = await persistent.SetTokenPropertyAsync(parts[1], parts[2], parts[3], property,
                            async (proposal, token) =>
                            {
                                Console.WriteLine($"Map {proposal.MapId}; token {proposal.TokenName} ({proposal.TokenId})");
                                Console.WriteLine($"Property {proposal.PropertyName}: current {(proposal.CurrentValueExists ? $"<{proposal.CurrentRawValue}>" : "<absent>")}; requested <{proposal.RequestedRawValue}>");
                                return await ConfirmInteractiveAsync(token);
                            }, cancelled.Token);
                        Console.WriteLine(changed.Cancelled ? "Property update cancelled." :
                            changed.Confirmed ? $"Server confirmed property <{changed.ServerRawValue}>; command sent: {changed.CommandSent}." :
                            $"Property update unconfirmed; latest authoritative value <{changed.ServerRawValue}>.");
                        if (!changed.Confirmed && !changed.Cancelled) return 1;
                        break;
                    case "advance-initiative":
                    case "add-to-initiative":
                    case "remove-from-initiative":
                    case "set-initiative-value":
                    case "sort-initiative":
                    case "move-initiative-entry":
                    case "set-initiative-holding":
                        var initiativeResult = await InteractiveCommandParser.ExecuteInitiativeAsync(persistent, line, parts,
                            async (proposal, token) =>
                            {
                                Console.WriteLine($"{proposal.Operation} on {proposal.MapName} ({proposal.MapId})");
                                PrintInitiativeSortState("Current", proposal.CurrentState, proposal.MapTokens);
                                PrintInitiativeSortState("Proposed", proposal.ProposedState, proposal.MapTokens);
                                return await ConfirmInteractiveAsync(token);
                            }, cancelled.Token);
                        Console.WriteLine(initiativeResult.ConcurrentChange ? OperationFailureDiagnostics.InitiativeTargetChanged :
                            initiativeResult.Cancelled ? "Initiative change cancelled." :
                            $"Server confirmed initiative; command sent: {initiativeResult.CommandSent}.");
                        break;
                    case "chat" when parts.Length >= 2:
                        await persistent.SendChatAsync(InteractiveCommandParser.Tail(line, 1), cancelled.Token);
                        Console.WriteLine("GM chat transmitted.");
                        break;
                    case "quit" when parts.Length == 1: return 0;
                    default: Console.Error.WriteLine("Unknown command or invalid arguments. Type help for usage."); break;
                }
            }
            catch (ArgumentException error) { Console.Error.WriteLine(error.Message); }
        }
        await persistent.Completion;
        return 0;
    }

    var campaign = await session.AuthenticateGmAsync(host, port, username, password, cancelled.Token,
        receiveSnapshot: !authOnly, snapshotTimeout: TimeSpan.FromSeconds(snapshotTimeoutSeconds));
    if (authOnly)
        Console.WriteLine("Authenticated as GM. Connection closed.");
    else
    {
        if (campaign is null) throw new InvalidDataException("Campaign snapshot was not returned.");
        CampaignSnapshotPrinter.Print(campaign, Console.Out);
        Console.WriteLine("Campaign snapshot received. Connection closed.");
    }
    return 0;
}
catch (Exception e)
{
    Console.Error.WriteLine(OperationFailureDiagnostics.Describe(e, authenticated, initiativeOperation));
    return 1;
}

static async Task<bool> ConfirmInteractiveAsync(CancellationToken token)
{
    if (!Console.IsInputRedirected) return ReadConfirmation(token);
    Console.Write("Send this change to MapTool? [y/N] ");
    return string.Equals(await Console.In.ReadLineAsync(token), "y", StringComparison.OrdinalIgnoreCase);
}

static void PrintUsage() => Console.Error.WriteLine(
    "Usage: dotnet run --project src/MapTool.Console -- --host <host> --port <port> --username <name> [--interactive | --watch | ...existing modes...]\n" +
    "Set MAPTOOL_GM_PASSWORD in the process environment or enter the GM password interactively. Snapshot mode is default; --auth-only preserves authentication mode; --watch monitors supported changes; mutation modes request confirmation then verify authoritative server state.");

static void PrintInitiative(InitiativeListDto initiative)
{
    Console.WriteLine($"Initiative: round {initiative.Round}, active entry {initiative.Current}");
    if (initiative.Tokens.Count == 0) { Console.WriteLine("  <empty>"); return; }
    for (var index = 0; index < initiative.Tokens.Count; index++)
    {
        var entry = initiative.Tokens[index];
        Console.WriteLine($"  {(index == initiative.Current ? "*" : " ")} {index}: token {entry.TokenId}, value={(entry.State is null ? "<unset>" : $"<{entry.State}>")}, holding={entry.Holding}");
    }
}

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

static void PrintInitiativeChange(InitiativeEntryChangeConfirmation request)
{
    Console.WriteLine($"Map {request.MapName} (ID: {request.MapId}); token {request.TokenName} (ID: {request.TokenId})");
    var tokenNames = request.MapTokens.ToDictionary(token => token.Id, token => token.Name, StringComparer.OrdinalIgnoreCase);
    PrintInitiativeState("Current", request.CurrentState, request.CurrentActiveTokenName, tokenNames);
    PrintInitiativeState("Proposed", request.ProposedState, request.ProposedActiveTokenName, tokenNames);
    if (request.CurrentState.Round != request.ProposedState.Round || request.CurrentState.Current != request.ProposedState.Current ||
        !string.Equals(request.CurrentActiveTokenName, request.ProposedActiveTokenName, StringComparison.Ordinal))
        Console.WriteLine("Active entry or round changes: yes");
    else
        Console.WriteLine("Active entry or round changes: no");
    if (request.Operation == InitiativeEntryOperation.Add)
    {
        var addedValue = request.ProposedState.Tokens.LastOrDefault(entry => string.Equals(entry.TokenId, request.TokenId, StringComparison.OrdinalIgnoreCase))?.State;
        Console.WriteLine($"Initiative value to add: {(addedValue is null ? "<unset>" : $"<{addedValue}>")}");
    }
    else if (request.Operation == InitiativeEntryOperation.SetValue)
    {
        var currentValues = request.CurrentState.Tokens.Where(entry => string.Equals(entry.TokenId, request.TokenId, StringComparison.OrdinalIgnoreCase)).ToArray();
        Console.WriteLine($"Existing initiative value(s): {string.Join(", ", currentValues.Select(entry => entry.State is null ? "<unset>" : $"<{entry.State}>"))}");
        var proposedValue = request.ProposedState.Tokens.First(entry => string.Equals(entry.TokenId, request.TokenId, StringComparison.OrdinalIgnoreCase)).State;
        Console.WriteLine($"Proposed initiative value: <{proposedValue}>");
        Console.WriteLine($"Matching duplicate entries will all receive the new value: {currentValues.Length}");
    }
}

static void PrintInitiativeSortState(string label, InitiativeListDto state, IReadOnlyList<TokenDto> mapTokens)
{
    var active = state.Current >= 0 && state.Current < state.Tokens.Count ? state.Tokens[state.Current].TokenId : null;
    Console.WriteLine($"{label} initiative: round {state.Round}, current entry {state.Current}, active token {active ?? "<none>"}");
    for (var i = 0; i < state.Tokens.Count; i++)
    {
        var entry = state.Tokens[i];
        var token = mapTokens.FirstOrDefault(item => string.Equals(item.Id, entry.TokenId, StringComparison.OrdinalIgnoreCase));
        Console.WriteLine($"  {i}{(i == state.Current ? " (active)" : "")}: {token?.Name ?? "<missing token>"} (ID: {entry.TokenId}) | value={(entry.State is null ? "<unset>" : $"<{entry.State}>")} | holding={entry.Holding}");
    }
}

static void PrintInitiativeState(string label, InitiativeListDto state, string? activeTokenName, IReadOnlyDictionary<string, string> tokenNames)
{
    Console.WriteLine($"{label} initiative: round {state.Round}, current entry {state.Current}, active token {activeTokenName ?? "<none>"}");
    for (var i = 0; i < state.Tokens.Count; i++)
    {
        var entry = state.Tokens[i];
        var name = tokenNames.TryGetValue(entry.TokenId, out var tokenName) ? tokenName : entry.TokenId;
        Console.WriteLine($"  {(i == state.Current ? "*" : " ")} {i}: {name} (ID: {entry.TokenId}), value {(entry.State is null ? "<unset>" : $"<{entry.State}>")}, holding {entry.Holding}");
    }
}

static async Task<bool> WaitForRefreshKeyAsync(CancellationToken cancellationToken)
{
    Console.WriteLine("Press R to compare and refresh the selected map, Q to disconnect.");
    while (true)
    {
        cancellationToken.ThrowIfCancellationRequested();
        if (Console.KeyAvailable)
        {
            var key = Console.ReadKey(intercept: true).Key;
            if (key == ConsoleKey.R) return true;
            if (key == ConsoleKey.Q) return false;
        }
        await Task.Delay(100, cancellationToken);
    }
}
