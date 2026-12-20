"""Build identity and WSL transport. No app home or user databases in the archive."""
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import zipfile

sys.path.insert(0, 'scripts/rehearsal')
import manifest
from custody import require, digest, encode
import peer

LOCK = Path("target/identity716.json")
PACK = Path("target/transport716.zip")


def fileset():
    paths = manifest.scripts() + sorted(Path('scripts/perf716').glob('*.py')) + sorted(Path('scripts/perf716').glob('*.java'))
    return dict(scripts={p.as_posix(): manifest.fingerprint(p) for p in paths},
                classes={d.as_posix(): manifest.inventory(d, True) for d in manifest.class_dirs()[:3]},
                deps=[manifest.dependency(p) for p in manifest.libraries()])


def verify(pin):
    record = json.loads(LOCK.read_bytes())
    require(manifest.fingerprint(LOCK) == pin and fileset() == record['material'], "drift")
    return record['head']


def bundle():
    cmd = lambda *args: subprocess.check_output(['git', *args]).decode().strip()
    require(not cmd('status', '--porcelain'), 'dirty tree')
    record = dict(head=cmd('rev-parse', 'HEAD'), material=fileset())
    LOCK.write_bytes(encode(record))
    with zipfile.ZipFile(PACK, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as archive:
        archive.write(LOCK, LOCK.as_posix())
        for name in record['material']['scripts']:
            archive.write(name, name)
        for directory in record['material']['classes']:
            for path in Path(directory).rglob('*'):
                if path.is_file() and path.suffix != ".args":
                    archive.write(path, path.as_posix())
        for i, dep in enumerate(manifest.libraries()):
            archive.write(dep, f"libs/{i}/{dep.parent.name}/{dep.name}")
    print(manifest.fingerprint(LOCK), manifest.fingerprint(PACK))


def linux(pin, transport):
    require(platform.system() == 'Linux' and manifest.fingerprint(PACK) == transport, 'wrong archive')
    folder = Path(tempfile.mkdtemp(prefix='perf716-', dir='/tmp')).resolve()
    print(folder, flush=True)
    with zipfile.ZipFile(PACK) as archive:
        for name in archive.namelist():
            dst = (folder / name).resolve()
            require(dst.is_relative_to(folder), "unsafe path")
            dst.parent.mkdir(exist_ok=True, parents=True)
            with archive.open(name) as src, dst.open('xb') as out:
                shutil.copyfileobj(src, out)
    info = json.loads((folder / LOCK).read_bytes())
    libs = [str(folder / 'libs' / str(i) / ver / name)
            for i, (name, ver, _) in enumerate(info['material']['deps'])]
    (folder/'target/parent-cp.txt').write_text(':'.join(libs))
    env = dict(HOME=str(folder), TMPDIR=str(folder), LANG="C.UTF-8", PATH="/usr/bin:/bin",
               JAVA_HOME=str(Path("/usr/bin/javac").resolve().parents[1]))
    subprocess.run(["/usr/bin/python3", "-B", "scripts/perf716/collect716.py", pin],
                   check=True, cwd=folder, env=env, timeout=7200)
    with (folder/'target/Linux.json').open('rb') as src, Path("target/Linux.json").open('xb') as out:
        shutil.copyfileobj(src, out)


if __name__ == "__main__":
    if sys.argv[1:] == ["bundle"]:
        bundle()
    else:
        linux(*sys.argv[1:])
