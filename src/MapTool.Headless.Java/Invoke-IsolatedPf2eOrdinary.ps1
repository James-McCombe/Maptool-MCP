# Single opt-in connected ordinary initialization and fresh passive observation of the pinned fixture.
param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [ValidateRange(1, 15)] [int] $ObservationSeconds = 5
)
$ErrorActionPreference = 'Stop'
$ordinaryBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
$ordinaryObservationSeconds = $ObservationSeconds
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2ePassive.ps1')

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

function Assert-IsolatedOrdinaryWriteCounts($Record) {
    Assert-IsolatedOrdinaryFields $Record @{ serverWriteCount = 23; desktopWriteCount = 23; importedWriteCount = 23 }
}

function Get-IsolatedOrdinaryHostEvents($Records, [int] $Maximum) {
    # Do not interpolate arbitrary host exception messages or stack frames from report data.
    $fatal = @('failure', 'blockedPeer', 'remoteConnectionRejected', 'gameplayCallbackBlocked')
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
    Assert-IsolatedHostReportHealthy $Records 'pf2eTestCampaign.cmpgn'
    $prefix = @('starting', 'campaignPreflight', 'initializationFlag', 'loadedBaseline', 'deferredSelfBlocked', 'hostBaseline', 'hostTransition')
    $sequence = @('ready', 'admissionArmed', 'clientAdmitted', 'runnerArmed', 'runnerWritesApplied', 'clientDeparted',
        'runnerFinalBaseline', 'runnerWritesVerified', 'admissionArmed', 'clientAdmitted', 'clientDeparted', 'finalBaseline', 'shutdown')
    $events = @($Records | Where-Object type -cin $sequence)
    $seenReady = $false
    foreach ($record in $Records) {
        if ($record.type -cnotin ($prefix + $sequence)) { throw 'Unexpected ordinary host report event' }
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
    $events
}

function Assert-IsolatedOrdinaryRunnerReady($HostReady, $Admitted, $Runner) {
    Assert-IsolatedPassiveClientReady $HostReady $Admitted $Runner 'sixc-runner' -Ordinary
    Assert-IsolatedOrdinaryDigest $HostReady.normalizedGameDataSha256
    Assert-IsolatedOrdinaryDigest $Runner.nativeGameDataSha256
    if ($Runner.nativeGameDataSha256 -ine $HostReady.normalizedGameDataSha256) { throw 'Runner native datastore differs from the hosted baseline' }
}

function Assert-IsolatedOrdinaryObserverReady($HostReady, $Settled, $Admitted, $Observer) {
    Assert-IsolatedPassiveClientReady $HostReady $Admitted $Observer 'sixc-observer' -Ordinary
    Assert-IsolatedOrdinaryDigest $Settled.normalizedGameDataSha256
    Assert-IsolatedOrdinaryDigest $Observer.nativeGameDataSha256
    if ($Observer.nativeGameDataSha256 -ine $Settled.normalizedGameDataSha256) { throw 'Fresh observer native datastore differs from the settled host' }
}

function Assert-IsolatedOrdinaryRunnerApplied($HostReady, $Applied) {
    Assert-IsolatedOrdinaryFields $Applied @{ status = 'applied'; nativeState = 'READY'; nativeFinished = $true
        uncertain = $false; presentationObservations = 0; dispatchAttempts = 1; wireWrites = 23; registered = $true
        executionReady = $false; nativeFlagFalse = $true }
    Assert-IsolatedOrdinaryFields $Applied.effects @{ begun = $true; failed = $false; failureStage = 'none'; verified = $true
        acceptedWrites = 23; completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
        createdGmButtons = 0; reusedGmButtons = 50; createdCampaignButtons = 0; reusedCampaignButtons = 1 }
    Assert-IsolatedOrdinaryDigest $Applied.nativeGameDataSha256
    if ($Applied.nativeGameDataSha256 -ine $HostReady.normalizedGameDataSha256) { throw 'Ordinary runner datastore changed' }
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

function Format-IsolatedOrdinaryRecordedRunnerEvidence($Records) {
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
                $progress = Format-IsolatedOrdinaryProgress $record
                'Runner recorded application. ' + $progress
            }
            'stopped' { 'Runner recorded departure.' }
            'failed' { Format-IsolatedPassiveClientFailure $record -Ordinary }
        }
    }
}

function Write-IsolatedOrdinaryRecordedRunnerEvidence([string] $Report) {
    try {
        $records = @()
        if (Test-Path -LiteralPath $Report) {
            $item = Get-Item -LiteralPath $Report -Force
            Assert-IsolatedRegularFile $item $false
            if ($item.Length -gt 16384) { throw 'Oversize runner report' }
            $records = @(Read-IsolatedHostReport $Report -RecordProperty status)
        }
        Format-IsolatedOrdinaryRecordedRunnerEvidence $records | ForEach-Object { Write-Host $_ }
    } catch { Write-Host 'Recorded runner evidence was unavailable.' }
}

