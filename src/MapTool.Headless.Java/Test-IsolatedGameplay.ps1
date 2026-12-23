# SPDX-License-Identifier: AGPL-3.0-or-later
# Test builds only. Each profile gets a fresh in-memory host, writer and late observer.
param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [switch] $HostValidation,
    [ValidateSet('Both', 'Gameplay', 'Datastore', 'Callback', 'Ordinary')] [string] $Trial = 'Both'
)
$ErrorActionPreference = 'Stop'
$gameplayPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
$gameplayHosting = $HostValidation
. (Join-Path $PSScriptRoot 'Test-IsolatedEncounter.ps1')

function Assert-GameplayFlag($Value, [bool] $Expected, [string] $Field) {
    if ($Value -isnot [bool] -or $Value -ne $Expected) { throw "Unexpected evidence for $Field" }
}

function Assert-GameplayHostFrames($Record, [int] $Step, [switch] $Datastore) {
    if ($Step -lt 1 -or $Step -gt 4 -or ($Datastore -and $Step -ne 1)) { throw 'Invalid host verification step' }
    $frames = if ($Datastore) { 1 } else { $Step + 1 }
    $moves = if ($Datastore) { 0 } else { [Math]::Min(4, $frames) }
    foreach ($name in @('wireWrites', 'desktopWrites', 'verifiedWrites')) {
        Assert-MutationCount $Record.$name $frames $name
    }
    Assert-MutationCount $Record.dataCount ([int]$Datastore.IsPresent) 'datastore updates'
    Assert-MutationCount $Record.importCount ([int]$Datastore.IsPresent) 'native datastore imports'
    Assert-MutationCount $Record.moveCount $moves 'token publications'
    Assert-MutationCount $Record.nextCount ([int]($Step -eq 4)) 'initiative publications'
    if ($Record.type -ceq 'clientDeparted') { Assert-GameplayFlag $Record.writesComplete $true 'complete writes at departure' }
}

function Assert-DatastoreDigest($Record, [bool] $Changed) {
    Assert-GameplayFlag $Record.dataChanged $Changed 'datastore transition'
    if ($Record.dataSha256 -isnot [string] -or $Record.dataSha256 -cnotmatch '\A[0-9a-f]{64}\z') {
        throw 'Missing exact datastore evidence'
    }
}

function Assert-DatastoreClient($Server, $Record, [bool] $Observer, [bool] $Changed,
        [bool] $CallbackWriter = $false, [bool] $Ordinary = $false) {
    if (($Observer -or $Ordinary) -and $CallbackWriter) { throw 'Invalid callback writer profile' }
    $name = if ($Observer) { 'mvp2e-observer' } else { 'mvp2e-writer' }
    if ($Record.username -cne $name -or $Record.role -cne 'GM' -or $Record.campaignId -cne 'A0000000000000000000000000000001') {
        throw 'Unexpected synthetic datastore identity'
    }
    Assert-MutationDigestMatch $Server $Record
    Assert-DatastoreDigest $Server $Changed
    Assert-DatastoreDigest $Record $Changed
    if ($Server.dataSha256 -cne $Record.dataSha256) { throw 'Synthetic datastore digests differ' }
    Assert-MutationReadCount $Record 1 1
    foreach ($key in @('wireDataVerified', 'nativeDataVerified', 'readVerified')) {
        Assert-GameplayFlag $Record.$key $true $key
    }
    $wrote = !$Observer -and $Changed
    Assert-GameplayFlag $Record.callbackWriter $CallbackWriter 'callback writer role'
    Assert-GameplayFlag $Record.callbackApplied ($CallbackWriter -and $wrote) 'callback application'
    if ($Ordinary) {
        Assert-GameplayFlag $Record.ordinaryWriter (!$Observer) 'ordinary writer role'
        Assert-GameplayFlag $Record.ordinaryObserver $Observer 'ordinary observer role'
        Assert-GameplayFlag $Record.ordinaryArchivePrepared (!$Observer) 'exact library preparation'
        Assert-GameplayFlag $Record.ordinaryPreflightExecutionReady $false 'execution disabled at registration'
        Assert-GameplayFlag $Record.ordinaryExecutionReady $false 'general execution disabled'
        foreach ($flag in @('ordinaryRegistered','ordinaryNativeFinished','ordinaryWriteCompleted')) {
            Assert-GameplayFlag $Record.$flag $wrote $flag
        }
    } elseif ($Record.PSObject.Properties.Name -like 'ordinary*') {
        throw 'Unexpected registration in a non-initializing trial'
    }
    Assert-MutationCount $Record.dataWrites ([int]$wrote) 'native delegate returns'
    $progress = $Record.writeEvidence
    foreach ($key in @('armed', 'notification', 'encoded', 'exactNotification', 'exactBaseline', 'typedEquivalent',
            'delegateEntered', 'delegateReturned', 'commandReturned', 'completed')) {
        Assert-GameplayFlag $progress.$key $wrote $key
    }
    Assert-GameplayFlag $progress.scriptReturned ($wrote -and !$CallbackWriter) 'script return'
    Assert-GameplayFlag $progress.callbackTransferReturned ($wrote -and $CallbackWriter) 'callback transfer return'
    foreach ($key in @('uncertain', 'localUncertain')) { Assert-GameplayFlag $progress.$key $false $key }
    if ($progress.failureStage -cne 'none' -or $progress.cleanupStage -cne 'none') { throw 'Datastore lifecycle failure' }
    if ($Record.type -ceq 'stopped') { Assert-GameplayFlag $Record.clientClosed $true 'native client closure' }
}

