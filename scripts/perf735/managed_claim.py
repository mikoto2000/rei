"""Build or plan the isolated #735 claim pair. Only the run subcommand starts it."""

import argparse
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tarfile
import tempfile
import time

import sys

sys.dont_write_bytecode = True

from preflight import load_json, report_wave


HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
TARGET = REPO / "target/perf735-claim"
STORAGE = Path("dev/mikoto2000/rei/storage")
MAIN = "dev.mikoto2000.rei.storage.ManagedClaim735"
WALL_SECONDS = 120
SIZE_BYTES = 32 * 1024 * 1024
DRIVE_FLOOR_BYTES = 20 * 1024**3
POLL_SECONDS = 0.5
ARMS = ("outer", "coarse")
HISTORY_PROFILE = "history733"
HISTORY_CELLS = {
    "thin": (0, 0, 192), "terminal": (24, 0, 192),
    "possible": (24, 8, 192), "long-witness": (24, 8, 272),
}
HISTORY_WARMUPS = 2
HISTORY_SAMPLES = 8


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8", newline="\n")


def checkout_commit():
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=REPO, text=True).strip()


def require_committed_inputs():
    dirty = subprocess.check_output(
        ["git", "status", "--porcelain", "--untracked-files=all", "--",
         "src/main", "pom.xml", ".mvn", "scripts/perf735"], cwd=REPO, text=True)
    require(not dirty, "product and measurement inputs must match the checked-out commit")


def require_plain_path(path):
    require(path.resolve() == path, f"path resolves outside its declared location: {path}")
    for part in (*path.parents, path):
        try:
            info = part.lstat()
        except FileNotFoundError:
            continue
        reparse = getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
        require(stat.S_ISDIR(info.st_mode) and not reparse, f"reparse point or non-directory: {part}")


def replace_once(source, anchor, replacement):
    require(source.count(anchor) == 1, f"instrumentation anchor differs: {anchor.splitlines()[0]}")
    return source.replace(anchor, replacement, 1)


def wrap_method(source, signature, next_comment, update):
    start = source.index(signature)
    stop = source.index(next_comment, start)
    return source[:start] + update(source[start:stop]) + source[stop:]


def timed(lines, indent, part, declare=False, selector="active"):
    body = "".join("  " + line if line.strip() else line for line in lines.splitlines(keepends=True))
    local = f"{indent}var claimTiming = ClaimTiming.{selector}();\n" if declare else ""
    return (local + f"{indent}long timingStart = claimTiming == null ? 0 : System.nanoTime();\n"
            f"{indent}try {{\n{body}{indent}}} finally {{\n"
            f"{indent}  if (claimTiming != null)\n"
            f"{indent}    claimTiming.record(ClaimTiming.Part.{part}, timingStart, System.nanoTime());\n"
            f"{indent}}}\n")


def instrument_writer(method):
    commit = "            connection.commit();\n"
    method = replace_once(method, commit, timed(commit, "            ", "COMMIT"))
    opening = "    synchronized (state) {\n"
    ending = "    }\n  }\n\n"
    start = method.index(opening)
    require(method.endswith(ending), "writer monitor end differs")
    body = method[start + len(opening):-len(ending)]
    body = "".join("  " + line if line.strip() else line for line in body.splitlines(keepends=True))
    return (method[:start] + """    var claimTiming = ClaimTiming.active();
    long requested = claimTiming == null ? 0 : System.nanoTime();
    synchronized (state) {
      long acquired = claimTiming == null ? 0 : System.nanoTime();
      try {
""" + body + """      } finally {
        if (claimTiming != null) {
          long released = System.nanoTime();
          claimTiming.record(ClaimTiming.Part.WAIT, requested, acquired);
          claimTiming.record(ClaimTiming.Part.HOLD, acquired, released);
        }
      }
""" + ending)


def instrument_grants(source):
    for method, part, next_method in (("seal", "SEAL", "  // Inconsistency"),
                                      ("verify", "VERIFY", "  public Selection select")):
        def update(block):
            begin = block.index("throws IOException, SQLException {\n") + len("throws IOException, SQLException {\n")
            end = block.rindex("  }\n")
            return block[:begin] + timed(block[begin:end], "    ", part, declare=True) + block[end:]

        source = wrap_method(source, f"  static void {method}(", next_method, update)
    return source


