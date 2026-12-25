import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from run import checkpointed_rows
from summarize import ordered_stages, stats, union_ns, validate_seed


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


if __name__ == "__main__":
    unittest.main()
