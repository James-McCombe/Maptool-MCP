# SPDX-License-Identifier: AGPL-3.0-or-later
. (Join-Path $PSScriptRoot 'PursuitWriterEvidence.ps1')

function ConvertFrom-PursuitFrameReport([string] $Raw, [int] $ExitCode) {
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
    $evidence = ConvertTo-ValidatedPursuitFrameEligibility $record.frameEligibility
    $record.PSObject.Properties.Remove('frameEligibility')
    $null = ConvertFrom-OrdinaryRehearsalReport (ConvertTo-Json -InputObject $record -Depth 8 -Compress) $ExitCode
    $evidence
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
