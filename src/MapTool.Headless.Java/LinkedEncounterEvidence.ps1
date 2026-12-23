# Evidence for the literal synthetic Linked profile. The host and every native
# client independently project the primary, master and copy map.
function Get-LinkedMapIds {
    'A0000000000000000000000000000002'
    'A0000000000000000000000000000010'
    'A0000000000000000000000000000011'
}

function Assert-LinkedMaps($Record) {
    $ids = @(Get-LinkedMapIds)
    $maps = $Record.mapSha256
    if ($maps -isnot [pscustomobject] -or @($maps.PSObject.Properties).Count -ne $ids.Count) {
        throw 'Expected exactly three linked map digests'
    }
    foreach ($id in $ids) {
        if ($id -cnotin $maps.PSObject.Properties.Name -or $maps.$id -isnot [string] -or
            $maps.$id -cnotmatch '\A[0-9a-f]{64}\z') { throw 'Invalid linked map digest' }
    }
    Assert-MutationDigest $Record
    if ($Record.zoneSha256 -cne $maps.($ids[0])) { throw 'Inconsistent primary map digest' }
}

function Assert-EncounterDigests($First, $Second, [switch] $Linked) {
    Assert-MutationDigestMatch $First $Second
    if (!$Linked) { return }
    Assert-LinkedMaps $First
    Assert-LinkedMaps $Second
    foreach ($id in Get-LinkedMapIds) {
        if ($First.mapSha256.$id -cne $Second.mapSha256.$id) { throw 'Linked map digests differ' }
    }
}

function Assert-LinkedTransition($Previous, $Current, [int] $Step) {
    Assert-LinkedMaps $Previous
    Assert-LinkedMaps $Current
    $ids = @(Get-LinkedMapIds)
    if ($Step -notin @(1, 2)) { throw 'Unexpected linked step' }
    foreach ($id in $ids) {
        $changed = $Previous.mapSha256.$id -cne $Current.mapSha256.$id
        if ($changed -ne ($Step -eq 2 -or $id -ceq $ids[0])) { throw 'Unexpected linked map transition' }
    }
}

function Assert-LinkedEffects($Gameplay, [int] $Step) {
    $expected = @(
        'setProperty:A0000000000000000000000000000002:A0000000000000000000000000000004:FixtureCounter=ready',
        'setState:A0000000000000000000000000000002:A0000000000000000000000000000004:FixtureAlert=true',
        'setProperty:A0000000000000000000000000000010:A0000000000000000000000000000012:FixtureCounter=ready',
        'setState:A0000000000000000000000000000011:A0000000000000000000000000000013:FixtureAlert=false',
        'updateInitiative'
    )
    if ($Step -ne 2 -or $Gameplay.phase -cne 'next' -or
        $Gameplay.handler -cne 'onInitiativeChangeRequest,onInitiativeChange' -or
        $Gameplay.effects -isnot [array] -or $Gameplay.effects.Count -ne $expected.Count) {
        throw 'Missing linked callback effect sequence'
    }
    for ($i = 0; $i -lt $expected.Count; $i++) {
        if ($Gameplay.effects[$i] -isnot [string] -or $Gameplay.effects[$i] -cne $expected[$i]) {
            throw 'Incorrect linked callback effect or order'
        }
    }
}

function Assert-LinkedReads($Record, [int] $Step, [bool] $Observer) {
    Assert-LinkedMaps $Record
    if ($Step -lt 0 -or $Step -gt 2) { throw 'Invalid linked step' }
    $frames = if ($Observer) { 0 } else { @(0, 1, 6)[$Step] }
    Assert-MutationCount $Record.verifiedFrames $frames 'linked verified gameplay frames'
    if ($Observer) {
        Assert-MutationReadCount $Record 3 3
    } elseif ($Record.type -ceq 'ready') {
        Assert-MutationReadCount $Record 0 0
    } elseif ($Step -eq 0) {
        Assert-MutationReadCount $Record 3 3
    } else {
        # Each acknowledged operation requires at least one further complete group.
        Assert-MutationReadCount $Record (3 * ($Step + 1)) 510
        if ($Record.getZoneCount % 3 -ne 0) { throw 'Incomplete linked map read group' }
    }
}

