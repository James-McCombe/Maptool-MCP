param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [ValidateSet('Build', 'Test', 'TestMutationSafety', 'TestInitiativeAdvance', 'TestTokenMovement', 'TestGameplay',
        'TestPathfinding', 'TestSemantic', 'TestDatastore', 'TestControlled', 'TestHarness',
        'TestLauncher', 'ExportProbe', 'LiveObserve', 'LiveRun', 'LiveVerify', 'Run')] [string] $Action = 'Build',
    [string[]] $ClientArguments = @()
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$buildPath = 'artifacts/native-headless'
$livePhases = @{ LiveObserve = 'observe'; LiveRun = 'run'; LiveVerify = 'verify' }
$livePhase = $livePhases[$Action]
$restrictedOffline = $Action -in @('TestMutationSafety', 'TestInitiativeAdvance', 'TestTokenMovement', 'TestGameplay', 'TestLauncher', 'ExportProbe')
$liveRoot = Join-Path $repo "$buildPath/live-probe"
if ($livePhase) {
    # Never let client arguments expand to Java argument files or select an internal child mode.
    if (!$ClientArguments.Count -or ($ClientArguments | Where-Object { $_ -match '^@' })) {
        throw 'Explicit restricted probe arguments required'
    }
} elseif ($restrictedOffline -and $ClientArguments.Count) {
    throw 'The offline checks and fixed probe export accept no client arguments'
}
$restrictedBuild = $livePhase -or $restrictedOffline
if ($restrictedBuild) {
    # Do not load stale classes from a previous adapter or fixture build.
    $buildPath += '/probe-' + [Guid]::NewGuid().ToString('N')
}
$build = Join-Path $repo $buildPath
$source = Join-Path $build 'upstream'
$classes = Join-Path $build 'classes'
$jar = Join-Path $repo 'MapTool-1.18.9.jar'
$patch = Join-Path $PSScriptRoot 'native-stage-one.patch'
$java = Join-Path $JavaHome 'bin/java.exe'
$javac = Join-Path $JavaHome 'bin/javac.exe'
$upstream = (Resolve-Path -LiteralPath (Join-Path $UpstreamSource 'src/main/java')).Path
if ((Get-FileHash $jar -Algorithm SHA256).Hash -ne '23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9') {
    throw 'MapTool JAR does not match pinned provenance'
}
New-Item -ItemType Directory -Force $source, $classes | Out-Null
. (Join-Path $PSScriptRoot 'PathPreviewBuild.ps1')
Assert-NoStockWalkerClasses $classes
# Restore just the original files touched by the version-pinned patch.
$sourceHash = if ($restrictedBuild) { [System.Security.Cryptography.IncrementalHash]::CreateHash('SHA256') }
try {
    Get-Content $patch | Where-Object { $_.StartsWith('--- a/') } | ForEach-Object {
        $relative = $_.Substring(6)
        $target = Join-Path $source $relative
        New-Item -ItemType Directory -Force (Split-Path $target) | Out-Null
        # Hash the exact normalized UTF-8 inputs in patch order, including extracted source trees.
        $content = [IO.File]::ReadAllText((Join-Path $upstream $relative)).Replace("`r`n", "`n")
        $bytes = [Text.Encoding]::UTF8.GetBytes($content)
        if ($sourceHash) { $sourceHash.AppendData($bytes) }
        [IO.File]::WriteAllBytes($target, $bytes)
    }
    if ($sourceHash -and [BitConverter]::ToString($sourceHash.GetHashAndReset()).Replace('-', '') -ne
            '8F80CA8E5D5C3CDDBFC4DB26F0BAF104B0408413289642A850CB381D87C85E4C') {
        throw 'Probe overlay inputs do not match the pinned MapTool source'
    }
} finally { if ($sourceHash) { $sourceHash.Dispose() } }
Push-Location $repo
try {
    & git apply --no-index "--directory=$buildPath/upstream" $patch
    if ($LASTEXITCODE -ne 0) { throw 'Native patch failed to apply' }
} finally { Pop-Location }
$dependencies = @(Get-ChildItem -LiteralPath $MapToolApp -Filter '*.jar' | Where-Object Name -ne 'MapTool.jar' | ForEach-Object FullName)
$classpath = (@($classes, $jar) + $dependencies) -join ';'
$previewSources = New-PathPreviewSources $repo $buildPath $upstream
$sourceRoots = @($source, $previewSources) + @('src/main/java', 'src/test/java',
    'src/isolatedPathfinding/java', 'src/isolatedPathfinding/test' | ForEach-Object { Join-Path $PSScriptRoot $_ })
