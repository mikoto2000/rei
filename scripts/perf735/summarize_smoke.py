"""Create the publishable #735 summary from an accepted local smoke run."""

import argparse
from hashlib import sha256
import json
from pathlib import Path

import sys

sys.dont_write_bytecode = True

from preflight import load_json, report_wave, require


ARMS = ("outer", "coarse")
ORIGINALS = ("plan.json", "events.jsonl", "capacity.jsonl", "result.json",
             "outer-wave.json", "coarse-wave.json")


def fingerprint(snapshot):
    state = snapshot["state"]
    canonical = json.dumps(state, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    require(sha256(canonical.encode()).hexdigest() == snapshot["fingerprint"],
            "state fingerprint differs")
    return snapshot["fingerprint"]


def summarize(root):
    raw = {name: (root / name).read_bytes() for name in ORIGINALS}
    plan = load_json(raw["plan.json"])
    result = load_json(raw["result.json"])
    events = [load_json(line) for line in raw["events.jsonl"].splitlines()]
    capacity = [load_json(line) for line in raw["capacity.jsonl"].splitlines()]
    require((result["state"], result["jvmReturnCode"], result["cutoff"]) == ("checked", 0, None),
            "source pair did not finish checked")
    phases = ("arm-start", "pre-claim", "claim-return", "post-claim")
    require([(event["arm"], event["phase"]) for event in events] ==
            [("pair", "environment"), *((arm, phase) for arm in ARMS for phase in phases),
             ("pair", "complete")], "unexpected arm order or missing stage")
    require((plan["sequence"], plan["writerThreads"], plan["claimsPerArm"], plan["seedClaims"])
            == (list(ARMS), 1, 1, 0), "unexpected load plan")
    peak = max(point["observedFileBytes"] for point in capacity)
    elapsed = capacity[-1]["elapsedSeconds"]
    require(peak == result["peakObservedFileBytes"]
            and peak < plan["scratchBytesLimitAtPoll"] and elapsed < plan["deadlineSeconds"],
            "capacity or deadline observations disagree")

    arms = {}
    for arm in ARMS:
        before, dispatch, after = [event["data"] for event in events
                                   if event["arm"] == arm and event["phase"] != "arm-start"]
        initial, completed = before["state"], after["state"]
        require((len(initial["attempts"]), len(initial["operations"]), initial["debits"])
                == (1, 0, 0), f"{arm}: initial attempt or accounting differs")
        require((len(completed["operations"]), completed["debits"],
                 completed["attempts"][0]["state"]) == (1, 1, "COMPLETE"),
                f"{arm}: result or accounting differs")
        operation, = completed["operations"]
        require(operation["observed_tokens"] == 0 and operation["validated_ref IS NOT NULL"] == 1,
                f"{arm}: known-zero adoption differs")
        n = len(initial["history"])
        stages = [item["action"] for item in completed["history"][n:]]
        witnesses_before = set(initial["witness"])
        witnesses_after = set(completed["witness"])
        require(completed["history"][:n] == initial["history"]
                and stages == ["claim", "terminal", "adopt"]
                and witnesses_before <= witnesses_after
                and len(witnesses_after - witnesses_before) == 3,
                f"{arm}: journal or witness delta differs")
        wave = load_json(raw[f"{arm}-wave.json"])
        report = report_wave(wave)
        call, = wave["calls"]
        issued, = call["issued"]
        require(report == result["arms"][arm] and report["checked_responses"]["n"] == 1
                and report["outcomes"]["ok"] == 1 and call["end_ns"] == dispatch["elapsedNs"]
                and issued["id"] == dispatch["operation"] and dispatch["timingMissing"] == 0
                and dispatch["timingDropped"] == 0, f"{arm}: trace or dispatch differs")
        data = {
            "initial_fingerprint": fingerprint(before), "final_fingerprint": fingerprint(after),
            "accepted_calls": 1, "operations": 1, "debits": 1, "observed_tokens": 0,
            "claim_return_ns": dispatch["elapsedNs"], "witnesses_before": len(witnesses_before),
            "witnesses_after": len(witnesses_after), "journal_additions": stages,
            "missing_spans": dispatch["timingMissing"], "dropped_spans": dispatch["timingDropped"],
        }
        if arm == "coarse":
            wait, hold = call["spans"]
            require(wave["mode"] == "detailed" and call["trace"] == "complete"
                    and (wait[0], hold[0]) == ("S.writer.wait", "S.writer.hold")
                    and wait[2] == hold[1]
                    and [span[0] for span in hold[3]] == ["grant.verify", "grant.seal", "S.commit"],
                    "coarse writer boundary or stages differ")
            data["spans_ns"] = {name: [start, end] for name, start, end, _ in (wait, hold, *hold[3])}
        else:
            require(wave["mode"] == "outer" and not call["spans"], "outer-only wave contains spans")
        arms[arm] = data

    for kind, source in (("initial", "preClaimFingerprint"), ("final", "postClaimFingerprint")):
        key = f"{kind}_fingerprint"
        require(arms["outer"][key] == arms["coarse"][key] == events[-1]["data"][source],
                f"{kind} state differs between arms")
    environment = events[0]["data"]
    return {
        "purpose": "synthetic parentless managed-claim instrumentation smoke",
        "source_commit": plan["base"], "overlay_sha256": plan["overlaySha256"],
        "environment": {key: environment[key] for key in ("os", "arch", "java", "jdbc")},
        "writer_threads": 1, "claims_per_arm": 1, "seed_claims": 0,
        "exit_code": result["jvmReturnCode"], "cutoff": result["cutoff"],
        "exit_observed_seconds": round(elapsed, 3), "capacity_samples": len(capacity),
        "capacity_peak_observed_bytes": peak, "deadline_trigger_seconds": plan["deadlineSeconds"],
        "capacity_trigger_bytes": plan["scratchBytesLimitAtPoll"],
        "capacity_poll_seconds": plan["pollSeconds"], "arms": arms,
        "original_sha256": {name: sha256(contents).hexdigest() for name, contents in raw.items()},
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run_directory", type=Path)
    args = parser.parse_args()
    print(json.dumps(summarize(args.run_directory), indent=2))


if __name__ == "__main__":
    main()
