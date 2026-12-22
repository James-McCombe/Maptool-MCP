// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    private static Dictionary<string, object?> VisionArgs(string tokenId = "token-a") => new()
    {
        ["mapId"] = "map-fixture", ["tokenId"] = tokenId, ["point"] = new { x = -1, y = 2 }
    };

    [TestMethod]
    public async Task VisionQueryRejectsInvalidPointAndTargetBeforeStartingAdapter()
    {
        int starts = 0;
        await RunSessionAsync(() => { starts++; throw new InvalidOperationException(PrivateMarker); }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            var schema = tools.Single(tool => tool.Name == "get_vision_context").JsonSchema;
            Assert.AreEqual("mapId", schema.GetProperty("required")[0].GetString());
            Assert.AreEqual(1_000_000, schema.GetProperty("properties").GetProperty("point").GetProperty("properties").GetProperty("x").GetProperty("maximum").GetInt32());
            Error(await client.CallToolAsync("get_vision_context", cancellationToken: token));
            Error(await client.CallToolAsync("get_vision_context", MapArgument(" "), cancellationToken: token));
            foreach (var point in new object?[] { null, new { x = 0 }, new { x = -1_000_001, y = 0 },
                new { cellX = 0, cellY = 0 }, new { x = 0, y = 0, extra = 0 }, new { x = 1.5, y = 0 } })
            {
                var args = VisionArgs(); args["point"] = point;
                Error(await client.CallToolAsync("get_vision_context", args, cancellationToken: token));
            }
            foreach (var id in new object?[] { null, " ", 3, true })
            {
                var args = VisionArgs(); args["tokenId"] = id;
                Error(await client.CallToolAsync("get_vision_context", args, cancellationToken: token));
            }
            var extra = VisionArgs(); extra["operation"] = "shutdown";
            Error(await client.CallToolAsync("get_vision_context", extra, cancellationToken: token));
            Assert.AreEqual(0, starts);
        });
    }

    [TestMethod]
    public async Task VisionQueryProjectsHistoricalFogSightAndAttachedLightMetadataOnly()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              $response = @{id=$r.id;success=$true;result=@{}}
              switch ($r.operation) {
                'get_observer_status' { $response.result = @{connected=$true} }
                'get_vision_context' {
                  $p = $r.parameters
                  $d = '{"campaignId":"campaign-fixture","mapId":"map-fixture","coordinateSpace":"zone_pixels","visionMode":"NIGHT","visionRange":60,"unitsPerCell":5,"hasFog":true,"lightingStyle":"OVERTOP","policy":{"individualFog":true,"individualViews":false,"private":"fixture-private-diagnostic"},"point":null,"globalFog":{"status":"available","empty":false,"containsPoint":null,"private":"fixture-private-diagnostic"},"token":{"tokenId":"token-a","layer":"GM","visible":false,"visibleOnlyToOwner":true,"alwaysVisible":false,"hasSight":true,"sightType":null,"sight":{"name":"Normal","shape":"CONE","distance":30,"width":12.5,"arc":90,"offset":0,"multiplier":1,"scaleWithToken":true,"personalLight":false,"private":"fixture-private-diagnostic"},"historicalFog":{"status":"missing_history","empty":null,"containsPoint":null,"private":"fixture-private-diagnostic"},"attachedLights":{"count":2,"status":"available","truncated":false,"lights":[{"id":"light-a","status":"available","name":"Torch","type":"NORMAL","range":30,"hasDarkness":false,"scaleWithToken":false,"ignoresVbl":true,"private":"fixture-private-diagnostic"},{"id":"missing","status":"missing_reference","name":null,"type":null,"range":null,"hasDarkness":null,"scaleWithToken":null,"ignoresVbl":null}],"private":"fixture-private-diagnostic"},"sightSample":{"status":"not_requested","center":null,"containsPoint":null,"private":"fixture-private-diagnostic"},"private":"fixture-private-diagnostic"},"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                  $d.point=$p.point
                  if ($null -eq $p.tokenId) { $d.token=$null }
                  else { $d.token.tokenId=$p.tokenId }
                  if ($null -ne $p.point) {
                    $d.globalFog.containsPoint=$true
                    if ($null -ne $d.token) { $d.token.sightSample=@{status='available';center=@{x=10.5;y=20;private='fixture-private-diagnostic'};containsPoint=$false} }
                  }
                  if ($p.tokenId -ceq 'empty-sight') {
                    $d.token.sightSample.status='empty_or_indeterminate'; $d.token.sightSample.containsPoint=$null
                    $d.token.historicalFog=@{status='available';empty=$true;containsPoint=$false}
                  }
                  if ($p.tokenId -ceq 'limited') {
                    $d.token.attachedLights=@{count=2;status='work_limit';truncated=$true;lights=@()}
                    $d.globalFog=@{status='work_limit';empty=$null;containsPoint=$null}
                    $d.token.sightSample=@{status='work_limit';center=$null;containsPoint=$null}
                  }
                  if ($p.tokenId -ceq 'unnamed') {
                    $d.token.attachedLights.lights[0].name=$null
                  }
                  if ($p.tokenId -ceq 'component-limit') {
                    $d.token.attachedLights.lights[0].status='work_limit'; $d.token.attachedLights.lights[0].range=$null; $d.token.attachedLights.lights[0].hasDarkness=$null
                  }
                  if ($p.tokenId -ceq 'cap' -or $p.tokenId -ceq 'over-cap') {
                    $d.token.attachedLights.count=40; $d.token.attachedLights.truncated=$true
                    $size=if ($p.tokenId -ceq 'cap') {31} else {32}
                    $light=$d.token.attachedLights.lights[0]
                    $d.token.attachedLights.lights=@(0..$size | ForEach-Object { $light })
                  }
                  if ($p.tokenId -ceq 'wrong-token') { $d.token.tokenId='other-token' }
                  if ($p.tokenId -ceq 'wrong-point') { $d.point=@{x=3;y=4} }
                  if ($p.tokenId -ceq 'invalid-fog') { $d.globalFog.status='work_limit' }
                  if ($p.tokenId -ceq 'invalid-sight') { $d.token.sightSample.status='empty_or_indeterminate' }
                  if ($p.tokenId -ceq 'invalid-vision-mode') { $d.visionMode='OFF' }
                  if ($p.tokenId -ceq 'invalid-no-sight') { $d.token.hasSight=$false }
                  if ($p.tokenId -ceq 'invalid-missing-sight') { $d.token.sight=$null }
                  if ($p.tokenId -ceq 'invalid-light') { $d.token.attachedLights.lights[1].name='fixture-private-diagnostic' }
                  if ($p.tokenId -ceq 'invalid-component-limit') { $d.token.attachedLights.lights[0].status='work_limit' }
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
            var result = Success(await client.CallToolAsync("get_vision_context", MapArgument("map-fixture"), cancellationToken: token));
            Assert.AreEqual("NIGHT", result.GetProperty("visionMode").GetString());
            Assert.AreEqual("OVERTOP", result.GetProperty("lightingStyle").GetString());
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("token").ValueKind);
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("point").ValueKind);
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("globalFog").GetProperty("containsPoint").ValueKind);
            result = Success(await client.CallToolAsync("get_vision_context", VisionArgs(), cancellationToken: token));
            Assert.IsTrue(result.GetProperty("policy").GetProperty("individualFog").GetBoolean());
            Assert.IsTrue(result.GetProperty("globalFog").GetProperty("containsPoint").GetBoolean());
            Assert.AreEqual(-1, result.GetProperty("point").GetProperty("x").GetInt32());
            var creature = result.GetProperty("token");
            Assert.AreEqual("token-a", creature.GetProperty("tokenId").GetString());
            Assert.AreEqual("missing_history", creature.GetProperty("historicalFog").GetProperty("status").GetString());
            Assert.IsTrue(creature.GetProperty("visibleOnlyToOwner").GetBoolean());
            Assert.AreEqual("CONE", creature.GetProperty("sight").GetProperty("shape").GetString());
            Assert.AreEqual(12.5, creature.GetProperty("sight").GetProperty("width").GetDouble());
            Assert.AreEqual(JsonValueKind.Null, creature.GetProperty("sightType").ValueKind);
            Assert.AreEqual("available", creature.GetProperty("sightSample").GetProperty("status").GetString());
            Assert.IsFalse(creature.GetProperty("sightSample").GetProperty("containsPoint").GetBoolean());
            var lights = creature.GetProperty("attachedLights").GetProperty("lights");
            Assert.AreEqual("Torch", lights[0].GetProperty("name").GetString());
            Assert.AreEqual("missing_reference", lights[1].GetProperty("status").GetString());
            Assert.AreEqual(JsonValueKind.Null, lights[1].GetProperty("range").ValueKind);

            result = Success(await client.CallToolAsync("get_vision_context", TokenArguments(), cancellationToken: token));
            Assert.AreEqual("not_requested", result.GetProperty("token").GetProperty("sightSample").GetProperty("status").GetString());
            result = Success(await client.CallToolAsync("get_vision_context", VisionArgs("empty-sight"), cancellationToken: token));
            var sample = result.GetProperty("token").GetProperty("sightSample");
            Assert.AreEqual("empty_or_indeterminate", sample.GetProperty("status").GetString());
            Assert.AreEqual(JsonValueKind.Null, sample.GetProperty("containsPoint").ValueKind);
            result = Success(await client.CallToolAsync("get_vision_context", VisionArgs("limited"), cancellationToken: token));
            Assert.AreEqual("work_limit", result.GetProperty("globalFog").GetProperty("status").GetString());
            Assert.AreEqual(0, result.GetProperty("token").GetProperty("attachedLights").GetProperty("lights").GetArrayLength());
            result = Success(await client.CallToolAsync("get_vision_context", VisionArgs("unnamed"), cancellationToken: token));
            Assert.AreEqual(JsonValueKind.Null, result.GetProperty("token").GetProperty("attachedLights").GetProperty("lights")[0].GetProperty("name").ValueKind);
            result = Success(await client.CallToolAsync("get_vision_context", VisionArgs("component-limit"), cancellationToken: token));
            var limited = result.GetProperty("token").GetProperty("attachedLights").GetProperty("lights")[0];
            Assert.AreEqual("work_limit", limited.GetProperty("status").GetString());
            Assert.AreEqual("NORMAL", limited.GetProperty("type").GetString());
            Assert.AreEqual(JsonValueKind.Null, limited.GetProperty("range").ValueKind);
            result = Success(await client.CallToolAsync("get_vision_context", VisionArgs("cap"), cancellationToken: token));
            Assert.AreEqual(32, result.GetProperty("token").GetProperty("attachedLights").GetProperty("lights").GetArrayLength());
            foreach (var invalid in new[] { "wrong-token", "wrong-point", "invalid-fog", "invalid-sight", "invalid-vision-mode", "invalid-no-sight",
                "invalid-missing-sight", "invalid-light", "invalid-component-limit", "over-cap" })
                Error(await client.CallToolAsync("get_vision_context", VisionArgs(invalid), cancellationToken: token));
        });
    }
}
