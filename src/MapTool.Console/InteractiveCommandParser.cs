// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.Protocol;

namespace MapTool.ConsoleApp;

public static class InteractiveCommandParser
{
    /// <summary>Retains the value after the command and fixed arguments, including spaces and empty values.</summary>
    public static string Tail(string line, int words)
    {
        var index = 0;
        for (var word = 0; word < words; word++)
        {
            while (index < line.Length && char.IsWhiteSpace(line[index])) index++;
            while (index < line.Length && !char.IsWhiteSpace(line[index])) index++;
        }
        if (index < line.Length) index++;
        return line[index..];
    }

    public static bool TrySortDirection(string value, out InitiativeSortDirection direction)
    {
        direction = value.Equals("ascending", StringComparison.OrdinalIgnoreCase) ? InitiativeSortDirection.Ascending : InitiativeSortDirection.Descending;
        return value.Equals("ascending", StringComparison.OrdinalIgnoreCase) || value.Equals("descending", StringComparison.OrdinalIgnoreCase);
    }

    public static bool TryMoveDirection(string value, out InitiativeMoveDirection direction)
    {
        direction = value.Equals("up", StringComparison.OrdinalIgnoreCase) ? InitiativeMoveDirection.Up : InitiativeMoveDirection.Down;
        return value.Equals("up", StringComparison.OrdinalIgnoreCase) || value.Equals("down", StringComparison.OrdinalIgnoreCase);
    }

    public static bool IsValidInitiativeCommand(string[] parts)
        => parts.Length > 0 && parts[0].ToLowerInvariant() switch
        {
            "advance-initiative" => parts.Length == 2,
            "add-to-initiative" or "set-initiative-value" => parts.Length >= 3,
            "remove-from-initiative" => parts.Length == 3,
            "sort-initiative" => parts.Length == 3 && TrySortDirection(parts[2], out _),
            "move-initiative-entry" => parts.Length == 4 && int.TryParse(parts[2], out var index) &&
                index >= 0 && TryMoveDirection(parts[3], out _),
            "set-initiative-holding" => parts.Length == 4 && int.TryParse(parts[2], out var index) &&
                index >= 0 && bool.TryParse(parts[3], out _),
            _ => false
        };

    public static Task<PersistentInitiativeResult> ExecuteInitiativeAsync(PersistentMapToolSession session,
        string line, string[] parts, Func<PersistentInitiativeConfirmation, CancellationToken, Task<bool>> confirm,
        CancellationToken token)
    {
        if (!IsValidInitiativeCommand(parts)) throw new ArgumentException("Invalid initiative command.");
        return parts[0].ToLowerInvariant() switch
        {
            "advance-initiative" => session.AdvanceInitiativeAsync(parts[1], confirm, token),
            "add-to-initiative" => session.AddTokenToInitiativeAsync(parts[1], parts[2], parts.Length == 3 ? null : Tail(line, 3), confirm, token),
            "remove-from-initiative" => session.RemoveTokenFromInitiativeAsync(parts[1], parts[2], confirm, token),
            "set-initiative-value" => session.SetInitiativeValueAsync(parts[1], parts[2], Tail(line, 3), confirm, token),
            "sort-initiative" when TrySortDirection(parts[2], out var sort) => session.SortInitiativeAsync(parts[1], sort, confirm, token),
            "move-initiative-entry" when TryMoveDirection(parts[3], out var move) => session.MoveInitiativeEntryAsync(parts[1], int.Parse(parts[2]), move, confirm, token),
            "set-initiative-holding" => session.SetInitiativeHoldingAsync(parts[1], int.Parse(parts[2]), bool.Parse(parts[3]), confirm, token),
            _ => throw new ArgumentException("Invalid initiative command.")
        };
    }
}
