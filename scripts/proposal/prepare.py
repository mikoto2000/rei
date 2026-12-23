"""Compile only current-generation helpers. Match the 9-B layout before creating the installation."""
from pathlib import Path
import subprocess
import sys
import uuid

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'rehearsal'))
import peer
from custody import require

SHELL = Path('src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java')


def build():
    if peer.OUT.exists():
        peer.OUT.rename(peer.OUT.with_name('previous-peer-' + uuid.uuid4().hex))
    peer.build()
    # A test-only copy changes the initial paths, never relocating existing owner files.
    original = SHELL.read_text(encoding='utf8')
    prefix, suffix = original.split('          reviewFixture.exercise(')
    require(prefix.count('root.resolve("data")') == 3 and
            prefix.count('root.resolve("approvals.db")') == 1 and
            prefix.count('var project = Files.createDirectory(root.resolve("project"));') == 1,
            'unexpected shell fixture')
    target = peer.OUT / SHELL.name
    target.write_text(prefix.replace('root.resolve("data")', 'root.resolve("site")')
                      .replace('root.resolve("approvals.db")', 'root.resolve("memory-consolidation.db")')
                      .replace('var project = Files.createDirectory(root.resolve("project"));',
                               'var project = root.resolve("project").toRealPath();')
                      + '          reviewFixture.exercise(' + suffix, encoding='utf8')
    subprocess.run([peer.TOOLS / 'javac', peer.cp(43), '-encoding', 'UTF-8', '-proc:none',
                    '-d', peer.OUT, target], check=True)
    subprocess.run([peer.TOOLS / 'javac', peer.cp(43), '-encoding', 'UTF-8', '-proc:none',
                    '-Werror', '-Xlint:all,-processing,-path,-classfile', '-d', peer.OUT,
                    *sorted(HERE.glob('*.java'))], check=True)


if __name__ == '__main__':
    build()
