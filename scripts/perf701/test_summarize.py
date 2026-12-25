import json
import shutil
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from run import case, checkpointed_rows
from summarize import accumulate, ordered_stages, stats, union_ns, validate_seed


def write_trial(root, cell, probe_spans="", probe_count=0):
    entry = dict(cell=cell, warmup=False, round=1)
    (root / "manifest.json").write_text(
        json.dumps(dict(commit="fixture", tree="fixture", profile="matrix", samples=[entry])),
        encoding="utf-8")
    sample = root / "sample-001"
    sample.mkdir()
    (sample / "result.json").write_text(json.dumps(dict(entry, returncode=0, stopped=None)),
                                        encoding="utf-8")
    lines = [f"{'fake_delay_ms' if key == 'delay_ms' else key}={str(value).lower()}"
             for key, value in cell.items()]
    (sample / "fixture.properties").write_text("\n".join(lines) + "\n", encoding="utf-8")
    (sample / "probe-counts.txt").write_text(f"events={probe_count}\ndropped=0\n", encoding="utf-8")
    (sample / "inventory.csv").write_text(
        "point,kind,files,logical_bytes,unique_logical_bytes,rows\n", encoding="utf-8")
    if cell["scenario"] == "empty":
        records = "empty,empty,0,0,0,0,EMPTY,,\n"
        spans = "empty,claim,1,2,returned\n"
    else:
        records = ("firing-1,subject,1,2,1000,1,COMPLETED,"
                   "timer-managed-00000000-0000-0000-0000-000000000001,"
                   "00000000-0000-0000-0000-000000000002\n")
        spans = ("firing-1,claim,1,2,returned\n"
                 "firing-1,executor.queue,2,3,returned\n"
                 "firing-1,worker,3,8,returned\n")
        if cell["scenario"] == "fixed-delay":
            records += ("firing-2,subject,2,2,6000,12,COMPLETED,"
                        "timer-managed-00000000-0000-0000-0000-000000000001,"
                        "00000000-0000-0000-0000-000000000003\n")
            spans += ("firing-2,dispatcher.fixed_delay_lateness,10,11,returned\n"
                      "firing-2,claim,12,13,returned\n"
                      "firing-2,executor.queue,13,14,returned\n"
                      "firing-2,worker,14,19,returned\n")
            if cell["route"] == "http":
                spans += ("firing-1,loopback.received,4,4,returned\n"
                          "firing-1,external.artificial_wait,4,5,returned\n"
                          "firing-1,loopback.body_written,6,6,returned\n"
                          "firing-2,loopback.received,15,15,returned\n"
                          "firing-2,external.artificial_wait,15,16,returned\n"
                          "firing-2,loopback.body_written,17,17,returned\n")
    (sample / "samples.csv").write_text(
        "sample,role,generation,configured,virtual_due_ms,tick_late_ns,outcome,timer,run\n" + records,
        encoding="utf-8")
    (sample / "events.csv").write_text(
        "sample,stage,start_ns,end_ns,outcome\n" + spans + probe_spans, encoding="utf-8")
    return sample


def copy_trial(root, original, round_number):
    copied = root / "sample-002"
    shutil.copytree(original, copied)
    manifest_path = root / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest["samples"].append(dict(manifest["samples"][0], round=round_number))
    manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
    result_path = copied / "result.json"
    result = json.loads(result_path.read_text(encoding="utf-8"))
    result_path.write_text(json.dumps(dict(result, round=round_number)), encoding="utf-8")


