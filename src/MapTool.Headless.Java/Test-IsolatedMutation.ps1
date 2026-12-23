param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [switch] $HostValidation
)
$ErrorActionPreference = 'Stop'
$mutationBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2ePassive.ps1')

function Assert-MutationSequence($Records, [string[]] $Expected, [int] $Maximum, [string] $Source) {
    if ($Records.Count -gt $Maximum) { throw "Unexpected premature or duplicate $Source event" }
    for ($index = 0; $index -lt $Records.Count; $index++) {
        if ($Records[$index].type -isnot [string] -or $Records[$index].type -cne $Expected[$index]) {
            throw "Unexpected $Source event at position $($index + 1)"
        }
    }
}

function Assert-MutationCount($Value, [int] $Expected, [string] $Name) {
    if (($Value -isnot [int] -and $Value -isnot [long]) -or $Value -ne $Expected) {
        throw "Invalid $Name count; expected $Expected"
    }
}

function Assert-MutationDigest($Record) {
    if ($Record.zoneSha256 -isnot [string] -or $Record.zoneSha256 -cnotmatch '\A[0-9a-f]{64}\z') {
        throw 'Invalid canonical zone digest'
    }
}

function Assert-MutationDigestMatch($HostRecord, $ClientRecord) {
    Assert-MutationDigest $HostRecord
    Assert-MutationDigest $ClientRecord
    if ($HostRecord.zoneSha256 -cne $ClientRecord.zoneSha256) { throw 'Host and client canonical zone digests differ' }
}

function Assert-MutationRoster($Record, [string] $Name, [int] $Count) {
    if ($Record.name -isnot [string] -or $Record.name -cne $Name) { throw 'Unexpected admitted or departed name' }
    if ($Count -eq 2 -and ($Record.role -isnot [string] -or $Record.role -cne 'GM')) { throw 'Host did not confirm the admitted GM role' }
    Assert-MutationCount $Record.rosterCount $Count 'host roster'
}

function Assert-MutationClientWrites($Record, [int] $Initiative, [int] $Movement) {
    Assert-MutationCount $Record.initiativeWrites $Initiative 'client initiative writes'
    Assert-MutationCount $Record.movementWrites $Movement 'client movement writes'
    Assert-MutationCount $Record.wireWrites ($Initiative + $Movement) 'client total writes'
}

function Assert-MutationVerified($Record) {
    if ($Record.outcome -cne 'VERIFIED' -or $Record.activityCursorReset -isnot [bool] -or !$Record.activityCursorReset) {
        throw 'Client did not confirm a verified mutation with activity cursor reset'
    }
}

function Assert-MutationReadCount($Record, [int] $Minimum, [int] $Maximum) {
    if (($Record.getZoneCount -isnot [int] -and $Record.getZoneCount -isnot [long]) -or
        $Record.getZoneCount -lt $Minimum -or $Record.getZoneCount -gt $Maximum) {
        throw 'Unexpected count of authoritative map reads'
    }
}

function Assert-MutationTestReject([scriptblock] $Check) {
    $rejected = $false
    try { & $Check } catch { $rejected = $true }
    if (!$rejected) { throw 'Offline mutation supervisor self-test accepted invalid evidence' }
}

