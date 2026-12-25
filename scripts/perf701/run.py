"""Create and run isolated #701 Scheduler samples. The default action prints the plan."""

import argparse
import contextlib
import csv
import ctypes
import hashlib
import itertools
import json
import os
import platform
from pathlib import Path
import random
import re
import shutil
import subprocess
import time


SCRIPT = Path(__file__).resolve().parent
REPO = SCRIPT.parents[1]
PACKAGE = "dev.mikoto2000.rei.subagent.delegation"
LOCAL = f"{PACKAGE}.DelegationShellIntegrationTest"
PLAN = f"{PACKAGE}.PlanShellExecutionTest"
MEASUREMENT = f"{PACKAGE}.SchedulerMeasurement"
BOOK = "dev.mikoto2000.rei.storage.GrantBookTest"
LOCAL_CASE = f"{LOCAL}#scheduledLocalUsesTheOriginalReceipt(java.lang.String)"
PLAN_CASE = f"{PLAN}#scheduledPlanPinsApprovedContentAndGrant(java.lang.String)"
CONTRACTS = {
    "stop-before": f"{LOCAL_CASE}|11|early",
    "stop-after": f"{PLAN_CASE}|4|stop",
    "revoked-grant": f"{PLAN_CASE}|6|revoke",
    "expired-owner": f"{LOCAL_CASE}|17|expired",
    "cSnapshot": f"{MEASUREMENT}#schedulerSnapshot",
    "sSnapshot": f"{MEASUREMENT}#schedulerSnapshot",
    "missing-witness": f"{LOCAL_CASE}|35|priorSeal",
    "disconnect": f"{PLAN_CASE}|3|disconnect",
    "replay": f"{PLAN_CASE}|5|lifetime",
    "late-accounting": f"{BOOK}#dagAndConcurrentCallersCannotSplitTheLastSharedSlot(java.lang.String)|9|timer-late",
}
ROUTES = ("local", "http", "ordinary-local", "ordinary-http")
WIDTHS = (1, 10, 50, 100)
GIB = 1024 ** 3
MIB = 1024 ** 2
ENV = {
    key: value for key, value in os.environ.items()
    if key not in {"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH"}
}


def case(route, scenario="repeat", length=1, total=1, width=1, delay=0, detail=False,
         history="none", history_rows=0):
    return dict(route=route, scenario=scenario, length=length, total=total, width=width,
                delay_ms=delay, detail=detail, history=history, history_rows=history_rows)


def probes():
    return [
        case("local"),
        case("local", detail=True),
        case("local", length=10),
        case("ordinary-local"),
        case("http"),
        case("http", delay=30),
        case("ordinary-http", delay=30),
        case("local", "wave-same", total=10, width=1),
        case("local", "wave-separate", total=10, width=10),
        case("ordinary-local", "claim-separate", total=10, width=2),
        case("local", "empty", total=10),
        case("local", "busy"),
        case("local", "wave-same", total=2, width=2),
        case("local", "wave-separate", total=2, width=2),
        case("http", history="grant", history_rows=1),
        case("http", history="operations-target", history_rows=1),
        case("http", history="operations-other", history_rows=1),
    ]


def matrix(profile):
    if profile == "probe":
        return probes()
    if profile == "regression":
        return [case("regression")]
    if profile == "contract":
        return [case("contract", scenario=contract) for contract in CONTRACTS]
    result = []
    for route, detail in itertools.product(ROUTES, (False, True)):
        result.extend(case(route, length=n, detail=detail) for n in WIDTHS)
    for route in ROUTES:
        result.append(case(route, scenario="checkpoints"))
        result.append(case(route, length=1, delay=30))
        for n in WIDTHS:
            result += [case(route, scenario="empty", total=n, detail=True),
                       case(route, scenario="size", total=n, detail=True)]
        for n, kind in itertools.product(WIDTHS, ("wave-same", "wave-separate")):
            result.append(case(route, scenario=kind, total=100, width=n))
    result += [case(route, scenario="cron") for route in ("local", "http")]
    result += [case(route, scenario="fixed-delay") for route in ("local", "http")]
    result.append(case("local", scenario="busy"))
    for width, kind in itertools.product((1, 2, 8), ("claim-same", "claim-separate")):
        result.append(case("ordinary-local", scenario=kind, total=10, width=width, detail=True))
    for n in (1_000, 10_000):
        for history, rows in (("grant", n), ("grant", 5 * n), ("operations-target", n),
                              ("operations-other", n)):
            result.append(case("http", detail=True, history=history, history_rows=rows))
    return result


