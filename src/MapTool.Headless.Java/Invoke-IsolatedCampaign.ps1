param(
    [ValidateSet('TestCampaign.cmpgn', 'pf2eTestCampaign.cmpgn')] [string] $CampaignName,
    [ValidateSet('Preflight', 'Host')] [string] $Action = 'Preflight',
    [string] $JavaHome,
    [string] $MapToolApp,
    [string] $UpstreamSource,
    [ValidateRange(1, 600)] [int] $RunSeconds = 30,
    [switch] $PursuitProfile
)
$ErrorActionPreference = 'Stop'

function Assert-PlainDirectory([string] $Path) {
    $directory = Get-Item -LiteralPath $Path -Force
    if (!$directory.PSIsContainer) { throw 'Expected a directory' }
    while ($null -ne $directory) {
        if ($directory.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'Temporary directory contains a reparse point'
        }
        $directory = $directory.Parent
    }
}

function Get-IsolatedParentPath([string] $Path) {
    $resolved = (Get-Item -LiteralPath $Path -Force).FullName
    $rootPath = [IO.Path]::GetPathRoot($resolved)
    if ($resolved.TrimEnd('\', '/') -eq $rootPath.TrimEnd('\', '/')) {
        throw 'A filesystem root cannot be used as a temporary directory'
    }
    return $resolved.TrimEnd('\', '/')
}

function Remove-IsolatedCampaignStage([string] $Root, [string] $Parent) {
    if (!(Test-Path -LiteralPath $Root)) { return }
    $directory = Get-Item -LiteralPath $Root -Force
    if ($directory.FullName -cne $Root -or $directory.Parent.FullName -cne $Parent -or
        $directory.Name -cnotmatch '^maptool-isolated-[0-9a-f]{32}$') {
        throw 'Refusing to delete a directory outside the owned run root'
    }
    Assert-PlainDirectory $Root
    # Check before descending rather than traversing links during a recursive listing.
    $pending = [Collections.Generic.Stack[string]]::new()
    $pending.Push($Root)
    while ($pending.Count) {
        foreach ($item in Get-ChildItem -LiteralPath ($pending.Pop()) -Force) {
            if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                throw 'Refusing to remove an isolated directory containing a reparse point'
            }
            if ($item.PSIsContainer) { $pending.Push($item.FullName) }
        }
    }
    Remove-Item -LiteralPath $Root -Recurse -Force
    if (Test-Path -LiteralPath $Root) { throw 'Isolated directory cleanup failed' }
}

function Assert-IsolatedRegularFile($Item, [bool] $AllowCloudPlaceholder) {
    if ($Item.PSIsContainer -or $Item.LinkType -or $Item.LinkTarget) {
        throw 'Expected a regular file without link targets'
    }
    if (($Item.Attributes -band [IO.FileAttributes]::ReparsePoint) -and
        (!$AllowCloudPlaceholder -or $Item.FullName -notmatch '(?i)(^|[\\/])OneDrive[^\\/]*([\\/]|$)')) {
        throw 'Unexpected file reparse point'
    }
    # The source may be an owner-provided OneDrive placeholder without a link target. The
    # byte-copy and both SHA checks still apply, and Java preflight independently pins its hash.
}

function New-IsolatedEmptyStage([string] $TemporaryDirectory) {
    $parent = Get-IsolatedParentPath $TemporaryDirectory
    if ($parent -match '(?i)(^|[\\/])OneDrive[^\\/]*([\\/]|$)') {
        throw 'The temporary directory must be outside OneDrive'
    }
    Assert-PlainDirectory $parent
    $root = Join-Path $parent ('maptool-isolated-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $root | Out-Null
    return [pscustomobject]@{ Root = $root; Parent = $parent; ActiveProcess = $null }
}

function New-IsolatedCampaignStage([string] $FixtureDirectory, [string] $Name, [string] $TemporaryDirectory) {
    if ($Name -cnotin @('TestCampaign.cmpgn', 'pf2eTestCampaign.cmpgn')) {
        throw 'Only the two designated test campaign filenames are permitted'
    }
    $source = Get-Item -LiteralPath (Join-Path $FixtureDirectory $Name) -Force
    if ($source.Name -cne $Name) { throw 'Unexpected designated campaign filename' }
    Assert-IsolatedRegularFile $source $true
    $empty = New-IsolatedEmptyStage $TemporaryDirectory
    $parent = $empty.Parent
    $root = $empty.Root
    try {
        $copyDirectory = Join-Path $root 'campaign'
        New-Item -ItemType Directory -Path $copyDirectory | Out-Null
        $copy = Join-Path $copyDirectory $Name
        # Hold an ordinary read-only handle while computing the baseline and copying.
        $inputFile = [IO.File]::Open($source.FullName, 'Open', 'Read', 'Read')
        try {
            $hash = [Security.Cryptography.SHA256]::Create()
            try { $baseline = [BitConverter]::ToString($hash.ComputeHash($inputFile)).Replace('-', '') }
            finally { $hash.Dispose() }
            $inputFile.Position = 0
            $outputFile = [IO.File]::Open($copy, 'CreateNew', 'Write', 'None')
            try { $inputFile.CopyTo($outputFile) } finally { $outputFile.Dispose() }
        } finally { $inputFile.Dispose() }
        $stage = [pscustomobject]@{
            Root = $root
            Parent = $parent
            Source = $source.FullName
            Copy = $copy
            Hash = $baseline
            FixtureProfile = $null
            ActiveProcess = $null
        }
        Assert-IsolatedCampaignUnchanged $stage
        return $stage
    } catch {
        Remove-IsolatedCampaignStage $root $parent
        throw
    }
}

function Enable-IsolatedPursuitProfile($Stage) {
    if ([IO.Path]::GetFileName($Stage.Copy) -cne 'pf2eTestCampaign.cmpgn' -or
        $Stage.Hash -ine 'C99178C802E938EDDB5A75940EF7DEEDA1C49C686DC35C86B9323EE0BAE8EF84') {
        throw 'Pursuit profile requires the reviewed pursuit campaign copy'
    }
    if ($null -ne $Stage.FixtureProfile) { throw 'Fixture profile already selected' }
    $Stage.FixtureProfile = 'pf2e-pursuit'
}

function Assert-IsolatedCampaignUnchanged($Stage) {
    foreach ($file in @($Stage.Source, $Stage.Copy)) {
        $item = Get-Item -LiteralPath $file -Force
        Assert-IsolatedRegularFile $item ($file -ceq $Stage.Source)
        if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -cne $Stage.Hash) {
            throw 'A campaign file differs from the staged baseline'
        }
    }
}

function New-IsolatedPassword {
    $bytes = [byte[]]::new(32)
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($bytes) } finally { $random.Dispose() }
    return ([BitConverter]::ToString($bytes)).Replace('-', '')
}

