# SPDX-License-Identifier: AGPL-3.0-or-later
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2eOrdinary.ps1')

function Assert-FrameTest($Condition, [string] $Message) { if (!$Condition) { throw $Message } }
function Assert-FrameTestRejected([scriptblock] $Action) {
    try { & $Action } catch { return }
    throw 'Invalid offline frame proof was accepted'
}

function Read-FrameTestReport([string] $Json, [int] $ExitCode, [switch] $Adaptive) {
    # The ordinary report classifier runs without StrictMode in the real launcher.
    Set-StrictMode -Off
    ConvertFrom-PursuitFrameReport $Json $ExitCode -Adaptive:$Adaptive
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

function New-AdaptiveFrameTestEvidence([string] $Kind, [string] $InputDigest, [string] $SettledDigest, [string] $ProfileDigest) {
    $evidence = New-FrameTestEvidence $InputDigest $SettledDigest
    $evidence.stableResourceOrder = $false
    $target = if ($Kind -ceq 'native-target') { $SettledDigest } else { $InputDigest }
    $evidence | Add-Member -NotePropertyName adaptation -NotePropertyValue ([pscustomobject]@{
        kind = $Kind; targetDataSha256 = $target; profileSha256 = $ProfileDigest; alternateToFixed = $true })
    $evidence
}

$adaptiveProducer = New-AdaptiveFrameTestEvidence 'native-target' $a $b $a
$adaptiveOne = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$adaptiveTwo = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$proof = Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $adaptiveTwo
Assert-FrameTest ($proof.offlineQualified -and !$proof.eligible -and $proof.completeExactProof -and $proof.targetDataSha256 -ceq $b) 'Two fresh adaptive proofs have an exact private target'
Assert-FrameTestRejected { Get-IsolatedOrdinaryEligibleDigest $proof }
Assert-FrameTestRejected { Compare-PursuitFrameEligibility $adaptiveProducer $adaptiveOne }
$ordinaryRecord.frameEligibility = $adaptiveOne
$adaptiveJson = ConvertTo-Json -InputObject $ordinaryRecord -Depth 8 -Compress
Assert-FrameTestRejected { Read-FrameTestReport $adaptiveJson 0 }
Assert-FrameTest ((Read-FrameTestReport $adaptiveJson 0 -Adaptive).adaptation.kind -ceq 'derived-target') 'Explicit adaptive parser accepts bounded report'
$adaptiveFailure = [pscustomobject]@{ mode = 'ordinary-initialization'; outcome = 'failed'; stage = 'adaptive-resource-order'
    failure = [pscustomobject]@{ phase = 'other'; class = 'java.lang.IllegalStateException'
        firstApplicationFrame = 'net.rptools.maptool.headless.Pf2eAdaptiveResourceOrder#candidate'
        firstApplicationLine = 154; message = 'private-candidate-value' }; privateDto = 'private-datastore' }
$adaptiveFailureText = try { Read-FrameTestReport (ConvertTo-Json -InputObject $adaptiveFailure -Depth 8 -Compress) 1 -Adaptive }
    catch { $_.Exception.Message }
Assert-FrameTest ($adaptiveFailureText -cmatch 'Ordinary rehearsal stopped without verified completion' -and
    $adaptiveFailureText -cmatch '"stage":"adaptive-resource-order"' -and
    $adaptiveFailureText -cmatch '"firstApplicationFrame":"net\.rptools\.maptool\.headless\.Pf2eAdaptiveResourceOrder#candidate"' -and
    $adaptiveFailureText -cmatch '"firstApplicationLine":154' -and $adaptiveFailureText -cnotmatch 'private-|privateDto') `
    'Adaptive diagnostic retains only the verified stage, type and source symbol'
foreach ($method in @('merge', 'aggregate')) {
    $adaptiveFailure.failure.firstApplicationFrame = "net.rptools.maptool.headless.Pf2eAdaptiveResourceOrder#$method"
    $failureText = try { Read-FrameTestReport (ConvertTo-Json -InputObject $adaptiveFailure -Depth 8 -Compress) 1 -Adaptive }
        catch { $_.Exception.Message }
    Assert-FrameTest ($failureText.Contains($adaptiveFailure.failure.firstApplicationFrame) -and
        $failureText -cnotmatch 'private-candidate-value|private-datastore') 'Resource merge diagnostics stay bounded'
}
$adaptiveFailure.failure.firstApplicationFrame = 'net.rptools.maptool.headless.Pf2eAdaptiveResourceOrder#privateSymbol'
$adaptiveFailureText = try { Read-FrameTestReport (ConvertTo-Json -InputObject $adaptiveFailure -Depth 8 -Compress) 1 -Adaptive }
    catch { $_.Exception.Message }
Assert-FrameTest ($adaptiveFailureText -cmatch '"stage":"adaptive-resource-order"' -and
    $adaptiveFailureText -cnotmatch 'privateSymbol|firstApplicationLine|private-candidate-value|private-datastore') `
    'Unrecognized adaptive symbols and their line numbers stay private'
$adaptiveFailure.failure.firstApplicationFrame = 'net.rptools.maptool.headless.PursuitResourceOrder#require'
$adaptiveFailure.failure.firstApplicationLine = 100001
$adaptiveFailureText = try { Read-FrameTestReport (ConvertTo-Json -InputObject $adaptiveFailure -Depth 8 -Compress) 0 -Adaptive }
    catch { $_.Exception.Message }
Assert-FrameTest ($adaptiveFailureText -cmatch 'Ordinary rehearsal stopped without verified completion' -and
    $adaptiveFailureText -cmatch '"firstApplicationFrame":"net\.rptools\.maptool\.headless\.PursuitResourceOrder#require"' -and
    $adaptiveFailureText -cnotmatch 'firstApplicationLine|private-candidate-value|private-datastore') `
    'Adapter helper diagnostics remain bounded and cannot qualify a failure with zero exit code'
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$bad.adaptation.profileSha256 = $a
Assert-FrameTest (!(Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $bad).offlineQualified) 'Consumer profiles must match'
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$bad.adaptation.alternateToFixed = $false
Assert-FrameTest (!(Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $bad).offlineQualified) 'Alternate order evidence required'
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $b $c $c
Assert-FrameTest (!(Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $bad).offlineQualified) 'Second consumer must preserve target'
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $a $a $c
Assert-FrameTest (!(Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $bad).offlineQualified) 'Both consumers must import producer target'
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$bad.frames[22].actualFrameSha256 = $c; $bad.frames[22].exact = $false; $bad.allExact = $false
Assert-FrameTest (!(Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $bad).offlineQualified) 'Second restoration frame must independently match'
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$bad.adaptation.targetDataSha256 = $c
Assert-FrameTestRejected { ConvertTo-ValidatedAdaptivePursuitFrameEligibility $bad }
$bad = New-AdaptiveFrameTestEvidence 'derived-target' $b $b $c
$bad.stableResourceOrder = $true
Assert-FrameTestRejected { ConvertTo-ValidatedAdaptivePursuitFrameEligibility $bad }
Assert-FrameTestRejected { Compare-AdaptivePursuitFrameEligibility $adaptiveProducer $adaptiveOne $adaptiveProducer }

# Synthetic packet tests cover exact private byte boundaries, cap, binding, hash and clearing.
$dto = [byte[]]@(11, 22, 33)
$header = [byte[]]::new(108)
[Array]::Copy([byte[]]@(80, 70, 50, 69, 0, 0, 0, 1, 0, 0, 0, 3), $header, 12)
for ($i = 12; $i -lt 44; $i++) { $header[$i] = 170 }
for ($i = 44; $i -lt 76; $i++) { $header[$i] = 187 }
$hasher = [Security.Cryptography.SHA256]::Create()
try { [Array]::Copy($hasher.ComputeHash($dto), 0, $header, 76, 32) } finally { $hasher.Dispose() }
$packetBytes = [byte[]]($header + $dto)
function Read-SyntheticPursuitPacket([byte[]] $Bytes, [string] $Binding) {
    $stream = [IO.MemoryStream]::new($Bytes)
    try { Read-PursuitPrivatePacket $stream $Binding 1000 } finally { $stream.Dispose() }
}
$packet = Read-SyntheticPursuitPacket $packetBytes $a
Assert-FrameTest ($packet.TargetDataSha256 -ceq $b -and [BitConverter]::ToString($packet.Payload) -ceq '0B-16-21') 'Exact private DTO packet captured'
Clear-PursuitPrivatePacket $packet
Assert-FrameTest (@($packet.Payload | Where-Object { $_ -ne 0 }).Count -eq 0 -and @($packet.Header | Where-Object { $_ -ne 0 }).Count -eq 0) 'Private packet cleared'
Assert-FrameTestRejected { Read-SyntheticPursuitPacket $packetBytes $c }
Assert-FrameTestRejected { Read-SyntheticPursuitPacket ([byte[]]($packetBytes + 0)) $a }
Assert-FrameTestRejected { Read-SyntheticPursuitPacket ([byte[]]$packetBytes[0..109]) $a }
$badPacket = [byte[]]$packetBytes.Clone(); $badPacket[110] = 0
Assert-FrameTestRejected { Read-SyntheticPursuitPacket $badPacket $a }
$badPacket = [byte[]]$packetBytes.Clone(); $badPacket[8] = 127
Assert-FrameTestRejected { Read-SyntheticPursuitPacket $badPacket $a }

# Simulate an in-flight read completing as the owned producer exits.
$pending = [pscustomobject]@{ HasExited = $false; Buffer = $null; Completion = [Threading.Tasks.TaskCompletionSource[int]]::new() }
$pending | Add-Member -MemberType ScriptMethod -Name ReadAsync -Value {
    param($bytes, $offset, $count)
    $this.Buffer = $bytes
    return $this.Completion.Task
}
$pending | Add-Member -MemberType ScriptMethod -Name Kill -Value {
    $this.HasExited = $true
    $this.Buffer[0] = 99
    $this.Completion.SetResult(1)
}
$pending | Add-Member -MemberType ScriptMethod -Name WaitForExit -Value { return $this.HasExited }
Assert-FrameTestRejected { Read-PursuitPrivatePacket $pending $a 0 ([pscustomobject]@{ Process = $pending }) }
Assert-FrameTest ($pending.HasExited -and $pending.Completion.Task.IsCompleted -and $pending.Buffer[0] -eq 0) 'Timed-out read drained before private buffer cleanup'

Write-Host 'PASS pursuit cross-process frame eligibility validation'
