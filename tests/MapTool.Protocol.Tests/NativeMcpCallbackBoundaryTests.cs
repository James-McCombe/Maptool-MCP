// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Text.Json;
using MapTool.ConsoleApp;
using ModelContextProtocol;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    [DataRow("advance_initiative", true)]
    [DataRow("advance_initiative", false)]
    [DataRow("move_token", true)]
    [DataRow("move_token", false)]
    public async Task CallbackHooksStayOutsideVanillaMcpAuthority(string operation, bool previewOnly)
    {
        string? java = Environment.GetEnvironmentVariable("MAPTOOL_TEST_GAMEPLAY_JAVA");
        string? classpath = Environment.GetEnvironmentVariable("MAPTOOL_TEST_GAMEPLAY_CLASSPATH");
        string? dataRoot = Environment.GetEnvironmentVariable("MAPTOOL_TEST_GAMEPLAY_DATA");
        if (string.IsNullOrWhiteSpace(java) && string.IsNullOrWhiteSpace(classpath) && string.IsNullOrWhiteSpace(dataRoot))
        {
            Assert.Inconclusive("Offline Java callback boundary fixture has not been enabled.");
            return;
        }
        if (string.IsNullOrWhiteSpace(java) || string.IsNullOrWhiteSpace(classpath) || string.IsNullOrWhiteSpace(dataRoot))
        {
            Assert.Fail("All three offline Java callback fixture parameters are required.");
            return;
        }

        Assert.IsTrue(Path.IsPathFullyQualified(java) && File.Exists(java), "Explicit fixture Java executable required.");
        Assert.IsTrue(Path.IsPathFullyQualified(dataRoot) && Directory.Exists(dataRoot), "Explicit isolated data root required.");
        Assert.IsTrue(classpath.Split(Path.PathSeparator).All(path => Path.IsPathFullyQualified(path) &&
            (File.Exists(path) || Directory.Exists(path))), "Absolute fixture classpath required.");
        string data = Directory.CreateDirectory(Path.Combine(dataRoot, "mcp-callback-" + Guid.NewGuid().ToString("N"))).FullName;
        string profile = Directory.CreateDirectory(Path.Combine(data, "profile")).FullName;
        string roaming = Directory.CreateDirectory(Path.Combine(profile, "AppData", "Roaming")).FullName;
        string local = Directory.CreateDirectory(Path.Combine(profile, "AppData", "Local")).FullName;
        string temp = Directory.CreateDirectory(Path.Combine(data, "temp")).FullName;
        string windows = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        Assert.IsTrue(Path.IsPathFullyQualified(windows) && Directory.Exists(windows), "Windows directory required.");
        int ownerPrompts = 0;
        NativeAdapterProcess? fixtureAdapter = null;
        var checkedFixture = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);

        await RunMutationSessionAsync(() =>
        {
            var start = new ProcessStartInfo(java) { WorkingDirectory = dataRoot };
            foreach (string argument in new[]
            {
                "-Djava.awt.headless=true", "-Dmaptool.stageOne=true", "-Dmaptool.mcpObserver=true",
                "--add-opens=java.desktop/java.awt=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED",
                "-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory",
                "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
                $"-Disolated.root={dataRoot}", "-Disolated.mode=offline", $"-Duser.home={profile}", $"-Djava.io.tmpdir={temp}",
                $"-DMAPTOOL_DATADIR={data}", $"-DMAPTOOL_LOGDIR={Path.Combine(data, "logs")}",
                "-cp", classpath, "net.rptools.maptool.headless.NativeMutationIpcTests", "callback-boundary-stdio"
            })
                start.ArgumentList.Add(argument);
            // Use the same closed environment as the isolated campaign launcher.
            start.Environment.Clear();
            start.Environment["SystemRoot"] = windows;
            start.Environment["WINDIR"] = windows;
            start.Environment["SystemDrive"] = Path.GetPathRoot(windows)!.TrimEnd(Path.DirectorySeparatorChar);
            start.Environment["PATH"] = string.Join(Path.PathSeparator,
                Path.GetDirectoryName(java), Path.Combine(windows, "System32"), windows);
            start.Environment["USERPROFILE"] = profile;
            start.Environment["APPDATA"] = roaming;
            start.Environment["LOCALAPPDATA"] = local;
            start.Environment["TEMP"] = temp;
            start.Environment["TMP"] = temp;
            fixtureAdapter = new NativeAdapterProcess(start, message =>
            {
                if (message.GetProperty("event").GetString() == "callback_boundary_checked")
                    checkedFixture.TrySetResult(message.GetProperty("data"));
            });
            return fixtureAdapter;
        }, (_, _) =>
        {
            ownerPrompts++;
            return Task.FromResult(false);
        }, async (client, cancellation) =>
        {
            var status = await AwaitConnectedAsync(client, cancellation);
            Assert.IsTrue(status.GetProperty("passiveRuntimeReady").GetBoolean());
            Assert.IsFalse(status.GetProperty("executionReady").GetBoolean());
            Assert.AreEqual(MutationCampaignId, status.GetProperty("campaign").GetProperty("id").GetString());

            var before = Success(await client.CallToolAsync("get_encounter", MapArgument(MutationMapId), cancellationToken: cancellation));
            Assert.AreEqual(0, before.GetProperty("current").GetInt32());
            var tokens = Success(await client.CallToolAsync("list_tokens", MapArgument(MutationMapId), cancellationToken: cancellation));
            string library = tokens.GetProperty("tokens").EnumerateArray()
                .Single(token => token.GetProperty("name").GetString() == "Lib:CallbackBoundaryFixture")
                .GetProperty("id").GetString()!;
            var macros = Success(await client.CallToolAsync("list_token_macros",
                TokenArguments(MutationMapId, library), cancellationToken: cancellation));
            CollectionAssert.AreEquivalent(new[] { "onInitiativeChangeRequest", "onInitiativeChange", "onTokenMove" },
                macros.GetProperty("macros").EnumerateArray().Select(macro => macro.GetProperty("label").GetString()).ToArray());

            var args = MapArgument(MutationMapId);
            if (operation == "move_token")
            {
                args["tokenId"] = before.GetProperty("entries")[0].GetProperty("tokenId").GetString();
                args["to"] = new { cellX = 1, cellY = 1 };
            }
            if (!previewOnly) args["previewOnly"] = false;
            var forged = new Dictionary<string, object?>(args) { ["callbackApproved"] = true };
            Error(await client.CallToolAsync(operation, forged, cancellationToken: cancellation));
            await Assert.ThrowsExactlyAsync<McpProtocolException>(() =>
                client.CallToolAsync("approve_mutation", forged, cancellationToken: cancellation).AsTask());

            var denied = await client.CallToolAsync(operation, args, cancellationToken: cancellation);
            Error(denied);
            Assert.IsTrue(denied.StructuredContent.HasValue);
            var evidence = denied.StructuredContent.GetValueOrDefault();
            Assert.AreEqual("unsent", evidence.GetProperty("outcome").GetString());
            Assert.AreEqual("invalid_or_unavailable_evidence", evidence.GetProperty("reason").GetString());
            Assert.AreEqual(operation, evidence.GetProperty("operation").GetString());
            Assert.AreEqual(JsonValueKind.Null, evidence.GetProperty("summary").ValueKind);
            Assert.IsTrue(evidence.GetProperty("activityCursorReset").GetBoolean());

            var again = await client.CallToolAsync(operation, args, cancellationToken: cancellation);
            Error(again);
            Assert.AreEqual("authorization_unavailable", again.StructuredContent!.Value.GetProperty("reason").GetString());
            var after = Success(await client.CallToolAsync("get_encounter", MapArgument(MutationMapId), cancellationToken: cancellation));
            Assert.IsTrue(JsonElement.DeepEquals(before, after), "The read-only observer keeps the exact initiative state.");
            var afterTokens = Success(await client.CallToolAsync("list_tokens", MapArgument(MutationMapId), cancellationToken: cancellation));
            Assert.IsTrue(JsonElement.DeepEquals(tokens, afterTokens), "Native token summaries remain unchanged.");

            // Explicitly check the child's exit code before the ordinary session disposal.
            Assert.IsNotNull(fixtureAdapter);
            await fixtureAdapter.ShutdownAsync(cancellation);
        });

        Assert.AreEqual(0, ownerPrompts, "Vanilla authorization never reaches the owner prompt.");
        var report = await checkedFixture.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.AreEqual(1, report.GetProperty("prepared").GetInt32());
        Assert.AreEqual(1, report.GetProperty("cancelled").GetInt32());
        Assert.AreEqual(operation, report.GetProperty("operation").GetString());
    }
}
