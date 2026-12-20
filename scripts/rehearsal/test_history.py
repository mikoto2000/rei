"""Additional control: transfer C back to the SAME closed, synthetic owner.

Never copy ownership to another path. This test owns an independent disposable installation.
"""
import shutil
import unittest

from custody import C, DBS, Points, files, offline, rows
from peer import area, build, peer
from test_custody import fixture


class RestoredHistory(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        build()

    def test_receipt_and_publication_guards_on_original_owner(self):
        with area() as lab:
            source = fixture(lab, 43)
            self.assertEqual(peer(source, 43, 'history-seed'), 'READY 43 history-seed')
            offline(source)
            before = files(source)
            state = rows(source)
            guard = Points(source)
            point = guard.capture(43)
            restored = guard.clone(point)
            self.assertEqual(files(restored), before)
            # S, witnesses, owner hardlinks, paths and every approval stay in place.
            # Only a byte-identical C may be read back by this original installation.
            (source / C).rename(lab / 'parked.db')
            shutil.copyfile(restored / C, source / C)
            self.assertEqual(files(source), before)
            self.assertEqual(rows(source), state)
            self.assertEqual(peer(source, 43, 'history-check'), 'READY 43 history-check')
            offline(source)
            self.assertEqual(rows(source), state)
            self.assertEqual(files(point), before)
            self.assertEqual({k: v for k, v in files(source).items() if k not in DBS},
                             {k: v for k, v in before.items() if k not in DBS})
