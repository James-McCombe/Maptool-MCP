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
public partial class NativeMcpServerTests
{
    private const string PrivateMarker = "fixture-private-diagnostic";

    [TestMethod]
    [DoNotParallelize]
    public async Task StdioSessionCompletionReportsLifecycleOnStandardError()
    {
        using var capture = new StringWriter();
        var previousError = Console.Error;
        try
        {
            Console.SetError(capture);
            await RunSessionAsync(() => throw new InvalidOperationException("Unexpected adapter startup."),
                async (client, token) => { _ = await client.ListToolsAsync(cancellationToken: token); });
        }
        finally { Console.SetError(previousError); }
        var records = capture.ToString().Split('\n', StringSplitOptions.RemoveEmptyEntries)
            .Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
        Assert.IsTrue(records.Any(r => r.GetProperty("event").GetString() == "mcp_run_completed"));
        Assert.IsFalse(records.Single(r => r.GetProperty("event").GetString() == "mcp_session_disposal_started")
            .GetProperty("details").GetProperty("adapterStarted").GetBoolean());
    }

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
        Func<McpClient, CancellationToken, Task> test, TimeSpan? readinessTimeout = null, TimeSpan? sessionTimeout = null)
    {
        using var deadline = new CancellationTokenSource(sessionTimeout ?? TimeSpan.FromSeconds(30));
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

    private static Dictionary<string, object?> TokenArguments(string mapId = "map-fixture", string tokenId = "token-a") =>
        new() { ["mapId"] = mapId, ["tokenId"] = tokenId };

    private static Dictionary<string, object?> MacroArguments() =>
        new() { ["mapId"] = "map-fixture", ["tokenId"] = "token-a", ["index"] = -1, ["id"] = "" };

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

    private static async Task<JsonElement> AwaitConnectionStateAsync(McpClient client, string state, CancellationToken token)
    {
        while (true)
        {
            var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            if (status.GetProperty("state").GetString() == state) return status;
            await Task.Delay(25, token);
        }
    }

    [TestMethod]
    public async Task DisconnectedStatusReportsEmbeddedHostIdentityWithoutStartingAdapter()
    {
        int starts = 0;
        await RunSessionAsync(() => { ++starts; throw new InvalidOperationException("Unexpected Java startup."); },
            async (client, token) =>
            {
                var disconnected = Success(await client.CallToolAsync("disconnect_maptool", cancellationToken: token));
                Assert.AreEqual("Disconnected", disconnected.GetProperty("state").GetString());
                var status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
                var runtime = status.GetProperty("runtime");
                var expected = NativeBuildIdentity.Current;
                Assert.AreEqual(expected.Version, runtime.GetProperty("version").GetString());
                Assert.AreEqual(expected.BuildCommit, runtime.GetProperty("buildCommit").GetString());
                Assert.AreEqual(expected.BuildConfiguration, runtime.GetProperty("buildConfiguration").GetString());
                Assert.AreEqual(expected.BuildTimestampUtc, runtime.GetProperty("buildTimestampUtc").GetString());
                Assert.AreEqual(Environment.ProcessId, runtime.GetProperty("hostProcessId").GetInt32());
                Assert.IsTrue(Guid.TryParseExact(runtime.GetProperty("hostSessionId").GetString(), "N", out _));
                Assert.AreEqual(disconnected.GetProperty("runtime").GetRawText(), runtime.GetRawText());
                Assert.IsFalse(status.GetProperty("adapterRunning").GetBoolean());
            });
        Assert.AreEqual(0, starts);
    }

    [TestMethod]
    public async Task ExplicitConnectionLifecycleRetiresOldRequestsAndReusesHost()
    {
        int starts = 0;
        var readStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        NativeAdapterProcess? previous = null;
        await RunSessionAsync(() =>
        {
            if (previous is not null) Assert.IsTrue(previous.CleanupVerified);
            int generation = Interlocked.Increment(ref starts);
            return previous = new NativeAdapterProcess(Fixture($$$"""
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $statusReads = 0
                while ($line = [Console]::ReadLine()) {
                    $r = $line | ConvertFrom-Json
                    if ($r.operation -eq 'get_observer_status') {
                        $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"campaign-{{{generation}}}","name":"Fixture","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
                        $statusReads++
                        if ({{{generation}}} -gt 1 -and $statusReads -eq 1) { $result.synchronizing = $true; $result.campaign = $null }
                    } elseif ($r.operation -eq 'list_maps') {
                        [Console]::WriteLine('{"event":"fixture_read_started","data":{},"version":1}')
                        Start-Sleep -Milliseconds 500
                        $result = @()
                    } elseif ($r.operation -eq 'shutdown') {
                        Start-Sleep -Milliseconds 500
                        $result = @{accepted=$true}
                    } else { exit 1 }
                    [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 8))
                    if ($r.operation -eq 'shutdown') {
                        [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false},"version":1}')
                        break
                    }
                }
                """), e => { if (e.GetProperty("event").GetString() == "fixture_read_started") readStarted.TrySetResult(); });
        }, async (client, token) =>
        {
            Error(await client.CallToolAsync("connect_maptool", new Dictionary<string, object?> { ["host"] = "ignored" }, cancellationToken: token));
            Assert.AreEqual(0, starts);
            Success(await client.CallToolAsync("disconnect_maptool", cancellationToken: token));
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Assert.AreEqual(0, starts);
            Success(await client.CallToolAsync("connect_maptool", cancellationToken: token));
            var status = await AwaitConnectedAsync(client, token);
            Assert.IsTrue(status.GetProperty("connectionReady").GetBoolean());
            var hostIdentity = status.GetProperty("runtime").GetRawText();
            Assert.AreEqual("campaign-1", status.GetProperty("campaign").GetProperty("id").GetString());
            Success(await client.CallToolAsync("connect_maptool", cancellationToken: token));
            Assert.AreEqual(1, starts);
            var read = client.CallToolAsync("list_maps", cancellationToken: token).AsTask();
            await readStarted.Task.WaitAsync(token);
            var disconnect = client.CallToolAsync("disconnect_maptool", cancellationToken: token).AsTask();
            await AwaitConnectionStateAsync(client, "Disconnecting", token);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Error(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
            Error(await read);
            status = Success(await disconnect);
            Assert.AreEqual("Disconnected", status.GetProperty("state").GetString());
            Assert.AreEqual(hostIdentity, status.GetProperty("runtime").GetRawText());
            Assert.IsFalse(status.GetProperty("adapterRunning").GetBoolean());
            Assert.AreEqual("graceful_shutdown", status.GetProperty("lastCleanup").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Assert.AreEqual(1, starts);
            status = Success(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
            bool observedSynchronization = false;
            while (!status.GetProperty("connectionReady").GetBoolean())
            {
                Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
                observedSynchronization |= status.GetProperty("state").GetString() == "Synchronizing";
                await Task.Delay(25, token);
                status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            }
            Assert.IsTrue(observedSynchronization);
            Assert.AreEqual("campaign-2", status.GetProperty("campaign").GetProperty("id").GetString());
            Assert.AreEqual(hostIdentity, status.GetProperty("runtime").GetRawText());
            Assert.AreEqual(2, starts);
            status = Success(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
            while (!status.GetProperty("connectionReady").GetBoolean())
            {
                await Task.Delay(25, token);
                status = Success(await client.CallToolAsync("get_status", cancellationToken: token));
            }
            Assert.AreEqual("campaign-3", status.GetProperty("campaign").GetProperty("id").GetString());
            Assert.AreEqual(hostIdentity, status.GetProperty("runtime").GetRawText());
            Assert.AreEqual(3, starts);
        });
        Assert.IsTrue(previous!.CleanupVerified);
        var log = previous.LifecycleLog!;
        var records = File.ReadLines(log.Path).Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
        Assert.IsTrue(records.All(r => r.GetProperty("hostSessionId").GetString() == log.HostSessionId));
        var adapters = records.Where(r => r.GetProperty("event").GetString() == "adapter_started").ToArray();
        Assert.HasCount(3, adapters);
        Assert.HasCount(3, adapters.Select(r => r.GetProperty("adapterInstanceId").GetString()).Distinct());
        Assert.HasCount(3, records.Where(r => r.GetProperty("event").GetString() == "adapter_cleanup_complete"));
        Assert.IsTrue(records.Any(r => r.GetProperty("event").GetString() == "mcp_session_disposal_completed"));
        Assert.DoesNotContain(PrivateMarker, File.ReadAllText(log.Path));
    }

    [TestMethod]
    public async Task IncompleteAdapterCleanupBlocksReplacement()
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
                        $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"fixture","name":"Fixture","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
                        [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 8))
                    } else {
                        [Console]::WriteLine('not-json')
                        break
                    }
                }
                """));
        }, async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            var status = await AwaitConnectionStateAsync(client, "Faulted", token);
            Assert.AreEqual("incomplete_cleanup", status.GetProperty("lastCleanup").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("connect_maptool", cancellationToken: token));
            Error(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
            Error(await client.CallToolAsync("list_maps", cancellationToken: token));
            Assert.AreEqual(1, starts);
        });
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
            CollectionAssert.AreEquivalent(new[] { "get_status", "connect_maptool", "disconnect_maptool", "reconnect_maptool", "list_maps", "get_encounter", "list_tokens", "get_token",
                "list_token_macros", "inspect_token_macro", "get_recent_activity", "get_recent_chat", "get_map_geometry", "get_token_footprint",
                "get_distance", "find_tokens_in_area", "check_movement_segment", "get_vision_context", "preview_movement_path", "get_reachable_cells" }
                .Concat(NativeDiscoveryToolNames).ToArray(),
                tools.Select(tool => tool.Name).ToArray());
            foreach (var tool in tools)
            {
                Assert.IsFalse(tool.JsonSchema.GetProperty("additionalProperties").GetBoolean());
                Assert.AreEqual(tool.Name is not ("connect_maptool" or "disconnect_maptool" or "reconnect_maptool"), tool.ProtocolTool.Annotations?.ReadOnlyHint);
            }
            var forgedApproval = new Dictionary<string, object?> { ["mapId"] = "map-fixture", ["approved"] = true };
            Error(await client.CallToolAsync("get_encounter", forgedApproval, cancellationToken: token));
            await Assert.ThrowsExactlyAsync<McpProtocolException>(() =>
                client.CallToolAsync("approve_mutation", forgedApproval, cancellationToken: token).AsTask());
            await Assert.ThrowsExactlyAsync<McpProtocolException>(() =>
                client.CallToolAsync("advance_initiative", forgedApproval, cancellationToken: token).AsTask());
            var schema = tools.Single(tool => tool.Name == "get_encounter").JsonSchema;
            Assert.AreEqual("mapId", schema.GetProperty("required")[0].GetString());
            Assert.AreEqual("string", schema.GetProperty("properties").GetProperty("mapId").GetProperty("type").GetString());
            var geometrySchema = tools.Single(tool => tool.Name == "get_map_geometry").JsonSchema;
            var footprintSchema = tools.Single(tool => tool.Name == "get_token_footprint").JsonSchema;
            Assert.AreEqual("mapId", geometrySchema.GetProperty("required")[0].GetString());
            CollectionAssert.AreEquivalent(new[] { "mapId", "tokenId" },
                footprintSchema.GetProperty("required").EnumerateArray().Select(item => item.GetString()).ToArray());
            foreach (var toolSchema in new[] { geometrySchema, footprintSchema })
                foreach (var argument in toolSchema.GetProperty("properties").EnumerateObject())
                    Assert.AreEqual("string", argument.Value.GetProperty("type").GetString());
            Error(await client.CallToolAsync("get_map_geometry", cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument(" "), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", MapArgument("map-fixture"), cancellationToken: token));
            foreach (var invalid in new object?[] { "", " ", null, 1, true })
            {
                Error(await client.CallToolAsync("get_map_geometry", new Dictionary<string, object?> { ["mapId"] = invalid }, cancellationToken: token));
                foreach (var field in new[] { "mapId", "tokenId" })
                {
                    var args = TokenArguments();
                    args[field] = invalid;
                    Error(await client.CallToolAsync("get_token_footprint", args, cancellationToken: token));
                }
            }
            var footprintExtra = TokenArguments();
            footprintExtra["operation"] = "shutdown";
            Error(await client.CallToolAsync("get_token_footprint", footprintExtra, cancellationToken: token));
            var detailsSchema = tools.Single(tool => tool.Name == "get_token").JsonSchema;
            CollectionAssert.AreEquivalent(new[] { "mapId", "tokenId" },
                detailsSchema.GetProperty("required").EnumerateArray().Select(item => item.GetString()).ToArray());
            var propertiesSchema = detailsSchema.GetProperty("properties").GetProperty("properties");
            Assert.AreEqual(32, propertiesSchema.GetProperty("maxItems").GetInt32());
            Assert.IsTrue(propertiesSchema.GetProperty("uniqueItems").GetBoolean());
            var inspectSchema = tools.Single(tool => tool.Name == "inspect_token_macro").JsonSchema;
            CollectionAssert.AreEquivalent(new[] { "mapId", "tokenId", "index", "id" },
                inspectSchema.GetProperty("required").EnumerateArray().Select(item => item.GetString()).ToArray());
            var indexSchema = inspectSchema.GetProperty("properties").GetProperty("index");
            Assert.AreEqual(int.MinValue, indexSchema.GetProperty("minimum").GetInt32());
            Assert.AreEqual(int.MaxValue, indexSchema.GetProperty("maximum").GetInt32());
            Assert.IsFalse(inspectSchema.GetProperty("properties").GetProperty("includeSource").GetProperty("default").GetBoolean());
            var activitySchema = tools.Single(tool => tool.Name == "get_recent_activity").JsonSchema;
            Assert.AreEqual("mapId", activitySchema.GetProperty("required")[0].GetString());
            var activityProperties = activitySchema.GetProperty("properties");
            Assert.AreEqual(200, activityProperties.GetProperty("after").GetProperty("maxLength").GetInt32());
            Assert.AreEqual(1, activityProperties.GetProperty("limit").GetProperty("minimum").GetInt32());
            Assert.AreEqual(50, activityProperties.GetProperty("limit").GetProperty("maximum").GetInt32());
            Assert.AreEqual(25, activityProperties.GetProperty("limit").GetProperty("default").GetInt32());
            Assert.AreEqual(5, activityProperties.GetProperty("types").GetProperty("maxItems").GetInt32());
            Assert.AreEqual(16, activityProperties.GetProperty("properties").GetProperty("maxItems").GetInt32());
            Assert.IsFalse(activityProperties.GetProperty("propertyChangesOnly").GetProperty("default").GetBoolean());
            Error(await client.CallToolAsync("get_recent_activity", cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_activity", MapArgument(" "), cancellationToken: token));
            foreach (var invalid in new object?[] { "", " ", null, 1, new string('x', 201) })
                Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["after"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { "1", 0, 51, 1.5, null, true, long.MaxValue })
                Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["limit"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, "token_updated", Array.Empty<string>(), new[] { "TOKEN_UPDATED" }, new[] { "token_added", "token_added" }, new[] { 1 } })
                Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["types"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, "", " ", 1 })
                Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["tokenId"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, "true", 1 })
                Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["propertyChangesOnly"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, "HP", Array.Empty<string>(), new[] { "" }, new[] { " " }, new[] { "HP", "HP" }, new[] { new string('x', 257) }, Enumerable.Range(1, 17).Select(i => "p" + i).ToArray() })
                Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["properties"] = invalid }, cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_activity", new Dictionary<string, object?>(MapArgument("fixture")) { ["operation"] = "shutdown" }, cancellationToken: token));

            var chatSchema = tools.Single(tool => tool.Name == "get_recent_chat").JsonSchema.GetProperty("properties");
            Assert.AreEqual(10, chatSchema.GetProperty("limit").GetProperty("default").GetInt32());
            Assert.AreEqual(6, chatSchema.GetProperty("channels").GetProperty("maxItems").GetInt32());
            Assert.AreEqual(256, chatSchema.GetProperty("source").GetProperty("maxLength").GetInt32());
            foreach (var field in new[] { "after", "source" })
                foreach (var invalid in new object?[] { null, "", " ", 1, new string('x', 257) })
                    Error(await client.CallToolAsync("get_recent_chat", new Dictionary<string, object?> { [field] = invalid }, cancellationToken: token));
            foreach (var invalid in new[] { "\u00a0\u2007\u202f", "GM\u0085", "GM\u061c", "GM\u202e", "GM\u2066", "GM\n" })
                Error(await client.CallToolAsync("get_recent_chat", new Dictionary<string, object?> { ["source"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, "1", 0, 51, true, 1.5, long.MaxValue })
                Error(await client.CallToolAsync("get_recent_chat", new Dictionary<string, object?> { ["limit"] = invalid }, cancellationToken: token));
            foreach (var invalid in new object?[] { null, "2", Array.Empty<int>(), new[] { 2, 2 }, new[] { 3 }, new[] { 4 }, new[] { 8 }, new[] { "2" }, new[] { 1.5 } })
                Error(await client.CallToolAsync("get_recent_chat", new Dictionary<string, object?> { ["channels"] = invalid }, cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_chat", MapArgument("fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_chat", new Dictionary<string, object?> { ["operation"] = "shutdown" }, cancellationToken: token));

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
            Error(await client.CallToolAsync("list_tokens", cancellationToken: token));
            Error(await client.CallToolAsync("list_tokens", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("list_tokens", new Dictionary<string, object?> { ["MapId"] = "map-fixture" }, cancellationToken: token));
            Error(await client.CallToolAsync("get_token", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token", TokenArguments(tokenId: " "), cancellationToken: token));
            Error(await client.CallToolAsync("list_token_macros", TokenArguments(mapId: " "), cancellationToken: token));
            Error(await client.CallToolAsync("list_token_macros", new Dictionary<string, object?>(TokenArguments()) { ["includeSource"] = true }, cancellationToken: token));
            foreach (var invalid in new object?[] { "HP", null, new[] { "" }, new[] { " " }, new[] { "HP", "HP" }, new[] { 1 }, Enumerable.Range(1, 33).Select(i => "property-" + i).ToArray() })
            {
                var args = TokenArguments();
                args["properties"] = invalid;
                Error(await client.CallToolAsync("get_token", args, cancellationToken: token));
            }
            foreach (var invalid in new object?[] { null, "1", 1.5, 2147483648L, -2147483649L })
            {
                var args = MacroArguments();
                args["index"] = invalid;
                Error(await client.CallToolAsync("inspect_token_macro", args, cancellationToken: token));
            }
            var missingIdentity = MacroArguments();
            missingIdentity.Remove("id");
            Error(await client.CallToolAsync("inspect_token_macro", missingIdentity, cancellationToken: token));
            var wrongBoolean = MacroArguments();
            wrongBoolean["includeSource"] = "true";
            Error(await client.CallToolAsync("inspect_token_macro", wrongBoolean, cancellationToken: token));
            var wrongId = MacroArguments();
            wrongId["id"] = null;
            Error(await client.CallToolAsync("inspect_token_macro", wrongId, cancellationToken: token));
            var arbitraryOperation = MacroArguments();
            arbitraryOperation["operation"] = "execute_macro";
            Error(await client.CallToolAsync("inspect_token_macro", arbitraryOperation, cancellationToken: token));

            Assert.AreEqual(0, Volatile.Read(ref starts));
        });
    }

    [TestMethod]
    public async Task ActivityCheckpointPagesPreserveScopeAndFilterUnexpectedFields()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              $response = @{id=$r.id;success=$true;result=@{}}
              switch ($r.operation) {
                'get_observer_status' { $response.result = @{connected=$true} }
                'get_encounter' {
                  $response.result = @{mapId='map-fixture';campaignId='campaign-fixture';activityCursor='checkpoint';entries=@()}
                }
                'get_recent_activity' {
                  $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","nextCursor":"tip","gap":false,"gapReason":"none","hasMore":false,"events":[],"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                  if ($r.parameters.mapId -eq 'wrong') {
                    $response.result.private = 'fixture-private-diagnostic'
                  } elseif ($r.parameters.mapId -eq 'map-fixture' -and $r.parameters.after -eq 'checkpoint' -and $r.parameters.limit -eq 1) {
                    $response.result.nextCursor = 'page-one'
                    $response.result.hasMore = $true
                    $response.result.events = @('{"sequence":1,"observedAt":"2026-12-21T00:00:00.123456789Z","type":"token_moved","tokenId":"token-a","name":"Goblin","x":1,"y":2,"fromX":3,"fromY":4,"propertyComparison":"changed","changedProperties":["HP"],"propertyChanges":[{"name":"HP","previous":{"state":"value","value":"fixture-private-diagnostic"},"current":{"state":"null"}}],"properties":{"secret":"fixture-private-diagnostic"},"command":"fixture-private-diagnostic"}' | ConvertFrom-Json)
                  } elseif ($r.parameters.after -eq 'page-one' -and $r.parameters.limit -eq 25) {
                    $response.result.events = @('{"sequence":2,"observedAt":"2026-12-21T00:00:01Z","type":"initiative_updated","previousRound":0,"previousCurrent":-1,"round":1,"current":0,"tokenId":"token-a","turnChanged":true,"private":"fixture-private-diagnostic"}' | ConvertFrom-Json)
                  } elseif ($r.parameters.after -eq 'foreign') {
                    $response.result.gap = $true
                    $response.result.gapReason = 'cursor_reset'
                  } elseif ($r.parameters.after -eq 'invalid-empty') {
                    $response.result.hasMore = $true
                  } elseif ($null -eq $r.parameters.after -and $r.parameters.limit -eq 25) {
                    $response.result.gap = $true
                    $response.result.gapReason = 'initial_truncated'
                  } else { exit 1 }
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
            var encounter = Success(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
            var args = MapArgument("map-fixture");
            args["after"] = encounter.GetProperty("activityCursor").GetString();
            args["limit"] = 1;
            var first = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.IsTrue(first.GetProperty("hasMore").GetBoolean());
            Assert.AreEqual(3, first.GetProperty("events")[0].GetProperty("fromX").GetInt32());
            Assert.AreEqual("changed", first.GetProperty("events")[0].GetProperty("propertyComparison").GetString());
            Assert.AreEqual("HP", first.GetProperty("events")[0].GetProperty("changedProperties")[0].GetString());
            Assert.IsFalse(first.GetProperty("events")[0].TryGetProperty("propertyChanges", out _));
            Assert.AreEqual("2026-12-21T00:00:00.123456789Z", first.GetProperty("events")[0].GetProperty("observedAt").GetString());
            var repeated = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.AreEqual(first.GetRawText(), repeated.GetRawText());
            args["after"] = first.GetProperty("nextCursor").GetString();
            args.Remove("limit");
            var next = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.IsFalse(next.GetProperty("hasMore").GetBoolean());
            Assert.AreEqual(-1, next.GetProperty("events")[0].GetProperty("previousCurrent").GetInt32());
            Assert.IsFalse(next.GetProperty("events")[0].TryGetProperty("name", out _));
            Assert.IsFalse(next.GetProperty("events")[0].TryGetProperty("previousTokenId", out _));
            args["after"] = "foreign";
            var reset = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.AreEqual("cursor_reset", reset.GetProperty("gapReason").GetString());
            Assert.AreEqual(0, reset.GetProperty("events").GetArrayLength());
            Assert.IsFalse(reset.GetProperty("hasMore").GetBoolean());
            args["after"] = "invalid-empty";
            Error(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            var latest = Success(await client.CallToolAsync("get_recent_activity", MapArgument("map-fixture"), cancellationToken: token));
            Assert.AreEqual("initial_truncated", latest.GetProperty("gapReason").GetString());
            Error(await client.CallToolAsync("get_recent_activity", MapArgument("wrong"), cancellationToken: token));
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
    public async Task CreatureInspectionUsesExplicitIdsAndReturnsOnlyRequestedReadOnlyDetail()
    {
        var operations = new ConcurrentQueue<string>();
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              [Console]::WriteLine((@{event='observed';data=@{operation=$r.operation};version=1} | ConvertTo-Json -Compress))
              $response = @{id=$r.id;success=$true;result=@{}}
              switch ($r.operation) {
                'get_observer_status' {
                  $response.result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"campaign-fixture","name":"Campaign","mapCount":1,"landingMapId":"other-map"}}' | ConvertFrom-Json
                }
                'list_tokens' {
                  if ($r.parameters.mapId -ceq 'map-fixture') {
                    $response.result = @(@{id='token-a';name='Same Name';x=15;y=-10;visible=$false;layer='GM';tokenType='PC';private='fixture-private-diagnostic'}, @{id='token-b';name='Same Name';x=50;y=60;visible=$true;layer='TOKEN';tokenType='NPC'}, @{id='token-c';name='Same Name';x=0;y=0;visible=$true;layer='TOKEN';tokenType='fixture-private-diagnostic'}, @{id='token-d';name='Same Name';x=0;y=0;visible=$true;layer='TOKEN';tokenType=$null}, @{id='token-e';name='Same Name';x=0;y=0;visible=$true;layer='TOKEN'})
                  } elseif ($r.parameters.mapId -ceq 'empty-map') {
                    $response.result = @()
                  } else {
                    $response = @{id=$r.id;success=$false;error=@{code='invalid_request';message='fixture-private-diagnostic'}}
                  }
                }
                'get_token_details' {
                  if ($r.parameters.mapId -cne 'map-fixture' -or $r.parameters.tokenId -cnotin @('token-a','token-b','token-c','token-d','token-e','wrong-return')) {
                    $response = @{id=$r.id;success=$false;error=@{code='invalid_request';message='fixture-private-diagnostic'}}
                  } else {
                    if ($null -eq $r.parameters.properties -or ($r.parameters.properties.Count -ne 0 -and (($r.parameters.properties -join ',') -cne 'HP,Missing'))) { exit 1 }
                    $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","tokenId":"token-a","name":"Same Name","x":15,"y":-10,"visible":false,"layer":"GM","propertyNames":["HP","Note"],"properties":{},"missingProperties":[],"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                    if ($r.parameters.tokenId -cne 'wrong-return') { $response.result.tokenId = $r.parameters.tokenId }
                    switch -CaseSensitive ($r.parameters.tokenId) {
                      'token-a' { $response.result | Add-Member -NotePropertyName tokenType -NotePropertyValue 'PC' }
                      'token-b' { $response.result | Add-Member -NotePropertyName tokenType -NotePropertyValue 'NPC' }
                      'token-c' { $response.result | Add-Member -NotePropertyName tokenType -NotePropertyValue 'fixture-private-diagnostic' }
                      'token-d' { $response.result | Add-Member -NotePropertyName tokenType -NotePropertyValue $null }
                    }
                    if ($r.parameters.properties.Count -gt 0) {
                      $response.result.properties = @{HP='[1+2]';Note='fixture-private-diagnostic'}
                      $response.result.missingProperties = @('Missing')
                    }
                    if ($r.parameters.tokenId -ceq 'wrong-return') {
                      $response.result.properties.HP = 'fixture-private-diagnostic'
                    }
                  }
                }
                'list_token_macros' {
                  if ($r.parameters.mapId -cne 'map-fixture' -or $r.parameters.tokenId -cne 'token-a') { exit 1 }
                  $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","tokenId":"token-a","macros":[{"index":-1,"id":"","label":"Attack","group":"Actions","autoExecute":true,"applyToTokens":true,"command":"fixture-private-diagnostic"},{"index":2,"id":"button-b","label":"Attack","group":"Actions","autoExecute":false,"applyToTokens":false,"private":"fixture-private-diagnostic"}]}' | ConvertFrom-Json
                }
                'inspect_token_macro' {
                  if ($r.parameters.mapId -cne 'map-fixture' -or $r.parameters.tokenId -cne 'token-a' -or ($r.parameters.index -ne -1 -and $r.parameters.index -ne 1) -or $null -eq $r.parameters.id -or $r.parameters.id -cne '' -or $r.parameters.includeSource -isnot [bool]) {
                    $response = @{id=$r.id;success=$false;error=@{code='invalid_request';message='fixture-private-diagnostic'}}
                  } else {
                    $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","tokenId":"token-a","identity":{"index":-1,"id":"","label":"Attack","group":"Actions","autoExecute":true,"applyToTokens":true,"private":"fixture-private-diagnostic"},"sourceHints":{"callNames":["macro"],"mentionsMacroArgs":true,"dependenciesResolved":false,"private":"fixture-private-diagnostic"},"advertisedLibraries":[{"namespace":"fixture.library","version":"1.0","private":"fixture-private-diagnostic"}],"definition":{"command":"[macro.args]"},"private":"fixture-private-diagnostic"}' | ConvertFrom-Json
                    if (-not $r.parameters.includeSource -or $r.parameters.index -eq 1) {
                      $response.result.definition.command = 'fixture-private-diagnostic'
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
        }), async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            var listing = Success(await client.CallToolAsync("list_tokens", MapArgument("map-fixture"), cancellationToken: token));
            Assert.AreEqual("map-fixture", listing.GetProperty("mapId").GetString());
            var tokens = listing.GetProperty("tokens");
            Assert.AreEqual(5, tokens.GetArrayLength());
            Assert.AreEqual("token-a", tokens[0].GetProperty("id").GetString());
            Assert.AreEqual("token-b", tokens[1].GetProperty("id").GetString());
            Assert.IsFalse(tokens[0].GetProperty("visible").GetBoolean());
            Assert.AreEqual(-10, tokens[0].GetProperty("y").GetInt32());
            Assert.AreEqual("PC", tokens[0].GetProperty("tokenType").GetString());
            Assert.AreEqual("NPC", tokens[1].GetProperty("tokenType").GetString());
            for (int index = 2; index < tokens.GetArrayLength(); index++)
                Assert.AreEqual(JsonValueKind.Null, tokens[index].GetProperty("tokenType").ValueKind);
            var empty = Success(await client.CallToolAsync("list_tokens", MapArgument("empty-map"), cancellationToken: token));
            Assert.AreEqual(0, empty.GetProperty("tokens").GetArrayLength());
            Error(await client.CallToolAsync("list_tokens", MapArgument("missing-map"), cancellationToken: token));

            var brief = Success(await client.CallToolAsync("get_token", TokenArguments(), cancellationToken: token));
            Assert.AreEqual("token-a", brief.GetProperty("tokenId").GetString());
            Assert.AreEqual(0, brief.GetProperty("properties").EnumerateObject().Count());
            Assert.AreEqual(2, brief.GetProperty("propertyNames").GetArrayLength());
            Assert.AreEqual("PC", brief.GetProperty("tokenType").GetString());
            var npc = Success(await client.CallToolAsync("get_token", TokenArguments(tokenId: "token-b"), cancellationToken: token));
            Assert.AreEqual("NPC", npc.GetProperty("tokenType").GetString());
            foreach (string unknownId in new[] { "token-c", "token-d", "token-e" })
            {
                var unknown = Success(await client.CallToolAsync("get_token", TokenArguments(tokenId: unknownId), cancellationToken: token));
                Assert.AreEqual(JsonValueKind.Null, unknown.GetProperty("tokenType").ValueKind);
            }

            var requested = TokenArguments();
            requested["properties"] = new[] { "HP", "Missing" };
            var details = Success(await client.CallToolAsync("get_token", requested, cancellationToken: token));
            Assert.AreEqual("campaign-fixture", details.GetProperty("campaignId").GetString());
            Assert.AreEqual("map-fixture", details.GetProperty("mapId").GetString());
            Assert.AreEqual("token-a", details.GetProperty("tokenId").GetString());
            Assert.AreEqual("[1+2]", details.GetProperty("properties").GetProperty("HP").GetString());
            Assert.AreEqual(1, details.GetProperty("properties").EnumerateObject().Count());
            Assert.AreEqual("Missing", details.GetProperty("missingProperties")[0].GetString());
            Error(await client.CallToolAsync("get_token", TokenArguments(tokenId: "Same Name"), cancellationToken: token));
            requested["tokenId"] = "wrong-return";
            Error(await client.CallToolAsync("get_token", requested, cancellationToken: token));

            var macros = Success(await client.CallToolAsync("list_token_macros", TokenArguments(), cancellationToken: token)).GetProperty("macros");
            Assert.AreEqual(2, macros.GetArrayLength());
            Assert.AreEqual(-1, macros[0].GetProperty("index").GetInt32());
            Assert.AreEqual("", macros[0].GetProperty("id").GetString());
            Assert.AreEqual("button-b", macros[1].GetProperty("id").GetString());
            Assert.IsTrue(macros[0].GetProperty("autoExecute").GetBoolean());
            Assert.IsFalse(macros[0].TryGetProperty("command", out _));

            var inspection = Success(await client.CallToolAsync("inspect_token_macro", MacroArguments(), cancellationToken: token));
            Assert.IsFalse(inspection.TryGetProperty("definition", out _));
            Assert.AreEqual(-1, inspection.GetProperty("identity").GetProperty("index").GetInt32());
            Assert.IsTrue(inspection.GetProperty("sourceHints").GetProperty("mentionsMacroArgs").GetBoolean());
            Assert.IsFalse(inspection.GetProperty("sourceHints").GetProperty("dependenciesResolved").GetBoolean());
            Assert.AreEqual("fixture.library", inspection.GetProperty("advertisedLibraries")[0].GetProperty("namespace").GetString());

            var withSource = MacroArguments();
            withSource["includeSource"] = true;
            inspection = Success(await client.CallToolAsync("inspect_token_macro", withSource, cancellationToken: token));
            Assert.AreEqual("[macro.args]", inspection.GetProperty("definition").GetProperty("command").GetString());
            withSource["index"] = 1;
            Error(await client.CallToolAsync("inspect_token_macro", withSource, cancellationToken: token));

            var stale = MacroArguments();
            stale["id"] = "button-b";
            Error(await client.CallToolAsync("inspect_token_macro", stale, cancellationToken: token));
        });
        CollectionAssert.AreEqual(new[] { "get_observer_status", "list_tokens", "list_tokens", "list_tokens",
            "get_token_details", "get_token_details", "get_token_details", "get_token_details", "get_token_details",
            "get_token_details", "get_token_details", "get_token_details", "list_token_macros",
            "inspect_token_macro", "inspect_token_macro", "inspect_token_macro", "inspect_token_macro", "shutdown" }, operations.ToArray());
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
            Error(await client.CallToolAsync("get_recent_activity", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_chat", cancellationToken: token));
            Error(await client.CallToolAsync("list_tokens", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("get_token", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("list_token_macros", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("inspect_token_macro", MacroArguments(), cancellationToken: token));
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
            Error(await client.CallToolAsync("get_recent_activity", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_chat", cancellationToken: token));
            Error(await client.CallToolAsync("list_tokens", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("get_token", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("list_token_macros", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("inspect_token_macro", MacroArguments(), cancellationToken: token));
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
            status = await AwaitConnectionStateAsync(client, "Disconnected", token);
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
            var status = await AwaitConnectionStateAsync(client, "Disconnected", token);
            Assert.IsFalse(status.GetProperty("connected").GetBoolean());
            Assert.AreEqual("Disconnected", status.GetProperty("state").GetString());
            Assert.AreEqual(JsonValueKind.Null, status.GetProperty("campaign").ValueKind);
            Error(await client.CallToolAsync("get_encounter", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_activity", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_chat", cancellationToken: token));
            Error(await client.CallToolAsync("list_tokens", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("get_token", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("list_token_macros", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("inspect_token_macro", MacroArguments(), cancellationToken: token));
            Assert.AreEqual(1, Volatile.Read(ref starts));
            Success(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
            await AwaitConnectedAsync(client, token);
            Assert.AreEqual(2, Volatile.Read(ref starts));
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
            Error(await client.CallToolAsync("get_recent_activity", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_recent_chat", cancellationToken: token));
            Error(await client.CallToolAsync("list_tokens", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_map_geometry", MapArgument("map-fixture"), cancellationToken: token));
            Error(await client.CallToolAsync("get_token_footprint", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("get_token", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("list_token_macros", TokenArguments(), cancellationToken: token));
            Error(await client.CallToolAsync("inspect_token_macro", MacroArguments(), cancellationToken: token));
        });
    }
}
