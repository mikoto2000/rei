"""JDK 25, after building the historical trees and current test classpath (see R68)."""
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile

target = Path("target").resolve()
java = Path(os.environ["JAVA_HOME"]) / "bin"
peer = target / "writer-probe"
peer.mkdir(exist_ok=True)
deps = (target / "parent-cp.txt").read_text(encoding="utf-8-sig").strip()


def classpath(version):
    args = peer / (version + ".args")
    classes = target / ("v" + version) / "target/classes" if version else target / "classes"
    cp = os.pathsep.join((str(peer), str(classes), deps)).replace("\\", "/")
    args.write_text('-cp "' + cp + '"', encoding="utf-8")
    return "@" + str(args)


def command(version, root, mode):
    return [java / "java", classpath(version), "dev.mikoto2000.rei.storage.GrantWriterProbe",
            root, mode]


def check(lines, status):
    if "PROBE " + status not in lines.splitlines():
        raise RuntimeError(status + " missing\n" + lines[-900:])


def run(before, after):
    expected = "38" if after == "c2" else after or sys.argv[1]
    with tempfile.TemporaryDirectory(prefix="rei-grant-probe-") as root:
        def prepare(version, status):
            check(subprocess.check_output(command(version, root, "prepare"),
                                          text=True, timeout=90), status)

        with subprocess.Popen(command(before, root, "hold"), text=True,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE) as child:
            try:
                for status, action in [("holding-" + before, "locked"),
                                       ("detached", "ready-" + expected)]:
                    for line in child.stdout:
                        if line.startswith("PROBE "):
                            check(line, status)
                            break
                    else:
                        raise RuntimeError("peer failed before " + status)
                    prepare(after, action)
                    child.stdin.write("1")
                    child.stdin.flush()
                raw = "raw-accepted" if expected == "37" else "raw-rejected"
                check(child.communicate(timeout=60)[0], raw)
                if child.returncode:
                    raise RuntimeError("peer failed")
            finally:
                if child.poll() is None:
                    child.kill()
        prepare(before, "future")
        con = sqlite3.connect(Path(root, "storage.db").as_uri() + "?mode=ro", uri=True)
        try:
            if con.execute("SELECT state,observed_tokens FROM delegation_operations").fetchall() != [
                    ("POSSIBLE", None)]:
                raise RuntimeError("exposure lost or second claim")
        finally:
            con.close()
        print(before, "->", expected, "locked; retained claim, observation, write and fresh startup denied;", raw)


subprocess.run([java / "javac", classpath(""), "-proc:none", "-d", peer,
                "scripts/GrantWriterProbe.java"], check=True)
run("36", "37")
if "--adjacent" in sys.argv[2:]:
    run("37", "c2")
if sys.argv[1] != "37":
    run("36", "")
    run("37", "")
