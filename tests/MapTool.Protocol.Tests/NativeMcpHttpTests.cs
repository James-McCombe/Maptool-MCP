// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using Microsoft.Extensions.Hosting;
using MapTool.ConsoleApp;
using ModelContextProtocol.Client;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    public async Task HttpOwnerDisconnectAndShutdownCancelPendingCredential()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var ct = deadline.Token;
        using var credential = new NativeHostCredential(null);
        int starts = 0, prompts = 0;
        var started = new[] { new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously),
            new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously) };
        var cancelled = new[] { new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously),
            new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously) };
        var input = new NativeCredentialInput(credential, () => true, async token =>
        {
            int index = Interlocked.Increment(ref prompts) - 1;
            started[index].SetResult();
            try { await Task.Delay(Timeout.InfiniteTimeSpan, token); }
            catch (OperationCanceledException) when (token.IsCancellationRequested)
            {
                cancelled[index].SetResult();
            }
            return "late-fixture-password";
        }, TimeSpan.FromMinutes(1));
        await using (var host = NativeMcpServer.CreateHttpHost(0, Convert.ToHexString(RandomNumberGenerator.GetBytes(32)),
            (_, _) =>
            {
                Interlocked.Increment(ref starts);
                throw new InvalidOperationException("Unexpected adapter launch.");
            }, input))
        {
            await host.App.StartAsync(ct);
            Success(await host.RunOwnerCommandAsync("connect", ct));
            await started[0].Task.WaitAsync(ct);
            var disconnected = Success(await host.RunOwnerCommandAsync("disconnect", ct));
            Assert.AreEqual("Disconnected", disconnected.GetProperty("state").GetString());
            await cancelled[0].Task.WaitAsync(ct);
            Assert.IsNull(credential.Password);

            Success(await host.RunOwnerCommandAsync("connect", ct));
            await started[1].Task.WaitAsync(ct);
            await host.App.StopAsync(ct);
            await cancelled[1].Task.WaitAsync(ct);
        }
        Assert.AreEqual(0, starts);
        Assert.AreEqual(2, prompts);
        Assert.IsNull(credential.Password);
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task HttpTransportRetainsHostConnectionAfterConsumerSessionEnds(bool inherited)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var ct = deadline.Token;
        var bearer = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
        NativeAdapterProcess? adapter = null;
        int starts = 0;
        int prompts = 0;
        const string synthetic = "http-fixture-credential";
        using var credential = new NativeHostCredential(inherited ? synthetic : null);
        var promptStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var password = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var readStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var input = new NativeCredentialInput(credential, () => true, async token =>
        {
            Interlocked.Increment(ref prompts);
            promptStarted.TrySetResult();
            return await password.Task.WaitAsync(token);
        }, TimeSpan.FromSeconds(15));
        await using (var host = NativeMcpServer.CreateHttpHost(0, bearer, (_, retained) =>
        {
            Assert.AreSame(credential, retained);
            Assert.AreEqual(synthetic, retained!.Password);
            Interlocked.Increment(ref starts);
            return adapter = new NativeAdapterProcess(Fixture("""
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                    $r = $line | ConvertFrom-Json
                    if ($r.operation -eq 'get_observer_status') {
                        $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"http-fixture","name":"Fixture","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
                    } elseif ($r.operation -eq 'list_maps') {
                        [Console]::WriteLine('{"event":"fixture_read_started","data":{},"version":1}')
                        continue
                    } elseif ($r.operation -eq 'shutdown') {
                        $result = @{accepted=$true}
                    } else { exit 1 }
                    [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 8))
                    if ($r.operation -eq 'shutdown') {
                        [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false},"version":1}')
                        break
                    }
                }
                """), e =>
                {
                    if (e.GetProperty("event").GetString() == "fixture_read_started") readStarted.TrySetResult();
                });
        }, input))
        {
            var app = host.App;
            await app.StartAsync(ct);
            try
            {
                var endpoint = new Uri(app.Urls.Single() + "/mcp");
                using var noProxy = new HttpClientHandler { UseProxy = false };
                using var local = new HttpClient(noProxy);
                async Task<HttpStatusCode> Send(HttpMethod method, string? token, string? session = null,
                    string? host = null, string? origin = null)
                {
                    using var request = new HttpRequestMessage(method, endpoint);
                    request.Headers.Host = host;
                    if (origin is not null) request.Headers.TryAddWithoutValidation("Origin", origin);
                    if (token is not null) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
                    if (session is not null) request.Headers.Add("Mcp-Session-Id", session);
                    request.Headers.Add("MCP-Protocol-Version", "2025-11-25");
                    using var response = await local.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct);
                    return response.StatusCode;
                }

                Assert.AreEqual(HttpStatusCode.Unauthorized, await Send(HttpMethod.Post, null));
                Assert.AreEqual(HttpStatusCode.Unauthorized, await Send(HttpMethod.Post, "invalid"));
                Assert.AreEqual(HttpStatusCode.Forbidden, await Send(HttpMethod.Post, bearer, host: "example.invalid"));
                Assert.AreEqual(HttpStatusCode.Forbidden, await Send(HttpMethod.Post, bearer, origin: "https://example.invalid"));

                Task<McpClient> Attach() => McpClient.CreateAsync(new HttpClientTransport(new()
                {
                    Endpoint = endpoint,
                    TransportMode = HttpTransportMode.StreamableHttp,
                    AdditionalHeaders = new Dictionary<string, string> { ["Authorization"] = "Bearer " + bearer },
                    EnableStandaloneGetStream = false,
                    OwnsSession = false
                }, local), new McpClientOptions { ProtocolVersion = "2025-11-25" }, cancellationToken: ct);

                await using var client = await Attach();
                var session = client.SessionId;
                Assert.IsFalse(string.IsNullOrEmpty(session));
                var tools = await client.ListToolsAsync(cancellationToken: ct);
                Assert.IsTrue(tools.Any(tool => tool.Name == "get_status"));
                string[] blocked = ["connect_maptool", "disconnect_maptool", "reconnect_maptool", "move_token", "advance_initiative"];
                Assert.IsFalse(tools.Any(tool => blocked.Contains(tool.Name)));
                var resources = await client.ListResourcesAsync(cancellationToken: ct);
                Assert.IsTrue(resources.Any(resource => resource.Uri == "maptool://guide/session"));
                var guide = await client.ReadResourceAsync("maptool://guide/session", cancellationToken: ct);
                Assert.IsTrue(guide.Contents.Count > 0);
                foreach (var name in blocked)
                    Error(await client.CallToolAsync(name, cancellationToken: ct));
                Assert.AreEqual("Disconnected", Success(await client.CallToolAsync("get_status", cancellationToken: ct))
                    .GetProperty("state").GetString());
                Assert.AreEqual(0, starts);
                Assert.AreEqual(0, prompts);
                Success(await host.RunOwnerCommandAsync("connect", ct));
                if (!inherited)
                {
                    await promptStarted.Task.WaitAsync(ct);
                    Assert.AreEqual("AwaitingCredential", Success(await client.CallToolAsync("get_status", cancellationToken: ct))
                        .GetProperty("state").GetString());
                    Assert.IsTrue((await client.ListToolsAsync(cancellationToken: ct)).Count > 0);
                    Assert.AreEqual(0, starts);
                    password.SetResult(synthetic);
                }
                var status = await AwaitConnectedAsync(client, ct);
                Assert.AreEqual("http-fixture", status.GetProperty("campaign").GetProperty("id").GetString());
                Assert.AreEqual(1, starts);
                var original = adapter;
                using var cancelRead = CancellationTokenSource.CreateLinkedTokenSource(ct);
                var read = client.CallToolAsync("list_maps", cancellationToken: cancelRead.Token).AsTask();
                await readStarted.Task.WaitAsync(ct);
                cancelRead.Cancel();
                await Assert.ThrowsAsync<OperationCanceledException>(async () => await read.WaitAsync(ct));

                Assert.AreEqual(HttpStatusCode.Unauthorized, await Send(HttpMethod.Get, null, session));
                Assert.AreEqual(HttpStatusCode.Unauthorized, await Send(HttpMethod.Delete, "invalid", session));
                Assert.AreEqual(HttpStatusCode.Forbidden, await Send(HttpMethod.Delete, bearer, session, origin: "null"));
                Assert.AreEqual(HttpStatusCode.OK, await Send(HttpMethod.Delete, bearer, session));
                Assert.IsNotNull(original);
                Assert.IsTrue(original.ProcessRunning);
                Assert.AreEqual(synthetic, credential.Password);

                await using var next = await Attach();
                Assert.AreNotEqual(session, next.SessionId);
                Assert.IsTrue((await next.ListToolsAsync(cancellationToken: ct)).Count > 0);
                Assert.AreEqual("http-fixture", (await AwaitConnectedAsync(next, ct)).GetProperty("campaign").GetProperty("id").GetString());
                Assert.AreSame(original, adapter);
                Assert.AreEqual(1, starts);
                Assert.AreEqual(inherited ? 0 : 1, prompts);
            }
            finally
            {
                using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(15));
                await app.StopAsync(stop.Token);
            }
        }
        Assert.IsNotNull(adapter);
        Assert.IsTrue(adapter.CleanupVerified);
        Assert.IsFalse(adapter.ProcessRunning);
        Assert.IsNull(credential.Password);
    }
}
