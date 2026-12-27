"""Opt-in Windows regression: compile once, then run two isolated Surefire workers."""
import argparse
from contextlib import ExitStack
import ctypes as c
from ctypes import wintypes as w
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile

from java_overlap_process import OwnedProcess
from perf760.owned_process import api, require_win32

SPEC = importlib.util.spec_from_file_location(
    "ci_regression_evidence", Path(__file__).with_name("ci-regression-evidence.py")
)
stock = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = stock
SPEC.loader.exec_module(stock)

CI = Path(".github/ci")
DELEGATION = "dev/mikoto2000/rei/subagent/delegation/"
LONG_CLASS = {"A": DELEGATION + "DelegationShellIntegrationTest.java",
              "C": DELEGATION + "PlanShellExecutionTest.java"}
RESOLVER_LOCKS = ("-Daether.syncContext.named.factory=file-lock", "-Daether.syncContext.named.nameMapper=file-gav")
REPORTS = Path("target/surefire-reports")
EXPORT = Path("target/regression-tests")
ARCH = Path("target/architecture")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def plain(path, directory=False):
    attributes = path.lstat().st_file_attributes
    return not attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT and (path.is_dir() if directory else path.is_file())


def ntfs(path):
    volume_path = api("GetVolumePathNameW", w.BOOL, w.LPCWSTR, w.LPWSTR, w.DWORD)
    fs_name = api("GetVolumeInformationW", w.BOOL, w.LPCWSTR, w.LPWSTR, w.DWORD,
                  c.c_void_p, c.c_void_p, c.c_void_p, w.LPWSTR, w.DWORD)
    volume = c.create_unicode_buffer(32768)
    name = c.create_unicode_buffer(32)
    require_win32(volume_path(str(path), volume, len(volume)))
    require_win32(fs_name(volume, None, 0, None, None, None, name, len(name)))
    require(name.value == "NTFS", "Regression worktrees and temporary directories require NTFS")


def git(repo, *args):
    return subprocess.check_output(["git", "-c", "core.autocrlf=false", "-C", str(repo), *args],
                                   encoding="utf-8").strip()


def tree(repo, sha):
    require(git(repo, "rev-parse", "HEAD") == sha and not git(repo, "status", "--porcelain"),
            "Expected a clean checkout of the Actions commit")
    return git(repo, "rev-parse", "HEAD^{tree}")


def checkout(source, destination, sha):
    expected_tree = tree(source, sha)
    destination.mkdir()
    git(destination, "init", "--quiet")
    git(destination, "fetch", "--quiet", "--depth=1", "--no-tags", "--", str(source), sha)
    git(destination, "checkout", "--quiet", "--detach", sha)
    require(tree(destination, sha) == expected_tree, "Worker Git tree differs from the Actions checkout")


def selectors(path):
    rows = path.read_text(encoding="utf-8-sig").splitlines()
    require(len(rows) == len(set(rows)) and all(re.fullmatch(r"(?:[\w]+/)+[\w]+\.java", r, re.ASCII) for r in rows),
            "Expected unique full-class selectors")
    return set(rows)


def partition(root, shard):
    a = selectors(root / CI / "java-shard-a.txt")
    c_rows = selectors(root / CI / "java-shard-c.txt")
    require(c_rows <= a, "Windows C selectors must be a subset of the assignment file for A")
    selected = a - c_rows if shard == "A" else c_rows
    long = {LONG_CLASS[shard]}
    require(long < selected, "The long class and the remaining classes must both be assigned")
    if shard == "A":
        arch = selectors(root / CI / "java-architecture.txt")
        require(len(arch) == 3 and arch <= selected - long, "Expected three Architecture suites in the primary worker")
    return selected - long, long


def fail_walk(error):
    raise error


def manifest(root):
    require(plain(root, directory=True), "Expected a regular compiler output directory")
    files = {}
    for parent, directories, children in os.walk(root, onerror=fail_walk):
        parent = Path(parent)
        require(all(plain(parent / name, directory=True) for name in directories), "Linked compiler output directory")
        for name in children:
            path = parent / name
            require(plain(path), "Linked or invalid compiler output file")
            with path.open("rb") as stream:
                files[path.relative_to(root)] = hashlib.file_digest(stream, "sha256").hexdigest()
    return files


def copy_outputs(source, destination):
    for directory in ("classes", "test-classes", "generated-sources", "generated-test-sources"):
        original = source / "target" / directory
        if directory.startswith("generated-") and not original.exists():
            continue
        before = manifest(original)
        require(bool(before) or directory.startswith("generated-"), "Missing compiled class files")
        copy = destination / "target" / directory
        shutil.copytree(original, copy)
        require(manifest(copy) == before, "Compiler outputs differ between workers")
        print(f"Verified {directory}: {len(before)} files", flush=True)


def launch(repo, private, goal, selection):
    private.mkdir()
    temp = private / "tmp"
    temp.mkdir()
    data = private / "data"
    data.mkdir()
    environment = dict(os.environ, TMP=str(temp), TEMP=str(temp), REI_DATA_DIR=str(data))
    args = [repo / "mvnw.cmd", "-B", "-Pfull", *RESOLVER_LOCKS, f"-Djava.io.tmpdir={temp}",
            f"-Dtest.dataDirectory={data}", "-Dmaven.test.redirectTestOutputToFile=true", *selection, goal]
    # Invoke a relative batch filename so cmd never has to parse a command line of nested quotes.
    require(all(str(arg).isascii() and not re.search(r'["%\r\n^]', str(arg)) for arg in args),
            "Unsupported Maven command argument")
    batch = Path("target") / ("overlap-compile.cmd" if goal == "test-compile" else "overlap-test.cmd")
    (repo / batch.parent).mkdir(exist_ok=True)
    with (repo / batch).open("x", encoding="ascii", newline="\r\n") as script:
        script.write("@call " + " ".join(f'"{arg}"' for arg in args) + "\n@exit /b %errorlevel%\n")
    return OwnedProcess([os.environ["ComSpec"], "/d", "/v:off", "/s", "/c", str(batch)],
                        repo, environment, private / "maven.log")


