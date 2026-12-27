"""Ownership and exit evidence for the processes started by the retention harness."""
import argparse
from contextlib import ExitStack
from dataclasses import asdict, dataclass
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time

POLL_SECONDS = 0.05


@dataclass(frozen=True)
class Exit:
    reason: str
    code: int | None
    verified: bool

    @property
    def successful(self):
        return self.reason == "EXITED" and type(self.code) is int and self.code == 0 and self.verified


def read_exit(value):
    if (type(value["verified"]) is not bool or
            (value["code"] is not None and type(value["code"]) is not int)):
        raise ValueError("Invalid process exit evidence")
    if value["reason"] not in ("EXITED", "TIMEOUT", "INTERRUPTED", "SUPERVISOR_ERROR"):
        raise ValueError("Invalid process exit reason")
    return Exit(value["reason"], value["code"], value["verified"])


if sys.platform == "win32":
    import ctypes as c
    from ctypes import wintypes as w
    import _winapi
    import msvcrt

    class BasicLimits(c.Structure):
        _fields_ = [
            ("PerProcessUserTimeLimit", c.c_int64), ("PerJobUserTimeLimit", c.c_int64),
            ("LimitFlags", w.DWORD), ("MinimumWorkingSetSize", c.c_size_t),
            ("MaximumWorkingSetSize", c.c_size_t), ("ActiveProcessLimit", w.DWORD),
            ("Affinity", c.c_size_t), ("PriorityClass", w.DWORD), ("SchedulingClass", w.DWORD),
        ]

    class ExtendedLimits(c.Structure):
        _fields_ = [
            ("BasicLimitInformation", BasicLimits), ("IoInfo", c.c_uint64 * 6),
            ("ProcessMemoryLimit", c.c_size_t), ("JobMemoryLimit", c.c_size_t),
            ("PeakProcessMemoryUsed", c.c_size_t), ("PeakJobMemoryUsed", c.c_size_t),
        ]

    class Accounting(c.Structure):
        _fields_ = [
            ("Times", c.c_int64 * 4), ("TotalPageFaultCount", w.DWORD),
            ("TotalProcesses", w.DWORD), ("ActiveProcesses", w.DWORD),
            ("TotalTerminatedProcesses", w.DWORD),
        ]

    class Startup(c.Structure):
        _fields_ = [
            ("cb", w.DWORD), ("lpReserved", w.LPWSTR), ("lpDesktop", w.LPWSTR),
            ("lpTitle", w.LPWSTR), ("PositionAndSize", w.DWORD * 7), ("dwFlags", w.DWORD),
            ("wShowWindow", w.WORD), ("cbReserved2", w.WORD), ("lpReserved2", w.LPVOID),
            ("hStdInput", w.HANDLE), ("hStdOutput", w.HANDLE), ("hStdError", w.HANDLE),
        ]

    class ExtendedStartup(c.Structure):
        _fields_ = [("StartupInfo", Startup), ("lpAttributeList", w.LPVOID)]

    class ProcessInfo(c.Structure):
        _fields_ = [("hProcess", w.HANDLE), ("hThread", w.HANDLE),
                    ("dwProcessId", w.DWORD), ("dwThreadId", w.DWORD)]

    kernel = c.WinDLL("kernel32", use_last_error=True)

    def api(name, result, *arguments):
        function = getattr(kernel, name)
        function.restype = result
        function.argtypes = list(arguments)
        return function

    create_job = api("CreateJobObjectW", w.HANDLE, w.LPVOID, w.LPCWSTR)
    set_job = api("SetInformationJobObject", w.BOOL, w.HANDLE, c.c_int, w.LPVOID, w.DWORD)
    query_job = api("QueryInformationJobObject", w.BOOL, w.HANDLE, c.c_int, w.LPVOID,
                    w.DWORD, c.POINTER(w.DWORD))
    terminate_job = api("TerminateJobObject", w.BOOL, w.HANDLE, w.UINT)
    init_attrs = api("InitializeProcThreadAttributeList", w.BOOL, w.LPVOID, w.DWORD,
                     w.DWORD, c.POINTER(c.c_size_t))
    update_attr = api("UpdateProcThreadAttribute", w.BOOL, w.LPVOID, w.DWORD, c.c_size_t,
                      w.LPVOID, c.c_size_t, w.LPVOID, w.LPVOID)
    delete_attrs = api("DeleteProcThreadAttributeList", None, w.LPVOID)
    create_process = api("CreateProcessW", w.BOOL, w.LPCWSTR, w.LPWSTR, w.LPVOID, w.LPVOID,
                         w.BOOL, w.DWORD, w.LPVOID, w.LPCWSTR, c.POINTER(ExtendedStartup),
                         c.POINTER(ProcessInfo))

    JOB_OBJECT_BASIC_ACCOUNTING_INFORMATION = 1
    JOB_OBJECT_EXTENDED_LIMIT_INFORMATION = 9
    JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x2000
    PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x00020002
    PROC_THREAD_ATTRIBUTE_JOB_LIST = 0x0002000D
    EXTENDED_STARTUPINFO_PRESENT = 0x00080000
    CREATE_UNICODE_ENVIRONMENT = 0x00000400
    CREATE_NO_WINDOW = 0x08000000
    STARTF_USESTDHANDLES = 0x00000100


