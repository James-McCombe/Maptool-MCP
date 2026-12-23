# Single opt-in, passive observer of the pinned disposable PF2E fixture.
param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [ValidateRange(1, 15)] [int] $ObservationSeconds = 5
)
$ErrorActionPreference = 'Stop'
$passiveBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
. (Join-Path $PSScriptRoot 'IsolatedRehearsalReport.ps1')
. (Join-Path $PSScriptRoot 'PursuitWriterEvidence.ps1')

function Select-IsolatedPairTcpRows([string[]] $Lines, [int] $HostId, [int] $ClientId, [int] $Port) {
    foreach ($line in $Lines) {
        if ($line -match '^\s*TCP\s+(\S+):(\d+)\s+(\S+):(\d+)\s+(\S+)\s+(\d+)\s*$') {
            $row = [pscustomobject]@{
                LocalAddress = $Matches[1]; LocalPort = [int]$Matches[2]
                RemoteAddress = $Matches[3]; RemotePort = [int]$Matches[4]
                State = $Matches[5]; ProcessId = [int]$Matches[6]
            }
            if (($HostId -gt 0 -and $row.ProcessId -eq $HostId) -or
                ($ClientId -gt 0 -and $row.ProcessId -eq $ClientId) -or
                ($Port -gt 0 -and ($row.LocalPort -eq $Port -or $row.RemotePort -eq $Port))) {
                $row
            }
        }
    }
}

function Get-IsolatedPairTcpRows([int] $HostId, [int] $ClientId, [int] $Port) {
    $netstat = Join-Path ([Environment]::GetFolderPath('Windows')) 'System32\netstat.exe'
    foreach ($protocol in @('TCP', 'TCPv6')) {
        $lines = & $netstat -ano -p $protocol
        if ($LASTEXITCODE -ne 0) { throw 'Windows TCP connection verification failed' }
        Select-IsolatedPairTcpRows $lines $HostId $ClientId $Port
    }
}

function Assert-IsolatedPairTcpState($Rows, [int] $HostId, [int] $ClientId, [int] $Port,
    [ValidateSet('Unconnected', 'Connecting', 'Connected', 'Departing', 'Departed', 'Closed')] [string] $Phase,
    [int] $RetiredClientPort = 0) {
    $listeners = @($Rows | Where-Object State -ceq 'LISTENING')
    if ($Phase -ceq 'Closed') {
        if ($listeners.Count) { throw 'An isolated TCP listener remains' }
    } elseif ($listeners.Count -ne 1 -or $listeners[0].ProcessId -ne $HostId -or
        $listeners[0].LocalPort -ne $Port -or $listeners[0].LocalAddress -cne '127.0.0.1') {
        throw 'The paired host does not exclusively own its IPv4 loopback listener'
    }
    $connections = @($Rows | Where-Object State -cne 'LISTENING')
    # Only the known previous runner's PID-less TIME_WAIT pair may persist during fresh observer admission.
    if ($RetiredClientPort -gt 0 -and $RetiredClientPort -ne $Port) {
        $connections = @($connections | Where-Object { !($_.State -ceq 'TIME_WAIT' -and $_.ProcessId -eq 0 -and
            $_.LocalAddress -ceq '127.0.0.1' -and $_.RemoteAddress -ceq '127.0.0.1' -and
            (($_.LocalPort -eq $Port -and $_.RemotePort -eq $RetiredClientPort) -or
             ($_.LocalPort -eq $RetiredClientPort -and $_.RemotePort -eq $Port))) })
    }
    # Windows may retain a PID-less TIME_WAIT row after disconnect. It has no live socket.
    if ($Phase -cin @('Departing', 'Departed', 'Closed') -and $Port -gt 0) {
        $connections = @($connections | Where-Object { !($_.State -ceq 'TIME_WAIT' -and $_.ProcessId -eq 0 -and
            $_.LocalAddress -ceq '127.0.0.1' -and $_.RemoteAddress -ceq '127.0.0.1' -and
            ($_.LocalPort -eq $Port -or $_.RemotePort -eq $Port)) })
    }
    if ($Phase -cin @('Unconnected', 'Departed', 'Closed')) {
        if ($connections.Count) { throw 'Unexpected live TCP connections for the isolated endpoint or process' }
        return
    }
    if ($connections.Count -gt 2) { throw 'Unexpected additional TCP connection' }
    $hostRows = @($connections | Where-Object ProcessId -eq $HostId)
    $clientRows = @($connections | Where-Object ProcessId -eq $ClientId)
    if ($HostId -eq $ClientId -or !$HostId -or !$ClientId -or $hostRows.Count -gt 1 -or $clientRows.Count -gt 1 -or
        ($hostRows.Count + $clientRows.Count) -ne $connections.Count) { throw 'Unexpected TCP connection owner' }
    $allowedStates = switch ($Phase) {
        'Connecting' { @('SYN_SENT', 'SYN_RECEIVED', 'ESTABLISHED') }
        'Connected' { 'ESTABLISHED' }
        'Departing' { @('ESTABLISHED', 'FIN_WAIT_1', 'FIN_WAIT_2', 'CLOSE_WAIT', 'CLOSING', 'LAST_ACK', 'TIME_WAIT') }
    }
    foreach ($row in $connections) {
        if ($row.LocalAddress -cne '127.0.0.1' -or $row.RemoteAddress -cne '127.0.0.1' -or
            $row.State -cnotin $allowedStates) { throw 'Unexpected TCP address or connection state' }
        if ($row.ProcessId -eq $HostId) {
            if ($row.LocalPort -ne $Port -or $row.RemotePort -eq $Port -or !$row.RemotePort) { throw 'Unexpected host TCP endpoint' }
        } elseif ($row.RemotePort -ne $Port -or $row.LocalPort -eq $Port -or !$row.LocalPort) {
            throw 'Unexpected observer TCP endpoint'
        }
    }
    if ($connections.Count -eq 2 -and $hostRows[0].RemotePort -ne $clientRows[0].LocalPort) {
        throw 'The TCP connection endpoints do not identify a reciprocal owned pair'
    }
    if ($Phase -ceq 'Connected' -and $connections.Count -ne 2) { throw 'The owned TCP pair is not established' }
}

