// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Text;
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal static class NativeHeadlessArtifact
{
    // Use Headless's own resolver so Java dependency ordering and integrity checks stay in one place.
    private const string ResolveScript = """
        $ErrorActionPreference = 'Stop'
        $ProgressPreference = 'SilentlyContinue'
        [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
        . (Join-Path $env:MAPTOOL_RESOLVER_ROOT 'src/MapTool.Headless.Java/ProductionArtifact.ps1')
        $manifestPath = Join-Path $env:MAPTOOL_RESOLVER_ARTIFACT 'production.json'
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        $runtime = Resolve-ProductionArtifact $env:MAPTOOL_RESOLVER_ARTIFACT (Join-Path $env:MAPTOOL_RESOLVER_ROOT 'MapTool-1.18.9.jar') $env:MAPTOOL_RESOLVER_APP -StandaloneOnly:($manifest.companions.Count -eq 0)
        $runtime.ClassPath | ConvertTo-Json -Compress
        """;

    internal static bool TryResolve(string root, string artifact, string app, out string classpath)
    {
        classpath = "";
        if (!OperatingSystem.IsWindows() || !Path.IsPathFullyQualified(artifact) ||
            !File.Exists(Path.Combine(root, "src", "MapTool.Headless.Java", "ProductionArtifact.ps1"))) return false;
        var shell = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
        var start = new ProcessStartInfo(shell)
        {
            UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true,
            CreateNoWindow = true, StandardOutputEncoding = Encoding.UTF8
        };
        foreach (var arg in new[] { "-NoProfile", "-NonInteractive", "-EncodedCommand",
                     Convert.ToBase64String(Encoding.Unicode.GetBytes(ResolveScript)) })
            start.ArgumentList.Add(arg);
        start.Environment.Remove(NativeHostCredential.Variable);
        start.Environment.Remove("PSModulePath");
        start.Environment["MAPTOOL_RESOLVER_ROOT"] = Path.GetFullPath(root);
        start.Environment["MAPTOOL_RESOLVER_ARTIFACT"] = artifact;
        start.Environment["MAPTOOL_RESOLVER_APP"] = app;
        try
        {
            using var process = Process.Start(start);
            if (process is null) return false;
            var stdout = process.StandardOutput.ReadToEndAsync();
            _ = process.StandardError.ReadToEndAsync();
            if (!process.WaitForExit(30_000))
            {
                process.Kill(entireProcessTree: true);
                process.WaitForExit(5_000);
                return false;
            }
            if (process.ExitCode != 0) return false;
            classpath = JsonSerializer.Deserialize<string>(stdout.GetAwaiter().GetResult()) ?? "";
            return classpath.Length > 0;
        }
        catch (Exception error) when (error is System.ComponentModel.Win32Exception or IOException or JsonException or InvalidOperationException)
        {
            return false;
        }
    }
}
