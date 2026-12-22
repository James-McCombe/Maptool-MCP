// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    private static Dictionary<string, object?> DistanceArgs(object from, object to) => new()
        { ["mapId"] = "map-fixture", ["from"] = from, ["to"] = to };

    private static Dictionary<string, object?> RadiusArgs(object origin, object radius) => new()
        { ["mapId"] = "map-fixture", ["origin"] = origin, ["radius"] = radius };

    private static Dictionary<string, object?> RectangleArgs() => new()
        { ["mapId"] = "map-fixture", ["rectangle"] = new { x = -1, y = 2, width = 3, height = 4 } };

    [TestMethod]
    public async Task SpatialQuerySchemasAndArgumentsRejectAmbiguousOrInvalidInputBeforeStartingAdapter()
    {
        int starts = 0;
        await RunSessionAsync(() => { starts++; throw new InvalidOperationException(PrivateMarker); }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            var distanceSchema = tools.Single(tool => tool.Name == "get_distance").JsonSchema;
            var areaSchema = tools.Single(tool => tool.Name == "find_tokens_in_area").JsonSchema;
            Assert.AreEqual(3, distanceSchema.GetProperty("properties").GetProperty("from").GetProperty("oneOf").GetArrayLength());
            Assert.AreEqual(2, areaSchema.GetProperty("oneOf").GetArrayLength());
            Error(await client.CallToolAsync("get_distance", MapArgument("map-fixture"), cancellationToken: token));
            foreach (var invalid in new object[] { new { x = 1 }, new { x = 1, y = 2, tokenId = "token-a" },
                new { x = 1.5, y = 2 }, new { cellX = 1_000_001, cellY = 0 }, new { tokenId = " " }, "token-a" })
            {
                Error(await client.CallToolAsync("get_distance", DistanceArgs(invalid, new { x = 0, y = 0 }), cancellationToken: token));
                Error(await client.CallToolAsync("find_tokens_in_area", RadiusArgs(invalid, 0), cancellationToken: token));
            }
            var distance = DistanceArgs(new { tokenId = "token-a" }, new { cellX = 1, cellY = 2 });
            distance["metric"] = "euclidean";
            Error(await client.CallToolAsync("get_distance", distance, cancellationToken: token));
            foreach (var invalid in new object?[] { -1, "5", null, true })
                Error(await client.CallToolAsync("find_tokens_in_area", RadiusArgs(new { x = 1, y = 2 }, invalid!), cancellationToken: token));
            foreach (var (field, value) in new (string, object)[] { ("limit", 51), ("limit", 0), ("visible", "true"),
                ("includeDetails", 1), ("layer", "INVALID"), ("metric", "rectangle"), ("operation", "shutdown") })
            {
                var args = RadiusArgs(new { x = 1, y = 2 }, 0);
                args[field] = value;
                Error(await client.CallToolAsync("find_tokens_in_area", args, cancellationToken: token));
            }
            foreach (var invalid in new object[] { new { x = 0, y = 0, width = 0, height = 1 },
                new { x = 0, y = 0, width = 1, height = 1_000_001 }, new { x = 0, y = 0, width = 1, height = 1, extra = true } })
                Error(await client.CallToolAsync("find_tokens_in_area", new Dictionary<string, object?> { ["mapId"] = "map-fixture", ["rectangle"] = invalid }, cancellationToken: token));
            var rectangle = RectangleArgs();
            rectangle["metric"] = "grid";
            Error(await client.CallToolAsync("find_tokens_in_area", rectangle, cancellationToken: token));
            rectangle.Remove("metric");
            rectangle["origin"] = new { tokenId = "token-a" };
            Error(await client.CallToolAsync("find_tokens_in_area", rectangle, cancellationToken: token));
            Assert.AreEqual(0, starts);
        });
    }

    [TestMethod]
    public async Task SpatialQueriesPreserveEndpointsFiltersAvailabilityAndCompactResults()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              $response = @{id=$r.id;success=$true;result=@{}}
              switch ($r.operation) {
                'get_observer_status' { $response.result = @{connected=$true} }
                'get_distance' {
                  $p = $r.parameters
                  $response.result = @{campaignId='campaign-fixture';mapId=$p.mapId;from=$p.from;to=$p.to;metric=$p.metric;status='available';gridType='square';gridMetric='ONE_TWO_ONE';unitsPerCell=5;cells=3;distance=15;private='fixture-private-diagnostic'}
                  if ($p.metric -ne 'grid') { $response.result.gridMetric=$null; $response.result.cells=$null; $response.result.distance=12.5 }
                  if ($p.from.tokenId -ceq 'unsnapped-token') { $response.result.status='unsnapped'; $response.result.cells=$null; $response.result.distance=$null }
                  if ($p.from.tokenId -ceq 'wrong-return') { $response.result.from=@{tokenId='other-token'} }
                  if ($p.from.tokenId -ceq 'wrong-metric') { $response.result.metric='bounds' }
                  if ($p.from.tokenId -ceq 'bad-distance') { $response.result.distance=-1 }
                }
                'find_tokens_in_area' {
                  $p = $r.parameters
                  $entry = @{tokenId='token-b';name='Target';distance=2.5;x=-10;y=20;layer='GM';visible=$false;private='fixture-private-diagnostic'}
                  $response.result = @{campaignId='campaign-fixture';mapId=$p.mapId;metric=$p.metric;status='available';gridType='square';gridMetric='ONE_TWO_ONE';unitsPerCell=5;matched=1;unavailable=1;truncated=$false;tokens=@($entry);private='fixture-private-diagnostic'}
                  if ($p.PSObject.Properties.Name -contains 'rectangle') {
                    if ($p.PSObject.Properties.Name -contains 'metric') { exit 1 }
                    $response.result.metric='rectangle'; $response.result.gridMetric=$null; $entry.distance=$null
                  } elseif ($p.metric -ne 'grid') { $response.result.gridMetric=$null }
                  if ($p.origin.tokenId -ceq 'work-limit') { $response.result.status='work_limit'; $response.result.matched=0; $response.result.unavailable=0; $response.result.tokens=@() }
                  if ($p.origin.tokenId -ceq 'wrong-map') { $response.result.mapId='other-map' }
                  if ($p.origin.tokenId -ceq 'bad-count') { $response.result.matched=51 }
                  if ($p.origin.tokenId -ceq 'origin-return') { $entry.tokenId=$p.origin.tokenId }
                  if ($p.origin.tokenId -ceq 'radius-return') { $entry.distance=3 }
                  if ($p.includeDetails) {
                    if ($p.limit -ne 1 -or $p.layer -cne 'GM' -or $p.visible -ne $false) { exit 1 }
                    $response.result.matched=3; $response.result.truncated=$true
                  } elseif ($p.limit -ne 20) { exit 1 }
                }
                'shutdown' {}
                default { exit 1 }
              }
              [Console]::WriteLine(($response | ConvertTo-Json -Compress -Depth 9))
              if ($r.operation -eq 'shutdown') { break }
            }
            """)), async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            var args = DistanceArgs(new { tokenId = "token-a" }, new { cellX = -1_000_000, cellY = 1_000_000 });
            var result = Success(await client.CallToolAsync("get_distance", args, cancellationToken: token));
            Assert.AreEqual("grid", result.GetProperty("metric").GetString());
            Assert.AreEqual("ONE_TWO_ONE", result.GetProperty("gridMetric").GetString());
            Assert.AreEqual(15d, result.GetProperty("distance").GetDouble());
            Assert.AreEqual(3d, result.GetProperty("cells").GetDouble());
            Assert.AreEqual(-1_000_000, result.GetProperty("to").GetProperty("cellX").GetInt32());
            args["metric"] = "center";
            result = Success(await client.CallToolAsync("get_distance", args, cancellationToken: token));
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("cells").ValueKind);
            Assert.AreEqual(12.5, result.GetProperty("distance").GetDouble());
            args = DistanceArgs(new { tokenId = "unsnapped-token" }, new { x = 0, y = 0 });
            result = Success(await client.CallToolAsync("get_distance", args, cancellationToken: token));
            Assert.AreEqual("unsnapped", result.GetProperty("status").GetString());
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("distance").ValueKind);
            foreach (var invalid in new[] { "wrong-return", "wrong-metric", "bad-distance" })
                Error(await client.CallToolAsync("get_distance", DistanceArgs(new { tokenId = invalid }, new { x = 0, y = 0 }), cancellationToken: token));

            args = RadiusArgs(new { tokenId = "token-a" }, 2.5);
            result = Success(await client.CallToolAsync("find_tokens_in_area", args, cancellationToken: token));
            Assert.AreEqual(1, result.GetProperty("unavailable").GetInt32());
            var entry = result.GetProperty("tokens")[0];
            Assert.AreEqual(2.5, entry.GetProperty("distance").GetDouble());
            Assert.IsFalse(entry.TryGetProperty("layer", out _));
            Assert.IsFalse(entry.TryGetProperty("x", out _));
            args["includeDetails"] = true;
            args["limit"] = 1;
            args["layer"] = "GM";
            args["visible"] = false;
            result = Success(await client.CallToolAsync("find_tokens_in_area", args, cancellationToken: token));
            Assert.IsTrue(result.GetProperty("truncated").GetBoolean());
            entry = result.GetProperty("tokens")[0];
            Assert.AreEqual("GM", entry.GetProperty("layer").GetString());
            Assert.AreEqual(-10, entry.GetProperty("x").GetInt32());
            Assert.IsFalse(entry.GetProperty("visible").GetBoolean());

            result = Success(await client.CallToolAsync("find_tokens_in_area", RectangleArgs(), cancellationToken: token));
            Assert.AreEqual("rectangle", result.GetProperty("metric").GetString());
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("tokens")[0].GetProperty("distance").ValueKind);
            result = Success(await client.CallToolAsync("find_tokens_in_area", RadiusArgs(new { tokenId = "work-limit" }, 1), cancellationToken: token));
            Assert.AreEqual("work_limit", result.GetProperty("status").GetString());
            Assert.AreEqual(0, result.GetProperty("tokens").GetArrayLength());
            foreach (var invalid in new[] { "wrong-map", "bad-count", "origin-return", "radius-return" })
                Error(await client.CallToolAsync("find_tokens_in_area", RadiusArgs(new { tokenId = invalid }, 2.5), cancellationToken: token));
        });
    }
}
