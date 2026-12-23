"""Paired current-generation evidence. Run from the root of a dedicated checkout."""
import ast
import datetime
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import uuid
import zipfile

if sys.platform == 'linux':
    os.environ['JAVA_HOME'] = str(Path('/usr/bin/javac').resolve().parents[1])
sys.path.insert(0, str(Path('scripts').resolve()))
import dual
import manifest
import peer
from custody import digest, encode, require

BASE = 'a4184a42c7fdbae61e49f7f916619bbbf1256de5'
LOCK = Path('target/proposal-lock.json')
ZIP = Path('target/proposal.zip')
IDS = 'B01 B02 B03 B04 B05 B06 B07 B08 B09'.split()
UNITS = ['test_history', 'test_manifest', 'test_rehearsal_custody_offline',
         'test_evidence.Projection.test_semantic_mismatch_even_if_copy_intact']
TREES = manifest.class_dirs()[:3]


def sources():
    return sorted([Path('scripts/rehearsal-versions.txt'), Path('scripts/test_rehearsal_custody_offline.py'),
                   *(p for folder in ('proposal','rehearsal') for p in Path('scripts', folder).iterdir()
                     if p.suffix in ('.py','.java'))], key=lambda p: p.as_posix())


def material():
    for path in Path('scripts/proposal').glob('*.py'):
        ast.parse(path.read_bytes(), filename=str(path))
    return dict(scripts={p.as_posix(): manifest.fingerprint(p) for p in sources()},
                classes={d.as_posix(): manifest.inventory(d, d == TREES[-1]) for d in TREES},
                dependencies=[manifest.dependency(p) for p in manifest.libraries()])


def publish(path, result):
    with path.open('xb') as out:
        out.write(encode(result))


def load(pin, sha):
    blob = LOCK.read_bytes()
    data = json.loads(blob)
    require(digest(blob) == pin and encode(data) == blob and data['base'] == BASE and
            data['sha'] == sha and data['expected'] == IDS, 'manifest mismatch')
    return data


def verify(lock):
    if os.name == 'nt':
        require(manifest.revision() == lock['sha'], 'different revision')
    require(material() == lock['material'], 'material drift')


def bundle(sha):
    require(os.name == 'nt' and manifest.revision() == sha, 'wrong build')
    subprocess.run(['git','merge-base','--is-ancestor',BASE,sha], check=True)
    subprocess.run(['git','diff','--exit-code',BASE,sha,'--','src','pom.xml','scripts/rehearsal',
                    'scripts/test_rehearsal_custody_offline.py','scripts/rehearsal-versions.txt'], check=True)
    for p in sources():
        require(p.read_bytes() == subprocess.check_output(['git','show',sha+':'+p.as_posix()]),
                'checkout bytes differ from commit: '+p.as_posix())
    lock = dict(base=BASE, sha=sha, batch=uuid.uuid4().hex, expected=IDS, material=material(),
                compiler=manifest.output(peer.TOOLS/'javac','-version'))
    publish(LOCK,lock)
    with zipfile.ZipFile(ZIP,'x',zipfile.ZIP_DEFLATED,compresslevel=1) as archive:
        for p in [LOCK, *sources()]:
            archive.write(p, p.as_posix())
        for d in TREES:
            for p in d.rglob('*'):
                if p.is_file() and not (d == TREES[-1] and p.suffix == '.args'):
                    archive.write(p, p.as_posix())
        for i, dep in enumerate(manifest.libraries()):
            archive.write(dep,f'deps/{i}/{dep.parent.name}/{dep.name}')
    verify(lock)
    print(manifest.fingerprint(LOCK),manifest.fingerprint(ZIP))


def linux(pin, sha, archive_sha):
    require(sys.platform == 'linux' and manifest.fingerprint(ZIP) == archive_sha, 'wrong bundle')
    with tempfile.TemporaryDirectory(prefix='proposal-',dir='/tmp') as tmp:
        root = Path(tmp).resolve()
        with zipfile.ZipFile(ZIP) as archive:
            for name in archive.namelist():
                target = (root/name).resolve()
                require(target.is_relative_to(root), 'outside lab')
                target.parent.mkdir(parents=True,exist_ok=True)
                with target.open('xb') as dst, archive.open(name) as src:
                    shutil.copyfileobj(src,dst)
        deps = []
        for i,(name,version,_) in enumerate(load(pin,sha)['material']['dependencies']):
            dep = root/'deps'/str(i)/version/name
            require(dep.resolve().is_relative_to(root/'deps') and ':' not in str(dep), 'dependency path')
            deps.append(str(dep))
        (root/'target/parent-cp.txt').write_text(':'.join(deps))
        env = dict(PATH='/usr/bin:/bin', LANG='C.UTF-8', HOME=tmp, TMPDIR=tmp, JAVA_HOME=os.environ['JAVA_HOME'])
        subprocess.run(['/usr/bin/python3','-B','scripts/proposal/proof.py','run',pin,sha],
                       cwd=root, env=env, check=True, timeout=1200)
        output = Path('target/proposal-Linux.json')
        with output.open('xb') as dest, (root/output).open('rb') as src:
            shutil.copyfileobj(src,dest)
        require(manifest.fingerprint(output) == manifest.fingerprint(root/output), 'transfer')


