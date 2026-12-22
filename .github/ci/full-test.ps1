param([ValidateRange(1, 1800)][int]$TimeoutSeconds = 1200, [ValidateSet("A", "B", "C")][string]$Shard)

$ErrorActionPreference = 'Stop'
$repository = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
# An explicit excludes file replaces Surefire's default nested-class exclusion.
$selection = switch ($Shard) {
    'A' { ' "-Dsurefire.includesFile=.github/ci/java-shard-a.txt" "-Dsurefire.excludes=**/*$*" "-Dsurefire.excludesFile=.github/ci/java-shard-c.txt" "-Darchitecture.report=true"' }
    'B' { ' "-Dsurefire.excludes=**/*$*" "-Dsurefire.excludesFile=.github/ci/java-shard-a.txt"' }
    'C' { ' "-Dsurefire.includesFile=.github/ci/java-shard-c.txt"' }
    default { '' }
}
$elapsed = [Diagnostics.Stopwatch]::StartNew()
$mavenElapsed = [Diagnostics.Stopwatch]::new()
$job = $process = $diagnostics = $mavenExitCode = $finalAccounting = $finalActiveProcesses = $null
$assigned = $false
$captureStarted = $false
$cleanup = 'not-needed'
$result = 125

function Post-Diagnostic([string]$Phase) {
    if ($null -eq $diagnostics) { return }
    try {
        $accounting = $finalAccounting
        if ($assigned) {
            try { $accounting = $job.Sample() } catch { }
        }
        $exitCode = if ($Phase -eq 'finished') { $result } else { $null }
        $diagnostics.Post($Phase, $elapsed.ElapsedMilliseconds, $mavenElapsed.ElapsedMilliseconds,
            $accounting, $finalActiveProcesses, $mavenExitCode, $cleanup, $exitCode)
    } catch { }
}

