# Single opt-in connected ordinary initialization and fresh passive observation of the pinned fixture.
param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [ValidateRange(1, 15)] [int] $ObservationSeconds = 5,
    [switch] $PursuitProfile
)
$ErrorActionPreference = 'Stop'
$ordinaryBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
$ordinaryObservationSeconds = $ObservationSeconds
$ordinaryPursuitProfile = [bool]$PursuitProfile
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2ePassive.ps1')
. (Join-Path $PSScriptRoot 'PursuitHostEvidence.ps1')
. (Join-Path $PSScriptRoot 'PursuitFrameEligibility.ps1')

function Assert-IsolatedOrdinaryFields($Record, $Expected) {
    if ($Record -isnot [pscustomobject]) { throw 'Malformed ordinary initialization evidence' }
    foreach ($field in $Expected.Keys) {
        $actual = $Record.$field
        $value = $Expected[$field]
        if ($value -is [int]) {
            if (($actual -isnot [int] -and $actual -isnot [long]) -or $actual -ne $value) {
                throw "Invalid ordinary initialization count ($field)"
            }
        } elseif ($null -eq $actual -or $actual.GetType() -ne $value.GetType() -or $actual -cne $value) {
            throw "Invalid ordinary initialization assertion ($field)"
        }
    }
}

function Assert-IsolatedOrdinaryDigest($Digest) {
    if ($Digest -isnot [string] -or $Digest -cnotmatch '\A[0-9a-fA-F]{64}\z') { throw 'Invalid ordinary initialization digest' }
}

# Compare both complete rows of fingerprints again. Never accept an externally
# supplied success flag or a digest from a previously run campaign.
function Get-IsolatedOrdinaryEligibleDigest($Evidence) {
    if ($Evidence -isnot [pscustomobject] -or $Evidence.eligible -isnot [bool] -or !$Evidence.eligible) {
        throw 'Fresh ordinary rehearsals did not establish frame eligibility. No connected host started.'
    }
    $verified = Compare-PursuitFrameEligibility $Evidence.producer $Evidence.consumer
    if (!$verified.eligible -or $Evidence.expectedHostDataSha256 -isnot [string] -or
        $verified.expectedHostDataSha256 -cne $Evidence.expectedHostDataSha256) {
        throw 'The fresh-process frame proof is inconsistent. No connected host started.'
    }
    $verified.expectedHostDataSha256
}

function Assert-IsolatedOrdinaryFrameBinding($Expected, $Ready, $Baseline, $Runner) {
    Assert-IsolatedOrdinaryDigest $Expected
    foreach ($digest in @($Ready.normalizedGameDataSha256, $Baseline.normalizedGameDataSha256)) {
        Assert-IsolatedOrdinaryDigest $digest
        if ($digest -ine $Expected) { throw 'Host datastore differs from the fresh ordinary frame proof' }
    }
    if ($PSBoundParameters.ContainsKey('Runner')) {
        Assert-IsolatedOrdinaryDigest $Runner.nativeGameDataSha256
        if ($Runner.nativeGameDataSha256 -ine $Expected) { throw 'Runner datastore differs from the fresh ordinary frame proof' }
    }
}

function Assert-IsolatedOrdinaryWriteCounts($Record) {
    Assert-IsolatedOrdinaryFields $Record @{ serverWriteCount = 23; desktopWriteCount = 23; importedWriteCount = 23 }
}

