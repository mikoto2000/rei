"""Fixed historical classpaths. The caller creates a private, synthetic workspace."""
from contextlib import contextmanager
from pathlib import Path
import os
import secrets
import subprocess
import tempfile

TARGET = Path('target').resolve()
SCRIPTS = Path(__file__).resolve().parent
TOOLS = Path(os.environ['JAVA_HOME']) / 'bin'
VERSIONS = dict(line.split() for line in (SCRIPTS.parent / 'rehearsal-versions.txt').read_text().splitlines())
CURRENT = '43'
OUT = TARGET / 'rehearsal-classes'


def cp(version):
    gen = str(version)
    paths = [OUT]
    if gen == CURRENT:
        paths.extend([TARGET / 'classes', TARGET / 'test-classes'])
    else:
        build = TARGET / ('v' + gen)
        if (build / 'compiled.txt').read_text().strip() != VERSIONS[gen]:
            raise ValueError('unexpected historical build')
        paths += [build / 'target/classes', TARGET / 'test-classes']
    deps = (TARGET / 'parent-cp.txt').read_text('utf-8-sig').strip()
    content = os.pathsep.join([p.as_posix() for p in paths] + [deps.replace(chr(92), '/')])
    arg = OUT / (gen + '.args')
    arg.write_text('-cp "' + content + '"', encoding='utf8')
    return '@' + str(arg)


frozen = False


def build():
    if frozen:
        return
    OUT.mkdir(exist_ok=True)
    subprocess.run([TOOLS / 'javac', cp(CURRENT), '-proc:none', '-encoding', 'UTF-8',
                    '-d', OUT, *sorted(SCRIPTS.glob('*.java'))], check=True)


@contextmanager
def area():
    with tempfile.TemporaryDirectory(prefix='rei-9b-') as tmp:
        lab = Path(tmp).resolve()
        (lab / 'owner').write_text(secrets.token_hex(24))
        yield lab


def empty(lab, name):
    root = lab / name
    root.mkdir(mode=0o700)
    (root / 'installation').write_text('synthetic-A')
    return root


def launch(root, version, mode, main='storage.StoragePeer'):
    lab = root.parent
    env = {k: os.environ[k] for k in ('SystemRoot', 'WINDIR', 'PATH', 'JAVA_HOME') if k in os.environ}
    env.update(HOME=str(lab), USERPROFILE=str(lab), TEMP=str(lab), TMP=str(lab),
               REI_LAB=str(lab), REI_LAB_OWNER=(lab / 'owner').read_text())
    return subprocess.Popen([TOOLS / 'java', cp(version), '-Duser.home=' + str(lab),
                             '-Djava.io.tmpdir=' + str(lab), 'dev.mikoto2000.rei.' + main,
                             root, mode], cwd=lab, env=env, stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def peer(root, version, mode='prepare', lines=(), code=0, main='storage.StoragePeer'):
    with launch(root, version, mode, main) as child:
        try:
            out, err = child.communicate(('\n'.join(lines)).encode(), timeout=90)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()
            raise
        if child.returncode != code:
            raise RuntimeError((version, mode, child.returncode, err.decode('utf8', 'replace')[-1300:]))
        result = out.decode('utf8', 'replace').splitlines()[-1]
        if main == 'storage.StoragePeer':
            expected = 38 if str(version) in ('c2', 'c3') else version
            prefix = {0: f'READY {expected} ', 73: 'INTERRUPT ' + mode, 74: 'LOCKED'}[code]
            if not result.startswith(prefix):
                raise RuntimeError(result)
        return result