def plan(args):
    cells = matrix(args.profile)
    if args.cell is not None:
        if not 1 <= args.cell <= len(cells):
            raise SystemExit(f"Cell number must be 1 through {len(cells)}")
        cells = cells[args.cell - 1:args.cell]
    full = args.profile == "matrix"
    warmups = args.warmups if args.warmups is not None else (3 if full else 0)
    trials = args.trials if args.trials is not None else (20 if full else 1)
    if not 0 <= warmups <= 100 or not 1 <= trials <= 100:
        raise SystemExit("Invalid series count")
    if args.profile in {"probe", "contract"} and (len(cells) != 1 or warmups or trials != 1) and args.execute:
        raise SystemExit("Select exactly one probe cell for each isolated pilot invocation")
    if full and len(cells) != 1 and args.execute:
        raise SystemExit("Select one matrix cell for this host reservation")
    rounds = []
    rng = random.Random(args.seed)
    for i in range(warmups + trials):
        order = list(cells)
        rng.shuffle(order)
        rounds.extend(dict(cell=cell, warmup=i < warmups, round=i + 1) for cell in order)
    return rounds


def git(*args):
    return subprocess.check_output(["git", "-C", str(REPO), *args], text=True).strip()


def one_classpath(path):
    entries = path.read_text(encoding="utf-8-sig").strip().split(os.pathsep)
    paths = [Path(e).resolve(strict=True) for e in entries if e.strip()]
    paths = [p for p in paths if p.suffix.lower() != ".pom"]
    if not paths or any(not p.is_file() or p.suffix.lower() != ".jar" for p in paths):
        raise SystemExit("Use the Maven test dependency classpath file")
    engine = matching(paths, "junit-platform-engine-")
    version = engine.parent.name
    if not any(jar.name.startswith("junit-platform-launcher-") for jar in paths):
        launcher = engine.parents[2] / "junit-platform-launcher" / version
        paths.append((launcher / f"junit-platform-launcher-{version}.jar").resolve(strict=True))
    return paths


def matching(jars, prefix):
    found = [p for p in jars if p.name.startswith(prefix)]
    if len(found) != 1:
        raise SystemExit(f"Expected one classpath dependency matching {prefix}")
    return found[0]


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def file_store(path):
    if os.name == "nt":
        mount = path.anchor
        kernel = ctypes.windll.kernel32
        system = ctypes.create_unicode_buffer(32)
        if not kernel.GetVolumeInformationW(mount, None, 0, None, None, None, system, len(system)):
            raise OSError("Cannot inspect the result drive")
        if kernel.GetDriveTypeW(mount) != 3 or system.value.upper() != "NTFS":
            raise SystemExit("Windows Scheduler witnesses require a fixed NTFS drive")
        return system.value
    if "microsoft" not in platform.release().lower():
        raise SystemExit("Run the Linux comparison in WSL2")
    value = subprocess.check_output(["findmnt", "-n", "-o", "FSTYPE", "-T", str(path)],
                                    text=True).strip()
    if value != "ext4":
        raise SystemExit("Use the native WSL2 ext4 filesystem for the result directory")
    return value


@contextlib.contextmanager
def reservation(path):
    descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as file:
            file.write(f"{os.getpid()}\n")
        yield
    finally:
        path.unlink()


def inventory(path):
    total = 0
    for item in path.rglob("*"):
        try:
            if item.is_file():
                total += item.stat().st_size
        except FileNotFoundError:
            # SQLite and the JVM may remove a temporary file between discovery and stat.
            continue
    return total


def checkpointed_rows(folder):
    path = folder / "samples.csv"
    if not path.is_file():
        return 0
    with path.open(encoding="utf-8", newline="") as stream:
        return sum(len(row) == 9 and row[6] == "COMPLETED" and bool(row[8])
                   for row in csv.reader(stream))



