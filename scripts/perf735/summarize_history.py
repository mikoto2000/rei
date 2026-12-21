"""Validate and summarize the #733 history profile or its preserved pilot, offline."""

import argparse
import csv
from hashlib import sha256
import json
from pathlib import Path
import re
from statistics import median
import sys
from zipfile import BadZipFile, ZipFile

from managed_claim import (DRIVE_FLOOR_BYTES, HISTORY_CELLS, HISTORY_PROFILE, HISTORY_SAMPLES,
                           HISTORY_WARMUPS, POLL_SECONDS, SIZE_BYTES, WALL_SECONDS)
from preflight import load_json, report_wave, require, span_paths
from summarize_smoke import ADDED_ACTIONS, hex_id, integer

ROUNDS = HISTORY_WARMUPS + HISTORY_SAMPLES
NAMES = tuple(HISTORY_CELLS)
MAX_NS = WALL_SECONDS * 10**9
FIELDS = ("attempts", "operations", "possible", "history", "debits", "witnesses")
METRICS = ("total", "exposure_sql", "grant_verify", "verify_projection")
LIVE_PARTS = {"exposure_sql": "exposure.sql", "grant_verify": "grant.verify",
              "verify_projection": "grant.verify.projection"}
SPAN_TREE = {
    ("S.writer.wait",), ("S.writer.hold",), ("S.writer.hold", "grant.verify"),
    ("S.writer.hold", "grant.verify", "grant.verify.projection"),
    ("S.writer.hold", "exposure.sql"), ("S.writer.hold", "grant.seal"),
    ("S.writer.hold", "S.commit"),
}
ARCHIVE_FIELDS = ("condition,iteration,order,attempts,operations,possible,history,debits,total,"
                  "reservation_net,callback_other,writer_other,WRITER_WAIT,WRITER_HELD,CALLBACK,"
                  "RESERVATION,EXPOSURE,DEBIT,STAGE,VERIFY,SEAL,VERIFY_PROJECTION,"
                  "SEAL_PROJECTION,WITNESS_SYNC_WRITE,COMMIT").split(",")
ZIP_FILES = {
    "source/GrantBook.java", "source/GrantClaim733.java", "source/GrantProfile.java",
    "source/PlanRouteWitness.java", "source/SqliteDelegationLedger.java",
    "source/StorageDatabase.java", "source/Stats733.java", "run.ps1", "summarize.py",
    "instrumentation.patch", "issue-733-managed-claim.md",
}


def checked_environment(data):
    allowed = {"os": ("Windows 11", "Linux"), "arch": ("amd64", "x86_64"),
               "java": ("25",), "jdbc": ("3.54.1.0",)}
    require(data["preset"] == HISTORY_PROFILE
            and all(data[k] in options for k, options in allowed.items()),
            "unsupported public environment")
    return {k: data[k] for k in allowed}


def state(name, round_number, issued=False):
    operations, possible, history = HISTORY_CELLS[name]
    extra = int(issued)
    serial = history + 3 * round_number + extra
    return dict(zip(FIELDS, (operations + ROUNDS, operations + round_number + extra,
                             possible + extra, serial, round_number + extra, serial), strict=True))


def check_state(actual, expected):
    require(type(actual) is dict and set(actual) == set(FIELDS)
            and all(type(actual[k]) is int and actual[k] == expected[k] for k in FIELDS),
            "history, witness inventory, or accounting differs")


def sequence():
    for round_number in range(ROUNDS):
        for order in range(len(NAMES)):
            yield NAMES[(round_number + order) % len(NAMES)], round_number, order


def live_metrics(call):
    spans = list(span_paths(call["spans"]))
    paths = [path for path, _ in spans]
    require(len(paths) == len(SPAN_TREE) and set(paths) == SPAN_TREE, "missing or misplaced history span")
    wait, hold = call["spans"]
    require(wait[0] == "S.writer.wait" and hold[0] == "S.writer.hold" and wait[2] == hold[1],
            "history writer boundary differs")
    children = hold[3]
    verify, exposure, seal, commit = children
    require([span[0] for span in children] == ["grant.verify", "exposure.sql", "grant.seal", "S.commit"],
            "history span order differs")
    require(all(left[2] <= right[1] for left, right in zip(children, children[1:])),
            "history span times are out of order")
    durations = {span[0]: span[2] - span[1] for span in
                 (wait, hold, verify, exposure, seal, commit, *verify[3])}
    metrics = {metric: durations[label] for metric, label in LIVE_PARTS.items()}
    metrics["total"] = call["end_ns"] - call["begin_ns"]
    metrics["grant_verify_exclusive"] = metrics["grant_verify"] - metrics["verify_projection"]
    metrics.update({"writer_wait": durations["S.writer.wait"], "writer_hold": durations["S.writer.hold"],
                    "seal": durations["grant.seal"], "commit": durations["S.commit"]})
    return metrics