function Assert-IsolatedPassiveHostEvents($Records, [int] $Maximum, [string] $FixtureProfile) {
    Assert-IsolatedHostReportHealthy $Records 'pf2eTestCampaign.cmpgn' $FixtureProfile
    $prefix = @('starting', 'campaignPreflight', 'initializationFlag', 'loadedBaseline', 'deferredSelfBlocked', 'hostBaseline', 'hostTransition')
    $paired = @('ready', 'admissionArmed', 'clientAdmitted', 'clientDeparted', 'finalBaseline', 'shutdown')
    $seenReady = $false
    foreach ($record in $Records) {
        if ($record.type -cnotin ($prefix + $paired)) { throw 'Unexpected passive host report event' }
        if ($record.type -ceq 'ready') { $seenReady = $true }
        if ($seenReady -and $record.type -cin $prefix) { throw 'Unexpected startup record after passive readiness' }
    }
    if ($seenReady) { $null = Get-IsolatedReportRecord $Records 'starting' }
    $events = @($Records | Where-Object type -cin $paired)
    if ($events.Count -gt $Maximum) { throw 'Unexpected premature passive host event' }
    for ($index = 0; $index -lt $events.Count; $index++) {
        if ($events[$index].type -cne $paired[$index]) { throw 'Invalid passive host event sequence' }
    }
}

function Assert-IsolatedPassiveReady($Ready) {
    if ($Ready.hostName -isnot [string] -or $Ready.hostName -cnotmatch '\Acodex-host-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\z' -or
        $Ready.campaignIdSha256 -isnot [string] -or $Ready.campaignIdSha256 -cnotmatch '\A[0-9A-Fa-f]{64}\z' -or
        $Ready.archiveSha256 -isnot [string] -or $Ready.archiveSha256 -cnotmatch '\A[0-9A-Fa-f]{64}\z') { throw 'Missing or invalid passive host identity evidence' }
}

