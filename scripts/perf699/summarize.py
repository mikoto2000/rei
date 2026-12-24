"""Validate paired DAG evidence and write capacity and latency summaries."""

import argparse
from collections import Counter, defaultdict
import csv
from hashlib import sha256
import json
import math
from pathlib import Path


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def intervals_union(intervals):
    end = 0
    total = 0
    for left, right in sorted(intervals):
        total += max(0, right - max(left, end))
        end = max(end, right)
    return total


def one(group, phase):
    events = group[phase]
    require(len(events) == 1, f"{phase} event count: {len(events)}")
    return events[0]


def statistics(values):
    values = sorted(values)
    return [len(values), *[values[math.ceil(len(values) * p) - 1] for p in (.5, .95, .99)], values[-1]]


def summarize_arm(path, planned):
    data = read(path / "sample.json")
    events = [json.loads(line) for line in (path / "events.ndjson").read_text(encoding="utf-8").splitlines()]
    require(data["dropped"] == 0, f"Dropped events: {path}")
    sample = data["sample"]
    expected = {("delayMs" if key == "delay_ms" else key): value
                for key, value in planned["sample"].items()}
    require(sample == expected, f"Arm configuration differs from schedule: {path}")
    before = data["before"]
    require(before["M.graphs"] == (sample["history"] if sample["axis"] == "graph" else 0)
            and before["S.operations"] == (sample["history"] if sample["axis"] == "operation" else 0)
            and before["S.possible"] == 0,
            f"Stored seed composition differs from schedule: {path}")
    phases = defaultdict(list)
    for event in events:
        require(0 <= event["startNs"] <= event["endNs"], f"Invalid span: {event}")
        phases[event["phase"]].append(event)
    wall = one(phases, "graph.wall")
    require(all(wall["startNs"] <= item["startNs"] <= item["endNs"] <= wall["endNs"]
                for item in events), f"Observed event outside graph call: {path}")
    duration = wall["endNs"] - wall["startNs"]
    if sample["control"] == "stop-before":
        require(data["status"] == "DENIED" and data["calls"] == 0 and not phases["fake.response"],
                f"Stop control issued work: {path}")
        return data, {"graph.wall": [duration]}, Counter()
    ids = {node["id"] for node in data["spec"]["nodes"]}
    require(data["status"] == "COMPLETED" and data["calls"] == len(ids) == sample["nodes"]
            and data["remaining"] == 0, f"Graph business outcome differs: {path}")
    if sample["version"] == "v2":
        require(data["integrity"] == "MATCHED", f"Managed DAG integrity differs: {path}")
    fake = {event["node"]: event for event in phases["fake.response"]}
    require(len(phases["fake.response"]) == len(ids) and set(fake) == ids, "Missing/duplicate Fake response")
    external = intervals_union((v["startNs"], v["endNs"]) for v in fake.values())
    values = defaultdict(list, {"graph.wall": [duration], "fake.union": [external],
                                "wall.outsideFake": [duration - external]})
    counts = Counter()
    for phase, records in phases.items():
        if records:
            values[phase] = [item["endNs"] - item["startNs"] for item in records]
            counts[phase] = len(records)
            for event in records:
                if phase.startswith("witness."):
                    counts[f"{phase}.{event['outcome']}"] += 1
                    counts[f"{phase}.bytes"] += event["value"]
                if ".jdbc." in phase and event["outcome"] in ("busy", "locked", "error"):
                    counts[f"{phase}.{event['outcome']}"] += 1
    if sample["trace"] != "outer":
        for phase in ("graph.issue", "graph.claim", "graph.aggregate"):
            one(phases, phase)
        managed = sample["version"] == "v2"
        for phase in ("node.ready", "worker.queue", "worker.run",
                      "node.claim.update" if managed else "node.claim",
                      "M.receipt" if managed else "M.result"):
            require(len(phases[phase]) == len(ids)
                    and {event["node"] for event in phases[phase]} == ids,
                    f"Missing or duplicate {phase}: {path}")
        ready = {event["node"]: event for event in phases["node.ready"]}
        worker = {event["node"]: event for event in phases["worker.run"]}
        claims = {event["node"]: event["endNs"]
                  for event in phases["node.claim.update" if managed else "node.claim"]}
        wave_claim = {event["wave"]: event["endNs"] for event in phases["M.wave.claim"]}
        values["node.readyToClaim"] = [
            (wave_claim[ready[node]["wave"]] if managed else claims[node]) - ready[node]["startNs"]
            for node in sorted(ids)]
        values["node.readyToWorker"] = [worker[node]["startNs"] - ready[node]["startNs"]
                                       for node in sorted(ids)]
        highwater = running = 0
        for _, increment in sorted((at, inc) for event in worker.values()
                                   for at, inc in [(event["startNs"], 1), (event["endNs"], -1)]):
            running += increment
            highwater = max(highwater, running)
        counts["worker.highwater"] = highwater
        counts["wave.count"] = len({event["wave"] for event in ready.values()})
        require(1 <= highwater <= sample["workers"] and all(
            value >= 0 for phase in ("node.readyToClaim", "node.readyToWorker") for value in values[phase]),
            f"Invalid worker/claim ordering: {path}")
        terminal = {event["node"]: event["endNs"]
                    for event in phases["M.receipt" if managed else "M.result"]}
        values["node.fakeToMPersist"] = [terminal[node] - fake[node]["endNs"] for node in sorted(ids)]
        require(all(value >= 0 for value in values["node.fakeToMPersist"]), "Result persisted before Fake terminal")
        if managed:
            for phase in ("root.open", "root.seal", "graph.select"):
                one(phases, phase)
            wait = phases["root.guard.wait"]
            hold = phases["root.guard.hold"]
            require(wait and Counter((event["thread"], event["endNs"]) for event in wait)
                    == Counter((event["thread"], event["startNs"]) for event in hold), "Guard boundaries differ")
        if sample["trace"] == "detailed":
            for medium in ("M", "C", "S") if managed else ("M",):
                require(counts[f"{medium}.jdbc.select"], f"No {medium} statements observed")
            if managed:
                require(counts["witness.parent.read"], "No parent witness contents observed")
    return data, dict(values), counts


