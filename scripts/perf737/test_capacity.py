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
from types import SimpleNamespace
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
                self.allocation("copy", "backup", "verify", 0, categories=list(capacity.REQUIRED_MEDIA)),
                self.allocation("copy", "restore", "verify", 1, categories=list(capacity.REQUIRED_MEDIA)),
                self.allocation("scratch", "restore", "restore", 1, bytes=1025, inodes=1),
                self.allocation("scratch", "verify", "verify", 2, bytes=1, inodes=1),
                self.allocation("reserve", "backup", "verify", 0, bytes=1, inodes=0),
                self.allocation("reserve", "restore", "verify", 1, bytes=1, inodes=0),
            ],
        }
        self.add("witness", 1)

    def allocation(self, kind, start, end, destination, **size):
        if kind == "copy":
            size.setdefault("directory_bytes_per_entry", 4096)
        return {"from": start, "through": end, "kind": kind,
                "destination": str(self.destinations[destination]), **size}

    def add(self, category, size):
        path = self.root / f"{category}-{len(self.media[category])}"
        path.write_bytes(b"x" * size)
        self.media[category].append(str(path))
        return path

    def include(self, *categories):
        for copy in self.plan["allocations"][:2]:
            copy["categories"].extend(categories)

    def compact_databases(self):
        for path in self.databases.values():
            with closing(sqlite3.connect(path)) as connection:
                connection.execute("PRAGMA page_size = 512")
                connection.execute("VACUUM")
            self.assertEqual(1024, path.stat().st_size)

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
        self.add("protected", 24)
        self.add("artifacts", 25)
        self.add("git", 26)
        self.add("temporary", 27)
        for suffix, size in zip(capacity.SIDECARS, (3, 5, 7), strict=True):
            self.databases["S"].with_name(f"S.db-{suffix}").write_bytes(b"x" * size)
        self.include("S_wal", "S_shm", "S_journal", "evidence", "protected", "artifacts", "git")
        before = self.snapshot()
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual("CAPACITY_OK", report["status"])
        categories = report["inventory"]["categories"]
        expected = {"S": 8192, "C": 8192, "M": 8192, "S_wal": 3, "S_shm": 5,
                    "S_journal": 7, "backup": 21, "evidence": 22, "witness": 1,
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
        self.assertEqual([6144, 12288, 12288], [
            after["required_bytes"] - prior["required_bytes"]
            for prior, after in zip(report["stages"], grown["stages"], strict=True)
        ])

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
        report = capacity.inspect(self.plan, volume_probe=self.probe(63_488))
        self.assertEqual("CAPACITY_OK", report["status"])
        self.assertEqual([30720, 63488, 62464], [row["required_bytes"] for row in report["stages"]])
        self.assertEqual([0, 0, 0], [row["shortfall_bytes"] for row in report["stages"]])
        self.assertEqual({"copy": 51200, "directories": 8192, "scratch": 2048, "reserve": 2048},
                         report["stages"][1]["components_bytes"])

    def test_limited_space_keeps_media_and_reports_the_exact_shortfall(self):
        before = self.snapshot()
        for free, expected in ((63_489, 0), (63_488, 0), (63_487, 1), (0, 63_488)):
            with self.subTest(free=free):
                report = capacity.inspect(self.plan, volume_probe=self.probe(free))
                self.assertEqual("HOLD" if expected else "CAPACITY_OK", report["status"])
                restore = report["stages"][1]
                self.assertEqual(("restore", free, 63488, expected),
                                 tuple(restore[key] for key in ("stage", "available_bytes",
                                                                "required_bytes", "shortfall_bytes")))
                self.assertEqual("INSUFFICIENT_SPACE" if expected else None, restore["reason"])
                self.assertEqual(max(0, free - 63_488), restore["remaining_bytes"])
        self.assertEqual(before, self.snapshot())

    def test_distinct_destinations_and_existing_backup_occupancy(self):
        self.add("backup", 5121)
        probe = {
            str(self.destinations[0]): capacity.Volume(1, 512, 40_000),
            str(self.destinations[1]): capacity.Volume(2, 4096, 40_959),
            str(self.destinations[2]): capacity.Volume(1, 512, 39_999),
        }
        report = capacity.inspect(self.plan, volume_probe=probe.__getitem__)
        self.assertEqual("HOLD", report["status"])
        self.assertEqual([29696, 29696, 40960, 30208, 36864],
                         [row["required_bytes"] for row in report["stages"]])
        self.assertEqual([0, 0, 1, 0, 0], [row["shortfall_bytes"] for row in report["stages"]])
        self.assertEqual(39_999, report["stages"][0]["available_bytes"])

    def test_unknown_free_space_allocation_unit_and_destination(self):
        cases = (
            (capacity.Volume(100, 1024, None), "FREE_SPACE_UNAVAILABLE", 63488),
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
        self.plan["allocations"][1]["destination"] = "relative-private-path"
        report = capacity.inspect(self.plan)
        self.assertEqual("HOLD", report["status"])
        self.assertIn("INVALID_DESTINATION", [row["reason"] for row in report["stages"]])
        self.assertNotIn("relative-private-path", json.dumps(report))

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
        self.include("evidence", "artifacts")
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        existing = [entry for entry in report["inventory"]["volumes"].values() if entry["file_names"]]
        self.assertEqual((6, 5, 25_602), tuple(existing[0][key] for key in
                         ("file_names", "unique_files", "logical_bytes")))
        self.assertEqual(29696, report["stages"][0]["components_bytes"]["copy"])

    def test_inode_dedup_is_device_local(self):
        entries = [
            capacity.File("git", 1, 7, 5, 4096),
            capacity.File("artifacts", 1, 7, 5, 4096),
            capacity.File("backup", 2, 7, 5, 4096),
        ]
        self.assertEqual({"file_names": 3, "unique_files": 2, "directories": 0, "logical_bytes": 10,
                          "allocated_file_bytes": 8192}, capacity.usage(entries))
        entries.extend(capacity.File(role, 1, index, 1, 4096)
                       for index, role in enumerate(capacity.REQUIRED_MEDIA, 20))
        self.include("git", "artifacts")
        peaks, _, categories, inodes, _, _ = capacity.estimate(
            entries, self.plan["allocations"], self.probe(100_000),
        )
        self.assertEqual(6144, peaks["backup", 100]["copy"])
        self.assertEqual({*capacity.REQUIRED_MEDIA, "git", "artifacts"}, categories["backup", 100])
        self.assertEqual(7, inodes["backup", 100])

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

    def test_review_witness_omission_and_scratch_only_hold(self):
        self.compact_databases()
        self.plan["allocations"] = self.plan["allocations"][:2] + self.plan["allocations"][-2:]
        for copy in self.plan["allocations"][:2]:
            copy["directory_bytes_per_entry"] = 1024
        before = self.snapshot()
        complete = capacity.inspect(self.plan, volume_probe=self.probe(7168))
        self.assertEqual("HOLD", complete["status"])
        restore = complete["stages"][1]
        self.assertEqual(8192, restore["components_bytes"]["copy"])
        self.assertEqual((12288, 7168, 5120), tuple(restore[key] for key in
                         ("required_bytes", "available_bytes", "shortfall_bytes")))

        self.plan["allocations"][0]["categories"].remove("witness")
        omitted = capacity.inspect(self.plan, volume_probe=self.probe(7168))
        self.assertEqual({"status": "HOLD", "reason": "COPY_MEDIA_MISSING", "stage": "backup",
                          "categories": ["witness"]}, omitted)
        self.plan["allocations"] = [self.allocation("scratch", "backup", "verify", 0, bytes=1, inodes=1)]
        scratch = capacity.inspect(self.plan, volume_probe=self.probe(7168))
        self.assertEqual({"status": "HOLD", "reason": "REQUIRED_COPY_MISSING", "stage": "backup"}, scratch)
        self.assertEqual(before, self.snapshot())

    def test_retention_and_unobserved_media_hold(self):
        backup, restore = self.plan["allocations"][:2]
        for copy in (backup, restore):
            copy["through"] = "restore"
            self.assertEqual({"status": "HOLD", "reason": "COPY_RETENTION_INCOMPLETE", "stage": copy["from"]},
                             capacity.inspect(self.plan, volume_probe=self.probe(100_000)))
            copy["through"] = "verify"
        backup["categories"].append("evidence")
        self.assertEqual({"status": "HOLD", "reason": "COPY_MEDIA_UNOBSERVED", "stage": "backup",
                          "categories": ["evidence"]}, capacity.inspect(self.plan))
        backup["categories"].remove("evidence")
        self.media["witness"].clear()
        self.assertEqual({"status": "HOLD", "reason": "REQUIRED_MEDIA_MISSING", "categories": ["witness"]},
                         capacity.inspect(self.plan))

    def test_database_and_sidecar_directories_hold_without_mutation(self):
        self.databases["S"].rename(self.root / "saved-source")
        self.databases["S"].mkdir()
        before = self.snapshot()
        self.assertEqual({"status": "HOLD", "reason": "DB_MEDIA_NOT_REGULAR", "categories": ["S"]},
                         capacity.inspect(self.plan))
        self.assertEqual(before, self.snapshot())
        self.databases["S"].rmdir()
        (self.root / "saved-source").rename(self.databases["S"])
        for suffix in capacity.SIDECARS:
            with self.subTest(suffix=suffix):
                path = self.databases["S"].with_name(f"S.db-{suffix}")
                path.mkdir()
                before = self.snapshot()
                self.assertEqual({"status": "HOLD", "reason": "DB_MEDIA_NOT_REGULAR",
                                  "categories": [f"S_{suffix}"]}, capacity.inspect(self.plan))
                self.assertEqual(before, self.snapshot())
                path.rmdir()

    def test_directory_blocks_and_reserve_are_required_through_verification(self):
        tree = self.root / "evidence-tree"
        tree.mkdir()
        (tree / "empty").mkdir()
        self.media["evidence"].append(str(tree))
        self.include("evidence")
        before = self.snapshot()
        # Two copies, each with one new root and two observed directories.
        report = capacity.inspect(self.plan, volume_probe=self.probe(79_871))
        restore = report["stages"][1]
        self.assertEqual((79_872, 24_576, 1), (restore["required_bytes"],
                         restore["components_bytes"]["directories"], restore["shortfall_bytes"]))
        self.assertEqual("HOLD", report["status"])
        backup = self.plan["allocations"][0]
        backup.pop("directory_bytes_per_entry")
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual("DIRECTORY_BUDGET_UNCONFIRMED", report["stages"][0]["reason"])
        self.assertIsNone(report["stages"][0]["required_bytes"])
        backup["directory_bytes_per_entry"] = 1023
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual("DIRECTORY_BUDGET_TOO_SMALL", report["stages"][0]["reason"])
        backup["directory_bytes_per_entry"] = 4096
        with patch.object(capacity, "inventory", return_value=[
            *capacity.inventory(self.plan["databases"], self.media),
            capacity.File("evidence", 200, 77, 1024, 8192, directory=True),
        ]):
            report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
            self.assertEqual("DIRECTORY_BUDGET_TOO_SMALL", report["stages"][0]["reason"])
        reserve = self.plan["allocations"].pop()
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual("RESERVE_MISSING", report["stages"][1]["reason"])
        self.plan["allocations"].append(reserve)
        self.plan["allocations"][-1]["through"] = "restore"
        report = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        self.assertEqual("RESERVE_MISSING", report["stages"][2]["reason"])
        self.assertIsNone(report["stages"][2]["required_bytes"])
        reserve["through"] = "verify"
        self.assertEqual("CAPACITY_OK", capacity.inspect(self.plan, volume_probe=self.probe(100_000))["status"])
        self.assertEqual(before, self.snapshot())

    def test_linux_inode_capacity_counts_new_files_directories_and_temporary_outputs(self):
        tree = self.root / "evidence-tree"
        tree.mkdir()
        (tree / "empty-subdir").mkdir()
        (tree / "proof").write_bytes(b"synthetic")
        self.media["evidence"].append(str(tree))
        self.include("evidence")
        before = self.snapshot()
        linux_cases = ((0, 100, "INSUFFICIENT_INODES", 17, 0),
                       (17, 100, None, 0, 0),
                       (18, 100, None, 0, 1),
                       (0, 0, "INODE_CAPACITY_UNAVAILABLE", None, None))
        for free, total, expected, shortfall, remaining in linux_cases:
            with self.subTest(free=free, total=total):
                linux = SimpleNamespace(f_flag=0, f_bavail=100, f_frsize=1024, f_favail=free, f_files=total)
                with patch.object(capacity.os, "name", "posix"), patch.object(capacity.sys, "platform", "linux"), \
                     patch.object(capacity.os, "ST_RDONLY", 1, create=True), \
                     patch.object(capacity.os, "statvfs", return_value=linux, create=True):
                    volume = capacity.Volume(100, *capacity.disk_space(None))
                result = capacity.inspect(self.plan, volume_probe=lambda _path: volume)
                self.assertEqual("HOLD" if expected else "CAPACITY_OK", result["status"])
                self.assertEqual(2, result["inventory"]["categories"]["evidence"]["directories"])
                restore = result["stages"][1]
                self.assertEqual((17, shortfall, remaining, expected), tuple(restore[key] for key in
                                 ("required_inodes", "shortfall_inodes", "remaining_inodes", "reason")))
                self.assertEqual(102_400, restore["available_bytes"])
        self.assertEqual(before, self.snapshot())

    def test_unmodelled_destination_and_windows_entry_counters(self):
        with patch.object(capacity.os, "name", "posix"), patch.object(capacity.sys, "platform", "darwin"):
            with self.assertRaisesRegex(capacity.Hold, "^DESTINATION_FILESYSTEM_UNSUPPORTED$"):
                capacity.disk_space(None)
        result = capacity.inspect(self.plan, volume_probe=self.probe(100_000))
        for row in result["stages"]:
            self.assertEqual("NOT_APPLICABLE", row["inode_status"])
            self.assertIsNone(row["available_inodes"])
            self.assertIsNone(row["required_inodes"])

    def test_native_probe_cli_and_no_sensitive_diagnostics(self):
        self.add("protected", 79)
        self.include("protected")
        before = self.snapshot()
        script = Path(capacity.__file__)
        success = subprocess.run([sys.executable, "-B", str(script)], input=json.dumps(self.plan),
                                 capture_output=True, text=True, timeout=15)
        self.assertEqual(0, success.returncode, success.stdout)
        self.assertEqual("", success.stderr)
        report = json.loads(success.stdout)
        self.assertEqual("CAPACITY_OK", report["status"])
        self.assertEqual(1, len({row["volume"] for row in report["stages"]}))
        expected_inode_status = "NOT_APPLICABLE" if os.name == "nt" else "OBSERVED"
        self.assertEqual({expected_inode_status}, {row["inode_status"] for row in report["stages"]})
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
