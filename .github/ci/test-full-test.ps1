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
$mavenArguments = [Environment]::GetCommandLineArgs() | Select-Object -Skip 4
if ($mode -like 'summary-b-correlation-launch-*' -or $mode -like 'summary-b-targeted-*') {
    [pscustomobject]@{MavenArgs = $env:MAVEN_ARGS; MavenOpts = $env:MAVEN_OPTS; DebugOptions = $env:MAVEN_DEBUG_OPTS; SkipRc = $env:MAVEN_SKIP_RC} |
        ConvertTo-Json -Compress | Set-Content -LiteralPath launch-env.json
}
$excluded = @($mavenArguments | Where-Object { $_.StartsWith('-Dsurefire.excludesFile=') })
$snapshot = if ($excluded.Count -eq 1) { $excluded[0].Substring('-Dsurefire.excludesFile='.Length) }
if ($snapshot -and [IO.Path]::IsPathFullyQualified($snapshot)) {
    $launchRoster = [IO.File]::ReadAllText($snapshot)
    if ($launchRoster -cne [IO.File]::ReadAllText((Join-Path $PWD '.github/ci/java-shard-a.txt'))) {
        throw 'The launched snapshot did not match the original roster.'
    }
    $selectionMarker = if ($mode -eq 'parallel') { "$env:REI_FIXTURE_RUN.selection.txt" } else { 'selection.txt' }
    Set-Content -LiteralPath $selectionMarker $snapshot
}
if ($mode -eq 'parallel') {
    [Console]::WriteLine("fixture-origin=$env:REI_FIXTURE_RUN")
} else {
    $mavenArguments | Set-Content arguments.txt
}
if ($mode -in 'failure', 'orphan', 'timeout', 'volume', 'volume-flood' -or $mode -like 'summary-*') {
    Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile -File child.ps1' -WindowStyle Hidden
    $wait = [Diagnostics.Stopwatch]::StartNew()
    while (!(Test-Path child.pid) -and $wait.ElapsedMilliseconds -lt 3000) { Start-Sleep -Milliseconds 50 }
}
if ($mode -in 'volume', 'volume-flood') {
    $line = ('x' * 8192) + $secret + [Environment]::NewLine
    $repeat = if ($mode -eq 'volume-flood') { 2048 } else { 512 }
    $payload = [Text.Encoding]::UTF8.GetBytes($line * $repeat)
    [Console]::OpenStandardOutput().Write($payload, 0, $payload.Length)
    [Console]::OpenStandardError().Write($payload, 0, $payload.Length)
    Start-Sleep -Milliseconds 750
}
[Console]::WriteLine("[INFO] Running dev.fixture.ExampleTest$('$' + $secret)")
[Console]::WriteLine('[INFO] Running dev.fixture.eXaMpLeTest')
if ($mode -like 'summary-*' -and $mode -ne 'summary-missing') {
    $reports = New-Item -ItemType Directory -Force -Path target/surefire-reports
    if ($mode -like 'summary-b-targeted-*') {
        $passing = '<testsuite failures="0" errors="0"><!--' + ('x' * (84 * 1024)) + '--></testsuite>'
        $passCount = if ($mode -eq 'summary-b-targeted-tail') { 110 } else { 12 }
        foreach ($i in 1..$passCount) {
            [IO.File]::WriteAllText((Join-Path $reports ('TEST-000-pass-{0:D3}.xml' -f $i)), $passing)
        }
        $type = 'dev.fixture.ZedTest'
        $name = if ($mode -eq 'summary-b-targeted-ambiguous') { 'overloaded[1]' } else { 'breaksAfterMany[12]' }
        $kind = if ($mode -eq 'summary-b-targeted-ambiguous') { 'error' } else { 'failure' }
        $failures = [int]($kind -eq 'failure')
        $errors = [int]($kind -eq 'error')
        $xml = '<testsuite name="' + $type + '" failures="' + $failures + '" errors="' + $errors + '">' +
            '<testcase classname="' + $type + '" name="' + $name + '">' +
            '<' + $kind + ' message="' + $secret + '">' + $secret + '</' + $kind + '></testcase>'
        $valid = Join-Path $reports "TEST-$type.xml"
        [IO.File]::WriteAllText($valid, $xml + '</testsuite>')
        $stale = Join-Path $reports 'TEST-dev.fixture.TwinTest.xml'
        [IO.File]::WriteAllText($stale, $xml.Replace($type, 'dev.fixture.TwinTest') + '</testsuite>')
        [IO.File]::SetLastWriteTimeUtc($stale, [DateTime]::UtcNow.AddDays(-1))
        [IO.File]::WriteAllText((Join-Path $reports 'TEST-dev.other.TwinTest.xml'), $xml.Replace($type, 'dev.other.TwinTest'))
        if ($mode -eq 'summary-b-targeted-tail') {
            [Console]::WriteLine('[ERROR] Failures:')
            [Console]::WriteLine("[ERROR]   TwinTest.breaksAfterMany:10 ${secret}")
            [Console]::WriteLine("[ERROR]   ZedTest.breaksAfterMany:10 ${secret}")
            [Console]::WriteLine('[ERROR] Tests run: 111, Failures: 1, Errors: 0, Skipped: 0')
        }
        exit 7
    }
    if ($mode -eq 'summary-mixed') {
        $xml = '<testsuite name="dev.fixture.ExampleTest" failures="1" errors="1">' +
            '<testcase classname="dev.fixture.ExampleTest" name="expectedFailure[1] ' + $secret + '">' +
            '<failure type="org.opentest4j.AssertionFailedError" message="' + $secret + '">' + $secret + '</failure></testcase>' +
            '<testcase classname="dev.fixture.ExampleTest" name="' + $secret + '">' +
            '<error type="' + $secret + '" message="' + $secret + '"/></testcase></testsuite>'
        Set-Content -LiteralPath (Join-Path $reports 'TEST-dev.fixture.ExampleTest.xml') -Value $xml -Encoding utf8
        Set-Content -LiteralPath (Join-Path $reports 'TEST-invalid.xml') -Value '<testsuite' -Encoding utf8
        Set-Content -LiteralPath (Join-Path $reports 'TEST-doctype.xml') -Value '<!DOCTYPE testsuite [<!ENTITY canary "fixture">]><testsuite/>' -Encoding utf8
        [IO.File]::WriteAllText((Join-Path $reports 'TEST-oversized.xml'), ('x' * 524289))
        $stale = Join-Path $reports 'TEST-stale.xml'
        Set-Content -LiteralPath $stale -Value $xml -Encoding utf8
        [IO.File]::SetLastWriteTimeUtc($stale, [DateTime]::UtcNow.AddDays(-1))
        Set-Content -LiteralPath (Join-Path $reports 'TEST-unlisted.xml') -Value ($xml.Replace('dev.fixture.ExampleTest', "dev.fixture.$secret")) -Encoding utf8
        Set-Content -LiteralPath (Join-Path $reports 'TEST-unselected.xml') -Value ($xml.Replace('dev.fixture.ExampleTest', 'dev.fixture.UnselectedTest')) -Encoding utf8
    } elseif ($mode -eq 'summary-boundaries') {
        $xml = '<testsuite name="dev.fixture.ExampleTest" failures="2" errors="0">' +
            '<testcase classname="dev.fixture.ExampleTest" name="helperOnly"/>' +
            '<foreign:sibling xmlns:foreign="urn:synthetic"><failure type="java.lang.IllegalStateException"/></foreign:sibling>' +
            '<testcase classname="dev.fixture.ExampleTest" name="helperOnly"><failure type="java.lang.AssertionError"/></testcase>' +
            '<testcase classname="dev.fixture.ExampleTest" name="commentOnly"><failure type="org.opentest4j.AssertionFailedError"/></testcase>' +
            '</testsuite>'
        Set-Content -LiteralPath (Join-Path $reports 'TEST-dev.fixture.ExampleTest.xml') -Value $xml -Encoding utf8
        Set-Content -LiteralPath (Join-Path $reports 'TEST-truncated-passing.xml') -Value '<testsuite failures="0" errors="0"><testcase' -Encoding utf8
        Set-Content -LiteralPath (Join-Path $reports 'TEST-wellformed-passing.xml') -Value '<testsuite failures="0" errors="0"><testcase/></testsuite>' -Encoding utf8
    } elseif ($mode -eq 'summary-output') {
        foreach ($i in 1..20) {
            $class = "dev.fixture.ExampleCase$i"
            $xml = '<testsuite name="' + $class + '" failures="1" errors="0">' +
                '<testcase classname="' + $class + '"><failure type="java.lang.AssertionError"/></testcase></testsuite>'
            Set-Content -LiteralPath (Join-Path $reports "TEST-$class.xml") -Value $xml -Encoding utf8
        }
    } elseif ($mode -in 'summary-counts-limit', 'summary-b-priority') {
        $count = [int]($mode -eq 'summary-counts-limit')
        $xml = '<testsuite failures="' + $count + '" errors="0"><!--' + ('x' * (510 * 1024)) + '--></testsuite>'
        foreach ($i in 1..17) {
            [IO.File]::WriteAllText((Join-Path $reports "TEST-000-success-$i.xml"), $xml)
        }
    }
    if ($mode -like 'summary-b-correlation-*') {
        $class = if ($mode -in 'summary-b-correlation-roster', 'summary-b-correlation-same-timestamps') { 'RosterATest' } else { 'ZedTest' }
        $type = "dev.fixture.$class"
        $failures = if ($mode -eq 'summary-b-correlation-kind') { 0 } else { 1 }
        $errors = if ($mode -in 'summary-b-correlation-kind', 'summary-b-correlation-partial') { 1 } else { 0 }
        $xml = '<testsuite name="' + $type + '" failures="' + $failures + '" errors="' + $errors + '">'
        if ($failures) { $xml += '<testcase classname="' + $type + '"><failure message="' + $secret + '"/></testcase>' }
        if ($errors) { $xml += '<testcase classname="' + $type + '"><error message="' + $secret + '"/></testcase>' }
        Set-Content -LiteralPath (Join-Path $reports "TEST-$type.xml") -Value ($xml + '</testsuite>') -Encoding utf8
        if ($mode -eq 'summary-b-correlation-changed') {
            Set-Content -LiteralPath '.github/ci/java-shard-a.txt' 'dev/fixture/RosterATest.java'
        }
        if ($mode -eq 'summary-b-correlation-checkout-missing') {
            Remove-Item -LiteralPath '.github/ci/java-shard-a.txt'
        }
        if ($mode -eq 'summary-b-correlation-same-timestamps') {
            $file = Get-Item -LiteralPath '.github/ci/java-shard-a.txt'
            $write = $file.LastWriteTimeUtc
            $created = $file.CreationTimeUtc
            $before = Get-Content -LiteralPath $file.FullName -Raw
            $after = $before.Replace('dev/fixture/RosterATest.java', 'dev/fixture/ExampleTest.java')
            [IO.File]::WriteAllText($file.FullName, $after)
            [IO.File]::SetLastWriteTimeUtc($file.FullName, $write)
            [IO.File]::SetCreationTimeUtc($file.FullName, $created)
            $file.Refresh()
            if ($before -ceq $after -or $file.LastWriteTimeUtc -ne $write -or $file.CreationTimeUtc -ne $created) {
                throw 'Fixture did not change content while restoring both timestamps.'
            }
            Set-Content -LiteralPath roster-timestamps-restored.txt 'changed=true same-write=true same-creation=true'
            if ($launchRoster) {
                if ([IO.File]::ReadAllText($snapshot) -cne $launchRoster -or $launchRoster -cnotmatch 'RosterATest\.java') {
                    throw 'The Maven argument stopped referring to its original exclusion bytes.'
                }
                $immutable = $false
                try { [IO.File]::AppendAllText($snapshot, '# fixture write attempt') }
                catch [IO.IOException] { $immutable = $true }
                if (!$immutable) { throw 'The launched snapshot allowed a write.' }
                Set-Content -LiteralPath roster-snapshot-leased.txt 'original=true write-blocked=true'
            }
        }
        [Console]::WriteLine("[ERROR] Tests run: 1, Failures: 1, Errors: 0, Skipped: 0, Time elapsed: 0.12 s <<< FAILURE! -- in $type")
        exit 7
    }
    if ($mode -like 'summary-b-*') {
        $classes = if ($mode -eq 'summary-b-entry-limit') { 1..10 | ForEach-Object { "Bulk${_}Test" } }
            else { $secret, 'SupportHarness', 'ZedTest' }
        foreach ($class in $classes) {
            $type = "dev.fixture.$class"
            $xml = '<testsuite name="' + $type + '" failures="1" errors="1"><testcase classname="' + $type +
                '" name="' + $secret + '"><failure type="org.opentest4j.AssertionFailedError" message="' + $secret +
                '"/></testcase><testcase classname="' + $type + '"><error type="java.io.IOException">' + $secret +
                '</error></testcase></testsuite>'
            if ($mode -eq 'summary-b-mismatch' -and $class -eq 'ZedTest') {
                $xml = $xml.Replace('dev.fixture.ZedTest', 'dev.fixture.UnselectedTest')
                Set-Content -LiteralPath (Join-Path $reports 'TEST-dev.fixture.UnselectedTest.xml') -Value $xml -Encoding utf8
            } elseif ($mode -eq 'summary-b-entry-limit') {
                $xml = $xml.Replace('errors="1"', 'errors="0"').Replace('<testcase classname="' + $type +
                    '"><error type="java.io.IOException">' + $secret + '</error></testcase>', '')
            }
            Set-Content -LiteralPath (Join-Path $reports "TEST-$type.xml") -Value $xml -Encoding utf8
            $errors = if ($mode -eq 'summary-b-entry-limit') { 0 } else { 1 }
            [Console]::WriteLine("[ERROR] Tests run: $(1 + $errors), Failures: 1, Errors: $errors, Skipped: 0, Time elapsed: 0.12 s <<< FAILURE! -- in $type")
        }
        exit 7
    }
}
if ($mode -eq 'failure' -or $mode -like 'summary-*') {
    [Console]::WriteLine('[ERROR] Tests run: 4, Failures: 1, Errors: 0, Skipped: 1, Time elapsed: 0.12 s <<< FAILURE! -- in dev.fixture.ExampleTest')
    exit 7
}
[Console]::WriteLine('[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 0.12 s -- in dev.fixture.ExampleTest')
if ($mode -eq 'build-failure') {
    [Console]::WriteLine('[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 1')
    [Console]::WriteLine("[ERROR] Failed to execute a non-test Maven goal: $secret")
    exit 7
}
if ($mode -eq 'maven-returned-124') { exit 124 }
if ($mode -eq 'timeout') {
    New-Item -ItemType Directory -Force -Path target/surefire-reports | Out-Null
    Set-Content -LiteralPath target/surefire-reports/TEST-before-deadline.xml '<testsuite failures="0" errors="0"/>'
    Start-Sleep -Seconds 30
}
'@
$child = @'
$PID | Set-Content child.pid
$watch = [Diagnostics.Stopwatch]::StartNew()
while ($watch.Elapsed.TotalSeconds -lt 30) {
    $files = Get-ChildItem -Path target/ci-full-diagnostics/*/ci-full-diagnostics.jsonl -ErrorAction SilentlyContinue
    if ($files -and ($files | Select-String -Pattern '"phase":"before-deadline"' -Quiet)) {
        New-Item -ItemType File -Path checkpoint-seen.txt -Force | Out-Null
    }
    Start-Sleep -Milliseconds 50
}
'@

function Require([bool]$Condition, [string]$Failure) {
    if (!$Condition) { throw $Failure }
}

function New-Fixture([string]$Name, [string]$Mode) {
    $root = (New-Item -ItemType Directory -Path (Join-Path $Output "$Name checkout")).FullName
    $ci = New-Item -ItemType Directory -Path (Join-Path $root '.github/ci')
    Copy-Item (Join-Path $PSScriptRoot 'full-test.ps1'), (Join-Path $PSScriptRoot 'WindowsRegressionJob.cs'),
        (Join-Path $PSScriptRoot 'WindowsRegressionDiagnostics.cs') $ci
    $summarySource = Join-Path $PSScriptRoot 'SurefireFailureSummary.cs'
    Copy-Item -LiteralPath $summarySource -Destination $ci
    $package = New-Item -ItemType Directory -Path (Join-Path $root 'src/test/java/dev/fixture')
    $methods = @('void expectedFailure() {}', 'void helperOnly() {}', '/*', 'void commentOnly() {}', '*/')
    Set-Content (Join-Path $package 'ExampleTest.java') (@('package dev.fixture;', 'class ExampleTest {') + $methods + '}')
    Set-Content (Join-Path $package 'UnselectedTest.java') 'package dev.fixture; class UnselectedTest {}'
    if ($Mode -like 'summary-b-*') {
        $classes = if ($Mode -eq 'summary-b-entry-limit') { 1..10 | ForEach-Object { "Bulk${_}Test" } }
            else { 'SupportHarness', 'ZedTest', 'RosterATest' }
        foreach ($class in $classes) {
            Set-Content (Join-Path $package "$class.java") "package dev.fixture; class $class {}"
        }
    }
    if ($Mode -like 'summary-b-targeted-*') {
        $source = @'
package dev.fixture;
class ZedTest {
    void breaksAfterMany() {}
    void overloaded() {}
    void overloaded(String value) {}
    /* void breaksAfterMany(String commented) {} */
}
'@
        if ($Mode -eq 'summary-b-targeted-nonvoid-overload') {
            $source = $source.Replace('    void overloaded() {}', '    private static <T> T breaksAfterMany(T input) { return input; }')
        }
        Set-Content (Join-Path $package 'ZedTest.java') $source
        Set-Content (Join-Path $package 'TwinTest.java') 'package dev.fixture; class TwinTest { void breaksAfterMany() {} }'
        $other = New-Item -ItemType Directory -Path (Join-Path $root 'src/test/java/dev/other')
        Set-Content (Join-Path $other 'TwinTest.java') 'package dev.other; class TwinTest { void breaksAfterMany() {} }'
    }
    $allowed = @('dev/fixture/ExampleTest.java')
    if ($Mode -eq 'summary-output') {
        foreach ($i in 1..20) {
            Set-Content (Join-Path $package "ExampleCase$i.java") "package dev.fixture; class ExampleCase$i {}"
            $allowed += "dev/fixture/ExampleCase$i.java"
        }
    }
    if ($Mode -in 'summary-b-correlation-roster', 'summary-b-correlation-same-timestamps') { $allowed += 'dev/fixture/RosterATest.java' }
    if ($Mode -eq 'summary-b-correlation-malformed') { $allowed += 'dev/fixture/*Test.java' }
    if ($Mode -ne 'summary-b-correlation-missing') { Set-Content (Join-Path $ci 'java-shard-a.txt') $allowed }
    $mvn = New-Item -ItemType Directory -Path (Join-Path $root '.mvn')
    if ($Mode -eq 'summary-b-correlation-extra-options') {
        Set-Content (Join-Path $mvn 'maven.config') '-Dtest=ZedTest'
    }
    if ($Mode -eq 'summary-b-correlation-launch-ntp') {
        Set-Content (Join-Path $mvn 'jvm.config') @('--add-opens jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED',
            '--sun-misc-unsafe-memory-access=deny', '--enable-native-access=ALL-UNNAMED')
    }
    if ($Mode -eq 'summary-b-correlation-launch-jvm') {
        Set-Content (Join-Path $mvn 'jvm.config') '-Dtest=ZedTest'
    }
    Set-Content (Join-Path $root 'mvnw.cmd') $wrapper -Encoding ascii
    Set-Content (Join-Path $root 'fixture.ps1') $fixture
    Set-Content (Join-Path $root 'child.ps1') $child
    Set-Content (Join-Path $root 'mode.txt') $Mode
    return $root
}

