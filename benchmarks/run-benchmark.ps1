# Runs the aggregator several times and records wall time, OS peak working set (memory actually
# touched) and peak private bytes (memory committed by the process).
# Usage (from the repo root, after `mvn package`):
#   powershell -ExecutionPolicy Bypass -File benchmarks\run-benchmark.ps1 [-Java <path to java.exe>]
param(
    [string]$Java = "java",
    [string]$InputFile = "ad_data.csv",
    [string]$OutputDir = "results"
)

$jar = "target\ad-aggregator.jar"
$recommended = @("-Xmx16m", "-XX:+UseSerialGC")
$scenarios = @(
    @{ Label = "recommended (-Xmx16m -XX:+UseSerialGC), all cores"; Args = $recommended },
    @{ Label = "recommended (-Xmx16m -XX:+UseSerialGC), all cores"; Args = $recommended },
    @{ Label = "recommended (-Xmx16m -XX:+UseSerialGC), all cores"; Args = $recommended },
    @{ Label = "-Xmx16m with default G1, all cores";                Args = @("-Xmx16m") },
    @{ Label = "-Xmx16m with default G1, all cores";                Args = @("-Xmx16m") },
    @{ Label = "JVM defaults, all cores";                           Args = @() },
    @{ Label = "JVM defaults, all cores";                           Args = @() },
    @{ Label = "recommended, 4 threads";                            Args = $recommended; Extra = @("--threads", "4") },
    @{ Label = "recommended, 1 thread";                             Args = $recommended; Extra = @("--threads", "1") }
)

$cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
$ramGb = [math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB, 1)
$inputBytes = (Get-Item $InputFile).Length
"Date: $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
# The numbers describe this commit only; "-dirty" means uncommitted changes were measured.
# Changes under benchmarks\, such as this log being written, are not counted.
$commit = (& git rev-parse --short HEAD 2>$null)
if (-not $commit) {
    $commit = "unknown"
} else {
    & git diff --quiet HEAD -- . ':(exclude)benchmarks'
    if ($LASTEXITCODE -ne 0) { $commit += "-dirty" }
}
"Commit: $commit"
"Machine: $($cpu.Name.Trim()), $($cpu.NumberOfLogicalProcessors) logical CPUs, $ramGb GB RAM"
"Java: $((& $Java -version 2>&1 | Select-Object -First 1))"
"Input: $InputFile ($inputBytes bytes)"
""

foreach ($scenario in $scenarios) {
    $arguments = @($scenario.Args) + @("-jar", $jar, "--input", $InputFile, "--output", $OutputDir) + @($scenario.Extra)
    $startInfo = New-Object System.Diagnostics.ProcessStartInfo $Java
    $startInfo.Arguments = $arguments -join " "
    $startInfo.WorkingDirectory = (Get-Location).Path
    $startInfo.RedirectStandardOutput = $true
    $startInfo.UseShellExecute = $false

    $stopwatch = [Diagnostics.Stopwatch]::StartNew()
    $process = [Diagnostics.Process]::Start($startInfo)
    $peak = 0
    $peakPrivate = 0
    while (-not $process.HasExited) {
        $process.Refresh()
        if ($process.PeakWorkingSet64 -gt $peak) { $peak = $process.PeakWorkingSet64 }
        if ($process.PeakPagedMemorySize64 -gt $peakPrivate) { $peakPrivate = $process.PeakPagedMemorySize64 }
        Start-Sleep -Milliseconds 20
    }
    $stdout = $process.StandardOutput.ReadToEnd()
    $process.WaitForExit()
    $stopwatch.Stop()

    "[{0}] exit={1}, process wall time={2:N2} s, OS peak working set={3:N1} MB, peak private (committed) bytes={4:N1} MB" -f `
        $scenario.Label, $process.ExitCode, $stopwatch.Elapsed.TotalSeconds, ($peak / 1MB), ($peakPrivate / 1MB)
    ($stdout.Trim() -split "`r?`n" | ForEach-Object { "    $_" }) -join "`n"
}
