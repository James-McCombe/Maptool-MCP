// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    public async Task SegmentQueriesValidateShapeAndSweepSourceBeforeStartingAdapter()
    {
        int starts = 0;
        await RunSessionAsync(() => { starts++; throw new InvalidOperationException(PrivateMarker); }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            var schema = tools.Single(tool => tool.Name == "check_movement_segment").JsonSchema;
            Assert.AreEqual(3, schema.GetProperty("properties").GetProperty("from").GetProperty("oneOf").GetArrayLength());
            Assert.AreEqual("line", schema.GetProperty("properties").GetProperty("mode").GetProperty("default").GetString());
            Error(await client.CallToolAsync("check_movement_segment", MapArgument("map-fixture"), cancellationToken: token));
            foreach (var invalid in new object[] { new { x = 1 }, new { x = 1, y = 2, tokenId = "a" },
                new { x = 0, y = 1_000_001 }, new { tokenId = " " }, "token-a" })
                Error(await client.CallToolAsync("check_movement_segment", DistanceArgs(invalid, new { x = 0, y = 0 }), cancellationToken: token));
            var args = DistanceArgs(new { x = 0, y = 0 }, new { cellX = 0, cellY = 0 });
            args["mode"] = "sweep";
            Error(await client.CallToolAsync("check_movement_segment", args, cancellationToken: token));
            args["from"] = new { tokenId = "token-a" };
            args["mode"] = "route";
            Error(await client.CallToolAsync("check_movement_segment", args, cancellationToken: token));
            args["mode"] = "line";
            args["metric"] = "grid";
            Error(await client.CallToolAsync("check_movement_segment", args, cancellationToken: token));
            Assert.AreEqual(0, starts);
        });
    }

    [TestMethod]
    public async Task SegmentQueriesProjectPolicyContactsTerrainAndFailureWithoutLeakingFields()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              $response = @{id=$r.id;success=$true;result=@{}}
              switch ($r.operation) {
                'get_observer_status' { $response.result = @{connected=$true} }
                'check_movement_segment' {
                  $p = $r.parameters
                  $d = '{"campaignId":"campaign-fixture","mapId":"map-fixture","from":{},"to":{},"mode":"line","gridType":"square","status":"available","coordinateSpace":"zone_pixels","start":{"x":-1.5,"y":0,"private":"fixture-private-diagnostic"},"end":{"x":10.5,"y":0},"geometryBounds":{"x":-1.5,"y":0,"width":12,"height":0,"private":"fixture-private-diagnostic"},"excludedTokenId":null,"vblBlocksMovement":false,"blocked":false,"maskContacts":[{"type":"WALL_VBL","blocksMovement":false,"private":"fixture-private-diagnostic"}],"wallContactCount":1,"wallContactsTruncated":false,"wallContacts":[{"fromId":"a","toId":"b","from":{"x":0,"y":0,"private":"fixture-private-diagnostic"},"to":{"x":0,"y":5},"movementModifier":"Disabled","direction":"Left","sightModifier":"SameDirection","lightModifier":"ReverseDirection","auraModifier":"ForceBoth","private":"fixture-private-diagnostic"}],"terrainHintCount":2,"terrainUnavailable":1,"terrainHintsTruncated":false,"terrainHints":[{"tokenId":"token-b","operation":"BLOCK","value":null,"private":"fixture-private-diagnostic"},{"tokenId":"token-c","operation":"MULTIPLY","value":1.5}],"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                  $d.from=$p.from; $d.to=$p.to; $d.mode=$p.mode; $d.excludedTokenId=$p.from.tokenId
                  if ($p.mode -ceq 'sweep') { $d.geometryBounds.height=25; $d.blocked=$true; $d.maskContacts[0].blocksMovement=$true; $d.maskContacts[0].type='MBL' }
                  if ($p.from.tokenId -ceq 'missing-policy' -or $p.from.tokenId -ceq 'work-limit' -or $p.from.tokenId -clike 'diagnostic-*') {
                    $d.status=if ($p.from.tokenId -ceq 'missing-policy') {'missing_policy'} else {'work_limit'}
                    $d.start=$null; $d.end=$null; $d.geometryBounds=$null; $d.vblBlocksMovement=$null; $d.blocked=$null
                    $d.maskContacts=@(); $d.wallContactCount=0; $d.wallContacts=@(); $d.terrainHintCount=0; $d.terrainUnavailable=0; $d.terrainHints=@()
                  }
                  if ($p.from.tokenId -clike 'diagnostic-*') {
                    $detail=@{reason='union_pairs';topologyType='WALL_VBL';limit=2500;attempted=4294967296}
                    switch -CaseSensitive ($p.from.tokenId) {
                      'diagnostic-token_count' { $detail.reason='token_count'; $detail.topologyType=$null }
                      'diagnostic-wall_count' { $detail.reason='wall_count'; $detail.topologyType=$null }
                      'diagnostic-map_path' { $detail.reason='map_path' }
                      'diagnostic-token_path' { $detail.reason='token_path' }
                      'diagnostic-transformed_path' { $detail.reason='transformed_path' }
                      'diagnostic-union_path' { $detail.reason='union_path' }
                      'diagnostic-reason' { $detail.reason='fixture-private-diagnostic' }
                      'diagnostic-sight-reason' { $detail.reason='noding_points' }
                      'diagnostic-type' { $detail.topologyType='fixture-private-diagnostic' }
                      'diagnostic-null-type' { $detail.topologyType=$null }
                      'diagnostic-extra-type' { $detail.reason='wall_count' }
                      'diagnostic-zero-limit' { $detail.limit=0 }
                      'diagnostic-equal-count' { $detail.attempted=$detail.limit }
                      'diagnostic-noninteger' { $detail.attempted=2500.5 }
                      'diagnostic-text-count' { $detail.attempted='4294967296' }
                      'diagnostic-extra' { $detail.private='fixture-private-diagnostic' }
                      'diagnostic-missing' { $detail.Remove('topologyType') }
                      'diagnostic-nonobject' { $detail='fixture-private-diagnostic' }
                      'diagnostic-wrong-status' { $d.status='missing_policy' }
                    }
                    $d | Add-Member -NotePropertyName workLimit -NotePropertyValue $detail
                  }
                  if ($p.from.tokenId -ceq 'capped' -or $p.from.tokenId -ceq 'over-cap') {
                    $d.wallContactCount=70; $d.wallContactsTruncated=$true; $wall=$d.wallContacts[0]
                    $size=if ($p.from.tokenId -ceq 'capped') {63} else {64}
                    $d.wallContacts=@(0..$size | ForEach-Object { $wall })
                    $d.terrainHintCount=70; $d.terrainHintsTruncated=$true; $hint=$d.terrainHints[0]
                    $d.terrainHints=@(0..$size | ForEach-Object { $hint })
                  }
                  if ($p.from.tokenId -ceq 'incorrect-exclusion') { $d.excludedTokenId='other-token' }
                  if ($p.from.tokenId -ceq 'incorrect-endpoint') { $d.to=@{x=55;y=66} }
                  if ($p.from.tokenId -ceq 'invalid-contact') { $d.wallContacts[0].sightModifier='fixture-private-diagnostic' }
                  if ($p.from.tokenId -ceq 'invalid-terrain') { $d.terrainHints[0].value=1 }
                  if ($p.from.tokenId -ceq 'invalid-policy') { $d.maskContacts[0].blocksMovement=$true }
                  if ($p.from.tokenId -ceq 'invalid-blocked') { $d.wallContacts[0].movementModifier='ForceBoth' }
                  if ($p.from.tokenId -ceq 'partial-failure') { $d.status='work_limit'; $d.blocked=$null }
                  $response.result=$d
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
            var args = DistanceArgs(new { x = -5, y = 0 }, new { cellX = 1, cellY = 1 });
            var result = Success(await client.CallToolAsync("check_movement_segment", args, cancellationToken: token));
            Assert.AreEqual("line", result.GetProperty("mode").GetString());
            Assert.AreEqual("zone_pixels", result.GetProperty("coordinateSpace").GetString());
            Assert.AreEqual(-1.5, result.GetProperty("start").GetProperty("x").GetDouble());
            Assert.AreEqual(0d, result.GetProperty("geometryBounds").GetProperty("height").GetDouble());
            Assert.IsFalse(result.GetProperty("blocked").GetBoolean());
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("workLimit").ValueKind);
            Assert.IsFalse(result.GetProperty("vblBlocksMovement").GetBoolean());
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("excludedTokenId").ValueKind);
            Assert.AreEqual("WALL_VBL", result.GetProperty("maskContacts")[0].GetProperty("type").GetString());
            var wall = result.GetProperty("wallContacts")[0];
            Assert.AreEqual("Disabled", wall.GetProperty("movementModifier").GetString());
            Assert.AreEqual("SameDirection", wall.GetProperty("sightModifier").GetString());
            Assert.AreEqual("ReverseDirection", wall.GetProperty("lightModifier").GetString());
            Assert.AreEqual(1, result.GetProperty("terrainUnavailable").GetInt32());
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("terrainHints")[0].GetProperty("value").ValueKind);
            Assert.AreEqual(1.5, result.GetProperty("terrainHints")[1].GetProperty("value").GetDouble());

            args = DistanceArgs(new { tokenId = "token-a" }, new { x = 10, y = 20 });
            args["mode"] = "sweep";
            result = Success(await client.CallToolAsync("check_movement_segment", args, cancellationToken: token));
            Assert.AreEqual("sweep", result.GetProperty("mode").GetString());
            Assert.AreEqual("token-a", result.GetProperty("excludedTokenId").GetString());
            Assert.IsTrue(result.GetProperty("blocked").GetBoolean());

            foreach (var status in new[] { "missing-policy", "work-limit" })
            {
                result = Success(await client.CallToolAsync("check_movement_segment", DistanceArgs(new { tokenId = status }, new { x = 0, y = 0 }), cancellationToken: token));
                Assert.AreEqual(status.Replace('-', '_'), result.GetProperty("status").GetString());
                Assert.AreEqual(JsonValueKind.Null, result.GetProperty("blocked").ValueKind);
                Assert.AreEqual(JsonValueKind.Null, result.GetProperty("workLimit").ValueKind);
                Assert.AreEqual(0, result.GetProperty("wallContacts").GetArrayLength());
                Assert.AreEqual(0, result.GetProperty("terrainHints").GetArrayLength());
            }
            foreach (var reason in new[] { "token_count", "wall_count", "map_path", "token_path", "transformed_path", "union_pairs", "union_path" })
            {
                result = Success(await client.CallToolAsync("check_movement_segment", DistanceArgs(new { tokenId = "diagnostic-" + reason }, new { x = 0, y = 0 }), cancellationToken: token));
                Assert.AreEqual("work_limit", result.GetProperty("status").GetString());
                Assert.AreEqual(JsonValueKind.Null, result.GetProperty("blocked").ValueKind);
                var detail = result.GetProperty("workLimit");
                Assert.AreEqual(4, detail.EnumerateObject().Count());
                Assert.AreEqual(reason, detail.GetProperty("reason").GetString());
                Assert.AreEqual(reason is "token_count" or "wall_count" ? null : "WALL_VBL", detail.GetProperty("topologyType").GetString());
                Assert.AreEqual(2500L, detail.GetProperty("limit").GetInt64());
                Assert.AreEqual(4294967296L, detail.GetProperty("attempted").GetInt64());
            }
            result = Success(await client.CallToolAsync("check_movement_segment", DistanceArgs(new { tokenId = "capped" }, new { x = 0, y = 0 }), cancellationToken: token));
            Assert.IsTrue(result.GetProperty("wallContactsTruncated").GetBoolean());
            Assert.IsTrue(result.GetProperty("terrainHintsTruncated").GetBoolean());
            Assert.AreEqual(64, result.GetProperty("wallContacts").GetArrayLength());
            Assert.AreEqual(64, result.GetProperty("terrainHints").GetArrayLength());
            foreach (var invalid in new[] { "over-cap", "incorrect-exclusion", "incorrect-endpoint", "invalid-contact", "invalid-terrain", "invalid-policy", "invalid-blocked", "partial-failure" })
                Error(await client.CallToolAsync("check_movement_segment", DistanceArgs(new { tokenId = invalid }, new { x = 0, y = 0 }), cancellationToken: token));
            foreach (var invalid in new[] { "reason", "sight-reason", "type", "null-type", "extra-type", "zero-limit", "equal-count", "noninteger", "text-count", "extra", "missing", "nonobject", "wrong-status" })
                Error(await client.CallToolAsync("check_movement_segment", DistanceArgs(new { tokenId = "diagnostic-" + invalid }, new { x = 0, y = 0 }), cancellationToken: token));
        });
    }
}
