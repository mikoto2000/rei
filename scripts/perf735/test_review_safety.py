"""Review regressions. Use in-memory evidence and assemble commands without starting them."""

from contextlib import redirect_stderr, redirect_stdout
from hashlib import sha256
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

from managed_claim import build_environment, maven_command
from preflight import report_wave
from summarize_smoke import main as summary_main, summarize


MARKER = "dummy/private/path/not-to-publish"


def snapshot(state):
    payload = json.dumps(state, sort_keys=True, separators=(",", ":")).encode()
    return {"state": state, "fingerprint": sha256(payload).hexdigest()}


def fixed_run():
    events = [{"arm": "pair", "phase": "environment", "data": {
        "os": "Windows 11", "arch": "amd64", "java": "25", "jdbc": "3.54.1.0",
        "preset": "one-parentless-claim-per-arm", "local_root": MARKER,
    }}]
    history = [{"action": action} for action in ("independent", "approve", "reserve", "reserved")]
    initial = snapshot({"attempts": [{"state": "ACTIVE"}], "operations": [], "debits": 0,
                        "history": history, "witness": list("abcd")})
    final = snapshot({
        "attempts": [{"state": "COMPLETE"}], "debits": 1,
        "operations": [{"observed_tokens": 0, "validated_ref IS NOT NULL": 1}],
        "history": [*history, *({"action": action} for action in ("claim", "terminal", "adopt"))],
        "witness": list("abcdefg"),
    })
    raw = {
        "plan.json": {
            "base": "a" * 40, "overlaySha256": "b" * 64, "sequence": ["outer", "coarse"],
            "writerThreads": 1, "claimsPerArm": 1, "seedClaims": 0, "root": MARKER,
            "deadlineSeconds": 120, "scratchBytesLimitAtPoll": 33554432, "pollSeconds": 0.5,
        },
        "result.json": {"state": "checked", "jvmReturnCode": 0, "cutoff": None,
                        "peakObservedFileBytes": 17, "arms": {}},
        "capacity.jsonl": [{"elapsedSeconds": 0.5, "observedFileBytes": 12},
                           {"elapsedSeconds": 1.0, "observedFileBytes": 17}],
        "events.jsonl": events,
    }
    for arm in ("outer", "coarse"):
        coarse = arm == "coarse"
        spans = [["S.writer.wait", 0, 10, []],
                 ["S.writer.hold", 10, 90, [["grant.verify", 12, 30, []],
                                            ["grant.seal", 30, 50, []],
                                            ["S.commit", 60, 80, []]]]]
        call = {
            "id": arm, "submit_ns": 0, "begin_ns": 0, "end_ns": 100, "outer_checked": True,
            "outcome": "ok", "business_completed": 1, "issued": [{"id": MARKER, "at_ns": 100}],
            "trace": "complete" if coarse else None, "stop": None, "spans": spans if coarse else [],
        }
        wave = {"mode": "detailed" if coarse else "outer", "wall_ns": [0, 110],
                "lanes": {"writer": [{"id": arm, "route": "managed-claim", "operation": "claim"}]},
                "calls": [call]}
        raw[f"{arm}-wave.json"] = wave
        raw["result.json"]["arms"][arm] = report_wave(wave)
        for phase, data in (
            ("arm-start", {"root": MARKER}), ("pre-claim", initial),
            ("claim-return", {"elapsedNs": 100, "operation": MARKER, "timingMissing": 0, "timingDropped": 0}),
            ("post-claim", final),
        ):
            events.append({"arm": arm, "phase": phase, "data": data})
    events.append({"arm": "pair", "phase": "complete", "data": {
        "preClaimFingerprint": initial["fingerprint"], "postClaimFingerprint": final["fingerprint"],
    }})
    return raw


def read_fixture(raw):
    contents = {name: ("\n".join(map(json.dumps, value)) if name.endswith(".jsonl") else
                       json.dumps(value)).encode() for name, value in raw.items()}
    return patch.object(Path, "read_bytes", lambda path: contents[path.name])