def instrument_exposure(source):
    def update(method):
        start = method.index("          try (var sql =")
        end = method.index("          try (var actions", start)
        block = method[start:end]
        require(block.count("SELECT count(*) - CASE WHEN EXISTS (") == 1,
                "managed exposure query anchor differs")
        return method[:start] + timed(block, "          ", "EXPOSURE", True, "history") + method[end:]

    return wrap_method(source, "  private Operation claimHeld(", "  /**", update)


def instrument_witness(source):
    source = wrap_method(source, "  void verifyGrants(", "  void requireIssued", lambda method:
                         replace_once(method, "GrantProof.projection(c, scope)",
                                      "timedVerifyProjection(c, scope)"))
    body = timed("    return GrantProof.projection(c, scope);\n", "    ", "VERIFY_PROJECTION",
                 True, "history")
    declaration = ("  private static String timedVerifyProjection(Connection c, String scope)"
                   " throws SQLException {\n" + body + "  }\n\n")
    return replace_once(source, "  void requireIssued", declaration + "  void requireIssued")


def tree_hash(path):
    digest = sha256()
    files = sorted(file for file in path.rglob("*") if file.is_file())
    require(files, f"missing build output: {path}")
    for file in files:
        digest.update(file.relative_to(path).as_posix().encode("utf-8") + b"\0")
        digest.update(sha256(file.read_bytes()).digest())
    return digest.hexdigest()


def binary(name):
    found = shutil.which(name)
    require(found is not None, f"{name} is unavailable")
    return Path(found).resolve()


def java_args(path, arguments):
    require(all('"' not in arg and not any(c in arg for c in "\r\n") for arg in arguments),
            "unsupported character in Java argument")
    path.write_text("\n".join(f'"{arg}"' for arg in arguments) + "\n", encoding="utf-8", newline="\n")


def build_environment(output, javac, ambient):
    home = (output / "home").as_posix()
    temporary = (output / "tmp").as_posix()
    require(all('"' not in path and "\n" not in path and "\r" not in path
                for path in (home, temporary)), "unsupported character in build path")
    env = {key: value for key, value in ambient.items()
           if key.upper() in {"SYSTEMROOT", "WINDIR", "PATH", "LANG", "LC_ALL"}}
    env.update({
        "HOME": home, "USERPROFILE": home, "APPDATA": home, "LOCALAPPDATA": home,
        "TMP": temporary, "TEMP": temporary, "TMPDIR": temporary,
        "JAVA_HOME": str(javac.parent.parent),
        "JAVA_TOOL_OPTIONS": f'-Duser.home="{home}" -Djava.io.tmpdir="{temporary}"',
        "MAVEN_SKIP_RC": "1", "MAVEN_USER_HOME": f"{home}/.m2",
    })
    return env


def maven_command(output, maven, cache):
    build_dir = output / "product/target"
    settings = (output / "settings.xml").as_posix()
    return [
        maven, "-o", "-B", "-s", settings, "-gs", settings,
        f"-Dmaven.repo.local={(output / 'maven-repository').as_posix()}",
        f"-Dmaven.repo.local.tail={cache.as_posix()}",
        f"-Drei.build.directory={build_dir.as_posix()}",
        f"-Dmdep.outputFile={(build_dir / 'classpath.txt').as_posix()}",
        "-DskipTests", "compile", "dependency:build-classpath", "-DincludeScope=runtime",
    ]


def compile_product(output, commit, maven, cache, env):
    # Build the checked-out product in a fresh tree, away from any application data and prior classes.
    project = output / "product"
    project.mkdir()
    archive = subprocess.check_output(
        ["git", "archive", "--format=tar", commit, "--", "pom.xml", ".mvn/jvm.config", "src/main"],
        cwd=REPO)
    with tarfile.open(fileobj=io.BytesIO(archive)) as source:
        source.extractall(project, filter="data")
    (output / "settings.xml").write_text("<settings/>\n", encoding="utf-8")
    log = output / "maven.log"
    with log.open("xb") as stream:
        result = subprocess.run(maven_command(output, maven, cache), cwd=project, env=env,
                                stdout=stream, stderr=subprocess.STDOUT)
    require(result.returncode == 0, f"offline Maven compile failed: {log}")
    return project