def stats(values):
    return {"n": len(values), "p50_ns": median(values),
            "p95_ns": max(values)}  # The fixed sample count is eight.


def aggregate(measured):
    keys = tuple(measured[NAMES[0]][0])
    cells = {}
    for name in NAMES:
        require(len(measured[name]) == HISTORY_SAMPLES, "incomplete history cell")
        operations, possible, history = HISTORY_CELLS[name]
        cells[name] = {"attempts": operations + ROUNDS, "historical_operations": operations,
                       "possible": possible, "initial_witnesses": history,
                       "first_measured_witnesses": history + 3 * HISTORY_WARMUPS,
                       "last_measured_witnesses": history + 3 * (ROUNDS - 1),
                       "final_witnesses": history + 3 * ROUNDS,
                       "final_debits": ROUNDS,
                       "timings": {key: stats([item[key] for item in measured[name]]) for key in keys}}
    pairs = []
    for left, right in zip(NAMES, NAMES[1:]):
        differences = {}
        for metric in METRICS:
            delta = [b[metric] - a[metric] for a, b in zip(measured[left], measured[right], strict=True)]
            differences[metric] = {"n": len(delta), "median_delta_ns": median(delta),
                                   "increased": sum(value > 0 for value in delta)}
        pairs.append({"from": left, "to": right, "metrics": differences})
    return {"warmups_per_cell": HISTORY_WARMUPS, "samples_per_cell": HISTORY_SAMPLES,
            "cells": cells, "paired_round_deltas": pairs}