function Format-IsolatedConnectionException($Evidence, [string[]] $ExtraFields) {
    if ($Evidence -isnot [pscustomobject]) { return }
    $fields = @('exceptionType', 'frame', 'line') + $ExtraFields
    $properties = @($Evidence.PSObject.Properties.Name)
    if ($properties.Count -ne $fields.Count -or @($properties | Where-Object { $_ -cnotin $fields }).Count) { return }
    $types = @('unknown', 'SecurityException', 'AccessControlException', 'IOException', 'SocketException',
        'ConnectException', 'SocketTimeoutException', 'UnknownHostException', 'BindException', 'NoRouteToHostException',
        'IllegalStateException', 'IllegalArgumentException', 'NullPointerException', 'UnsupportedOperationException',
        'InterruptedException', 'ExecutionException', 'CompletionException', 'TimeoutException', 'HeadlessException',
        'ExceptionInInitializerError', 'NoClassDefFoundError', 'LinkageError', 'AssertionError', 'RuntimeException')
    $frames = @('unknown', 'IsolatedNetworkGuard.requireMode', 'IsolatedNetworkGuard.allowClientConnection',
        'IsolatedNetworkGuard.closeClientAccess', 'IsolatedNetworkGuard.checkConnect', 'IsolatedNetworkGuard.checkPermission',
        'IsolatedNetworkGuard.checkListen', 'IsolatedNetworkGuard.checkAccept', 'NativeConnectedFixtureClient.start',
        'NativeConnectedFixtureClient.close', 'NativeConnectedFixtureClient$Guard.open', 'NativeConnectedFixtureClient$Guard.reject',
        'NativeConnectedFixtureClient$Guard.sendMessage', 'NativeConnectedFixtureClient$Guard.finishClose', 'SocketConnection.open',
        'SocketConnection.initialize', 'SocketConnection.isAlive', 'SocketConnection.onClose', 'Socket.connect', 'Socket.<init>',
        'Socket.getInputStream', 'Socket.getOutputStream', 'InetAddress.getByName', 'InetAddress.getAllByName', 'InetAddress.getLocalHost',
        'InetSocketAddress.<init>', 'NioSocketImpl.connect', 'MapToolClient.start', 'MapToolClient.close', 'MapToolConnection.start',
        'MapToolConnection.close', 'ClientHandshake.startHandshake', 'ClientHandshake.startHandshakeInternal', 'ClientHandshake.sendMessage',
        'PublicPrivateKeyStore.getKeys', 'NativeLibraryAssets.close', 'NativeLibraryAssets.awaitVerificationCleanup', 'NativeGameData.clear',
        'IsolatedPf2eClient.run', 'IsolatedPf2eClient.require')
    if ($Evidence.exceptionType -isnot [string] -or $Evidence.exceptionType -cnotin $types -or
        $Evidence.frame -isnot [string] -or $Evidence.frame -cnotin $frames -or
        ($Evidence.line -isnot [int] -and $Evidence.line -isnot [long]) -or
        $Evidence.line -lt 0 -or $Evidence.line -gt [int]::MaxValue -or
        ($Evidence.frame -ceq 'unknown' -and $Evidence.line -ne 0)) { return }
    "$($Evidence.exceptionType) at $($Evidence.frame):$($Evidence.line)"
}

function Format-IsolatedConnectionFailure($Failure) {
    $details = @()
    foreach ($field in @('connectionFailure', 'cleanupFailure')) {
        if ($Failure.PSObject.Properties.Name -cnotcontains $field) { continue }
        $evidence = $Failure.$field
        if ($evidence -isnot [pscustomobject]) { return }
        $subphases = @('guard-arm', 'socket-open', 'handshake-start', 'client-start', 'guard-close', 'client-cleanup', 'runtime-cleanup')
        if ($evidence.subphase -isnot [string] -or $evidence.subphase -cnotin $subphases) { return }
        $extra = @('subphase')
        $cause = ''
        if ($evidence.PSObject.Properties.Name -ccontains 'cause') {
            $extra += 'cause'
            $causeDetail = Format-IsolatedConnectionException $evidence.cause @()
            if (!$causeDetail) { return }
            $cause = " (cause $causeDetail)"
        }
        $summary = Format-IsolatedConnectionException $evidence $extra
        if (!$summary) { return }
        $details += "${field}: $($evidence.subphase), $summary$cause."
    }
    $details
}