class PublicSummaryTest(unittest.TestCase):
    def test_valid_fixture_projects_approved_metadata_only(self):
        with read_fixture(fixed_run()):
            summary = summarize(Path("unused"))
        self.assertEqual(summary["source_commit"], "a" * 40)
        self.assertEqual(summary["environment"],
                         {"os": "Windows 11", "arch": "amd64", "java": "25", "jdbc": "3.54.1.0"})
        self.assertEqual(summary["arms"]["coarse"]["spans_ns"]["S.writer.hold"], [10, 90])
        self.assertNotIn(MARKER, json.dumps(summary))

    def test_rejects_bad_metadata_without_printing_any_summary(self):
        for path, value in (
            (("plan.json", "base"), MARKER),
            (("plan.json", "base"), "a" * 39),
            (("plan.json", "overlaySha256"), "g" * 64),
            (("events.jsonl", 2, "data", "fingerprint"), MARKER),
            (("events.jsonl", -1, "data", "postClaimFingerprint"), "a" * 63),
            (("events.jsonl", 0, "data", "os"), MARKER),
            (("events.jsonl", 0, "data", "arch"), "arbitrary-machine"),
            (("events.jsonl", 0, "data", "java"), "25-" + MARKER),
            (("events.jsonl", 0, "data", "jdbc"), 3541),
            (("plan.json", "writerThreads"), True),
            (("plan.json", "deadlineSeconds"), 120.0),
            (("plan.json", "scratchBytesLimitAtPoll"), 1 << 40),
            (("plan.json", "pollSeconds"), "0.5"),
            (("result.json", "jvmReturnCode"), False),
            (("result.json", "peakObservedFileBytes"), 17.0),
            (("capacity.jsonl", 0, "observedFileBytes"), -1),
            (("capacity.jsonl", 0, "elapsedSeconds"), float("nan")),
            (("capacity.jsonl", -1, "elapsedSeconds"), 120.0),
            (("events.jsonl", 3, "data", "elapsedNs"), 121 * 10**9),
            (("events.jsonl", 3, "data", "timingMissing"), False),
        ):
            with self.subTest(path=path):
                raw = fixed_run()
                node = raw
                for key in path[:-1]:
                    node = node[key]
                node[path[-1]] = value
                out, err = io.StringIO(), io.StringIO()
                with read_fixture(raw), patch.object(sys, "argv", ["summary", "unused"]), \
                        redirect_stdout(out), redirect_stderr(err), self.assertRaises(SystemExit) as failure:
                    summary_main()
                self.assertEqual(failure.exception.code, 1)
                self.assertEqual(out.getvalue(), "")
                self.assertEqual(err.getvalue(), "invalid smoke evidence\n")


class IsolatedBuildTest(unittest.TestCase):
    def test_ignores_caller_options_and_pins_build_paths(self):
        output = Path("/scratch tree/target/perf735-claim/build-demo")
        javac = Path("/tools/java/bin/javac")
        maven = Path("/tools/maven/bin/mvn")
        cache = Path("/cache tree/maven")
        outside = "/outside/fixture-sentinel"
        ambient = {
            "Path": "/trusted/bin", "SYSTEMROOT": "/system", "LANG": "en_US.UTF-8",
            "HOME": outside, "USERPROFILE": outside, "TEMP": outside, "TMP": outside, "TMPDIR": outside,
            "APPDATA": outside, "LOCALAPPDATA": outside, "MAVEN_HOME": outside,
            "MAVEN_PROJECTBASEDIR": outside, "MAVEN_CONFIG": outside, "MAVEN_USER_HOME": outside,
            "MAVEN_SKIP_RC": "", "MAVEN_ARGS": f"-Drei.build.directory={outside}",
            "MAVEN_OPTS": f"-Djava.io.tmpdir={outside}", "JAVA_HOME": outside,
            "JAVA_TOOL_OPTIONS": f"-Djava.io.tmpdir={outside}",
            "JDK_JAVA_OPTIONS": f"-Duser.home={outside}", "_JAVA_OPTIONS": f"-Djava.io.tmpdir={outside}",
            "JDK_JAVAC_OPTIONS": f"-d {outside}", "REI_BUILD_DIRECTORY": outside,
        }
        with patch("managed_claim.subprocess.run", side_effect=AssertionError("no subprocess")), \
                patch("managed_claim.subprocess.check_output", side_effect=AssertionError("no subprocess")):
            env = build_environment(output, javac, ambient)
            args = maven_command(output, maven, cache)
        self.assertNotIn(outside, repr((env, args)))
        self.assertEqual(env["Path"], ambient["Path"])
        self.assertEqual(env["JAVA_HOME"], str(javac.parent.parent))
        self.assertEqual(env["MAVEN_SKIP_RC"], "1")
        for key in ("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA"):
            self.assertEqual(env[key], (output / "home").as_posix())
        for key in ("TEMP", "TMP", "TMPDIR"):
            self.assertEqual(env[key], (output / "tmp").as_posix())
        self.assertEqual(env["JAVA_TOOL_OPTIONS"], f'-Duser.home="{(output / "home").as_posix()}" '
                                                   f'-Djava.io.tmpdir="{(output / "tmp").as_posix()}"')
        self.assertEqual([a for a in args if isinstance(a, str) and a.startswith("-D")], [
            f"-Dmaven.repo.local={(output / 'maven-repository').as_posix()}",
            f"-Dmaven.repo.local.tail={cache.as_posix()}",
            f"-Drei.build.directory={(output / 'product/target').as_posix()}",
            f"-Dmdep.outputFile={(output / 'product/target/classpath.txt').as_posix()}",
            "-DskipTests", "-DincludeScope=runtime",
        ])
        for flag in ("-s", "-gs"):
            self.assertEqual(args[args.index(flag) + 1], (output / "settings.xml").as_posix())
        self.assertIn("-o", args)


if __name__ == "__main__":
    unittest.main()
