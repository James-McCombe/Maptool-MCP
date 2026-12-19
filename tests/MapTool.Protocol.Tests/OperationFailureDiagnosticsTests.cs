// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.ConsoleApp;
using MapTool.Protocol.Authentication;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class OperationFailureDiagnosticsTests
{
    [TestMethod]
    public void ExternalExceptionContentsAreNeverWrittenToConsoleDiagnostics()
    {
        const string secret = "synthetic-secret-must-not-be-printed";
        var errors = new Exception[]
        {
            new InvalidOperationException(secret),
            new IOException(secret),
            new InvalidDataException(secret),
            new TimeoutException(secret),
            new ArgumentOutOfRangeException("entryIndex", secret),
            new MapToolAuthenticationException(secret),
            new MapToolSession.MapToolConnectionLostException(secret, new IOException(secret))
        };
        foreach (var error in errors)
        {
            foreach (var authenticated in new[] { true, false })
            {
                foreach (var initiative in new[] { true, false })
                {
                    var diagnostic = OperationFailureDiagnostics.Describe(error, authenticated, initiative);
                    Assert.IsFalse(diagnostic.Contains(secret, StringComparison.Ordinal));
                }
            }
        }
    }
}
