"""Offline fixed-review benchmark using an existing Maven build and a private loopback JVM."""
import argparse
import collections
import ctypes
import datetime
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import time

import overlays

TOOLS = Path(__file__).resolve().parent
BASE = "d7157ae1be8055db3fa6b36be171927a70c98dfa"
GIB = 1024 ** 3
MAIN = "dev.mikoto2000.rei.subagent.delegation.Run709"
CONTROLS = ("approval-withdrawn", "claim", "disconnect", "epoch", "expiry", "wrong-owner",
            "late-stop", "stop", "lost-proof", "missing-result", "restore-backup", "rewind-c",
            "rewind-s", "rewind-successor", "lifecycle", "multi-evidence", "race", "concurrent",
            "receipt", "audit-c", "audit-s", "audit-target", "proposal-audit",
            "audit-stop-child", "proposal-audit-stop", "bad-fix")


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def git(repo, *args):
    dot_git = repo / ".git"
    if dot_git.is_file():
        git_dir = dot_git.read_text(encoding="utf-8").strip().removeprefix("gitdir: ")
        git_dir = (repo / git_dir).resolve()
    else:
        git_dir = dot_git
    return subprocess.check_output(["git", f"--git-dir={git_dir}", *args], text=True).strip()


def dependencies(file):
    paths = [Path(p).resolve() for p in file.read_text(encoding="utf-8-sig").strip().split(os.pathsep)]
    if not all(p.is_file() and p.suffix.lower() in (".jar", ".pom") for p in paths):
        raise ValueError("Expected an ordered Maven dependency classpath of existing files")
    return paths


def digest_tree(root):
    digest = hashlib.sha256()
    for path in sorted(root.rglob("*")):
        if path.is_file():
            digest.update(path.relative_to(root).as_posix().encode() + b"\0" + sha(path).encode() + b"\n")
    return digest.hexdigest()


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def machine(root):
    result = {"cpuModel": platform.processor(), "logicalCpu": os.cpu_count()}
    if os.name == "nt":
        kernel = ctypes.windll.kernel32
        filesystem = ctypes.create_unicode_buffer(256)
        if not kernel.GetVolumeInformationW(root.anchor, None, 0, None, None, None, filesystem, len(filesystem)):
            raise OSError("Cannot identify the fixture filesystem")
        if kernel.GetDriveTypeW(root.anchor) != 3 or filesystem.value.upper() != "NTFS":
            raise ValueError("Fixed-review ownership requires a local NTFS volume")
        # MEMORYSTATUSEX is two DWORDs followed by seven ULONGLONG values.
        data = (ctypes.c_uint64 * 8)()
        data[0] = ctypes.sizeof(data)
        if kernel.GlobalMemoryStatusEx(ctypes.byref(data)):
            result.update(totalMemoryBytes=data[1], availableMemoryBytes=data[2])
        result["filesystem"] = filesystem.value
        return result
    filesystem = subprocess.check_output(["findmnt", "-T", root, "-n", "-o", "FSTYPE"], text=True).strip()
    if filesystem not in ("ext2", "ext3", "ext4", "xfs", "btrfs", "overlay", "tmpfs"):
        raise ValueError(f"Fixed-review ownership needs a supported local Linux filesystem: {filesystem}")
    info = Path("/proc/meminfo").read_text(encoding="utf-8")
    memory = {line.split(":")[0]: line.split()[1] for line in info.splitlines() if line.split()}
    model = next((line.split(":", 1)[1].strip() for line in
                  Path("/proc/cpuinfo").read_text(encoding="utf-8").splitlines()
                  if line.startswith("model name") and ":" in line), platform.processor())
    result.update(filesystem=filesystem, cpuModel=model,
                  totalMemoryBytes=int(memory["MemTotal"]) * 1024,
                  availableMemoryBytes=int(memory["MemAvailable"]) * 1024,
                  wslKernel=platform.release() if "microsoft" in platform.release().lower() else None)
    return result


def java_args(file, args):
    file.write_text("\n".join('"' + str(arg).replace("\\", "/").replace('"', '\\"') + '"'
                              for arg in args) + "\n", encoding="utf-8")
    return "@" + str(file)


def prepare(repo, out, jdk, classpath, trace):
    mode = "trace" if trace else "baseline"
    generated = out / f"source-{mode}"
    generated.mkdir()
    classes = out / f"classes-{mode}"
    classes.mkdir()
    files = overlays.fixture_sources(repo, generated)
    if trace:
        files += overlays.observer_sources(repo, generated)
    files += sorted(TOOLS.glob("*.java"))
    command = [jdk / "bin" / "javac", "-J-XX:ActiveProcessorCount=2", "-J-Xmx512m",
        java_args(out / f"javac-{mode}.args", ["-cp", classpath, "-proc:none",
        "-encoding", "UTF-8", "-d", classes, *files])]
    log = out / f"javac-{mode}.log"
    with log.open("w", encoding="utf-8") as stream:
        subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT, timeout=120, check=True)
    return str(classes) + os.pathsep + classpath


