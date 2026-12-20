#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "$0")" && pwd)
artifact=rei-0.0.1-SNAPSHOT.jar

fail() {
  printf '%s\n' "$*" >&2
  exit 1
}

find_java25() {
  local jdk properties
  for jdk in "${JAVA_HOME_25_ARM64:-}" "${JAVA_HOME_25_X64:-}" "${JAVA_HOME_25:-}" \
    "${JAVA_HOME:-}" /usr/lib/jvm/* /opt/hostedtoolcache/Java_Temurin-Hotspot_jdk/25*/arm64; do
    [[ -n "$jdk" && -x "$jdk/bin/java" && -x "$jdk/bin/javac" ]] || continue
    properties=$("$jdk/bin/java" -XshowSettings:properties -version 2>&1) || continue
    if grep -Eq '^ *java.specification.version = 25$' <<<"$properties" &&
      grep -Eq '^ *os.arch = aarch64$' <<<"$properties"; then
      realpath "$jdk"
      return
    fi
  done
  fail 'The runner does not have a working preinstalled AArch64 JDK 25'
}

build() {
  local evidence="$TRIAL_ROOT/evidence" source="$TRIAL_ROOT/source"
  mkdir -p "$evidence" "$source" "$TRIAL_ROOT/build-home"
  exec > >(tee "$evidence/build.log") 2>&1

  local head parent
  head=$(git rev-parse HEAD)
  parent=$(git rev-parse HEAD^)
  [[ "$head" == "$GITHUB_SHA" && "$parent" == "$CANDIDATE_SHA" ]] ||
    fail 'Trial commit or candidate parent SHA does not match'
  printf 'run=%s attempt=%s ref=%s workflow_head=%s candidate=%s\n' \
    "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$GITHUB_REF" "$head" "$parent"
  [[ "$RUNNER_ARCH" == ARM64 && "$(uname -m)" == aarch64 ]] || fail 'Expected native ARM64'
  printf 'runner_arch=%s kernel_arch=%s\n' "$RUNNER_ARCH" "$(uname -m)"
  sed -n '/^PRETTY_NAME=/p; /^VERSION_ID=/p' /etc/os-release
  grep -Eq '^VERSION_ID="?24\.04"?$' /etc/os-release || fail 'Expected Ubuntu 24.04'
  local java_home
  java_home=$(find_java25)
  printf '%s\n' "$java_home" >"$TRIAL_ROOT/java-home"
  "$java_home/bin/java" -XshowSettings:properties -version 2>&1 |
    grep -E 'openjdk version|Runtime Environment|Server VM|^ *os.arch =|^ *java.specification.version ='

  git archive "$CANDIDATE_SHA" | tar -xf - -C "$source"
  cd "$source"
  grep -Fxq \
    'distributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.10.2/apache-maven-3.10.2-bin.zip' \
    .mvn/wrapper/maven-wrapper.properties || fail 'Unexpected Maven Wrapper distribution URL'
  printf '<settings/>\n' >"$TRIAL_ROOT/empty-settings.xml"
  cat >"$TRIAL_ROOT/central-settings.xml" <<'XML'
<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">
  <mirrors>
    <mirror>
      <id>central</id>
      <mirrorOf>*</mirrorOf>
      <url>https://repo.maven.apache.org/maven2</url>
    </mirror>
  </mirrors>
</settings>
XML

  local -a maven=(
    env -i "PATH=$java_home/bin:/usr/bin:/bin" "JAVA_HOME=$java_home"
    "HOME=$TRIAL_ROOT/build-home" "MAVEN_USER_HOME=$TRIAL_ROOT/build-home/.m2"
    MAVEN_SKIP_RC=true sh ./mvnw -B -ntp -C -V
    -gs "$TRIAL_ROOT/empty-settings.xml" -s "$TRIAL_ROOT/central-settings.xml"
    "-Dmaven.repo.local=$TRIAL_ROOT/build-home/.m2/repository"
    -Dmaven.test.skip=true '-Dincludes=io.github.bonede:*'
  )

  "${maven[@]}" '-P!typescript-distribution-probe' dependency:tree package |
    tee "$evidence/control-package.log"
  ! grep -Eq 'io\.github\.bonede:tree-sitter' "$evidence/control-package.log" ||
    fail 'The profile-off control resolved Tree-sitter dependencies'
  "${maven[@]}" -Ptypescript-distribution-probe dependency:tree package |
    tee "$evidence/probe-package.log"
  grep -Fq 'io.github.bonede:tree-sitter:jar:0.25.3:compile' "$evidence/probe-package.log"
  grep -Fq 'io.github.bonede:tree-sitter-typescript:jar:0.23.2:compile' "$evidence/probe-package.log"

  local control="$TRIAL_ROOT/control" probe="$evidence/probe"
  mkdir -p "$control/target" "$probe/target"
  cp start.sh start.bat "$control/"
  cp start.sh start.bat "$probe/"
  cp "target/$artifact" "$control/target/$artifact"
  cp "target/typescript-distribution-probe/$artifact" "$probe/target/$artifact"
  python3 "$script_dir/inspect.py" package "$control/target/$artifact" "$probe/target/$artifact" \
    poc/typescript-distribution/resources/rei-probe/distribution.ts |
    tee "$evidence/package-inspection.log"
  (
    cd "$probe"
    sha256sum start.sh start.bat "target/$artifact" > SHA256SUMS
  )
}

