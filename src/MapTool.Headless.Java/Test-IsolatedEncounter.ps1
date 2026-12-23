param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [switch] $HostValidation,
    [switch] $Chase,
    [switch] $Framework,
    [switch] $Combined,
    [switch] $Linked,
    [switch] $Restricted
)
$ErrorActionPreference = 'Stop'
$encounterBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
$encounterHostValidation = $HostValidation
$encounterChase = $Chase
$encounterFramework = $Framework
$encounterCombined = $Combined
$encounterLinked = $Linked
$encounterRestricted = $Restricted
if (([int][bool]$encounterChase + [int][bool]$encounterFramework + [int][bool]$encounterCombined + [int][bool]$encounterLinked + [int][bool]$encounterRestricted) -gt 1) { throw 'Conflicting isolated encounter profiles' }
. (Join-Path $PSScriptRoot 'Test-IsolatedMutation.ps1')
. (Join-Path $PSScriptRoot 'LinkedEncounterEvidence.ps1')
. (Join-Path $PSScriptRoot 'RestrictedEncounterEvidence.ps1')

function Assert-EncounterStep($Record, [int] $Step) {
    Assert-MutationCount $Record.step $Step 'encounter step'
}

function Assert-EncounterClient($Record, [int] $Step, [bool] $Observer, [bool] $Gameplay = $false, [bool] $Framework = $false, [int] $DataWrites = 0, [switch] $Linked, [switch] $Restricted) {
    Assert-EncounterStep $Record $Step
    Assert-MutationDigest $Record
    $name = if ($Observer) { 'mvp2e-observer' } else { 'mvp2e-writer' }
    if ($Record.username -cne $name) { throw 'Unexpected encounter client name' }
    if ($Record.type -ceq 'ready' -and
        ($Record.role -cne 'GM' -or $Record.campaignId -cne 'A0000000000000000000000000000001')) {
        throw 'Unexpected encounter client role or campaign'
    }
    if ($Record.type -ceq 'stopped' -and ($Record.clientClosed -isnot [bool] -or !$Record.clientClosed)) {
        throw 'Encounter client did not confirm native closure'
    }
    if ($Observer) {
        Assert-MutationClientWrites $Record 0 0
        if ($Framework) { Assert-MutationCount $Record.deltaWrites 0 'observer delta writes' }
        $maps = if ($Linked) { 3 } else { 1 }
        Assert-MutationReadCount $Record $maps $maps
    } else {
        if ($Restricted) {
            Assert-RestrictedClientCounts $Record $Step $DataWrites
        } elseif ($Framework) {
            $next = [int][Math]::Floor($Step / 2)
            Assert-MutationCount $Record.initiativeWrites $next 'client initiative writes'
            Assert-MutationCount $Record.movementWrites ([int][Math]::Ceiling($Step / 2)) 'client movements'
            $deltas = if ($Linked) { 4 * $next } else { $next }
            Assert-MutationCount $Record.deltaWrites $deltas 'client callback deltas'
            Assert-MutationCount $Record.wireWrites ($Step + $deltas + $DataWrites) 'client total writes'
        } elseif ($Gameplay) {
            if ($Step -lt 0 -or $Step -gt 4) { throw 'Unexpected synthetic callback step' }
            # The first approved move has two distinct token frames, including the retained effect.
            Assert-MutationClientWrites $Record ([int]($Step -eq 4)) (@(0, 2, 3, 4, 4)[$Step])
        } else {
            Assert-MutationClientWrites $Record ([int][Math]::Floor($Step / 2)) ([int][Math]::Ceiling($Step / 2))
        }
        Assert-MutationReadCount $Record $Step 512
    }
}

function Assert-EncounterDriverStep($Record, [int] $Step, [bool] $Gameplay = $false) {
    Assert-EncounterStep $Record $Step
    Assert-MutationCount $Record.approvals $Step 'MCP approvals'
    if ($Gameplay) {
        $expected = if ($Step -eq 1) { 'veto_held' } else { 'verified' }
        if ($Record.disposition -isnot [string] -or $Record.disposition -cne $expected) {
            throw 'Incorrect callback outcome'
        }
    }
    if (($Record.elapsedMs -isnot [int] -and $Record.elapsedMs -isnot [long] -and $Record.elapsedMs -isnot [double]) -or
        [double]::IsNaN($Record.elapsedMs) -or $Record.elapsedMs -lt 0 -or $Record.elapsedMs -gt 45000) {
        throw 'Invalid encounter operation timing'
    }
}

function Test-EncounterSupervisor {
    $step = [pscustomobject]@{ step = 1; approvals = 1; elapsedMs = 12; username = 'mvp2e-writer'
        type = 'verified'; zoneSha256 = 'a' * 64; initiativeWrites = 0; movementWrites = 1; wireWrites = 1; getZoneCount = 3 }
    Assert-EncounterDriverStep $step 1
    Assert-EncounterClient $step 1 $false
    Assert-MutationTestReject { Assert-EncounterDriverStep $step 2 }
    Assert-MutationTestReject { Assert-EncounterClient $step 1 $true }
    $step.approvals = 2
    Assert-MutationTestReject { Assert-EncounterDriverStep $step 1 }
    $step.approvals = 1
    $step.elapsedMs = -1
    Assert-MutationTestReject { Assert-EncounterDriverStep $step 1 }
    $step.wireWrites = 2
    Assert-MutationTestReject { Assert-EncounterClient $step 1 $false }
    $failure = [pscustomobject]@{ stage = 'move_approval'; category = 'validation'; line = 521; step = 1; outcome = 'uncertain'; message = 'private value' }
    $diagnostic = Format-EncounterFailure $failure 'MCP driver' 'test'
    if (!$diagnostic.Contains('stage=move_approval') -or !$diagnostic.Contains('category=validation') -or !$diagnostic.Contains('line=521') -or
        !$diagnostic.Contains('step=1') -or !$diagnostic.Contains('outcome=uncertain') -or $diagnostic.Contains('private value')) {
        throw 'Encounter driver diagnostic formatting self-test failed'
    }
    $failure.stage = 'private value'
    $failure.category = 'private value'
    $failure.line = 'private value'
    $failure.step = 'private value'
    $failure.outcome = 'private value'
    if ((Format-EncounterFailure $failure 'MCP driver' 'test').Contains('private value')) {
        throw 'Encounter driver diagnostic exposed unapproved failure fields'
    }
    $driverStart = [datetime]::new(2026, 1, 1)
    $java = 'C:\synthetic\java.exe'
    $child = [pscustomobject]@{ ProcessId = 43; ParentProcessId = 42; ExecutablePath = $java; CreationDate = $driverStart.AddSeconds(1) }
    $selected = @(Get-EncounterCleanupChild @($child) 42 $java $driverStart)
    if ($selected.Count -ne 1 -or $selected[0].ProcessId -ne 43) { throw 'Encounter cleanup child selection self-test failed' }
    $child.ExecutablePath = $null
    Assert-MutationTestReject { Get-EncounterCleanupChild @($child) 42 $java $driverStart }
    $child.ExecutablePath = $java
    $child.CreationDate = $null
    Assert-MutationTestReject { Get-EncounterCleanupChild @($child) 42 $java $driverStart }
    $child.CreationDate = $driverStart.AddSeconds(-1)
    if (@(Get-EncounterCleanupChild @($child) 42 $java $driverStart).Count) { throw 'Encounter cleanup selected a stale child' }
    $child.CreationDate = $driverStart.AddSeconds(1)
    $child.ExecutablePath = 'C:\synthetic\other.exe'
    Assert-MutationTestReject { Get-EncounterCleanupChild @($child) 42 $java $driverStart }
    Write-Host 'PASS offline encounter supervisor report and cleanup ownership assertions (8 rejection cases) and diagnostic formatting.'
}

function Get-EncounterHostSequence([string[]] $Operations, [bool] $Combined = $false) {
    @('ready', 'admissionArmed', 'clientAdmitted')
    if ($Combined) { @('dataArmed', 'dataVerified') }
    foreach ($operation in $Operations) { @($operation + 'Armed'; $operation + 'Verified') }
    @('clientDeparted', 'admissionArmed', 'clientAdmitted', 'clientDeparted', 'shutdown')
}

function Get-EncounterWriterSequence([int] $Steps, [bool] $Combined = $false) {
    'ready'
    if ($Combined) { @('initReady', 'initialized', 'registered') }
    for ($step = 1; $step -le $Steps; $step++) { 'verified' }
    'stopped'
}

function Get-EncounterProfile([bool] $Gameplay, [bool] $Chase, [bool] $Framework = $false, [bool] $Combined = $false, [bool] $Linked = $false, [bool] $Restricted = $false) {
    if (([int]$Gameplay + [int]$Chase + [int]$Framework + [int]$Combined + [int]$Linked + [int]$Restricted) -gt 1) { throw 'Conflicting isolated encounter profiles' }
    if ($Restricted) {
        return [pscustomobject]@{ Name = 'restricted'; ClientClass = 'net.rptools.maptool.headless.IsolatedRestrictedClient'; Operations = @('move', 'next') * 10 }
    }
    if ($Linked) {
        return [pscustomobject]@{ Name = 'linked'; ClientClass = 'net.rptools.maptool.headless.IsolatedLinkedClient'; Operations = @('move', 'next') }
    }
    if ($Combined) {
        return [pscustomobject]@{ Name = 'combined'; ClientClass = 'net.rptools.maptool.headless.IsolatedCombinedClient'; Operations = @('move', 'next') * 10 }
    }
    if ($Framework) {
        return [pscustomobject]@{ Name = 'framework'; ClientClass = 'net.rptools.maptool.headless.IsolatedFrameworkPursuitClient'; Operations = @('move', 'next') * 10 }
    }
    if ($Gameplay) {
        return [pscustomobject]@{ Name = 'gameplay'; ClientClass = 'net.rptools.maptool.headless.IsolatedGameplayClient'; Operations = @('move', 'reset', 'prefix', 'next') }
    }
    if ($Chase) {
        return [pscustomobject]@{ Name = 'chase'; ClientClass = 'net.rptools.maptool.headless.IsolatedChaseClient'; Operations = @('move', 'next') * 10 }
    }
    [pscustomobject]@{ Name = 'encounter'; ClientClass = 'net.rptools.maptool.headless.IsolatedEncounterClient'; Operations = @('move', 'next') * 10 }
}

