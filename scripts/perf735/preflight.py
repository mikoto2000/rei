"""Offline #735 preflight for synthetic intervals and stored #716 reports."""

import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path
import sys


CHECKED = ("ok", "reject", "capacity", "session-limit", "db-busy", "pending",
           "expired", "unexpected")
OUTCOMES = (*CHECKED, "missing", "cutoff")
STOP_STAGES = ("persistence", "external")
FENCE_PATHS = {
    "parent.wait": ("parent.wait",),
    "parent.hold": ("parent.hold",),
    "callback": ("parent.hold", "callback"),
}
LIVE_PROFILES = {
    "local": {
        **FENCE_PATHS,
        "S.writer.wait": (*FENCE_PATHS["callback"], "S.writer.wait"),
        "S.writer.hold": (*FENCE_PATHS["callback"], "S.writer.hold"),
    },
    "witness": FENCE_PATHS,
    "managed-claim": {
        "S.writer.wait": ("S.writer.wait",),
        "S.writer.hold": ("S.writer.hold",),
    },
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique_fields(pairs):
    fields = {}
    for name, value in pairs:
        require(name not in fields, f"duplicate JSON key: {name}")
        fields[name] = value
    return fields


def load_json(raw):
    return json.loads(raw, object_pairs_hook=unique_fields)


def distribution(values):
    times = sorted(values)
    count = len(times)
    if not count:
        return {"n": 0, "p50_ns": None, "p95_ns": None}
    return {"n": count, "p50_ns": times[(50 * count + 99) // 100 - 1],
            "p95_ns": times[(95 * count + 99) // 100 - 1]}


def in_bounds(value, start, end):
    return type(value) is int and start <= value <= end


def identifier(value):
    return type(value) is str and bool(value)


def interval_totals(span, *, synthetic=False):
    """Count the wall extent once. Synchronous children are disjoint."""
    name, start, end, children = span
    require(identifier(name) and type(start) is int and type(end) is int and start <= end,
            f"invalid span: {name}")
    if not synthetic:
        require(name not in {"observed", "execution", "queue"}, f"reserved span name: {name}")
    covered = 0
    previous = start
    rows = []
    seen = set()
    for child in sorted(children, key=lambda item: (item[1], item[2])):
        child_name, child_start, child_end, _ = child
        key = (child_name, child_start, child_end)
        require(key not in seen, f"duplicate sibling span: {child_name}")
        seen.add(key)
        require(previous <= child_start <= child_end <= end,
                f"overlap or out of bounds: {child_name}")
        covered += child_end - child_start
        previous = child_end
        rows.extend(interval_totals(child, synthetic=synthetic and name == "observed"))
    inclusive = end - start
    rows.append((name, inclusive, inclusive - covered))
    return rows


def checked_calls(wave):
    """Reconcile explicit observations to the planned closed-loop lane order."""
    start, end = wave["wall_ns"]
    require(type(start) is int and type(end) is int and start < end, "invalid wave wall")
    require(wave["mode"] in ("outer", "detailed"), "unknown trace mode")
    plans = wave["lanes"]
    planned = [entry["id"] for sequence in plans.values() for entry in sequence]
    require(planned and all(identifier(key) for key in planned) and len(set(planned)) == len(planned),
            "missing or duplicate planned call IDs")
    rows = wave["calls"]
    calls = {row["id"]: row for row in rows}
    require(len(calls) == len(rows) and set(calls) == set(planned), "unreconciled call IDs")

    for lane, sequence in plans.items():
        require(identifier(lane) and sequence, "empty lane ID or plan")
        previous_return = start
        for position, entry in enumerate(sequence):
            call_id = entry["id"]
            route, operation = entry["route"], entry["operation"]
            require(identifier(route) and identifier(operation), f"{call_id}: invalid route or operation")
            assignment = {"lane": lane, "position": position, "route": route, "operation": operation}
            row = calls[call_id]
            for field, expected in assignment.items():
                if field in row:
                    require(type(row[field]) is type(expected) and row[field] == expected,
                            f"{call_id}: observed {field} conflicts with plan")
            submitted, begun, returned = (row[field] for field in ("submit_ns", "begin_ns", "end_ns"))
            status = row["outcome"]
            require(status in (*OUTCOMES, "not-submitted"), f"{call_id}: invalid outcome")
            if submitted is None:
                require(status in ("not-submitted", "missing") and begun is None and returned is None,
                        f"{call_id}: unexpected activity before submission")
            else:
                require(status != "not-submitted" and previous_return is not None
                        and in_bounds(submitted, previous_return, end),
                        f"{call_id}: submission violates closed-loop lane order")
            observed_end = end if returned is None else returned
            require(returned is None or submitted is not None and in_bounds(returned, submitted, end),
                    f"{call_id}: invalid return")
            require(begun is None or submitted is not None and in_bounds(begun, submitted, observed_end),
                    f"{call_id}: invalid start")
            not_started = row.get("not_started", False)
            require(type(not_started) is bool and (not not_started or (submitted is not None and begun is None)),
                    f"{call_id}: invalid explicit not-started observation")
            require(not not_started or status != "ok", f"{call_id}: explicitly not-started call cannot succeed")
            outer = row["outer_checked"]
            require(type(outer) is bool and outer == (status in CHECKED),
                    f"{call_id}: outcome and outer check disagree")
            require(not outer or returned is not None, f"{call_id}: checked call lacks return")
            require(status != "cutoff" or returned is None, f"{call_id}: returned cutoff")
            yield assignment, row
            previous_return = returned


def span_paths(spans, parents=()):
    for name, _, _, children in spans:
        branch = (*parents, name)
        yield branch, children
        yield from span_paths(children, branch)


def check_acquisitions(spans, lock, call_id):
    # Acquisition is one timestamp, shared by the end of wait and the start of hold.
    wait_ends = sorted(end for name, _, end, _ in spans if name == f"{lock}.wait")
    hold_starts = sorted(start for name, start, _, _ in spans if name == f"{lock}.hold")
    require(wait_ends == hold_starts, f"{call_id}: {lock} wait/hold acquisition mismatch")


def check_profile_paths(route, work, complete, require_all, call_id):
    profile = LIVE_PROFILES.get(route, {})
    found = set()
    for branch, children in span_paths(work):
        name = branch[-1]
        if name in profile:
            expected = profile[name]
            require(branch == expected,
                    f"{call_id}: misplaced span {name}; expected {' / '.join(expected)}")
            found.add(name)
            if complete and route == "local" and name == "callback":
                check_acquisitions(children, "S.writer", call_id)
    if require_all:
        missing = sorted(profile.keys() - found)
        require(not missing, f"{call_id}: missing required spans: {', '.join(missing)}")
    if complete and profile:
        lock = "S.writer" if route == "managed-claim" else "parent"
        check_acquisitions(work, lock, call_id)


def cutoff_phase(row):
    if row["begin_ns"] is not None:
        return "after-start"
    return "before-start" if row.get("not_started", False) else "start-unobserved"


def call_span_rows(row, route, mode, wave_end):
    call_id = row["id"]
    submitted, begun, returned = (row[field] for field in ("submit_ns", "begin_ns", "end_ns"))
    trace, work = row["trace"], row["spans"]
    enabled = mode == "detailed" and begun is not None
    require(trace in (("complete", "partial", "missing") if enabled else (None,)),
            f"{call_id}: inconsistent trace status")
    require(not work or trace in ("complete", "partial"), f"{call_id}: unexpected spans")
    require(trace != "complete" or returned is not None, f"{call_id}: complete trace lacks return")
    if submitted is None:
        return [], None
    if begun is None and not row.get("not_started", False):
        return [], "start-unobserved"
    if returned is None and row["outcome"] != "cutoff":
        return [], "return-unobserved"
    observed_end = wave_end if returned is None else returned
    queue_end = observed_end if begun is None else begun
    children = [("queue", submitted, queue_end, [])]
    if begun is not None:
        children.append(("execution", begun, observed_end, work))
    spans = interval_totals(("observed", submitted, observed_end, children), synthetic=True)
    complete = trace == "complete"
    check_profile_paths(route, work, complete, complete and row["outcome"] == "ok", call_id)
    require(sum(exclusive for _, _, exclusive in spans) == observed_end - submitted,
            f"{call_id}: wall budget mismatch")

    if not enabled:
        return spans, "outer-only" if mode == "outer" else "not-started"
    return (spans, None) if trace == "complete" else ([], f"trace-{trace}")


def register_event(event_id, seen, label):
    require(identifier(event_id) and event_id not in seen, f"missing or duplicate {label} ID")
    seen.add(event_id)


def check_effects(row, operation, wave_end, issue_ids, request_ids):
    call_id = row["id"]
    submitted, begun, returned = (row[field] for field in ("submit_ns", "begin_ns", "end_ns"))
    earliest_effect = submitted if begun is None else begun
    observed_end = wave_end if returned is None else returned
    issued = row["issued"]
    completed = row["business_completed"]
    stop = row["stop"]
    require(stop is None or operation == "stop", f"{call_id}: stop observation for another operation")
    acceptance = "acceptance_unobserved" if stop is None else stop["acceptance"]
    require(acceptance in ("acceptance_unobserved", "accepted", "not_accepted"),
            f"{call_id}: invalid stop acceptance state")
    if stop is not None and acceptance != "accepted":
        require(not any(stop.get(key) is not None for key in ("request_id", "accepted_ns", *STOP_STAGES)),
                f"{call_id}: stop effects without recorded acceptance")
    require(type(completed) is int and completed >= 0, f"{call_id}: invalid completion count")
    if submitted is None or row.get("not_started", False):
        require(not issued and not completed and acceptance != "accepted", f"{call_id}: effects before start")
    for event in issued:
        register_event(event["id"], issue_ids, "issuance")
        require(in_bounds(event["at_ns"], earliest_effect, observed_end), f"{call_id}: invalid issuance time")
    if acceptance != "accepted":
        return acceptance
    register_event(stop["request_id"], request_ids, "stop request")
    requested = stop["accepted_ns"]
    require(identifier(stop["target_id"]) and in_bounds(requested, earliest_effect, observed_end),
            f"{call_id}: invalid stop acceptance")
    for stage in STOP_STAGES:
        observation = stop[stage]
        require(observation is None or (observation["result"] in ("confirmed", "failed")
                and in_bounds(observation["at_ns"], requested, wave_end)),
                f"{call_id}: invalid {stage} observation")
    return acceptance


def report_wave(wave):
    start, end = wave["wall_ns"]
    by_route = defaultdict(list)
    all_status = Counter(dict.fromkeys(OUTCOMES, 0))
    returned_times, checked_times = [], []
    censored = defaultdict(list)
    exclusions = {"returned_responses": [], "checked_responses": [], "detail": []}
    spans = defaultdict(lambda: {"inclusive_ns": 0, "exclusive_ns": 0, "n": 0})
    stops = Counter(dict.fromkeys(("eligible", "accepted", "not_accepted", "acceptance_unobserved",
                    "persistence_confirmed", "persistence_failed", "persistence_unconfirmed",
                    "external_confirmed", "external_failed", "external_unconfirmed"), 0))
    issue_ids, request_ids = set(), set()
    accounts = Counter(dict.fromkeys(("planned", "submitted", "started", "not_started",
                       "start_unobserved", "not_submitted", "submission_unknown", "returned",
                       "outer_checked", "business_completed"), 0))
    correlations = []
    for assignment, row in checked_calls(wave):
        route, operation = assignment["route"], assignment["operation"]
        status, call_id = row["outcome"], row["id"]
        submitted, begun, returned = (row[field] for field in ("submit_ns", "begin_ns", "end_ns"))
        acceptance = check_effects(row, operation, end, issue_ids, request_ids)
        rows, trace_exclusion = call_span_rows(row, route, wave["mode"], end)
        correlations.append({**{name: value for name, value in row.items() if name != "spans"},
                             **assignment})
        accounts["planned"] += 1
        if submitted is None:
            accounts["submission_unknown" if status == "missing" else "not_submitted"] += 1
            reason = "submission-unknown" if status == "missing" else "not-submitted"
            for metric in exclusions:
                exclusions[metric].append({"id": call_id, "reason": reason})
            continue

        accounts["submitted"] += 1
        accounts["started"] += begun is not None
        accounts["not_started"] += row.get("not_started", False)
        accounts["start_unobserved"] += begun is None and not row.get("not_started", False)
        accounts["returned"] += returned is not None
        accounts["outer_checked"] += row["outer_checked"]
        accounts["business_completed"] += row["business_completed"]
        if operation == "stop":
            stops["eligible"] += 1
            stops[acceptance] += 1
            if acceptance == "accepted":
                for stage in STOP_STAGES:
                    observation = row["stop"][stage]
                    result = "unconfirmed" if observation is None else observation["result"]
                    stops[f"{stage}_{result}"] += 1

        all_status[status] += 1
        response = None if returned is None else returned - submitted
        lower_bound = None
        if response is None:
            reason = "return-missing"
            if status == "cutoff":
                phase = cutoff_phase(row)
                lower_bound = end - submitted
                censored[phase].append(lower_bound)
                reason = f"cutoff-{phase}"
            item = {"id": call_id, "reason": reason}
            exclusions["returned_responses"].append(item)
            exclusions["checked_responses"].append(item)
        else:
            returned_times.append(response)
            if row["outer_checked"]:
                checked_times.append(response)
            else:
                exclusions["checked_responses"].append({"id": call_id, "reason": "outer-check-missing"})
        by_route[route].append((status, response, lower_bound))
        if trace_exclusion is not None:
            exclusions["detail"].append({"id": call_id, "reason": trace_exclusion})
        for name, inclusive, exclusive in rows:
            group = spans[route, status, name]
            group["inclusive_ns"] += inclusive
            group["exclusive_ns"] += exclusive
            group["n"] += 1

    routes = {}
    for route, calls in sorted(by_route.items()):
        route_counts = Counter(status for status, _, _ in calls)
        routes[route] = {
            "submitted": len(calls),
            "counts": {status: route_counts[status] for status in OUTCOMES},
            "returned_responses": distribution(ns for _, ns, _ in calls if ns is not None),
            "checked_responses": distribution(ns for status, ns, _ in calls if status in CHECKED),
            "response_by_outcome": {
                status: distribution(ns for result, ns, _ in calls if result == status)
                for status in CHECKED
            },
            "censored_lower_bound": distribution(ns for _, _, ns in calls if ns is not None),
        }
    return {
        **accounts, "issued": len(issue_ids), "outcomes": dict(all_status), "wall_ns": end - start,
        "submitted_per_sec": accounts["submitted"] * 10**9 / (end - start),
        "outer_checked_per_sec": accounts["outer_checked"] * 10**9 / (end - start),
        "ok_per_sec": all_status["ok"] * 10**9 / (end - start),
        "returned_responses": distribution(returned_times),
        "checked_responses": distribution(checked_times),
        "censored_lower_bound": {phase: distribution(censored[phase])
                                 for phase in ("before-start", "after-start", "start-unobserved")},
        "stop": dict(stops), "routes": routes, "calls": correlations,
        "exclusions": exclusions,
        "spans": [{"route": route, "outcome": outcome, "name": name, **stats}
                  for (route, outcome, name), stats in sorted(spans.items())],
    }


ARCHIVE_PHASES = {1000: {"M03", "M07", "M08"}, 10000: {"M10"},
                  100000: {"M10"}, 200000: {"M10"}}
ARCHIVE_MIX = {
    "M03": "manual goal dag local timer dot read witness",
    "M07": "stop revoke read local",
    "M08": "manual witness local read",
    "M10": "manual goal dag local timer dot review impl",
}
ARCHIVE_STATES = {"ok", "reject", "session-limit", "busy-create", "busy-claim", "busy-active",
                  "busy-stop"}


def archive_levels(run, expected, source):
    levels = run["levels"]
    histories = [level["n"] for level in levels]
    require(all(type(n) is int for n in histories), f"{source}: invalid history")
    repeated = sorted(n for n, count in Counter(histories).items() if count > 1)
    require(not repeated, f"{source}: duplicate history series {repeated}")
    missing = sorted(set(expected) - set(histories))
    require(not missing, f"{source}: missing history series {missing}")
    require(tuple(histories) == expected, f"{source}: unexpected history series or order")
    return levels


def decode_archive(raw, digest, source):
    envelope = load_json(raw)
    run = envelope["run"]
    canonical = json.dumps(run, sort_keys=True, separators=(",", ":")).encode()
    require(digest(canonical) == envelope["complete"], f"{source}: changed data")
    return run


def archive_report(repo):
    sys.path.insert(0, str(repo / "scripts/perf716"))
    import aggregate716 as legacy

    folder = repo / "docs/agent-delegation-phase1/implementation-progress/issue-716"
    pin = legacy.sha((folder / "identity716.json").read_bytes())
    head = load_json((folder / "identity716.json").read_bytes())["head"]
    archive = []
    series = set()
    excluded = defaultdict(Counter)
    for system in ("Windows", "Linux"):
        for variant, suffix in (("main", ""), ("repeat", "-repeat"), ("extra", "-200000")):
            path = folder / f"{system}{suffix}.json"
            run = decode_archive(path.read_bytes(), legacy.sha, path.name)
            require((run["system"], run["pin"], run["sha"]) == (system, pin, head),
                    f"archive identity mismatch: {path.name}")
            histories = (200000,) if variant == "extra" else (0, 100, 1000, 10000, 100000)
            for level in archive_levels(run, histories, path.name):
                history = level["n"]
                phases = ARCHIVE_PHASES.get(history, set())
                groups = defaultdict(list)
                for sample in level["samples"]:
                    phase, width, block, metric, ns, outcome = sample.split(",")
                    if phase not in phases:
                        excluded[path.name]["outside-selected-series"] += 1
                    elif metric == "wall" or metric.startswith("route-"):
                        groups[phase, int(width), int(block)].append((metric, int(ns), outcome))
                    else:
                        excluded[path.name]["component-metric"] += 1
                expected = {(phase, width, block)
                            for phase in phases
                            for width in ((1, 2, 4, 8, 16) if phase == "M03" else (4,))
                            for block in range(6 if history == 100000 else 2)}
                require(set(groups) == expected, f"missing or unexpected archive blocks: {path.name}/{history}")
                for (phase, width, block), samples in sorted(groups.items()):
                    key = (system, variant, history, phase, width, block)
                    require(key not in series, f"duplicate archive series: {key}")
                    series.add(key)
                    walls = [ns for name, ns, outcome in samples if name == "wall" and outcome == "ok"]
                    calls = [(name.removeprefix("route-"), ns, result) for name, ns, result in samples
                             if name.startswith("route-")]
                    mix = ARCHIVE_MIX[phase].split()
                    require(len(walls) == 1 and walls[0] > 0 and len(samples) == 33
                            and Counter(route for route, _, _ in calls)
                            == Counter(mix[i % len(mix)] for i in range(32))
                            and all(ns >= 0 and result in ARCHIVE_STATES for _, ns, result in calls),
                            f"bad archive block: {path.name}/{history}/{phase}/{width}/{block}")
                    archive.append({"source": path.name, "variant": variant, "history": history,
                                    "phase": phase, "width": width, "block": block, "wall_ns": walls[0],
                                    "calls": calls, "scale_end_running": dict(level["after"]["goals"]).get("RUNNING", 0)})
    summary, waves = legacy.aggregate(folder)
    cells = defaultdict(list)
    for block in archive:
        key = tuple(block[name] for name in ("source", "history", "phase", "width"))
        cells[key].append(block)
    output = []
    for (source, history, phase, width), blocks in cells.items():
        samples = [sample for block in blocks for sample in block["calls"]]
        wall = sum(block["wall_ns"] for block in blocks)
        counts = Counter(state for _, _, state in samples)
        by_route = defaultdict(list)
        for route, ns, state in samples:
            by_route[route, state].append(ns)
        output.append({"source": source, "history": history, "phase": phase, "width": width,
                       "blocks": len(blocks), "wall_ns": wall, "counts": dict(counts),
                       "all": distribution(ns for _, ns, _ in samples),
                       "ok": distribution(ns for _, ns, state in samples if state == "ok"),
                       "calls_per_sec": len(samples) * 10**9 / wall,
                       "ok_per_sec": counts["ok"] * 10**9 / wall,
                       "scale_end_running": blocks[0]["scale_end_running"],
                       "by_route_outcome": [{"route": route, "outcome": state, **distribution(times)}
                                            for (route, state), times in sorted(by_route.items())]})
    return {"measured_sha": head, "legacy_summary_rows": len(summary), "legacy_waves": len(waves),
            "cells": output, "blocks": archive,
            "exclusions": [{"source": source, "reason": reason, "n": n}
                           for source, reasons in sorted(excluded.items())
                           for reason, n in sorted(reasons.items())]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sample = sub.add_parser("sample")
    sample.add_argument("path", type=Path)
    archive = sub.add_parser("archive")
    archive.add_argument("repo", type=Path)
    args = parser.parse_args()
    result = (report_wave(load_json(args.path.read_bytes())) if args.command == "sample"
              else archive_report(args.repo.resolve()))
    print(json.dumps(result, indent=2, ensure_ascii=True))


if __name__ == "__main__":
    main()