def cells(mode):
    if mode == "smoke":
        return [("plain", 1, 10, "same", True, "", 0),
                ("audit", 1, 0, "same", False, "", 0),
                ("boundary-files-4", 1, 0, "same", True, "", 0),
                ("control:restore-backup", 1, 0, "same", False, "", 0),
                ("identity", 1, 0, "same", False, "", 0)]
    if mode == "pilot":
        return [
            ("plain", 1, 0, "same", False, "", 0), ("plain", 1, 0, "same", True, "", 0),
            ("plain", 1, 100, "same", True, "independent.checkFile", 5),
            ("audit", 1, 0, "same", True, "", 0), ("concurrency", 1, 0, "same", True, "", 0),
            ("stop-waiting", 1, 0, "same", True, "", 0),
            ("boundary-new-128", 1, 0, "same", True, "", 0),
            ("boundary-new-129", 1, 0, "same", True, "", 0),
            ("boundary-carry-128", 1, 0, "same", True, "", 0),
            ("boundary-files-16", 1, 0, "same", True, "", 0),
            ("retention", 1, 0, "same", True, "", 0),
            ("plain", 1, 1_000, "other", True, "", 0),
            ("boundary-carry-127", 1, 0, "same", True, "", 0),
            ("boundary-carry-129", 1, 0, "same", True, "", 0),
            ("boundary-sameScope-128", 1, 0, "same", True, "", 0),
            ("plain", 4, 0, "same", True, "", 0),
        ]
    series = []
    for rev in (1, 4, 8, 16):
        for trace in (False, True):
            series.extend((kind, rev, 0, "same", trace, "", 0) for kind in ("plain", "audit"))
    for kind, values in (("new", (1, 127, 128, 129)), ("carry", (127, 128, 129)),
                         ("files", (1, 4, 16)), ("sameScope", (128,))):
        series.extend((f"boundary-{kind}-{n}", 1, 0, "same", True, "", 0) for n in values)
    for rev in (1, 16):
        for count in (100, 1_000, 10_000, 100_000):
            series.extend(("plain", rev, count, scope, True, "", 0) for scope in ("same", "other"))
    for rev in (1, 16):
        series.extend(("plain", rev, 10_000, "same", True, key, 5)
                      for key in ("independent.checkFile", "s.protectedRead"))
    series.extend((kind, rev, 0, "same", True, "", 0)
                  for kind in ("concurrency", "stop-waiting") for rev in (1, 4))
    series.extend((kind, 1, 0, "same", trace, "", 0)
                  for kind in ("retention", "identity") for trace in (False, True))
    series.extend((f"control:{control}", 1, 0, "same", trace, "", 0)
                  for control in CONTROLS for trace in (False, True))
    return series


