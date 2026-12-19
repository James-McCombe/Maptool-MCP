// SPDX-License-Identifier: AGPL-3.0-or-later
namespace MapTool.Protocol.Authentication;

public sealed class MapToolAuthenticationException(string message) : Exception(message)
{
    /// <summary>A credential-free diagnostic provided by the native authentication implementation.</summary>
    public string? DiagnosticMessage { get; private init; }

    internal static MapToolAuthenticationException FromProtocol(string message)
        => new(message) { DiagnosticMessage = message };
}
