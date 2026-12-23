param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [switch] $DesktopCheck
)
$ErrorActionPreference = 'Stop'
$nativeBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2eOrdinary.ps1')
. (Join-Path $PSScriptRoot 'IsolatedRehearsalReport.ps1')

function Assert([bool] $Condition, [string] $Message) {
    if (!$Condition) { throw $Message }
}

function Assert-Rejected([scriptblock] $Operation, [string] $Message) {
    $rejected = $false
    try { & $Operation | Out-Null } catch { $rejected = $true }
    Assert $rejected $Message
}

function Assert-OrdinaryReportRejected([string] $Json, [int] $ExitCode = 0, [string] $Preserved = '') {
    $message = $null
    try { ConvertFrom-OrdinaryRehearsalReport $Json $ExitCode | Out-Null }
    catch { $message = $_.Exception.Message }
    Assert ($message -is [string] -and ($message.StartsWith('Ordinary rehearsal stopped without verified completion.') -or
        $message.StartsWith('Ordinary initialization result was malformed.'))) 'Unexpected ordinary rehearsal acceptance or unsanitized exception'
    Assert (!$message.Contains('synthetic-private')) 'Ordinary rehearsal failure forwarded private report contents'
    if ($Preserved) { Assert ($message.Contains($Preserved)) 'Ordinary rehearsal failure lost bounded diagnostic evidence' }
}

function Test-OrdinaryRehearsalReport {
    $valid = [ordered]@{
        outcome = 'ordinary-complete'; stage = 'complete'; mode = 'ordinary-initialization'; nativeState = 'READY'
        callbackPhase = 'complete'; nativeFinished = $true; uncertain = $false; dispatchAttempts = 1; withheldUiDispatch = $true
        fixtureAttempts = 0; presentationObservations = 0; nativeInitializationFlagFalse = $true; executionReady = $false
        effectsVerified = $true; campaignCopyUnchanged = $true; runtimeHealthy = $true; transportAlive = $false
        effects = [ordered]@{
            begun = $true; failed = $false; failureStage = 'none'; acceptedWrites = 23; completedWrites = 23
            distinctProperties = 22; withheldSelfCalls = 1; verified = $true
            createdGmButtons = 10; reusedGmButtons = 40; createdCampaignButtons = 0; reusedCampaignButtons = 1
        }
    }
    $json = ConvertTo-Json -InputObject $valid -Depth 5 -Compress
    $confirmed = ConvertFrom-OrdinaryRehearsalReport $json 0
    Assert ($confirmed.outcome -ceq 'ordinary-complete' -and $confirmed.effects.reusedGmButtons -eq 40) 'Valid ordinary rehearsal report rejected'
    Assert-OrdinaryReportRejected $json 1
    Assert-OrdinaryReportRejected '[{"synthetic-private":true}]'
    Assert-OrdinaryReportRejected '{"synthetic-private":'
    Assert-OrdinaryReportRejected ('{"synthetic-private":"' + ('x' * 17000) + '"}')
    # ConvertFrom-Json can collapse duplicate member names. A successful report must preserve the exact structure.
    Assert-OrdinaryReportRejected ('{"nativeFinished":false,' + $json.Substring(1))
    Assert-OrdinaryReportRejected ($json.Replace('"fixtureAttempts":0', '"fixtureAttempts":0.0'))
    Assert-OrdinaryReportRejected ($json.Replace('"effects":', '"Effects":'))

    foreach ($wrong in @(
        @{ name = 'nativeFinished'; value = 'true' }, @{ name = 'uncertain'; value = 0 },
        @{ name = 'fixtureAttempts'; value = '0' }, @{ name = 'fixtureAttempts'; value = -1 },
        @{ name = 'nativeState'; value = @('READY') },
        @{ name = 'nativeInitializationFlagFalse'; value = $null }, @{ name = 'stage'; value = 'synthetic-private' },
        @{ name = 'mode'; value = [pscustomobject]@{ hidden = 'synthetic-private' } },
        @{ name = 'effects'; value = @($valid.effects) }, @{ name = 'synthetic-private'; value = 'synthetic-private' }
    )) {
        $bad = ConvertFrom-Json -InputObject $json
        if ($wrong.name -eq 'synthetic-private') { $bad | Add-Member -NotePropertyName $wrong.name -NotePropertyValue $wrong.value }
        else { $bad.($wrong.name) = $wrong.value }
        Assert-OrdinaryReportRejected (ConvertTo-Json -InputObject $bad -Depth 6 -Compress)
    }
    foreach ($wrong in @(
        @{ name = 'verified'; value = 'true' }, @{ name = 'acceptedWrites'; value = '23' },
        @{ name = 'distinctProperties'; value = 99999 }, @{ name = 'createdGmButtons'; value = 11 },
        @{ name = 'failureStage'; value = 'synthetic-private' }, @{ name = 'synthetic-private'; value = 'synthetic-private' }
    )) {
        $bad = ConvertFrom-Json -InputObject $json
        if ($wrong.name -eq 'synthetic-private') { $bad.effects | Add-Member -NotePropertyName $wrong.name -NotePropertyValue $wrong.value }
        else { $bad.effects.($wrong.name) = $wrong.value }
        Assert-OrdinaryReportRejected (ConvertTo-Json -InputObject $bad -Depth 6 -Compress)
    }

    $failure = '{"outcome":"failed","stage":"ordinary-initialization","callbackPhase":"onInit MTScript",' +
        '"nativeState":"FAILED","fixtureAttempts":1,"effects":{"failureStage":"write-order","acceptedWrites":3,' +
        '"completedWrites":"synthetic-private","synthetic-private":true},"failure":{"class":"java.lang.IllegalStateException",' +
        '"phase":"onInit MTScript","firstApplicationFrame":"net.rptools.maptool.headless.Pf2eEffects#require",' +
        '"firstApplicationLine":123,"message":"synthetic-private","preparation":{"transferState":"failed",' +
        '"transferReason":"synthetic-private"}}}'
    Assert-OrdinaryReportRejected $failure 1 '"failureStage":"write-order"'
    Assert-OrdinaryReportRejected $failure 1 'net.rptools.maptool.headless.Pf2eEffects#require'
    Assert-OrdinaryReportRejected $failure 1 '"firstApplicationLine":123'
    Assert-OrdinaryReportRejected ($failure.Replace('Pf2eEffects#require', 'Pf2eEffects#synthetic-private')) 1 '"acceptedWrites":3'
}

function Invoke-IsolatedJavaTest($Build, [string] $Mode, [string] $MainClass, [string[]] $Arguments,
    [string] $ExpectedMarker, [string] $FixtureDirectory, [string] $TemporaryDirectory) {
    # Always stage from our synthetic fixtures in the test directory, regardless of cwd.
    $stage = New-IsolatedCampaignStage $FixtureDirectory 'TestCampaign.cmpgn' $TemporaryDirectory
    $child = $null
    try {
        $desktop = $MainClass -ceq 'net.rptools.maptool.isolatedhost.IsolatedHost'
        if ($desktop) {
            $report = Join-Path $stage.Root 'desktop.jsonl'
            $Arguments = @($stage.Copy, $report, 'desktop-check')
        }
        $port = if ($Mode -ceq 'client') { 61789 } else { 0 }
        $child = Start-IsolatedJava $Build $stage $Mode $MainClass $Arguments -Port $port
        if ($desktop) {
            $child.Process.StandardInput.WriteLine((New-IsolatedPassword))
            $child.Process.StandardInput.WriteLine((New-IsolatedPassword))
            $child.Process.StandardInput.Flush()
        } else { $child.Process.StandardInput.Close() }
        $clock = [Diagnostics.Stopwatch]::StartNew()
        while (!$child.Process.WaitForExit(250)) {
            if ($clock.Elapsed.TotalSeconds -ge 90) { throw "Offline Java test timed out: $MainClass ($Mode)" }
        }
        if ($desktop) {
            $records = @(Read-IsolatedHostReport $report -Complete)
            $failure = $records | Where-Object type -eq 'failure' | Select-Object -First 1
            if ($failure.trace) { Write-Host $failure.trace }
            Assert-IsolatedHostReportHealthy $records 'TestCampaign.cmpgn'
            Assert ($child.Process.ExitCode -eq 0 -and ($records.type -join ',') -ceq 'starting,desktopReady') 'Unexpected desktop startup result'
            Write-Host 'PASS isolated desktop startup without opening a campaign or starting multiplayer'
            return
        }
        $output = $child.Output.GetAwaiter().GetResult()
        $markers = @($output -split '\r?\n' | Where-Object { $_ -ceq $ExpectedMarker })
        if ($child.Process.ExitCode -ne 0 -or $markers.Count -ne 1) {
            throw "Offline Java test failed: $MainClass ($Mode), exit $($child.Process.ExitCode)"
        }
        Write-Host $ExpectedMarker
    } finally {
        try {
            if ($child) {
                Stop-IsolatedChild $child $false
                $stage.ActiveProcess = $null
                $child.Process.Dispose()
            }
        } finally {
            if ($stage.ActiveProcess -and !$stage.ActiveProcess.HasExited) {
                throw 'Offline Java test process did not exit. Its stage has been retained.'
            }
            try { Assert-IsolatedCampaignUnchanged $stage }
            finally { Remove-IsolatedCampaignStage $stage.Root $stage.Parent }
        }
    }
}

