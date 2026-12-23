# Socket-free ordinary rehearsals with a private native datastore handoff.
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [switch] $NativeResourceOrder,
    [switch] $AdaptiveResourceOrder
)
$ErrorActionPreference = 'Stop'
if ($NativeResourceOrder -and $AdaptiveResourceOrder) { throw 'Select one offline resource-order mode' }
$nativeOrderDiagnostic = [bool]$NativeResourceOrder
$build = & (Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1') -JavaHome $JavaHome -MapToolApp $MapToolApp -UpstreamSource $UpstreamSource -Rehearsal
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
. (Join-Path $PSScriptRoot 'IsolatedRehearsalReport.ps1')
. (Join-Path $PSScriptRoot 'PursuitFrameEligibility.ps1')

function Start-PursuitFrameChild($Build, $Stage, [ValidateSet('producer', 'consumer', 'adaptive-producer', 'adaptive-consumer')] [string] $Role, [string] $Binding,
    [switch] $NativeOrder) {
    $report = Join-Path $Stage.Root 'frame-eligibility.json'
    $launch = New-IsolatedJavaLaunch $Build $Stage 'rehearsal' 'net.rptools.maptool.headless.Pf2eRehearsal' `
        @($Stage.Copy, $report, 'ordinary-initialization', $Role)
    $arguments = @("-Disolated.frameTransferTokenSha256=$Binding")
    if ($NativeOrder) { $arguments += '-Disolated.pursuit.nativeResourceOrder=true' }
    $arguments += $launch.JavaArguments
    $launch.Start.Arguments = ($arguments | ForEach-Object { ConvertTo-WindowsArgument $_ }) -join ' '
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $launch.Start
    try {
        if (!$process.Start()) { throw 'Offline frame child did not start' }
        $Stage.ActiveProcess = $process
        # Never decode the producer's private stdout stream as text. Native stderr is discarded.
        $stderr = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
        $stdout = if ($Role -cin @('consumer', 'adaptive-consumer')) { $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null) } else { $null }
        [pscustomobject]@{ Process = $process; ErrorDrain = $stderr; OutputDrain = $stdout; Report = $report }
    } catch {
        if ($Stage.ActiveProcess -and !$process.HasExited) { $process.Kill(); $null = $process.WaitForExit(5000) }
        if (!$Stage.ActiveProcess -or $process.HasExited) { $Stage.ActiveProcess = $null; $process.Dispose() }
        throw 'Offline frame child could not start'
    }
}

function Read-PursuitFrameReport($Child, [switch] $Adaptive) {
    if (!$Child.Process.HasExited -or !(Test-Path -LiteralPath $Child.Report -PathType Leaf)) { throw 'No completed offline frame report' }
    try {
        if ((Get-Item -LiteralPath $Child.Report).Length -gt 16384) { throw 'Report exceeds maximum size' }
        $raw = [IO.File]::ReadAllText($Child.Report)
    } catch { throw 'Malformed offline frame report' }
    ConvertFrom-PursuitFrameReport $raw $Child.Process.ExitCode -Adaptive:$Adaptive
}

function Wait-PursuitFramePrefix($Producer) {
    $stream = $Producer.Process.StandardOutput.BaseStream
    $prefix = [byte[]]::new(4)
    $offset = 0
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($offset -lt $prefix.Length) {
        $remaining = [Math]::Max(0, 310000 - [int]$clock.ElapsedMilliseconds)
        $task = $stream.ReadAsync($prefix, $offset, $prefix.Length - $offset)
        if (!$task.Wait($remaining)) { throw 'Offline frame producer timed out before its private handoff' }
        $read = $task.GetAwaiter().GetResult()
        if (!$read) {
            if ($Producer.Process.WaitForExit(5000)) { $null = Read-PursuitFrameReport $Producer }
            throw 'Offline frame producer did not provide a handoff'
        }
        $offset += $read
    }
    if ([BitConverter]::ToString($prefix) -cne '50-46-32-45') { throw 'Unexpected private handoff prefix' }
    ,$prefix
}

function Close-PursuitFrameChild($Stage, $Child) {
    if (!$Child) { return }
    try { Stop-IsolatedChild $Child $false }
    finally {
        if (!$Child.Process.HasExited) { throw 'Offline frame child still running; retaining its stage' }
        $Child.Process.Dispose()
        $Stage.ActiveProcess = $null
    }
}

function Remove-PursuitFrameStage($Stage) {
    if (!$Stage) { return }
    if ($Stage.ActiveProcess -and !$Stage.ActiveProcess.HasExited) { throw 'Offline frame child still running; retaining its stage' }
    try { Assert-IsolatedCampaignUnchanged $Stage }
    finally { Remove-IsolatedCampaignStage $Stage.Root $Stage.Parent }
}

$fixtures = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$temporary = [IO.Path]::GetTempPath()
$producerStage = $null; $consumerStage = $null; $producer = $null; $consumer = $null
$packet = $null
$nonce = [byte[]]::new(32)
try {
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($nonce) } finally { $random.Dispose() }
    $hasher = [Security.Cryptography.SHA256]::Create()
    try { $binding = ([BitConverter]::ToString($hasher.ComputeHash($nonce))).Replace('-', '').ToLowerInvariant() }
    finally { $hasher.Dispose() }

    $producerStage = New-IsolatedCampaignStage $fixtures 'pf2eTestCampaign.cmpgn' $temporary
    if (!$AdaptiveResourceOrder) { $consumerStage = New-IsolatedCampaignStage $fixtures 'pf2eTestCampaign.cmpgn' $temporary }
    foreach ($stage in @($producerStage, $consumerStage) | Where-Object { $null -ne $_ }) {
        Enable-IsolatedPursuitProfile $stage
        Invoke-IsolatedPreflight $build $stage
    }
    $producerRole = if ($AdaptiveResourceOrder) { 'adaptive-producer' } else { 'producer' }
    $producer = Start-PursuitFrameChild $build $producerStage $producerRole $binding -NativeOrder:$nativeOrderDiagnostic
    $producerInput = $producer.Process.StandardInput.BaseStream
    $producerInput.Write($nonce, 0, $nonce.Length)
    $producerInput.Flush()
    $producerInput.Close()
    [Array]::Clear($nonce, 0, $nonce.Length)

    if ($AdaptiveResourceOrder) {
        # Read one bounded native packet; neither decoded values nor the private stream enter a report.
        $packet = Read-PursuitPrivatePacket $producer.Process.StandardOutput.BaseStream $binding 310000 $producer
        if (!$producer.Process.WaitForExit(5000)) { throw 'Adaptive offline producer did not exit' }
        $first = Read-PursuitFrameReport $producer -Adaptive
        if ($first.adaptation.kind -cne 'native-target' -or $packet.TargetDataSha256 -cne $first.settledDataSha256) {
            throw 'Adaptive producer did not establish the private native target'
        }
        Close-PursuitFrameChild $producerStage $producer
        $producer = $null
        Remove-PursuitFrameStage $producerStage
        $producerStage = $null
        $consumerReports = @()
        for ($consumerIndex = 1; $consumerIndex -le 2; $consumerIndex++) {
            $consumerStage = New-IsolatedCampaignStage $fixtures 'pf2eTestCampaign.cmpgn' $temporary
            Enable-IsolatedPursuitProfile $consumerStage
            Invoke-IsolatedPreflight $build $consumerStage
            $consumer = Start-PursuitFrameChild $build $consumerStage 'adaptive-consumer' $binding
            $consumerInput = $consumer.Process.StandardInput.BaseStream
            foreach ($part in @($packet.Header, $packet.Payload)) {
                $write = $consumerInput.WriteAsync($part, 0, $part.Length)
                if (!$write.Wait(180000)) { throw 'Adaptive private native handoff timed out' }
                $null = $write.GetAwaiter().GetResult()
            }
            $consumerInput.Flush()
            $consumerInput.Close()
            if (!$consumer.Process.WaitForExit(310000)) { throw 'Adaptive offline rehearsal timed out' }
            $consumerReports += Read-PursuitFrameReport $consumer -Adaptive
            Close-PursuitFrameChild $consumerStage $consumer
            $consumer = $null
            Remove-PursuitFrameStage $consumerStage
            $consumerStage = $null
        }
        $result = Compare-AdaptivePursuitFrameEligibility $first $consumerReports[0] $consumerReports[1]
    } else {
        # A producer emits its binary stream only after terminal callback/effect verification,
        # cleanup and report completion. Do not run a consumer while the producer is initializing.
        [byte[]]$prefix = Wait-PursuitFramePrefix $producer
        $consumer = Start-PursuitFrameChild $build $consumerStage 'consumer' $binding -NativeOrder:$nativeOrderDiagnostic
        $consumerInput = $consumer.Process.StandardInput.BaseStream
        $consumerInput.Write($prefix, 0, $prefix.Length)
        $bridge = $producer.Process.StandardOutput.BaseStream.CopyToAsync($consumerInput)
        if (!$producer.Process.WaitForExit(180000) -or !$bridge.Wait(10000)) { throw 'Offline native datastore handoff timed out' }
        # Windows PowerShell can emit a VoidTaskResult. The sole result must be the validated JSON.
        $null = $bridge.GetAwaiter().GetResult()
        $first = Read-PursuitFrameReport $producer
        # Consumer requires exact EOF before importing the DTO. Release it only after validating
        # the producer's successful report; on failure it is terminated below.
        $consumerInput.Flush()
        $consumerInput.Close()
        if (!$consumer.Process.WaitForExit(310000)) { throw 'Offline second rehearsal timed out' }
        $second = Read-PursuitFrameReport $consumer
        $result = Compare-PursuitFrameEligibility $first $second
    }
} finally {
    [Array]::Clear($nonce, 0, $nonce.Length)
    try { Close-PursuitFrameChild $consumerStage $consumer }
    finally {
        try { Close-PursuitFrameChild $producerStage $producer }
        finally {
            try { Remove-PursuitFrameStage $consumerStage }
            finally {
                try { Remove-PursuitFrameStage $producerStage }
                finally { Clear-PursuitPrivatePacket $packet }
            }
        }
    }
}
# A completed observation can establish ineligibility. Callers must require eligible before RUN.
ConvertTo-Json -InputObject $result -Depth 8 -Compress
