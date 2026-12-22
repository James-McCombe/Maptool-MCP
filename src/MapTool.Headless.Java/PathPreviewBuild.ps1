# SPDX-License-Identifier: AGPL-3.0-or-later
# Shared preparation of the preview-only copies of the two pinned native walkers.
function New-PathPreviewSources([string] $Repo, [string] $BuildRelative, [string] $UpstreamJava) {
    $relativeBuild = "$BuildRelative/preview-" + [Guid]::NewGuid().ToString('N')
    $previewBuild = Join-Path $Repo $relativeBuild
    $patched = Join-Path $previewBuild 'upstream'
    $generated = Join-Path $previewBuild 'java'
    $isolated = Join-Path $PSScriptRoot 'src/isolatedPathfinding'
    $walkerPackage = 'net/rptools/maptool/client/walker/astar'
    $expected = [ordered]@{
        "$walkerPackage/AbstractAStarWalker.java" = '9372D7B58350B0DB2E81591F5E2CD66EB285133DC018A3DD0DD00453ED351553'
        "$walkerPackage/AStarSquareEuclideanWalker.java" = '44C6DFA911285F3F7CE8FCE664219BE9562D528753913FF1FA8B43030DD0073F'
    }
    $classNames = [ordered]@{
        'AbstractAStarWalker' = 'PreviewAbstractAStarWalker'
        'AStarSquareEuclideanWalker' = 'PreviewAStarSquareEuclideanWalker'
    }
    $utf8 = [Text.UTF8Encoding]::new($false)
    New-Item -ItemType Directory -Path $patched, (Join-Path $generated $walkerPackage) | Out-Null
    $patchCopy = Join-Path $previewBuild 'walker.patch'
    [IO.File]::WriteAllText($patchCopy, [IO.File]::ReadAllText((Join-Path $isolated 'walker.patch')).Replace("`r`n", "`n"), $utf8)
    $patchLines = Get-Content -LiteralPath $patchCopy
    $oldPaths = @($patchLines | Where-Object { $_.StartsWith('--- ') } | ForEach-Object { $_.Substring(4) })
    $newPaths = @($patchLines | Where-Object { $_.StartsWith('+++ ') } | ForEach-Object { $_.Substring(4) })
    $diffPaths = @($patchLines | Where-Object { $_.StartsWith('diff --git ') } | ForEach-Object { $_.Substring(11) })
    if ($oldPaths.Count -ne $expected.Count -or $newPaths.Count -ne $expected.Count -or
            ($diffPaths.Count -gt 0 -and $diffPaths.Count -ne $expected.Count)) {
        throw 'Unexpected number of patched walker files'
    }
    if ($patchLines | Where-Object { $_ -match '^(rename |copy |old mode |new mode |deleted file mode |new file mode |GIT binary patch)' }) {
        throw 'Unexpected non-text walker patch operation'
    }
    foreach ($relative in $expected.Keys) {
        if (@($oldPaths | Where-Object { $_ -ceq "a/$relative" }).Count -ne 1 -or
                @($newPaths | Where-Object { $_ -ceq "b/$relative" }).Count -ne 1 -or
                ($diffPaths.Count -gt 0 -and @($diffPaths | Where-Object { $_ -ceq "a/$relative b/$relative" }).Count -ne 1)) {
            throw 'Unexpected patched walker file path'
        }
        $target = Join-Path $patched $relative
        New-Item -ItemType Directory -Force (Split-Path -Parent $target) | Out-Null
        [IO.File]::WriteAllText($target, [IO.File]::ReadAllText((Join-Path $UpstreamJava $relative)).Replace("`r`n", "`n"), $utf8)
        if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -cne $expected[$relative]) {
            throw "Unexpected normalized upstream source: $relative"
        }
    }
    $previousLazyFetch = $env:GIT_NO_LAZY_FETCH
    $env:GIT_NO_LAZY_FETCH = '1'
    Push-Location $Repo
    try {
        & git apply --no-index --check "--directory=$relativeBuild/upstream" $patchCopy
        if ($LASTEXITCODE -ne 0) { throw 'Walker patch preflight failed' }
        & git apply --no-index "--directory=$relativeBuild/upstream" $patchCopy
        if ($LASTEXITCODE -ne 0) { throw 'Walker patch application failed' }
        & git apply --no-index --reverse --check "--directory=$relativeBuild/upstream" $patchCopy
        if ($LASTEXITCODE -ne 0) { throw 'Applied walker patch verification failed' }
    } finally {
        Pop-Location
        $env:GIT_NO_LAZY_FETCH = $previousLazyFetch
    }
    # Keep the source pin, original patch and native package-level AStarCellPoint access.
    # Only generated names change. The stock walker classes must remain in the native JAR.
    foreach ($originalName in $classNames.Keys) {
        $content = [IO.File]::ReadAllText((Join-Path $patched "$walkerPackage/$originalName.java"))
        foreach ($name in $classNames.Keys) {
            $content = [regex]::Replace($content, '\b' + $name + '\b', $classNames[$name])
        }
        $target = Join-Path $generated "$walkerPackage/$($classNames[$originalName]).java"
        [IO.File]::WriteAllText($target, $content, $utf8)
    }
    Write-Host "walker.patch SHA256 $((Get-FileHash -LiteralPath $patchCopy -Algorithm SHA256).Hash)"
    return $generated
}

function Assert-NoStockWalkerClasses([string] $Classes) {
    $walkerClasses = Join-Path $Classes 'net/rptools/maptool/client/walker/astar'
    if ((Test-Path -LiteralPath $walkerClasses) -and
            (Get-ChildItem -LiteralPath $walkerClasses -File -Filter '*.class' | Where-Object {
                $_.Name -match '^(AbstractAStarWalker|AStarSquareEuclideanWalker)(\$.*)?\.class$'
            })) {
        throw "Stock walker classes would shadow the pinned MapTool JAR in $walkerClasses. Rebuild into a clean classes directory."
    }
}
