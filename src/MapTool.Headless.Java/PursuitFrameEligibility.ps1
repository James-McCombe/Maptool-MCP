# SPDX-License-Identifier: AGPL-3.0-or-later
. (Join-Path $PSScriptRoot 'PursuitWriterEvidence.ps1')

function ConvertFrom-PursuitFrameReport([string] $Raw, [int] $ExitCode, [switch] $Adaptive) {
    if (!$Raw -or $Raw.Length -gt 16384) { throw 'Malformed offline frame report' }
    try { $record = ConvertFrom-Json -InputObject $Raw -ErrorAction Stop }
    catch { throw 'Malformed offline frame report' }
    # Keep the bounded failure classifier for non-success reports. Never emit the raw report.
    if ($ExitCode -ne 0 -or $record -isnot [pscustomobject] -or $record.PSObject.Properties.Name -cnotcontains 'frameEligibility' -or
        $record.PSObject.Properties.Name -cnotcontains 'outcome' -or $record.outcome -cne 'ordinary-complete') {
        $null = ConvertFrom-OrdinaryRehearsalReport $Raw $ExitCode
        throw 'Offline frame evidence was not reported'
    }
    # Check original compact ASCII JSON before projection so duplicate keys cannot disappear.
    if ($Raw -cnotmatch '\A[\x20-\x7e]+\z' -or $Raw -cne (ConvertTo-Json -InputObject $record -Depth 8 -Compress)) {
        throw 'Malformed offline frame report'
    }
    $evidence = if ($Adaptive) { ConvertTo-ValidatedAdaptivePursuitFrameEligibility $record.frameEligibility }
        else { ConvertTo-ValidatedPursuitFrameEligibility $record.frameEligibility }
    $record.PSObject.Properties.Remove('frameEligibility')
    $null = ConvertFrom-OrdinaryRehearsalReport (ConvertTo-Json -InputObject $record -Depth 8 -Compress) $ExitCode
    $evidence
}

function Get-AdaptivePursuitBaseEvidence($Evidence) {
    $base = [pscustomobject]@{}
    foreach ($field in $Evidence.PSObject.Properties) {
        if ($field.Name -cne 'adaptation') { $base | Add-Member -NotePropertyName $field.Name -NotePropertyValue $field.Value }
    }
    ConvertTo-ValidatedPursuitFrameEligibility $base
}

function ConvertTo-ValidatedAdaptivePursuitFrameEligibility($Evidence) {
    if ($Evidence -isnot [pscustomobject] -or $Evidence.PSObject.Properties.Name -cnotcontains 'adaptation') {
        throw 'Missing adaptive offline evidence'
    }
    $base = Get-AdaptivePursuitBaseEvidence $Evidence
    $adaptation = $Evidence.adaptation
    Assert-PursuitWriterFields $adaptation @('kind', 'targetDataSha256', 'profileSha256', 'alternateToFixed')
    if ($base.stableResourceOrder -or $adaptation.kind -isnot [string] -or
        $adaptation.kind -cnotin @('native-target', 'derived-target') -or $adaptation.alternateToFixed -isnot [bool]) {
        throw 'Invalid adaptive offline profile assertions'
    }
    foreach ($field in @('targetDataSha256', 'profileSha256')) {
        if ($adaptation.$field -isnot [string] -or $adaptation.$field -cnotmatch '\A[0-9a-f]{64}\z') {
            throw 'Invalid adaptive offline profile digest'
        }
    }
    $target = if ($adaptation.kind -ceq 'native-target') { $base.settledDataSha256 } else { $base.inputDataSha256 }
    if ($adaptation.targetDataSha256 -cne $target) { throw 'Adaptive offline profile does not bind its native target' }
    $base | Add-Member -NotePropertyName adaptation -NotePropertyValue ([pscustomobject]@{
        kind = $adaptation.kind; targetDataSha256 = $adaptation.targetDataSha256
        profileSha256 = $adaptation.profileSha256; alternateToFixed = $adaptation.alternateToFixed })
    $base
}

