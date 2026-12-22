#requires -Version 5.1
# Offline pathfinding proof of concept. No normal native runtime overlay is loaded.
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $UpstreamSource
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$upstream = (Resolve-Path -LiteralPath $UpstreamSource).Path
$isolated = Join-Path $PSScriptRoot 'src/isolatedPathfinding'
$java = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe')).Path
$javac = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe')).Path
$jar = Join-Path $repo 'MapTool-1.18.9.jar'
$expectedJar = '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9'
$utf8 = [Text.UTF8Encoding]::new($false)

if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -cne $expectedJar) {
    throw 'Unexpected pinned MapTool JAR'
}
# The upstream input may be a source archive. The normalized hashes identify
# exactly the pinned release files we compile.
$runRelative = 'artifacts/isolated-pathfinding/' + [Guid]::NewGuid().ToString('N')
$run = Join-Path $repo $runRelative
$classes = Join-Path $run 'classes'
$data = Join-Path $run 'data'
$logs = Join-Path $run 'logs'
$homeDir = Join-Path $run 'home'
$tempDir = Join-Path $run 'tmp'
$roaming = Join-Path $homeDir 'Roaming'
$local = Join-Path $homeDir 'Local'
New-Item -ItemType Directory -Path $classes, $data, $logs, $homeDir, $tempDir, $roaming, $local | Out-Null

