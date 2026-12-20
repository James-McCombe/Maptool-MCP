// SPDX-License-Identifier: AGPL-3.0-or-later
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
}
