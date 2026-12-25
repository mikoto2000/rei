"""Validate #701 sample manifests and report nearest-rank statistics across independent trials."""

import argparse
from collections import Counter, defaultdict
import csv
import hashlib
import json
import math
from pathlib import Path
import re


SESSION_ID = re.compile(r"timer-(?:managed-)?[0-9a-f-]{36}")
RUN_ID = re.compile(r"[0-9a-f-]{36}")
DETAIL_PROBE_STAGE = re.compile(
    r"(?:C|S|other)\.(?:jdbc|transaction)\..+|dev\.mikoto2000\.rei\..+|"
    r"(?:root|S\.writer)\.(?:wait|held)|witness\.(?:schedule|other)\.read"
)


def rows(path):
    with path.open(newline="", encoding="utf-8") as stream:
        reader = csv.DictReader(stream)
        for row in reader:
            if None in row or any(value is None for value in row.values()):
                raise ValueError(f"Malformed CSV row in {path}")
            yield row


def stats(values):
    order = sorted(values)
    size = len(order)
    result = dict(n=size, min=order[0], p50=order[math.ceil(0.5 * size) - 1],
                  p95=order[math.ceil(0.95 * size) - 1], max=order[-1])
    if size >= 100:
        result["p99"] = order[math.ceil(0.99 * size) - 1]
    return result


def union_ns(intervals):
    total = 0
    end = None
    for lo, hi in sorted(intervals):
        if end is None or lo >= end:
            total += hi - lo
        elif hi > end:
            total += hi - end
        end = max(end, hi) if end is not None else hi
    return total


def ordered_stages(events, names):
    previous = None
    for name in names:
        entries = events.get(name, [])
        if len(entries) != 1:
            raise ValueError(f"Expected one {name} span, found {len(entries)}")
        start, finish, outcome = entries[0]
        if outcome != "returned" or (previous is not None and start < previous):
            raise ValueError(f"Unsuccessful or out-of-order {name}")
        previous = finish


def validate_seed(sample_dir, history, number):
    seed = list(rows(sample_dir / "history-seed.csv"))
    if [row["scope"] for row in seed] != ["target", "other"]:
        raise ValueError(f"Missing seed payer isolation: {sample_dir}")
    fields = ("added_grant_events", "added_operations", "added_terminal", "added_debits",
              "added_attempts")
    expected = {
        "grant": [(number, 0, 0, 0, 0), (0, 0, 0, 0, 0)],
        "operations-target": [(5 * number, number, number, 0, number), (0, 0, 0, 0, 0)],
        "operations-other": [(0, 0, 0, 0, 0), (0, number, number, 0, number)],
    }[history]
    if [tuple(int(row[field]) for field in fields) for row in seed] != expected:
        raise ValueError(f"History axes do not match requested deltas: {sample_dir}")


