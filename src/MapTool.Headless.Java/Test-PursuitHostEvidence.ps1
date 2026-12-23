# Socket-free validation of the ordinary host report contract.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'PursuitHostEvidence.ps1')

function New-EvidenceRecord($Values) { [pscustomobject]$Values }

function New-EvidenceDigest([int] $Value) { '{0:x64}' -f $Value }

function New-EvidenceWrites($Type) {
    New-EvidenceRecord @{ type = $Type; name = 'sixc-runner'; serverWriteCount = 23; desktopWriteCount = 23; importedWriteCount = 23 }
}

function New-EvidenceStage($Stage, $Index, $Property, $Hash) {
    $fields = @{ type = 'runnerWriteStage'; stage = $Stage; index = $Index; property = $Property
        wireSha256 = (New-EvidenceDigest $Hash); valueSha256 = (New-EvidenceDigest (100 + $Hash)) }
    if ($Stage -cin @('desktopAccepted', 'desktopImported')) { $fields.sameValueBefore = $true }
    if ($Stage -ceq 'desktopImported') {
        $fields.sameValueAfter = $true
        $fields.storeObjectReplaced = $true
    }
    New-EvidenceRecord $fields
}

function New-EvidenceAdmission($Name, $Session, $Campaign, $Store) {
    New-EvidenceRecord @{ type = 'clientAdmitted'; name = $Name; sessionNumber = $Session; role = 'GM'
        rosterCount = 2; normalizedWireGameDataSha256 = $Store; wireGameDataSha256 = (New-EvidenceDigest (400 + $Session))
        wireCampaignSha256 = $Campaign }
}

function New-EvidenceDeparture($Name, $Session) {
    $fields = @{ type = 'clientDeparted'; name = $Name; sessionNumber = $Session; rosterCount = 1; assetRequestCount = 1
        connectionClosed = $true; serverRosterRemoved = $true }
    if ($Session -eq 0) {
        $fields.serverWriteCount = 23
        $fields.desktopWriteCount = 23
        $fields.importedWriteCount = 23
    }
    New-EvidenceRecord $fields
}

function New-OrdinaryHostEvidence([switch] $Ahead) {
    $campaign = New-EvidenceDigest 300
    $store = New-EvidenceDigest 301
    New-EvidenceRecord @{ type = 'starting' }
    New-EvidenceRecord @{ type = 'ready'; campaignSha256 = $campaign; normalizedGameDataSha256 = $store }
    New-EvidenceRecord @{ type = 'admissionArmed'; name = 'sixc-runner' }
    New-EvidenceAdmission 'sixc-runner' 0 $campaign $store
    New-EvidenceRecord @{ type = 'runnerArmed'; name = 'sixc-runner' }
    $properties = @('image_dict') + @(Get-PursuitStaticProperties) + @('pz2e_glossary', 'pz2e_themes', 'pz2e_enabledSources')
    $sourceIndex = [array]::IndexOf($properties, 'pz2e_enabledSources') + 1
    for ($i = 1; $i -le 23; $i++) {
        $hash = if ($i -eq 23) { $sourceIndex } else { $i }
        New-EvidenceStage 'serverAccepted' $i $properties[$i-1] $hash
        if (!$Ahead) {
            New-EvidenceStage 'desktopAccepted' $i $properties[$i-1] $hash
            New-EvidenceStage 'desktopImported' $i $properties[$i-1] $hash
        }
    }
    if ($Ahead) {
        for ($i = 1; $i -le 23; $i++) {
            $hash = if ($i -eq 23) { $sourceIndex } else { $i }
            New-EvidenceStage 'desktopAccepted' $i $properties[$i-1] $hash
            New-EvidenceStage 'desktopImported' $i $properties[$i-1] $hash
        }
    }
    New-EvidenceWrites 'runnerWritesApplied'
    New-EvidenceDeparture 'sixc-runner' 0
    New-EvidenceRecord @{ type = 'runnerFinalBaseline'; campaignSha256 = $campaign; normalizedGameDataSha256 = $store }
    $verified = New-EvidenceWrites 'runnerWritesVerified'
    $verified | Add-Member -NotePropertyName normalizedGameDataSha256 -NotePropertyValue $store
    $verified | Add-Member -NotePropertyName initializationFlagFalse -NotePropertyValue $true
    $verified
    New-EvidenceRecord @{ type = 'admissionArmed'; name = 'sixc-observer' }
    New-EvidenceAdmission 'sixc-observer' 1 $campaign $store
    New-EvidenceDeparture 'sixc-observer' 1
    New-EvidenceRecord @{ type = 'finalBaseline'; campaignSha256 = $campaign; normalizedGameDataSha256 = $store }
    New-EvidenceRecord @{ type = 'shutdown'; admissionCount = 2; departureCount = 2; assetRequestCount = 2
        serverWriteCount = 23; desktopWriteCount = 23; importedWriteCount = 23 }
}

