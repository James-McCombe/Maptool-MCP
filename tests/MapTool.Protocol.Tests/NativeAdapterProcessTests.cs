// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public class NativeAdapterProcessTests
{
    [TestMethod]
    public async Task ConcurrentLifecycleRecordsRemainReadable()
    {
        var log = NativeLifecycleLog.Create();
        var writes = Enumerable.Range(0, 16).Select(index => Task.Run(() =>
            log.Write("fixture_event", new { index }, "fixture-adapter", 123))).ToArray();
        await Task.WhenAll(writes);
        var records = File.ReadLines(log.Path).Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
        Assert.HasCount(16, records);
        Assert.HasCount(16, records.Select(r => r.GetProperty("details").GetProperty("index").GetInt32()).Distinct());
        Assert.IsTrue(records.All(r => r.GetProperty("hostSessionId").GetString() == log.HostSessionId));
    }

    [TestMethod]
    public async Task UnavailableLifecycleFileDoesNotPreventCleanup()
    {
        var path = NativeLifecycleLog.Create().Path;
        Directory.CreateDirectory(path); // A directory cannot be opened as an append-only file.
        var log = new NativeLifecycleLog(path, Guid.NewGuid().ToString("N"), Environment.ProcessId);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $r = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine((@{id=$r.id;success=$true;result=@{accepted=$true}} | ConvertTo-Json -Compress))
            [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false}}')
            """), null, log);
        await using (adapter) { await adapter.Ready.WaitAsync(deadline.Token); }
        Assert.IsTrue(adapter.CleanupVerified);
        Assert.AreEqual("graceful_shutdown", adapter.CleanupOutcome);
    }

    [TestMethod]
    [DoNotParallelize]
    [DataRow("graceful_shutdown", false)]
    [DataRow("timeout_fallback", false)]
    [DataRow("unexpected_child_exit", false)]
    [DataRow("shutdown_unacknowledged", true)]
    [DataRow("native_disconnection_unconfirmed", false)]
    [DataRow("forced_termination", false)]
    [DataRow("incomplete_cleanup", false)]
    public async Task DisposalReportsObservedLifecycle(string expectedOutcome, bool requestBeforeDisposal)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(25));
        using var capture = new StringWriter();
        var previousError = Console.Error;
        var log = NativeLifecycleLog.Create();
        var body = expectedOutcome switch
        {
            "graceful_shutdown" => """
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $r = [Console]::ReadLine() | ConvertFrom-Json
                if ($r.operation -ne 'shutdown') { exit 1 }
                [Console]::WriteLine((@{id=$r.id;success=$true;result=@{accepted=$true}} | ConvertTo-Json -Compress))
                [Console]::WriteLine('{"event":"disconnected","data":{"transportAlive":false,"private":"secret-fixture"}}')
                """,
            "timeout_fallback" => """
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $null = [Console]::ReadLine()
                Start-Sleep -Seconds 60
                """,
            "shutdown_unacknowledged" => """
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $r = [Console]::ReadLine() | ConvertFrom-Json
                if ($r.operation -ne 'shutdown') { exit 1 }
                """,
            "native_disconnection_unconfirmed" => """
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $r = [Console]::ReadLine() | ConvertFrom-Json
                if ($r.operation -ne 'shutdown') { exit 1 }
                [Console]::WriteLine((@{id=$r.id;success=$true;result=@{accepted=$true}} | ConvertTo-Json -Compress))
                """,
            "forced_termination" => """
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $r = [Console]::ReadLine() | ConvertFrom-Json
                [Console]::WriteLine((@{id=$r.id;success=$false;error=@{code='rejected'}} | ConvertTo-Json -Compress))
                Start-Sleep -Seconds 60
                """,
            "incomplete_cleanup" => """
                [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
                $null = [Console]::ReadLine()
                [Console]::WriteLine('not-json')
                Start-Sleep -Seconds 60
                """,
            _ => "exit 1"
        };
        try
        {
            Console.SetError(capture);
            var start = Fixture(body);
            start.Environment.Remove("MAPTOOL_GM_PASSWORD");
            var adapter = new NativeAdapterProcess(start, null, log);
            await using (adapter)
            {
                if (expectedOutcome == "unexpected_child_exit" || requestBeforeDisposal)
                {
                    if (requestBeforeDisposal)
                    {
                        await adapter.Ready.WaitAsync(deadline.Token);
                        await Assert.ThrowsExactlyAsync<IOException>(() => adapter.ShutdownAsync(deadline.Token));
                    }
                    else await Assert.ThrowsExactlyAsync<IOException>(() => adapter.Ready.WaitAsync(deadline.Token));
                    try
                    {
                        using var child = Process.GetProcessById(adapter.ProcessId);
                        await child.WaitForExitAsync(deadline.Token);
                    }
                    catch (ArgumentException) { }
                }
                else await adapter.Ready.WaitAsync(deadline.Token);
            }
        }
        finally { Console.SetError(previousError); }

        var records = capture.ToString().Split('\n', StringSplitOptions.RemoveEmptyEntries)
            .Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
        JsonElement Record(string name) => records.Single(r => r.GetProperty("event").GetString() == name).GetProperty("details");
        var result = Record("adapter_cleanup_complete");
        Assert.AreEqual(expectedOutcome, result.GetProperty("outcome").GetString());
        Assert.IsTrue(result.GetProperty("elapsedMs").GetInt64() >= 0);
        Assert.AreEqual("RanToCompletion", Record("adapter_readers_completed").GetProperty("events").GetString());
        Assert.AreEqual(expectedOutcome is "timeout_fallback" or "forced_termination" or "incomplete_cleanup", result.GetProperty("fallbackInvoked").GetBoolean());
        Assert.AreEqual(expectedOutcome == "timeout_fallback", result.GetProperty("deadlineReached").GetBoolean());
        Assert.AreEqual(expectedOutcome != "unexpected_child_exit", result.GetProperty("shutdownRequestSent").GetBoolean());
        Assert.AreEqual(expectedOutcome is "graceful_shutdown" or "native_disconnection_unconfirmed", result.GetProperty("shutdownAcknowledged").GetBoolean());
        Assert.AreEqual(expectedOutcome == "graceful_shutdown", result.GetProperty("nativeDisconnected").GetBoolean());
        _ = Record("adapter_disposal_started");
        _ = Record("java_process_exited");
        if (expectedOutcome == "graceful_shutdown")
        {
            Assert.AreEqual(0, result.GetProperty("exitCode").GetInt32());
            _ = Record("java_shutdown_request_sent");
            Assert.IsTrue(Record("java_shutdown_acknowledgment").GetProperty("success").GetBoolean());
            Assert.IsFalse(Record("native_disconnected").GetProperty("transportAlive").GetBoolean());
        }
        Assert.IsFalse(capture.ToString().Contains("secret-fixture", StringComparison.Ordinal));
        var persisted = File.ReadAllText(log.Path);
        Assert.DoesNotContain("secret-fixture", persisted);
        var durable = File.ReadLines(log.Path).Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
        Assert.AreEqual(records.Length, durable.Length);
        Assert.IsTrue(durable.All(r => r.GetProperty("hostSessionId").GetString() == log.HostSessionId));
        Assert.HasCount(1, durable.Select(r => r.GetProperty("adapterInstanceId").GetString()).Distinct());
        Assert.AreEqual(expectedOutcome, durable.Single(r => r.GetProperty("event").GetString() == "adapter_cleanup_complete")
            .GetProperty("details").GetProperty("outcome").GetString());
    }

    private static ProcessStartInfo Fixture(string body)
    {
        var start = new ProcessStartInfo("powershell.exe");
        start.ArgumentList.Add("-NoProfile");
        start.ArgumentList.Add("-EncodedCommand");
        start.ArgumentList.Add(Convert.ToBase64String(Encoding.Unicode.GetBytes(body)));
        return start;
    }

    [TestMethod]
    public async Task ArchiveAndScriptRequestsSharePersistentSession()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $calls = 0
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              $result = @{}
              if ($r.operation -ne 'shutdown') {
                if ($r.parameters.namespace -ne 'fixture.lib' -or $r.parameters.assetKey -ne 'fixture-key') { exit 1 }
                switch ($r.operation) {
                  'get_add_on_archive' {
                    $calls++
                    if ($calls -eq 1) { $result = @{state='requested'} }
                    else { $result = @{state='ready';manifest=@{scripts=@(@{path='library/mtscript/public/sample.mts'})}} }
                  }
                  'inspect_add_on_script' {
                    if ($r.parameters.path -ne 'library/mtscript/public/sample.mts') { exit 1 }
                    $result = @{script=@{source='[abort(0)]'}}
                  }
                  'cancel_add_on_archive' { $result = @{state='cancelled'} }
                  default { exit 1 }
                }
              }
              [Console]::WriteLine((@{id=$r.id;success=$true;result=$result} | ConvertTo-Json -Compress -Depth 6))
              if ($r.operation -eq 'shutdown') { break }
            }
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        var requested = await adapter.GetAddOnArchiveAsync("fixture.lib", "fixture-key", deadline.Token);
        Assert.AreEqual("requested", requested.GetProperty("result").GetProperty("state").GetString());
        var ready = await adapter.GetAddOnArchiveAsync("fixture.lib", "fixture-key", deadline.Token);
        Assert.AreEqual("ready", ready.GetProperty("result").GetProperty("state").GetString());
        var script = await adapter.InspectAddOnScriptAsync("fixture.lib", "fixture-key",
            "library/mtscript/public/sample.mts", deadline.Token);
        Assert.AreEqual("[abort(0)]", script.GetProperty("result").GetProperty("script").GetProperty("source").GetString());
        var cancelled = await adapter.CancelAddOnArchiveAsync("fixture.lib", "fixture-key", deadline.Token);
        Assert.AreEqual("cancelled", cancelled.GetProperty("result").GetProperty("state").GetString());
        await adapter.ShutdownAsync(deadline.Token);
    }

    [TestMethod]
    public async Task AddOnDiscoveryUsesPersistentCorrelatedRequest()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $r = [Console]::ReadLine() | ConvertFrom-Json
            if ($r.operation -ne 'list_add_on_libraries') { exit 1 }
            [Console]::WriteLine((@{id=$r.id;success=$true;result=@{libraries=@(@{namespace='fixture.lib';version='2';assetKey='fixture-key'});registration='not initialized'}} | ConvertTo-Json -Compress -Depth 5))
            $r = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine((@{id=$r.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        var response = await adapter.ListAddOnLibrariesAsync(deadline.Token);
        var result = response.GetProperty("result");
        Assert.AreEqual("not initialized", result.GetProperty("registration").GetString());
        Assert.AreEqual("fixture-key", result.GetProperty("libraries")[0].GetProperty("assetKey").GetString());
        await adapter.ShutdownAsync(deadline.Token);
    }

    [TestMethod]
    public async Task MacroInspectionPassesScopedIdentityAndReturnsDefinition()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              if ($r.operation -eq 'inspect_macro') {
                if ($r.parameters.category -eq 'token' -and $r.parameters.index -eq 9 -and $r.parameters.id -eq 'native-id' -and $r.parameters.mapId -eq 'map' -and $r.parameters.tokenId -eq 'token') {
                  [Console]::WriteLine((@{id=$r.id;success=$true;result=@{definition=@{command='[abort(0)]';autoExecute=$true}}} | ConvertTo-Json -Compress -Depth 5))
                } else {
                  [Console]::WriteLine((@{id=$r.id;success=$false;error=@{code='invalid_request'}} | ConvertTo-Json -Compress))
                }
              } else {
                [Console]::WriteLine((@{id=$r.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
              }
              if ($r.operation -eq 'shutdown') { break }
            }
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        var response = await adapter.InspectMacroAsync("token", 9, "native-id", "map", "token", deadline.Token);
        Assert.AreEqual("[abort(0)]", response.GetProperty("result").GetProperty("definition").GetProperty("command").GetString());
        var rejected = await adapter.InspectMacroAsync("token", 9, "stale", "map", "token", deadline.Token);
        Assert.IsFalse(rejected.GetProperty("success").GetBoolean());
        await adapter.ShutdownAsync(deadline.Token);
    }

    [TestMethod]
    public async Task MacroEnumerationUsesScopeAndPreservesSessionAfterRejection()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $request = $line | ConvertFrom-Json
              $response = @{id=$request.id;success=$true;result=@{connected=$true}}
              if ($request.operation -eq 'list_macros') {
                if ($request.parameters.scope -eq 'context') {
                  $response.result = @{scope='context';macros=@(@{category='token';index=9;label='Attack';selected=$true})}
                } else {
                  $response = @{id=$request.id;success=$false;error=@{code='invalid_request'}}
                }
              }
              [Console]::WriteLine(($response | ConvertTo-Json -Compress -Depth 5))
              if ($request.operation -eq 'shutdown') { break }
            }
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        var response = await adapter.ListMacrosAsync("context", deadline.Token);
        Assert.IsTrue(response.GetProperty("success").GetBoolean());
        var result = response.GetProperty("result");
        Assert.AreEqual("context", result.GetProperty("scope").GetString());
        Assert.AreEqual(9, result.GetProperty("macros")[0].GetProperty("index").GetInt32());
        var rejected = await adapter.ListMacrosAsync("invalid", deadline.Token);
        Assert.IsFalse(rejected.GetProperty("success").GetBoolean());
        Assert.AreEqual("invalid_request", rejected.GetProperty("error").GetProperty("code").GetString());
        Assert.IsTrue((await adapter.RequestAsync("get_status", null, deadline.Token))
            .GetProperty("result").GetProperty("connected").GetBoolean());
        await adapter.ShutdownAsync(deadline.Token);
    }

    [TestMethod]
    public async Task SelectionRequestsUseExistingCorrelationAndEvents()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var changes = new List<JsonElement>();
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $map = ''
            $ids = @()
            while ($line = [Console]::ReadLine()) {
              $request = $line | ConvertFrom-Json
              switch ($request.operation) {
                'set_current_map' { $map = $request.parameters.mapId }
                'select_tokens' { $ids = @($request.parameters.tokenIds) }
                'clear_selection' { $ids = @() }
              }
              $state = @{mapId=$map;tokenIds=$ids}
              if ($request.operation -in @('set_current_map','select_tokens','clear_selection')) {
                [Console]::WriteLine((@{event='selection_changed';data=$state;version=1} | ConvertTo-Json -Compress -Depth 4))
              }
              [Console]::WriteLine((@{id=$request.id;success=$true;result=$state} | ConvertTo-Json -Compress -Depth 4))
              if ($request.operation -eq 'shutdown') { break }
            }
            """), e => { if (e.GetProperty("event").GetString() == "selection_changed") changes.Add(e.GetProperty("data")); });
        await adapter.Ready.WaitAsync(deadline.Token);
        Assert.AreEqual("", (await adapter.GetCurrentMapAsync(deadline.Token)).GetProperty("result").GetProperty("mapId").GetString());
        await adapter.SetCurrentMapAsync("map", deadline.Token);
        var selected = await adapter.SelectTokensAsync("map", ["one", "two"], deadline.Token);
        Assert.AreEqual(2, selected.GetProperty("result").GetProperty("tokenIds").GetArrayLength());
        var query = await adapter.GetSelectedTokensAsync(deadline.Token);
        Assert.AreEqual(2, query.GetProperty("result").GetProperty("tokenIds").GetArrayLength());
        await adapter.ClearSelectionAsync(deadline.Token);
        await adapter.ShutdownAsync(deadline.Token);
        Assert.AreEqual(3, changes.Count);
        Assert.AreEqual(0, changes[2].GetProperty("tokenIds").GetArrayLength());
    }

    [TestMethod]
    public async Task CorrelatesConcurrentAndSequentialRequestsAndDeliversEvents()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var events = new List<string>();
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $first = [Console]::ReadLine() | ConvertFrom-Json
            $second = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine('{"event":"heartbeat","data":{},"version":1}')
            foreach ($request in @($second, $first)) {
              [Console]::WriteLine((@{id=$request.id;success=$true;result=@{operation=$request.operation}} | ConvertTo-Json -Compress))
            }
            while ($line = [Console]::ReadLine()) {
              $request = $line | ConvertFrom-Json
              [Console]::WriteLine((@{id=$request.id;success=$true;result=@{operation=$request.operation}} | ConvertTo-Json -Compress))
              if ($request.operation -eq 'shutdown') { break }
            }
            """), e => events.Add(e.GetProperty("event").GetString()!));
        await adapter.Ready.WaitAsync(deadline.Token);
        var first = adapter.RequestAsync("get_status", null, deadline.Token);
        var second = adapter.RequestAsync("list_maps", null, deadline.Token);
        Assert.AreEqual("get_status", (await first).GetProperty("result").GetProperty("operation").GetString());
        Assert.AreEqual("list_maps", (await second).GetProperty("result").GetProperty("operation").GetString());
        var third = await adapter.RequestAsync("get_campaign_info", null, deadline.Token);
        Assert.AreEqual("get_campaign_info", third.GetProperty("result").GetProperty("operation").GetString());
        await adapter.ShutdownAsync(deadline.Token);
        CollectionAssert.AreEqual(new[] { "ready", "heartbeat" }, events);
    }

    [TestMethod]
    public async Task SlowEventConsumerDoesNotBlockResponsesAndEventsStayOrdered()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        using var release = new ManualResetEventSlim();
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var received = new List<string>();
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $request = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine('{"event":"token_moved","data":{"mapId":"map","tokenId":"token"},"version":1}')
            [Console]::WriteLine('{"event":"token_updated","data":{"mapId":"map","tokenId":"token"},"version":1}')
            [Console]::WriteLine((@{id=$request.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
            $shutdown = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine((@{id=$shutdown.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
            """), e =>
        {
            var name = e.GetProperty("event").GetString()!;
            received.Add(name);
            if (name == "token_moved")
            {
                started.TrySetResult();
                release.Wait(deadline.Token);
            }
        });
        try
        {
            await adapter.Ready.WaitAsync(deadline.Token);
            var request = adapter.RequestAsync("get_token", new { mapId = "map", tokenId = "token" }, deadline.Token);
            await started.Task.WaitAsync(deadline.Token);
            Assert.IsTrue((await request).GetProperty("success").GetBoolean());
        }
        finally { release.Set(); }
        await adapter.ShutdownAsync(deadline.Token);
        CollectionAssert.AreEqual(new[] { "ready", "token_moved", "token_updated" }, received);
    }

    [TestMethod]
    public async Task MalformedResponseFailsPendingRequest()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $null = [Console]::ReadLine()
            [Console]::WriteLine('not-json')
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        await Assert.ThrowsAsync<JsonException>(() => adapter.RequestAsync("get_status", null, deadline.Token));
    }

    [TestMethod]
    public async Task UnexpectedExitFailsReadiness()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("exit 1"));
        await Assert.ThrowsExactlyAsync<IOException>(() => adapter.Ready.WaitAsync(deadline.Token));
    }

    [TestMethod]
    public async Task UnexpectedExitFailsPendingRequest()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $null = [Console]::ReadLine()
            exit 1
            """));
        await adapter.Ready.WaitAsync(deadline.Token);
        await Assert.ThrowsExactlyAsync<IOException>(() => adapter.RequestAsync("get_status", null, deadline.Token));
    }

    [TestMethod]
    public async Task CancelledRequestDoesNotCorruptLaterResponse()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        using var cancelled = new CancellationTokenSource();
        await using var adapter = new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            $first = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine('{"event":"received","data":{},"version":1}')
            $second = [Console]::ReadLine() | ConvertFrom-Json
            foreach ($request in @($first, $second)) {
              [Console]::WriteLine((@{id=$request.id;success=$true;result=@{operation=$request.operation}} | ConvertTo-Json -Compress))
            }
            $shutdown = [Console]::ReadLine() | ConvertFrom-Json
            [Console]::WriteLine((@{id=$shutdown.id;success=$true;result=@{}} | ConvertTo-Json -Compress))
            """), e => { if (e.GetProperty("event").GetString() == "received") cancelled.Cancel(); });
        await adapter.Ready.WaitAsync(deadline.Token);
        await Assert.ThrowsAsync<OperationCanceledException>(() => adapter.RequestAsync("list_maps", null, cancelled.Token));
        var response = await adapter.RequestAsync("get_status", null, deadline.Token);
        Assert.AreEqual("get_status", response.GetProperty("result").GetProperty("operation").GetString());
        await adapter.ShutdownAsync(deadline.Token);
    }
}
