"""Build, plan and run a bounded synthetic DAG comparison."""

import argparse
from dataclasses import asdict, dataclass
from hashlib import sha256
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import time

import instrument

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(REPO / "scripts/perf735"))
import managed_claim as common

MAIN = "dev.mikoto2000.rei.subagent.delegation.DagSample"
FLOOR = 20 * 1024**3


@dataclass(frozen=True)
class Sample:
    version: str
    nodes: int
    shape: str
    workers: int
    delay_ms: int
    trace: str
    axis: str
    history: int
    distribution: str
    control: str = "none"


def build(output, maven, *, repo=REPO, existing=None, provenance=None):
    """Existing classes are a private pilot option. The CLI always builds the commit offline."""
    output = output.absolute()
    common.require_plain_path(output)
    output.mkdir()
    for name in ("home", "tmp", "src", "classes"):
        (output / name).mkdir()
    java = common.binary("java")
    javac = java.with_name("javac.exe" if os.name == "nt" else "javac")
    env = common.build_environment(output, javac, os.environ)
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
    if existing is None:
        inputs = ["src/main", "pom.xml", ".mvn", "scripts/perf699", "scripts/perf735"]
        dirty = subprocess.check_output(
            ["git", "--no-optional-locks", "status", "--porcelain", "--untracked-files=all", "--", *inputs],
            cwd=repo, text=True)
        common.require(not dirty, "Commit the product and measurement sources first")
        cache = (Path.home() / ".m2/repository").resolve(strict=True)
        product = common.compile_product(output, commit, common.binary(maven), cache, env)
        baseline, deps = product / "target/classes", product / "target/classpath.txt"
        repo_for_sources = product
    else:
        baseline, deps = existing
        repo_for_sources = repo
    dependency_paths = common.runtime_dependencies(deps)
    common.require(any(path.name.startswith("sqlite-jdbc-") for path in dependency_paths),
                   "Missing SQLite JDBC on runtime classpath")
    # The standalone build uses archived product sources and committed #735 fixtures.
    if existing is None:
        shutil.copytree(repo / "scripts/perf735", product / "scripts/perf735")
    instrument.generate(repo_for_sources, output / "src", common)
    for source in HERE.glob("*.java"):
        shutil.copyfile(source, output / "src" / source.name)
    runtime = os.pathsep.join(path.as_posix() for path in (baseline, *dependency_paths))
    arguments = output / "javac.args"
    common.java_args(arguments, ["--release", "25", "-encoding", "UTF-8", "-proc:none",
                                 "-cp", runtime, "-d", (output / "classes").as_posix(),
                                 *[p.as_posix() for p in sorted((output / "src").glob("*.java"))]])
    with (output / "javac.log").open("xb") as log:
        result = subprocess.run([javac, f"@{arguments}"], cwd=output, env=env,
                                stdout=log, stderr=subprocess.STDOUT)
    common.require(result.returncode == 0, f"Overlay compilation failed: {output / 'javac.log'}")
    dependencies = {str(p): sha256(p.read_bytes()).hexdigest() for p in dependency_paths}
    manifest = {
        "commit": commit, "java": str(java), "classes": str(output / "classes"),
        "productClasses": str(baseline), "classpath": runtime, "dependencies": dependencies,
        "sourceSha256": common.tree_hash(output / "src"),
        "overlaySha256": common.tree_hash(output / "classes"),
        "productClassesSha256": common.tree_hash(baseline),
        "pilotClassProvenance": provenance,
    }
    common.write_json(output / "build.json", manifest)


