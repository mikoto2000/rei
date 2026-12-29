"""Build ordinary Java shard selections and verify all current-run evidence."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import sys
from urllib.request import Request, urlopen


stock = runpy.run_path(str(Path(__file__).with_name("ci-regression-evidence.py")))
LANES = "ABCDEFGHI"
EXPLICIT = set(LANES) - {"B"}
CI = Path(".github/ci")
PLAN = CI / "java-regression-ownership.json"
LEDGER = CI / "java-regression-baseline.json"
SKIPS = Path("config/test-expected-skips.json")
SOURCES = Path("src/test/java")
SOURCE_INVENTORY = "source-inventory.tsv"
ARCHITECTURE_FILES = frozenset({
    "A-application-ui.txt", "B-execution-ui.txt", "C-business-cycles.txt", "C-wiring-cycles.txt",
    "D-configuration.txt", "E-core-concentration.txt", "classes.tsv", "dependencies.tsv",
    "sources.tsv", "tools-fields.tsv", "tools.tsv", "type-sizes.tsv",
})
REPORT_PATTERN = re.compile(r"TEST-[\w.$-]+\.xml", re.ASCII)
CLASS_SELECTOR = re.compile(r"(?:[\w$]+/)+[\w$]+\.java", re.ASCII)
METHOD_SELECTOR = re.compile(r"([\w.]+)#([\w$]+)", re.ASCII)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def digest(path):
    require(path.is_file() and not path.is_symlink(), f"Expected a regular file: {path.name}")
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def class_selector(suite):
    return suite.split("$", 1)[0].replace(".", "/") + ".java"


def method_name(case):
    return re.split(r"[([]", case, maxsplit=1)[0]


def plan():
    lanes = read(PLAN)
    require(set(lanes) == EXPLICIT and all(isinstance(rows, list) and rows for rows in lanes.values()),
            "Expected eight explicit nonempty lanes and the implicit lane B")
    owners = {}
    classes, split_classes = set(), set()
    for lane, rows in lanes.items():
        for row in rows:
            require(isinstance(row, str) and row not in owners, f"Duplicate or invalid selector in lane {lane}")
            if CLASS_SELECTOR.fullmatch(row):
                classes.add(row)
                source = row
            else:
                method = METHOD_SELECTOR.fullmatch(row)
                require(method and method[1] in stock["METHOD_SPLITS"], f"Invalid method selector: {row}")
                source = class_selector(method[1])
                split_classes.add(source)
            require((SOURCES / source).is_file(), f"Selector source is missing: {source}")
            owners[row] = lane
    require(not classes & split_classes, "Whole-class and method ownership overlap")
    architecture = stock["architecture_selectors"](CI / "java-architecture.txt")
    require(len(architecture) == 3 and all(owners.get(name) == "A" for name in architecture),
            "All three Architecture suites must belong to A")
    return lanes, owners


def owner(owners, suite, case):
    return owners.get(class_selector(suite), owners.get(suite + "#" + method_name(case), "B"))


def source_methods(path):
    rows = [tuple(row.split("\t")) for row in path.read_text(encoding="utf-8").splitlines()]
    require(rows and all(len(row) == 3 and all(row) for row in rows) and len(rows) == len(set(rows)),
            "Malformed or empty independent source inventory")
    return {(suite, method) for suite, method, _ in rows}


def validate_source_selectors(owners, methods):
    classes = {class_selector(suite) for suite, _ in methods}
    for selector in owners:
        if "#" in selector:
            require(tuple(selector.split("#", 1)) in methods, f"Selector method is missing: {selector}")
        else:
            require(selector in classes, f"Selector class has no eligible test declarations: {selector}")


def select(lane, directory):
    lanes, owners = plan()
    directory.mkdir(parents=True, exist_ok=False)
    selection = directory / ("excludes.txt" if lane == "B" else "includes.txt")
    rows = sorted(owners) if lane == "B" else lanes[lane]
    if lane != "B":
        # Surefire's includesFile filters JUnit nested descriptors as well as top-level classes.
        rows = [*rows, *(row.removesuffix(".java") + "$*.java" for row in rows if CLASS_SELECTOR.fullmatch(row))]
    selection.write_text("\n".join(rows) + "\n", encoding="utf-8", newline="\n")
    print(f"-Dsurefire.{'excludesFile' if lane == 'B' else 'includesFile'}={selection.as_posix()}")
    if lane == "B":
        print('-Dsurefire.excludes=**/*$*')
    if lane == "A":
        print("-Darchitecture.report=true")


def inventory(directory):
    tracked = subprocess.check_output(["git", "ls-files", "-z", "--", "src/test/java/*.java"]).decode("utf-8").split("\0")
    paths = directory / "sources.txt"
    paths.write_text("\n".join(filter(None, tracked)) + "\n", encoding="utf-8", newline="\n")
    output = directory / SOURCE_INVENTORY
    subprocess.run(["java", str(Path(__file__).with_name("JavaRegressionSources.java")), str(paths), str(output)], check=True)
    validate_source_selectors(plan()[1], source_methods(output))


def context():
    sha = os.environ["GITHUB_SHA"]
    run = os.environ["GITHUB_RUN_ID"]
    attempt = os.environ["GITHUB_RUN_ATTEMPT"]
    require(re.fullmatch(r"[a-f0-9]{40}", sha) and all(re.fullmatch(r"[1-9]\d*", n) for n in (run, attempt)),
            "Invalid Actions context")
    require(subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip() == sha,
            "Checkout differs from the Actions SHA")
    return {"sha": sha, "run": run, "attempt": int(attempt), "planSHA256": digest(PLAN)}


def xml_hashes(evidence):
    files = sorted(p for p in evidence.iterdir() if REPORT_PATTERN.fullmatch(p.name))
    require(bool(files), "Missing XML evidence")
    require(len({p.name.casefold() for p in files}) == len(files), "Duplicate XML filename")
    return {p.name: digest(p) for p in files}


def architecture_hashes(path):
    require(path.is_dir() and {p.name for p in path.iterdir()} == ARCHITECTURE_FILES,
            "Expected the 12 Architecture artifacts")
    return {name: digest(path / name) for name in sorted(ARCHITECTURE_FILES)}


def stamp(lane, evidence, architecture, selection):
    require(all(REPORT_PATTERN.fullmatch(p.name) for p in evidence.iterdir()),
            "Unexpected regression export contents")
    receipt = {**context(), "lane": lane, "result": "success", "xml": xml_hashes(evidence)}
    stock["read_evidence"]([evidence], use_testcase_classname=True)
    if lane == "A":
        receipt["architecture"] = architecture_hashes(architecture)
        source = selection / SOURCE_INVENTORY
        receipt["sourcesSHA256"] = digest(source)
        shutil.copyfile(source, evidence / SOURCE_INVENTORY)
    else:
        require(not architecture.exists(), "Architecture was produced by a lane other than A")
    stock["write_json"](evidence / "receipt.json", receipt)


def public_jobs(run, attempt):
    repo = os.environ["GITHUB_REPOSITORY"]
    require(re.fullmatch(r"[\w.-]+/[\w.-]+", repo, re.ASCII), "Invalid Actions repository")
    url = f"https://api.github.com/repos/{repo}/actions/runs/{run}/attempts/{attempt}/jobs?per_page=100"
    request = Request(url, headers={"Accept": "application/vnd.github+json", "User-Agent": "rei-java-regression"})
    with urlopen(request, timeout=12) as response:
        record = json.load(response)
    require(record["total_count"] == len(record["jobs"]), "Incomplete Actions jobs inventory")
    return record["jobs"]


def latest_attempts(run, current, fetch=public_jobs):
    # A partial rerun may reuse successful jobs from previous attempts in this run.
    found = {}
    for attempt in range(current, 0, -1):
        seen = set()
        for job in fetch(run, attempt):
            label = re.fullmatch(r"Windows regression \(([A-I])\)", job["name"])
            if not label:
                continue
            lane = label[1]
            require(str(job["run_id"]) == run and 1 <= job["run_attempt"] <= attempt,
                    "Unexpected Windows job provenance")
            if job["run_attempt"] != attempt:
                continue
            require(lane not in seen, f"Duplicate Actions job for lane {lane}")
            seen.add(lane)
            if lane not in found:
                require(job["status"] == "completed" and job["conclusion"] == "success",
                        f"Most recent job must succeed for lane {lane}")
                found[lane] = attempt
        if set(found) == set(LANES):
            return found
    raise ValueError("Missing a successful Windows job for one or more lanes")


def verify(evidence, architecture, ctx, attempts):
    _, owners = plan()
    require(set(attempts) == set(LANES) and all(type(n) is int and 1 <= n <= ctx["attempt"] for n in attempts.values()),
            "Incorrect latest job attempts")
    require({p.name for p in evidence.iterdir()} == {f"java-regression-{lane}" for lane in LANES},
            "Missing or unexpected Windows lane artifact")
    combined = {}
    for lane in LANES:
        path = evidence / f"java-regression-{lane}"
        receipt = read(path / "receipt.json")
        expected = {**ctx, "attempt": attempts[lane], "lane": lane, "result": "success", "xml": xml_hashes(path)}
        allowed_files = set(expected["xml"]) | {"receipt.json"}
        if lane == "A":
            source = path / SOURCE_INVENTORY
            expected["sourcesSHA256"] = digest(source)
            expected["architecture"] = architecture_hashes(architecture / f"architecture-{ctx['run']}-{attempts[lane]}")
            methods = source_methods(source)
            validate_source_selectors(owners, methods)
            allowed_files.add(SOURCE_INVENTORY)
        require(receipt == expected and {p.name for p in path.iterdir()} == allowed_files,
                f"Wrong run, attempt, lane, plan or file fingerprints in lane {lane}")
        cases = stock["read_evidence"]([path], use_testcase_classname=True).cases
        require(not combined.keys() & cases.keys(), "Duplicate testcase across lanes")
        require(all(owner(owners, *key) == lane for key in cases), f"Wrong testcase ownership in lane {lane}")
        if lane == "A":
            expected_arch = {name.removesuffix(".java").replace("/", ".") for name in
                             stock["architecture_selectors"](CI / "java-architecture.txt")}
            require(expected_arch <= {suite for (suite, _), result in cases.items() if result == ("Passed", "")},
                    "Architecture suites are missing or failed in A")
        combined.update(cases)
    observed = {(suite, method_name(case)) for suite, case in combined}
    require(methods <= observed, f"Source test methods missing from regression: {sorted(methods - observed)[:10]}")
    require(observed <= methods, f"Test outputs without a source declaration: {sorted(observed - methods)[:10]}")
    known = {(suite, name) for suite, names in read(LEDGER).items() for name in names}
    require(known and known <= combined.keys(), f"Known testcase IDs missing: {sorted(known - combined.keys())[:10]}")
    stock["verify_skips"](combined, SKIPS)
    return {**stock["summary"](combined), "newIds": len(combined.keys() - known), "architectureFiles": 12}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("select").add_argument("lane", choices=LANES)
    commands.add_parser("inventory")
    stamp_args = commands.add_parser("stamp")
    stamp_args.add_argument("lane", choices=LANES)
    commands.add_parser("job-attempts").add_argument("output", type=Path)
    gate_args = commands.add_parser("gate")
    gate_args.add_argument("artifacts", type=Path)
    gate_args.add_argument("architecture", type=Path)
    gate_args.add_argument("--job-attempts", type=Path, required=True, help="Path to the per-lane Actions attempt record")
    args = parser.parse_args()
    selection = Path("target/java-regression-selection")
    try:
        if args.command == "select":
            select(args.lane, selection)
        elif args.command == "inventory":
            inventory(selection)
        elif args.command == "stamp":
            stamp(args.lane, Path("target/regression-tests"), Path("target/architecture"), selection)
        elif args.command == "job-attempts":
            ctx = context()
            # The workflow requires successful Windows jobs before collecting receipts.
            # Only reruns can use receipts from earlier attempts of the same run.
            if ctx["attempt"] == 1:
                attempts = dict.fromkeys(LANES, 1)
            else:
                attempts = latest_attempts(ctx["run"], ctx["attempt"])
            stock["write_json"](args.output, {"context": ctx, "lanes": attempts})
            print(f"architecture-{ctx['run']}-{attempts['A']}")
        else:
            ctx = context()
            record = read(args.job_attempts)
            require(record["context"] == ctx, "Actions job attempts belong to another run, attempt or checkout")
            attempts = record["lanes"]
            print(json.dumps(verify(args.artifacts, args.architecture, ctx, attempts)))
    except (KeyError, OSError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f"Java regression evidence: {error}\n")


if __name__ == "__main__":
    main()
