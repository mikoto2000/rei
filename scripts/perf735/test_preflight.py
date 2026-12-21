import copy
from hashlib import sha256
import json
from pathlib import Path
import unittest
from unittest.mock import patch

from preflight import archive_report, decode_archive, distribution, load_json, report_wave


HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent


class FixedWaveTest(unittest.TestCase):
    def setUp(self):
        self.fixture = load_json((HERE / "fixed-wave.json").read_bytes())

    def row(self, call_id):
        return next(row for row in self.fixture["calls"] if row["id"] == call_id)

    def test_outcomes_rates_censoring_and_exclusion_reasons(self):
        report = report_wave(self.fixture)
        self.assertEqual(report["planned"], report["submitted"] + report["not_submitted"]
                         + report["submission_unknown"])
        self.assertEqual([report[k] for k in ("planned", "submitted", "started", "not_submitted",
                                              "submission_unknown", "outer_checked",
                                              "business_completed", "issued")],
                         [14, 11, 10, 2, 1, 8, 4, 4])
        self.assertEqual(report["submitted"], report["started"] + report["not_started"]
                         + report["start_unobserved"])
        self.assertEqual((report["returned"], report["outer_checked"]), (9, 8))
        self.assertEqual(report["submitted"], sum(report["outcomes"].values()))
        self.assertEqual(report["outcomes"], {
            "ok": 3, "reject": 1, "capacity": 0, "session-limit": 1, "db-busy": 1,
            "pending": 1, "expired": 1, "unexpected": 0, "missing": 1, "cutoff": 2,
        })
        self.assertEqual(report["submitted_per_sec"], 55_000_000)
        self.assertEqual(report["outer_checked_per_sec"], 40_000_000)
        self.assertEqual(report["ok_per_sec"], 15_000_000)
        self.assertEqual(report["returned_responses"], {"n": 9, "p50_ns": 25, "p95_ns": 130})
        self.assertEqual(report["checked_responses"], {"n": 8, "p50_ns": 25, "p95_ns": 130})
        self.assertEqual(report["censored_lower_bound"], {
            "before-start": {"n": 1, "p50_ns": 25, "p95_ns": 25},
            "after-start": {"n": 1, "p50_ns": 20, "p95_ns": 20},
            "start-unobserved": {"n": 0, "p50_ns": None, "p95_ns": None},
        })
        self.assertEqual(report["routes"]["local"]["response_by_outcome"]["ok"],
                         {"n": 2, "p50_ns": 13, "p95_ns": 130})
        self.assertEqual(report["routes"]["stop"]["response_by_outcome"]["db-busy"],
                         {"n": 1, "p50_ns": 45, "p95_ns": 45})
        self.assertEqual(report["stop"], {
            "eligible": 4, "accepted": 3, "not_accepted": 1, "acceptance_unobserved": 0,
            "persistence_confirmed": 2, "persistence_failed": 1,
            "persistence_unconfirmed": 0, "external_confirmed": 1, "external_failed": 0,
            "external_unconfirmed": 2,
        })
        returned_exclusions = {"i": "cutoff-after-start", "g": "cutoff-before-start",
                               "k": "not-submitted", "l": "not-submitted", "n": "submission-unknown"}
        self.assertEqual({item["id"]: item["reason"] for item in report["exclusions"]["returned_responses"]},
                         returned_exclusions)
        self.assertEqual({item["id"]: item["reason"] for item in report["exclusions"]["checked_responses"]},
                         {**returned_exclusions, "m": "outer-check-missing"})
        self.assertEqual({item["id"]: item["reason"] for item in report["exclusions"]["detail"]},
                         {"j": "trace-missing", "i": "trace-partial", "k": "not-submitted",
                          "g": "not-started", "l": "not-submitted", "m": "trace-missing",
                          "n": "submission-unknown"})

    def test_unchecked_long_return_only_changes_all_returned_distribution(self):
        self.row("m").update(submit_ns=0, end_ns=199)
        report = report_wave(self.fixture)
        self.assertEqual(report["returned_responses"], {"n": 9, "p50_ns": 30, "p95_ns": 199})
        self.assertEqual(report["checked_responses"], {"n": 8, "p50_ns": 25, "p95_ns": 130})
        witness = report["routes"]["witness"]
        self.assertEqual(witness["returned_responses"], {"n": 2, "p50_ns": 5, "p95_ns": 199})
        self.assertEqual(witness["checked_responses"], {"n": 1, "p50_ns": 5, "p95_ns": 5})

    def test_missing_start_with_return_preserves_response_without_inferred_queue(self):
        self.row("m").update(begin_ns=None, trace=None)
        report = report_wave(self.fixture)
        self.assertEqual((report["started"], report["not_started"], report["start_unobserved"]), (9, 1, 1))
        self.assertEqual(report["returned_responses"]["n"], 9)
        self.assertEqual(report["checked_responses"]["n"], 8)
        self.assertIn({"id": "m", "reason": "start-unobserved"}, report["exclusions"]["detail"])
        self.assertFalse(any(row["route"] == "witness" and row["outcome"] == "missing"
                             for row in report["spans"]))
        self.row("b").update(begin_ns=None, trace=None)  # Even a checked return may lack this timestamp.
        checked = report_wave(self.fixture)
        self.assertEqual(checked["checked_responses"]["n"], 8)
        self.assertEqual(checked["start_unobserved"], 2)

    def test_explicitly_not_started_call_cannot_be_successful(self):
        self.row("m").update(begin_ns=None, not_started=True, trace=None,
                             outcome="ok", outer_checked=True)
        with self.assertRaisesRegex(ValueError, "m: explicitly not-started call cannot succeed"):
            report_wave(self.fixture)
        self.row("m")["outcome"] = "reject"
        report = report_wave(self.fixture)
        self.assertEqual((report["not_started"], report["outcomes"]["ok"]), (2, 3))
        self.assertEqual(report["routes"]["witness"]["response_by_outcome"]["reject"]["n"], 1)

    def test_cutoff_with_unknown_start_is_not_confirmed_before_start(self):
        del self.row("g")["not_started"]
        report = report_wave(self.fixture)
        self.assertEqual(report["censored_lower_bound"]["before-start"]["n"], 0)
        self.assertEqual(report["censored_lower_bound"]["start-unobserved"],
                         {"n": 1, "p50_ns": 25, "p95_ns": 25})
        self.assertIn({"id": "g", "reason": "cutoff-start-unobserved"},
                      report["exclusions"]["returned_responses"])
        self.assertFalse(any(row["route"] == "stop" and row["outcome"] == "cutoff"
                             for row in report["spans"]))

    def test_stop_acceptance_loss_is_unknown_and_operation_can_be_on_goal_route(self):
        self.row("f")["stop"] = None
        report = report_wave(self.fixture)
        stop = report["stop"]
        self.assertEqual((stop["eligible"], stop["accepted"], stop["not_accepted"],
                          stop["acceptance_unobserved"]), (4, 2, 1, 1))
        self.assertEqual((stop["external_confirmed"], stop["external_unconfirmed"]), (1, 1))
        entry = self.fixture["lanes"]["mixed"][-1]
        self.assertEqual(entry["id"], "d")
        entry["route"] = "goal"
        moved = report_wave(self.fixture)
        self.assertEqual(moved["stop"], stop)
        self.assertEqual(moved["routes"]["goal"]["response_by_outcome"]["db-busy"]["n"], 1)
        entry["operation"] = "read"
        with self.assertRaisesRegex(ValueError, "d: stop observation for another operation"):
            report_wave(self.fixture)

    def test_profile_rejects_writer_spans_outside_local_callback(self):
        spans = self.row("a")["spans"]
        parent_hold = spans[1]
        parent_hold[3][1][3].clear()
        spans.extend([["S.writer.wait", 132, 135, []], ["S.writer.hold", 135, 140, []]])
        with self.assertRaisesRegex(ValueError, "a: misplaced span S.writer.wait"):
            report_wave(self.fixture)

    def test_profile_pairs_wait_with_the_following_hold(self):
        spans = self.row("a")["spans"]
        spans[0][1:3] = [131, 139]
        for outcome in ("ok", "db-busy"):
            with self.subTest(outcome=outcome), self.assertRaisesRegex(
                    ValueError, "a: parent wait/hold acquisition mismatch"):
                self.row("a")["outcome"] = outcome
                report_wave(self.fixture)
        self.row("a")["outcome"] = "ok"
        spans[0][1:3] = [35, 45]
        # The same parent can be acquired twice in one complete call trace.
        spans.extend([["parent.wait", 131, 135, []], ["parent.hold", 135, 139, []]])
        report = report_wave(self.fixture)
        held = next(span for span in report["spans"]
                    if span["route"] == "local" and span["name"] == "parent.hold")
        self.assertEqual(held["n"], 2)

    def test_parentless_managed_claim_requires_a_writer_acquisition(self):
        entry = self.fixture["lanes"]["local"][0]
        entry.update(route="managed-claim", operation="claim")
        claim = self.row("a")
        claim["spans"] = [
            ["S.writer.wait", 40, 45, []],
            ["S.writer.hold", 45, 130, [["commit", 120, 125, []]]],
        ]
        report = report_wave(self.fixture)
        rows = {s["name"]: s for s in report["spans"] if s["route"] == "managed-claim"}
        self.assertEqual(rows["S.writer.wait"]["inclusive_ns"], 5)
        self.assertEqual(rows["S.writer.hold"]["inclusive_ns"], 85)
        self.assertNotIn("parent.hold", rows)
        claim["spans"][1][1] += 1
        with self.assertRaisesRegex(ValueError, "a: S.writer wait/hold acquisition mismatch"):
            report_wave(self.fixture)
        claim["spans"].clear()
        with self.assertRaisesRegex(ValueError, "a: missing required spans: S.writer.hold, S.writer.wait"):
            report_wave(self.fixture)

    def test_witness_profile_requires_callback_inside_parent_hold(self):
        self.fixture["lanes"]["local"][0]["route"] = "witness"
        spans = self.row("a")["spans"]
        hold = spans[1]
        hold[3][1][3].clear()
        self.assertEqual(report_wave(self.fixture)["routes"]["witness"]["response_by_outcome"]["ok"]["n"], 1)
        hold[3].pop()
        spans.append(["callback", 131, 140, []])
        with self.assertRaisesRegex(ValueError, "a: misplaced span callback"):
            report_wave(self.fixture)

    def test_observed_assignment_cannot_override_planned_assignment(self):
        row = self.row("a")
        for field, value in (("route", "other"), ("lane", "forged"), ("position", -1), ("operation", "stop")):
            with self.subTest(field=field), self.assertRaisesRegex(
                    ValueError, f"a: observed {field} conflicts with plan"):
                row[field] = value
                try:
                    report_wave(self.fixture)
                finally:
                    del row[field]
        row.update(route="other", lane="forged", position=-1)
        with self.assertRaisesRegex(ValueError, "conflicts with plan"):
            report_wave(self.fixture)
        row.update(route="local", lane="local", position=0)
        report = report_wave(self.fixture)
        call = next(call for call in report["calls"] if call["id"] == "a")
        self.assertEqual((call["lane"], call["position"], call["route"]), ("local", 0, "local"))
        self.assertEqual(report["routes"]["local"]["response_by_outcome"]["ok"]["n"], 2)

    def test_exclusive_budget_and_legitimate_zero_span(self):
        report = report_wave(self.fixture)
        spans = {row["name"]: row for row in report["spans"]
                 if (row["route"], row["outcome"]) == ("local", "ok")}
        self.assertEqual(sum(row["exclusive_ns"] for row in spans.values()), 130)
        self.assertEqual(spans["parent.hold"]["inclusive_ns"], 85)
        self.assertEqual(spans["parent.hold"]["exclusive_ns"], 8)
        self.assertEqual(spans["callback"]["exclusive_ns"], 7)
        self.assertEqual(spans["S.writer.wait"]["exclusive_ns"], 20)
        self.assertEqual(spans["S.writer.hold"]["exclusive_ns"], 25)
        self.assertEqual(spans["S.zero-duration"], {
            "route": "local", "outcome": "ok", "name": "S.zero-duration",
            "n": 1, "inclusive_ns": 0, "exclusive_ns": 0,
        })

    def test_rejects_local_success_with_undeclared_span_loss(self):
        self.row("a")["spans"].clear()
        with self.assertRaisesRegex(ValueError, "a: missing required spans"):
            report_wave(self.fixture)

    def test_rejects_duplicate_zero_duration_span(self):
        writer_children = self.row("a")["spans"][1][3][1][3][1][3]
        writer_children.append(copy.deepcopy(writer_children[-1]))
        with self.assertRaisesRegex(ValueError, "duplicate sibling span: S.zero-duration"):
            report_wave(self.fixture)

    def test_duplicate_json_keys_rejected_at_every_object_level(self):
        for raw in ('{"mode":"outer","mode":"detailed"}',
                    '{"calls":[{"id":"a","id":"a"}]}',
                    '{"lanes":{"local":[],"local":[]}}'):
            with self.subTest(raw=raw), self.assertRaisesRegex(ValueError, "duplicate JSON key"):
                load_json(raw)
        with self.assertRaisesRegex(ValueError, "duplicate JSON key: n"):
            decode_archive(b'{"run":{"levels":[{"n":0,"n":1000}]},"complete":"irrelevant"}',
                           lambda data: sha256(data).hexdigest(), "duplicated")

    def test_rejects_ok_without_outer_check(self):
        self.row("a")["outer_checked"] = False
        with self.assertRaisesRegex(ValueError, "a: outcome and outer check disagree"):
            report_wave(self.fixture)

    def test_missing_return_is_not_a_known_cutoff(self):
        self.row("i")["outcome"] = "missing"
        report = report_wave(self.fixture)
        self.assertEqual(report["outcomes"]["missing"], 2)
        self.assertEqual(report["censored_lower_bound"]["after-start"]["n"], 0)
        self.assertIn({"id": "i", "reason": "return-missing"}, report["exclusions"]["checked_responses"])

    def test_rejects_effects_before_start(self):
        accepted = copy.deepcopy(self.row("e")["stop"])
        accepted.update(accepted_ns=180, persistence=None, external=None)
        for effects in (
            {"issued": [{"id": "fabricated", "at_ns": 180}]},
            {"stop": accepted},
            {"stop": {**accepted, "external": {"result": "confirmed", "at_ns": 185}}},
            {"business_completed": 1},
        ):
            with self.subTest(effects=effects), self.assertRaisesRegex(ValueError, "g: effects before start"):
                self.row("g").update(stop=None, issued=[], business_completed=0)
                self.row("g").update(effects)
                report_wave(self.fixture)

    def test_lane_uses_planned_order_and_known_previous_return(self):
        self.fixture["calls"].reverse()
        report = report_wave(self.fixture)
        self.assertEqual([(r["id"], r["position"]) for r in report["calls"] if r["lane"] == "local"],
                         [("a", 0), ("j", 1), ("i", 2), ("k", 3)])
        self.row("j")["submit_ns"] = 139  # a returns at 140
        with self.assertRaisesRegex(ValueError, "j: submission violates closed-loop lane order"):
            report_wave(self.fixture)
        self.row("j")["submit_ns"] = 145
        self.row("k").update(submit_ns=195, outcome="cutoff")  # i has no return
        with self.assertRaisesRegex(ValueError, "k: submission violates closed-loop lane order"):
            report_wave(self.fixture)

    def test_correlates_delayed_stop_observation_and_issuance(self):
        report = report_wave(self.fixture)
        calls = {row["id"]: row for row in report["calls"]}
        stop = calls["e"]["stop"]
        self.assertEqual((stop["request_id"], stop["target_id"]), ("request-e", "prior-e"))
        self.assertGreater(stop["external"]["at_ns"], calls["e"]["end_ns"])
        self.assertEqual(calls["i"]["issued"], [{"id": "operation-i", "at_ns": 192}])
        self.row("e")["stop"]["external"]["at_ns"] = 9
        with self.assertRaisesRegex(ValueError, "e: invalid external observation"):
            report_wave(self.fixture)
        self.row("e")["stop"]["external"]["at_ns"] = 27
        self.row("f")["stop"]["request_id"] = "request-e"
        with self.assertRaisesRegex(ValueError, "duplicate stop request ID"):
            report_wave(self.fixture)
        self.row("f")["stop"]["request_id"] = "request-f"
        self.row("i")["issued"][0]["id"] = "operation-a"
        with self.assertRaisesRegex(ValueError, "duplicate issuance ID"):
            report_wave(self.fixture)

    def test_rejects_bad_call_inventory_and_overlapping_or_out_of_bounds_spans(self):
        for modify, message in (
            (lambda: self.fixture["calls"].pop(), "unreconciled call IDs"),
            (lambda: self.fixture["calls"].append(self.row("a")), "unreconciled call IDs"),
            (lambda: self.fixture["lanes"]["local"].append({"id": "a", "route": "local"}),
             "duplicate planned call IDs"),
            (lambda: self.row("a")["spans"].append(["overlap", 40, 60, []]), "overlap"),
            (lambda: self.row("a")["spans"].append(["out-of-bounds", 131, 141, []]), "out of bounds"),
        ):
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                self.setUp()
                modify()
                report_wave(self.fixture)

    def test_outer_only_uses_explicit_mode_and_keeps_checked_responses(self):
        self.fixture["mode"] = "outer"
        for row in self.fixture["calls"]:
            row.update(trace=None, spans=[])
        report = report_wave(self.fixture)
        self.assertEqual(report["returned_responses"], {"n": 9, "p50_ns": 25, "p95_ns": 130})
        self.assertEqual(report["checked_responses"], {"n": 8, "p50_ns": 25, "p95_ns": 130})
        self.assertTrue(all(s["name"] in ("observed", "execution", "queue") for s in report["spans"]))
        self.assertIn({"id": "a", "reason": "outer-only"}, report["exclusions"]["detail"])

    def test_nearest_rank_for_small_and_boundary_sample_counts(self):
        for n, p50, p95 in ((0, None, None), (1, 1, 1), (2, 1, 2),
                            (19, 10, 19), (20, 10, 19), (21, 11, 20), (100, 50, 95)):
            with self.subTest(n=n):
                # Reversed input also checks that ranking uses sorted samples.
                self.assertEqual(distribution(range(n, 0, -1)), {"n": n, "p50_ns": p50, "p95_ns": p95})


