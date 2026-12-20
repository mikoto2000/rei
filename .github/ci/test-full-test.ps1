param([string]$Output = ('target/ci-full-fixture-' + [Guid]::NewGuid().ToString('N')))

$ErrorActionPreference = 'Stop'
$pwsh = (Get-Process -Id $PID).Path
$secret = 'SYNTHETIC_AUTH_703_DO_NOT_PUBLISH'
$wrapper = @'
@echo off
set REI_FIXTURE_SECRET=SYNTHETIC_AUTH_703_DO_NOT_PUBLISH
pwsh -NoProfile -File fixture.ps1 %*
exit /b %errorlevel%
'@
$fixture = @'
$ErrorActionPreference = 'Stop'
$mode = Get-Content mode.txt
$secret = $env:REI_FIXTURE_SECRET
[Console]::WriteLine("Authorization: Bearer $secret")
[Console]::Error.WriteLine("Credentials are synthetic: $secret")
[Console]::WriteLine("[INFO] Running dev.fixture.$secret")
[Environment]::GetCommandLineArgs() | Select-Object -Skip 4 | Set-Content arguments.txt
if ($mode -in 'orphan', 'timeout') {
    Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile -File child.ps1' -WindowStyle Hidden
    $wait = [Diagnostics.Stopwatch]::StartNew()
    while (!(Test-Path child.pid) -and $wait.ElapsedMilliseconds -lt 3000) { Start-Sleep -Milliseconds 50 }
}
if ($mode -eq 'volume') {
    $line = ('x' * 8192) + $secret + [Environment]::NewLine
    $payload = [Text.Encoding]::UTF8.GetBytes($line * 512)
    [Console]::OpenStandardOutput().Write($payload, 0, $payload.Length)
    [Console]::OpenStandardError().Write($payload, 0, $payload.Length)
    Start-Sleep -Milliseconds 750
}
[Console]::WriteLine("[INFO] Running dev.fixture.ExampleTest$('$' + $secret)")
[Console]::WriteLine('[INFO] Running dev.fixture.eXaMpLeTest')
if ($mode -eq 'failure') {
    [Console]::WriteLine('[ERROR] Tests run: 4, Failures: 1, Errors: 0, Skipped: 1, Time elapsed: 0.12 s <<< FAILURE! -- in dev.fixture.ExampleTest')
    exit 7
}
[Console]::WriteLine('[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 0.12 s -- in dev.fixture.ExampleTest')
if ($mode -eq 'timeout') { Start-Sleep -Seconds 30 }
'@
$child = @'
$PID | Set-Content child.pid
$watch = [Diagnostics.Stopwatch]::StartNew()
while ($watch.Elapsed.TotalSeconds -lt 30) {
    if (Select-String -LiteralPath target/ci-full-diagnostics.jsonl -Pattern '"phase":"before-deadline"' -Quiet) {
        New-Item -ItemType File -Path checkpoint-seen.txt -Force | Out-Null
    }
    Start-Sleep -Milliseconds 50
}
'@

function Require([bool]$Condition, [string]$Failure) {
    if (!$Condition) { throw $Failure }
}

