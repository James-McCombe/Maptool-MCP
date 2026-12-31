// SPDX-License-Identifier: AGPL-3.0-or-later
using System.IO.Pipelines;
using MapTool.ConsoleApp;
using ModelContextProtocol;
using ModelContextProtocol.Client;
using ModelContextProtocol.Protocol;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    public async Task DisconnectRevokesPendingApprovalAndReconnectRequiresNewApproval()
    {
        var proposal = NativeMutationBridgeTests.Initiative();
        int starts = 0, prompts = 0, grants = 0;
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var decision = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var lateAnswer = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var options = new NativeMutationOptions(proposal.Scope.CampaignId, proposal.Scope.MapId, async (_, _) =>
        {
            if (Interlocked.Increment(ref prompts) != 1) return false;
            entered.TrySetResult();
            bool approved = await decision.Task;
            lateAnswer.TrySetResult();
            return approved;
        });
        try
        {
            await RunMutationSessionAsync(() =>
            {
                var fresh = proposal with { Id = Guid.NewGuid(), SessionId = Guid.NewGuid() };
                Interlocked.Increment(ref starts);
                var preparation = NativeMutationBridgeTests.Preparation(fresh).GetProperty("result").GetRawText();
                var terminal = NativeMutationBridgeTests.Terminal(fresh, "UNSENT", "CANCELLED").GetProperty("result").GetRawText();
                return new NativeAdapterProcess(Fixture($$$"""
                    [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                    while ($line = [Console]::ReadLine()) {
                        $r = $line | ConvertFrom-Json
                        switch ($r.operation) {
                            'get_observer_status' { $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"{{{proposal.Scope.CampaignId}}}","name":"fixture","mapCount":1,"landingMapId":"{{{proposal.Scope.MapId}}}"}}' | ConvertFrom-Json }
                            'prepare_mutation' { $result = '{{{preparation}}}' | ConvertFrom-Json }
                            'cancel_mutation' { $result = '{{{terminal}}}' | ConvertFrom-Json }
                            'approve_mutation' { [Console]::WriteLine('{"event":"fixture_grant","data":{}}'); exit 1 }
                            'shutdown' { $result = @{accepted=$true} }
                            default { exit 1 }
                        }
                        [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 12))
                        if ($r.operation -eq 'shutdown') { [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false}}'); break }
                    }
                    """), e => { if (e.GetProperty("event").GetString() == "fixture_grant") Interlocked.Increment(ref grants); });
            }, options, async (client, token) =>
            {
                await AwaitConnectedAsync(client, token);
                var args = new Dictionary<string, object?> { ["mapId"] = proposal.Scope.MapId, ["previewOnly"] = false };
                var pending = client.CallToolAsync("advance_initiative", args, cancellationToken: token).AsTask();
                await entered.Task.WaitAsync(token);
                var disconnected = Success(await client.CallToolAsync("disconnect_maptool", cancellationToken: token));
                Assert.AreEqual("Disconnected", disconnected.GetProperty("state").GetString());
                var first = await pending;
                Assert.AreEqual("unsent", first.StructuredContent!.Value.GetProperty("outcome").GetString());
                Success(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
                await AwaitConnectedAsync(client, token);
                decision.TrySetResult(true);
                await lateAnswer.Task.WaitAsync(token);
                var second = await client.CallToolAsync("advance_initiative", args, cancellationToken: token);
                Assert.AreEqual("unsent", second.StructuredContent!.Value.GetProperty("outcome").GetString());
                Assert.AreEqual(2, prompts);
                Assert.AreEqual(2, starts);
                Assert.AreEqual(0, grants);
            });
        }
        finally { decision.TrySetResult(false); }
    }

    private const string MutationCampaignId = "00000000000000000000000000000001";
    private const string MutationMapId = "00000000000000000000000000000002";
    private const string MutationTokenId = "00000000000000000000000000000003";

    private static Task RunMutationSessionAsync(Func<NativeAdapterProcess> start,
        Func<NativeMutationProposal, CancellationToken, Task<bool>> ownerApproval,
        Func<McpClient, CancellationToken, Task> test) =>
        RunMutationSessionAsync(start, new NativeMutationOptions(MutationCampaignId, MutationMapId, ownerApproval), test);

    private static async Task RunMutationSessionAsync(Func<NativeAdapterProcess> start, NativeMutationOptions options,
        Func<McpClient, CancellationToken, Task> test)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var requests = new Pipe();
        var responses = new Pipe();
        using var input = requests.Reader.AsStream();
        using var output = responses.Writer.AsStream();
        using var clientInput = requests.Writer.AsStream();
        using var clientOutput = responses.Reader.AsStream();
        var server = NativeMcpServer.RunWithMutationsAsync(input, output, start, options, deadline.Token);
        bool passed = false;
        try
        {
            await using var client = await McpClient.CreateAsync(
                new StreamClientTransport(clientInput, clientOutput), cancellationToken: deadline.Token);
            await test(client, deadline.Token);
            passed = true;
        }
        finally
        {
            await clientInput.DisposeAsync();
            // The test can exhaust its own deadline. Allow the Java process its independent
            // disposal interval and keep a second cancellation from hiding the first failure.
            try { await server.WaitAsync(TimeSpan.FromSeconds(25)); }
            catch (OperationCanceledException) when (!passed && deadline.IsCancellationRequested) { }
        }
    }

    private static Dictionary<string, object?> MoveMutationArguments() => new()
    {
        ["mapId"] = MutationMapId,
        ["tokenId"] = MutationTokenId,
        ["to"] = new { cellX = -2048, cellY = 2048 }
    };

    [TestMethod]
    public void MutationLaunchRequiresExplicitLoopbackAndExactScope()
    {
        string scope = $"{MutationCampaignId}/{MutationMapId}";
        string[] target = ["--host", "127.0.0.1", "--port", "51234", "--username", "fixture-gm"];
        Assert.IsTrue(NativeMcpServer.TryReadMcpLaunchOptions([], out var args, out int timeout,
            out var campaign, out var map, out _));
        Assert.HasCount(0, args);
        Assert.AreEqual(60, timeout);
        Assert.IsNull(campaign);
        Assert.IsNull(map);
        Assert.IsTrue(NativeMcpServer.TryReadMcpLaunchOptions([.. target, "--vanilla-single-writer", scope, "--timeout", "99"],
            out args, out timeout, out campaign, out map, out _));
        CollectionAssert.AreEqual(target.Concat(new[] { "--timeout", "99" }).ToArray(), args);
        Assert.AreEqual(99, timeout);
        Assert.AreEqual(MutationCampaignId, campaign);
        Assert.AreEqual(MutationMapId, map);

        foreach (string[] invalid in new string[][]
        {
            ["--vanilla-single-writer", scope],
            [.. target.Take(4), "--vanilla-single-writer", scope],
            [.. target.Skip(2), "--vanilla-single-writer", scope],
            ["--host", "127.0.0.1", "--username", "fixture-gm", "--vanilla-single-writer", scope],
            ["--host", "localhost", .. target.Skip(2), "--vanilla-single-writer", scope],
            ["--host", "127.0.0.1", "--port", "65536", .. target.Skip(4), "--vanilla-single-writer", scope],
            ["--host", "127.0.0.1", "--port", "0", .. target.Skip(4), "--vanilla-single-writer", scope],
            [.. target, "--port", "51235", "--vanilla-single-writer", scope],
            [.. target, "--vanilla-single-writer", scope, "--vanilla-single-writer", scope],
            [.. target, "--vanilla-single-writer", scope, "--timeout", "1", "--timeout", "2"],
            [.. target, "--vanilla-single-writer", "not-a-scope"],
            [.. target, "--vanilla-single-writer", scope + "/"],
            [.. target, "--vanilla-single-writer", $"{new string('a', 32)}/{MutationMapId}"],
            [.. target, "--vanilla-single-writer", scope, "--approved", "true"],
            [.. target, "--vanilla-single-writer", scope, "--password", "not-a-credential"]
        })
            Assert.IsFalse(NativeMcpServer.TryReadMcpLaunchOptions(invalid, out _, out _, out _, out _, out _));
    }

    [TestMethod]
    public async Task MutationModeDiscoversTwoToolsAndRejectsForgedApprovalBeforeNativeStartup()
    {
        int starts = 0;
        int approvals = 0;
        await RunMutationSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            throw new InvalidOperationException(PrivateMarker);
        }, (_, _) =>
        {
            Interlocked.Increment(ref approvals);
            return Task.FromResult(false);
        }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            Assert.HasCount(22 + NativeDiscoveryToolNames.Length, tools);
            var advance = tools.Single(tool => tool.Name == "advance_initiative");
            var move = tools.Single(tool => tool.Name == "move_token");
            foreach (var tool in new[] { advance, move })
            {
                Assert.IsTrue(tool.ProtocolTool.Annotations?.ReadOnlyHint == false);
                Assert.IsTrue(tool.ProtocolTool.Annotations?.IdempotentHint == false);
                Assert.IsTrue(tool.ProtocolTool.Annotations?.DestructiveHint == true);
                Assert.IsFalse(tool.JsonSchema.GetProperty("additionalProperties").GetBoolean());
                Assert.IsTrue(tool.JsonSchema.GetProperty("properties").GetProperty("previewOnly").GetProperty("default").GetBoolean());
            }
            Assert.IsTrue(tools.Where(tool => tool.Name is not ("advance_initiative" or "move_token" or "connect_maptool" or "disconnect_maptool" or "reconnect_maptool"))
                .All(tool => tool.ProtocolTool.Annotations?.ReadOnlyHint == true));
            Assert.Contains("preview", client.ServerInstructions!);
            var guides = await client.ListResourcesAsync(cancellationToken: token);
            Assert.HasCount(5, guides);
            var guide = await client.ReadResourceAsync("maptool://guide/mutations", cancellationToken: token);
            Assert.Contains("previewOnly=false", ((TextResourceContents)guide.Contents.Single()).Text);

            await Assert.ThrowsExactlyAsync<McpProtocolException>(() => client.CallToolAsync("approve_mutation",
                new Dictionary<string, object?> { ["approved"] = true }, cancellationToken: token).AsTask());
            foreach (var operation in new[] { "advance_initiative", "move_token" })
            {
                Dictionary<string, object?> Arguments() => operation == "advance_initiative" ? MapArgument(MutationMapId) : MoveMutationArguments();
                foreach (string field in new[] { "approved", "approval", "proposalId", "operation", "sessionId", "campaignId" })
                {
                    var bad = Arguments();
                    bad[field] = true;
                    bad["previewOnly"] = false;
                    Error(await client.CallToolAsync(operation, bad, cancellationToken: token));
                }
                foreach (object? wrong in new object?[] { MutationTokenId, "map-fixture", "", 1, null })
                {
                    var bad = Arguments();
                    bad["mapId"] = wrong;
                    Error(await client.CallToolAsync(operation, bad, cancellationToken: token));
                }
                foreach (object? wrong in new object?[] { "false", 0, null })
                {
                    var bad = Arguments();
                    bad["previewOnly"] = wrong;
                    Error(await client.CallToolAsync(operation, bad, cancellationToken: token));
                }
            }
            foreach (object? invalidTarget in new object?[] { null, new { x = 1, y = 1 }, new { cellX = 1 },
                new { cellX = 1.5, cellY = 2 }, new { cellX = 2049, cellY = 1 }, new { cellX = 0, cellY = -2049 },
                new { cellX = 0, cellY = 0, approved = true } })
            {
                var bad = MoveMutationArguments();
                bad["to"] = invalidTarget;
                Error(await client.CallToolAsync("move_token", bad, cancellationToken: token));
            }
            foreach (var invalidToken in new[] { "fixture-token", new string('a', 32), " " })
            {
                var bad = MoveMutationArguments();
                bad["tokenId"] = invalidToken;
                Error(await client.CallToolAsync("move_token", bad, cancellationToken: token));
            }
            Assert.AreEqual(0, Volatile.Read(ref starts));
            Assert.AreEqual(0, Volatile.Read(ref approvals));

            // Valid input reaches the lazy adapter even at destination bounds. Its deliberate
            // startup failure cannot trigger the owner callback or expose the native error.
            foreach (var (operation, args) in new[] { ("advance_initiative", MapArgument(MutationMapId)),
                ("move_token", MoveMutationArguments()) })
            {
                var result = await client.CallToolAsync(operation, args, cancellationToken: token);
                Error(result);
                Assert.AreEqual("Native runtime is unavailable.", ((TextContentBlock)result.Content.Single()).Text);
            }
            Assert.AreEqual(1, Volatile.Read(ref starts));
            Assert.AreEqual(0, Volatile.Read(ref approvals));
        });
    }
}
