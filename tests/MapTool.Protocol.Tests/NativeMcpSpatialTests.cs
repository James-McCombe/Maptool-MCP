// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Collections.Concurrent;
using System.Text.Json;
using MapTool.ConsoleApp;
using ModelContextProtocol.Client;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    public async Task SpatialInspectionUsesExplicitIdsAndProjectsOnlyNativeGeometry()
    {
        var operations = new ConcurrentQueue<string>();
        int starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            return new NativeAdapterProcess(Fixture("""
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                  $r = $line | ConvertFrom-Json
                  [Console]::WriteLine((@{event='observed';data=@{operation=$r.operation};version=1} | ConvertTo-Json -Compress))
                  $response = @{id=$r.id;success=$true;result=@{}}
                  switch ($r.operation) {
                    'get_observer_status' {
                      $response.result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"campaign":{"id":"campaign-fixture","name":"Campaign","landingMapId":"different-map"}}' | ConvertFrom-Json
                    }
                    'get_map_geometry' {
                      if ($r.parameters.PSObject.Properties.Name.Count -ne 1) { exit 1 }
                      if ($r.parameters.mapId -ceq 'missing-map') {
                        $response = @{id=$r.id;success=$false;error=@{code='invalid_request';message='fixture-private-diagnostic'}}
                      } else {
                        $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","coordinateSpace":"zone_pixels","mapDimensions":{"status":"unbounded","storedWidth":0,"storedHeight":0,"private":"fixture-private-diagnostic"},"board":{"x":-20,"y":10,"imagePresent":false,"private":"fixture-private-diagnostic"},"grid":{"type":"square","size":50,"offsetX":-3,"offsetY":7,"unitsPerCell":5.5,"cellWidth":50,"cellHeight":50,"occupiedCellsSupported":true,"private":"fixture-private-diagnostic"},"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                        if ($r.parameters.mapId -ceq 'gridless-map') {
                          $response.result.mapId = $r.parameters.mapId
                          $response.result.grid.type = 'gridless'
                          $response.result.grid.unitsPerCell = $null
                          $response.result.grid.cellWidth = $null
                          $response.result.grid.cellHeight = $null
                          $response.result.grid.occupiedCellsSupported = $false
                        }
                        if ($r.parameters.mapId -ceq 'invalid-map') {
                          $response.result.mapId = $r.parameters.mapId
                          $response.result.grid.size = 'fixture-private-diagnostic'
                        }
                      }
                    }
                    'get_token_footprint' {
                      if ($r.parameters.PSObject.Properties.Name.Count -ne 2) { exit 1 }
                      if ($r.parameters.tokenId -ceq 'missing-token') {
                        $response = @{id=$r.id;success=$false;error=@{code='invalid_request';message='fixture-private-diagnostic'}}
                      } else {
                        $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","tokenId":"token-a","coordinateSpace":"zone_pixels","gridType":"square","position":{"x":-50,"y":20,"private":"fixture-private-diagnostic"},"snapToGrid":true,"snapToScale":true,"dimensions":{"width":100,"height":100,"private":"fixture-private-diagnostic"},"footprint":{"name":"Large","scale":2,"private":"fixture-private-diagnostic"},"footprintBounds":{"x":-50,"y":20,"width":100,"height":100,"private":"fixture-private-diagnostic"},"footprintBoundsStatus":"available","occupiedCells":{"status":"available","count":2,"truncated":false,"cells":[{"x":-1,"y":0,"private":"fixture-private-diagnostic"},{"x":0,"y":0}],"bounds":{"x":-50,"y":0,"width":100,"height":50,"private":"fixture-private-diagnostic"},"private":"fixture-private-diagnostic"},"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                        if ($r.parameters.tokenId -ceq 'unsnapped-token') {
                          $response.result.tokenId = $r.parameters.tokenId
                          $response.result.snapToGrid = $false
                          $response.result.occupiedCells = @{status='unsnapped';count=$null;truncated=$false;cells=@();bounds=$null}
                        }
                        if ($r.parameters.tokenId -ceq 'unsupported-token') {
                          $response.result.tokenId = $r.parameters.tokenId
                          $response.result.gridType = 'unsupported'
                          $response.result.footprint = $null
                          $response.result.footprintBounds = $null
                          $response.result.footprintBoundsStatus = 'unsupported_grid'
                          $response.result.occupiedCells = @{status='unsupported_grid';count=$null;truncated=$false;cells=@();bounds=$null}
                        }
                        if ($r.parameters.tokenId -ceq 'large-token' -or $r.parameters.tokenId -ceq 'oversize-token') {
                          $response.result.tokenId = $r.parameters.tokenId
                          $response.result.occupiedCells.count = 300
                          $response.result.occupiedCells.truncated = $true
                          $length = if ($r.parameters.tokenId -ceq 'large-token') { 255 } else { 256 }
                          $response.result.occupiedCells.cells = @(0..$length | ForEach-Object { @{x=$_;y=0} })
                        }
                      }
                    }
                    'shutdown' {}
                    default { exit 1 }
                  }
                  [Console]::WriteLine(($response | ConvertTo-Json -Compress -Depth 9))
                  if ($r.operation -eq 'shutdown') { break }
                }
                """), message =>
            {
                if (message.GetProperty("event").GetString() == "observed")
                    operations.Enqueue(message.GetProperty("data").GetProperty("operation").GetString()!);
            });
        }, async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            var geometry = Success(await client.CallToolAsync("get_map_geometry", MapArgument("map-fixture"), cancellationToken: token));
            Assert.AreEqual("map-fixture", geometry.GetProperty("mapId").GetString());
            Assert.AreEqual("zone_pixels", geometry.GetProperty("coordinateSpace").GetString());
            Assert.AreEqual("unbounded", geometry.GetProperty("mapDimensions").GetProperty("status").GetString());
            Assert.AreEqual(-20, geometry.GetProperty("board").GetProperty("x").GetInt32());
            var grid = geometry.GetProperty("grid");
            Assert.AreEqual("square", grid.GetProperty("type").GetString());
            Assert.AreEqual(-3, grid.GetProperty("offsetX").GetInt32());
            Assert.AreEqual(5.5, grid.GetProperty("unitsPerCell").GetDouble());
            geometry = Success(await client.CallToolAsync("get_map_geometry", MapArgument("gridless-map"), cancellationToken: token));
            Assert.AreEqual(JsonValueKind.Null, geometry.GetProperty("grid").GetProperty("cellWidth").ValueKind);
            Assert.IsFalse(geometry.GetProperty("grid").GetProperty("occupiedCellsSupported").GetBoolean());
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("missing-map"), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("wrong-map"), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("invalid-map"), cancellationToken: token));

            var tokenFootprint = Success(await client.CallToolAsync("get_token_footprint", TokenArguments(), cancellationToken: token));
            Assert.AreEqual("token-a", tokenFootprint.GetProperty("tokenId").GetString());
            Assert.AreEqual(-50, tokenFootprint.GetProperty("position").GetProperty("x").GetInt32());
            Assert.AreEqual(100, tokenFootprint.GetProperty("dimensions").GetProperty("width").GetInt32());
            Assert.AreEqual("Large", tokenFootprint.GetProperty("footprint").GetProperty("name").GetString());
            Assert.AreEqual(2, tokenFootprint.GetProperty("footprint").GetProperty("scale").GetDouble());
            Assert.AreEqual(100, tokenFootprint.GetProperty("footprintBounds").GetProperty("height").GetInt32());
            var occupied = tokenFootprint.GetProperty("occupiedCells");
            Assert.AreEqual(2, occupied.GetProperty("count").GetInt32());
            Assert.AreEqual(-1, occupied.GetProperty("cells")[0].GetProperty("x").GetInt32());
            Assert.AreEqual(50, occupied.GetProperty("bounds").GetProperty("height").GetInt32());
            Assert.IsFalse(occupied.GetProperty("truncated").GetBoolean());

            foreach (var status in new[] { "unsnapped", "unsupported_grid" })
            {
                string tokenId = status == "unsnapped" ? "unsnapped-token" : "unsupported-token";
                tokenFootprint = Success(await client.CallToolAsync("get_token_footprint", TokenArguments(tokenId: tokenId), cancellationToken: token));
                occupied = tokenFootprint.GetProperty("occupiedCells");
                Assert.AreEqual(status, occupied.GetProperty("status").GetString());
                Assert.AreEqual(JsonValueKind.Null, occupied.GetProperty("count").ValueKind);
                Assert.AreEqual(JsonValueKind.Null, occupied.GetProperty("bounds").ValueKind);
                Assert.AreEqual(0, occupied.GetProperty("cells").GetArrayLength());
            }
            Assert.AreEqual(JsonValueKind.Null, tokenFootprint.GetProperty("footprint").ValueKind);
            Assert.AreEqual(JsonValueKind.Null, tokenFootprint.GetProperty("footprintBounds").ValueKind);
            tokenFootprint = Success(await client.CallToolAsync("get_token_footprint", TokenArguments(tokenId: "large-token"), cancellationToken: token));
            occupied = tokenFootprint.GetProperty("occupiedCells");
            Assert.AreEqual(300, occupied.GetProperty("count").GetInt32());
            Assert.AreEqual(256, occupied.GetProperty("cells").GetArrayLength());
            Assert.IsTrue(occupied.GetProperty("truncated").GetBoolean());

            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(tokenId: "oversize-token"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(tokenId: "missing-token"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(tokenId: "wrong-token"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(mapId: "wrong-map"), cancellationToken: token));
        });
        Assert.AreEqual(1, starts);
        CollectionAssert.AreEqual(new[] { "get_observer_status" }
            .Concat(Enumerable.Repeat("get_map_geometry", 5))
            .Concat(Enumerable.Repeat("get_token_footprint", 8)).Append("shutdown").ToArray(), operations.ToArray());
    }
}