class SummaryTest(unittest.TestCase):
    def test_nearest_rank_uses_independent_series(self):
        result = stats(list(range(1, 21)))
        self.assertEqual(result, dict(n=20, min=1, p50=10, p95=19, max=20))
        self.assertEqual(stats(list(range(1, 101)))["p99"], 99)

    def test_nested_wait_counts_once(self):
        self.assertEqual(union_ns([(10, 21), (12, 15), (20, 25), (30, 31)]), 16)

    def test_missing_duplicate_and_reversed_stages_are_rejected(self):
        for second in ([], [(3, 5, "returned")] * 2, [(1, 5, "returned")]):
            with self.subTest(second=second), self.assertRaises(ValueError):
                ordered_stages({"claim": [(0, 2, "returned")], "queue": second}, ["claim", "queue"])

    def test_target_operations_require_the_coupled_journal_and_no_debit(self):
        with TemporaryDirectory(dir=Path.cwd()) as temporary:
            root = Path(temporary)
            file = root / "history-seed.csv"
            header = ("scope,added_grant_events,added_operations,added_terminal,"
                      "added_debits,added_attempts\n")
            file.write_text(header + "target,5,1,1,0,1\nother,0,0,0,0,0\n", encoding="utf-8")
            validate_seed(root, "operations-target", 1)
            with self.assertRaises(ValueError):
                validate_seed(root, "operations-other", 1)

    def test_timeout_counts_only_checkpointed_completed_rows(self):
        with TemporaryDirectory(dir=Path.cwd()) as temporary:
            root = Path(temporary)
            self.assertEqual(checkpointed_rows(root), 0)
            (root / "samples.csv").write_text(
                "sample,role,generation,configured,virtual_due_ms,tick_late_ns,outcome,timer,run\n"
                "wave-1,subject,1,2,1000,100,COMPLETED,timer-a,run-a\n"
                "wave-2,subject,1,2,1000,100,COMPLETED,timer-b,",
                encoding="utf-8",
            )
            self.assertEqual(checkpointed_rows(root), 1)

    def test_probe_count_excludes_fixture_spans_and_detects_a_missing_probe(self):
        with TemporaryDirectory(dir=Path.cwd()) as temporary:
            root = Path(temporary)
            sample = write_trial(root, case("local", detail=True),
                                 "firing-1,C.jdbc.executeUpdate.012abc,4,5,returned\n"
                                 "firing-1,root.wait,5,6,returned\n", probe_count=2)
            summary = accumulate(root)["cases"][0]
            self.assertEqual(summary["measures"]["first.worker.sum_ns"]["n"], 1)
            events = sample / "events.csv"
            lines = events.read_text(encoding="utf-8").splitlines(keepends=True)
            events.write_text("".join(lines[:-1]), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Probe event count mismatch"):
                accumulate(root)

    def test_fixed_delay_lateness_counts_in_both_trace_modes(self):
        detail_spans = ("firing-1,C.jdbc.executeUpdate.012abc,4,5,returned\n"
                        "firing-2,C.jdbc.executeUpdate.012abc,15,16,returned\n")
        lateness = "firing-2,dispatcher.fixed_delay_lateness,10,11,returned\n"
        for route in ("local", "http"):
            for detail in (False, True):
                with self.subTest(route=route, detail=detail), TemporaryDirectory(
                        dir=Path.cwd()) as temporary:
                    root = Path(temporary)
                    sample = write_trial(root, case(route, "fixed-delay", detail=detail),
                                         detail_spans if detail else "", probe_count=3 if detail else 1)
                    measures = accumulate(root)["cases"][0]["measures"]
                    self.assertEqual(measures["last.dispatcher.fixed_delay_lateness.count"]["n"], 1)
                    if route == "http":
                        self.assertEqual(measures["last.loopback.body_written.count"]["n"], 1)
                    events = sample / "events.csv"
                    events.write_text(events.read_text(encoding="utf-8").replace(lateness, ""),
                                      encoding="utf-8")
                    with self.assertRaisesRegex(ValueError, "Probe event count mismatch"):
                        accumulate(root)

    def test_fixed_delay_lateness_alone_does_not_satisfy_detailed_tracing(self):
        with TemporaryDirectory(dir=Path.cwd()) as temporary:
            root = Path(temporary)
            write_trial(root, case("local", "fixed-delay", detail=True), probe_count=1)
            with self.assertRaisesRegex(ValueError, "Probe detail does not match the fixture"):
                accumulate(root)

    def test_duplicate_cell_round_is_rejected(self):
        with TemporaryDirectory(dir=Path.cwd()) as temporary:
            root = Path(temporary)
            sample = write_trial(root, case("local"))
            copy_trial(root, sample, round_number=1)
            with self.assertRaisesRegex(ValueError, "Duplicate round"):
                accumulate(root)

    def test_duplicate_run_or_empty_evidence_is_rejected_after_relabeling(self):
        for scenario, error in (("repeat", "Duplicate run identity"),
                                ("empty", "Duplicate empty trial evidence")):
            with self.subTest(scenario=scenario), TemporaryDirectory(dir=Path.cwd()) as temporary:
                root = Path(temporary)
                sample = write_trial(root, case("local", scenario))
                copy_trial(root, sample, round_number=2)
                with self.assertRaisesRegex(ValueError, error):
                    accumulate(root)

    def test_distinct_runs_in_different_rounds_are_counted(self):
        with TemporaryDirectory(dir=Path.cwd()) as temporary:
            root = Path(temporary)
            sample = write_trial(root, case("local"))
            copy_trial(root, sample, round_number=2)
            records = root / "sample-002" / "samples.csv"
            records.write_text(records.read_text(encoding="utf-8").replace(
                "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000003"),
                encoding="utf-8")
            summary = accumulate(root)["cases"][0]
            self.assertEqual(summary["independent_trials"], 2)
            self.assertEqual(summary["measures"]["first.worker.sum_ns"]["n"], 2)


if __name__ == "__main__":
    unittest.main()