function Test-LinkedSupervisor {
    $profile = Get-EncounterProfile $false $false $false $false $true
    if ($profile.Name -cne 'linked' -or $profile.ClientClass -cne 'net.rptools.maptool.headless.IsolatedLinkedClient' -or
        ($profile.Operations -join ',') -cne 'move,next') { throw 'Invalid linked profile' }
    Assert-MutationTestReject { Get-EncounterProfile $false $false $false $true $true }
    Assert-MutationTestReject { Get-EncounterProfile $false $true $false $false $true }
    if (@(Get-EncounterHostSequence $profile.Operations $true).Count -ne 14 -or
        @(Get-EncounterWriterSequence 2 $true).Count -ne 7) { throw 'Invalid linked event sequences' }
    $maps = @(Get-LinkedMapIds)
    $first = [pscustomobject]@{ zoneSha256 = 'a' * 64; mapSha256 = [pscustomobject]@{
        $maps[0] = 'a' * 64; $maps[1] = 'b' * 64; $maps[2] = 'c' * 64 } }
    $second = $first | ConvertTo-Json -Depth 4 | ConvertFrom-Json
    Assert-EncounterDigests $first $second -Linked
    $second.mapSha256.($maps[2]) = 'd' * 64
    Assert-MutationTestReject { Assert-EncounterDigests $first $second -Linked }
    $second.zoneSha256 = $second.mapSha256.($maps[0]) = 'e' * 64
    Assert-MutationTestReject { Assert-LinkedTransition $first $second 1 }
    Assert-MutationTestReject { Assert-LinkedTransition $first $second 2 }
    $second.mapSha256.($maps[1]) = 'f' * 64
    Assert-LinkedTransition $first $second 2
    $second.mapSha256.PSObject.Properties.Remove($maps[2])
    Assert-MutationTestReject { Assert-LinkedMaps $second }
    $record = [pscustomobject]@{
        type = 'verified'; step = 2; username = 'mvp2e-writer'; zoneSha256 = $first.zoneSha256; mapSha256 = $first.mapSha256
        dataChanged = $true; dataSha256 = 'd' * 64; registered = $true; callbackCalls = 3
        wireDataVerified = $true; wireAddOnsVerified = $true; dataWrites = 2; wireWrites = 8; verifiedFrames = 6
        movementWrites = 1; initiativeWrites = 1; deltaWrites = 4; getZoneCount = 12
        dataSnapshotVerifiedWrites = 2; dataConfirmed = $true
        dataEvidence = @(1..2 | ForEach-Object { [pscustomobject]@{
            armed = $true; notification = $true; encoded = $true; exactNotification = $true; exactBaseline = $true
            typedEquivalent = $true; delegateEntered = $true; delegateReturned = $true; commandReturned = $true
            completed = $true; scriptReturned = $true; uncertain = $false; localUncertain = $false
            callbackTransferReturned = $false; failureStage = 'none'; cleanupStage = 'none' } })
    }
    Assert-CombinedClient $record 2 $false $true $record.dataSha256 -Linked
    $record.dataConfirmed = $false
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true $record.dataSha256 -Linked }
    $record.dataConfirmed = $true
    $record.dataSnapshotVerifiedWrites = 0
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true $record.dataSha256 -Linked }
    $record.dataSnapshotVerifiedWrites = 2
    $record.verifiedFrames = 5
    Assert-MutationTestReject { Assert-LinkedReads $record 2 $false }
    $record.verifiedFrames = 6
    foreach ($badRead in @(6, 10, 513)) {
        $record.getZoneCount = $badRead
        Assert-MutationTestReject { Assert-LinkedReads $record 2 $false }
    }
    $record.getZoneCount = 12
    $record.dataEvidence[1].exactBaseline = $false
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true $record.dataSha256 -Linked }
    $record.dataEvidence = @($record.dataEvidence[0])
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true $record.dataSha256 -Linked }
    $incoming = 'A0000000000000000000000000000004'
    $gameplay = [pscustomobject]@{ phase = 'next'; handler = 'onInitiativeChangeRequest,onInitiativeChange'
        effects = @("setProperty:$($maps[0]):${incoming}:FixtureCounter=ready", "setState:$($maps[0]):${incoming}:FixtureAlert=true",
            "setProperty:$($maps[1]):A0000000000000000000000000000012:FixtureCounter=ready",
            "setState:$($maps[2]):A0000000000000000000000000000013:FixtureAlert=false", 'updateInitiative') }
    Assert-LinkedEffects $gameplay 2
    $gameplay.effects = $gameplay.effects[0,1,3,2,4]
    Assert-MutationTestReject { Assert-LinkedEffects $gameplay 2 }
    Write-Host 'PASS linked supervisor evidence checks'
}

function Test-LinkedOffline($ClientBuild, [string] $TemporaryDirectory) {
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.LinkedFixtureTests' 'PASS linked synthetic campaign and datastore fixture' $TemporaryDirectory
    foreach ($case in @('linked-success', 'linked-prefix', 'linked-partial', 'linked-data-failure', 'linked-cancel', 'linked-stale')) {
        Invoke-IsolatedMutationOfflineTest $ClientBuild 'client' 'net.rptools.maptool.headless.IsolatedCombinedTests' `
            "PASS isolated combined $case" $TemporaryDirectory @($case)
    }
}