def selector(cell):
    route = cell["route"]
    if route == "contract":
        return [CONTRACTS[cell["scenario"]]]
    if route == "regression":
        return [
            f"{LOCAL}#scheduledLocalUsesTheOriginalReceipt(java.lang.String)",
            f"{PLAN}#scheduledPlanPinsApprovedContentAndGrant(java.lang.String)",
            f"{PLAN}#goalAndTimerShareTheLastSlot",
        ]
    entry = "planScheduler" if route.endswith("http") else "localScheduler"
    return [f"{MEASUREMENT}#{entry}"]


def java_argument(value):
    # The Java argument file treats # as a comment and backslashes as escape characters.
    return '"' + str(value).replace("\\", "\\\\").replace('"', '\\"') + '"'


def class_digests():
    products = {}
    for name in ("classes", "test-classes"):
        root = REPO / "target" / name
        if not root.is_dir():
            raise SystemExit("Build test classes from the selected clean checkout first")
        digest = hashlib.sha256()
        count = 0
        for file in sorted(root.rglob("*.class")):
            count += 1
            digest.update(file.relative_to(root).as_posix().encode("utf-8"))
            digest.update(bytes.fromhex(sha256(file)))
        if not count:
            raise SystemExit(f"No classes in {root}")
        products[name] = dict(count=count, sha256=digest.hexdigest())
    return products