function Assert-RejectedEvidence($Records, [switch] $Complete) {
    $rejected = $false
    try { Assert-PursuitHostEvidence $Records -Complete:$Complete }
    catch { $rejected = $true }
    if (!$rejected) { throw 'Malformed ordinary host evidence was accepted' }
}

function Copy-OrdinaryHostEvidence($Records) {
    # Independent test mutations must preserve the original evidence fixture.
    foreach ($record in $Records) {
        ConvertFrom-Json (ConvertTo-Json -InputObject $record -Depth 8 -Compress)
    }
}

$valid = @(New-OrdinaryHostEvidence)
$ahead = @(New-OrdinaryHostEvidence -Ahead)
foreach ($evidence in @($valid, $ahead)) {
    Assert-PursuitHostEvidence @()
    for ($length = 1; $length -lt $evidence.Count; $length++) {
        $prefix = @($evidence | Select-Object -First $length)
        Assert-PursuitHostEvidence $prefix
        Assert-RejectedEvidence $prefix -Complete
    }
    Assert-PursuitHostEvidence $evidence -Complete
}

# Per-write receipt/identity mismatch, skipped import, and unobserved same-value replacement.
$invalid = @(Copy-OrdinaryHostEvidence $valid)
$invalid[5].index = 2
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
$invalid[6].wireSha256 = New-EvidenceDigest 900
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
$invalid[7].storeObjectReplaced = $false
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
$invalid[6].sameValueBefore = 'true'
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
$invalid[7].sameValueAfter = $false
Assert-RejectedEvidence $invalid
$invalid = @($valid | Where-Object { !($_.type -ceq 'runnerWriteStage' -and $_.stage -ceq 'desktopImported' -and $_.index -eq 1) })
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
($invalid | Where-Object { $_.type -ceq 'runnerWriteStage' -and $_.stage -ceq 'serverAccepted' -and $_.index -eq 3 }).property = 'pz2e_action'
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
($invalid | Where-Object { $_.type -ceq 'runnerWriteStage' -and $_.stage -ceq 'serverAccepted' -and $_.index -eq 23 }).valueSha256 = New-EvidenceDigest 900
Assert-RejectedEvidence $invalid

# Departure, settlement and a fresh observer are independent required checkpoints.
$invalid = @(Copy-OrdinaryHostEvidence $valid)
($invalid | Where-Object { $_.type -ceq 'clientDeparted' -and $_.name -ceq 'sixc-runner' }).connectionClosed = $false
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
($invalid | Where-Object type -ceq 'runnerFinalBaseline').normalizedGameDataSha256 = New-EvidenceDigest 900
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
($invalid | Where-Object { $_.type -ceq 'clientAdmitted' -and $_.name -ceq 'sixc-observer' }).sessionNumber = 0
Assert-RejectedEvidence $invalid
$invalid = @(Copy-OrdinaryHostEvidence $valid)
($invalid | Where-Object { $_.type -ceq 'clientAdmitted' -and $_.name -ceq 'sixc-observer' }).normalizedWireGameDataSha256 = New-EvidenceDigest 900
Assert-RejectedEvidence $invalid
$invalid = @($valid | Where-Object { $_.type -cne 'finalBaseline' })
Assert-RejectedEvidence $invalid -Complete

# Fatal evidence retains a validated partial prefix and bounded diagnostic metadata.
$secret = 'unexpected-unreviewed-content'
$failure = New-EvidenceRecord @{ type = 'runnerWriteRejected'; stage = 'server'; check = 'frame'; index = 2
    property = $secret; exactFrame = $false; reportedText = $secret }
$partial = @($valid | Select-Object -First 8) + @($failure)
Assert-RejectedEvidence $partial
$formatted = (Format-PursuitHostEvidence $partial) -join ' '
if ($formatted -cnotmatch 'server 1/23, desktop 1/23, imported 1/23' -or
    $formatted -cnotmatch 'exactFrame=False' -or $formatted.Contains($secret)) {
    throw 'Ordinary failure formatting lost verified progress or exposed unreviewed data'
}
Write-Host 'Pursuit host evidence tests passed.'