function Format-IsolatedOrdinaryProgress($Progress, [switch] $Pursuit) {
    $enums = @{
        nativeState = @('PREPARED', 'INITIALIZING', 'READY', 'FAILED', 'STALE')
    }
    if ($Pursuit) {
        $enums['nativePhase'] = @('prepared', 'ordinary initialization preflight', 'register', 'sheets',
            'data namespace lookup', 'data namespace', 'create data namespace', 'data initial flag', 'data flag',
            'create data flag', 'needs initialization', 'first initialization required', 'JavaScript context',
            'onFirstInit JavaScript resource', 'onFirstInit JavaScript', 'onFirstInit MTScript', 'first initialization flag',
            'onInit JavaScript resource', 'onInit JavaScript', 'onInit MTScript', 'registration event', 'complete')
    }
    $safe = Select-OrdinaryRehearsalFields $Progress $enums @('nativeFinished', 'uncertain') @{ armedWrites = 23; wireWrites = 23 }
    if ($Progress -is [pscustomobject] -and $Progress.PSObject.Properties.Name -ccontains 'effects') {
        $effects = Select-OrdinaryRehearsalFields $Progress.effects @{
            failureStage = @('none', 'begin', 'initial-data', 'initial-sources', 'before-write', 'write-order', 'accept-write',
                'write-target', 'write-value', 'source-restoration', 'after-write', 'self-call-order', 'self-call-target',
                'verification-order', 'final-data', 'campaign-preservation', 'initial-button-index', 'button-count',
                'unrelated-button', 'reused-button', 'created-button', 'button-index-counter')
        } @('begun', 'failed', 'verified') @{
            acceptedWrites = 23; completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
            createdGmButtons = 50; reusedGmButtons = 50; createdCampaignButtons = 1; reusedCampaignButtons = 1
        }
        if ($effects.Count) { $safe['effects'] = $effects }
    }
    if ($Pursuit -and $Progress -is [pscustomobject] -and $Progress.PSObject.Properties.Name -ccontains 'writeEvidence') {
        $diagnostic = Format-PursuitWriterEvidence $Progress.writeEvidence
        if ($diagnostic) { $safe['writeEvidence'] = ConvertFrom-Json -InputObject $diagnostic }
    }
    if ($safe.Count) {
        $depth = if ($Pursuit) { 7 } else { 4 }
        ConvertTo-Json -InputObject $safe -Depth $depth -Compress
    }
}

function Format-IsolatedPassiveClientFailure($Failure, [switch] $Ordinary, [switch] $Pursuit) {
    $stages = @('arguments', 'credentials', 'passive-runtime', 'native-connect', 'passive-baseline', 'archive-transfer',
        'passive-ready', 'observation', 'final-passive-comparison', 'closed')
    if ($Ordinary) { $stages += @('ordinary-grant', 'ordinary-initialization', 'ordinary-effects-verification',
        'ordinary-observation', 'final-ordinary-comparison') }
    $stage = if ($failure.stage -is [string] -and $failure.stage -cin $stages) { $failure.stage } else { 'unknown' }
    $category = if ($failure.category -is [string] -and $failure.category -cin @(
        'timeout', 'rejected', 'outbound', 'disconnect', 'disconnect-before-close', 'unexpected-close',
        'receiver-close-timeout', 'receiver-close-interrupted', 'inbound-frame', 'inbound-handshake',
        'inbound-application', 'inbound-PLAYER_CONNECTED_MSG', 'inbound-SET_CAMPAIGN_MSG',
        'inbound-UPDATE_PLAYER_STATUS_MSG', 'inbound-START_ASSET_TRANSFER_MSG',
        'inbound-UPDATE_ASSET_TRANSFER_MSG', 'inbound-PUT_ASSET_MSG')) { $failure.category } else { 'unknown' }
    $role = if ($Ordinary) { 'Ordinary runner' } else { 'Passive observer' }
    $message = "$role reported failure at $stage ($category)."
    if ($failure.status -is [string] -and $stage -ceq 'native-connect') {
        $details = @(Format-IsolatedConnectionFailure $failure)
        if ($details.Count) { $message += ' ' + ($details -join ' ') }
    }
    if ($Ordinary -and $failure.PSObject.Properties.Name -ccontains 'ordinaryProgress') {
        $progress = Format-IsolatedOrdinaryProgress $failure.ordinaryProgress -Pursuit:$Pursuit
        if ($progress) { $message += " Runner progress $progress" }
    }
    $message
}

