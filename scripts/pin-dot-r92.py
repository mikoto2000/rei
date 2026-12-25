#!/usr/bin/env python3
"""Verify the #704 inputs and print immutable calibration pins, without building or running cells."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


RUNTIME_PATHS = ("src/main", "pom.xml", ".mvn", "mvnw", "mvnw.cmd")
SUMMARIZER = "scripts/summarize-dot-r92.py"


def git(repo, *args):
    return subprocess.check_output(
        ["git", "--no-optional-locks", "-C", str(repo), *args]
    )


def commit(repo, value):
    if not re.fullmatch(r"[0-9a-fA-F]{40}", value):
        raise ValueError("Supply a complete Git commit SHA")
    return git(repo, "rev-parse", "--verify", value + "^{commit}").decode().strip()


def pins_for(repo, product, harness):
    product, harness = commit(repo, product), commit(repo, harness)
    if git(repo, "rev-parse", "HEAD").decode().strip() != harness:
        raise ValueError("The calibration checkout HEAD differs from the harness pin")
    if git(repo, "status", "--porcelain", "--untracked-files=normal"):
        raise ValueError("The calibration checkout has working tree changes")
    if git(repo, "diff", "--name-only", product, harness, "--", *RUNTIME_PATHS):
        raise ValueError("The harness checkout has different product or build inputs")
    script = git(repo, "show", f"{harness}:{SUMMARIZER}")
    if (repo / SUMMARIZER).read_bytes() != script:
        raise ValueError("The checked-out summarizer differs from the pinned bytes")
    return {
        "productSha": product,
        "productSourceTree": git(repo, "rev-parse", f"{product}:src/main").decode().strip(),
        "harnessSha": harness,
        "harnessTree": git(repo, "rev-parse", f"{harness}^{{tree}}").decode().strip(),
        "summarizerSha256": hashlib.sha256(script).hexdigest(),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--product-sha", required=True)
    parser.add_argument("--harness-sha", required=True)
    parser.add_argument("--output", type=Path, help="UTF-8 pin file outside the tracked checkout")
    args = parser.parse_args()
    try:
        encoded = json.dumps(pins_for(args.repo, args.product_sha, args.harness_sha), indent=2)
        if args.output:
            args.output.write_text(encoded + "\n", encoding="utf-8", newline="\n")
        else:
            print(encoded)
    except (OSError, subprocess.CalledProcessError, ValueError) as error:
        parser.exit(1, f"{error}\n")
