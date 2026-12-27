// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.IO.Pipelines;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using MapTool.ConsoleApp;
using ModelContextProtocol.Client;
using ModelContextProtocol.Protocol;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class NativeCredentialLifecycleTests
{
    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    [DoNotParallelize]
    public async Task SessionCredentialReachesOnlyOwnedAdaptersAndIsClearedAtShutdown(bool inherited)
    {
        const string sessionCredential = "synthetic-session-credential";
        const string inheritedCredential = "synthetic-inherited-credential";
        var expected = inherited ? inheritedCredential : sessionCredential;
        using var credential = new NativeHostCredential(inherited ? inheritedCredential : null);
        int acquisitions = 0;
        var inputCredential = new NativeCredentialInput(credential, () => true, _ =>
        {
            Interlocked.Increment(ref acquisitions);
            return Task.FromResult<string?>(sessionCredential);
        }, TimeSpan.FromSeconds(5));

        var credentialCheck = $$$"""
            $password = [Environment]::GetEnvironmentVariable('MAPTOOL_GM_PASSWORD')
            $sha = [Security.Cryptography.SHA256]::Create()
            $digest = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes([string]$password)))
            $sha.Dispose()
            $matches = $digest.Replace('-', '') -eq '{{{Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(expected)))}}}'
            """;
        int generation = 0;
        NativeAdapterProcess? adapter = null;
        string? parentPassword = Environment.GetEnvironmentVariable(NativeHostCredential.Variable);
        NativeAdapterProcess Start()
        {
            if (adapter is not null) Assert.IsTrue(adapter.CleanupVerified);
            int child = Interlocked.Increment(ref generation);
            var body = credentialCheck + "\n" + $$$"""
                if (-not $matches) { exit 9 }
                [Console]::Error.WriteLine($password)
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                while ($line = [Console]::ReadLine()) {
                    $r = $line | ConvertFrom-Json
                    if ($r.operation -eq 'get_observer_status') {
                        $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"fixture-{{{child}}}","name":"Fixture","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
                    } elseif ($r.operation -eq 'shutdown') {
                        $result = @{accepted=$true}
                    } else { exit 10 }
                    [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 8))
                    if ($r.operation -eq 'shutdown') {
                        [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false},"version":1}')
                        break
                    }
                }
                """;
            var start = Fixture(body);
            AssertNoCredential(body);
            foreach (var argument in start.ArgumentList) AssertNoCredential(argument);
            adapter = NativeConsole.StartMcpAdapter(start, credential);
            Assert.IsFalse(start.Environment.ContainsKey(NativeHostCredential.Variable));
            return adapter;
        }

        void AssertNoCredential(string text)
        {
            Assert.IsFalse(text.Contains(sessionCredential, StringComparison.Ordinal), "Session credential leaked.");
            Assert.IsFalse(text.Contains(inheritedCredential, StringComparison.Ordinal), "Inherited credential leaked.");
        }

        JsonElement ReadStatus(CallToolResult result)
        {
            AssertNoCredential(JsonSerializer.Serialize(result));
            Assert.IsFalse(result.IsError == true);
            Assert.IsTrue(result.StructuredContent.HasValue);
            return result.StructuredContent.GetValueOrDefault();
        }

        var requests = new Pipe();
        var responses = new Pipe();
        using var input = requests.Reader.AsStream();
        using var output = responses.Writer.AsStream();
        using var clientInput = requests.Writer.AsStream();
        using var clientOutput = responses.Reader.AsStream();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var token = deadline.Token;
        using var diagnostics = new StringWriter();
        var oldError = Console.Error;
        Console.SetError(diagnostics);
        try
        {
            var server = NativeMcpServer.RunWithCredentialAsync(input, output, Start, inputCredential, token);
            try
            {
                await using var client = await McpClient.CreateAsync(
                    new StreamClientTransport(clientInput, clientOutput), cancellationToken: token);

                async Task VerifyReadyAsync(int expectedGeneration)
                {
                    while (true)
                    {
                        var status = ReadStatus(await client.CallToolAsync("get_status", cancellationToken: token));
                        if (status.GetProperty("connectionReady").GetBoolean())
                        {
                            Assert.AreEqual($"fixture-{expectedGeneration}",
                                status.GetProperty("campaign").GetProperty("id").GetString());
                            return;
                        }
                        Assert.AreNotEqual("Disconnected", status.GetProperty("state").GetString(),
                            $"Adapter did not become ready. Failure: {status.GetProperty("lastFailure")}");
                        await Task.Delay(25, token);
                    }
                }

                ReadStatus(await client.CallToolAsync("connect_maptool", cancellationToken: token));
                await VerifyReadyAsync(1);

                if (!inherited)
                {
                    // Launch an actual sibling without touching or filtering its inherited environment.
                    var unrelatedStart = Fixture(credentialCheck + "\nif ($matches) { exit 8 }");
                    unrelatedStart.UseShellExecute = false;
                    using var unrelated = Process.Start(unrelatedStart)!;
                    await unrelated.WaitForExitAsync(token);
                    Assert.AreEqual(0, unrelated.ExitCode, "An unrelated process received the session credential.");
                }

                var disconnected = ReadStatus(await client.CallToolAsync("disconnect_maptool", cancellationToken: token));
                Assert.AreEqual("Disconnected", disconnected.GetProperty("state").GetString());
                ReadStatus(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
                await VerifyReadyAsync(2);
                ReadStatus(await client.CallToolAsync("reconnect_maptool", cancellationToken: token));
                await VerifyReadyAsync(3);
            }
            finally
            {
                await clientInput.DisposeAsync();
                await server.WaitAsync(token);
            }
        }
        finally
        {
            Console.SetError(oldError);
        }

        Assert.IsNull(credential.Password);
        Assert.IsTrue(adapter?.CleanupVerified == true);
        Assert.IsTrue(string.Equals(parentPassword, Environment.GetEnvironmentVariable(NativeHostCredential.Variable),
            StringComparison.Ordinal), "The parent process credential changed.");
        Assert.AreEqual(3, generation);
        Assert.AreEqual(inherited ? 0 : 1, acquisitions);
        var stderr = diagnostics.ToString();
        Assert.IsTrue(stderr.Contains("mcp_session_disposal_completed", StringComparison.Ordinal));
        AssertNoCredential(stderr);
        AssertNoCredential(File.ReadAllText(adapter!.LifecycleLog!.Path));
    }

    [TestMethod]
    public async Task PendingCredentialAcquisitionKeepsMcpResponsive()
    {
        const string syntheticCredential = "synthetic-pending-credential";
        using var credential = new NativeHostCredential(null);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var token = deadline.Token;
        var promptStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var submission = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var adapterStarted = new TaskCompletionSource<NativeAdapterProcess>(TaskCreationOptions.RunContinuationsAsynchronously);
        int acquisitions = 0;
        int launches = 0;
        var credentialInput = new NativeCredentialInput(credential, () => true, async pendingToken =>
        {
            Interlocked.Increment(ref acquisitions);
            promptStarted.TrySetResult();
            return await submission.Task.WaitAsync(pendingToken);
        }, TimeSpan.FromSeconds(25));

        NativeAdapterProcess Start()
        {
            Interlocked.Increment(ref launches);
            var adapter = NativeConsole.StartMcpAdapter(
                Fixture("if (-not $env:MAPTOOL_GM_PASSWORD) { exit 9 }\n" + ReadyAdapterScript), credential);
            adapterStarted.TrySetResult(adapter);
            return adapter;
        }

        var requests = new Pipe();
        var responses = new Pipe();
        using var input = requests.Reader.AsStream();
        using var output = responses.Writer.AsStream();
        using var clientInput = requests.Writer.AsStream();
        using var clientOutput = responses.Reader.AsStream();
        var server = NativeMcpServer.RunWithCredentialAsync(input, output, Start, credentialInput, token);
        try
        {
            await using var client = await McpClient.CreateAsync(
                new StreamClientTransport(clientInput, clientOutput), cancellationToken: token);
            var tools = await client.ListToolsAsync(cancellationToken: token);
            Assert.IsTrue(tools.Any(tool => tool.Name == "connect_maptool"));
            Assert.AreEqual(0, Volatile.Read(ref acquisitions));
            Assert.AreEqual(0, Volatile.Read(ref launches));

            var firstConnection = client.CallToolAsync("connect_maptool", cancellationToken: token).AsTask();
            await promptStarted.Task.WaitAsync(token);
            var concurrentRequests = new[]
            {
                client.CallToolAsync("connect_maptool", cancellationToken: token).AsTask(),
                client.CallToolAsync("reconnect_maptool", cancellationToken: token).AsTask(),
                client.CallToolAsync("get_status", cancellationToken: token).AsTask()
            };
            var discoveryWhilePending = client.ListToolsAsync(cancellationToken: token).AsTask();
            foreach (var status in await Task.WhenAll(concurrentRequests.Prepend(firstConnection)).WaitAsync(token))
            {
                Assert.IsFalse(status.IsError == true);
                var content = status.StructuredContent.GetValueOrDefault();
                Assert.AreEqual("AwaitingCredential", content.GetProperty("state").GetString());
                Assert.IsFalse(content.GetProperty("connectionReady").GetBoolean());
            }
            Assert.IsTrue((await discoveryWhilePending.WaitAsync(token)).Any(tool => tool.Name == "get_status"));
            Assert.AreEqual(1, Volatile.Read(ref acquisitions));
            Assert.AreEqual(0, Volatile.Read(ref launches));

            submission.SetResult(syntheticCredential);
            var adapter = await adapterStarted.Task.WaitAsync(token);
            await adapter.Ready.WaitAsync(token);
            var ready = await client.CallToolAsync("get_status", cancellationToken: token);
            Assert.IsFalse(ready.IsError == true);
            Assert.IsTrue(ready.StructuredContent.GetValueOrDefault().GetProperty("connectionReady").GetBoolean());
            Assert.AreEqual(1, Volatile.Read(ref acquisitions));
            Assert.AreEqual(1, Volatile.Read(ref launches));
        }
        finally
        {
            await clientInput.DisposeAsync();
            await server.WaitAsync(token);
        }
    }

    [TestMethod]
    [DataRow("gm-cancel", "credential_prompt_cancelled")]
    [DataRow("timeout", "credential_prompt_timeout")]
    [DataRow("disconnect", null)]
    [DataRow("host-shutdown", null)]
    public async Task PendingCredentialCancellationDiscardsLateResults(string scenario, string? expectedFailure)
    {
        using var credential = new NativeHostCredential(null);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var token = deadline.Token;
        var firstStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var firstCancelled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var firstResult = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var retryStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var retryResult = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        int acquisitions = 0;
        int launches = 0;
        var credentialInput = new NativeCredentialInput(credential, () => true, async promptToken =>
        {
            if (Interlocked.Increment(ref acquisitions) == 1)
            {
                using var cancelled = promptToken.Register(() => firstCancelled.TrySetResult());
                firstStarted.SetResult();
                // Model a source that observes cancellation but still delivers a result.
                return await firstResult.Task;
            }
            retryStarted.TrySetResult();
            return await retryResult.Task.WaitAsync(promptToken);
        }, scenario == "timeout" ? TimeSpan.FromSeconds(2) : TimeSpan.FromSeconds(20));

        var requests = new Pipe();
        var responses = new Pipe();
        using var input = requests.Reader.AsStream();
        using var output = responses.Writer.AsStream();
        using var clientInput = requests.Writer.AsStream();
        using var clientOutput = responses.Reader.AsStream();
        var server = NativeMcpServer.RunWithCredentialAsync(input, output, () =>
        {
            Interlocked.Increment(ref launches);
            throw new InvalidOperationException("A cancelled credential acquisition must never launch an adapter.");
        }, credentialInput, token);
        try
        {
            await using var client = await McpClient.CreateAsync(
                new StreamClientTransport(clientInput, clientOutput), cancellationToken: token);

            async Task<JsonElement> ReadStatusAsync(string tool)
            {
                var response = await client.CallToolAsync(tool, cancellationToken: token);
                Assert.IsFalse(response.IsError == true);
                Assert.IsTrue(response.StructuredContent.HasValue);
                return response.StructuredContent.GetValueOrDefault();
            }

            async Task<JsonElement> AwaitDisconnectedAsync()
            {
                while (true)
                {
                    var status = await ReadStatusAsync("get_status");
                    if (status.GetProperty("state").GetString() == "Disconnected") return status;
                }
            }

            var pending = await ReadStatusAsync("connect_maptool");
            await firstStarted.Task.WaitAsync(token);
            Assert.AreEqual("AwaitingCredential", pending.GetProperty("state").GetString());
            Assert.AreEqual(0, Volatile.Read(ref launches));

            JsonElement settled;
            switch (scenario)
            {
                case "gm-cancel":
                    firstResult.SetResult(null);
                    settled = await AwaitDisconnectedAsync();
                    Assert.IsFalse(firstCancelled.Task.IsCompleted);
                    break;
                case "timeout":
                    await firstCancelled.Task.WaitAsync(token);
                    firstResult.SetResult("synthetic-late-credential");
                    settled = await AwaitDisconnectedAsync();
                    break;
                case "disconnect":
                    var disconnect = ReadStatusAsync("disconnect_maptool");
                    await firstCancelled.Task.WaitAsync(token);
                    firstResult.SetResult("synthetic-late-credential");
                    settled = await disconnect.WaitAsync(token);
                    break;
                case "host-shutdown":
                    await clientInput.DisposeAsync();
                    await firstCancelled.Task.WaitAsync(token);
                    firstResult.SetResult("synthetic-late-credential");
                    await server.WaitAsync(token);
                    Assert.AreEqual(1, Volatile.Read(ref acquisitions));
                    return;
                default:
                    throw new ArgumentOutOfRangeException(nameof(scenario));
            }

            Assert.AreEqual("Disconnected", settled.GetProperty("state").GetString());
            Assert.AreEqual(expectedFailure, settled.GetProperty("lastFailure").GetString());
            Assert.IsFalse(settled.GetProperty("connectionReady").GetBoolean());
            Assert.IsFalse(settled.GetProperty("adapterRunning").GetBoolean());
            Assert.AreEqual(0, Volatile.Read(ref launches));
            Assert.IsNull(credential.Password);
            Assert.AreEqual(1, Volatile.Read(ref acquisitions));
            var tools = await client.ListToolsAsync(cancellationToken: token);
            Assert.IsTrue(tools.Any(tool => tool.Name == "connect_maptool"));

            var retry = await ReadStatusAsync("connect_maptool");
            await retryStarted.Task.WaitAsync(token);
            Assert.AreEqual("AwaitingCredential", retry.GetProperty("state").GetString());
            Assert.AreEqual(2, Volatile.Read(ref acquisitions));
            retryResult.SetResult(null);
            await AwaitDisconnectedAsync();
        }
        finally
        {
            firstResult.TrySetResult(null);
            retryResult.TrySetResult(null);
            await clientInput.DisposeAsync();
            await server.WaitAsync(token);
            Assert.AreEqual(0, Volatile.Read(ref launches));
            Assert.IsNull(credential.Password);
        }
    }

    [TestMethod]
    public async Task NonInteractiveCredentialAcquisitionRequiresEnvironmentWithoutStartingAdapter()
    {
        using var credential = new NativeHostCredential(null);
        int acquisitions = 0;
        int launches = 0;
        var source = new NativeCredentialInput(credential, () => false, _ =>
        {
            Interlocked.Increment(ref acquisitions);
            return Task.FromResult<string?>("synthetic-unexpected-credential");
        }, TimeSpan.FromSeconds(5));

        await RunCredentialSessionAsync(source, () =>
        {
            Interlocked.Increment(ref launches);
            throw new InvalidOperationException("An adapter requires a credential.");
        }, async (client, token) =>
        {
            Assert.IsTrue((await client.ListToolsAsync(cancellationToken: token)).Any(tool => tool.Name == "connect_maptool"));
            foreach (var name in new[] { "connect_maptool", "get_status" })
            {
                var status = await ReadCredentialStatusAsync(client, name, token);
                Assert.AreEqual("Disconnected", status.GetProperty("state").GetString());
                Assert.AreEqual("gm_password_environment_required", status.GetProperty("lastFailure").GetString());
                Assert.IsFalse(status.GetProperty("adapterRunning").GetBoolean());
                Assert.IsFalse(status.GetProperty("connectionReady").GetBoolean());
            }
            Assert.IsTrue((await client.ListToolsAsync(cancellationToken: token)).Any(tool => tool.Name == "get_status"));
        });
        Assert.AreEqual(0, Volatile.Read(ref acquisitions));
        Assert.AreEqual(0, Volatile.Read(ref launches));
        Assert.IsNull(credential.Password);
    }

    [TestMethod]
    [DataRow(false, "Authentication rejected: INVALID_PASSWORD", "password_rejected")]
    [DataRow(true, "Authentication rejected: INVALID_PASSWORD", "password_rejected")]
    [DataRow(false, "Password challenges did not authenticate", "password_challenge_failed")]
    [DataRow(true, "Password challenges did not authenticate", "password_challenge_failed")]
    [DataRow(false, "Server granted player role", "gm_role_not_granted")]
    [DataRow(true, "Server granted player role", "gm_role_not_granted")]
    public Task RejectedCredentialRequiresExplicitConnectionRetry(bool inherited, string reason, string failure)
        => VerifyCredentialRetryAsync(inherited, reason, failure, disconnectFirst: false);

    [TestMethod]
    [DataRow(false, "Authentication rejected: INVALID_PASSWORD", "password_rejected")]
    [DataRow(true, "Authentication rejected: INVALID_PASSWORD", "password_rejected")]
    [DataRow(false, "Password challenges did not authenticate", "password_challenge_failed")]
    [DataRow(false, "Server granted player role", "gm_role_not_granted")]
    [DataRow(false, "Campaign initialization timeout", null)]
    [DataRow(false, "Authentication failed: Failure", null)]
    public Task DisconnectBeforeRejectionOnlyDiscardsConfirmedManualCredential(bool inherited, string reason, string? failure)
        => VerifyCredentialRetryAsync(inherited, reason, failure, disconnectFirst: true);

    private static async Task VerifyCredentialRetryAsync(bool inherited, string reason, string? failure, bool disconnectFirst)
    {
        const string rejected = "synthetic-rejected-credential";
        const string replacement = "synthetic-replacement-credential";
        using var credential = new NativeHostCredential(inherited ? rejected : null);
        int acquisitions = 0;
        int launches = 0;
        bool replacesCredential = !inherited && failure is not null;
        var firstStarted = new TaskCompletionSource<NativeAdapterProcess>(TaskCreationOptions.RunContinuationsAsynchronously);
        var retryStarted = new TaskCompletionSource<NativeAdapterProcess>(TaskCreationOptions.RunContinuationsAsynchronously);
        NativeAdapterProcess? rejectedAdapter = null;
        var source = new NativeCredentialInput(credential, () => true, _ =>
        {
            int attempt = Interlocked.Increment(ref acquisitions);
            return Task.FromResult<string?>(attempt == 1 ? rejected : replacement);
        }, TimeSpan.FromSeconds(10));

        NativeAdapterProcess Start()
        {
            int attempt = Interlocked.Increment(ref launches);
            string expectedCredential = attempt == 1 || !replacesCredential ? rejected : replacement;
            string digest = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(expectedCredential)));
            string verifyEnvironment = $$$"""
                $password = [Environment]::GetEnvironmentVariable('MAPTOOL_GM_PASSWORD')
                $sha = [Security.Cryptography.SHA256]::Create()
                $digest = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes([string]$password)))
                $sha.Dispose()
                if ($digest.Replace('-', '') -ne '{{{digest}}}') { exit 9 }
                """;
            // Preserve the validated ordering of the adapter's native failure events.
            string rejectionScript = $$$"""
                [Console]::WriteLine('{"event":"connection_lost","data":{"connected":false},"version":1}')
                [Console]::WriteLine('{"event":"runtime_error","data":{"reason":"{{{reason}}}"},"version":1}')
                [void][Console]::ReadLine()
                """;
            // A pre-ready child sees EOF only after the host starts disposing it.
            if (disconnectFirst)
                rejectionScript = "if ($null -ne [Console]::ReadLine()) { exit 11 }\n" + rejectionScript;
            var adapter = NativeConsole.StartMcpAdapter(
                Fixture(verifyEnvironment + "\n" + (attempt == 1 ? rejectionScript : ReadyAdapterScript)), credential);
            if (attempt == 1) firstStarted.TrySetResult(rejectedAdapter = adapter);
            else retryStarted.TrySetResult(adapter);
            return adapter;
        }

        await RunCredentialSessionAsync(source, Start, async (client, token) =>
        {
            await ReadCredentialStatusAsync(client, "connect_maptool", token);
            if (disconnectFirst)
            {
                await firstStarted.Task.WaitAsync(token);
                var disconnected = await ReadCredentialStatusAsync(client, "disconnect_maptool", token);
                Assert.AreEqual("Disconnected", disconnected.GetProperty("state").GetString());
                Assert.AreEqual(failure, disconnected.GetProperty("lastFailure").GetString());
                Assert.IsFalse(disconnected.GetProperty("adapterRunning").GetBoolean());
            }
            while (true)
            {
                var status = await ReadCredentialStatusAsync(client, "get_status", token);
                var state = status.GetProperty("state").GetString();
                Assert.AreNotEqual("Faulted", state, "Adapter cleanup failed.");
                if (state != "Disconnected") continue;
                Assert.AreEqual(failure, status.GetProperty("lastFailure").GetString());
                Assert.IsFalse(status.GetProperty("adapterRunning").GetBoolean());
                break;
            }

            Assert.IsTrue(rejectedAdapter?.CleanupVerified == true);
            Assert.AreEqual(replacesCredential ? null : rejected, credential.Password);
            Assert.IsTrue((await client.ListToolsAsync(cancellationToken: token)).Any(tool => tool.Name == "connect_maptool"));
            var idle = await ReadCredentialStatusAsync(client, "get_status", token);
            Assert.AreEqual("Disconnected", idle.GetProperty("state").GetString());
            Assert.AreEqual(failure, idle.GetProperty("lastFailure").GetString());
            Assert.AreEqual(inherited ? 0 : 1, Volatile.Read(ref acquisitions));
            Assert.AreEqual(1, Volatile.Read(ref launches));

            await ReadCredentialStatusAsync(client, "connect_maptool", token);
            var adapter = await retryStarted.Task.WaitAsync(token);
            await adapter.Ready.WaitAsync(token);
            var ready = await ReadCredentialStatusAsync(client, "get_status", token);
            Assert.IsTrue(ready.GetProperty("connectionReady").GetBoolean());
            Assert.AreEqual(replacesCredential ? replacement : rejected, credential.Password);
            Assert.AreEqual(inherited ? 0 : replacesCredential ? 2 : 1, Volatile.Read(ref acquisitions));
            Assert.AreEqual(2, Volatile.Read(ref launches));
        });
        Assert.IsNull(credential.Password);
    }

    private static async Task<JsonElement> ReadCredentialStatusAsync(McpClient client, string name, CancellationToken token)
    {
        var response = await client.CallToolAsync(name, cancellationToken: token);
        Assert.IsFalse(response.IsError == true);
        Assert.IsTrue(response.StructuredContent.HasValue);
        return response.StructuredContent.GetValueOrDefault();
    }

    private static async Task RunCredentialSessionAsync(NativeCredentialInput source, Func<NativeAdapterProcess> start,
        Func<McpClient, CancellationToken, Task> test)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        var requests = new Pipe();
        var responses = new Pipe();
        using var input = requests.Reader.AsStream();
        using var output = responses.Writer.AsStream();
        using var clientInput = requests.Writer.AsStream();
        using var clientOutput = responses.Reader.AsStream();
        var token = deadline.Token;
        var server = NativeMcpServer.RunWithCredentialAsync(input, output, start, source, token);
        try
        {
            await using var client = await McpClient.CreateAsync(
                new StreamClientTransport(clientInput, clientOutput), cancellationToken: token);
            await test(client, token);
        }
        finally
        {
            await clientInput.DisposeAsync();
            await server.WaitAsync(token);
        }
    }

    private const string ReadyAdapterScript = """
        [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
        while ($line = [Console]::ReadLine()) {
            $r = $line | ConvertFrom-Json
            if ($r.operation -eq 'get_observer_status') {
                $result = '{"connected":true,"role":"GM","state":"Connected","synchronizing":false,"passiveRuntimeReady":true,"executionReady":false,"gameDataStatus":"ready","campaign":{"id":"fixture","name":"Fixture","mapCount":0,"landingMapId":""}}' | ConvertFrom-Json
            } elseif ($r.operation -eq 'shutdown') {
                $result = @{accepted=$true}
            } else { exit 10 }
            [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 8))
            if ($r.operation -eq 'shutdown') {
                [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false},"version":1}')
                break
            }
        }
        """;

    private static ProcessStartInfo Fixture(string body)
    {
        var start = new ProcessStartInfo("powershell.exe");
        start.ArgumentList.Add("-NoProfile");
        start.ArgumentList.Add("-EncodedCommand");
        start.ArgumentList.Add(Convert.ToBase64String(Encoding.Unicode.GetBytes(body)));
        return start;
    }
}