function Assert-ChaseHostStep($Record, [int] $Step) {
    Assert-MutationCount $Record.nextCount ([int][Math]::Floor($Step / 2)) 'pursuit host initiative advances'
    Assert-MutationCount $Record.moveCount ([int][Math]::Ceiling($Step / 2)) 'pursuit host movements'
    foreach ($field in @('wireWrites', 'desktopWrites', 'verifiedWrites')) {
        Assert-MutationCount $Record.$field $Step "pursuit host $field"
    }
    if ($Record.type -ceq 'clientDeparted' -and ($Record.writesComplete -isnot [bool] -or !$Record.writesComplete)) {
        throw 'Pursuit host did not reconcile complete writes at departure'
    }
}

function Assert-FrameworkHostStep($Record, [int] $Step, [int] $DataWrites = 0, [switch] $Linked) {
    $next = [int][Math]::Floor($Step / 2)
    $deltas = if ($Linked) { 4 * $next } else { $next }
    Assert-MutationCount $Record.nextCount $next 'framework initiative advances'
    Assert-MutationCount $Record.moveCount ([int][Math]::Ceiling($Step / 2)) 'framework movements'
    Assert-MutationCount $Record.deltaCount $deltas 'framework callback deltas'
    foreach ($field in @('wireWrites', 'desktopWrites', 'verifiedWrites')) {
        Assert-MutationCount $Record.$field ($Step + $deltas + $DataWrites) "framework host $field"
    }
    if ($Record.type -ceq 'clientDeparted' -and ($Record.writesComplete -isnot [bool] -or !$Record.writesComplete)) {
        throw 'Framework host did not reconcile complete writes at departure'
    }
}

function Assert-CombinedData($Record, [bool] $Changed, [string] $Digest = '') {
    if ($Record.dataChanged -isnot [bool] -or $Record.dataChanged -ne $Changed -or
        $Record.dataSha256 -isnot [string] -or $Record.dataSha256 -cnotmatch '\A[0-9a-f]{64}\z' -or
        ($Digest -and $Record.dataSha256 -cne $Digest)) { throw 'Invalid combined datastore evidence' }
}

function Assert-CombinedHostStep($Record, [int] $Step, [bool] $Changed, [string] $Digest = '', [switch] $Linked, [switch] $Restricted) {
    $writes = if ($Linked -and $Changed) { 2 } else { [int]$Changed }
    if ($Restricted) { Assert-RestrictedHostCounts $Record $Step $writes }
    else { Assert-FrameworkHostStep $Record $Step $writes -Linked:$Linked }
    Assert-CombinedData $Record $Changed $Digest
    Assert-MutationCount $Record.dataWrites $writes 'host datastore writes'
    Assert-MutationCount $Record.importedWrites $writes 'host datastore imports'
    if ($Linked) { Assert-LinkedMaps $Record }
}

function Assert-CombinedClient($Record, [int] $Step, [bool] $Observer, [bool] $Changed, [string] $Digest, [switch] $Linked, [switch] $Restricted) {
    $wrote = !$Observer -and $Changed
    $writes = if ($Linked -and $wrote) { 2 } else { [int]$wrote }
    Assert-EncounterClient $Record $Step $Observer $false $true $writes -Linked:$Linked -Restricted:$Restricted
    Assert-CombinedData $Record $Changed $Digest
    Assert-MutationCount $Record.dataWrites $writes 'client datastore writes'
    $calls = if ($Observer) { 0 } else { $Step + [int][Math]::Floor($Step / 2) }
    Assert-MutationCount $Record.callbackCalls $calls 'registered callback calls'
    if ($Linked) {
        if ($Restricted) { Assert-RestrictedReads $Record $Step $Observer }
        else { Assert-LinkedReads $Record $Step $Observer }
        $confirmed = $wrote -and $Record.type -cin @('registered', 'verified', 'stopped')
        Assert-MutationCount $Record.dataSnapshotVerifiedWrites (2 * [int]$Changed) 'linked native datastore state'
        if ($Record.dataConfirmed -isnot [bool] -or $Record.dataConfirmed -ne $confirmed) {
            throw 'Linked host import confirmation is missing or premature'
        }
    }
    elseif ($Record.type -cin @('initReady', 'initialized', 'registered')) { Assert-MutationReadCount $Record 1 1 }
    if ($Record.registered -isnot [bool] -or $Record.registered -ne $wrote -or
        $Record.wireDataVerified -isnot [bool] -or !$Record.wireDataVerified -or
        $Record.wireAddOnsVerified -isnot [bool] -or !$Record.wireAddOnsVerified) { throw 'Invalid combined registration evidence' }
    if ($Linked) {
        if ($Record.dataEvidence -isnot [array] -or $Record.dataEvidence.Count -ne 2) { throw 'Both startup write records are required' }
        foreach ($progress in $Record.dataEvidence) { Assert-CombinedWrite $progress $wrote }
    } else {
        Assert-CombinedWrite $Record.dataEvidence $wrote
    }
}

function Assert-CombinedWrite($Progress, [bool] $Wrote) {
    if ($Progress -isnot [pscustomobject]) { throw 'Malformed startup write record' }
    foreach ($key in @('armed', 'notification', 'encoded', 'exactNotification', 'exactBaseline', 'typedEquivalent',
            'delegateEntered', 'delegateReturned', 'commandReturned', 'completed', 'scriptReturned')) {
        if ($progress.$key -isnot [bool] -or $progress.$key -ne $wrote) { throw "Invalid combined datastore phase $key" }
    }
    foreach ($key in @('uncertain', 'localUncertain', 'callbackTransferReturned')) {
        if ($progress.$key -isnot [bool] -or $progress.$key) { throw "Invalid combined datastore phase $key" }
    }
    if ($progress.failureStage -cne 'none' -or $progress.cleanupStage -cne 'none') { throw 'Combined datastore lifecycle failure' }
}

function Assert-FrameworkDriverEvidence($Record, [int] $Step, [switch] $Linked) {
    Assert-ChaseDriverEvidence $Record $Step
    $gameplay = $Record.gameplay
    if ($null -eq $gameplay -or @($gameplay.PSObject.Properties).Count -ne 4 -or
        $gameplay.phase -isnot [string] -or $gameplay.handler -isnot [string] -or
        $gameplay.effects -isnot [array] -or $gameplay.effects[0] -isnot [string] -or
        $gameplay.expectedVeto -isnot [bool] -or $gameplay.expectedVeto) { throw 'Missing framework callback evidence' }
    if ($Step % 2 -eq 1) {
        if ($gameplay.phase -cne 'move' -or $gameplay.handler -cne 'onTokenMove' -or
            $gameplay.effects.Count -ne 1 -or $gameplay.effects[0] -cne 'putToken') { throw 'Invalid movement callback evidence' }
    } elseif ($Linked) {
        Assert-LinkedEffects $gameplay $Step
    } else {
        $actors = @('A0000000000000000000000000000003', 'A0000000000000000000000000000004', 'A0000000000000000000000000000007', 'A0000000000000000000000000000008', 'A0000000000000000000000000000009')
        $turn = [int]($Step / 2)
        $actor = $actors[$turn % 5]
        $effect = if ($turn -le 5) { "setProperty:${actor}:FixtureCounter=ready" } else { "setState:${actor}:FixtureAlert=true" }
        if ($gameplay.phase -cne 'next' -or $gameplay.handler -cne 'onInitiativeChangeRequest,onInitiativeChange' -or
            $gameplay.effects.Count -ne 2 -or $gameplay.effects[0] -cne $effect -or
            $gameplay.effects[1] -isnot [string] -or $gameplay.effects[1] -cne 'updateInitiative') {
            throw 'Invalid initiative callback evidence'
        }
    }
}

function Format-ChaseInitialTcpEvidence($Rows, [int] $HostId, [int] $Port) {
    # Classify only the already selected rows. Never include endpoint or process values.
    $counts = [ordered]@{ rows = 0; loopbackOnly = 0; nonLoopback = 0; pidZeroTimeWait = 0
        hostProcess = 0; unrelatedNonlistener = 0; otherOwner = 0; localPortMatch = 0; remotePortMatch = 0 }
    foreach ($row in $Rows) {
        $counts.rows++
        if ($row.LocalAddress -ceq '127.0.0.1' -and
            ($row.State -ceq 'LISTENING' -or $row.RemoteAddress -ceq '127.0.0.1')) { $counts.loopbackOnly++ }
        else { $counts.nonLoopback++ }
        if ($row.ProcessId -eq 0 -and $row.State -ceq 'TIME_WAIT') { $counts.pidZeroTimeWait++ }
        elseif ($row.ProcessId -eq $HostId) { $counts.hostProcess++ }
        elseif ($row.State -cne 'LISTENING' -and $row.ProcessId -gt 0) { $counts.unrelatedNonlistener++ }
        else { $counts.otherOwner++ }
        if ($row.LocalPort -eq $Port) { $counts.localPortMatch++ }
        if ($row.RemotePort -eq $Port) { $counts.remotePortMatch++ }
    }
    $fields = foreach ($key in $counts.Keys) { "$key=$([Math]::Min($counts[$key], 1000))" }
    'Chase initial TCP evidence (counts capped at 1000): ' + ($fields -join ', ')
}

