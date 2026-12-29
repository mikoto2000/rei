"""Build ordinary Java shard selections and verify all current-run evidence."""

import argparse
from contextlib import contextmanager
from datetime import datetime
from functools import partial
import hashlib
from http.client import HTTPException
import json
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import sys
from typing import NamedTuple
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener
from zipfile import BadZipFile, ZipFile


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
WORKFLOW_PATH = ".github/workflows/java.yml"
ARCHITECTURE_STEPS = ("Full regression", "Preserve architecture evidence",
                      "Record regression evidence", "Upload testcase evidence")


class Execution(NamedTuple):
    attempt: int
    job_id: int
    started: datetime
    completed: datetime
    status: str
    conclusion: str


class EvidenceMismatch(ValueError):
    """An evidence check failed with a diagnostic safe to display."""


class IncompleteInventory(EvidenceMismatch):
    pass


def require(condition, message):
    if not condition:
        raise EvidenceMismatch(message)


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


class RejectActionsRedirects(HTTPRedirectHandler):
    # Let urllib's default HTTP error handler report the original status without following Location.
    def http_error_302(self, request, response, code, message, headers):
        return None

    http_error_301 = http_error_303 = http_error_307 = http_error_308 = http_error_302


def actions_error(context, status, category, headers=None, *, detail=None):
    result = [context, f"HTTP {status}" if status is not None else "HTTP unavailable", category]
    if detail is not None:
        result.append(detail)
    if headers is not None:
        for header, label, pattern in (
            ("X-GitHub-Request-Id", "request-id", r"[0-9a-fA-F]{1,16}(?::[0-9a-fA-F]{1,16}){3,4}"),
            ("X-RateLimit-Remaining", "rate-remaining", r"0|[1-9][0-9]{0,11}"),
            ("X-RateLimit-Reset", "rate-reset", r"[1-9][0-9]{0,11}"),
            ("Retry-After", "retry-after", r"0|[1-9][0-9]{0,11}"),
        ):
            value = headers.get(header, "")
            if re.fullmatch(pattern, value):
                result.append(f"{label}={value}")
        if headers.get("X-Accepted-GitHub-Permissions", "").strip() == "actions=read":
            result.append("required-permissions=actions:read")
    return ValueError("; ".join(result))


def reject_json_constant(_value):
    raise ValueError("Invalid JSON constant")


def actions_http_category(error):
    status, headers = error.code, error.headers
    if status in (403, 429):
        if headers is not None and headers.get("X-RateLimit-Remaining") == "0":
            return "primary-rate-limit"
        # Inspect only GitHub's known error messages and emit a fixed category.
        message = ""
        try:
            payload = json.loads(error.read(4096), parse_constant=reject_json_constant)
            if isinstance(payload, dict) and isinstance(payload.get("message"), str):
                message = payload["message"].lower()
        except (HTTPException, OSError, ValueError, RecursionError):
            pass
        if message.startswith("you have exceeded a secondary rate limit"):
            return "secondary-rate-limit"
        if status == 429:
            return "too-many-requests"
        if message.rstrip(".") in {"resource not accessible by integration",
                                  "resource not accessible by personal access token"}:
            return "insufficient-permissions"
        return "forbidden-unknown"
    if 300 <= status < 400:
        return "unexpected-redirect"
    if 500 <= status < 600:
        return "server-error"
    return {401: "authentication-failed", 404: "not-found"}.get(status, "unexpected-status")


