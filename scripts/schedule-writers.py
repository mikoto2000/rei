"""JDK 25, freshly compiled target/vc2 (PR #700) and target/classes. See R83."""
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile

target = Path("target").resolve()
java = Path(os.environ["JAVA_HOME"]) / "bin"
deps = (target / "parent-cp.txt").read_text(encoding="utf-8-sig").strip()
mode = "red" if sys.argv[1:] == ["red"] else "green"


def command(peer, classes):
    base = target / peer
    base.mkdir(exist_ok=True)
    args = base / "cp.args"
    cp = os.pathsep.join((str(base), str(classes), deps)).replace(chr(92), "/")
    args.write_text('-cp "' + cp + '"', encoding="utf-8")
    arg = "@" + str(args)
    subprocess.run([java / "javac", arg, "-proc:none", "-d", base,
                    "scripts/" + peer + ".java"], check=True)
    return [java / "java", arg, "dev.mikoto2000.rei.temporal." + peer, root]


def snapshot():
    with sqlite3.connect(Path(root, "timer.db")) as db:
        tables = [r[0] for r in db.execute(
            "SELECT name FROM sqlite_schema WHERE type='table' AND name GLOB 'agent_schedule*'")]
        rows = {name: db.execute("SELECT * FROM " + name + " ORDER BY rowid").fetchall()
                for name in tables}
    db.close()
    return rows


with tempfile.TemporaryDirectory(prefix="rei-c-writer-") as root:
    old = command("ScheduleWriterProbe", target / "vc2/target/classes")
    new = command("ScheduleSeed", target / ("vc3/target/classes" if "--adjacent" in sys.argv else "classes"))
    with subprocess.Popen(old + [mode], text=True, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as child:
        try:
            for line in child.stdout:
                if line.strip() == "HOLD":
                    break
            else:
                raise RuntimeError("old peer did not start")
            subprocess.run(new, check=True, timeout=90)
            original = snapshot()
            out = child.communicate("1", timeout=90)[0]
            print(out[-500:])
            if child.returncode or "CHECK states=7 gateway=" + str(int(mode == "red")) not in out:
                raise RuntimeError("peer failed")
            if mode == "green":
                if snapshot() != original:
                    raise RuntimeError("schedule data changed")
                print("PASS retained statement, fresh JVM connections, tool, web and dispatcher")
        finally:
            if child.poll() is None:
                child.kill()
