"""One private, closed SQLite fixture per case. No storage-filling tests."""

from contextlib import closing
import errno
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import capacity


class CapacityTest(unittest.TestCase):
    def setUp(self):
        parent = os.environ.get("REI_CAPACITY_FIXTURE_PARENT")
        temporary = tempfile.TemporaryDirectory(prefix="rei-737-", dir=parent)
        self.root = Path(self.enterContext(temporary)).resolve()
        self.databases = {category: self.root / f"{category}.db" for category in capacity.DATABASES}
        for path in self.databases.values():
            with closing(sqlite3.connect(path)) as connection, connection:
                connection.execute("PRAGMA page_size = 4096")
                connection.execute("CREATE TABLE history (id INTEGER PRIMARY KEY, value BLOB)")
                connection.execute("INSERT INTO history VALUES (1, ?)", (b"synthetic",))
        self.media = {category: [] for category in capacity.MEDIA}
        self.destinations = [self.root / label for label in ("backup_target", "restore_target", "verify_target")]
        for path in self.destinations:
            path.mkdir()
        self.plan = {
            "databases": {category: str(path) for category, path in self.databases.items()},
            "media": self.media,
            "allocations": [
                self.allocation("copy", "backup", "verify", 0, categories=["S"]),
                self.allocation("copy", "restore", "verify", 1, categories=["S"]),
                self.allocation("scratch", "restore", "restore", 1, bytes=1025),
                self.allocation("scratch", "verify", "verify", 2, bytes=1),
                self.allocation("reserve", "backup", "verify", 0, bytes=1),
            ],
        }

    def allocation(self, kind, start, end, destination, **size):
        return {"from": start, "through": end, "kind": kind,
                "destination": str(self.destinations[destination]), **size}

    def add(self, category, size):
        path = self.root / f"{category}-{len(self.media[category])}"
        path.write_bytes(b"x" * size)
        self.media[category].append(str(path))
        return path

    def snapshot(self):
        return {
            path.relative_to(self.root).as_posix(): (path.stat().st_mtime_ns, path.read_bytes())
            if path.is_file() else None
            for path in self.root.rglob("*")
        }

    def probe(self, available):
        return lambda _path: capacity.Volume(100, 1024, available)

    def test_inventory_and_growth_with_closed_databases(self):
        self.add("backup", 21)
        self.add("evidence", 22)
        self.add("witness", 23)
        self.add("protected", 24)
        self.add("artifacts", 25)
        self.add("git", 26)
        self.add("temporary", 27)
        for suffix, size in zip(capacity.SIDECARS, (3, 5, 7), strict=True):
            self.databases["S"].with_name(f"S.db-{suffix}").write_bytes(b"x" * size)
        before = self.snapshot()
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual("CAPACITY_OK", report["status"])
        categories = report["inventory"]["categories"]
        expected = {"S": 8192, "C": 8192, "M": 8192, "S_wal": 3, "S_shm": 5,
                    "S_journal": 7, "backup": 21, "evidence": 22, "witness": 23,
                    "protected": 24, "artifacts": 25, "git": 26, "temporary": 27}
        self.assertEqual(expected, {name: item["logical_bytes"] for name, item in categories.items()
                                    if item["file_names"]})
        self.assertEqual(before, self.snapshot())

        # Change only the pending payload and patch sizes, leaving the three DBs fixed.
        self.add("protected", 2048)
        self.add("artifacts", 4096)
        grown = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual(2072, grown["inventory"]["categories"]["protected"]["logical_bytes"])
        self.assertEqual(4121, grown["inventory"]["categories"]["artifacts"]["logical_bytes"])
        self.assertEqual(report["stages"], grown["stages"])

    def test_history_growth_changes_the_selected_database_estimate(self):
        before = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        with closing(sqlite3.connect(self.databases["S"])) as connection, connection:
            connection.executemany("INSERT INTO history VALUES (?, zeroblob(2048))",
                                   ((row,) for row in range(2, 10)))
        after = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        first = before["inventory"]["categories"]["S"]["logical_bytes"]
        last = after["inventory"]["categories"]["S"]["logical_bytes"]
        self.assertGreater(last, first)
        self.assertEqual(last - first, after["stages"][0]["required_bytes"] - before["stages"][0]["required_bytes"])
        self.assertEqual(2 * (last - first),
                         after["stages"][1]["required_bytes"] - before["stages"][1]["required_bytes"])

    def test_stage_lifetimes_and_existing_occupancy(self):
        self.add("backup", 13_000)
        report = capacity.inspect(self.plan, volume_probe=self.probe(19_456))
        self.assertEqual("CAPACITY_OK", report["status"])
        self.assertEqual([9216, 19456, 18432], [row["required_bytes"] for row in report["stages"]])
        self.assertEqual([0, 0, 0], [row["shortfall_bytes"] for row in report["stages"]])
        self.assertEqual({"copy": 16384, "scratch": 2048, "reserve": 1024},
                         report["stages"][1]["components_bytes"])

    def test_limited_space_keeps_media_and_reports_the_exact_shortfall(self):
        before = self.snapshot()
        for free, expected in ((19_457, 0), (19_456, 0), (19_455, 1), (0, 19_456)):
            with self.subTest(free=free):
                report = capacity.inspect(self.plan, volume_probe=self.probe(free))
                self.assertEqual("HOLD" if expected else "CAPACITY_OK", report["status"])
                restore = report["stages"][1]
                self.assertEqual(("restore", free, 19456, expected),
                                 tuple(restore[key] for key in ("stage", "available_bytes",
                                                                "required_bytes", "shortfall_bytes")))
                self.assertEqual("INSUFFICIENT_SPACE" if expected else None, restore["reason"])
        self.assertEqual(before, self.snapshot())

    def test_distinct_destinations_and_existing_backup_as_copy_source(self):
        self.add("backup", 5121)
        self.plan["allocations"] = [
            self.allocation("copy", "restore", "verify", 1, categories=["backup"]),
            self.allocation("scratch", "backup", "backup", 0, bytes=1),
            self.allocation("scratch", "verify", "verify", 2, bytes=1),
        ]
        probe = {
            str(self.destinations[0]): capacity.Volume(1, 512, 10_000),
            str(self.destinations[1]): capacity.Volume(2, 4096, 8191),
            str(self.destinations[2]): capacity.Volume(1, 512, 10_000),
        }
        report = capacity.inspect(self.plan, volume_probe=probe.__getitem__)
        self.assertEqual("HOLD", report["status"])
        self.assertEqual([512, 8192, 512, 8192], [row["required_bytes"] for row in report["stages"]])
        self.assertEqual([0, 1, 0, 1], [row["shortfall_bytes"] for row in report["stages"]])

    def test_unknown_free_space_allocation_unit_and_destination(self):
        cases = (
            (capacity.Volume(100, 1024, None), "FREE_SPACE_UNAVAILABLE", 19456),
            (capacity.Volume(100, None, 100_000), "ALLOCATION_UNIT_UNAVAILABLE", None),
        )
        for volume, reason, required in cases:
            with self.subTest(reason=reason):
                report = capacity.inspect(self.plan, volume_probe=lambda _path: volume)
                self.assertEqual("HOLD", report["status"])
                row = report["stages"][1]
                self.assertEqual((reason, required, None),
                                 (row["reason"], row["required_bytes"], row["shortfall_bytes"]))
        self.destinations[1].rmdir()
        report = capacity.inspect(self.plan)
        self.assertEqual("HOLD", report["status"])
        self.assertIn("DESTINATION_UNAVAILABLE", [row["reason"] for row in report["stages"]])

    def test_hardlink_aliases_use_one_existing_file_and_two_copy_allocations(self):
        original = self.add("evidence", 1025)
        alias = self.root / "artifact_alias"
        try:
            os.link(original, alias)
        except OSError as error:
            if error.errno not in (errno.EACCES, errno.EPERM, errno.ENOSYS, errno.ENOTSUP):
                raise
            self.skipTest(f"synthetic hardlink unavailable (errno={error.errno})")
        self.media["artifacts"].append(str(alias))
        self.plan["allocations"][0]["categories"] = ["evidence", "artifacts"]
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        existing = [entry for entry in report["inventory"]["volumes"].values() if entry["file_names"]]
        self.assertEqual((5, 4, 25_601), tuple(existing[0][key] for key in
                         ("file_names", "unique_files", "logical_bytes")))
        self.assertEqual(4096, report["stages"][0]["components_bytes"]["copy"])

    def test_inode_dedup_is_device_local(self):
        entries = [
            capacity.File("git", 1, 7, 5, 4096),
            capacity.File("artifacts", 1, 7, 5, 4096),
            capacity.File("backup", 2, 7, 5, 4096),
        ]
        self.assertEqual({"file_names": 3, "unique_files": 2, "logical_bytes": 10,
                          "allocated_file_bytes": 8192}, capacity.usage(entries))
        copies = [self.allocation("copy", "backup", "verify", 0, categories=["git", "artifacts"])]
        peaks, _, categories, _, _ = capacity.estimate(entries, copies, self.probe(100_000))
        self.assertEqual(2048, peaks["backup", 100]["copy"])
        self.assertEqual({"git", "artifacts"}, categories["backup", 100])

    def test_unobservable_media_and_unsupported_size_return_fixed_reasons(self):
        with patch.object(capacity, "MAX_DB_BYTES", 8192):
            self.assertEqual("CAPACITY_OK", capacity.inspect(self.plan, volume_probe=self.probe(100_000))["status"])
        with patch.object(capacity, "MAX_DB_BYTES", 8191):
            self.assertEqual({"status": "HOLD", "reason": "DB_SIZE_LIMIT"}, capacity.inspect(self.plan))
        self.media["witness"] = [str(self.root / "private-missing-witness")]
        self.assertEqual({"status": "HOLD", "reason": "INVENTORY_UNAVAILABLE"}, capacity.inspect(self.plan))

    def test_invalid_plan_and_overlapping_roles_hold(self):
        self.media["git"].append(str(self.databases["S"]))
        self.assertEqual({"status": "HOLD", "reason": "OVERLAPPING_OR_CHANGED_INPUT"},
                         capacity.inspect(self.plan))
        self.media["git"].clear()
        self.plan["allocations"].clear()
        self.assertEqual({"status": "HOLD", "reason": "INVALID_PLAN"}, capacity.inspect(self.plan))

    def test_native_probe_cli_and_no_sensitive_diagnostics(self):
        self.add("protected", 79)
        before = self.snapshot()
        script = Path(capacity.__file__)
        success = subprocess.run([sys.executable, "-B", str(script)], input=json.dumps(self.plan),
                                 capture_output=True, text=True, timeout=15)
        self.assertEqual(0, success.returncode, success.stdout)
        self.assertEqual("", success.stderr)
        report = json.loads(success.stdout)
        self.assertEqual("CAPACITY_OK", report["status"])
        self.assertEqual(1, len({row["volume"] for row in report["stages"]}))
        self.assertEqual(79, report["inventory"]["categories"]["protected"]["logical_bytes"])
        self.assertNotIn(self.root.name, success.stdout)
        self.assertEqual(before, self.snapshot())
        self.plan["databases"]["S"] = str(self.root / "private-missing.db")
        hold = subprocess.run([sys.executable, "-B", str(script)], input=json.dumps(self.plan),
                              capture_output=True, text=True, timeout=15)
        self.assertEqual(2, hold.returncode)
        self.assertEqual("", hold.stderr)
        self.assertEqual({"status": "HOLD", "reason": "INVENTORY_UNAVAILABLE"}, json.loads(hold.stdout))


if __name__ == "__main__":
    unittest.main(verbosity=2)
