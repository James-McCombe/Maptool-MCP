// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Diagnostics.CodeAnalysis;
using System.Globalization;
using System.IO.Pipelines;
using System.Runtime.CompilerServices;
using System.Runtime.ExceptionServices;
using System.Security.Cryptography;
using System.Text.Json;
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;
using ModelContextProtocol;
using ModelContextProtocol.Client;
using ModelContextProtocol.Protocol;

namespace MapTool.IsolatedEncounter;

internal static partial class Program
{
    private const string CampaignId = "A0000000000000000000000000000001";
    private const string MapId = "A0000000000000000000000000000002";
    private const string Writer = "mvp2e-writer";
    private static readonly string[] Actors = ["A0000000000000000000000000000003", "A0000000000000000000000000000004",
        "A0000000000000000000000000000007", "A0000000000000000000000000000008", "A0000000000000000000000000000009"];
    private static readonly int[] Budgets = [2, 1, 2, 1, 1];
    private const int CellSize = 50;
    private const int Steps = 20;
    private static string stage = "startup";
    private static int step;
    private static string outcome = "unsent";
    private static StreamWriter? report;

    private sealed class CheckFailure(int line) : Exception
    {
        public int Line { get; } = line;
    }

    private static void Require([DoesNotReturnIf(false)] bool condition, [CallerLineNumber] int line = 0)
    {
        if (!condition) throw new CheckFailure(line);
    }

    private static void WriteRecord(object value)
    {
        report!.WriteLine(JsonSerializer.Serialize(value));
        report.Flush();
    }

    private static string FailureCategory(Exception failure) => failure switch
    {
        CheckFailure or GameplayCheckFailure => "validation",
        McpProtocolException => "mcp_protocol",
        TimeoutException => "timeout",
        OperationCanceledException => "cancelled",
        ObjectDisposedException => "disposed",
        System.ComponentModel.Win32Exception => "win32",
        InvalidOperationException => "invalid_operation",
        IOException => "io",
        JsonException => "json",
        _ => "unexpected"
    };

    public static async Task<int> Main(string[] args)
    {
        // The test is deliberately unavailable as a general launcher or MCP server.
        using var deadline = new CancellationTokenSource(TimeSpan.FromMinutes(11));
        try
        {
            Require(OperatingSystem.IsWindows() && args is [] or ["gameplay"] or ["chase"] or ["framework"] or ["combined"] or ["linked"] or ["restricted"] && Environment.GetEnvironmentVariable("MAPTOOL_GM_PASSWORD") is null);
            bool gameplay = args is ["gameplay"];
            bool chase = args is ["chase"];
            bool restricted = args is ["restricted"];
            bool linked = args is ["linked"] || restricted;
            bool combined = args is ["combined"] || linked;
            bool framework = args is ["framework"] || combined;
            string root = Directory.GetCurrentDirectory();
            Require(IsIsolatedRoot(root));
            string reportPath = Path.Combine(root, "driver.jsonl");
            using var reportFile = new FileStream(reportPath, FileMode.CreateNew, FileAccess.Write, FileShare.Read);
            using var writer = new StreamWriter(reportFile);
            report = writer;
            try
            {
                stage = "launch_contract";
                var launch = await ReadLaunchAsync(root, gameplay, chase, framework, combined, linked, restricted, deadline.Token);
                using var host = Process.GetProcessById(launch.HostPid);
                Require(HostAlive(host, launch.Java));
                var restrictedEvidence = restricted ? new RestrictedEvidence() : null;
                if (restrictedEvidence is not null)
                {
                    var ready = ReadEvents(Path.Combine(launch.HostRoot, "host.jsonl")).Single(item => String(item, "type") == "ready");
                    restrictedEvidence.BindSchedule(ready.GetProperty("gameplaySchedule"));
                    Require(restrictedEvidence.MatchesHostReceipt(ready, 0, 0));
                }
                var approval = new FixtureApproval(host, launch.Java, launch.HostRoot);
                var fixture = gameplay ? new GameplayFixture(number =>
                {
                    Require(HostAlive(host, launch.Java));
                    var events = ReadEvents(Path.Combine(launch.HostRoot, "host.jsonl"));
                    Require(events.Length != 0 && String(events[^1], "type") == GameplayFixture.Phase(number) + "Armed" &&
                        Int(events[^1], "step") == number);
                }) : null;
                var pursuit = chase || framework ? new PursuitFixture(number =>
                {
                    Require(HostAlive(host, launch.Java));
                    var events = ReadEvents(Path.Combine(launch.HostRoot, "host.jsonl"));
                    Require(events.Length != 0 &&
                        String(events[^1], "type") == (number % 2 == 1 ? "moveArmed" : "nextArmed") &&
                        Int(events[^1], "step") == number);
                    if (restrictedEvidence is not null)
                        Require(restrictedEvidence.Authorizes(events[^1].GetProperty("gameplay"), number) &&
                            restrictedEvidence.MatchesHostReceipt(events[^1], 2, number - 1));
                }, framework, combined, linked, restrictedEvidence) : null;
                await RunSessionAsync(launch.Start, approval, fixture, pursuit, root, deadline.Token,
                    combined ? phase =>
                    {
                        Require(HostAlive(host, launch.Java));
                        var events = ReadEvents(Path.Combine(launch.HostRoot, "host.jsonl"));
                        Require(events.Length != 0 && String(events[^1], "type") == phase && Int(events[^1], "step") == 0);
                        int dataWrites = phase == "dataArmed" ? 0 : linked ? 2 : 1;
                        Require(Int(events[^1], "dataWrites") == dataWrites && Int(events[^1], "importedWrites") == dataWrites &&
                            Int(events[^1], "wireWrites") == dataWrites && Int(events[^1], "moveCount") == 0 &&
                            Int(events[^1], "nextCount") == 0 && Int(events[^1], "deltaCount") == 0 &&
                            String(events[^1], "zoneSha256") == String(events[0], "zoneSha256"));
                        if (linked) Require(JsonElement.DeepEquals(events[^1].GetProperty("mapSha256"), events[0].GetProperty("mapSha256")));
                        if (restrictedEvidence is not null)
                            Require(restrictedEvidence.MatchesHostReceipt(events[^1], dataWrites, 0));
                    } : null);
                WriteRecord(new { type = "stopped", approvals = pursuit?.Approvals ?? fixture?.Approvals ?? approval.Approvals });
                return 0;
            }
            catch (Exception failure)
            {
                WriteRecord(new { type = "failure", stage, category = FailureCategory(failure),
                    line = failure switch { CheckFailure check => check.Line, GameplayCheckFailure check => check.Line, _ => 0 },
                    step, outcome });
                return 1;
            }
            finally { report = null; }
        }
        catch (Exception) { return 1; }
    }

