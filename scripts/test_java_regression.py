"""Offline tests for Java regression rerun selection and evidence verification."""

from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime, timedelta, timezone
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile


SCRIPT = Path(__file__).with_name("java-regression.py")
AGGREGATION = runpy.run_path(str(SCRIPT))
MAIN = AGGREGATION["main"]
LANES = AGGREGATION["LANES"]
RUN, CHECKOUT, PR_HEAD = "123", "a" * 40, "b" * 40
START = datetime(2026, 12, 29, tzinfo=timezone.utc)


def time_at(attempt, seconds=0):
    return (START + timedelta(hours=attempt - 1, seconds=seconds)).isoformat().replace("+00:00", "Z")


def inventory(key, items):
    return {"total_count": len(items), key: items}


class History:
    def __init__(self, *executed, inherited="relabelled", event="pull_request"):
        self.sha = PR_HEAD if event == "pull_request" else CHECKOUT
        self.records = {}
        self.queries = []
        self.artifacts = []
        latest = {}
        for attempt, lanes in enumerate(executed, 1):
            prefix = f"{RUN}/attempts/{attempt}"
            self.records[prefix] = {
                "id": int(RUN), "run_attempt": attempt, "head_sha": self.sha, "event": event,
                "path": AGGREGATION["WORKFLOW_PATH"], "run_started_at": time_at(attempt),
            }
            jobs = []
            for lane in LANES:
                job_id = attempt * 100 + ord(lane)
                if lane in lanes:
                    steps = [{"name": name, "status": "completed", "conclusion": "success"}
                             for name in AGGREGATION["ARCHITECTURE_STEPS"]] if lane == "A" else []
                    latest[lane] = {
                        "id": job_id, "name": f"Windows regression ({lane})", "run_id": int(RUN),
                        "head_sha": self.sha, "run_attempt": attempt, "status": "completed",
                        "conclusion": "success", "started_at": time_at(attempt, 5),
                        "completed_at": time_at(attempt, 120), "steps": steps,
                    }
                    jobs.append(latest[lane])
                elif lane in latest and inherited != "omitted":
                    view = dict(latest[lane])
                    if inherited == "relabelled":
                        view.update(id=job_id, run_attempt=attempt)
                    jobs.append(view)
            self.records[f"{prefix}/jobs?per_page=100"] = inventory("jobs", jobs)
            if "A" in lanes:
                self.artifacts.append({
                    "name": f"architecture-{RUN}-{attempt}", "id": 1000 + attempt, "expired": False,
                    "workflow_run": {"id": int(RUN), "head_sha": self.sha},
                    "created_at": time_at(attempt, 115), "digest": "sha256:" + "c" * 64,
                })

    def jobs(self, attempt):
        return self.records[f"{RUN}/attempts/{attempt}/jobs?per_page=100"]["jobs"]

    def job(self, attempt, lane):
        return next(job for job in self.jobs(attempt) if job["name"] == f"Windows regression ({lane})")

    def get(self, path):
        self.queries.append(path)
        if urlsplit(path).path == f"{RUN}/artifacts":
            name, = parse_qs(urlsplit(path).query)["name"]
            return inventory("artifacts", [item for item in self.artifacts if item["name"] == name])
        return self.records[path]


class DownloadSelectionTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(TemporaryDirectory()))
        self.ctx = {"sha": CHECKOUT, "run": RUN, "attempt": 2, "planSHA256": "d" * 64}
        self.env = self.enterContext(patch.dict(os.environ, {
            "ACTIONS_HEAD_SHA": PR_HEAD, "GITHUB_EVENT_NAME": "pull_request",
            "GITHUB_OUTPUT": str(self.root / "outputs"), "GITHUB_REPOSITORY": "owner/repo",
        }))
        self.enterContext(redirect_stdout(io.StringIO()))
        self.receipt = self.root / "java-regression-A" / "receipt.json"
        self.receipt.parent.mkdir()

    def write_receipt(self, attempt):
        receipt = {**self.ctx, "lane": "A", "result": "success", "attempt": attempt}
        self.receipt.write_text(json.dumps(receipt), encoding="utf-8")

    def run_command(self, history):
        self.attempt_file = self.root / "attempts.json"
        argv = [str(SCRIPT), "job-attempts", str(self.root), str(self.attempt_file)]
        with patch.object(sys, "argv", argv), patch.dict(MAIN.__globals__, {
            "context": lambda: self.ctx,
            "resolve_download": lambda evidence, ctx: AGGREGATION["resolve_download"](evidence, ctx, history.get),
        }):
            MAIN()

    def check_selection(self, history, expected, artifact_attempt):
        attempts, artifact = AGGREGATION["resolve_download"](self.root, self.ctx, history.get)
        name = f"architecture-{RUN}-{artifact_attempt}"
        self.assertEqual(attempts, {**dict.fromkeys(LANES, 1), **expected})
        self.assertEqual(artifact, {"name": name, "id": 1000 + artifact_attempt, "digest": "sha256:" + "c" * 64})
        self.assertEqual(history.queries[-1], f"{RUN}/artifacts?name={name}&per_page=100")

    def test_first_attempt_uses_checkout_receipt_and_no_api(self):
        self.ctx["attempt"] = 1
        self.write_receipt(1)
        for event, sha in (("pull_request", PR_HEAD), ("push", CHECKOUT)):
            with self.subTest(event=event):
                self.env.update(GITHUB_EVENT_NAME=event, ACTIONS_HEAD_SHA=sha)
                api = History()
                self.assertEqual(AGGREGATION["resolve_download"](self.root, self.ctx, api.get),
                                 (dict.fromkeys(LANES, 1), None))
                self.assertEqual(api.queries, [])

    def test_non_generator_rerun_handles_inherited_rows(self):
        self.write_receipt(1)
        for inherited in ("relabelled", "original", "omitted"):
            with self.subTest(inherited=inherited):
                history = History(LANES, "D", inherited=inherited)
                history.job(1, "D")["conclusion"] = "cancelled"
                self.check_selection(history, {"D": 2}, 1)

    def test_generator_rerun_uses_new_artifact_even_if_old_one_exists(self):
        self.write_receipt(2)
        self.check_selection(History(LANES, "A"), {"A": 2}, 2)

    def test_push_rerun_uses_checkout_sha_for_rest(self):
        self.env.update(GITHUB_EVENT_NAME="push", ACTIONS_HEAD_SHA=CHECKOUT)
        self.write_receipt(1)
        self.check_selection(History(LANES, "D", event="push"), {"D": 2}, 1)

    def test_multiple_reruns_then_only_aggregate_rerun(self):
        self.write_receipt(3)
        for runs in ((LANES, "D", "AF", "D"), (LANES, "D", "AF", "D", "")):
            with self.subTest(runs=runs):
                self.ctx["attempt"] = len(runs)
                self.check_selection(History(*runs), {"A": 3, "D": 4, "F": 3}, 3)

    def test_same_execution_can_repeat_an_original_or_an_alias_id(self):
        self.ctx["attempt"] = 3
        self.write_receipt(1)
        history = History(LANES, "D", "F")
        history.job(2, "B")["id"] = history.job(1, "B")["id"]
        history.job(3, "B")["id"] = history.job(1, "B")["id"]
        history.job(3, "A")["id"] = history.job(2, "A")["id"]
        self.check_selection(history, {"D": 2, "F": 3}, 1)

    def test_rejects_a_job_id_reused_for_a_new_execution(self):
        self.ctx["attempt"] = 3
        self.write_receipt(3)
        for previous in (1, 2):
            with self.subTest(previous=previous):
                history = History(LANES, "D", "A")
                history.job(3, "A")["id"] = history.job(previous, "A")["id"]
                with self.assertRaisesRegex(ValueError, "job ID .* refers to different executions"):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_rejects_a_job_id_reused_by_another_lane_or_unrelated_job(self):
        self.write_receipt(1)
        for other_job_name in ("Windows regression (F)", "POSIX regression"):
            with self.subTest(other_job_name=other_job_name):
                history = History(LANES, "D")
                other_job = history.job(1, "F")
                other_job["name"] = other_job_name
                history.job(2, "A")["id"] = other_job["id"]
                with self.assertRaisesRegex(ValueError, "job ID .* refers to different jobs"):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_historical_failed_job_without_start_must_be_superseded(self):
        self.write_receipt(1)
        history = History(LANES, "D", inherited="omitted")
        history.job(1, "D").update(started_at=None, conclusion="cancelled")
        self.check_selection(history, {"D": 2}, 1)
        history.jobs(2).clear()
        history.records[f"{RUN}/attempts/2/jobs?per_page=100"]["total_count"] = 0
        with self.assertRaisesRegex(ValueError, "Missing proven Windows execution for lane D"):
            AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_latest_failure_never_falls_back(self):
        self.write_receipt(1)
        self.ctx["attempt"] = 4
        for lane in ("D", "A"):
            for conclusion in ("failure", "cancelled", "timed_out", "skipped"):
                with self.subTest(lane=lane, conclusion=conclusion):
                    history = History(LANES, "D", "AF", lane)
                    history.job(4, lane)["conclusion"] = conclusion
                    with self.assertRaisesRegex(ValueError, f"lane {lane}: attempt 4, {conclusion}"):
                        AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_bad_attempt_metadata(self):
        self.write_receipt(1)
        for field, value, message in (
            ("id", 999, "metadata"), ("run_attempt", 1, "metadata"), ("head_sha", CHECKOUT, "metadata"),
            ("event", "push", "metadata"), ("path", ".github/workflows/other.yml", "metadata"),
            ("run_started_at", time_at(1), "strictly increasing"),
            ("run_started_at", "2026-12-29T00:00:00", "Invalid UTC timestamp"),
        ):
            with self.subTest(field=field):
                history = History(LANES, "D")
                history.records[f"{RUN}/attempts/2"][field] = value
                with self.assertRaisesRegex(ValueError, message):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_bad_job_rows(self):
        self.write_receipt(1)
        for lane, changes, message in (
            ("A", {"run_id": 500}, "provenance"), ("A", {"head_sha": CHECKOUT}, "provenance"),
            ("A", {"name": "Windows regression (Z)"}, "Unexpected Windows job name"),
            ("A", {"completed_at": time_at(1, 119)}, "does not match"),
            ("A", {"conclusion": "failure"}, "does not match"),
            ("D", {"run_attempt": 1}, "conflicts with job timestamps"),
            ("D", {"status": "in_progress", "conclusion": None}, "unfinished"),
            ("D", {"completed_at": None}, "Missing job timestamps"),
            ("D", {"completed_at": time_at(2, 1)}, "completion precedes"),
            ("D", {"started_at": "invalid"}, "Invalid UTC timestamp"),
        ):
            with self.subTest(lane=lane, changes=changes):
                history = History(LANES, "D")
                history.job(2, lane).update(changes)
                with self.assertRaisesRegex(ValueError, message):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_job_must_finish_before_the_next_attempt_start(self):
        self.write_receipt(1)
        history = History(LANES, "D")
        history.job(1, "D")["completed_at"] = time_at(2)
        with self.assertRaisesRegex(ValueError, "cross an attempt boundary"):
            AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_inherited_job_requires_the_latest_original(self):
        self.write_receipt(1)
        history = History(LANES[1:], "D")
        history.jobs(2).append(History(LANES, "D").job(2, "A"))
        history.records[f"{RUN}/attempts/2/jobs?per_page=100"]["total_count"] += 1
        with self.assertRaisesRegex(ValueError, "does not match its latest original execution"):
            AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

        self.ctx["attempt"] = 3
        history = History(LANES, "D", "A")
        history.job(3, "D").update(started_at=time_at(1, 5), completed_at=time_at(1, 120))
        with self.assertRaisesRegex(ValueError, "does not match its latest original execution"):
            AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_missing_lane_incomplete_page_and_duplicate_lane(self):
        self.write_receipt(1)
        prefix = f"{RUN}/attempts/2/jobs?per_page=100"
        for message, jobs in (
            ("Missing proven Windows execution for lane A", History(LANES[1:], "D")),
            ("Incomplete Actions jobs inventory", History(LANES, "D")),
            ("Duplicate Actions job for lane D", History(LANES, "D")),
        ):
            with self.subTest(message=message):
                if message.startswith("Incomplete"):
                    jobs.records[prefix]["total_count"] += 1
                if message.startswith("Duplicate"):
                    jobs.jobs(2).append({**jobs.job(2, "D"), "id": 999})
                    jobs.records[prefix]["total_count"] += 1
                with self.assertRaisesRegex(ValueError, message):
                    AGGREGATION["resolve_download"](self.root, self.ctx, jobs.get)

    def test_checks_steps_on_the_original_a_job(self):
        self.write_receipt(1)
        for name in AGGREGATION["ARCHITECTURE_STEPS"]:
            with self.subTest(step=name):
                history = History(LANES, "D")
                steps = history.job(1, "A")["steps"]
                history.job(2, "A")["steps"] = [dict(step) for step in steps]
                next(step for step in steps if step["name"] == name)["conclusion"] = "failure"
                with self.assertRaisesRegex(ValueError, name):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_wrong_receipt_rejected_before_artifact_lookup(self):
        for field, value in (("attempt", 1), ("attempt", True), ("run", "999"), ("sha", PR_HEAD),
                             ("lane", "D"), ("result", "failure"), ("planSHA256", "incorrect")):
            with self.subTest(field=field, value=value):
                receipt = {**self.ctx, "lane": "A", "result": "success", field: value}
                self.receipt.write_text(json.dumps(receipt), encoding="utf-8")
                history = History(LANES, "A")
                with self.assertRaisesRegex(ValueError, "Lane A receipt"):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)
                self.assertFalse(any("/artifacts?" in path for path in history.queries))

    def test_rejects_missing_or_ambiguous_selected_artifact(self):
        self.write_receipt(2)
        for duplicate in (False, True):
            with self.subTest(duplicate=duplicate):
                history = History(LANES, "A")
                if duplicate:
                    history.artifacts.append({**history.artifacts[-1], "id": 999})
                else:
                    history.artifacts.pop()
                with self.assertRaisesRegex(ValueError, f"exactly one Actions artifact named architecture-{RUN}-2"):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_rejects_wrong_artifact_metadata(self):
        self.write_receipt(2)
        for changes, message in (
            ({"expired": True}, "has expired"), ({"id": 0}, "provenance"),
            ({"workflow_run": {"id": int(RUN), "head_sha": CHECKOUT}}, "provenance"),
            ({"workflow_run": {"id": 999, "head_sha": PR_HEAD}}, "provenance"),
            ({"created_at": time_at(1, 115)}, "outside original lane A job"),
            ({"created_at": time_at(2, 125)}, "outside original lane A job"),
            ({"digest": None}, "invalid Architecture ZIP digest"),
        ):
            with self.subTest(changes=changes):
                history = History(LANES, "A")
                history.artifacts[-1].update(changes)
                with self.assertRaisesRegex(ValueError, message):
                    AGGREGATION["resolve_download"](self.root, self.ctx, history.get)

    def test_rejects_wrong_artifact_name_and_incomplete_artifact_page(self):
        history = History(LANES, "A")
        run, name = RUN, f"architecture-{RUN}-2"
        execution = AGGREGATION["Execution"](2, 42, START, START, "completed", "success")
        for record, message in ((inventory("artifacts", history.artifacts[:1]), "exactly one"),
                                ({"artifacts": history.artifacts[1:], "total_count": 2}, "Incomplete")):
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                AGGREGATION["architecture_artifact"](record, name, run, PR_HEAD, execution)

    def test_api_http_error_and_timeout_report_endpoint(self):
        path = f"{RUN}/attempts/1/jobs?per_page=100"
        for error, message in ((HTTPError("", 403, "Forbidden", None, None), "HTTP 403"),
                               (HTTPError("", 404, "Not Found", None, None), "HTTP 404"),
                               (TimeoutError("timed out"), "timed out")):
            with self.subTest(error=error), patch.dict(MAIN.__globals__, {"urlopen": Mock(side_effect=error)}):
                with self.assertRaisesRegex(ValueError, f"attempts/1/jobs.*{message}"):
                    AGGREGATION["actions_get"](path)

    def test_command_writes_record_and_outputs_only_after_resolution(self):
        self.write_receipt(1)
        history = History(LANES, "D")
        history.artifacts[0]["expired"] = True
        stderr = io.StringIO()
        with redirect_stderr(stderr), self.assertRaises(SystemExit) as error:
            self.run_command(history)
        self.assertEqual(error.exception.code, 1)
        self.assertIn("Architecture artifact has expired", stderr.getvalue())
        self.assertFalse(self.attempt_file.exists())
        output = self.root / "outputs"
        self.assertFalse(output.exists())

        history.artifacts[0]["expired"] = False
        self.run_command(history)
        self.assertEqual(json.loads(self.attempt_file.read_text(encoding="utf-8")),
                         {"context": self.ctx, "lanes": {**dict.fromkeys(LANES, 1), "D": 2},
                          "architecture": {"id": 1001, "name": f"architecture-{RUN}-1", "digest": "sha256:" + "c" * 64}})
        self.assertEqual(output.read_text(encoding="utf-8"), f"architecture=architecture-{RUN}-1\nartifact-id=1001\n")

    def test_first_attempt_command_only_outputs_the_exact_name(self):
        self.ctx["attempt"] = 1
        self.write_receipt(1)
        history = History()
        self.run_command(history)
        self.assertEqual(history.queries, [])
        self.assertEqual(json.loads(self.attempt_file.read_text(encoding="utf-8")),
                         {"context": self.ctx, "lanes": dict.fromkeys(LANES, 1)})
        self.assertEqual((self.root / "outputs").read_text(encoding="utf-8"), f"architecture=architecture-{RUN}-1\n")


class CoverageGateTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(TemporaryDirectory()))
        self.evidence = self.root / "evidence"
        self.reports = self.root / "architecture"
        self.ctx = {"sha": CHECKOUT, "run": RUN, "attempt": 3, "planSHA256": "d" * 64}
        self.attempts = {**dict.fromkeys(LANES, 1), "A": 2, "D": 3}
        self.architecture = self.reports / f"architecture-{RUN}-2"
        self.architecture.mkdir(parents=True)
        for name in AGGREGATION["ARCHITECTURE_FILES"]:
            (self.architecture / name).write_text(name, encoding="utf-8")
        self.suites = {lane: [f"fixture.Lane{lane}Test"] for lane in LANES}
        selectors = AGGREGATION["stock"]["architecture_selectors"](AGGREGATION["CI"] / "java-architecture.txt")
        self.suites["A"] += sorted(selector.removesuffix(".java").replace("/", ".") for selector in selectors)
        owners = {AGGREGATION["class_selector"](suite): lane for lane, suites in self.suites.items() if lane != "B"
                  for suite in suites}
        self.ledger = self.root / "known.json"
        self.ledger.write_text(json.dumps({suite: ["works"] for suites in self.suites.values() for suite in suites}),
                               encoding="utf-8")
        self.skips = self.root / "skips.json"
        self.skips.write_text(json.dumps([{"Suite": self.suites["B"][0], "Method": "works", "Reason": "fixture"}]),
                              encoding="utf-8")
        self.enterContext(patch.dict(AGGREGATION["verify"].__globals__, {
            "plan": lambda: ({}, owners), "LEDGER": self.ledger, "SKIPS": self.skips,
        }))
        source = [f"{suite}\tworks\tTest\n" for suites in self.suites.values() for suite in suites]
        for lane, suites in self.suites.items():
            self.shard(lane).mkdir(parents=True)
            for suite in suites:
                self.write_suite(lane, suite, skipped="fixture" if lane == "B" else None)
            if lane == "A":
                self.source_path().write_text("".join(source), encoding="utf-8")
            self.stamp(lane)

    def shard(self, lane):
        return self.evidence / f"java-regression-{lane}"

    def source_path(self):
        return self.shard("A") / AGGREGATION["SOURCE_INVENTORY"]

    def write_suite(self, lane, suite, method="works", skipped=None, failed=False, filename=None):
        xml = ET.Element("testsuite", name=suite, tests="1", time="0", errors="0",
                         failures=str(int(failed)), skipped=str(int(skipped is not None)))
        case = ET.SubElement(xml, "testcase", classname=suite, name=method, time="0")
        if skipped is not None:
            ET.SubElement(case, "skipped", message=skipped)
        if failed:
            ET.SubElement(case, "failure")
        path = self.shard(lane) / f"TEST-{filename or suite}.xml"
        ET.ElementTree(xml).write(path, encoding="utf-8")

    def stamp(self, lane):
        path = self.shard(lane)
        receipt = {**self.ctx, "lane": lane, "result": "success", "attempt": self.attempts[lane],
                   "xml": AGGREGATION["xml_hashes"](path)}
        if lane == "A":
            receipt.update(architecture=AGGREGATION["architecture_hashes"](self.architecture),
                           sourcesSHA256=AGGREGATION["digest"](self.source_path()))
        (path / "receipt.json").write_text(json.dumps(receipt), encoding="utf-8")

    def verify(self):
        return AGGREGATION["verify"](self.evidence, self.reports, self.ctx, self.attempts)

    def zip_bytes(self, compression=ZIP_DEFLATED, extra=None):
        memory = io.BytesIO()
        with ZipFile(memory, "w", compression=compression) as archive:
            for path in sorted(self.architecture.iterdir()):
                archive.writestr(path.name, path.read_bytes())
            if extra is not None:
                archive.writestr(extra, b"unexpected")
        return memory.getvalue()

    def resolve_zip(self, official, *, redirect_to_old_id=False):
        history = History(LANES, "A", "D")
        old, selected = history.artifacts
        selected["digest"] = "sha256:" + hashlib.sha256(official).hexdigest()
        if redirect_to_old_id:
            selected["id"] = old["id"]
        with patch.dict(os.environ, ACTIONS_HEAD_SHA=PR_HEAD, GITHUB_EVENT_NAME="pull_request"), \
                redirect_stdout(io.StringIO()):
            attempts, artifact = AGGREGATION["resolve_download"](self.evidence, self.ctx, history.get)
        return {"context": self.ctx, "lanes": attempts, "architecture": artifact}

    def gate_zip(self, record, downloaded=None, *, downloaded_id=None, downloaded_name=None):
        downloads = self.root / "downloads"
        if downloaded is not None:
            selected = record["architecture"]
            directory = downloads / str(downloaded_id if downloaded_id is not None else selected["id"])
            directory.mkdir(parents=True)
            name = downloaded_name if downloaded_name is not None else selected["name"]
            (directory / (name + ".zip")).write_bytes(downloaded)
        self.architecture.rename(self.root / "producer-architecture")
        with redirect_stdout(io.StringIO()):
            return AGGREGATION["verify_record"](self.evidence, self.reports, self.ctx, record, downloads)

    def test_gate_accepts_the_selected_raw_zip_and_checks_receipt_contents(self):
        official = self.zip_bytes()
        record = self.resolve_zip(official)
        self.assertEqual(self.gate_zip(record, official), self.verify())

    def test_gate_rejects_a_zip_downloaded_under_the_wrong_id(self):
        official = self.zip_bytes()
        record = self.resolve_zip(official)
        with self.assertRaisesRegex(ValueError, "Expected Architecture download for artifact ID 1002"):
            self.gate_zip(record, official, downloaded_id=1001)
        self.assertFalse(self.architecture.exists())

    def test_gate_rejects_misdirected_id_even_if_raw_bytes_match(self):
        official = self.zip_bytes()
        record = self.resolve_zip(official, redirect_to_old_id=True)
        with self.assertRaisesRegex(ValueError, f"Expected downloaded Architecture ZIP named architecture-{RUN}-2"):
            self.gate_zip(record, official, downloaded_name=f"architecture-{RUN}-1")
        self.assertFalse(self.architecture.exists())

    def test_gate_rejects_old_zip_with_identical_files_and_expected_filename(self):
        official = self.zip_bytes()
        prior = self.zip_bytes(ZIP_STORED)
        self.assertNotEqual(official, prior)
        record = self.resolve_zip(official, redirect_to_old_id=True)
        with self.assertRaisesRegex(ValueError, "Downloaded Architecture ZIP digest differs"):
            self.gate_zip(record, prior)
        self.assertFalse(self.architecture.exists())

    def test_gate_requires_raw_zip_on_rerun_even_with_preextracted_reports(self):
        record = self.resolve_zip(self.zip_bytes())
        with self.assertRaisesRegex(ValueError, "Expected Architecture download for artifact ID 1002"):
            AGGREGATION["verify_record"](self.evidence, self.reports, self.ctx, record, None)

    def test_gate_rejects_selected_zip_with_unexpected_members(self):
        official = self.zip_bytes(extra="nested/unexpected.txt")
        record = self.resolve_zip(official)
        with self.assertRaisesRegex(ValueError, "Expected only the 12 Architecture files in the selected ZIP"):
            self.gate_zip(record, official)
        self.assertFalse(self.architecture.exists())

    def test_gate_accepts_mixed_attempts_and_architecture_from_a(self):
        self.assertEqual({k: v for k, v in self.verify().items() if k != "sha256"},
                         {"testCases": 12, "skipped": 1, "newIds": 0, "architectureFiles": 12})

    def test_gate_does_not_use_an_older_architecture_directory(self):
        self.architecture.rename(self.reports / f"architecture-{RUN}-1")
        with self.assertRaisesRegex(ValueError, "Expected the 12 Architecture artifacts"):
            self.verify()

    def test_gate_rejects_architecture_file_set_and_digest_changes(self):
        path = self.architecture / "classes.tsv"
        original = path.read_bytes()
        path.unlink()
        with self.assertRaisesRegex(ValueError, "Expected the 12 Architecture artifacts"):
            self.verify()
        path.write_bytes(original)
        extra = self.architecture / "extra.txt"
        extra.touch()
        with self.assertRaisesRegex(ValueError, "Expected the 12 Architecture artifacts"):
            self.verify()
        extra.unlink()
        path.write_bytes(original + b"changed")
        with self.assertRaisesRegex(ValueError, "file fingerprints in lane A"):
            self.verify()

    def test_gate_rejects_stale_lane_receipt(self):
        path = self.shard("D") / "receipt.json"
        receipt = json.loads(path.read_text(encoding="utf-8"))
        path.write_text(json.dumps({**receipt, "attempt": 1}), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "attempt, lane, plan or file fingerprints in lane D"):
            self.verify()

    def test_gate_rejects_duplicate_testcase_across_lanes(self):
        self.write_suite("C", self.suites["B"][0])
        self.stamp("C")
        with self.assertRaisesRegex(ValueError, "Duplicate testcase across lanes"):
            self.verify()

    def test_gate_rejects_wrong_testcase_ownership(self):
        self.write_suite("B", self.suites["C"][0])
        self.stamp("B")
        with self.assertRaisesRegex(ValueError, "Wrong testcase ownership in lane B"):
            self.verify()

    def test_gate_rejects_xml_failure(self):
        self.write_suite("D", self.suites["D"][0], failed=True)
        self.stamp("D")
        with self.assertRaisesRegex(ValueError, "Failed suite"):
            self.verify()

    def test_gate_rejects_testcase_without_source_declaration(self):
        suite = self.suites["B"][0]
        self.write_suite("B", suite, method="undeclared", filename="extra")
        self.stamp("B")
        with self.assertRaisesRegex(ValueError, "without a source declaration"):
            self.verify()

    def test_gate_rejects_missing_source_test_method(self):
        with self.source_path().open("a", encoding="utf-8") as stream:
            stream.write(f"{self.suites['D'][0]}\tmissing\tTest\n")
        self.stamp("A")
        with self.assertRaisesRegex(ValueError, "Source test methods missing"):
            self.verify()

    def test_gate_rejects_missing_known_id(self):
        self.ledger.write_text(json.dumps({self.suites["B"][0]: ["works[2]"]}), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Known testcase IDs missing"):
            self.verify()

    def test_gate_rejects_changed_skip_id_or_reason(self):
        suite = self.suites["B"][0]
        for method, reason in (("works[1]", "fixture"), ("works", "changed")):
            with self.subTest(method=method, reason=reason):
                self.write_suite("B", suite, skipped=reason)
                self.stamp("B")
                self.skips.write_text(json.dumps([{"Suite": suite, "Method": method, "Reason": "fixture"}]),
                                      encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "Expected skip identities or reasons differ"):
                    self.verify()

    def test_gate_rejects_missing_architecture_suite(self):
        suite = self.suites["A"][-1]
        (self.shard("A") / f"TEST-{suite}.xml").unlink()
        self.stamp("A")
        with self.assertRaisesRegex(ValueError, "Architecture suites are missing or failed in A"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