function Get-SyntheticCallbackFrame([string] $Output) {
    # Pinned Message.update_data_msg (69), UpdateDataMsg and GameDataValueDto fields.
    # Independently constrain the entire serialized synthetic fixture, including its exact JSON.
    $expected = 'qgQ6CgZhZGRvbjoSEWZpeHR1cmUuZGF0YXN0b3JlGh0KBXZhbHVlEhR7ImFscGhhIjozLCJiZXRhIjoyfQ=='
    $match = [regex]::Match($Output, '\ASYNTHETIC_CALLBACK_FRAME ([A-Za-z0-9+/]{82}==)\r?\n\z')
    if (!$match.Success -or $match.Groups[1].Value -cne $expected) {
        throw 'Unexpected synthetic callback export'
    }
    # Return only the bytes actually emitted by the producer, via their canonical Base64.
    return $match.Groups[1].Value
}

function Invoke-SyntheticCallbackExport($ClientBuild, [string] $TemporaryDirectory) {
    $stage = New-IsolatedEmptyStage $TemporaryDirectory
    $child = $null; $childId = 0; $frame = $null
    try {
        $child = Start-IsolatedJava $ClientBuild $stage 'rehearsal' 'net.rptools.maptool.headless.IsolatedDatastoreCallbackTests' @('export')
        $childId = $child.Process.Id
        $child.Process.StandardInput.Close()
        if (!$child.Process.WaitForExit(90000)) { throw 'Synthetic callback export timed out' }
        if ($child.Process.ExitCode -ne 0) { throw 'Synthetic callback producer failed' }
        $frame = Get-SyntheticCallbackFrame ($child.Output.GetAwaiter().GetResult())
        # Do not echo producer output or diagnostics. Only the fixed synthetic frame crosses the boundary.
    } finally {
        try {
            if (!$childId -and $stage.ActiveProcess) { $childId = $stage.ActiveProcess.Id }
            Close-IsolatedPassiveChild $stage $child
            if ($childId) { Wait-IsolatedPassiveTcpClosure 0 $childId 0 }
        } finally { Remove-MutationStage $stage }
    }
    Write-Host 'PASS socket-free callback producer exited with no TCP sockets and its isolated files removed.'
    return $frame
}