def schedule(args):
    if args.profile == "smoke-history":
        cells = [Sample("v1", 1, "chain", 1, 0, "detailed", axis, count, "same")
                 for axis in ("grant", "operation") for count in (0, 1)]
        return [row for i, cell in enumerate(cells) for row in pair(cell, f"history-{i}", "smoke", i)]
    if args.profile == "smoke":
        cells = [
            Sample("v1", 1, "chain", 1, 0, "outer", "none", 0, "same"),
            Sample("v1", 4, "fan-in", 2, 10, "detailed", "none", 0, "same"),
            Sample("v1", 4, "independent", 1, 0, "coarse", "graph", 1, "same"),
        ]
        plan = [row for i, cell in enumerate(cells) for row in pair(cell, f"smoke-{i}", "smoke", i)]
        stop = {**asdict(cells[0]), "version": "v2", "control": "stop-before"}
        return [*plan, {"pair": "control", "round": -1, "stage": "control", "sample": stop}]
    if args.axis == "none" and args.history:
        raise ValueError("Non-zero history requires a history axis")
    if args.distribution == "spread" and args.axis != "graph":
        raise ValueError("Spread histories are implemented for the graph axis")
    settings = Sample("v1", args.nodes, args.shape, args.workers, args.delay_ms,
                      args.trace, args.axis, args.history, args.distribution)
    if args.rounds < 1 or args.warmups < 0:
        raise ValueError("Expected at least one measured pair and zero or more warming pairs")
    plan = pair(settings, "initial", "initial", 0)
    for i in range(args.warmups):
        plan.extend(pair(settings, f"warmup-{i:02}", "warmup", i))
    for i in range(args.rounds):
        plan.extend(pair(settings, f"measured-{i:03}", "measured", i, reverse=i // 10 % 2 == 1))
    return plan


def pair(cell, identifier, stage, index, reverse=False):
    versions = ("v2", "v1") if reverse else ("v1", "v2")
    return [{"pair": identifier, "round": index, "stage": stage,
             "sample": {**asdict(cell), "version": version}} for version in versions]


def verify_build(path):
    manifest = json.loads((path / "build.json").read_text(encoding="utf-8"))
    for p, key in [(Path(manifest["classes"]), "overlaySha256"),
                   (Path(manifest["productClasses"]), "productClassesSha256")]:
        common.require(common.tree_hash(p) == manifest[key], f"Build class fingerprint changed: {p}")
    for p, digest in manifest["dependencies"].items():
        common.require(sha256(Path(p).read_bytes()).hexdigest() == digest,
                       f"Dependency fingerprint changed: {p}")
    return manifest


def execute(args, plan):
    run = args.output.absolute()
    common.require_plain_path(run)
    common.require(run.parent.is_dir() and not run.exists(), "Expected a new run directory")
    manifest = verify_build(args.build.absolute())
    common.require(args.profile != "cell" or manifest["pilotClassProvenance"] is None,
                   "Use an offline committed build for benchmark cells")
    if args.profile == "cell":
        actual = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=REPO, text=True).strip()
        common.require(actual == manifest["commit"], "Build and checkout commits differ")
    common.require(args.wall_seconds > 0 and args.limit_mib > 0, "Invalid run budget")
    limit = args.limit_mib * 1024**2
    common.require(shutil.disk_usage(run.parent).free >= FLOOR + 2 * limit, "Insufficient disk headroom")
    lock_dir = (args.lock_dir or run.parent).absolute()
    common.require_plain_path(lock_dir)
    lock = lock_dir / ".rei-delegation-performance.lock"
    lock.mkdir()
    try:
        launch(args, plan, run, manifest, limit)
    finally:
        lock.rmdir()


def launch(args, plan, run, manifest, limit):
    run.mkdir()
    for k in ("tmp", "home"):
        (run / k).mkdir()
    output = {"profile": args.profile, "wallSeconds": args.wall_seconds, "limitBytes": limit,
              "freeFloorBytes": FLOOR, "platform": platform.platform(), "architecture": platform.machine(),
              "volumesFreeAtStart": shutil.disk_usage(run).free, "clock": "2026-01-01T00:00:00Z",
              "modes": "same JVM for all samples, fresh M/C/S and witnesses for every arm",
              "built": manifest, "arms": plan, "armGate": args.arm_gate}
    common.write_json(run / "manifest.json", output)
    probe = run / "link-source"
    probe.write_bytes(b"fixture")
    alias = run / "link-proof"
    os.link(probe, alias)
    common.require(os.path.samefile(probe, alias), "Owner identity link probe failed")
    alias.unlink()
    probe.unlink()
    if args.arm_gate:
        (run / "arm-gates").mkdir()
    rows = []
    for i, entry in enumerate(plan):
        name = f"arm-{i:03}"
        (run / name).mkdir()
        rows.append("\t".join([name, *map(str, entry["sample"].values())]))
    (run / "schedule.tsv").write_text("\n".join(rows) + "\n", encoding="utf-8", newline="\n")
    java = Path(manifest["java"])
    env = common.build_environment(run, java.with_name("javac.exe" if os.name == "nt" else "javac"),
                                   os.environ)
    options = run / "java.args"
    common.java_args(options, ["-cp", os.pathsep.join((Path(manifest["classes"]).as_posix(),
                                                      manifest["classpath"])),
                               "-Xmx512m", "--enable-native-access=ALL-UNNAMED",
                               "-Dfile.encoding=UTF-8",
                               *(["-Drei.perf699.armGate=true"] if args.arm_gate else []),
                               MAIN, "schedule.tsv"])
    with (run / "java.log").open("xb") as log, (run / "capacity.ndjson").open("x", encoding="utf-8") as sizes:
        started = time.monotonic()
        child = subprocess.Popen([java, f"@{options}"], cwd=run, env=env, stdout=log, stderr=subprocess.STDOUT)
        stopped = None
        peak = 0
        try:
            while True:
                size = common.size_of(run)
                free = shutil.disk_usage(run).free
                elapsed = time.monotonic() - started
                peak = max(peak, size)
                sizes.write(json.dumps({"elapsedSeconds": elapsed, "bytes": size, "free": free}) + "\n")
                sizes.flush()
                if elapsed >= args.wall_seconds:
                    stopped = "deadline"
                elif size >= limit or free < FLOOR:
                    stopped = "capacity"
                if stopped or child.poll() is not None:
                    break
                time.sleep(0.25)
        finally:
            if child.poll() is None:
                child.kill()
            child.wait()
        status = {"exitCode": child.returncode, "stopped": stopped,
                  "elapsedSeconds": time.monotonic() - started, "observedPeakBytes": peak}
        common.write_json(run / "status.json", status)
        common.require(stopped is None and child.returncode == 0,
                       f"Incomplete run: {status}. See {run / 'java.log'}")


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest="command", required=True)
    compiler = commands.add_parser("build")
    compiler.add_argument("output", type=Path)
    compiler.add_argument("--maven", default="mvn")
    for name in ("plan", "run"):
        command = commands.add_parser(name)
        if name == "run":
            command.add_argument("build", type=Path)
            command.add_argument("output", type=Path)
            command.add_argument("--execute", action="store_true")
            command.add_argument("--lock-dir", type=Path)
            command.add_argument("--arm-gate", action="store_true",
                                 help="wait for a supervisor's arm-gates/arm-NNN.go before each arm")
            command.add_argument("--wall-seconds", type=int, default=90)
            command.add_argument("--limit-mib", type=int, default=96)
        command.add_argument("--profile", choices=("smoke", "smoke-history", "cell"), default="smoke")
        command.add_argument("--nodes", type=int, choices=(1, 4, 8, 16), default=4)
        command.add_argument("--workers", type=int, choices=(1, 2), default=2)
        command.add_argument("--shape", choices=("chain", "independent", "fan-in"), default="fan-in")
        command.add_argument("--trace", choices=("outer", "coarse", "detailed"), default="outer")
        command.add_argument("--axis", choices=("none", "graph", "grant", "operation"), default="none")
        command.add_argument("--history", type=int, choices=(0, 1, 100, 1000, 10000, 100000), default=0)
        command.add_argument("--distribution", choices=("same", "spread"), default="same")
        command.add_argument("--delay-ms", type=int, choices=(0, 10), default=0)
        command.add_argument("--rounds", type=int, default=40)
        command.add_argument("--warmups", type=int, default=5)
    args = cli.parse_args()
    if args.command == "build":
        build(args.output, args.maven)
    else:
        plan = schedule(args)
        if args.command == "plan" or not args.execute:
            print(json.dumps(plan, indent=2))
        else:
            execute(args, plan)


if __name__ == "__main__":
    main()