function ConvertTo-WindowsArgument([string] $Value) {
    # All arguments are fixed values or Windows filesystem paths. Reject quotes and line breaks.
    if ($Value -match '["\r\n]') { throw 'Invalid child process argument' }
    return '"' + ($Value -replace '(\\+)$', '$1$1') + '"'
}

function New-IsolatedJavaLaunch($Build, $Stage, [string] $Mode, [string] $MainClass, [string[]] $Arguments, [int] $Port = 0) {
    if ($Mode -cnotin @('offline', 'host', 'rehearsal', 'client')) { throw 'Invalid isolated process mode' }
    if (($Mode -ceq 'client' -and ($Port -lt 1 -or $Port -gt 65535)) -or
        ($Mode -cne 'client' -and $Port -ne 0)) { throw 'Invalid isolated client port' }
    $processRoot = Join-Path $Stage.Root $Mode
    $processData = Join-Path $processRoot 'data'
    $processHome = Join-Path $processRoot 'home'
    $processTemp = Join-Path $processRoot 'tmp'
    $roamingData = Join-Path $processHome 'Roaming'
    $localData = Join-Path $processHome 'Local'
    New-Item -ItemType Directory -Path $processRoot, $processData, $processHome, $processTemp, $roamingData, $localData | Out-Null
    $guardMode = if ($Mode -ceq 'rehearsal') { 'offline' } else { $Mode }
    $argumentsToJava = @(
        "-DMAPTOOL_DATADIR=$processData", "-DMAPTOOL_LOGDIR=$processData\logs",
        "-Duser.home=$processHome", "-Djava.io.tmpdir=$processTemp",
        '-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory',
        '-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard',
        "-Disolated.mode=$guardMode", "-Disolated.root=$($Stage.Root)", '-Dfile.encoding=UTF-8'
    )
    if ($Stage.PSObject.Properties['FixtureProfile'] -and $null -ne $Stage.FixtureProfile) {
        if ($Stage.FixtureProfile -cne 'pf2e-pursuit') { throw 'Invalid isolated fixture profile' }
        $argumentsToJava += '-Disolated.fixture.profile=pf2e-pursuit'
    }
    if ($Mode -cin @('rehearsal', 'client')) {
        $logConfig = Join-Path $processRoot 'log4j2.xml'
        [IO.File]::WriteAllText($logConfig, '<Configuration status="OFF"><Appenders/><Loggers><Root level="off"/></Loggers></Configuration>', [Text.UTF8Encoding]::new($false))
        $argumentsToJava += @('-Djava.awt.headless=true', '-Dmaptool.stageOne=true', "-Dlog4j.configurationFile=$logConfig")
    }
    if ($Mode -ceq 'client') { $argumentsToJava += @("-Disolated.port=$Port", '-Djava.net.preferIPv4Stack=true') }
    $classpath = $Build.ClassPath
    if ($Mode -cin @('host', 'rehearsal', 'client')) {
        # Match the Java 21 XStream campaign converters used by the pinned desktop
        # launch (MapTool 1.18.9 build.gradle, default JVM arguments).
        $argumentsToJava += @(
            '--add-opens=java.desktop/java.awt=ALL-UNNAMED',
            '--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED',
            '--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED',
            '--add-opens=java.base/java.util=ALL-UNNAMED',
            '--add-opens=java.base/java.lang=ALL-UNNAMED'
        )
        # ZipFS probes writability when mounting the built-in library JAR. Keep
        # the guarded process on a private copy instead of granting outside writes.
        $entries = $classpath.Split(';')
        $privateJar = Join-Path $processRoot 'MapTool-1.18.9.jar'
        [IO.File]::Copy($entries[1], $privateJar, $false)
        if ((Get-FileHash -LiteralPath $privateJar -Algorithm SHA256).Hash -ne
                '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9') {
            throw 'Unexpected isolated runtime JAR'
        }
        $entries[1] = $privateJar
        $classpath = $entries -join ';'
    }
    $argumentsToJava += @('-cp', $classpath, $MainClass) + $Arguments
    $start = [Diagnostics.ProcessStartInfo]::new($Build.JavaExe)
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.WorkingDirectory = $Stage.Root
    $start.Arguments = ($argumentsToJava | ForEach-Object { ConvertTo-WindowsArgument $_ }) -join ' '
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    $start.StandardErrorEncoding = [Text.Encoding]::UTF8
    # Build a small environment deliberately. Credentials and JVM injection variables from the
    # launching shell must not reach either of these processes.
    $start.EnvironmentVariables.Clear()
    $windowsDirectory = [Environment]::GetFolderPath('Windows')
    if ([string]::IsNullOrWhiteSpace($windowsDirectory)) { throw 'Windows directory unavailable' }
    $childEnvironment = @{
        SystemRoot = $windowsDirectory
        WINDIR = $windowsDirectory
        SystemDrive = [IO.Path]::GetPathRoot($windowsDirectory).TrimEnd('\')
        PATH = ((Split-Path $Build.JavaExe -Parent), (Join-Path $windowsDirectory 'System32'), $windowsDirectory) -join ';'
        USERPROFILE = $processHome
        APPDATA = $roamingData
        LOCALAPPDATA = $localData
        TEMP = $processTemp
        TMP = $processTemp
    }
    foreach ($name in $childEnvironment.Keys) { $start.EnvironmentVariables[$name] = $childEnvironment[$name] }
    return [pscustomobject]@{ Start = $start; JavaArguments = [string[]]$argumentsToJava }
}

function Start-IsolatedJava($Build, $Stage, [string] $Mode, [string] $MainClass, [string[]] $Arguments, [int] $Port = 0) {
    $launch = New-IsolatedJavaLaunch $Build $Stage $Mode $MainClass $Arguments $Port
    Start-IsolatedProcess $Stage $launch.Start
}

function Start-IsolatedProcess($Stage, [Diagnostics.ProcessStartInfo] $start) {
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    try {
        if (!$process.Start()) { throw 'The isolated Java process did not start' }
        $Stage.ActiveProcess = $process
        return [pscustomobject]@{
            Process = $process
            Output = $process.StandardOutput.ReadToEndAsync()
            Error = $process.StandardError.ReadToEndAsync()
        }
    } catch {
        if ($Stage.ActiveProcess) {
            if (!$process.HasExited) { $process.Kill(); $null = $process.WaitForExit(5000) }
            if ($process.HasExited) {
                $Stage.ActiveProcess = $null
                $process.Dispose()
            }
        } else { $process.Dispose() }
        throw 'The isolated Java process could not be started'
    }
}

function Stop-IsolatedChild($Child, [bool] $Graceful) {
    if ($null -eq $Child) { return }
    $process = $Child.Process
    if (!$process.HasExited -and $Graceful) {
        try {
            $process.StandardInput.WriteLine('stop')
            $process.StandardInput.Close()
        } catch { }
        if (!$process.WaitForExit(20000)) {
            $process.Kill()
            if (!$process.WaitForExit(5000)) { throw 'The owned Java process did not exit' }
            throw 'Graceful shutdown timed out and the owned Java process was terminated'
        }
    }
    if (!$process.HasExited) {
        $process.Kill()
        if (!$process.WaitForExit(5000)) { throw 'The owned Java process did not exit' }
    }
}

function Invoke-IsolatedPreflight($Build, $Stage) {
    $child = Start-IsolatedJava $Build $Stage 'offline' 'net.rptools.maptool.headless.CampaignPreflight' @($Stage.Copy)
    try {
        $child.Process.StandardInput.Close()
        if (!$child.Process.WaitForExit(60000)) { throw 'Campaign preflight timed out' }
        $output = $child.Output.GetAwaiter().GetResult().Trim()
        if ($child.Process.ExitCode -ne 0 -or $output -cnotmatch '^PREFLIGHT_OK ([0-9A-Fa-f]{64})$' -or
            $Matches[1] -ine $Stage.Hash) {
            throw 'The designated campaign preflight rejected the staged copy'
        }
        Assert-IsolatedCampaignUnchanged $Stage
    } finally {
        Stop-IsolatedChild $child $false
        $Stage.ActiveProcess = $null
        $child.Process.Dispose()
    }
}

function Read-IsolatedHostReport([string] $Report, [switch] $Complete, [ValidateSet('type', 'status')] [string] $RecordProperty = 'type') {
    if (!(Test-Path -LiteralPath $Report)) {
        if ($Complete) { throw 'The isolated host report is missing' }
        return
    }
    $reportItem = Get-Item -LiteralPath $Report -Force
    Assert-IsolatedRegularFile $reportItem $false
    $reportFile = [IO.File]::Open($Report, 'Open', 'Read', 'ReadWrite')
    try {
        $reader = [IO.StreamReader]::new($reportFile, [Text.Encoding]::UTF8)
        try { $content = $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $reportFile.Dispose() }
    if ($Complete -and !$content.EndsWith("`n")) { throw 'The isolated host report is incomplete' }
    # Java flushes each complete line. A concurrent partial last line is retried on the next poll.
    $lines = $content -split '\r?\n'
    for ($index = 0; $index -lt $lines.Count - 1; $index++) {
        if (!$lines[$index]) { throw 'Invalid empty host report record' }
        try { $record = ConvertFrom-Json -InputObject $lines[$index] }
        catch { throw 'Invalid JSON in the isolated host report' }
        if (!$record.$RecordProperty) { throw 'Invalid isolated report record' }
        $record
    }
}

function Assert-IsolatedHostReportHealthy($Records, [string] $Name, [string] $FixtureProfile) {
    if ($FixtureProfile -and ($FixtureProfile -cne 'pf2e-pursuit' -or $Name -cne 'pf2eTestCampaign.cmpgn')) {
        throw 'Unexpected host fixture profile'
    }
    $transitions = @($Records | Where-Object type -ceq 'hostTransition')
    if ($transitions.Count -gt 1) { throw 'The host reported multiple transition records' }
    if ($transitions.Count -eq 1) {
        if ($FixtureProfile) {
            $preflight = Get-IsolatedReportRecord $Records 'campaignPreflight'
            if ($preflight.sha256 -ine 'C99178C802E938EDDB5A75940EF7DEEDA1C49C686DC35C86B9323EE0BAE8EF84') {
                throw 'Pursuit host transition does not identify its approved campaign'
            }
        }
        Assert-IsolatedTransitionRecord $transitions[0] $Name $FixtureProfile
        if (!$transitions[0].accepted) {
            Write-IsolatedTransitionEvidence $transitions[0]
            throw 'The host rejected the loaded-to-host campaign transition'
        }
    }
    $mismatch = $Records | Where-Object type -eq 'baselineMismatch' | Select-Object -First 1
    if ($mismatch) {
        $fields = @($mismatch.changedFields | Where-Object { $_ -cin @('campaignSha256', 'gameDataSha256', 'normalizedGameDataSha256',
            'campaignButtons', 'gmButtons', 'pendingCallbacks', 'completedCallbacks', 'blockedPeerCount',
            'deferredSelfBlockedCount') })
        throw "Host baseline mismatch. Changed fields [$($fields -join ',')]."
    }
    $failure = @($Records | Where-Object type -in @('failure', 'blockedPeer', 'remoteConnectionRejected', 'gameplayCallbackBlocked'))
    if ($failure.Count) {
        $record = $failure[0]
        $reason = if ([string]$record.reason -cmatch '^[A-Za-z][A-Za-z0-9_. -]{0,99}$') { $record.reason } else { $record.type }
        $errorType = if ([string]$record.errorType -cmatch '^[A-Za-z][A-Za-z0-9_.$]{0,119}$') { " ($($record.errorType))" } else { '' }
        $frame = if ([string]$record.applicationFrame -cmatch '^net\.rptools\.[A-Za-z0-9_.$]+:\d+$') { " at $($record.applicationFrame)" } else { '' }
        $phases = @($Records | Where-Object type -in @('starting', 'campaignPreflight', 'initializationFlag', 'loadedBaseline', 'hostBaseline', 'hostTransition', 'ready') | ForEach-Object type) -join ','
        throw "Isolated host reported $reason$errorType$frame. Completed phases [$phases]"
    }
    $deferred = @($Records | Where-Object type -eq 'deferredSelfBlocked')
    if ($deferred.Count -gt 1 -or ($deferred.Count -eq 1 -and
        ($Name -cne 'pf2eTestCampaign.cmpgn' -or $deferred[0].function -cne 'ca.pz2e.updateUI' -or $deferred[0].count -ne 1))) {
        throw 'The host reported an unexpected deferred self-call'
    }
    $flags = @($Records | Where-Object type -ceq 'initializationFlag')
    $expectedFlags = if ($Name -ceq 'pf2eTestCampaign.cmpgn') { 3 } else { 0 }
    if ($flags.Count -gt $expectedFlags) { throw 'The host reported unexpected initialization flags' }
    foreach ($flag in $flags) {
        if ($flag.namespace -cne 'ca.pz2e' -or $flag.dataType -cne 'BOOLEAN' -or $flag.value -isnot [bool] -or $flag.value) {
            throw 'The host reported an invalid library initialization flag'
        }
    }
}

function Get-IsolatedReportRecord($Records, [string] $Type) {
    $matching = @($Records | Where-Object type -ceq $Type)
    if ($matching.Count -ne 1) { throw "Expected exactly one $Type host report record" }
    return $matching[0]
}

function Assert-IsolatedBaseline($Record) {
    foreach ($field in @('campaignSha256', 'gameDataSha256')) {
        if ([string]$Record.$field -cnotmatch '^[0-9A-Fa-f]{64}$') { throw 'The host reported an invalid baseline digest' }
    }
    foreach ($field in @('campaignButtons', 'gmButtons', 'pendingCallbacks', 'completedCallbacks', 'blockedPeerCount', 'quietPeriodMs', 'deferredSelfBlockedCount')) {
        $value = 0
        if (![int]::TryParse([string]$Record.$field, [ref]$value) -or $value -lt 0) { throw 'The host reported an invalid baseline count' }
    }
    if ($Record.pendingCallbacks -ne 0 -or $Record.blockedPeerCount -ne 0 -or $Record.quietPeriodMs -ne 2500) {
        throw 'The host baseline does not confirm quiet, isolated campaign state'
    }
}

function Assert-IsolatedBaselineMatch($Baseline, $Other, [string[]] $Fields) {
    foreach ($field in $Fields) {
        if ($null -eq $Other.$field -or $Other.$field -cne $Baseline.$field) {
            throw "The host baseline changed in $field"
        }
    }
}

function Test-IsolatedApprovedTransitionPath([string] $Path, [string] $Name, [string] $FixtureProfile) {
    # These anchored field groups independently check the reviewed native copy evidence.
    if ($Path -cmatch '^campaign\.has_used_fog_toolbar\.presence$|^campaign\.zones\[\]\.exposed_area_meta\.keys$' -or
        $Path -cmatch '^campaign\.zones\[\]\.tokens\[\]\.(exposed_area_guid|gm_name\.presence|gm_notes\.presence|iso_height|iso_width|last_path\.presence|last_x|last_y|notes\.presence)$') {
        return $true
    }
    if ($Name -cne 'pf2eTestCampaign.cmpgn') { return $false }
    if ($FixtureProfile -ceq 'pf2e-pursuit' -and
        $Path -cmatch '^campaign\.zones\[\]\.exposed_area\.path\.segments\[\]\.move_to\.(point_0\.[xy]|presence)$') {
        return $true
    }
    return ($Path -cmatch '^campaign\.(gm_macro_button_last_index|macro_button_last_index|properties\.token_type_stat_sheet\.keys)$' -or
        $Path -cmatch '^campaign\.zones\[\]\.tokens\[\]\.(macro_properties\{\}\.value\.macro_id|state\.keys)$' -or
        $Path -cmatch '^campaign\.zones\[\]\.(exposed_area|topology|topology_terrain)\.path\.(segments\.length|segments\[\]\.(close\.presence|line_to\.(point_0\.[xy]|presence)))$' -or
        $Path -cmatch '^campaign\.zones\[\]\.(topology|topology_terrain)\.path\.segments\[\]\.move_to\.(point_0\.[xy]|presence)$')
}

function Assert-IsolatedFogEvidence($Evidence, [string] $FixtureProfile) {
    $booleans = @('identitiesAligned', 'orphanCountMatches', 'orphanDigestMatches', 'orphanOmissionVerified')
    $digests = @('sourceActiveDigest', 'personalActiveDigest', 'hostedActiveDigest')
    $counts = @('sourceActiveCount', 'personalActiveCount', 'hostedActiveCount', 'sourcePersonalAssociationMismatchCount',
        'sourceToPersonalMissingCount', 'sourceToPersonalAddedCount', 'sourceToPersonalChangedCount',
        'personalToHostedMissingCount', 'personalToHostedAddedCount', 'personalToHostedChangedCount',
        'sourceToHostedMissingCount', 'sourceToHostedAddedCount', 'sourceToHostedChangedCount',
        'personalExactSourceMatchCount', 'personalExactRoundtripMatchCount', 'personalExactRoundtripMismatchCount',
        'personalRoundtripErrorCount', 'activeHistoryPolicyFailureCount', 'sourceOrphanCount', 'personalOrphanCount',
        'hostedOrphanCount', 'expectedOrphanCount', 'orphanPersonalMappedCount', 'orphanPersonalMissingCount',
        'orphanPersonalChangedCount', 'orphanPersonalRoundtripMismatchCount', 'orphanPersonalRoundtripErrorCount',
        'orphanHostedRetainedCount', 'orphanHostedReusedCount', 'personalUnexpectedOrphanCount', 'hostedUnexpectedOrphanCount',
        'hostedStaleKeyCount', 'hostedNewUnassociatedKeyCount', 'hostedOldUnassociatedKeyReusedCount',
        'unassociatedHistoryPolicyFailureCount')
    if ($FixtureProfile -ceq 'pf2e-pursuit') {
        $booleans += @('pursuitGlobalVerified', 'pursuitActiveVerified')
        $digests += @('pursuitCampaignSha256', 'pursuitOrphanDigest', 'pursuitGlobalSourceDigest',
            'pursuitGlobalPersonalDigest', 'pursuitGlobalHostedDigest')
    }
    $fields = $booleans + $digests + $counts
    if ($Evidence -isnot [pscustomobject] -or @($Evidence.PSObject.Properties).Count -ne $fields.Count) {
        throw 'The host reported malformed fog evidence'
    }
    $reportedFields = @($Evidence.PSObject.Properties | ForEach-Object Name)
    foreach ($field in $fields) {
        if ($field -cnotin $reportedFields) { throw 'The host reported malformed fog evidence' }
    }
    foreach ($field in $booleans) {
        if ($Evidence.$field -isnot [bool]) { throw 'The host reported invalid fog evidence flags' }
    }
    foreach ($field in $digests) {
        if ($Evidence.$field -isnot [string] -or $Evidence.$field -cnotmatch '^[0-9a-f]{64}\z') {
            throw 'The host reported an invalid fog evidence digest'
        }
    }
    foreach ($field in $counts) {
        $value = $Evidence.$field
        if (($value -isnot [int] -and $value -isnot [long]) -or $value -lt 0) {
            throw 'The host reported an invalid fog evidence count'
        }
    }
}

function Assert-IsolatedAcceptedFogEvidence($Evidence, [string] $Name, [string] $FixtureProfile) {
    if (!$Evidence.identitiesAligned -or $Evidence.sourceActiveCount -ne $Evidence.personalActiveCount -or
        $Evidence.sourceActiveCount -ne $Evidence.hostedActiveCount) {
        throw 'The accepted transition did not preserve active fog history associations and counts'
    }
    foreach ($field in @('sourcePersonalAssociationMismatchCount', 'sourceToPersonalMissingCount', 'sourceToPersonalAddedCount',
        'personalToHostedMissingCount', 'personalToHostedAddedCount', 'sourceToHostedMissingCount', 'sourceToHostedAddedCount',
        'activeHistoryPolicyFailureCount', 'unassociatedHistoryPolicyFailureCount', 'orphanPersonalMappedCount',
        'orphanHostedReusedCount', 'hostedStaleKeyCount', 'hostedNewUnassociatedKeyCount', 'hostedOldUnassociatedKeyReusedCount')) {
        if ($Evidence.$field -ne 0) { throw "The accepted transition reported fog failure $field" }
    }
    if ($FixtureProfile -ceq 'pf2e-pursuit') {
        if ($Name -cne 'pf2eTestCampaign.cmpgn' -or !$Evidence.pursuitActiveVerified -or !$Evidence.pursuitGlobalVerified -or
            $Evidence.pursuitCampaignSha256 -cne 'c99178c802e938eddb5a75940ef7deeda1c49c686dc35c86b9323ee0bae8ef84' -or
            $Evidence.pursuitOrphanDigest -cne 'c82a25a16fb8b4ce531fbb26809deacc79f2e37f79e1ebe8c71078f3529c1654' -or
            $Evidence.sourceActiveDigest -cne '6550633e7a90beeab86373f066070feb1866f70263d3c79e5b2e5cbcdf15f325' -or
            $Evidence.personalActiveDigest -cne 'f8190f86886487f23bda5e051bc1695306b69bfef5517caf62a12730886cd731' -or
            $Evidence.hostedActiveDigest -cne '894b30edcd7fc6a175883d10e2398f47339fcd8eba547c36b9aac03744466e97' -or
            $Evidence.pursuitGlobalSourceDigest -cne '98e78423f7adb7da1f31e04978a76db863cddb2c5aefef3179187b764ad1dd17' -or
            $Evidence.pursuitGlobalPersonalDigest -cne '69f55ca56e5b71a813775adc829318617995b16357df5c5e3d8d6f80b2142110' -or
            $Evidence.pursuitGlobalHostedDigest -cne '98e78423f7adb7da1f31e04978a76db863cddb2c5aefef3179187b764ad1dd17' -or
            $Evidence.sourceActiveCount -ne 3 -or $Evidence.sourceToHostedChangedCount -ne 2 -or
            $Evidence.sourceToPersonalChangedCount -ne 2 -or $Evidence.personalToHostedChangedCount -ne 2 -or
            $Evidence.personalExactSourceMatchCount -ne 1 -or $Evidence.orphanPersonalChangedCount -ne 1 -or
            $Evidence.personalExactRoundtripMatchCount -ne 3 -or $Evidence.personalExactRoundtripMismatchCount -ne 0 -or
            $Evidence.personalRoundtripErrorCount -ne 0 -or !$Evidence.orphanOmissionVerified -or
            !$Evidence.orphanCountMatches -or !$Evidence.orphanDigestMatches -or $Evidence.expectedOrphanCount -ne 4 -or
            $Evidence.sourceOrphanCount -ne 4 -or $Evidence.personalOrphanCount -ne 4 -or $Evidence.hostedOrphanCount -ne 0 -or
            $Evidence.orphanPersonalRoundtripMismatchCount -ne 0 -or $Evidence.orphanPersonalRoundtripErrorCount -ne 0 -or
            $Evidence.orphanPersonalMissingCount -ne 0 -or $Evidence.orphanHostedRetainedCount -ne 0 -or
            $Evidence.personalUnexpectedOrphanCount -ne 0 -or $Evidence.hostedUnexpectedOrphanCount -ne 0) {
            throw 'The accepted pursuit transition does not match its reviewed fog evidence'
        }
        return
    }
    if ($Evidence.sourceToHostedChangedCount -eq 0 -and $Evidence.sourceActiveDigest -ceq $Evidence.hostedActiveDigest) { return }

    # One reviewed active history changes its native path encoding (88 to 86 segments).
    # The exact campaign-wide digest triple binds the exception to the observed histories and token associations.
    if ($Name -cne 'pf2eTestCampaign.cmpgn' -or $Evidence.sourceToHostedChangedCount -ne 1 -or
        $Evidence.sourceActiveDigest -cne 'd31dabb298481f398592b75f9bba89ffa330b1526c484049543fb7cdf76c5cda' -or
        $Evidence.personalActiveDigest -cne '22e0064a192a7c265d6d305075859921ca5c1df323562d31a7b0f0fbaaefc330' -or
        $Evidence.hostedActiveDigest -cne '96195ddcf97266ecc8cc3b5604a0f36a6675680a1ed19d854a0921fce58a45b8' -or
        $Evidence.sourceActiveCount -ne 3 -or $Evidence.sourceToPersonalChangedCount -ne 2 -or
        $Evidence.personalToHostedChangedCount -ne 2 -or $Evidence.personalExactSourceMatchCount -ne 1 -or
        $Evidence.personalExactRoundtripMatchCount -ne 3 -or $Evidence.personalExactRoundtripMismatchCount -ne 0 -or
        $Evidence.personalRoundtripErrorCount -ne 0 -or !$Evidence.orphanOmissionVerified -or
        !$Evidence.orphanCountMatches -or !$Evidence.orphanDigestMatches -or $Evidence.expectedOrphanCount -ne 4 -or
        $Evidence.sourceOrphanCount -ne 4 -or $Evidence.personalOrphanCount -ne 4 -or $Evidence.hostedOrphanCount -ne 0 -or
        $Evidence.orphanPersonalChangedCount -ne 1 -or $Evidence.orphanPersonalRoundtripMismatchCount -ne 0 -or
        $Evidence.orphanPersonalRoundtripErrorCount -ne 0 -or $Evidence.orphanPersonalMissingCount -ne 0 -or
        $Evidence.orphanHostedRetainedCount -ne 0 -or
        $Evidence.personalUnexpectedOrphanCount -ne 0 -or $Evidence.hostedUnexpectedOrphanCount -ne 0) {
        throw 'The accepted transition reported an unapproved active fog history change'
    }
}

function Write-IsolatedFogEvidence($Evidence) {
    Write-Host "  Fog histories: aligned=$($Evidence.identitiesAligned)"
    foreach ($phase in @('source', 'personal', 'hosted')) {
        $countField = $phase + 'ActiveCount'
        $digestField = $phase + 'ActiveDigest'
        $orphanField = $phase + 'OrphanCount'
        Write-Host "    ${phase}: active=$($Evidence.$countField), orphan=$($Evidence.$orphanField), active SHA-256=$($Evidence.$digestField)"
    }
    if ($Evidence.sourcePersonalAssociationMismatchCount) {
        Write-Host "    Source-personal association mismatches=$($Evidence.sourcePersonalAssociationMismatchCount)"
    }
    foreach ($phase in @('sourceToPersonal', 'personalToHosted', 'sourceToHosted')) {
        $missingField = $phase + 'MissingCount'
        $addedField = $phase + 'AddedCount'
        $changedField = $phase + 'ChangedCount'
        if ($Evidence.$missingField -or $Evidence.$addedField -or $Evidence.$changedField) {
            Write-Host "    ${phase}: missing=$($Evidence.$missingField), added=$($Evidence.$addedField), changed=$($Evidence.$changedField)"
        }
    }
    if ($Evidence.personalExactSourceMatchCount -or $Evidence.personalExactRoundtripMatchCount -or
        $Evidence.personalExactRoundtripMismatchCount -or $Evidence.personalRoundtripErrorCount -or $Evidence.activeHistoryPolicyFailureCount) {
        Write-Host "    Personal history: exact source=$($Evidence.personalExactSourceMatchCount), exact roundtrip=$($Evidence.personalExactRoundtripMatchCount), roundtrip mismatches=$($Evidence.personalExactRoundtripMismatchCount), roundtrip errors=$($Evidence.personalRoundtripErrorCount), active policy failures=$($Evidence.activeHistoryPolicyFailureCount)"
    }
    Write-Host "    Orphan omission: expected=$($Evidence.expectedOrphanCount), count matches=$($Evidence.orphanCountMatches), digest matches=$($Evidence.orphanDigestMatches), verified=$($Evidence.orphanOmissionVerified)"
    if ($Evidence.orphanPersonalMappedCount -or $Evidence.orphanPersonalMissingCount -or $Evidence.orphanPersonalChangedCount -or
        $Evidence.orphanPersonalRoundtripMismatchCount -or $Evidence.orphanPersonalRoundtripErrorCount -or $Evidence.personalUnexpectedOrphanCount) {
        Write-Host "    Personal orphans: mapped=$($Evidence.orphanPersonalMappedCount), missing=$($Evidence.orphanPersonalMissingCount), changed=$($Evidence.orphanPersonalChangedCount), roundtrip mismatches=$($Evidence.orphanPersonalRoundtripMismatchCount), roundtrip errors=$($Evidence.orphanPersonalRoundtripErrorCount), unexpected=$($Evidence.personalUnexpectedOrphanCount)"
    }
    if ($Evidence.orphanHostedRetainedCount -or $Evidence.orphanHostedReusedCount -or $Evidence.hostedUnexpectedOrphanCount -or
        $Evidence.hostedStaleKeyCount -or $Evidence.hostedNewUnassociatedKeyCount -or
        $Evidence.hostedOldUnassociatedKeyReusedCount -or $Evidence.unassociatedHistoryPolicyFailureCount) {
        Write-Host "    Source orphan keys across all maps: hosted key matches=$($Evidence.orphanHostedRetainedCount), token references=$($Evidence.orphanHostedReusedCount)"
        Write-Host "    Hosted orphans: unexpected=$($Evidence.hostedUnexpectedOrphanCount), stale keys=$($Evidence.hostedStaleKeyCount), new unassociated keys=$($Evidence.hostedNewUnassociatedKeyCount), reused old unassociated keys=$($Evidence.hostedOldUnassociatedKeyReusedCount), unassociated policy failures=$($Evidence.unassociatedHistoryPolicyFailureCount)"
    }
}

function Assert-IsolatedTransitionRecord($Record, [string] $Name, [string] $FixtureProfile) {
    if ($FixtureProfile -and ($FixtureProfile -cne 'pf2e-pursuit' -or $Name -cne 'pf2eTestCampaign.cmpgn')) {
        throw 'Unexpected host fixture profile'
    }
    if ($Record.accepted -isnot [bool] -or $Record.differences -isnot [array] -or $Record.differences.Count -gt 512 -or
        $Record.tokenOrderingOnly -isnot [bool] -or @($Record.PSObject.Properties).Count -ne 16 -or
        'fogEvidence' -cnotin @($Record.PSObject.Properties | ForEach-Object Name)) {
        throw 'The host reported invalid transition evidence'
    }
    Assert-IsolatedFogEvidence $Record.fogEvidence $FixtureProfile
    foreach ($field in @('campaignIdentityPreserved', 'zoneIdentityOrderPreserved', 'tokenIdentitiesPreserved',
        'currentCoordinatesPreserved', 'initiativePreserved', 'dataAndCountersPreserved', 'copySemanticsPreserved')) {
        if ($Record.$field -isnot [bool] -or ($Record.accepted -and !$Record.$field)) {
            throw "Invalid transition protection evidence for $field"
        }
    }
    foreach ($field in @('loadedCampaignSha256', 'hostedCampaignSha256')) {
        if ($Record.$field -isnot [string] -or $Record.$field -cnotmatch '^[0-9A-Fa-f]{64}$') {
            throw 'The host reported an invalid transition digest'
        }
    }
    $paths = @()
    foreach ($difference in $Record.differences) {
        if (@($difference.PSObject.Properties).Count -ne 2 -or $difference.fieldPath -isnot [string] -or
            $difference.fieldPath.Length -gt 1024 -or
            $difference.fieldPath -cnotmatch '^campaign(?:\.[A-Za-z][A-Za-z0-9_]*(?:\[\]|\{\})?)+$' -or
            $difference.fieldPath -cin $paths -or
            ($difference.differenceCount -isnot [int] -and $difference.differenceCount -isnot [long]) -or
            $difference.differenceCount -lt 1) {
            throw 'The host reported an invalid or duplicate transition field'
        }
        $paths += $difference.fieldPath
    }
    foreach ($field in @('unexpectedFieldPaths', 'semanticFailures')) {
        if ($Record.$field -isnot [array] -or $Record.$field.Count -gt 512) {
            throw 'The host reported malformed transition failure evidence'
        }
        foreach ($path in $Record.$field) {
            if ($path -isnot [string] -or $path.Length -gt 1024 -or
                $path -cnotmatch '^campaign(?:\.[A-Za-z][A-Za-z0-9_]*(?:\[\]|\{\})?)+$') {
                throw 'The host reported an invalid transition failure path'
            }
        }
        if ($Record.accepted -and $Record.$field.Count) {
            throw "An accepted transition reported $field"
        }
    }
    if ($Record.accepted) {
        Assert-IsolatedAcceptedFogEvidence $Record.fogEvidence $Name $FixtureProfile
        if ($FixtureProfile -ceq 'pf2e-pursuit') {
            $expectedPaths = @{
                'campaign.zones[].exposed_area.path.segments[].move_to.point_0.x' = 41
                'campaign.zones[].exposed_area.path.segments[].move_to.point_0.y' = 41
                'campaign.zones[].exposed_area.path.segments[].move_to.presence' = 1017
            }
            foreach ($path in $expectedPaths.Keys) {
                $difference = @($Record.differences | Where-Object fieldPath -ceq $path)
                if ($difference.Count -ne 1 -or $difference[0].differenceCount -ne $expectedPaths[$path]) {
                    throw 'The accepted pursuit transition reported unexpected global exposure paths'
                }
            }
        }
        $sameDigest = $Record.loadedCampaignSha256 -ieq $Record.hostedCampaignSha256
        if (($sameDigest -and $paths.Count) -or $Record.tokenOrderingOnly -ne (!$sameDigest -and $paths.Count -eq 0)) {
            throw 'The transition differences contradict the campaign digests'
        }
        foreach ($path in $paths) {
            if (!(Test-IsolatedApprovedTransitionPath $path $Name $FixtureProfile)) {
                throw "The accepted transition reported an unapproved schema path $path"
            }
        }
    }
}

function Write-IsolatedTransitionEvidence($Record) {
    Write-Host "Loaded-to-host transition: accepted=$($Record.accepted); $($Record.differences.Count) differing schema paths."
    Write-IsolatedFogEvidence $Record.fogEvidence
    foreach ($difference in $Record.differences) {
        Write-Host "  $($difference.fieldPath): $($difference.differenceCount)"
    }
    if ($Record.tokenOrderingOnly) { Write-Host '  Token ordering accounts for the raw digest change.' }
    foreach ($field in @('unexpectedFieldPaths', 'semanticFailures')) {
        foreach ($path in $Record.$field) { Write-Host "  ${field}: $path" }
    }
    foreach ($field in @('campaignIdentityPreserved', 'zoneIdentityOrderPreserved', 'tokenIdentitiesPreserved',
        'currentCoordinatesPreserved', 'initiativePreserved', 'dataAndCountersPreserved', 'copySemanticsPreserved')) {
        if (!$Record.$field) { Write-Host "  $field failed" }
    }
}

function Assert-IsolatedReadinessEvidence($Records, $Stage, [string] $Name, [switch] $Ordinary) {
    $profile = if ($Stage.PSObject.Properties['FixtureProfile']) { $Stage.FixtureProfile } else { $null }
    if ($profile -and ($profile -cne 'pf2e-pursuit' -or
        $Stage.Hash -ine 'C99178C802E938EDDB5A75940EF7DEEDA1C49C686DC35C86B9323EE0BAE8EF84')) {
        throw 'Pursuit transition is not bound to the staged campaign'
    }
    if (!$profile -and $Stage.Hash -ieq 'C99178C802E938EDDB5A75940EF7DEEDA1C49C686DC35C86B9323EE0BAE8EF84') {
        throw 'Pursuit campaign requires explicit profile selection'
    }
    Assert-IsolatedHostReportHealthy $Records $Name $profile
    $preflight = Get-IsolatedReportRecord $Records 'campaignPreflight'
    if ($preflight.sha256 -ine $Stage.Hash) { throw 'The host did not confirm the preflight campaign hash' }
    $flags = @($Records | Where-Object type -eq 'initializationFlag')
    # Native persistence, library registration and settled host startup each verify the flag.
    if ($Name -ceq 'pf2eTestCampaign.cmpgn' -and @($flags | Where-Object namespace -ceq 'ca.pz2e').Count -ne 3) {
        throw 'The required PF2E initialization flag was not confirmed'
    }
    $loaded = Get-IsolatedReportRecord $Records 'loadedBaseline'
    $baseline = Get-IsolatedReportRecord $Records 'hostBaseline'
    $transition = Get-IsolatedReportRecord $Records 'hostTransition'
    $ready = Get-IsolatedReportRecord $Records 'ready'
    $sequence = @($Records | Where-Object type -cin @('loadedBaseline', 'hostBaseline', 'hostTransition', 'ready') | ForEach-Object type)
    if (($sequence -join ',') -cne 'loadedBaseline,hostBaseline,hostTransition,ready') {
        throw 'The host reported an invalid transition sequence'
    }
    Assert-IsolatedBaseline $loaded
    Assert-IsolatedBaseline $baseline
    if ($transition.loadedCampaignSha256 -cne $loaded.campaignSha256 -or $transition.hostedCampaignSha256 -cne $baseline.campaignSha256) {
        throw 'The transition record does not identify the loaded and hosted baselines'
    }
    $dataField = if ($Ordinary) { 'normalizedGameDataSha256' } else { 'gameDataSha256' }
    if ($Ordinary) {
        foreach ($record in @($loaded, $baseline, $ready)) {
            foreach ($field in @('gameDataSha256', $dataField)) {
                if ($record.$field -isnot [string] -or $record.$field -cnotmatch '\A[0-9A-Fa-f]{64}\z') {
                    throw 'The ordinary host reported an invalid datastore digest'
                }
            }
        }
    }
    Assert-IsolatedBaselineMatch $loaded $baseline @($dataField, 'campaignButtons',
        'gmButtons', 'pendingCallbacks', 'completedCallbacks', 'blockedPeerCount', 'quietPeriodMs', 'deferredSelfBlockedCount')
    Assert-IsolatedBaselineMatch $baseline $ready @('campaignSha256', $dataField, 'completedCallbacks', 'blockedPeerCount', 'deferredSelfBlockedCount')
    $deferred = @($Records | Where-Object type -eq 'deferredSelfBlocked')
    $expectedDeferred = if ($Name -ceq 'pf2eTestCampaign.cmpgn') { 1 } else { 0 }
    if ($deferred.Count -ne $expectedDeferred -or $baseline.deferredSelfBlockedCount -ne $expectedDeferred -or $ready.address -cne '127.0.0.1') {
        throw 'The host did not confirm its deferred-callback count or loopback address'
    }
    return $baseline
}

function Assert-IsolatedCompletionEvidence($Records, $Stage, [string] $Name, $ReadyBaseline, [switch] $Ordinary) {
    $validated = Assert-IsolatedReadinessEvidence $Records $Stage $Name -Ordinary:$Ordinary
    $dataField = if ($Ordinary) { 'normalizedGameDataSha256' } else { 'gameDataSha256' }
    $fields = @('campaignSha256', $dataField, 'campaignButtons', 'gmButtons', 'pendingCallbacks',
        'completedCallbacks', 'blockedPeerCount', 'quietPeriodMs', 'deferredSelfBlockedCount')
    Assert-IsolatedBaselineMatch $ReadyBaseline $validated $fields
    $final = Get-IsolatedReportRecord $Records 'finalBaseline'
    $null = Get-IsolatedReportRecord $Records 'shutdown'
    $sequence = @($Records | Where-Object type -cin @('ready', 'finalBaseline', 'shutdown') | ForEach-Object type)
    if (($sequence -join ',') -cne 'ready,finalBaseline,shutdown') { throw 'The host reported an invalid shutdown sequence' }
    Assert-IsolatedBaseline $final
    if ($Ordinary -and ($final.$dataField -isnot [string] -or $final.$dataField -cnotmatch '\A[0-9A-Fa-f]{64}\z')) {
        throw 'The ordinary host reported an invalid final datastore digest'
    }
    Assert-IsolatedBaselineMatch $ReadyBaseline $final $fields
}

function Select-IsolatedTcpListeners([string[]] $Lines, [int] $ProcessId, [int] $Port) {
    foreach ($line in $Lines) {
        if ($line -match '^\s*TCP\s+(\S+):(\d+)\s+\S+\s+LISTENING\s+(\d+)\s*$') {
            $address = $Matches[1]
            $localPort = [int]$Matches[2]
            $owner = [int]$Matches[3]
            if ($owner -eq $ProcessId -or ($Port -gt 0 -and $localPort -eq $Port)) {
                [pscustomobject]@{ Address = $address; Port = $localPort; ProcessId = $owner }
            }
        }
    }
}

function Get-IsolatedTcpListeners([int] $ProcessId, [int] $Port) {
    $netstat = Join-Path ([Environment]::GetFolderPath('Windows')) 'System32\netstat.exe'
    foreach ($protocol in @('TCP', 'TCPv6')) {
        $lines = & $netstat -ano -p $protocol
        if ($LASTEXITCODE -ne 0) { throw 'Windows TCP listener verification failed' }
        Select-IsolatedTcpListeners $lines $ProcessId $Port
    }
}

function Assert-IsolatedListener([int] $ProcessId, [int] $Port) {
    $listeners = @(Get-IsolatedTcpListeners $ProcessId $Port)
    if ($listeners.Count -ne 1 -or $listeners[0].Address -cne '127.0.0.1' -or
        $listeners[0].Port -ne $Port -or $listeners[0].ProcessId -ne $ProcessId) {
        throw 'The isolated endpoint is not exclusively bound to IPv4 loopback by the owned JVM'
    }
}

function Wait-IsolatedReady($Child, [string] $Report, $Stage, [string] $Name) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $deadline = if ($Name -ceq 'pf2eTestCampaign.cmpgn') { 180 } else { 120 }
    while ($clock.Elapsed.TotalSeconds -lt $deadline) {
        $records = @(Read-IsolatedHostReport $Report)
        Assert-IsolatedHostReportHealthy $records $Name $Stage.FixtureProfile
        if ($Child.Process.HasExited) { throw 'The isolated host exited before readiness' }
        $ready = @($records | Where-Object type -eq 'ready')
        if ($ready.Count -gt 1) { throw 'The host reported multiple ready records' }
        if ($ready.Count -eq 1) {
            $port = 0
            if (![int]::TryParse([string]$ready[0].port, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
                throw 'The host reported an invalid TCP port'
            }
            $baseline = Assert-IsolatedReadinessEvidence $records $Stage $Name
            Assert-IsolatedListener $Child.Process.Id $port
            Write-IsolatedTransitionEvidence (Get-IsolatedReportRecord $records 'hostTransition')
            return [pscustomobject]@{ Port = $port; Baseline = $baseline }
        }
        Start-Sleep -Milliseconds 250
    }
    throw 'The isolated host readiness deadline expired'
}

function Invoke-IsolatedHost($Build, $Stage, [string] $Name, [int] $Seconds) {
    $report = Join-Path (Split-Path $Stage.Copy -Parent) 'host-report.jsonl'
    $namespace = if ($Name -ceq 'pf2eTestCampaign.cmpgn') { 'ca.pz2e' } else { '-' }
    $child = Start-IsolatedJava $Build $Stage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @($Stage.Copy, $report, $namespace)
    $processId = $child.Process.Id
    $port = 0
    $ready = $null
    $observationComplete = $false
    try {
        # Fresh credentials exist only in this process and the child's private input pipe.
        $child.Process.StandardInput.WriteLine((New-IsolatedPassword))
        $child.Process.StandardInput.WriteLine((New-IsolatedPassword))
        $child.Process.StandardInput.Flush()
        $ready = Wait-IsolatedReady $child $report $Stage $Name
        $port = $ready.Port
        Write-Host "Isolated host ready on 127.0.0.1:$port for $Seconds seconds."
        Write-Host "Ready baseline and readiness digests agree. Completed callbacks: $($ready.Baseline.completedCallbacks). Deferred self-calls blocked: $($ready.Baseline.deferredSelfBlockedCount)."
        $clock = [Diagnostics.Stopwatch]::StartNew()
        while ($clock.Elapsed.TotalSeconds -lt $Seconds) {
            Assert-IsolatedHostReportHealthy @(Read-IsolatedHostReport $report) $Name $Stage.FixtureProfile
            if ($child.Process.HasExited) { throw 'The isolated host exited during observation' }
            Start-Sleep -Milliseconds 250
        }
        $observationComplete = $true
    } finally {
        try {
            Stop-IsolatedChild $child $true
            $finalRecords = @(Read-IsolatedHostReport $report -Complete:$observationComplete)
            Assert-IsolatedHostReportHealthy $finalRecords $Name $Stage.FixtureProfile
            if ($observationComplete) {
                if ($child.Process.ExitCode -ne 0) { throw 'The isolated host did not shut down cleanly' }
                Assert-IsolatedCompletionEvidence $finalRecords $Stage $Name $ready.Baseline
                Write-Host 'Final campaign/game-data digests and callback counts agree with the ready baseline.'
            }
        } finally {
            if (!$child.Process.HasExited) {
                throw 'The owned child is still running and cleanup is unsafe'
            }
            $Stage.ActiveProcess = $null
            $child.Process.Dispose()
            if ($port -eq 0) {
                try {
                    $reportedReady = @(Read-IsolatedHostReport $report | Where-Object type -eq 'ready')
                    if ($reportedReady.Count -eq 1) { $null = [int]::TryParse([string]$reportedReady[0].port, [ref]$port) }
                } catch { } # Even if the report is malformed, verify closure by owned PID.
            }
            if (@(Get-IsolatedTcpListeners $processId $port).Count) {
                throw 'The isolated TCP listener has not fully disconnected'
            }
            Write-Host 'Owned host process exited and its TCP listener closed.'
        }
    }
}

if ($MyInvocation.InvocationName -eq '.') { return } # Offline tests exercise the private staging helpers.
if (!$CampaignName -or !$JavaHome -or !$MapToolApp -or !$UpstreamSource) { throw 'Campaign name and isolated build paths are required' }
if ($PursuitProfile -and $CampaignName -cne 'pf2eTestCampaign.cmpgn') { throw 'Pursuit profile requires the PF2E campaign' }
$fixtureDirectory = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$build = & (Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1') -JavaHome $JavaHome -MapToolApp $MapToolApp -UpstreamSource $UpstreamSource
$stage = New-IsolatedCampaignStage $fixtureDirectory $CampaignName ([IO.Path]::GetTempPath())
try {
    if ($PursuitProfile) { Enable-IsolatedPursuitProfile $stage }
    Invoke-IsolatedPreflight $build $stage
    Write-Host 'Campaign preflight passed.'
    if ($Action -eq 'Host') { Invoke-IsolatedHost $build $stage $CampaignName $RunSeconds }
} finally {
    try {
        Assert-IsolatedCampaignUnchanged $stage
        Write-Host 'Source and disposable campaign hashes verified.'
    }
    finally {
        if ($stage.ActiveProcess -and !$stage.ActiveProcess.HasExited) {
            throw 'The owned child is still running and its run directory has been retained'
        }
        Remove-IsolatedCampaignStage $stage.Root $stage.Parent
        Write-Host 'Isolated run files removed.'
    }
}
