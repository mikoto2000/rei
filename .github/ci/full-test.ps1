param([ValidateRange(1, 1800)][int]$TimeoutSeconds = 1200, [ValidateSet("A", "B", "C")][string]$Shard)

$ErrorActionPreference = 'Stop'
$repository = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$artifacts = Join-Path $repository 'target'
New-Item -ItemType Directory -Force -Path $artifacts | Out-Null
$stdout = Join-Path $artifacts 'ci-full.stdout.log'
$stderr = Join-Path $artifacts 'ci-full.stderr.log'
$diagnostics = Join-Path $artifacts 'ci-full-diagnostics.jsonl'
[IO.File]::WriteAllText($diagnostics, '')
[IO.File]::WriteAllText($stdout, '')
[IO.File]::WriteAllText($stderr, '')

# An explicit excludes file replaces Surefire's default nested-class exclusion.
$selection = switch ($Shard) {
    'A' { ' "-Dsurefire.includesFile=.github/ci/java-shard-a.txt" "-Dsurefire.excludes=**/*$*" "-Dsurefire.excludesFile=.github/ci/java-shard-c.txt" "-Darchitecture.report=true"' }
    'B' { ' "-Dsurefire.excludes=**/*$*" "-Dsurefire.excludesFile=.github/ci/java-shard-a.txt"' }
    'C' { ' "-Dsurefire.includesFile=.github/ci/java-shard-c.txt"' }
    default { '' }
}
$elapsed = [Diagnostics.Stopwatch]::StartNew()
$mavenElapsed = [Diagnostics.Stopwatch]::new()
$job = $process = $progress = $mavenExitCode = $finalAccounting = $null
$assigned = $false
$cleanup = 'not-needed'
$result = 125

function Write-Diagnostic([string]$Phase) {
    $accounting = $finalAccounting
    if ($assigned) {
        try { $accounting = $job.Sample() } catch { }
    }
    $record = [ordered]@{
        timestampUtc = [DateTime]::UtcNow.ToString('o')
        shard = $Shard
        phase = $Phase
        elapsedMs = $elapsed.ElapsedMilliseconds
        mavenMs = $mavenElapsed.ElapsedMilliseconds
        deadlineSeconds = $TimeoutSeconds
        completedSuites = $progress.CompletedSuites
        completedTests = $progress.CompletedTests
        lastStarted = $progress.LastStarted
        lastCompleted = $progress.LastCompleted
        skippedStdoutBytes = $progress.SkippedBytes
        skippedLongLines = $progress.SkippedLongLines
        stdoutReadable = $progress.ReadAvailable
        activeProcesses = $accounting.ActiveProcesses
        cpuMs = if ($null -ne $accounting) { [long](($accounting.UserTime + $accounting.KernelTime) / 10000) } else { $null }
        readBytes = $accounting.Io.ReadBytes
        writeBytes = $accounting.Io.WriteBytes
        mavenExitCode = $mavenExitCode
        cleanup = $cleanup
        exitCode = if ($Phase -eq 'finished') { $result } else { $null }
    }
    $json = $record | ConvertTo-Json -Compress
    [IO.File]::AppendAllText($diagnostics, $json + [Environment]::NewLine)
    Write-Output $json
}

try {
    Write-Diagnostic 'starting'
    Add-Type -Path (Join-Path $PSScriptRoot 'WindowsRegressionJob.cs')
    $job = [WindowsRegressionJob]::new()
    $progress = [SurefireProgress]::new($stdout, (Join-Path $repository 'src/test/java'))
    $start = [Diagnostics.ProcessStartInfo]::new($env:ComSpec)
    # cmd reads one line before launching the wrapper, so no child can start before job assignment.
    $start.Arguments = '/d /v:off /s /c "set /p REI_CI_START=&& .\mvnw.cmd -B -Pfull "-Djava.io.tmpdir=%TEMP%"' +
        $selection + ' test 1>target\ci-full.stdout.log 2>target\ci-full.stderr.log"'
    $start.WorkingDirectory = $repository
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $process = [Diagnostics.Process]::Start($start)
    $job.Assign($process)
    $assigned = $true
    $mavenElapsed.Start()
    $process.StandardInput.WriteLine('start')
    $process.StandardInput.Close()
    Write-Diagnostic 'running'

    $deadlineMs = $TimeoutSeconds * 1000
    $checkpointMs = $deadlineMs - [Math]::Min(30000, $deadlineMs / 2)
    $checkpointSaved = $false
    $nextProgressMs = 15000
    while ($true) {
        $remainingMs = $deadlineMs - $mavenElapsed.ElapsedMilliseconds
        if ($remainingMs -le 0) {
            $mavenElapsed.Stop()
            $result = 124
            Write-Diagnostic 'deadline-reached'
            break
        }
        if ($process.WaitForExit([int][Math]::Min(500, $remainingMs))) {
            $mavenElapsed.Stop()
            $mavenExitCode = $process.ExitCode
            $result = $mavenExitCode
            Write-Diagnostic 'wrapper-exited'
            break
        }
        $progress.Sample()
        if (!$checkpointSaved -and $mavenElapsed.ElapsedMilliseconds -ge $checkpointMs) {
            Write-Diagnostic 'before-deadline'
            $checkpointSaved = $true
        } elseif ($mavenElapsed.ElapsedMilliseconds -ge $nextProgressMs) {
            Write-Diagnostic 'progress'
            $nextProgressMs = $mavenElapsed.ElapsedMilliseconds + 15000
        }
    }
} catch {
    $mavenElapsed.Stop()
    if ($result -ne 124) { $result = 125 }
    Write-Diagnostic 'monitor-error'
} finally {
    try {
        if ($assigned) {
            $cleanup = 'incomplete'
            if ($job.Sample().ActiveProcesses -gt 0) {
                $job.Terminate()
                $cleanupElapsed = [Diagnostics.Stopwatch]::StartNew()
                while ($cleanupElapsed.ElapsedMilliseconds -lt 10000 -and $job.Sample().ActiveProcesses -gt 0) {
                    Start-Sleep -Milliseconds 100
                }
            }
            $finalAccounting = $job.Sample()
            if ($finalAccounting.ActiveProcesses -eq 0) { $cleanup = 'verified' }
        } elseif ($null -ne $process -and !$process.HasExited) {
            # The startup gate has never been opened in this case.
            $process.Kill()
            $cleanup = if ($process.WaitForExit(10000)) { 'verified' } else { 'incomplete' }
        }
    } catch {
        $cleanup = 'incomplete'
    } finally {
        if ($null -ne $job) { $job.Dispose() }
        if ($null -ne $process) { $process.Dispose() }
    }
    if ($result -eq 0 -and $cleanup -eq 'incomplete') { $result = 125 }
    if ($null -ne $progress) { $progress.Sample() }
    $assigned = $false
    Write-Diagnostic 'finished'
}
exit $result
