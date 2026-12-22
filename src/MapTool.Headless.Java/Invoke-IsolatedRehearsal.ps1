# One explicitly authorized, socket-free rehearsal against a fresh copy of the saved state.
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [ValidateSet('TestCampaign.cmpgn','pf2eTestCampaign.cmpgn')] [string] $CompareHostCopy
)
$ErrorActionPreference = 'Stop'
$build = & (Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1') -JavaHome $JavaHome -MapToolApp $MapToolApp -UpstreamSource $UpstreamSource -Rehearsal
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
$fixtures = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$name = if ($CompareHostCopy) { $CompareHostCopy } else { 'pf2eTestCampaign.cmpgn' }
$main = if ($CompareHostCopy) { 'HostCopyCheck' } else { 'Pf2eRehearsal' }
$stage = New-IsolatedCampaignStage $fixtures $name ([IO.Path]::GetTempPath())
try {
    Invoke-IsolatedPreflight $build $stage
    $report = Join-Path $stage.Root 'rehearsal.json'
    $child = Start-IsolatedJava $build $stage 'rehearsal' "net.rptools.maptool.headless.$main" @($stage.Copy, $report)
    try {
        $child.Process.StandardInput.Close()
        if (!$child.Process.WaitForExit(100000)) { throw 'Rehearsal timed out. Outcome uncertain.' }
        if (!(Test-Path -LiteralPath $report -PathType Leaf)) { throw 'No rehearsal result. Outcome uncertain.' }
        $result = ConvertFrom-Json -InputObject ([IO.File]::ReadAllText($report))
        if ($CompareHostCopy) {
            if ($child.Process.ExitCode -ne 0 -or $result.outcome -cnotin @('identical', 'different') -or
                $result.comparisonComplete -ne $true -or $result.campaignCopyUnchanged -ne $true -or
                $result.fixtureOutboundAttempts -ne 0) {
                throw "Copy comparison stopped at $($result.stage) ($($result.failureClass)) $($result.source)"
            }
        } elseif ($child.Process.ExitCode -ne 0 -or $result.outcome -cne 'controlled-rejection' -or
            $result.nativeState -cne 'FAILED' -or $result.callbackPhase -cne 'onInit MTScript' -or
            $result.nativeFinished -ne $true -or $result.uncertain -ne $false -or
            $result.fixtureAttempts -ne 1 -or $result.firstCommand -cne 'updateData' -or
            $result.dispatchAttempts -ne 0 -or $result.nativeInitializationFlagFalse -ne $true -or
            $result.macroInventoriesUnchanged -ne $true -or $result.runtimeHealthy -ne $true -or
            $result.localWriteMatchesRejectedCommand -ne $true -or $result.campaignCopyUnchanged -ne $true) {
            $summary = $result | Select-Object outcome, stage, failure, callbackPhase, nativeState,
                nativeFinished, uncertain, fixtureAttempts, firstCommand, dispatchAttempts,
                presentationObservations, macroInventoriesUnchanged, runtimeHealthy |
                ConvertTo-Json -Compress
            throw "Rehearsal stopped without a verified controlled rejection. $summary"
        }
    } finally {
        Stop-IsolatedChild $child $false
        $stage.ActiveProcess = $null
        $child.Process.Dispose()
    }
} finally {
    try {
        Assert-IsolatedCampaignUnchanged $stage
        Write-Host 'Source and disposable campaign hashes verified.'
    } finally {
        if ($stage.ActiveProcess -and !$stage.ActiveProcess.HasExited) {
            throw 'Rehearsal child still running. Run directory retained.'
        }
        Remove-IsolatedCampaignStage $stage.Root $stage.Parent
        Write-Host 'Isolated run files removed.'
    }
}
if ($CompareHostCopy) {
    $result | ConvertTo-Json -Depth 5 -Compress
} else {
    Write-Host 'Controlled rejection during ordinary onInit. One image_dict updateData attempt, no dispatch. Initialization did not complete.'
    Write-Host "Local value differed from the saved input: $($result.localWriteDiffersFromInput). Macro inventories unchanged. Native flag remained false."
}