function Format-DatastoreFailure($Record, [string] $Phase) {
    $details = @(Format-MutationFailure $Record 'client' $Phase)
    $known = @('credentials', 'native-runtime', 'connection', 'initial-model', 'initial-read', 'await-run', 'script',
        'authoritative-zone-read', 'watchdog-timeout', 'session-failure', 'closure-verification', 'command-rejected',
        'native-command-error', 'closed', 'arm',
        'notification-completion', 'local-verification', 'await-stop', 'final-local-comparison', 'client-cleanup',
        'notification-order', 'notification-target', 'frame-order', 'frame-notification', 'frame-baseline',
        'delegate-entry', 'delegate-error', 'delegate-return', 'command-return-order', 'command-skipped',
        'notification-timeout', 'script-error', 'script-return', 'callback-transfer-input', 'callback-transfer',
        'callback-transfer-error', 'callback-transfer-return', 'completion', 'outbound', 'inbound', 'timeout',
        'receiver-close', 'receiver-close-timeout', 'unexpected-close', 'disconnect-before-close',
        'runtime-cleanup', 'client-close', 'asset-cleanup', 'none')
    $evidence = $Record.writeEvidence
    if ($Record.stage -is [string] -and $Record.stage -cin $known) { $details += "clientStage=$($Record.stage)" }
    foreach ($field in @('failureStage', 'cleanupStage')) {
        if ($evidence.$field -is [string] -and $evidence.$field -cin $known) { $details += "$field=$($evidence.$field)" }
    }
    foreach ($field in @('armed', 'notification', 'encoded', 'exactNotification', 'exactBaseline', 'typedEquivalent',
            'delegateEntered', 'delegateReturned', 'commandReturned', 'scriptReturned', 'callbackTransferReturned', 'completed', 'uncertain', 'localUncertain')) {
        if ($evidence.$field -is [bool]) { $details += "$field=$($evidence.$field)" }
    }
    foreach ($field in @('callbackWriter', 'callbackApplied')) {
        if ($Record.$field -is [bool]) { $details += "$field=$($Record.$field)" }
    }
    $details -join '. '
}

function Write-DatastoreDiagnostics([string] $HostReport, [string] $WriterReport, [string] $ObserverReport) {
    $reports = [ordered]@{ host = $HostReport; writer = $WriterReport; observer = $ObserverReport }
    foreach ($source in $reports.Keys) {
        try {
            $records = @(Read-IsolatedHostReport $reports[$source])
            if (!$records.Count) { continue }
            $last = $records[-1]
            if ($source -ceq 'host') {
                $release = $records | Where-Object type -ceq 'clientDeparted' | Select-Object -Last 1
                if ($release) { Write-Host (Format-MutationFailure $release 'host' 'departure reconciliation') }
                Write-Host (Format-MutationFailure $last 'host' 'final reconciliation')
            } else {
                Write-Host "$source evidence"
                Write-Host (Format-DatastoreFailure $last 'final reconciliation')
            }
        } catch { Write-Host "No safe final diagnostic for $source." }
    }
}

