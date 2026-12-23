# Validate and project the untrusted child report. Only fixed labels, booleans and bounded counts leave this boundary.
function Select-OrdinaryRehearsalFields($Record, $Enums, $Booleans, $Counts) {
    $safe = [ordered]@{}
    if ($Record -isnot [pscustomobject]) { return $safe }
    $names = @($Record.PSObject.Properties | ForEach-Object Name)
    foreach ($name in $Enums.Keys) {
        if ($name -cnotin $names) { continue }
        $value = $Record.$name
        if ($value -is [string] -and $value -cin $Enums[$name]) { $safe[$name] = $value }
    }
    foreach ($name in $Booleans) {
        if ($name -cin $names -and $Record.$name -is [bool]) { $safe[$name] = $Record.$name }
    }
    foreach ($name in $Counts.Keys) {
        if ($name -cnotin $names) { continue }
        $value = $Record.$name
        if (($value -is [int] -or $value -is [long]) -and $value -ge 0 -and $value -le $Counts[$name]) {
            $safe[$name] = [int]$value
        }
    }
    return $safe
}

# Copy only bounded, relative movement evidence. All five arrays must describe
# the same verified moves before any entry is allowed into a diagnostic report.
function Select-PursuitMovementFields($Record, $Progress) {
    if ($Record -isnot [pscustomobject]) { return $false }
    $names = @($Record.PSObject.Properties | ForEach-Object Name)
    $fields = @('moveCosts', 'moveSteps', 'moveStopReasons', 'moveDx', 'moveDy')
    $count = $null
    foreach ($field in $fields) {
        if ($field -cnotin $names -or $Record.$field -isnot [array]) { return $false }
        if ($null -eq $count) { $count = $Record.$field.Count }
        if ($Record.$field.Count -ne $count -or $count -gt 10) { return $false }
    }
    for ($i = 0; $i -lt $count; $i++) {
        foreach ($field in @('moveCosts', 'moveSteps', 'moveDx', 'moveDy')) {
            $value = $Record.$field[$i]
            if ($value -isnot [int] -and $value -isnot [long]) { return $false }
        }
        $cost = $Record.moveCosts[$i]
        $steps = $Record.moveSteps[$i]
        $dx = $Record.moveDx[$i]
        $dy = $Record.moveDy[$i]
        $stop = $Record.moveStopReasons[$i]
        $budget = if ($i % 5 -eq 0) { 40 } else { 25 }
        if ($steps -lt 1 -or $steps -gt 8 -or $cost -lt (5 * $steps) -or
            $cost -gt $budget -or $cost % 5 -ne 0 -or $cost -gt (5 * ($steps + [math]::Floor($steps / 2))) -or
            $dx -lt -$steps -or $dx -gt $steps -or $dy -lt -$steps -or $dy -gt $steps -or
            ($dx -eq 0 -and $dy -eq 0) -or $stop -isnot [string] -or
            $stop -cnotin @('budget', 'adjacent', 'occupied') -or
            ($stop -ceq 'budget' -and $cost -lt ($budget - 5))) { return $false }
        # ONE_TWO_ONE charges five extra for every second diagonal. Only cardinal
        # steps change the parity of x + y, fixing the remaining odd diagonal.
        $x = [math]::Abs([int]$dx)
        $y = [math]::Abs([int]$dy)
        $diagonals = [int](2 * ($cost / 5 - $steps) + (($steps + $x + $y) % 2))
        if ($diagonals -gt $steps) { return $false }
        # Each axis already has one unit step per diagonal. Extra cardinal steps
        # must cover any shortfall or correct the parity on that axis.
        $needX = [math]::Max(($x - $diagonals), (($x + $diagonals) % 2))
        $needY = [math]::Max(($y - $diagonals), (($y + $diagonals) % 2))
        if ($needX + $needY -gt ($steps - $diagonals)) { return $false }
        # affordablePrefix only stops at an occupied cell if it is affordable.
        # With five left, only a double-cost diagonal can exhaust the budget.
        if (($stop -ceq 'occupied' -and $cost -eq $budget) -or
            ($stop -ceq 'budget' -and $cost -lt $budget -and $diagonals % 2 -eq 0)) { return $false }
        if ($i -eq 1 -and ($cost -ne 25 -or $steps -ne 5 -or $dx -ne 5 -or $dy -ne 0 -or $stop -cne 'budget')) { return $false }
        if ($i -eq 6 -and ($cost -ne 25 -or $steps -ne 5 -or $dx -ne 0 -or $dy -ne -5 -or $stop -cne 'budget')) { return $false }
    }
    foreach ($field in $fields) { $Progress[$field] = $Record.$field }
    return $count -eq 10
}

