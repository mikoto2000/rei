"""Small native process-tree fixtures. This suite does not start WSL or Java."""
from contextlib import ExitStack
from dataclasses import asdict
import os
from pathlib import Path
import shlex
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
import unittest

from owned_process import run_windows
from run760 import ROOT, collect_trial, guest_exit, producer, write_new

HERE = Path(__file__).resolve()


def command(role, work, target):
    return [sys.executable, "-B", str(HERE), "fixture", role, str(work), target]


def fixture(role, work, target):
    if role != "control":
        (work / (role + ".pid")).write_text(str(os.getpid()), encoding="ascii")
    if role in ("root", "child"):
        change_session = {"start_new_session": True} if role == "child" and os.name == "posix" else {}
        subprocess.Popen(command("child" if role == "root" else "grandchild", work, target),
                         **change_session)
    elif role == "grandchild":
        write_new(work / "raw.json", {"producer": identity(target), "status": "COMPLETE"})
        (work / "ready").touch(exist_ok=False)
    else:
        (work / "control-ready").touch(exist_ok=False)
    time.sleep(30)


def identity(target):
    return dict(runId="a" * 32, os=target, repeat=1, trialId="b" * 32)


def wait_for(path, seconds):
    deadline = time.monotonic() + seconds
    while not path.is_file() and time.monotonic() < deadline:
        time.sleep(0.02)
    return path.is_file()


def pids(work):
    return [int((work / (role + ".pid")).read_text(encoding="ascii"))
            for role in ("root", "child", "grandchild")]


class ProcessOwnershipTest(unittest.TestCase):
    def independent_control(self, work, target, stack):
        control = subprocess.Popen(command("control", work, target))

        def finish():
            if control.poll() is None:
                control.terminate()
            control.wait(timeout=5)

        stack.callback(finish)
        self.assertTrue(wait_for(work / "control-ready", 4))
        return control

    @unittest.skipUnless(sys.platform == "win32", "Windows Job test")
    def test_windows_terminates_only_the_owned_tree_on_timeout_and_interrupt(self):
        import _winapi

        target = ROOT / "target"
        target.mkdir(exist_ok=True)
        for reason in ("TIMEOUT", "INTERRUPTED"):
            with self.subTest(reason=reason), TemporaryDirectory(dir=target) as scratch, ExitStack() as stack:
                work = Path(scratch)
                control = self.independent_control(work, "windows", stack)
                handles = []

                def interrupt_if_ready():
                    if not handles and (work / "ready").is_file():
                        for pid in pids(work):
                            handle = _winapi.OpenProcess(_winapi.SYNCHRONIZE, False, pid)
                            stack.callback(_winapi.CloseHandle, handle)
                            handles.append(handle)
                    return bool(handles) and reason == "INTERRUPTED"

                def launch():
                    with (work / "test.log").open("xb") as log:
                        outcome = run_windows(command("root", work, "windows"), work,
                                              os.environ.copy(), log, 4, interrupt_if_ready)
                    return {}, {"job": asdict(outcome)}

                raw = work / "raw.json"
                report = collect_trial(identity("windows"), raw, launch, "test.log")
                self.assertEqual(report["status"], "FAIL", report)
                self.assertNotIn("measurements", report)
                self.assertTrue(raw.is_file(), "fixture wrote success before abort")
                self.assertEqual(report["processes"]["job"]["reason"], reason, report)
                self.assertTrue(report["processes"]["job"]["verified"], report)
                self.assertEqual(len(handles), 3)
                for handle in handles:
                    self.assertEqual(_winapi.WaitForSingleObject(handle, 0), _winapi.WAIT_OBJECT_0)
                self.assertIsNone(control.poll())

    @unittest.skipUnless(sys.platform == "linux" and hasattr(os, "pidfd_open"),
                         "Linux subreaper test")
    def test_linux_guest_terminates_only_the_owned_tree_on_timeout_and_cancel(self):
        import select

        for reason in ("TIMEOUT", "INTERRUPTED"):
            with self.subTest(reason=reason), TemporaryDirectory() as scratch, ExitStack() as stack:
                work = Path(scratch)
                control = self.independent_control(work, "wsl2", stack)
                script, request, receipt, cancel = (work / name for name in
                                                     ("run.sh", "request.json", "exit.json", "cancel"))
                script.write_text("exec " + shlex.join(command("root", work, "wsl2")), encoding="utf-8")
                expected = producer(identity("wsl2"))
                write_new(request, dict(producer=expected, cancel=str(cancel), receipt=str(receipt),
                                        script=str(script), seconds=5))

                def launch():
                    args = [sys.executable, "-B", str(HERE.with_name("owned_process.py")),
                            "guest", str(request)]
                    with subprocess.Popen(args) as guest:
                        try:
                            self.assertTrue(wait_for(work / "ready", 4))
                            poll = select.poll()
                            for pid in pids(work):
                                handle = os.pidfd_open(pid)
                                stack.callback(os.close, handle)
                                poll.register(handle, select.POLLIN)
                            if reason == "INTERRUPTED":
                                write_new(cancel, expected)
                            self.assertEqual(guest.wait(timeout=12), 1)
                            self.assertEqual(len(poll.poll(0)), 3)
                        finally:
                            if guest.poll() is None:
                                guest.terminate()  # The supervisor handles SIGTERM by reaping its tree.
                                guest.wait(timeout=12)
                    return {}, {"bridge": dict(reason="EXITED", code=1, verified=True),
                                "guest": asdict(guest_exit(receipt, expected, 0))}

                report = collect_trial(identity("wsl2"), work / "raw.json", launch, "test.log")
                self.assertEqual(report["status"], "FAIL", report)
                self.assertNotIn("measurements", report)
                self.assertEqual(report["processes"]["guest"]["reason"], reason, report)
                self.assertTrue(report["processes"]["guest"]["verified"], report)
                self.assertIsNone(control.poll())


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "fixture":
        fixture(sys.argv[2], Path(sys.argv[3]), sys.argv[4])
    else:
        unittest.main()
