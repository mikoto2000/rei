"""Fixed offline tests for #733. No Maven, Java runner, or SQLite fixture is started."""

import copy
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

import managed_claim as manager
import summarize_history as history

HERE = Path(__file__).resolve().parent


def emit(path, data):
    path.write_text(json.dumps(data) + "\n", encoding="utf-8")


def fixture(root):
    def event(phase, arm, data):
        return {"phase": phase, "arm": arm, "data": data, "privatePath": r"C:\private\test"}

    events = [event("environment", "history", {
        "os": "Windows 11", "arch": "amd64", "java": "25", "jdbc": "3.54.1.0",
        "preset": "history733", "arbitrary": "do not publish"})]
    for name in history.NAMES:
        events.append(event("history-before", name, history.state(name, 0)))
    entries, calls = [], []
    for i, (name, rnd, order) in enumerate(history.sequence()):
        t = 200 * i
        length = 96 + 2 * rnd + history.NAMES.index(name)
        sid = f"{name}-{rnd}"
        op = f"private-operation-{i}"
        before = history.state(name, rnd)
        events.append(event("history-sample", name, dict(
            id=sid, round=rnd, order=order, warmup=rnd < history.HISTORY_WARMUPS,
            before=before, issued=history.state(name, rnd, True),
            after=history.state(name, rnd + 1), debit=1, observedTokens=0,
            journalAdditions=list(history.ADDED_ACTIONS), elapsedNs=length,
            timingMissing=0, timingDropped=0, operation=op)))
        entries.append(dict(id=sid, route="managed-claim", operation="claim"))
        calls.append(dict(id=sid, submit_ns=t, begin_ns=t, end_ns=t+length, outcome="ok",
                          outer_checked=True, business_completed=1, issued=[dict(id=op, at_ns=t+length)],
                          stop=None, trace="complete", spans=[
                              ["S.writer.wait", t+1, t+2, []],
                              ["S.writer.hold", t+2, t+90, [
                                  ["grant.verify", t+3, t+39, [
                                      ["grant.verify.projection", t+10, t+21, []]]],
                                  ["exposure.sql", t+40, t+47, []],
                                  ["grant.seal", t+50, t+60, []], ["S.commit", t+65, t+84, []]]],
                          ]))
    for name in history.NAMES:
        events.append(event("history-after", name, history.state(name, history.ROUNDS)))
    events.append(event("complete", "history", dict(calls=len(calls))))
    plan = dict(profile="history733", base="a"*40, overlaySha256="b"*64,
                sequence=list(history.NAMES), conditions=manager.HISTORY_CELLS,
                pollSeconds=manager.POLL_SECONDS, writerThreads=1,
                warmups=history.HISTORY_WARMUPS, samples=history.HISTORY_SAMPLES,
                deadlineSeconds=manager.WALL_SECONDS, scratchBytesLimitAtPoll=manager.SIZE_BYTES,
                driveFloorBytes=manager.DRIVE_FLOOR_BYTES)
    emit(root / "plan.json", plan)
    emit(root / "capacity.jsonl", dict(elapsedSeconds=1.25, observedFileBytes=5000,
                                       filesystemFreeBytes=manager.DRIVE_FLOOR_BYTES))
    wave = dict(mode="detailed", wall_ns=[0, 200*len(calls)], lanes=dict(writer=entries), calls=calls)
    result = dict(state="unresolved", jvmReturnCode=0, cutoff=None, peakObservedFileBytes=5000)
    return events, wave, result


def write(root, events, wave):
    (root / "events.jsonl").write_text("".join(json.dumps(event)+"\n" for event in events), encoding="utf-8")
    emit(root / "history-wave.json", wave)