function Test-GameplaySupervisor {
    $step = [pscustomobject]@{ type = 'verified'; step = 1; approvals = 1; disposition = 'veto_held'; elapsedMs = 1
        username = 'mvp2e-writer'; zoneSha256 = 'a' * 64; getZoneCount = 3; movementWrites = 2; initiativeWrites = 0
        wireWrites = 2; desktopWrites = 2; verifiedWrites = 2; dataCount = 0; importCount = 0; moveCount = 2; nextCount = 0
        writesComplete = $false }
    Assert-EncounterClient $step 1 $false $true
    Assert-EncounterDriverStep $step 1 $true
    Assert-GameplayHostFrames $step 1
    Assert-MutationTestReject { Assert-EncounterClient $step 1 $false $false }
    $step.disposition = 'verified'
    Assert-MutationTestReject { Assert-EncounterDriverStep $step 1 $true }
    $step.desktopWrites = 1
    Assert-MutationTestReject { Assert-GameplayHostFrames $step 1 }
    $step.type = 'clientDeparted'; $step.writesComplete = $false
    $step.wireWrites = 1; $step.verifiedWrites = 1; $step.moveCount = 0; $step.dataCount = 1; $step.importCount = 1
    Assert-MutationTestReject { Assert-GameplayHostFrames $step 1 -Datastore }
    $step.writesComplete = $true
    Assert-GameplayHostFrames $step 1 -Datastore
    $step.importCount = 0
    Assert-MutationTestReject { Assert-GameplayHostFrames $step 1 -Datastore }
    $server = [pscustomobject]@{ dataChanged = $true; dataSha256 = 'b' * 64; zoneSha256 = 'a' * 64 }
    $observer = [pscustomobject]@{
        type = 'ready'; username = 'mvp2e-observer'; role = 'GM'; campaignId = 'A0000000000000000000000000000001'
        dataChanged = $true; dataSha256 = 'b' * 64; zoneSha256 = 'a' * 64; getZoneCount = 1; dataWrites = 0
        wireDataVerified = $true; nativeDataVerified = $true; readVerified = $true
        callbackWriter = $false; callbackApplied = $false
        writeEvidence = @{ armed = $false; notification = $false; encoded = $false; exactNotification = $false
            exactBaseline = $false; typedEquivalent = $false; delegateEntered = $false; delegateReturned = $false
            commandReturned = $false; scriptReturned = $false; callbackTransferReturned = $false; completed = $false; failureStage = 'none'; cleanupStage = 'none'
            uncertain = $false; localUncertain = $false }
    }
    Assert-DatastoreClient $server $observer $true $true
    $observer.callbackWriter = $true
    Assert-MutationTestReject { Assert-DatastoreClient $server $observer $true $true }
    $observer.callbackWriter = $false
    $observer.callbackApplied = 'false'
    Assert-MutationTestReject { Assert-DatastoreClient $server $observer $true $true }
    $observer.callbackApplied = $false
    $observer.writeEvidence.callbackTransferReturned = $true
    Assert-MutationTestReject { Assert-DatastoreClient $server $observer $true $true }
    $observer.writeEvidence.callbackTransferReturned = $false
    $observer.dataSha256 = 'c' * 64
    Assert-MutationTestReject { Assert-DatastoreClient $server $observer $true $true }
    $observer.dataSha256 = $server.dataSha256
    $observer.writeEvidence.delegateEntered = $true
    Assert-MutationTestReject { Assert-DatastoreClient $server $observer $true $true }
    $observer.writeEvidence.delegateEntered = $false
    $observer.nativeDataVerified = $false
    Assert-MutationTestReject { Assert-DatastoreClient $server $observer $true $true }
    $writer = $observer.PSObject.Copy()
    $writer.writeEvidence = $observer.writeEvidence.Clone()
    $writer.username = 'mvp2e-writer'; $writer.type = 'applied'; $writer.dataWrites = 1; $writer.nativeDataVerified = $true
    $writer.callbackWriter = $true; $writer.callbackApplied = $true
    foreach ($key in @('armed', 'notification', 'encoded', 'exactNotification', 'exactBaseline', 'typedEquivalent',
            'delegateEntered', 'delegateReturned', 'commandReturned', 'completed', 'callbackTransferReturned')) {
        $writer.writeEvidence.$key = $true
    }
    Assert-DatastoreClient $server $writer $false $true $true
    $writer.callbackApplied = $false
    Assert-MutationTestReject { Assert-DatastoreClient $server $writer $false $true $true }
    $writer.callbackApplied = $true
    $writer.writeEvidence.scriptReturned = $true
    Assert-MutationTestReject { Assert-DatastoreClient $server $writer $false $true $true }
    $writer.writeEvidence.scriptReturned = $false
    $writer.writeEvidence.callbackTransferReturned = $null
    Assert-MutationTestReject { Assert-DatastoreClient $server $writer $false $true $true }
    $writer.callbackWriter = $false; $writer.callbackApplied = $false
    $writer.writeEvidence.callbackTransferReturned = $false; $writer.writeEvidence.scriptReturned = $true
    Assert-DatastoreClient $server $writer $false $true
    Assert-MutationTestReject { Assert-DatastoreClient $server $writer $false $true -Ordinary $true }
    $ordinary = $writer.PSObject.Copy()
    $ordinary | Add-Member -NotePropertyMembers @{
        ordinaryWriter = $true; ordinaryObserver = $false; ordinaryArchivePrepared = $true
        ordinaryRegistered = $true; ordinaryNativeFinished = $true; ordinaryWriteCompleted = $true
        ordinaryPreflightExecutionReady = $false; ordinaryExecutionReady = $false
    }
    Assert-DatastoreClient $server $ordinary $false $true -Ordinary $true
    Assert-MutationTestReject { Assert-DatastoreClient $server $ordinary $false $true }
    foreach ($flag in @('ordinaryWriter','ordinaryObserver','ordinaryArchivePrepared','ordinaryRegistered',
            'ordinaryNativeFinished','ordinaryWriteCompleted','ordinaryPreflightExecutionReady','ordinaryExecutionReady')) {
        $ordinary.$flag = !$ordinary.$flag
        Assert-MutationTestReject { Assert-DatastoreClient $server $ordinary $false $true -Ordinary $true }
        $ordinary.$flag = !$ordinary.$flag
    }
    $writer.writeEvidence.scriptReturned = $false
    Assert-MutationTestReject { Assert-DatastoreClient $server $writer $false $true }
    $line = "SYNTHETIC_CALLBACK_FRAME qgQ6CgZhZGRvbjoSEWZpeHR1cmUuZGF0YXN0b3JlGh0KBXZhbHVlEhR7ImFscGhhIjozLCJiZXRhIjoyfQ==`n"
    $null = Get-SyntheticCallbackFrame $line
    $null = Get-SyntheticCallbackFrame ($line.Replace("`n", "`r`n"))
    Assert-MutationTestReject { Get-SyntheticCallbackFrame ($line + $line) }
    Assert-MutationTestReject { Get-SyntheticCallbackFrame ($line.TrimEnd()) }
    Assert-MutationTestReject { Get-SyntheticCallbackFrame ($line.Replace('qgQ6', 'qgQ7')) }
    Assert-MutationTestReject { Get-SyntheticCallbackFrame ($line.Replace('fQ==', 'fR==')) }
    Assert-MutationTestReject { Get-SyntheticCallbackFrame ('unexpected' + $line) }
    $failure = [pscustomobject]@{ writeEvidence = @{ failureStage = 'frame-baseline'; cleanupStage = 'private'; uncertain = $true } }
    $diagnostic = Format-DatastoreFailure $failure 'fixture'
    if ($diagnostic.Contains('private') -or !$diagnostic.Contains('frame-baseline') -or !$diagnostic.Contains('uncertain=True')) {
        throw 'Datastore diagnostic redaction or failure attribution failed'
    }
    Write-Host 'PASS gameplay supervisor checks for held veto, missing effects, imports, incomplete writes, callback handoff and redacted failure evidence.'
}

