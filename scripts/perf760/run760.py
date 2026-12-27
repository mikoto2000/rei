"""Windows and WSL2 synthetic evidence collection for #767."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shlex
import shutil
import statistics
import subprocess
import sys
import time
import uuid
import zipfile
from dataclasses import asdict
from datetime import datetime, timezone

from owned_process import Exit, read_exit, run_windows

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "docs/agent-delegation-phase1/implementation-progress/issue-767"
TARGET = ROOT / "target" / "perf767"
HARNESS = Path(__file__).with_name("Retention760.java")
SUPERVISOR = Path(__file__).with_name("owned_process.py")
MAIN = "dev.mikoto2000.rei.delegationplan.Retention760"
OPTIONS = ["-Xms512m", "-Xmx512m", "-XX:+UseG1GC", "-XX:-UsePerfData"]
REPEATS = 3
WARMUP = 500
SYSTEMS = ("windows", "wsl2")
SETTINGS = {"samples": 2000, "cycles": 100, "overload": 6400, "threads": 4, "perThread": 1000}
SELF_CHECKS = dict(validFill=True, duplicateRejected=True, wrongCountRejected=True,
                   changedBytesDetected=True, threadFailureRecorded=True)

def integers(*values):
    return all(type(value) is int and value >= 0 for value in values)


def subset(observed, expected):
    return all(type(observed.get(k)) is type(v) and observed[k] == v for k, v in expected.items())


def valid_stats(value, minimum, expected, initial=None, warmup=None):
    samples = value["samples"]
    p50, p95, p99 = (value[key] for key in ("p50", "p95", "p99"))
    return (
        value["unit"] == "ns" and integers(samples, p50, p95, p99)
        and samples == expected and samples >= minimum and p50 <= p95 <= p99
        and (initial is None or subset(value, {"initial": initial, "verified": expected,
                                                "warmupSamples": warmup}))
    )


def valid_heap(points, sizes):
    if len(points) != len(sizes):
        return False
    base = points[0]["usedBytes"]
    return all(
        subset(point, dict(target=n, registrations=n, beforeGc=n, afterGc=n))
        and integers(point["usedBytes"]) and type(point["deltaBytes"]) is int
        and point["deltaBytes"] == point["usedBytes"] - base
        for n, point in zip(sizes, points)
    )


def valid_manifest(doc):
    lengths = []
    for key, value in doc["entries"].items():
        if not key or any(part in ("", ".", "..") for part in key.split("/")):
            return False
        if value["kind"] == "file":
            if not integers(value["bytes"]) or not re.fullmatch("[0-9a-f]{64}", value["sha256"]):
                return False
            lengths.append(value["bytes"])
        elif value["kind"] != "directory":
            return False
    return subset(doc, dict(files=len(lengths), bytes=sum(lengths)))


def valid_jvm(value):
    return re.fullmatch("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", value) is not None


def fresh_jvm(value):
    return valid_jvm(value["jvm"]) and subset(
        value, {"state": "NOT_RETAINED", "noCandidate": True, "retained": 0}
    )


def restarted(value, mode):
    return (
        subset(value, dict(oldRetained=64, termination=mode, newExit=0))
        and valid_jvm(value["oldJvm"]) and fresh_jvm(value["inNewJvm"])
        and value["oldJvm"] != value["inNewJvm"]["jvm"]
        and type(value["oldExit"]) is int and (value["oldExit"] == 0) == (mode == "NORMAL")
    )


def residue(value, forced):
    before_exit = value["beforeExit"]
    after_exit = value["beforeNewJvm"]
    before, child, after = after_exit, value["inNewJvm"]["disk"], value["afterNewJvm"]
    return (
        all(valid_manifest(item) for item in (before_exit, before, child, after))
        and set(before_exit["entries"]) == {"owned", "owned/synthetic.txt"}
        and before_exit["files"] == 1 and before_exit["bytes"] > 0
        and before == child == after
        and (after == before_exit if forced else after["entries"] == {})
    )


def expiry_valid(cases):
    if [case["deadline"] for case in cases] != [9, 10, 11]:
        return False
    for case in cases:
        deadline = case["deadline"]
        due = 10 if deadline <= 10 else 20
        expected = [
            dict(due=tick, actual=tick, before=1, remaining=int(tick < deadline),
                 pending=int(tick < deadline), scheduledRemoved=int(tick >= deadline),
                 foregroundRemoved=0)
            for tick in range(10, due + 1, 10)
        ]
        if case["maxPending"] != 1 or case["runs"] != expected or not 0 <= due - deadline <= 10:
            return False
    return True


def check(doc, settings=SETTINGS, warmup=WARMUP):
    """Each row records its own evidence and fails closed if it is absent or malformed."""
    rows = {}

    def criterion(name, path, expected, evaluate):
        evidence = "#/" + "/".join(path)
        value = doc
        try:
            for key in path:
                value = value[key]
        except (TypeError, KeyError):
            rows[name] = dict(status="NOT_RUN", expected=expected, observed=None,
                              evidence=evidence, reason="Required evidence is missing")
            return
        try:
            valid = evaluate(value)
        except (TypeError, KeyError, ValueError, IndexError, AttributeError):
            valid = False
        rows[name] = dict(status="PASS" if valid else "FAIL", expected=expected,
                          observed=value, evidence=evidence,
                          reason="Expected evidence present" if valid else "Criterion not met")

    def same(name, path, expected):
        criterion(name, path, expected, lambda value: subset(value, expected))

    same("run.parameters", ("parameters",), settings)
    same("harness.selfCheck", ("selfCheck",), SELF_CHECKS)
    same("capacity.limit", ("environment",), {"limit": 64})
    same("capacity.bounded", ("capacity",), dict(
        checkpoints=[0, 8, 63, 64], phases=["CANDIDATE", "PREPARING", "BOUND"],
        overflowRefused=True, reusedSlot=True, afterExpiry=0,
    ))
    same("capacity.borrow", ("capacity",), dict(
        unchangedAfterRelease=True, unchangedAfterExpiry=True, duplicateIssued=False,
        expiredCanIssue=False,
    ))
    criterion("capacity.cycles", ("capacity", "cycles"),
              f"Exactly {settings['cycles']} complete cycles, at least 100, with no residue",
              lambda cycles: len(cycles) == settings["cycles"] and len(cycles) >= 100
              and all(subset(cycle, dict(
                  accepted=64, rejected=65, max=64, remaining=0, pending=0)) for cycle in cycles))

    def overload_valid(value):
        offers = value["offers"]
        return integers(offers) and offers == settings["overload"] and offers >= 6400 and subset(value, dict(
            accepted=64, rejected=offers - 64, max=64, retained=64, after=0, pending=0,
            controlAccepted=offers, controlRetained=offers,
        ))

    criterion("capacity.overload", ("capacity", "overload"),
              f"Exactly {settings['overload']} offers, at least 6400, controls keep all",
              overload_valid)
    criterion("memory.product", ("memory", "product"),
              "Verified 0, 8 and 64 held across GC, zero after scheduled reap, bytes informational",
              lambda value: valid_heap(value["points"], [0, 8, 64])
              and subset(value["collected"], dict(target=0, registrations=0, beforeGc=0, afterGc=0))
              and integers(value["collected"]["usedBytes"])
              and type(value["collected"]["deltaBytes"]) is int
              and value["collected"]["deltaBytes"]
              == value["collected"]["usedBytes"] - value["points"][0]["usedBytes"])
    criterion("memory.control", ("memory", "control"),
              "Same fixture at 0, 8 and 64 across GC, 1000 trend, bytes informational",
              lambda value: valid_heap(value["points"], [0, 8, 64, 1000]))

    samples = settings["samples"]

    def pair(value, initial, release=False):
        product, control = value["product"], value["control"]
        return (valid_stats(product, 1000, samples, initial, warmup)
                and valid_stats(control, 1000, samples, initial, warmup)
                and (product["p95"] <= 10_000_000 if release
                     else product["p95"] - control["p95"] <= 1_000_000))

    for operation, near in (("admit", 63), ("state", 64), ("continue", 64)):
        for tier, initial in (("Normal", 8), ("NearLimit", near)):
            name = operation + tier
            criterion("timing." + name, ("timing", name),
                      f"Each side: {samples} verified samples (minimum 1000); product p95 <= control + 1 ms",
                      lambda value: pair(value, initial))
    criterion("timing.release", ("timing", "release"),
              f"Each side: {samples} verified samples (minimum 1000); product p95 <= 10 ms",
              lambda value: pair(value, 64, release=True))
    for held in (8, 64):
        name = f"reap{held}"
        criterion("timing." + name, ("timing", name),
                  f"Exactly {samples} samples (minimum 1000) of scheduled reap from {held} to zero, p95 <= 1 ms",
                  lambda value: valid_stats(value, 1000, samples, held, warmup)
                  and value["p95"] <= 1_000_000
                  and subset(value, {"remaining": 0, "scheduledRemovedPerSample": held,
                                     "foregroundRemovedPerSample": 0}))
        rows["timing." + name + ".control"] = dict(
            status="NOT_APPLICABLE", expected=None, observed=None, evidence=None,
            reason="Unbounded control has no reap operation")
    criterion("expiry.logical", ("expiry",),
              "Due ticks at 10 and 20s, before/equal/after cases, expiry to reap <= 10s",
              expiry_valid)

    cx = ("concurrency",)
    same("concurrency.completion", cx, dict(
        timedOut=False, reaperEnded=True, workersEnded=True,
        deadlock=False, errors=[], liveThreads=[],
    ))
    same("concurrency.bounded", cx, dict(
        maxRetained=64, maxPending=1, reusedSlot=True, remaining=0, pending=0,
    ))

    rounds = settings["perThread"]
    threads = settings["threads"]

    def completed_operations(value):
        return (
            integers(rounds, threads) and rounds >= 1000 and threads == 4
            and subset(value, dict(threads=threads, opsPerThread=rounds, collisionWinners=1,
                                   collisionLosers=threads - 1))
            and len(value["workers"]) == threads
            and all(
                subset(worker, dict(rounds=rounds, admit=rounds, state=rounds, release=rounds,
                                    accepted=rounds, refusedAtLimit=rounds))
                for worker in value["workers"]
            )
        )

    criterion("concurrency.operations", cx,
              f"{threads} workers complete the registered {rounds} rounds; one continuation claim winner",
              completed_operations)
    criterion("concurrency.expiryByPath", cx + ("expiryByPath",),
              "One distinct expiry per round, attributed to its removing path",
              lambda value: integers(value["scheduled"], value["foreground"])
              and value["scheduled"] + value["foreground"] == rounds)
    same("concurrency.contentionWitness", cx + ("contentionWitness",), dict(
        blockedOnReaper=dict(admit=True, state=True, release=True),
        completed=["admit", "release", "state"], expiry=dict(scheduled=1, foreground=0),
        foregroundControl=dict(scheduled=0, foreground=1), releaseVerified=True,
        errors=[], liveThreads=[],
    ))
    for key in ("admit", "atLimit", "state", "release", "reap"):
        expected = rounds if key == "reap" else threads * rounds
        criterion("concurrency." + key, cx + (key,),
                  f"Exactly {expected} samples and p95 <= 10 ms",
                  lambda value: valid_stats(value, 1000 if key == "reap" else 4000, expected)
                  and value["p95"] <= 10_000_000)

    def disk_match(value, compare):
        before, after = value["before"], value["after"]
        return valid_manifest(before) and valid_manifest(after) and compare(before, after)

    same("disk.scope", ("disk",), dict(
        workDir=".", javaTmpDir="tmp", jvmUserHome=".", evidenceAndFixturesOutside=True,
    ))
    for name, key in (("count", "files"), ("bytes", "bytes"), ("content", "entries")):
        criterion("disk." + name, ("disk",), f"Unchanged {key} in an isolated directory",
                  lambda value: disk_match(value, lambda before, after: before[key] == after[key]))
    criterion("disk.paths", ("disk",), "Unchanged path set",
              lambda value: disk_match(value, lambda before, after:
                                       before["entries"].keys() == after["entries"].keys()))
    criterion("disk.emptyStart", ("disk",), "Only the empty JVM temporary directory is present",
              lambda value: valid_manifest(value["before"])
              and value["before"]["entries"] == {"tmp": {"kind": "directory"}})

    criterion("restart.sameJvm", ("restart", "sameJvm"),
              "Old retains 64; fresh manager empty within same JVM identity",
              lambda value: value["oldRetained"] == 64 and fresh_jvm(value["new"])
              and value["oldJvm"] == value["new"]["jvm"])
    for scenario, mode in (("normalExit", "NORMAL"), ("forcedExit", "FORCED")):
        location = ("restart", scenario)
        criterion("restart." + scenario, location,
                  f"{mode} old exit at 64, distinct successful new JVM reports no retained candidate",
                  lambda value: restarted(value, mode))
        criterion("restart." + scenario + ".residue", location,
                  f"{mode} shutdown, exact directory manifest preserved by the new JVM",
                  lambda value: residue(value, mode == "FORCED"))

    time_failure = dict(
        afterFailedReap=1, retryPending=1, authorizedDuringFault=False,
        keptDuringFault=False, afterRecovery=0, pendingAfterRecovery=0,
    )
    for source in ("clock", "ticker"):
        same("failure." + source, ("failure", source), time_failure)
    same("failure.reservation", ("failure", "reservation"), dict(
        acceptedWithoutFirstTimer=False, remainingWithoutFirstTimer=0,
        remainingWithoutReschedule=1, pendingWithoutReschedule=0,
        acceptedDuringFailure=False, remainingAfterFailedOffer=1,
        existingUnchanged=True, failedOfferVisible=False,
        pendingAfterRestore=1, afterRecovery=0, pendingAfterRecovery=0,
    ))
    return rows


def matches_identity(observed, expected):
    return observed.get("status") == "COMPLETE" and subset(observed, expected)


def producer(metadata):
    return {key: metadata[key] for key in ("runId", "os", "repeat", "trialId")}


def matches_producer(actual, expected):
    return isinstance(actual, dict) and actual.keys() == expected.keys() and subset(actual, expected)


def verified_exit(system, processes):
    expected = {"job"} if system == "windows" else {"bridge", "guest"}
    return set(processes) == expected and all(read_exit(value).successful for value in processes.values())


def collect_trial(metadata, raw, launch, log_name):
    """The launcher reports exit before provisional output can become evidence."""
    report = dict(metadata, status="FAIL", log=log_name)
    if raw.exists():
        return dict(report, reason="PreexistingResult")
    try:
        host, processes = launch()
        report.update(host=host, processes=processes)
        if not verified_exit(metadata["os"], processes):
            return dict(report, reason="ProcessExitNotSuccessful")
        measurement = load(raw)
        if not matches_producer(measurement["producer"], producer(metadata)):
            return dict(report, reason="ResultIdentityMismatch")
        return dict(report, status="COMPLETE", measurements=measurement)
    except KeyboardInterrupt:
        return dict(report, reason="Interrupted")
    except (AttributeError, KeyError, OSError, TypeError, ValueError, RuntimeError,
            subprocess.SubprocessError) as error:
        return dict(report, reason=type(error).__name__)


def trial_interrupted(report):
    return (report.get("reason") == "Interrupted"
            or any(item.get("reason") == "INTERRUPTED"
                   for item in report.get("processes", {}).values()))


def object_digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()


def file_digest(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def tree_digest(root):
    return object_digest({
        path.relative_to(root).as_posix(): file_digest(path)
        for path in sorted(root.rglob("*")) if path.is_file()
    })


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True, timeout=15).strip()


def checkout_changed():
    # Prior run evidence lives under docs and is independent of the build inputs.
    directory = re.escape(OUT.relative_to(ROOT).as_posix())
    evidence = rf"\?\? {directory}/[0-9a-f]{{32}}/(?:run\.json|checks\.json|summary\.csv|(?:windows|wsl2)-[123]\.json)"
    return any(not re.fullmatch(evidence, line)
               for line in git("status", "--porcelain", "--untracked-files=all").splitlines())


def write_new(path, value):
    with path.open("x", encoding="utf-8", newline="\n") as handle:
        json.dump(value, handle, ensure_ascii=False, indent=2)
        handle.write("\n")


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def measurement_env():
    env = os.environ.copy()
    for name in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"):
        env.pop(name, None)
    return env


def java_bin():
    configured = os.environ.get("JAVA_HOME")
    if configured:
        folder = Path(configured) / "bin"
        if (folder / "javac.exe").is_file():
            return folder
    found = shutil.which("javac.exe")
    if found:
        return Path(found).resolve().parent
    raise RuntimeError("Windows JDK 25 javac was not found")


def argfile(path, args):
    def quote(value):
        return '"' + str(value).replace("\\", "\\\\").replace('"', '\\"') + '"'

    path.write_text("\n".join(map(quote, args)) + "\n", encoding="utf-8", newline="\n")


def windows_classpath(stage, dependencies):
    paths = [stage / "classes", *(stage / "lib" / name for name in dependencies)]
    return os.pathsep.join(path.as_posix() for path in paths)


def build(work, sha, tree):
    """Use an isolated Maven output directory and fingerprint the actual JVM inputs."""
    build_dir = work / "maven"
    classpath = work / "dependencies.txt"
    command = [str(ROOT / "mvnw.cmd"), "-o", "-B"]
    if settings_file := os.environ.get("REI760_MAVEN_SETTINGS"):
        command.extend(["-s", str(Path(settings_file).resolve())])
    if repo := os.environ.get("REI760_MAVEN_REPOSITORY"):
        command.append(f"-Dmaven.repo.local={Path(repo).resolve()}")
    command.extend([f"-Drei.build.directory={build_dir}", f"-Dmdep.outputFile={classpath}", "-DexcludeTypes=pom",
                    "compile", "dependency:build-classpath"])
    env = measurement_env()
    env.pop("MAVEN_ARGS", None)
    with (work / "build.log").open("xb") as log:
        result = run_windows([sys.executable, "-B", SUPERVISOR, "command", *command],
                             ROOT, env, log, 900)
    write_new(work / "maven-exit.json", asdict(result))
    if not result.successful:
        raise RuntimeError(f"Build failed: {result}")
    stage = work / "bundle"
    libs = stage / "lib"
    libs.mkdir(parents=True)
    classes = stage / "classes"
    shutil.copytree(build_dir / "classes", classes)
    dependencies = {}
    for index, name in enumerate(classpath.read_text(encoding="utf-8-sig").strip().split(os.pathsep)):
        path = Path(name)
        if not path.is_file() or path.suffix.lower() != ".jar":
            raise RuntimeError("Measurement classpath contains a missing or non-JAR dependency")
        staged = libs / f"{index:04}.jar"
        shutil.copyfile(path, staged)
        dependencies[staged.name] = {"name": path.name, "sha256": file_digest(staged)}
    compiler = work / "javac.args"
    argfile(compiler, [
        "-proc:none", "-encoding", "UTF-8", "-cp", windows_classpath(stage, dependencies),
        "-d", classes, HARNESS,
    ])
    with (work / "build.log").open("ab") as log:
        result = run_windows([java_bin() / "javac.exe", f"@{compiler}"],
                             ROOT, measurement_env(), log, 90)
    write_new(work / "javac-exit.json", asdict(result))
    if not result.successful:
        raise RuntimeError(f"Harness compilation failed: {result}")
    if checkout_changed() or git("rev-parse", "HEAD") != sha:
        raise RuntimeError("Source checkout changed during build")
    archive = work / "bundle.zip"
    with zipfile.ZipFile(archive, "x", zipfile.ZIP_STORED) as writer:
        for path in sorted(stage.rglob("*")):
            if path.is_file():
                writer.write(path, path.relative_to(stage))
    evidence = dict(sha=sha, tree=tree, harness=file_digest(HARNESS),
                    runner=file_digest(Path(__file__)), supervisor=file_digest(SUPERVISOR),
                    classes=tree_digest(classes),
                    deps=dependencies, archive=file_digest(archive))
    return stage, archive, evidence


def wsl_path(path):
    path = Path(path).resolve()
    if len(path.drive) == 2 and path.drive[1] == ":":
        return f"/mnt/{path.drive[0].lower()}/{Path(*path.parts[1:]).as_posix()}"
    raise RuntimeError("WSL2 measurement requires a Windows drive path")


def windows_filesystem(path):
    import ctypes

    fs = ctypes.create_unicode_buffer(32)
    ok = ctypes.windll.kernel32.GetVolumeInformationW(
        str(Path(path).anchor), None, 0, None, None, None, fs, len(fs)
    )
    if not ok:
        raise RuntimeError("Windows work volume could not be identified")
    return fs.value


def launch_windows_java(args, disk, classpath, arguments, log):
    temporary = disk / "tmp"
    disk.mkdir()
    temporary.mkdir()
    env = measurement_env()
    env.update(TMP=str(temporary), TEMP=str(temporary), TMPDIR=str(temporary), HOME=str(disk))
    argfile(args, [*OPTIONS, f"-Djava.io.tmpdir={temporary}", f"-Duser.home={disk}",
                  "-cp", classpath, MAIN, *arguments])
    with log.open("xb") as handle:
        return run_windows([java_bin() / "java.exe", f"@{args}"], disk, env, handle, 300)


def execute_windows(work, classpath, result, trial, arguments, log):
    disk = work / f"windows-disk-{trial}"
    outcome = launch_windows_java(work / f"windows-{trial}.args", disk, classpath,
                                  [result, disk, *arguments], log)
    return ({"filesystem": windows_filesystem(work), "hostRelease": platform.release()},
            {"job": asdict(outcome)})


def guest_exit(receipt, expected, seconds):
    deadline = time.monotonic() + seconds
    while True:
        try:
            report = load(receipt)
            if matches_producer(report["producer"], expected):
                return read_exit(report["exit"])
        except (AttributeError, KeyError, OSError, TypeError, ValueError):
            pass
        if time.monotonic() >= deadline:
            return Exit("SUPERVISOR_ERROR", None, False)
        time.sleep(0.05)


def execute_wsl(work, archive, result, trial, arguments, log, distro, expected):
    script = work / f"wsl2-{trial}.sh"
    request = work / f"wsl2-{trial}-request.json"
    cancel = work / f"wsl2-{trial}-cancel.json"
    exited = work / f"wsl2-{trial}-exit.json"
    if any(path.exists() for path in (cancel, exited)):
        raise ValueError("Preexisting WSL process evidence")
    write_new(request, dict(producer=expected, cancel=wsl_path(cancel),
                            receipt=wsl_path(exited), script=wsl_path(script), seconds=300))
    quoted = " ".join(shlex.quote(str(argument)) for argument in arguments)
    out = shlex.quote(wsl_path(result))
    archive_arg = shlex.quote(wsl_path(archive))
    fs_note = work / f"wsl2-{trial}-fs"
    fs_arg = shlex.quote(wsl_path(fs_note))
    script.write_text(f"""set -euo pipefail
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS JDK_JAVA_OPTIONS CLASSPATH
work=$PWD
python3 -m zipfile -e {archive_arg} .
mkdir -p "$work/measure/tmp"
findmnt -n -o FSTYPE -T "$work/measure" > {fs_arg}
cd "$work/measure"
export TMPDIR="$PWD/tmp" TMP="$PWD/tmp" TEMP="$PWD/tmp" HOME="$PWD"
java {' '.join(OPTIONS)} "-Djava.io.tmpdir=$TMPDIR" "-Duser.home=$HOME" \\
  -cp "$work/classes:$work/lib/*" {MAIN} "$work/result.json" "$PWD" {quoted}
