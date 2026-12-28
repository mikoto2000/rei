"""Exercise the packaged startup scripts against isolated, synthetic configuration.

Build both JARs before running python scripts/test_startup_diagnostics.py.
"""

from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import time
import unittest


REPO = Path(__file__).resolve().parents[1]
WINDOWS = os.name == "nt"
KEY_SETTING = "rei.llm.features.chat.endpoints.fixture-key.api-key"
DISABLED = (
    "EMBEDDING", "RERANK", "GOOGLE_TASK", "GOOGLE_CALENDAR", "PAPER", "TOPIC_GENERATOR",
    "INTEREST", "BLUESKY", "MEMORY_AUTO_SLEEP", "MCP", "CHATGPT_PLAN", "FEED",
    "GOOGLE_TOKEN_REFRESH", "SKILLS",
)
GOOD_CONFIG = """\
rei:
  llm:
    features:
      chat:
        active: local
        endpoints:
          local:
            authentication: none
            model: fixture-local
            base-url: http://127.0.0.1:1/v1
"""


class Fixture:
    def __init__(self, root):
        self.root = root
        self.home = root / "home"
        self.data = root / "data"
        self.temp = root / "temp"
        for path in (self.home, self.data, self.temp):
            path.mkdir(parents=True)
        allowed = {"PATH", "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "JAVA_HOME",
                   "PROCESSOR_ARCHITECTURE", "SYSTEMDRIVE"}
        self.env = {k: v for k, v in os.environ.items() if k.upper() in allowed}
        self.client_key = secrets.token_hex(24)
        self.env.update({
            "HOME": str(self.home), "USERPROFILE": str(self.home),
            "LOCALAPPDATA": str(self.home), "APPDATA": str(self.home),
            "XDG_CONFIG_HOME": str(self.home), "XDG_DATA_HOME": str(self.home),
            "TMP": str(self.temp), "TEMP": str(self.temp), "TMPDIR": str(self.temp),
            "JAVA_TOOL_OPTIONS": (
                f'"-Duser.home={self.home}" "-Djava.io.tmpdir={self.temp}"'
                " -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
            ),
            "REI_DATA_DIR": str(self.data),
            "SERVER_ADDRESS": "127.0.0.1",
            "SERVER_PORT": "0",
            "REI_API_KEY": self.client_key,
            "REI_OPENAI_BASE_URL": "http://127.0.0.1:1",
        })
        self.env.update({f"REI_{feature}_ENABLED": "false" for feature in DISABLED})

    def config(self, content):
        (self.data / "application.yaml").write_text(content, encoding="utf-8")

    def run(self, legacy, *args, input_text="", timeout=110, env=None):
        script = REPO / (("start" if legacy else "rei") + (".bat" if WINDOWS else ".sh"))
        if WINDOWS:
            # /s removes the outer quotes and preserves the quoted script path.
            words = " ".join(f'"{arg}"' for arg in (str(script), *args))
            command = f'"{self.env["COMSPEC"]}" /d /s /c "{words}"'
        else:
            command = ["sh", str(script), *args]
        return subprocess.run(
            command, input=input_text.encode("utf-8"), capture_output=True, timeout=timeout,
            cwd=self.root, env=self.env if env is None else env,
        )

    def stop(self):
        if (self.data / ".storage" / "backend-endpoint.json").exists():
            return self.run(False, "server", "stop", "--yes", timeout=35)
        return None

    def diagnostics(self, result):
        output = (result.stdout + result.stderr).decode("utf-8", errors="replace")
        paths = list((self.data / "logs").glob("*.log"))
        paths.extend(self.temp.glob("rei-startup-log-*/*.log"))
        files = [path.read_bytes().decode("utf-8", "replace") for path in paths]
        return output, "\n".join(files)


class StartupDiagnosticsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="startup-e2e-", dir=REPO / "target")
        self.addCleanup(self.cleanup, temp)
        self.work = Path(temp.name)

    @staticmethod
    def cleanup(temp):
        # A stopped Backend releases its lease before the Windows JVM unloads SQLite.
        path = Path(temp.name).resolve()
        if path.parent != (REPO / "target").resolve():
            raise RuntimeError("Unexpected synthetic fixture directory")
        deadline = time.monotonic() + 20
        while True:
            try:
                shutil.rmtree(path)
                break
            except PermissionError:
                if time.monotonic() >= deadline:
                    raise
                time.sleep(0.2)
        temp.cleanup()

    def assert_failure(self, fixture, result, *expected, log_root=None, secret=None):
        output, logs = fixture.diagnostics(result)
        # A failed assertion must never dump a credential or unparsed input.
        self.assertNotEqual(result.returncode, 0, "startup returned success")
        self.assertEqual(output.count("Rei failed while"), 1, "expected one diagnostic")
        for text in expected:
            self.assertTrue(text in output, f"missing diagnostic fragment {text!r}")
        match = re.search(r"Startup diagnostic log: ([^\r\n]+)", output)
        self.assertIsNotNone(match, "missing startup diagnostic log location")
        path = Path(match[1])
        self.assertTrue(path.is_relative_to(log_root or fixture.data / "logs"))
        self.assertTrue(path.is_file(), "reported startup diagnostic log does not exist")
        if log_root == fixture.temp and not WINDOWS:
            for entry, mode in ((path.parent, 0o700), (path, 0o600)):
                info = entry.stat()
                self.assertEqual(info.st_uid, os.geteuid())
                self.assertEqual(info.st_mode & 0o777, mode)
        self.assertTrue("Rei failed while" in path.read_text(encoding="utf-8"))
        for value in filter(None, (secret, fixture.client_key)):
            self.assertFalse(value in output, "credential or parser input appeared on the console")
            self.assertFalse(value in logs, "credential or parser input appeared in a log")

    def test_required_key_matrix(self):
        variants = {
            "missing": ("", None),
            "empty": ('            api-key: ""\n', None),
            "spaces": ('            api-key: "  "\n', None),
            "env-unset": ("            api-key: ${REI_FIXTURE_MODEL_KEY:}\n", None),
            "env-empty": ("            api-key: ${REI_FIXTURE_MODEL_KEY:}\n", ""),
            "env-spaces": ("            api-key: ${REI_FIXTURE_MODEL_KEY:}\n", "  "),
            "env-no-default": ("            api-key: ${REI_FIXTURE_MODEL_KEY}\n", None),
            "env-padded-no-default": ('            api-key: "  ${REI_FIXTURE_MODEL_KEY}  "\n', None),
        }

        def exercise(legacy, active, name):
            fixture = Fixture(self.work / f"{legacy}-{active}-{name}")
            line, value = variants[name]
            if value is not None:
                fixture.env["REI_FIXTURE_MODEL_KEY"] = value
            fixture.config(
                GOOD_CONFIG.replace("active: local", f"active: {active}")
                + "          fixture-key:\n"
                + "            authentication: api-key\n"
                + "            model: fixture-keyed\n"
                + "            base-url: http://127.0.0.1:1/v1\n"
                + line
            )
            self.assert_failure(
                fixture, fixture.run(legacy), KEY_SETTING, "environment variable",
                secret="REI_FIXTURE_MODEL_KEY",
            )

        cases = [(legacy, active, name) for legacy in (True, False)
                 for active in ("local", "fixture-key") for name in variants]
        with ThreadPoolExecutor(max_workers=3) as executor:
            results = [executor.submit(exercise, *case) for case in cases]
            for case, result in zip(cases, results):
                with self.subTest(legacy=case[0], active=case[1], variant=case[2]):
                    result.result()

    def test_default_openai_chat_key(self):
        for legacy in (True, False):
            fixture = Fixture(self.work / f"default-{legacy}")
            fixture.config(
                "rei:\n  llm:\n    features:\n      chat:\n"
                "        provider: openai-api\n        base-url: https://api.openai.com/v1\n"
            )
            self.assert_failure(fixture, fixture.run(legacy), "rei.llm.features.chat.api-key", "environment variable")

    def test_configuration_failures_keep_input_private(self):
        for legacy in (True, False):
            for case in ("yaml", "binding", "url"):
                with self.subTest(legacy=legacy, case=case):
                    fixture = Fixture(self.work / f"{legacy}-{case}")
                    token = secrets.token_hex(24)
                    if case == "yaml":
                        config = f"invalid: [\n  {token}: unmatched\n"
                    elif case == "binding":
                        config = GOOD_CONFIG + f"            endpoint-generation: {token}\n"
                    else:
                        config = GOOD_CONFIG.replace("http://127.0.0.1", f"http://{token}@127.0.0.1")
                    fixture.config(config)
                    self.assert_failure(fixture, fixture.run(legacy), secret=token)

    def test_unavailable_diagnostic_log(self):
        for legacy in (True, False):
            fixture = Fixture(self.work / f"unwritable-{legacy}")
            (fixture.data / "logs").write_text("", encoding="utf-8")
            fixture.config("invalid: [\n")
            self.assert_failure(fixture, fixture.run(legacy), log_root=fixture.temp)

    def test_storage_ownership_failure_uses_temporary_log(self):
        fixture = Fixture(self.work / "unsafe-instance-lock")
        (fixture.data / ".storage" / "instance.lock").mkdir(parents=True)
        (fixture.data / "logs").write_text("", encoding="utf-8")
        self.assert_failure(
            fixture, fixture.run(False), "checking Backend discovery and storage ownership",
            log_root=fixture.temp,
        )

    def test_storage_contention(self):
        fixture = Fixture(self.work / "storage")
        fixture.config(GOOD_CONFIG)
        lock = fixture.data / ".storage" / "instance.lock"
        lock.parent.mkdir()
        lock.write_bytes(b"\x00")
        with lock.open("r+b") as handle:
            if WINDOWS:
                import msvcrt
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.lockf(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.assert_failure(fixture, fixture.run(True), "Storage is owned by another application")

    def test_storage_schema_and_web_initialization(self):
        for legacy in (True, False):
            fixture = Fixture(self.work / f"schema-{legacy}")
            fixture.config(GOOD_CONFIG)
            with sqlite3.connect(fixture.data / "storage.db") as database:
                database.execute("PRAGMA user_version = 2147483647")
            database.close()
            self.assert_failure(fixture, fixture.run(legacy), "Storage initialization failed")

        fixture = Fixture(self.work / "web")
        fixture.config(GOOD_CONFIG)
        with socket.socket() as occupied:
            if WINDOWS:
                occupied.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            occupied.bind(("127.0.0.1", 0))
            occupied.listen()
            env = {**fixture.env, "SERVER_PORT": str(occupied.getsockname()[1])}
            self.assert_failure(
                fixture, fixture.run(True, "--mode=server", env=env),
                "web server port is already in use", "server.port",
            )
        foreground = fixture.run(True, "--mode=server", "--rei.console-exit.enabled=true")
        self.assertEqual(foreground.returncode, 0)
        self.assertTrue(b"Backend started." in foreground.stdout)
        self.assertFalse(b"Rei failed while" in foreground.stderr)

    def test_terminal_and_initial_project(self):
        for legacy in (True, False):
            with self.subTest(legacy=legacy):
                fixture = Fixture(self.work / f"terminal-{legacy}")
                fixture.config(GOOD_CONFIG)
                try:
                    target = fixture.root / "missing"
                    project = fixture.run(legacy, "--project", str(target))
                    if legacy:
                        self.assertEqual(project.returncode, 2)
                        self.assertTrue(b"existing, accessible directory" in project.stderr)
                    else:
                        self.assert_failure(fixture, project, "opening the initial project", "--project")
                    env = dict(fixture.env)
                    env["JAVA_TOOL_OPTIONS"] += " -Dorg.jline.terminal.dumb=false -Dorg.jline.terminal.provider=fixture-absent"
                    self.assert_failure(
                        fixture, fixture.run(legacy, env=env), "initializing the interactive terminal",
                    )
                finally:
                    fixture.stop()

    def test_missing_and_early_exit_backend(self):
        fixture = Fixture(self.work / "jar")
        missing = fixture.root / "missing.jar"
        self.assert_failure(fixture, fixture.run(False, "--backend-jar", str(missing)), "Backend JAR")
        broken = fixture.root / "broken.jar"
        broken.write_bytes(b"")
        self.assert_failure(fixture, fixture.run(False, "--backend-jar", str(broken)), "Backend exited")

    def test_help_and_normal_exit(self):
        fixture = Fixture(self.work / "normal")
        fixture.config("invalid: [")
        no_key = {k: v for k, v in fixture.env.items() if k != "REI_API_KEY"}
        for legacy, args in ((True, ("--help",)), (False, ("--help",)),
                             (False, ("--mode=legacy-shell", "--", "--help"))):
            with self.subTest(legacy=legacy, args=args):
                help_result = fixture.run(legacy, *args, env=no_key)
                self.assertEqual(help_result.returncode, 0)
                self.assertFalse(b"Rei failed while" in help_result.stderr)
        missing_key = fixture.run(False, env=no_key)
        self.assertEqual(missing_key.returncode, 2)
        self.assertTrue(b"REI_API_KEY" in missing_key.stderr)

        fixture.config(GOOD_CONFIG)
        try:
            shell = fixture.run(True, input_text="/exit\n", env=no_key)
            self.assertEqual(shell.returncode, 0)
            self.assertTrue(b"AI Shell" in shell.stdout, "legacy shell did not start")
            self.assertFalse(b"Rei failed while" in shell.stderr)
            # Concurrent launchers must use an authenticated, matching Backend identity.
            with ThreadPoolExecutor(max_workers=2) as executor:
                launches = [executor.submit(fixture.run, False, "--no-history", input_text="/exit\n")
                            for _ in range(2)]
                for launch in launches:
                    result = launch.result()
                    self.assertEqual(result.returncode, 0)
                    self.assertTrue(b"Connected." in result.stdout, "lightweight shell did not start")
                    self.assertFalse(b"Rei failed while" in result.stderr)
            ready = fixture.run(False, "server", "status")
            self.assertEqual(ready.returncode, 0)
            self.assertIn(b"READY", ready.stdout)
            wrong_key = secrets.token_hex(24)
            self.assert_failure(
                fixture, fixture.run(False, "--mode=client", env={**fixture.env, "REI_API_KEY": wrong_key}),
                "Backend rejected authentication", secret=wrong_key,
            )
        finally:
            stopped = fixture.stop()
            if stopped is not None:
                self.assertEqual(stopped.returncode, 0, "fixture Backend did not release storage")

    def test_backend_readiness_timeout(self):
        fixture = Fixture(self.work / "timeout")
        source = fixture.root / "SlowBackend.java"
        source.write_text(
            "public class SlowBackend { public static void main(String[] args) throws Exception {"
            "java.nio.file.Files.createFile(java.nio.file.Path.of(\"fixture-started\"));"
            "var release = java.nio.file.Path.of(\"fixture-release\");"
            "for (int i = 0; i < 1200 && !java.nio.file.Files.exists(release); i++) Thread.sleep(100);"
            "java.nio.file.Files.createFile(java.nio.file.Path.of(\"fixture-stopped\")); }}",
            encoding="utf-8",
        )
        jar = fixture.root / "slow.jar"
        binary = "javac.exe" if WINDOWS else "javac"
        javac = Path(fixture.env["JAVA_HOME"]) / "bin" / binary if "JAVA_HOME" in fixture.env else shutil.which(binary)
        self.assertIsNotNone(javac)
        jar_tool = Path(javac).with_name("jar.exe" if WINDOWS else "jar")
        for command in ([str(javac), str(source)], [str(jar_tool), "--create", "--file", str(jar),
                         "--main-class", "SlowBackend", "-C", str(fixture.root), "SlowBackend.class"]):
            result = subprocess.run(command, cwd=fixture.root, env=fixture.env, capture_output=True)
            self.assertEqual(result.returncode, 0, "could not build the synthetic Backend fixture")
        try:
            result = fixture.run(False, "--backend-jar", str(jar))
            self.assertTrue((fixture.root / "fixture-started").is_file(), "synthetic Backend never started")
            self.assert_failure(fixture, result, "did not become ready in time")
        finally:
            (fixture.root / "fixture-release").touch()
            if (fixture.root / "fixture-started").exists():
                stopped = fixture.root / "fixture-stopped"
                deadline = time.monotonic() + 5
                while not stopped.exists() and time.monotonic() < deadline:
                    time.sleep(0.1)
                self.assertTrue(stopped.exists(), "synthetic Backend did not stop")


if __name__ == "__main__":
    unittest.main(verbosity=2)
