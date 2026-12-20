"""Direct custody tests. Each refusal is checked again by a new supervisor."""
import unittest

from custody import C, S, M, Hold, Points, dbfile, files, offline, preserved, rows
from peer import area, build, empty, peer


def fixture(lab, generation=28):
    root = empty(lab, 'source')
    for name in ('delegation-witnesses', 'protected', 'independent'):
        (root / name).mkdir()
    (root / 'control.json').write_text('{"id":"synthetic-A","principal":"A"}')
    peer(root, generation, 'business')
    offline(root)
    return root


class Custody(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        build()

    def setUp(self):
        tmp = area()
        self.lab = tmp.__enter__()
        self.addCleanup(tmp.__exit__, None, None, None)
        self.root = fixture(self.lab)
        self.store = Points(self.root)

    def test_must_own_all_three_writers(self):
        from custody import exclusive
        from peer import CURRENT
        with exclusive(self.root):
            peer(self.root, CURRENT, code=74)
        for medium in (C, S, M):
            with dbfile(self.root, medium, True) as db:
                db.execute('BEGIN IMMEDIATE')
                with self.assertRaisesRegex(Hold, 'active connection'):
                    self.store.capture(28)
        self.assertIsNone(self.store.check())
        point = self.store.capture(28)
        with dbfile(self.root, M, True) as db:
            db.execute('BEGIN IMMEDIATE')
            with self.assertRaisesRegex(Hold, 'active connection'):
                self.store.clone(point, rollback=True)

    def test_no_promotion_on_interrupted_copy(self):
        def fault(destination):
            (destination / M).unlink()
        with self.assertRaisesRegex(Hold, 'unstable'):
            self.store.capture(28, fault)
        self.assertIsNone(self.store.check())

    def test_restore_checks_independent_tip_and_every_medium(self):
        point = self.store.capture(28)
        self.assertEqual(files(self.root), files(self.store.clone(point, rollback=True)))
        for key in (C, M, S, 'control.json'):
            original = (point / key).read_bytes()
            (point / key).write_bytes(original[:-1] + bytes([original[-1] ^ 1]))
            for _ in range(2):
                with self.assertRaisesRegex(Hold, 'restore mismatch'):
                    Points(self.root, self.store.tip).clone(point)
            (point / key).write_bytes(original)
        self.store.dirty()
        with self.assertRaises(Hold):
            self.store.clone(point)
        (self.store.control / '000002').unlink()
        with self.assertRaisesRegex(Hold, 'latest'):
            Points(self.root, self.store.tip).clone(point)

    def test_incomplete_or_rolled_back_authority(self):
        item = self.root / 'control.json'
        saved = item.read_bytes()
        item.unlink()
        with self.assertRaises(Hold):
            self.store.capture(28)
        item.write_bytes(saved)
        point = self.store.capture(28)
        tip = self.store.tip
        with self.assertRaises(Hold):
            Points(self.root).clone(point)
        with self.assertRaises(Hold):
            Points(self.root, tip).clone(point, candidate=self.root.parent / 'source' / '..')
        (self.store.control / '000001').write_bytes(b'{')
        with self.assertRaises(Hold):
            Points(self.root, tip).clone(point)

    def test_no_implicit_rollback(self):
        before = rows(self.root)
        old = self.store.capture(28)
        (self.root / 'independent/stop').write_text('stop-1')
        with self.assertRaisesRegex(Hold, 'newer'):
            self.store.clone(old, rollback=True)
        self.store.dirty()
        peer(self.root, 43, 'business')
        offline(self.root)
        preserved(before, rows(self.root), self.root, business=True)
        self.store.expect(self.root, files(self.root))
        new = self.store.capture(43)
        with self.assertRaises(Hold):
            self.store.clone(old, rollback=True)
        restored = self.store.clone(new, rollback=True)
        self.assertEqual(files(self.root), files(restored))
        identity = restored / 'site/.parent-owner.identity'
        self.assertTrue(identity.samefile(restored / 'site/.parent-owner'))
        self.assertFalse(identity.samefile(new / 'site/.parent-owner'))
        identity.unlink()
        with self.assertRaises(Hold):
            files(restored)


if __name__ == '__main__':
    unittest.main()