function Compare-AdaptivePursuitFrameEligibility($Producer, $FirstConsumer, $SecondConsumer) {
    $first = ConvertTo-ValidatedAdaptivePursuitFrameEligibility $Producer
    $second = ConvertTo-ValidatedAdaptivePursuitFrameEligibility $FirstConsumer
    $third = ConvertTo-ValidatedAdaptivePursuitFrameEligibility $SecondConsumer
    if ($first.adaptation.kind -cne 'native-target' -or $second.adaptation.kind -cne 'derived-target' -or
        $third.adaptation.kind -cne 'derived-target') { throw 'Invalid adaptive offline rehearsal roles' }
    $base = Get-AdaptivePursuitBaseEvidence $first
    $comparisons = @((Compare-PursuitFrameEligibility $base (Get-AdaptivePursuitBaseEvidence $second)),
        (Compare-PursuitFrameEligibility $base (Get-AdaptivePursuitBaseEvidence $third)))
    $exact = @($comparisons | Where-Object { !$_.producerAllExact -or !$_.consumerAllExact -or !$_.crossProcessExact -or
        !$_.producerSettledMatchesConsumerInput -or !$_.consumerSettledPreserved }).Count -eq 0
    $alternate = $first.adaptation.alternateToFixed -and $second.adaptation.alternateToFixed -and $third.adaptation.alternateToFixed
    $profilesMatched = $second.adaptation.profileSha256 -ceq $third.adaptation.profileSha256
    [pscustomobject]@{
        eligible = $false; offlineQualified = $exact -and $alternate -and $profilesMatched
        alternateToFixed = $alternate; consumerProfilesMatched = $profilesMatched
        completeExactProof = $exact; targetDataSha256 = $first.settledDataSha256
        consumerOneMismatchedProperties = @($comparisons[0].mismatchedProperties)
        consumerTwoMismatchedProperties = @($comparisons[1].mismatchedProperties)
        producer = $first; consumerOne = $second; consumerTwo = $third
    }
}

# The native handoff consists of a 108-byte big-endian header and a bounded DTO.
# This reader retains a single private copy in memory for two independent JVMs.
function Read-PursuitPrivateExact($Stream, [byte[]] $Buffer, $Clock, [int] $TimeoutMilliseconds, $Producer) {
    $offset = 0
    while ($offset -lt $Buffer.Length) {
        $remaining = [Math]::Max(0, $TimeoutMilliseconds - [int]$Clock.ElapsedMilliseconds)
        $task = $Stream.ReadAsync($Buffer, $offset, $Buffer.Length - $offset)
        if (!$task.Wait($remaining)) {
            # Release the pipe and finish the pending read before the caller clears its buffer.
            if ($Producer) {
                Stop-IsolatedChild $Producer $false
                if (!$task.Wait(5000)) { throw 'Private native handoff read did not drain' }
            }
            throw 'Private native handoff read timed out'
        }
        $count = $task.GetAwaiter().GetResult()
        if (!$count) { throw 'Incomplete private native handoff' }
        $offset += $count
    }
}

