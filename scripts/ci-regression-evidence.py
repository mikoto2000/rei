"""Compare sanitized Surefire evidence and prepare an opt-in Windows shard pilot."""

import argparse
from collections import defaultdict
from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


DELEGATION = "dev.mikoto2000.rei.subagent.delegation."
METHOD_SPLITS = {DELEGATION + name for name in (
    "PlanShellExecutionTest", "DelegationShellIntegrationTest",
)}
JAVA_NAME = re.compile(r"[\w$]+(?:\.[\w$]+)*", re.ASCII)
JAVA_CASE = re.compile(r"([A-Za-z_$][\w$]*)(?:\([^()]*\))?(?:\[[1-9]\d*\])?", re.ASCII)
DEFAULT_SKIPS = Path(__file__).resolve().parents[1] / "config/test-expected-skips.json"


@dataclass
class Evidence:
    cases: dict
    case_seconds: dict
    suite_seconds: dict


def seconds(node):
    value = Decimal(node.attrib["time"])
    if not value.is_finite() or value < 0:
        raise ValueError("Invalid XML elapsed time")
    return value


def read_evidence(directories, *, use_testcase_classname=False):
    evidence = Evidence({}, {}, defaultdict(Decimal))
    for directory in directories:
        files = sorted(directory.glob("TEST-*.xml"))
        if not files:
            raise ValueError(f"No report files in {directory}")
        for file in files:
            suite = ET.parse(file).getroot()
            if suite.tag != "testsuite" or not JAVA_NAME.fullmatch(suite.get("name", "")):
                raise ValueError("Invalid suite identity")
            suite_name = suite.attrib["name"]
            if int(suite.attrib["failures"]) or int(suite.attrib["errors"]):
                raise ValueError(f"Failed suite: {suite_name}")
            cases = suite.findall("testcase")
            if len(cases) != int(suite.attrib["tests"]) or len(cases) != len(suite):
                raise ValueError(f"Incomplete or unsanitized suite: {suite_name}")
            evidence.suite_seconds[suite_name] += seconds(suite)
            skips = 0
            for case in cases:
                name = case.attrib["name"]
                testcase_suite = suite_name
                if use_testcase_classname:
                    # Surefire can report @Nested cases inside the enclosing suite's XML.
                    testcase_suite = case.attrib["classname"]
                    if not JAVA_NAME.fullmatch(testcase_suite) or (
                        testcase_suite != suite_name and not testcase_suite.startswith(suite_name + "$")
                    ):
                        raise ValueError(f"Inconsistent testcase class in {suite_name}")
                key = (testcase_suite, name)
                if not name or key in evidence.cases:
                    raise ValueError(f"Missing or duplicate testcase identity in {suite_name}")
                if not len(case):
                    outcome = ("Passed", "")
                elif len(case) == 1 and case[0].tag == "skipped" and not (case[0].text or "").strip():
                    outcome = ("Skipped", case[0].attrib["message"])
                    skips += 1
                else:
                    raise ValueError(f"Failed or unsanitized testcase in {suite_name}")
                evidence.cases[key] = outcome
                evidence.case_seconds[key] = seconds(case)
            if skips != int(suite.attrib["skipped"]):
                raise ValueError(f"Inconsistent skipped count in {suite_name}")
    if not evidence.cases:
        raise ValueError("Empty testcase inventory")
    return evidence


def digest(cases):
    lines = (
        json.dumps([*key, *cases[key]], ensure_ascii=False, separators=(",", ":")) + "\n"
        for key in sorted(cases)
    )
    return hashlib.sha256("".join(lines).encode("utf-8")).hexdigest()


def summary(cases):
    return {
        "testCases": len(cases),
        "skipped": sum(result == "Skipped" for result, _ in cases.values()),
        "sha256": digest(cases),
    }


def verify_skips(cases, skip_file, targeted=False):
    entries = json.loads(skip_file.read_text(encoding="utf-8-sig"))
    allowed = {(entry["Suite"], entry["Method"]): entry["Reason"] for entry in entries}
    if len(allowed) != len(entries) or not all(allowed.values()):
        raise ValueError("Invalid expected skip inventory")
    if targeted:
        allowed = {key: value for key, value in allowed.items() if key in cases}
    observed = {key: reason for key, (result, reason) in cases.items() if result == "Skipped"}
    if allowed != observed:
        raise ValueError("Expected skip identities or reasons differ")


def read_baseline(args):
    evidence = read_evidence(args.baseline)
    verify_skips(evidence.cases, args.expected_skips, getattr(args, "targeted", False))
    if args.expected_digest and digest(evidence.cases) != args.expected_digest:
        raise ValueError("Baseline fingerprint differs from the recorded run")
    return evidence


def compare(args):
    before = read_baseline(args).cases
    after = read_evidence(args.candidate).cases
    missing = sorted(before.keys() - after.keys())
    added = sorted(after.keys() - before.keys())
    changed = sorted(key for key in before.keys() & after.keys() if before[key] != after[key])
    verified = not (missing or added or changed)
    report = {
        "scope": "targeted" if args.targeted else "full",
        "baseline": summary(before), "candidate": summary(after),
        "missing": missing, "added": added, "changedOutcomeOrSkipReason": changed,
        "verified": verified,
    }
    write_json(args.output, report)
    if not verified:
        raise ValueError("Case identity or outcome mismatch; see comparison report")