def require_win32(result):
    if not result:
        raise c.WinError(c.get_last_error())
    return result


class WindowsJob:
    """One unnamed, non-inheritable, non-breakaway job. No PID-based termination."""

    def __init__(self):
        self.job = None
        self.process = None

    def __enter__(self):
        self.job = require_win32(create_job(None, None))
        try:
            limits = ExtendedLimits()
            limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
            require_win32(set_job(self.job, JOB_OBJECT_EXTENDED_LIMIT_INFORMATION,
                                  c.byref(limits), c.sizeof(limits)))
        except BaseException:
            _winapi.CloseHandle(self.job)
            raise
        return self

    def __exit__(self, *_):
        try:
            _winapi.CloseHandle(self.job)
        finally:
            if self.process is not None:
                _winapi.CloseHandle(self.process)

    def start(self, args, cwd, env, log):
        with ExitStack() as resources:
            current = _winapi.GetCurrentProcess()
            stdin = resources.enter_context(open(os.devnull, "rb"))
            handles = []
            for stream in (stdin, log):
                handle = _winapi.DuplicateHandle(current, msvcrt.get_osfhandle(stream.fileno()),
                                                 current, 0, True, _winapi.DUPLICATE_SAME_ACCESS)
                resources.callback(_winapi.CloseHandle, handle)
                handles.append(handle)
            inherited = (w.HANDLE * 2)(*handles)
            job_list = (w.HANDLE * 1)(self.job)
            space = c.c_size_t()
            init_attrs(None, 2, 0, c.byref(space))
            attrs = c.create_string_buffer(space.value)
            require_win32(init_attrs(attrs, 2, 0, c.byref(space)))
            resources.callback(delete_attrs, attrs)
            for key, values in ((PROC_THREAD_ATTRIBUTE_HANDLE_LIST, inherited),
                                (PROC_THREAD_ATTRIBUTE_JOB_LIST, job_list)):
                require_win32(update_attr(attrs, 0, key, values, c.sizeof(values), None, None))
            startup = ExtendedStartup()
            startup.StartupInfo.cb = c.sizeof(startup)
            startup.StartupInfo.dwFlags = STARTF_USESTDHANDLES
            startup.StartupInfo.hStdInput = handles[0]
            startup.StartupInfo.hStdOutput = startup.StartupInfo.hStdError = handles[1]
            startup.lpAttributeList = c.cast(attrs, w.LPVOID)
            command = c.create_unicode_buffer(subprocess.list2cmdline(list(map(str, args))))
            environment = c.create_unicode_buffer(
                "\0".join(f"{key}={env[key]}" for key in sorted(env, key=str.upper)) + "\0")
            info = ProcessInfo()
            # Creation-time association closes the start-before-assign window.
            require_win32(create_process(str(args[0]), command, None, None, True,
                                         EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT
                                         | CREATE_NO_WINDOW,
                                         environment, str(cwd), c.byref(startup), c.byref(info)))
            self.process = info.hProcess
            _winapi.CloseHandle(info.hThread)

    def exited(self):
        accounting = Accounting()
        require_win32(query_job(self.job, JOB_OBJECT_BASIC_ACCOUNTING_INFORMATION,
                                c.byref(accounting), c.sizeof(accounting), None))
        return (accounting.ActiveProcesses == 0 and self.process is not None
                and _winapi.WaitForSingleObject(self.process, 0) == _winapi.WAIT_OBJECT_0)

    def wait(self, deadline, interrupted):
        while time.monotonic() < deadline:
            if interrupted():
                raise KeyboardInterrupt
            if self.exited():
                return True
            time.sleep(POLL_SECONDS)
        return False

    def collect(self, reason, verified):
        code = _winapi.GetExitCodeProcess(self.process) if verified else None
        return Exit(reason, code, verified)


