# SPDX-License-Identifier: AGPL-3.0-or-later

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'PursuitWriterEvidence.ps1')

function Assert-WriterTest($Condition, [string] $Description) {
    if (!$Condition) { throw $Description }
}

function Assert-WriterTestRejected([scriptblock] $Action) {
    try { & $Action } catch { return }
    throw 'Invalid pursuit writer test evidence was accepted'
}

function New-WriterTestEvidence([int] $Length, [string] $LastStage = 'SCRIPT_WRITE_COMPLETED', [string] $LastComparison = 'equal') {
    $stages = @('ARMED', 'NOTIFICATION_PAIRED', 'NOTIFICATION_ACCEPTED', 'ENCODER_ENTERED', 'FRAME_OBSERVED',
        'EXACT_NOTIFICATION', 'EXACT_BASELINE', 'DELEGATE_ENTERED', 'DELEGATE_RETURNED', 'COMMAND_RETURNED', 'SCRIPT_WRITE_COMPLETED')
    # A valid static import order, intentionally different from the Java tests' alphabetic order.
    $properties = @('image_dict', 'pz2e_source', 'pz2e_action', 'pz2e_ammo', 'pz2e_ancestry', 'pz2e_background',
        'pz2e_class', 'pz2e_condition', 'pz2e_effect', 'pz2e_enabledSources', 'pz2e_feat', 'pz2e_hazard', 'pz2e_heritage',
        'pz2e_item', 'pz2e_kit', 'pz2e_npc', 'pz2e_publications', 'pz2e_spell', 'pz2e_tagData', 'pz2e_vehicle',
        'pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
    $counts = [ordered]@{}
    foreach ($stage in $stages) { $counts[$stage] = 0 }
    $rows = @()
    for ($i = 0; $i -lt $Length; $i++) {
        $stage = if ($i -eq $Length - 1) { $LastStage } else { 'SCRIPT_WRITE_COMPLETED' }
        $comparison = if ($i -eq $Length - 1) { $LastComparison } else { 'equal' }
        for ($s = 0; $s -le [array]::IndexOf($stages, $stage); $s++) { $counts[$stages[$s]]++ }
        $rows += [pscustomobject]@{ ordinal = $i + 1; property = $properties[$i]; stage = $stage; typedComparison = $comparison }
    }
    [pscustomobject]@{
        counts = [pscustomobject] $counts; writes = @($rows)
        localWritesComplete = $counts['SCRIPT_WRITE_COMPLETED'] -eq 23
        serverWritePossible = $counts['DELEGATE_ENTERED'] -gt 0
    }
}

function Assert-WriterMalformed($Evidence) {
    Assert-WriterTestRejected { Assert-PursuitWriterEvidence $Evidence }
    $diagnostic = Format-PursuitWriterEvidence $Evidence
    Assert-WriterTest (-not $diagnostic) 'Malformed writer evidence was formatted'
}

$complete = New-WriterTestEvidence 23
Assert-PursuitWriterEvidence $complete
$serialized = Format-PursuitWriterEvidence $complete
Assert-WriterTest ([bool] $serialized) 'Complete evidence is formatted'
Assert-PursuitWriterEvidence ($serialized | ConvertFrom-Json)

$none = New-WriterTestEvidence 0
Assert-WriterTestRejected { Assert-PursuitWriterEvidence $none }
$report = Format-PursuitWriterEvidence $none | ConvertFrom-Json
Assert-WriterTest ($report.writes.Count -eq 0 -and !$report.serverWritePossible) 'Pre-grant evidence remains empty'

foreach ($comparison in @('not-observed', 'equal', 'different', 'unavailable')) {
    $partial = New-WriterTestEvidence 1 'EXACT_NOTIFICATION' $comparison
    Assert-WriterTestRejected { Assert-PursuitWriterEvidence $partial }
    $report = Format-PursuitWriterEvidence $partial | ConvertFrom-Json
    Assert-WriterTest ($report.writes[0].typedComparison -ceq $comparison -and !$report.serverWritePossible -and
        $report.counts.EXACT_BASELINE -eq 0) 'Rejected baseline diagnostic remains pre-delegate'
}

$partial = New-WriterTestEvidence 2 'DELEGATE_ENTERED' 'equal'
$report = Format-PursuitWriterEvidence $partial | ConvertFrom-Json
Assert-WriterTest ($report.counts.DELEGATE_ENTERED -eq 2 -and $report.counts.DELEGATE_RETURNED -eq 1 -and
    $report.serverWritePossible -and !$report.localWritesComplete) 'Delegate entry can remain uncertain'

$bad = New-WriterTestEvidence 23; $bad.counts.ARMED = '23'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.counts.EXACT_BASELINE = 22; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.serverWritePossible = 'true'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.serverWritePossible = $false; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.localWritesComplete = $false; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[0].ordinal = 2; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[0].property = 'IMAGE_DICT'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[4].property = $bad.writes[3].property; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[22].property = 'pz2e_themes'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[0].stage = 'DELEGATE_ENTERED'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[0].typedComparison = 'different'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 1 'ARMED' 'equal'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 1 'EXACT_NOTIFICATION' 'private-value'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes[0] | Add-Member -NotePropertyName payload -NotePropertyValue 'private-content'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad | Add-Member -NotePropertyName rawData -NotePropertyValue 'private-content'; Assert-WriterMalformed $bad
$bad = New-WriterTestEvidence 23; $bad.writes = $bad.writes[0]; Assert-WriterMalformed $bad

# Load the existing formatter without entering its host/client launcher.
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2ePassive.ps1')
$failure = [pscustomobject]@{ status = 'failed'; stage = 'ordinary-initialization'; category = 'outbound'; ordinaryProgress = [pscustomobject]@{
    nativeState = 'STALE'; nativeFinished = $true; uncertain = $true; nativePhase = 'onInit MTScript'
    writeEvidence = (New-WriterTestEvidence 1 'EXACT_NOTIFICATION' 'equal')
} }
$legacy = Format-IsolatedPassiveClientFailure $failure -Ordinary
Assert-WriterTest ($legacy -notmatch 'writeEvidence|nativePhase') 'Historical failure formatting remains unchanged'
$diagnostic = Format-IsolatedPassiveClientFailure $failure -Ordinary -Pursuit
Assert-WriterTest ($diagnostic.Contains('"nativePhase":"onInit MTScript"') -and $diagnostic.Contains('"EXACT_NOTIFICATION":1') -and
    $diagnostic.Contains('"typedComparison":"equal"') -and $diagnostic.Contains('"serverWritePossible":false')) 'Pursuit failure includes validated stage evidence'
$failure.ordinaryProgress.nativePhase = 'private-phase'
$failure.ordinaryProgress.writeEvidence.writes[0].typedComparison = 'private-value'
$diagnostic = Format-IsolatedPassiveClientFailure $failure -Ordinary -Pursuit
Assert-WriterTest ($diagnostic -notmatch 'writeEvidence|nativePhase|private-phase|private-value') 'Pursuit failure suppresses malformed or private details'

Write-Host 'PASS pursuit writer evidence validation and sanitization'