function Assert-IsolatedPassiveClientEvents($Records, [int] $Maximum, [switch] $Ordinary, [switch] $Pursuit) {
    $expected = if ($Ordinary) { @('ready', 'applied', 'stopped') } else { @('ready', 'stopped') }
    foreach ($failure in @($Records | Where-Object status -ceq 'failed')) {
        throw (Format-IsolatedPassiveClientFailure $failure -Ordinary:$Ordinary -Pursuit:$Pursuit)
    }
    if ($Records.Count -gt $Maximum) { throw 'Unexpected premature or duplicate passive observer event' }
    for ($index = 0; $index -lt $Records.Count; $index++) {
        if ($Records[$index].status -isnot [string] -or $Records[$index].status -cne $expected[$index]) { throw 'Invalid isolated client event sequence' }
    }
}

function Assert-IsolatedPassiveCount($Value, [int] $Expected) {
    if (($Value -isnot [int] -and $Value -isnot [long]) -or $Value -ne $Expected) {
        throw 'Unexpected passive admission, roster, transfer or departure count'
    }
}

function Assert-IsolatedPassiveClientReady($HostReady, $Admitted, $ClientReady, [string] $ExpectedName = 'sixc-observer', [switch] $Ordinary) {
    Assert-IsolatedPassiveReady $HostReady
    if ($ExpectedName -cnotin @('sixc-observer', 'sixc-runner') -or
        $Admitted.name -isnot [string] -or $Admitted.name -cne $ExpectedName -or
        $Admitted.role -isnot [string] -or $Admitted.role -cne 'GM' -or
        $ClientReady.username -isnot [string] -or $ClientReady.username -cne $ExpectedName -or
        $ClientReady.role -isnot [string] -or $ClientReady.role -cne 'GM') {
        throw 'The admitted observer and native two-GM roster were not confirmed'
    }
    Assert-IsolatedPassiveCount $Admitted.rosterCount 2
    Assert-IsolatedPassiveCount $ClientReady.rosterCount 2
    foreach ($field in @('archiveVerified', 'nativeFlagFalse', 'noRegistration', 'rosterVerified')) {
        if ($ClientReady.$field -isnot [bool] -or !$ClientReady.$field) { throw 'Passive observer readiness assertion failed' }
    }
    if ($ClientReady.campaignIdSha256 -isnot [string] -or $ClientReady.archiveSha256 -isnot [string] -or
        $ClientReady.campaignIdSha256 -ine $HostReady.campaignIdSha256 -or $ClientReady.archiveSha256 -ine $HostReady.archiveSha256) {
        throw 'Observer campaign or archive identity differs from the approved host'
    }
    foreach ($field in @('wireCampaignSha256', 'wireGameDataSha256')) {
        if ($Admitted.$field -isnot [string] -or $Admitted.$field -cnotmatch '\A[0-9A-Fa-f]{64}\z' -or
            $ClientReady.$field -isnot [string] -or $ClientReady.$field -ine $Admitted.$field) {
            throw 'Observer native wire data differs from the hosted transfer'
        }
    }
    if ($HostReady.campaignSha256 -isnot [string] -or $HostReady.gameDataSha256 -isnot [string] -or
        $Admitted.wireCampaignSha256 -ine $HostReady.campaignSha256 -or
        (!$Ordinary -and $Admitted.wireGameDataSha256 -ine $HostReady.gameDataSha256)) {
        throw 'The admitted campaign transfer differs from the approved hosted baseline'
    }
}

function Assert-IsolatedPassiveClientStopped($ClientStopped, $Departed) {
    foreach ($field in @('unchanged', 'clientClosed', 'noRegistration')) {
        if ($ClientStopped.$field -isnot [bool] -or !$ClientStopped.$field) { throw 'Passive observer shutdown assertion failed' }
    }
    if ($Departed.name -cne 'sixc-observer') {
        throw 'The host did not confirm the solitary observer departure and one approved asset request'
    }
    Assert-IsolatedPassiveCount $Departed.rosterCount 1
    Assert-IsolatedPassiveCount $Departed.assetRequestCount 1
}