function Add-FixtureFault($Case, [string]$Root) {
    $path = if ($Case.stage -eq 'summary') { Join-Path $Root '.github/ci/SurefireFailureSummary.cs' }
        else { Join-Path $Root '.github/ci/WindowsRegressionDiagnostics.cs' }
    $source = Get-Content -LiteralPath $path -Raw
    $anchor = switch ($Case.stage) {
        { $_ -in 'init', 'selection-init' } { 'using var identity = WindowsIdentity.GetCurrent();' }
        { $_ -in 'read', 'final-read' } { 'progress.Sample();' }
        'log-write' { 'file.Write(chunk.Bytes);' }
        'summary' { 'var allowlist = countReports ? null : ReadClassAllowlist(repository);' }
        default { 'File.AppendAllText(path, json + Environment.NewLine);' }
    }
    $condition = switch ($Case.stage) {
        'init' { 'name.StartsWith("rei-ci-full-") && File.Exists("fault-trigger.txt") && !File.Exists("fault-hit.txt")' }
        'selection-init' { 'name.StartsWith("rei-ci-selection-") && File.Exists("fault-trigger.txt") && !File.Exists("fault-hit.txt")' }
        'checkpoint' { 'json.Contains("\"phase\":\"before-deadline\"")' }
        'final' { 'json.Contains("\"phase\":\"finished\"")' }
        'final-read' { 'sample.Phase == "finished"' }
        default { 'File.Exists("fault-trigger.txt") && !File.Exists("fault-hit.txt")' }
    }
    $fault = if ($Case.delayMs) { "System.Threading.Thread.Sleep($($Case.delayMs));" }
        elseif ($Case.slow) { 'System.Threading.Thread.Sleep(15000);' }
        elseif ($Case.stage -eq 'selection-init') { 'throw new IOException("' + $secret + '");' }
        else { 'throw new IOException("synthetic diagnostic failure");' }
    Require ($source.IndexOf($anchor) -ge 0 -and $source.IndexOf($anchor) -eq $source.LastIndexOf($anchor)) 'Expected exactly one fault injection point'
    $marker = if ($Case.marker) { $Case.marker } else { 'fault-hit.txt' }
    $injection = "if ($condition) { File.WriteAllText(" + '"' + $marker + '", "hit"); ' + "$fault } "
    Set-Content -LiteralPath $path ($source.Replace($anchor, $injection + $anchor))
    New-Item -ItemType File -Path (Join-Path $Root 'fault-trigger.txt') -Force | Out-Null
}

