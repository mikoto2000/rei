from dataclasses import replace
import json
from pathlib import Path
import subprocess
import sys
import unittest

import windows_app_server_compatibility as compatibility


class WindowsAppServerCompatibilityTest(unittest.TestCase):
    observations = {
        "architecture": "x86_64",
        "distribution_sha256": "a" * 64,
        "executable_sha256": "b" * 64,
        "config_sha256": "c" * 64,
        "protocol_evidence_sha256": "d" * 64,
    }
    distribution = compatibility.Distribution("0.180.0", "x86_64", "a" * 64, "b" * 64)
    protocol = compatibility.ProtocolEvidence(distribution, "c" * 64, "d" * 64)

    def diagnose(self, output="codex-cli 0.180.0", **changes):
        report = compatibility.diagnose(
            output,
            **(self.observations | changes),
            reviewed_distributions=frozenset({self.distribution}),
            reviewed_protocols=frozenset({self.protocol}),
        )
        self.assertEqual("NOT READY", report["runtime_readiness"])
        return report

    def test_minimum_is_numeric(self):
        for version, expected in {
            "0.99.999": "BELOW_MINIMUM",
            "0.162.1": "BELOW_MINIMUM",
            "0.179.9": "BELOW_MINIMUM",
            "0.180.0": "MET",
            "0.180.1": "MET",
            "0.1000.0": "MET",
            "1.0.0": "MET",
        }.items():
            with self.subTest(version=version):
                report = self.diagnose(f"codex-cli {version}\r\n")
                self.assertEqual(version, report["observed_version"])
                self.assertEqual(expected, report["version_floor"])
                if expected == "BELOW_MINIMUM":
                    self.assertEqual("NOT_CHECKED", report["provenance"])
                    self.assertEqual("NOT_CHECKED", report["protocol"])

    def test_invalid_version_cannot_use_evidence(self):
        for output in (
            "", "0.180.0", "codex-cli 0.180", "codex-cli v0.180.0",
            "codex-cli 0.180.00", "codex-cli 0.0180.0", "codex-cli -1.180.0",
            "codex-cli 0.180.0-rc.1", "codex-cli 0.180.0+build",
            "codex-cli 0.180.0\nother", "codex-cli 0.180.0\n\n", "codex-cli 0.180.0 ",
            "codex-cli ０.180.0", "codex-cli 0.180.0\x00", f"codex-cli 0.{'9' * 100}.0",
        ):
            with self.subTest(output=output):
                report = self.diagnose(output)
                self.assertEqual("INVALID_VERSION", report["version_floor"])
                self.assertIsNone(report["observed_version"])
                self.assertEqual("NOT_CHECKED", report["provenance"])
                self.assertEqual("NOT_CHECKED", report["protocol"])

    def test_future_version_cannot_reuse_evidence_from_minimum_version(self):
        report = self.diagnose("codex-cli 0.180.1")
        self.assertEqual("MET", report["version_floor"])
        self.assertEqual("UNVERIFIED", report["provenance"])
        self.assertEqual("NOT_CHECKED", report["protocol"])

    def test_every_evidence_input_is_required_and_validated(self):
        for field in self.observations:
            status = "provenance" if field in {
                "architecture", "distribution_sha256", "executable_sha256"
            } else "protocol"
            with self.subTest(field=field):
                self.assertEqual("MISSING", self.diagnose(**{field: None})[status])
                self.assertEqual("INVALID", self.diagnose(**{field: "invalid"})[status])

    def test_changed_distribution_stops_protocol_check(self):
        for field, different in {
            "architecture": "aarch64",
            "distribution_sha256": "e" * 64,
            "executable_sha256": "e" * 64,
        }.items():
            with self.subTest(field=field):
                report = self.diagnose(**{field: different})
                self.assertEqual("MET", report["version_floor"])
                expected = "UNVERIFIED" if field == "architecture" else "MISMATCH"
                self.assertEqual(expected, report["provenance"])
                self.assertEqual("NOT_CHECKED", report["protocol"])

    def test_other_distribution_cannot_supply_protocol_evidence(self):
        for field, different in {
            "version": "0.179.9",
            "architecture": "aarch64",
            "distribution_sha256": "e" * 64,
            "executable_sha256": "e" * 64,
        }.items():
            with self.subTest(field=field):
                other_distribution = replace(self.distribution, **{field: different})
                other_protocol = replace(self.protocol, distribution=other_distribution)
                report = compatibility.diagnose(
                    "codex-cli 0.180.0",
                    **self.observations,
                    reviewed_distributions=frozenset({self.distribution, other_distribution}),
                    reviewed_protocols=frozenset({other_protocol}),
                )
                self.assertEqual("MET", report["version_floor"])
                self.assertEqual("MATCHED", report["provenance"])
                self.assertEqual("UNVERIFIED", report["protocol"])
                self.assertEqual("NOT READY", report["runtime_readiness"])

    def test_reviewed_distribution_cannot_supply_protocol_evidence(self):
        report = compatibility.diagnose(
            "codex-cli 0.180.0",
            **self.observations,
            reviewed_distributions=frozenset({self.distribution}),
        )
        self.assertEqual("MET", report["version_floor"])
        self.assertEqual("MATCHED", report["provenance"])
        self.assertEqual("UNVERIFIED", report["protocol"])
        self.assertEqual("NOT READY", report["runtime_readiness"])

        for field in ("config_sha256", "protocol_evidence_sha256"):
            with self.subTest(field=field):
                report = self.diagnose(**{field: "e" * 64})
                self.assertEqual("MATCHED", report["provenance"])
                self.assertEqual("MISMATCH", report["protocol"])

    def test_matching_protocol_evidence_requires_matching_provenance(self):
        different_distribution = compatibility.Distribution("0.180.0", "x86_64", "a" * 64, "e" * 64)
        for provenance, records in (
            ("UNVERIFIED", frozenset()),
            ("MISMATCH", frozenset({different_distribution})),
        ):
            with self.subTest(provenance=provenance):
                report = compatibility.diagnose(
                    "codex-cli 0.180.0",
                    **self.observations,
                    reviewed_distributions=records,
                    reviewed_protocols=frozenset({self.protocol}),
                )
                self.assertEqual("MET", report["version_floor"])
                self.assertEqual(provenance, report["provenance"])
                self.assertEqual("NOT_CHECKED", report["protocol"])
                self.assertEqual("NOT READY", report["runtime_readiness"])

    def test_minimum_and_later_versions_share_the_diagnostic_contract(self):
        for version in ("0.180.0", "0.180.1", "1.0.0"):
            with self.subTest(version=version):
                distribution = replace(self.distribution, version=version)
                protocol = replace(self.protocol, distribution=distribution)
                report = compatibility.diagnose(
                    f"codex-cli {version}\n",
                    **self.observations,
                    reviewed_distributions=frozenset({distribution}),
                    reviewed_protocols=frozenset({protocol}),
                )
                self.assertEqual("MET", report["version_floor"])
                self.assertEqual("MATCHED", report["provenance"])
                self.assertEqual("MATCHED", report["protocol"])
                self.assertEqual("NOT READY", report["runtime_readiness"])

    def test_cli_does_not_treat_supplied_observations_as_reviewed_records(self):
        script = Path(compatibility.__file__).resolve()
        args = [sys.executable, str(script), "codex-cli 0.180.0"]
        for field, value in self.observations.items():
            args.extend(["--" + field.replace("_", "-"), value])
        result = subprocess.run(args, capture_output=True, text=True, timeout=10, check=False)
        self.assertEqual(1, result.returncode)
        self.assertEqual("", result.stderr)
        report = json.loads(result.stdout)
        self.assertEqual("MET", report["version_floor"])
        self.assertEqual("UNVERIFIED", report["provenance"])
        self.assertEqual("NOT_CHECKED", report["protocol"])
        self.assertEqual("NOT READY", report["runtime_readiness"])


if __name__ == "__main__":
    unittest.main()
