// SPDX-License-Identifier: AGPL-3.0-or-later
using System.IO.Pipelines;
using MapTool.ConsoleApp;
using ModelContextProtocol;
using ModelContextProtocol.Client;
using ModelContextProtocol.Protocol;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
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
            Assert.HasCount(18, tools);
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
            Assert.IsTrue(tools.Where(tool => tool.Name is not ("advance_initiative" or "move_token"))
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
