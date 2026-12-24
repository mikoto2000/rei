#!/usr/bin/env python3
"""Summarize a single #704 evidence directory without pooling modes or failed trials."""

import argparse
from collections import Counter, defaultdict
from datetime import datetime
from decimal import Decimal
import json
import math
from pathlib import Path
import re


DIMENSIONS = ("backend", "history", "expiry", "partials", "reject", "phase", "mode", "pollers")


def read_ndjson(path):
    with path.open(encoding="utf-8") as entries:
        for entry in entries:
            yield json.loads(entry)


def percentile(values, ratio):
    return values[math.ceil(len(values) * ratio) - 1]


def describe(samples, workload):
    times = sorted(span["endNs"] - span["startNs"] for span in samples)
    end_to_end_list = samples[0]["stage"] in {"poll.list.match", "poll.list.cursor", "poll.list.empty"}
    elapsed_ns = sum(workload.get(trial_id, 0) for trial_id in {span["id"] for span in samples})
    return {
        "n": len(times),
        "trials": len({span["id"] for span in samples}),
        "p50Ns": percentile(times, 0.50),
        "p95Ns": percentile(times, 0.95),
        "p99Ns": percentile(times, 0.99),
        "maxNs": times[-1],
        "rows": sum(span["count"] for span in samples),
        "callsPerSecondOfWorkload": len(times) * 1e9 / elapsed_ns if end_to_end_list and elapsed_ns else None,
    }


def comparison(groups):
    for (dimensions, stage), measured in groups.items():
        backend, history, expiry, partials, reject, phase, mode, pollers = dimensions
        if mode == "MIXED" and stage.startswith(("host.", "poll.")):
            reference_mode, reference_pollers = ("HOST", 0) if stage.startswith("host.") else ("POLL", pollers)
        elif mode == "FULL_MIXED" and stage.startswith(("host.", "poll.")):
            reference_mode, reference_pollers = "MIXED", pollers
        elif mode == "FULL_MIXED" and stage.startswith("background."):
            reference_mode, reference_pollers = "BACKGROUND", 0
        else:
            continue
        base_dims = backend, history, expiry, partials, reject, phase, reference_mode, reference_pollers
        baseline = groups.get((base_dims, stage))
        if baseline:
            common = {s["repetition"] for s in baseline} & {s["repetition"] for s in measured}
            if not common:
                continue
            baseline = [s for s in baseline if s["repetition"] in common]
            measured = [s for s in measured if s["repetition"] in common]
            base = describe(baseline, {})
            mix = describe(measured, {})
            quantiles = ("p50Ns", "p95Ns", "p99Ns")
            yield {
                **dict(zip(DIMENSIONS, dimensions)),
                "stage": stage,
                "controlMode": reference_mode,
                "pairedRepetitions": sorted(common),
                "controlN": base["n"],
                "mixedN": mix["n"],
                "deltaNs": {q: mix[q] - base[q] for q in quantiles},
                "ratio": {q: mix[q] / base[q] if base[q] else None for q in quantiles},
            }


def jfr_duration_ns(duration):
    match = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?", duration)
    hours, minutes, seconds = match.groups()
    return int((int(hours or 0) * 3600 + int(minutes or 0) * 60 +
                Decimal(seconds or "0")) * 1_000_000_000)


def jfr_start_ns(stamp):
    match = re.fullmatch(r"(.{19})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:\d{2})", stamp)
    whole, fraction, zone = match.groups()
    return int(datetime.fromisoformat(whole + zone).timestamp()) * 1_000_000_000 + int(
        (fraction or "").ljust(9, "0")
    )


def method_name(method):
    return method["type"]["name"].replace("/", ".") + "::" + method["name"]