function ConvertFrom-OrdinaryRehearsalReport([string] $Json, [int] $ExitCode, [switch] $PursuitGameplay,
        [switch] $CampaignDtoRoundTrip) {
    if ($CampaignDtoRoundTrip -and !$PursuitGameplay) { throw 'The DTO round trip requires pursuit gameplay.' }
    if (!$Json -or $Json.Length -gt 16384 -or !$Json.TrimStart().StartsWith('{') -or !$Json.TrimEnd().EndsWith('}')) {
        throw 'Ordinary initialization result was malformed. Outcome uncertain.'
    }
    try { $record = ConvertFrom-Json -InputObject $Json -ErrorAction Stop }
    catch { throw 'Ordinary initialization result was malformed. Outcome uncertain.' }
    if ($record -isnot [pscustomobject]) { throw 'Ordinary initialization result was malformed. Outcome uncertain.' }
    $rootNames = @($record.PSObject.Properties | ForEach-Object Name)

    $phases = @('prepared', 'ordinary initialization preflight', 'register', 'sheets', 'data namespace lookup',
        'data namespace', 'create data namespace', 'data initial flag', 'data flag', 'create data flag', 'needs initialization',
        'first initialization required', 'JavaScript context', 'first initialization flag', 'onFirstInit JavaScript',
        'onFirstInit MTScript', 'onInit JavaScript', 'onInit MTScript', 'registration event', 'complete', 'other')
    $mode = if ($PursuitGameplay) { 'pursuit' } else { 'ordinary-initialization' }
    $success = if ($PursuitGameplay) { 'pursuit-complete' } else { 'ordinary-complete' }
    $safe = Select-OrdinaryRehearsalFields $record @{
        mode = $mode
        outcome = @($success, 'unexpected-result', 'failed', 'uncertain-timeout', 'preparation-timeout', 'preparation-failed')
        stage = @('guard', 'archive-preflight', 'passive-runtime', 'packed-campaign-read', 'passive-campaign-install',
            'adaptive-resource-order', 'static-library-preparation', 'ordinary-effects-baseline', 'ordinary-initialization',
            'ordinary-effects-verification', 'pursuit', 'ordinary-cleanup', 'complete')
        nativeState = @('PREPARED', 'INITIALIZING', 'READY', 'FAILED', 'STALE')
        callbackPhase = $phases
    } @('nativeFinished', 'uncertain', 'executionReady', 'nativeInitializationFlagFalse', 'runtimeHealthy',
        'withheldUiDispatch', 'transportAlive', 'effectsVerified', 'campaignCopyUnchanged') @{
        fixtureAttempts = 10000; dispatchAttempts = 10000; presentationObservations = 10000
    }
    $effectsRecord = $null
    if ('effects' -cin $rootNames) { $effectsRecord = $record.effects }
    $effects = Select-OrdinaryRehearsalFields $effectsRecord @{
        failureStage = @('none', 'begin', 'initial-data', 'initial-sources', 'before-write', 'write-order', 'accept-write',
            'write-target', 'write-value', 'source-restoration', 'after-write', 'self-call-order', 'self-call-target',
            'verification-order', 'final-data', 'campaign-preservation', 'initial-button-index', 'button-count',
            'unrelated-button', 'reused-button', 'created-button', 'button-index-counter')
    } @('begun', 'failed', 'verified') @{
        acceptedWrites = 23; completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
        createdGmButtons = 50; reusedGmButtons = 50; createdCampaignButtons = 1; reusedCampaignButtons = 1
    }
    if ($effects.Count) { $safe['effects'] = $effects }

    # Only reviewed implementation frames are meaningful enough to show. Never copy a source path or arbitrary symbol.
    $frames = @('none', 'net.rptools.maptool.headless.Pf2eRehearsal#require',
        'net.rptools.maptool.headless.Pf2eRehearsal#run', 'net.rptools.maptool.headless.Pf2eRehearsal#ordinaryInitialization',
        'net.rptools.maptool.headless.Pf2eRehearsal#settledData', 'net.rptools.maptool.headless.Pf2eEffects#require',
        'net.rptools.maptool.headless.Pf2eEffects#beforeWrite', 'net.rptools.maptool.headless.Pf2eEffects#acceptWrite',
        'net.rptools.maptool.headless.Pf2eEffects#verify', 'net.rptools.maptool.headless.NativeExecution#requirePrerequisites',
        'net.rptools.maptool.headless.NativeExecution#requireRuntimeContext', 'net.rptools.maptool.headless.NativeDispatch#dispatch',
        'net.rptools.maptool.headless.IsolatedNetworkGuard#checkPermission', 'net.rptools.maptool.headless.CampaignPreflight#verify')
    if (!$PursuitGameplay) {
        foreach ($method in @('Pf2eAdaptiveResourceOrder#require', 'Pf2eAdaptiveResourceOrder#derive',
                'Pf2eAdaptiveResourceOrder#resources', 'Pf2eAdaptiveResourceOrder#imageOrder', 'Pf2eAdaptiveResourceOrder#candidate',
                'Pf2eAdaptiveResourceOrder#aggregate', 'Pf2eAdaptiveResourceOrder#merge',
                'Pf2eAdaptiveResourceOrder#strictObject', 'Pf2eAdaptiveResourceOrder#object', 'Pf2eAdaptiveResourceOrder#nativeValue',
                'PursuitResourceOrder#require', 'PursuitResourceOrder$Order#checkedOrder', 'PursuitResourceOrder#requireAdaptiveSetup',
                'PursuitResourceOrder#adaptiveOrderObserved', 'Pf2eRehearsal#addAdaptiveEvidence',
                'Pf2eFrameTransfer#require', 'Pf2eFrameTransfer#read', 'Pf2eFrameTransfer#verifyTransition')) {
            $frames += "net.rptools.maptool.headless.$method"
        }
    }
    if ($PursuitGameplay) {
        foreach ($method in @('Pf2ePursuit#begin', 'Pf2ePursuit#context', 'Pf2ePursuit#perform', 'Pf2ePursuit#verify',
                'Pf2ePursuit#move', 'Pf2ePursuit#advance', 'Pf2ePursuit#requireCallback', 'Pf2ePursuit#message',
                'Pf2ePursuit#updateInitiative', 'Pf2ePursuit#updateTokenProperty', 'Pf2eTurns#roster',
                'Pf2eTurns#linked', 'Pf2eTurns#resolve', 'Pf2eTurns#effects', 'Pf2eMovement#plan', 'Pf2eMovement$Planner#preview',
                'Pf2eMovement$Planner#pursue', 'Pf2eFog#project', 'Pf2eFog#apply', 'Pf2eFog#validateVisibilityInputs',
                'NativeTokenDeltas#apply', 'NativeTokenDeltas#requireCompleted', 'NativeTokenDeltas$Scope#requireCurrent',
                'NativeTokenDeltas$Scope#requireModel', 'NativeTopology$Budget#checkPath', 'NativeTopology$Budget#addPairs',
                'Pf2eMaskBudget#check', 'Pf2eMaskBudget#checkLayer', 'Pf2eMaskBudget#scan', 'Pf2ePursuit#checkHistory',
                'Pf2eFogReceiver#replay', 'Pf2eFogReceiver#verify', 'Pf2eFogReceiver#apply',
                'Pf2eGameplayEncoder#requireFixture', 'Pf2eGameplayEncoder#encode', 'Pf2eGameplayEncoder#put',
                'Pf2eGameplayEncoder#fog', 'Pf2eGameplayEncoder#chat', 'Pf2eGameplayEncoder#delta',
                'Pf2eGameplayEncoder#initiative', 'Pf2eGameplayEncoder$Capture#verify', 'Pf2eGameplayEncoder$Capture#sendMessage',
                'Pf2eGameplayReceiver#requireOffline', 'Pf2eGameplayReceiver#verify', 'Pf2eGameplayReceiver#checkOrder',
                'Pf2eGameplayReceiver#replay', 'Pf2eGameplayReceiver#put', 'Pf2eGameplayReceiver#delta',
                'Pf2eGameplayReceiver#initiative', 'Pf2eGameplayReceiver#checkList',
                'NativeTopology#maskPolygons', 'NativeTopology#transformMask', 'Pf2eFog#visible', 'Pf2eFog#histories')) {
            $frames += "net.rptools.maptool.headless.$method"
        }
    }
    $preparationEnums = @{
        transferState = @('not-started', 'requested', 'receiving', 'verifying', 'ready', 'failed', 'cancelled', 'expired', 'other')
        transferReason = @('none', 'timeout', 'request failed', 'invalid asset header', 'invalid asset chunk',
            'asset storage unavailable', 'server asset unavailable', 'asset or archive verification failed', 'cancelled',
            'advertised identity changed', 'advertised identity changed or session closed', 'other')
        boundary = @('process deadline exceeded', 'preparation deadline exceeded', 'transfer did not reach verified readiness', 'preparation exception')
    }
    $failureEnums = @{
        phase = $phases + @('static-library-preparation')
        class = @('library-preparation', 'other', 'java.lang.IllegalStateException', 'java.lang.IllegalArgumentException',
            'java.lang.RuntimeException', 'java.lang.SecurityException', 'java.lang.NullPointerException',
            'java.lang.UnsupportedOperationException', 'java.lang.AssertionError', 'java.util.concurrent.ExecutionException',
            'java.util.concurrent.TimeoutException', 'java.lang.InterruptedException', 'java.io.IOException',
            'net.rptools.parser.ParserException', 'com.google.gson.JsonParseException')
        firstApplicationFrame = $frames
    }
    $failureEnums += $preparationEnums
    if ($PursuitGameplay) {
        $failureEnums.class += @('net.rptools.maptool.headless.NativeTopology$WorkLimit',
            'net.rptools.maptool.headless.NativeTopology$InvalidGeometry', 'java.lang.OutOfMemoryError',
            'java.awt.HeadlessException', 'java.lang.ExceptionInInitializerError', 'java.lang.ClassCastException',
            'java.lang.IndexOutOfBoundsException', 'org.locationtech.jts.geom.TopologyException',
            'java.lang.NoClassDefFoundError', 'java.lang.ArithmeticException', 'java.util.NoSuchElementException')
    }
    $preparationBooleans = @('archiveFullyReceived', 'nativeLibraryPrepared')
    $failureRecord = $null
    if ('failure' -cin $rootNames) { $failureRecord = $record.failure }
    $failure = Select-OrdinaryRehearsalFields $failureRecord $failureEnums $preparationBooleans @{
        firstApplicationLine = 100000; fogLine = 10000
    }
    if (!$failure.firstApplicationFrame -or $failure.firstApplicationFrame -ceq 'none') { $failure.Remove('firstApplicationLine') }
    if ($failureRecord -is [pscustomobject] -and 'preparation' -cin @($failureRecord.PSObject.Properties | ForEach-Object Name)) {
        $preparation = Select-OrdinaryRehearsalFields $failureRecord.preparation $failureEnums $preparationBooleans @{}
        if ($preparation.Count) { $failure['preparation'] = $preparation }
    }
    if ($failure.Count) { $safe['failure'] = $failure }

    $expected = @{
        mode = $mode; outcome = $success; stage = 'complete'; nativeState = 'READY'; callbackPhase = 'complete'
        nativeFinished = $true; uncertain = $false; executionReady = $false; nativeInitializationFlagFalse = $true
        runtimeHealthy = $true; fixtureAttempts = 0; dispatchAttempts = 1; withheldUiDispatch = $true
        presentationObservations = 0; transportAlive = $false; effectsVerified = $true; campaignCopyUnchanged = $true
    }
    $expectedEffects = @{
        verified = $true; failed = $false; begun = $true; failureStage = 'none'; acceptedWrites = 23
        completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
    }
    if ($PursuitGameplay) {
        $playRecord = $null
        if ('pursuit' -cin $rootNames) { $playRecord = $record.pursuit }
        $progress = Select-OrdinaryRehearsalFields $playRecord @{
            phase = @('registration', 'roster-and-links', 'operation-preflight', 'native-path', 'movement-history',
                'gameplay-encoder', 'encode-movement', 'encode-fog', 'encode-chat', 'encode-delta', 'encode-initiative',
                'state-receiver', 'state-receive',
                'onTokenMove', 'fog-project', 'fog-apply', 'fog-receive', 'initiative-plan', 'onInitiativeChange', 'initiative-chat',
                'unexpected-broadcast', 'chat-display-error', 'chat-recipient', 'chat-body', 'chat-presentation',
                'initiative-token-delta', 'initiative-commit', 'operation-settlement', 'operation-verification', 'complete')
        } @('lastFailed', 'campaignDtoRoundTrip') @{
            moves = 10; advances = 10; round = 4; tokenDeltas = 102; chats = 20; fogFrames = 6
            encodedGameplayFrames = 148
            verifiedStateFrames = 122
            maskInput = 16384; maskOutput = 16384; maskComparisons = 8388608; maskOverlaps = 32768
            receiverFrames = 6; receiverGlobalMatches = 2; receiverHistoryMatches = 2
            receiverGlobalProjectionMatches = 2; receiverHistoryWireMatches = 2
            receiverGlobalBaselineOnlyMatches = 2; receiverGlobalDecodeOnlyMatches = 2
            lastExpected = 15; lastStarted = 15; lastApplied = 15; lastCompleted = 15
        }
        $movementComplete = Select-PursuitMovementFields $playRecord $progress
        if ($progress.Count) { $safe['pursuit'] = $progress }
        $requiredPlay = @{
            campaignDtoRoundTrip = $CampaignDtoRoundTrip.IsPresent
            receiverFrames = 6 * [int]$CampaignDtoRoundTrip.IsPresent
            receiverGlobalProjectionMatches = 2 * [int]$CampaignDtoRoundTrip.IsPresent
            receiverHistoryWireMatches = 2 * [int]$CampaignDtoRoundTrip.IsPresent
            phase = 'complete'; moves = 10; advances = 10; round = 4; tokenDeltas = 102; chats = 20; fogFrames = 6
            encodedGameplayFrames = 148
            verifiedStateFrames = 122
            lastExpected = 9; lastStarted = 9; lastApplied = 9; lastCompleted = 9; lastFailed = $false
        }
    }
    # Every field of a success report must be present exactly once in the parsed object and pass its type/allowlist check.
    # Unknown fields (even at nested scope) and incompatible field types prevent a successful outcome.
    $accepted = $ExitCode -eq 0 -and $safe.Count -eq ($expected.Count + 1 + [int]$PursuitGameplay.IsPresent) -and
        $rootNames.Count -eq $safe.Count -and $effects.Count -eq ($expectedEffects.Count + 4) -and
        $effectsRecord -is [pscustomobject] -and @($effectsRecord.PSObject.Properties).Count -eq $effects.Count -and
        !$safe.Contains('failure')
    foreach ($name in $expected.Keys) { if (!$safe.Contains($name) -or $safe[$name] -cne $expected[$name]) { $accepted = $false } }
    foreach ($name in $expectedEffects.Keys) { if (!$effects.Contains($name) -or $effects[$name] -cne $expectedEffects[$name]) { $accepted = $false } }
    $accepted = $accepted -and ($effects.createdGmButtons + $effects.reusedGmButtons) -eq 50 -and
        ($effects.createdCampaignButtons + $effects.reusedCampaignButtons) -eq 1
    if ($PursuitGameplay) {
        $accepted = $accepted -and $playRecord -is [pscustomobject] -and
            @($playRecord.PSObject.Properties).Count -eq ($requiredPlay.Count + 13) -and
            $progress.Count -eq ($requiredPlay.Count + 13) -and $movementComplete -and $progress.maskInput -gt 0 -and
            $progress.receiverGlobalMatches -le (2 * [int]$CampaignDtoRoundTrip.IsPresent) -and
            $progress.receiverHistoryMatches -le (2 * [int]$CampaignDtoRoundTrip.IsPresent) -and
            $progress.receiverGlobalBaselineOnlyMatches -le (2 * [int]$CampaignDtoRoundTrip.IsPresent) -and
            $progress.receiverGlobalDecodeOnlyMatches -le (2 * [int]$CampaignDtoRoundTrip.IsPresent) -and
            $progress.maskOutput -gt 0 -and $progress.maskComparisons -gt 0 -and $progress.maskOverlaps -le $progress.maskComparisons
        foreach ($name in $requiredPlay.Keys) {
            if (!$progress.Contains($name) -or $progress[$name] -cne $requiredPlay[$name]) { $accepted = $false }
        }
    }
    # The successful child report has only plain ASCII field names and string labels, with no spaces inside them.
    # Compare its compact form so permissive JSON parser behavior cannot conceal duplicated fields or extra syntax.
    if ($accepted) {
        $accepted = ($Json -creplace '\s', '') -ceq (ConvertTo-Json -InputObject $record -Depth 5 -Compress)
    }
    if (!$accepted) {
        $summary = ConvertTo-Json -InputObject $safe -Depth 5 -Compress
        if ($PursuitGameplay) { throw "Pursuit rehearsal stopped without verified completion. $summary" }
        throw "Ordinary rehearsal stopped without verified completion. $summary"
    }
    return [pscustomobject]$safe
}