def validate_run(root, *, result=None):
    names = ("plan.json", "events.jsonl", "history-wave.json", "capacity.jsonl")
    original = {name: (root / name).read_bytes() for name in names}
    if result is None:
        original["result.json"] = (root / "result.json").read_bytes()
        result = load_json(original["result.json"])
        require(result["state"] == "checked", "history run was not checked")
    require(result["cutoff"] is None, "history run was cut off")
    integer(result["jvmReturnCode"], 0, 0, "exit code")
    plan = load_json(original["plan.json"])
    require(plan["profile"] == HISTORY_PROFILE and plan["sequence"] == list(NAMES)
            and plan["conditions"] == {name: list(value) for name, value in HISTORY_CELLS.items()}
            and all(type(value) is int for cell in plan["conditions"].values() for value in cell)
            and type(plan["pollSeconds"]) is float and plan["pollSeconds"] == POLL_SECONDS,
            "history plan differs")
    for key, expected in (("writerThreads", 1), ("warmups", HISTORY_WARMUPS), ("samples", HISTORY_SAMPLES),
                          ("deadlineSeconds", WALL_SECONDS), ("scratchBytesLimitAtPoll", SIZE_BYTES),
                          ("driveFloorBytes", DRIVE_FLOOR_BYTES)):
        integer(plan[key], expected, expected, key)
    capacity = [load_json(row) for row in original["capacity.jsonl"].splitlines()]
    require(1 <= len(capacity) <= int(WALL_SECONDS / POLL_SECONDS) + 2, "invalid capacity inventory")
    elapsed = [row["elapsedSeconds"] for row in capacity]
    require(all(type(value) in (int, float) and 0 <= value < WALL_SECONDS for value in elapsed)
            and elapsed == sorted(elapsed), "invalid capacity time")
    require(all(type(row["filesystemFreeBytes"]) is int and row["filesystemFreeBytes"] >= DRIVE_FLOOR_BYTES
                for row in capacity), "free-space observation violates drive floor")
    peak = max(integer(row["observedFileBytes"], 0, SIZE_BYTES - 1, "capacity bytes") for row in capacity)
    require(peak == integer(result["peakObservedFileBytes"], 0, SIZE_BYTES - 1, "peak bytes"),
            "capacity observations disagree")

    archive = [load_json(line) for line in original["events.jsonl"].splitlines()]
    order = list(sequence())
    require([(item["phase"], item["arm"]) for item in archive] ==
            [("environment", "history"), *(("history-before", name) for name in NAMES),
             *(("history-sample", name) for name, _, _ in order),
             *(("history-after", name) for name in NAMES), ("complete", "history")],
            "unexpected, missing, or reordered event")
    environment = checked_environment(archive[0]["data"])
    for offset, name in enumerate(NAMES):
        check_state(archive[1 + offset]["data"], state(name, 0))
        check_state(archive[-1 - len(NAMES) + offset]["data"], state(name, ROUNDS))
    integer(archive[-1]["data"]["calls"], len(order), len(order), "completed calls")
    wave = load_json(original["history-wave.json"])
    wave_start, wave_end = wave["wall_ns"]
    integer(wave_start, 0, 0, "history wave origin")
    integer(wave_end, 1, MAX_NS, "history wave deadline")
    # The JVM's relative wave starts after the supervisor launches it.
    require(wave_end <= elapsed[-1] * 10**9, "history wave ends after final process observation")
    wave_summary = report_wave(wave)
    require(wave["mode"] == "detailed" and set(wave["lanes"]) == {"writer"}
            and wave_summary["checked_responses"]["n"] == len(order)
            and wave_summary["outcomes"]["ok"] == len(order), "history wave did not complete")
    measured = {name: [] for name in NAMES}
    ids = set()
    for idx, (name, rnd, position) in enumerate(order):
        event = archive[1 + len(NAMES) + idx]["data"]
        call = wave["calls"][idx]
        entry = wave["lanes"]["writer"][idx]
        key = f"{name}-{rnd}"
        require(event["id"] == call["id"] == entry["id"] == key
                and entry["route"] == "managed-claim" and entry["operation"] == "claim"
                and event["warmup"] is (rnd < HISTORY_WARMUPS)
                and call["trace"] == "complete" and call["outcome"] == "ok"
                and event["journalAdditions"] == list(ADDED_ACTIONS), "invalid history sample")
        for field, value in (("round", rnd), ("order", position), ("debit", 1), ("observedTokens", 0),
                             ("timingMissing", 0), ("timingDropped", 0)):
            integer(event[field], value, value, field)
        integer(call["business_completed"], 1, 1, "business completion")
        for field, expected in (("before", state(name, rnd)), ("issued", state(name, rnd, True)),
                                ("after", state(name, rnd + 1))):
            check_state(event[field], expected)
        issued, = call["issued"]
        require(issued["id"] == event["operation"] and issued["id"] not in ids, "duplicate or mismatched issue")
        ids.add(issued["id"])
        sample = live_metrics(call)
        require(sample["total"] == integer(event["elapsedNs"], 0, MAX_NS, "elapsed ns"),
                "history span and return disagree")
        if rnd >= HISTORY_WARMUPS:
            measured[name].append(sample)
    public = {"profile": HISTORY_PROFILE, "source_commit": hex_id(plan["base"], 40, "source commit"),
              "overlay_sha256": hex_id(plan["overlaySha256"], 64, "overlay"), "environment": environment,
              "exit_observed_seconds": round(elapsed[-1], 3), "peak_observed_bytes": peak,
              **aggregate(measured)}
    if "result.json" in original:
        require(result["arms"]["history"] == public, "checked history report differs")
        public["original_sha256"] = {name: sha256(raw).hexdigest() for name, raw in original.items()}
    return public


def checked_zip(raw):
    import io

    with ZipFile(io.BytesIO(raw)) as archive:
        names = archive.namelist()
        require(len(names) == len(ZIP_FILES) + 1 and set(names) == ZIP_FILES | {"sha256.txt"},
                "unexpected preserved ZIP inventory")
        entries = {}
        for line in archive.read("sha256.txt").decode().splitlines():
            expected, name = line.split("  ", 1)
            require(name in ZIP_FILES and name not in entries and
                    sha256(archive.read(name)).hexdigest() == hex_id(expected, 64, "entry digest"),
                    "preserved ZIP manifest differs")
            entries[name] = expected
        require(set(entries) == ZIP_FILES, "incomplete ZIP manifest")
    return len(entries)


