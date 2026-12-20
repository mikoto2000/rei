"""Build the peer class against the exact C3 tree. No access to a user DB."""
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile

target = Path("target").resolve()
java = Path(os.environ["JAVA_HOME"]) / "bin"
peer = target / "dot-probe"
peer.mkdir(exist_ok=True)
deps = (target / "parent-cp.txt").read_text(encoding="utf-8-sig").strip()


def classpath(version):
    args = peer / (version + ".args")
    classes = target / ("v" + version) / "target/classes" if version else target / "classes"
    cp = os.pathsep.join((str(peer), str(classes), deps)).replace("\\", "/")
    args.write_text('-cp "' + cp + '"', encoding="utf-8")
    return "@" + str(args)


def command(version, root, mode):
    return [java / "java", classpath(version), "dev.mikoto2000.rei.storage.DotWriterProbe",
            root, mode, {"40":"40","39":"39","c3":"38","":"43"}[version]]



subprocess.run([java / "javac", classpath("c3"), "-proc:none", "-d", peer,
                "scripts/DotWriterProbe.java"], check=True)
for before, after in ([("c3","39"),("39","40")] if "--adjacent" in sys.argv else [("c3",""),("39","")]):
 with tempfile.TemporaryDirectory(prefix="rei-dot-probe-") as root:
    with subprocess.Popen(command(before, root, "hold"), text=True,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as old:
        try:
            for line in old.stdout:
                if line.strip() == "BARRIER":
                    break
            else:
                raise RuntimeError("legacy peer failed before migration")
            subprocess.run(command(after, root, "seed"), check=True, timeout=90)
            if "DENIED" not in old.communicate("1", timeout=60)[0] or old.returncode:
                raise RuntimeError("legacy peer failure")
        finally:
            if old.poll() is None:
                old.kill()
    db = sqlite3.connect(Path(root, "storage.db").as_uri()+"?mode=ro", uri=True)
    try:
        assert db.execute("SELECT delivery,status FROM dot_requests ORDER BY delivery").fetchall()==[("HOST","PENDING"),("POLL","VERIFIED")]
        assert db.execute("SELECT fingerprint FROM dot_receipts").fetchall()==[("fp",)]
        assert db.execute("SELECT status FROM dot_resume_intents").fetchall()==[("NOT_REQUESTED",)]
    finally:
        db.close()
    with sqlite3.connect(Path(root,"timer.db").as_uri()+"?mode=ro", uri=True) as timers:
        assert timers.execute("SELECT status FROM agent_schedules").fetchall()==[("SCHEDULED",)]
    timers.close()
    print(before, "->", after or "43", "old repo/MCP, retained statement and raw DML denied, legacy receipt and review preserved")