def actions_get(run, path):
    require(re.fullmatch(r"[1-9][0-9]*", run), "Invalid Actions API run ID")
    route = re.fullmatch(
        rf"{run}/(?:attempts/([1-9][0-9]*)(/jobs\?per_page=100)?|"
        rf"artifacts\?name=architecture-{run}-([1-9][0-9]*)&per_page=100)", path)
    require(route is not None, "Unexpected Actions API endpoint")
    attempt, jobs, producer = route.groups()
    endpoint = "artifacts" if producer else "jobs" if jobs else "attempt"
    context = f"Actions API endpoint={endpoint} run={run} attempt={attempt or producer}"
    repo = os.environ.get("GITHUB_REPOSITORY", "")
    require(re.fullmatch(r"[\w.-]+/[\w.-]+", repo, re.ASCII) and not {".", ".."}.intersection(repo.split("/")),
            "Invalid Actions repository")
    token = os.environ.get("ACTIONS_API_TOKEN", "")
    if not re.fullmatch(r"[A-Za-z0-9._~+/-]+=*", token):
        raise actions_error(f"{context} auth=none", None, "missing-or-invalid-token")
    context += " auth=bearer"
    request = Request(f"https://api.github.com/repos/{repo}/actions/runs/{path}", method="GET",
                      headers={"Accept": "application/vnd.github+json", "User-Agent": "rei-java-regression"})
    request.add_unredirected_header("Authorization", f"Bearer {token}")
    status, headers = None, None
    try:
        with build_opener(RejectActionsRedirects()).open(request, timeout=12) as response:
            status, headers = response.status, response.headers
            if status == 200:
                body = response.read()
    except HTTPError as error:
        with error:
            raise actions_error(context, error.code, actions_http_category(error), error.headers) from None
    except (HTTPException, OSError, ValueError) as error:
        reason = error.reason if isinstance(error, URLError) else error
        category = "timeout" if isinstance(reason, TimeoutError) else "transport-error"
        raise actions_error(context, status, category, headers) from None
    if status != 200:
        raise actions_error(context, status, "unexpected-status", headers)
    try:
        record = json.loads(body, parse_constant=reject_json_constant)
    except (ValueError, RecursionError):
        raise actions_error(context, status, "invalid-json", headers) from None
    if not isinstance(record, dict):
        raise actions_error(context, status, "invalid-json-object", headers)
    return record


@contextmanager
def validate_actions_evidence(endpoint, run, attempt):
    # The transport only returns a decoded record after an authenticated HTTP 200.
    context = f"Actions API endpoint={endpoint} run={run} attempt={attempt} auth=bearer"
    try:
        yield
    except EvidenceMismatch as error:
        category = "incomplete-inventory" if isinstance(error, IncompleteInventory) else "invalid-evidence"
        raise actions_error(context, 200, category, detail=str(error)) from None
    except (AttributeError, KeyError, TypeError, ValueError):
        raise actions_error(context, 200, "invalid-response-shape") from None


def complete_inventory(record, key):
    rows = record.get(key)
    total = record.get("total_count")
    if not (isinstance(rows, list) and type(total) is int and total == len(rows)):
        raise IncompleteInventory(f"Incomplete Actions {key} inventory")
    return rows


def timestamp(value, label):
    require(isinstance(value, str) and re.fullmatch(
        r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,6})?(?:Z|\+00:00)", value),
        f"Invalid UTC timestamp for {label}")
    try:
        return datetime.fromisoformat(value)
    except ValueError:
        raise EvidenceMismatch(f"Invalid UTC timestamp for {label}") from None


def attempt_start(record, run, sha, event, attempt, previous_start):
    require(type(record["id"]) is int and record["id"] == int(run)
            and type(record["run_attempt"]) is int and record["run_attempt"] == attempt
            and record["head_sha"] == sha and record["event"] == event and record["path"] == WORKFLOW_PATH,
            f"Unexpected Actions metadata for attempt {attempt}")
    start = timestamp(record["run_started_at"], f"attempt {attempt}")
    require(previous_start is None or previous_start < start, "Actions attempt starts must be strictly increasing")
    return start


