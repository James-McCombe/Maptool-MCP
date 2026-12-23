# SPDX-License-Identifier: AGPL-3.0-or-later
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2eOrdinary.ps1')

function Assert-FrameTest($Condition, [string] $Message) { if (!$Condition) { throw $Message } }
function Assert-FrameTestRejected([scriptblock] $Action) {
    try { & $Action } catch { return }
    throw 'Invalid offline frame proof was accepted'
}

function Read-FrameTestReport([string] $Json, [int] $ExitCode) {
    # The ordinary report classifier runs without StrictMode in the real launcher.
    Set-StrictMode -Off
    ConvertFrom-PursuitFrameReport $Json $ExitCode
}

function New-FrameTestEvidence([string] $InputDigest, [string] $SettledDigest, [switch] $Reverse) {
    $static = @('pz2e_action', 'pz2e_ammo', 'pz2e_ancestry', 'pz2e_background', 'pz2e_class', 'pz2e_condition',
        'pz2e_effect', 'pz2e_enabledSources', 'pz2e_feat', 'pz2e_hazard', 'pz2e_heritage', 'pz2e_item', 'pz2e_kit',
        'pz2e_npc', 'pz2e_publications', 'pz2e_source', 'pz2e_spell', 'pz2e_tagData', 'pz2e_vehicle')
    $canonical = @('image_dict') + $static + @('pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
    $hashes = @{}
    for ($i = 0; $i -lt 22; $i++) { $hashes[$canonical[$i]] = ('{0:x64}' -f ($i + 1)) }
    if ($Reverse) { [array]::Reverse($static) }
    $order = @('image_dict') + $static + @('pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
    $rows = @()
    for ($i = 0; $i -lt 23; $i++) {
        $rows += [pscustomobject]@{ ordinal = $i + 1; property = $order[$i]; actualFrameSha256 = $hashes[$order[$i]]
            settledFrameSha256 = $hashes[$order[$i]]; exact = $true }
    }
    [pscustomobject]@{ inputDataSha256 = $InputDigest; settledDataSha256 = $SettledDigest; armedWrites = 23; notificationMatches = 23
        encodedFrames = 23; completedWrites = 23; allExact = $true; frames = @($rows)
        registrationBeforeAbsent = $true; registrationAfterVerified = $true; resourceOrderVerified = $true; stableResourceOrder = $true }
}

$a = 'a' * 64; $b = 'b' * 64; $c = 'c' * 64
$first = New-FrameTestEvidence $a $b
$second = New-FrameTestEvidence $b $b -Reverse
$ordinaryRecord = [pscustomobject][ordered]@{
    mode = 'ordinary-initialization'; outcome = 'ordinary-complete'; stage = 'complete'; nativeState = 'READY'
    callbackPhase = 'complete'; nativeFinished = $true; uncertain = $false; executionReady = $false
    nativeInitializationFlagFalse = $true; runtimeHealthy = $true; fixtureAttempts = 0; dispatchAttempts = 1
    withheldUiDispatch = $true; presentationObservations = 0; transportAlive = $false; effectsVerified = $true; campaignCopyUnchanged = $true
    effects = [pscustomobject][ordered]@{ verified = $true; failed = $false; begun = $true; failureStage = 'none'; acceptedWrites = 23
        completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1; createdGmButtons = 0; reusedGmButtons = 50
        createdCampaignButtons = 0; reusedCampaignButtons = 1 }
    frameEligibility = $first
}
$ordinaryJson = ConvertTo-Json -InputObject $ordinaryRecord -Depth 8 -Compress
Assert-FrameTest ((Read-FrameTestReport $ordinaryJson 0).allExact) 'Original compact ordinary frame report accepted'
$duplicateRoot = $ordinaryJson -creplace '"mode":"ordinary-initialization"', '"mode":"ordinary-initialization","mode":"ordinary-initialization"'
$duplicateEvidence = $ordinaryJson -creplace '"allExact":true', '"allExact":true,"allExact":true'
$duplicateRow = $ordinaryJson -creplace '"ordinal":1,', '"ordinal":1,"ordinal":1,'
foreach ($badJson in @($duplicateRoot, $duplicateEvidence, $duplicateRow)) {
    Assert-FrameTest ($badJson -cne $ordinaryJson) 'Synthetic duplicate was inserted'
    Assert-FrameTestRejected { Read-FrameTestReport $badJson 0 }
}
Assert-FrameTestRejected { Read-FrameTestReport (" " + $ordinaryJson) 0 }
$failedRecord = [pscustomobject]@{ mode = 'ordinary-initialization'; outcome = 'failed'; stage = 'ordinary-initialization'
    failure = [pscustomobject]@{ class = 'java.lang.IllegalStateException'; private = 'private-message' }; frameEligibility = $first }
$failureText = try { Read-FrameTestReport (ConvertTo-Json -InputObject $failedRecord -Depth 8 -Compress) 1 }
    catch { $_.Exception.Message }
Assert-FrameTest ($failureText -match 'Ordinary rehearsal stopped without verified completion' -and $failureText -notmatch 'private-message') `
    'Failure classification stays sanitized'

$comparison = Compare-PursuitFrameEligibility $first $second
Assert-FrameTest ($comparison.eligible -and $comparison.expectedHostDataSha256 -ceq $b -and $comparison.mismatchedProperties.Count -eq 0) `
    'Exact two-process frames accepted despite static enumeration order'
$nativeOrder = New-FrameTestEvidence $b $b
$nativeOrder.stableResourceOrder = $false
$comparison = Compare-PursuitFrameEligibility $first $nativeOrder
Assert-FrameTest (!$comparison.eligible -and $comparison.crossProcessExact -and !$comparison.stableResourceOrder) `
    'Raw resource-order diagnostic never qualifies a grant'

$different = New-FrameTestEvidence $b $c -Reverse
$different.frames[0].actualFrameSha256 = $c
$different.frames[0].settledFrameSha256 = $c
$comparison = Compare-PursuitFrameEligibility $first $different
Assert-FrameTest (!$comparison.eligible -and $comparison.consumerAllExact -and !$comparison.consumerSettledPreserved -and
    !$comparison.crossProcessExact -and $comparison.mismatchedProperties.Count -eq 1 -and $comparison.mismatchedProperties[0] -ceq 'image_dict') `
    'Independently exact native frames can disagree across fresh processes'

$sourceMismatch = New-FrameTestEvidence $b $b -Reverse
($sourceMismatch.frames | Where-Object { $_.property -ceq 'pz2e_enabledSources' -and $_.ordinal -ne 23 }).actualFrameSha256 = $c
($sourceMismatch.frames | Where-Object { $_.property -ceq 'pz2e_enabledSources' -and $_.ordinal -ne 23 }).exact = $false
$sourceMismatch.allExact = $false
$comparison = Compare-PursuitFrameEligibility $first $sourceMismatch
Assert-FrameTest (!$comparison.eligible -and !$comparison.consumerAllExact -and $comparison.mismatchedProperties[0] -ceq 'pz2e_enabledSources') `
    'First enabled-source write independently compared'

$wrongInput = New-FrameTestEvidence $a $b
Assert-FrameTest (!(Compare-PursuitFrameEligibility $first $wrongInput).eligible) 'Fresh process must import actual first settled datastore'
$bad = New-FrameTestEvidence $b $b; $bad.frames[0].ordinal = '1'; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.frames[0].actualFrameSha256 = 'private'; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.frames[0].property = 'IMAGE_DICT'; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.frames[2].property = $bad.frames[1].property; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.frames[22].settledFrameSha256 = $c; $bad.frames[22].actualFrameSha256 = $c
Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.allExact = $false; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.registrationAfterVerified = $false; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.encodedFrames = '23'; Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }
$bad = New-FrameTestEvidence $b $b; $bad.frames[0] | Add-Member -NotePropertyName raw -NotePropertyValue 'private';
Assert-FrameTestRejected { ConvertTo-ValidatedPursuitFrameEligibility $bad }

$good = Compare-PursuitFrameEligibility $first $second
$expected = Get-IsolatedOrdinaryEligibleDigest $good
$hostEvidence = [pscustomobject]@{ normalizedGameDataSha256 = $b }
$stale = [pscustomobject]@{ normalizedGameDataSha256 = $a }
$runnerEvidence = [pscustomobject]@{ nativeGameDataSha256 = $b }
Assert-IsolatedOrdinaryFrameBinding $expected $hostEvidence $hostEvidence
Assert-IsolatedOrdinaryFrameBinding $expected $hostEvidence $hostEvidence $runnerEvidence
Assert-FrameTestRejected { Assert-IsolatedOrdinaryFrameBinding $expected $stale $hostEvidence }
Assert-FrameTestRejected { Assert-IsolatedOrdinaryFrameBinding $expected $hostEvidence $stale }
$runnerEvidence.nativeGameDataSha256 = $c
Assert-FrameTestRejected { Assert-IsolatedOrdinaryFrameBinding $expected $hostEvidence $hostEvidence $runnerEvidence }
Assert-FrameTestRejected { Assert-IsolatedOrdinaryFrameBinding $expected $hostEvidence $hostEvidence $null }
Assert-FrameTestRejected { Get-IsolatedOrdinaryEligibleDigest $null }
$good.consumer = $different
Assert-FrameTestRejected { Get-IsolatedOrdinaryEligibleDigest $good }
$good.consumer = $second
$good.expectedHostDataSha256 = $c
Assert-FrameTestRejected { Get-IsolatedOrdinaryEligibleDigest $good }

Write-Host 'PASS pursuit cross-process frame eligibility validation'
