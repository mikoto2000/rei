"""Transfer the pinned Windows build to Linux storage. Never include a working installation."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

if sys.platform == 'linux':
    os.environ['JAVA_HOME'] = str(Path('/usr/bin/javac').resolve().parents[1])

import manifest
from custody import require

BUNDLE = Path('target/restore-bundle.zip')


def bundle(pin, sha):
    lock = manifest.load(manifest.LOCK, pin, sha)
    manifest.verify(lock)
    with zipfile.ZipFile(BUNDLE, 'w', zipfile.ZIP_DEFLATED, compresslevel=1) as out:
        for p in [manifest.LOCK, *manifest.scripts(),
                  *(Path('target/v' + v + '/compiled.txt') for v in manifest.GENERATIONS)]:
            out.write(p, p.as_posix())
        for directory in manifest.class_dirs():
            for p in directory.rglob('*'):
                if p.is_file() and not (directory.name == 'rehearsal-classes' and p.suffix == '.args'):
                    out.write(p, p.as_posix())
        for n, library in enumerate(manifest.libraries()):
            out.write(library, f'deps/{n}/{library.parent.name}/{library.name}')
    print(manifest.fingerprint(BUNDLE))


def linux(root, pin, sha, archive_sha):
    require(manifest.fingerprint(BUNDLE) == archive_sha, 'archive drift')
    output = Path('target/proof-Linux.json').resolve()
    require(not output.exists(), 'use a fresh output')
    with zipfile.ZipFile(BUNDLE) as archive:
        for member in archive.namelist():
            path = (root / member).resolve()
            require(path.is_relative_to(root), 'outside lab')
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open('xb') as dst, archive.open(member) as src:
                shutil.copyfileobj(src, dst)
    os.chdir(root)
    lock = manifest.load(manifest.LOCK, pin, sha)
    local = []
    for n, (name, version, _) in enumerate(lock['material']['dependencies']):
        path = root / 'deps' / str(n) / version / name
        require(path.resolve().is_relative_to(root / 'deps') and ':' not in str(path), 'dependency path')
        local.append(str(path))
    Path('target/parent-cp.txt').write_text(':'.join(local))
    manifest.verify(lock)
    env = dict(PATH='/usr/bin:/bin', LANG='C.UTF-8', HOME=str(root), TMPDIR=str(root),
               JAVA_HOME=str(Path('/usr/bin/javac').resolve().parents[1]))
    subprocess.run(['/usr/bin/python3','-B','scripts/rehearsal/collect.py',pin,sha],
                   check=True, env=env, timeout=7800)
    proof = Path('target/proof-Linux.json')
    with output.open('xb') as dest, proof.open('rb') as src:
        shutil.copyfileobj(src, dest)
    require(manifest.fingerprint(proof) == manifest.fingerprint(output), 'receipt transfer')


if __name__ == '__main__':
    if sys.argv[1] == 'bundle':
        bundle(*sys.argv[2:])
    elif sys.argv[1] == 'linux' and sys.platform == 'linux':
        with tempfile.TemporaryDirectory(prefix='rei-restore-', dir='/tmp') as folder:
            linux(Path(folder), *sys.argv[2:])
    else:
        raise SystemExit('expected bundle or linux')
