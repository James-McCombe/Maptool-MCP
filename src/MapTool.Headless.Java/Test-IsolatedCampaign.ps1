param(
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [switch] $DesktopCheck
)
$ErrorActionPreference = 'Stop'
$nativeBuildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')

function Assert([bool] $Condition, [string] $Message) {
    if (!$Condition) { throw $Message }
}

function Assert-Rejected([scriptblock] $Operation, [string] $Message) {
    $rejected = $false
    try { & $Operation | Out-Null } catch { $rejected = $true }
    Assert $rejected $Message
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
        $child = Start-IsolatedJava $Build $stage $Mode $MainClass $Arguments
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

    $report = Join-Path $testRoot 'synthetic-report.jsonl'
    [IO.File]::WriteAllText($report, "{`"type`":`"ready`",`"port`":41234}`n{`"type`":")
    $records = @(Read-IsolatedHostReport $report)
    Assert ($records.Count -eq 1 -and $records[0].type -ceq 'ready') 'A partial record disrupted the completed host report'
    Assert-Rejected { Read-IsolatedHostReport $report -Complete } 'An incomplete final report was accepted'
    [IO.File]::AppendAllText($report, "`"shutdown`"}`n")
    Assert (@(Read-IsolatedHostReport $report).Count -eq 2) 'The completed shutdown record was not read'
    [IO.File]::AppendAllText($report, "malformed`n")
    Assert-Rejected { Read-IsolatedHostReport $report } 'A malformed completed report was accepted'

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

        $rehearsalBuild = & $builder @nativeBuildPaths -Rehearsal
        Invoke-IsolatedJavaTest $rehearsalBuild 'rehearsal' 'net.rptools.maptool.headless.Pf2eRehearsalTests' @() 'PF2E_REHEARSAL_SYNTHETIC_TESTS_OK' $fixtures $temporary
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