function Get-IsolatedOrdinaryHostEvents($Records, [int] $Maximum, [string] $FixtureProfile) {
    # Do not interpolate arbitrary host exception messages or stack frames from report data.
    $fatal = @('failure', 'blockedPeer', 'remoteConnectionRejected', 'gameplayCallbackBlocked',
        'runnerWriteRejected', 'clientDepartureRejected')
    foreach ($record in $Records) {
        if ($record.type -isnot [string]) { throw 'Malformed ordinary host event type' }
        if ($record.type -cin $fatal) {
            $reasons = @('uncaught host exception', 'unexpected desktop dialog', 'host startup failed',
                'campaign preflight or open failed', 'ordinary initialization requires typed false flag',
                'unable to verify initialization flag', 'ordinary startup callback failed', 'unexpected peer execution attempt',
                'observer handshake rejected', 'observer authentication rejected', 'observer installation rejected',
                'observer campaign rejected', 'observer roster installation failed', 'observer protocol message rejected',
                'observer departure failed', 'unexpected host message after readiness', 'unexpected gameplay callback',
                'host startup or settling failed', 'settled baseline changed', 'native host copy transition rejected',
                'unexpected control input or premature shutdown', 'host shutdown failed',
                'runner write rejected before forwarding', 'runner write rejected before native import',
                'runner native import verification failed', 'native desktop message failed',
                'runner final datastore or initialization flag differs', 'unexpected runner write authorization',
                'incomplete guarded client session')
            $reason = if ($record.reason -is [string] -and $record.reason -cin $reasons) { $record.reason } else { $record.type }
            throw "Isolated ordinary host reported $reason."
        }
    }
    Assert-IsolatedHostReportHealthy $Records 'pf2eTestCampaign.cmpgn' $FixtureProfile
    $prefix = @('starting', 'campaignPreflight', 'initializationFlag', 'loadedBaseline', 'deferredSelfBlocked', 'hostBaseline', 'hostTransition')
    $sequence = @('ready', 'admissionArmed', 'clientAdmitted', 'runnerArmed', 'runnerWritesApplied', 'clientDeparted',
        'runnerFinalBaseline', 'runnerWritesVerified', 'admissionArmed', 'clientAdmitted', 'clientDeparted', 'finalBaseline', 'shutdown')
    $events = @($Records | Where-Object type -cin $sequence)
    $seenReady = $false
    foreach ($record in $Records) {
        if ($record.type -cnotin ($prefix + $sequence + @('runnerWriteStage'))) { throw 'Unexpected ordinary host report event' }
        if ($Maximum -lt 5 -and $record.type -ceq 'runnerWriteStage') {
            throw 'Host observed a write before the runner execution grant'
        }
        if ($record.type -ceq 'ready') { $seenReady = $true }
        if ($seenReady -and $record.type -cin $prefix) { throw 'Unexpected startup record after ordinary readiness' }
    }
    if ($seenReady) { $null = Get-IsolatedReportRecord $Records 'starting' }
    if ($events.Count -gt $Maximum) { throw 'Premature or duplicate ordinary host event' }
    for ($index = 0; $index -lt $events.Count; $index++) {
        $event = $events[$index]
        if ($event.type -cne $sequence[$index]) { throw 'Invalid ordinary host event sequence' }
        if ($index -in @(1,2,3,4,5,7)) { Assert-IsolatedOrdinaryFields $event @{ name = 'sixc-runner' } }
        if ($index -in @(8,9,10)) { Assert-IsolatedOrdinaryFields $event @{ name = 'sixc-observer' } }
        if ($index -in @(4,5,7,12)) { Assert-IsolatedOrdinaryWriteCounts $event }
        if ($index -in @(2,9)) { Assert-IsolatedOrdinaryFields $event @{ role = 'GM'; rosterCount = 2 } }
        if ($index -in @(5,10)) { Assert-IsolatedOrdinaryFields $event @{ rosterCount = 1; assetRequestCount = 1 } }
        if ($index -eq 7) { Assert-IsolatedOrdinaryFields $event @{ initializationFlagFalse = $true } }
        if ($index -eq 12) { Assert-IsolatedOrdinaryFields $event @{ admissionCount = 2; assetRequestCount = 2; departureCount = 2 } }
    }
    Assert-PursuitHostEvidence $Records -Complete:($events.Count -eq 13)
    $events
}

function Assert-IsolatedOrdinaryRunnerReady($HostReady, $Admitted, $Runner, [switch] $Pursuit) {
    Assert-IsolatedPassiveClientReady $HostReady $Admitted $Runner 'sixc-runner' -Ordinary
    Assert-IsolatedOrdinaryDigest $HostReady.normalizedGameDataSha256
    Assert-IsolatedOrdinaryDigest $Runner.nativeGameDataSha256
    if ($Runner.nativeGameDataSha256 -ine $HostReady.normalizedGameDataSha256) { throw 'Runner native datastore differs from the hosted baseline' }
    if ($Pursuit) { Assert-IsolatedOrdinaryFields $Runner @{ pursuitMapVerified = $true } }
}

function Assert-IsolatedOrdinaryObserverReady($HostReady, $Settled, $Admitted, $Observer, [switch] $Pursuit) {
    Assert-IsolatedPassiveClientReady $HostReady $Admitted $Observer 'sixc-observer' -Ordinary
    Assert-IsolatedOrdinaryDigest $Settled.normalizedGameDataSha256
    Assert-IsolatedOrdinaryDigest $Observer.nativeGameDataSha256
    if ($Observer.nativeGameDataSha256 -ine $Settled.normalizedGameDataSha256) { throw 'Fresh observer native datastore differs from the settled host' }
    if ($Pursuit) { Assert-IsolatedOrdinaryFields $Observer @{ pursuitMapVerified = $true } }
}