def run_sample(args, sample, folder, jars, java, classes):
    folder.mkdir()
    (folder / "home").mkdir()
    (folder / "tmp").mkdir()
    cell = sample["cell"]
    if any(not p.is_dir() for p in classes):
        raise SystemExit("Build test classes from the selected clean checkout before running")
    classpath = os.pathsep.join(str(p) for p in [*classes, *jars])
    flags = [
        "--enable-native-access=ALL-UNNAMED", "-Xshare:off", "-Xmx768m",
        "-javaagent:" + str(matching(jars, "mockito-core-")),
        "-javaagent:" + str(matching(jars, "byte-buddy-agent-")),
        "-Dfile.encoding=UTF-8", "-Duser.home=" + str(folder / "home"),
        "-Djava.io.tmpdir=" + str(folder / "tmp"), "-Djava.net.useSystemProxies=false",
        "-Drei.perf701.output=" + str(folder), "-Drei.perf701.route=" + cell["route"],
        "-Drei.perf701.case=" + cell["scenario"], "-Drei.perf701.length=" + str(cell["length"]),
        "-Drei.perf701.total=" + str(cell["total"]), "-Drei.perf701.width=" + str(cell["width"]),
        "-Drei.perf701.delay=" + str(cell["delay_ms"]),
        "-Drei.perf701.detail=" + str(cell["detail"]).lower(),
        "-Drei.perf701.history=" + cell["history"],
        "-Drei.perf701.historyRows=" + str(cell["history_rows"]),
        "-Drei.perf701.contract=" + (cell["scenario"] if cell["route"] == "contract" else ""),
        "-cp", classpath,
        SCRIPT / "Launch701.java", *selector(cell),
    ]
    command = folder / "java.args"
    command.write_text("\n".join(map(java_argument, flags)), encoding="utf-8")
    observations = []
    started = time.monotonic()
    stop = None
    with (folder / "stdout.txt").open("wb") as out, (folder / "stderr.txt").open("wb") as err:
        proc = subprocess.Popen([java, "@" + str(command)], cwd=folder, env=ENV,
                                stdin=subprocess.DEVNULL, stdout=out, stderr=err)
        try:
            while True:
                elapsed = time.monotonic() - started
                size = inventory(folder)
                free = shutil.disk_usage(folder).free
                observations.append([round(elapsed, 3), size, free])
                if size >= args.max_mib * MIB or free < args.keep_free_gib * GIB:
                    stop = "capacity"
                elif elapsed >= args.timeout:
                    stop = "timeout"
                if stop or proc.poll() is not None:
                    break
                time.sleep(1)
        finally:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
    sample.update(returncode=proc.returncode, stopped=stop, observations=observations,
                  checkpointed_completed_rows=checkpointed_rows(folder))
    (folder / "result.json").write_text(json.dumps(sample, indent=2), encoding="utf-8")
    return proc.returncode == 0 and stop is None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", choices=("probe", "matrix", "contract", "regression"), default="probe")
    parser.add_argument("--cell", type=int, help="1-based cell within the profile")
    parser.add_argument("--seed", type=int, default=701)
    parser.add_argument("--warmups", type=int)
    parser.add_argument("--trials", type=int)
    parser.add_argument("--execute", action="store_true")
    parser.add_argument("--stamp-build", action="store_true")
    parser.add_argument("--host-lock", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--classpath", type=Path)
    parser.add_argument("--timeout", type=int)
    parser.add_argument("--max-mib", type=int, default=96)
    parser.add_argument("--keep-free-gib", type=int, default=20)
    args = parser.parse_args()
    samples = plan(args)
    lightweight = args.profile in {"probe", "contract"}
    if args.timeout is None:
        args.timeout = 60 if lightweight else 120
    if not (args.execute or args.stamp_build):
        print(json.dumps(samples, indent=2))
        return
    if args.stamp_build:
        if args.execute:
            parser.error("Stamp the build separately from executing samples")
        if git("status", "--porcelain", "--untracked-files=normal"):
            raise SystemExit("Stamp a clean build from a committed checkout")
        metadata = dict(commit=git("rev-parse", "HEAD"), classes=class_digests())
        (REPO / "target/perf701-build.json").write_text(json.dumps(metadata, indent=2),
                                                      encoding="utf-8")
        return
    if not (args.out and args.classpath and args.host_lock):
        parser.error("--execute requires --out, --classpath and a coordinator-selected --host-lock")
    if min(args.timeout, args.max_mib, args.keep_free_gib) < 1:
        parser.error("The time, capacity and free-space bounds must be positive")
    if lightweight and (args.timeout > 60 or args.max_mib > 96):
        parser.error("Use matrix profile for larger resource reservations")
    if git("status", "--porcelain", "--untracked-files=normal"):
        raise SystemExit("Commit the source used to build this run")
    commit = git("rev-parse", "HEAD")
    tree = git("rev-parse", "HEAD^{tree}")
    classes = class_digests()
    build = json.loads((REPO / "target/perf701-build.json").read_text(encoding="utf-8"))
    if build != dict(commit=commit, classes=classes):
        raise SystemExit("Build stamp does not match the classes and current commit")
    jars = one_classpath(args.classpath)
    java = shutil.which("java")
    if java is None:
        raise SystemExit("JDK 25 is required on PATH")
    path = args.out.absolute()
    parent = path.parent.resolve(strict=True)
    if parent != path.parent or path.exists() or path.is_symlink():
        raise SystemExit("Use a fresh path under a canonical isolated artifact directory")
    fs = file_store(parent)
    initial_free = shutil.disk_usage(parent).free
    if initial_free < args.keep_free_gib * GIB + args.max_mib * MIB * len(samples):
        raise SystemExit("Free space does not cover the retained samples and reserve")
    jdk = subprocess.run([java, "-version"], capture_output=True, text=True, check=True,
                         env=ENV).stderr.strip()
    if not re.search(r'version "25[.\"]', jdk):
        raise SystemExit("Use JDK 25")
    manifest = dict(
        commit=commit, tree=tree, product_base="d7157ae1be8055db3fa6b36be171927a70c98dfa", seed=args.seed,
        platform=platform.platform(), arch=platform.machine(), cpu=platform.processor(),
        cpu_affinity=getattr(os, "process_cpu_count", os.cpu_count)(), visible_cpus=os.cpu_count(), filesystem=fs,
        free_bytes=initial_free, jdk=jdk, clock="System.nanoTime", samples=samples,
        classes=classes, classpath_sha256={p.name: sha256(p) for p in jars},
        maximum_sample_mib=args.max_mib, timeout_seconds=args.timeout,
        observation_interval_seconds=1, profile=args.profile,
    )
    with reservation(args.host_lock.absolute()):
        path.mkdir()
        (path / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
        classpath_roots = [REPO / "target/test-classes", REPO / "target/classes"]
        for ordinal, sample in enumerate(samples, 1):
            if not run_sample(args, sample, path / f"sample-{ordinal:03}", jars, java,
                              classpath_roots):
                raise SystemExit(f"Sample {ordinal} failed; preserved at {path}")


if __name__ == "__main__":
    main()