def runtime_dependencies(path):
    deps = path.read_text(encoding="utf-8").strip().split(os.pathsep)
    return [Path(entry).resolve(strict=True) for entry in deps]


def build(maven):
    require_committed_inputs()
    commit = checkout_commit()
    require_plain_path(TARGET)
    TARGET.mkdir(parents=True, exist_ok=True)
    javac = binary("javac")
    java = javac.with_name("java.exe" if os.name == "nt" else "java")
    require(java.is_file(), "java and javac must come from the same JDK")
    cache = (Path.home() / ".m2/repository").resolve(strict=True)
    require(cache.is_dir() and "," not in cache.as_posix(), "unsupported offline Maven cache path")
    output = Path(tempfile.mkdtemp(prefix="build-", dir=TARGET))
    for name in ("home", "tmp"):
        (output / name).mkdir()
    env = build_environment(output, javac, os.environ)
    project = compile_product(output, commit, binary(maven), cache, env)
    dependency_file = project / "target/classpath.txt"
    dependencies = runtime_dependencies(dependency_file)
    require(any(path.name == "sqlite-jdbc-3.54.1.0.jar" for path in dependencies),
            "expected SQLite JDBC 3.54.1.0 in resolved runtime classpath")
    baseline = project / "target/classes"
    require((baseline / STORAGE / "StorageDatabase.class").is_file(), "missing product classes")
    source_dir = output / "src"
    classes = output / "classes"
    source_dir.mkdir()
    classes.mkdir()

    product = project / "src/main/java" / STORAGE
    writer = (product / "StorageDatabase.java").read_text(encoding="utf-8")
    grants = (product / "GrantBook.java").read_text(encoding="utf-8")
    (source_dir / "StorageDatabase.java").write_text(
        wrap_method(writer, "  <T> T transactionGuarded(", "  /**", instrument_writer),
        encoding="utf-8", newline="\n")
    (source_dir / "GrantBook.java").write_text(instrument_grants(grants), encoding="utf-8", newline="\n")
    for name, instrument in (("SqliteDelegationLedger.java", instrument_exposure),
                             ("PlanRouteWitness.java", instrument_witness)):
        (source_dir / name).write_text(instrument((product / name).read_text(encoding="utf-8")),
                                       encoding="utf-8", newline="\n")
    for name in ("ClaimTiming.java", "ManagedClaim735.java", "HistoryClaim733.java"):
        shutil.copyfile(HERE / name, source_dir / name)

    classpath = os.pathsep.join(path.as_posix() for path in (baseline, *dependencies))
    args = output / "javac.args"
    java_args(args, ["--release", "25", "-encoding", "UTF-8", "-proc:none", "-cp", classpath,
                     "-d", classes.as_posix(), *[f.as_posix() for f in sorted(source_dir.glob("*.java"))]])
    with (output / "javac.log").open("wb") as log:
        result = subprocess.run([javac, f"@{args}"], cwd=output, env=env,
                                stdout=log, stderr=subprocess.STDOUT)
    require(result.returncode == 0, f"javac failed: {output / 'javac.log'}")
    require((classes / STORAGE / "ManagedClaim735.class").is_file(), "missing claim runner class")
    manifest = {
        "base": commit, "directory": str(output), "java": str(java), "javac": str(javac),
        "classpath": os.pathsep.join((classes.as_posix(), classpath)),
        "sourceSha256": tree_hash(source_dir), "overlaySha256": tree_hash(classes),
        "baselineSha256": tree_hash(baseline),
        "dependencyClasspathSha256": sha256(dependency_file.read_bytes()).hexdigest(),
    }
    write_json(TARGET / "build.json", manifest)
    print(json.dumps({key: value for key, value in manifest.items() if key != "classpath"}, indent=2))