function Assert-IsolatedOrdinaryRunnerApplied($HostReady, $Applied, $HostRecords, [switch] $Pursuit) {
    Assert-IsolatedOrdinaryFields $Applied @{ status = 'applied'; nativeState = 'READY'; nativeFinished = $true
        uncertain = $false; presentationObservations = 0; dispatchAttempts = 1; wireWrites = 23; registered = $true
        executionReady = $false; nativeFlagFalse = $true }
    Assert-IsolatedOrdinaryFields $Applied.effects @{ begun = $true; failed = $false; failureStage = 'none'; verified = $true
        acceptedWrites = 23; completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
        createdGmButtons = 0; reusedGmButtons = 50; createdCampaignButtons = 0; reusedCampaignButtons = 1 }
    Assert-IsolatedOrdinaryDigest $Applied.nativeGameDataSha256
    if ($Applied.nativeGameDataSha256 -ine $HostReady.normalizedGameDataSha256) { throw 'Ordinary runner datastore changed' }
    if ($Pursuit) {
        Assert-IsolatedOrdinaryFields $Applied @{ pursuitMapVerified = $true; registrationVerified = $true }
        Assert-PursuitWriterEvidence $Applied.writeEvidence
        Assert-PursuitHostEvidence $HostRecords
        $hostStages = @($HostRecords | Where-Object type -ceq 'runnerWriteStage')
        if ($hostStages.Count -ne 69) { throw 'Pursuit host did not confirm all writer notifications' }
        foreach ($stage in @('serverAccepted', 'desktopAccepted', 'desktopImported')) {
            $matched = @($hostStages | Where-Object stage -ceq $stage)
            if ($matched.Count -ne 23) { throw 'Pursuit host stage evidence incomplete' }
            for ($index = 0; $index -lt $matched.Count; $index++) {
                $expected = $Applied.writeEvidence.writes[$index]
                if ($matched[$index].index -ne $expected.ordinal -or $matched[$index].property -cne $expected.property) {
                    throw 'Pursuit writer and host observed different property order'
                }
            }
        }
    }
}

function Assert-IsolatedOrdinarySettlement($Ready, $Baseline, $Settled, $Verified) {
    Assert-IsolatedOrdinaryBaseline $Settled
    $fields = @('campaignSha256', 'normalizedGameDataSha256', 'campaignButtons', 'gmButtons', 'pendingCallbacks',
        'completedCallbacks', 'blockedPeerCount', 'quietPeriodMs', 'deferredSelfBlockedCount')
    Assert-IsolatedBaselineMatch $Baseline $Settled $fields
    Assert-IsolatedOrdinaryDigest $Verified.normalizedGameDataSha256
    if ($Verified.normalizedGameDataSha256 -ine $Ready.normalizedGameDataSha256) { throw 'Settled host datastore differs from the ordinary baseline' }
    Assert-IsolatedOrdinaryWriteCounts $Verified
    Assert-IsolatedOrdinaryFields $Verified @{ initializationFlagFalse = $true }
}

function Assert-IsolatedOrdinaryBaseline($Record) {
    Assert-IsolatedBaseline $Record
    foreach ($field in @('campaignSha256', 'gameDataSha256', 'normalizedGameDataSha256')) { Assert-IsolatedOrdinaryDigest $Record.$field }
    foreach ($field in @('campaignButtons', 'gmButtons', 'pendingCallbacks', 'completedCallbacks', 'blockedPeerCount',
        'quietPeriodMs', 'deferredSelfBlockedCount')) {
        if ($Record.$field -isnot [int] -and $Record.$field -isnot [long]) { throw 'Noninteger ordinary host baseline count' }
    }
}

function Send-IsolatedOrdinaryControl($Child, [string] $Command, [switch] $CloseInput) {
    if ($Child.Process.HasExited) { throw 'Owned process exited before its control command' }
    $Child.Process.StandardInput.WriteLine($Command)
    $Child.Process.StandardInput.Flush()
    if ($CloseInput) { $Child.Process.StandardInput.Close() }
}

