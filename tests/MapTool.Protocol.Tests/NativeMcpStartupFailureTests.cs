// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    [DataRow("rejection", "password_rejected")]
    [DataRow("transport", "native_connection_lost")]
    [DataRow("timeout", "startup_timeout")]
    [DataRow("synchronization", "synchronization_failed")]
    public async Task StartupFailureRetainsSpecificClassification(string scenario, string expected)
    {
        var signal = scenario switch
        {
            "rejection" => """
                [Console]::WriteLine('{"event":"connection_lost","data":{"connected":false},"version":1}')
                [Console]::WriteLine('{"event":"runtime_error","data":{"reason":"Authentication rejected: INVALID_PASSWORD"},"version":1}')
                """,
            "transport" => """
                [Console]::WriteLine('{"event":"connection_lost","data":{"connected":false},"version":1}')
                """,
            "timeout" => "",
            "synchronization" => """
                [Console]::WriteLine('{"event":"connection_lost","data":{"connected":false},"version":1}')
                [Console]::WriteLine('{"event":"runtime_error","data":{"reason":"Campaign initialization timeout"},"version":1}')
                """,
            _ => throw new ArgumentOutOfRangeException(nameof(scenario))
        };

        int starts = 0;
        await RunSessionAsync(() =>
        {
            starts++;
            return new NativeAdapterProcess(Fixture(signal + "\n[void][Console]::ReadLine()"));
        }, async (client, token) =>
        {
            Success(await client.CallToolAsync("get_status", cancellationToken: token));
            var status = await AwaitConnectionStateAsync(client, "Disconnected", token);
            Assert.AreEqual(expected, status.GetProperty("lastFailure").GetString());
            Assert.IsFalse(status.GetProperty("connectionReady").GetBoolean());
            Assert.AreEqual(1, starts);
        }, readinessTimeout: TimeSpan.FromSeconds(3));
    }
}
