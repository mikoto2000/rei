#!/usr/bin/env python3
"""Summarize allowlisted synthetic evidence from the issue #769 Java fixtures."""

import argparse
from collections import Counter, defaultdict
from datetime import datetime
import json
from pathlib import Path
import re
from statistics import median


START = "llm.request.started"
TERMINALS = {"llm.response.completed": "completed", "llm.request.failed": "failed"}
FIRST = "llm.response.first_token"


def natural(value):
    return type(value) is int and value >= 0


def timestamp(row):
    try:
        return datetime.fromisoformat(row["timestamp"].replace("Z", "+00:00"))
    except (AttributeError, KeyError, ValueError):
        return None


def intervals(spans, elapsed):
    ranges = sorted(
        (min(elapsed, s["startNanos"]), min(elapsed, s["endNanos"]))
        for s in spans
        if natural(s["startNanos"]) and natural(s["endNanos"])
        and s["startNanos"] <= s["endNanos"]
    )
    work = sum(end - start for start, end in ranges)
    occupied = boundary = 0
    for start, end in ranges:
        occupied += max(0, end - max(start, boundary))
        boundary = max(boundary, end)
    return {"workNanos": work, "occupiedNanos": occupied, "overlapNanos": work - occupied,
            "missingOrInvalidSpans": len(spans) - len(ranges)}


def distinct(rows, repeats):
    payloads = {json.dumps(row["payload"], sort_keys=True): row for row in reversed(rows)}
    repeats[rows[0]["type"]] += len(rows) - len(payloads)
    return list(payloads.values())


def summarize(run, rows):
    groups = defaultdict(lambda: defaultdict(list))
    spans = {}
    retry_spans = 0
    missing_keys = 0
    for row in rows:
        kind = row["type"]
        if kind == "fixture.span":
            if row["category"] == "LLM":
                if row["id"] in spans:
                    raise ValueError(f'Duplicate Timing span {row["id"]}')
                spans[row["id"]] = row
            if row["category"] == "RETRY":
                retry_spans += 1
        if kind in {START, FIRST, *TERMINALS}:
            key = row["payload"].get("requestId")
            if key:
                groups[key][kind].append(row)
            else:
                missing_keys += 1

    outcome, repeats, features, models, response_models = (Counter() for _ in range(5))
    logical, durations, first_chunks, joined = set(), [], [], []
    retry_dispatches = orphan_terminals = untraced = 0
    for key, group in groups.items():
        normalized = {kind: distinct(items, repeats) for kind, items in group.items()}
        starts = normalized.get(START, [])
        terminals = [row for kind in TERMINALS for row in normalized.get(kind, [])]
        if not starts:
            orphan_terminals += len(terminals)
            continue
        feature, model = ("UNKNOWN", "UNKNOWN")
        if len(starts) == 1:
            data = starts[0]["payload"]
            feature, model = data.get("feature") or feature, data.get("requestedModel") or model
        features[feature] += 1
        models[model] += 1

        span = spans.get(key)
        if span:
            joined.append(span)
        attempt = span.get("attempt") if span else None
        if span and span.get("requestId") and re.fullmatch(r"[1-9][0-9]*", str(attempt)):
            logical.add(span["requestId"])
            retry_dispatches += int(attempt) > 1
        else:
            untraced += 1

        if len(starts) != 1 or len(terminals) > 1:
            outcome["conflict"] += 1
            continue
        if not terminals:
            status = span["status"] if span else None
            outcome[{"CANCELLED": "cancelled", "DISCONNECTED": "disconnected"}
                    .get(status, "missingTerminal")] += 1
            continue
        terminal = terminals[0]
        begin, end = timestamp(starts[0]), timestamp(terminal)
        if begin is None or end is None or end < begin:
            outcome["conflict"] += 1
            continue
        outcome[TERMINALS[terminal["type"]]] += 1
        data = terminal["payload"]
        response_models[data.get("model") or "UNKNOWN"] += 1
        duration = data.get("duration", data.get("durationMs"))
        if natural(duration):
            durations.append(duration)
        chunks = normalized.get(FIRST, [])
        first = data.get("firstResponseMillis")
        if first is None and len(chunks) == 1:
            first = chunks[0]["payload"].get("durationMs")
        if natural(first) and (not natural(duration) or first <= duration):
            first_chunks.append(first)

    return {
        "dispatches": features.total(), "byFeature": features,
        "byRequestedModel": models, "byResponseModel": response_models,
        "outcome": outcome, "duplicateRows": repeats,
        "orphanTerminals": orphan_terminals, "missingRequestIdRows": missing_keys,
        "profileMs": distribution(durations),
        "terminalDurationsMissing": outcome["completed"] + outcome["failed"] - len(durations),
        "firstChunkMs": distribution(first_chunks), "timingJoined": len(joined),
        "logicalRequestsObserved": len(logical), "retryDispatchesObserved": retry_dispatches,
        "dispatchesWithoutLogicalAttempt": untraced, "retrySpans": retry_spans,
        "dispatchTiming": intervals(joined, run["elapsedNanos"]),
        "allLlmTiming": intervals(list(spans.values()), run["elapsedNanos"]),
        "elapsedNanos": run["elapsedNanos"], "status": run["status"],
        "counters": run["counters"],
    }


def distribution(values):
    return {"count": len(values), "sum": sum(values),
            "median": median(values) if values else None}


def aggregate(rows):
    runs = {}
    by_run = defaultdict(list)
    for row in rows:
        run_id = row.get("runId")
        if row["type"] == "fixture.run":
            if not run_id or run_id in runs:
                raise ValueError(f"Invalid or duplicate fixture Run {run_id}")
            runs[run_id] = row
        else:
            by_run[run_id].append(row)

    parents = {}
    for run_id in runs:
        declared = {row["payload"].get("parentRunId") for row in by_run[run_id]
                    if row["type"] == "agent.run.started"}
        if len(declared) > 1:
            raise ValueError(f"Conflicting parent for {run_id}")
        parents[run_id] = declared.pop() if declared else None

    def request_root(run_id):
        visited = set()
        while run_id in parents and run_id not in visited:
            visited.add(run_id)
            parent = parents[run_id]
            if parent is None:
                return run_id
            run_id = parent
        return None

    by_case = {}
    requests = {}
    unassigned = []
    for run_id, run in runs.items():
        case = run["case"]
        if case in by_case:
            raise ValueError(f"Duplicate case {case}")
        result = by_case[case] = summarize(run, by_run[run_id])
        root = request_root(run_id)
        if root is None:
            unassigned.append(case)
            continue
        # Fixture root labels identify one input each, including closed Runs without a start event.
        key = runs[root]["case"]
        request = requests.setdefault(key, {"runs": [], "dispatches": 0, "byFeature": Counter(),
                                            "byRequestedModel": Counter()})
        request["runs"].append(case)
        request["dispatches"] += result["dispatches"]
        request["byFeature"].update(result["byFeature"])
        request["byRequestedModel"].update(result["byRequestedModel"])

    for request in requests.values():
        request["runs"].sort()
    return {"byRun": by_case, "byRequest": requests, "unassignedRuns": sorted(unassigned),
            "rowsOutsideFixtureRuns": sum(len(by_run[key]) for key in by_run.keys() - runs.keys())}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", type=Path, nargs="+")
    args = parser.parse_args()
    rows = [json.loads(line) for path in args.captures
            for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]
    print(json.dumps(aggregate(rows), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