class HistoryTest(unittest.TestCase):
    def test_entry_point_checks_warmups_pairing_and_exclusive_spans(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            events, wave, result = fixture(root)
            write(root, events, wave)
            summary = history.validate_run(root, result=result)
            result.update(state="checked", arms={"history": summary})
            emit(root / "result.json", result)
            proc = subprocess.run([sys.executable, "-B", str(HERE / "summarize_history.py"),
                                   "run", str(root)], capture_output=True, text=True, check=True)
            data = json.loads(proc.stdout)
            timings = data["cells"]["thin"]["timings"]
            self.assertEqual(timings["total"], {"n": 8, "p50_ns": 107, "p95_ns": 114})
            self.assertEqual(timings["grant_verify"]["p50_ns"], 36)
            self.assertEqual(timings["verify_projection"]["p50_ns"], 11)
            self.assertEqual(timings["grant_verify_exclusive"]["p50_ns"], 25)
            self.assertEqual(data["paired_round_deltas"][0]["metrics"]["total"],
                             {"n": 8, "median_delta_ns": 1, "increased": 8})
            for forbidden in ("private-operation", "privatePath", "arbitrary", str(root)):
                self.assertNotIn(forbidden, proc.stdout)

    def test_failed_runs_cannot_enter_success_summary(self):
        for failure in ("missing-span", "duplicate-span", "overlap", "unpaired", "warmup",
                        "debit", "operation-count", "usage", "witness", "incomplete", "cutoff"):
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                events, wave, result = fixture(root)
                sample = events[5]["data"]
                siblings = wave["calls"][0]["spans"][1][3]
                if failure == "missing-span":
                    siblings[0][3].clear()
                elif failure == "duplicate-span":
                    siblings[0][3].append(copy.deepcopy(siblings[0][3][0]))
                elif failure == "overlap":
                    siblings[1][1] = 30
                elif failure == "unpaired":
                    sample["order"] = 1
                elif failure == "warmup":
                    sample["warmup"] = False
                elif failure == "debit":
                    sample["debit"] = 0
                elif failure == "operation-count":
                    sample["issued"]["operations"] = 0
                elif failure == "usage":
                    sample["observedTokens"] = None
                elif failure == "witness":
                    sample["after"]["witnesses"] = 100
                elif failure == "incomplete":
                    events.pop()
                else:
                    result["cutoff"] = "deadline"
                write(root, events, wave)
                with self.assertRaises(ValueError):
                    history.validate_run(root, result=result)
                emit(root / "result.json", result)
                proc = subprocess.run([sys.executable, "-B", str(HERE / "summarize_history.py"),
                                       "run", str(root)], capture_output=True, text=True)
                self.assertNotEqual(proc.returncode, 0)
                self.assertEqual(proc.stdout, "")

    def test_checked_evidence_rejects_capacity_deadline_and_chronology_conflicts(self):
        cases = {
            "plan-drive-floor": "invalid driveFloorBytes",
            "free-below-floor": "violates drive floor",
            "wave-over-deadline": "invalid history wave deadline",
            "wave-after-exit": "ends after final process observation",
            "swapped-span-times": "span times are out of order",
        }
        for failure, message in cases.items():
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                events, wave, result = fixture(root)
                write(root, events, wave)
                summary = history.validate_run(root, result=result)
                result.update(state="checked", arms={"history": summary})
                emit(root / "result.json", result)

                if failure == "plan-drive-floor":
                    path = root / "plan.json"
                    plan = json.loads(path.read_text(encoding="utf-8"))
                    plan["driveFloorBytes"] -= 1
                    emit(path, plan)
                elif failure == "free-below-floor":
                    path = root / "capacity.jsonl"
                    final = path.read_text(encoding="utf-8")
                    # The final observation remains valid so checking only that row would pass.
                    emit(path, dict(elapsedSeconds=0.5, observedFileBytes=4999,
                                    filesystemFreeBytes=manager.DRIVE_FLOOR_BYTES - 1))
                    with path.open("a", encoding="utf-8") as output:
                        output.write(final)
                elif failure == "wave-over-deadline":
                    wave["wall_ns"][1] = 121 * 10**9
                elif failure == "wave-after-exit":
                    wave["wall_ns"][1] = 1_250_000_001
                else:
                    _, exposure, seal, _ = wave["calls"][0]["spans"][1][3]
                    # Keep the labels, durations, and non-overlapping intervals valid.
                    exposure[1:3] = [51, 58]
                    seal[1:3] = [40, 50]
                write(root, events, wave)

                with self.assertRaisesRegex(ValueError, message):
                    history.validate_run(root)
                proc = subprocess.run([sys.executable, "-B", str(HERE / "summarize_history.py"),
                                       "run", str(root)], capture_output=True, text=True)
                self.assertNotEqual(proc.returncode, 0)
                self.assertEqual(proc.stdout, "")

    def test_preserved_zip_requires_exact_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "original.zip"
            entries = {name: name.encode() for name in history.ZIP_FILES}
            manifest = "".join(f"{sha256(raw).hexdigest()}  {name}\n" for name, raw in entries.items())
            for changed in (False, True):
                with ZipFile(path, "w") as archive:
                    for name, raw in entries.items():
                        archive.writestr(name, raw + b"extra" if changed and name == "run.ps1" else raw)
                    archive.writestr("sha256.txt", manifest)
                if changed:
                    with self.assertRaises(ValueError):
                        history.checked_zip(path.read_bytes())
                else:
                    self.assertEqual(history.checked_zip(path.read_bytes()), 11)

    def test_overlay_reuses_exact_claim_sql_and_gates_new_timing(self):
        product = HERE.parent.parent / "src/main/java" / manager.STORAGE
        ledger = (product / "SqliteDelegationLedger.java").read_text(encoding="utf-8")
        projected = (product / "PlanRouteWitness.java").read_text(encoding="utf-8")
        overlay = manager.instrument_exposure(ledger)
        begin = ledger.index("          try (var sql =", ledger.index("  private Operation claimHeld("))
        end = ledger.index("          try (var actions", begin)
        original = ledger[begin:end]
        nested = "".join("  " + row if row.strip() else row for row in original.splitlines(keepends=True))
        self.assertIn(nested, overlay)
        self.assertEqual(overlay.count("SELECT count(*) - CASE WHEN EXISTS ("), 1)
        self.assertIn("ClaimTiming.history()", overlay)
        wrapped = manager.instrument_witness(projected)
        self.assertIn("GrantProof.mark(r, prior, GrantProof.projection(c, scope))", wrapped)
        self.assertIn("return GrantProof.projection(c, scope);", wrapped)
        self.assertIn("ClaimTiming.history()", wrapped)


if __name__ == "__main__":
    unittest.main()