def ingest(sample_dir, cell):
    props = dict(line.split("=", 1) for line in
                 (sample_dir / "fixture.properties").read_text(encoding="utf-8").splitlines())
    for key in ("route", "scenario", "length", "total", "width", "delay_ms", "detail"):
        fixture_key = "fake_delay_ms" if key == "delay_ms" else key
        if props.get(fixture_key) != str(cell[key]).lower():
            raise ValueError(f"Fixture identity mismatch for {key}: {sample_dir}")
    history = cell.get("history", "none")
    number = cell.get("history_rows", 0)
    if props.get("history", "none") != history or int(props.get("history_rows", "0")) != number:
        raise ValueError(f"History fixture mismatch: {sample_dir}")
    if history != "none":
        validate_seed(sample_dir, history, number)
    probe_lines = (sample_dir / "probe-counts.txt").read_text(encoding="utf-8").splitlines()
    probe = dict(line.split("=", 1) for line in probe_lines)
    if len(probe_lines) != 2 or probe.keys() != {"events", "dropped"}:
        raise ValueError(f"Invalid probe counters: {sample_dir}")
    reported_probes = int(probe["events"])
    if int(probe["dropped"]) or reported_probes < 0:
        raise ValueError(f"Probe drops or invalid event count: {sample_dir}")
    events = defaultdict(lambda: defaultdict(list))
    seen = set()
    delay_probes = 0
    detail_probes = 0
    for event in rows(sample_dir / "events.csv"):
        start, end = int(event["start_ns"]), int(event["end_ns"])
        value = (start, end, event["outcome"])
        key = (event["sample"], event["stage"], value)
        if start > end or key in seen:
            raise ValueError(f"Reversed or duplicate event: {sample_dir}")
        seen.add(key)
        # Fixed-delay lateness is counted by probe() even when detailed tracing is off.
        if event["stage"] == "dispatcher.fixed_delay_lateness":
            delay_probes += 1
        elif DETAIL_PROBE_STAGE.fullmatch(event["stage"]):
            detail_probes += 1
        if ".jdbc." in event["stage"]:
            # Aggregate each JDBC operation type and keep per-fingerprint groups.
            family = event["stage"].rsplit(".", 1)[0]
            events[event["sample"]][family].append(value)
        events[event["sample"]][event["stage"]].append(value)
    recorded_probes = delay_probes + detail_probes
    if recorded_probes != reported_probes:
        raise ValueError(
            f"Probe event count mismatch: {sample_dir} "
            f"(CSV {recorded_probes}, counter {reported_probes})")
    if cell["detail"] != (detail_probes > 0):
        raise ValueError(f"Probe detail does not match the fixture: {sample_dir}")

    scenario = cell["scenario"]
    if scenario == "checkpoints":
        expected = 100
    elif scenario == "repeat":
        expected = cell["length"]
    elif scenario in {"cron", "fixed-delay"}:
        expected = 2
    elif scenario.startswith("wave-"):
        expected = cell["width"] + 1
    elif scenario == "claim-separate":
        expected = cell["width"]
    else:
        expected = 1

    samples = list(rows(sample_dir / "samples.csv"))
    if len(samples) != expected:
        raise ValueError(f"Expected {expected} rows in {sample_dir}")
    timers = set()
    runs = set()
    packed = {}
    for number, sample in enumerate(samples, 1):
        name = sample["sample"]
        spans = events[name]
        role = sample["role"]
        generation = int(sample["generation"])
        due = int(sample["virtual_due_ms"])
        late = int(sample["tick_late_ns"])
        if late < 0 or (role != "empty" and due <= 0):
            raise ValueError(f"Invalid due or lateness: {sample_dir}")
        if role == "empty":
            if scenario != "empty" or sample["outcome"] != "EMPTY":
                raise ValueError(f"Unexpected empty outcome: {sample_dir}")
            ordered_stages(spans, ["claim"])
            packed["empty"] = summarize_spans(spans)
            continue
        if sample["outcome"] != "COMPLETED":
            raise ValueError(f"Unexpected outcome: {sample_dir}")
        run = sample["run"]
        timer = sample["timer"]
        if not RUN_ID.fullmatch(run) or run in runs or not SESSION_ID.fullmatch(timer):
            raise ValueError(f"Invalid or duplicate run identity: {sample_dir}")
        runs.add(run)
        timers.add(timer)
        if scenario.startswith("claim-"):
            if role != "claim" or generation != number:
                raise ValueError(f"Invalid claim result: {sample_dir}")
            continue
        ordered_stages(spans, ["claim"])
        detailed = cell["detail"]
        managed = not cell["route"].startswith("ordinary")
        if managed and role == "subject":
            ordered_stages(spans, ["claim", "executor.queue", "worker"])
            if detailed and not spans.get("C.jdbc.executeUpdate"):
                raise ValueError(f"Missing C JDBC execution events: {sample_dir}")
        if not scenario.startswith("wave-"):
            if generation != number or name != f"firing-{number}":
                raise ValueError(f"Unexpected generation: {sample_dir}")
            if number == 1 and int(sample["configured"]) != max(expected, 2):
                raise ValueError(f"Unexpected configured repeat count: {sample_dir}")
            label = f"generation-{generation}"
        else:
            label = role if number == expected else f"position-{number}"
            if (number == expected) != (role == "sentinel") or name != f"wave-{number}":
                raise ValueError(f"Unexpected wave order: {sample_dir}")
        packed[label] = {"due_to_claim_ns": late, **summarize_spans(spans)}

    if scenario.startswith("claim-"):
        count = len(events["claim-wave"].get("contended.claim", []))
        if count != cell["width"]:
            raise ValueError(f"Missing contenders: {sample_dir}")
        packed["claim-wave"] = summarize_spans(events["claim-wave"])
    elif scenario.startswith("wave-"):
        if len(timers) != expected:
            raise ValueError(f"Duplicate wave schedule: {sample_dir}")
        ordered_stages(events["wave"], ["wave.drain"])
        if persisted := events["wave"].get("wave.evidence_persist"):
            if len(persisted) != expected:
                raise ValueError(f"Missing wave persistence spans: {sample_dir}")
            wave_start, wave_end, _ = events["wave"]["wave.drain"][0]
            if any(start < wave_start or end > wave_end for start, end, _ in persisted):
                raise ValueError(f"Wave evidence interval lies outside the wave: {sample_dir}")
        packed["wave"] = summarize_spans(events["wave"])
        if persisted:
            packed["wave"]["elapsed_outside_evidence_ns"] = (
                wave_end - wave_start - union_ns((lo, hi) for lo, hi, _ in persisted))
    elif scenario != "empty":
        if len(timers) != 1:
            raise ValueError(f"Repeat used multiple schedules: {sample_dir}")
        packed["first"] = packed["generation-1"]
        packed["last"] = packed[f"generation-{expected}"]
        packed["inspection"] = summarize_spans(events["inspection"])
    return packed, list(rows(sample_dir / "inventory.csv")), runs


