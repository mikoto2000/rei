"""Compare saved Windows App Server observations with reviewed offline evidence."""

import argparse
from dataclasses import dataclass
import json
import re


MINIMUM_VERSION = (0, 180, 0)
VERSION_COMPONENT = r"(0|[1-9][0-9]{0,9})"
VERSION_OUTPUT = re.compile(r"codex-cli " + r"\.".join([VERSION_COMPONENT] * 3) + r"(?:\r?\n)?")
SHA256 = re.compile(r"[a-f0-9]{64}")
ARCHITECTURES = {"x86_64", "aarch64"}


@dataclass(frozen=True)
class Distribution:
    version: str
    architecture: str
    distribution_sha256: str
    executable_sha256: str


@dataclass(frozen=True)
class ProtocolEvidence:
    distribution: Distribution
    config_sha256: str
    protocol_evidence_sha256: str


# The CLI uses only records reviewed in the repository. Issue #833 registers none.
REVIEWED_DISTRIBUTIONS: frozenset[Distribution] = frozenset()
REVIEWED_PROTOCOLS: frozenset[ProtocolEvidence] = frozenset()


def evidence_fields(*digests):
    if any(digest is not None and not SHA256.fullmatch(digest) for digest in digests):
        return "INVALID"
    if None in digests:
        return "MISSING"
    return None


def diagnose(
    version_output,
    *,
    architecture=None,
    distribution_sha256=None,
    executable_sha256=None,
    config_sha256=None,
    protocol_evidence_sha256=None,
    reviewed_distributions=REVIEWED_DISTRIBUTIONS,
    reviewed_protocols=REVIEWED_PROTOCOLS,
):
    report = {
        "minimum_version": ".".join(map(str, MINIMUM_VERSION)),
        "observed_version": None,
        "version_floor": "INVALID_VERSION",
        "provenance": "NOT_CHECKED",
        "protocol": "NOT_CHECKED",
        "runtime_readiness": "NOT READY",
    }
    match = VERSION_OUTPUT.fullmatch(version_output)
    if match is None:
        return report

    version = ".".join(match.groups())
    report["observed_version"] = version
    if tuple(map(int, match.groups())) < MINIMUM_VERSION:
        report["version_floor"] = "BELOW_MINIMUM"
        return report

    report["version_floor"] = "MET"
    distribution_status = evidence_fields(distribution_sha256, executable_sha256)
    if architecture is not None and architecture not in ARCHITECTURES:
        distribution_status = "INVALID"
    if distribution_status is None and architecture is None:
        distribution_status = "MISSING"
    if distribution_status is not None:
        report["provenance"] = distribution_status
        return report

    distribution = Distribution(version, architecture, distribution_sha256, executable_sha256)
    if distribution not in reviewed_distributions:
        has_release_record = any(
            record.version == version and record.architecture == architecture
            for record in reviewed_distributions
        )
        report["provenance"] = "MISMATCH" if has_release_record else "UNVERIFIED"
        return report
    report["provenance"] = "MATCHED"

    protocol_status = evidence_fields(config_sha256, protocol_evidence_sha256)
    if protocol_status is not None:
        report["protocol"] = protocol_status
    elif ProtocolEvidence(distribution, config_sha256, protocol_evidence_sha256) in reviewed_protocols:
        report["protocol"] = "MATCHED"
    elif any(record.distribution == distribution for record in reviewed_protocols):
        report["protocol"] = "MISMATCH"
    else:
        report["protocol"] = "UNVERIFIED"
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("version_output", help="Previously recorded stdout from codex --version")
    parser.add_argument("--architecture", help="Windows release architecture (x86_64 or aarch64)")
    parser.add_argument("--distribution-sha256", help="Recorded SHA-256 of the distribution archive")
    parser.add_argument("--executable-sha256", help="Recorded SHA-256 of the native executable")
    parser.add_argument("--config-sha256", help="Recorded SHA-256 of the fixed configuration")
    parser.add_argument("--protocol-evidence-sha256", help="SHA-256 of the protocol evidence report")
    print(json.dumps(diagnose(**vars(parser.parse_args())), sort_keys=True))
    return 1  # This report is diagnostic only. It never grants runtime readiness.


if __name__ == "__main__":
    raise SystemExit(main())
