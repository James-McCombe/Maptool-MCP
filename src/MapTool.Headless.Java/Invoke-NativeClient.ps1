param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [ValidateSet('Build', 'Test', 'TestSemantic', 'TestDatastore', 'TestControlled', 'TestHarness', 'Run')] [string] $Action = 'Build',
    [string[]] $ClientArguments = @()
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$build = Join-Path $repo 'artifacts/native-headless'
$source = Join-Path $build 'upstream'
$classes = Join-Path $build 'classes'
$jar = Join-Path $repo 'MapTool-1.18.9.jar'
$patch = Join-Path $PSScriptRoot 'native-stage-one.patch'
$java = Join-Path $JavaHome 'bin/java.exe'
$javac = Join-Path $JavaHome 'bin/javac.exe'
$upstream = Join-Path $UpstreamSource 'src/main/java'
if ((Get-FileHash $jar -Algorithm SHA256).Hash -ne '23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9') {
    throw 'MapTool JAR does not match pinned provenance'
}
New-Item -ItemType Directory -Force $source, $classes | Out-Null
# Restore just the original files touched by the version-pinned patch.
Get-Content $patch | Where-Object { $_.StartsWith('--- a/') } | ForEach-Object {
    $relative = $_.Substring(6)
    $target = Join-Path $source $relative
    New-Item -ItemType Directory -Force (Split-Path $target) | Out-Null
    Copy-Item -LiteralPath (Join-Path $upstream $relative) -Destination $target -Force
    # The source archive may be checked out with Windows line endings.
    [IO.File]::WriteAllText($target, [IO.File]::ReadAllText($target).Replace("`r`n", "`n"), [Text.UTF8Encoding]::new($false))
}
Push-Location $repo
try {
    & git apply --no-index --directory=artifacts/native-headless/upstream $patch
    if ($LASTEXITCODE -ne 0) { throw 'Native patch failed to apply' }
} finally { Pop-Location }
$dependencies = @(Get-ChildItem -LiteralPath $MapToolApp -Filter '*.jar' | Where-Object Name -ne 'MapTool.jar' | ForEach-Object FullName)
$classpath = (@($classes, $jar) + $dependencies) -join ';'
$sources = @(Get-ChildItem $source, (Join-Path $PSScriptRoot 'src/main/java'), (Join-Path $PSScriptRoot 'src/test/java') -Recurse -Filter '*.java' | ForEach-Object FullName)
& $javac '-proc:none' '-encoding' 'UTF-8' '-cp' $classpath '-d' $classes @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
if ($Action -eq 'Build') { return }
# Use a fresh isolated data directory per process. Never use the human GM's home.
$data = Join-Path $build ('session-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $data | Out-Null
$vm = @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$data/logs", '-cp', $classpath)
if ($Action -eq 'Test') {
    & $java @vm net.rptools.maptool.headless.StageOneTests
    if ($LASTEXITCODE -ne 0) { throw "Java unit tests failed with exit code $LASTEXITCODE" }
    foreach ($scenario in @('unknown', 'malformed', 'selection', 'macros', 'game-data')) {
        & $java @vm net.rptools.maptool.headless.StageOneTests $scenario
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
if ($Action -eq 'Run') {
    & $java @vm net.rptools.maptool.headless.StageOne @ClientArguments
}
if ($LASTEXITCODE -ne 0) { throw "Java process failed with exit code $LASTEXITCODE" }