function Read-PursuitPrivatePacket($Stream, [string] $Binding, [int] $TimeoutMilliseconds, $Producer) {
    $header = [byte[]]::new(108)
    $payload = $null
    $result = $null
    try {
        $clock = [Diagnostics.Stopwatch]::StartNew()
        Read-PursuitPrivateExact $Stream $header $clock $TimeoutMilliseconds $Producer
        if ([BitConverter]::ToString($header, 0, 8) -cne '50-46-32-45-00-00-00-01') { throw 'Invalid private native handoff header' }
        $lengthBytes = [byte[]]$header[8..11]
        if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($lengthBytes) }
        $length = [BitConverter]::ToInt32($lengthBytes, 0)
        if ($length -le 0 -or $length -gt 128MB -or ([BitConverter]::ToString($header, 12, 32).Replace('-', '').ToLowerInvariant()) -cne $Binding) {
            throw 'Invalid private native handoff bounds or binding'
        }
        $payload = [byte[]]::new($length)
        Read-PursuitPrivateExact $Stream $payload $clock $TimeoutMilliseconds $Producer
        $extra = [byte[]]::new(1)
        $task = $Stream.ReadAsync($extra, 0, 1)
        if (!$task.Wait([Math]::Max(0, $TimeoutMilliseconds - [int]$clock.ElapsedMilliseconds))) { throw 'Private native handoff EOF timed out' }
        if ($task.GetAwaiter().GetResult() -ne 0) { throw 'Unexpected trailing private native handoff bytes' }
        $hasher = [Security.Cryptography.SHA256]::Create()
        try { $computed = [BitConverter]::ToString($hasher.ComputeHash($payload)) }
        finally { $hasher.Dispose() }
        if ($computed -cne [BitConverter]::ToString($header, 76, 32)) { throw 'Private native handoff digest mismatch' }
        $result = [pscustomobject]@{ Header = $header; Payload = $payload
            TargetDataSha256 = [BitConverter]::ToString($header, 44, 32).Replace('-', '').ToLowerInvariant() }
        $result
    } finally {
        if (!$result) {
            [Array]::Clear($header, 0, $header.Length)
            if ($payload) { [Array]::Clear($payload, 0, $payload.Length) }
        }
    }
}

function Clear-PursuitPrivatePacket($Packet) {
    if ($Packet) {
        [Array]::Clear($Packet.Header, 0, $Packet.Header.Length)
        [Array]::Clear($Packet.Payload, 0, $Packet.Payload.Length)
    }
}

