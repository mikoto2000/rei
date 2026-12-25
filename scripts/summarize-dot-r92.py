#!/usr/bin/env python3
"""Summarize a single #704 evidence directory without pooling modes or failed trials."""

import argparse
from collections import Counter, defaultdict
from datetime import datetime
from decimal import Decimal
import hashlib
import json
import math
from pathlib import Path
import re


DIMENSIONS = ("backend", "history", "expiry", "partials", "reject", "phase", "mode", "pollers")
POLL_LIST = {"poll.list.match", "poll.list.cursor", "poll.list.empty"}
POLL_LIFECYCLE = {"poll.claim", "poll.submit", "poll.replay"}
BACKGROUND_LANES = {"background.scheduler", "background.goal", "background.dag"}


def read_ndjson(path):
    with path.open(encoding="utf-8") as entries:
        for entry in entries:
            yield json.loads(entry)


def percentile(values, ratio):
    return values[math.ceil(len(values) * ratio) - 1]


def p99_status(n):
    if n < 100:
        return "missing"
    return "reference" if n < 1000 else "reported"


def percentiles(values):
    status = p99_status(len(values))
    return {
        "p50Ns": percentile(values, 0.50) if values else None,
        "p95Ns": percentile(values, 0.95) if values else None,
        "p99Ns": percentile(values, 0.99) if status != "missing" else None,
        "p99Status": status,
    }


def describe(samples, workload):
    times = sorted(span["endNs"] - span["startNs"] for span in samples)
    end_to_end_list = samples[0]["stage"] in POLL_LIST
    elapsed_ns = sum(workload.get(trial_id, 0) for trial_id in {span["id"] for span in samples})
    return {
        "n": len(times),
        "trials": len({span["id"] for span in samples}),
        **percentiles(times),
        "maxNs": times[-1],
        "rows": sum(span["count"] for span in samples),
        "callsPerSecondOfWorkload": len(times) * 1e9 / elapsed_ns if end_to_end_list and elapsed_ns else None,
    }


def lane_for(stage):
    if stage in POLL_LIST or stage in POLL_LIFECYCLE:
        return "poll"
    if stage.startswith("host.") and not stage.startswith(("host.milestone.", "host.background.")):
        return "host"
    if stage in BACKGROUND_LANES:
        return stage
    if stage == "retention.barrier":
        return "retention"
    return None


def trial_timing(trial, spans, outcome):
    release = next((s["startNs"] for s in spans if s["stage"] == "workload.release"), None)
    wall = next((s for s in spans if s["stage"] == "workload.wall"), None)
    result = {"trial": trial, "outcome": outcome, "spans": [], "overlaps": []}
    if release is None or wall is None:
        result["status"] = "release_or_end_missing"
        return result
    close = wall["endNs"]
    result.update(status="observed", releaseNs=release, durationNs=close - release)
    invocations = Counter()
    active = []
    for span in sorted(spans, key=lambda row: (row["startNs"], row["endNs"])):
        stage = span["stage"]
        lane = lane_for(stage)
        if lane is None:
            continue
        start, end = span["startNs"], span["endNs"]
        if end <= release:
            window = "before_release"
        elif start >= close:
            window = "after_workload"
        elif start >= release and end <= close:
            window = "workload"
        else:
            window = "crosses_boundary"
        # A poller's closed loop holds a worker for its lifetime. Background has one lane per stage.
        actor = span["thread"] if lane == "poll" else lane
        sequence = invocations[(stage, actor)]
        invocations[(stage, actor)] += 1
        index = len(result["spans"])
        result["spans"].append({
            "index": index, "stage": stage, "lane": lane, "actor": actor,
            "invocation": sequence, "arrivalOffsetNs": start - release, "endOffsetNs": end - release,
            "window": window, "outcome": span["outcome"],
        })
        span.update(window=window, actor=actor, invocation=sequence, overlapLanes=set())
        if window != "workload" or start == end:
            continue
        active = [(i, previous, other) for i, previous, other in active if previous["endNs"] > start]
        for previous_index, previous, other in active:
            if lane == other or lane in BACKGROUND_LANES and other in BACKGROUND_LANES:
                continue
            span["overlapLanes"].add(other)
            previous["overlapLanes"].add(lane)
            result["overlaps"].append({
                "left": previous_index, "right": index,
                "startOffsetNs": start - release,
                "endOffsetNs": min(end, previous["endNs"]) - release,
            })
        active.append((index, span, lane))
    return result