def limits():
    with peer.area() as lab:
        values = dual.run(peer.empty(lab,'limits'),'limits')
    require(len(values) == len(set(values)) == 16, 'incomplete limits')
    return values


def unit():
    peer.frozen = True
    suite = unittest.defaultTestLoader.loadTestsFromNames(UNITS)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    require(result.testsRun == 12 and not result.skipped and result.wasSuccessful(), 'unit suite')
    return result.testsRun


def run(pin, sha):
    lock = load(pin,sha)
    verify(lock)
    env = manifest.environment()
    system = env['system']
    require((system == 'Windows' and env['arch'] == 'AMD64') or
            (system == 'Linux' and 'microsoft' in env['kernel'].lower() and env['arch'] == 'x86_64'
             and Path.cwd().is_relative_to('/tmp')), 'unexpected platform')
    identity = manifest.identity(lock,pin,system)
    count = unit()
    evidence = dual.examine()
    pair = evidence.pop('pair')
    lines = limits()
    records = [
        ('B01', dict(project=pair['project'], legacy=pair['legacy'], fixed=pair['fixed'])),
        ('B02', dict(binding=pair['binding'], before=pair['before'], after=pair['after'],
                     verified=evidence['verified'], reference=pair['fixedReference'], **evidence.pop('comparison'))),
        ('B03', {k:pair[k] for k in ('revision','review','finding','findings','history','receipt','approvals')}),
        ('B04', {k:evidence[k] for k in ('first','seedInventory','foreign','tables','seedEntries')}),
        ('B05', dict(locked=evidence['locks'], competingJvm=74, legacyUpdate=evidence['unguarded'])),
        ('B06', dict(accounting=pair['accounting'], approvals=pair['approvals'], calls=[2,2], tokens=[34,34])),
        ('B07', lines),
        ('B08', {k:evidence[k] for k in ('latest','inventory','closure','recoveredInventory',
                                        'stale','stops','added','media','eventCounts')}),
        ('B09', dict(kind='assessment', eligibility='NOT_READY', basis=['B03','B05','B07','B08']))
    ]
    data = dict(run=identity, environment=env, time=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                units=count, records=[dict(id=k,run=identity,result=v) for k,v in records])
    verify(lock)
    publish(Path(f'target/proposal-{system}.json'),dict(data,checksum=digest(encode(data))))
    print(system, count, 'controls, pair verified, limits',len(lines), flush=True)


def audit(pin, sha):
    lock = load(pin,sha)
    pairs = set()
    for system in ('Windows','Linux'):
        path = Path(f'target/proposal-{system}.json')
        raw = path.read_bytes()
        data = json.loads(raw)
        require(encode(data) == raw and data.pop('checksum') == digest(encode(data)), 'checksum')
        identity = manifest.identity(lock,pin,system)
        results = data['records']
        require(data['run'] == identity and data['environment']['system'] == system and data['units'] == 12
                and [r['id'] for r in results] == IDS and all(r['run'] == identity for r in results), 'mixed proof')
        measured = [r['result'] for r in results]
        pairs.update(measured[0][k] for k in ('legacy','fixed'))
        require(measured[1]['equivalence'] == 'EQUIVALENT' and measured[1]['migration'] == 'HOLD'
                and measured[1]['verified'] == 2 and measured[1]['rehearsal'] == 'HOLD'
                and measured[7]['eventCounts'] == [11,12] and measured[7]['added'] == 5
                and measured[7]['media'] - measured[3]['seedEntries'] == 5
                and measured[7]['inventory'] == measured[7]['recoveredInventory']
                and measured[2]['approvals'] == measured[5]['approvals']
                and measured[4]['legacyUpdate'] == 2 and len(set(measured[6])) == 16
                and 'LIMIT 128 terminal fixed refused-twice 128' in measured[6]
                and 'LIMIT 128 terminal legacy pruned-one 128' in measured[6]
                and measured[7]['stops'] == 2 and measured[8]['eligibility'] == 'NOT_READY', 'unsafe conclusion')
        print(system,manifest.fingerprint(path))
    require(len(pairs) == 4,'reused receipts')


if __name__ == '__main__':
    {'bundle':bundle,'linux':linux,'run':run,'audit':audit}[sys.argv[1]](*sys.argv[2:])
