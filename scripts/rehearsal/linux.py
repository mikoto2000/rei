"""Transfer only harness/class outputs to Linux storage, never a working installation."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile


def bundle():
    sources = [Path('scripts/rehearsal'), Path('scripts/rehearsal-versions.txt'),
               Path('target/parent-cp.txt'), Path('target/classes'), Path('target/test-classes')]
    for line in sources[1].read_text().splitlines():
        folder = Path('target/v' + line.split()[0])
        sources.extend([folder / 'compiled.txt', folder / 'target/classes'])
    with zipfile.ZipFile('target/restore-bundle.zip', 'w', zipfile.ZIP_DEFLATED, compresslevel=1) as out:
        for source in sources:
            if not source.exists():
                raise FileNotFoundError(source)
            for p in sorted(source.rglob('*')) if source.is_dir() else [source]:
                if p.is_file() and '__pycache__' not in p.parts:
                    out.write(p, p.as_posix())


def linux(root):
    with zipfile.ZipFile('target/restore-bundle.zip') as archive:
        for member in archive.namelist():
            path = (root / member).resolve()
            if not path.is_relative_to(root):
                raise ValueError('outside lab')
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open('xb') as dst, archive.open(member) as src:
                shutil.copyfileobj(src, dst)
    cp = root / 'target/parent-cp.txt'
    local = []
    for n, entry in enumerate(cp.read_text('utf-8-sig').strip().split(';')):
        if entry[1:3] not in (':\\', ':/') or not entry.endswith(('.jar','.pom')):
            raise ValueError('test jars required')
        jar = Path('/mnt') / entry[0].lower() / entry[3:].replace('\\', '/')
        dst = root / f'{n}-{jar.name}'
        shutil.copyfile(jar, dst)
        local.append(str(dst))
    cp.write_text(':'.join(local))
    env = dict(PATH='/usr/bin:/bin', LANG='C.UTF-8', HOME=str(root), TMPDIR=str(root),
               JAVA_HOME=str(Path('/usr/bin/javac').resolve().parents[1]))
    for script in ('test_custody.py','run.py'):
        subprocess.run(['/usr/bin/python3','-B','scripts/rehearsal/' + script], cwd=root,
                       check=True, env=env, timeout=5400)


if __name__ == '__main__':
    if sys.argv[1:] == ['bundle']:
        bundle()
    elif sys.argv[1:] == ['linux'] and sys.platform == 'linux':
        with tempfile.TemporaryDirectory(prefix='rei-restore-', dir='/tmp') as folder:
            linux(Path(folder))
    else:
        raise SystemExit('expected bundle or linux')
