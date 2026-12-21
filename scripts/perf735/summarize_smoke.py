"""Create the publishable #735 summary from an accepted local smoke run."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import re

import sys

sys.dont_write_bytecode = True

from managed_claim import ARMS, POLL_SECONDS, SIZE_BYTES, WALL_SECONDS
from preflight import load_json, report_wave, require


MEASURED_ENVIRONMENT = {"os": "Windows 11", "arch": "amd64", "java": "25", "jdbc": "3.54.1.0"}
PRESET = "one-parentless-claim-per-arm"
ADDED_ACTIONS = ("claim", "terminal", "adopt")
WRITER_SPANS = ("S.writer.wait", "S.writer.hold", "grant.verify", "grant.seal", "S.commit")
MAX_CLAIM_NS = WALL_SECONDS * 10**9
MAX_CAPACITY_SAMPLES = int(WALL_SECONDS / POLL_SECONDS) + 2
ORIGINALS = ("plan.json", "events.jsonl", "capacity.jsonl", "result.json",
             "outer-wave.json", "coarse-wave.json")


def hex_id(value, length, label):
    require(type(value) is str and re.fullmatch(rf"[0-9a-f]{{{length}}}", value) is not None,
            f"invalid {label}")
    return value


def integer(value, minimum, maximum, label):
    require(type(value) is int and minimum <= value <= maximum, f"invalid {label}")
    return value


def fingerprint(snapshot):
    recorded = hex_id(snapshot["fingerprint"], 64, "state fingerprint")
    canonical = json.dumps(snapshot["state"], sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    computed = sha256(canonical.encode()).hexdigest()
    require(computed == recorded, "state fingerprint differs")
    return computed


def verify_environment(data):
    require(all(data[key] == value for key, value in MEASURED_ENVIRONMENT.items())
            and data["preset"] == PRESET, "environment is outside the approved smoke profile")


def summarize(root):
    raw = {name: (root / name).read_bytes() for name in ORIGINALS}
    plan = load_json(raw["plan.json"])
    result = load_json(raw["result.json"])
    events = [load_json(line) for line in raw["events.jsonl"].splitlines()]
    capacity = [load_json(line) for line in raw["capacity.jsonl"].splitlines()]
    commit = hex_id(plan["base"], 40, "source commit")
    overlay = hex_id(plan["overlaySha256"], 64, "overlay fingerprint")
    exit_code = integer(result["jvmReturnCode"], 0, 0, "exit code")
    require(result["state"] == "checked" and result["cutoff"] is None,
            "source pair did not finish checked")
    phases = ("arm-start", "pre-claim", "claim-return", "post-claim")
    require([(event["arm"], event["phase"]) for event in events] ==
            [("pair", "environment"), *((arm, phase) for arm in ARMS for phase in phases),
             ("pair", "complete")], "unexpected arm order or missing stage")
    verify_environment(events[0]["data"])
    for key, expected in (("writerThreads", 1), ("claimsPerArm", 1), ("seedClaims", 0),
                          ("deadlineSeconds", WALL_SECONDS), ("scratchBytesLimitAtPoll", SIZE_BYTES)):
        integer(plan[key], expected, expected, key)
    require(plan["sequence"] == list(ARMS) and type(plan["pollSeconds"]) is float
            and plan["pollSeconds"] == POLL_SECONDS, "unexpected load or capacity plan")
    count = integer(len(capacity), 1, MAX_CAPACITY_SAMPLES, "capacity samples")
    peak = max(integer(point["observedFileBytes"], 0, SIZE_BYTES - 1, "observed bytes")
               for point in capacity)
    elapsed_times = [point["elapsedSeconds"] for point in capacity]
    require(all(type(value) in (int, float) and 0 <= value < WALL_SECONDS for value in elapsed_times)
            and elapsed_times == sorted(elapsed_times), "invalid elapsed capacity observations")
    elapsed = elapsed_times[-1]
    require(integer(result["peakObservedFileBytes"], 0, SIZE_BYTES - 1, "reported peak bytes") == peak,
            "capacity observations disagree")

    arms = {}
    for arm in ARMS:
        before, dispatch, after = [event["data"] for event in events
                                   if event["arm"] == arm and event["phase"] != "arm-start"]
        initial, completed = before["state"], after["state"]
        integer(initial["debits"], 0, 0, "initial debit count")
        integer(completed["debits"], 1, 1, "completed debit count")
        require(len(initial["attempts"]) == 1 and not initial["operations"],
                f"{arm}: initial attempt or accounting differs")
        require(len(completed["operations"]) == 1 and len(completed["attempts"]) == 1
                and completed["attempts"][0]["state"] == "COMPLETE",
                f"{arm}: result or accounting differs")
        operation, = completed["operations"]
        integer(operation["observed_tokens"], 0, 0, "observed tokens")
        integer(operation["validated_ref IS NOT NULL"], 1, 1, "known-zero adoption")
        n = len(initial["history"])
        stages = [item["action"] for item in completed["history"][n:]]
        witnesses_before = set(initial["witness"])
        witnesses_after = set(completed["witness"])
        require(completed["history"][:n] == initial["history"]
                and stages == list(ADDED_ACTIONS)
                and n == len(witnesses_before) == 4
                and len(completed["history"]) == len(witnesses_after) == 7
                and witnesses_before <= witnesses_after,
                f"{arm}: journal or witness delta differs")
        wave = load_json(raw[f"{arm}-wave.json"])
        report = report_wave(wave)
        call, = wave["calls"]
        issued, = call["issued"]
        duration = integer(dispatch["elapsedNs"], 0, MAX_CLAIM_NS, "claim duration")
        missing = integer(dispatch["timingMissing"], 0, 0, "missing spans")
        dropped = integer(dispatch["timingDropped"], 0, 0, "dropped spans")
        require(report == result["arms"][arm] and report["checked_responses"]["n"] == 1
                and report["outcomes"]["ok"] == 1 and call["end_ns"] == duration
                and issued["id"] == dispatch["operation"], f"{arm}: trace or dispatch differs")
        data = {
            "initial_fingerprint": fingerprint(before), "final_fingerprint": fingerprint(after),
            "accepted_calls": 1, "operations": 1, "debits": 1, "observed_tokens": 0,
            "claim_return_ns": duration, "witnesses_before": len(witnesses_before),
            "witnesses_after": len(witnesses_after), "journal_additions": list(ADDED_ACTIONS),
            "missing_spans": missing, "dropped_spans": dropped,
        }
        if arm == "coarse":
            wait, hold = call["spans"]
            require(wave["mode"] == "detailed" and call["trace"] == "complete"
                    and wait[2] == hold[1], "coarse writer boundary differs")
            spans = {}
            for expected, (name, start, end, _) in zip(WRITER_SPANS, (wait, hold, *hold[3]), strict=True):
                require(name == expected, "coarse stage differs")
                spans[expected] = [
                    integer(start, 0, duration, "span start"),
                    integer(end, start, duration, "span end"),
                ]
            data["spans_ns"] = spans
        else:
            require(wave["mode"] == "outer" and not call["spans"], "outer-only wave contains spans")
        arms[arm] = data

    for kind, source in (("initial", "preClaimFingerprint"), ("final", "postClaimFingerprint")):
        key = f"{kind}_fingerprint"
        paired = hex_id(events[-1]["data"][source], 64, "paired state fingerprint")
        require(arms["outer"][key] == arms["coarse"][key] == paired, f"{kind} state differs between arms")
    return {
        "purpose": "synthetic parentless managed-claim instrumentation smoke",
        "source_commit": commit, "overlay_sha256": overlay,
        "environment": MEASURED_ENVIRONMENT.copy(),
        "writer_threads": 1, "claims_per_arm": 1, "seed_claims": 0,
        "exit_code": exit_code, "cutoff": None,
        "exit_observed_seconds": round(elapsed, 3), "capacity_samples": count,
        "capacity_peak_observed_bytes": peak, "deadline_trigger_seconds": WALL_SECONDS,
        "capacity_trigger_bytes": SIZE_BYTES, "capacity_poll_seconds": POLL_SECONDS, "arms": arms,
        "original_sha256": {name: sha256(contents).hexdigest() for name, contents in raw.items()},
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run_directory", type=Path)
    args = parser.parse_args()
    try:
        summary = summarize(args.run_directory)
    except (ArithmeticError, AttributeError, IndexError, KeyError, OSError, TypeError, ValueError):
        parser.exit(1, "invalid smoke evidence\n")
    print(json.dumps(summary, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