function Wait-IsolatedPassiveTcpClosure([int] $HostId, [int] $ClientId, [int] $Port) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $rows = @(Get-IsolatedPairTcpRows $HostId $ClientId $Port)
        try { Assert-IsolatedPairTcpState $rows $HostId $ClientId $Port 'Closed'; return }
        catch { Start-Sleep -Milliseconds 250 }
    } while ($clock.Elapsed.TotalSeconds -lt 15)
    throw 'The paired processes or isolated endpoint still have live TCP rows'
}

function Close-IsolatedPassiveChild($Stage, $Child) {
    if (!$Stage.ActiveProcess) { return }
    if ($null -eq $Child) { $Child = [pscustomobject]@{ Process = $Stage.ActiveProcess } }
    Stop-IsolatedChild $Child $false
    if (!$Child.Process.HasExited) { throw 'An owned process is still running' }
    $Stage.ActiveProcess = $null
    $Child.Process.Dispose()
}

function Invoke-IsolatedPf2ePassive($HostBuild, $ClientBuild, $HostStage, $ClientStage, [int] $Seconds) {
    $name = 'pf2eTestCampaign.cmpgn'
    $hostReport = Join-Path $HostStage.Root 'host-report.jsonl'
    $clientReport = Join-Path $ClientStage.Root 'client-report.jsonl'
    $hostChild = $null; $clientChild = $null
    $hostId = 0; $clientId = 0; $port = 0
    $gmPassword = $null
    try {
        $hostChild = Start-IsolatedJava $HostBuild $HostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @($HostStage.Copy, $hostReport, 'ca.pz2e', 'passive')
        $hostId = $hostChild.Process.Id
        $gmPassword = New-IsolatedPassword
        $hostChild.Process.StandardInput.WriteLine($gmPassword)
        $hostChild.Process.StandardInput.WriteLine((New-IsolatedPassword))
        $hostChild.Process.StandardInput.Flush()
        $ready = Wait-IsolatedReady $hostChild $hostReport $HostStage $name
        $port = $ready.Port
        $hostRecords = @(Read-IsolatedHostReport $hostReport)
        Assert-IsolatedPassiveHostEvents $hostRecords 1 $HostStage.FixtureProfile
        $hostReady = Get-IsolatedReportRecord $hostRecords 'ready'
        Assert-IsolatedPassiveReady $hostReady
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId 0 $port) $hostId 0 $port 'Unconnected'
        $hostChild.Process.StandardInput.WriteLine('ADMIT')
        $hostChild.Process.StandardInput.Flush()
        $clock = [Diagnostics.Stopwatch]::StartNew()
        do {
            $hostRecords = @(Read-IsolatedHostReport $hostReport)
            Assert-IsolatedPassiveHostEvents $hostRecords 2 $HostStage.FixtureProfile
            if ($hostChild.Process.HasExited) { throw 'The host exited before admission was armed' }
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId 0 $port) $hostId 0 $port 'Unconnected'
            if (@($hostRecords | Where-Object type -ceq 'admissionArmed').Count -eq 1) { break }
            if ($clock.Elapsed.TotalSeconds -ge 15) { throw 'Passive host admission deadline expired' }
            Start-Sleep -Milliseconds 250
        } while ($true)
        Write-Host 'Hosted baseline and exclusively owned listener verified. Passive admission armed.'

        $clientChild = Start-IsolatedJava $ClientBuild $ClientStage 'client' 'net.rptools.maptool.headless.IsolatedPf2eClient' @(
            [string]$port, $clientReport, $hostReady.campaignIdSha256.ToLowerInvariant(), $hostReady.hostName,
            $hostReady.archiveSha256.ToLowerInvariant()) -Port $port
        $clientId = $clientChild.Process.Id
        $clientChild.Process.StandardInput.WriteLine($gmPassword)
        $clientChild.Process.StandardInput.Flush()
        $gmPassword = $null
        $clock.Restart()
        do {
            $hostRecords = @(Read-IsolatedHostReport $hostReport)
            $clientRecords = @(Read-IsolatedHostReport $clientReport -RecordProperty status)
            Assert-IsolatedPassiveHostEvents $hostRecords 3 $HostStage.FixtureProfile
            Assert-IsolatedPassiveClientEvents $clientRecords 1
            if ($clientChild.Process.HasExited) {
                # The last failure record may have been flushed just after the poll read the report.
                try { $clientRecords = @(Read-IsolatedHostReport $clientReport -Complete -RecordProperty status) }
                catch { throw 'An owned process exited before passive readiness' }
                Assert-IsolatedPassiveClientEvents $clientRecords 1
                throw 'An owned process exited before passive readiness'
            }
            if ($hostChild.Process.HasExited) { throw 'An owned process exited before passive readiness' }
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port 'Connecting'
            if (@($hostRecords | Where-Object type -ceq 'clientAdmitted').Count -eq 1 -and $clientRecords.Count -eq 1) { break }
            if ($clock.Elapsed.TotalSeconds -ge 190) { throw 'Passive observer readiness deadline expired' }
            Start-Sleep -Milliseconds 250
        } while ($true)
        Assert-IsolatedPassiveClientReady $hostReady (Get-IsolatedReportRecord $hostRecords 'clientAdmitted') $clientRecords[0]
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port 'Connected'
        Write-Host 'Native campaign, game data, library archive, false initialization flag and two-GM roster verified across the owned TCP pair.'
        $clock.Restart()
        do {
            $hostRecords = @(Read-IsolatedHostReport $hostReport)
            $clientRecords = @(Read-IsolatedHostReport $clientReport -RecordProperty status)
            Assert-IsolatedPassiveHostEvents $hostRecords 3 $HostStage.FixtureProfile
            Assert-IsolatedPassiveClientEvents $clientRecords 1
            if ($hostChild.Process.HasExited -or $clientChild.Process.HasExited) { throw 'An owned process exited during passive observation' }
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port 'Connected'
            Start-Sleep -Milliseconds 250
        } while ($clock.Elapsed.TotalSeconds -lt $Seconds)

        $clientChild.Process.StandardInput.WriteLine('STOP')
        $clientChild.Process.StandardInput.Close()
        $clock.Restart()
        do {
            $hostRecords = @(Read-IsolatedHostReport $hostReport)
            $clientRecords = @(Read-IsolatedHostReport $clientReport -RecordProperty status)
            Assert-IsolatedPassiveHostEvents $hostRecords 4 $HostStage.FixtureProfile
            Assert-IsolatedPassiveClientEvents $clientRecords 2
            if ($hostChild.Process.HasExited) { throw 'The host exited during observer departure' }
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port 'Departing'
            if ($clientChild.Process.HasExited -and @($hostRecords | Where-Object type -ceq 'clientDeparted').Count -eq 1) { break }
            if ($clientChild.Process.HasExited -and $clientChild.Process.ExitCode -ne 0) { throw 'Passive observer shutdown failed' }
            if ($clock.Elapsed.TotalSeconds -ge 30) { throw 'Passive observer departure deadline expired' }
            Start-Sleep -Milliseconds 250
        } while ($true)
        $clientRecords = @(Read-IsolatedHostReport $clientReport -Complete -RecordProperty status)
        Assert-IsolatedPassiveClientEvents $clientRecords 2
        if ($clientChild.Process.ExitCode -ne 0 -or $clientRecords.Count -ne 2) { throw 'Passive observer shutdown was not confirmed' }
        Assert-IsolatedPassiveClientStopped $clientRecords[1] (Get-IsolatedReportRecord $hostRecords 'clientDeparted')
        $clock.Restart()
        do {
            $rows = @(Get-IsolatedPairTcpRows $hostId $clientId $port)
            Assert-IsolatedPairTcpState $rows $hostId $clientId $port 'Departing'
            try { Assert-IsolatedPairTcpState $rows $hostId $clientId $port 'Departed'; break }
            catch {
                if ($clock.Elapsed.TotalSeconds -ge 15) { throw 'The departed observer still has a live TCP socket' }
                Start-Sleep -Milliseconds 250
            }
            Assert-IsolatedPassiveHostEvents @(Read-IsolatedHostReport $hostReport) 4 $HostStage.FixtureProfile
            if ($hostChild.Process.HasExited) { throw 'The host exited before verified observer TCP closure' }
        } while ($true)
        Write-Host 'Observer exited, its connection closed and host roster returned to one GM.'

        $hostChild.Process.StandardInput.WriteLine('stop')
        $hostChild.Process.StandardInput.Close()
        $clock.Restart()
        while (!$hostChild.Process.WaitForExit(250)) {
            Assert-IsolatedPassiveHostEvents @(Read-IsolatedHostReport $hostReport) 6 $HostStage.FixtureProfile
            if ($clock.Elapsed.TotalSeconds -ge 45) { throw 'Passive host shutdown deadline expired' }
        }
        $hostRecords = @(Read-IsolatedHostReport $hostReport -Complete)
        Assert-IsolatedPassiveHostEvents $hostRecords 6 $HostStage.FixtureProfile
        if ($hostChild.Process.ExitCode -ne 0) { throw 'Passive host shutdown failed' }
        Assert-IsolatedCompletionEvidence $hostRecords $HostStage $name $ready.Baseline
        $shutdown = Get-IsolatedReportRecord $hostRecords 'shutdown'
        Assert-IsolatedPassiveCount $shutdown.admissionCount 1
        Assert-IsolatedPassiveCount $shutdown.assetRequestCount 1
        Assert-IsolatedPassiveCount $shutdown.departureCount 1
        Write-Host 'Final hosted campaign and game data, macro inventory and callback counts match the approved baseline.'
    } finally {
        $gmPassword = $null
        if (!$hostId -and $HostStage.ActiveProcess) { $hostId = $HostStage.ActiveProcess.Id }
        if (!$clientId -and $ClientStage.ActiveProcess) { $clientId = $ClientStage.ActiveProcess.Id }
        if (!$port) {
            try {
                $reportedReady = @(Read-IsolatedHostReport $hostReport | Where-Object type -ceq 'ready')
                $reportedPort = 0
                if ($reportedReady.Count -eq 1 -and [int]::TryParse([string]$reportedReady[0].port, [ref]$reportedPort) -and
                    $reportedPort -ge 1 -and $reportedPort -le 65535) { $port = $reportedPort }
            } catch { } # A malformed report still requires cleanup and verification by owned PID.
        }
        try { Close-IsolatedPassiveChild $ClientStage $clientChild }
        finally { Close-IsolatedPassiveChild $HostStage $hostChild }
        # Even when startup failed before a valid ready record, check owned PIDs.
        if ($hostId -gt 0 -or $clientId -gt 0) {
            Wait-IsolatedPassiveTcpClosure $hostId $clientId $port
            Write-Host 'Both owned Java processes have exited and their live TCP endpoints have closed.'
        }
    }
}

