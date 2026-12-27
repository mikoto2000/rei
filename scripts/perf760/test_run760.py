"""Synthetic evidence tests. They launch neither Java nor WSL."""
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import run760


EXITED = dict(reason="EXITED", code=0, verified=True)


def scratch_directory():
    target = run760.ROOT / "target"
    target.mkdir(exist_ok=True)
    return TemporaryDirectory(prefix="perf767-test-", dir=target)


class LaunchInputsTest(unittest.TestCase):
    def test_explicit_classpath_preserves_dependency_order(self):
        stage = Path("measurement bundle")
        dependencies = {"0001.jar": {}, "0000.jar": {}}
        self.assertEqual(run760.windows_classpath(stage, dependencies).split(os.pathsep), [
            "measurement bundle/classes", "measurement bundle/lib/0001.jar", "measurement bundle/lib/0000.jar",
        ])

    def test_only_untracked_standard_reports_are_ignored(self):
        directory = run760.OUT.relative_to(run760.ROOT).as_posix() + "/" + "a" * 32
        reports = f"?? {directory}/run.json\n?? {directory}/windows-1.json"
        with patch.object(run760, "git", return_value=reports):
            self.assertFalse(run760.checkout_changed())
        for changes in (f" M {directory}/run.json", f"?? {directory}/config.json", "?? src/test/Unexpected.java"):
            with self.subTest(changes=changes), patch.object(run760, "git", return_value=reports + "\n" + changes):
                self.assertTrue(run760.checkout_changed())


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
                   build=run760.object_digest(build), trialIds={
                       f"{system}-{repeat}": f"{index * 3 + repeat:032x}"
                       for index, system in enumerate(run760.SYSTEMS) for repeat in range(1, 4)
                   })
        with scratch_directory() as scratch:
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
                    registered = run760.identity(run, system, repeat)
                    data["producer"] = run760.producer(registered)
                    processes = ({"job": EXITED} if system == "windows"
                                 else {"bridge": EXITED, "guest": EXITED})
                    report = dict(
                        registered, status="COMPLETE", host={"filesystem": "synthetic"},
                        measurements=data, processes=processes,
                    )
                    run760.write_new(out / f"{system}-{repeat}.json", report)
            self.assertTrue(run760.summarize(out))
            trial = out / "wsl2-1.json"
            document = run760.load(trial)
            trial.unlink()
            run760.write_new(trial, dict(document, processes={"bridge": EXITED}))
            self.assertFalse(run760.summarize(out))
            trial.unlink()
            old_measurement = dict(document["measurements"], producer={
                **document["measurements"]["producer"], "runId": "f" * 32,
            })
            run760.write_new(trial, dict(document, measurements=old_measurement))
            self.assertFalse(run760.summarize(out))
            trial.unlink()
            run760.write_new(trial, document)
            unexpected = out / "windows-4.json"
            run760.write_new(unexpected, run760.load(out / "windows-1.json"))
            self.assertFalse(run760.summarize(out))
            unexpected.unlink()
            (out / "wsl2-3.json").unlink()
            self.assertFalse(run760.summarize(out))
            latest = run760.load(out / "checks.json")
            self.assertEqual(latest["results"]["wsl2-3"]["status"], "NOT_RUN")

    def test_collection_only_accepts_new_result_with_matching_producer_after_exit(self):
        metadata = dict(runId="a" * 32, os="windows", repeat=1, trialId="b" * 32)
        expected = run760.producer(metadata)
        with scratch_directory() as scratch:
            raw = Path(scratch) / "raw.json"

            def collect(actor, outcome=EXITED):
                def launch():
                    run760.write_new(raw, {"producer": actor})
                    return {}, {"job": outcome}

                report = run760.collect_trial(metadata, raw, launch, "fixture.log")
                raw.unlink()
                return report

            self.assertEqual(collect(expected)["status"], "COMPLETE")
            for key, other in (("runId", "f" * 32), ("trialId", "f" * 32),
                               ("os", "wsl2"), ("repeat", 2), ("repeat", True)):
                with self.subTest(key=key, other=other):
                    self.assertEqual(collect(expected | {key: other})["reason"],
                                     "ResultIdentityMismatch")
            for outcome in (dict(EXITED, verified=False), dict(EXITED, code=1),
                            dict(EXITED, reason="TIMEOUT"), dict(EXITED, reason="INTERRUPTED")):
                with self.subTest(outcome=outcome):
                    report = collect(expected, outcome)
                    self.assertEqual(report["status"], "FAIL")
                    self.assertNotIn("measurements", report)
            run760.write_new(raw, {"producer": expected})
            with patch("run760.execute_windows") as launch:
                report = run760.collect_trial(metadata, raw, launch, "fixture.log")
                self.assertEqual(report["reason"], "PreexistingResult")
                launch.assert_not_called()

    def test_wsl_receipt_requires_current_producer_and_verified_guest_exit(self):
        expected = dict(runId="a" * 32, os="wsl2", repeat=2, trialId="b" * 32)
        with scratch_directory() as scratch:
            receipt = Path(scratch) / "exit.json"
            self.assertFalse(run760.guest_exit(receipt, expected, 0).verified)
            run760.write_new(receipt, {"producer": dict(expected, repeat=1), "exit": EXITED})
            self.assertFalse(run760.guest_exit(receipt, expected, 0).verified)
            receipt.unlink()
            run760.write_new(receipt, {"producer": expected, "exit": EXITED})
            guest = run760.guest_exit(receipt, expected, 0)
            self.assertTrue(guest.successful)
            self.assertFalse(run760.verified_exit("wsl2", {"bridge": EXITED}))
            self.assertTrue(run760.verified_exit("wsl2", {"bridge": EXITED, "guest": EXITED}))

    def test_wsl_bridge_protocol_rejects_early_success_without_current_guest_exit(self):
        expected = dict(runId="a" * 32, os="wsl2", repeat=1, trialId="b" * 32)
        read_guest = run760.guest_exit
        for case in ("complete", "interrupted", "stale-guest"):
            with self.subTest(case=case), scratch_directory() as scratch:
                work = Path(scratch)
                raw, log = work / "raw.json", work / "fixture.log"

                def bridge(args, cwd, env, handle, seconds, on_abort):
                    request = run760.load(Path(args[-1]))
                    self.assertEqual(request["producer"], expected)
                    run760.write_new(raw, {"producer": expected})
                    run760.write_new(Path(request["receipt"]), {
                        "producer": (dict(expected, trialId="c" * 32)
                                     if case == "stale-guest" else expected),
                        "exit": EXITED,
                    })
                    if case == "interrupted":
                        on_abort()
                        self.assertEqual(run760.load(Path(request["cancel"])), expected)
                        return run760.Exit("INTERRUPTED", 0, True)
                    return run760.Exit("EXITED", 0, True)

                def launch():
                    return run760.execute_wsl(work, work / "bundle.zip", raw, 1, [], log,
                                              "synthetic", expected)

                with (patch("run760.run_windows", side_effect=bridge),
                      patch("run760.shutil.which", return_value="synthetic-wsl.exe"),
                      patch("run760.wsl_path", side_effect=str),
                      patch("run760.guest_exit", side_effect=lambda path, actor, _: read_guest(path, actor, 0))):
                    report = run760.collect_trial(expected, raw, launch, log.name)
                self.assertEqual(report["status"], "COMPLETE" if case == "complete" else "FAIL", report)
                if case == "interrupted":
                    self.assertTrue(run760.trial_interrupted(report))
                if case == "stale-guest":
                    self.assertFalse(report["processes"]["guest"]["verified"])
                    self.assertEqual(run760.load(work / "wsl2-1-cancel.json"), expected)

    def test_standalone_platform_failure_exits_nonzero(self):
        for target in run760.SYSTEMS:
            with self.subTest(target=target), patch("sys.argv", ["run760.py", target]), \
                    patch("run760.run_measurements", return_value=(Path("unused"), False)) as measure, \
                    patch("builtins.print"):
                with self.assertRaises(SystemExit) as result:
                    run760.main()
                self.assertEqual(result.exception.code, "A requested repetition failed or could not be confirmed")
                self.assertEqual(measure.call_args.args[0], [target])


if __name__ == "__main__":
    unittest.main()