function Format-IsolatedOrdinaryRecordedRunnerEvidence($Records, [switch] $Pursuit) {
    # A runner reports at most ready, applied and stopped, or a terminal failure.
    if (!$Records.Count) { return 'No complete runner event was available at the host failure.' }
    if ($Records.Count -gt 3) { return 'Recorded runner evidence was malformed.' }
    $expected = @('ready', 'applied', 'stopped')
    for ($index = 0; $index -lt $Records.Count; $index++) {
        $record = $Records[$index]
        if ($record -isnot [pscustomobject] -or $record.status -isnot [string] -or ($record.status -cne $expected[$index] -and
            !($record.status -ceq 'failed' -and $index -eq ($Records.Count - 1)))) {
            return 'Recorded runner evidence was malformed.'
        }
    }
    foreach ($record in $Records) {
        switch -CaseSensitive ($record.status) {
            'ready' { 'Runner recorded readiness.' }
            'applied' {
                $progress = Format-IsolatedOrdinaryProgress $record -Pursuit:$Pursuit
                'Runner recorded application. ' + $progress
            }
            'stopped' { 'Runner recorded departure.' }
            'failed' { Format-IsolatedPassiveClientFailure $record -Ordinary -Pursuit:$Pursuit }
        }
    }
}

function Read-IsolatedOrdinaryReport([string] $Report, [switch] $Complete, [switch] $Client) {
    if (!(Test-Path -LiteralPath $Report)) {
        if ($Complete) { throw 'Missing isolated ordinary report' }
        return
    }
    Assert-IsolatedRegularFile (Get-Item -LiteralPath $Report -Force) $false
    $limit = if ($Client) { 16384 } else { 131072 }
    $maxRecords = if ($Client) { 3 } else { 128 }
    $field = if ($Client) { 'status' } else { 'type' }
    $buffer = [byte[]]::new($limit + 1)
    $count = 0
    $inputFile = [IO.File]::Open($Report, 'Open', 'Read', 'ReadWrite')
    try {
        while ($count -lt $buffer.Length) {
            $read = $inputFile.Read($buffer, $count, $buffer.Length - $count)
            if (!$read) { break }
            $count += $read
        }
    } finally { $inputFile.Dispose() }
    if ($count -gt $limit) { throw 'Oversize isolated ordinary report' }
    # Only complete UTF-8 records are observed while the child is flushing a line.
    $end = $count
    while ($end -gt 0 -and $buffer[$end - 1] -ne 10) { $end-- }
    if ($Complete -and (!$end -or $end -ne $count)) { throw 'Incomplete isolated ordinary report' }
    if (!$end) { return }
    $content = [Text.UTF8Encoding]::new($false, $true).GetString($buffer, 0, $end)
    $lines = $content -split '\r?\n'
    if ($lines.Count -gt $maxRecords + 1) { throw 'Too many isolated ordinary report records' }
    for ($index = 0; $index -lt $lines.Count - 1; $index++) {
        if (!$lines[$index]) { throw 'Empty isolated ordinary report record' }
        try { $record = ConvertFrom-Json -InputObject $lines[$index] }
        catch { throw 'Malformed isolated ordinary report JSON' }
        if ($record -isnot [pscustomobject] -or $record.$field -isnot [string]) {
            throw 'Malformed isolated ordinary report record'
        }
        $record
    }
}

function Write-IsolatedOrdinaryRecordedRunnerEvidence([string] $Report, [switch] $Pursuit) {
    try {
        $records = @(Read-IsolatedOrdinaryReport $Report -Client)
        Format-IsolatedOrdinaryRecordedRunnerEvidence $records -Pursuit:$Pursuit | ForEach-Object { Write-Host $_ }
    } catch { Write-Host 'Recorded runner evidence was unavailable.' }
}

function Write-IsolatedOrdinaryRecordedHostEvidence([string] $Report) {
    try {
        Format-PursuitHostEvidence @(Read-IsolatedOrdinaryReport $Report) | ForEach-Object { Write-Host $_ }
    } catch { Write-Host 'Recorded ordinary host evidence was unavailable.' }
}

