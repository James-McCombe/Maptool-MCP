// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO.Pipelines;
using System.Text;
using System.Text.Json;
using MapTool.ConsoleApp;
using ModelContextProtocol;
using ModelContextProtocol.Client;
using ModelContextProtocol.Protocol;

namespace MapTool.Protocol.Tests;

[TestClass]
public class NativeMcpServerTests
{
    private const string PrivateMarker = "fixture-private-diagnostic";

    private static ProcessStartInfo Fixture(string body)
    {
        var start = new ProcessStartInfo("powershell.exe");
        start.ArgumentList.Add("-NoProfile");
        start.ArgumentList.Add("-EncodedCommand");
        start.ArgumentList.Add(Convert.ToBase64String(Encoding.Unicode.GetBytes(body)));
        start.Environment.Remove("MAPTOOL_GM_PASSWORD");
        return start;
    }

    private static async Task RunSessionAsync(Func<NativeAdapterProcess> start,
        Func<McpClient, CancellationToken, Task> test, TimeSpan? readinessTimeout = null)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var requests = new Pipe();
        var responses = new Pipe();
        using var input = requests.Reader.AsStream();
        using var output = responses.Writer.AsStream();
        using var clientInput = requests.Writer.AsStream();
        using var clientOutput = responses.Reader.AsStream();
        var server = NativeMcpServer.RunAsync(input, output, start, deadline.Token, readinessTimeout);
        try
        {
            await using var client = await McpClient.CreateAsync(
                new StreamClientTransport(clientInput, clientOutput), cancellationToken: deadline.Token);
            await test(client, deadline.Token);
        }
        finally
        {
            await clientInput.DisposeAsync();
            await server.WaitAsync(deadline.Token);
        }
    }

    private static Dictionary<string, object?> MapArgument(string mapId) => new() { ["mapId"] = mapId };

    private static JsonElement Success(CallToolResult result)
    {
        Assert.IsFalse(result.IsError == true);
        Assert.IsTrue(result.StructuredContent.HasValue);
        Assert.DoesNotContain(PrivateMarker, JsonSerializer.Serialize(result));
        return result.StructuredContent.GetValueOrDefault();
    }

    private static void Error(CallToolResult result)
    {
        Assert.IsTrue(result.IsError == true);
        Assert.DoesNotContain(PrivateMarker, JsonSerializer.Serialize(result));
    }

    private static async Task<JsonElement> AwaitConnectedAsync(McpClient client, CancellationToken token)
    {
        while (true)
        {
            var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            if (status.GetProperty("connected").GetBoolean()) return status;
            await Task.Delay(25, token);
        }
    }

    [TestMethod]
    public async Task DiscoversOnlyReadOnlyToolsAndRejectsInvalidArgumentsBeforeStartingAdapter()
    {
        var starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            throw new InvalidOperationException(PrivateMarker);
        }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            CollectionAssert.AreEquivalent(new[] { "get_status", "list_maps", "get_encounter" },
                tools.Select(tool => tool.Name).ToArray());
            foreach (var tool in tools)
            {
                Assert.IsFalse(tool.JsonSchema.GetProperty("additionalProperties").GetBoolean());
                Assert.IsTrue(tool.ProtocolTool.Annotations?.ReadOnlyHint == true);
            }
            var schema = tools.Single(tool => tool.Name == "get_encounter").JsonSchema;
            Assert.AreEqual("mapId", schema.GetProperty("required")[0].GetString());
            Assert.AreEqual("string", schema.GetProperty("properties").GetProperty("mapId").GetProperty("type").GetString());

            Error(await client.CallToolAsync("get_status", new Dictionary<string, object?> { ["operation"] = "shutdown" }, cancellationToken: token));
            Error(await client.CallToolAsync("list_maps", MapArgument("fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", MapArgument(" "), cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", new Dictionary<string, object?> { ["mapId"] = 3 }, cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", new Dictionary<string, object?> { ["mapId"] = "fixture", ["operation"] = "execute_macro" }, cancellationToken: token));
            try
            {
                Error(await client.CallToolAsync("execute_macro", cancellationToken: token));
            }
            catch (McpException error)
            {
                Assert.DoesNotContain(PrivateMarker, error.Message);
            }
            Assert.AreEqual(0, Volatile.Read(ref starts));
        });
    }

    [TestMethod]
    public async Task ReturnsNativeStatusMapsAndOrderedEncounterInOnePersistentSession()
    {
        var operations = new ConcurrentQueue<string>();
        var starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            return new NativeAdapterProcess(Fixture("""
                [Console]::Error.WriteLine('fixture-private-diagnostic')
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                  $r = $line | ConvertFrom-Json
                  [Console]::WriteLine((@{event='observed';data=@{operation=$r.operation;private='fixture-private-diagnostic'};version=1} | ConvertTo-Json -Compress))
                  $response = @{id=$r.id;success=$true;result=@{}}
                  switch ($r.operation) {
                    'get_observer_status' {
                      $response.result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"campaign-fixture","name":"Campaign","mapCount":2,"landingMapId":"map-fixture"}}' | ConvertFrom-Json
                    }
                    'list_maps' {
                      $response.result = @(@{id='map-fixture';name='Arena';tokenCount=2;visible=$true;playerAlias='';hasFog=$false;vision='OFF';gridSize=50}, @{id='empty-fixture';name='Empty';tokenCount=0;visible=$true;playerAlias='';hasFog=$false;vision='OFF';gridSize=50})
                    }
                    'get_encounter' {
                      if ($r.parameters.mapId -eq 'map-fixture') {
                        $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","mapName":"Arena","round":2,"current":1,"entries":[{"index":0,"tokenId":"token-b","name":"Second","holding":true,"state":"10"},{"index":1,"tokenId":"token-a","name":"First","holding":false,"state":"7"}]}' | ConvertFrom-Json
                      } elseif ($r.parameters.mapId -eq 'empty-fixture') {
                        $response.result = '{"campaignId":"campaign-fixture","mapId":"empty-fixture","mapName":"Empty","round":0,"current":-1,"entries":[]}' | ConvertFrom-Json
                      } else {
                        $response = @{id=$r.id;success=$false;error=@{code='invalid_request';message='fixture-private-diagnostic'}}
                      }
                    }
                    'shutdown' {}
                    default { exit 1 }
                  }
                  [Console]::WriteLine(($response | ConvertTo-Json -Compress -Depth 8))
                  if ($r.operation -eq 'shutdown') { break }
                }
                """), message =>
            {
                if (message.GetProperty("event").GetString() == "observed")
                    operations.Enqueue(message.GetProperty("data").GetProperty("operation").GetString()!);
            });
        }, async (client, token) =>
        {
            var status = await AwaitConnectedAsync(client, token);
            Assert.AreEqual("campaign-fixture", status.GetProperty("campaign").GetProperty("id").GetString());
            Assert.IsFalse(status.GetProperty("executionReady").GetBoolean());
            Assert.AreEqual("ready", status.GetProperty("gameDataStatus").GetString());
            var maps = Success(await client.CallToolAsync("list_maps", cancellationToken: token)).GetProperty("maps");
            Assert.AreEqual(2, maps.GetArrayLength());
            Assert.AreEqual("map-fixture", maps[0].GetProperty("id").GetString());

            var encounter = Success(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
            Assert.AreEqual(2, encounter.GetProperty("round").GetInt32());
            Assert.AreEqual(1, encounter.GetProperty("current").GetInt32());
            var entries = encounter.GetProperty("entries");
            Assert.AreEqual(2, entries.GetArrayLength());
            Assert.AreEqual(0, entries[0].GetProperty("index").GetInt32());
            Assert.AreEqual("token-b", entries[0].GetProperty("tokenId").GetString());
            Assert.AreEqual("Second", entries[0].GetProperty("name").GetString());
            Assert.IsTrue(entries[0].GetProperty("holding").GetBoolean());
            Assert.AreEqual("10", entries[0].GetProperty("state").GetString());
            Assert.AreEqual(1, entries[1].GetProperty("index").GetInt32());
            Assert.AreEqual("token-a", entries[1].GetProperty("tokenId").GetString());
            Assert.IsFalse(entries[1].GetProperty("holding").GetBoolean());

            var empty = Success(await client.CallToolAsync("get_encounter", MapArgument("empty-fixture"), cancellationToken: token));
            Assert.AreEqual(-1, empty.GetProperty("current").GetInt32());
            Assert.AreEqual(0, empty.GetProperty("entries").GetArrayLength());
            Error(await client.CallToolAsync("get_encounter", MapArgument("missing-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", MapArgument(" "), cancellationToken: token));
            Assert.IsTrue(Success(await client.CallToolAsync("get_status", cancellationToken: token)).GetProperty("connected").GetBoolean());
        });
        Assert.AreEqual(1, starts);
        CollectionAssert.AreEqual(new[] { "get_observer_status", "list_maps", "get_encounter", "get_encounter",
            "get_encounter", "get_observer_status", "shutdown" }, operations.ToArray());
    }

    [TestMethod]
    public async Task UnavailableStartupIsSanitizedAndCannotReturnCampaignData()
    {
        await RunSessionAsync(() => throw new InvalidOperationException(PrivateMarker), async (client, token) =>
        {
            var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            Assert.IsFalse(status.GetProperty("connected").GetBoolean());
            Assert.AreEqual("Disconnected", status.GetProperty("state").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
        });
    }

    [TestMethod]
    public async Task ConnectingSessionAdvertisesNoCampaignAndDoesNotForwardQueries()
    {
        // The fixture deliberately waits for EOF without announcing readiness. Any requests
        // sent before readiness would either fail or time out instead of returning promptly.
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::Error.WriteLine('fixture-private-diagnostic')
            if ([Console]::ReadLine() -ne $null) { exit 1 }
            """)), async (client, token) =>
        {
            var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            Assert.IsFalse(status.GetProperty("connected").GetBoolean());
            Assert.AreEqual("Connecting", status.GetProperty("state").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
        });
    }

    [TestMethod]
    public async Task NeverReadyAdapterIsClosedAfterStartupDeadlineWithoutFurtherCalls()
    {
        NativeAdapterProcess? adapter = null;
        var starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            return adapter = new NativeAdapterProcess(Fixture("""
                if ([Console]::ReadLine() -ne $null) { exit 1 }
                """));
        }, async (client, token) =>
        {
            var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            Assert.IsFalse(status.GetProperty("connected").GetBoolean());
            Assert.IsNotNull(adapter);
            await adapter.Completion.WaitAsync(token);
            status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            Assert.AreEqual("Disconnected", status.GetProperty("state").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Assert.AreEqual(1, Volatile.Read(ref starts));
        }, readinessTimeout: TimeSpan.FromMilliseconds(500));
    }

    [TestMethod]
    public async Task NativeExitAfterReadinessLeavesSessionDisconnected()
    {
        var starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            return new NativeAdapterProcess(Fixture("""
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                  $r = $line | ConvertFrom-Json
                  if ($r.operation -ne 'get_observer_status') {
                    [Console]::Error.WriteLine('fixture-private-diagnostic')
                    exit 1
                  }
                  $status = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"campaign-fixture","name":"Campaign","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
                  [Console]::WriteLine((@{id=$r.id;success=$true;result=$status} | ConvertTo-Json -Compress -Depth 8))
                }
                """));
        }, async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            Assert.IsFalse(status.GetProperty("connected").GetBoolean());
            Assert.AreEqual("Disconnected", status.GetProperty("state").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
            Assert.AreEqual(1, Volatile.Read(ref starts));
        });
    }

    [TestMethod]
    public async Task SynchronizingNativeSessionDoesNotReturnStaleCampaignData()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              if ($r.operation -eq 'get_observer_status') {
                $response = @{id=$r.id;success=$true;result=('{"connected":true,"role":"GM","state":"Connected","synchronizing":true,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":null}' | ConvertFrom-Json)}
              } elseif ($r.operation -eq 'shutdown') {
                $response = @{id=$r.id;success=$true;result=@{}}
              } else {
                $response = @{id=$r.id;success=$false;error=@{code='state_unavailable';message='fixture-private-diagnostic'}}
              }
              [Console]::WriteLine(($response | ConvertTo-Json -Depth 8 -Compress))
              if ($r.operation -eq 'shutdown') { break }
            }
            """)), async (client, token) =>
        {
            var status = await AwaitConnectedAsync(client, token);
            Assert.IsTrue(status.GetProperty("synchronizing").GetBoolean());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Error(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
        });
    }
}