function Test-MutationSupervisor {
    $ready = [pscustomobject]@{ type = 'ready'; zoneSha256 = 'a' * 64; initiativeWrites = 0; movementWrites = 0; wireWrites = 0 }
    $next = [pscustomobject]@{ type = 'nextVerified'; zoneSha256 = 'b' * 64; initiativeWrites = 1L; movementWrites = 0L; wireWrites = 1L }
    $events = @('ready', 'nextVerified', 'moveVerified')
    Assert-MutationSequence @($ready) $events 1 'test'
    Assert-MutationSequence @($ready, $next) $events 2 'test'
    Assert-MutationDigestMatch $ready $ready
    Assert-MutationDigestMatch $next $next
    Assert-MutationClientWrites $ready 0 0
    Assert-MutationClientWrites $next 1 0
    Assert-MutationTestReject { Assert-MutationSequence @($ready, $next) $events 1 'test' }
    Assert-MutationTestReject { Assert-MutationSequence @($ready, $ready) $events 2 'test' }
    Assert-MutationTestReject { Assert-MutationSequence @($next, $ready) $events 2 'test' }
    Assert-MutationTestReject { Assert-MutationDigestMatch $ready $next }
    Assert-MutationTestReject { Assert-MutationDigest ([pscustomobject]@{ zoneSha256 = 'A' * 64 }) }
    Assert-MutationTestReject { Assert-MutationDigest ([pscustomobject]@{ zoneSha256 = @('a' * 64) }) }
    Assert-MutationTestReject { Assert-MutationClientWrites $next 0 0 }
    Assert-MutationTestReject { Assert-MutationClientWrites ([pscustomobject]@{ initiativeWrites = '1'; movementWrites = 0; wireWrites = 1 }) 1 0 }
    Assert-MutationTestReject { Assert-MutationClientWrites ([pscustomobject]@{ initiativeWrites = 1; movementWrites = 0; wireWrites = 2 }) 1 0 }
    $failure = [pscustomobject]@{
        stage = 'next'; errorType = 'java.lang.IllegalStateException'; trace = 'net.rptools.maptool.isolatedhost.IsolatedHost.run:57'
        moveCount = 0; admissionCount = 1; reason = 'synthetic-private'; unauthorized = 'synthetic-private'
    }
    $formatted = Format-MutationFailure $failure 'host' 'test'
    if ($formatted.Contains('synthetic-private') -or !$formatted.Contains('stage=next') -or !$formatted.Contains('admissionCount=1') -or
        !$formatted.Contains('java.lang.IllegalStateException') -or !$formatted.Contains('IsolatedHost.run:57')) {
        throw 'Offline mutation supervisor failure formatting self-test failed'
    }
    Write-Host 'PASS offline mutation supervisor report assertions (9 rejection cases).'
}