function Wait-IsolatedOrdinaryPhase($Session, [int] $HostCount, [int] $ClientCount, [int] $Deadline,
    [string] $TcpPhase, [switch] $Runner, [switch] $ClientExit, [switch] $HostExit) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $hostExited = $Session.Host.Process.HasExited
        try {
            $hostRecords = @(Read-IsolatedOrdinaryReport $Session.HostReport -Complete:$hostExited)
            $hostEvents = @(Get-IsolatedOrdinaryHostEvents $hostRecords $HostCount $Session.FixtureProfile)
            if ($hostExited -and (!$HostExit -or $Session.Host.Process.ExitCode -ne 0)) { throw 'Ordinary host exited unexpectedly' }
        } catch {
            # Preserve any runner events already flushed while honoring immediate failure and cleanup.
            if (!$Session.DeferFailureDiagnostics) {
                Write-IsolatedOrdinaryRecordedHostEvidence $Session.HostReport
                if ($Runner -and $Session.ClientReport) {
                    Write-IsolatedOrdinaryRecordedRunnerEvidence $Session.ClientReport -Pursuit:([bool]$Session.Pursuit)
                }
            }
            throw
        }
        $clientRecords = @()
        $clientExited = $false
        if ($Session.Client) {
            $clientExited = $Session.Client.Process.HasExited
            $clientRecords = @(Read-IsolatedOrdinaryReport $Session.ClientReport -Client -Complete:$clientExited)
            Assert-IsolatedPassiveClientEvents $clientRecords $ClientCount -Ordinary:$Runner -Pursuit:([bool]$Session.Pursuit)
            if ($clientExited -and (!$ClientExit -or $Session.Client.Process.ExitCode -ne 0)) { throw 'Isolated ordinary client exited unexpectedly' }
        }
        if ($Session.Port -gt 0 -and !$HostExit) {
            $rows = @(Get-IsolatedPairTcpRows $Session.HostId $Session.ClientId $Session.Port)
            Assert-IsolatedPairTcpState $rows $Session.HostId $Session.ClientId $Session.Port $TcpPhase $Session.RetiredClientPort
        }
        if ($hostEvents.Count -eq $HostCount -and $clientRecords.Count -eq $ClientCount -and
            (!$ClientExit -or $clientExited) -and (!$HostExit -or $hostExited)) {
            return [pscustomobject]@{ HostRecords = $hostRecords; HostEvents = $hostEvents; ClientRecords = $clientRecords }
        }
        if ($clock.Elapsed.TotalSeconds -ge $Deadline) { throw 'Isolated ordinary phase deadline expired' }
        Start-Sleep -Milliseconds 250
    } while ($true)
}

function Start-IsolatedOrdinaryClient($Session, $Build, $Stage, $Ready, $Password, [switch] $Runner) {
    $Session.ClientReport = Join-Path $Stage.Root 'client-report.jsonl'
    $arguments = @([string]$Session.Port, $Session.ClientReport, $Ready.campaignIdSha256.ToLowerInvariant(),
        $Ready.hostName, $Ready.archiveSha256.ToLowerInvariant())
    if ($Runner) { $arguments += 'ordinary-initialization' }
    else { $arguments += 'ordinary-observation' }
    $Session.Client = Start-IsolatedJava $Build $Stage 'client' 'net.rptools.maptool.headless.IsolatedPf2eClient' $arguments -Port $Session.Port
    $Session.ClientId = $Session.Client.Process.Id
    Send-IsolatedOrdinaryControl $Session.Client $Password
}

function Wait-IsolatedOrdinaryDeparture($Session, [int] $HostCount, [int] $ClientCount, [switch] $Runner) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $null = Wait-IsolatedOrdinaryPhase $Session $HostCount $ClientCount 1 'Departing' -Runner:$Runner -ClientExit
        $rows = @(Get-IsolatedPairTcpRows $Session.HostId $Session.ClientId $Session.Port)
        try {
            Assert-IsolatedPairTcpState $rows $Session.HostId $Session.ClientId $Session.Port 'Departed' $Session.RetiredClientPort
            return
        } catch { }
        if ($clock.Elapsed.TotalSeconds -ge 15) { throw 'The departed client still has a live TCP socket' }
        Start-Sleep -Milliseconds 250
    } while ($true)
}

function Set-IsolatedOrdinaryClientProfiles($HostStage, $RunnerStage, $ObserverStage, [switch] $Pursuit) {
    if ($Pursuit) {
        if ($HostStage.FixtureProfile -cne 'pf2e-pursuit' -or
            [IO.Path]::GetFileName($HostStage.Copy) -cne 'pf2eTestCampaign.cmpgn' -or
            $HostStage.Hash -ine 'C99178C802E938EDDB5A75940EF7DEEDA1C49C686DC35C86B9323EE0BAE8EF84') {
            throw 'Ordinary pursuit client profiles require a pinned pursuit host'
        }
    } elseif ($null -ne $HostStage.FixtureProfile) {
        throw 'Ordinary fixture profile requires explicit pursuit selection'
    }
    if ($RunnerStage.Root -ieq $ObserverStage.Root -or $RunnerStage.Root -ieq $HostStage.Root -or
        $ObserverStage.Root -ieq $HostStage.Root) { throw 'Ordinary stages must be separate' }
    foreach ($stage in @($RunnerStage, $ObserverStage)) {
        Assert-PlainDirectory $stage.Root
        if ($stage.ActiveProcess -or $stage.PSObject.Properties['Copy'] -or $stage.PSObject.Properties['FixtureProfile'] -or
            @(Get-ChildItem -LiteralPath $stage.Root -Force).Count) {
            throw 'Ordinary client fixture profile requires a fresh empty stage'
        }
    }
    if ($Pursuit) {
        foreach ($stage in @($RunnerStage, $ObserverStage)) {
            $stage | Add-Member -NotePropertyName FixtureProfile -NotePropertyValue 'pf2e-pursuit'
        }
    }
}