def windows_jobs(jobs, run, sha, attempt, job_names):
    lanes, ids = set(), set()
    for job in jobs:
        name = job["name"]
        match = re.fullmatch(r"Windows regression \(([A-I])\)", name) if isinstance(name, str) else None
        label = f"{match[0] if match else 'job'}, attempt {attempt}"
        job_id = job["id"]
        shown_attempt = job["run_attempt"]
        require(type(job_id) is int and job_id > 0 and job_id not in ids,
                f"Invalid or duplicate Actions job ID for {label}")
        ids.add(job_id)
        require(job_names.setdefault(job_id, name) == name,
                f"Actions job ID {job_id} refers to different jobs: {label}")
        require(type(job["run_id"]) is int and job["run_id"] == int(run) and job["head_sha"] == sha
                and type(shown_attempt) is int and 1 <= shown_attempt <= attempt,
                f"Unexpected Actions job provenance for {label}")
        if not name.startswith("Windows regression"):
            continue
        require(match, f"Unexpected Windows job name for {label}")
        lane = match[1]
        require(lane not in lanes, f"Duplicate Actions job for lane {lane}, attempt {attempt}")
        lanes.add(lane)
        yield lane, job, label


def update_execution(previous, job, label, attempt, start, historical):
    started = None if job["started_at"] is None else timestamp(job["started_at"], f"{label} start")
    completed = None if job["completed_at"] is None else timestamp(job["completed_at"], f"{label} completion")
    shown_attempt = job["run_attempt"]
    status, conclusion = job["status"], job["conclusion"]

    if started is not None and started < start:
        # GitHub can relabel an inherited row with this attempt and a new job ID.
        require(previous is not None and shown_attempt >= previous.attempt
                and (started, completed, status, conclusion)
                == (previous.started, previous.completed, previous.status, previous.conclusion),
                f"Inherited job does not match its latest original execution for {label}")
        return previous, None

    require(shown_attempt == attempt, f"Execution attempt conflicts with job timestamps for {label}")
    observed_times = [time for time in (started, completed) if time is not None]
    require(all(time >= start for time in observed_times), f"Job timestamps cross an attempt boundary for {label}")
    require(status == "completed" and isinstance(conclusion, str) and conclusion,
            f"Windows job is unfinished for {label}")
    if started is None or completed is None:
        # An older failed job with incomplete timing can only be superseded by a proven new execution.
        require(historical and conclusion != "success", f"Missing job timestamps for {label}")
        return None, max(observed_times, default=None)
    require(started <= completed, f"Job completion precedes its start for {label}")
    return Execution(attempt, job["id"], started, completed, status, conclusion), completed


def latest_executions(run, current, sha, event, get):
    latest = {}
    job_names, job_attempts = {}, {}
    architecture_steps = None
    previous_start = None
    latest_job_time = None
    for attempt in range(1, current + 1):
        path = f"{run}/attempts/{attempt}"
        record = get(path)
        with validate_actions_evidence("attempt", run, attempt):
            start = attempt_start(record, run, sha, event, attempt, previous_start)
        # The next attempt's start establishes the upper time bound for the previous job list.
        if latest_job_time is not None:
            with validate_actions_evidence("jobs", run, attempt - 1):
                require(latest_job_time < start, "Job timestamps cross an attempt boundary")
        previous_start, latest_job_time = start, None

        record = get(f"{path}/jobs?per_page=100")
        with validate_actions_evidence("jobs", run, attempt):
            jobs = complete_inventory(record, "jobs")
            for lane, job, label in windows_jobs(jobs, run, sha, attempt, job_names):
                execution, job_time = update_execution(latest.get(lane), job, label, attempt, start, attempt < current)
                if job_time is not None and (latest_job_time is None or latest_job_time < job_time):
                    latest_job_time = job_time
                # Bind aliases to the attempt that executed the job, even if this row has a newer run_attempt.
                original_attempt = execution.attempt if execution is not None else attempt
                job_id = job["id"]
                require(job_attempts.setdefault(job_id, original_attempt) == original_attempt,
                        f"Actions job ID {job_id} refers to different executions: {label}")
                latest[lane] = execution
                if lane == "A" and execution is not None and execution.attempt == attempt:
                    architecture_steps = job.get("steps")
    for lane in LANES:
        execution = latest.get(lane)
        with validate_actions_evidence("jobs", run, execution.attempt if execution is not None else current):
            require(execution is not None, f"Missing proven Windows execution for lane {lane}")
            conclusion = execution.conclusion if execution.conclusion in {
                "action_required", "cancelled", "failure", "neutral", "skipped", "stale", "startup_failure",
                "success", "timed_out",
            } else "unknown conclusion"
            require(execution.conclusion == "success", f"Most recent Windows execution failed for lane {lane}: "
                    f"attempt {execution.attempt}, {conclusion}")
    with validate_actions_evidence("jobs", run, latest["A"].attempt):
        require(isinstance(architecture_steps, list), "Missing steps for the original lane A job")
        for name in ARCHITECTURE_STEPS:
            steps = [step for step in architecture_steps if step["name"] == name]
            require(len(steps) == 1 and steps[0]["status"] == "completed" and steps[0]["conclusion"] == "success",
                    f"Expected one successful '{name}' step in original lane A job {latest['A'].job_id}")
    return latest