function Assert-ChaseDriverEvidence($Record, [int] $Step) {
    if ($Record.disposition -cne 'verified' -or !$Record.PSObject.Properties['movement']) { throw 'Missing verified pursuit movement disposition' }
    if ($Step % 2 -eq 0) {
        if ($null -ne $Record.movement) { throw 'Unexpected movement evidence on pursuit initiative advance' }
        return
    }
    $movement = $Record.movement
    if (!$movement -or $movement.actor -isnot [string] -or !$movement.actor -or $null -eq $movement.target) {
        throw 'Missing pursuit actor or selected target'
    }
    $turn = [int][Math]::Floor(($Step - 1) / 2)
    $actorSuffix = @('3', '4', '7', '8', '9')[$turn % 5]
    if ($movement.actor -cne ('A000000000000000000000000000000' + $actorSuffix)) { throw 'Unexpected pursuit actor' }
    $budget = if ($turn % 5 -eq 0) { 40 } else { 25 }
    Assert-MutationCount $movement.budget $budget 'pursuit movement budget'
    foreach ($number in @($movement.spent, $movement.targetCost)) {
        if (($number -isnot [int] -and $number -isnot [long]) -or $number -le 0) { throw 'Invalid pursuit movement cost' }
    }
    if ($movement.spent -gt $budget -or $movement.spent -gt $movement.targetCost -or @($movement.cells).Count -lt 2) {
        throw 'Pursuit movement exceeded budget or lacked a traveled path'
    }
    foreach ($cell in @($movement.cells) + @($movement.target) + @($movement.candidateCosts)) {
        foreach ($coordinate in @($cell.cellX, $cell.cellY)) {
            if (($coordinate -isnot [int] -and $coordinate -isnot [long]) -or $coordinate -lt -2 -or $coordinate -gt 32) {
                throw 'Invalid pursuit cell coordinate'
            }
        }
    }
    $candidates = @($movement.candidateCosts)
    if ($turn % 5 -eq 1) {
        if ($candidates.Count -ne 0) { throw 'Unexpected lead hero intercept candidates' }
    } else {
        if ($candidates.Count -lt 1 -or $candidates.Count -gt 8) { throw 'Missing or excessive pursuit candidates' }
        $seen = @{}
        foreach ($candidate in $candidates) {
            $key = "$($candidate.cellX),$($candidate.cellY)"
            if ($seen.ContainsKey($key)) { throw 'Duplicate pursuit candidate' }
            $seen[$key] = $true
            if ($candidate.status -ceq 'exhausted') {
                if ($null -ne $candidate.distance) { throw 'Exhausted pursuit candidate reported a distance' }
            } elseif ($candidate.status -cne 'success' -or ($candidate.distance -isnot [long] -and $candidate.distance -isnot [int]) -or $candidate.distance -le 0) {
                throw 'Invalid pursuit candidate status or cost'
            }
        }
        $selected = $candidates | Where-Object status -ceq 'success' | Sort-Object distance, cellY, cellX | Select-Object -First 1
        if (!$selected -or $selected.cellX -ne $movement.target.cellX -or $selected.cellY -ne $movement.target.cellY -or
            $selected.distance -ne $movement.targetCost) { throw 'Pursuit candidate selection does not match the reported costs and tie-break' }
    }
    $cost = 0; $diagonals = 0
    for ($index = 1; $index -lt $movement.cells.Count; $index++) {
        $dx = [Math]::Abs($movement.cells[$index].cellX - $movement.cells[$index - 1].cellX)
        $dy = [Math]::Abs($movement.cells[$index].cellY - $movement.cells[$index - 1].cellY)
        if ([Math]::Max($dx, $dy) -ne 1) { throw 'Nonadjacent pursuit path cells' }
        $cost += 5
        if ($dx -eq 1 -and $dy -eq 1) {
            $diagonals++
            if ($diagonals % 2 -eq 0) { $cost += 5 }
        }
    }
    if ($cost -ne $movement.spent) { throw 'Reported pursuit path cost differs from movement spent' }
}

function Write-ChaseDriverEvidence($Movement) {
    if ($null -eq $Movement) { return }
    $candidates = foreach ($candidate in $Movement.candidateCosts) {
        $distance = if ($candidate.status -ceq 'success') { $candidate.distance } else { 'exhausted' }
        "($($candidate.cellX),$($candidate.cellY))=$distance"
    }
    $cells = foreach ($cell in $Movement.cells) { "($($cell.cellX),$($cell.cellY))" }
    Write-Host "  Actor $($Movement.actor), budget $($Movement.budget), spent $($Movement.spent), selected ($($Movement.target.cellX),$($Movement.target.cellY)) at cost $($Movement.targetCost)."
    if ($candidates) { Write-Host "  Candidate costs: $($candidates -join ', ')" }
    Write-Host "  Verified path: $($cells -join ' -> ')"
}

function Test-ChaseSupervisor {
    $profile = Get-EncounterProfile $false $true
    if ($profile.Name -cne 'chase' -or $profile.ClientClass -cne 'net.rptools.maptool.headless.IsolatedChaseClient' -or
        ($profile.Operations -join ',') -cne ((@('move', 'next') * 10) -join ',')) { throw 'Incorrect pursuit launch profile' }
    Assert-MutationTestReject { Get-EncounterProfile $true $true }
    if ((Get-EncounterProfile $false $false).Name -cne 'encounter' -or (Get-EncounterProfile $true $false).Name -cne 'gameplay') {
        throw 'Previous encounter launch profiles changed'
    }
    $record = [pscustomobject]@{ nextCount = 0; moveCount = 1; wireWrites = 1; desktopWrites = 1; verifiedWrites = 1; disposition = 'verified'; movement = [pscustomobject]@{
        actor = 'A0000000000000000000000000000003'; budget = 40; target = @{ cellX = 14; cellY = 15 }; spent = 40; targetCost = 50
        cells = @(5..13 | ForEach-Object { @{ cellX = 14; cellY = $_ } })
        candidateCosts = @([pscustomobject]@{ cellX = 14; cellY = 15; status = 'success'; distance = 50 },
            [pscustomobject]@{ cellX = 15; cellY = 15; status = 'success'; distance = 50 })
    } }
    Assert-ChaseHostStep $record 1
    Assert-ChaseDriverEvidence $record 1
    Assert-MutationTestReject { Assert-ChaseHostStep $record 2 }
    $record.desktopWrites = 0
    Assert-MutationTestReject { Assert-ChaseHostStep $record 1 }
    $record.desktopWrites = 1
    Assert-MutationTestReject { Assert-ChaseDriverEvidence $record 2 }
    $record.movement.spent = 45
    Assert-MutationTestReject { Assert-ChaseDriverEvidence $record 1 }
    $record.movement.spent = 40
    $record.movement.target.cellX = 15
    Assert-MutationTestReject { Assert-ChaseDriverEvidence $record 1 }
    $record.movement = $null
    Assert-ChaseDriverEvidence $record 2
    Assert-MutationTestReject { Assert-ChaseDriverEvidence $record 1 }
    $listener = [pscustomobject]@{ LocalAddress = '127.0.0.1'; RemoteAddress = '0.0.0.0'; LocalPort = 65432
        RemotePort = 0; State = 'LISTENING'; ProcessId = 98765 }
    $timeWait = [pscustomobject]@{ LocalAddress = '127.0.0.1'; RemoteAddress = '127.0.0.1'; LocalPort = 65431
        RemotePort = 65432; State = 'TIME_WAIT'; ProcessId = 0 }
    $foreign = [pscustomobject]@{ LocalAddress = '192.0.2.1'; RemoteAddress = '198.51.100.2'; LocalPort = 65430
        RemotePort = 65432; State = 'ESTABLISHED'; ProcessId = 98764 }
    Assert-MutationTestReject { Assert-IsolatedPairTcpState @($listener, $timeWait) 98765 0 65432 'Unconnected' }
    Assert-MutationTestReject { Assert-IsolatedPairTcpState @($listener, $foreign) 98765 0 65432 'Unconnected' }
    $diagnostic = Format-ChaseInitialTcpEvidence @($listener, $timeWait, $foreign) 98765 65432
    if ($diagnostic -cne 'Chase initial TCP evidence (counts capped at 1000): rows=3, loopbackOnly=2, nonLoopback=1, pidZeroTimeWait=1, hostProcess=1, unrelatedNonlistener=1, otherOwner=0, localPortMatch=1, remotePortMatch=2') {
        throw 'Unexpected pursuit TCP diagnostic classification or output'
    }
    Write-Host 'PASS offline pursuit supervisor fixed launch profile, movement evidence and count rejection assertions.'
}

