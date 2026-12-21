"""Fixed synthetic custody fixtures that require no product writer or owner identity."""
from collections import Counter
from contextlib import closing
import hashlib
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent / 'rehearsal'))
import custody

CHUNK = 256 * 1024
VALUES = [(None,), (b'\x00\xff',), (42,), (0.5,), ('42',), (b'\x00\xff',)]


class OfflineCustody(unittest.TestCase):
    def setUp(self):
        lab = tempfile.TemporaryDirectory(prefix='rei-custody-offline-')
        self.addCleanup(lab.cleanup)
        self.lab = Path(lab.name).resolve()
        self.enterContext(patch.object(custody, 'exclusive', side_effect=AssertionError('unexpected lease')))
        self.enterContext(patch.object(custody.os, 'link', side_effect=AssertionError('unexpected hard link')))

    def test_inventory_matches_whole_file_hash_at_chunk_boundaries(self):
        root = self.lab / 'source'
        (root / 'site/.storage').mkdir(parents=True)
        (root / 'empty').mkdir()
        lock = root / 'site/.storage/instance.lock'
        lock.touch()
        expected = dict.fromkeys(('.', 'site', 'site/.storage', 'empty'))
        expected[lock.relative_to(root).as_posix()] = [0, hashlib.sha256(b'').hexdigest()]
        for size in (1, CHUNK - 1, CHUNK, CHUNK + 1, CHUNK * 2 + 1):
            payload = (bytes(range(256)) * (size // 256) + bytes(range(size % 256)))
            name = str(size)
            (root / name).write_bytes(payload)
            expected[name] = [size, hashlib.sha256(payload).hexdigest()]

        open_path = Path.open

        def open_unlocked(path, *args, **kwargs):
            self.assertNotEqual(path, lock, 'empty lock file was opened')
            return open_path(path, *args, **kwargs)

        with patch.object(Path, 'open', open_unlocked):
            self.assertEqual(custody.files(root), expected)

        last = root / str(CHUNK * 2 + 1)
        original = last.read_bytes()
        last.write_bytes(original[:-1] + bytes([original[-1] ^ 1]))
        self.assertEqual(last.stat().st_size, len(original))
        self.assertNotEqual(custody.files(root)[last.name][1], expected[last.name][1])

    def sqlite_source(self):
        source = self.lab / 'source'
        (source / 'site').mkdir(parents=True)
        (source / 'independent').mkdir()
        (source / 'independent/receipt').write_bytes(b'synthetic receipt')
        for medium in custody.DBS:
            with closing(sqlite3.connect(source / medium)) as db, db:
                db.execute('CREATE TABLE fixture (payload)')
                db.executemany('INSERT INTO fixture VALUES (?)', VALUES)
                if medium == custody.S:
                    db.execute('PRAGMA user_version=1')
                    db.execute('CREATE TABLE storage_migrations (version INTEGER, status TEXT)')
                    db.execute("INSERT INTO storage_migrations VALUES (1, 'COMPLETE')")
        return source

    def test_isolated_copy_preserves_media_and_typed_row_multiplicity(self):
        source = self.sqlite_source()
        copied = self.lab / 'offline-copy'
        custody.duplicate(source, copied)
        custody.image(source, 1)
        custody.image(copied, 1)
        self.assertEqual(custody.files(source), custody.files(copied))

        expected_rows = {
            (medium, 'fixture'): (('payload',), Counter(VALUES)) for medium in custody.DBS
        }
        expected_rows[custody.S, 'storage_migrations'] = (
            ('version', 'status'), Counter({(1, 'COMPLETE'): 1})
        )
        self.assertEqual(custody.rows(source), expected_rows)
        self.assertEqual(custody.rows(copied), expected_rows)
        with closing(sqlite3.connect(copied / custody.C)) as db, db:
            db.execute('DELETE FROM fixture WHERE rowid=2')
        self.assertNotEqual(custody.rows(copied), expected_rows)
        with closing(sqlite3.connect(copied / custody.C)) as db, db:
            db.execute('INSERT INTO fixture VALUES (?)', VALUES[1])
        self.assertEqual(custody.rows(copied), expected_rows)

    def test_latest_proof_and_prelease_rejections(self):
        source = self.sqlite_source()
        latest = self.lab / 'latest'
        old = self.lab / 'old'
        custody.duplicate(source, latest)
        custody.duplicate(source, old)
        manifest = custody.digest(custody.encode(custody.files(source)))
        store = custody.Points(source)
        # Seed the fixture's log only. Closure and the writer lease cannot be obtained here.
        store.advance(dict(point=old.name, version=1, inventory=manifest))
        store.dirty()
        store.advance(dict(point=latest.name, version=1, inventory=manifest))
        supervisor = custody.Points(source, store.tip)
        self.assertEqual(supervisor.check()['point'], latest.name)
        with self.assertRaisesRegex(custody.Hold, '^stale or pending$'):
            supervisor.clone(old)
        with self.assertRaisesRegex(custody.Hold, '^no independent closure$'):
            supervisor.recover(latest)
        for medium in (*custody.DBS, 'independent/receipt'):
            item = latest / medium
            data = item.read_bytes()
            for replacement in (None, data[:-1] + bytes([data[-1] ^ 1])):
                with self.subTest(medium=medium, missing=replacement is None):
                    if replacement is None:
                        item.unlink()
                    else:
                        item.write_bytes(replacement)
                    try:
                        with self.assertRaisesRegex(custody.Hold, '^restore mismatch$'):
                            supervisor.clone(latest)
                    finally:
                        item.write_bytes(data)
        with self.assertRaisesRegex(custody.Hold, '^lost latest proof$'):
            custody.Points(source).check()
        (store.control / '000003').unlink()
        with self.assertRaisesRegex(custody.Hold, '^lost latest proof$'):
            supervisor.check()
        self.assertEqual({p.name for p in self.lab.iterdir()}, {'source', 'latest', 'old', 'control'})

    def test_sidecar_and_incomplete_owner_history_are_refused(self):
        source = self.sqlite_source()
        for path, reason in ((custody.S + '-wal', 'sidecar'),
                             ('independent/ownership-v1', 'owner history')):
            with self.subTest(path=path):
                item = source / path
                item.touch()
                try:
                    with self.assertRaisesRegex(custody.Hold, '^' + reason + '$'):
                        custody.files(source)
                finally:
                    item.unlink()


if __name__ == '__main__':
    unittest.main()