def architecture_name(run, attempt):
    return f"architecture-{run}-{attempt}"


def architecture_artifact(record, name, run, sha, execution):
    artifacts = complete_inventory(record, "artifacts")
    require(len(artifacts) == 1 and artifacts[0]["name"] == name,
            f"Expected exactly one Actions artifact named {name}")
    artifact = artifacts[0]
    require(artifact["expired"] is False, f"Architecture artifact has expired: {name}")
    workflow_run = artifact["workflow_run"]
    artifact_id = artifact["id"]
    require(type(artifact_id) is int and 0 < artifact_id < 2**53
            and type(workflow_run["id"]) is int and workflow_run["id"] == int(run)
            and workflow_run["head_sha"] == sha, f"Unexpected Architecture artifact provenance: {name}")
    archive_digest = artifact["digest"]
    require(isinstance(archive_digest, str) and re.fullmatch(r"sha256:[a-f0-9]{64}", archive_digest),
            f"Missing or invalid Architecture ZIP digest: {name}")
    created = timestamp(artifact["created_at"], f"artifact {name}")
    require(execution.started <= created <= execution.completed,
            f"Architecture artifact was created outside original lane A job {execution.job_id}: {name}")
    return {"id": artifact_id, "name": name, "digest": archive_digest}


def resolve_download(evidence, ctx, get=None):
    run, current = ctx["run"], ctx["attempt"]
    # The workflow already requires successful Windows and POSIX jobs. Attempt 1 has no inherited jobs.
    if current == 1:
        attempts = dict.fromkeys(LANES, 1)
    else:
        sha, event = os.environ["ACTIONS_HEAD_SHA"], os.environ["GITHUB_EVENT_NAME"]
        require(re.fullmatch(r"[a-f0-9]{40}", sha) and event in {"pull_request", "push"}
                and (event != "push" or sha == ctx["sha"]), "Invalid Actions REST context")
        if get is None:
            get = partial(actions_get, run)
        executions = latest_executions(run, current, sha, event, get)
        attempts = {lane: execution.attempt for lane, execution in executions.items()}

    name = architecture_name(run, attempts["A"])
    receipt = read(evidence / "java-regression-A" / "receipt.json")
    expected = {**ctx, "lane": "A", "attempt": attempts["A"], "result": "success"}
    require(type(receipt.get("attempt")) is int and all(receipt.get(k) == v for k, v in expected.items()),
            f"Lane A receipt does not match its successful execution for {name}")

    if current == 1:
        return attempts, None

    query = urlencode({"name": name, "per_page": 100})
    original = executions["A"]
    record = get(f"{run}/artifacts?{query}")
    with validate_actions_evidence("artifacts", run, original.attempt):
        artifact = architecture_artifact(record, name, run, sha, original)
    print(f"Selected {name} (artifact ID {artifact['id']}) from original lane A job {original.job_id}, "
          f"attempt {original.attempt}")
    return attempts, artifact