def summarize_jfr(path, trials):
    """Keep local method spans and blocked waits separate from native SQLite locks."""
    events = json.loads(path.read_text(encoding="utf-8-sig"))["recording"]["events"]
    windows = defaultdict(list)
    counts = Counter()
    for event in events:
        event_type, data = event["type"], event["values"]
        counts[event_type] += 1
        if event_type != "rei.DotTrial":
            continue
        start = jfr_start_ns(data["startTime"])
        end = start + jfr_duration_ns(data["duration"])
        thread = data["eventThread"]["javaThreadId"]
        windows[thread].append((start, end, data["trial"], data["stage"]))
        if data["stage"] == "workload":
            windows[None].append((start, end, data["trial"], data["stage"]))

    groups = defaultdict(list)
    unattributed = Counter()
    for event in events:
        event_type, data = event["type"], event["values"]
        if event_type == "jdk.MethodTrace":
            label = method_name(data["method"])
        elif event_type == "jdk.JavaMonitorEnter":
            frames = (data.get("stackTrace") or {}).get("frames", [])
            owners = (method_name(frame["method"]) for frame in frames)
            label = next((f for f in owners if f.startswith((
                "dev.mikoto2000.rei.storage.ParentBoot::",
                "dev.mikoto2000.rei.storage.StorageDatabase::",
                "dev.mikoto2000.rei.checkpoint.",
                "dev.mikoto2000.rei.temporal.",
            ))), None)
            if label is None:
                unattributed[event_type] += 1
                continue
        else:
            continue

        thread = data["eventThread"]["javaThreadId"]
        start = jfr_start_ns(data["startTime"])
        duration = jfr_duration_ns(data["duration"])
        local = [w for w in windows[thread] if w[0] <= start and start + duration <= w[1]]
        shared = [w for w in windows[None] if w[0] <= start and start + duration <= w[1]]
        matches = local or shared
        if not matches:
            unattributed[event_type] += 1
            continue
        _, _, trial_id, stage = min(matches, key=lambda window: window[1] - window[0])
        if not local:
            stage = "workload.crossThread"
        trial = trials.get(trial_id)
        if trial is None or trial["repetition"] < 0:
            continue
        ident = (tuple(trial[field] for field in DIMENSIONS), stage, event_type, label)
        groups[ident].append(duration)

    return {
        "eventCounts": counts,
        "unattributedByType": unattributed,
        "distributions": [
            {**dict(zip(DIMENSIONS, dimensions)), "stage": stage, "eventType": event_type,
             "member": label, "n": len(values), "totalNs": sum(values),
             "p50Ns": percentile(values, 0.50), "p95Ns": percentile(values, 0.95),
             "p99Ns": percentile(values, 0.99)}
            for (dimensions, stage, event_type, label), samples in sorted(groups.items())
            if (values := sorted(samples))
        ],
    }


def summarize(run, jfr_json=None):
    manifest = json.loads((run / "manifest.json").read_text(encoding="utf-8"))
    facts = list(read_ndjson(run / "facts.ndjson"))
    outcome = {
        item["trial"]["id"]: item["value"]
        for item in facts
        if item["type"] == "trialOutcome"
    }
    groups = defaultdict(list)
    workload = {}
    excluded = Counter()
    for row in read_ndjson(run / "spans.ndjson"):
        trial, span = row["trial"], row["span"]
        trial_id = trial["id"]
        if trial["repetition"] < 0:
            excluded["warmup"] += 1
        elif outcome.get(trial_id) != "OK":
            excluded[outcome.get(trial_id, "MISSING_TRIAL_OUTCOME")] += 1
        elif span["stage"] == "workload.wall":
            workload[trial_id] = span["endNs"] - span["startNs"]
        else:
            span["id"] = trial_id
            span["repetition"] = trial["repetition"]
            groups[tuple(trial[field] for field in DIMENSIONS), span["stage"], span["outcome"]].append(span)
    trials = {
        item["trial"]["id"]: item["trial"]
        for item in facts if item["type"] == "trialOutcome" and item["value"] == "OK"
    }
    return {
        "jfr": summarize_jfr(jfr_json, trials) if jfr_json else None,
        "manifest": manifest,
        "trialsByOutcome": Counter(outcome.values()),
        "excludedSpansByReason": excluded,
        "distributions": [
            {**dict(zip(DIMENSIONS, dimensions)), "stage": stage, "outcome": status,
             **describe(samples, workload)}
            for (dimensions, stage, status), samples in sorted(groups.items())
        ],
        "mixedComparisons": list(comparison({
            (dimensions, stage): samples
            for (dimensions, stage, status), samples in groups.items()
            if status == "OK"
        })),
        "storageAndRecovery": [item for item in facts if item["type"] != "trialOutcome"],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--jfr-json", type=Path, help="JSON exported by JDK 25 jfr print")
    arguments = parser.parse_args()
    print(json.dumps(summarize(arguments.run, arguments.jfr_json), ensure_ascii=True, indent=2))