$sources = @(Get-ChildItem -LiteralPath $sourceRoots -Recurse -File -Filter '*.java' | ForEach-Object FullName)
# Compile just the existing test JVM tripwires used by the socket-free gameplay fixtures.
$sources += @('IsolatedPreferencesFactory.java', 'IsolatedNetworkGuard.java') | ForEach-Object {
    Join-Path $PSScriptRoot "src/isolatedHost/java/$_"
}
# Use a source argument file to keep all native and preview paths within Windows command limits.
$sourceList = Join-Path $build ('sources-' + [Guid]::NewGuid().ToString('N') + '.args')
[IO.File]::WriteAllLines($sourceList, [string[]]($sources | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }), [Text.UTF8Encoding]::new($false))
& $javac '-proc:none' '-encoding' 'UTF-8' '-cp' $classpath '-d' $classes "@$sourceList"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Assert-NoStockWalkerClasses $classes
if ($Action -eq 'Build') { return }
# Use a fresh isolated data directory per process. Never use the human GM's home.
$data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $data | Out-Null
$vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
if ($Action -eq 'Test') {
    & $java @vm net.rptools.maptool.headless.StageOneTests
    if ($LASTEXITCODE -ne 0) { throw "Java unit tests failed with exit code $LASTEXITCODE" }
    foreach ($scenario in @('unknown', 'malformed', 'selection', 'macros', 'creature', 'spatial', 'distances', 'obstruction', 'vision', 'game-data', 'activity', 'activity-properties', 'chat', 'chat-observer')) {
        # Pinned MapTool's XStream footprint tables require these same two JVM
        # options as its stock desktop launcher when deserializing native sizes.
        $scenarioVm = if ($scenario -in @('spatial', 'distances', 'obstruction', 'vision')) {
            @('--add-opens=java.base/java.util=ALL-UNNAMED', '--add-opens=java.desktop/java.awt=ALL-UNNAMED') + $vm
        } elseif ($scenario -eq 'chat-observer') {
            @('-Dmaptool.mcpObserver=true') + $vm
        } else { $vm }
        & $java @scenarioVm net.rptools.maptool.headless.StageOneTests $scenario
        if ($LASTEXITCODE -ne 0) { throw "Java scenario failed: $scenario" }
    }
    & $java @vm net.rptools.maptool.headless.LifecycleTests
    if ($LASTEXITCODE -ne 0) { throw "Java lifecycle tests failed with exit code $LASTEXITCODE" }
    & $java @vm net.rptools.maptool.headless.NativeLibraryAssetTests
    if ($LASTEXITCODE -ne 0) { throw "Java library preparation tests failed: $LASTEXITCODE" }
    $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory $data | Out-Null
    $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
    & $java @vm net.rptools.maptool.headless.NativeLibraryAssetTests 'replace-ungranted'
    if ($LASTEXITCODE -ne 0) { throw "Java ungranted replacement tests failed: $LASTEXITCODE" }
    foreach ($scenario in @('absent-namespace', 'absent-flag', 'true-flag', 'false-flag')) {
        $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $data | Out-Null
        $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
        & $java @vm net.rptools.maptool.headless.NativeRegistrationTests $scenario
        if ($LASTEXITCODE -ne 0) { throw "Java registration scenario failed: $scenario" }
    }
    foreach ($scenario in @('prepared-cancel', 'ready', 'js-failure', 'mts-failure', 'exec-rejected', 'deferred-exec', 'cancel-js', 'replace-mts', 'stale-reference', 'timeout-return', 'timeout-finish', 'timeout')) {
        $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $data | Out-Null
        $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
        & $java @vm net.rptools.maptool.headless.NativeRegistrationLifecycleTests $scenario
        if ($LASTEXITCODE -ne 0) { throw "Java registration lifecycle scenario failed: $scenario" }
    }
}
if ($Action -in @('Test', 'TestMutationSafety')) {
    # Use a separate JVM for the synthetic refresh and authorization fixtures.
    $mutationData = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory $mutationData | Out-Null
    & $java '-Djava.awt.headless=true' '-Dmaptool.stageOne=true' '-Dmaptool.mcpObserver=true' `
        "-DMAPTOOL_DATADIR=$mutationData" "-DMAPTOOL_LOGDIR=$mutationData/logs" `
        '-cp' $classpath net.rptools.maptool.headless.NativeMutationTests
    if ($LASTEXITCODE -ne 0) { throw "Offline mutation safety tests failed: $LASTEXITCODE" }
    foreach ($scenario in @('approval', 'missing-advertisement')) {
        $ipcData = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $ipcData | Out-Null
        $scenarioArgs = @()
        if ($scenario -ne 'approval') { $scenarioArgs = @($scenario) }
        & $java '-Djava.awt.headless=true' '-Dmaptool.stageOne=true' '-Dmaptool.mcpObserver=true' `
            '--add-opens=java.desktop/java.awt=ALL-UNNAMED' '--add-opens=java.base/java.util=ALL-UNNAMED' `
            "-DMAPTOOL_DATADIR=$ipcData" "-DMAPTOOL_LOGDIR=$ipcData/logs" `
            '-cp' $classpath net.rptools.maptool.headless.NativeMutationIpcTests @scenarioArgs
        if ($LASTEXITCODE -ne 0) { throw "Offline mutation IPC test failed: $scenario" }
    }
}
if ($Action -in @('Test', 'TestInitiativeAdvance')) {
    # Each terminal verification failure retires the native session for the life of the JVM.
    $parity = Join-Path $repo 'tests/fixtures/native-initiative-1.18.9.txt'
    foreach ($scenario in @('advance', 'disconnect')) {
        $initiativeData = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $initiativeData | Out-Null
        $scenarioArgs = @()
        if ($scenario -eq 'disconnect') { $scenarioArgs = @('disconnect') }
        & $java '-Djava.awt.headless=true' '-Dmaptool.stageOne=true' '-Dmaptool.mcpObserver=true' `
            "-DMAPTOOL_DATADIR=$initiativeData" "-DMAPTOOL_LOGDIR=$initiativeData/logs" `
            "-Dmaptool.initiativeParityFixture=$parity" '-cp' $classpath `
            net.rptools.maptool.headless.NativeInitiativeSessionTests @scenarioArgs
        if ($LASTEXITCODE -ne 0) { throw "Offline initiative scenario failed: $scenario" }
    }
}
if ($Action -in @('Test', 'TestTokenMovement')) {
    # Reuse the native preview's JVM settings. Each terminal outcome needs a fresh coordinator.
    foreach ($scenario in @('move', 'disconnect')) {
        $movementData = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $movementData | Out-Null
        & $java '--add-opens=java.desktop/java.awt=ALL-UNNAMED' '--add-opens=java.base/java.util=ALL-UNNAMED' `
            '-Djava.awt.headless=true' '-Dmaptool.stageOne=true' '-Dmaptool.mcpObserver=true' `
            "-DMAPTOOL_DATADIR=$movementData" "-DMAPTOOL_LOGDIR=$movementData/logs" `
            '-cp' $classpath net.rptools.maptool.headless.NativeMovementSessionTests $scenario
        if ($LASTEXITCODE -ne 0) { throw "Offline token movement scenario failed: $scenario" }
    }
}
if ($Action -in @('Test', 'TestGameplay')) {
    # The integrated Java suite stays independent of .NET. The focused action
    # additionally exercises the MCP client against the actual offline Java process.
    & (Join-Path $PSScriptRoot 'OfflineGameplayTests.ps1') -JavaExe $java -ClassPath $classpath -WithMcp:($Action -eq 'TestGameplay')
}
if ($Action -in @('Test', 'TestPathfinding')) {
    foreach ($testClass in @('net.rptools.maptool.client.walker.astar.PathPreviewTests',
            'net.rptools.maptool.headless.NativePathPreviewTests')) {
        $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $data | Out-Null
        $vm = @('--add-opens=java.desktop/java.awt=ALL-UNNAMED', '--add-opens=java.base/java.util=ALL-UNNAMED',
            '-Djava.awt.headless=true', '-Dmaptool.stageOne=true',
            "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
        if ($testClass -eq 'net.rptools.maptool.headless.NativePathPreviewTests') {
            $vm = @('-Dmaptool.mcpObserver=true') + $vm
        } else {
            # The standalone route fixtures deserialize a constant synthetic token literal.
            $vm = @('--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED', '--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED',
                '--add-opens=java.base/java.lang=ALL-UNNAMED', "-Dmaptool.pathPreview.expectedJar=$jar") + $vm
        }
        & $java @vm $testClass
        if ($LASTEXITCODE -ne 0) { throw "Java pathfinding tests failed: $testClass" }
    }
}
if ($Action -in @('Test', 'TestSemantic')) {
    foreach ($scenario in @('semantic', 'untrusted-selection', 'untrusted-macro', 'presentation', 'pending-form', 'external-html', 'outbound-chat', 'input', 'undefined', 'unsupported-ui', 'parser-error')) {
        $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $data | Out-Null
        $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
        & $java @vm net.rptools.maptool.headless.NativeSemanticTests $scenario
        if ($LASTEXITCODE -ne 0) { throw "Java semantic adapter scenario failed: $scenario" }
    }
}
if ($Action -in @('Test', 'TestDatastore')) {
    foreach ($scenario in @('data-rejected', 'data-delayed', 'lib-rejected', 'data-conversion', 'lib-conversion', 'data-asset', 'lib-asset', 'missing-namespace', 'js-caught', 'js-caught-conversion', 'helper-sequential', 'helper-timeout')) {
        $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $data | Out-Null
        $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
        & $java @vm net.rptools.maptool.headless.NativeDatastoreTests $scenario
        if ($LASTEXITCODE -ne 0) { throw "Java datastore completion scenario failed: $scenario" }
    }
}
if ($Action -in @('Test', 'TestControlled')) {
    $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory $data | Out-Null
    $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
    & $java @vm net.rptools.maptool.headless.NativeControlledTests
    if ($LASTEXITCODE -ne 0) { throw "Java controlled registration supervisor failed: $LASTEXITCODE" }
}
if ($Action -in @('Test', 'TestHarness')) {
    # Deliberately omit client arguments. These cases use an in-memory server script only.
    & $java @vm net.rptools.maptool.headless.NativeConnectedHarness
    if ($LASTEXITCODE -ne 0) { throw "Offline connected harness failed: $LASTEXITCODE" }
}
if ($Action -in @('Test', 'TestLauncher')) {
    foreach ($testClass in @('NativeProbeExporterTests', 'NativeLiveLauncherTests')) {
        $data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory $data | Out-Null
        $vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
        & $java @vm "net.rptools.maptool.headless.$testClass"
        if ($LASTEXITCODE -ne 0) { throw "Offline $testClass failed: $LASTEXITCODE" }
    }
}
if ($Action -eq 'ExportProbe') {
    & $java @vm net.rptools.maptool.headless.NativeProbeExporter
}
if ($livePhase) {
    # Each separately authorized action supervises exactly one isolated session.
    & $java @vm "-Dmaptool.liveRoot=$liveRoot" net.rptools.maptool.headless.NativeLiveLauncher $livePhase @ClientArguments
}
if ($Action -eq 'Run') {
    & $java @vm net.rptools.maptool.headless.StageOne @ClientArguments
}
if ($LASTEXITCODE -ne 0) { throw "Java process failed with exit code $LASTEXITCODE" }
