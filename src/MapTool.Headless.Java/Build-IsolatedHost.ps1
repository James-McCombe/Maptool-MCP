# Separate from the client overlay. No host classes enter a normal native build.
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [switch] $Rehearsal,
    [switch] $Mutation
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$hostSource = Join-Path $PSScriptRoot 'src/isolatedHost'
$patch = Join-Path $hostSource 'host.patch'
$expected = 'E3C4E7602007C08EBDBBEB73CD11C7E451D5614E19616A618EDD96AE90DC7EE5'
if ($Rehearsal) {
    # Use the client adapter overlay in a separate output directory.
    $patch = Join-Path $PSScriptRoot 'native-stage-one.patch'
    $UpstreamSource = Join-Path $UpstreamSource 'src/main/java'
    $expected = '8F80CA8E5D5C3CDDBFC4DB26F0BAF104B0408413289642A850CB381D87C85E4C'
}
$jar = Join-Path $repo 'MapTool-1.18.9.jar'
$java = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe')).Path
$javac = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe')).Path
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne
        '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9') {
    throw 'Unexpected MapTool JAR'
}
$version = & $javac -version
if ($LASTEXITCODE -ne 0 -or $version -notmatch '^javac 21(\.|$)') { throw 'Java 21 JDK required' }
$buildPath = 'artifacts/isolated-host/' + [Guid]::NewGuid().ToString('N')
$output = Join-Path $repo $buildPath
$sources = Join-Path $output 'upstream'
$classes = Join-Path $output 'classes'
New-Item -ItemType Directory -Path $sources, $classes | Out-Null
$hash = [Security.Cryptography.IncrementalHash]::CreateHash('SHA256')
try {
    foreach ($header in (Get-Content -LiteralPath $patch | Where-Object { $_.StartsWith('--- a/') })) {
        $relative = $header.Substring(6)
        if ($relative -cnotmatch '^((clientserver/)?src/main/java/)?net/rptools/(\w+/)+\w+\.java$') {
            throw 'Unexpected overlay path'
        }
        $target = Join-Path $sources $relative
        New-Item -ItemType Directory -Force (Split-Path -Parent $target) | Out-Null
        $content = [IO.File]::ReadAllText((Join-Path $UpstreamSource $relative)).Replace("`r`n", "`n")
        $bytes = [Text.Encoding]::UTF8.GetBytes($content)
        $hash.AppendData($bytes)
        [IO.File]::WriteAllBytes($target, $bytes)
    }
    if ([BitConverter]::ToString($hash.GetHashAndReset()).Replace('-', '') -ne $expected) {
        throw 'Overlay source does not match the pinned upstream revision'
    }
} finally { $hash.Dispose() }
$stagedOriginals = @()
Push-Location $repo
try {
    & git apply --no-index "--directory=$buildPath/upstream" $patch
    if ($LASTEXITCODE -ne 0) { throw 'Host overlay did not apply' }
    if ($Mutation) {
        # Only synthetic test outputs contain this one-writer registration grant or
        # advertise the fixed fixture. Never patch the checked-in execution guard.
        $extras = @('host/ordinary-advertisement.patch')
        if ($Rehearsal) {
            $extras = @('client/ordinary-execution.patch', 'client/combined-adapter.patch')
            foreach ($name in @('NativeExecution', 'NativeAdapter', 'NativeMutationIpc')) {
                $file = "net/rptools/maptool/headless/$name.java"
                $original = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "src/main/java/$file")).Path
                $stagedOriginals += $original
                $target = Join-Path $sources $file
                New-Item -ItemType Directory -Force (Split-Path -Parent $target) | Out-Null
                $content = [IO.File]::ReadAllText($original).Replace("`r`n", "`n")
                [IO.File]::WriteAllText($target, $content, [Text.UTF8Encoding]::new($false))
            }
        }
        foreach ($extra in $extras) {
            $syntheticPatch = Join-Path $PSScriptRoot "src/isolatedMutation/$extra"
            & git apply --no-index "--directory=$buildPath/upstream" $syntheticPatch
            if ($LASTEXITCODE -ne 0) { throw "Synthetic initialization overlay did not apply ($extra)" }
        }
    } else {
        # Only the campaign-based staged JVMs may use the reviewed pursuit resource order.
        $resourceDirectory = if ($Rehearsal) { "$buildPath/upstream" } else { "$buildPath/upstream/src/main/java" }
        & git apply --no-index "--directory=$resourceDirectory" (Join-Path $hostSource 'resource-order.patch')
        if ($LASTEXITCODE -ne 0) { throw 'Isolated resource-order overlay did not apply' }
    }
} finally { Pop-Location }
$deps = Get-ChildItem -LiteralPath $MapToolApp -File -Filter '*.jar' |
    Where-Object Name -ne 'MapTool.jar' | ForEach-Object FullName
$classpath = (@($classes, $jar) + @($deps)) -join ';'
$roots = @($sources, (Join-Path $hostSource 'java'))
if ($Mutation) {
    # Compile the same host overlay against the synthetic entry point. Share
    # only isolation guards with the original campaign-based host.
    $roots = @($sources, (Join-Path $hostSource 'java/IsolatedNetworkGuard.java'),
        (Join-Path $hostSource 'java/IsolatedPreferencesFactory.java'))
    $side = if ($Rehearsal) { 'client' } else { 'host' }
    $roots += (Join-Path $PSScriptRoot 'src/isolatedMutation/common')
    $roots += (Join-Path $PSScriptRoot "src/isolatedMutation/$side")
}
if ($Rehearsal) {
    . (Join-Path $PSScriptRoot 'PathPreviewBuild.ps1')
    $roots += (New-PathPreviewSources $repo $buildPath $UpstreamSource)
    if (!$Mutation) { $roots += (Join-Path $PSScriptRoot 'src/isolatedRehearsal/java') }
    $roots += @('src/main/java','src/test/java',
        'src/isolatedPathfinding/java','src/isolatedPathfinding/test') |
        ForEach-Object { Join-Path $PSScriptRoot $_ }
}
$files = Get-ChildItem -LiteralPath $roots -Recurse -Filter '*.java' |
    Where-Object { (!$Rehearsal -or $_.Name -cne 'IsolatedHost.java') -and $_.FullName -notin $stagedOriginals } |
    ForEach-Object FullName
# The native classpath and full source paths together exceed Windows' command limit.
$sourceList = Join-Path $output 'sources.args'
$quoted = $files | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }
[IO.File]::WriteAllLines($sourceList, [string[]]$quoted, [Text.UTF8Encoding]::new($false))
& $javac '-proc:none' '-encoding' 'UTF-8' '-cp' $classpath '-d' $classes "@$sourceList"
if ($LASTEXITCODE -ne 0) { throw 'Isolated host compilation failed' }
if ($Rehearsal) { Assert-NoStockWalkerClasses $classes }
[pscustomobject]@{ JavaExe = $java; ClassPath = $classpath }