function Invoke-IsolatedDatastoreHost($HostBuild, $ClientBuild, $HostStage, $WriterStage, $ObserverStage,
        [switch] $Callback, [switch] $Ordinary) {
    if ($Ordinary -and $Callback) { throw 'Conflicting synthetic initialization modes' }
    $hostReport = Join-Path $HostStage.Root 'host.jsonl'
    $writerReport = Join-Path $WriterStage.Root 'writer.jsonl'
    $observerReport = Join-Path $ObserverStage.Root 'observer.jsonl'
    $clientClass = 'net.rptools.maptool.headless.IsolatedDatastoreClient'
    $hostChild = $null; $writerChild = $null; $observerChild = $null
    $hostId = 0; $writerId = 0; $observerId = 0; $port = 0
    $complete = $false
    try {
        $callbackFrame = $null
        if ($Callback) { $callbackFrame = Invoke-SyntheticCallbackExport $ClientBuild $WriterStage.Parent }
        $hostRole = if ($Ordinary) { 'ordinary' } else { 'datastore' }
        $hostChild = Start-IsolatedJava $HostBuild $HostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @($hostReport, $hostRole)
        $hostId = $hostChild.Process.Id
        $secret = New-IsolatedPassword
        Send-MutationControl $hostChild $secret
        Send-MutationControl $hostChild (New-IsolatedPassword)
        $phase = Wait-MutationPhase $hostChild $hostReport 1 $null '' 0 $false 0 0 '' 120 'datastore readiness' -Datastore
        $ready = $phase.Host[0]
        if (($ready.port -isnot [int] -and $ready.port -isnot [long]) -or $ready.port -lt 1 -or $ready.port -gt 65535 -or
            $ready.address -cne '127.0.0.1' -or $ready.hostName -cne 'mvp2e-host') { throw 'Unexpected datastore listener' }
        $port = [int]$ready.port
        Assert-MutationDigest $ready
        Assert-DatastoreDigest $ready $false
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId 0 $port) $hostId 0 $port 'Unconnected'

        Send-MutationControl $hostChild 'ADMIT_WRITER'
        $phase = Wait-MutationPhase $hostChild $hostReport 2 $null '' 0 $false $port 0 'Unconnected' 15 'writer arm' -Datastore
        if ($phase.Host[1].name -cne 'mvp2e-writer') { throw 'Unexpected datastore writer admission' }
        $writerRole = if ($Callback) { 'callback-writer' } elseif ($Ordinary) { 'ordinary-writer' } else { 'writer' }
        $writerChild = Start-IsolatedJava $ClientBuild $WriterStage 'client' $clientClass @($writerReport, $writerRole) $port
        $writerId = $writerChild.Process.Id
        Send-MutationControl $writerChild $secret
        $phase = Wait-MutationPhase $hostChild $hostReport 3 $writerChild $writerReport 1 $false $port 0 'Connecting' 120 'writer readiness' -Datastore
        Assert-MutationRoster $phase.Host[2] 'mvp2e-writer' 2
        Assert-DatastoreClient $ready $phase.Client[0] $false $false $Callback.IsPresent $Ordinary.IsPresent
        $rows = @(Get-IsolatedPairTcpRows $hostId $writerId $port)
        Assert-IsolatedPairTcpState $rows $hostId $writerId $port 'Connected'
        $retired = ($rows | Where-Object ProcessId -eq $writerId).LocalPort
        Write-Host 'PASS synthetic datastore baseline, native import and two-GM loopback ownership.'

        Send-MutationControl $hostChild 'DATA'
        $phase = Wait-MutationPhase $hostChild $hostReport 4 $writerChild $writerReport 1 $false $port 0 'Connected' 15 'data arm' -Datastore
        Assert-EncounterStep $phase.Host[3] 1
        if ($phase.Host[3].name -cne 'mvp2e-writer') { throw 'Unexpected armed datastore writer' }
        $clock = [Diagnostics.Stopwatch]::StartNew()
        if ($Callback) {
            try { Send-MutationControl $writerChild ('RUN ' + $callbackFrame) }
            catch { throw 'Synthetic callback handoff failed' }
            finally { $callbackFrame = $null }
        } else { Send-MutationControl $writerChild 'RUN' }
        $phase = Wait-MutationPhase $hostChild $hostReport 5 $writerChild $writerReport 2 $false $port 0 'Connected' 50 'data verification' -Datastore
        $changed = $phase.Host[4]
        Assert-EncounterStep $changed 1
        Assert-GameplayHostFrames $changed 1 -Datastore
        Assert-MutationDigestMatch $ready $changed
        Assert-DatastoreClient $changed $phase.Client[1] $false $true $Callback.IsPresent $Ordinary.IsPresent
        if ($ready.dataSha256 -ceq $changed.dataSha256) { throw 'Synthetic datastore change missing' }
        Write-Host "PASS exact notification and frame, native queue return, host receipt and import in $($clock.ElapsedMilliseconds) ms."
        if ($Callback) { Write-Host 'PASS callback-produced frame applied by the separately started isolated writer.' }
        if ($Ordinary) { Write-Host 'PASS ordinary initialization and one native datastore write in the same connected synthetic client.' }

        Send-MutationControl $writerChild 'STOP' -Close
        $phase = Wait-MutationPhase $hostChild $hostReport 6 $writerChild $writerReport 3 $false $port 0 'Departing' 30 'writer departure' -Datastore -ClientExit
        Assert-MutationRoster $phase.Host[5] 'mvp2e-writer' 1
        Assert-MutationReadCount $phase.Host[5] 1 1
        Assert-GameplayHostFrames $phase.Host[5] 1 -Datastore
        Assert-DatastoreClient $changed $phase.Client[2] $false $true $Callback.IsPresent $Ordinary.IsPresent
        Wait-MutationDeparture $hostChild $writerChild $port 0

        Send-MutationControl $hostChild 'ADMIT_OBSERVER'
        $phase = Wait-MutationPhase $hostChild $hostReport 7 $null '' 0 $true $port $retired 'Unconnected' 15 'observer arm' -Datastore
        if ($phase.Host[6].name -cne 'mvp2e-observer') { throw 'Unexpected datastore observer admission' }
        $observerRole = if ($Ordinary) { 'ordinary-observer' } else { 'observer' }
        $observerChild = Start-IsolatedJava $ClientBuild $ObserverStage 'client' $clientClass @($observerReport, $observerRole) $port
        $observerId = $observerChild.Process.Id
        Send-MutationControl $observerChild $secret
        $secret = $null
        $phase = Wait-MutationPhase $hostChild $hostReport 8 $observerChild $observerReport 1 $true $port $retired 'Connecting' 120 'observer readiness' -Datastore
        Assert-MutationRoster $phase.Host[7] 'mvp2e-observer' 2
        Assert-DatastoreClient $changed $phase.Client[0] $true $true -Ordinary $Ordinary.IsPresent
        Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $observerId $port) $hostId $observerId $port 'Connected' $retired
        Send-MutationControl $observerChild 'STOP' -Close
        $phase = Wait-MutationPhase $hostChild $hostReport 9 $observerChild $observerReport 2 $true $port $retired 'Departing' 30 'observer departure' -Datastore -ClientExit
        Assert-MutationRoster $phase.Host[8] 'mvp2e-observer' 1
        Assert-MutationReadCount $phase.Host[8] 1 1
        Assert-GameplayHostFrames $phase.Host[8] 1 -Datastore
        Assert-DatastoreClient $changed $phase.Client[1] $true $true -Ordinary $Ordinary.IsPresent
        Wait-MutationDeparture $hostChild $observerChild $port $retired
        Write-Host 'PASS fresh observer received and imported the changed value with no writes and no campaign changes.'

        Send-MutationControl $hostChild 'stop' -Close
        $phase = Wait-MutationPhase $hostChild $hostReport 10 $null '' 0 $true $port $retired '' 45 'shutdown' -Datastore -HostExit
        $shutdown = $phase.Host[9]
        Assert-GameplayHostFrames $shutdown 1 -Datastore
        Assert-MutationCount $shutdown.admissionCount 2 'host admissions'
        Assert-MutationCount $shutdown.departureCount 2 'host departures'
        Assert-MutationDigestMatch $ready $shutdown
        Assert-DatastoreDigest $shutdown $true
        if ($shutdown.dataSha256 -cne $changed.dataSha256) { throw 'Datastore changed at shutdown' }
        $complete = $true
    } finally {
        $secret = $null
        $callbackFrame = $null
        if (!$hostId -and $HostStage.ActiveProcess) { $hostId = $HostStage.ActiveProcess.Id }
        if (!$writerId -and $WriterStage.ActiveProcess) { $writerId = $WriterStage.ActiveProcess.Id }
        if (!$observerId -and $ObserverStage.ActiveProcess) { $observerId = $ObserverStage.ActiveProcess.Id }
        # A failure can close the socket before the client finishes writing its primary
        # and cleanup stages. End the control stream without issuing any further grants.
        if (!$complete) {
            foreach ($child in @($observerChild, $writerChild)) {
                if ($child -and !$child.Process.HasExited) {
                    try { $child.Process.StandardInput.Close() } catch { }
                    try { $null = $child.Process.WaitForExit(15000) } catch { }
                }
            }
        }
        try { Close-IsolatedPassiveChild $ObserverStage $observerChild }
        finally {
            try { Close-IsolatedPassiveChild $WriterStage $writerChild }
            finally {
                try { Close-IsolatedPassiveChild $HostStage $hostChild }
                finally { if (!$complete) { Write-DatastoreDiagnostics $hostReport $writerReport $observerReport } }
            }
        }
        if ($hostId -or $writerId -or $observerId) {
            Wait-IsolatedPassiveTcpClosure $hostId $writerId $port
            if ($observerId) { Wait-IsolatedPassiveTcpClosure $hostId $observerId $port }
            Write-Host 'Datastore JVMs exited and Windows TCP inspection confirmed no live sockets or listener.'
        }
    }
}

