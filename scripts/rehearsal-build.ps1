$ErrorActionPreference='Stop'
foreach ($line in Get-Content scripts/rehearsal-versions.txt) {
  $version,$commit=$line.Split(' ')
  if ($version -notmatch '^(2[89]|3[0-79]|4[0-2]|c[23])$' -or $commit -notmatch '^[0-9a-f]{40}$') {throw 'Invalid version'}
  $dir="target/v$version"
  if(Test-Path "$dir/compiled.txt"){
    if ((Get-Content "$dir/compiled.txt") -ne $commit) {throw 'Use a fresh target directory'}
    continue
  }
  if(Test-Path $dir){throw "Use fresh output for $dir"}
  New-Item -ItemType Directory -Path $dir|Out-Null
  git archive --format=tar --output="$dir/source.tar" $commit -- pom.xml src/main .mvn
  if ($LASTEXITCODE) {throw 'git archive'}
  tar -xf "$dir/source.tar" -C $dir
  if ($LASTEXITCODE) {throw 'extract'}
  .\mvnw.cmd -o -f "$dir/pom.xml" -Pfull compile > "$dir/build.log" 2>&1
  if ($LASTEXITCODE) {Get-Content "$dir/build.log" -Tail 12;throw "compile $dir"}
  Set-Content "$dir/compiled.txt" $commit -Encoding ascii
  Write-Output "Built $version $commit"
}