function Test-FrameworkSupervisor {
    $profile = Get-EncounterProfile $false $false $true
    if ($profile.Name -cne 'framework' -or $profile.ClientClass -cne 'net.rptools.maptool.headless.IsolatedFrameworkPursuitClient' -or
        ($profile.Operations -join ',') -cne ((@('move', 'next') * 10) -join ',')) { throw 'Incorrect framework pursuit profile' }
    Assert-MutationTestReject { Get-EncounterProfile $false $true $true }
    Assert-MutationTestReject { Get-EncounterProfile $true $false $true }
    $record = [pscustomobject]@{ step = 2; approvals = 2; elapsedMs = 15; type = 'verified'; username = 'mvp2e-writer'
        zoneSha256 = 'a' * 64; nextCount = 1; moveCount = 1; deltaCount = 1; initiativeWrites = 1; movementWrites = 1; deltaWrites = 1
        wireWrites = 3; desktopWrites = 3; verifiedWrites = 3; getZoneCount = 8; disposition = 'verified'; movement = $null
        gameplay = [pscustomobject]@{ phase = 'next'; handler = 'onInitiativeChangeRequest,onInitiativeChange'; expectedVeto = $false
            effects = @('setProperty:A0000000000000000000000000000004:FixtureCounter=ready', 'updateInitiative') } }
    Assert-EncounterClient $record 2 $false $false $true
    Assert-FrameworkHostStep $record 2
    Assert-FrameworkDriverEvidence $record 2
    $record.verifiedWrites = 2
    Assert-MutationTestReject { Assert-FrameworkHostStep $record 2 }
    $record.verifiedWrites = 3
    $record.deltaWrites = 0
    Assert-MutationTestReject { Assert-EncounterClient $record 2 $false $false $true }
    $record.deltaWrites = 1
    $record.gameplay.effects[0] = 'setProperty:A0000000000000000000000000000003:FixtureCounter=ready'
    Assert-MutationTestReject { Assert-FrameworkDriverEvidence $record 2 }
    $record.gameplay.effects[0] = 'setProperty:A0000000000000000000000000000004:FixtureCounter=ready'
    $record.gameplay.expectedVeto = $true
    Assert-MutationTestReject { Assert-FrameworkDriverEvidence $record 2 }
    $record.gameplay.expectedVeto = $false
    $record.gameplay.effects[0] = 'setState:A0000000000000000000000000000003:FixtureAlert=true'
    Assert-FrameworkDriverEvidence $record 20
    Assert-MutationTestReject { Assert-FrameworkDriverEvidence $record 10 }
    $effects = $record.gameplay.effects
    $record.gameplay.effects = $effects -join ','
    Assert-MutationTestReject { Assert-FrameworkDriverEvidence $record 20 }
    $record.gameplay.effects = @($effects -join ',')
    Assert-MutationTestReject { Assert-FrameworkDriverEvidence $record 20 }
    $record.gameplay.effects = @($effects[1], $effects[0])
    Assert-MutationTestReject { Assert-FrameworkDriverEvidence $record 20 }
    Write-Host 'PASS framework supervisor profile, exact effect evidence and partial/conflicting count rejection.'
}

function Test-CombinedSupervisor {
    $profile = Get-EncounterProfile $false $false $false $true
    if ($profile.Name -cne 'combined' -or $profile.ClientClass -cne 'net.rptools.maptool.headless.IsolatedCombinedClient' -or
        ($profile.Operations -join ',') -cne ((@('move', 'next') * 10) -join ',')) { throw 'Incorrect combined pursuit profile' }
    Assert-MutationTestReject { Get-EncounterProfile $false $false $true $true }
    Assert-MutationTestReject { Get-EncounterProfile $false $true $false $true }
    Assert-MutationTestReject { Get-EncounterProfile $true $false $false $true }
    $hostEvents = @(Get-EncounterHostSequence $profile.Operations $true)
    $writerEvents = @(Get-EncounterWriterSequence 20 $true)
    if ($hostEvents.Count -ne 50 -or ($hostEvents[0..4] -join ',') -cne 'ready,admissionArmed,clientAdmitted,dataArmed,dataVerified' -or
        $writerEvents.Count -ne 25 -or ($writerEvents[0..3] -join ',') -cne 'ready,initReady,initialized,registered') { throw 'Invalid combined startup sequence' }
    Assert-MutationTestReject { Assert-MutationSequence @([pscustomobject]@{ type = 'ready' }, [pscustomobject]@{ type = 'registered' }) $writerEvents 2 'writer' }
    $progress = [pscustomobject]@{ armed = $true; notification = $true; encoded = $true; exactNotification = $true; exactBaseline = $true; typedEquivalent = $true
        delegateEntered = $true; delegateReturned = $true; commandReturned = $true; completed = $true; scriptReturned = $true
        uncertain = $false; localUncertain = $false; callbackTransferReturned = $false; failureStage = 'none'; cleanupStage = 'none' }
    $record = [pscustomobject]@{ type = 'verified'; step = 2; username = 'mvp2e-writer'; zoneSha256 = 'a' * 64; dataSha256 = 'b' * 64
        dataChanged = $true; registered = $true; callbackCalls = 3; wireDataVerified = $true; wireAddOnsVerified = $true; dataEvidence = $progress
        nextCount = 1; moveCount = 1; deltaCount = 1; initiativeWrites = 1; movementWrites = 1; deltaWrites = 1; dataWrites = 1; importedWrites = 1
        wireWrites = 4; desktopWrites = 4; verifiedWrites = 4; getZoneCount = 8 }
    Assert-CombinedHostStep $record 2 $true ('b' * 64)
    Assert-CombinedClient $record 2 $false $true ('b' * 64)
    Assert-MutationTestReject { Assert-CombinedHostStep $record 2 $true ('c' * 64) }
    $record.importedWrites = 0
    Assert-MutationTestReject { Assert-CombinedHostStep $record 2 $true ('b' * 64) }
    $record.importedWrites = 1
    $record.registered = $false
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true ('b' * 64) }
    $record.registered = $true
    $record.callbackCalls = 2
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true ('b' * 64) }
    $record.callbackCalls = 3
    $record.dataEvidence.uncertain = $true
    Assert-MutationTestReject { Assert-CombinedClient $record 2 $false $true ('b' * 64) }
    Write-Host 'PASS combined supervisor startup ordering, datastore import, exact counts and registration rejection assertions.'
}

function Format-EncounterFailure($Failure, [string] $Source, [string] $Phase, [switch] $Restricted) {
    $diagnostic = Format-MutationFailure $Failure $Source $Phase -Restricted:$Restricted
    if ($Restricted) { $diagnostic += Format-RestrictedCounts $Failure }
    if ($Source -ceq 'MCP driver') {
        $stages = @('startup', 'launch_contract', 'mcp_client_start', 'discovery', 'native_ready', 'combined_initialize', 'combined_confirm', 'rejected_arguments', 'blocked_preview',
            'gameplay_prechecks', 'gameplay_move', 'gameplay_reset', 'gameplay_prefix', 'gameplay_next',
            'default_previews', 'denied_approval', 'wait_step', 'before_step', 'path_preview', 'move_preview',
            'move_approval', 'next_preview', 'next_approval', 'after_step', 'wait_stop', 'final_state',
            'mcp_client_dispose', 'mcp_pipe_close', 'mcp_server_completion', 'native_process_exit', 'native_exit_code',
            'native_process_dispose', 'mcp_stream_dispose', 'writer_stop_report')
        $categories = @('validation', 'mcp_protocol', 'timeout', 'cancelled', 'disposed', 'win32', 'invalid_operation', 'io', 'json', 'unexpected')
        if ($Failure.stage -is [string] -and $Failure.stage -cin $stages -and !$diagnostic.Contains("stage=$($Failure.stage)")) {
            $diagnostic += ". stage=$($Failure.stage)"
        }
        if ($Failure.category -is [string] -and $Failure.category -cin $categories -and !$diagnostic.Contains("category=$($Failure.category)")) {
            $diagnostic += ". category=$($Failure.category)"
        }
        if (($Failure.line -is [int] -or $Failure.line -is [long]) -and $Failure.line -ge 0 -and $Failure.line -le 5000) {
            $diagnostic += ". line=$($Failure.line)"
        }
        if (($Failure.step -is [int] -or $Failure.step -is [long]) -and $Failure.step -ge 0 -and $Failure.step -le 20) {
            $diagnostic += ". step=$($Failure.step)"
        }
        if ($Failure.outcome -is [string] -and $Failure.outcome -cin @('unsent', 'verified', 'uncertain', 'preview', 'veto_held')) {
            $diagnostic += ". outcome=$($Failure.outcome)"
        }
    } elseif ($Source -ceq 'writer' -and $Failure.stage -is [string] -and $Failure.stage -ceq 'adapter') {
        $diagnostic += '. stage=adapter'
    }
    $diagnostic
}

function Read-EncounterReport([string] $Report, [bool] $Complete, [string] $Source, [string] $Phase, [switch] $Restricted) {
    $records = @(Read-IsolatedHostReport $Report -Complete:$Complete)
    $failure = $records | Where-Object type -ceq 'failure' | Select-Object -First 1
    if ($failure) { throw (Format-EncounterFailure $failure $Source $Phase -Restricted:$Restricted) }
    $records
}

function Write-EncounterDiagnosticReports($Run, [string] $Phase) {
    $reports = [ordered]@{ 'MCP driver' = $Run.DriverReport; writer = $Run.WriterReport; host = $Run.HostReport; observer = $Run.ObserverReport }
    $allowedEvents = @('started', 'ready', 'initReady', 'initialized', 'registered', 'dataArmed', 'dataVerified', 'admissionArmed', 'clientAdmitted', 'moveArmed', 'moveVerified', 'nextArmed',
        'nextVerified', 'resetArmed', 'resetVerified', 'prefixArmed', 'prefixVerified', 'verified', 'stopped', 'clientDeparted', 'shutdown', 'failure')
    foreach ($source in $reports.Keys) {
        try {
            $records = @(Read-IsolatedHostReport $reports[$source])
            $failure = $records | Where-Object type -ceq 'failure' | Select-Object -First 1
            if ($failure) { Write-Host (Format-EncounterFailure $failure $source $Phase -Restricted:($Run.Profile -ceq 'restricted')) }
            if (!$records.Count) { Write-Host "Encounter $source emitted no complete evidence during $Phase."; continue }
            $last = $records[-1]
            if ($last.type -is [string] -and $last.type -cin $allowedEvents) {
                $details = "Encounter $source last complete event=$($last.type)"
                foreach ($field in @('step', 'approvals', 'wireWrites', 'movementWrites', 'initiativeWrites', 'getZoneCount', 'nextCount', 'moveCount', 'dataWrites', 'importedWrites', 'callbackCalls')) {
                    $value = $last.$field
                    if ($Run.Profile -ceq 'restricted' -and $field -ceq 'wireWrites') { continue }
                    if (($value -is [int] -or $value -is [long]) -and $value -ge 0 -and $value -le 512) { $details += ", $field=$value" }
                }
                if ($Run.Profile -ceq 'restricted') { $details += Format-RestrictedCounts $last -IncludeTotals }
                Write-Host $details
            } else { Write-Host "Encounter $source emitted an unrecognized event during $Phase." }
        } catch {
            Write-Host "Encounter $source evidence could not be read safely during $Phase."
        }
    }
}

