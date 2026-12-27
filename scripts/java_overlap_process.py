"""Start multiple Windows workers using the existing atomic Windows Job binding."""
import _winapi
import time

from perf760.owned_process import WindowsJob, require_win32, terminate_job


class OwnedProcess:
    def __init__(self, args, cwd, environment, log):
        self.job = WindowsJob()
        self.job.__enter__()
        try:
            with log.open("xb") as stream:
                self.started_ns = time.time_ns()
                self.job.start(args, cwd, environment, stream)
        except BaseException:
            self.close()
            raise

    def finish(self):
        while _winapi.WaitForSingleObject(self.job.process, 250) == _winapi.WAIT_TIMEOUT:
            pass
        if not self.wait_for_exit(0.5):
            self.stop()
            raise ValueError("Worker left live descendants; its job was terminated")
        return self.job.collect("EXITED", True).code, time.time_ns()

    def wait_for_exit(self, seconds):
        return self.job.wait(time.monotonic() + seconds, lambda: False)

    def stop(self):
        require_win32(terminate_job(self.job.job, 1))
        if not self.wait_for_exit(3):
            raise ValueError("Owned job did not confirm process exit")

    def close(self):
        try:
            if self.job.process is not None and not self.job.exited():
                self.stop()
        finally:
            # The non-inheritable handle also guarantees teardown on controller cancellation.
            self.job.__exit__()
