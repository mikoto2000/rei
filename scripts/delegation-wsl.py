"""Run from the checkout with JDK 25, after compiling both scopes and writing parent-cp.txt."""
import argparse
import hashlib
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import zipfile


REPO = Path(__file__).resolve().parents[1]
TARGET = REPO / "target"
BUNDLE = TARGET / "delegation-classes.zip"
RUNTIME_SHA = "8b18fbe9b69a2e635923c212121be0a5446257ea362fdc4211d29542034f5c76"
TREE_SHA = "93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256")


def prepare():
    with zipfile.ZipFile(BUNDLE, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as output:
        for scope in ["classes", "test-classes"]:
            for path in sorted((TARGET / scope).rglob("*")):
                if path.is_file():
                    output.write(path, path.relative_to(TARGET).as_posix())
    print("Classes SHA-256", digest(BUNDLE).hexdigest())


def unpack(archive, root, prefix):
    for entry in archive.infolist():
        if not entry.filename.startswith(prefix) or entry.is_dir():
            continue
        dst = (root / entry.filename).resolve()
        mode = entry.external_attr >> 16
        if not dst.is_relative_to(root) or stat.S_ISLNK(mode):
            raise ValueError("Unexpected archive path")
        dst.parent.mkdir(parents=True, exist_ok=True)
        with archive.open(entry) as source, dst.open("xb") as target:
            shutil.copyfileobj(source, target)
        executable = mode & 0o111 or dst.name in {"copilot-runtime", "copilot-launcher"}
        dst.chmod(0o555 if executable else 0o444)


def runtime_tree(artifact, root):
    if digest(artifact).hexdigest() != RUNTIME_SHA:
        raise ValueError("Expected the pinned Copilot SDK 2.0.12 linux-x64 artifact")
    with zipfile.ZipFile(artifact) as archive:
        unpack(archive, root, "native/linux-x64/")
    runtime = root / "native/linux-x64"
    tree = hashlib.sha256()
    for path in sorted(runtime.rglob("*"), key=lambda f: f.relative_to(runtime).as_posix()):
        if path.is_file():
            tree.update(path.relative_to(runtime).as_posix().encode() + b"\0" + digest(path).digest())
    if tree.hexdigest() != TREE_SHA:
        raise ValueError("Extracted runtime differs from the verified tree")
    return runtime


def test(root, artifact, launcher):
    env = {"PATH": "/usr/bin:/bin", "HOME": str(root), "TMPDIR": str(root), "LANG": "C.UTF-8"}
    runtime = runtime_tree(artifact, root)
    with zipfile.ZipFile(BUNDLE) as built:
        unpack(built, root, "")
    print("Classes SHA-256", digest(BUNDLE).hexdigest(), flush=True)
    entries = (TARGET / "parent-cp.txt").read_text("utf-8-sig").strip().split(";")
    jars = []
    for entry in entries:
        if entry[1:3] not in (":\\", ":/"):
            raise ValueError("Expected an absolute Windows classpath")
        jars.append(Path("/mnt") / entry[0].lower() / entry[3:].replace("\\", "/"))
    cp = [str(root / "test-classes"), str(root / "classes")]
    for index, jar in enumerate([*jars, launcher]):
        dst = root / f"{index}-{jar.name}"
        shutil.copyfile(jar, dst)
        cp.append(str(dst))
    agent = next(p for p in cp if "-mockito-core-" in p)
    source = root / "DelegationLinux.java"
    shutil.copyfile(REPO / "scripts" / source.name, source)
    subprocess.run(["/usr/bin/java", "-javaagent:" + agent, "--enable-native-access=ALL-UNNAMED",
                    "-Djava.io.tmpdir=" + str(root), "-Duser.home=" + str(root),
                    "-Drei.test.copilot.runtime=" + str(runtime), "-Drei.test.copilot.tree=" + TREE_SHA,
                    "-cp", ":".join(cp), str(source)], cwd=root, env=env, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("bundle")
    linux = commands.add_parser("linux")
    linux.add_argument("artifact", type=Path)
    linux.add_argument("launcher", type=Path)
    args = parser.parse_args()
    if args.action == "bundle":
        prepare()
    else:
        with tempfile.TemporaryDirectory(prefix="rei-delegation-", dir="/tmp") as tmp:
            test(Path(tmp), args.artifact, args.launcher)
