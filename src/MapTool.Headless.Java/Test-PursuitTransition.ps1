# Socket-free synthetic validation of the pursuit-specific report gate.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2eOrdinary.ps1')

function Assert-PursuitRejected([scriptblock] $Action) {
    try { & $Action } catch { return }
    throw 'Unexpected acceptance of synthetic pursuit evidence'
}

$fog = [ordered]@{
    identitiesAligned = $true; orphanCountMatches = $true; orphanDigestMatches = $true
    orphanOmissionVerified = $true; pursuitGlobalVerified = $true; pursuitActiveVerified = $true
    sourceActiveDigest = '6550633e7a90beeab86373f066070feb1866f70263d3c79e5b2e5cbcdf15f325'
    personalActiveDigest = 'f8190f86886487f23bda5e051bc1695306b69bfef5517caf62a12730886cd731'
    hostedActiveDigest = '894b30edcd7fc6a175883d10e2398f47339fcd8eba547c36b9aac03744466e97'
    pursuitCampaignSha256 = 'c99178c802e938eddb5a75940ef7deeda1c49c686dc35c86b9323ee0bae8ef84'
    pursuitOrphanDigest = 'c82a25a16fb8b4ce531fbb26809deacc79f2e37f79e1ebe8c71078f3529c1654'
    pursuitGlobalSourceDigest = '98e78423f7adb7da1f31e04978a76db863cddb2c5aefef3179187b764ad1dd17'
    pursuitGlobalPersonalDigest = '69f55ca56e5b71a813775adc829318617995b16357df5c5e3d8d6f80b2142110'
    pursuitGlobalHostedDigest = '98e78423f7adb7da1f31e04978a76db863cddb2c5aefef3179187b764ad1dd17'
    sourceActiveCount = 3; personalActiveCount = 3; hostedActiveCount = 3
    sourceToPersonalChangedCount = 2; personalToHostedChangedCount = 2; sourceToHostedChangedCount = 2
    personalExactSourceMatchCount = 1; personalExactRoundtripMatchCount = 3
    sourceOrphanCount = 4; personalOrphanCount = 4; hostedOrphanCount = 0; expectedOrphanCount = 4
    orphanPersonalChangedCount = 1
}
foreach ($field in @('sourcePersonalAssociationMismatchCount', 'sourceToPersonalMissingCount', 'sourceToPersonalAddedCount',
        'personalToHostedMissingCount', 'personalToHostedAddedCount', 'sourceToHostedMissingCount', 'sourceToHostedAddedCount',
        'personalExactRoundtripMismatchCount', 'personalRoundtripErrorCount', 'activeHistoryPolicyFailureCount',
        'orphanPersonalMappedCount', 'orphanPersonalMissingCount', 'orphanPersonalRoundtripMismatchCount',
        'orphanPersonalRoundtripErrorCount', 'orphanHostedRetainedCount', 'orphanHostedReusedCount',
        'personalUnexpectedOrphanCount', 'hostedUnexpectedOrphanCount', 'hostedStaleKeyCount',
        'hostedNewUnassociatedKeyCount', 'hostedOldUnassociatedKeyReusedCount', 'unassociatedHistoryPolicyFailureCount')) {
    $fog[$field] = 0
}
$transition = [pscustomobject]@{
    type = 'hostTransition'; accepted = $true; tokenOrderingOnly = $false
    loadedCampaignSha256 = 'a' * 64; hostedCampaignSha256 = 'b' * 64
    campaignIdentityPreserved = $true; zoneIdentityOrderPreserved = $true; tokenIdentitiesPreserved = $true
    currentCoordinatesPreserved = $true; initiativePreserved = $true; dataAndCountersPreserved = $true; copySemanticsPreserved = $true
    unexpectedFieldPaths = @(); semanticFailures = @(); fogEvidence = [pscustomobject]$fog
    differences = @(
        [pscustomobject]@{fieldPath = 'campaign.zones[].exposed_area.path.segments[].move_to.point_0.x'; differenceCount = 41}
        [pscustomobject]@{fieldPath = 'campaign.zones[].exposed_area.path.segments[].move_to.point_0.y'; differenceCount = 41}
        [pscustomobject]@{fieldPath = 'campaign.zones[].exposed_area.path.segments[].move_to.presence'; differenceCount = 1017}
    )
}
$preflight = [pscustomobject]@{type = 'campaignPreflight'; sha256 = $fog.pursuitCampaignSha256}
$fixtureName = 'pf2eTestCampaign.cmpgn'
$profileName = 'pf2e-pursuit'
Assert-IsolatedHostReportHealthy @($preflight, $transition) $fixtureName $profileName
# A valid transition must pass through both supervisors before readiness.
$startupRecords = @($preflight, $transition)
$null = Get-IsolatedOrdinaryHostEvents $startupRecords 1 $profileName
Assert-IsolatedPassiveHostEvents $startupRecords 1 $profileName
Assert-PursuitRejected { Get-IsolatedOrdinaryHostEvents $startupRecords 1 }
Assert-PursuitRejected { Assert-IsolatedPassiveHostEvents $startupRecords 1 }
Assert-PursuitRejected { Assert-IsolatedHostReportHealthy @($preflight, $transition) $fixtureName }
Assert-PursuitRejected { Assert-IsolatedHostReportHealthy @($preflight, $transition) $fixtureName 'other' }
Assert-PursuitRejected { Assert-IsolatedHostReportHealthy @($preflight, $transition) 'TestCampaign.cmpgn' $profileName }
$preflight.sha256 = '0' * 64
Assert-PursuitRejected { Assert-IsolatedHostReportHealthy @($preflight, $transition) $fixtureName $profileName }
$preflight.sha256 = $fog.pursuitCampaignSha256

foreach ($field in @('personalActiveDigest', 'hostedActiveDigest', 'pursuitOrphanDigest', 'pursuitCampaignSha256',
        'pursuitGlobalPersonalDigest', 'pursuitGlobalHostedDigest')) {
    $saved = $transition.fogEvidence.$field
    $transition.fogEvidence.$field = '0' * 64
    Assert-PursuitRejected { Assert-IsolatedTransitionRecord $transition $fixtureName $profileName }
    $transition.fogEvidence.$field = $saved
}
$transition.differences[0].differenceCount++
Assert-PursuitRejected { Assert-IsolatedTransitionRecord $transition $fixtureName $profileName }
$transition.differences[0].differenceCount--
$transition.fogEvidence.pursuitGlobalVerified = $false
Assert-PursuitRejected { Assert-IsolatedTransitionRecord $transition $fixtureName $profileName }
$transition.fogEvidence.pursuitGlobalVerified = $true
Assert-IsolatedTransitionRecord $transition $fixtureName $profileName
Write-Host 'PURSUIT_TRANSITION_REPORT_TESTS_OK'
