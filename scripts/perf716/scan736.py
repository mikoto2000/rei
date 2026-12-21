"""Compare offline media scans with a fixed synthetic payload for #736."""
import argparse
import hashlib
import json
from pathlib import Path
import sys
import tempfile
from time import perf_counter_ns
import tracemalloc

MAX_FILE = 8 * 1024 * 1024 + 1
CHUNK = 256 * 1024
SIZES = (0, 1, CHUNK - 1, CHUNK, CHUNK + 1, MAX_FILE)


def measure(files):
    pattern = bytes(range(256))
    with tempfile.TemporaryDirectory(prefix='rei-736-scan-') as folder:
        root = Path(folder).resolve()
        (root / 'empty').mkdir()
        expected = {'.': None, 'empty': None}
        for size in SIZES:
            data = pattern * (size // 256) + pattern[:size % 256]
            name = str(size)
            (root / name).write_bytes(data)
            expected[name] = [size, hashlib.sha256(data).hexdigest()]
        del data

        samples = []
        for _ in range(5):
            start = perf_counter_ns()
            inventory = files(root)
            elapsed = perf_counter_ns() - start
            tracemalloc.start()
            try:
                traced_inventory = files(root)
                _, peak = tracemalloc.get_traced_memory()
            finally:
                tracemalloc.stop()
            if inventory != expected or traced_inventory != expected:
                raise RuntimeError('offline inventory mismatch')
            samples.append(dict(elapsed_ns=elapsed, traced_peak_bytes=peak))

    return dict(logical_bytes=sum(SIZES), maximum_file_bytes=MAX_FILE, samples=samples)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('checkout', type=Path, help='local Rei source checkout to measure')
    args = parser.parse_args()
    sys.path.insert(0, str(args.checkout.resolve() / 'scripts/rehearsal'))
    from custody import files

    print(json.dumps(measure(files), sort_keys=True))


if __name__ == '__main__':
    main()
