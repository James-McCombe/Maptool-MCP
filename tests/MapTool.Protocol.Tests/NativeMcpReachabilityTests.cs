// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    private static Dictionary<string, object?> ReachabilityArguments() => new()
    {
        ["mapId"] = "map-fixture",
        ["tokenId"] = "token-a",
        ["movementBudget"] = 2.5
    };

    [TestMethod]
    public async Task ReachabilityToolIsReadOnlyAndRejectsInvalidArgumentsBeforeAdapterStartup()
    {
        int starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            throw new InvalidOperationException(PrivateMarker);
        }, async (client, token) =>
        {
            var tool = (await client.ListToolsAsync(cancellationToken: token)).Single(t => t.Name == "get_reachable_cells");
            Assert.IsTrue(tool.ProtocolTool.Annotations?.ReadOnlyHint == true);
            Assert.IsFalse(tool.JsonSchema.GetProperty("additionalProperties").GetBoolean());
            CollectionAssert.AreEquivalent(new[] { "mapId", "tokenId", "movementBudget" },
                tool.JsonSchema.GetProperty("required").EnumerateArray().Select(p => p.GetString()).ToArray());

            var valid = ReachabilityArguments();
            valid.Remove("movementBudget");
            Error(await client.CallToolAsync("get_reachable_cells", valid, cancellationToken: token));
            foreach (object? invalid in new object?[] { "2", -0.01, JsonSerializer.Deserialize<JsonElement>("1e999"), null, true })
            {
                var args = ReachabilityArguments();
                args["movementBudget"] = invalid;
                Error(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            }
            foreach (object? invalid in new object?[] { 0, 513, 1.5, "2", null })
            {
                var args = ReachabilityArguments();
                args["limit"] = invalid;
                Error(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            }
            foreach (object? invalid in new object?[] { "true", 1, null })
            {
                var args = ReachabilityArguments();
                args["includeDetails"] = invalid;
                Error(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            }
            foreach (string field in new[] { "mapId", "tokenId" })
            {
                var args = ReachabilityArguments();
                args[field] = " ";
                Error(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            }
            var extra = ReachabilityArguments();
            extra["operation"] = "shutdown";
            Error(await client.CallToolAsync("get_reachable_cells", extra, cancellationToken: token));
            Assert.AreEqual(0, Volatile.Read(ref starts));
        });
    }

    [TestMethod]
    public async Task ReachabilityProjectsBoundedDestinationsAndOptionalRoutes()
    {
        int starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            return new NativeAdapterProcess(Fixture("""
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                  $r = $line | ConvertFrom-Json
                  if ($r.operation -eq 'get_observer_status') {
                    $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"campaign-fixture","name":"Fixture","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
                  } elseif ($r.operation -eq 'get_reachable_cells') {
                    $result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","tokenId":"token-a","movementBudget":2.5,"status":"success","searchComplete":true,"resultsTruncated":true,"detailsTruncated":false,"reachableCount":3,"expandedNodes":8,"destinations":[{"cell":{"cellX":0,"cellY":0},"distance":0,"stepCount":0,"cells":[{"cellX":0,"cellY":0}]},{"cell":{"cellX":1,"cellY":0},"distance":1,"stepCount":1,"cells":[{"cellX":0,"cellY":0},{"cellX":1,"cellY":0}]}],"start":{"cellX":0,"cellY":0},"gridMetric":"ONE_ONE_ONE","unitsPerCell":1,"vblBlocksMovement":true,"rounding":"CELL_UNIT"}' | ConvertFrom-Json
                    $result.tokenId = $r.parameters.tokenId
                    if ($r.parameters.tokenId -in @('timeout','work_limit','invalid-completeness')) {
                      $result.status = if ($r.parameters.tokenId -eq 'invalid-completeness') { 'timeout' } else { $r.parameters.tokenId }
                      $result.searchComplete = $r.parameters.tokenId -eq 'invalid-completeness'
                      $result | Add-Member -NotePropertyName failureStage -NotePropertyValue 'search'
                      if ($result.status -eq 'work_limit') { $result | Add-Member -NotePropertyName workLimit -NotePropertyValue 'expanded_nodes' }
                    }
                    if ($r.parameters.tokenId -eq 'dense-mask') {
                      $result.status = 'work_limit'; $result.searchComplete = $false; $result.resultsTruncated = $false
                      $result.reachableCount = 0; $result.expandedNodes = 0; $result.destinations = @()
                      $result | Add-Member -NotePropertyName failureStage -NotePropertyValue 'mask_selection'
                      $result | Add-Member -NotePropertyName workLimit -NotePropertyValue 'selected_mask_segments'
                    }
                    if ($r.parameters.tokenId -eq 'over-budget') { $result.destinations[1].distance = 3 }
                  } elseif ($r.operation -eq 'shutdown') { $result = @{} }
                  else { exit 1 }
                  [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 12))
                  if ($r.operation -eq 'shutdown') { break }
                }
                """));
        }, async (client, token) =>
        {
            _ = await AwaitConnectedAsync(client, token);
            var args = ReachabilityArguments();
            args["limit"] = 2;
            args["includeDetails"] = true;
            var result = Success(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            Assert.AreEqual("success", result.GetProperty("status").GetString());
            Assert.IsTrue(result.GetProperty("searchComplete").GetBoolean());
            Assert.IsTrue(result.GetProperty("resultsTruncated").GetBoolean());
            Assert.IsFalse(result.GetProperty("detailsTruncated").GetBoolean());
            Assert.AreEqual(3, result.GetProperty("reachableCount").GetInt32());
            Assert.AreEqual(2, result.GetProperty("destinations").GetArrayLength());
            Assert.AreEqual(2, result.GetProperty("destinations")[1].GetProperty("cells").GetArrayLength());
            Assert.AreEqual("ONE_ONE_ONE", result.GetProperty("gridMetric").GetString());
            Assert.AreEqual(1.0, result.GetProperty("unitsPerCell").GetDouble());
            foreach (var status in new[] { "timeout", "work_limit" })
            {
                args["tokenId"] = status;
                var partial = Success(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
                Assert.AreEqual(status, partial.GetProperty("status").GetString());
                Assert.IsFalse(partial.GetProperty("searchComplete").GetBoolean());
                Assert.IsTrue(partial.GetProperty("resultsTruncated").GetBoolean());
                Assert.AreEqual(3, partial.GetProperty("reachableCount").GetInt32());
                Assert.AreEqual("search", partial.GetProperty("failureStage").GetString());
                if (status == "work_limit") Assert.AreEqual("expanded_nodes", partial.GetProperty("workLimit").GetString());
                else Assert.IsFalse(partial.TryGetProperty("workLimit", out _));
            }
            args["tokenId"] = "dense-mask";
            var preparation = Success(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            Assert.AreEqual("mask_selection", preparation.GetProperty("failureStage").GetString());
            Assert.AreEqual("selected_mask_segments", preparation.GetProperty("workLimit").GetString());
            Assert.AreEqual(0, preparation.GetProperty("expandedNodes").GetInt32());
            Assert.IsFalse(preparation.GetProperty("searchComplete").GetBoolean());
            foreach (var bad in new[] { "invalid-completeness", "over-budget" })
            {
                args["tokenId"] = bad;
                Error(await client.CallToolAsync("get_reachable_cells", args, cancellationToken: token));
            }
        });
        Assert.AreEqual(1, Volatile.Read(ref starts));
    }

    [TestMethod]
    public async Task ReachabilityReportsUnavailableCampaignStateWithoutNativeDetails()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              if ($r.operation -eq 'get_observer_status') {
                $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":true,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":null}' | ConvertFrom-Json
                [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 8))
              } elseif ($r.operation -eq 'get_reachable_cells') {
                [Console]::WriteLine((@{id=$r.id;success=$false;error=@{code='state_unavailable';message='private'}} | ConvertTo-Json -Compress))
              } elseif ($r.operation -eq 'shutdown') {
                [Console]::WriteLine((@{id=$r.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
                break
              } else { exit 1 }
            }
            """)), async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            var result = await client.CallToolAsync("get_reachable_cells", ReachabilityArguments(), cancellationToken: token);
            Error(result);
            Assert.AreEqual("Native campaign state is unavailable.", ((ModelContextProtocol.Protocol.TextContentBlock)result.Content.Single()).Text);
        });
    }
}