foreach ($case in @(
    @{ mode = 'success'; code = 0; shard = 'A' }
    @{ mode = 'failure'; code = 7; shard = 'B' }
    @{ mode = 'volume'; code = 0; shard = 'C' }
    @{ mode = 'orphan'; code = 0; shard = 'B' }
    @{ mode = 'timeout'; code = 124; shard = 'B' }
)) {
    $mode = $case.mode
    $root = (New-Item -ItemType Directory -Path (Join-Path $Output "$mode checkout")).FullName
    $ci = New-Item -ItemType Directory -Path (Join-Path $root '.github/ci')
    Copy-Item (Join-Path $PSScriptRoot 'full-test.ps1'), (Join-Path $PSScriptRoot 'WindowsRegressionJob.cs') $ci
    $package = New-Item -ItemType Directory -Path (Join-Path $root 'src/test/java/dev/fixture')
    Set-Content (Join-Path $package 'ExampleTest.java') 'package dev.fixture; class ExampleTest {}'
    Set-Content (Join-Path $root 'mvnw.cmd') $wrapper -Encoding ascii
    Set-Content (Join-Path $root 'fixture.ps1') $fixture
    Set-Content (Join-Path $root 'child.ps1') $child
    Set-Content (Join-Path $root 'mode.txt') $mode
    $fixtureTemp = (New-Item -ItemType Directory -Path (Join-Path $root "tmp $secret")).FullName

    Push-Location $root
    $originalTemp = $env:TEMP
    try {
        $env:TEMP = $fixtureTemp
        $timeout = if ($mode -eq 'timeout') { 5 } else { 12 }
        $watch = [Diagnostics.Stopwatch]::StartNew()
        & $pwsh -NoProfile -File .github/ci/full-test.ps1 -TimeoutSeconds $timeout -Shard $case.shard *> console.log
        $observedExit = $LASTEXITCODE
        $watch.Stop()
        Require ($observedExit -eq $case.code) "$mode returned $observedExit, expected $($case.code)"
        Require ($watch.Elapsed.TotalSeconds -lt ($timeout + 12)) "$mode exceeded its deadline and cleanup allowance"
        $diagnostics = Get-Content target/ci-full-diagnostics.jsonl -Raw
        $console = Get-Content console.log -Raw
        Require ($console.TrimEnd() -ceq $diagnostics.TrimEnd()) "$mode console contains unexpected output"
        Require (!$diagnostics.Contains($secret) -and !$diagnostics.Contains('mvnw.cmd') -and
            !$diagnostics.Contains('-Djava.io.tmpdir=') -and !$diagnostics.Contains('REI_FIXTURE_SECRET')) "$mode leaked credentials, arguments or the command"
        $records = @(Get-Content target/ci-full-diagnostics.jsonl | ConvertFrom-Json)
        $final = $records[-1]
        Require ($final.phase -eq 'finished' -and $final.exitCode -eq $case.code) "$mode has an incorrect final record"
        Require ($final.cleanup -eq 'verified' -and $final.activeProcesses -eq 0) "$mode left work in its job"
        Require ($final.completedTests -eq 4 -and $final.completedSuites -eq 1) "$mode has incorrect progress counts"
        Require ($final.lastStarted -eq 'dev.fixture.ExampleTest' -and $final.lastCompleted -eq 'dev.fixture.ExampleTest') "$mode did not report the allowlisted class"
        Require ($final.cpuMs -gt 0 -and $final.writeBytes -gt 0) "$mode did not record process accounting"
        Require ((Get-Content target/ci-full.stderr.log -Raw).Contains($secret)) "$mode did not exercise stderr"
        $arguments = Get-Content arguments.txt
        Require ('-B' -in $arguments -and '-Pfull' -in $arguments -and 'test' -in $arguments -and
            "-Djava.io.tmpdir=$fixtureTemp" -in $arguments) "$mode changed Maven arguments or temporary path quoting"
        switch ($case.shard) {
            'A' {
                Require ('-Dsurefire.includesFile=.github/ci/java-shard-a.txt' -in $arguments -and
                    '-Dsurefire.excludesFile=.github/ci/java-shard-c.txt' -in $arguments -and
                    '-Dsurefire.excludes=**/*$*' -in $arguments -and
                    '-Darchitecture.report=true' -in $arguments) 'Shard A arguments changed'
            }
            'B' {
                Require ('-Dsurefire.excludesFile=.github/ci/java-shard-a.txt' -in $arguments -and
                    '-Dsurefire.excludes=**/*$*' -in $arguments) 'Shard B arguments changed'
            }
            'C' { Require ('-Dsurefire.includesFile=.github/ci/java-shard-c.txt' -in $arguments) 'Shard C arguments changed' }
        }
        if ($mode -eq 'volume') {
            Require ((Get-Item target/ci-full.stdout.log).Length -gt 4MB -and
                (Get-Item target/ci-full.stderr.log).Length -gt 4MB -and $final.skippedStdoutBytes -gt 0) 'Large output did not exercise bounded sampling'
        }
        if ($mode -in 'orphan', 'timeout') {
            $childId = [int](Get-Content child.pid)
            Require (!(Get-Process -Id $childId -ErrorAction SilentlyContinue)) "$mode left its child running"
        }
        if ($mode -eq 'orphan') {
            Require (($records | Where-Object phase -eq 'wrapper-exited').activeProcesses -gt 0) 'Wrapper exit did not leave a child to recover'
        }
        if ($mode -eq 'timeout') {
            $checkpoint = $records | Where-Object phase -eq 'before-deadline'
            $deadline = $records | Where-Object phase -eq 'deadline-reached'
            Require ($checkpoint.mavenMs -lt ($timeout * 1000) -and (Test-Path checkpoint-seen.txt)) 'Checkpoint was not visible to the live child before its deadline'
            Require ($deadline.activeProcesses -gt 1 -and $null -eq $final.mavenExitCode) 'Deadline did not record the running tree'
        }
    } finally {
        $env:TEMP = $originalTemp
        Pop-Location
    }
    Write-Output ("{0} PASS, exit {1}, {2:N2}s" -f $mode, $observedExit, $watch.Elapsed.TotalSeconds)
}
