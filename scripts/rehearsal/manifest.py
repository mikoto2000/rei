"""Material lock for one clean Windows build and its byte-for-byte WSL2 transfer."""
import hashlib
import os
from pathlib import Path
import platform
import re
import sqlite3
import subprocess
import sys
import uuid

import peer
from contract import expected
from custody import digest, encode, json, require

TARGET = Path('target')
LOCK = TARGET / 'rehearsal-lock.json'
GENERATIONS = '28 29 30 31 32 33 34 35 36 37 c2 c3 39 40 41 42'.split()


def fingerprint(path):
    require(path.is_file() and not path.is_symlink(), 'missing material ' + path.name)
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def inventory(folder, compiled=False):
    names = []
    require(folder.is_dir() and not folder.is_symlink(), 'missing directory')
    for path in sorted(folder.rglob('*'), key=lambda p: p.as_posix()):
        require(not path.is_symlink(), 'link in material')
        if path.is_file() and not (compiled and path.suffix == '.args'):
            names.append((path.relative_to(folder).as_posix(), fingerprint(path)))
    require(any(k.endswith('.class') for k, _ in names), 'empty classes')
    return dict(files=len(names), sha256=digest(encode(names)))


def libraries():
    return [Path(p) for p in (TARGET / 'parent-cp.txt').read_text('utf-8-sig').strip().split(os.pathsep)]


def dependency(path):
    # Preserve Maven artifact version even for classifiers and timestamped files.
    require(path.suffix in ('.pom','.jar'), 'unexpected classpath member')
    return [path.name, path.parent.name, fingerprint(path)]


def class_dirs():
    return [TARGET / p for p in ('classes','test-classes','rehearsal-classes')] + [
        TARGET / ('v' + v) / 'target/classes' for v in GENERATIONS]


def scripts():
    return [Path('scripts/rehearsal-build.ps1'), Path('scripts/rehearsal-versions.txt')] + [
        x for x in sorted(Path('scripts/rehearsal').iterdir()) if x.is_file()]


def materials():
    versions = Path('scripts/rehearsal-versions.txt').read_text().splitlines()
    require(versions == [v + ' ' + peer.VERSIONS[v] for v in GENERATIONS], 'generations')
    for v in GENERATIONS:
        recorded = (TARGET / ('v' + v) / 'compiled.txt').read_text().strip()
        require(recorded == peer.VERSIONS[v] and re.fullmatch('[0-9a-f]{40}', recorded), 'wrong generation')
    return dict(scripts={p.as_posix():fingerprint(p) for p in scripts()},
                classes={p.as_posix():inventory(p, p.name == 'rehearsal-classes') for p in class_dirs()},
                versions=peer.VERSIONS, dependencies=[dependency(p) for p in libraries()])


def output(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, timeout=90).decode('utf8','replace').strip()


def environment():
    return dict(system=platform.system(), arch=platform.machine(), kernel=platform.release(),
                python=platform.python_version(), java=output(peer.TOOLS/'java','-version').splitlines()[0],
                sqlite=sqlite3.sqlite_version, git=output('git','--version'))


def revision():
    require(not output('git','status','--porcelain','--untracked-files=all'), 'dirty tree')
    return output('git','rev-parse','HEAD')


def create(sha):
    require(revision() == sha and re.fullmatch('[a-f0-9]{40}', sha), 'wrong checkout')
    archives = {}
    for v in GENERATIONS:
        folder = TARGET / ('v' + v)
        tar = folder / 'source.tar'
        with tar.open('rb') as f:
            commit = subprocess.check_output(['git','get-tar-commit-id'], stdin=f).decode().strip()
        require(commit == peer.VERSIONS[v] and 'BUILD SUCCESS' in
                (folder/'build.log').read_text('utf8',errors='replace'), 'historical build')
        archives[v] = dict(source=fingerprint(tar), pom=fingerprint(folder/'pom.xml'))
    # Do not mix leftover helper class files with this run.
    if peer.OUT.exists():
        peer.OUT.rename(TARGET / ('previous-helpers-' + uuid.uuid4().hex))
    peer.build()
    data = dict(format=1, sha=sha, batch=uuid.uuid4().hex, material=materials(), sources=archives,
                expected=expected(), build=environment(), compiler=output(peer.TOOLS/'javac','-version'))
    require(revision() == sha, 'checkout moved')
    LOCK.write_bytes(encode(data))
    print(fingerprint(LOCK))


def load(path, pin, sha):
    data = path.read_bytes()
    require(digest(data) == pin, 'untrusted manifest')
    lock = json.loads(data)
    require(encode(lock) == data and lock['format'] == 1 and lock['sha'] == sha
            and lock['expected'] == expected() and lock['material']['versions'] == peer.VERSIONS
            and set(lock['sources']) == set(GENERATIONS)
            and len(lock['material']['classes']) == 19 and lock['material']['dependencies'], 'invalid lock')
    return lock


def verify(lock):
    if os.name == 'nt':
        require(revision() == lock['sha'], 'revision drift')
    require(materials() == lock['material'], 'scripts, classes or dependency drift')


def identity(lock, pin, os_name):
    return dict(sha=lock['sha'], manifest=pin, batch=lock['batch'], system=os_name)


if __name__ == '__main__':
    create(*sys.argv[1:])