function Test-IsolatedGameplayOffline($HostBuild, $ClientBuild, [string] $TemporaryDirectory) {
    Test-MutationSupervisor
    Test-EncounterSupervisor
    Test-GameplaySupervisor
    Invoke-IsolatedMutationOfflineTest $HostBuild 'offline' 'net.rptools.maptool.isolatedhost.IsolatedHost$PolicyTests' 'Isolated mutation host policy tests passed' $TemporaryDirectory
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.GameplayFixtureTests' 'PASS synthetic gameplay frame and history assertions' $TemporaryDirectory
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.DatastoreWriteEvidenceTests' 'PASS isolated datastore evidence' $TemporaryDirectory
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'client' 'net.rptools.maptool.headless.IsolatedGameplayTransportTests' 'PASS synthetic gameplay transport restrictions' $TemporaryDirectory
    foreach ($case in @('success', 'script-success', 'callback-transfer-success', 'wrong-target', 'reordered', 'duplicate',
            'observer', 'unarmed', 'raw-frame', 'mismatched-frame', 'delegate-error', 'ordinary-success',
            'ordinary-observer', 'ordinary-wrong-advertisement', 'ordinary-wrong-identity', 'ordinary-duplicate')) {
        Invoke-IsolatedMutationOfflineTest $ClientBuild 'client' 'net.rptools.maptool.headless.IsolatedDatastoreTransportTests' "PASS isolated datastore transport $case" $TemporaryDirectory @($case)
    }
    foreach ($case in @('changed', 'identical', 'wrong-target', 'reordered', 'duplicate', 'late', 'delegate-error')) {
        Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.IsolatedDatastoreCallbackTests' "PASS isolated datastore callback $case" $TemporaryDirectory @($case)
    }
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.IsolatedDatastoreCallbackTests' 'PASS isolated callback transfer checks' $TemporaryDirectory @('transfer-checks')
    & (Join-Path $PSScriptRoot 'OfflineGameplayTests.ps1') -JavaExe $ClientBuild.JavaExe -ClassPath $ClientBuild.ClassPath -IsolatedBoundaryOnly
}