function Get-MavenLaunchRejection {
    param([Diagnostics.ProcessStartInfo]$Start)

    $options = $Start.Environment
    # setup-java adds -ntp. Accept that single logging option without interpreting an argument string.
    if ($options['MAVEN_ARGS'] -and $options['MAVEN_ARGS'] -cne '-ntp') { return [MavenLaunchRejection]::MavenArguments }
    foreach ($key in 'MAVEN_OPTS', 'MAVEN_DEBUG_OPTS', 'JVM_CONFIG_MAVEN_OPTS', 'JAVA_TOOL_OPTIONS',
        'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'MAVEN_BASEDIR', 'MAVEN_PROJECTBASEDIR', 'MAVEN_USER_HOME', 'MVNW_REPOURL') {
        if ($options[$key]) { return [MavenLaunchRejection]::LauncherEnvironment }
    }

    try {
        $mvn = Get-Item -LiteralPath (Join-Path $repository '.mvn') -Force -ErrorAction Stop
        if (!$mvn.PSIsContainer -or ($mvn.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            return [MavenLaunchRejection]::ProjectDirectory
        }
        foreach ($name in 'maven.config', 'extensions.xml') {
            if (Test-Path -LiteralPath (Join-Path $mvn.FullName $name) -ErrorAction Stop) {
                return [MavenLaunchRejection]::ProjectConfiguration
            }
        }

        $jvm = Join-Path $mvn.FullName 'jvm.config'
        if (Test-Path -LiteralPath $jvm -ErrorAction Stop) {
            $config = Get-Item -LiteralPath $jvm -Force -ErrorAction Stop
            if ($config.PSIsContainer -or ($config.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $config.Length -gt 4096) {
                return [MavenLaunchRejection]::JvmConfiguration
            }
            # Only the repository's compiler-module and runtime access flags are recognized.
            $safeJvm = '\A(?:--add-(?:exports|opens) jdk\.compiler/com\.sun\.tools\.javac\.[a-z]+=' +
                'ALL-UNNAMED|--enable-native-access=ALL-UNNAMED|--sun-misc-unsafe-memory-access=deny)\z'
            foreach ($line in Get-Content -LiteralPath $config.FullName -ErrorAction Stop) {
                if ($line -and $line -cnotmatch $safeJvm) { return [MavenLaunchRejection]::JvmConfiguration }
            }
        }

        # Maven 3.10.2 mvn.cmd can run profile-local .bat and .cmd hooks before or after Maven.
        if ($options['MAVEN_SKIP_RC']) {
            if ($options['MAVEN_SKIP_RC'] -cmatch '\A[A-Za-z0-9_-]+\z') { return [MavenLaunchRejection]::None }
            return [MavenLaunchRejection]::RcPolicy
        }
        $profilePath = $options['USERPROFILE']
        if (!$profilePath -or ![IO.Path]::IsPathFullyQualified($profilePath)) { return [MavenLaunchRejection]::UserProfile }
        $userProfile = Get-Item -LiteralPath $profilePath -Force -ErrorAction Stop
        if (!$userProfile.PSIsContainer -or ($userProfile.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            return [MavenLaunchRejection]::UserProfile
        }
        foreach ($name in 'mavenrc_pre.bat', 'mavenrc_pre.cmd', 'mavenrc_post.bat', 'mavenrc_post.cmd') {
            if (Test-Path -LiteralPath (Join-Path $userProfile.FullName $name) -ErrorAction Stop) {
                return [MavenLaunchRejection]::RcHook
            }
        }
        return [MavenLaunchRejection]::None
    } catch {
        return [MavenLaunchRejection]::ConfigurationUnavailable
    }
}

try {
    Add-Type -Path (Join-Path $PSScriptRoot 'WindowsRegressionJob.cs'),
        (Join-Path $PSScriptRoot 'WindowsRegressionDiagnostics.cs'), (Join-Path $PSScriptRoot 'SurefireFailureSummary.cs')
    $job = [WindowsRegressionJob]::new()
    $diagnostics = [WindowsRegressionDiagnostics]::new($repository, [Guid]::NewGuid().ToString('N'),
        $Shard, $TimeoutSeconds, $env:GITHUB_OUTPUT)
    $start = [Diagnostics.ProcessStartInfo]::new($env:ComSpec)
    if ($Shard -eq 'B') {
        $launchRejection = Get-MavenLaunchRejection $start
        if ($launchRejection -eq [MavenLaunchRejection]::None) {
            $snapshot = $diagnostics.PrepareMavenSelection()
            if ($snapshot) {
                $start.Environment['REI_CI_SHARD_B_EXCLUSIONS'] = $snapshot
                $selection = ' "-Dsurefire.excludes=**/*$*" "-Dsurefire.excludesFile=%REI_CI_SHARD_B_EXCLUSIONS%"'
            }
        } else {
            $diagnostics.RecordMavenLaunchRejection($launchRejection)
        }
    }
    # cmd reads one line before launching the wrapper, so no child can start before job assignment.
    $start.Arguments = '/d /v:off /s /c "set /p REI_CI_START=&& .\mvnw.cmd -B -Pfull "-Djava.io.tmpdir=%TEMP%"' +
        $selection + ' test"'
    $start.WorkingDirectory = $repository
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.StandardInputEncoding = [Text.Encoding]::ASCII
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    Post-Diagnostic 'starting'
    $process = [Diagnostics.Process]::Start($start)
    $diagnostics.Start($process)
    $captureStarted = $true
    $job.Assign($process)
    $assigned = $true
    $mavenElapsed.Start()
    $process.StandardInput.WriteLine('start')
    $process.StandardInput.Close()
    Post-Diagnostic 'running'

    $deadlineMs = $TimeoutSeconds * 1000
    $checkpointMs = $deadlineMs - [Math]::Min(30000, $deadlineMs / 2)
    $checkpointSaved = $false
    $nextProgressMs = 15000
    while ($true) {
        $remainingMs = $deadlineMs - $mavenElapsed.ElapsedMilliseconds
        if ($remainingMs -le 0) {
            $mavenElapsed.Stop()
            $result = 124
            Post-Diagnostic 'deadline-reached'
            break
        }
        if ($process.WaitForExit([int][Math]::Min(500, $remainingMs))) {
            $mavenElapsed.Stop()
            $mavenExitCode = $process.ExitCode
            $result = $mavenExitCode
            Post-Diagnostic 'wrapper-exited'
            break
        }
        if (!$checkpointSaved -and $mavenElapsed.ElapsedMilliseconds -ge $checkpointMs) {
            Post-Diagnostic 'before-deadline'
            $checkpointSaved = $true
        } elseif ($mavenElapsed.ElapsedMilliseconds -ge $nextProgressMs) {
            Post-Diagnostic 'progress'
            $nextProgressMs = $mavenElapsed.ElapsedMilliseconds + 15000
        }
    }
} catch {
    $mavenElapsed.Stop()
    Post-Diagnostic 'monitor-error'
} finally {
    try {
        if ($assigned) {
            $cleanup = 'incomplete'
            # Always request termination, even if job accounting is unavailable.
            $job.Terminate()
            $cleanupElapsed = [Diagnostics.Stopwatch]::StartNew()
            $finalActiveProcesses = $job.ActiveProcesses()
            while ($cleanupElapsed.ElapsedMilliseconds -lt 10000 -and $finalActiveProcesses -gt 0) {
                Start-Sleep -Milliseconds 100
                $finalActiveProcesses = $job.ActiveProcesses()
            }
            if ($finalActiveProcesses -eq 0) { $cleanup = 'verified' }
            try { $finalAccounting = $job.Sample() } catch { }
        } elseif ($null -ne $process -and !$process.HasExited) {
            # The startup gate has never been opened in this case.
            $process.Kill()
            $cleanup = if ($process.WaitForExit(10000)) { 'verified' } else { 'incomplete' }
        }
    } catch {
        $cleanup = 'incomplete'
    } finally {
        if ($null -ne $job) { $job.Dispose() }
    }
    $assigned = $false
    if ($result -eq 0 -and $cleanup -eq 'incomplete') { $result = 125 }
    $flush = [Diagnostics.Stopwatch]::StartNew()
    $selectionCleanup = if ($null -ne $diagnostics) { $diagnostics.ReleaseMavenSelection() }
    Post-Diagnostic 'finished'
    try {
        # Give healthy sinks a short flush window only after the job has been closed.
        if ($null -ne $process -and (!$captureStarted -or $diagnostics.WaitForFinalRecord(1000))) {
            $process.Dispose()
        }
    } catch { }
    try {
        if ($null -ne $selectionCleanup) {
            [void]$selectionCleanup.Wait([int][Math]::Max(0, (1000 - $flush.ElapsedMilliseconds)))
        }
    } catch { }
}
exit $result