def run_cell(options, lab, jdk, classpath, cell, index, timeout):
    scenario, rev, count, scope, trace, delay, ms = cell
    root = lab / "fixture"
    root.mkdir()
    (lab / "synthetic-709").write_text("private synthetic fixture\n", encoding="utf-8")
    env = {name: os.environ[name] for name in ("SystemRoot", "WINDIR", "PATH") if name in os.environ}
    env.update({k: str(lab) for k in ("HOME", "USERPROFILE", "TMP", "TEMP", "TMPDIR")})
    env.update(LANG="C.UTF-8", TZ="UTC")
    java = [jdk / "bin" / "java", java_args(lab / "java.args", [
        "-cp", classpath, f"-Xmx{options.heap}", f"-XX:ActiveProcessorCount={options.cpu}",
        "--enable-native-access=ALL-UNNAMED", f"-Duser.home={lab}", f"-Djava.io.tmpdir={lab}",
        "-Dfile.encoding=UTF-8", "-Duser.timezone=UTC", f"-Drei.perf709.trace={str(trace).lower()}",
        f"-Drei.perf709.delayMillis={ms}", f"-Drei.perf709.delayStage={delay}", MAIN, root, scenario,
        rev, options.warmup, options.samples, count, scope])]
    start = time.monotonic_ns()
    error = None
    with (lab / "stdout.log").open("wb") as stdout, (lab / "stderr.log").open("wb") as stderr:
        try:
            subprocess.run(java, cwd=lab, env=env, stdout=stdout, stderr=stderr,
                           timeout=timeout, check=True)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as failure:
            error = type(failure).__name__
    rows = []
    with (lab / "stdout.log").open(encoding="utf-8", errors="replace") as raw:
        for line in raw:
            if line.startswith("PERF709 "):
                rows.append(json.loads(line.removeprefix("PERF709 ")))
    if not rows or rows[-1].get("type") != "done":
        error = error or "missing-completion"
    result = {"index": index, "scenario": scenario, "revisions": rev, "operations": count,
              "scope": scope, "trace": trace, "delayStage": delay, "delayMillis": ms,
              "processWallNs": time.monotonic_ns() - start, "timeoutSeconds": timeout, "error": error}
    write_json(lab / "cell.json", result)
    with (lab / "samples.ndjson").open("w", encoding="utf-8") as raw:
        for row in rows:
            raw.write(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n")
    print(f"{index:03} {scenario} r{rev} n={count} trace={trace}: {error or 'PASS'}", flush=True)
    return result


def distribution(values):
    values = sorted(values)
    n = len(values)
    def rank(percentile):
        return values[math.ceil(n * percentile) - 1]
    return {"n": n, "minNs": values[0], "p50Ns": rank(.5), "p95Ns": rank(.95),
            "p95Reference": n < 100, "p99Ns": rank(.99) if n >= 100 else None,
            "p99Reference": 100 <= n < 1000, "maxNs": values[-1]}


def aggregate(out):
    result = []
    for path in sorted(out.glob("cell-*/cell.json")):
        cell = json.loads(path.read_text(encoding="utf-8"))
        grouped = collections.defaultdict(list)
        spans = collections.defaultdict(list)
        if not cell["error"]:
            for raw in path.with_name("samples.ndjson").read_text(encoding="utf-8").splitlines():
                row = json.loads(raw)
                if row["type"] == "sample":
                    key = (row["cell"], row["phase"], row["revision"], row["exit"])
                elif row["type"] in ("stop", "wave", "worker", "run"):
                    key = (row.get("cell", row.get("purpose", row["type"])), row["type"],
                           row.get("revision", row.get("width", 0)), str(row.get("exit", 0)))
                else:
                    continue
                grouped[key].append(row["ns"])
                intervals = collections.defaultdict(list)
                for span in row.get("spans", []):
                    intervals[span["phase"]].append(span)
                for phase, entries in intervals.items():
                    spans[key + (phase,)].append({"count": len(entries),
                        "inclusiveNs": sum(e["elapsedNs"] for e in entries),
                        "selfNs": sum(e["selfNs"] for e in entries),
                        "bytes": sum(e["bytes"] for e in entries)})
        result.append({"cell": cell, "operations": [{"key": key, **distribution(values)}
                                                       for key, values in sorted(grouped.items())],
            "intervals": [{"key": key, "invocations": sum(e["count"] for e in values),
                           "bytes": sum(e["bytes"] for e in values),
                           "inclusivePerOperation": distribution([e["inclusiveNs"] for e in values]),
                           "selfPerOperation": distribution([e["selfNs"] for e in values])}
                          for key, values in sorted(spans.items())]})
    write_json(out / "summary.json", result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path.cwd())
    parser.add_argument("--build", type=Path, help="Maven target containing classes and test-classes")
    parser.add_argument("--dependencies", type=Path, help="Maven test classpath file")
    parser.add_argument("--java-home", type=Path, help="JDK 25 root")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--mode", choices=("smoke", "pilot", "main", "aggregate"), default="smoke")
    parser.add_argument("--exclusive-window", help="Coordinator-approved exclusive window, required for main")
    parser.add_argument("--warmup", type=int)
    parser.add_argument("--samples", type=int)
    parser.add_argument("--repeat", type=int)
    parser.add_argument("--cell", type=int, action="append", help="Run only these zero-based cell indices")
    parser.add_argument("--list", action="store_true", help="Print the scenario list without building or running")
    parser.add_argument("--cell-timeout", type=int, default=1800)
    parser.add_argument("--series-timeout", type=int, default=1800)
    parser.add_argument("--cpu", type=int, default=2)
    parser.add_argument("--heap", default="512m")
    parser.add_argument("--revision-provenance", help="Cached or clean artifact build provenance")
    parser.add_argument("--min-free-gib", type=int)
    options = parser.parse_args()
    repo, out = options.repo.resolve(), options.out.resolve()
    if options.mode == "aggregate":
        return aggregate(out)
    series = cells(options.mode)
    if options.list:
        for index, cell in enumerate(series):
            print(index, *cell)
        return
    heavy = options.mode == "main"
    if heavy and not options.exclusive_window:
        parser.error("main requires a coordinator-approved --exclusive-window")
    if not (options.java_home and options.dependencies and options.build and options.revision_provenance):
        parser.error("execution requires --java-home, --dependencies, --build and --revision-provenance")
    options.warmup = options.warmup if options.warmup is not None else (10 if heavy else 0)
    options.samples = options.samples if options.samples is not None else (100 if heavy else 1)
    options.repeat = options.repeat if options.repeat is not None else (2 if heavy else 1)
    free_gib = options.min_free_gib if options.min_free_gib is not None else (20 if heavy else 1)
    if options.warmup < 0 or not (1 <= options.samples <= 1000 and 1 <= options.repeat <= 5
                                  and 1 <= options.cpu and 1 <= options.cell_timeout
                                  and 1 <= options.series_timeout and free_gib >= 1):
        parser.error("Out of bounds benchmark options")
    selected = options.cell if options.cell is not None else range(len(series))
    if len(set(selected)) != len(selected) or any(not 0 <= index < len(series) for index in selected):
        parser.error("Invalid or repeated cell index")
    if not selected:
        parser.error("No cells selected")
    deps = dependencies(options.dependencies)
    jdk = options.java_home.resolve()
    java_version = subprocess.check_output([jdk / "bin" / "java", "-version"], stderr=subprocess.STDOUT, text=True)
    if 'version "25' not in java_version:
        parser.error("Expected JDK 25")
    build = options.build.resolve()
    class_dirs = [build / "classes", build / "test-classes"]
    if not all(path.is_dir() for path in class_dirs):
        parser.error("Missing build class directories")
    if shutil.disk_usage(out.parent).free < free_gib * GIB:
        parser.error("Insufficient space for the selected series")
    host = machine(out.parent)
    out.mkdir()
    classpath = os.pathsep.join(map(str, class_dirs + deps))
    files = sorted(TOOLS.glob("*.py")) + sorted(TOOLS.glob("*.java"))
    inputs = {path.name: sha(path) for path in files}
    trees = {path.name: digest_tree(path) for path in class_dirs}
    dep_inventory = [{"jar": path.name, "sha256": sha(path)} for path in deps]
    try:
        revision = {ref: git(repo, "rev-parse", ref) for ref in ("HEAD", "HEAD^{tree}")}
    except subprocess.CalledProcessError:
        if heavy:
            raise
        revision = {"unavailable": True}
    manifest = {"mode": options.mode, "base": BASE, "checkout": revision,
                "provenance": options.revision_provenance, "runnerInputSha256": inputs,
                "classTreesSha256": trees, "dependenciesInClasspathOrder": dep_inventory,
                "startedUtc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                "platform": platform.platform(), "arch": platform.machine(), "host": host,
                "javaVersion": java_version.strip(), "clock": "System.nanoTime", "warmup": options.warmup,
                "samples": options.samples, "repeat": options.repeat, "timeoutSeconds": options.cell_timeout,
                "seriesTimeoutSeconds": options.series_timeout,
                "activeProcessors": options.cpu, "heap": options.heap, "freeBytesAtStart": shutil.disk_usage(out).free,
                "minFreeGiB": free_gib, "fsCacheEvicted": False, "fixtureSeed": "fixed synthetic q<n>z text",
                "exclusiveWindow": options.exclusive_window, "plan": {i: series[i] for i in selected}}
    write_json(out / "manifest.json", manifest)
    configured = {trace: prepare(repo, out, jdk, classpath, trace)
                  for trace in sorted({series[index][4] for index in selected})}
    aborted = False
    deadline = time.monotonic() + options.series_timeout
    try:
        for index in selected:
            cell = series[index]
            for repeat in range(options.repeat):
                if shutil.disk_usage(out).free < free_gib * GIB:
                    raise RuntimeError("Stopped before next cell at free-space floor")
                remaining = int(deadline - time.monotonic())
                if remaining < 1:
                    raise RuntimeError("Stopped before next cell at the series time limit")
                lab = out / f"cell-{index:03d}-{repeat:02d}"
                lab.mkdir()
                result = run_cell(options, lab, jdk, configured[cell[4]], cell, index,
                                  min(remaining, options.cell_timeout))
                aborted |= result["error"] is not None
    finally:
        aggregate(out)
    if (inputs != {path.name: sha(path) for path in files}
            or trees != {path.name: digest_tree(path) for path in class_dirs}
            or dep_inventory != [{"jar": path.name, "sha256": sha(path)} for path in deps]):
        write_json(out / "verification.json", {"inputsUnchanged": False})
        raise RuntimeError("Inputs changed during measurement")
    write_json(out / "verification.json", {"inputsUnchanged": True, "allCellsCompleted": not aborted})
    if aborted:
        sys.exit(1)


if __name__ == "__main__":
    main()
