// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text;

namespace MapTool.ConsoleApp;

// Console.In is a synchronized reader whose asynchronous line read can block
// synchronously. Poll input readiness so a pending read has no worker to abandon.
internal static class InteractiveConsoleInput
{
    public static async Task<string?> ReadLineAsync(CancellationToken token)
    {
        var line = new StringBuilder();
        while (true)
        {
            token.ThrowIfCancellationRequested();
            if (!Console.KeyAvailable)
            {
                await Task.Delay(25, token);
                continue;
            }
            var key = Console.ReadKey(intercept: true);
            if (line.Length == 0 && key.KeyChar is '\u001a' or '\u0004')
            {
                Console.WriteLine();
                return null;
            }
            if (key.Key == ConsoleKey.Enter)
            {
                Console.WriteLine();
                return line.ToString();
            }
            if (key.Key == ConsoleKey.Backspace && line.Length > 0)
            {
                line.Length--;
                Console.Write("\b \b");
            }
            else if (!char.IsControl(key.KeyChar))
            {
                line.Append(key.KeyChar);
                Console.Write(key.KeyChar);
            }
        }
    }
}