def selector(key):
    suite, case = key
    top_level = suite.split("$", maxsplit=1)[0]
    if suite not in METHOD_SPLITS:
        return top_level.replace(".", "/") + ".java"
    method = JAVA_CASE.fullmatch(case)
    if not method:
        raise ValueError(f"Cannot allocate testcase to a verified method selector in {suite}")
    return f"{top_level}#{method[1]}"


def architecture_selectors(path):
    entries = path.read_text(encoding="utf-8-sig").splitlines()
    if not entries or len(set(entries)) != len(entries) or not all(
        re.fullmatch(r"(?:[A-Za-z_$][\w$]*/)*[A-Za-z_$][\w$]*\.java", entry, re.ASCII)
        for entry in entries
    ):
        raise ValueError("Invalid architecture class list")
    return set(entries)


def make_plan(evidence, count, pinned):
    if not 2 <= count <= 16:
        raise ValueError("Pilot shard count must be between 2 and 16")
    groups = defaultdict(list)
    for key in evidence.cases:
        groups[selector(key)].append(key)
    if not pinned.issubset(groups):
        raise ValueError("Architecture selection is missing from evidence")
    weights = defaultdict(Decimal)
    per_suite = defaultdict(Decimal)
    suite_count = defaultdict(int)
    for (suite, _), elapsed in evidence.case_seconds.items():
        per_suite[suite] += elapsed
        suite_count[suite] += 1
    for name, members in groups.items():
        for key in members:
            suite = key[0]
            residual = max(Decimal(0), evidence.suite_seconds[suite] - per_suite[suite])
            weights[name] += evidence.case_seconds[key] + residual / suite_count[suite]

    assignments = [[] for _ in range(count)]
    loads = [Decimal(0)] * count
    for name in sorted(groups, key=lambda name: (name not in pinned, -weights[name], name)):
        # Fill every lane before reusing one, including groups with zero measured time.
        index = 0 if name in pinned else min(
            range(count), key=lambda i: (bool(assignments[i]), loads[i], i)
        )
        assignments[index].append(name)
        loads[index] += weights[name]
    if not all(assignments):
        raise ValueError("The candidate has an empty lane")
    shards = []
    for index, names in enumerate(assignments):
        tests = {key: evidence.cases[key] for name in names for key in groups[name]}
        shards.append({
            "name": f"shard-{index + 1:02d}",
            "architecture": index == 0,
            "selectors": sorted(names),
            "estimatedSuiteSeconds": round(float(loads[index]), 3),
            **summary(tests),
        })
    return shards


def plan(args):
    evidence = read_baseline(args)
    pinned = architecture_selectors(args.architecture)
    shards = make_plan(evidence, args.shards, pinned)
    args.output.mkdir(parents=True, exist_ok=False)
    for shard in shards:
        path = args.output / (shard["name"] + ".txt")
        path.write_text("\n".join(shard["selectors"]) + "\n", encoding="utf-8", newline="\n")
    write_json(args.output / "plan.json", {"baseline": summary(evidence.cases), "shards": shards})


def verify_plan(args):
    if args.output.exists():
        raise ValueError("Use a new output path for each shard verification")
    evidence = read_baseline(args)
    planned = json.loads(args.plan.read_text(encoding="utf-8"))
    pinned = architecture_selectors(args.architecture)
    expected = make_plan(evidence, len(planned["shards"]), pinned)
    if planned != {"baseline": summary(evidence.cases), "shards": expected}:
        raise ValueError("Plan differs from deterministic baseline assignment")
    expected_dirs = {shard["name"] for shard in expected}
    actual_dirs = {path.name for path in args.candidate.iterdir() if path.is_dir()}
    if actual_dirs != expected_dirs:
        raise ValueError("Missing or unexpected shard evidence")
    all_cases = {}
    for shard in expected:
        actual = read_evidence([args.candidate / shard["name"]]).cases
        assigned = set(shard["selectors"])
        planned_cases = {
            key: outcome for key, outcome in evidence.cases.items()
            if selector(key) in assigned
        }
        if actual != planned_cases or all_cases.keys() & actual.keys():
            raise ValueError(f"Case, outcome or shard assignment differs in {shard['name']}")
        all_cases.update(actual)
    if all_cases != evidence.cases:
        raise ValueError("Combined candidate evidence differs from complete baseline")
    write_json(args.output, {"verified": True, **summary(all_cases)})


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8", newline="\n") as report:
        json.dump(data, report, ensure_ascii=False, indent=2)
        report.write("\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for action in (compare, plan, verify_plan):
        command = commands.add_parser(action.__name__.replace("_", "-"))
        command.set_defaults(action=action)
        command.add_argument("--baseline", nargs="+", type=Path, required=True)
        command.add_argument("--expected-skips", type=Path, default=DEFAULT_SKIPS)
        command.add_argument("--expected-digest")
        command.add_argument("--output", type=Path, required=True)
        if action is compare:
            command.add_argument("--candidate", nargs="+", type=Path, required=True)
            command.add_argument("--targeted", action="store_true", help="Compare a scoped A/B sample")
        else:
            command.add_argument("--architecture", type=Path, required=True)
        if action is plan:
            command.add_argument("--shards", type=int, choices=range(2, 17), required=True)
        if action is verify_plan:
            command.add_argument("--candidate", type=Path, required=True)
            command.add_argument("--plan", type=Path, required=True)
    args = parser.parse_args()
    try:
        args.action(args)
    except (ValueError, OSError, KeyError, InvalidOperation, ET.ParseError) as error:
        parser.exit(1, f"{parser.prog}: {error}\n")
    print(f"Wrote {args.output}")


if __name__ == "__main__":
    main()