def run_windows(args, cwd, env, log, seconds, interrupted=lambda: False, on_abort=None):
    deadline = time.monotonic() + seconds
    with WindowsJob() as job:
        try:
            job.start(args, cwd, env, log)
            if job.wait(deadline, interrupted):
                return job.collect("EXITED", True)
            reason = "TIMEOUT"
        except KeyboardInterrupt:
            reason = "INTERRUPTED"
        except OSError:
            reason = "SUPERVISOR_ERROR"
        # In WSL the callable requests cancellation from the guest supervisor before
        # the Windows bridge is terminated. It does not signal a guest PID.
        if on_abort is not None:
            try:
                on_abort()
            except (OSError, KeyboardInterrupt):
                pass  # Guest exit will be checked separately by the caller.
        try:
            if job.exited():
                return job.collect(reason, True)
            require_win32(terminate_job(job.job, 1))
            return job.collect(reason, job.wait(time.monotonic() + 10, lambda: False))
        except (OSError, KeyboardInterrupt):
            # Closing the last job handle still requests teardown. No proof of exit.
            return Exit(reason, None, False)


def linux_children():
    # The supervisor is single-threaded. These are its immediate, unreaped children.
    path = Path(f"/proc/self/task/{os.getpid()}/children")
    return [int(pid) for pid in path.read_text(encoding="ascii").split()]


def run_linux(args, cwd, env, seconds, interrupted):
    import ctypes

    # Run in a dedicated supervisor, never in a process that owns unrelated children.
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0):  # PR_SET_CHILD_SUBREAPER
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error))
    deadline = time.monotonic() + seconds
    if interrupted():
        return Exit("INTERRUPTED", None, True)
    process = subprocess.Popen(args, cwd=cwd, env=env, stdin=subprocess.DEVNULL)
    reason = None
    while True:
        try:
            if reason is None:
                if interrupted():
                    reason = "INTERRUPTED"
                elif time.monotonic() >= deadline:
                    reason = "TIMEOUT"
                if reason is not None:
                    deadline = time.monotonic() + 10
            if reason is not None:
                # An orphaned descendant is reparented to this supervisor, even if
                # it started another session. Repeatedly reap and discover adoptees.
                try:
                    children = linux_children()
                except OSError:
                    # The unreaped root is still ours. ECHILD remains the only
                    # success proof if the system cannot enumerate adoptees.
                    children = [process.pid] if process.returncode is None else []
                for pid in children:
                    try:
                        os.kill(pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
            pid, status = os.waitpid(-1, os.WNOHANG)
            if pid == process.pid:
                process.returncode = os.waitstatus_to_exitcode(status)
            if pid == 0:
                time.sleep(POLL_SECONDS)
            if reason is not None and time.monotonic() >= deadline:
                return Exit(reason, process.returncode, False)
        except ChildProcessError:
            # ECHILD, not a single empty /proc read, confirms the whole tree is gone.
            return Exit(reason or "EXITED", process.returncode, True)
        except KeyboardInterrupt:
            if reason is None:
                deadline = time.monotonic() + 10
            reason = "INTERRUPTED"


def guest_main(args):
    parser = argparse.ArgumentParser(description="Supervise one WSL2 retention trial")
    parser.add_argument("request", type=Path)
    config = json.loads(parser.parse_args(args).request.read_text(encoding="utf-8"))
    cancellation = Path(config["cancel"])
    receipt = Path(config["receipt"])
    interrupted = False

    def cancel(*_):
        nonlocal interrupted
        interrupted = True

    for kind in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        signal.signal(kind, cancel)
    local = Path(tempfile.mkdtemp(prefix="rei767.", dir="/tmp"))
    try:
        outcome = run_linux(["/bin/bash", config["script"]], cwd=local,
                            env=os.environ.copy(), seconds=config["seconds"],
                            interrupted=lambda: interrupted or cancellation.exists())
    except OSError:
        outcome = Exit("SUPERVISOR_ERROR", None, False)
    if outcome.verified:
        try:
            shutil.rmtree(local)
        except OSError:
            outcome = Exit("SUPERVISOR_ERROR", outcome.code, True)
    with receipt.open("x", encoding="utf-8") as handle:
        json.dump({"producer": config["producer"], "exit": asdict(outcome)}, handle)
    return 0 if outcome.successful else 1


if __name__ == "__main__":
    if sys.argv[1] == "command":
        # Let subprocess invoke the existing .cmd build entry point inside the job.
        sys.exit(subprocess.call(sys.argv[2:]))
    if sys.argv[1] == "guest":
        sys.exit(guest_main(sys.argv[2:]))
    raise SystemExit("Unknown process supervisor mode")