function Invoke-IsolatedPf2eOrdinary($HostBuild, $ClientBuild, $HostStage, $RunnerStage, $ObserverStage, [int] $Seconds,
    [switch] $Pursuit, $FrameProof) {
    $name = 'pf2eTestCampaign.cmpgn'
    if ($Pursuit) { $expectedData = Get-IsolatedOrdinaryEligibleDigest $FrameProof }
    elseif ($null -ne $FrameProof) { throw 'Frame evidence requires the explicit pursuit profile' }
    Set-IsolatedOrdinaryClientProfiles $HostStage $RunnerStage $ObserverStage -Pursuit:$Pursuit
    $session = [pscustomobject]@{ Host = $null; Client = $null; HostId = 0; ClientId = 0; Port = 0; RetiredClientPort = 0
        HostReport = (Join-Path $HostStage.Root 'host-report.jsonl'); ClientReport = $null
        Pursuit = [bool]$Pursuit; FixtureProfile = $HostStage.FixtureProfile; DeferFailureDiagnostics = $true }
    $runner = $null; $observer = $null; $runnerId = 0; $observerId = 0
    $gmPassword = $null
    $granted = $false
    $failedRun = $false
    try {
        $session.Host = Start-IsolatedJava $HostBuild $HostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @(
            $HostStage.Copy, $session.HostReport, 'ca.pz2e', 'ordinary')
        $session.HostId = $session.Host.Process.Id
        $gmPassword = New-IsolatedPassword
        Send-IsolatedOrdinaryControl $session.Host $gmPassword
        Send-IsolatedOrdinaryControl $session.Host (New-IsolatedPassword)
        $phase = Wait-IsolatedOrdinaryPhase $session 1 0 180 'Unconnected'
        $hostReady = $phase.HostEvents[0]
        Assert-IsolatedPassiveReady $hostReady
        Assert-IsolatedOrdinaryDigest $hostReady.normalizedGameDataSha256
        if (($hostReady.port -isnot [int] -and $hostReady.port -isnot [long]) -or $hostReady.port -lt 1 -or $hostReady.port -gt 65535) {
            throw 'Invalid isolated ordinary host port'
        }
        $session.Port = [int]$hostReady.port
        $baseline = Assert-IsolatedReadinessEvidence $phase.HostRecords $HostStage $name -Ordinary
        Assert-IsolatedOrdinaryBaseline $baseline
        Assert-IsolatedOrdinaryBaseline (Get-IsolatedReportRecord $phase.HostRecords 'loadedBaseline')
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $session.HostId 0 $session.Port) $session.HostId 0 $session.Port 'Unconnected'
        Write-IsolatedTransitionEvidence (Get-IsolatedReportRecord $phase.HostRecords 'hostTransition')
        if ($Pursuit) { Assert-IsolatedOrdinaryFrameBinding $expectedData $hostReady $baseline }
        Send-IsolatedOrdinaryControl $session.Host 'ADMIT_RUNNER'
        $null = Wait-IsolatedOrdinaryPhase $session 2 0 15 'Unconnected'

        Start-IsolatedOrdinaryClient $session $ClientBuild $RunnerStage $hostReady $gmPassword -Runner
        $runner = $session.Client; $runnerId = $session.ClientId
        $phase = Wait-IsolatedOrdinaryPhase $session 3 1 190 'Connecting' -Runner
        Assert-IsolatedOrdinaryRunnerReady $hostReady $phase.HostEvents[2] $phase.ClientRecords[0] -Pursuit:$Pursuit
        $rows = @(Get-IsolatedPairTcpRows $session.HostId $runnerId $session.Port)
        Assert-IsolatedPairTcpState $rows $session.HostId $runnerId $session.Port 'Connected'
        $runnerPort = ($rows | Where-Object ProcessId -eq $runnerId).LocalPort
        Write-Host 'Runner baseline, native datastore, archive, false initialization flag and owned TCP pair verified.'
        if ($Pursuit) { Assert-IsolatedOrdinaryFrameBinding $expectedData $hostReady $baseline $phase.ClientRecords[0] }
        Send-IsolatedOrdinaryControl $session.Host 'RUN'
        $null = Wait-IsolatedOrdinaryPhase $session 4 1 15 'Connected' -Runner
        # Once the grant is sent, any unexpected outcome may be partial. Never resend it.
        $granted = $true
        Send-IsolatedOrdinaryControl $runner 'RUN'
        $phase = Wait-IsolatedOrdinaryPhase $session 5 2 180 'Connected' -Runner
        Assert-IsolatedOrdinaryRunnerApplied $hostReady $phase.ClientRecords[1] $phase.HostRecords -Pursuit:$Pursuit
        Write-Host 'Runner ordinary initialization and 23 host-applied notifications verified.'
        Send-IsolatedOrdinaryControl $runner 'STOP' -CloseInput
        $phase = Wait-IsolatedOrdinaryPhase $session 6 3 30 'Departing' -Runner -ClientExit
        Assert-IsolatedOrdinaryFields $phase.ClientRecords[2] @{ clientClosed = $true; verified = $true; registered = $true }
        Wait-IsolatedOrdinaryDeparture $session 6 3 -Runner
        $session.RetiredClientPort = $runnerPort
        $session.Client = $null; $session.ClientId = 0
        Send-IsolatedOrdinaryControl $session.Host 'ADMIT_OBSERVER'
        $phase = Wait-IsolatedOrdinaryPhase $session 9 0 30 'Departed'
        $settled = $phase.HostEvents[6]
        Assert-IsolatedOrdinarySettlement $hostReady $baseline $settled $phase.HostEvents[7]
        Write-Host 'Runner process and TCP pair closed. Settled host baseline and false initialization flag verified.'

        Start-IsolatedOrdinaryClient $session $ClientBuild $ObserverStage $hostReady $gmPassword
        $observer = $session.Client; $observerId = $session.ClientId
        $gmPassword = $null
        $phase = Wait-IsolatedOrdinaryPhase $session 10 1 190 'Connecting'
        Assert-IsolatedOrdinaryObserverReady $hostReady $settled $phase.HostEvents[9] $phase.ClientRecords[0] -Pursuit:$Pursuit
        $clock = [Diagnostics.Stopwatch]::StartNew()
        do {
            $null = Wait-IsolatedOrdinaryPhase $session 10 1 1 'Connected'
            Start-Sleep -Milliseconds 250
        } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
        Send-IsolatedOrdinaryControl $observer 'STOP' -CloseInput
        $phase = Wait-IsolatedOrdinaryPhase $session 11 2 30 'Departing' -ClientExit
        Assert-IsolatedPassiveClientStopped $phase.ClientRecords[1] $phase.HostEvents[10]
        Wait-IsolatedOrdinaryDeparture $session 11 2
        $session.Client = $null; $session.ClientId = 0
        Write-Host 'Fresh passive observer confirmed the native baseline and closed without registration.'

        Send-IsolatedOrdinaryControl $session.Host 'stop' -CloseInput
        $phase = Wait-IsolatedOrdinaryPhase $session 13 0 45 'Closed' -HostExit
        Assert-PursuitHostEvidence $phase.HostRecords -Complete
        Assert-IsolatedCompletionEvidence $phase.HostRecords $HostStage $name $baseline -Ordinary
        Assert-IsolatedOrdinaryBaseline $phase.HostEvents[11]
        Format-PursuitHostEvidence $phase.HostRecords | ForEach-Object { Write-Host $_ }
        Write-Host 'Final hosted campaign and game data, macro inventory and callback counts matched the approved baseline.'
    } catch {
        $failedRun = $true
        if ($granted) { Write-Host 'Ordinary grant was sent. Any unverified effects are uncertain. No retries or restoration attempted.' }
        throw
    } finally {
        $gmPassword = $null
        if (!$session.HostId -and $HostStage.ActiveProcess) { $session.HostId = $HostStage.ActiveProcess.Id }
        if (!$runnerId -and $RunnerStage.ActiveProcess) { $runnerId = $RunnerStage.ActiveProcess.Id }
        if (!$observerId -and $ObserverStage.ActiveProcess) { $observerId = $ObserverStage.ActiveProcess.Id }
        if (!$session.Port) {
            try {
                $readyRecords = @(Read-IsolatedOrdinaryReport $session.HostReport | Where-Object type -ceq 'ready')
                if ($readyRecords.Count -eq 1 -and ($readyRecords[0].port -is [int] -or $readyRecords[0].port -is [long]) -and
                    $readyRecords[0].port -ge 1 -and $readyRecords[0].port -le 65535) { $session.Port = [int]$readyRecords[0].port }
            } catch { } # PID verification still runs when readiness was malformed.
        }
        try {
            try { Close-IsolatedPassiveChild $ObserverStage $observer }
            finally {
                try { Close-IsolatedPassiveChild $RunnerStage $runner }
                finally { Close-IsolatedPassiveChild $HostStage $session.Host }
            }
        } finally {
            if ($failedRun) {
                # Read after attempting to close all owned processes so concurrent terminal
                # reports are retained. Cleanup never sends a second grant or waits for work.
                Write-IsolatedOrdinaryRecordedHostEvidence $session.HostReport
                if ($runnerId -gt 0) {
                    Write-IsolatedOrdinaryRecordedRunnerEvidence (Join-Path $RunnerStage.Root 'client-report.jsonl') -Pursuit:$Pursuit
                }
            }
        }
        if ($session.HostId -gt 0 -or $runnerId -gt 0 -or $observerId -gt 0) {
            Wait-IsolatedPassiveTcpClosure $session.HostId $runnerId $session.Port
            if ($observerId -gt 0) { Wait-IsolatedPassiveTcpClosure $session.HostId $observerId $session.Port }
            Write-Host 'All owned Java processes have exited and their live TCP endpoints have closed.'
        }
    }
}

