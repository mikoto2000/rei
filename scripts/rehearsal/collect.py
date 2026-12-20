"""One child per OS. A complete success receipt requires the child's actual exit status."""
import platform
import subprocess
import sys
import unittest

import contract
import manifest
import peer
from custody import encode, require


class Results(unittest.TextTestResult):
    def addSuccess(self, test):
        super().addSuccess(test)
        print('UNIT', test.id(), flush=True)


def exercise():
    import boundaries
    import disclosure
    import run
    require(__debug__, 'assertions disabled')
    peer.frozen = True
    suite = unittest.defaultTestLoader.discover(str(peer.SCRIPTS))
    result = unittest.TextTestRunner(resultclass=Results, verbosity=2).run(suite)
    require(result.wasSuccessful() and not result.skipped and not result.expectedFailures
            and result.testsRun == len(contract.UNITS), 'unit tests incomplete')
    disclosure.product()
    boundaries.interrupt()
    for n, cases in run.CASES.items():
        for gen, name in cases:
            run.run(n, gen, name)


def collect(pin, sha):
    system = platform.system()
    require(system in ('Windows', 'Linux'), 'wrong OS')
    path = manifest.TARGET / ('proof-' + system + '.json')
    require(not path.exists(), 'use a fresh output')
    lock = manifest.load(manifest.LOCK, pin, sha)
    manifest.verify(lock)
    run = manifest.identity(lock, pin, system)
    proc = subprocess.run([sys.executable, '-B', '-u', __file__, 'child'],
                          stdout=subprocess.PIPE, timeout=7200, check=False)
    sys.stdout.buffer.write(proc.stdout)
    sys.stdout.flush()
    proc.check_returncode()
    manifest.verify(lock)
    require(manifest.load(manifest.LOCK, pin, sha) == lock, 'lock changed')
    report = contract.result(proc.stdout.decode('utf8').splitlines(), run, manifest.environment(), proc.returncode)
    contract.summary(report, run, system)
    with path.open('xb') as dest:
        dest.write(encode(report))
    print('COMPLETE', system, manifest.fingerprint(path), flush=True)


if __name__ == '__main__':
    if sys.argv[1:] == ['child']:
        exercise()
    else:
        collect(*sys.argv[1:])
