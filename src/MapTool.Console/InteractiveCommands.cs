// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol;

namespace MapTool.ConsoleApp;

public static class InteractiveCommands
{
    public static async Task<int?> ExecuteAsync(PersistentMapToolSession persistent, string line,
        Func<CancellationToken, Task<bool>> confirm, CancellationToken commandToken, Action<string>? reportError = null)
    {
        reportError ??= Console.Error.WriteLine;
        var parts = line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        if (parts.Length == 0) return null;
        switch (parts[0].ToLowerInvariant())
        {
            case "help" when parts.Length == 1:
                Console.WriteLine("help | status | maps | tokens <map-id> | inspect <map-id> <token-id> [token-id ...] | initiative <map-id> | refresh <map-id> | move <map-id> <token-id> <x> <y> | set-property <map-id> <token-id> <property-name> <value> | chat <message> | quit");
                Console.WriteLine("select-token <map-id> <token-id> | selected-token | library-tokens | add-on-libraries | macros <token|campaign|gm> [label filter] | inspect-macro <token|campaign|gm> <index>");
                Console.WriteLine("advance-initiative <map-id> | add-to-initiative <map-id> <token-id> [initiative-value] | remove-from-initiative <map-id> <token-id> | set-initiative-value <map-id> <token-id> [initiative-value] | sort-initiative <map-id> <ascending|descending> | move-initiative-entry <map-id> <entry-index> <up|down> | set-initiative-holding <map-id> <entry-index> <true|false>"); break;
            case "select-token" when parts.Length == 3:
                Console.WriteLine(persistent.SelectToken(parts[1], parts[2])); break;
            case "selected-token" when parts.Length == 1:
                Console.WriteLine(persistent.GetSelectedToken()?.ToString() ?? "No selected token."); break;
            case "library-tokens" when parts.Length == 1:
                foreach (var library in persistent.GetLibraryTokens()) Console.WriteLine(library); break;
            case "add-on-libraries" when parts.Length == 1:
                foreach (var library in persistent.GetAddOnLibraries()) Console.WriteLine(library); break;
            case "macros" when parts.Length >= 2 && TryMacroScope(parts[1], out var listScope):
                var macros = persistent.ListMacros(listScope, parts.Length > 2 ? InteractiveCommandParser.Tail(line, 2) : null);
                foreach (var macro in macros) Console.WriteLine(macro);
                if (macros.Count == 0) Console.WriteLine("No matching macros.");
                break;
            case "inspect-macro" when parts.Length == 3 && TryMacroScope(parts[1], out var inspectScope) && int.TryParse(parts[2], out var macroIndex):
                Console.WriteLine(Google.Protobuf.JsonFormatter.Default.Format(persistent.InspectMacro(inspectScope, macroIndex))); break;
            case "status" when parts.Length == 1:
                Console.WriteLine($"Connected; cache available: {persistent.IsActive}; cached observations may not be fully current."); break;
            case "maps" when parts.Length == 1:
                foreach (var map in persistent.GetMaps()) Console.WriteLine($"{map.Name} (ID: {map.Id})"); break;
            case "tokens" when parts.Length == 2:
                foreach (var token in persistent.GetTokens(parts[1])) Console.WriteLine($"{token.Name} (ID: {token.Id}) at ({token.X}, {token.Y})"); break;
            case "inspect" when parts.Length >= 3:
                var result = persistent.InspectTokens(parts[1], parts.Skip(2));
                foreach (var token in result.Tokens) TokenInspectionPrinter.Print(token, Console.Out);
                foreach (var missing in result.MissingTokenIds) reportError($"Token {missing} was not found in cached map {parts[1]}."); break;
            case "initiative" when parts.Length == 2:
                var initiative = persistent.GetInitiative(parts[1]);
                if (initiative is null) Console.WriteLine("No initiative list is present."); else PrintInitiative(initiative);
                break;
            case "refresh" when parts.Length == 2:
                var comparison = await persistent.RefreshMapAsync(parts[1]);
                Console.WriteLine($"Authoritative map refresh completed. {comparison}"); break;
            case "move" when parts.Length == 5 && int.TryParse(parts[3], out var moveX) && int.TryParse(parts[4], out var moveY):
                var move = await persistent.MoveTokenAsync(parts[1], parts[2], moveX, moveY,
                    (proposal, token) =>
                    {
                        Console.WriteLine($"Map {proposal.MapId}; token {proposal.TokenName} ({proposal.TokenId})");
                        Console.WriteLine($"Current coordinates: ({proposal.CurrentX}, {proposal.CurrentY}); requested: ({proposal.RequestedX}, {proposal.RequestedY})");
                        return confirm(token);
                    }, commandToken);
                Console.WriteLine(move.Cancelled ? "Move cancelled." :
                    move.Confirmed ? $"Server confirmed coordinates ({move.ServerX}, {move.ServerY}); command sent: {move.CommandSent}." :
                    $"Move unconfirmed; latest authoritative coordinates ({move.ServerX}, {move.ServerY}).");
                if (!move.Confirmed && !move.Cancelled) return 1;
                break;
            case "set-property" when parts.Length >= 4:
                var property = InteractiveCommandParser.Tail(line, 4);
                var changed = await persistent.SetTokenPropertyAsync(parts[1], parts[2], parts[3], property,
                    (proposal, token) =>
                    {
                        Console.WriteLine($"Map {proposal.MapId}; token {proposal.TokenName} ({proposal.TokenId})");
                        Console.WriteLine($"Property {proposal.PropertyName}: current {(proposal.CurrentValueExists ? $"<{proposal.CurrentRawValue}>" : "<absent>")}; requested <{proposal.RequestedRawValue}>");
                        return confirm(token);
                    }, commandToken);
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
                if (!InteractiveCommandParser.IsValidInitiativeCommand(parts))
                {
                    reportError("Invalid initiative arguments. Type help for usage.");
                    break;
                }
                var initiativeResult = await InteractiveCommandParser.ExecuteInitiativeAsync(persistent, line, parts,
                    (proposal, token) =>
                    {
                        Console.WriteLine($"{proposal.Operation} on {proposal.MapName} ({proposal.MapId})");
                        PrintInitiativeSortState("Current", proposal.CurrentState, proposal.MapTokens);
                        PrintInitiativeSortState("Proposed", proposal.ProposedState, proposal.MapTokens);
                        return confirm(token);
                    }, commandToken);
                Console.WriteLine(initiativeResult.ConcurrentChange ? OperationFailureDiagnostics.InitiativeTargetChanged :
                    initiativeResult.Cancelled ? "Initiative change cancelled." :
                    $"Server confirmed initiative; command sent: {initiativeResult.CommandSent}.");
                break;
            case "chat" when parts.Length >= 2:
                await persistent.SendChatAsync(InteractiveCommandParser.Tail(line, 1), commandToken);
                Console.WriteLine("GM chat transmitted.");
                break;
            case "quit" when parts.Length == 1: return 0;
            case "move": reportError("Usage: move <map-id> <token-id> <integer-x> <integer-y>"); break;
            default: reportError("Unknown command or invalid arguments. Type help for usage."); break;
        }
        return null;
    }

    private static bool TryMacroScope(string value, out MacroScope scope)
        => Enum.TryParse(value, true, out scope) && Enum.IsDefined(scope) && !int.TryParse(value, out _);

    private static void PrintInitiative(InitiativeListDto initiative)
    {
        Console.WriteLine($"Initiative: round {initiative.Round}, active entry {initiative.Current}");
        if (initiative.Tokens.Count == 0) { Console.WriteLine("  <empty>"); return; }
        for (var index = 0; index < initiative.Tokens.Count; index++)
        {
            var entry = initiative.Tokens[index];
            Console.WriteLine($"  {(index == initiative.Current ? "*" : " ")} {index}: token {entry.TokenId}, value={(entry.State is null ? "<unset>" : $"<{entry.State}>")}, holding={entry.Holding}");
        }
    }

    public static void PrintInitiativeSortState(string label, InitiativeListDto state, IReadOnlyList<TokenDto> mapTokens)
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
}