function Wait-IsolatedOrdinaryPhase($Session, [int] $HostCount, [int] $ClientCount, [int] $Deadline,
    [string] $TcpPhase, [switch] $Runner, [switch] $ClientExit, [switch] $HostExit) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $hostExited = $Session.Host.Process.HasExited
        try {
            $hostRecords = @(Read-IsolatedHostReport $Session.HostReport -Complete:$hostExited)
            $hostEvents = @(Get-IsolatedOrdinaryHostEvents $hostRecords $HostCount)
            if ($hostExited -and (!$HostExit -or $Session.Host.Process.ExitCode -ne 0)) { throw 'Ordinary host exited unexpectedly' }
        } catch {
            # Preserve any runner events already flushed while honoring immediate failure and cleanup.
            if ($Runner -and $Session.ClientReport) { Write-IsolatedOrdinaryRecordedRunnerEvidence $Session.ClientReport }
            throw
        }
        $clientRecords = @()
        $clientExited = $false
        if ($Session.Client) {
            $clientExited = $Session.Client.Process.HasExited
            $clientRecords = @(Read-IsolatedHostReport $Session.ClientReport -RecordProperty status -Complete:$clientExited)
            Assert-IsolatedPassiveClientEvents $clientRecords $ClientCount -Ordinary:$Runner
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

function Invoke-IsolatedPf2eOrdinary($HostBuild, $ClientBuild, $HostStage, $RunnerStage, $ObserverStage, [int] $Seconds) {
    $name = 'pf2eTestCampaign.cmpgn'
    $session = [pscustomobject]@{ Host = $null; Client = $null; HostId = 0; ClientId = 0; Port = 0; RetiredClientPort = 0
        HostReport = (Join-Path $HostStage.Root 'host-report.jsonl'); ClientReport = $null }
    $runner = $null; $observer = $null; $runnerId = 0; $observerId = 0
    $gmPassword = $null
    $granted = $false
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
        Send-IsolatedOrdinaryControl $session.Host 'ADMIT_RUNNER'
        $null = Wait-IsolatedOrdinaryPhase $session 2 0 15 'Unconnected'

        Start-IsolatedOrdinaryClient $session $ClientBuild $RunnerStage $hostReady $gmPassword -Runner
        $runner = $session.Client; $runnerId = $session.ClientId
        $phase = Wait-IsolatedOrdinaryPhase $session 3 1 190 'Connecting' -Runner
        Assert-IsolatedOrdinaryRunnerReady $hostReady $phase.HostEvents[2] $phase.ClientRecords[0]
        $rows = @(Get-IsolatedPairTcpRows $session.HostId $runnerId $session.Port)
        Assert-IsolatedPairTcpState $rows $session.HostId $runnerId $session.Port 'Connected'
        $runnerPort = ($rows | Where-Object ProcessId -eq $runnerId).LocalPort
        Write-Host 'Runner baseline, native datastore, archive, false initialization flag and owned TCP pair verified.'
        Send-IsolatedOrdinaryControl $session.Host 'RUN'
        $null = Wait-IsolatedOrdinaryPhase $session 4 1 15 'Connected' -Runner
        # Once the grant is sent, any unexpected outcome may be partial. Never resend it.
        $granted = $true
        Send-IsolatedOrdinaryControl $runner 'RUN'
        $phase = Wait-IsolatedOrdinaryPhase $session 5 2 180 'Connected' -Runner
        Assert-IsolatedOrdinaryRunnerApplied $hostReady $phase.ClientRecords[1]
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
        Assert-IsolatedOrdinaryObserverReady $hostReady $settled $phase.HostEvents[9] $phase.ClientRecords[0]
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
        Assert-IsolatedCompletionEvidence $phase.HostRecords $HostStage $name $baseline -Ordinary
        Assert-IsolatedOrdinaryBaseline $phase.HostEvents[11]
        Write-Host 'Final hosted campaign and game data, macro inventory and callback counts matched the approved baseline.'
    } catch {
        if ($granted) { Write-Host 'Ordinary grant was sent. Any unverified effects are uncertain. No retries or restoration attempted.' }
        throw
    } finally {
        $gmPassword = $null
        if (!$session.HostId -and $HostStage.ActiveProcess) { $session.HostId = $HostStage.ActiveProcess.Id }
        if (!$runnerId -and $RunnerStage.ActiveProcess) { $runnerId = $RunnerStage.ActiveProcess.Id }
        if (!$observerId -and $ObserverStage.ActiveProcess) { $observerId = $ObserverStage.ActiveProcess.Id }
        if (!$session.Port) {
            try {
                $readyRecords = @(Read-IsolatedHostReport $session.HostReport | Where-Object type -ceq 'ready')
                if ($readyRecords.Count -eq 1 -and ($readyRecords[0].port -is [int] -or $readyRecords[0].port -is [long]) -and
                    $readyRecords[0].port -ge 1 -and $readyRecords[0].port -le 65535) { $session.Port = [int]$readyRecords[0].port }
            } catch { } # PID verification still runs when readiness was malformed.
        }
        try { Close-IsolatedPassiveChild $ObserverStage $observer }
        finally {
            try { Close-IsolatedPassiveChild $RunnerStage $runner }
            finally { Close-IsolatedPassiveChild $HostStage $session.Host }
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
$builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
$hostBuild = & $builder @ordinaryBuildPaths
$clientBuild = & $builder @ordinaryBuildPaths -Rehearsal
$fixtureDirectory = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$hostStage = New-IsolatedCampaignStage $fixtureDirectory 'pf2eTestCampaign.cmpgn' ([IO.Path]::GetTempPath())
$runnerStage = $null; $observerStage = $null
try {
    $runnerStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $observerStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    Invoke-IsolatedPreflight $hostBuild $hostStage
    Invoke-IsolatedPf2eOrdinary $hostBuild $clientBuild $hostStage $runnerStage $observerStage $ordinaryObservationSeconds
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