def summarize_spans(spans):
    result = {}
    for stage, values in spans.items():
        result[stage + ".count"] = len(values)
        result[stage + ".sum_ns"] = sum(end - start for start, end, _ in values)
        for status, count in Counter(outcome for _, _, outcome in values).items():
            result[stage + ".outcome." + status] = count
    for key in ("external.artificial_wait", "external.loopback_roundtrip", "root.wait",
                "root.held", "S.writer.wait", "S.writer.held"):
        if values := spans.get(key):
            result[key + ".union_ns"] = union_ns((start, end) for start, end, _ in values)
    if values := spans.get("worker"):
        start, end, _ = values[0]
        external = [(max(lo, start), min(hi, end))
                    for lo, hi, _ in spans.get("external.artificial_wait", [])
                    if lo <= end and hi >= start]
        # Residual elapsed includes unclassified waits. It is not CPU time.
        result["worker.elapsed_outside_artificial_wait_ns"] = end - start - union_ns(external)
    return result


def accumulate(root):
    manifest = json.loads((root / "manifest.json").read_text(encoding="utf-8"))
    groups = defaultdict(lambda: defaultdict(list))
    cells = {}
    validation = defaultdict(list)
    contracts = []
    seen_rounds = set()
    seen_runs = set()
    empty_evidence = set()
    for ordinal, sample in enumerate(manifest["samples"], 1):
        folder = root / f"sample-{ordinal:03}"
        key = json.dumps(sample["cell"], sort_keys=True)
        trial = (key, sample["round"])
        if trial in seen_rounds:
            raise ValueError(f"Duplicate round for the same cell: {folder}")
        seen_rounds.add(trial)
        execution = json.loads((folder / "result.json").read_text(encoding="utf-8"))
        if (execution.get("returncode") != 0 or execution.get("stopped") is not None
                or any(execution.get(key) != sample[key] for key in ("cell", "warmup", "round"))):
            raise ValueError(f"Failed, truncated or mismatched result: {folder}")
        if sample["cell"]["route"] in {"contract", "regression"}:
            contracts.append(dict(case=sample["cell"]["scenario"], round=sample["round"],
                                  outcome="passed"))
            continue
        observations, inventory, runs = ingest(folder, sample["cell"])
        if seen_runs.intersection(runs):
            raise ValueError(f"Duplicate run identity across trials: {folder}")
        seen_runs.update(runs)
        if not runs:
            # Empty ticks have no run ID. Detect identical evidence even if the round was changed.
            with (folder / "events.csv").open("rb") as stream:
                identity = key, hashlib.file_digest(stream, "sha256").hexdigest()
            if identity in empty_evidence:
                raise ValueError(f"Duplicate empty trial evidence: {folder}")
            empty_evidence.add(identity)
        if sample["warmup"]:
            continue
        cells[key] = sample["cell"]
        for position, stages in observations.items():
            for stage, value in stages.items():
                groups[key][position + "." + stage].append(value)
        for row in inventory:
            for field in ("files", "logical_bytes", "unique_logical_bytes", "rows"):
                if row[field]:
                    value = int(row[field])
                    if value < 0:
                        raise ValueError(f"Invalid inventory value: {folder}")
                    groups[key]["inventory." + ".".join([row["point"], row["kind"], field])].append(value)
        validation[key].append(sample["round"])
    return dict(commit=manifest["commit"], tree=manifest["tree"], profile=manifest["profile"],
                contracts=contracts, cases=[dict(cell=cells[key], independent_trials=len(validation[key]),
                            measures={name: stats(values) for name, values in sorted(group.items())})
                       for key, group in groups.items()])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    args = parser.parse_args()
    print(json.dumps(accumulate(args.run), indent=2))