function Format-MutationFailure($Record, [string] $Source, [string] $Phase, [switch] $Restricted) {
    $allowedStages = @('startup', 'admission', 'admission-mvp2e-writer', 'next', 'move', 'reset', 'prefix', 'data', 'admission-mvp2e-observer',
        'synthetic-source-baseline', 'synthetic-start-server', 'synthetic-server-baseline', 'synthetic-expected-frames',
        'synthetic-desktop-baseline', 'synthetic-datastore-baseline', 'synthetic-policy-baseline', 'synthetic-settle', 'synthetic-server-ready',
        'final-baseline', 'arguments', 'credentials', 'passive-runtime', 'connection', 'initial-campaign', 'initial-authoritative-read',
        'await-next', 'next-proposal', 'next-approval-verification', 'await-move', 'move-proposal',
        'move-approval-verification', 'await-stop', 'final-cache-comparison', 'client-cleanup', 'closed')
    $hostReasons = @('uncaught host exception', 'unexpected desktop dialog', 'host startup failed', 'duplicate synthetic campaign startup',
        'synthetic startup failed', 'unexpected remote connection', 'remote handshake rejected', 'remote authentication rejected',
        'remote installation rejected', 'remote campaign evidence rejected', 'remote roster installation failed', 'unexpected remote release',
        'remote departure rejected', 'unexpected remote protocol message', 'remote protocol frame rejected', 'unexpected native host outgoing message',
        'unexpected native host incoming message', 'host control or verification failed', 'campaign file loading is disabled',
        'unexpected campaign file load completed', 'library registration is disabled', 'unexpected callback', 'unexpected callback completion',
        'unexpected peer execution', 'unexpected peer function execution', 'unexpected gameplay callback', 'unexpected data import',
        'native desktop message failed', 'unexpected application message')
    $clientCategories = @('rejected', 'timeout', 'outbound', 'outbound-write', 'inbound', 'inbound-handshake', 'disconnect-before-close',
        'receiver-close-timeout', 'unexpected-close', 'disconnect', 'handler-add', 'handler-remove')
    $details = if ($Record.type -is [string] -and $Record.type -cin @('ready', 'applied', 'dataArmed', 'dataVerified',
            'admissionArmed', 'clientAdmitted', 'clientDeparted', 'stopped', 'shutdown')) {
        "Isolated $Source event=$($Record.type) during $Phase"
    } else { "Isolated $Source reported failure during $Phase" }
    $details = @($details)
    if ($Record.stage -is [string] -and $Record.stage -cin $allowedStages) { $details += "stage=$($Record.stage)" }
    if ($Record.modelCheck -is [string] -and $Record.modelCheck -cin @('server-campaign', 'desktop-campaign')) {
        $details += "model=$($Record.modelCheck)"
    }
    if ($Record.fieldPaths -is [string] -and $Record.fieldPaths.Length -le 512) {
        $fields = @($Record.fieldPaths -split ', ')
        if ($fields.Count -le 8 -and !($fields | Where-Object {
            $_ -cnotmatch '\A[a-z][a-z0-9_]*(?:\[[0-9]+\])?(?:\.[a-z][a-z0-9_]*(?:\[[0-9]+\])?)*\z'
        })) { $details += "fields=$($Record.fieldPaths)" }
    }
    if ($Record.reason -is [string] -and $Record.reason -cin $hostReasons) { $details += "reason=$($Record.reason)" }
    if ($Record.category -is [string] -and ($Record.category -cin $clientCategories -or
        $Record.category -cmatch '\Ainbound-[A-Z0-9_]{1,80}\z')) { $details += "category=$($Record.category)" }
    if ($Record.lastOutcome -is [string] -and $Record.lastOutcome -cin @('UNSENT', 'VERIFIED', 'UNCERTAIN')) {
        $details += "lastOutcome=$($Record.lastOutcome)"
    }
    if ($Record.lastReason -is [string] -and $Record.lastReason -cin @('DENIED', 'REJECTED_APPROVAL', 'CANCELLED', 'EXPIRED',
        'STALE', 'NO_CHANGE', 'REFRESH_FAILED', 'PROPOSAL_TIMEOUT', 'DISPATCH_FAILED', 'VERIFICATION_TIMEOUT', 'VERIFICATION_MISMATCH',
        'CLOSED', 'VERIFIED')) { $details += "lastReason=$($Record.lastReason)" }
    foreach ($field in @('errorType', 'exceptionType')) {
        if ($Record.$field -is [string] -and $Record.$field -cmatch '\A(?:java\.(?:lang|io|net|util(?:\.concurrent)?)\.|net\.rptools\.maptool\.)[A-Za-z0-9_.$]{1,120}\z') {
            $details += "exception=$($Record.$field)"
            break
        }
    }
    foreach ($field in @('trace', 'frame', 'source')) {
        # Forward only a bounded MapTool frame, never raw trace text or exception messages.
        if ($Record.$field -is [string] -and $Record.$field.Length -le 4096 -and
            $Record.$field -cmatch '(?<![A-Za-z0-9_.])net\.rptools\.maptool\.[A-Za-z0-9_.$]{1,160}:[0-9]{1,6}(?![A-Za-z0-9_.])') {
            $details += "at $($Matches[0])"
            break
        }
    }
    foreach ($field in @('admissionCount', 'departureCount', 'nextCount', 'moveCount', 'initiativeWrites', 'movementWrites',
            'wireWrites', 'desktopWrites', 'verifiedWrites', 'dataCount', 'importCount', 'dataWrites')) {
        $number = $Record.$field
        $limit = if ($Restricted -and $field -cin @('wireWrites', 'desktopWrites', 'verifiedWrites')) { 150 } else { 128 }
        if (($number -is [int] -or $number -is [long]) -and $number -ge 0 -and $number -le $limit) { $details += "$field=$number" }
    }
    if ($Record.uncertain -is [bool]) { $details += "uncertain=$($Record.uncertain)" }
    if ($Record.writesComplete -is [bool]) { $details += "writesComplete=$($Record.writesComplete)" }
    $details -join '. '
}

function Send-MutationControl($Child, [string] $Control, [switch] $Close) {
    if ($Child.Process.HasExited) { throw 'Owned JVM exited before the next control' }
    $Child.Process.StandardInput.WriteLine($Control)
    $Child.Process.StandardInput.Flush()
    if ($Close) { $Child.Process.StandardInput.Close() }
}