function ConvertTo-ValidatedPursuitFrameEligibility($Evidence) {
    Assert-PursuitWriterFields $Evidence @('inputDataSha256', 'settledDataSha256', 'armedWrites', 'notificationMatches',
        'encodedFrames', 'completedWrites', 'allExact', 'frames', 'registrationBeforeAbsent', 'registrationAfterVerified',
        'resourceOrderVerified', 'stableResourceOrder')
    foreach ($field in @('registrationBeforeAbsent', 'registrationAfterVerified', 'resourceOrderVerified')) {
        if ($Evidence.$field -isnot [bool] -or !$Evidence.$field) { throw 'Missing offline native registration verification' }
    }
    if ($Evidence.stableResourceOrder -isnot [bool]) { throw 'Missing offline resource order evidence' }
    foreach ($field in @('inputDataSha256', 'settledDataSha256')) {
        if ($Evidence.$field -isnot [string] -or $Evidence.$field -cnotmatch '\A[0-9a-f]{64}\z') { throw 'Invalid offline frame datastore digest' }
    }
    foreach ($field in @('armedWrites', 'notificationMatches', 'encodedFrames', 'completedWrites')) {
        if (($Evidence.$field -isnot [int] -and $Evidence.$field -isnot [long]) -or $Evidence.$field -ne 23) { throw 'Incomplete offline frame evidence' }
    }
    if ($Evidence.allExact -isnot [bool] -or $Evidence.frames -isnot [array] -or $Evidence.frames.Count -ne 23) {
        throw 'Invalid offline frame eligibility types'
    }
    $staticProperties = @('pz2e_action', 'pz2e_ammo', 'pz2e_ancestry', 'pz2e_background', 'pz2e_class', 'pz2e_condition',
        'pz2e_effect', 'pz2e_enabledSources', 'pz2e_feat', 'pz2e_hazard', 'pz2e_heritage', 'pz2e_item', 'pz2e_kit',
        'pz2e_npc', 'pz2e_publications', 'pz2e_source', 'pz2e_spell', 'pz2e_tagData', 'pz2e_vehicle')
    $seen = @()
    $rows = @()
    $allExact = $true
    for ($i = 0; $i -lt 23; $i++) {
        $row = $Evidence.frames[$i]
        Assert-PursuitWriterFields $row @('ordinal', 'property', 'actualFrameSha256', 'settledFrameSha256', 'exact')
        if (($row.ordinal -isnot [int] -and $row.ordinal -isnot [long]) -or $row.ordinal -ne $i + 1 -or
            $row.property -isnot [string] -or $row.exact -isnot [bool] -or
            $row.actualFrameSha256 -isnot [string] -or $row.actualFrameSha256 -cnotmatch '\A[0-9a-f]{64}\z' -or
            $row.settledFrameSha256 -isnot [string] -or $row.settledFrameSha256 -cnotmatch '\A[0-9a-f]{64}\z') {
            throw 'Invalid offline frame fingerprint row'
        }
        if ($i -eq 0) {
            if ($row.property -cne 'image_dict') { throw 'Invalid offline frame order' }
        } elseif ($i -lt 20) {
            if ($row.property -cnotin $staticProperties -or $seen -ccontains $row.property) { throw 'Invalid offline frame order' }
            $seen += $row.property
        } else {
            $last = @('pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
            if ($row.property -cne $last[$i - 20]) { throw 'Invalid offline frame order' }
        }
        $exact = $row.actualFrameSha256 -ceq $row.settledFrameSha256
        if ($row.exact -ne $exact) { throw 'Inconsistent offline frame comparison' }
        $allExact = $allExact -and $exact
        $rows += [pscustomobject]@{ ordinal = [int]$row.ordinal; property = $row.property; actualFrameSha256 = $row.actualFrameSha256
            settledFrameSha256 = $row.settledFrameSha256; exact = $exact }
    }
    if ($Evidence.allExact -ne $allExact) { throw 'Inconsistent offline frame eligibility' }
    # Both writes target the same settled native property, although their actual frames are compared independently.
    $sources = @($rows | Where-Object property -ceq 'pz2e_enabledSources')
    if ($sources.Count -ne 2 -or $sources[0].settledFrameSha256 -cne $sources[1].settledFrameSha256) { throw 'Inconsistent settled enabled-source frame' }
    [pscustomobject]@{ inputDataSha256 = $Evidence.inputDataSha256; settledDataSha256 = $Evidence.settledDataSha256
        armedWrites = 23; notificationMatches = 23; encodedFrames = 23; completedWrites = 23; allExact = $allExact; frames = @($rows)
        registrationBeforeAbsent = $true; registrationAfterVerified = $true
        resourceOrderVerified = $true; stableResourceOrder = $Evidence.stableResourceOrder }
}

function Compare-PursuitFrameEligibility($Producer, $Consumer) {
    $first = ConvertTo-ValidatedPursuitFrameEligibility $Producer
    $second = ConvertTo-ValidatedPursuitFrameEligibility $Consumer
    $expected = @{}
    foreach ($row in $first.frames) {
        $key = if ($row.ordinal -eq 23) { 'pz2e_enabledSources:restore' } else { $row.property }
        $expected[$key] = $row.settledFrameSha256
    }
    $mismatches = @()
    foreach ($row in $second.frames) {
        $key = if ($row.ordinal -eq 23) { 'pz2e_enabledSources:restore' } else { $row.property }
        if ($expected[$key] -cne $row.actualFrameSha256) { $mismatches += $key }
    }
    $inputMatched = $first.settledDataSha256 -ceq $second.inputDataSha256
    $settledPreserved = $second.inputDataSha256 -ceq $second.settledDataSha256
    $stableOrder = $first.stableResourceOrder -and $second.stableResourceOrder
    [pscustomobject]@{
        eligible = $stableOrder -and $first.allExact -and $second.allExact -and $inputMatched -and $settledPreserved -and ($mismatches.Count -eq 0)
        stableResourceOrder = $stableOrder
        producerSettledMatchesConsumerInput = $inputMatched; consumerSettledPreserved = $settledPreserved
        producerAllExact = $first.allExact; consumerAllExact = $second.allExact; crossProcessExact = $mismatches.Count -eq 0
        expectedHostDataSha256 = $first.settledDataSha256; mismatchedProperties = @($mismatches)
        producer = $first; consumer = $second
    }
}