foreach ($suite in @('Transition', 'WriterEvidence', 'HostEvidence', 'GameplayReport', 'FrameEligibility')) {
    & (Join-Path $PSScriptRoot "Test-Pursuit$suite.ps1")
}

$testParent = Get-IsolatedParentPath ([IO.Path]::GetTempPath())
Assert-PlainDirectory $testParent
$testRoot = Join-Path $testParent ('maptool-isolated-script-tests-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testRoot | Out-Null
try {
    $fixtures = Join-Path $testRoot 'fixtures'
    $temporary = Join-Path $testRoot 'temp'
    New-Item -ItemType Directory -Path $fixtures, $temporary | Out-Null
    $names = @('TestCampaign.cmpgn', 'pf2eTestCampaign.cmpgn')
    foreach ($name in $names) {
        $fixture = Join-Path $fixtures $name
        [IO.File]::WriteAllText($fixture, "Synthetic staging input for $name")
        $before = (Get-FileHash -LiteralPath $fixture -Algorithm SHA256).Hash
        $stage = New-IsolatedCampaignStage $fixtures $name $temporary
        $secondStage = New-IsolatedCampaignStage $fixtures $name $temporary
        try {
            Assert ($stage.Root -cne $secondStage.Root) 'Each session must have its own directory'
            Assert ([IO.Path]::GetFileName($stage.Copy) -ceq $name) 'Campaign copy must preserve the filename'
            Assert ($stage.Source -cne $stage.Copy) 'Campaign copy must have a distinct path'
            Assert ($stage.Hash -ceq $before) 'Stage hash must agree with original'
            Assert-IsolatedCampaignUnchanged $stage
            [IO.File]::AppendAllText($stage.Copy, ' simulate save')
            Assert-Rejected { Assert-IsolatedCampaignUnchanged $stage } 'A changed staged copy was accepted'
            Assert ((Get-FileHash -LiteralPath $fixture -Algorithm SHA256).Hash -ceq $before) 'Changing the copy changed the source'
        } finally {
            Remove-IsolatedCampaignStage $stage.Root $stage.Parent
            Remove-IsolatedCampaignStage $secondStage.Root $secondStage.Parent
        }
        Assert (!(Test-Path -LiteralPath $stage.Root)) 'Run directory was not removed'
        Assert (Test-Path -LiteralPath $fixture) 'Cleanup removed source file'
    }

    Assert-Rejected { New-IsolatedCampaignStage $fixtures 'other.cmpgn' $temporary } 'Unapproved file was accepted'
    Assert-Rejected { New-IsolatedCampaignStage $fixtures '../TestCampaign.cmpgn' $temporary } 'A traversal filename was accepted'
    Assert-Rejected { New-IsolatedCampaignStage $fixtures 'testcampaign.cmpgn' $temporary } 'A filename with different casing was accepted'
    Assert-Rejected { New-IsolatedCampaignStage $temporary 'TestCampaign.cmpgn' $temporary } 'Missing fixture was accepted'
    $syncDirectory = Join-Path $testRoot 'OneDrive-Synthetic'
    New-Item -ItemType Directory -Path $syncDirectory | Out-Null
    Assert-Rejected { New-IsolatedCampaignStage $fixtures 'TestCampaign.cmpgn' $syncDirectory } 'A synchronized temporary location was accepted'
    Assert-Rejected { Remove-IsolatedCampaignStage $fixtures $testRoot } 'Cleanup accepted a directory without an owned run name'
    Assert (Test-Path -LiteralPath $fixtures) 'Unsafe cleanup modified the fixture directory'

    $emptyStage = New-IsolatedEmptyStage $temporary
    try {
        Assert (@(Get-ChildItem -LiteralPath $emptyStage.Root -Force).Count -eq 0) 'The observer stage must start empty'
        Assert (!$emptyStage.PSObject.Properties['Copy']) 'The observer stage must not hold a campaign copy'
    } finally { Remove-IsolatedCampaignStage $emptyStage.Root $emptyStage.Parent }
    Assert-Rejected { New-IsolatedEmptyStage $syncDirectory } 'An observer stage accepted a synchronized directory'
    Assert-Rejected { Start-IsolatedJava $null $null 'client' 'unused' @() } 'A client launch without a port was accepted'
    Assert-Rejected { Start-IsolatedJava $null $null 'host' 'unused' @() -Port 61789 } 'A host launch with client port settings was accepted'

    $first = New-IsolatedPassword
    $second = New-IsolatedPassword
    Assert ($first -cmatch '^[0-9A-F]{64}$' -and $second -cmatch '^[0-9A-F]{64}$' -and $first -cne $second) 'Generated credentials are invalid or reused'
    Assert ((ConvertTo-WindowsArgument 'C:\with space\') -ceq '"C:\with space\\"') 'Windows argument quoting for a trailing backslash failed'
    Assert-Rejected { ConvertTo-WindowsArgument 'a"b' } 'A prohibited quote was accepted in a process argument'

    $lines = @(
        ' TCP    127.0.0.1:41234    0.0.0.0:0        LISTENING     123'
        ' TCP    [::]:41235        [::]:0           LISTENING     123'
        ' TCP    127.0.0.1:41234    127.0.0.1:43210 ESTABLISHED   123'
        ' TCP    127.0.0.1:41234    0.0.0.0:0        LISTENING     456'
        ' TCP    127.0.0.1:41236    0.0.0.0:0        LISTENING     789'
    )
    $listeners = @(Select-IsolatedTcpListeners $lines 123 41234)
    Assert ($listeners.Count -eq 3) 'Listener parsing failed to select PID and port conflicts'
    Assert ($listeners[0].Address -ceq '127.0.0.1' -and $listeners[0].Port -eq 41234 -and $listeners[0].ProcessId -eq 123) 'IPv4 loopback listener parsing failed'
    Assert ($listeners[1].Address -ceq '[::]') 'IPv6 listener parsing failed'
    Assert ($listeners[2].ProcessId -eq 456) 'Conflicting listener owner was omitted'

    $pairLines = @(
        ' TCP    127.0.0.1:41234    0.0.0.0:0        LISTENING     123'
        ' TCP    127.0.0.1:41234    127.0.0.1:43210 ESTABLISHED   123'
        ' TCP    127.0.0.1:43210    127.0.0.1:41234 ESTABLISHED   456'
        ' TCP    127.0.0.1:43211    127.0.0.1:41235 ESTABLISHED   789'
    )
    $pair = @(Select-IsolatedPairTcpRows $pairLines 123 456 41234)
    Assert ($pair.Count -eq 3) 'TCP pair parsing selected unrelated traffic or missed a reciprocal row'
    Assert-IsolatedPairTcpState $pair 123 456 41234 'Connected'
    Assert-Rejected { Assert-IsolatedPairTcpState $pair[0..1] 123 456 41234 'Connected' } 'A single TCP connection row was accepted as the complete pair'
    Assert-Rejected { Assert-IsolatedPairTcpState $pair 123 456 41234 'Unconnected' } 'A connected observer was accepted before admission'
    $badPair = $pair[2].PSObject.Copy()
    $badPair.ProcessId = 789
    Assert-Rejected { Assert-IsolatedPairTcpState @($pair[0], $pair[1], $badPair) 123 456 41234 'Connected' } 'A foreign connection owner was accepted'
    $badPair.ProcessId = 456
    $badPair.LocalPort++
    Assert-Rejected { Assert-IsolatedPairTcpState @($pair[0], $pair[1], $badPair) 123 456 41234 'Connected' } 'Unmatched reciprocal TCP endpoints were accepted'
    $badPair.LocalPort--
    $badPair.LocalAddress = '[::1]'
    Assert-Rejected { Assert-IsolatedPairTcpState @($pair[0], $pair[1], $badPair) 123 456 41234 'Connected' } 'An unexpected IPv6 connection was accepted'
    $third = @(Select-IsolatedPairTcpRows ($pairLines + ' TCP    127.0.0.1:45454    127.0.0.1:41234 ESTABLISHED   789') 123 456 41234)
    Assert ($third.Count -eq 4) 'TCP ownership parser omitted an unexpected connection to the host port'
    Assert-Rejected { Assert-IsolatedPairTcpState $third 123 456 41234 'Connected' } 'A third connection to the host was accepted'
    $timeWait = $pair[2].PSObject.Copy()
    $timeWait.ProcessId = 0
    $timeWait.State = 'TIME_WAIT'
    Assert-IsolatedPairTcpState @($pair[0], $timeWait) 123 456 41234 'Departed'
    Assert-IsolatedPairTcpState @($timeWait) 123 456 41234 'Closed'
    Assert-Rejected { Assert-IsolatedPairTcpState $pair 123 456 41234 'Closed' } 'Live endpoints were accepted as closed'
    Assert-Rejected { Assert-IsolatedPairTcpState @($pair[0], $pair[1]) 123 456 41234 'Departed' } 'An active host-side client socket was accepted as departed'
    $retired = $timeWait.PSObject.Copy()
    $retired.LocalPort = 42222
    Assert-IsolatedPairTcpState ($pair + $retired) 123 456 41234 'Connected' 42222
    Assert-Rejected { Assert-IsolatedPairTcpState ($pair + $retired) 123 456 41234 'Connected' 42223 } 'An unrelated TIME_WAIT pair was accepted during fresh admission'
    $retired.ProcessId = 789
    Assert-Rejected { Assert-IsolatedPairTcpState ($pair + $retired) 123 456 41234 'Connected' 42222 } 'An active owner was hidden by retired-pair filtering'

    $report = Join-Path $testRoot 'synthetic-report.jsonl'
    [IO.File]::WriteAllText($report, "{`"type`":`"ready`",`"port`":41234}`n{`"type`":")
    $records = @(Read-IsolatedHostReport $report)
    Assert ($records.Count -eq 1 -and $records[0].type -ceq 'ready') 'A partial record disrupted the completed host report'
    Assert-Rejected { Read-IsolatedHostReport $report -Complete } 'An incomplete final report was accepted'
    [IO.File]::AppendAllText($report, "`"shutdown`"}`n")
    Assert (@(Read-IsolatedHostReport $report).Count -eq 2) 'The completed shutdown record was not read'
    [IO.File]::AppendAllText($report, "malformed`n")
    Assert-Rejected { Read-IsolatedHostReport $report } 'A malformed completed report was accepted'

    Test-OrdinaryRehearsalReport

    $digest = 'A' * 64
    $dataDigest = 'B' * 64
    $baseline = [pscustomobject]@{
        type = 'hostBaseline'; campaignSha256 = $digest; gameDataSha256 = $dataDigest
        campaignButtons = 1; gmButtons = 2; pendingCallbacks = 0; completedCallbacks = 3
        blockedPeerCount = 0; quietPeriodMs = 2500; deferredSelfBlockedCount = 1
    }
    $loaded = $baseline.PSObject.Copy()
    $loaded.type = 'loadedBaseline'
    $loaded.campaignSha256 = 'C' * 64
    $fogEvidence = [pscustomobject]@{
        identitiesAligned = $true; orphanCountMatches = $true; orphanDigestMatches = $true; orphanOmissionVerified = $true
        sourceActiveDigest = 'a' * 64; personalActiveDigest = 'b' * 64; hostedActiveDigest = 'a' * 64
        sourceActiveCount = 3; personalActiveCount = 3; hostedActiveCount = 3; sourcePersonalAssociationMismatchCount = 0
        sourceToPersonalMissingCount = 0; sourceToPersonalAddedCount = 0; sourceToPersonalChangedCount = 2
        personalToHostedMissingCount = 0; personalToHostedAddedCount = 0; personalToHostedChangedCount = 2
        sourceToHostedMissingCount = 0; sourceToHostedAddedCount = 0; sourceToHostedChangedCount = 0
        personalExactSourceMatchCount = 1; personalExactRoundtripMatchCount = 2; personalExactRoundtripMismatchCount = 0
        personalRoundtripErrorCount = 0; activeHistoryPolicyFailureCount = 0; sourceOrphanCount = 4; personalOrphanCount = 4
        hostedOrphanCount = 0; expectedOrphanCount = 4; orphanPersonalMappedCount = 0; orphanPersonalMissingCount = 0
        orphanPersonalChangedCount = 0; orphanPersonalRoundtripMismatchCount = 0; orphanPersonalRoundtripErrorCount = 0
        orphanHostedRetainedCount = 0; orphanHostedReusedCount = 0; personalUnexpectedOrphanCount = 0; hostedUnexpectedOrphanCount = 0
        hostedStaleKeyCount = 0; hostedNewUnassociatedKeyCount = 0; hostedOldUnassociatedKeyReusedCount = 0
        unassociatedHistoryPolicyFailureCount = 0
    }
    $transition = [pscustomobject]@{
        type = 'hostTransition'; accepted = $true; loadedCampaignSha256 = $loaded.campaignSha256; hostedCampaignSha256 = $digest
        differences = @([pscustomobject]@{ fieldPath = 'campaign.zones[].tokens[].last_path.presence'; differenceCount = 2 })
        campaignIdentityPreserved = $true; zoneIdentityOrderPreserved = $true; tokenIdentitiesPreserved = $true
        currentCoordinatesPreserved = $true; initiativePreserved = $true; dataAndCountersPreserved = $true
        copySemanticsPreserved = $true; tokenOrderingOnly = $false; unexpectedFieldPaths = @(); semanticFailures = @()
        fogEvidence = $fogEvidence
    }
    $ready = [pscustomobject]@{
        type = 'ready'; campaignSha256 = $digest; gameDataSha256 = $dataDigest; address = '127.0.0.1'
        port = 41234; completedCallbacks = 3; blockedPeerCount = 0; deferredSelfBlockedCount = 1
    }
    $deferred = [pscustomobject]@{ type = 'deferredSelfBlocked'; function = 'ca.pz2e.updateUI'; count = 1 }
    $flag = [pscustomobject]@{ type = 'initializationFlag'; namespace = 'ca.pz2e'; dataType = 'BOOLEAN'; value = $false }
    $records = @([pscustomobject]@{ type = 'campaignPreflight'; sha256 = $digest }, $flag, $flag, $loaded, $deferred, $flag, $baseline, $transition, $ready)
    $stageHash = [pscustomobject]@{ Hash = $digest }
    Assert ((Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn').type -ceq 'hostBaseline') 'Expected PF2E readiness evidence failed validation'

    $ready | Add-Member -NotePropertyName hostName -NotePropertyValue 'codex-host-12345678-1111-4444-8888-1234567890ab'
    $ready | Add-Member -NotePropertyName campaignIdSha256 -NotePropertyValue ('D' * 64)
    $ready | Add-Member -NotePropertyName archiveSha256 -NotePropertyValue ('E' * 64)
    Assert-IsolatedPassiveReady $ready
    $admitted = [pscustomobject]@{ type = 'clientAdmitted'; name = 'sixc-observer'; role = 'GM'; rosterCount = 2;
        wireCampaignSha256 = $digest; wireGameDataSha256 = $dataDigest }
    $armed = [pscustomobject]@{ type = 'admissionArmed' }
    $departed = [pscustomobject]@{ type = 'clientDeparted'; name = 'sixc-observer'; rosterCount = 1; assetRequestCount = 1 }
    $passiveRecords = @([pscustomobject]@{ type = 'starting' }) + $records + @($armed, $admitted)
    Assert-IsolatedPassiveHostEvents $passiveRecords 3
    Assert-Rejected { Assert-IsolatedPassiveHostEvents $passiveRecords 2 } 'Premature client admission was accepted'
    Assert-Rejected { Assert-IsolatedPassiveHostEvents ($records + @($admitted, $armed)) 3 } 'Out-of-order admission was accepted'
    Assert-Rejected { Assert-IsolatedPassiveHostEvents ($passiveRecords + [pscustomobject]@{ type = 'unexpectedDialog' }) 6 } 'Unexpected host event was accepted'
    $observerReady = [pscustomobject]@{ status = 'ready'; username = 'sixc-observer'; role = 'GM'; rosterCount = 2;
        campaignIdSha256 = $ready.campaignIdSha256; archiveSha256 = $ready.archiveSha256;
        wireCampaignSha256 = $digest; wireGameDataSha256 = $dataDigest; archiveVerified = $true;
        nativeFlagFalse = $true; noRegistration = $true; rosterVerified = $true }
    $observerStopped = [pscustomobject]@{ status = 'stopped'; unchanged = $true; clientClosed = $true; noRegistration = $true }
    Assert-IsolatedPassiveClientEvents @($observerReady) 1
    Assert-IsolatedPassiveClientEvents @($observerReady, $observerStopped) 2
    Assert-Rejected { Assert-IsolatedPassiveClientEvents @($observerStopped) 2 } 'Out-of-order observer stop was accepted'
    Assert-Rejected { Assert-IsolatedPassiveClientEvents @($observerReady, $observerStopped) 1 } 'Premature observer stop was accepted'
    Assert-Rejected { Assert-IsolatedPassiveClientEvents @($observerReady, [pscustomobject]@{ status = 'failed' }) 2 } 'Observer failure event was accepted'
    $malformedFailure = [pscustomobject]@{ status = 'failed'; stage = @('native-connect', 'private text'); category = @('rejected', 'private text') }
    $failureText = try { Assert-IsolatedPassiveClientEvents @($malformedFailure) 1 } catch { $_.Exception.Message }
    Assert ($failureText -ceq 'Passive observer reported failure at unknown (unknown).') 'Malformed failure disclosed unapproved stage or category'
    $connectFailureJson = '{"status":"failed","stage":"native-connect","category":"rejected","connectionFailure":{"subphase":"socket-open","exceptionType":"IOException","frame":"SocketConnection.open","line":42,"cause":{"exceptionType":"ConnectException","frame":"Socket.connect","line":101}},"cleanupFailure":{"subphase":"client-cleanup","exceptionType":"IllegalStateException","frame":"NativeConnectedFixtureClient$Guard.finishClose","line":0}}'
    $connectFailure = ConvertFrom-Json -InputObject $connectFailureJson
    $primaryMessage = 'Passive observer reported failure at native-connect (rejected).'
    $failureText = try { Assert-IsolatedPassiveClientEvents @($connectFailure) 1 } catch { $_.Exception.Message }
    Assert ($failureText -ceq ($primaryMessage + ' connectionFailure: socket-open, IOException at SocketConnection.open:42 (cause ConnectException at Socket.connect:101). cleanupFailure: client-cleanup, IllegalStateException at NativeConnectedFixtureClient$Guard.finishClose:0.')) 'Expected connection and cleanup diagnostics were omitted or changed'
    $malformedConnectionFailures = @(
        $connectFailureJson.Replace('"socket-open"', '"private text"')
        $connectFailureJson.Replace('"socket-open"', '["socket-open"]')
        $connectFailureJson.Replace('"IOException"', '"private text"')
        $connectFailureJson.Replace('"Socket.connect"', '"C:\\private\\data"')
        $connectFailureJson.Replace('"line":42', '"line":"42"')
        $connectFailureJson.Replace('"line":42', '"line":42.5')
        $connectFailureJson.Replace('"line":42', '"line":true')
        $connectFailureJson.Replace('"line":42', '"line":-1')
        $connectFailureJson.Replace('"line":42', '"line":2147483648')
        $connectFailureJson.Replace('"SocketConnection.open"', '"unknown"')
        $connectFailureJson.Replace('"line":101', '"line":101,"message":"private text"')
        $connectFailureJson.Replace('"line":0', '"line":0,"message":"private text"')
        $connectFailureJson.Replace('"line":0', '"line":null')
        $connectFailureJson.Replace('"line":0', '"unrecognized":0')
        $connectFailureJson.Replace('"cause":{"exceptionType":"ConnectException","frame":"Socket.connect","line":101}', '"cause":"private text"')
    )
    foreach ($badJson in $malformedConnectionFailures) {
        $badFailure = ConvertFrom-Json -InputObject $badJson
        $failureText = try { Assert-IsolatedPassiveClientEvents @($badFailure) 1 } catch { $_.Exception.Message }
        Assert ($failureText -ceq $primaryMessage) 'Malformed connection diagnostics replaced or leaked into the primary failure'
    }
    $connectFailure.PSObject.Properties.Remove('cleanupFailure')
    $connectFailure.connectionFailure.PSObject.Properties.Remove('cause')
    $connectFailure.connectionFailure.frame = 'unknown'
    $connectFailure.connectionFailure.line = 0
    $failureText = try { Assert-IsolatedPassiveClientEvents @($connectFailure) 1 } catch { $_.Exception.Message }
    Assert ($failureText -ceq ($primaryMessage + ' connectionFailure: socket-open, IOException at unknown:0.')) 'Valid optional and unknown diagnostic fields were not handled'
    Assert-IsolatedPassiveClientReady $ready $admitted $observerReady
    $observerReady.wireCampaignSha256 = $dataDigest
    Assert-Rejected { Assert-IsolatedPassiveClientReady $ready $admitted $observerReady } 'Mismatched client campaign transfer was accepted'
    $observerReady.wireCampaignSha256 = $digest
    $observerReady.nativeFlagFalse = 'true'
    Assert-Rejected { Assert-IsolatedPassiveClientReady $ready $admitted $observerReady } 'A string initialization flag verification was accepted'
    $observerReady.nativeFlagFalse = $true
    $observerReady.archiveSha256 = $digest
    Assert-Rejected { Assert-IsolatedPassiveClientReady $ready $admitted $observerReady } 'Unapproved observer archive identity was accepted'
    $observerReady.archiveSha256 = $ready.archiveSha256
    Assert-IsolatedPassiveClientStopped $observerStopped $departed
    $departed.rosterCount = 2
    Assert-Rejected { Assert-IsolatedPassiveClientStopped $observerStopped $departed } 'A host with a remaining observer was accepted'
    $departed.rosterCount = 1
    $observerStopped.unchanged = $false
    Assert-Rejected { Assert-IsolatedPassiveClientStopped $observerStopped $departed } 'Changed passive client state was accepted'

    # Connected ordinary supervision requires the runner's grant, independent application,
    # verified departure, settled host and a separately admitted passive observer in order.
    foreach ($record in @($loaded, $baseline, $ready)) {
        $record | Add-Member -NotePropertyName normalizedGameDataSha256 -NotePropertyValue $dataDigest
    }
    $runnerArmed = [pscustomobject]@{ type = 'admissionArmed'; name = 'sixc-runner' }
    $runnerAdmitted = $admitted.PSObject.Copy(); $runnerAdmitted.name = 'sixc-runner'
    $runnerAdmitted | Add-Member -NotePropertyName sessionNumber -NotePropertyValue 0
    $runnerAdmitted | Add-Member -NotePropertyName normalizedWireGameDataSha256 -NotePropertyValue $dataDigest
    $admitted | Add-Member -NotePropertyName sessionNumber -NotePropertyValue 1
    $admitted | Add-Member -NotePropertyName normalizedWireGameDataSha256 -NotePropertyValue $dataDigest
    $grant = [pscustomobject]@{ type = 'runnerArmed'; name = 'sixc-runner' }
    $appliedHost = [pscustomobject]@{ type = 'runnerWritesApplied'; name = 'sixc-runner'; serverWriteCount = 23; desktopWriteCount = 23; importedWriteCount = 23 }
    $runnerDeparted = $appliedHost.PSObject.Copy(); $runnerDeparted.type = 'clientDeparted'
    $runnerDeparted | Add-Member -NotePropertyName rosterCount -NotePropertyValue 1
    $runnerDeparted | Add-Member -NotePropertyName assetRequestCount -NotePropertyValue 1
    $runnerDeparted | Add-Member -NotePropertyName sessionNumber -NotePropertyValue 0
    $departed | Add-Member -NotePropertyName sessionNumber -NotePropertyValue 1
    foreach ($record in @($runnerDeparted, $departed)) {
        $record | Add-Member -NotePropertyName connectionClosed -NotePropertyValue $true
        $record | Add-Member -NotePropertyName serverRosterRemoved -NotePropertyValue $true
    }
    $settled = $baseline.PSObject.Copy(); $settled.type = 'runnerFinalBaseline'
    $verified = $appliedHost.PSObject.Copy(); $verified.type = 'runnerWritesVerified'
    $verified | Add-Member -NotePropertyName initializationFlagFalse -NotePropertyValue $true
    $verified | Add-Member -NotePropertyName normalizedGameDataSha256 -NotePropertyValue $dataDigest
    $observerArmed = [pscustomobject]@{ type = 'admissionArmed'; name = 'sixc-observer' }
    $ordinaryShutdown = $appliedHost.PSObject.Copy(); $ordinaryShutdown.type = 'shutdown'
    $ordinaryShutdown.PSObject.Properties.Remove('name')
    foreach ($field in @('admissionCount', 'assetRequestCount', 'departureCount')) {
        $ordinaryShutdown | Add-Member -NotePropertyName $field -NotePropertyValue 2
    }
    $ordinaryFinal = $baseline.PSObject.Copy(); $ordinaryFinal.type = 'finalBaseline'
    $properties = @('image_dict') + @(Get-PursuitStaticProperties) + @('pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
    $sourceIndex = [array]::IndexOf($properties, 'pz2e_enabledSources') + 1
    $hostWrites = @(for ($index = 1; $index -le 23; $index++) {
        $hash = if ($index -eq 23) { $sourceIndex } else { $index }
        foreach ($stage in @('serverAccepted', 'desktopAccepted', 'desktopImported')) {
            $fields = @{ type = 'runnerWriteStage'; stage = $stage; index = $index; property = $properties[$index-1]
                wireSha256 = ('{0:x64}' -f $hash); valueSha256 = ('{0:x64}' -f (100 + $hash)) }
            if ($stage -cin @('desktopAccepted', 'desktopImported')) { $fields.sameValueBefore = $true }
            if ($stage -ceq 'desktopImported') {
                $fields.sameValueAfter = $true
                $fields.storeObjectReplaced = $true
            }
            [pscustomobject]$fields
        }
    })
    $ordinaryRecords = @([pscustomobject]@{ type = 'starting' }) + $records + @($runnerArmed, $runnerAdmitted, $grant) +
        $hostWrites + @($appliedHost, $runnerDeparted, $settled, $verified, $observerArmed, $admitted, $departed, $ordinaryFinal, $ordinaryShutdown)
    Assert (@(Get-IsolatedOrdinaryHostEvents $ordinaryRecords 13).Count -eq 13) 'Valid ordinary host event sequence rejected'
    # Equivalent native snapshots can enumerate properties differently, whereas each
    # individual native transfer digest must still match exactly at both boundaries.
    $loaded.gameDataSha256 = $digest
    Assert ((Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' -Ordinary).type -ceq 'hostBaseline') 'Ordinary startup rejected equivalent enumeration'
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Earlier passive startup accepted a raw digest difference'
    $loaded.normalizedGameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' -Ordinary } 'Ordinary startup accepted changed normalized data'
    $loaded.normalizedGameDataSha256 = $dataDigest
    $loaded.gameDataSha256 = $dataDigest
    $ordinaryFinal.gameDataSha256 = $digest
    Assert-IsolatedCompletionEvidence $ordinaryRecords $stageHash 'pf2eTestCampaign.cmpgn' $baseline -Ordinary
    Assert-Rejected { Assert-IsolatedCompletionEvidence $ordinaryRecords $stageHash 'pf2eTestCampaign.cmpgn' $baseline } 'Earlier completion accepted a raw digest difference'
    $ordinaryFinal.normalizedGameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedCompletionEvidence $ordinaryRecords $stageHash 'pf2eTestCampaign.cmpgn' $baseline -Ordinary } 'Ordinary completion accepted changed normalized data'
    $ordinaryFinal.normalizedGameDataSha256 = $dataDigest
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents $ordinaryRecords 4 } 'Premature runner writes were accepted'
    $beforeApplied = @([pscustomobject]@{ type = 'starting' }) + $records + @($runnerArmed, $runnerAdmitted, $grant, $hostWrites[0])
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents $beforeApplied 4 } 'A native write before the runner grant was accepted'
    Assert (@(Get-IsolatedOrdinaryHostEvents $beforeApplied 5).Count -eq 4) 'Valid in-flight native write prefix rejected'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents @($ordinaryRecords | Where-Object type -cne 'runnerWriteStage') 13 } 'Missing per-write evidence was accepted'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents ($ordinaryRecords + [pscustomobject]@{ type = 'unapproved' }) 13 } 'An unknown ordinary host event was accepted'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents @($ordinaryRecords | Where-Object type -cne 'runnerArmed') 13 } 'Missing ordinary grant was accepted'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents @($ordinaryRecords | Where-Object type -cne 'runnerWritesVerified') 13 } 'Missing settled host verification was accepted'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents ($ordinaryRecords + $ordinaryShutdown) 13 } 'Duplicate ordinary host completion was accepted'
    foreach ($field in @('serverWriteCount', 'desktopWriteCount', 'importedWriteCount')) {
        foreach ($bad in @(22, 24, '23', $true)) {
            $appliedHost.$field = $bad
            Assert-Rejected { Get-IsolatedOrdinaryHostEvents $ordinaryRecords 13 } 'Wrong host application evidence was accepted'
        }
        $appliedHost.$field = 23
    }
    $verified.initializationFlagFalse = 'true'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents $ordinaryRecords 13 } 'An untyped settled flag was accepted'
    $verified.initializationFlagFalse = $true
    $observerArmed.name = 'sixc-runner'
    Assert-Rejected { Get-IsolatedOrdinaryHostEvents $ordinaryRecords 13 } 'A second runner was accepted in the passive observer slot'
    $observerArmed.name = 'sixc-observer'
    $ordinaryFailure = [pscustomobject]@{ type = 'failure'; reason = 'synthetic-private'; errorType = 'synthetic-private' }
    $failureText = try { Get-IsolatedOrdinaryHostEvents ($ordinaryRecords + $ordinaryFailure) 13 | Out-Null } catch { $_.Exception.Message }
    Assert ($failureText -ceq 'Isolated ordinary host reported failure.') 'Ordinary host failure emitted private or unknown evidence'

    $runnerReady = $observerReady.PSObject.Copy(); $runnerReady.username = 'sixc-runner'
    $runnerReady | Add-Member -NotePropertyName nativeGameDataSha256 -NotePropertyValue $dataDigest
    Assert-IsolatedOrdinaryRunnerReady $ready $runnerAdmitted $runnerReady
    $runnerReady.nativeGameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerReady $ready $runnerAdmitted $runnerReady } 'Runner with mismatched live datastore was eligible for grant'
    $runnerReady.nativeGameDataSha256 = $dataDigest
    $runnerAdmitted.wireGameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerReady $ready $runnerAdmitted $runnerReady } 'Runner mismatched transfer digest was accepted'
    $runnerReady.wireGameDataSha256 = $digest
    Assert-IsolatedOrdinaryRunnerReady $ready $runnerAdmitted $runnerReady
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerReady $ready $runnerAdmitted $runnerReady -Pursuit } 'Pursuit runner accepted without map verification'
    $runnerReady | Add-Member -NotePropertyName pursuitMapVerified -NotePropertyValue $true
    Assert-IsolatedOrdinaryRunnerReady $ready $runnerAdmitted $runnerReady -Pursuit
    $appliedRunner = [pscustomobject]@{ status = 'applied'; nativeState = 'READY'; nativeFinished = $true; uncertain = $false;
        presentationObservations = 0; dispatchAttempts = 1; wireWrites = 23; registered = $true; executionReady = $false;
        nativeFlagFalse = $true; nativeGameDataSha256 = $dataDigest; effects = [pscustomobject]@{ begun = $true; failed = $false;
            failureStage = 'none'; verified = $true; acceptedWrites = 23; completedWrites = 23; distinctProperties = 22;
            withheldSelfCalls = 1; createdGmButtons = 0; reusedGmButtons = 50; createdCampaignButtons = 0; reusedCampaignButtons = 1 } }
    $runnerStopped = [pscustomobject]@{ status = 'stopped'; clientClosed = $true; verified = $true; registered = $true }
    Assert-IsolatedPassiveClientEvents @($runnerReady, $appliedRunner, $runnerStopped) 3 -Ordinary
    Assert-Rejected { Assert-IsolatedPassiveClientEvents @($runnerReady, $runnerStopped) 3 -Ordinary } 'Missing runner application was accepted'
    Assert-Rejected { Assert-IsolatedPassiveClientEvents @($runnerReady, $appliedRunner) 1 -Ordinary } 'Runner application before grant was accepted'
    $ordinaryFailure = [pscustomobject]@{ status = 'failed'; stage = 'ordinary-effects-verification'; category = 'synthetic-private' }
    $failureText = try { Assert-IsolatedPassiveClientEvents @($runnerReady, $ordinaryFailure) 2 -Ordinary } catch { $_.Exception.Message }
    Assert ($failureText -ceq 'Ordinary runner reported failure at ordinary-effects-verification (unknown).') 'Runner diagnostic leaked unapproved category'
    $ordinaryFailure | Add-Member -NotePropertyName ordinaryProgress -NotePropertyValue ([pscustomobject]@{
        nativeState = 'FAILED'; nativeFinished = $true; uncertain = 'synthetic-private'; armedWrites = 3; wireWrites = 24
        effects = [pscustomobject]@{ failureStage = 'write-value'; acceptedWrites = 2; completedWrites = 'synthetic-private';
            verified = $false; unexpected = 'synthetic-private'; createdGmButtons = -1 }
    })
    $failureText = try { Assert-IsolatedPassiveClientEvents @($runnerReady, $ordinaryFailure) 2 -Ordinary } catch { $_.Exception.Message }
    Assert ($failureText.Contains('"nativeState":"FAILED"') -and $failureText.Contains('"armedWrites":3') -and
        $failureText.Contains('"acceptedWrites":2') -and $failureText.Contains('"failureStage":"write-value"') -and
        !$failureText.Contains('synthetic-private') -and !$failureText.Contains('wireWrites') -and
        !$failureText.Contains('completedWrites') -and !$failureText.Contains('createdGmButtons')) 'Runner failure did not safely project bounded progress'
    $diagnostic = @(Format-IsolatedOrdinaryRecordedRunnerEvidence @($runnerReady, $ordinaryFailure)) -join ' '
    Assert ($diagnostic.Contains('Runner recorded readiness.') -and $diagnostic.Contains($failureText) -and
        !$diagnostic.Contains('synthetic-private')) 'Host failure diagnostics omitted or leaked recorded runner evidence'
    $diagnostic = @(Format-IsolatedOrdinaryRecordedRunnerEvidence @($runnerReady, $appliedRunner, $ordinaryFailure)) -join ' '
    Assert ($diagnostic.Contains('Runner recorded application.') -and $diagnostic.Contains('"wireWrites":23') -and
        $diagnostic.Contains($failureText)) 'Host failure diagnostics omitted recorded runner application'
    Assert ((Format-IsolatedOrdinaryRecordedRunnerEvidence @($runnerReady, $ordinaryFailure, $ordinaryFailure)) -ceq
        'Recorded runner evidence was malformed.') 'Malformed multiple runner failures were accepted for diagnostics'
    $hostFailureReport = Join-Path $testRoot 'synthetic-d-host-failure.jsonl'
    $runnerFailureReport = Join-Path $testRoot 'synthetic-d-runner-failure.jsonl'
    [IO.File]::WriteAllText($hostFailureReport, "{`"type`":`"failure`",`"reason`":`"runner write rejected before forwarding`"}`n")
    $runnerJson = @($runnerReady, $ordinaryFailure) | ForEach-Object { ConvertTo-Json -InputObject $_ -Compress -Depth 6 }
    [IO.File]::WriteAllText($runnerFailureReport, ($runnerJson -join "`n") + "`n")
    $failedSession = [pscustomobject]@{ Host = [pscustomobject]@{ Process = [pscustomobject]@{ HasExited = $false } }
        HostReport = $hostFailureReport; ClientReport = $runnerFailureReport }
    $diagnostic = (& {
        try { Wait-IsolatedOrdinaryPhase $failedSession 5 2 1 'Connected' -Runner }
        catch { $_.Exception.Message }
    } 6>&1 | Out-String -Width 4096)
    Assert ($diagnostic.Contains('Isolated ordinary host reported runner write rejected before forwarding.') -and
        $diagnostic.Contains('Runner recorded readiness.') -and $diagnostic.Contains($failureText) -and
        !$diagnostic.Contains('synthetic-private')) 'Host phase failure masked runner evidence or replaced the primary failure'
    $partialReport = Join-Path $testRoot 'synthetic-ordinary-partial.jsonl'
    [IO.File]::WriteAllText($partialReport, ('{"type":"starting"}' + "`n{"))
    Assert (@(Read-IsolatedOrdinaryReport $partialReport).Count -eq 1) 'Incomplete in-flight host record was treated as complete'
    Assert-Rejected { Read-IsolatedOrdinaryReport $partialReport -Complete } 'Incomplete terminal host report was accepted'
    [IO.File]::WriteAllText($partialReport, ('x' * 131073))
    Assert-Rejected { Read-IsolatedOrdinaryReport $partialReport } 'Oversize ordinary host report was accepted'
    [IO.File]::WriteAllText($partialReport, ('x' * 16385))
    Assert-Rejected { Read-IsolatedOrdinaryReport $partialReport -Client } 'Oversize ordinary writer report was accepted'
    Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner
    foreach ($field in @('nativeFinished', 'registered', 'nativeFlagFalse')) {
        $appliedRunner.$field = 'true'
        Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner } 'An untyped runner verification flag was accepted'
        $appliedRunner.$field = $true
    }
    $appliedRunner.uncertain = $true
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner } 'Uncertain runner completion was accepted'
    $appliedRunner.uncertain = $false
    $appliedRunner.effects.reusedGmButtons = 49
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner } 'Incomplete local runner button inventory was accepted'
    $appliedRunner.effects.createdGmButtons = 1
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner } 'Unexpected new runner button was accepted'
    $appliedRunner.effects.createdGmButtons = 0
    $appliedRunner.effects.reusedGmButtons = 50
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner $ordinaryRecords -Pursuit } 'Missing pursuit writer evidence accepted'
    $appliedRunner | Add-Member -NotePropertyName pursuitMapVerified -NotePropertyValue $true
    $appliedRunner | Add-Member -NotePropertyName registrationVerified -NotePropertyValue $true
    $writerCounts = [ordered]@{}
    foreach ($stage in @('ARMED', 'NOTIFICATION_PAIRED', 'NOTIFICATION_ACCEPTED', 'ENCODER_ENTERED', 'FRAME_OBSERVED',
            'EXACT_NOTIFICATION', 'EXACT_BASELINE', 'DELEGATE_ENTERED', 'DELEGATE_RETURNED', 'COMMAND_RETURNED', 'SCRIPT_WRITE_COMPLETED')) {
        $writerCounts[$stage] = 23
    }
    $writerRows = @(for ($index = 1; $index -le 23; $index++) {
        [pscustomobject]@{ ordinal = $index; property = $properties[$index-1]; stage = 'SCRIPT_WRITE_COMPLETED'; typedComparison = 'equal' }
    })
    $appliedRunner | Add-Member -NotePropertyName writeEvidence -NotePropertyValue ([pscustomobject]@{
        counts = [pscustomobject]$writerCounts; writes = $writerRows; localWritesComplete = $true; serverWritePossible = $true })
    Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner $ordinaryRecords -Pursuit
    $appliedRunner.registrationVerified = 'true'
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner $ordinaryRecords -Pursuit } 'Untyped pursuit registration was accepted'
    $appliedRunner.registrationVerified = $true
    $writerRows[1].property = $properties[2]; $writerRows[2].property = $properties[1]
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner $ordinaryRecords -Pursuit } 'Different writer and host property order accepted'
    $writerRows[1].property = $properties[1]; $writerRows[2].property = $properties[2]
    $hostWrites[1].sameValueBefore = $false
    Assert-Rejected { Assert-IsolatedOrdinaryRunnerApplied $ready $appliedRunner $ordinaryRecords -Pursuit } 'Changed native preimage accepted'
    $hostWrites[1].sameValueBefore = $true
    $settled.gameDataSha256 = $digest
    Assert-IsolatedOrdinarySettlement $ready $baseline $settled $verified
    $settled.normalizedGameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedOrdinarySettlement $ready $baseline $settled $verified } 'Changed normalized runner settlement was accepted'
    $settled.normalizedGameDataSha256 = $dataDigest
    $settled.gmButtons++
    Assert-Rejected { Assert-IsolatedOrdinarySettlement $ready $baseline $settled $verified } 'Changed host button inventory was accepted after runner execution'
    $settled.gmButtons--
    $verified.normalizedGameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedOrdinarySettlement $ready $baseline $settled $verified } 'Changed host datastore was accepted after runner departure'
    $verified.normalizedGameDataSha256 = $dataDigest
    $observerReady | Add-Member -NotePropertyName nativeGameDataSha256 -NotePropertyValue $dataDigest
    $admitted.wireGameDataSha256 = $digest
    $observerReady.wireGameDataSha256 = $digest
    Assert-IsolatedOrdinaryObserverReady $ready $settled $admitted $observerReady
    Assert-Rejected { Assert-IsolatedPassiveClientReady $ready $admitted $observerReady } 'Earlier passive observation accepted a raw digest difference'
    $observerReady.wireGameDataSha256 = $dataDigest
    Assert-Rejected { Assert-IsolatedOrdinaryObserverReady $ready $settled $admitted $observerReady } 'Fresh observer mismatched transfer digest was accepted'
    $observerReady.wireGameDataSha256 = $digest
    foreach ($bad in @($null, $digest, 'private text')) {
        $observerReady.nativeGameDataSha256 = $bad
        Assert-Rejected { Assert-IsolatedOrdinaryObserverReady $ready $settled $admitted $observerReady } 'Fresh observer invalid or changed native datastore was accepted'
    }
    $observerReady.nativeGameDataSha256 = @($dataDigest)
    Assert-Rejected { Assert-IsolatedOrdinaryObserverReady $ready $settled $admitted $observerReady } 'Fresh observer nonstring native datastore digest was accepted'
    $observerReady.nativeGameDataSha256 = $dataDigest
    $admitted.wireGameDataSha256 = $dataDigest
    $observerReady.wireGameDataSha256 = $dataDigest
    Assert-Rejected { Assert-IsolatedOrdinaryObserverReady $ready $settled $admitted $observerReady -Pursuit } 'Pursuit observer accepted without map verification'
    $observerReady | Add-Member -NotePropertyName pursuitMapVerified -NotePropertyValue $true
    Assert-IsolatedOrdinaryObserverReady $ready $settled $admitted $observerReady -Pursuit
    $profileHost = [pscustomobject]@{ Root = $testRoot; Copy = (Join-Path $testRoot 'pf2eTestCampaign.cmpgn')
        Hash = 'C99178C802E938EDDB5A75940EF7DEEDA1C49C686DC35C86B9323EE0BAE8EF84'; FixtureProfile = $null }
    $profileRunner = New-IsolatedEmptyStage $temporary
    $profileObserver = New-IsolatedEmptyStage $temporary
    try {
        Set-IsolatedOrdinaryClientProfiles $profileHost $profileRunner $profileObserver
        Assert (!$profileRunner.PSObject.Properties['FixtureProfile'] -and !$profileObserver.PSObject.Properties['FixtureProfile']) 'Historic ordinary stages acquired a pursuit profile'
        Assert-Rejected { Set-IsolatedOrdinaryClientProfiles $profileHost $profileRunner $profileObserver -Pursuit } 'Unpinned host granted pursuit client profiles'
        Enable-IsolatedPursuitProfile $profileHost
        Assert-Rejected { Set-IsolatedOrdinaryClientProfiles $profileHost $profileRunner $profileObserver } 'Pursuit profile was used without explicit selection'
        Assert-Rejected { Set-IsolatedOrdinaryClientProfiles $profileHost $profileRunner $profileRunner -Pursuit } 'Shared runner and observer stage was accepted'
        Set-IsolatedOrdinaryClientProfiles $profileHost $profileRunner $profileObserver -Pursuit
        Assert ($profileRunner.FixtureProfile -ceq 'pf2e-pursuit' -and $profileObserver.FixtureProfile -ceq 'pf2e-pursuit') 'Explicit pursuit profile was lost on the separate client stages'
        Assert-Rejected { Set-IsolatedOrdinaryClientProfiles $profileHost $profileRunner $profileObserver -Pursuit } 'Repeated profile setup was accepted'
    } finally {
        Remove-IsolatedCampaignStage $profileRunner.Root $profileRunner.Parent
        Remove-IsolatedCampaignStage $profileObserver.Root $profileObserver.Parent
    }
    Assert-IsolatedTransitionRecord (ConvertFrom-Json -InputObject (ConvertTo-Json -InputObject $transition -Depth 5)) 'pf2eTestCampaign.cmpgn'
    $fogOutput = (Write-IsolatedTransitionEvidence $transition 6>&1 | Out-String -Width 4096)
    Assert ($fogOutput.Contains('source: active=3, orphan=4') -and $fogOutput.Contains('active SHA-256=' + $fogEvidence.sourceActiveDigest) -and
        $fogOutput.Contains('sourceToPersonal: missing=0, added=0, changed=2') -and $fogOutput.Contains('verified=True')) 'Expected fog summary was omitted'
    $transition.fogEvidence = $null
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Missing fog evidence was accepted'
    $transition.fogEvidence = 'private text'
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'A non-object fog evidence field was accepted'
    $transition.fogEvidence = $fogEvidence.PSObject.Copy()
    $transition.fogEvidence | Add-Member -NotePropertyName 'unexpected' -NotePropertyValue 'private text'
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Extra fog evidence properties were accepted'
    $transition.fogEvidence.PSObject.Properties.Remove('identitiesAligned')
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'An unknown substitute fog evidence field was accepted'
    $transition.fogEvidence = $fogEvidence
    foreach ($badCount in @(-1, 1.5, '1', $true, $null)) {
        $fogEvidence.sourceActiveCount = $badCount
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'An invalid fog evidence count was accepted'
    }
    $fogEvidence.sourceActiveCount = 3
    $validDigest = $fogEvidence.sourceActiveDigest
    foreach ($badDigest in @(('a' * 63), ('A' * 64), 'private text', "$validDigest`n")) {
        $fogEvidence.sourceActiveDigest = $badDigest
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'An invalid fog evidence digest was accepted'
    }
    $fogEvidence.sourceActiveDigest = $validDigest
    $fogEvidence.identitiesAligned = 'true'
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'A non-boolean fog evidence flag was accepted'
    $fogEvidence.identitiesAligned = $true
    $fogEvidence.activeHistoryPolicyFailureCount = 1
    $transition.accepted = $false
    $rejectedOutput = (& {
        try { Assert-IsolatedHostReportHealthy $records 'pf2eTestCampaign.cmpgn' }
        catch { $_.Exception.Message }
    } 6>&1 | Out-String -Width 4096)
    Assert ($rejectedOutput.Contains('active policy failures=1') -and
        $rejectedOutput.Contains('The host rejected the loaded-to-host campaign transition')) 'Rejected transition omitted the validated fog summary'
    $transition.accepted = $true
    $fogEvidence.activeHistoryPolicyFailureCount = 0
    $reviewedFog = $fogEvidence.PSObject.Copy()
    $reviewedFog.sourceActiveDigest = 'd31dabb298481f398592b75f9bba89ffa330b1526c484049543fb7cdf76c5cda'
    $reviewedFog.personalActiveDigest = '22e0064a192a7c265d6d305075859921ca5c1df323562d31a7b0f0fbaaefc330'
    $reviewedFog.hostedActiveDigest = '96195ddcf97266ecc8cc3b5604a0f36a6675680a1ed19d854a0921fce58a45b8'
    $reviewedFog.personalExactRoundtripMatchCount = 3
    $reviewedFog.orphanPersonalChangedCount = 1
    $reviewedFog.sourceToHostedChangedCount = 1
    $transition.fogEvidence = $reviewedFog
    Assert ((Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn').type -ceq 'hostBaseline') 'Reviewed active history byte change was rejected'
    Assert-Rejected { Assert-IsolatedTransitionRecord $transition 'TestCampaign.cmpgn' } 'PF2E fog exception applied to the basic campaign'
    foreach ($field in @('sourceActiveDigest', 'personalActiveDigest', 'hostedActiveDigest')) {
        $valid = $reviewedFog.$field
        $reviewedFog.$field = 'f' * 64
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } "A different reviewed fog digest $field was accepted"
        $reviewedFog.$field = $valid
    }
    foreach ($field in @('identitiesAligned', 'orphanOmissionVerified', 'orphanCountMatches', 'orphanDigestMatches')) {
        $reviewedFog.$field = $false
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } "Reviewed fog change without $field was accepted"
        $reviewedFog.$field = $true
    }
    foreach ($field in @('sourceActiveCount', 'personalActiveCount', 'hostedActiveCount', 'sourceToHostedChangedCount',
        'sourceToPersonalChangedCount', 'personalToHostedChangedCount', 'personalExactSourceMatchCount',
        'personalExactRoundtripMatchCount', 'sourceOrphanCount', 'personalOrphanCount', 'hostedOrphanCount', 'expectedOrphanCount',
        'personalExactRoundtripMismatchCount', 'personalRoundtripErrorCount', 'orphanPersonalMissingCount',
        'orphanPersonalChangedCount', 'orphanPersonalRoundtripMismatchCount', 'orphanPersonalRoundtripErrorCount',
        'orphanHostedRetainedCount', 'personalUnexpectedOrphanCount', 'hostedUnexpectedOrphanCount')) {
        $valid = $reviewedFog.$field
        $reviewedFog.$field = $valid + 1
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } "Inconsistent reviewed fog count $field was accepted"
        $reviewedFog.$field = $valid
    }
    $reviewedFog.sourceToHostedChangedCount = 0
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'A different source and hosted digest without a reported history change was accepted'
    $reviewedFog.sourceToHostedChangedCount = 1
    foreach ($evidence in @($fogEvidence, $reviewedFog)) {
        $transition.fogEvidence = $evidence
        foreach ($field in @('sourcePersonalAssociationMismatchCount', 'sourceToPersonalMissingCount', 'sourceToPersonalAddedCount',
            'personalToHostedMissingCount', 'personalToHostedAddedCount', 'sourceToHostedMissingCount', 'sourceToHostedAddedCount',
            'activeHistoryPolicyFailureCount', 'unassociatedHistoryPolicyFailureCount', 'orphanPersonalMappedCount',
            'orphanHostedReusedCount', 'hostedStaleKeyCount', 'hostedNewUnassociatedKeyCount', 'hostedOldUnassociatedKeyReusedCount')) {
            $evidence.$field = 1
            Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } "Accepted transition reported fog failure $field"
            $evidence.$field = 0
        }
    }
    $transition.fogEvidence = $fogEvidence
    $fogEvidence.sourceToHostedChangedCount = 1
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Unpinned active history byte change was accepted'
    $fogEvidence.sourceToHostedChangedCount = 0
    Assert (Test-IsolatedApprovedTransitionPath 'campaign.zones[].tokens[].last_path.presence' 'TestCampaign.cmpgn') 'A basic path was not recognized'
    Assert (Test-IsolatedApprovedTransitionPath 'campaign.zones[].topology.path.segments[].move_to.point_0.x' 'pf2eTestCampaign.cmpgn') 'A reviewed PF2E topology path was not recognized'
    Assert (!(Test-IsolatedApprovedTransitionPath 'campaign.zones[].topology.path.segments[].move_to.point_0.x' 'TestCampaign.cmpgn')) 'A PF2E-specific path was accepted for the basic campaign'
    Assert (!(Test-IsolatedApprovedTransitionPath 'campaign.zones[].exposed_area.path.segments[].move_to.point_0.x' 'pf2eTestCampaign.cmpgn')) 'An unreviewed area path was accepted'
    Assert-Rejected { Assert-IsolatedHostReportHealthy ($records + $deferred) 'pf2eTestCampaign.cmpgn' } 'A duplicate deferred self-call was accepted'
    Assert-Rejected { Assert-IsolatedHostReportHealthy $records 'TestCampaign.cmpgn' } 'A plain campaign accepted an unexpected PF2E deferred self-call'
    Assert-Rejected { Assert-IsolatedHostReportHealthy ($records + [pscustomobject]@{ type = 'blockedPeer' }) 'pf2eTestCampaign.cmpgn' } 'An unexpected peer was accepted'
    Assert-Rejected { Assert-IsolatedHostReportHealthy ($records + [pscustomobject]@{ type = 'baselineMismatch'; changedFields = @('campaignSha256') }) 'pf2eTestCampaign.cmpgn' } 'Reported baseline mismatch was accepted'
    Assert-Rejected { Assert-IsolatedHostReportHealthy ($records + $flag) 'pf2eTestCampaign.cmpgn' } 'An extra initialization flag was accepted'
    Assert-Rejected { Assert-IsolatedReadinessEvidence ($records | Where-Object type -cne 'hostTransition') $stageHash 'pf2eTestCampaign.cmpgn' } 'A missing transition was accepted'
    Assert-Rejected { Assert-IsolatedReadinessEvidence ($records + $transition) $stageHash 'pf2eTestCampaign.cmpgn' } 'A duplicate transition was accepted'
    Assert-Rejected { Assert-IsolatedReadinessEvidence (@($records | Where-Object type -cne 'hostTransition') + $transition) $stageHash 'pf2eTestCampaign.cmpgn' } 'A transition reported after readiness was accepted'
    foreach ($field in @('campaignIdentityPreserved', 'zoneIdentityOrderPreserved', 'tokenIdentitiesPreserved',
        'currentCoordinatesPreserved', 'initiativePreserved', 'dataAndCountersPreserved', 'copySemanticsPreserved')) {
        $transition.$field = $false
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } "An accepted transition with false $field was accepted"
        $transition.$field = $true
    }
    $validDifferences = $transition.differences
    foreach ($badDifference in @(
        [pscustomobject]@{ fieldPath = 'private name'; differenceCount = 2 },
        [pscustomobject]@{ fieldPath = 'campaign.zones[].tokens[].last_path.presence'; differenceCount = 0 },
        [pscustomobject]@{ fieldPath = 'campaign.zones[].tokens[].last_path.presence'; differenceCount = '2' }
    )) {
        $transition.differences = @($badDifference)
        Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Malformed transition differences were accepted'
    }
    $transition.differences = $validDifferences + $validDifferences
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Duplicate transition field paths were accepted'
    $transition.differences = $validDifferences
    $transition.differences = @([pscustomobject]@{ fieldPath = 'campaign.zones[].tokens[].x'; differenceCount = 1 })
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'An accepted transition with a current coordinate difference was accepted'
    $transition.differences = $validDifferences
    $transition.unexpectedFieldPaths = @('campaign.zones[].tokens[].x')
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'An accepted transition with unexpected paths was accepted'
    $transition.unexpectedFieldPaths = @()
    $transition.semanticFailures = @('campaign.zones[].tokens[].notes')
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'An accepted transition with reported semantic failures was accepted'
    $transition.semanticFailures = @()
    $transition.differences = @()
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Different digests without a reported reason were accepted'
    $transition.tokenOrderingOnly = $true
    Assert ((Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn').type -ceq 'hostBaseline') 'Ordering-only digest change was rejected'
    $transition.differences = $validDifferences
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Ordering-only change with additional differences was accepted'
    $transition.tokenOrderingOnly = $false
    $transition.accepted = 'true'
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'A string in place of boolean acceptance was accepted'
    $transition.accepted = $false
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'A rejected transition was accepted'
    $transition.accepted = $true
    $loaded.campaignSha256 = $dataDigest
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Mismatched loaded and hosted state was accepted'
    $loaded.campaignSha256 = $transition.loadedCampaignSha256
    $loaded.gameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Changed game data across the host transition was accepted'
    $loaded.gameDataSha256 = $dataDigest
    $loaded.completedCallbacks++
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Changed callback count across the host transition was accepted'
    $loaded.completedCallbacks--
    $ready.gameDataSha256 = $digest
    Assert-Rejected { Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn' } 'Mismatched readiness digests were accepted'
    $ready.gameDataSha256 = $dataDigest
    $final = $baseline.PSObject.Copy()
    $final.type = 'finalBaseline'
    $complete = $records + @($final, [pscustomobject]@{ type = 'shutdown' })
    Assert-IsolatedCompletionEvidence $complete $stageHash 'pf2eTestCampaign.cmpgn' $baseline
    $final.campaignSha256 = $loaded.campaignSha256
    Assert-Rejected { Assert-IsolatedCompletionEvidence $complete $stageHash 'pf2eTestCampaign.cmpgn' $baseline } 'A final snapshot reverting to the loaded campaign was accepted'
    $final.campaignSha256 = $digest
    $final.gmButtons++
    Assert-Rejected { Assert-IsolatedCompletionEvidence $complete $stageHash 'pf2eTestCampaign.cmpgn' $baseline } 'Changed final macro count was accepted'
    $final.gmButtons--
    Assert-Rejected { Assert-IsolatedCompletionEvidence ($complete + $flag) $stageHash 'pf2eTestCampaign.cmpgn' $baseline } 'An extra final initialization flag was accepted'

    $loaded.campaignSha256 = $digest
    $transition.loadedCampaignSha256 = $digest
    $transition.differences = @()
    Assert ((Assert-IsolatedReadinessEvidence $records $stageHash 'pf2eTestCampaign.cmpgn').type -ceq 'hostBaseline') 'Identical loaded and hosted snapshots failed validation'

    Write-Host 'Isolated campaign offline staging and launcher helper checks passed.'
    $providedPaths = @($nativeBuildPaths.Values | Where-Object { ![string]::IsNullOrWhiteSpace($_) })
    if ($providedPaths.Count) {
        if ($providedPaths.Count -ne 3) { throw 'Supply all three native build paths to run the Java tests' }
        $builder = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
        $hostBuild = & $builder @nativeBuildPaths
        if ($DesktopCheck) {
            Invoke-IsolatedJavaTest $hostBuild 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @() 'desktopReady' $fixtures $temporary
            return
        }
        Invoke-IsolatedJavaTest $hostBuild 'host' 'net.rptools.maptool.headless.IsolationTests' @('host') 'PASS isolation host' $fixtures $temporary
        Invoke-IsolatedJavaTest $hostBuild 'offline' 'net.rptools.maptool.headless.IsolationTests' @('offline') 'PASS isolation offline' $fixtures $temporary
        Invoke-IsolatedJavaTest $hostBuild 'offline' 'net.rptools.maptool.headless.CampaignPreflightTests' @() 'CAMPAIGN_PREFLIGHT_SYNTHETIC_TESTS_OK' $fixtures $temporary
        Invoke-IsolatedJavaTest $hostBuild 'offline' 'net.rptools.maptool.headless.HostTransitionTests' @() 'HOST_TRANSITION_TESTS_OK' $fixtures $temporary
        Invoke-IsolatedJavaTest $hostBuild 'offline' 'net.rptools.maptool.isolatedhost.IsolatedHost$ObserverPolicyTests' @() 'PASS isolated observer wire policy' $fixtures $temporary
        Invoke-IsolatedJavaTest $hostBuild 'offline' 'net.rptools.maptool.headless.IsolatedPf2eWritesTests' @() 'PF2E_WRITES_TESTS_OK' $fixtures $temporary

        $rehearsalBuild = & $builder @nativeBuildPaths -Rehearsal
        Invoke-IsolatedJavaTest $rehearsalBuild 'client' 'net.rptools.maptool.headless.IsolationTests' @('client') 'PASS isolation client' $fixtures $temporary
        foreach ($scenario in @('pure', 'success', 'wrong-campaign', 'wrong-roster', 'bad-flag', 'bad-archive',
            'raw-write', 'local-write', 'raw-asset', 'late-write',
            'runner-before-grant', 'runner-raw-write', 'runner-unprepared-grant')) {
            Invoke-IsolatedJavaTest $rehearsalBuild 'client' 'net.rptools.maptool.headless.IsolatedPf2eClientTests' @($scenario) "PASS IsolatedPf2eClient $scenario" $fixtures $temporary
        }
        Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.Pf2eRehearsalTests' @() 'PF2E_REHEARSAL_SYNTHETIC_TESTS_OK' $fixtures $temporary
        Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.Pf2eMovementTests' @() 'PASS isolated pursuit movement prefixes' $fixtures $temporary
        Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.Pf2eFogTests' @() 'PASS offline native pursuit fog exposure' $fixtures $temporary
        foreach ($scenario in @('success', 'early-write', 'immediate-dispatch')) {
            Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.NativeRehearsalTests' @($scenario) "PASS native rehearsal $scenario" $fixtures $temporary
        }
        foreach ($scenario in @('same-bytes', 'permuted-object', 'changed-value', 'wrong-native-type',
            'wrong-target', 'notification-mismatch', 'pre-delegate-error', 'delegate-error')) {
            Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.SyntheticFirstWriteTests' @($scenario) "PASS synthetic first-write $scenario" $fixtures $temporary
        }
        Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.SyntheticTokenDeltaTests' @() 'PASS synthetic token setter boundaries' $fixtures $temporary
        Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.HostCopyCheckTests' @() 'HOST_COPY_CHECK_TESTS_OK' $fixtures $temporary
    }
    Assert (@(Get-ChildItem -LiteralPath $temporary -Force).Count -eq 0) 'Disposable session directories remain after tests'
} finally {
    if ($temporary -and (Test-Path -LiteralPath $temporary) -and @(Get-ChildItem -LiteralPath $temporary -Force).Count) {
        throw 'A disposable stage remains. The synthetic test directory has been retained.'
    }
    $owned = Get-Item -LiteralPath $testRoot -Force
    if ($owned.FullName -ceq $testRoot -and $owned.Parent.FullName -ceq $testParent -and
        $owned.Name -cmatch '^maptool-isolated-script-tests-[0-9a-f]{32}$') {
        Assert-PlainDirectory $testRoot
        Remove-Item -LiteralPath $testRoot -Recurse -Force
    } else { throw 'Refusing unsafe synthetic test cleanup' }
}