function Wait-MutationPhase($HostChild, [string] $HostReport, [int] $HostCount,
    $ClientChild, [string] $ClientReport, [int] $ClientCount, [bool] $Observer,
    [int] $Port, [int] $RetiredClientPort, [string] $TcpPhase,
    [int] $Timeout, [string] $Phase, [switch] $ClientExit, [switch] $HostExit, [switch] $Datastore) {
    $hostSequence = @('ready', 'admissionArmed', 'clientAdmitted', 'nextArmed', 'nextVerified', 'moveArmed',
        'moveVerified', 'clientDeparted', 'admissionArmed', 'clientAdmitted', 'clientDeparted', 'shutdown')
    $clientSequence = if ($Observer) { @('ready', 'stopped') } else { @('ready', 'nextVerified', 'moveVerified', 'stopped') }
    if ($Datastore) {
        $hostSequence = @('ready', 'admissionArmed', 'clientAdmitted', 'dataArmed', 'dataVerified',
            'clientDeparted', 'admissionArmed', 'clientAdmitted', 'clientDeparted', 'shutdown')
        if (!$Observer) { $clientSequence = @('ready', 'applied', 'stopped') }
    }
    $hostId = $HostChild.Process.Id
    $clientId = if ($ClientChild) { $ClientChild.Process.Id } else { 0 }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $hostExited = $HostChild.Process.HasExited
        $clientExited = $ClientChild -and $ClientChild.Process.HasExited
        $hostRecords = @(Read-IsolatedHostReport $HostReport -Complete:$hostExited)
        $clientRecords = @()
        if ($ClientChild) { $clientRecords = @(Read-IsolatedHostReport $ClientReport -Complete:$clientExited) }
        $hostFailure = $hostRecords | Where-Object type -ceq 'failure' | Select-Object -First 1
        $clientFailure = $clientRecords | Where-Object type -ceq 'failure' | Select-Object -First 1
        if ($Datastore -and ($hostFailure -or $clientFailure)) {
            if ($clientFailure) { Write-Host (Format-DatastoreFailure $clientFailure $Phase) }
            if ($hostFailure) { Write-Host (Format-MutationFailure $hostFailure 'host' $Phase) }
            throw "Synthetic datastore validation rejected during $Phase"
        }
        if ($hostFailure) { throw (Format-MutationFailure $hostFailure 'host' $Phase) }
        if ($clientFailure) { throw (Format-MutationFailure $clientFailure 'client' $Phase) }
        Assert-MutationSequence $hostRecords $hostSequence $HostCount 'host'
        Assert-MutationSequence $clientRecords $clientSequence $ClientCount 'client'
        if ($hostExited -and (!$HostExit -or $HostChild.Process.ExitCode -ne 0 -or $hostRecords.Count -ne $HostCount)) {
            throw "Unexpected host exit during $Phase"
        }
        if ($clientExited -and (!$ClientExit -or $ClientChild.Process.ExitCode -ne 0 -or $clientRecords.Count -ne $ClientCount)) {
            throw "Unexpected client exit during $Phase"
        }
        if ($TcpPhase) {
            # The departing process can close the last connection independently of report flushing.
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $Port) $hostId $clientId $Port $TcpPhase $RetiredClientPort
        }
        if ($hostRecords.Count -eq $HostCount -and $clientRecords.Count -eq $ClientCount -and
            (!$HostExit -or $hostExited) -and (!$ClientExit -or $clientExited)) {
            return [pscustomobject]@{ Host = $hostRecords; Client = $clientRecords }
        }
        Start-Sleep -Milliseconds 250
    } while ($clock.Elapsed.TotalSeconds -lt $Timeout)
    throw "Isolated mutation validation timed out during $Phase"
}

function Wait-MutationDeparture($HostChild, $ClientChild, [int] $Port, [int] $RetiredClientPort) {
    $hostId = $HostChild.Process.Id
    $clientId = $ClientChild.Process.Id
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ($HostChild.Process.HasExited -or !$ClientChild.Process.HasExited) { throw 'Unexpected process state during TCP departure verification' }
        $rows = @(Get-IsolatedPairTcpRows $hostId $clientId $Port)
        Assert-IsolatedPairTcpState $rows $hostId $clientId $Port 'Departing' $RetiredClientPort
        try {
            Assert-IsolatedPairTcpState $rows $hostId $clientId $Port 'Departed' $RetiredClientPort
            return
        } catch {
            Start-Sleep -Milliseconds 250
        }
    } while ($clock.Elapsed.TotalSeconds -lt 15)
    throw 'The departed mutation validation client still has a live TCP socket'
}