def comparison(groups):
    for (dimensions, stage), measured in groups.items():
        backend, history, expiry, partials, reject, phase, mode, pollers = dimensions
        lane = lane_for(stage)
        if mode == "MIXED" and lane in ("host", "poll"):
            reference_mode, reference_pollers, competing = (
                ("HOST", 0, {"poll"}) if lane == "host" else ("POLL", pollers, {"host"})
            )
        elif mode == "FULL_MIXED" and lane in ("host", "poll"):
            reference_mode, reference_pollers, competing = "MIXED", pollers, BACKGROUND_LANES
        elif mode == "FULL_MIXED" and lane in BACKGROUND_LANES:
            reference_mode, reference_pollers, competing = "BACKGROUND", 0, {"host", "poll"}
        else:
            continue
        base_dims = backend, history, expiry, partials, reject, phase, reference_mode, reference_pollers
        baseline = groups.get((base_dims, stage), [])
        with_overlap = [s for s in measured if s.get("overlapLanes", set()) & competing]
        controls = {
            (s["repetition"], s["actor"], s["invocation"]): s
            for s in baseline if s.get("window") == "workload"
        }
        paired = [
            (control, sample)
            for sample in with_overlap
            if (control := controls.get((sample["repetition"], sample["actor"], sample["invocation"])))
            is not None
        ]
        control_times = sorted(a["endNs"] - a["startNs"] for a, _ in paired)
        mixed_times = sorted(b["endNs"] - b["startNs"] for _, b in paired)
        base, mix = percentiles(control_times), percentiles(mixed_times)
        quantiles = ("p50Ns", "p95Ns", "p99Ns")
        yield {
            **dict(zip(DIMENSIONS, dimensions)),
            "stage": stage,
            "controlMode": reference_mode,
            "controlPollers": reference_pollers,
            "requiresOverlapWith": sorted(competing),
            "pairedRepetitions": sorted({b["repetition"] for _, b in paired}),
            "availableControlN": len(baseline),
            "availableMixedN": len(measured),
            "observedOverlapN": len(with_overlap),
            "controlN": len(control_times),
            "mixedN": len(mixed_times),
            "controlP99Status": base["p99Status"],
            "mixedP99Status": mix["p99Status"],
            "p99Status": p99_status(min(len(control_times), len(mixed_times))),
            "deltaNs": {
                q: mix[q] - base[q] if mix[q] is not None and base[q] is not None else None
                for q in quantiles
            },
            "ratio": {
                q: mix[q] / base[q] if mix[q] is not None and base[q] else None
                for q in quantiles
            },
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
             "member": label, "n": len(values), "totalNs": sum(values), **percentiles(values)}
            for (dimensions, stage, event_type, label), samples in sorted(groups.items())
            if (values := sorted(samples))
        ],
    }


def summarize(run, jfr_json=None):
    manifest = json.loads((run / "manifest.json").read_text(encoding="utf-8"))
    summarizer_sha = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    pins = manifest.get("provenance")
    if pins is not None and pins.get("summarizerSha256") != summarizer_sha:
        raise ValueError("Summarizer SHA-256 differs from the run's pin")
    facts = list(read_ndjson(run / "facts.ndjson"))
    outcome = {
        item["trial"]["id"]: item["value"]
        for item in facts
        if item["type"] == "trialOutcome"
    }
    rows_by_trial = defaultdict(list)
    trial_metadata = {}
    for row in read_ndjson(run / "spans.ndjson"):
        trial, span = row["trial"], row["span"]
        trial_metadata[trial["id"]] = trial
        rows_by_trial[trial["id"]].append(span)

    groups = defaultdict(list)
    workload = {}
    excluded = Counter()
    timing = []
    for trial_id, spans in rows_by_trial.items():
        trial = trial_metadata[trial_id]
        status = outcome.get(trial_id, "MISSING_TRIAL_OUTCOME")
        observed = trial_timing(trial, spans, status)
        timing.append(observed)
        if trial["repetition"] < 0:
            excluded["warmup"] += len(spans)
            continue
        if status != "OK":
            excluded[status] += len(spans)
            continue
        if observed["status"] == "observed":
            workload[trial_id] = observed["durationNs"]
        for span in spans:
            if span["stage"].startswith("workload."):
                continue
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
        "summarizerSha256": summarizer_sha,
        "provenanceStatus": "matched" if pins else "legacy_unpinned",
        "trialTiming": timing,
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
