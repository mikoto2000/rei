"""Approximate high water samples, outside the measured JVM. No access to other process data."""
import os
from pathlib import Path
import threading
import time


def stats(pid):
    if os.name != "nt":
        base = Path('/proc') / str(pid)
        rss = int((base / 'statm').read_text().split()[1]) * os.sysconf("SC_PAGE_SIZE")
        return rss, len(list((base / 'fd').iterdir()))
    import ctypes as ct
    from ctypes import wintypes as w
    kernel = ct.WinDLL('kernel32')
    kernel.OpenProcess.restype = w.HANDLE
    handle = w.HANDLE(kernel.OpenProcess(0x410, False, pid))
    if not handle:
        raise OSError("process exited")
    try:
        class Counters(ct.Structure):
            _fields_ = [('size', w.DWORD), ('faults', w.DWORD), ('peak', ct.c_size_t),
                        ('working', ct.c_size_t), ('rest', ct.c_size_t*6)]
        memory = Counters()
        memory.size = ct.sizeof(memory)
        count = w.DWORD()
        if not kernel.GetProcessHandleCount(handle, ct.byref(count)) or not ct.WinDLL("psapi").GetProcessMemoryInfo(
                handle, ct.byref(memory), memory.size):
            raise OSError("counters unavailable")
        return memory.working, count.value
    finally:
        kernel.CloseHandle(handle)


def monitor(root, proc, record, stop):
    start = time.monotonic_ns()
    while not stop.wait(.5) and proc.poll() is None:
        try:
            mem, handles = stats(proc.pid)
            side = [sum(p.stat().st_size for folder in (root/'site', root) for p in folder.glob('*'+suffix))
                    for suffix in ('-wal', '-shm', '-journal')]
            record.append([(time.monotonic_ns()-start)//1000000, mem, handles, *side])
        except (OSError, IndexError):
            continue
