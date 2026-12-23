# SPDX-License-Identifier: AGPL-3.0-or-later
# Invoked by Invoke-NativeClient.ps1 after compiling the pinned adapter and tests.
param(
    [Parameter(Mandatory)] [string] $JavaExe,
    [Parameter(Mandatory)] [string] $ClassPath,
    [switch] $WithMcp,
    [switch] $IsolatedBoundaryOnly
)
$ErrorActionPreference = 'Stop'
# Import the established empty-stage, process, JVM guard and cleanup helpers only.
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
$gameplayBuild = [pscustomobject]@{ JavaExe = $JavaExe; ClassPath = $ClassPath }

function Test-GameplayScenario([string] $Class, [string] $Case, [string] $Marker) {
    $stage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $child = $null
    try {
        $caseArgs = @()
        if ($Case) { $caseArgs = @($Case) }
        # The existing rehearsal mode is headless, with a private pinned JAR,
        # in-memory preferences, a minimal environment and an offline network guard.
        $child = Start-IsolatedJava $gameplayBuild $stage 'rehearsal' "net.rptools.maptool.headless.$Class" $caseArgs
        $child.Process.StandardInput.Close()
        if (!$child.Process.WaitForExit(60000)) { throw "Offline fixture timed out: $Class $Case" }
        $output = $child.Output.GetAwaiter().GetResult()
        $passed = @($output -split '\r?\n' | Where-Object { $_ -ceq $Marker })
        if ($child.Process.ExitCode -ne 0 -or $passed.Count -ne 1) {
            $diagnostics = $child.Error.GetAwaiter().GetResult()
            $frame = if ($diagnostics -cmatch '\((NativeGameplay[A-Za-z]+\.java:[0-9]+)\)') { $Matches[1] }
            throw "Offline fixture failed: $Class $Case (exit $($child.Process.ExitCode), $frame)"
        }
        Write-Host $Marker
    } finally {
        if ($child) {
            Stop-IsolatedChild $child $false
            $child.Process.Dispose()
        } elseif ($stage.ActiveProcess -and !$stage.ActiveProcess.HasExited) {
            throw 'Retaining fixture directory because the owned test process did not exit'
        }
        Remove-IsolatedCampaignStage $stage.Root $stage.Parent
    }
}

function Test-GameplayMcpBoundary {
    $stage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $priorJava = $env:MAPTOOL_TEST_GAMEPLAY_JAVA
    $priorClasspath = $env:MAPTOOL_TEST_GAMEPLAY_CLASSPATH
    $priorData = $env:MAPTOOL_TEST_GAMEPLAY_DATA
    try {
        # Reuse the private JAR preparation. The C# test owns the child processes
        # and launches only the fixed stdio fixture with the same offline guard.
        $launch = New-IsolatedJavaLaunch $gameplayBuild $stage 'rehearsal' 'net.rptools.maptool.headless.NativeMutationIpcTests' @('callback-boundary-stdio')
        $env:MAPTOOL_TEST_GAMEPLAY_JAVA = $launch.Start.FileName
        $env:MAPTOOL_TEST_GAMEPLAY_CLASSPATH = $launch.JavaArguments[[array]::IndexOf($launch.JavaArguments, '-cp') + 1]
        $env:MAPTOOL_TEST_GAMEPLAY_DATA = $stage.Root
        $project = Join-Path $PSScriptRoot '../../tests/MapTool.Protocol.Tests/MapTool.Protocol.Tests.csproj'
        $filter = 'FullyQualifiedName~CallbackHooksStayOutsideVanillaMcpAuthority'
        $expected = 4
        if ($IsolatedBoundaryOnly) {
            $filter += '|FullyQualifiedName~CallbackGameplayThroughIsolatedMcp'
            $expected += 3
        }
        & dotnet test $project -c Release --no-restore -m:1 --filter $filter `
            --results-directory $stage.Root --logger 'trx;LogFileName=gameplay.trx'
        if ($LASTEXITCODE -ne 0) { throw 'Offline MCP callback boundary checks failed' }
        $report = [xml](Get-Content -LiteralPath (Join-Path $stage.Root 'gameplay.trx') -Raw)
        $counts = $report.TestRun.ResultSummary.Counters
        if ($counts.total -ne "$expected" -or $counts.passed -ne "$expected") {
            throw "All $expected selected callback checks must run and pass"
        }
    } finally {
        $env:MAPTOOL_TEST_GAMEPLAY_JAVA = $priorJava
        $env:MAPTOOL_TEST_GAMEPLAY_CLASSPATH = $priorClasspath
        $env:MAPTOOL_TEST_GAMEPLAY_DATA = $priorData
        Remove-IsolatedCampaignStage $stage.Root $stage.Parent
    }
}

if ($IsolatedBoundaryOnly) { Test-GameplayMcpBoundary; return }
Test-GameplayScenario 'NativeGameplayAuthorityTests' '' 'PASS offline gameplay callback approval and effect verification'
foreach ($case in @('empty', 'no-handler', 'allow', 'veto', 'multiple-allow', 'multiple-veto',
        'request-error', 'request-assert', 'request-abort', 'veto-abort', 'commit-error', 'commit-abort',
        'wrap-decoy', 'initial', 'authority-allow', 'authority-deny', 'authority-veto', 'authority-failure',
        'authority-wrong-map', 'wrap-correct', 'read-next', 'wrap-read', 'initial-read')) {
    Test-GameplayScenario 'NativeGameplayInitiativeTests' $case "PASS synthetic initiative $case"
}
foreach ($case in @('no-handler', 'allow', 'veto', 'pit', 'pit-then-next', 'pit-off-path', 'pit-stale', 'pit-reset-mismatch',
        'pit-map-drift', 'pit-selection-drift', 'pit-prefix-map-drift', 'pit-prefix-denied', 'pit-prefix-mismatch',
        'frame-query-closed', 'frame-query-rejected', 'frame-query-arity', 'frame-query-reserved')) {
    Test-GameplayScenario 'NativeGameplayMovementTests' $case "PASS offline native movement $case"
}
Test-GameplayScenario 'NativeGameplayFogTests' '' 'PASS offline native gameplay fog model effects'
foreach ($case in @('success', 'pre-write-reject', 'reordered-json', 'dispatch-error', 'post-command-error')) {
    Test-GameplayScenario 'NativeGameplayReadinessTests' $case "PASS first-write $case"
}
if ($WithMcp) { Test-GameplayMcpBoundary }
