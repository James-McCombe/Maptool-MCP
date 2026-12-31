// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Reflection;
using System.Text.Json;
using System.Threading.Channels;
using MapTool.ConsoleApp;

var scenario = args[0];
var stage = args[1];
var start = new ProcessStartInfo(args[2]) { WorkingDirectory = stage };
foreach (var argument in args.Skip(3)) start.ArgumentList.Add(argument);
var events = Channel.CreateUnbounded<JsonElement>();
var log = new NativeLifecycleLog(Path.Combine(stage, "lifecycle.jsonl"), scenario, Environment.ProcessId);
using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(55));
var token = limit.Token;
var adapter = new NativeAdapterProcess(start, message => events.Writer.TryWrite(message), log);
using var observedChild = Process.GetProcessById(adapter.ProcessId);
_ = observedChild.SafeHandle;
Task? disposal = null;
try
{
    await adapter.Ready.WaitAsync(token);
    if (scenario != "normal")
    {
        string ns = "org.headless.jsfirstinit";
        var campaign = await Request("create_campaign", new { });
        string campaignId = campaign.GetProperty("id").GetString()!;
        var sha256 = start.ArgumentList[start.ArgumentList.IndexOf("--library-sha256") + 1];
        var prepared = await Request("prepare_library", new { campaignId, @namespace = ns, version = "1.0.0", sha256 });
        var assetKey = prepared.GetProperty("assetKey").GetString();
        var registration = adapter.RequestAsync("register_prepared_library",
            new { campaignId, @namespace = ns, version = "1.0.0", sha256, assetKey }, token);
        await Event("test_native_resource_held");
        if (scenario == "controller")
        {
            Console.WriteLine(adapter.ProcessId);
            // The outer test holds a process handle and terminates this controller.
            await Console.In.ReadLineAsync(token);
            throw new InvalidOperationException("Controller fixture received unexpected input");
        }
        disposal = adapter.DisposeAsync().AsTask();
        if (scenario.StartsWith("deadline-", StringComparison.Ordinal))
        {
            var incomplete = await Event("shutdown_incomplete");
            Require(incomplete.GetProperty("reason").GetString() == "registration_deadline_expired");
            // Probe bytes are test-only and sent after the Java command loop has closed.
            var child = (Process)typeof(NativeAdapterProcess).GetField("process",
                BindingFlags.NonPublic | BindingFlags.Instance)!.GetValue(adapter)!;
            await child.StandardInput.WriteAsync("p");
            await child.StandardInput.FlushAsync(token);
            var ownership = await Event("test_deadline_ownership");
            foreach (var key in new[] { "campaign", "library", "context", "resolver", "store", "assets", "pending" })
                Require(ownership.GetProperty(key).GetBoolean());
            Require(ownership.GetProperty("networkChecks").GetInt32() == 0);
            Require(ownership.GetProperty("protectedWrites").GetInt32() == 0);
            if (scenario == "deadline-settle")
            {
                await child.StandardInput.WriteAsync("r");
                await child.StandardInput.FlushAsync(token);
            }
        }
        else if (scenario == "blocked-edt")
        {
            await Event("test_shutdown_edt_blocked");
        }
        await disposal.WaitAsync(token);
        try
        {
            await registration;
            throw new InvalidOperationException("Received a late registration reply");
        }
        catch (IOException) { }
    }
    else
    {
        disposal = adapter.DisposeAsync().AsTask();
        await disposal;
    }
    Require(adapter.CleanupVerified && adapter.ProcessRunning == false);
    var records = File.ReadLines(log.Path).Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
    var outcome = records.Single(row => row.GetProperty("event").GetString() == "adapter_cleanup_complete")
        .GetProperty("details");
    bool forced = scenario is "deadline-kill" or "blocked-edt";
    bool expired = scenario.StartsWith("deadline-", StringComparison.Ordinal);
    Require(outcome.GetProperty("shutdownAcknowledged").GetBoolean());
    Require(outcome.GetProperty("supervisorTerminationInitiated").GetBoolean() == forced);
    Require(outcome.GetProperty("nativeShutdownIncomplete").GetBoolean() == expired);
    Require(outcome.GetProperty("nativeLateCleanupReported").GetBoolean() == (scenario == "deadline-settle"));
    Require(observedChild.HasExited && outcome.GetProperty("exitCode").GetInt32() == observedChild.ExitCode);
    Require(forced ? observedChild.ExitCode != 0 : observedChild.ExitCode == (expired ? 1 : 0));
    var names = records.Select(record => record.GetProperty("event").GetString()).ToArray();
    Require(names.Count(name => name == "java_shutdown_incomplete") == (expired ? 1 : 0));
    if (forced)
    {
        var deadlineRecord = records.Single(row => row.GetProperty("event").GetString() == "adapter_disposal_deadline_reached");
        Require(deadlineRecord.GetProperty("details").GetProperty("seconds").GetInt32() == 25);
        var fallback = Array.IndexOf(names, "java_process_tree_fallback_invoked");
        Require(fallback >= 0);
        if (expired) Require(Array.IndexOf(names, "java_shutdown_incomplete") < fallback);
    }
    Require(outcome.GetProperty("outcome").GetString() ==
        (forced ? "timeout_fallback" : expired ? "incomplete_cleanup" : "graceful_shutdown"));
}
finally
{
    await (disposal ?? adapter.DisposeAsync().AsTask());
}

async Task<JsonElement> Request(string operation, object parameters)
{
    var response = await adapter.RequestAsync(operation, parameters, token);
    Require(response.GetProperty("success").GetBoolean());
    return response.GetProperty("result");
}

async Task<JsonElement> Event(string name)
{
    while (true)
    {
        var message = await events.Reader.ReadAsync(token);
        if (message.GetProperty("event").GetString() == name) return message.GetProperty("data");
        if (message.GetProperty("event").GetString() == "runtime_error")
            throw new InvalidOperationException(message.GetRawText());
    }
}

void Require(bool condition)
{
    if (!condition) throw new InvalidOperationException($"Lifecycle assertion failed in {scenario}");
}
