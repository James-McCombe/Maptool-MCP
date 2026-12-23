# Only invented evidence. No Java client, server or campaign is opened.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'IsolatedRehearsalReport.ps1')

function Assert-PursuitReportRejected([string] $Report, [int] $ExitCode = 0, [switch] $Ordinary, [switch] $RoundTrip) {
    try {
        ConvertFrom-OrdinaryRehearsalReport $Report $ExitCode -PursuitGameplay:(!$Ordinary) -CampaignDtoRoundTrip:$RoundTrip | Out-Null
    } catch {
        $message = $_.Exception.Message
        if ($message.Contains('synthetic-private') -or
            !($message.StartsWith('Pursuit rehearsal stopped without verified completion.') -or
              $message.StartsWith('Ordinary rehearsal stopped without verified completion.') -or
              $message.StartsWith('Ordinary initialization result was malformed.'))) {
            throw 'Unexpected error or disclosure in pursuit evidence validation'
        }
        return
    }
    throw 'Invalid pursuit evidence accepted'
}

$example = [ordered]@{
    mode = 'pursuit'; outcome = 'pursuit-complete'; stage = 'complete'; nativeState = 'READY'; callbackPhase = 'complete'
    nativeFinished = $true; uncertain = $false; executionReady = $false; nativeInitializationFlagFalse = $true
    runtimeHealthy = $true; fixtureAttempts = 0; dispatchAttempts = 1; withheldUiDispatch = $true
    presentationObservations = 0; transportAlive = $false; effectsVerified = $true; campaignCopyUnchanged = $true
    effects = [ordered]@{
        verified = $true; failed = $false; begun = $true; failureStage = 'none'; acceptedWrites = 23
        completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
        createdGmButtons = 10; reusedGmButtons = 40; createdCampaignButtons = 1; reusedCampaignButtons = 0
    }
    pursuit = [ordered]@{
        campaignDtoRoundTrip = $false
        receiverFrames = 0; receiverGlobalMatches = 0; receiverHistoryMatches = 0
        receiverGlobalProjectionMatches = 0; receiverHistoryWireMatches = 0
        receiverGlobalBaselineOnlyMatches = 0; receiverGlobalDecodeOnlyMatches = 0
        phase = 'complete'; moves = 10; advances = 10; round = 4; tokenDeltas = 102; chats = 20; fogFrames = 6
        encodedGameplayFrames = 148
        verifiedStateFrames = 122
        moveCosts = @(40,25,25,25,25,40,25,25,25,25)
        moveSteps = @(8,5,5,5,5,8,5,5,5,5)
        moveStopReasons = @('budget','budget','budget','budget','budget','budget','budget','budget','budget','budget')
        moveDx = @(8,5,5,5,5,8,0,5,5,5)
        moveDy = @(0,0,0,0,0,0,-5,0,0,0)
        maskInput = 100; maskOutput = 98; maskComparisons = 400; maskOverlaps = 20
        lastExpected = 9; lastStarted = 9; lastApplied = 9; lastCompleted = 9; lastFailed = $false
    }
}
$json = ConvertTo-Json -InputObject $example -Depth 5 -Compress
$confirmed = ConvertFrom-OrdinaryRehearsalReport $json 0 -PursuitGameplay
if ($confirmed.pursuit.tokenDeltas -ne 102 -or $confirmed.pursuit.encodedGameplayFrames -ne 148 -or
    $confirmed.pursuit.verifiedStateFrames -ne 122) {
    throw 'Pursuit evidence incomplete'
}
Assert-PursuitReportRejected $json 1
Assert-PursuitReportRejected $json -Ordinary
$roundTrip = $json.Replace('"campaignDtoRoundTrip":false', '"campaignDtoRoundTrip":true')
Assert-PursuitReportRejected $roundTrip
$roundTrip = $roundTrip.Replace('"receiverFrames":0', '"receiverFrames":6')
Assert-PursuitReportRejected $roundTrip -RoundTrip
$roundTrip = $roundTrip.Replace('"receiverGlobalProjectionMatches":0', '"receiverGlobalProjectionMatches":2')
Assert-PursuitReportRejected $roundTrip -RoundTrip
$roundTrip = $roundTrip.Replace('"receiverHistoryWireMatches":0', '"receiverHistoryWireMatches":2')
ConvertFrom-OrdinaryRehearsalReport $roundTrip 0 -PursuitGameplay -CampaignDtoRoundTrip | Out-Null
Assert-PursuitReportRejected ($roundTrip.Replace('"receiverGlobalProjectionMatches":2', '"receiverGlobalProjectionMatches":1')) -RoundTrip
Assert-PursuitReportRejected ($roundTrip.Replace('"receiverHistoryWireMatches":2', '"receiverHistoryWireMatches":1')) -RoundTrip
Assert-PursuitReportRejected ($roundTrip.Replace('"receiverGlobalBaselineOnlyMatches":0', '"receiverGlobalBaselineOnlyMatches":3')) -RoundTrip
Assert-PursuitReportRejected ($roundTrip.Replace('"receiverGlobalDecodeOnlyMatches":0', '"receiverGlobalDecodeOnlyMatches":3')) -RoundTrip
Assert-PursuitReportRejected ($json.Replace('"receiverGlobalDecodeOnlyMatches":0', '"receiverGlobalDecodeOnlyMatches":1'))
foreach ($name in $example.pursuit.Keys) {
    $copy = ConvertFrom-Json -InputObject $json
    $copy.pursuit.$name = 'synthetic-private'
    Assert-PursuitReportRejected (ConvertTo-Json -InputObject $copy -Depth 5 -Compress)
    $copy.pursuit.PSObject.Properties.Remove($name)
    Assert-PursuitReportRejected (ConvertTo-Json -InputObject $copy -Depth 5 -Compress)
}
Assert-PursuitReportRejected ($json.Replace('"moves":10', '"moves":10,"moves":10'))
Assert-PursuitReportRejected ($json.Replace('"moves":10', '"moves":10,"extra":"synthetic-private"'))
Assert-PursuitReportRejected ($json.Replace('"round":4', '"round":3'))
Assert-PursuitReportRejected ($json.Replace('"tokenDeltas":102', '"tokenDeltas":101'))
Assert-PursuitReportRejected ($json.Replace('"chats":20', '"chats":19'))
Assert-PursuitReportRejected ($json.Replace('"fogFrames":6', '"fogFrames":5'))
Assert-PursuitReportRejected ($json.Replace('"encodedGameplayFrames":148', '"encodedGameplayFrames":147'))
Assert-PursuitReportRejected ($json.Replace('"encodedGameplayFrames":148', '"encodedGameplayFrames":149'))
Assert-PursuitReportRejected ($json.Replace('"verifiedStateFrames":122,', ''))
Assert-PursuitReportRejected ($json.Replace('"verifiedStateFrames":122', '"verifiedStateFrames":"122"'))
Assert-PursuitReportRejected ($json.Replace('"verifiedStateFrames":122', '"verifiedStateFrames":121'))
Assert-PursuitReportRejected ($json.Replace('"verifiedStateFrames":122', '"verifiedStateFrames":123'))
Assert-PursuitReportRejected ($json.Replace('"moveCosts":[40,', '"moveCosts":[45,'))
Assert-PursuitReportRejected ($json.Replace('"moveDx":[8,5,', '"moveDx":[8,4,'))
Assert-PursuitReportRejected ($json.Replace('"moveDy":[0,', '"moveDy":[8,'))
Assert-PursuitReportRejected ($json.Replace('"moveStopReasons":["budget",', '"moveStopReasons":["occupied",'))
# Seven steps at cost 40 allow two or three diagonals. At 35, a budget
# stop needs an odd diagonal count so the next step could cost ten.
$seven = $json.Replace('"moveSteps":[8,', '"moveSteps":[7,').Replace('"moveDx":[8,', '"moveDx":[7,')
foreach ($dy in @(2, -3)) {
    ConvertFrom-OrdinaryRehearsalReport ($seven.Replace('"moveDy":[0,', '"moveDy":[' + $dy + ',')) 0 -PursuitGameplay | Out-Null
}
Assert-PursuitReportRejected ($seven.Replace('"moveDy":[0,', '"moveDy":[-4,'))
$short = $seven.Replace('"moveCosts":[40,', '"moveCosts":[35,')
Assert-PursuitReportRejected $short
ConvertFrom-OrdinaryRehearsalReport ($short.Replace('"moveDy":[0,', '"moveDy":[1,')) 0 -PursuitGameplay | Out-Null
# Five diagonals cannot produce even displacement on either axis.
$five = $short.Replace('"moveSteps":[7,', '"moveSteps":[5,').Replace('"moveDx":[7,', '"moveDx":[2,')
Assert-PursuitReportRejected ($five.Replace('"moveDy":[0,', '"moveDy":[2,'))
ConvertFrom-OrdinaryRehearsalReport ($five.Replace('"moveDx":[2,', '"moveDx":[5,').Replace('"moveDy":[0,', '"moveDy":[5,')) 0 -PursuitGameplay | Out-Null
Assert-PursuitReportRejected ($json.Replace('"moveDy":[0,0,0,0,0,0,-5,0,0,0]', '"moveDy":[0,0,0,0,0,0,-5,0,0]'))
Assert-PursuitReportRejected ($json.Replace('"moveStopReasons":["budget",', '"moveStopReasons":["synthetic-private",'))
Assert-PursuitReportRejected ($json.Replace('"lastFailed":false', '"lastFailed":true'))
Assert-PursuitReportRejected ($json.Replace('"withheldUiDispatch":true', '"withheldUiDispatch":false'))
Assert-PursuitReportRejected ($json.Replace('"transportAlive":false', '"transportAlive":true'))
Assert-PursuitReportRejected ($json.Replace('"executionReady":false', '"executionReady":true'))
Assert-PursuitReportRejected '[{"synthetic-private":true}]'
$example.Remove('pursuit')
$example.mode = 'ordinary-initialization'
$example.outcome = 'ordinary-complete'
$ordinary = ConvertTo-Json -InputObject $example -Depth 5 -Compress
Assert-PursuitReportRejected $ordinary
ConvertFrom-OrdinaryRehearsalReport $ordinary 0 | Out-Null
Write-Host 'PASS isolated pursuit gameplay report validation'