. (Join-Path $PSScriptRoot 'PathPreviewBuild.ps1')
$sources = New-PathPreviewSources $repo $runRelative (Join-Path $upstream 'src/main/java')
function Invoke-PrivateJava([string] $Executable, [string[]] $Arguments, [string] $Phase, [int] $TimeoutMs) {
    $start = [Diagnostics.ProcessStartInfo]::new($Executable)
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.WorkingDirectory = $run
    # These arguments contain fixed flags and paths, never arbitrary shell text.
    # Windows PowerShell 5.1 lacks ProcessStartInfo.ArgumentList.
    $start.Arguments = ($Arguments | ForEach-Object {
        if ($_ -match '["\r\n]') { throw 'Invalid child process argument' }
        '"' + ($_ -replace '(\\+)$', '$1$1') + '"'
    }) -join ' '
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = $utf8
    $start.StandardErrorEncoding = $utf8
    # Credentials, classpath and JVM injection settings must not reach either child.
    $start.EnvironmentVariables.Clear()
    $windows = [Environment]::GetFolderPath('Windows')
    if (!$windows) { throw 'Windows directory unavailable' }
    $childEnvironment = @{
        SystemRoot = $windows
        WINDIR = $windows
        SystemDrive = [IO.Path]::GetPathRoot($windows).TrimEnd('\')
        PATH = ((Split-Path $java -Parent), (Join-Path $windows 'System32'), $windows) -join ';'
        USERPROFILE = $homeDir
        APPDATA = $roaming
        LOCALAPPDATA = $local
        TEMP = $tempDir
        TMP = $tempDir
    }
    foreach ($name in $childEnvironment.Keys) { $start.EnvironmentVariables[$name] = $childEnvironment[$name] }
    $child = [Diagnostics.Process]::new()
    $child.StartInfo = $start
    $started = $false
    try {
        if (!$child.Start()) { throw "Could not start $Phase" }
        $started = $true
        $child.StandardInput.Close()
        $stdout = $child.StandardOutput.ReadToEndAsync()
        $stderr = $child.StandardError.ReadToEndAsync()
        if (!$child.WaitForExit($TimeoutMs)) { throw "$Phase timed out. See $run" }
        $out = $stdout.GetAwaiter().GetResult()
        $err = $stderr.GetAwaiter().GetResult()
        [IO.File]::WriteAllText((Join-Path $logs "$Phase.stdout.log"), $out, $utf8)
        [IO.File]::WriteAllText((Join-Path $logs "$Phase.stderr.log"), $err, $utf8)
        if ($child.ExitCode -ne 0) { throw "$Phase failed with exit $($child.ExitCode). See $logs" }
        return $out
    } finally {
        if ($started -and !$child.HasExited) {
            $child.Kill()
            if (!$child.WaitForExit(5000)) { throw "$Phase did not exit. Run retained in $run" }
        }
        $child.Dispose()
    }
}

$version = Invoke-PrivateJava $javac @('-version') 'jdk-version' 15000
if ($version -notmatch '^javac 21(\.|\s|$)') { throw 'Java 21 JDK required' }
$classpath = "$classes;$jar"
$roots = @($sources, (Join-Path $isolated 'java'), (Join-Path $isolated 'test'), (Join-Path $isolated 'launcher'))
$files = @(Get-ChildItem -LiteralPath $roots -Recurse -File -Filter '*.java' | ForEach-Object FullName)
# Reuse just the isolated test JVM preferences and network tripwires. No host or stage-one overlay.
$files += @('IsolatedPreferencesFactory.java', 'IsolatedNetworkGuard.java') | ForEach-Object {
    Join-Path $PSScriptRoot "src/isolatedHost/java/$_"
}
$sourceList = Join-Path $run 'sources.args'
[IO.File]::WriteAllLines($sourceList, [string[]]($files | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }), $utf8)
$null = Invoke-PrivateJava $javac @('-proc:none', '-encoding', 'UTF-8', '-cp', $classpath, '-d', $classes, "@$sourceList") 'compile' 120000
Assert-NoStockWalkerClasses $classes
$logConfig = Join-Path $run 'log4j2.xml'
[IO.File]::WriteAllText($logConfig, '<Configuration status="OFF"><Appenders/><Loggers><Root level="off"/></Loggers></Configuration>', $utf8)
$vmArgs = @(
    '--add-opens=java.desktop/java.awt=ALL-UNNAMED', '--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED',
    '--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED', '--add-opens=java.base/java.util=ALL-UNNAMED',
    '--add-opens=java.base/java.lang=ALL-UNNAMED', '-Xlog:class+init=info:file=class-init.log',
    '-Djava.awt.headless=true', '-Dfile.encoding=UTF-8', "-Duser.home=$homeDir", "-Djava.io.tmpdir=$tempDir",
    "-DMAPTOOL_DATADIR=$data", "-DMAPTOOL_LOGDIR=$logs", "-Dlog4j.configurationFile=$logConfig",
    '-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory',
    '-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard',
    '-Disolated.mode=offline', "-Disolated.root=$run", "-Dmaptool.pathPreview.expectedJar=$jar", '-cp', $classpath,
    'net.rptools.maptool.client.walker.astar.IsolatedPathPreviewTests'
)
$result = Invoke-PrivateJava $java $vmArgs 'path-preview-tests' 90000
# Class initialization (as distinct from loading or linking) would invalidate
# the claim that this is a detached native route fixture.
$classLog = Join-Path $run 'class-init.log'
$initializedClasses = @(Get-Content -LiteralPath $classLog | ForEach-Object {
    if ($_ -match "Initializing '([^']+)'") { $Matches[1] }
})
$forbiddenClasses = @(
    'net/rptools/maptool/client/MapTool', 'net/rptools/maptool/client/MapToolClient',
    'net/rptools/maptool/server/MapToolServer', 'net/rptools/maptool/client/ui/MapToolFrame',
    'net/rptools/maptool/client/ui/zone/renderer/ZoneRenderer',
    'net/rptools/maptool/client/walker/astar/AbstractAStarWalker',
    'net/rptools/maptool/client/walker/astar/AStarSquareEuclideanWalker'
)
foreach ($forbidden in $forbiddenClasses) {
    if ($initializedClasses -ccontains $forbidden) { throw "Unexpected application class initialization: $forbidden" }
}
if ($initializedClasses -cnotcontains 'net/rptools/maptool/client/walker/astar/PreviewAStarSquareEuclideanWalker') {
    throw 'Preview-specific square walker did not initialize'
}
$marker = 'PASS isolated native pathfinding'
if (@($result -split '\r?\n' | Where-Object { $_ -ceq $marker }).Count -ne 1) {
    throw "The isolated pathfinding test did not report success. See $logs"
}
Write-Host $result.TrimEnd()
Write-Host "Offline isolated test artifacts: $run"