function Invoke-IsolatedGameplayTrial($HostBuild, $ClientBuild, [string] $TemporaryDirectory, [string] $Dotnet, [string] $DriverDll,
    [ValidateSet('Gameplay', 'Datastore', 'Callback', 'Ordinary')] [string] $Profile) {
    $hostStage = $null; $writerStage = $null; $observerStage = $null
    try {
        $hostStage = New-IsolatedEmptyStage $TemporaryDirectory
        $writerStage = New-IsolatedEmptyStage $TemporaryDirectory
        $writerStage | Add-Member -NotePropertyName RetainForCleanup -NotePropertyValue $false
        $observerStage = New-IsolatedEmptyStage $TemporaryDirectory
        if ($Profile -eq 'Gameplay') {
            Invoke-IsolatedEncounterHost $HostBuild $ClientBuild $hostStage $writerStage $observerStage $Dotnet $DriverDll -Gameplay
        } else {
            Invoke-IsolatedDatastoreHost $HostBuild $ClientBuild $hostStage $writerStage $observerStage `
                -Callback:($Profile -eq 'Callback') -Ordinary:($Profile -eq 'Ordinary')
        }
    } finally {
        try { Remove-MutationStage $observerStage }
        finally {
            try {
                if ($writerStage -and $writerStage.RetainForCleanup) { throw 'Writer cleanup unconfirmed. Isolated stage retained.' }
                Remove-MutationStage $writerStage
            }
            finally { Remove-MutationStage $hostStage }
        }
    }
    Write-Host "PASS $Profile run files removed."
}

if ($MyInvocation.InvocationName -eq '.') { return }
if (@($gameplayPaths.Values | Where-Object { ![string]::IsNullOrWhiteSpace($_) }).Count -ne 3) {
    throw 'All three pinned native build paths are required'
}
$builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
$hostBuild = & $builder @gameplayPaths -Mutation
$clientBuild = & $builder @gameplayPaths -Mutation -Rehearsal
$temporary = [IO.Path]::GetTempPath()
Test-IsolatedGameplayOffline $hostBuild $clientBuild $temporary
$dotnet = (Get-Command dotnet.exe -CommandType Application | Select-Object -First 1).Source
$driverRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../tests/MapTool.IsolatedEncounter')).Path
& $dotnet build (Join-Path $driverRoot 'MapTool.IsolatedEncounter.csproj') -c Release --no-restore -m:1
if ($LASTEXITCODE -ne 0) { throw 'Isolated gameplay driver compilation failed' }
if (!$gameplayHosting) {
    Write-Host 'Offline synthetic checks complete. Isolated hosting requires -HostValidation.'
    return
}
$driverDll = (Resolve-Path -LiteralPath (Join-Path $driverRoot 'bin/Release/net10.0/MapTool.IsolatedEncounter.dll')).Path
foreach ($profile in @('Gameplay', 'Datastore', 'Callback', 'Ordinary')) {
    if (($Trial -eq 'Both' -and $profile -in @('Gameplay', 'Datastore')) -or $Trial -eq $profile) {
        Invoke-IsolatedGameplayTrial $hostBuild $clientBuild $temporary $dotnet $driverDll $profile
    }
}