function Test-CombinedOffline($ClientBuild, [string] $TemporaryDirectory) {
    foreach ($case in @('success', 'premature', 'duplicate', 'stale', 'failed-write', 'extra-write',
            'lost-registration', 'failed-delta')) {
        Invoke-IsolatedMutationOfflineTest $ClientBuild 'client' 'net.rptools.maptool.headless.IsolatedCombinedTests' `
            "PASS isolated combined $case" $TemporaryDirectory @($case)
    }
}

function Invoke-IsolatedMutationOfflineTest($Build, [string] $Mode, [string] $MainClass, [string] $Marker, [string] $TemporaryDirectory,
    [string[]] $TestArguments = @()) {
    $stage = New-IsolatedEmptyStage $TemporaryDirectory
    $child = $null
    try {
        # These socket-free transport tests require the native client guard. Their
        # first action permanently disables the one connection before using fake delegates.
        $port = 0
        if ($Mode -ceq 'client') {
            if ($MainClass -cnotin @('net.rptools.maptool.headless.IsolatedGameplayTransportTests',
                    'net.rptools.maptool.headless.IsolatedDatastoreTransportTests',
                    'net.rptools.maptool.headless.IsolatedCombinedTests',
                    'net.rptools.maptool.headless.IsolatedFrameworkPursuitTransportTests',
                    'net.rptools.maptool.headless.IsolatedChaseTransportTests')) {
                throw 'Unknown offline transport test'
            }
            $port = 1
        }
        $child = Start-IsolatedJava $Build $stage $Mode $MainClass $TestArguments $port
        $child.Process.StandardInput.Close()
        if (!$child.Process.WaitForExit(90000)) { throw "Offline mutation tests timed out ($MainClass)" }
        $output = $child.Output.GetAwaiter().GetResult()
        $markers = @($output -split '\r?\n' | Where-Object { $_ -ceq $Marker })
        if ($child.Process.ExitCode -ne 0 -or $markers.Count -ne 1) {
            $diagnostics = $child.Error.GetAwaiter().GetResult()
            if ($diagnostics -cmatch '(?m)\(fields: ([a-z0-9_., \[\]]{1,512})\)\r?$') {
                Write-Host "Native fixture differing fields $($Matches[1])"
            }
            if ($diagnostics -cmatch '(?m)^net\.rptools\.maptool\.[A-Za-z0-9_.$]{1,160}:[0-9]{1,6}\r?$') {
                Write-Host "Native fixture source frame $($Matches[0])"
            }
            if ($diagnostics -cmatch '(?m)^(Unexpected native fixture footprint|Native fixture roundtrip failed: [A-Za-z]{1,80})\r?$') {
                Write-Host $Matches[1]
            }
            if ($diagnostics -cmatch '(?m)^\s*at (net\.rptools\.maptool\.[A-Za-z0-9_.$]{1,160})\([A-Za-z0-9_$]+\.java:([0-9]{1,6})\)') {
                Write-Host "Offline test source frame $($Matches[1]):$($Matches[2])"
            }
            if ($diagnostics -cmatch '(?m)^Exception in thread "[A-Za-z0-9_ -]{1,80}" ((?:java\.(?:lang|io|net|util(?:\.concurrent)?)\.|net\.rptools\.maptool\.)[A-Za-z0-9_.$]{1,120}):') {
                Write-Host "Offline test exception $($Matches[1])"
            }
            throw "Offline mutation tests failed ($MainClass, exit $($child.Process.ExitCode))"
        }
        Write-Host $Marker
    } finally {
        try {
            $childId = if ($child) { $child.Process.Id } elseif ($stage.ActiveProcess) { $stage.ActiveProcess.Id } else { 0 }
            Close-IsolatedPassiveChild $stage $child
            if ($childId) {
                Wait-IsolatedPassiveTcpClosure 0 $childId 0
                Write-Host 'Offline test JVM exited and Windows TCP inspection confirmed no live sockets.'
            }
        } finally {
            Remove-MutationStage $stage
            Write-Host 'Isolated offline test run files removed.'
        }
    }
}

function Invoke-IsolatedMutationHost($HostBuild, $ClientBuild, $HostStage, $WriterStage, $ObserverStage) {
    $hostReport = Join-Path $HostStage.Root 'host-report.jsonl'
    $writerReport = Join-Path $WriterStage.Root 'writer-report.jsonl'
    $observerReport = Join-Path $ObserverStage.Root 'observer-report.jsonl'
    $hostChild = $null; $writerChild = $null; $observerChild = $null
    $hostId = 0; $writerId = 0; $observerId = 0; $port = 0
    $gmPassword = $null
    try {
        $hostChild = Start-IsolatedJava $HostBuild $HostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @($hostReport)
        $hostId = $hostChild.Process.Id
        $gmPassword = New-IsolatedPassword
        Send-MutationControl $hostChild $gmPassword
        Send-MutationControl $hostChild (New-IsolatedPassword)
        $phase = Wait-MutationPhase $hostChild $hostReport 1 $null '' 0 $false 0 0 '' 120 'host readiness'
        $ready = $phase.Host[0]
        if (($ready.port -isnot [int] -and $ready.port -isnot [long]) -or $ready.port -lt 1 -or
            $ready.port -gt 65535 -or $ready.address -cne '127.0.0.1' -or $ready.hostName -cne 'mvp2e-host') { throw 'Invalid synthetic host endpoint or identity' }
        $port = [int]$ready.port
        Assert-MutationDigest $ready
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId 0 $port) $hostId 0 $port 'Unconnected'
        Write-Host 'Synthetic in-memory host ready; owned loopback listener verified.'

        Send-MutationControl $hostChild 'ADMIT_WRITER'
        $phase = Wait-MutationPhase $hostChild $hostReport 2 $null '' 0 $false $port 0 'Unconnected' 15 'writer admission arm'
        if ($phase.Host[1].name -cne 'mvp2e-writer') { throw 'Unexpected writer admission arm' }
        $writerChild = Start-IsolatedJava $ClientBuild $WriterStage 'client' 'net.rptools.maptool.headless.IsolatedMutationClient' @($writerReport, 'writer') -Port $port
        $writerId = $writerChild.Process.Id
        Send-MutationControl $writerChild $gmPassword
        $phase = Wait-MutationPhase $hostChild $hostReport 3 $writerChild $writerReport 1 $false $port 0 'Connecting' 120 'writer readiness'
        Assert-MutationRoster $phase.Host[2] 'mvp2e-writer' 2
        if ($phase.Client[0].username -cne 'mvp2e-writer' -or $phase.Client[0].role -cne 'GM') { throw 'Unexpected writer identity or role' }
        Assert-MutationClientWrites $phase.Client[0] 0 0
        Assert-MutationDigestMatch $ready $phase.Client[0]
        $rows = @(Get-IsolatedPairTcpRows $hostId $writerId $port)
        Assert-IsolatedPairTcpState $rows $hostId $writerId $port 'Connected'
        $retiredClientPort = ($rows | Where-Object ProcessId -eq $writerId).LocalPort
        Write-Host 'Writer baseline matches host; two-GM roster and owned TCP pair verified.'

        Send-MutationControl $hostChild 'NEXT'
        $null = Wait-MutationPhase $hostChild $hostReport 4 $writerChild $writerReport 1 $false $port 0 'Connected' 15 'initiative arm'
        Send-MutationControl $writerChild 'NEXT'
        $phase = Wait-MutationPhase $hostChild $hostReport 5 $writerChild $writerReport 2 $false $port 0 'Connected' 45 'initiative verification'
        Assert-MutationClientWrites $phase.Client[1] 1 0
        Assert-MutationVerified $phase.Client[1]
        $next = $phase.Host[4]
        Assert-MutationDigestMatch $next $phase.Client[1]
        if ($next.zoneSha256 -ceq $ready.zoneSha256) { throw 'Initiative result did not change the canonical zone digest' }
        Write-Host 'PASS one initiative advance, confirmed by persistent client and host.'

        Send-MutationControl $hostChild 'MOVE'
        $null = Wait-MutationPhase $hostChild $hostReport 6 $writerChild $writerReport 2 $false $port 0 'Connected' 15 'movement arm'
        Send-MutationControl $writerChild 'MOVE'
        $phase = Wait-MutationPhase $hostChild $hostReport 7 $writerChild $writerReport 3 $false $port 0 'Connected' 45 'movement verification'
        Assert-MutationClientWrites $phase.Client[2] 1 1
        Assert-MutationVerified $phase.Client[2]
        $moved = $phase.Host[6]
        Assert-MutationDigestMatch $moved $phase.Client[2]
        if ($moved.zoneSha256 -cin @($next.zoneSha256, $ready.zoneSha256)) { throw 'Movement result did not change the canonical zone digest' }
        Write-Host 'PASS one token movement, confirmed by persistent client and host.'

        Send-MutationControl $writerChild 'stop' -Close
        $phase = Wait-MutationPhase $hostChild $hostReport 8 $writerChild $writerReport 4 $false $port 0 'Departing' 30 'writer departure' -ClientExit
        Assert-MutationRoster $phase.Host[7] 'mvp2e-writer' 1
        Assert-MutationReadCount $phase.Host[7] 6 128
        Assert-MutationClientWrites $phase.Client[3] 1 1
        Assert-MutationDigestMatch $moved $phase.Client[3]
        if ($phase.Client[3].clientClosed -isnot [bool] -or !$phase.Client[3].clientClosed) { throw 'Writer did not confirm native closure' }
        Wait-MutationDeparture $hostChild $writerChild $port 0
        Write-Host "Writer exited after $($phase.Host[7].getZoneCount) authoritative map reads and disconnected. Host roster returned to one GM."

        Send-MutationControl $hostChild 'ADMIT_OBSERVER'
        # Check the retired writer's remaining PID-less TIME_WAIT rows independently of the new observer.
        $phase = Wait-MutationPhase $hostChild $hostReport 9 $null '' 0 $true $port $retiredClientPort 'Unconnected' 15 'observer admission arm'
        if ($phase.Host[8].name -cne 'mvp2e-observer') { throw 'Unexpected observer admission arm' }
        $observerChild = Start-IsolatedJava $ClientBuild $ObserverStage 'client' 'net.rptools.maptool.headless.IsolatedMutationClient' @($observerReport, 'observer') -Port $port
        $observerId = $observerChild.Process.Id
        Send-MutationControl $observerChild $gmPassword
        $gmPassword = $null
        $phase = Wait-MutationPhase $hostChild $hostReport 10 $observerChild $observerReport 1 $true $port $retiredClientPort 'Connecting' 120 'fresh observer readiness'
        Assert-MutationRoster $phase.Host[9] 'mvp2e-observer' 2
        if ($phase.Client[0].username -cne 'mvp2e-observer' -or $phase.Client[0].role -cne 'GM') { throw 'Unexpected observer identity or role' }
        Assert-MutationClientWrites $phase.Client[0] 0 0
        Assert-MutationDigestMatch $moved $phase.Client[0]
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $observerId $port) $hostId $observerId $port 'Connected' $retiredClientPort
        Write-Host 'PASS fresh GM observer confirmed the final canonical zone digest with zero mutation writes.'

        Send-MutationControl $observerChild 'stop' -Close
        $phase = Wait-MutationPhase $hostChild $hostReport 11 $observerChild $observerReport 2 $true $port $retiredClientPort 'Departing' 30 'observer departure' -ClientExit
        Assert-MutationRoster $phase.Host[10] 'mvp2e-observer' 1
        Assert-MutationReadCount $phase.Host[10] 1 8
        Assert-MutationClientWrites $phase.Client[1] 0 0
        Assert-MutationDigestMatch $moved $phase.Client[1]
        if ($phase.Client[1].clientClosed -isnot [bool] -or !$phase.Client[1].clientClosed) { throw 'Observer did not confirm native closure' }
        Wait-MutationDeparture $hostChild $observerChild $port $retiredClientPort
        Write-Host "Fresh observer exited after $($phase.Host[10].getZoneCount) authoritative map reads and disconnected. Host roster returned to one GM."

        Send-MutationControl $hostChild 'stop' -Close
        $phase = Wait-MutationPhase $hostChild $hostReport 12 $null '' 0 $true $port $retiredClientPort '' 45 'host shutdown' -HostExit
        $shutdown = $phase.Host[11]
        Assert-MutationDigestMatch $moved $shutdown
        Assert-MutationCount $shutdown.admissionCount 2 'host admissions'
        Assert-MutationCount $shutdown.departureCount 2 'host departures'
        Assert-MutationCount $shutdown.nextCount 1 'host initiative advances'
        Assert-MutationCount $shutdown.moveCount 1 'host movements'
        Write-Host 'PASS host shutdown confirmed 2 admissions, 2 departures, 1 initiative advance, 1 movement and the final digest.'
    } finally {
        $gmPassword = $null
        if (!$hostId -and $HostStage.ActiveProcess) { $hostId = $HostStage.ActiveProcess.Id }
        if (!$writerId -and $WriterStage.ActiveProcess) { $writerId = $WriterStage.ActiveProcess.Id }
        if (!$observerId -and $ObserverStage.ActiveProcess) { $observerId = $ObserverStage.ActiveProcess.Id }
        if (!$port) {
            try {
                $reportedReady = @(Read-IsolatedHostReport $hostReport | Where-Object type -ceq 'ready')
                if ($reportedReady.Count -eq 1 -and ($reportedReady[0].port -is [int] -or $reportedReady[0].port -is [long]) -and
                    $reportedReady[0].port -ge 1 -and $reportedReady[0].port -le 65535) { $port = $reportedReady[0].port }
            } catch { } # Owned PIDs remain available for TCP closure verification if readiness failed.
        }
        try { Close-IsolatedPassiveChild $ObserverStage $observerChild }
        finally {
            try { Close-IsolatedPassiveChild $WriterStage $writerChild }
            finally { Close-IsolatedPassiveChild $HostStage $hostChild }
        }
        if ($hostId -or $writerId -or $observerId) {
            Wait-IsolatedPassiveTcpClosure $hostId $writerId $port
            if ($observerId) { Wait-IsolatedPassiveTcpClosure $hostId $observerId $port }
            Write-Host 'All owned validation JVMs exited and Windows TCP inspection confirmed no live sockets or listener.'
        }
    }
}

function Remove-MutationStage($Stage) {
    if (!$Stage) { return }
    if ($Stage.ActiveProcess -and !$Stage.ActiveProcess.HasExited) { throw 'An owned JVM is still running; its isolated stage has been retained' }
    Remove-IsolatedCampaignStage $Stage.Root $Stage.Parent
}

if ($MyInvocation.InvocationName -eq '.') { return }
if (@($mutationBuildPaths.Values | Where-Object { ![string]::IsNullOrWhiteSpace($_) }).Count -ne 3) {
    throw 'All three pinned native build paths are required'
}
$builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
Test-MutationSupervisor
$hostBuild = & $builder @mutationBuildPaths -Mutation
$clientBuild = & $builder @mutationBuildPaths -Mutation -Rehearsal
$temporaryDirectory = [IO.Path]::GetTempPath()
Invoke-IsolatedMutationOfflineTest $hostBuild 'offline' 'net.rptools.maptool.isolatedhost.IsolatedHost$PolicyTests' 'Isolated mutation host policy tests passed' $temporaryDirectory
Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.VanillaFixtureTests' 'PASS synthetic vanilla fixture assertions' $temporaryDirectory
Invoke-IsolatedMutationOfflineTest $clientBuild 'rehearsal' 'net.rptools.maptool.headless.VanillaRoundTripTests' 'PASS native vanilla fixture roundtrip' $temporaryDirectory
if ($HostValidation) {
    $hostStage = $null; $writerStage = $null; $observerStage = $null
    try {
        $hostStage = New-IsolatedEmptyStage $temporaryDirectory
        $writerStage = New-IsolatedEmptyStage $temporaryDirectory
        $observerStage = New-IsolatedEmptyStage $temporaryDirectory
        Invoke-IsolatedMutationHost $hostBuild $clientBuild $hostStage $writerStage $observerStage
    } finally {
        try { Remove-MutationStage $observerStage }
        finally {
            try { Remove-MutationStage $writerStage }
            finally { Remove-MutationStage $hostStage }
        }
    }
    Write-Host 'All isolated mutation host and client run files removed.'
} else { Write-Host 'Offline validation completed. Hosting requires the explicit HostValidation switch.' }