def planned(run_id, profile="smoke"):
    require(re.fullmatch(r"[a-z0-9][a-z0-9-]{0,39}", run_id), "invalid run ID")
    commit = checkout_commit()
    root = TARGET / "runs" / run_id
    require_plain_path(root)
    manifest_path = TARGET / "build.json"
    build_manifest = load_json(manifest_path.read_bytes()) if manifest_path.is_file() else {}
    build_present = build_manifest.get("base") == commit
    history = profile == HISTORY_PROFILE
    paths = {arm: {kind: str(root / arm / kind) for kind in ("storage", "independent")}
             for arm in (HISTORY_CELLS if history else ARMS)}
    plan = {
        "base": commit, "build": build_manifest.get("directory") if build_present else None,
        "root": str(root), "rootAvailable": not root.exists(), "paths": paths,
        "sequence": list(ARMS), "writerThreads": 1, "claimsPerArm": 1, "seedClaims": 0,
        "businessTime": "2026-01-01T00:00:00Z", "initialAttemptsPerArm": 1,
        "initialOperationsPerArm": 0, "initialPossiblePerArm": 0, "initialDebitsPerArm": 0,
        "fingerprint": "SHA-256 of logical startup/Grant/Attempt/operation/journal state and witness inventory",
        "deadlineSeconds": WALL_SECONDS, "scratchBytesLimitAtPoll": SIZE_BYTES, "pollSeconds": POLL_SECONDS,
        "driveFloorBytes": DRIVE_FLOOR_BYTES,
        "cutoff": "deadline or observed scratch capacity/free-space limit; preserve root; no retries",
        "originals": ["plan.json", "events.jsonl", "capacity.jsonl", "stdout.log", "stderr.log",
                      "outer-wave.json", "coarse-wave.json", "result.json"],
    }
    if history:
        plan.update({"profile": HISTORY_PROFILE, "sequence": list(HISTORY_CELLS),
                     "warmups": HISTORY_WARMUPS, "samples": HISTORY_SAMPLES,
                     "conditions": {name: list(cell) for name, cell in HISTORY_CELLS.items()},
                     "originals": ["plan.json", "events.jsonl", "capacity.jsonl", "stdout.log",
                                   "stderr.log", "history-wave.json", "result.json"]})
        for key in ("claimsPerArm", "seedClaims", "initialAttemptsPerArm", "initialOperationsPerArm",
                    "initialPossiblePerArm", "initialDebitsPerArm", "fingerprint"):
            del plan[key]
    return root, build_manifest, plan


def size_of(root):
    total = 0
    for path in root.rglob("*"):
        try:
            if path.is_file():
                total += path.stat().st_size
        except FileNotFoundError:
            continue  # A SQLite WAL or temporary file can disappear between observations.
    return total


def supervise(process, root, launched):
    peak = 0
    with (root / "capacity.jsonl").open("x", encoding="utf-8", buffering=1) as samples:
        while True:
            used = size_of(root)
            peak = max(peak, used)
            free = shutil.disk_usage(root).free
            elapsed = time.monotonic() - launched
            samples.write(json.dumps({"elapsedSeconds": elapsed, "observedFileBytes": used,
                                      "filesystemFreeBytes": free}) + "\n")
            reason = None
            if elapsed >= WALL_SECONDS:
                reason = "deadline"
            elif used >= SIZE_BYTES or free < DRIVE_FLOOR_BYTES:
                reason = "capacity"
            if reason is not None:
                if process.poll() is None:
                    process.kill()
                return reason, peak
            if process.poll() is not None:
                return None, peak
            time.sleep(min(POLL_SECONDS, WALL_SECONDS - elapsed))