    private sealed record Launch(ProcessStartInfo Start, string Java, int HostPid, string HostRoot);

    private static bool CanonicalHex(string? value, int length, bool upper) => value is not null && value.Length == length &&
        value.All(c => c is >= '0' and <= '9' || (upper ? c is >= 'A' and <= 'F' : c is >= 'a' and <= 'f'));

    private static bool IsIsolatedRoot(string root)
    {
        const string prefix = "maptool-isolated-";
        var dir = new DirectoryInfo(root);
        var parent = dir.Parent;
        return dir.Exists && dir.FullName == root && (dir.Attributes & FileAttributes.ReparsePoint) == 0 &&
            dir.Name.StartsWith(prefix, StringComparison.Ordinal) && CanonicalHex(dir.Name[prefix.Length..], 32, false) &&
            parent is not null && (parent.Attributes & FileAttributes.ReparsePoint) == 0;
    }

    private static bool PlainPath(string path, bool directory)
    {
        if (!Path.IsPathFullyQualified(path) || Path.GetFullPath(path) != path || path.Any(char.IsControl)) return false;
        var attributes = File.GetAttributes(path);
        return (attributes & FileAttributes.ReparsePoint) == 0 && ((attributes & FileAttributes.Directory) != 0) == directory;
    }

    private static async Task<string> ReadLineAsync(CancellationToken cancellationToken, int timeoutSeconds = 50)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(timeoutSeconds));
        var line = await Console.In.ReadLineAsync(timeout.Token);
        Require(line is not null);
        return line!;
    }

    private static async Task<Launch> ReadLaunchAsync(string root, bool gameplay, bool chase, bool framework, bool combined, bool linked,
        bool restricted, CancellationToken cancellationToken)
    {
        var line = await ReadLineAsync(cancellationToken);
        Require(line.Length <= 32_768);
        using var document = JsonDocument.Parse(line);
        var json = document.RootElement;
        Require(json.ValueKind == JsonValueKind.Object && json.EnumerateObject().Count() == 5);
        var java = json.GetProperty("java").GetString()!;
        var hostRoot = json.GetProperty("hostRoot").GetString()!;
        int hostPid = json.GetProperty("hostPid").GetInt32();
        int port = json.GetProperty("port").GetInt32();
        Require(hostPid > 0 && port is >= 1 and <= 65535 && PlainPath(java, false) && Path.GetFileName(java) == "java.exe" &&
            IsIsolatedRoot(hostRoot) && hostRoot != root && Path.GetDirectoryName(hostRoot) == Path.GetDirectoryName(root));
        var hostReport = Path.Combine(hostRoot, "host.jsonl");
        Require(PlainPath(hostReport, false) && ReadEvents(hostReport).Any(item => String(item, "type") == "ready" &&
            String(item, "address") == "127.0.0.1" && Int(item, "port") == port && String(item, "hostName") == "mvp2e-host"));
        string client = Path.Combine(root, "client"), home = Path.Combine(client, "home"), temp = Path.Combine(client, "tmp"),
            data = Path.Combine(client, "data"), roaming = Path.Combine(home, "Roaming"), local = Path.Combine(home, "Local");
        foreach (var path in new[] { client, home, temp, data, roaming, local }) Require(PlainPath(path, true));
        Require(Environment.GetEnvironmentVariable("TEMP") == temp && Environment.GetEnvironmentVariable("TMP") == temp);
        string[] arguments = json.GetProperty("arguments").EnumerateArray().Select(item => item.GetString()!).ToArray();
        string[] prefix = [$"-DMAPTOOL_DATADIR={data}", $"-DMAPTOOL_LOGDIR={Path.Combine(data, "logs")}",
            $"-Duser.home={home}", $"-Djava.io.tmpdir={temp}",
            "-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory",
            "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard", "-Disolated.mode=client",
            $"-Disolated.root={root}", "-Dfile.encoding=UTF-8", "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
            $"-Dlog4j.configurationFile={Path.Combine(client, "log4j2.xml")}", $"-Disolated.port={port.ToString(CultureInfo.InvariantCulture)}",
            "-Djava.net.preferIPv4Stack=true", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
            "--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED", "--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED",
            "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED", "-cp"];
        var clientClass = restricted ? "IsolatedRestrictedClient" : linked ? "IsolatedLinkedClient" : combined ? "IsolatedCombinedClient" : framework ? "IsolatedFrameworkPursuitClient" : gameplay ? "IsolatedGameplayClient" : chase ? "IsolatedChaseClient" : "IsolatedEncounterClient";
        Require(arguments.Length == prefix.Length + 4 && arguments.Take(prefix.Length).SequenceEqual(prefix) &&
            arguments[^3] == "net.rptools.maptool.headless." + clientClass &&
            arguments[^2] == Path.Combine(root, "writer.jsonl") && arguments[^1] == "writer");
        Require(PlainPath(Path.Combine(client, "log4j2.xml"), false) && !File.Exists(arguments[^2]));
        string[] classPath = arguments[^4].Split(Path.PathSeparator);
        Require(classPath.Length > 2 && PlainPath(classPath[0], true) && Path.GetFileName(classPath[0]) == "classes");
        var buildDirectory = new DirectoryInfo(classPath[0]).Parent;
        // The supervisor launches the checked-in test project's normal build output.
        // Bind the adapter overlay to that same checkout instead of accepting another class directory.
        var repo = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "..", "..", "..", ".."));
        var overlayRoot = Path.Combine(repo, "artifacts", "isolated-host");
        Require(buildDirectory is not null && string.Equals(buildDirectory.Parent?.FullName, overlayRoot, StringComparison.OrdinalIgnoreCase) &&
            CanonicalHex(buildDirectory.Name, 32, false) &&
            File.Exists(Path.Combine(classPath[0], "net", "rptools", "maptool", "headless", clientClass + ".class")));
        Require(classPath[1] == Path.Combine(client, "MapTool-1.18.9.jar") && PlainPath(classPath[1], false));
        using (var jar = File.OpenRead(classPath[1]))
            Require(Convert.ToHexString(SHA256.HashData(jar)) == "23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9");
        string? dependencyDirectory = Path.GetDirectoryName(classPath[2]);
        Require(classPath.Skip(2).All(path => PlainPath(path, false) && Path.GetDirectoryName(path) == dependencyDirectory &&
            Path.GetExtension(path) == ".jar" && Path.GetFileName(path) != "MapTool.jar"));
        string password = await ReadLineAsync(cancellationToken);
        Require(CanonicalHex(password, 64, true));
        var start = new ProcessStartInfo(java) { UseShellExecute = false, WorkingDirectory = root, CreateNoWindow = true };
        foreach (string argument in arguments) start.ArgumentList.Add(argument);
        start.Environment.Clear();
        string windows = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        Require(!string.IsNullOrWhiteSpace(windows));
        start.Environment["SystemRoot"] = windows;
        start.Environment["WINDIR"] = windows;
        start.Environment["SystemDrive"] = Path.GetPathRoot(windows)!.TrimEnd('\\');
        start.Environment["PATH"] = string.Join(Path.PathSeparator, Path.GetDirectoryName(java), Path.Combine(windows, "System32"), windows);
        start.Environment["USERPROFILE"] = home;
        start.Environment["APPDATA"] = roaming;
        start.Environment["LOCALAPPDATA"] = local;
        start.Environment["TEMP"] = temp;
        start.Environment["TMP"] = temp;
        start.Environment["MAPTOOL_ISOLATED_WRITER_SECRET"] = password;
        return new(start, java, hostPid, hostRoot);
    }

    private static bool HostAlive(Process host, string java) => !host.HasExited &&
        string.Equals(host.MainModule?.FileName, java, StringComparison.OrdinalIgnoreCase);

    private static JsonElement[] ReadEvents(string path)
    {
        using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
        using var input = new StreamReader(stream);
        string text = input.ReadToEnd();
        // Ignore only an unfinished trailing line from the independent writer.
        string[] lines = text.Split('\n');
        return lines.Take(lines.Length - 1).Where(line => line.Length != 0)
            .Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray();
    }

    private static string? String(JsonElement element, string key) => element.GetProperty(key).GetString();
    private static int Int(JsonElement element, string key) => element.GetProperty(key).GetInt32();

    private sealed record Turn(int Number, string Actor, int StartX, int Y, int Destination, int Budget)
    {
        public int Index => Number % Actors.Length;
        public int Round => 1 + Number / Actors.Length;
    }

    private static Turn Plan(int number)
    {
        int actor = number % Actors.Length;
        int budget = Budgets[actor];
        int start = (actor == Actors.Length - 1 ? 8 : 0) + number / Actors.Length * budget;
        return new(number, Actors[actor], start, actor * 2, start + budget, budget);
    }

    private sealed class FixtureApproval(Process host, string java, string hostRoot)
    {
        private readonly object gate = new();
        private readonly HashSet<Guid> seen = [];
        private Guid? sessionId;
        private int expectedStep;
        private bool deny;
        public int Approvals { get; private set; }
        public int Denials { get; private set; }
        public int FailureLine { get; private set; }

        public void Expect(int requestedStep, bool denied)
        {
            lock (gate)
            {
                Require(expectedStep == 0 && FailureLine == 0);
                expectedStep = requestedStep;
                deny = denied;
            }
        }

        public void ConfirmFinished()
        {
            lock (gate)
            {
                if (FailureLine != 0) throw new CheckFailure(FailureLine);
                Require(expectedStep == 0);
            }
        }

        public Task<bool> RequestAsync(NativeMutationProposal proposal, CancellationToken cancellationToken)
        {
            lock (gate)
            {
                try
                {
                    Require(expectedStep is >= 1 and <= Steps && !cancellationToken.IsCancellationRequested && HostAlive(host, java));
                    Require(proposal.Id != Guid.Empty && proposal.SessionId != Guid.Empty && seen.Add(proposal.Id) &&
                        (sessionId is null || sessionId == proposal.SessionId));
                    sessionId = proposal.SessionId;
                    var scope = proposal.Scope;
                    Require(scope.CampaignId == CampaignId && scope.MapId == MapId && scope.CampaignGeneration == 1 &&
                        scope.PlayerName == Writer && scope.PolicyEpoch > 0 && !scope.InitiativePanelButtonsDisabled &&
                        !scope.InitiativeMovementLock && ServerPolicyDto.Parser.ParseFrom(scope.ServerPolicy).UsingAstarPathfinding);
                    Require(proposal.ExpiresAtEpochMillis > DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                    bool move = expectedStep % 2 == 1;
                    var plan = Plan((expectedStep - 1) / 2);
                    Require(proposal.Operation == (move ? "move_token" : "advance_initiative") && proposal.Target == (move ? plan.Actor : MapId));
                    if (move) VerifyMoveApproval(proposal, plan);
                    else VerifyNextApproval(proposal, plan);
                    if (!deny)
                    {
                        Require(expectedStep == Approvals + 1);
                        var events = ReadEvents(Path.Combine(hostRoot, "host.jsonl"));
                        Require(events.Length != 0 && String(events[^1], "type") == (move ? "moveArmed" : "nextArmed") &&
                            Int(events[^1], "step") == expectedStep);
                        Approvals++;
                    }
                    else
                    {
                        Require(Approvals == 0 && Denials == 0);
                        Denials++;
                    }
                    expectedStep = 0;
                    return Task.FromResult(!deny);
                }
                catch (Exception failure)
                {
                    FailureLine = failure is CheckFailure check ? check.Line : -1;
                    expectedStep = 0;
                    return Task.FromResult(false);
                }
            }
        }
    }

    private static void VerifyNextApproval(NativeMutationProposal proposal, Turn plan)
    {
        Require(proposal.Grid is null);
        var before = InitiativeListDto.Parser.ParseFrom(proposal.Expected);
        var after = InitiativeListDto.Parser.ParseFrom(proposal.Proposed);
        Require(before.ZoneId == MapId && before.Round == plan.Round && before.Current == plan.Index && before.Tokens.Count == Actors.Length && !before.HideNpc);
        for (int i = 0; i < Actors.Length; i++)
            Require(before.Tokens[i].TokenId == Actors[i] && !before.Tokens[i].Holding && before.Tokens[i].State == (17 - i).ToString(CultureInfo.InvariantCulture));
        var expected = before.Clone();
        expected.Current = (plan.Index + 1) % Actors.Length;
        expected.Round = plan.Round + (expected.Current == 0 ? 1 : 0);
        Require(expected.Equals(after));
    }

    private static void VerifyMoveApproval(NativeMutationProposal proposal, Turn plan)
    {
        Require(proposal.Grid is { Size: CellSize, OffsetX: 0, OffsetY: 0 });
        var before = TokenDto.Parser.ParseFrom(proposal.Expected);
        var after = TokenDto.Parser.ParseFrom(proposal.Proposed);
        Require(before.Id == plan.Actor && before.X == plan.StartX * CellSize && before.Y == plan.Y * CellSize && before.IsVisible &&
            before.Layer == "TOKEN" && before.SnapToGrid && before.SnapToScale && before.MacroProperties.Count == 0 && before.Width == CellSize && before.Height == CellSize);
        var path = new PathDto { PointType = PathDto.Types.PointType.CellPoint };
        for (int x = plan.StartX; x <= plan.Destination; x++) path.Cells.Add(new IntPointDto { X = x, Y = plan.Y });
        path.Waypoints.Add(path.Cells[0]);
        path.Waypoints.Add(path.Cells[^1]);
        var expected = before.Clone();
        expected.LastX = before.X;
        expected.LastY = before.Y;
        expected.X = plan.Destination * CellSize;
        expected.Y = plan.Y * CellSize;
        expected.LastPath = path;
        Require(expected.Equals(after));
    }

    private static async Task RunSessionAsync(ProcessStartInfo start, FixtureApproval approval, GameplayFixture? fixture,
        PursuitFixture? pursuit,
        string root, CancellationToken token, Action<string>? verifyCombinedHost = null)
    {
        int steps = pursuit?.OperationCount ?? (fixture is null ? Steps : GameplayFixture.Steps);
        int Approvals() => pursuit?.Approvals ?? fixture?.Approvals ?? approval.Approvals;
        var requests = new Pipe();
        var responses = new Pipe();
        var input = requests.Reader.AsStream();
        var output = responses.Writer.AsStream();
        var clientInput = requests.Writer.AsStream();
        var clientOutput = responses.Reader.AsStream();
        Process? java = null;
        McpClient? client = null;
        int starts = 0;
        bool combined = pursuit?.IsCombined == true;
        var adapterStarted = new TaskCompletionSource<NativeAdapterProcess>(TaskCreationOptions.RunContinuationsAsynchronously);
        var server = NativeMcpServer.RunWithMutationsAsync(input, output, () =>
        {
            Require(++starts == 1);
            var adapter = new NativeAdapterProcess(start);
            start.Environment.Remove("MAPTOOL_ISOLATED_WRITER_SECRET");
            try
            {
                java = Process.GetProcessById(adapter.ProcessId);
                // Retain a Windows process handle while the JVM is alive. A Process wrapper
                // acquired by PID alone may lose access to the exit code after the server has
                // shut down the child and released its independently owned handle.
                _ = java.SafeHandle;
                WriteRecord(new { type = "started", pid = adapter.ProcessId });
                if (combined) Require(adapterStarted.TrySetResult(adapter));
                return adapter;
            }
            catch (Exception)
            {
                adapter.DisposeAsync().AsTask().GetAwaiter().GetResult();
                throw;
            }
        }, pursuit?.Options ?? fixture?.Options ?? new(CampaignId, MapId, approval.RequestAsync), token,
            readinessTimeout: combined ? TimeSpan.FromMinutes(3) : null);

        ExceptionDispatchInfo? firstFailure = null;
        string? firstFailureStage = null;

        // Keep the first failure and its original stage. Every cleanup step still runs,
        // and a cleanup failure on an otherwise successful run is itself reported.
        void RecordFailure(Exception failure)
        {
            if (firstFailure is not null) return;
            firstFailure = ExceptionDispatchInfo.Capture(failure);
            firstFailureStage = stage;
        }

        async Task CleanupAsync(string cleanupStage, Func<Task> action)
        {
            stage = cleanupStage;
            try { await action(); }
            catch (Exception failure) { RecordFailure(failure); }
        }

        try
        {
            stage = "mcp_client_start";
            client = await McpClient.CreateAsync(new StreamClientTransport(clientInput, clientOutput), cancellationToken: token);
            if (combined)
            {
                Require(verifyCombinedHost is not null);
                using var precheckDeadline = CancellationTokenSource.CreateLinkedTokenSource(token);
                var prechecks = PrechecksAsync(client, approval, fixture, pursuit, root, precheckDeadline.Token);
                try
                {
                    if (await Task.WhenAny(adapterStarted.Task, prechecks) == prechecks)
                    {
                        await prechecks;
                        Require(false); // Gameplay cannot be ready before initialization.
                    }
                    var adapter = await adapterStarted.Task.WaitAsync(token);
                    stage = "combined_initialize";
                    Require(await ReadLineAsync(token, 120) == "INITIALIZE" && Approvals() == 0);
                    verifyCombinedHost("dataArmed");
                    await pursuit!.GrantRestrictedInitializationAsync(token);
                    outcome = "uncertain";
                    await CombinedGateAsync(adapter, "combined_initialize", "initialized", token);
                    WriteRecord(new { type = "initialized", approvals = Approvals() });
                    stage = "combined_confirm";
                    Require(await ReadLineAsync(token) == "CONFIRM" && Approvals() == 0);
                    verifyCombinedHost("dataVerified");
                    await CombinedGateAsync(adapter, "combined_confirm", "registered", token);
                    pursuit!.ConfirmRestrictedInitialization();
                    outcome = "verified";
                    await prechecks;
                }
                finally
                {
                    if (!prechecks.IsCompleted)
                    {
                        precheckDeadline.Cancel();
                        try { await prechecks; }
                        catch (Exception) when (precheckDeadline.IsCancellationRequested) { }
                    }
                    else if (prechecks.IsFaulted) _ = prechecks.Exception;
                }
            }
            else await PrechecksAsync(client, approval, fixture, pursuit, root, token);
            if (combined)
            {
                Require(pursuit!.PostDenialVerified);
                WriteRecord(new { type = "ready", approvals = Approvals(), postDenialVerified = pursuit.PostDenialVerified });
            }
            else WriteRecord(new { type = "ready", approvals = Approvals() });
            for (step = 1; step <= steps; step++)
            {
                stage = "wait_step";
                outcome = "unsent";
                Require(await ReadLineAsync(token) == $"STEP {step.ToString(CultureInfo.InvariantCulture)}");
                var stopwatch = Stopwatch.StartNew();
                if (pursuit is not null) await pursuit.ExecuteStepAsync(client, step, token);
                else if (fixture is null) await ExecuteStepAsync(client, approval, token);
                else
                {
                    stage = "gameplay_" + GameplayFixture.Phase(step);
                    try { await fixture.ExecuteStepAsync(client, step, token); }
                    finally { outcome = fixture.Outcome; }
                }
                stopwatch.Stop();
                Require(Approvals() == step && starts == 1);
                if (pursuit?.LastGameplay is { } gameplayEvidence)
                    WriteRecord(new { type = "verified", step, elapsedMs = (int)stopwatch.ElapsedMilliseconds,
                        approvals = pursuit.Approvals, disposition = outcome, movement = pursuit.LastMovement, gameplay = gameplayEvidence });
                else if (pursuit is not null)
                    WriteRecord(new { type = "verified", step, elapsedMs = (int)stopwatch.ElapsedMilliseconds,
                        approvals = pursuit.Approvals, disposition = outcome, movement = pursuit.LastMovement });
                else if (fixture is null)
                    WriteRecord(new { type = "verified", step, elapsedMs = (int)stopwatch.ElapsedMilliseconds, approvals = approval.Approvals });
                else
                    WriteRecord(new { type = "verified", step, elapsedMs = (int)stopwatch.ElapsedMilliseconds,
                        approvals = fixture.Approvals, disposition = outcome });
            }
            step = steps;
            stage = "wait_stop";
            Require(await ReadLineAsync(token) == "stop");
            if (pursuit is not null) await pursuit.VerifyStateAsync(client, steps, token);
            else if (fixture is null) await VerifyFinalAsync(client, token);
            else await fixture.VerifyStateAsync(client, steps, token);
            Require(Approvals() == steps && outcome == "verified");
        }
        catch (Exception failure)
        {
            pursuit?.RetireRestricted();
            RecordFailure(failure);
        }
        finally
        {
            if (client is { } connectedClient)
                await CleanupAsync("mcp_client_dispose", async () => await connectedClient.DisposeAsync());
            await CleanupAsync("mcp_pipe_close", async () => await clientInput.DisposeAsync());
            await CleanupAsync("mcp_server_completion", () => server.WaitAsync(TimeSpan.FromSeconds(20), token));
            if (java is not null)
            {
                var child = java;
                bool exited = false;
                await CleanupAsync("native_process_exit", async () =>
                {
                    try { await child.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(12)); }
                    catch (TimeoutException)
                    {
                        if (!child.HasExited) child.Kill(entireProcessTree: true);
                        await child.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5));
                        throw;
                    }
                    exited = true;
                });
                if (exited)
                    await CleanupAsync("native_exit_code", () =>
                    {
                        Require(child.ExitCode == 0);
                        return Task.CompletedTask;
                    });
                await CleanupAsync("native_process_dispose", () =>
                {
                    child.Dispose();
                    return Task.CompletedTask;
                });
            }
            foreach (var stream in new[] { clientOutput, clientInput, output, input })
                await CleanupAsync("mcp_stream_dispose", async () => await stream.DisposeAsync());
        }
        if (firstFailure is not null)
        {
            stage = firstFailureStage!;
            firstFailure.Throw();
        }
        stage = "writer_stop_report";
        var evidence = ReadEvents(Path.Combine(root, "writer.jsonl"));
        Require(evidence.Length != 0 && evidence.All(item => String(item, "type") != "failure"));
        var stopped = evidence[^1];
        Require(String(stopped, "type") == "stopped" && Int(stopped, "step") == steps && stopped.GetProperty("clientClosed").GetBoolean());
        if (pursuit?.IsRestricted == true)
        {
            Require(Int(stopped, "wireWrites") == 150 && Int(stopped, "movementWrites") == 10 &&
                Int(stopped, "initiativeWrites") == 10 && Int(stopped, "deltaWrites") == 102 &&
                Int(stopped, "fogWrites") == 6 && Int(stopped, "chatWrites") == 20 &&
                Int(stopped, "dataWrites") == 2 && Int(stopped, "callbackCalls") == 30 && stopped.GetProperty("registered").GetBoolean());
        }
        else if (pursuit?.IsLinked == true)
        {
            Require(Int(stopped, "wireWrites") == 8 && Int(stopped, "movementWrites") == 1 &&
                Int(stopped, "initiativeWrites") == 1 && Int(stopped, "deltaWrites") == 4 &&
                Int(stopped, "dataWrites") == 2 && Int(stopped, "callbackCalls") == 3 && stopped.GetProperty("registered").GetBoolean());
        }
        else if (combined)
        {
            Require(Int(stopped, "wireWrites") == 31 && Int(stopped, "movementWrites") == 10 &&
                Int(stopped, "initiativeWrites") == 10 && Int(stopped, "deltaWrites") == 10 &&
                Int(stopped, "dataWrites") == 1 && Int(stopped, "callbackCalls") == 30 && stopped.GetProperty("registered").GetBoolean());
        }
        else if (pursuit?.IsFramework == true)
        {
            Require(Int(stopped, "wireWrites") == 30 && Int(stopped, "movementWrites") == 10 &&
                Int(stopped, "initiativeWrites") == 10 && Int(stopped, "deltaWrites") == 10);
        }
        else
        {
            Require(Int(stopped, "wireWrites") == (fixture is null ? Steps : 5) &&
                Int(stopped, "movementWrites") == (fixture is null ? Steps / 2 : 4) &&
                Int(stopped, "initiativeWrites") == (fixture is null ? Steps / 2 : 1));
        }
    }

    private static async Task CombinedGateAsync(NativeAdapterProcess adapter, string operation, string phase, CancellationToken token)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(45));
        var response = await adapter.RequestAsync(operation, new { }, deadline.Token);
        Require(response.GetProperty("success").GetBoolean());
        var result = response.GetProperty("result");
        Require(result.EnumerateObject().Count() == 1 && String(result, "phase") == phase);
    }

    private static Dictionary<string, object?> MapArgs() => new() { ["mapId"] = MapId };
    private static Dictionary<string, object?> TokenArgs(string id) => new() { ["mapId"] = MapId, ["tokenId"] = id };
    private static Dictionary<string, object?> MoveArgs(string id, int x, int y) => new()
    {
        ["mapId"] = MapId, ["tokenId"] = id, ["to"] = new { cellX = x, cellY = y }
    };

    private static async Task<JsonElement> QueryAsync(McpClient client, string name, Dictionary<string, object?>? arguments, CancellationToken token, int timeoutSeconds = 45)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(timeoutSeconds));
        var result = await client.CallToolAsync(name, arguments, cancellationToken: timeout.Token);
        Require(result.IsError != true && result.StructuredContent.HasValue);
        return result.StructuredContent.GetValueOrDefault();
    }

    private static async Task<JsonElement> MutationAsync(McpClient client, string name, Dictionary<string, object?> arguments,
        string expected, string target, CancellationToken token, bool execution = false)
    {
        if (execution) outcome = "uncertain";
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(50));
        var result = await client.CallToolAsync(name, arguments, cancellationToken: timeout.Token);
        Require(result.StructuredContent.HasValue);
        var data = result.StructuredContent.GetValueOrDefault();
        string? disposition = String(data, "outcome");
        Require(disposition is "verified" or "unsent" or "uncertain" or "preview");
        if (execution) outcome = disposition!;
        Require(disposition == expected && (result.IsError == true) == (expected is "unsent" or "uncertain") &&
            String(data, "operation") == name && String(data, "mapId") == MapId && String(data, "target") == target &&
            data.GetProperty("activityCursorReset").ValueKind is JsonValueKind.True or JsonValueKind.False && data.GetRawText().Length < 4_000);
        return data;
    }

    private static async Task PrechecksAsync(McpClient client, FixtureApproval approval, GameplayFixture? fixture,
        PursuitFixture? pursuit,
        string root, CancellationToken token)
    {
        stage = "discovery";
        var tools = await client.ListToolsAsync(cancellationToken: token);
        Require(tools.Count == 21 && tools.Any(tool => tool.Name == "advance_initiative") && tools.Any(tool => tool.Name == "move_token"));
        stage = "native_ready";
        using (var ready = CancellationTokenSource.CreateLinkedTokenSource(token))
        {
            ready.CancelAfter(TimeSpan.FromSeconds(pursuit?.IsCombined == true ? 180 : 60));
            while (true)
            {
                var status = await QueryAsync(client, "get_status", null, ready.Token, pursuit?.IsCombined == true ? 180 : 45);
                if (status.GetProperty("connected").GetBoolean() && !status.GetProperty("synchronizing").GetBoolean())
                {
                    Require(String(status, "role") == "GM" && status.GetProperty("passiveRuntimeReady").GetBoolean() &&
                        !status.GetProperty("executionReady").GetBoolean() && String(status.GetProperty("campaign"), "id") == CampaignId);
                    break;
                }
                Require(String(status, "state") != "Disconnected");
                await Task.Delay(50, ready.Token);
            }
        }
        if (pursuit is not null)
        {
            await pursuit.WaitForRestrictedInitializationAsync(token);
            stage = "before_step";
            await pursuit.PrechecksAsync(client, token);
            var evidence = ReadEvents(Path.Combine(root, "writer.jsonl"));
            if (pursuit.IsCombined)
            {
                Require(evidence.Select(item => String(item, "type")).SequenceEqual(["ready", "initReady", "initialized", "registered"]));
                for (int index = 0; index < evidence.Length; index++)
                {
                    int dataWrites = index < 2 ? 0 : pursuit.IsLinked ? 2 : 1;
                    Require(Int(evidence[index], "wireWrites") == dataWrites && Int(evidence[index], "dataWrites") == dataWrites &&
                        Int(evidence[index], "deltaWrites") == 0 && Int(evidence[index], "callbackCalls") == 0 &&
                        evidence[index].GetProperty("registered").GetBoolean() == (dataWrites > 0));
                }
            }
            else
            {
                Require(evidence.Any(item => String(item, "type") == "ready") && evidence.All(item => Int(item, "wireWrites") == 0));
                if (pursuit.IsFramework) Require(evidence.All(item => Int(item, "deltaWrites") == 0));
            }
            return;
        }
        if (fixture is not null)
        {
            stage = "gameplay_prechecks";
            await fixture.PrechecksAsync(client, token);
            var evidence = ReadEvents(Path.Combine(root, "writer.jsonl"));
            Require(evidence.Any(item => String(item, "type") == "ready") && evidence.All(item => Int(item, "wireWrites") == 0));
            return;
        }
        await VerifyEncounterAsync(client, 0, token);
        for (int i = 0; i < Actors.Length; i++) await VerifyTokenAsync(client, Plan(i), false, token);
        stage = "rejected_arguments";
        var extra = MapArgs();
        extra["approved"] = true;
        var wrongScope = new Dictionary<string, object?> { ["mapId"] = CampaignId, ["previewOnly"] = false };
        Require((await client.CallToolAsync("advance_initiative", extra, cancellationToken: token)).IsError == true &&
            (await client.CallToolAsync("advance_initiative", wrongScope, cancellationToken: token)).IsError == true);
        try
        {
            await client.CallToolAsync("approve_mutation", extra, cancellationToken: token);
            Require(false);
        }
        catch (McpProtocolException) { }
        stage = "blocked_preview";
        var blocked = MoveArgs(Actors[0], -1, 0);
        var contact = await QueryAsync(client, "check_movement_segment", new()
        {
            ["mapId"] = MapId, ["from"] = new { tokenId = Actors[0] },
            ["to"] = new { cellX = -1, cellY = 0 }, ["mode"] = "sweep"
        }, token);
        Require(String(contact, "status") == "available" && contact.GetProperty("blocked").GetBoolean() &&
            contact.GetProperty("maskContacts").EnumerateArray().Any(mask => String(mask, "type") == "MBL" && mask.GetProperty("blocksMovement").GetBoolean()));
        var path = await QueryAsync(client, "preview_movement_path", blocked, token);
        Require(String(path, "status") == "exhausted");
        await MutationAsync(client, "move_token", blocked, "unsent", Actors[0], token);
        stage = "default_previews";
        var first = Plan(0);
        var movement = await MutationAsync(client, "move_token", MoveArgs(first.Actor, first.Destination, first.Y), "preview", first.Actor, token);
        VerifyMoveSummary(movement, first);
        var initiative = await MutationAsync(client, "advance_initiative", MapArgs(), "preview", MapId, token);
        VerifyNextSummary(initiative, first);
        stage = "denied_approval";
        approval.Expect(2, denied: true);
        var denied = MapArgs();
        denied["previewOnly"] = false;
        await MutationAsync(client, "advance_initiative", denied, "unsent", MapId, token, execution: true);
        approval.ConfirmFinished();
        Require(approval.Approvals == 0 && approval.Denials == 1);
        await VerifyEncounterAsync(client, 0, token);
        await VerifyTokenAsync(client, first, false, token);
        var reports = ReadEvents(Path.Combine(root, "writer.jsonl"));
        Require(reports.Any(item => String(item, "type") == "ready") && reports.All(item => Int(item, "wireWrites") == 0));
    }

    private static async Task ExecuteStepAsync(McpClient client, FixtureApproval approval, CancellationToken token)
    {
        bool move = step % 2 == 1;
        var plan = Plan((step - 1) / 2);
        stage = "before_step";
        await VerifyEncounterAsync(client, plan.Number, token);
        await VerifyTokenAsync(client, plan, !move, token);
        if (move)
        {
            stage = "path_preview";
            var args = MoveArgs(plan.Actor, plan.Destination, plan.Y);
            args["includeDetails"] = true;
            var path = await QueryAsync(client, "preview_movement_path", args, token);
            Require(String(path, "status") == "success" && Int(path, "stepCount") == plan.Budget &&
                path.GetProperty("distance").GetDouble() == 5 * plan.Budget && String(path, "detailsStatus") == "available");
            VerifyCells(path.GetProperty("cells"), plan);
            stage = "move_preview";
            VerifyMoveSummary(await MutationAsync(client, "move_token", MoveArgs(plan.Actor, plan.Destination, plan.Y), "preview", plan.Actor, token), plan);
            stage = "move_approval";
            approval.Expect(step, denied: false);
            args = MoveArgs(plan.Actor, plan.Destination, plan.Y);
            args["previewOnly"] = false;
            VerifyMoveSummary(await MutationAsync(client, "move_token", args, "verified", plan.Actor, token, execution: true), plan);
        }
        else
        {
            stage = "next_preview";
            VerifyNextSummary(await MutationAsync(client, "advance_initiative", MapArgs(), "preview", MapId, token), plan);
            stage = "next_approval";
            approval.Expect(step, denied: false);
            var args = MapArgs();
            args["previewOnly"] = false;
            VerifyNextSummary(await MutationAsync(client, "advance_initiative", args, "verified", MapId, token, execution: true), plan);
        }
        approval.ConfirmFinished();
        stage = "after_step";
        await VerifyEncounterAsync(client, plan.Number + (move ? 0 : 1), token);
        await VerifyTokenAsync(client, plan, true, token);
    }

    private static async Task VerifyEncounterAsync(McpClient client, int completedTurns, CancellationToken token)
    {
        var encounter = await QueryAsync(client, "get_encounter", MapArgs(), token);
        Require(String(encounter, "campaignId") == CampaignId && String(encounter, "mapId") == MapId &&
            Int(encounter, "round") == 1 + completedTurns / Actors.Length && Int(encounter, "current") == completedTurns % Actors.Length);
        var entries = encounter.GetProperty("entries");
        Require(entries.GetArrayLength() == Actors.Length);
        for (int i = 0; i < Actors.Length; i++) Require(Int(entries[i], "index") == i && String(entries[i], "tokenId") == Actors[i] &&
            !entries[i].GetProperty("holding").GetBoolean() && String(entries[i], "state") == (17 - i).ToString(CultureInfo.InvariantCulture));
    }

    private static async Task VerifyTokenAsync(McpClient client, Turn plan, bool moved, CancellationToken token)
    {
        int x = moved ? plan.Destination : plan.StartX;
        var actual = await QueryAsync(client, "get_token", TokenArgs(plan.Actor), token);
        Require(String(actual, "campaignId") == CampaignId && String(actual, "mapId") == MapId && String(actual, "tokenId") == plan.Actor &&
            Int(actual, "x") == x * CellSize && Int(actual, "y") == plan.Y * CellSize && actual.GetProperty("visible").GetBoolean() && String(actual, "layer") == "TOKEN");
        var footprint = await QueryAsync(client, "get_token_footprint", TokenArgs(plan.Actor), token);
        var occupied = footprint.GetProperty("occupiedCells");
        Require(String(footprint, "campaignId") == CampaignId && String(footprint, "mapId") == MapId && String(footprint, "tokenId") == plan.Actor &&
            String(occupied, "status") == "available" && Int(occupied, "count") == 1 && !occupied.GetProperty("truncated").GetBoolean());
        var cells = occupied.GetProperty("cells");
        Require(cells.GetArrayLength() == 1 && Int(cells[0], "x") == x && Int(cells[0], "y") == plan.Y);
    }

    private static void VerifyMoveSummary(JsonElement data, Turn plan)
    {
        var summary = data.GetProperty("summary");
        var before = summary.GetProperty("before");
        var after = summary.GetProperty("after");
        Require(Int(summary, "stepCount") == plan.Budget && Int(before, "cellX") == plan.StartX && Int(before, "cellY") == plan.Y &&
            Int(before, "x") == plan.StartX * CellSize && Int(before, "y") == plan.Y * CellSize && Int(after, "cellX") == plan.Destination &&
            Int(after, "cellY") == plan.Y && Int(after, "x") == plan.Destination * CellSize && Int(after, "y") == plan.Y * CellSize &&
            CanonicalHex(String(summary, "routeSha256"), 64, true) && summary.GetProperty("lastCells").GetArrayLength() == 0);
        VerifyCells(summary.GetProperty("firstCells"), plan);
    }

    private static void VerifyCells(JsonElement cells, Turn plan)
    {
        Require(cells.GetArrayLength() == plan.Budget + 1);
        for (int i = 0; i < cells.GetArrayLength(); i++) Require(Int(cells[i], "cellX") == plan.StartX + i && Int(cells[i], "cellY") == plan.Y);
    }

    private static void VerifyNextSummary(JsonElement data, Turn plan)
    {
        var summary = data.GetProperty("summary");
        var before = summary.GetProperty("before");
        var after = summary.GetProperty("after");
        int next = (plan.Index + 1) % Actors.Length;
        Require(Int(summary, "entryCount") == Actors.Length && Int(before, "round") == plan.Round && Int(before, "index") == plan.Index &&
            String(before, "tokenId") == plan.Actor && Int(after, "round") == plan.Round + (next == 0 ? 1 : 0) &&
            Int(after, "index") == next && String(after, "tokenId") == Actors[next]);
    }

    private static async Task VerifyFinalAsync(McpClient client, CancellationToken token)
    {
        stage = "final_state";
        await VerifyEncounterAsync(client, Steps / 2, token);
        for (int i = Actors.Length; i < Steps / 2; i++) await VerifyTokenAsync(client, Plan(i), true, token);
    }
}
