// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    private static Dictionary<string, object?> PathArguments(string tokenId = "token-a", int x = -2, int y = 0) =>
        new() { ["mapId"] = "map-fixture", ["tokenId"] = tokenId, ["to"] = new { cellX = x, cellY = y } };

    [TestMethod]
    public async Task PathRequestValidationRejectsInvalidArgumentsBeforeStartingAdapter()
    {
        int starts = 0;
        await RunSessionAsync(() => { starts++; throw new InvalidOperationException(PrivateMarker); }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            var schema = tools.Single(tool => tool.Name == "preview_movement_path").JsonSchema;
            CollectionAssert.AreEquivalent(new[] { "mapId", "tokenId", "to" },
                schema.GetProperty("required").EnumerateArray().Select(item => item.GetString()).ToArray());
            var properties = schema.GetProperty("properties");
            var destination = properties.GetProperty("to");
            Assert.IsFalse(destination.GetProperty("additionalProperties").GetBoolean());
            CollectionAssert.AreEquivalent(new[] { "cellX", "cellY" },
                destination.GetProperty("required").EnumerateArray().Select(item => item.GetString()).ToArray());
            foreach (var axis in destination.GetProperty("properties").EnumerateObject())
            {
                Assert.AreEqual("integer", axis.Value.GetProperty("type").GetString());
                Assert.AreEqual(-2048, axis.Value.GetProperty("minimum").GetInt32());
                Assert.AreEqual(2048, axis.Value.GetProperty("maximum").GetInt32());
            }
            Assert.IsFalse(properties.GetProperty("includeDetails").GetProperty("default").GetBoolean());
            foreach (var field in new[] { "mapId", "tokenId", "to" })
            {
                var args = PathArguments();
                args.Remove(field);
                Error(await client.CallToolAsync("preview_movement_path", args, cancellationToken: token));
            }
            foreach (var field in new[] { "mapId", "tokenId" })
                foreach (var invalid in new object?[] { null, "", " ", 12, false })
                    Error(await client.CallToolAsync("preview_movement_path", new Dictionary<string, object?>(PathArguments()) { [field] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, true, "destination", new { x = 1, y = 2 }, new { cellX = 1 },
                new { cellY = 1 }, new { cellX = 1, cellY = 2, tokenId = "token-b" }, new { cellX = 2049, cellY = 1 },
                new { cellX = 0, cellY = -2049 }, new { cellX = "1", cellY = 0 }, new { cellX = 0, cellY = 1.5 } })
                Error(await client.CallToolAsync("preview_movement_path", new Dictionary<string, object?>(PathArguments()) { ["to"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, 1, "true" })
                Error(await client.CallToolAsync("preview_movement_path", new Dictionary<string, object?>(PathArguments()) { ["includeDetails"] = invalid }, cancellationToken: token));
            foreach (var field in new[] { "operation", "from", "metric", "deadline", "moveToken" })
                Error(await client.CallToolAsync("preview_movement_path", new Dictionary<string, object?>(PathArguments()) { [field] = true }, cancellationToken: token));
            Assert.AreEqual(0, starts);
        });
    }

    [TestMethod]
    public async Task PathResultsPreserveNativeDistanceAndReturnDetailsOnlyWithinBounds()
    {
        int starts = 0;
        await RunSessionAsync(() =>
        {
            starts++;
            return new NativeAdapterProcess(Fixture("""
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                  $r = $line | ConvertFrom-Json
                  $response = @{id=$r.id;success=$true;result=@{connected=$true}}
                  switch ($r.operation) {
                    'get_observer_status' {}
                    'preview_movement_path' {
                      $p=$r.parameters
                      if ($p.mapId -cne 'map-fixture' -or $null -eq $p.PSObject.Properties['includeDetails']) { exit 1 }
                      $d=@{campaignId='campaign-fixture';mapId=$p.mapId;tokenId=$p.tokenId;to=$p.to;status='success';private='fixture-private-diagnostic'}
                      if ($p.tokenId -clike 'status-*') {
                        $d.status=$p.tokenId.Substring(7)
                      } elseif ($p.tokenId -ceq 'native-rejection') {
                        $response=@{id=$r.id;success=$false;error=@{code='state_unavailable';message='fixture-private-diagnostic'}}
                      } else {
                        $d.start=@{cellX=0;cellY=0}
                        $d.gridMetric='NO_DIAGONALS'; $d.unitsPerCell=5; $d.rounding='NONE'; $d.vblBlocksMovement=$true
                        $d.stepCount=4; $d.distance=20
                        $cells=@(@{cellX=0;cellY=0},@{cellX=0;cellY=1},@{cellX=-1;cellY=1},@{cellX=-2;cellY=1},@{cellX=-2;cellY=0})
                        if ($p.tokenId -ceq 'same-cell') { $d.stepCount=0; $d.distance=0; $cells=@($cells[0]) }
                        if ($p.tokenId -ceq 'long' -or $p.tokenId -ceq 'cap') {
                          $d.stepCount=[int]$p.to.cellX; $d.distance=$d.stepCount*5
                          $cells=@(0..$d.stepCount | ForEach-Object { @{cellX=$_;cellY=0} })
                        }
                        $d.detailsStatus='not_requested'
                        if ($p.includeDetails) {
                          if ($d.stepCount -ge 256) { $d.detailsStatus='too_long' }
                          else { $d.detailsStatus='available'; $d.cells=$cells }
                        }
                        switch -CaseSensitive ($p.tokenId) {
                          'bad-map' { $d.mapId='other-map' }
                          'bad-token' { $d.tokenId='other-token' }
                          'bad-destination' { $d.to=@{cellX=4;cellY=3} }
                          'bad-status' { $d.status='fixture-private-diagnostic' }
                          'bad-grid' { $d.gridMetric='hex' }
                          'bad-rounding' { $d.rounding='fixture-private-diagnostic' }
                          'bad-units' { $d.unitsPerCell=0 }
                          'bad-distance' { $d.distance=-1 }
                          'bad-steps' { $d.stepCount=1 }
                          'bad-start' { $d.start=@{cellX=-2049;cellY=0} }
                          'bad-policy' { $d.vblBlocksMovement='true' }
                          'bad-length' { $d.cells=@($cells[0],$cells[4]) }
                          'bad-jump' { $d.cells[2]=@{cellX=4;cellY=0} }
                          'bad-end-cell' { $d.cells[4]=@{cellX=-3;cellY=1} }
                          'bad-first-cell' { $d.cells[0]=@{cellX=0;cellY=2} }
                          'bad-cell-extra' { $d.cells[2].private='fixture-private-diagnostic' }
                          'bad-details' { $d.detailsStatus='too_long'; $d.Remove('cells') }
                          'bad-failure' { $d.status='stale' }
                        }
                      }
                      if ($response.success) { $response.result=$d }
                    }
                    'shutdown' {}
                    default { exit 2 }
                  }
                  [Console]::WriteLine(($response | ConvertTo-Json -Compress -Depth 8))
                  if ($r.operation -ceq 'shutdown') { break }
                }
                """));
        }, async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            var result = Success(await client.CallToolAsync("preview_movement_path", PathArguments(), cancellationToken: token));
            Assert.AreEqual("success", result.GetProperty("status").GetString());
            Assert.AreEqual("campaign-fixture", result.GetProperty("campaignId").GetString());
            Assert.AreEqual("map-fixture", result.GetProperty("mapId").GetString());
            Assert.AreEqual("token-a", result.GetProperty("tokenId").GetString());
            Assert.AreEqual(20d, result.GetProperty("distance").GetDouble());
            Assert.AreEqual(4, result.GetProperty("stepCount").GetInt32());
            Assert.AreEqual("NO_DIAGONALS", result.GetProperty("gridMetric").GetString());
            Assert.AreEqual("NONE", result.GetProperty("rounding").GetString());
            Assert.AreEqual(5d, result.GetProperty("unitsPerCell").GetDouble());
            Assert.IsTrue(result.GetProperty("vblBlocksMovement").GetBoolean());
            Assert.AreEqual("not_requested", result.GetProperty("detailsStatus").GetString());
            Assert.IsFalse(result.TryGetProperty("cells", out _));

            async Task<JsonElement> WithDetails(string id, int x = -2, int y = 0) =>
                Success(await client.CallToolAsync("preview_movement_path", new Dictionary<string, object?>(PathArguments(id, x, y)) { ["includeDetails"] = true }, cancellationToken: token));

            result = await WithDetails("token-a");
            Assert.AreEqual("available", result.GetProperty("detailsStatus").GetString());
            var route = result.GetProperty("cells");
            Assert.AreEqual(5, route.GetArrayLength());
            var actual = route.EnumerateArray().Select(cell => (cell.GetProperty("cellX").GetInt32(), cell.GetProperty("cellY").GetInt32())).ToArray();
            CollectionAssert.AreEqual(new[] { (0, 0), (0, 1), (-1, 1), (-2, 1), (-2, 0) }, actual);

            result = await WithDetails("same-cell", 0, 0);
            Assert.AreEqual(0, result.GetProperty("stepCount").GetInt32());
            Assert.AreEqual(0d, result.GetProperty("distance").GetDouble());
            Assert.AreEqual(1, result.GetProperty("cells").GetArrayLength());
            result = await WithDetails("cap", 255, 0);
            Assert.AreEqual(256, result.GetProperty("cells").GetArrayLength());
            result = await WithDetails("long", 256, 0);
            Assert.AreEqual("too_long", result.GetProperty("detailsStatus").GetString());
            Assert.AreEqual(256, result.GetProperty("stepCount").GetInt32());
            Assert.AreEqual(1280d, result.GetProperty("distance").GetDouble());
            Assert.IsFalse(result.TryGetProperty("cells", out _));

            foreach (var status in new[] { "exhausted", "timeout", "cancelled", "work_limit", "invalid_input", "geometry_error", "unsupported_grid", "unsnapped", "missing_policy", "astar_disabled", "unsupported_token", "invalid_geometry", "unsupported_geometry", "invalid_scale", "busy", "stale" })
            {
                result = await WithDetails("status-" + status);
                Assert.AreEqual(status, result.GetProperty("status").GetString());
                CollectionAssert.AreEquivalent(new[] { "campaignId", "mapId", "tokenId", "to", "status" }, result.EnumerateObject().Select(p => p.Name).ToArray());
            }
            foreach (var invalid in new[] { "bad-map", "bad-token", "bad-destination", "bad-status", "bad-grid", "bad-rounding", "bad-units", "bad-distance", "bad-steps", "bad-start", "bad-policy", "bad-length", "bad-jump", "bad-end-cell", "bad-first-cell", "bad-cell-extra", "bad-details", "bad-failure", "native-rejection" })
                Error(await client.CallToolAsync("preview_movement_path", new Dictionary<string, object?>(PathArguments(invalid)) { ["includeDetails"] = true }, cancellationToken: token));
            Assert.IsTrue((await AwaitConnectedAsync(client, token)).GetProperty("connected").GetBoolean());
            Assert.AreEqual(1, starts);
        });
        Assert.AreEqual(1, starts);
    }

    [TestMethod]
    [DataRow("preview_movement_path")]
    [DataRow("get_reachable_cells")]
    public async Task PathCancellationSignalsOnlyItsOwnRequestAndDoesNotCorruptPendingReads(string operation)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        using var cancellation = new CancellationTokenSource();
        var received = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await using var adapter = new NativeAdapterProcess(Fixture($$$"""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $preview = [Console]::ReadLine() | ConvertFrom-Json
            if ($preview.operation -cne '{{{operation}}}') { exit 1 }
            [Console]::WriteLine('{"event":"preview_received","data":{},"version":1}')
            $read = [Console]::ReadLine() | ConvertFrom-Json
            if ($read.operation -cne 'get_observer_status') { exit 2 }
            [Console]::WriteLine((@{id=$read.id;success=$true;result=@{connected=$true}} | ConvertTo-Json -Compress))
            $cancel = [Console]::ReadLine() | ConvertFrom-Json
            if ($cancel.operation -cne 'cancel_movement_path' -or $cancel.parameters.requestId -cne $preview.id -or $cancel.id -ceq $preview.id) { exit 3 }
            [Console]::WriteLine((@{id=$preview.id;success=$true;result=@{status='late_preview'}} | ConvertTo-Json -Compress))
            [Console]::WriteLine((@{id=$cancel.id;success=$true;result=@{status='cancelled'}} | ConvertTo-Json -Compress))
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              if ($r.operation -cne 'get_observer_status' -and $r.operation -cne 'shutdown') { exit 4 }
              [Console]::WriteLine((@{id=$r.id;success=$true;result=@{connected=$true}} | ConvertTo-Json -Compress))
              if ($r.operation -ceq 'shutdown') { break }
            }
            """), e =>
        {
            if (e.GetProperty("event").GetString() == "preview_received") received.TrySetResult();
        });
        await adapter.Ready.WaitAsync(deadline.Token);
        var preview = adapter.RequestAsync(operation, null, cancellation.Token);
        await received.Task.WaitAsync(deadline.Token);
        // The fixture deliberately retains the preview response while an ordinary read completes.
        var result = await adapter.RequestAsync("get_observer_status", null, deadline.Token);
        Assert.IsTrue(result.GetProperty("result").GetProperty("connected").GetBoolean());
        Assert.IsFalse(preview.IsCompleted);
        cancellation.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() => preview);
        result = await adapter.RequestAsync("get_observer_status", null, deadline.Token);
        Assert.IsTrue(result.GetProperty("result").GetProperty("connected").GetBoolean());
        await adapter.ShutdownAsync(deadline.Token);
    }
}
