// SPDX-License-Identifier: AGPL-3.0-or-later
namespace MapTool.ConsoleApp;

/// <summary>Resolves a password from the process environment or an interactive fallback.</summary>
public static class PasswordResolver
{
    public static string Resolve(string? environmentPassword, Func<string> interactivePrompt)
    {
        ArgumentNullException.ThrowIfNull(interactivePrompt);
        return string.IsNullOrEmpty(environmentPassword) ? interactivePrompt() : environmentPassword;
    }
}
