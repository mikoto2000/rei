"""Prepare genuine historical images with old writer classes, then inspect via current code."""
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile

target = Path("target").resolve()
tools = Path(os.environ["JAVA_HOME"]) / "bin"
peer = target / "inventory-probe"
peer.mkdir(exist_ok=True)
deps = (target / "parent-cp.txt").read_text("utf-8-sig").strip()


def classpath(version):
    args = peer / (str(version) + ".args")
    build = target / f"v{version}/target" if version else target
    paths = [peer, build / "classes"]
    if not version:
        paths.append(target / "test-classes")
    cp = os.pathsep.join([str(p) for p in paths] + [deps]).replace("\\", "/")
    args.write_text('-cp "' + cp + '"', encoding="utf-8")
    return "@" + str(args)


current = classpath(0)
subprocess.run([tools / "javac", current, "-proc:none", "-d", peer,
                "scripts/GrantWriterProbe.java", "scripts/InventoryGeneration.java"], check=True)
for version in (36, 37, 39, 40):
    with tempfile.TemporaryDirectory(prefix="rei-grant-probe-") as root:
        subprocess.run([tools / "java", classpath(version),
                        "dev.mikoto2000.rei.storage.GrantWriterProbe", root, "prepare"],
                       timeout=90, check=True)
        copy = Path(root) / "offline"
        copy.mkdir()
        db = sqlite3.connect(Path(root) / "storage.db")
        try:
            if db.execute("PRAGMA user_version").fetchone() != (version,):
                raise RuntimeError("wrong historical writer")
            db.execute("VACUUM INTO ?", (str(copy / "storage.db"),))
        finally:
            db.close()
        subprocess.run([tools / "java", current,
                        "dev.mikoto2000.rei.subagent.inventory.InventoryGeneration", copy,
                        str(version)], timeout=90, check=True)