class ArchiveTest(unittest.TestCase):
    def test_rejects_missing_or_duplicate_repeat_10000_series(self):
        read_bytes = Path.read_bytes
        for source in ("Windows-repeat.json", "Linux-repeat.json"):
            for expected in ("missing", "duplicate"):
                def altered(path):
                    raw = read_bytes(path)
                    if path.name != source:
                        return raw
                    envelope = load_json(raw)
                    run = envelope["run"]
                    levels = run["levels"]
                    index, = [i for i, level in enumerate(levels) if level["n"] == 10000]
                    if expected == "missing":
                        del levels[index]
                    else:
                        levels.insert(index, copy.deepcopy(levels[index]))
                    canonical = json.dumps(run, sort_keys=True, separators=(",", ":")).encode()
                    envelope["complete"] = sha256(canonical).hexdigest()
                    return json.dumps(envelope).encode()

                with self.subTest(source=source, expected=expected):
                    with patch.object(Path, "read_bytes", altered):
                        with self.assertRaisesRegex(ValueError, rf"{source}: {expected} history series \[10000\]"):
                            archive_report(REPO)

    def test_archived_reference_cells(self):
        report = archive_report(REPO)
        self.assertEqual((len(report["cells"]), len(report["blocks"])), (38, 92))
        self.assertEqual({row["reason"] for row in report["exclusions"]},
                         {"outside-selected-series", "component-metric"})
        self.assertEqual(len({(row["source"], row["history"], row["phase"], row["width"], row["block"])
                              for row in report["blocks"]}), 92)
        cells = {(cell["source"], cell["history"], cell["phase"], cell["width"]): cell
                 for cell in report["cells"]}
        for source, width, p95, ok, rate in [
            ("Windows.json", 1, 522.89, 64, 6.73),
            ("Windows.json", 16, 2165.04, 58, 7.03),
            ("Linux.json", 1, 426.00, 64, 8.03),
            ("Linux.json", 16, 1704.24, 64, 9.46),
            ("Windows-repeat.json", 16, 2234, 60, None),
            ("Linux-repeat.json", 16, 2083, 62, None),
        ]:
            with self.subTest(source=source, width=width):
                cell = cells[source, 1000, "M03", width]
                self.assertEqual(cell["all"]["n"], 64)
                precision = 2 if rate is not None else 0
                self.assertAlmostEqual(cell["ok"]["p95_ns"] / 10**6, p95, places=precision)
                if rate is not None:
                    self.assertAlmostEqual(cell["ok_per_sec"], rate, places=2)
                self.assertEqual(cell["ok"]["n"], ok)
        for system in ("Windows", "Linux"):
            primary = cells[system + ".json", 100000, "M10", 4]
            extra = cells[system + "-200000.json", 200000, "M10", 4]
            self.assertEqual((primary["blocks"], primary["all"]["n"]), (6, 192))
            self.assertEqual((extra["blocks"], extra["all"]["n"]), (2, 64))
            self.assertEqual((extra["counts"]["busy-stop"], extra["scale_end_running"]), (1, 1))


if __name__ == "__main__":
    unittest.main()
