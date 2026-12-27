// SPDX-License-Identifier: AGPL-3.0-or-later
namespace MapTool.ConsoleApp;

internal sealed record NativeCredentialInput(NativeHostCredential Credential, Func<bool> IsAvailable,
    Func<CancellationToken, Task<string?>> RequestAsync, TimeSpan Timeout);

internal sealed class NativeHostCredential(string? inheritedPassword) : IDisposable
{
    internal const string Variable = "MAPTOOL_GM_PASSWORD";

    internal string? Password { get; private set; } = string.IsNullOrEmpty(inheritedPassword) ? null : inheritedPassword;
    internal bool IsInherited { get; } = !string.IsNullOrEmpty(inheritedPassword);

    internal void SetManual(string password)
    {
        if (IsInherited || string.IsNullOrEmpty(password)) throw new InvalidOperationException("Credential cannot be replaced.");
        Password = password;
    }

    internal void ClearManual()
    {
        if (!IsInherited) Password = null;
    }

    // Release our reference. Managed strings and OS environment copies cannot be reliably wiped here.
    public void Dispose() => Password = null;
}