function Get-Artifacts([string]$OutputFile) {
    $entry = Get-Content -LiteralPath $OutputFile -Raw
    Require ($entry.TrimEnd() -cmatch '^diagnostics-path=target/ci-full-diagnostics/([0-9a-f]{32})/ci-full-diagnostics.jsonl$') 'Expected a single scoped artifact path'
    return @{ RunId = $Matches[1]; Path = $entry.TrimEnd().Substring('diagnostics-path='.Length) }
}

function Assert-PrivateLogs([IO.DirectoryInfo]$Directory, [string]$Evidence) {
    $user = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $system = [Security.Principal.SecurityIdentifier]::new('S-1-5-18')
    $admins = [Security.Principal.SecurityIdentifier]::new('S-1-5-32-544')
    $allowed = @($user.Value, $system.Value, $admins.Value | Sort-Object -Unique)
    foreach ($entry in @($Directory) + @(Get-ChildItem -LiteralPath $Directory.FullName -File)) {
        $acl = Get-Acl -LiteralPath $entry.FullName
        $rules = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]))
        $actual = @($rules | ForEach-Object { $_.IdentityReference.Value } | Sort-Object -Unique)
        $onlyAllowed = !(Compare-Object -ReferenceObject $allowed -DifferenceObject $actual)
        $allFullControl = @($rules | Where-Object {
            $_.AccessControlType -ne 'Allow' -or $_.FileSystemRights -ne 'FullControl'
        }).Count -eq 0
        $ownerIsUser = $acl.GetOwner([Security.Principal.SecurityIdentifier]).Equals($user)
        $inheritedCount = @($rules | Where-Object IsInherited).Count
        [ordered]@{
            item = if ($entry.PSIsContainer) { 'private-directory' } else { $entry.Name }
            ownerIsRunner = $ownerIsUser
            inheritanceProtected = $acl.AreAccessRulesProtected
            inheritedRules = $inheritedCount
            runner = $user.Value -in $actual
            administrators = $admins.Value -in $actual
            system = $system.Value -in $actual
            onlyAllowed = $onlyAllowed
            fullControl = $allFullControl
        } | ConvertTo-Json -Compress | Add-Content -LiteralPath $Evidence
        Require ($onlyAllowed -and $allFullControl -and $ownerIsUser) 'Unexpected raw-log permissions'
        if ($entry.PSIsContainer) {
            Require ($acl.AreAccessRulesProtected -and $inheritedCount -eq 0) 'Raw directory inherited permissions'
        } else {
            Require ($inheritedCount -eq $rules.Count) 'Raw log has permissions other than its directory rules'
        }
    }
}