def main(run, output):
    status = read(run / "status.json")
    require(status["exitCode"] == 0 and status["stopped"] is None, "Incomplete original run")
    manifest = read(run / "manifest.json")
    output.mkdir()
    results = defaultdict(dict)
    arm_rows, capacities, counters, timeline = [], [], [], []
    for i, planned in enumerate(manifest["arms"]):
        name = f"arm-{i:03}"
        path = run / name
        data, values, counts = summarize_arm(path, planned)
        config = data["sample"]
        found = results[planned["pair"]]
        require(config["version"] not in found, "Duplicate version within pair")
        found[config["version"]] = (data, values, planned["stage"])
        arm_rows.append({"arm": name, **planned, "status": data["status"], "calls": data["calls"],
                         "remaining": data["remaining"], "integrity": data["integrity"],
                         "usageUnknown": data["usageUnknown"], "environment": data["environment"]})
        before, after, closed = data["before"], data["after"], read(path / "closed-files.json")
        for key in sorted(before.keys() | after.keys() | closed.keys()):
            left, right = before.get(key, 0), after.get(key, 0)
            capacities.append((name, key, left, right, right - left, closed.get(key, "")))
        counters.extend((name, metric, value) for metric, value in sorted(counts.items()))
        timeline.extend((name, phase, *statistics(samples)) for phase, samples in sorted(values.items()))
    pooled = defaultdict(list)
    differences = defaultdict(list)
    for identifier, versions in results.items():
        if identifier == "control":
            continue
        require(set(versions) == {"v1", "v2"}, f"Missing version in {identifier}")
        (v1, a, phase1), (v2, b, phase2) = versions["v1"], versions["v2"]
        require(phase1 == phase2 and v1["spec"] == v2["spec"] and v1["outputs"] == v2["outputs"],
                f"Paired inputs/outputs differ: {identifier}")
        require(all(v1["before"][key] == v2["before"][key] for key in v1["before"]
                    if key.endswith(".rows") or key in {"S.version1", "S.operations", "S.grantHistory"}),
                f"Paired starting logical counts differ: {identifier}")
        if phase1 == "measured":
            for version, values in (("v1", a), ("v2", b)):
                for phase, spans in values.items():
                    pooled[version, phase].extend(spans)
            for phase in set(a) & set(b):
                # Pair per-arm medians rather than pairing unrelated workers or SQL statements.
                differences[phase].append(statistics(b[phase])[1] - statistics(a[phase])[1])
    if manifest["profile"] == "smoke-history":
        for version in ("v1", "v2"):
            grant_zero, grant_one, op_zero, op_one = (
                results[f"history-{i}"][version][0]["before"] for i in range(4))
            require(grant_one["S.grantHistory"] - grant_zero["S.grantHistory"] == 1
                    and grant_one["S.operations"] == grant_zero["S.operations"]
                    and op_one["S.operations"] - op_zero["S.operations"] == 1,
                    f"History axis did not add the intended primary record: {version}")
    fields = ("n", "p50_ns", "p95_ns", "p99_ns", "max_ns")
    write(output / "arm-latency.csv", ("arm", "phase", *fields), timeline)
    write(output / "capacity.csv", ("arm", "metric", "before", "after", "delta", "closed"), capacities)
    write(output / "counters.csv", ("arm", "metric", "count_or_bytes"), counters)
    write(output / "summary.csv", ("series", "phase", *fields),
          [(version, phase, *statistics(values)) for (version, phase), values in sorted(pooled.items())]
          + [("paired_median_delta_v2_minus_v1", phase, *statistics(values))
             for phase, values in sorted(differences.items())])
    (output / "invariants.json").write_text(json.dumps(arm_rows, indent=2) + "\n", encoding="utf-8")
    originals = [run / name for name in ("manifest.json", "status.json", "capacity.ndjson")]
    originals += [path for path in sorted(run.glob("arm-*/*"))
                  if path.name in {"sample.json", "events.ndjson", "closed-files.json"}]
    (output / "sha256.txt").write_text("".join(
        f"{sha256(p.read_bytes()).hexdigest()}  {p.relative_to(run).as_posix()}\n" for p in originals),
        encoding="utf-8")


def write(path, header, rows):
    with path.open("x", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(header)
        writer.writerows(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    main(args.run, args.output)
