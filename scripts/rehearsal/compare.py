"""Recheck archived receipts against a separately retained lock hash and code revision."""
import json
from pathlib import Path
import sys

from contract import summary, CASES, BOUNDARIES, PRODUCT, UNITS
from custody import encode, require
from manifest import identity, load, LOCK, fingerprint


def compare(pin, sha, folder='target'):
    base = Path(folder)
    data = load(base / LOCK.name, pin, sha)
    results = []
    for system in ('Windows', 'Linux'):
        path = base / ('proof-' + system + '.json')
        raw = path.read_bytes()
        proof = json.loads(raw)
        require(encode(proof) == raw, 'noncanonical or incomplete receipt')
        results.append(summary(proof, identity(data, pin, system), system))
        print(system, fingerprint(path), 'verified', len(results[-1]))
    require(results[0] == results[1], 'different observation')
    print('MATCH', sha, 'scenarios', len(set(n for n, _, _ in CASES)), 'images', len(CASES),
          'boundaries', len(BOUNDARIES), 'product', len(PRODUCT), 'units', len(UNITS))


if __name__ == '__main__':
    compare(*sys.argv[1:])