if ($MyInvocation.InvocationName -eq '.') { return }
if (@($passiveBuildPaths.Values | Where-Object { ![string]::IsNullOrWhiteSpace($_) }).Count -ne 3) {
    throw 'All three native build paths are required'
}
$builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
$hostBuild = & $builder @passiveBuildPaths
$clientBuild = & $builder @passiveBuildPaths -Rehearsal
$fixtureDirectory = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$hostStage = New-IsolatedCampaignStage $fixtureDirectory 'pf2eTestCampaign.cmpgn' ([IO.Path]::GetTempPath())
$clientStage = $null
try {
    $clientStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    Invoke-IsolatedPreflight $hostBuild $hostStage
    Invoke-IsolatedPf2ePassive $hostBuild $clientBuild $hostStage $clientStage $ObservationSeconds
} finally {
    try {
        Assert-IsolatedCampaignUnchanged $hostStage
        Write-Host 'Source and disposable PF2E campaign hashes verified.'
    } finally {
        try {
            if ($clientStage) {
                if ($clientStage.ActiveProcess -and !$clientStage.ActiveProcess.HasExited) { throw 'Observer still running. Its stage has been retained.' }
                Remove-IsolatedCampaignStage $clientStage.Root $clientStage.Parent
            }
        } finally {
            if ($hostStage.ActiveProcess -and !$hostStage.ActiveProcess.HasExited) { throw 'Host still running. Its stage has been retained.' }
            Remove-IsolatedCampaignStage $hostStage.Root $hostStage.Parent
        }
        Write-Host 'Isolated host and observer run files removed.'
    }
}
Write-Host 'Passive PF2E paired validation completed.'
