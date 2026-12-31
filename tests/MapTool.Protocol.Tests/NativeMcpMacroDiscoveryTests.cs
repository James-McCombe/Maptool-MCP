// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    private static readonly string[] NativeDiscoveryToolNames =
        ["list_macros", "inspect_macro", "list_functions", "inspect_function"];

    [TestMethod]
    public async Task MacroDiscoveryToolsValidateArguments()
    {
        int starts = 0;
        await RunSessionAsync(() => { starts++; throw new InvalidOperationException(); }, async (client, token) =>
        {
            var tools = await client.ListToolsAsync(cancellationToken: token);
            foreach (var name in NativeDiscoveryToolNames)
                Assert.IsTrue(tools.Any(tool => tool.Name == name));
            var result = await client.CallToolAsync("list_macros", new Dictionary<string, object?>
                { ["scope"] = "gm", ["namespace"] = "wrong" }, cancellationToken: token);
            Error(result);
            Assert.AreEqual("invalid_arguments", result.StructuredContent!.Value.GetProperty("code").GetString());
            Assert.AreEqual(0, starts);
        });
    }

    [TestMethod]
    public async Task MacroDiscoveryRejectsMismatchedNativeIdentity()
    {
        NativeAdapterProcess? adapter = null;
        await RunSessionAsync(() => adapter = new NativeAdapterProcess(Fixture("""
            '{"event":"ready"}'
            while ($line = [Console]::ReadLine()) {
              $request = $line | ConvertFrom-Json
              if ($request.operation -eq 'shutdown') {
                '{"event":"disconnected","data":{"transportAlive":false}}'
                @{id=$request.id;success=$true;result=@{accepted=$true}} | ConvertTo-Json -Compress
                break
              }
              @{id=$request.id;success=$true;result=@{kind='javascript';name='wrong'}} | ConvertTo-Json -Compress
            }
            """)), async (client, token) =>
        {
            _ = await client.CallToolAsync("connect_maptool", cancellationToken: token);
            await adapter!.Ready.WaitAsync(token);
            var result = await client.CallToolAsync("inspect_function", new Dictionary<string, object?>
                { ["kind"] = "javascript", ["name"] = "requested" }, cancellationToken: token);
            Error(result);
            Assert.AreEqual("invalid_native_response", result.StructuredContent!.Value.GetProperty("code").GetString());
        });
    }

    [TestMethod]
    public async Task MacroDiscoveryOverMcpWithReviewedHeadlessFixture()
    {
        var path = Environment.GetEnvironmentVariable("MAPTOOL_MCP_DISCOVERY_FIXTURE");
        if (string.IsNullOrEmpty(path))
        {
            Assert.Inconclusive("Supply the guarded Headless discovery fixture launch descriptor.");
            return;
        }
        var launch = JsonSerializer.Deserialize<JsonElement>(File.ReadAllText(path));
        string Value(string key) => launch.GetProperty(key).GetString()!;
        Assert.IsTrue(NativeHeadlessArtifact.TryResolve(Value("root"), Value("artifact"), Value("app"), out var classpath));
        NativeAdapterProcess? adapter = null;
        await RunSessionAsync(() =>
        {
            var start = new ProcessStartInfo(Value("java")) { WorkingDirectory = Value("stage") };
            start.Environment.Clear();
            foreach (var field in launch.GetProperty("environment").EnumerateObject())
                start.Environment[field.Name] = field.Value.GetString();
            foreach (var argument in launch.GetProperty("arguments").EnumerateArray())
            {
                var value = argument.GetString()!;
                start.ArgumentList.Add(value == "@verified-classpath@" ?
                    classpath + Path.PathSeparator + Value("support") : value);
            }
            return adapter = new NativeAdapterProcess(start);
        }, async (client, token) =>
        {
            async Task<JsonElement> Read(string name, Dictionary<string, object?> query) =>
                Success(await client.CallToolAsync(name, query, cancellationToken: token));
            _ = await client.CallToolAsync("connect_maptool", cancellationToken: token);
            await adapter!.Ready.WaitAsync(token);
            var gm = (await Read("list_macros", new() { ["scope"] = "gm" })).GetProperty("macros");
            Assert.AreEqual(50, gm.GetArrayLength());
            var inspected = await Read("inspect_macro", new()
                { ["category"] = "gm", ["index"] = gm[0].GetProperty("index"), ["id"] = gm[0].GetProperty("id") });
            Assert.AreEqual(JsonValueKind.String, inspected.GetProperty("definition").GetProperty("command").ValueKind);
            var addOns = (await Read("list_macros", new() { ["scope"] = "addon", ["namespace"] = "ca.pz2e" }))
                .GetProperty("macros");
            Assert.AreEqual(57, addOns.GetArrayLength());
            var credits = addOns.EnumerateArray().Single(item => item.GetProperty("name").GetString() == "Credits");
            var identity = new[] { "category", "namespace", "version", "assetKey", "name" }
                .ToDictionary(key => key, key => (object?)credits.GetProperty(key));
            var definition = (await Read("inspect_macro", identity)).GetProperty("definition").GetProperty("macro").GetString();
            Assert.AreEqual("E963141C5DA492C165C8FD117F137EBD051A91DD05DA55EEB7F2DBC9877FA65A",
                Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(definition!))));
            var functions = (await Read("list_functions", new() { ["kind"] = "javascript" })).GetProperty("functions");
            Assert.AreEqual(134, functions.EnumerateArray().Count(item => item.GetProperty("name").GetString() is { } name &&
                (name.StartsWith("js.ca.pz2e.", StringComparison.Ordinal) || name == "js.mt.rest_call")));
            var function = functions.EnumerateArray().Single(item => item.GetProperty("name").GetString() == "js.ca.pz2e.build_credits");
            Assert.IsTrue(JsonElement.DeepEquals(function, await Read("inspect_function", new()
                { ["kind"] = "javascript", ["name"] = "js.ca.pz2e.build_credits" })));
            var missing = await client.CallToolAsync("inspect_function", new Dictionary<string, object?>
                { ["kind"] = "javascript", ["name"] = "missing.fixture.function" }, cancellationToken: token);
            Error(missing);
            Assert.AreEqual("native_request_rejected", missing.StructuredContent!.Value.GetProperty("code").GetString());
            var empty = await Read("list_macros", new() { ["scope"] = "addon", ["namespace"] = "absent.fixture" });
            Assert.AreEqual(0, empty.GetProperty("macros").GetArrayLength());
            _ = await client.CallToolAsync("disconnect_maptool", cancellationToken: token);
            Assert.IsTrue(adapter.CleanupVerified);
            Assert.AreEqual("graceful_shutdown", adapter.CleanupOutcome);
        }, readinessTimeout: TimeSpan.FromSeconds(75), sessionTimeout: TimeSpan.FromSeconds(100));
    }
}