smoke() {
  local java_home
  java_home=$(<"$TRIAL_ROOT/java-home")
  sudo -n /usr/bin/unshare --net /bin/bash -euc '
    /usr/sbin/ip link set lo up
    [[ $(/usr/sbin/ip -o link show | wc -l) -eq 1 ]]
    [[ -z $(/usr/sbin/ip route show default) && -z $(/usr/sbin/ip -6 route show default) ]]
    /usr/sbin/ip -brief link >"$4/evidence/network-namespace.log"
    exec /usr/bin/setpriv --reuid "$1" --regid "$2" --clear-groups --no-new-privs \
      /usr/bin/env -i PATH=/usr/bin:/bin "JAVA_HOME=$3" "TRIAL_ROOT=$4" \
      /bin/bash "$5" isolated
  ' bash "$(id -u)" "$(id -g)" "$java_home" "$TRIAL_ROOT" "$script_dir/probe.sh"
}

isolated() {
  [[ "$(id -u)" != 0 ]] || fail 'The Backend must run as the original non-root runner user'
  local evidence="$TRIAL_ROOT/evidence" mode status=0
  exec > >(tee "$evidence/smoke.log") 2>&1
  for mode in control probe-off probe-on; do
    /bin/bash "$script_dir/probe.sh" run-one "$mode" || status=1
  done
  (cd "$evidence/probe" && sha256sum -c SHA256SUMS) || status=1
  return "$status"
}

stop_if_running() {
  if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
    echo 'cleanup=SIGKILL after test failure'
    kill -KILL "$pid"
    wait "$pid" || true
  fi
}

