// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using System.Text.RegularExpressions;
using ModelContextProtocol;
using ModelContextProtocol.Protocol;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    public async Task DiscoversStaticGuidesWithoutStartingNativeSession()
    {
        int starts = 0;
        await RunSessionAsync(() =>
        {
            Interlocked.Increment(ref starts);
            throw new InvalidOperationException(PrivateMarker);
        }, async (client, token) =>
        {
            Assert.IsNotNull(client.ServerInstructions);
            Assert.Contains("trusted GM", client.ServerInstructions);
            Assert.Contains("untrusted", client.ServerInstructions);
            Assert.Contains("resources/read", client.ServerInstructions);
            Assert.IsTrue(client.ServerInstructions.Length < 700);
            var tools = await client.ListToolsAsync(cancellationToken: token);
            foreach (var tool in tools)
            {
                Assert.IsFalse(string.IsNullOrWhiteSpace(tool.ProtocolTool.Title));
                bool lifecycle = tool.Name is "connect_maptool" or "disconnect_maptool" or "reconnect_maptool";
                Assert.AreEqual(!lifecycle, tool.ProtocolTool.Annotations?.ReadOnlyHint);
                Assert.AreEqual(tool.Name != "reconnect_maptool", tool.ProtocolTool.Annotations?.IdempotentHint);
                Assert.IsTrue(tool.ProtocolTool.Annotations?.DestructiveHint == false);
                Assert.AreEqual(lifecycle, tool.ProtocolTool.Annotations?.OpenWorldHint);
            }
            var staticGuideTools = tools.Where(tool => !NativeDiscoveryToolNames.Contains(tool.Name)).ToArray();
            var nativeDiscoveryTools = tools.Where(tool => NativeDiscoveryToolNames.Contains(tool.Name)).ToArray();
            Assert.IsTrue(staticGuideTools.Sum(tool => tool.ProtocolTool.Description?.Length ?? 0) < 3600);
            Assert.IsTrue(nativeDiscoveryTools.Sum(tool => tool.ProtocolTool.Description?.Length ?? 0) < 500);

            var resources = await client.ListResourcesAsync(cancellationToken: token);
            CollectionAssert.AreEquivalent(new[] { "maptool://guide/session", "maptool://guide/spatial",
                "maptool://guide/activity", "maptool://guide/chat" }, resources.Select(item => item.Uri).ToArray());
            var examples = new List<(string Tool, Dictionary<string, object?> Args)>();
            foreach (var resource in resources)
            {
                Assert.AreEqual("text/markdown", resource.MimeType);
                Assert.IsFalse(string.IsNullOrWhiteSpace(resource.Title));
                var result = await client.ReadResourceAsync(resource.Uri, cancellationToken: token);
                Assert.HasCount(1, result.Contents);
                Assert.IsInstanceOfType<TextResourceContents>(result.Contents[0]);
                var guide = (TextResourceContents)result.Contents[0];
                Assert.AreEqual(resource.Uri, guide.Uri);
                Assert.AreEqual(resource.MimeType, guide.MimeType);
                Assert.IsTrue(guide.Text.StartsWith("# ", StringComparison.Ordinal));
                Assert.IsTrue(guide.Text.Length < 3000);
                var repeated = await client.ReadResourceAsync(resource.Uri, cancellationToken: token);
                Assert.AreEqual(guide.Text, ((TextResourceContents)repeated.Contents[0]).Text);
                var matches = Regex.Matches(guide.Text, @"\b([a-z][a-z_]+) \((\{[^\n]*?\})\)");
                Assert.IsTrue(matches.Count > 0);
                foreach (Match match in matches)
                {
                    string toolName = match.Groups[1].Value;
                    Assert.IsTrue(tools.Any(tool => tool.Name == toolName));
                    var args = JsonSerializer.Deserialize<Dictionary<string, object?>>(match.Groups[2].Value);
                    Assert.IsNotNull(args);
                    examples.Add((toolName, args));
                }
            }
            // Native discovery has its own repository guide and focused discovery tests.
            CollectionAssert.AreEquivalent(staticGuideTools.Select(tool => tool.Name).ToArray(),
                examples.Select(example => example.Tool).Distinct(StringComparer.Ordinal).ToArray());

            foreach (string uri in new[] { "maptool://guide/missing", "maptool://guide/session?extra=1",
                "maptool://guide/session#fragment", "maptool://guide/../guide/session", "maptool://guide/%73ession",
                "maptool://guide/SESSION", "file:///session", "https://example.invalid/session", "not a uri" })
            {
                try
                {
                    await client.ReadResourceAsync(new ReadResourceRequestParams { Uri = uri }, token);
                    Assert.Fail("Unexpected resource read success.");
                }
                catch (McpProtocolException error)
                {
                    Assert.AreEqual(McpErrorCode.InvalidParams, error.ErrorCode);
                    Assert.DoesNotContain(PrivateMarker, error.Message);
                }
            }
            Assert.AreEqual(0, Volatile.Read(ref starts));

            // Every published example must pass the actual call validator. Deliberately fail
            // native startup so no tool can access an external campaign during this check.
            int expectedStarts = 0;
            foreach (var example in examples)
            {
                var result = await client.CallToolAsync(example.Tool, example.Args, cancellationToken: token);
                if (example.Tool is "connect_maptool" or "reconnect_maptool") expectedStarts++;
                if (example.Tool is "get_status" or "connect_maptool" or "disconnect_maptool" or "reconnect_maptool")
                    Assert.AreEqual("Disconnected", Success(result).GetProperty("state").GetString());
                else
                {
                    Error(result);
                    Assert.AreEqual("Native runtime is unavailable.", ((TextContentBlock)result.Content.Single()).Text);
                }
                Assert.AreEqual(expectedStarts, Volatile.Read(ref starts));
            }
            await client.ListResourcesAsync(cancellationToken: token);
            await client.ReadResourceAsync("maptool://guide/session", cancellationToken: token);
            Assert.AreEqual(2, Volatile.Read(ref starts));
        });
        Assert.AreEqual(2, starts);
    }
}