if ($MyInvocation.InvocationName -eq '.') { return }
if (@($ordinaryBuildPaths.Values | Where-Object { ![string]::IsNullOrWhiteSpace($_) }).Count -ne 3) {
    throw 'All three native build paths are required'
}
$proof = $null
if ($ordinaryPursuitProfile) {
    $reports = @(& (Join-Path $PSScriptRoot 'Invoke-PursuitFrameEligibility.ps1') @ordinaryBuildPaths)
    if ($reports.Count -ne 1 -or $reports[0] -isnot [string]) { throw 'Missing fresh ordinary frame evidence' }
    try { $proof = ConvertFrom-Json -InputObject $reports[0] } catch { throw 'Unreadable fresh ordinary frame evidence' }
    $null = Get-IsolatedOrdinaryEligibleDigest $proof
    Write-Host 'PASS two fresh socket-free rehearsals matched all 23 startup frames, registration and native data.'
}
$builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
$hostBuild = & $builder @ordinaryBuildPaths
$clientBuild = & $builder @ordinaryBuildPaths -Rehearsal
$fixtureDirectory = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$hostStage = New-IsolatedCampaignStage $fixtureDirectory 'pf2eTestCampaign.cmpgn' ([IO.Path]::GetTempPath())
$runnerStage = $null; $observerStage = $null
try {
    $runnerStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $observerStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    if ($ordinaryPursuitProfile) { Enable-IsolatedPursuitProfile $hostStage }
    Invoke-IsolatedPreflight $hostBuild $hostStage
    Invoke-IsolatedPf2eOrdinary $hostBuild $clientBuild $hostStage $runnerStage $observerStage $ordinaryObservationSeconds -Pursuit:$ordinaryPursuitProfile -FrameProof $proof
} finally {
    try {
        Assert-IsolatedCampaignUnchanged $hostStage
        Write-Host 'Source and disposable PF2E campaign hashes verified.'
    } finally {
        try {
            if ($observerStage) {
                if ($observerStage.ActiveProcess -and !$observerStage.ActiveProcess.HasExited) { throw 'Observer still running. Its stage has been retained.' }
                Remove-IsolatedCampaignStage $observerStage.Root $observerStage.Parent
            }
        } finally {
            try {
                if ($runnerStage) {
                    if ($runnerStage.ActiveProcess -and !$runnerStage.ActiveProcess.HasExited) { throw 'Runner still running. Its stage has been retained.' }
                    Remove-IsolatedCampaignStage $runnerStage.Root $runnerStage.Parent
                }
            } finally {
                if ($hostStage.ActiveProcess -and !$hostStage.ActiveProcess.HasExited) { throw 'Host still running. Its stage has been retained.' }
                Remove-IsolatedCampaignStage $hostStage.Root $hostStage.Parent
            }
        }
        Write-Host 'Isolated host, runner and observer run files removed.'
    }
}
Write-Host 'Connected PF2E ordinary initialization and passive observer validation completed.'