def unpack_architecture(downloads, target, artifact):
    require(isinstance(artifact, dict) and artifact.get("name") == target.name
            and type(artifact.get("id")) is int and 0 < artifact["id"] < 2**53
            and isinstance(artifact.get("digest"), str), "Missing or invalid selected Architecture artifact")
    artifact_id = str(artifact["id"])
    # The downloader filters by artifact ID and saves the raw response under its actual filename.
    require(downloads is not None and downloads.is_dir() and not downloads.is_symlink()
            and {path.name for path in downloads.iterdir()} == {artifact_id},
            f"Expected Architecture download for artifact ID {artifact_id}")
    directory = downloads / artifact_id
    filename = target.name + ".zip"
    require(directory.is_dir() and not directory.is_symlink()
            and {path.name for path in directory.iterdir()} == {filename},
            f"Expected downloaded Architecture ZIP named {filename} for artifact ID {artifact_id}")
    archive_path = directory / filename
    require(archive_path.is_file() and not archive_path.is_symlink(), f"Expected a regular ZIP file: {filename}")
    with archive_path.open("rb") as stream:
        actual_digest = "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()
        require(actual_digest == artifact["digest"], f"Downloaded Architecture ZIP digest differs for {filename}")
        stream.seek(0)
        with ZipFile(stream) as archive:
            names = archive.namelist()
            require(len(names) == len(ARCHITECTURE_FILES) and set(names) == ARCHITECTURE_FILES,
                    "Expected only the 12 Architecture files in the selected ZIP")
            target.mkdir(parents=True, exist_ok=False)
            for name in names:
                with archive.open(name) as source, (target / name).open("xb") as output:
                    shutil.copyfileobj(source, output)
    print(f"Verified downloaded Architecture ZIP {filename} (artifact ID {artifact_id}, {actual_digest})")


def validate_attempts(ctx, attempts):
    require(set(attempts) == set(LANES) and all(type(n) is int and 1 <= n <= ctx["attempt"] for n in attempts.values()),
            "Incorrect latest job attempts")


def verify_record(evidence, architecture, ctx, record, downloads):
    require(record["context"] == ctx, "Actions job attempts belong to another run, attempt or checkout")
    attempts = record["lanes"]
    if ctx["attempt"] > 1:
        validate_attempts(ctx, attempts)
        target = architecture / architecture_name(ctx["run"], attempts["A"])
        unpack_architecture(downloads, target, record.get("architecture"))
    return verify(evidence, architecture, ctx, attempts)


def verify(evidence, architecture, ctx, attempts):
    _, owners = plan()
    validate_attempts(ctx, attempts)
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
            expected["architecture"] = architecture_hashes(architecture / architecture_name(ctx["run"], attempts[lane]))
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
    attempts_args = commands.add_parser("job-attempts")
    attempts_args.add_argument("artifacts", type=Path)
    attempts_args.add_argument("output", type=Path)
    gate_args = commands.add_parser("gate")
    gate_args.add_argument("artifacts", type=Path)
    gate_args.add_argument("architecture", type=Path)
    gate_args.add_argument("--job-attempts", type=Path, required=True, help="Path to the per-lane Actions attempt record")
    gate_args.add_argument("--architecture-downloads", type=Path, help="Raw Architecture ZIP downloads on reruns")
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
            attempts, artifact = resolve_download(args.artifacts, ctx)
            record = {"context": ctx, "lanes": attempts}
            outputs = {"architecture": architecture_name(ctx["run"], attempts["A"])}
            if artifact is not None:
                record["architecture"] = artifact
                outputs["artifact-id"] = artifact["id"]
            stock["write_json"](args.output, record)
            with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
                output.writelines(f"{key}={value}\n" for key, value in outputs.items())
        else:
            ctx = context()
            print(json.dumps(verify_record(args.artifacts, args.architecture, ctx, read(args.job_attempts),
                                           args.architecture_downloads)))
    except (AttributeError, BadZipFile, KeyError, OSError, TypeError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f"Java regression evidence: {error}\n")


if __name__ == "__main__":
    main()