set -o noclobber
cat "$work/result.json" > {out}
""", encoding="utf-8", newline="\n")
    bridge = shutil.which("wsl.exe")
    if bridge is None:
        raise RuntimeError("WSL bridge not found")

    def request_cancel():
        try:
            write_new(cancel, expected)
        except FileExistsError:
            pass  # Idempotent request for this same repetition.
        return guest_exit(exited, expected, 15)

    with log.open("xb") as handle:
        client = run_windows(
            [bridge, "-d", distro, "--exec", "/usr/bin/python3", "-B",
             wsl_path(SUPERVISOR), "guest", wsl_path(request)],
            work, measurement_env(), handle, 420, on_abort=request_cancel)
    guest = guest_exit(exited, expected, 0)
    if not guest.verified and not cancel.exists():
        # A bridge can exit without reaching the guest, or disappear before it exits.
        guest = request_cancel()
    return ({"filesystem": fs_note.read_text(encoding="utf-8").strip() if fs_note.is_file() else None,
             "distro": distro}, {"bridge": asdict(client), "guest": asdict(guest)})


def settings():
    env_keys = {"samples": "SAMPLES", "cycles": "CYCLES", "overload": "OVERLOAD",
                "threads": "THREADS", "perThread": "PER_THREAD"}
    return {key: int(os.environ.get("REI760_" + env_keys[key], default))
            for key, default in SETTINGS.items()}


def identity(run, system, trial):
    return {key: run[key] for key in ("runId", "sha", "tree", "conditions", "build")} | {
        "os": system, "repeat": trial, "trialId": run["trialIds"][f"{system}-{trial}"],
    }


def checkout_identity():
    if os.name != "nt":
        raise RuntimeError("Run collection from the Windows worktree")
    if checkout_changed():
        raise RuntimeError("Commit the measurement inputs before collecting evidence")
    return git("rev-parse", "HEAD"), git("rev-parse", "HEAD^{tree}")


def prepare(run_id):
    """Compile the measurement inputs and verify a single owned JVM self-check."""
    sha, tree = checkout_identity()
    work = TARGET / run_id
    work.mkdir(parents=True, exist_ok=False)
    stage, _, build_evidence = build(work, sha, tree)
    log = work / "self-check.log"
    outcome = launch_windows_java(work / "self-check.args", work / "self-check-disk",
                                  windows_classpath(stage, build_evidence["deps"]),
                                  ["--self-check", work / "self-check-fixture"], log)
    try:
        checks = load(log) if outcome.successful else {}
    except (OSError, ValueError):
        checks = {}
    passed = outcome.successful and isinstance(checks, dict) and subset(checks, SELF_CHECKS)
    write_new(work / "prepare.json", {"runId": run_id, "sha": sha, "tree": tree,
              "buildEvidence": build_evidence, "process": asdict(outcome),
              "selfCheck": checks, "logSha256": file_digest(log), "passed": passed})
    return work, passed


def run_measurements(systems, run_id):
    sha, tree = checkout_identity()
    out = OUT / run_id
    out.mkdir(parents=True, exist_ok=False)
    work = TARGET / run_id
    work.mkdir(parents=True, exist_ok=False)
    stage, archive, build_evidence = build(work, sha, tree)
    choices = settings()
    distro = os.environ.get("REI760_WSL_DISTRO", "Ubuntu-24.04")
    conditions = {
        "scenarios": choices, "repeatCount": REPEATS, "vmOptions": OPTIONS,
        "distro": distro, "warmup": WARMUP, "hostCpu": os.environ.get("PROCESSOR_IDENTIFIER"),
    }
    run = dict(runId=run_id, sha=sha, tree=tree, conditions=object_digest(conditions),
               build=object_digest(build_evidence), buildEvidence=build_evidence,
               configuration=conditions, created=datetime.now(timezone.utc).isoformat(),
               trialIds={f"{system}-{repeat}": uuid.uuid4().hex
                         for system in SYSTEMS for repeat in range(1, REPEATS + 1)})
    write_new(out / "run.json", run)
    succeeded = True
    for system in systems:
        for trial in range(1, REPEATS + 1):
            label = f"{system}-{trial}"
            raw = work / f"{label}-raw.json"
            log = work / f"{label}.log"
            metadata = identity(run, system, trial)
            expected = producer(metadata)
            arguments = [*choices.values(), str(trial % 2 == 0).lower(), *expected.values()]

            def launch():
                if system == "windows":
                    classpath = windows_classpath(stage, build_evidence["deps"])
                    return execute_windows(work, classpath, raw, trial, arguments, log)
                return execute_wsl(work, archive, raw, trial, arguments, log, distro, expected)

            report = collect_trial(metadata, raw, launch, log.name)
            write_new(out / f"{label}.json", report)
            succeeded &= report["status"] == "COMPLETE"
            processes = report.get("processes", {})
            if trial_interrupted(report) or not processes or any(
                    not item["verified"] for item in processes.values()):
                return out, False
    return out, succeeded


def environment_valid(report, system, trial):
    data = report["measurements"]
    env = data["environment"]
    kernel = env["osVersion"].lower()
    return (
        (env["osName"].startswith("Windows") if system == "windows"
         else env["osName"] == "Linux" and ("wsl2" in kernel or "microsoft-standard" in kernel))
        and env["osArch"] in ("amd64", "x86_64") and env["javaFeature"] == 25
        and env["maxHeap"] == 512 * 1024 * 1024 and env["vmOptions"] == OPTIONS
        and env["javaVersion"] and env["javaVendor"]
        and valid_jvm(env["jvm"]) and env["jvm"] == data["restart"]["sameJvm"]["oldJvm"]
        and integers(env["processors"], data["durationNs"])
        and env["processors"] > 0 and data["durationNs"] > 0
        and report["host"]["filesystem"]
        and data["memory"]["payload"]
        and data["memory"]["order"] == ("PRODUCT_FIRST" if trial % 2 else "CONTROL_FIRST")
    )


def measurement_rows(system, repeat, data):
    for name, item in data.get("timing", {}).items():
        series = item if "product" in item else {"product": item}
        for variant, measurements in series.items():
            for key in ("samples", "p50", "p95", "p99"):
                if key in measurements:
                    yield system, repeat, f"timing.{name}.{variant}.{key}", measurements[key]
        if "control" in series:
            left, right = (series[key].get("p95") for key in ("product", "control"))
            if integers(left, right):
                yield system, repeat, f"timing.{name}.p95Difference", left - right
    for name in ("admit", "atLimit", "state", "release", "reap"):
        for key, val in data.get("concurrency", {}).get(name, {}).items():
            if key in ("samples", "p50", "p95", "p99"):
                yield system, repeat, f"concurrency.{name}.{key}", val
    for variant, value in data.get("memory", {}).items():
        if not isinstance(value, dict):
            continue
        for point in value.get("points", []):
            for key in ("beforeGc", "afterGc", "usedBytes", "deltaBytes"):
                yield system, repeat, f"memory.{variant}.{point['target']}.{key}", point[key]
        if "collected" in value:
            yield system, repeat, "memory.product.collected.deltaBytes", value["collected"]["deltaBytes"]


def summarize(out):
    run = load(out / "run.json")
    configuration = run["configuration"]
    registered_files = {f"{system}-{repeat}.json"
                        for system in SYSTEMS for repeat in range(1, REPEATS + 1)}
    repeat_files = {path.name for path in out.iterdir()
                    if re.fullmatch(r"(?:windows|wsl2)-[0-9]+\.json", path.name)}
    ids = run.get("trialIds", {})
    valid_run = (
        run["runId"] == out.name
        and subset(configuration, dict(vmOptions=OPTIONS, repeatCount=REPEATS, warmup=WARMUP))
        and set(configuration["scenarios"]) == set(SETTINGS)
        and subset(configuration["scenarios"], SETTINGS)
        and repeat_files == registered_files
        and {f"{label}.json" for label in ids} == registered_files
        and all(isinstance(value, str) and re.fullmatch("[a-f0-9]{32}", value)
                for value in ids.values())
        and len(set(ids.values())) == len(registered_files)
        and run["conditions"] == object_digest(configuration)
        and run["build"] == object_digest(run["buildEvidence"])
        and subset(run["buildEvidence"], {key: run[key] for key in ("sha", "tree")})
        and all(re.fullmatch("[a-f0-9]{40}", run[key]) for key in ("sha", "tree"))
    )
    summary = {key: run[key] for key in ("runId", "sha", "tree", "conditions", "build")}
    summary["results"] = {}
    summary["scope"] = "Synthetic performance and retention only"
    summary["productRegression"] = "NOT_RUN"
    summary["registeredRepetitions"] = sorted(registered_files)
    summary["unexpectedRepetitions"] = sorted(repeat_files - registered_files)
    rows = []
    check_rows = []
    vms = set()
    for system in SYSTEMS:
        builds = set()
        for trial in range(1, REPEATS + 1):
            label = f"{system}-{trial}"
            path = out / f"{label}.json"
            result = summary["results"][label] = {"evidence": path.name, "status": "NOT_RUN"}
            if not path.exists():
                result["reason"] = "Required independent repetition is missing"
                continue
            try:
                doc = load(path)
                expected = identity(run, system, trial)
                if not matches_identity(doc, expected) or not verified_exit(system, doc["processes"]):
                    result.update(status="FAIL", reason="Run identity or process completion differs")
                    continue
                data = doc["measurements"]
                if not matches_producer(data["producer"], producer(expected)):
                    result.update(status="FAIL", reason="Measurement producer identity differs")
                    continue
                env_ok = bool(environment_valid(doc, system, trial))
                if env_ok:
                    builds.add((data["environment"]["javaVersion"], data["environment"]["javaVendor"]))
                    vms.add(data["environment"]["jvm"])
                checks = check(data, configuration["scenarios"], configuration["warmup"])
                result.update(
                    status="PASS" if env_ok and all(
                        row["status"] in ("PASS", "NOT_APPLICABLE") for row in checks.values()
                    ) else "FAIL",
                    environment=data["environment"], host=doc["host"], checks=checks,
                )
                if not env_ok:
                    result["reason"] = "Required JVM or host conditions differ"
                rows.extend(measurement_rows(system, trial, data))
                check_rows.extend((system, trial, name, row["status"])
                                  for name, row in checks.items())
            except (AttributeError, KeyError, ValueError, TypeError, OSError) as error:
                result.update(status="FAIL", reason=f"Unreadable evidence ({type(error).__name__})")
        if len(builds) != 1:
            valid_run = False
    valid_run = valid_run and len(vms) == REPEATS * len(SYSTEMS)
    summary["pass"] = valid_run and all(
        result["status"] == "PASS" for result in summary["results"].values()
    )
    summary["runConditions"] = "PASS" if valid_run else "FAIL"
    groups = {}
    for system, _, metric, value in rows:
        if type(value) is int:
            groups.setdefault((system, metric), []).append(value)
    with (out / "summary.csv").open("w", encoding="utf-8", newline="") as handle:
        writer = csv.writer(handle)
        writer.writerow(["runId", "sha", "conditions", "os", "repeat", "metric", "value"])
        prefix = [run["runId"], run["sha"], run["conditions"]]
        for row in rows + check_rows:
            writer.writerow([*prefix, *row])
        for (system, metric), values in sorted(groups.items()):
            if len(values) == REPEATS:
                writer.writerow([*prefix, system, "median", metric, statistics.median(values)])
                writer.writerow([*prefix, system, "maximum", metric, max(values)])
    (out / "checks.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n",
                                     encoding="utf-8")
    return summary["pass"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("targets", choices=(*SYSTEMS, "summary", "prepare"), nargs="*")
    parser.add_argument("--run-id", help="Set the new run ID or select an existing run for summary-only use")
    args = parser.parse_args()
    targets = args.targets or [*SYSTEMS, "summary"]
    systems = [system for system in SYSTEMS if system in targets]
    run_id = args.run_id or uuid.uuid4().hex
    if not re.fullmatch("[a-f0-9]{32}", run_id):
        parser.error("run ID must be 32 lowercase hex digits")
    if "prepare" in targets:
        if targets != ["prepare"]:
            parser.error("prepare must be used by itself")
        work, passed = prepare(run_id)
        print(f"Preparation evidence {work}")
        if not passed:
            raise SystemExit("Measurement JVM self-check failed")
        return
    if not systems and not args.run_id:
        parser.error("summary-only use requires --run-id")
    out, collected = run_measurements(systems, run_id) if systems else (OUT / run_id, True)
    print(f"Evidence run {run_id}")
    if "summary" in targets and not summarize(out):
        raise SystemExit("Measurement criteria failed or evidence is incomplete")
    if not collected:
        raise SystemExit("A requested repetition failed or could not be confirmed")


if __name__ == "__main__":
    main()