run_one() {
  local mode="$1" dist="$TRIAL_ROOT/evidence/probe" opt_in=false
  case "$mode" in
    control) dist="$TRIAL_ROOT/control" ;;
    probe-off) ;;
    probe-on) opt_in=true ;;
    *) fail "Unknown runtime case: $mode" ;;
  esac

  local state logs java_options before after deadline status=0 term_at
  state=$(mktemp -d "$TRIAL_ROOT/$mode.XXXXXX")
  logs="$TRIAL_ROOT/evidence/$mode"
  mkdir -p "$state/home" "$state/data" "$logs"
  exec > >(tee "$logs/result.log") 2>&1
  cd "$dist"
  before=$(sha256sum "target/$artifact")
  printf 'case=%s opt_in=%s before=%s\n' "$mode" "$opt_in" "$before"

  # Keep the packaged logback setup and add the thread name to prove shutdown hook execution.
  python3 "$script_dir/inspect.py" log-config "target/$artifact" "$state/logback-spring.xml"
  java_options="-Duser.home=$state/home -Dlogging.config=file:$state/logback-spring.xml"
  java_options+=" -Dlogging.level.org.springframework.boot.availability=DEBUG"
  java_options+=" -Dlogging.level.org.springframework.context.annotation.AnnotationConfigApplicationContext=DEBUG"
  pid=
  trap stop_if_running EXIT

  HOME="$state/home" JAVA_TOOL_OPTIONS="$java_options" REI_DATA_DIR="$state/data" \
    REI_EMBEDDING_ENABLED=false REI_SQLITE_VEC_AUTO_DOWNLOAD=false \
    REI_PROBE_TYPESCRIPT_DISTRIBUTION="$opt_in" LOGGING_FILE_NAME="$logs/backend.log" \
    sh ./start.sh --backend </dev/null >"$logs/stdout.log" 2>"$logs/stderr.log" &
  pid=$!
  deadline=$((SECONDS + 45))
  until grep -Eq 'ReadinessState changed( from [A-Z_]+)? to ACCEPTING_TRAFFIC' "$logs/backend.log" 2>/dev/null; do
    if ! kill -0 "$pid" 2>/dev/null; then
      wait "$pid" || status=$?
      fail "Backend exited before readiness with code $status"
    fi
    (( SECONDS < deadline )) || fail 'Backend did not reach readiness in 45 seconds'
    sleep 0.2
  done

  [[ "$(readlink -f "/proc/$pid/exe")" == "$(readlink -f "$JAVA_HOME/bin/java")" ]] ||
    fail "Launcher PID $pid did not exec the expected Java binary"
  grep -aFxzq -- "target/$artifact" "/proc/$pid/cmdline" ||
    grep -aFxzq -- "$dist/target/$artifact" "/proc/$pid/cmdline" ||
    fail "Launcher PID $pid did not start the expected distribution JAR"
  printf 'ready_pid=%s\n' "$pid"

  if [[ "$opt_in" == true ]]; then
    grep -Eq '^REI_TS_PROBE runtime os=Linux arch=aarch64 java=25.* loader=org\.springframework\.boot\.loader\.launch\.LaunchedClassLoader$' "$logs/stdout.log"
    grep -Eq '^REI_TS_PROBE core=jar:nested:.*tree-sitter-0\.25\.3\.jar.* grammar=jar:nested:.*tree-sitter-typescript-0\.23\.2\.jar' "$logs/stdout.log"
    grep -Fxq 'REI_TS_PROBE grammarAbi=14 setLanguage=true' "$logs/stdout.log"
    grep -Fxq "REI_TS_PROBE import_statement source='./dependency' line=1" "$logs/stdout.log"
    grep -Fxq 'REI_TS_PROBE type_alias_declaration name=ProbeType line=2' "$logs/stdout.log"
    [[ $(grep -Fxc 'REI_TS_PROBE PASS' "$logs/stdout.log") == 1 ]]
  else
    ! grep -Fq 'REI_TS_PROBE' "$logs/stdout.log" || fail 'The inactive probe produced output'
  fi
  python3 "$script_dir/inspect.py" loaded "target/$artifact" "$pid" "$state/home" "$opt_in"

  term_at=$SECONDS
  kill -TERM "$pid"
  printf 'signal=SIGTERM pid=%s\n' "$pid"
  while kill -0 "$pid" 2>/dev/null; do
    (( SECONDS - term_at < 10 )) || fail 'Backend did not exit within 10 seconds of SIGTERM'
    sleep 0.1
  done
  wait "$pid" || status=$?
  pid=
  printf 'exit=%s stop_seconds=%s process_reaped=true\n' "$status" "$((SECONDS - term_at))"
  after=$(sha256sum "target/$artifact")
  printf 'after=%s\n' "$after"
  [[ "$before" == "$after" ]] || fail 'The distribution JAR changed during launch'
  grep -F 'SpringApplicationShutdownHook' "$logs/backend.log" | grep -F 'Closing ' ||
    fail 'Spring context close was not logged by the shutdown hook'
  ! grep -Eq 'has been closed already|Exception in thread "SpringApplicationShutdownHook"|Application run failed' \
    "$logs/backend.log" "$logs/stderr.log" || fail 'Backend reported a shutdown error'
  [[ "$status" == 0 || "$status" == 143 ]] || fail "Unexpected Backend exit code $status"
  echo 'case_result=PASS'
}

case "${1:-}" in
  build) build ;;
  smoke) smoke ;;
  isolated) isolated ;;
  run-one) run_one "$2" ;;
  *) fail 'Usage: probe.sh {build|smoke}' ;;
esac
