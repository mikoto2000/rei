"""Synthetic evidence tests. They launch neither Java nor WSL."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import run760


def latency(samples, initial=None):
    value = {"unit": "ns", "samples": samples, "p50": 1, "p95": 2, "p99": 3}
    if initial is not None:
        value.update(initial=initial, verified=samples, warmupSamples=500)
    return value


def heap_points(sizes):
    base = 1_000_000
    return [
        dict(target=n, registrations=n, beforeGc=n, afterGc=n,
             usedBytes=base + n, deltaBytes=n)
        for n in sizes
    ]


def evidence():
    cycle = dict(accepted=64, rejected=65, max=64, remaining=0, pending=0)
    capacity = dict(
        checkpoints=[0, 8, 63, 64], phases=["CANDIDATE", "PREPARING", "BOUND"],
        overflowRefused=True, reusedSlot=True, unchangedAfterRelease=True,
        unchangedAfterExpiry=True, duplicateIssued=False, expiredCanIssue=False,
        afterExpiry=0, cycles=[cycle.copy() for _ in range(100)],
        overload=dict(offers=6400, accepted=64, rejected=6336, max=64, retained=64,
                      after=0, pending=0, controlAccepted=6400, controlRetained=6400),
    )
    timing = {}
    for op, initial in (("admit", 63), ("state", 64), ("continue", 64)):
        for tier, held in (("Normal", 8), ("NearLimit", initial)):
            timing[op + tier] = {kind: latency(2000, held) for kind in ("product", "control")}
    timing["release"] = {kind: latency(2000, 64) for kind in ("product", "control")}
    for n in (8, 64):
        timing["reap" + str(n)] = dict(latency(2000, n), remaining=0,
                                     scheduledRemovedPerSample=n, foregroundRemovedPerSample=0)
    expiry = [
        {"deadline": n, "maxPending": 1, "runs": [
            dict(due=t, actual=t, before=1, remaining=int(t < n), pending=int(t < n),
                 scheduledRemoved=int(t >= n), foregroundRemoved=0)
            for t in range(10, 21 if n > 10 else 11, 10)
        ]}
        for n in (9, 10, 11)
    ]
    concurrency = dict(
        threads=4, opsPerThread=1000, maxRetained=64, maxPending=1, reusedSlot=True,
        remaining=0, pending=0, liveThreads=[], deadlock=False, errors=[], timedOut=False,
        reaperEnded=True, workersEnded=True, collisionWinners=1, collisionLosers=3,
        workers=[dict(rounds=1000, accepted=1000, refusedAtLimit=1000,
                      admit=1000, state=1000, release=1000) for _ in range(4)],
        admit=latency(4000), atLimit=latency(4000), state=latency(4000),
        release=latency(4000), reap=latency(1000),
        expiryByPath=dict(scheduled=253, foreground=747),
        contentionWitness=dict(
            blockedOnReaper=dict(admit=True, state=True, release=True),
            completed=["admit", "release", "state"], expiry=dict(scheduled=1, foreground=0),
            foregroundControl=dict(scheduled=0, foreground=1),
            releaseVerified=True, errors=[], liveThreads=[],
        ),
    )
    empty = dict(entries={}, bytes=0, files=0)
    work = dict(entries={"tmp": {"kind": "directory"}}, bytes=0, files=0)
    residue = dict(
        entries={"owned": dict(kind="directory"),
                 "owned/synthetic.txt": dict(kind="file", bytes=22, sha256="1" * 64)},
        bytes=22, files=1,
    )
    identity = lambda n: "00000000-0000-0000-0000-" + f"{n:012d}"
    fresh = lambda n, disk: dict(
        jvm=identity(n), state="NOT_RETAINED", noCandidate=True, retained=0, disk=disk)
    restart = dict(
        sameJvm=dict(oldJvm=identity(1), oldRetained=64, new=fresh(1, empty)),
        normalExit=dict(oldJvm=identity(2), oldRetained=64, oldExit=0, newExit=0,
                        termination="NORMAL", beforeExit=residue, beforeNewJvm=empty,
                        inNewJvm=fresh(3, empty), afterNewJvm=empty),
        forcedExit=dict(oldJvm=identity(4), oldRetained=64, oldExit=1, newExit=0,
                        termination="FORCED", beforeExit=residue, beforeNewJvm=residue,
                        inNewJvm=fresh(5, residue), afterNewJvm=residue),
    )
    time_fault = dict(afterFailedReap=1, retryPending=1, authorizedDuringFault=False,
                      keptDuringFault=False, afterRecovery=0, pendingAfterRecovery=0)
    return dict(
        parameters=run760.SETTINGS.copy(),
        environment=dict(limit=64), capacity=capacity, timing=timing, expiry=expiry,
        selfCheck=dict(validFill=True, duplicateRejected=True, wrongCountRejected=True,
                       changedBytesDetected=True, threadFailureRecorded=True),
        memory=dict(product=dict(points=heap_points([0, 8, 64]), collected=heap_points([0])[0]),
                    control=dict(points=heap_points([0, 8, 64, 1000])),
                    order="PRODUCT_FIRST", payload="synthetic empty history"),
        concurrency=concurrency, disk=dict(
            before=work, after=work, workDir=".", javaTmpDir="tmp", jvmUserHome=".",
            evidenceAndFixturesOutside=True,
        ), restart=restart,
        failure=dict(
            clock=time_fault.copy(), ticker=time_fault.copy(),
            reservation=dict(acceptedWithoutFirstTimer=False, remainingWithoutFirstTimer=0,
                             remainingWithoutReschedule=1, pendingWithoutReschedule=0,
                             acceptedDuringFailure=False, remainingAfterFailedOffer=1,
                             existingUnchanged=True, failedOfferVisible=False,
                             pendingAfterRestore=1, afterRecovery=0, pendingAfterRecovery=0),
        ),
    )


class CheckTest(unittest.TestCase):
    def test_complete_evidence_passes(self):
        checks = run760.check(evidence())
        self.assertTrue(checks["capacity.bounded"]["status"] == "PASS", checks)
        self.assertEqual(
            {k: v["status"] for k, v in checks.items() if v["status"] != "PASS"},
            {"timing.reap8.control": "NOT_APPLICABLE", "timing.reap64.control": "NOT_APPLICABLE"},
        )

    def test_each_defect_is_visible(self):
        def missing(d):
            del d["restart"]["normalExit"]["inNewJvm"]

        def content(d):
            file = d["restart"]["forcedExit"]["afterNewJvm"]["entries"]["owned/synthetic.txt"]
            file["sha256"] = "2" * 64

        for metric, corrupt in (
            ("harness.selfCheck", lambda d: d["selfCheck"].update(wrongCountRejected=False)),
            ("memory.product", lambda d: d["memory"]["product"]["points"][2].update(beforeGc=8)),
            ("timing.admitNormal", lambda d: d["timing"]["admitNormal"]["product"].update(samples=0)),
            ("timing.reap64", lambda d: d["timing"]["reap64"].update(p95=10_000_000, p99=10_000_000)),
            ("concurrency.bounded", lambda d: d["concurrency"].update(maxRetained=65)),
            ("concurrency.completion", lambda d: d["concurrency"].update(reaperEnded=False)),
            ("concurrency.completion", lambda d: d["concurrency"].update(errors=["reaper"])),
            ("concurrency.reap", lambda d: d["concurrency"]["reap"].update(samples=0)),
            ("restart.forcedExit.residue", content),
            ("restart.normalExit", missing),
            ("expiry.logical", lambda d: d["expiry"][1]["runs"][0].update(actual=21)),
            ("failure.reservation", lambda d: d["failure"]["reservation"].update(remainingAfterFailedOffer=2)),
        ):
            with self.subTest(metric=metric):
                doc = json.loads(json.dumps(evidence()))
                corrupt(doc)
                self.assertIn(run760.check(doc)[metric]["status"], {"FAIL", "NOT_RUN"})

    def test_empty_disk_checks_detect_counts_bytes_paths_and_content_independently(self):
        def manifest(name, size, digest):
            return dict(entries={name: dict(kind="file", bytes=size, sha256=digest)},
                        files=1, bytes=size)

        doc = evidence()
        doc["disk"] = dict(before=manifest("a", 2, "1" * 64), after=manifest("a", 2, "2" * 64))
        checks = run760.check(doc)
        self.assertEqual(checks["disk.count"]["status"], "PASS")
        self.assertEqual(checks["disk.bytes"]["status"], "PASS")
        self.assertEqual(checks["disk.paths"]["status"], "PASS")
        self.assertEqual(checks["disk.content"]["status"], "FAIL")
        doc["disk"]["after"] = manifest("b", 3, "1" * 64)
        checks = run760.check(doc)
        self.assertEqual(checks["disk.count"]["status"], "PASS")
        self.assertEqual(checks["disk.bytes"]["status"], "FAIL")
        self.assertEqual(checks["disk.paths"]["status"], "FAIL")

    def test_mixed_target_sha_is_rejected(self):
        expected = dict(runId="same", sha="a" * 40, tree="b" * 40, conditions="c" * 64,
                        build="d" * 64, os="windows", repeat=1)
        self.assertTrue(run760.matches_identity(dict(expected, status="COMPLETE"), expected))
        self.assertFalse(run760.matches_identity(dict(expected, status="COMPLETE", sha="f" * 40), expected))
        self.assertFalse(run760.matches_identity(dict(expected, status="FAIL"), expected))

    def test_preregistered_counts_and_reap_attribution_are_required(self):
        for metric, change in (
            ("timing.admitNormal", lambda d: d["timing"]["admitNormal"]["product"]
             .update(samples=1000, verified=1000)),
            ("timing.reap64", lambda d: d["timing"]["reap64"].update(samples=2001, verified=2001)),
            ("timing.release", lambda d: d["timing"]["release"]["control"].update(warmupSamples=499)),
            ("capacity.cycles", lambda d: d["capacity"]["cycles"].append(d["capacity"]["cycles"][0])),
            ("disk.scope", lambda d: d["disk"].update(javaTmpDir="elsewhere")),
            ("concurrency.expiryByPath", lambda d: d["concurrency"]
             .update(expiryByPath={"scheduled": 0, "foreground": 999})),
            ("concurrency.contentionWitness", lambda d: d["concurrency"]
             .update(contentionWitness={"blockedOnReaper": {"admit": False}})),
        ):
            with self.subTest(metric=metric):
                doc = evidence()
                change(doc)
                self.assertIn(run760.check(doc).get(metric, {}).get("status"), {"FAIL", "NOT_RUN"})

    def test_summary_needs_six_distinct_repetitions_from_one_run(self):
        configuration = dict(scenarios=run760.SETTINGS, vmOptions=run760.OPTIONS,
                             repeatCount=3, warmup=500)
        sha, tree, run_id = "a" * 40, "b" * 40, "c" * 32
        build = dict(sha=sha, tree=tree)
        run = dict(runId=run_id, sha=sha, tree=tree, configuration=configuration,
                   conditions=run760.object_digest(configuration), buildEvidence=build,
                   build=run760.object_digest(build))
        target = (run760.ROOT / "target").resolve()
        self.assertTrue(target.is_relative_to(run760.ROOT))
        target.mkdir(exist_ok=True)
        with TemporaryDirectory(prefix="perf767-test-", dir=target) as scratch:
            out = Path(scratch) / run_id
            out.mkdir()
            run760.write_new(out / "run.json", run)
            for os_index, system in enumerate(run760.SYSTEMS):
                for repeat in range(1, 4):
                    data = evidence()
                    jvm = "00000000-0000-0000-0000-" + f"{os_index * 3 + repeat:012d}"
                    data["environment"].update(
                        jvm=jvm, osName="Windows 11" if os_index == 0 else "Linux",
                        osVersion="10.0" if os_index == 0 else "microsoft-standard-WSL2",
                        osArch="amd64", javaFeature=25, maxHeap=512 * 1024 * 1024,
                        vmOptions=run760.OPTIONS, javaVersion="25", javaVendor="synthetic",
                        processors=8,
                    )
                    data["memory"]["order"] = "PRODUCT_FIRST" if repeat % 2 else "CONTROL_FIRST"
                    data["durationNs"] = 10
                    data["restart"]["sameJvm"]["oldJvm"] = jvm
                    data["restart"]["sameJvm"]["new"]["jvm"] = jvm
                    report = dict(
                        run760.identity(run, system, repeat),
                        status="COMPLETE", host={"filesystem": "synthetic"}, measurements=data,
                    )
                    run760.write_new(out / f"{system}-{repeat}.json", report)
            self.assertTrue(run760.summarize(out))
            unexpected = out / "windows-4.json"
            run760.write_new(unexpected, run760.load(out / "windows-1.json"))
            self.assertFalse(run760.summarize(out))
            unexpected.unlink()
            (out / "wsl2-3.json").unlink()
            self.assertFalse(run760.summarize(out))
            latest = run760.load(out / "checks.json")
            self.assertEqual(latest["results"]["wsl2-3"]["status"], "NOT_RUN")


if __name__ == "__main__":
    unittest.main()
