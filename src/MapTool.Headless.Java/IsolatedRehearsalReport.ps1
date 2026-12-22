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

function ConvertFrom-OrdinaryRehearsalReport([string] $Json, [int] $ExitCode) {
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
    $safe = Select-OrdinaryRehearsalFields $record @{
        mode = 'ordinary-initialization'
        outcome = @('ordinary-complete', 'unexpected-result', 'failed', 'uncertain-timeout', 'preparation-timeout', 'preparation-failed')
        stage = @('guard', 'archive-preflight', 'passive-runtime', 'packed-campaign-read', 'passive-campaign-install',
            'static-library-preparation', 'ordinary-effects-baseline', 'ordinary-initialization',
            'ordinary-effects-verification', 'ordinary-cleanup', 'complete')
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
    $preparationBooleans = @('archiveFullyReceived', 'nativeLibraryPrepared')
    $failureRecord = $null
    if ('failure' -cin $rootNames) { $failureRecord = $record.failure }
    $failure = Select-OrdinaryRehearsalFields $failureRecord $failureEnums $preparationBooleans @{
        firstApplicationLine = 100000
    }
    if (!$failure.firstApplicationFrame -or $failure.firstApplicationFrame -ceq 'none') { $failure.Remove('firstApplicationLine') }
    if ($failureRecord -is [pscustomobject] -and 'preparation' -cin @($failureRecord.PSObject.Properties | ForEach-Object Name)) {
        $preparation = Select-OrdinaryRehearsalFields $failureRecord.preparation $failureEnums $preparationBooleans @{}
        if ($preparation.Count) { $failure['preparation'] = $preparation }
    }
    if ($failure.Count) { $safe['failure'] = $failure }

    $expected = @{
        mode = 'ordinary-initialization'; outcome = 'ordinary-complete'; stage = 'complete'; nativeState = 'READY'; callbackPhase = 'complete'
        nativeFinished = $true; uncertain = $false; executionReady = $false; nativeInitializationFlagFalse = $true
        runtimeHealthy = $true; fixtureAttempts = 0; dispatchAttempts = 1; withheldUiDispatch = $true
        presentationObservations = 0; transportAlive = $false; effectsVerified = $true; campaignCopyUnchanged = $true
    }
    $expectedEffects = @{
        verified = $true; failed = $false; begun = $true; failureStage = 'none'; acceptedWrites = 23
        completedWrites = 23; distinctProperties = 22; withheldSelfCalls = 1
    }
    # Every field of a success report must be present exactly once in the parsed object and pass its type/allowlist check.
    # Unknown fields (even at nested scope) and incompatible field types prevent a successful outcome.
    $accepted = $ExitCode -eq 0 -and $safe.Count -eq ($expected.Count + 1) -and
        $rootNames.Count -eq $safe.Count -and $effects.Count -eq ($expectedEffects.Count + 4) -and
        $effectsRecord -is [pscustomobject] -and @($effectsRecord.PSObject.Properties).Count -eq $effects.Count -and
        !$safe.Contains('failure')
    foreach ($name in $expected.Keys) { if (!$safe.Contains($name) -or $safe[$name] -cne $expected[$name]) { $accepted = $false } }
    foreach ($name in $expectedEffects.Keys) { if (!$effects.Contains($name) -or $effects[$name] -cne $expectedEffects[$name]) { $accepted = $false } }
    $accepted = $accepted -and ($effects.createdGmButtons + $effects.reusedGmButtons) -eq 50 -and
        ($effects.createdCampaignButtons + $effects.reusedCampaignButtons) -eq 1
    # The successful child report has only plain ASCII field names and string labels, with no spaces inside them.
    # Compare its compact form so permissive JSON parser behavior cannot conceal duplicated fields or extra syntax.
    if ($accepted) {
        $accepted = ($Json -creplace '\s', '') -ceq (ConvertTo-Json -InputObject $record -Depth 5 -Compress)
    }
    if (!$accepted) {
        $summary = ConvertTo-Json -InputObject $safe -Depth 5 -Compress
        throw "Ordinary rehearsal stopped without verified completion. $summary"
    }
    return [pscustomobject]$safe
}