function Assert-EncounterOwnedChild($Candidate, [int] $DriverId, [string] $JavaExecutable, $DriverStartTime) {
    if (!$Candidate -or $DriverId -le 0 -or $Candidate.ParentProcessId -ne $DriverId -or
        ($Candidate.ProcessId -isnot [uint32] -and $Candidate.ProcessId -isnot [int] -and $Candidate.ProcessId -isnot [long]) -or
        $Candidate.ProcessId -le 0 -or
        $Candidate.ProcessId -gt [int]::MaxValue -or $Candidate.ExecutablePath -isnot [string] -or
        [string]::IsNullOrWhiteSpace($Candidate.ExecutablePath) -or [string]::IsNullOrWhiteSpace($JavaExecutable) -or
        $Candidate.ExecutablePath -ine $JavaExecutable -or $DriverStartTime -isnot [datetime] -or
        $Candidate.CreationDate -isnot [datetime] -or $Candidate.CreationDate.ToUniversalTime() -lt $DriverStartTime.ToUniversalTime()) {
        throw 'Encounter JVM ownership could not be confirmed'
    }
}

function Get-EncounterCleanupChild($Candidates, [int] $DriverId, [string] $JavaExecutable, $DriverStartTime) {
    $owned = @()
    foreach ($candidate in $Candidates) {
        # An older process may report a reused parent PID. Only a confirmed pre-existing
        # creation time lets us exclude it; missing ownership metadata is inconclusive.
        if ($DriverStartTime -is [datetime] -and $candidate.CreationDate -is [datetime] -and
            $candidate.CreationDate.ToUniversalTime() -lt $DriverStartTime.ToUniversalTime()) { continue }
        Assert-EncounterOwnedChild $candidate $DriverId $JavaExecutable $DriverStartTime
        $owned += $candidate
    }
    if ($owned.Count -gt 1) { throw 'Unexpected additional JVM children of the encounter driver' }
    $owned
}

function Open-EncounterWriterProcess($Candidate, [int] $DriverId, [string] $JavaExecutable, $DriverStartTime) {
    Assert-EncounterOwnedChild $Candidate $DriverId $JavaExecutable $DriverStartTime
    $writerId = [int]$Candidate.ProcessId
    $process = [Diagnostics.Process]::GetProcessById($writerId)
    try {
        $null = $process.Handle
        # Confirm the process still has the same ownership after opening its OS handle.
        $current = Get-CimInstance Win32_Process -Filter "ProcessId = $writerId"
        Assert-EncounterOwnedChild $current $DriverId $JavaExecutable $DriverStartTime
        if ($current.CreationDate.ToUniversalTime() -ne $Candidate.CreationDate.ToUniversalTime() -or
            $process.MainModule.FileName -ine $JavaExecutable -or
            [Math]::Abs(($process.StartTime.ToUniversalTime() - $current.CreationDate.ToUniversalTime()).TotalMilliseconds) -gt 1) {
            throw 'Encounter JVM process identity changed during verification'
        }
        return $process
    } catch {
        $process.Dispose()
        throw
    }
}

function Get-EncounterWriterProcess($Run, $Record) {
    if ($Record.type -cne 'started' -or ($Record.pid -isnot [int] -and $Record.pid -isnot [long]) -or
        $Record.pid -le 0 -or $Record.pid -gt [int]::MaxValue) {
        throw 'The driver reported an invalid JVM process ID'
    }
    $writerId = [int]$Record.pid
    if ($Run.WriterProcess) {
        if ($Run.WriterProcess.Id -ne $writerId) { throw 'The driver JVM identity changed' }
        return
    }
    $candidate = Get-CimInstance Win32_Process -Filter "ProcessId = $writerId"
    $Run.WriterProcess = Open-EncounterWriterProcess $candidate $Run.DriverChild.Process.Id $Run.JavaExecutable $Run.DriverStartTime
}