foreach ($case in @(
    @{ name = 'b-targeted-image-heap'; mode = 'summary-b-targeted-fallback'; code = 7; shard = 'B'; targeted = 'failure'; method = 'breaksAfterMany'; launch = @{ MAVEN_ARGS = '-ntp'; MAVEN_OPTS = '-Xms256m' } }
    @{ name = 'b-targeted-nonvoid-overload'; mode = 'summary-b-targeted-nonvoid-overload'; code = 7; shard = 'B'; targeted = 'failure' }
    @{ name = 'b-targeted-alternate-heap'; mode = 'summary-b-targeted-fallback'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; launch = @{ MAVEN_OPTS = '-Xms512m' }; fallback = $true }
    @{ name = 'b-targeted-combined-heap'; mode = 'summary-b-targeted-fallback'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; launch = @{ MAVEN_OPTS = "-Xms256m -Dsynthetic=$secret" }; fallback = $true }
    @{ name = 'b-targeted-noncanonical-heap'; mode = 'summary-b-targeted-fallback'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; launch = @{ MAVEN_OPTS = '-Xms256m ' }; fallback = $true }
    @{ name = 'b-targeted-final-summary'; mode = 'summary-b-targeted-tail'; code = 7; shard = 'B'; targeted = 'failure'; method = 'breaksAfterMany'; totals = 111 }
    @{ name = 'b-targeted-no-summary'; mode = 'summary-b-targeted-fallback'; code = 7; shard = 'B'; targeted = 'failure'; method = 'breaksAfterMany' }
    @{ name = 'b-targeted-ambiguous-method'; mode = 'summary-b-targeted-ambiguous'; code = 7; shard = 'B'; targeted = 'error' }
    @{ name = 'b-maven-returned-124'; mode = 'maven-returned-124'; code = 124; shard = 'B'; returned124 = $true }
    @{ name = 'b-setup-java-ntp'; mode = 'summary-b-correlation-launch-ntp'; code = 7; shard = 'B'; evidence = 'correlated'; named = 1; kinds = 'failure'; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; launch = @{ MAVEN_ARGS = '-ntp' } }
    @{ name = 'b-debug-options'; mode = 'summary-b-correlation-launch-debug'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; launch = @{ MAVEN_DEBUG_OPTS = '-Dtest=ZedTest' }; fallback = $true }
    @{ name = 'b-mavenrc-pre-cmd'; mode = 'summary-b-correlation-launch-rc'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; rc = 'mavenrc_pre.cmd'; fallback = $true }
    @{ name = 'b-mavenrc-pre-bat'; mode = 'summary-b-correlation-launch-rc'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; rc = 'mavenrc_pre.bat'; fallback = $true }
    @{ name = 'b-ntp-plus-test-selector'; mode = 'summary-b-correlation-launch-args'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; launch = @{ MAVEN_ARGS = '-ntp -Dtest=ZedTest' }; fallback = $true }
    @{ name = 'b-unverified-jvm-config'; mode = 'summary-b-correlation-launch-jvm'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; fallback = $true }
    @{ name = 'b-mavenrc-pre-already-skipped'; mode = 'summary-b-correlation-launch-rc'; code = 7; shard = 'B'; evidence = 'correlated'; named = 1; kinds = 'failure'; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest'; rc = 'mavenrc_pre.cmd'; launch = @{ MAVEN_SKIP_RC = '1' } }
    @{ name = 'b-roster-same-timestamps'; mode = 'summary-b-correlation-same-timestamps'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'checkout_mismatch'; named = 0; counts = 'failure_reports'; seen = 1; read = 1; failed = 1; errored = 0; completed = 1; last = 'RosterATest' }
    @{ name = 'b-unverified-maven-options'; mode = 'summary-b-correlation-extra-options'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest' }
    @{ name = 'b-a-roster-excluded'; mode = 'summary-b-correlation-roster'; code = 7; shard = 'B'; evidence = 'no_correlated_evidence'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'RosterATest' }
    @{ name = 'b-failure-kind-mismatch'; mode = 'summary-b-correlation-kind'; code = 7; shard = 'B'; evidence = 'no_correlated_evidence'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest' }
    @{ name = 'b-failure-kind-partial'; mode = 'summary-b-correlation-partial'; code = 7; shard = 'B'; evidence = 'correlated'; named = 1; kinds = 'failure'; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest' }
    @{ name = 'b-roster-missing'; mode = 'summary-b-correlation-missing'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'snapshot_unavailable'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest' }
    @{ name = 'b-roster-malformed'; mode = 'summary-b-correlation-malformed'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'snapshot_unavailable'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest' }
    @{ name = 'b-roster-copy-error'; mode = 'summary-b-correlation-copy'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'snapshot_unavailable'; named = 0; counts = 'failure_reports'; seen = 1; read = 1; failed = 1; errored = 0; completed = 1; last = 'ZedTest'; stage = 'selection-init'; fallback = $true }
    @{ name = 'b-roster-copy-time-limit'; mode = 'summary-b-correlation-copy'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'snapshot_time_limit'; named = 0; counts = 'failure_reports'; seen = 1; read = 1; failed = 1; errored = 0; completed = 1; last = 'ZedTest'; stage = 'selection-init'; delayMs = 1500; fallback = $true }
    @{ name = 'b-roster-changed'; mode = 'summary-b-correlation-changed'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'checkout_mismatch'; named = 0; countsStatus = 'failure_reports'; completed = 1; last = 'ZedTest' }
    @{ name = 'b-roster-checkout-missing'; mode = 'summary-b-correlation-checkout-missing'; code = 7; shard = 'B'; evidence = 'roster_unavailable'; reason = 'checkout_unavailable'; named = 0; counts = 'failure_reports'; seen = 1; read = 1; failed = 1; errored = 0; completed = 1; last = 'ZedTest' }
    @{ name = 'b-priority-failure-evidence'; mode = 'summary-b-priority'; code = 7; shard = 'B'; evidence = 'correlated'; named = 2; countsStatus = 'failure_reports'; completed = 4; suites = 2; last = 'ZedTest' }
    @{ name = 'b-mismatched-failure-evidence'; mode = 'summary-b-mismatch'; code = 7; shard = 'B'; evidence = 'no_correlated_evidence'; named = 0; countsStatus = 'failure_reports'; completed = 4; suites = 2; last = 'ZedTest' }
    @{ name = 'b-failure-entry-limit'; mode = 'summary-b-entry-limit'; code = 7; shard = 'B'; evidence = 'correlated'; named = 8; limited = $true; countsStatus = 'failure_reports'; completed = 10; last = 'Bulk10Test' }
    @{ name = 'b-build-failure-with-passing-tests'; mode = 'build-failure'; code = 7; shard = 'B'; evidence = 'no_correlated_evidence'; named = 0; countsStatus = 'reports_missing' }
    @{ name = 'b-finished-before-delayed-counts'; mode = 'summary-missing'; code = 7; shard = 'B'; stage = 'summary'; slow = $true; compound = $true }
    @{ name = 'b-report-counts'; mode = 'summary-mixed'; code = 7; shard = 'B'; counts = 'failure_reports'; seen = 7; read = 3; failed = 3; errored = 3 }
    @{ name = 'b-empty-reports'; mode = 'summary-empty'; code = 7; shard = 'B'; counts = 'no_report_xml'; seen = 0; read = 0; failed = 0; errored = 0 }
    @{ name = 'b-report-limit'; mode = 'summary-counts-limit'; code = 7; shard = 'B'; counts = 'input_limit'; seen = 17; read = 15; failed = 0; errored = 0; evidence = 'analysis_limited'; named = 0 }
    @{ name = 'b-roster-unverified-at-report-limit'; mode = 'summary-counts-limit'; code = 7; shard = 'B'; counts = 'input_limit'; seen = 17; read = 15; failed = 0; errored = 0; evidence = 'roster_unavailable'; reason = 'launch_unverified'; named = 0; launch = @{ MAVEN_ARGS = '-ntp -Dtest=ExampleTest' }; fallback = $true }
    @{ name = 'b-report-delay'; mode = 'summary-missing'; code = 7; shard = 'B'; counts = 'time_limit'; seen = 0; read = 0; failed = 0; errored = 0; stage = 'summary'; slow = $true }
    @{ name = 'summary-boundaries'; mode = 'summary-boundaries'; code = 7; shard = 'A'; summary = 'failure_reports' }
    @{ name = 'summary-mixed'; mode = 'summary-mixed'; code = 7; shard = 'A'; summary = 'failure_reports' }
    @{ name = 'summary-missing'; mode = 'summary-missing'; code = 7; shard = 'A'; summary = 'reports_missing' }
    @{ name = 'summary-empty'; mode = 'summary-empty'; code = 7; shard = 'A'; summary = 'no_report_xml' }
    @{ name = 'summary-output'; mode = 'summary-output'; code = 7; shard = 'A'; summary = 'failure_reports' }
    @{ name = 'summary-delay'; mode = 'summary-missing'; code = 7; shard = 'A'; summary = 'time_limit'; stage = 'summary'; slow = $true }
    @{ name = 'summary-deadline'; mode = 'timeout'; code = 124; shard = 'A' }
    @{ name = 'success'; mode = 'success'; code = 0; shard = 'A' }
    @{ name = 'failure'; mode = 'failure'; code = 7; shard = 'B'; counts = 'reports_missing'; seen = 0; read = 0; failed = 0; errored = 0 }
    @{ name = 'c-failure'; mode = 'failure'; code = 7; shard = 'C' }
    @{ name = 'volume'; mode = 'volume'; code = 0; shard = 'C' }
    @{ name = 'orphan'; mode = 'orphan'; code = 0; shard = 'B' }
    @{ name = 'timeout'; mode = 'timeout'; code = 124; shard = 'B'; counts = 'no_failed_test_observed'; seen = 1; read = 1; failed = 0; errored = 0 }
    @{ name = 'init-error'; mode = 'orphan'; code = 0; shard = 'B'; stage = 'init' }
    @{ name = 'artifact-init-error'; mode = 'failure'; code = 7; shard = 'B'; stage = 'artifact-init' }
    @{ name = 'read-error'; mode = 'failure'; code = 7; shard = 'B'; stage = 'read' }
    @{ name = 'final-error'; mode = 'timeout'; code = 124; shard = 'B'; stage = 'final' }
    @{ name = 'final-read-error'; mode = 'orphan'; code = 0; shard = 'B'; stage = 'final-read' }
    @{ name = 'init-delay'; mode = 'orphan'; code = 0; shard = 'B'; stage = 'init'; slow = $true }
    @{ name = 'read-delay'; mode = 'failure'; code = 7; shard = 'B'; stage = 'read'; slow = $true }
    @{ name = 'checkpoint-delay'; mode = 'timeout'; code = 124; shard = 'B'; stage = 'checkpoint'; slow = $true }
    @{ name = 'final-delay'; mode = 'timeout'; code = 124; shard = 'B'; stage = 'final'; slow = $true }
    @{ name = 'log-write-delay'; mode = 'volume-flood'; code = 0; shard = 'C'; stage = 'log-write'; slow = $true }
)) {
    $name = $case.name
    $mode = $case.mode
    $root = New-Fixture $name $mode
    if ($case.stage -eq 'artifact-init') {
        New-Item -ItemType Directory -Path (Join-Path $root 'target') | Out-Null
        Set-Content (Join-Path $root 'target/ci-full-diagnostics') 'synthetic non-directory'
    } elseif ($case.stage) {
        Add-FixtureFault $case $root
    }
    if ($case.compound) {
        Add-FixtureFault @{ stage = 'final-read'; delayMs = 650; marker = 'progress-hit.txt' } $root
    }
    $fixtureTemp = (New-Item -ItemType Directory -Path (Join-Path $root "tmp $secret")).FullName
    $fixtureProfile = (New-Item -ItemType Directory -Path (Join-Path $root 'fixture profile')).FullName
    if ($case.rc) { Set-Content -LiteralPath (Join-Path $fixtureProfile $case.rc) '@set MAVEN_ARGS=-Dtest=ZedTest' }
    Push-Location $root
    $originalTemp = $env:TEMP
    $originalTmp = $env:TMP
    $originalOutput = $env:GITHUB_OUTPUT
    $originalProfile = $env:USERPROFILE
    $originalLaunch = @{}
    try {
        $env:TEMP = $env:TMP = $fixtureTemp
        $env:USERPROFILE = $fixtureProfile
        foreach ($key in @('MAVEN_ARGS', 'MAVEN_OPTS', 'MAVEN_DEBUG_OPTS', 'MAVEN_SKIP_RC')) {
            $originalLaunch[$key] = [Environment]::GetEnvironmentVariable($key)
            $value = if ($case.launch) { $case.launch[$key] }
            [Environment]::SetEnvironmentVariable($key, $value)
        }
        $env:GITHUB_OUTPUT = Join-Path $root 'step-output.txt'
        [IO.File]::WriteAllText($env:GITHUB_OUTPUT, '')
        $timeout = if ($mode -eq 'timeout') { 5 } else { 12 }
        $watch = [Diagnostics.Stopwatch]::StartNew()
        & $pwsh -NoProfile -File .github/ci/full-test.ps1 -TimeoutSeconds $timeout -Shard $case.shard *> console.log
        $observedExit = $LASTEXITCODE
        $watch.Stop()
        Require ($observedExit -eq $case.code) "$name returned $observedExit, expected $($case.code)"
        Require ($watch.Elapsed.TotalSeconds -lt ($timeout + 12)) "$name exceeded its deadline and cleanup allowance"
        if ($case.stage -eq 'artifact-init') {
            Require (!(Get-Content -LiteralPath $env:GITHUB_OUTPUT -Raw)) "$name published an unavailable artifact"
        } elseif ($case.stage) {
            Require (Test-Path fault-hit.txt) "$name did not exercise its diagnostic fault"
        }
        if ($case.slow) { Require ($watch.Elapsed.TotalSeconds -lt 13) "$name waited for the 15 second I/O stall" }
        if ($mode -in 'failure', 'orphan', 'timeout', 'volume', 'volume-flood' -or $mode -like 'summary-*') {
            $childId = [int](Get-Content child.pid)
            Require (!(Get-Process -Id $childId -ErrorAction SilentlyContinue)) "$name left its child running"
        }
        $console = [IO.File]::ReadAllText((Resolve-Path console.log).Path)
        Require (!$console.Contains($secret) -and !$console.Contains('mvnw.cmd') -and
            !$console.Contains('-Djava.io.tmpdir=') -and !$console.Contains('REI_FIXTURE_SECRET')) "$name leaked credentials, arguments or the command"
        $records = @(Get-Content console.log | ConvertFrom-Json)
        $final = $records | Where-Object phase -CEQ 'finished' | Select-Object -Last 1
        $reports = @($records | Where-Object phase -CEQ 'surefire-report-counts')
        if ($case.targeted) {
            $entries = @($reports[0].surefireTestFailures.entries)
            Require ($entries.Count -eq 1 -and $entries[0].testClass -ceq 'dev.fixture.ZedTest' -and
                $entries[0].kind -ceq $case.targeted -and $entries[0].testMethod -ceq $case.method) "$name lost the unique failure evidence"
            $entryFields = ($entries[0].PSObject.Properties.Name | Sort-Object) -join ','
            $expectedEntry = if ($case.method) { 'kind,testClass,testMethod' } else { 'kind,testClass' }
            Require ($entryFields -ceq $expectedEntry) "$name published unapproved fields"
            $totals = $reports[0].surefireTestFailures.mavenTotals
            if ($case.totals) {
                Require ($totals.status -eq 'observed' -and $totals.tests -eq $case.totals -and $totals.failures -eq 1) "$name lost final totals"
                Require ($reports[0].surefireReportCounts.headerOnlyReports -gt 0) "$name did not scan passing headers"
            } else {
                Require ($totals.status -eq 'unobserved' -and $reports[0].surefireReportCounts.headerOnlyReports -eq 12) "$name fabricated summary or full-report evidence"
            }
            Require ($reports[0].surefireReportCounts.readReports -eq 1) "$name did not keep incomplete report evidence separate"
        }
        if ($mode -like 'summary-b-correlation-launch-*' -or $mode -like 'summary-b-targeted-*') {
            $actual = Get-Content -LiteralPath launch-env.json | ConvertFrom-Json
            $expected = if ($case.launch) { $case.launch } else { @{} }
            Require ([string]$actual.MavenArgs -ceq [string]$expected.MAVEN_ARGS -and
                [string]$actual.MavenOpts -ceq [string]$expected.MAVEN_OPTS -and
                [string]$actual.DebugOptions -ceq [string]$expected.MAVEN_DEBUG_OPTS -and
                [string]$actual.SkipRc -ceq [string]$expected.MAVEN_SKIP_RC) "$name changed the Maven launch environment"
        }
        if ($case.returned124) {
            Require ($final.mavenExitCode -eq 124 -and $final.exitCode -eq 124 -and $null -ne $reports[0]) "$name did not distinguish the real Maven return from watchdog expiry"
        }
        if ($mode -eq 'build-failure' -and $case.shard -eq 'B') {
            $totals = $reports[0].surefireTestFailures.mavenTotals
            Require ($totals.status -ceq 'observed' -and $totals.failures -eq 0 -and $totals.errors -eq 0 -and
                $totals.tests -eq 4) "$name misclassified a non-test exit as test failure"
        }
        Require (!$final.surefireReportCounts) "$name changed the existing finished record schema"
        if ($reports.Count) {
            Require ($null -ne $final -and $reports.Count -eq 1 -and $records[-2].phase -ceq 'finished' -and
                $records[-1].phase -ceq 'surefire-report-counts') "$name did not save finished before adding counts"
            $fields = ($reports[0].PSObject.Properties.Name | Sort-Object) -join ','
            Require ($fields -ceq 'phase,shard,surefireReportCounts,surefireTestFailures,timestampUtc') "$name added unexpected fields to the counts record"
            $failureFields = ($reports[0].surefireTestFailures.PSObject.Properties.Name | Sort-Object) -join ','
            $expectedFields = @('entries', 'entriesLimited', 'status')
            if ($case.reason) { $expectedFields += 'rosterUnavailableReason' }
            if ($reports[0].surefireTestFailures.mavenTotals) { $expectedFields += 'mavenTotals' }
            $expectedFields = ($expectedFields | Sort-Object) -join ','
            Require ($failureFields -ceq $expectedFields -and $reports[0].surefireTestFailures.rosterUnavailableReason -ceq $case.reason) `
                "$name did not publish the expected fixed roster reason fields"
        }
        if ($case.evidence) {
            if ($mode -eq 'summary-b-correlation-same-timestamps') {
                Require (Test-Path roster-timestamps-restored.txt) "$name did not exercise the timestamp-preserving rewrite"
                Require (Test-Path roster-snapshot-leased.txt) "$name did not keep the original selection leased while Maven ran"
            }
            $named = $reports[0].surefireTestFailures
            Require ($named.status -ceq $case.evidence -and $named.entries.Count -eq $case.named -and
                $named.entriesLimited -eq [bool]$case.limited) "$name did not preserve the expected named evidence"
            if ($case.countsStatus) {
                Require ($reports[0].surefireReportCounts.status -ceq $case.countsStatus) "$name did not distinguish the report scan result"
            }
            foreach ($entry in $named.entries) {
                $keys = ($entry.PSObject.Properties.Name | Sort-Object) -join ','
                Require ($keys -ceq 'kind,testClass' -and $entry.kind -cin 'failure', 'error') "$name published raw entry fields"
            }
            if ($mode -eq 'summary-b-priority') {
                Require ((($named.entries.kind | Sort-Object) -join ',') -ceq 'error,failure') "$name did not retain both fixed kinds"
                Require (@($named.entries | Where-Object testClass -CNE 'dev.fixture.ZedTest').Count -eq 0) "$name named an unverified class"
            }
            if ($case.kinds) {
                Require ((($named.entries.kind | Sort-Object) -join ',') -ceq $case.kinds -and
                    $named.entries[0].testClass -ceq 'dev.fixture.ZedTest') "$name did not retain only the matching class and kind"
            }
        }
        if ($case.compound) {
            Require ((Test-Path progress-hit.txt) -and (Test-Path fault-hit.txt)) "$name did not exercise both delays"
            $artifact = Get-Artifacts $env:GITHUB_OUTPUT
            $published = @(Get-Content -LiteralPath $artifact.Path | ConvertFrom-Json)
            foreach ($stream in @(@{ records = $records; name = 'console' }, @{ records = $published; name = 'artifact' })) {
                $finished = @($stream.records | Where-Object phase -ceq 'finished')
                Require ($finished.Count -eq 1) "$name lost the finished record on $($stream.name)"
                Require ($finished[0].mavenExitCode -eq 7 -and $finished[0].exitCode -eq 7 -and
                    $finished[0].cleanup -eq 'verified' -and $finished[0].activeProcesses -eq 0 -and
                    $finished[0].completedTests -eq 4) "$name changed the finished record on $($stream.name)"
                $supplement = @($stream.records | Where-Object phase -CEQ 'surefire-report-counts')
                Require (!$supplement.Count -or ($supplement.Count -eq 1 -and
                    $supplement[0].surefireReportCounts.status -ceq 'time_limit')) "$name published unverified counts after the delay"
            }
            Require ($console.TrimEnd() -ceq (Get-Content -LiteralPath $artifact.Path -Raw).TrimEnd()) "$name saved different console and artifact records"
        }
        if (!$case.slow) {
            Require ($final.phase -eq 'finished' -and $final.exitCode -eq $case.code) "$name has an incorrect final record"
            Require ($final.cleanup -eq 'verified' -and $final.activeProcesses -eq 0) "$name left work in its job"
        }
        if ($case.counts) {
            $counts = $reports[0].surefireReportCounts
            Require ($null -ne $counts -and $counts.status -ceq $case.counts) "$name did not report bounded Surefire counts"
            $fields = ($counts.PSObject.Properties.Name | Where-Object { $_ -cnotin 'headerOnlyReports', 'unverifiedHeaders' } | Sort-Object) -join ','
            Require ($fields -ceq 'readReports,reportsWithErrors,reportsWithFailures,seenReports,status') "$name published unexpected report information"
            Require ($counts.seenReports -eq $case.seen -and $counts.readReports -eq $case.read -and
                $counts.reportsWithFailures -eq $case.failed -and $counts.reportsWithErrors -eq $case.errored) "$name has incorrect XML report counts"
            Require ($final.phase -eq 'finished' -and $final.exitCode -eq $case.code -and
                $final.cleanup -eq 'verified' -and $final.activeProcesses -eq 0 -and
                $final.mavenMs -gt 0 -and $final.elapsedMs -ge $final.mavenMs) "$name changed termination diagnostics"
            if ($case.code -eq 124) {
                Require ($null -eq $final.mavenExitCode) "$name invented a Maven exit code after its deadline"
            } else {
                Require ($final.mavenExitCode -eq $case.code) "$name did not report the Maven failure code"
            }
            $published = Get-Artifacts $env:GITHUB_OUTPUT
            $publishedCounts = Get-Content -LiteralPath $published.Path | ConvertFrom-Json | Where-Object phase -CEQ 'surefire-report-counts'
            Require (($publishedCounts.surefireReportCounts | ConvertTo-Json -Compress) -ceq
                ($counts | ConvertTo-Json -Compress)) "$name did not preserve the counts in the artifact"
        } elseif ($case.shard -ne 'B' -or $case.code -eq 0) {
            Require (!($records | Where-Object { $_.PSObject.Properties.Name -contains 'surefireReportCounts' })) "$name gained B counts"
        }
        if ($case.summary) {
            $summary = $final.failureSummary
            Require ($final.phase -eq 'finished' -and $final.mavenExitCode -eq 7 -and
                $final.exitCode -eq 7 -and $final.cleanup -eq 'verified' -and $final.activeProcesses -eq 0) "$name did not preserve the original failure and cleanup"
            Require ($null -ne $summary -and $summary.status -ceq $case.summary) "$name did not report the expected bounded summary"
            Require ([Text.Encoding]::UTF8.GetByteCount(($summary | ConvertTo-Json -Depth 5 -Compress)) -lt 4096) "$name exceeded the summary output limit"
            Require (!$console.Contains($root)) "$name published a checkout path"
            $published = Get-Artifacts $env:GITHUB_OUTPUT
            $publishedFinal = Get-Content -LiteralPath $published.Path -Tail 1 | ConvertFrom-Json
            Require ($publishedFinal.failureSummary.status -ceq $case.summary) "$name did not preserve the summary in the uploaded artifact"
            if ($name -eq 'summary-boundaries') {
                $defects = @()
                if ($summary.entries | Where-Object { $_.PSObject.Properties.Name -contains 'method' }) {
                    $defects += 'unverified helper/comment method exposed'
                }
                if ($summary.seenReports -ne 3 -or $summary.readReports -ne 2 -or $summary.invalidReports -ne 1) {
                    $defects += 'truncated zero-failure document counted as read'
                }
                $types = @($summary.entries | ForEach-Object exceptionType | Sort-Object)
                if (($types -join ',') -cne 'java.lang.AssertionError,org.opentest4j.AssertionFailedError') {
                    $defects += 'foreign sibling failure attributed to previous testcase'
                }
                Require (!$defects.Count) ($defects -join ' | ')
            } elseif ($name -eq 'summary-mixed') {
                Require ($summary.invalidReports -eq 2 -and $summary.oversizedReports -eq 1 -and $summary.staleReports -eq 1 -and
                    $summary.unlistedReports -eq 2) "$name did not distinguish unsafe or stale XML reports"
                Require ($summary.entries.Count -eq 2) "$name did not publish exactly the two safe XML failure entries"
                $failure = $summary.entries | Where-Object kind -eq 'failure'
                $errorEntry = $summary.entries | Where-Object kind -eq 'error'
                Require ($failure.testClass -ceq 'dev.fixture.ExampleTest' -and ($failure.PSObject.Properties.Name -notcontains 'method') -and
                    $failure.exceptionType -ceq 'org.opentest4j.AssertionFailedError' -and $failure.source -ceq 'xml') "$name did not identify the approved test and failure type"
                Require ($errorEntry.testClass -ceq 'dev.fixture.ExampleTest' -and ($errorEntry.PSObject.Properties.Name -notcontains 'method') -and !$errorEntry.exceptionType) "$name included unlisted XML fields"
            } elseif ($name -eq 'summary-output') {
                Require ($summary.entries.Count -eq 8 -and $summary.entriesLimited) "$name did not enforce the failure entry limit"
            } elseif ($name -eq 'summary-delay') {
                Require ($summary.entries.Count -eq 0) "$name published a class before the allowlist was available"
            } else {
                Require ($summary.entries.Count -eq 1 -and $summary.entries[0].testClass -ceq 'dev.fixture.ExampleTest' -and
                    $summary.entries[0].source -ceq 'maven-progress') "$name did not retain the safe Maven class fallback"
            }
        } elseif (!$case.stage) {
            Require ($null -eq $final.failureSummary) "$name published a summary without a Shard A Maven failure"
        }
        if ((!$case.stage -or $case.stage -eq 'selection-init') -and $mode -notlike 'summary-b-targeted-*') {
            $artifact = Get-Artifacts $env:GITHUB_OUTPUT
            $diagnostics = Get-Content -LiteralPath $artifact.Path -Raw
            Require ($console.TrimEnd() -ceq $diagnostics.TrimEnd()) "$name console contains unexpected output"
            $expectedTests = if ($case.completed) { $case.completed } else { 4 }
            $expectedSuites = if ($case.suites) { $case.suites } elseif ($case.completed) { $case.completed } else { 1 }
            $last = if ($case.last) { 'dev.fixture.' + $case.last } else { 'dev.fixture.ExampleTest' }
            Require ($final.completedTests -eq $expectedTests -and $final.completedSuites -eq $expectedSuites) "$name has incorrect progress counts"
            Require ($final.lastStarted -eq 'dev.fixture.ExampleTest' -and $final.lastCompleted -eq $last) "$name did not report the allowlisted class"
            Require ($final.cpuMs -gt 0 -and $final.writeBytes -gt 0) "$name did not record process accounting"
            $private = Get-Item -LiteralPath (Join-Path $fixtureTemp ("rei-ci-full-" + $artifact.RunId))
            Assert-PrivateLogs $private (Join-Path $root 'acl-verification.jsonl')
            $rawErr = Join-Path $private 'stderr.log'
            Require ((Get-Content -LiteralPath $rawErr -Raw).Contains($secret)) "$name did not exercise stderr"
            if ($mode -eq 'volume') {
                Require ((Get-Item -LiteralPath (Join-Path $private 'stdout.log')).Length -gt 4MB -and
                    (Get-Item -LiteralPath $rawErr).Length -gt 4MB -and $final.skippedStdoutBytes -gt 0 -and
                    $final.droppedRawStdoutBytes -eq 0 -and $final.droppedRawStderrBytes -eq 0) 'Large output did not exercise bounded sampling'
            }
        }
        $arguments = Get-Content arguments.txt
        Require ('-B' -in $arguments -and '-Pfull' -in $arguments -and 'test' -in $arguments -and
            "-Djava.io.tmpdir=$fixtureTemp" -in $arguments) "$name changed Maven arguments or temporary path quoting"
        switch ($case.shard) {
            'A' {
                Require ('-Dsurefire.includesFile=.github/ci/java-shard-a.txt' -in $arguments -and
                    '-Dsurefire.excludesFile=.github/ci/java-shard-c.txt' -in $arguments -and
                    '-Dsurefire.excludes=**/*$*' -in $arguments -and
                    '-Darchitecture.report=true' -in $arguments) 'Shard A arguments changed'
            }
            'B' {
                $selection = @($arguments | Where-Object { $_.StartsWith('-Dsurefire.excludesFile=') })
                Require ($selection.Count -eq 1 -and '-Dsurefire.excludes=**/*$*' -in $arguments) 'Shard B arguments changed'
                if ($case.fallback -or $mode -in 'summary-b-correlation-missing', 'summary-b-correlation-malformed', 'summary-b-correlation-extra-options') {
                    Require ($selection[0] -ceq '-Dsurefire.excludesFile=.github/ci/java-shard-a.txt' -and !(Test-Path selection.txt)) "$name did not use the original argument when selection could not be verified"
                    if ($case.stage -eq 'selection-init') {
                        Require (!@(Get-ChildItem -LiteralPath $fixtureTemp -Directory -Filter 'rei-ci-selection-*').Count) `
                            "$name left a private selection directory"
                    }
                } else {
                    $snapshot = Get-Content -LiteralPath selection.txt
                    Require ($selection[0] -ceq "-Dsurefire.excludesFile=$snapshot" -and !(Test-Path (Split-Path $snapshot -Parent)) -and
                        !$console.Contains($snapshot)) "$name did not use and clean the private snapshot without publishing it"
                }
            }
            'C' { Require ('-Dsurefire.includesFile=.github/ci/java-shard-c.txt' -in $arguments) 'Shard C arguments changed' }
        }
        if ($mode -eq 'orphan' -and !$case.stage) {
            Require (($records | Where-Object phase -eq 'wrapper-exited').activeProcesses -gt 0) 'Wrapper exit did not leave a child to recover'
        }
        if ($mode -eq 'timeout' -and !$case.stage) {
            $checkpoint = $records | Where-Object phase -eq 'before-deadline'
            $deadline = $records | Where-Object phase -eq 'deadline-reached'
            Require ($checkpoint.mavenMs -lt ($timeout * 1000) -and (Test-Path checkpoint-seen.txt)) 'Checkpoint was not visible to the live child before its deadline'
            Require ($deadline.activeProcesses -gt 1 -and $null -eq $final.mavenExitCode) 'Deadline did not record the running tree'
        }
    } finally {
        $env:TEMP = $originalTemp
        $env:TMP = $originalTmp
        $env:GITHUB_OUTPUT = $originalOutput
        $env:USERPROFILE = $originalProfile
        foreach ($key in $originalLaunch.Keys) { [Environment]::SetEnvironmentVariable($key, $originalLaunch[$key]) }
        Pop-Location
    }
    Write-Output ("{0} PASS, exit {1}, {2:N2}s" -f $name, $observedExit, $watch.Elapsed.TotalSeconds)
}

$parallelRoot = New-Fixture 'parallel' 'parallel'
$parallelTemp = (New-Item -ItemType Directory -Path (Join-Path $parallelRoot 'tmp')).FullName
$parallelProfile = (New-Item -ItemType Directory -Path (Join-Path $parallelRoot 'fixture profile')).FullName
$children = @{}
try {
    foreach ($id in 'first', 'second') {
        $start = [Diagnostics.ProcessStartInfo]::new($pwsh)
        $start.UseShellExecute = $false
        $start.WorkingDirectory = $parallelRoot
        $start.CreateNoWindow = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        foreach ($arg in '-NoProfile', '-File', '.github/ci/full-test.ps1', '-TimeoutSeconds', '12', '-Shard', 'B') {
            $start.ArgumentList.Add($arg)
        }
        $start.Environment['TEMP'] = $parallelTemp
        $start.Environment['TMP'] = $parallelTemp
        $start.Environment['USERPROFILE'] = $parallelProfile
        $start.Environment['GITHUB_OUTPUT'] = Join-Path $parallelRoot "$id.output"
        $start.Environment['REI_FIXTURE_RUN'] = $id
        $children[$id] = [Diagnostics.Process]::Start($start)
    }
    $artifactPaths = @()
    $snapshotPaths = @()
    foreach ($id in 'first', 'second') {
        $process = $children[$id]
        Require ($process.WaitForExit(20 * 1000) -and $process.ExitCode -eq 0) "$id parallel run did not succeed"
        $stdout = $process.StandardOutput.ReadToEnd()
        $stderr = $process.StandardError.ReadToEnd()
        Set-Content -LiteralPath (Join-Path $parallelRoot "$id.console.jsonl") $stdout.TrimEnd()
        Require (!$stderr -and !$stdout.Contains($secret) -and !$stdout.Contains('fixture-origin')) "$id parallel run leaked raw output"
        $artifact = Get-Artifacts (Join-Path $parallelRoot "$id.output")
        $artifactPaths += $artifact.Path
        $snapshot = Get-Content -LiteralPath (Join-Path $parallelRoot "$id.selection.txt")
        $snapshotPaths += $snapshot
        Require (!(Test-Path (Split-Path $snapshot -Parent)) -and !$stdout.Contains($snapshot)) "$id left or published its selection snapshot"
        $private = Get-Item -LiteralPath (Join-Path $parallelTemp ("rei-ci-full-" + $artifact.RunId))
        Assert-PrivateLogs $private (Join-Path $parallelRoot "$id.acl-verification.jsonl")
        $raw = Get-Content -LiteralPath (Join-Path $private 'stdout.log') -Raw
        Require ($raw.Contains("fixture-origin=$id") -and ([regex]::Matches($raw, 'fixture-origin=').Count -eq 1)) "$id raw log collided with the other run"
    }
    Require (($artifactPaths | Sort-Object -Unique).Count -eq 2) 'Concurrent runs published the same artifact path'
    Require (($snapshotPaths | Sort-Object -Unique).Count -eq 2) 'Concurrent runs used the same selection path'
    Write-Output 'parallel PASS, same checkout, distinct private logs and artifacts'
} finally {
    foreach ($process in $children.Values) {
        if (!$process.HasExited) { $process.Kill() }
        $process.Dispose()
    }
}