def summarize_archived(zip_path, log_path):
    raw_zip, raw_log = zip_path.read_bytes(), log_path.read_bytes()
    checked = checked_zip(raw_zip)
    lines = raw_log.decode("utf-8-sig", errors="replace").splitlines()
    commit = hex_id(lines[0], 40, "source commit")
    require(lines[1] == "environment,Windows 11,amd64,java=25,jdbc=3.54.1.0,warm=2,measured=8",
            "unknown preserved environment or sample plan")
    footer = re.fullmatch(r"PASS used-bytes-at-checkpoints=(\d+) elapsed-ns=(\d+)", lines[-1])
    require(footer is not None, "preserved run incomplete")
    peak = integer(int(footer[1]), 0, SIZE_BYTES - 1, "preserved measured bytes")
    elapsed = integer(int(footer[2]), 1, MAX_NS, "preserved elapsed ns")
    rows = list(csv.reader(lines[2:-1]))
    require(all(row and (row[0] in {"columns", "verified", "sample", "pad", "budget", "storage"}
                         or row[0].startswith("[storage]")) for row in rows),
            "unknown or failed preserved event")
    header, = [row[1:] for row in rows if row[0] == "columns"]
    require(header == ARCHIVE_FIELDS, "unknown preserved columns")
    verifications = [row[1:] for row in rows if row[0] == "verified"]
    require([(row[0], row[1]) for row in verifications] ==
            [(name, phase) for phase in ("before", "after") for name in NAMES],
            "preserved verification inventory differs")
    for name, phase, *values in verifications:
        check_state(dict(zip(FIELDS, map(int, values), strict=True)),
                    state(name, 0 if phase == "before" else ROUNDS))
    measured = {name: [] for name in NAMES}
    for row, (name, rnd, pos) in zip((row[1:] for row in rows if row[0] == "sample"), sequence(), strict=True):
        sample = dict(zip(ARCHIVE_FIELDS, row, strict=True))
        require(sample.pop("condition") == name and int(sample.pop("iteration")) == rnd - HISTORY_WARMUPS
                and int(sample.pop("order")) == pos, "preserved sample pairing differs")
        numbers = {key: integer(int(value), 0, MAX_NS, key) for key, value in sample.items()}
        check_state({**{k: numbers[k] for k in FIELDS if k != "witnesses"},
                     "witnesses": numbers["history"]}, state(name, rnd))
        n = numbers
        require(n["WRITER_WAIT"] + n["WRITER_HELD"] <= n["total"]
                and n["WRITER_HELD"] == n["CALLBACK"] + n["COMMIT"] + n["writer_other"]
                and n["CALLBACK"] == n["RESERVATION"] + n["EXPOSURE"] + n["DEBIT"] + n["STAGE"]
                    + n["SEAL"] + n["callback_other"]
                and n["RESERVATION"] == n["VERIFY"] + n["reservation_net"]
                and n["VERIFY_PROJECTION"] <= n["VERIFY"]
                and n["SEAL_PROJECTION"] + n["WITNESS_SYNC_WRITE"] <= n["SEAL"],
                "preserved nested timing differs")
        if rnd >= HISTORY_WARMUPS:
            measured[name].append({
                "total": n["total"], "exposure_sql": n["EXPOSURE"], "grant_verify": n["VERIFY"],
                "verify_projection": n["VERIFY_PROJECTION"],
                "grant_verify_exclusive": n["VERIFY"] - n["VERIFY_PROJECTION"],
                "writer_wait": n["WRITER_WAIT"], "writer_hold": n["WRITER_HELD"],
                "seal": n["SEAL"], "commit": n["COMMIT"],
            })
    return {"profile": HISTORY_PROFILE, "evidence": "preserved pilot", "source_commit": commit,
            "environment": {"os": "Windows 11", "arch": "amd64", "java": "25", "jdbc": "3.54.1.0"},
            "elapsed_ns": elapsed, "peak_observed_bytes": peak, "manifest_entries_checked": checked,
            "original_sha256": {"prototype_zip": sha256(raw_zip).hexdigest(),
                                "sample_log": sha256(raw_log).hexdigest()},
            **aggregate(measured)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="source", required=True)
    modes.add_parser("run").add_argument("run_directory", type=Path)
    archive = modes.add_parser("archive")
    archive.add_argument("prototype_zip", type=Path)
    archive.add_argument("log", type=Path)
    args = parser.parse_args()
    try:
        summary = (validate_run(args.run_directory) if args.source == "run"
                   else summarize_archived(args.prototype_zip, args.log))
    except (ArithmeticError, AttributeError, BadZipFile, IndexError, KeyError, OSError, TypeError, ValueError) as exc:
        parser.exit(1, f"invalid history evidence: {type(exc).__name__}\n")
    print(json.dumps(summary, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