def fresh(path, begin, end):
    return plain(path) and begin <= path.stat().st_mtime_ns <= end


def export_worker(repo, private, exporter, interval):
    raw = sorted((repo / REPORTS).glob("TEST-*.xml"))
    require(bool(raw) and all(fresh(path, *interval) for path in raw), "Missing or stale raw reports")
    isolated = private / "export"
    (isolated / REPORTS).mkdir(parents=True)
    for path in raw:
        shutil.copyfile(path, isolated / REPORTS / path.name)
    subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-File", str(exporter)], cwd=isolated,
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    exported = isolated / EXPORT
    require({p.name for p in exported.iterdir()} == {p.name for p in raw}, "Exported reports differ from raw inventory")
    return exported


def publish(root, parts, contract, outputs, architecture_interval):
    cases = {}
    files = {}
    for selected, directory in zip(parts, outputs, strict=True):
        evidence = stock.read_evidence([directory])
        suites = {name.split("$", 1)[0].replace(".", "/") + ".java" for name in evidence.suite_seconds}
        require(suites == selected, "Worker evidence differs from its class assignment")
        require(not cases.keys() & evidence.cases.keys(), "Duplicate testcase across workers")
        cases.update(evidence.cases)
        for path in directory.glob("TEST-*.xml"):
            name = path.name.casefold()
            require(name not in files, "Duplicate report filename across workers")
            files[name] = path

    stock.verify_skips(cases, root / "config/test-expected-skips.json", targeted=True)
    summary = stock.summary(cases)
    require(summary == contract, "Regression ID, outcome or skip contract differs")
    if architecture_interval is not None:
        required, interval = architecture_interval
        architecture = root / ARCH
        files_found = {path.name for path in architecture.iterdir() if fresh(path, *interval)}
        require(len(required) == 12 and files_found == set(required)
                and len(list(architecture.iterdir())) == 12, "Expected 12 fresh Architecture artifacts")
    pending = root / EXPORT.with_suffix(".pending")
    pending.mkdir()
    for path in files.values():
        shutil.copyfile(path, pending / path.name)
    pending.rename(root / EXPORT)
    return summary


def run(root, shard):
    sha = os.environ["GITHUB_SHA"]
    require(re.fullmatch(r"[a-f0-9]{40}", sha), "Expected fixed Actions SHA")
    runner_temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    ntfs(root)
    ntfs(runner_temp)
    parts = partition(root, shard)
    contract = json.loads((root / CI / "java-pilot-contract.json").read_text(encoding="utf-8-sig"))
    expected_empty = (REPORTS, EXPORT, EXPORT.with_suffix(".pending"), ARCH, Path("target/classes"), Path("target/test-classes"))
    require(not any(os.path.lexists(root / path) for path in expected_empty), "Expected fresh compiler and regression outputs")
    with tempfile.TemporaryDirectory(prefix="r762-", dir=runner_temp) as directory:
        private = Path(directory)
        heavy = private / "w"
        checkout(root, heavy, sha)
        with ExitStack() as owned:
            compiler = launch(root, private / "c", "test-compile", [])
            owned.callback(compiler.close)
            status, _ = compiler.finish()
            require(status == 0, f"Shared test compilation failed with exit {status}")
        copy_outputs(root, heavy)

        with ExitStack() as owned:
            workers = []
            for index, (repo, selected) in enumerate(zip((root, heavy), parts, strict=True)):
                includes = private / f"sel{index}.txt"
                includes.write_text("\n".join(sorted(selected)) + "\n", encoding="utf-8", newline="\n")
                flags = [f"-Dsurefire.includesFile={includes}"]
                if shard == "A":
                    flags += ["-Dsurefire.excludes=**/*$*", "-Dsurefire.excludesFile=.github/ci/java-shard-c.txt"]
                    if index == 0:
                        flags.append("-Darchitecture.report=true")
                worker_path = private / str(index)
                process = launch(repo, worker_path, "surefire:test@default-test", flags)
                owned.callback(process.close)
                workers.append((repo, worker_path, process))
            finishes = [process.finish() for _, _, process in workers]
        require(all(status == 0 for status, _ in finishes), f"Surefire worker exit codes: {[status for status, _ in finishes]}")
        intervals = [(process.started_ns, finish) for (_, _, process), (_, finish) in zip(workers, finishes, strict=True)]
        exports = [export_worker(repo, path, root / CI / "export-regression-tests.ps1", interval)
                   for (repo, path, _), interval in zip(workers, intervals, strict=True)]
        arch = (contract["architecture"]["files"], intervals[0]) if shard == "A" else None
        require(not (heavy / ARCH).exists() and (shard == "A" or not (root / ARCH).exists()),
                "Unexpected Architecture output outside the primary A worker")
        print(json.dumps(publish(root, parts, contract["control"][shard], exports, arch)), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("shard", choices=LONG_CLASS)
    try:
        run(Path.cwd().resolve(), parser.parse_args().shard)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"Windows Java overlap failed: {error}")
