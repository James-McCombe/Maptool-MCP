# SPDX-License-Identifier: AGPL-3.0-or-later

function Assert-PursuitWriterFields($Record, [string[]] $Fields) {
    if ($Record -isnot [pscustomobject]) { throw 'Invalid pursuit writer evidence object' }
    $actual = @($Record.PSObject.Properties.Name)
    if ($actual.Count -ne $Fields.Count -or @($actual | Where-Object { $_ -cnotin $Fields }).Count) {
        throw 'Invalid pursuit writer evidence fields'
    }
}

function ConvertTo-ValidatedPursuitWriterEvidence($WriteEvidence) {
    $stages = @('ARMED', 'NOTIFICATION_PAIRED', 'NOTIFICATION_ACCEPTED', 'ENCODER_ENTERED', 'FRAME_OBSERVED',
        'EXACT_NOTIFICATION', 'EXACT_BASELINE', 'DELEGATE_ENTERED', 'DELEGATE_RETURNED', 'COMMAND_RETURNED',
        'SCRIPT_WRITE_COMPLETED')
    $staticProperties = @('pz2e_action', 'pz2e_ammo', 'pz2e_ancestry', 'pz2e_background', 'pz2e_class',
        'pz2e_condition', 'pz2e_effect', 'pz2e_enabledSources', 'pz2e_feat', 'pz2e_hazard', 'pz2e_heritage',
        'pz2e_item', 'pz2e_kit', 'pz2e_npc', 'pz2e_publications', 'pz2e_source', 'pz2e_spell', 'pz2e_tagData', 'pz2e_vehicle')
    Assert-PursuitWriterFields $WriteEvidence @('counts', 'writes', 'localWritesComplete', 'serverWritePossible')
    Assert-PursuitWriterFields $WriteEvidence.counts $stages
    if ($WriteEvidence.writes -isnot [array] -or $WriteEvidence.writes.Count -gt 23 -or
        $WriteEvidence.localWritesComplete -isnot [bool] -or $WriteEvidence.serverWritePossible -isnot [bool]) {
        throw 'Invalid pursuit writer evidence types'
    }

    $counts = [ordered]@{}
    foreach ($stage in $stages) { $counts[$stage] = 0 }
    $rows = @()
    $seenStatic = @()
    for ($i = 0; $i -lt $WriteEvidence.writes.Count; $i++) {
        $row = $WriteEvidence.writes[$i]
        Assert-PursuitWriterFields $row @('ordinal', 'property', 'stage', 'typedComparison')
        if (($row.ordinal -isnot [int] -and $row.ordinal -isnot [long]) -or $row.ordinal -ne $i + 1 -or
            $row.property -isnot [string] -or $row.stage -isnot [string] -or $row.stage -cnotin $stages -or
            $row.typedComparison -isnot [string]) { throw 'Invalid pursuit writer write evidence types' }
        if ($i -eq 0) {
            if ($row.property -cne 'image_dict') { throw 'Invalid pursuit writer property order' }
        } elseif ($i -lt 20) {
            if ($row.property -cnotin $staticProperties -or $seenStatic -ccontains $row.property) { throw 'Invalid pursuit writer property order' }
            $seenStatic += $row.property
        } else {
            $lastProperties = @('pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
            if ($row.property -cne $lastProperties[$i - 20]) { throw 'Invalid pursuit writer property order' }
        }

        $stageIndex = [array]::IndexOf($stages, $row.stage)
        $exactNotification = [array]::IndexOf($stages, 'EXACT_NOTIFICATION')
        if ($i -lt $WriteEvidence.writes.Count - 1 -and $row.stage -cne 'SCRIPT_WRITE_COMPLETED') {
            throw 'Pursuit writer started another write before completion'
        }
        $allowedComparison = if ($stageIndex -lt $exactNotification) { @('not-observed') }
            elseif ($stageIndex -eq $exactNotification) { @('not-observed', 'equal', 'different', 'unavailable') }
            else { @('equal') }
        if ($row.typedComparison -cnotin $allowedComparison) { throw 'Invalid pursuit writer diagnostic comparison' }
        for ($s = 0; $s -le $stageIndex; $s++) { $counts[$stages[$s]]++ }
        $rows += [ordered]@{ ordinal = [int] $row.ordinal; property = $row.property; stage = $row.stage; typedComparison = $row.typedComparison }
    }

    foreach ($stage in $stages) {
        $claimed = $WriteEvidence.counts.$stage
        if (($claimed -isnot [int] -and $claimed -isnot [long]) -or $claimed -ne $counts[$stage]) {
            throw 'Inconsistent pursuit writer stage count'
        }
    }
    $complete = $counts['SCRIPT_WRITE_COMPLETED'] -eq 23
    $serverWritePossible = $counts['DELEGATE_ENTERED'] -gt 0
    if ($WriteEvidence.localWritesComplete -ne $complete -or $WriteEvidence.serverWritePossible -ne $serverWritePossible) {
        throw 'Inconsistent pursuit writer completion evidence'
    }
    # Reconstruct only the bounded, fixed schema. No original record or exception content is emitted.
    [ordered]@{ counts = $counts; writes = @($rows); localWritesComplete = $complete; serverWritePossible = $serverWritePossible }
}

function Assert-PursuitWriterEvidence($WriteEvidence) {
    $validated = ConvertTo-ValidatedPursuitWriterEvidence $WriteEvidence
    if (!$validated.localWritesComplete) { throw 'Pursuit writer did not complete every local datastore write' }
}

function Format-PursuitWriterEvidence($WriteEvidence) {
    try {
        $validated = ConvertTo-ValidatedPursuitWriterEvidence $WriteEvidence
        ConvertTo-Json -InputObject $validated -Depth 5 -Compress
    } catch {
        # Malformed progress is unavailable. Never interpolate data or exception details.
    }
}
