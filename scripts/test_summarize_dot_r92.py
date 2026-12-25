#!/usr/bin/env python3
"""Small, generated evidence for the R92 reducer. No workload or SQLite instance."""

import hashlib
import importlib.util
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest


SCRIPT = Path(__file__).with_name("summarize-dot-r92.py")
SPEC = importlib.util.spec_from_file_location("dot_r92_summary", SCRIPT)
SUMMARY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SUMMARY)


def trial(mode, rep=0):
    return {
        "id": f"{mode}-{rep}", "backend": "LOCAL", "history": 0, "expiry": 50,
        "partials": 0, "reject": False, "phase": "DURING", "mode": mode,
        "pollers": 0 if mode in {"HOST", "BACKGROUND"} else 1, "repetition": rep,
    }


def span(stage, start, end, thread="main", status="OK"):
    return {"stage": stage, "startNs": start, "endNs": end, "outcome": status,
            "count": 1, "thread": thread}


def timed(*samples):
    return [span("workload.release", 1000, 1000), *samples,
            span("workload.wall", 1000, 10_000)]


def summarize(cases, jfr=None, provenance=None):
    with TemporaryDirectory() as archive:
        root = Path(archive)
        manifest = {} if provenance is None else {"provenance": provenance}
        (root / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        (root / "facts.ndjson").write_text("".join(
            json.dumps({"trial": cell, "type": "trialOutcome", "value": state}) + "\n"
            for cell, _, state in cases
        ), encoding="utf-8")
        (root / "spans.ndjson").write_text("".join(
            json.dumps({"trial": cell, "span": sample}) + "\n"
            for cell, spans, _ in cases for sample in spans
        ), encoding="utf-8")
        trace = None
        if jfr is not None:
            trace = root / "trace.json"
            trace.write_text(json.dumps({"recording": {"events": jfr}}), encoding="utf-8")
        return SUMMARY.summarize(root, trace)


class DotR92SummaryTest(unittest.TestCase):
    def test_p99_thresholds_in_ordinary_distributions(self):
        for count, status in ((99, "missing"), (100, "reference"), (999, "reference"), (1000, "reported")):
            with self.subTest(count=count):
                case = trial("POLL")
                samples = (span("poll.list.match", 1000, 1000 + i) for i in range(1, count + 1))
                dist = summarize([(case, timed(*samples), "OK")])["distributions"][0]
                self.assertEqual(count, dist["n"])
                self.assertEqual(status, dist["p99Status"])
                self.assertEqual(None if count < 100 else (99 * count + 99) // 100,
                                 dist["p99Ns"])

    def test_actual_intersections_and_timing_boundaries(self):
        samples = timed(
            span("host.requestAndPublish", 950, 990),
            span("poll.list.match", 1010, 1100, "r92-client-0"),
            span("retention.barrier", 1060, 1120, "r92-client-1"),
            span("host.deliver", 1070, 1110),
            span("background.scheduler", 1030, 1070, "r92-client-2"),
            span("background.goal", 1110, 1150, "r92-client-2"),
            span("host.resume.workerEntry", 1140, 1160),
            span("background.dag", 1160, 1170, "r92-client-2"),
            span("poll.claim", 10_010, 10_040),
        )
        result = summarize([(trial("FULL_MIXED"), samples, "OK")])
        timing = result["trialTiming"][0]
        by_stage = {s["stage"]: s for s in timing["spans"]}
        self.assertEqual((1000, 9000), (timing["releaseNs"], timing["durationNs"]))
        self.assertEqual("before_release", by_stage["host.requestAndPublish"]["window"])
        self.assertEqual(-50, by_stage["host.requestAndPublish"]["arrivalOffsetNs"])
        self.assertEqual("after_workload", by_stage["poll.claim"]["window"])
        self.assertEqual(9010, by_stage["poll.claim"]["arrivalOffsetNs"])
        intersections = {
            frozenset((timing["spans"][x["left"]]["stage"], timing["spans"][x["right"]]["stage"])):
                (x["startOffsetNs"], x["endOffsetNs"])
            for x in timing["overlaps"]
        }
        self.assertEqual((70, 100), intersections[frozenset(("host.deliver", "poll.list.match"))])
        self.assertEqual((70, 110), intersections[frozenset(("host.deliver", "retention.barrier"))])
        self.assertEqual((140, 150), intersections[frozenset(("host.resume.workerEntry", "background.goal"))])
        self.assertNotIn(frozenset(("host.resume.workerEntry", "background.dag")), intersections)
        self.assertNotIn(frozenset(("host.deliver", "background.scheduler")), intersections)

    def test_pairs_keep_only_same_invocations_with_actual_overlap(self):
        cases = []
        for rep in range(100):
            cases.extend([
                (trial("POLL", rep), timed(
                    span("poll.list.match", 1010, 1020, "r92-client-0"),
                    span("poll.list.match", 1030, 1050, "r92-client-0"),
                ), "OK"),
                (trial("MIXED", rep), timed(
                    span("poll.list.match", 1010, 1030, "r92-client-0"),
                    span("poll.list.match", 1040, 1070, "r92-client-0"),
                    span("poll.list.match", 1070, 1080, "r92-client-0"),
                    span("host.deliver", 1045, 1085),
                ), "OK"),
            ])
        cases.append((trial("MIXED", 100), timed(
            span("poll.list.match", 1010, 1030, "r92-client-0"), span("host.deliver", 1015, 1020)
        ), "DELIVERY_UNCONFIRMED"))
        def create(data):
            return next(row for row in summarize(data)["mixedComparisons"]
                        if row["stage"] == "poll.list.match")
        comparison = create(cases)
        self.assertEqual((200, 300), (comparison["availableControlN"], comparison["availableMixedN"]))
        self.assertEqual((200, 100, 100), (comparison["observedOverlapN"], comparison["controlN"],
                                          comparison["mixedN"]))
        self.assertEqual(10, comparison["deltaNs"]["p99Ns"])
        self.assertEqual(1.5, comparison["ratio"]["p99Ns"])
        self.assertEqual("reference", comparison["p99Status"])
        missing = create(cases[2:])
        self.assertEqual((99, 99), (missing["controlN"], missing["mixedN"]))
        self.assertIsNone(missing["deltaNs"]["p99Ns"])
        self.assertIsNone(missing["ratio"]["p99Ns"])
        self.assertEqual("missing", missing["p99Status"])

    def test_full_mixed_compares_only_the_observed_background_stage(self):
        background = timed(
            span("background.scheduler", 1010, 1030, "r92-client-0"),
            span("background.goal", 1030, 1050, "r92-client-0"),
        )
        dot = timed(span("host.resume.workerEntry", 1040, 1070))
        full = timed(
            span("background.scheduler", 1010, 1030, "r92-client-1"),
            span("background.goal", 1030, 1055, "r92-client-1"),
            span("host.resume.workerEntry", 1040, 1080),
        )
        rows = {r["stage"]: r for r in summarize([
            (trial("BACKGROUND"), background, "OK"),
            (trial("MIXED"), dot, "OK"),
            (trial("FULL_MIXED"), full, "OK"),
        ])["mixedComparisons"] if r["mode"] == "FULL_MIXED"}
        self.assertEqual(("BACKGROUND", 5), (rows["background.goal"]["controlMode"],
                                              rows["background.goal"]["deltaNs"]["p50Ns"]))
        self.assertEqual(("MIXED", 10), (rows["host.resume.workerEntry"]["controlMode"],
                                         rows["host.resume.workerEntry"]["deltaNs"]["p50Ns"]))
        self.assertEqual((1, 1), (rows["background.goal"]["controlN"], rows["background.goal"]["mixedN"]))
        self.assertEqual(0, rows["background.scheduler"]["observedOverlapN"])
        self.assertIsNone(rows["background.scheduler"]["deltaNs"]["p50Ns"])
    def test_legacy_has_measurements_but_no_inferred_overlap(self):
        result = summarize([(trial("MIXED"), [span("host.deliver", 1, 2)], "OK")])
        self.assertEqual("legacy_unpinned", result["provenanceStatus"])
        self.assertEqual("release_or_end_missing", result["trialTiming"][0]["status"])
        self.assertEqual(1, result["distributions"][0]["n"])
        self.assertEqual(0, result["mixedComparisons"][0]["mixedN"])

    def test_summarizer_bytes_must_match_pins(self):
        expected = hashlib.sha256(SCRIPT.read_bytes()).hexdigest()
        result = summarize([], provenance={"summarizerSha256": expected})
        self.assertEqual("matched", result["provenanceStatus"])
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            summarize([], provenance={"summarizerSha256": "0" * 64})

    def test_jfr_method_and_monitor_apply_the_same_p99_thresholds(self):
        stamp = "2026-12-25T00:00:00Z"
        thread = {"javaThreadId": 1}
        cases = [(trial("HOST"), [], "OK")]
        method = {"type": {"name": "dev/mikoto2000/rei/storage/ParentBoot"}, "name": "dotFence"}
        entry = {"type": "rei.DotTrial", "values": {
            "startTime": stamp, "duration": "PT1S", "eventThread": thread,
            "trial": "HOST-0", "stage": "host.deliver",
        }}
        timed_value = {"startTime": stamp, "duration": "PT0.000000011S", "eventThread": thread}
        method_call = {"type": "jdk.MethodTrace",
                       "values": {**timed_value, "method": method}}
        monitor = {"type": "jdk.JavaMonitorEnter",
                   "values": {**timed_value, "stackTrace": {"frames": [{"method": method}]}}}
        for count, expected in ((99, "missing"), (100, "reference"), (1000, "reported")):
            with self.subTest(count=count):
                jfr = summarize(cases, [entry] + [method_call, monitor] * count)["jfr"]
                self.assertEqual(2, len(jfr["distributions"]))
                for d in jfr["distributions"]:
                    self.assertEqual(count, d["n"])
                    self.assertEqual(11 * count, d["totalNs"])
                    self.assertEqual(expected, d["p99Status"])
                    self.assertEqual(None if count < 100 else 11, d["p99Ns"])


if __name__ == "__main__":
    unittest.main()