function Wait-EncounterPhase($Run, [int] $HostCount, [int] $WriterCount, [int] $DriverCount, [int] $ObserverCount,
    [string] $TcpPhase, [int] $Timeout, [string] $Phase, [switch] $DriverExit, [switch] $ObserverExit, [switch] $HostExit) {
    $combined = $Run.Profile -cin @('combined','linked','restricted')
    $restricted = $Run.Profile -ceq 'restricted'
    $hostSequence = @(Get-EncounterHostSequence $Run.Operations $combined)
    $writerSequence = @(Get-EncounterWriterSequence $Run.Operations.Count $combined)
    $driverSequence = @('started') + @(Get-EncounterWriterSequence $Run.Operations.Count)
    if ($combined) { $driverSequence = @('started', 'initialized') + @(Get-EncounterWriterSequence $Run.Operations.Count) }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $hostExited = $Run.HostChild.Process.HasExited
        $driverExited = $Run.DriverChild -and $Run.DriverChild.Process.HasExited
        $observerExited = $Run.ObserverChild -and $Run.ObserverChild.Process.HasExited
        $hostRecords = @(Read-EncounterReport $Run.HostReport $hostExited 'host' $Phase -Restricted:$restricted)
        $writerRecords = @()
        $driverRecords = @()
        $observerRecords = @()
        if ($Run.DriverChild) {
            $driverRecords = @(Read-EncounterReport $Run.DriverReport $driverExited 'MCP driver' $Phase -Restricted:$restricted)
            if ($driverRecords.Count) { Get-EncounterWriterProcess $Run $driverRecords[0] }
            $writerRecords = @(Read-EncounterReport $Run.WriterReport $driverExited 'writer' $Phase -Restricted:$restricted)
        }
        if ($Run.ObserverChild) {
            $observerRecords = @(Read-EncounterReport $Run.ObserverReport $observerExited 'observer' $Phase -Restricted:$restricted)
        }
        Assert-MutationSequence $hostRecords $hostSequence $HostCount 'host'
        Assert-MutationSequence $writerRecords $writerSequence $WriterCount 'writer'
        Assert-MutationSequence $driverRecords $driverSequence $DriverCount 'MCP driver'
        Assert-MutationSequence $observerRecords @('ready', 'stopped') $ObserverCount 'observer'
        if ($hostExited -and (!$HostExit -or $Run.HostChild.Process.ExitCode -ne 0 -or $hostRecords.Count -ne $HostCount)) {
            throw "Unexpected encounter host exit during $Phase"
        }
        if ($driverExited -and (!$DriverExit -or $Run.DriverChild.Process.ExitCode -ne 0 -or
            $driverRecords.Count -ne $DriverCount -or $writerRecords.Count -ne $WriterCount)) {
            throw "Unexpected encounter MCP driver exit during $Phase"
        }
        if ($Run.WriterProcess -and $Run.WriterProcess.HasExited -and !$DriverExit) { throw "Unexpected encounter JVM exit during $Phase" }
        if ($observerExited -and (!$ObserverExit -or $Run.ObserverChild.Process.ExitCode -ne 0 -or $observerRecords.Count -ne $ObserverCount)) {
            throw "Unexpected encounter observer exit during $Phase"
        }
        if ($TcpPhase) {
            $clientId = if ($Run.ObserverChild) { $Run.ObserverChild.Process.Id } elseif ($Run.WriterProcess -and !$Run.WriterProcess.HasExited) { $Run.WriterProcess.Id } else { 0 }
            if ($clientId -eq 0 -and $TcpPhase -ceq 'Connecting') {
                # The driver must publish its owned child PID before the pair can be accepted.
                # Without it we may only inspect the already verified host listener.
                Assert-IsolatedListener $Run.HostChild.Process.Id $Run.Port
            } else {
                if ($TcpPhase -ceq 'Departing' -and !$Run.ObserverChild) { $clientId = $Run.WriterProcess.Id }
                Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $Run.HostChild.Process.Id $clientId $Run.Port) `
                    $Run.HostChild.Process.Id $clientId $Run.Port $TcpPhase $Run.RetiredPort
            }
        }
        if ($hostRecords.Count -eq $HostCount -and $writerRecords.Count -eq $WriterCount -and
            $driverRecords.Count -eq $DriverCount -and $observerRecords.Count -eq $ObserverCount -and
            (!$HostExit -or $hostExited) -and (!$DriverExit -or ($driverExited -and $Run.WriterProcess.HasExited)) -and
            (!$ObserverExit -or $observerExited)) {
            return [pscustomobject]@{ Host = $hostRecords; Writer = $writerRecords; Driver = $driverRecords; Observer = $observerRecords }
        }
        Start-Sleep -Milliseconds 250
    } while ($clock.Elapsed.TotalSeconds -lt $Timeout)
    throw "Isolated encounter validation timed out during $Phase"
}

function Send-EncounterDriverLaunch($Run, $ClientBuild, $WriterStage, [string] $Dotnet, [string] $DriverDll, [string] $Password) {
    $launch = New-IsolatedJavaLaunch $ClientBuild $WriterStage 'client' $Run.ClientClass @($Run.WriterReport, 'writer') $Run.Port
    $Run.JavaExecutable = $launch.Start.FileName
    $launchData = @{ java = $Run.JavaExecutable; arguments = $launch.JavaArguments; hostPid = $Run.HostChild.Process.Id
        hostRoot = $Run.HostRoot; port = $Run.Port }
    # Reuse the isolated Java working directory and cleared environment for the MCP driver.
    $launch.Start.FileName = $Dotnet
    $launch.Start.Arguments = ConvertTo-WindowsArgument $DriverDll
    if ($Run.Profile -ceq 'gameplay') { $launch.Start.Arguments += ' gameplay' }
    elseif ($Run.Profile -ceq 'chase') { $launch.Start.Arguments += ' chase' }
    elseif ($Run.Profile -ceq 'framework') { $launch.Start.Arguments += ' framework' }
    elseif ($Run.Profile -ceq 'combined') { $launch.Start.Arguments += ' combined' }
    elseif ($Run.Profile -ceq 'linked') { $launch.Start.Arguments += ' linked' }
    elseif ($Run.Profile -ceq 'restricted') { $launch.Start.Arguments += ' restricted' }
    elseif ($Run.Profile -cne 'encounter') { throw 'Unknown isolated encounter launch profile' }
    $Run.DriverChild = Start-IsolatedProcess $WriterStage $launch.Start
    $Run.DriverStartTime = $Run.DriverChild.Process.StartTime
    Send-MutationControl $Run.DriverChild (ConvertTo-Json -InputObject $launchData -Compress -Depth 4)
    Send-MutationControl $Run.DriverChild $Password
}

function Stop-EncounterDriver($Run, $Stage) {
    $Stage.RetainForCleanup = $true
    if (!$Run.DriverChild) {
        Close-IsolatedPassiveChild $Stage $null
        $Stage.RetainForCleanup = $false
        return
    }
    # Ending the private control pipe lets the driver dispose its real NativeAdapterProcess.
    # Do not kill the supervisor first and orphan a JVM if its child is still active.
    if (!$Run.DriverChild.Process.HasExited) {
        try { $Run.DriverChild.Process.StandardInput.Close() } catch { }
        $null = $Run.DriverChild.Process.WaitForExit(20000)
    }
    if ($Run.WriterProcess -and !$Run.WriterProcess.HasExited) {
        $Run.WriterProcess.Kill()
        if (!$Run.WriterProcess.WaitForExit(5000)) { throw 'The owned encounter writer JVM did not exit' }
    }
    # Once the driver exits, it cannot spawn a new child during the final ownership check.
    Stop-IsolatedChild $Run.DriverChild $false
    $driverId = $Run.DriverChild.Process.Id
    $candidates = @(Get-CimInstance Win32_Process -Filter "ParentProcessId = $driverId")
    $children = @(Get-EncounterCleanupChild $candidates $driverId $Run.JavaExecutable $Run.DriverStartTime)
    if ($children.Count -eq 1) {
        if ($Run.WriterProcess) { throw 'Unexpected remaining child after the verified encounter JVM exited' }
        $Run.WriterProcess = Open-EncounterWriterProcess $children[0] $driverId $Run.JavaExecutable $Run.DriverStartTime
    }
    if ($Run.WriterProcess -and !$Run.WriterProcess.HasExited) {
        $Run.WriterProcess.Kill()
        if (!$Run.WriterProcess.WaitForExit(5000)) { throw 'The owned encounter writer JVM did not exit' }
    }
    Close-IsolatedPassiveChild $Stage $Run.DriverChild
    $Stage.RetainForCleanup = $false
}

function Write-EncounterTimings([string] $Operation, [double[]] $Timings) {
    if ($Timings.Count -ne 10) { throw 'Incomplete encounter timing evidence' }
    $stats = $Timings | Measure-Object -Minimum -Average -Maximum
    Write-Host ('  {0}: min {1:F0} ms, avg {2:F0} ms, max {3:F0} ms' -f $Operation, $stats.Minimum, $stats.Average, $stats.Maximum)
}

function Invoke-IsolatedEncounterHost($HostBuild, $ClientBuild, $HostStage, $WriterStage, $ObserverStage, [string] $Dotnet, [string] $DriverDll, [switch] $Gameplay, [switch] $Chase, [switch] $Framework, [switch] $Combined, [switch] $Linked, [switch] $Restricted) {
    $profile = Get-EncounterProfile $Gameplay $Chase $Framework $Combined $Linked $Restricted
    # Reuse the linked three-map checks and combined one-shot initialization.
    $Linked = $Linked -or $Restricted
    $Combined = $Combined -or $Linked
    $combinedChecks = @{ Linked = $Linked; Restricted = $Restricted }
    $hostOffset = if ($Combined) { 2 } else { 0 }
    $writerOffset = if ($Combined) { 3 } else { 0 }
    $driverOffset = if ($Combined) { 1 } else { 0 }
    $operations = $profile.Operations
    $steps = $operations.Count
    $run = [pscustomobject]@{
        Profile = $profile.Name
        Operations = $operations
        ClientClass = $profile.ClientClass
        HostRoot = $HostStage.Root; HostReport = Join-Path $HostStage.Root 'host.jsonl'
        WriterReport = Join-Path $WriterStage.Root 'writer.jsonl'; DriverReport = Join-Path $WriterStage.Root 'driver.jsonl'
        ObserverReport = Join-Path $ObserverStage.Root 'observer.jsonl'; HostChild = $null; DriverChild = $null
        WriterProcess = $null; ObserverChild = $null; Port = 0; RetiredPort = 0; JavaExecutable = $null
        DriverStartTime = $null
    }
    $gmPassword = $null
    $hostId = 0; $writerId = 0; $observerId = 0; $driverId = 0
    $completed = $false; $cleanupComplete = $false
    try {
        $run.HostChild = Start-IsolatedJava $HostBuild $HostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @($run.HostReport, $run.Profile)
        $hostId = $run.HostChild.Process.Id
        $gmPassword = New-IsolatedPassword
        Send-MutationControl $run.HostChild $gmPassword
        Send-MutationControl $run.HostChild (New-IsolatedPassword)
        $phase = Wait-EncounterPhase $run 1 0 0 0 '' 120 'host readiness'
        $ready = $phase.Host[0]
        if (($ready.port -isnot [int] -and $ready.port -isnot [long]) -or $ready.port -lt 1 -or
            $ready.port -gt 65535 -or $ready.address -cne '127.0.0.1' -or $ready.hostName -cne 'mvp2e-host') {
            throw 'Invalid synthetic encounter host endpoint or identity'
        }
        $run.Port = [int]$ready.port
        Assert-MutationDigest $ready
        if ($Chase) { Assert-ChaseHostStep $ready 0 }
        if ($Framework) { Assert-FrameworkHostStep $ready 0 }
        if ($Combined) { Assert-CombinedHostStep $ready 0 $false @combinedChecks }
        if ($Restricted) { Assert-RestrictedSchedule $ready.gameplaySchedule }
        $initialRows = @(Get-IsolatedPairTcpRows $hostId 0 $run.Port)
        try {
            Assert-IsolatedPairTcpState $initialRows $hostId 0 $run.Port 'Unconnected'
        } catch {
            if ($Chase) {
                try { Write-Host (Format-ChaseInitialTcpEvidence $initialRows $hostId $run.Port) }
                catch { Write-Host 'Chase initial TCP evidence could not be classified.' }
            }
            throw
        }
        Write-Host 'Synthetic in-memory encounter ready; owned loopback listener verified.'

        Send-MutationControl $run.HostChild 'ADMIT_WRITER'
        $phase = Wait-EncounterPhase $run 2 0 0 0 'Unconnected' 15 'writer admission arm'
        if ($phase.Host[1].name -cne 'mvp2e-writer') { throw 'Unexpected encounter writer admission arm' }
        Send-EncounterDriverLaunch $run $ClientBuild $WriterStage $Dotnet $DriverDll $gmPassword
        $driverId = $run.DriverChild.Process.Id
        if ($Combined) { $phase = Wait-EncounterPhase $run 3 2 1 0 'Connecting' 120 'initialization readiness' }
        else { $phase = Wait-EncounterPhase $run 3 1 2 0 'Connecting' 120 'writer readiness' }
        $writerId = $run.WriterProcess.Id
        Assert-MutationRoster $phase.Host[2] 'mvp2e-writer' 2
        if ($Combined) {
            foreach ($record in $phase.Writer) {
                Assert-CombinedClient $record 0 $false $false $ready.dataSha256 @combinedChecks
                Assert-EncounterDigests $ready $record -Linked:$Linked
            }
        } else {
            Assert-EncounterClient $phase.Writer[0] 0 $false $Gameplay $Framework
            Assert-MutationCount $phase.Driver[1].approvals 0 'initial MCP approvals'
        }
        Assert-EncounterDigests $ready $phase.Writer[0] -Linked:$Linked
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows 0 $driverId 0) 0 $driverId 0 'Closed'
        $rows = @(Get-IsolatedPairTcpRows $hostId $writerId $run.Port)
        Assert-IsolatedPairTcpState $rows $hostId $writerId $run.Port 'Connected'
        $writerPort = ($rows | Where-Object ProcessId -eq $writerId).LocalPort
        Write-Host 'MCP writer ready; initial native digest, GM admission and owned TCP pair verified.'

        $previous = $ready
        $dataDigest = ''
        if ($Combined) {
            Send-MutationControl $run.HostChild 'DATA'
            $phase = Wait-EncounterPhase $run 4 2 1 0 'Connected' 15 'initialization arm'
            Assert-EncounterStep $phase.Host[-1] 0
            if ($phase.Host[-1].name -cne 'mvp2e-writer') { throw 'Unexpected initialization arm identity' }
            Assert-CombinedHostStep $phase.Host[-1] 0 $false $ready.dataSha256 @combinedChecks
            Assert-EncounterDigests $ready $phase.Host[-1] -Linked:$Linked
            $startupClock = [Diagnostics.Stopwatch]::StartNew()
            Send-MutationControl $run.DriverChild 'INITIALIZE'
            $phase = Wait-EncounterPhase $run 5 3 2 0 'Connected' 60 'initialization verification'
            $dataReady = $phase.Host[-1]
            Assert-EncounterStep $dataReady 0
            if ($dataReady.name -cne 'mvp2e-writer') { throw 'Unexpected initialization verification identity' }
            Assert-CombinedHostStep $dataReady 0 $true @combinedChecks
            Assert-EncounterDigests $ready $dataReady -Linked:$Linked
            $dataDigest = $dataReady.dataSha256
            if ($dataDigest -ceq $ready.dataSha256) { throw 'Initializer did not change the expected datastore digest' }
            Assert-CombinedClient $phase.Writer[-1] 0 $false $true $dataDigest @combinedChecks
            Assert-EncounterDigests $dataReady $phase.Writer[-1] -Linked:$Linked
            Assert-MutationCount $phase.Driver[-1].approvals 0 'initialization MCP approvals'
            $importMs = $startupClock.ElapsedMilliseconds
            Send-MutationControl $run.DriverChild 'CONFIRM'
            $phase = Wait-EncounterPhase $run 5 4 3 0 'Connected' 60 'registered gameplay readiness'
            Assert-CombinedClient $phase.Writer[-1] 0 $false $true $dataDigest @combinedChecks
            Assert-EncounterDigests $dataReady $phase.Writer[-1] -Linked:$Linked
            Assert-MutationCount $phase.Driver[-1].approvals 0 'registered MCP approvals'
            if ($phase.Driver[-1].postDenialVerified -isnot [bool] -or !$phase.Driver[-1].postDenialVerified) {
                throw 'Missing fresh post-denial preview evidence'
            }
            $previous = $dataReady
            Write-Host 'PASS initialization, host data import and registration confirmed on the existing MCP writer connection.'
            Write-Host "Combined initialization through host verification took $importMs ms. Including confirmation and gameplay prechecks took $($startupClock.ElapsedMilliseconds) ms."
        }
        $moveTimings = @(); $nextTimings = @()
        $total = [Diagnostics.Stopwatch]::StartNew()
        for ($step = 1; $step -le $steps; $step++) {
            $operation = $operations[$step - 1].ToUpperInvariant()
            $hostCount = 3 + $hostOffset + (2 * ($step - 1))
            Send-MutationControl $run.HostChild $operation
            $phase = Wait-EncounterPhase $run ($hostCount + 1) ($step + $writerOffset) ($step + 1 + $driverOffset) 0 'Connected' 15 "step $step host arm"
            Assert-EncounterStep $phase.Host[$hostCount] $step
            if ($phase.Host[$hostCount].name -cne 'mvp2e-writer') { throw 'Encounter arm named an unexpected writer' }
            if ($Linked) {
                Assert-CombinedHostStep $phase.Host[$hostCount] ($step - 1) $true $dataDigest @combinedChecks
                if ($Restricted) { Assert-RestrictedManifest $phase.Host[$hostCount].gameplay $ready.gameplaySchedule[$step - 1] }
                Assert-EncounterDigests $previous $phase.Host[$hostCount] -Linked
            }
            Send-MutationControl $run.DriverChild "STEP $step"
            $phase = Wait-EncounterPhase $run ($hostCount + 2) ($step + 1 + $writerOffset) ($step + 2 + $driverOffset) 0 'Connected' 45 "step $step verification"
            $verified = $phase.Host[$hostCount + 1]
            $writerEvidence = $phase.Writer[$step + $writerOffset]
            $driverEvidence = $phase.Driver[$step + 1 + $driverOffset]
            Assert-EncounterStep $verified $step
            if ($Combined) { Assert-CombinedClient $writerEvidence $step $false $true $dataDigest @combinedChecks }
            else { Assert-EncounterClient $writerEvidence $step $false $Gameplay $Framework }
            Assert-EncounterDriverStep $driverEvidence $step $Gameplay
            if ($Gameplay) { Assert-GameplayHostFrames $verified $step }
            if ($Chase) {
                Assert-ChaseHostStep $verified $step
                Assert-ChaseDriverEvidence $phase.Driver[$step + 1] $step
            }
            if ($Framework -or $Combined) {
                if ($Combined) { Assert-CombinedHostStep $verified $step $true $dataDigest @combinedChecks }
                else { Assert-FrameworkHostStep $verified $step }
                if ($Restricted) {
                    Assert-ChaseDriverEvidence $driverEvidence $step
                    Assert-RestrictedManifest $driverEvidence.gameplay $ready.gameplaySchedule[$step - 1]
                } else { Assert-FrameworkDriverEvidence $driverEvidence $step -Linked:$Linked }
            }
            Assert-EncounterDigests $verified $writerEvidence -Linked:$Linked
            if ($verified.zoneSha256 -ceq $previous.zoneSha256) { throw 'Encounter step did not change the canonical zone digest' }
            if ($Restricted) { Assert-RestrictedTransition $previous $verified $step }
            elseif ($Linked) { Assert-LinkedTransition $previous $verified $step }
            $previous = $verified
            if ($operation -ceq 'NEXT') { $nextTimings += $driverEvidence.elapsedMs }
            else { $moveTimings += $driverEvidence.elapsedMs }
            $outcome = if ($Gameplay) { $driverEvidence.disposition } else { 'verified' }
            Write-Host "PASS step $step ($operation, $outcome) in $($driverEvidence.elapsedMs) ms. MCP approval and host digest agree."
            if ($Chase -or $Framework -or $Combined) { Write-ChaseDriverEvidence $driverEvidence.movement }
        }
        $total.Stop()
        Write-Host ('{0} operations verified in {1:F2} seconds (including host arm and verification).' -f $steps, $total.Elapsed.TotalSeconds)
        if (!$Gameplay -and (!$Linked -or $Restricted)) {
            Write-EncounterTimings 'MCP movement' $moveTimings
            Write-EncounterTimings 'MCP initiative' $nextTimings
        }

        Send-MutationControl $run.DriverChild 'stop' -Close
        $departed = 4 + 2 * $steps + $hostOffset
        $writerCount = $steps + 2 + $writerOffset
        $driverCount = $steps + 3 + $driverOffset
        $phase = Wait-EncounterPhase $run $departed $writerCount $driverCount 0 'Departing' 30 'writer departure' -DriverExit
        Assert-MutationRoster $phase.Host[-1] 'mvp2e-writer' 1
        if ($Combined) { Assert-CombinedClient $phase.Writer[-1] $steps $false $true $dataDigest @combinedChecks }
        else { Assert-EncounterClient $phase.Writer[-1] $steps $false $Gameplay $Framework }
        Assert-MutationReadCount $phase.Host[-1] $steps 512
        Assert-MutationCount $phase.Host[-1].getZoneCount $phase.Writer[-1].getZoneCount 'writer host/client read agreement'
        Assert-MutationCount $phase.Driver[-1].approvals $steps 'final MCP approvals'
        Assert-EncounterDigests $previous $phase.Writer[-1] -Linked:$Linked
        if ($Gameplay) { Assert-GameplayHostFrames $phase.Host[-1] $steps }
        if ($Chase) { Assert-ChaseHostStep $phase.Host[-1] $steps }
        if ($Framework) { Assert-FrameworkHostStep $phase.Host[-1] $steps }
        if ($Combined) { Assert-CombinedHostStep $phase.Host[-1] $steps $true $dataDigest @combinedChecks }
        if ($Linked) { Assert-EncounterDigests $previous $phase.Host[-1] -Linked }
        Wait-MutationDeparture $run.HostChild ([pscustomobject]@{ Process = $run.WriterProcess }) $run.Port 0
        $run.RetiredPort = $writerPort
        Write-Host 'MCP driver and native writer exited; roster and TCP departure verified.'

        Send-MutationControl $run.HostChild 'ADMIT_OBSERVER'
        $phase = Wait-EncounterPhase $run ($departed + 1) $writerCount $driverCount 0 'Unconnected' 15 'observer admission arm' -DriverExit
        if ($phase.Host[-1].name -cne 'mvp2e-observer') { throw 'Unexpected encounter observer admission arm' }
        $run.ObserverChild = Start-IsolatedJava $ClientBuild $ObserverStage 'client' $run.ClientClass @($run.ObserverReport, 'observer') $run.Port
        $observerId = $run.ObserverChild.Process.Id
        Send-MutationControl $run.ObserverChild $gmPassword
        $gmPassword = $null
        $phase = Wait-EncounterPhase $run ($departed + 2) $writerCount $driverCount 1 'Connecting' 120 'observer readiness' -DriverExit
        Assert-MutationRoster $phase.Host[-1] 'mvp2e-observer' 2
        if ($Combined) { Assert-CombinedClient $phase.Observer[0] $steps $true $true $dataDigest @combinedChecks }
        else { Assert-EncounterClient $phase.Observer[0] $steps $true $Gameplay $Framework }
        Assert-EncounterDigests $previous $phase.Observer[0] -Linked:$Linked
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $observerId $run.Port) $hostId $observerId $run.Port 'Connected' $run.RetiredPort
        Write-Host 'PASS fresh read-only GM observer confirmed the final canonical zone digest with zero writes.'

        Send-MutationControl $run.ObserverChild 'stop' -Close
        $phase = Wait-EncounterPhase $run ($departed + 3) $writerCount $driverCount 2 'Departing' 30 'observer departure' -DriverExit -ObserverExit
        Assert-MutationRoster $phase.Host[-1] 'mvp2e-observer' 1
        if ($Combined) { Assert-CombinedClient $phase.Observer[1] $steps $true $true $dataDigest @combinedChecks }
        else { Assert-EncounterClient $phase.Observer[1] $steps $true $Gameplay $Framework }
        $readCount = if ($Linked) { 3 } else { 1 }
        Assert-MutationReadCount $phase.Host[-1] $readCount $readCount
        if ($Gameplay) { Assert-GameplayHostFrames $phase.Host[-1] $steps }
        if ($Chase) { Assert-ChaseHostStep $phase.Host[-1] $steps }
        if ($Framework) { Assert-FrameworkHostStep $phase.Host[-1] $steps }
        if ($Combined) { Assert-CombinedHostStep $phase.Host[-1] $steps $true $dataDigest @combinedChecks }
        Assert-EncounterDigests $previous $phase.Observer[1] -Linked:$Linked
        if ($Linked) { Assert-EncounterDigests $previous $phase.Host[-1] -Linked }
        Wait-MutationDeparture $run.HostChild $run.ObserverChild $run.Port $run.RetiredPort

        Send-MutationControl $run.HostChild 'stop' -Close
        $phase = Wait-EncounterPhase $run ($departed + 4) $writerCount $driverCount 2 '' 45 'host shutdown' -DriverExit -ObserverExit -HostExit
        $shutdown = $phase.Host[-1]
        Assert-EncounterDigests $previous $shutdown -Linked:$Linked
        Assert-MutationCount $shutdown.admissionCount 2 'host admissions'
        Assert-MutationCount $shutdown.departureCount 2 'host departures'
        if ($Chase) { Assert-ChaseHostStep $shutdown $steps }
        if ($Framework) { Assert-FrameworkHostStep $shutdown $steps }
        if ($Combined) { Assert-CombinedHostStep $shutdown $steps $true $dataDigest @combinedChecks }
        if ($Gameplay) {
            Assert-GameplayHostFrames $shutdown $steps
            Write-Host 'PASS host confirmed the veto, effect, reset, prefix and Next across five frames and two departures.'
        } elseif ($Restricted) {
            Write-Host 'PASS restricted synthetic encounter verified 2 imports, 20 approvals, 148 gameplay frames, GM chat filtering and 3 maps.'
        } elseif ($Linked) {
            Write-Host 'PASS linked initialization, 2 approvals, 4 callback deltas, 8 frames and 3 authoritative maps verified.'
        } else {
            Assert-MutationCount $shutdown.nextCount 10 'host initiative advances'
            Assert-MutationCount $shutdown.moveCount 10 'host movements'
            if ($Combined) {
                Write-Host 'PASS combined host confirmed one initialization, 20 approved operations, 30 gameplay frames and matching final datastore and zone digests.'
            } elseif ($Framework) {
                Write-Host 'PASS framework host confirmed 2 admissions, 2 departures, 10 movements, 10 callback deltas, 10 initiative advances and the final digest.'
            } else {
                Write-Host 'PASS host shutdown confirmed 2 admissions, 2 departures, 10 movements, 10 initiative advances and the final digest.'
            }
        }
        $completed = $true
    } finally {
        $gmPassword = $null
        if (!$hostId -and $HostStage.ActiveProcess) { $hostId = $HostStage.ActiveProcess.Id }
        if (!$observerId -and $ObserverStage.ActiveProcess) { $observerId = $ObserverStage.ActiveProcess.Id }
        if (!$driverId -and $WriterStage.ActiveProcess) { $driverId = $WriterStage.ActiveProcess.Id }
        if (!$run.Port) {
            try {
                $reportedReady = @(Read-IsolatedHostReport $run.HostReport | Where-Object type -ceq 'ready')
                if ($reportedReady.Count -eq 1 -and ($reportedReady[0].port -is [int] -or $reportedReady[0].port -is [long]) -and
                    $reportedReady[0].port -ge 1 -and $reportedReady[0].port -le 65535) { $run.Port = [int]$reportedReady[0].port }
            } catch { } # The process IDs remain sufficient to inspect owned sockets.
        }
        $processCleanupComplete = $false
        try {
            try { Close-IsolatedPassiveChild $ObserverStage $run.ObserverChild }
            finally {
                try { Stop-EncounterDriver $run $WriterStage }
                finally { Close-IsolatedPassiveChild $HostStage $run.HostChild }
            }
            $processCleanupComplete = $true
        } finally {
            if ($run.WriterProcess) {
                $writerId = $run.WriterProcess.Id
            }
            $tcpCleanupFailed = $false
            if ($hostId -or $writerId -or $run.Port) {
                try { Wait-IsolatedPassiveTcpClosure $hostId $writerId $run.Port }
                catch { $tcpCleanupFailed = $true; Write-Host 'Encounter host/writer TCP closure could not be confirmed.' }
            }
            if ($observerId) {
                try { Wait-IsolatedPassiveTcpClosure $hostId $observerId $run.Port }
                catch { $tcpCleanupFailed = $true; Write-Host 'Encounter observer TCP closure could not be confirmed.' }
            }
            if ($driverId) {
                try { Wait-IsolatedPassiveTcpClosure 0 $driverId 0 }
                catch { $tcpCleanupFailed = $true; Write-Host 'Encounter MCP driver TCP closure could not be confirmed.' }
            }
            if ($run.WriterProcess) { $run.WriterProcess.Dispose() }
            if ($processCleanupComplete -and !$tcpCleanupFailed) {
                $cleanupComplete = $true
                if ($hostId -or $writerId -or $observerId -or $driverId) {
                    Write-Host 'All owned encounter processes exited and Windows TCP inspection confirmed no live sockets or listener.'
                }
            }
            if (!$completed -or !$cleanupComplete) { Write-EncounterDiagnosticReports $run 'final evidence' }
            if ($tcpCleanupFailed -and $processCleanupComplete) { throw 'Encounter TCP closure verification failed' }
        }
    }
}

if ($MyInvocation.InvocationName -eq '.') { return }
if (@($encounterBuildPaths.Values | Where-Object { ![string]::IsNullOrWhiteSpace($_) }).Count -ne 3) {
    throw 'All three pinned native build paths are required'
}
$builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
Test-MutationSupervisor
Test-EncounterSupervisor
if ($encounterChase -or $encounterFramework -or $encounterCombined -or $encounterLinked -or $encounterRestricted) { Test-ChaseSupervisor }
if ($encounterFramework -or $encounterCombined -or $encounterLinked -or $encounterRestricted) { Test-FrameworkSupervisor }
if ($encounterCombined -or $encounterLinked -or $encounterRestricted) { Test-CombinedSupervisor }
if ($encounterLinked -or $encounterRestricted) { Test-LinkedSupervisor }
if ($encounterRestricted) { Test-RestrictedSupervisor }
$hostBuild = & $builder @encounterBuildPaths -Mutation
$clientBuild = & $builder @encounterBuildPaths -Mutation -Rehearsal
$temporaryDirectory = [IO.Path]::GetTempPath()
Invoke-IsolatedMutationOfflineTest $hostBuild 'offline' 'net.rptools.maptool.isolatedhost.IsolatedHost$PolicyTests' 'Isolated mutation host policy tests passed' $temporaryDirectory
Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.VanillaFixtureTests' 'PASS synthetic vanilla fixture assertions' $temporaryDirectory
Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.VanillaRoundTripTests' 'PASS native vanilla fixture roundtrip' $temporaryDirectory
Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.EncounterFixtureTests' 'PASS synthetic encounter fixture assertions' $temporaryDirectory
if ($encounterChase -or $encounterFramework -or $encounterCombined -or $encounterLinked -or $encounterRestricted) {
    Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.ChaseFixtureTests' 'PASS synthetic pursuit fixture assertions' $temporaryDirectory
    Invoke-IsolatedMutationOfflineTest $clientBuild 'client' 'net.rptools.maptool.headless.IsolatedChaseTransportTests' 'PASS synthetic pursuit transport restrictions' $temporaryDirectory
}
if ($encounterFramework -or $encounterCombined -or $encounterLinked -or $encounterRestricted) {
    Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.FrameworkPursuitFixtureTests' 'PASS synthetic framework pursuit fixture' $temporaryDirectory
    Invoke-IsolatedMutationOfflineTest $clientBuild 'client' 'net.rptools.maptool.headless.IsolatedFrameworkPursuitTransportTests' 'PASS synthetic framework pursuit transport restrictions' $temporaryDirectory
    Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.IsolatedFrameworkPursuitCallbackTests' 'PASS synthetic framework pursuit callbacks' $temporaryDirectory
    Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.IsolatedFrameworkPursuitCallbackTests' 'PASS synthetic framework pursuit callback partial failure' $temporaryDirectory @('delta-failure')
}
if ($encounterCombined -or $encounterLinked -or $encounterRestricted) { Test-CombinedOffline $clientBuild $temporaryDirectory }
if ($encounterLinked -or $encounterRestricted) { Test-LinkedOffline $clientBuild $temporaryDirectory }
if ($encounterRestricted) { Test-RestrictedOffline $hostBuild $clientBuild $temporaryDirectory }
$dotnet = (Get-Command dotnet.exe -CommandType Application | Select-Object -First 1).Source
$driverProject = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../tests/MapTool.IsolatedEncounter/MapTool.IsolatedEncounter.csproj')).Path
& $dotnet build $driverProject --no-restore -m:1
if ($LASTEXITCODE -ne 0) { throw 'The isolated encounter MCP driver build failed' }
if ($encounterHostValidation) {
    $driverDll = (Resolve-Path -LiteralPath (Join-Path (Split-Path $driverProject -Parent) 'bin/Debug/net10.0/MapTool.IsolatedEncounter.dll')).Path
    $hostStage = $null; $writerStage = $null; $observerStage = $null
    try {
        $hostStage = New-IsolatedEmptyStage $temporaryDirectory
        $writerStage = New-IsolatedEmptyStage $temporaryDirectory
        $writerStage | Add-Member -NotePropertyName RetainForCleanup -NotePropertyValue $false
        $observerStage = New-IsolatedEmptyStage $temporaryDirectory
        Invoke-IsolatedEncounterHost $hostBuild $clientBuild $hostStage $writerStage $observerStage $dotnet $driverDll -Chase:$encounterChase -Framework:$encounterFramework -Combined:$encounterCombined -Linked:$encounterLinked -Restricted:$encounterRestricted
    } finally {
        try { Remove-MutationStage $observerStage }
        finally {
            try {
                if ($writerStage -and $writerStage.RetainForCleanup) { throw 'Encounter writer cleanup could not be confirmed; its isolated stage has been retained' }
                Remove-MutationStage $writerStage
            }
            finally { Remove-MutationStage $hostStage }
        }
    }
    Write-Host 'All isolated encounter host and client run files removed.'
} else { Write-Host 'Offline encounter validation completed. Hosting requires the explicit HostValidation switch.' }
