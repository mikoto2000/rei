param(
    [Parameter(Mandatory)][ValidateSet('control','timed-09')][string]$Mode,
    [Parameter(Mandatory)][ValidatePattern('^(?:[ABC]|shard-0[1-9])$')][string]$Lane
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$target='target/java-pilot'
$evidence='target/regression-tests'
foreach ($path in $target,$evidence,'target/surefire-reports','target/architecture') {
    if (Test-Path -LiteralPath $path) {throw "Expected new pilot output: $path"}
}
$null=New-Item -ItemType Directory -Path $target
if ($Mode -eq 'control') {
    $selection=@(switch ($Lane) {
        'A' {
            '-Dsurefire.includesFile=.github/ci/java-shard-a.txt'
            '-Dsurefire.excludes=**/*$*'
            '-Dsurefire.excludesFile=.github/ci/java-shard-c.txt'
            '-Darchitecture.report=true'
        }
        'B' {
            '-Dsurefire.excludes=**/*$*'
            '-Dsurefire.excludesFile=.github/ci/java-shard-a.txt'
        }
        'C' { '-Dsurefire.includesFile=.github/ci/java-shard-c.txt' }
        default {throw 'Unknown control lane'}
    })
} else {
    python -B scripts/java-ci-pilot.py includes $Mode $Lane "$target/includes.txt"
    if ($LASTEXITCODE) {throw 'Timed selection generation failed'}
    $selection=@("-Dsurefire.includesFile=$target/includes.txt")
    if ($Lane -eq 'shard-01') {$selection+='-Darchitecture.report=true'}
}
$testSources=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
git ls-files -- 'src/test/java/*.java' | ForEach-Object {[void]$testSources.Add($_)}
if ($LASTEXITCODE) {throw 'Could not identify tracked test sources'}
$started=[DateTimeOffset]::UtcNow.ToString('o')
.\mvnw.cmd -B -Pfull "-Djava.io.tmpdir=$env:TEMP" '-Dmaven.test.redirectTestOutputToFile=true' @selection test *>&1 |
    ForEach-Object {
        if ([string]$_ -cmatch '\A\[INFO\] Running (?<suite>(?:[A-Za-z_][A-Za-z0-9_]*\.)*[A-Za-z_][A-Za-z0-9_]*)(?:\$[A-Za-z0-9_$]+)?\z') {
            $suite=$Matches.suite
            if ($testSources.Contains("src/test/java/$($suite.Replace('.', '/')).java")) {Write-Output "Running $suite"}
        }
    }
$maven=$LASTEXITCODE
$finished=[DateTimeOffset]::UtcNow.ToString('o')
Write-Output "Maven exit code: $maven"
if ($maven) {exit $maven}
& ./.github/ci/export-regression-tests.ps1
$exported=[DateTimeOffset]::UtcNow.ToString('o')
@{mavenStartedUtc=$started;mavenFinishedUtc=$finished;exportFinishedUtc=$exported;mavenExit=$maven} |
    ConvertTo-Json | Set-Content -LiteralPath "$target/clock.json" -Encoding utf8
python -B scripts/java-ci-pilot.py stamp $Mode $Lane 'target/surefire-reports' $evidence 'target/architecture' "$target/verified-architecture" "$target/clock.json"
exit $LASTEXITCODE