def run(run_id, profile="smoke"):
    require_committed_inputs()
    root, manifest, plan = planned(run_id, profile)
    require(plan["rootAvailable"], "choose a new run ID")
    require(plan["build"] is not None, "build this commit before running")
    compiled = Path(plan["build"])
    require(compiled.parent == TARGET, "build is outside the dedicated target")
    require_plain_path(compiled)
    baseline = compiled / "product/target/classes"
    dependency_file = compiled / "product/target/classpath.txt"
    require(tree_hash(compiled / "classes") == manifest["overlaySha256"]
            and tree_hash(baseline) == manifest["baselineSha256"]
            and sha256(dependency_file.read_bytes()).hexdigest()
            == manifest["dependencyClasspathSha256"], "build or classpath differs from build manifest")
    classpath = os.pathsep.join(p.as_posix() for p in
                               (compiled / "classes", baseline, *runtime_dependencies(dependency_file)))
    require(classpath == manifest["classpath"], "runtime classpath differs from build manifest")
    require(shutil.disk_usage(TARGET).free >= DRIVE_FLOOR_BYTES + 2 * SIZE_BYTES,
            "scratch budget and free-space reserve unavailable")
    root.mkdir(parents=True)
    for child in ("home", "tmp"):
        (root / child).mkdir()
    args = root / "java.args"
    java_args(args, ["--enable-native-access=ALL-UNNAMED", "-Xshare:off",
                     f"-Duser.home={(root / 'home').as_posix()}",
                     f"-Djava.io.tmpdir={(root / 'tmp').as_posix()}",
                     "-cp", classpath, MAIN, root.as_posix(),
                     *([HISTORY_PROFILE] if profile == HISTORY_PROFILE else [])])
    env = {key: value for key, value in os.environ.items()
           if key.upper() in {"SYSTEMROOT", "WINDIR", "PATH", "LANG", "LC_ALL"}}
    now = datetime.now(timezone.utc)
    plan.update({"launchedUtc": now.isoformat(),
                 "deadlineUtc": (now + timedelta(seconds=WALL_SECONDS)).isoformat(),
                 "overlaySha256": manifest["overlaySha256"], "baselineSha256": manifest["baselineSha256"]})
    write_json(root / "plan.json", plan)
    status = {"state": "unresolved"}
    try:
        with (root / "stdout.log").open("xb") as stdout, (root / "stderr.log").open("xb") as stderr:
            launched = time.monotonic()
            process = subprocess.Popen([manifest["java"], f"@{args}"], cwd=root, env=env,
                                       stdout=stdout, stderr=stderr)
            try:
                reason, peak = supervise(process, root, launched)
                status.update({"cutoff": reason, "peakObservedFileBytes": peak})
                status["jvmReturnCode"] = process.wait(timeout=5)
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait(timeout=5)
    except BaseException as error:
        status["error"] = f"{type(error).__name__}: {error}"
        raise
    finally:
        write_json(root / "result.json", status)
    require(status["cutoff"] is None and status["jvmReturnCode"] == 0, f"pair unresolved: {root}")
    try:
        if profile == HISTORY_PROFILE:
            from summarize_history import validate_run
            results = {"history": validate_run(root, result=status)}
        else:
            results = {arm: report_wave(load_json((root / f"{arm}-wave.json").read_bytes())) for arm in ARMS}
    except Exception as error:
        status["error"] = f"{type(error).__name__}: {error}"
        write_json(root / "result.json", status)
        raise
    status.update({"state": "checked", "arms": results})
    write_json(root / "result.json", status)
    print(root / "result.json")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action")
    actions.add_parser("build").add_argument("--maven", default="mvn", help="installed Maven executable")
    plan = actions.add_parser("plan")
    plan.add_argument("run_id", nargs="?", default="smoke")
    execute = actions.add_parser("run")
    execute.add_argument("run_id")
    execute.add_argument("--execute", action="store_true", required=True, help="start the isolated JVM")
    for action in (plan, execute):
        action.add_argument("--profile", choices=("smoke", HISTORY_PROFILE), default="smoke")
    args = parser.parse_args()
    if args.action == "build":
        build(args.maven)
    elif args.action == "run":
        run(args.run_id, args.profile)
    else:
        print(json.dumps(planned(getattr(args, "run_id", "smoke"), getattr(args, "profile", "smoke"))[2], indent=2))


if __name__ == "__main__":
    main()
