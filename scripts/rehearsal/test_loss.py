"""Lost-medium exercises. Never withdraw the original fixture or a backup."""
import unittest

from custody import C, S, M, Hold, Points, duplicate, files, rows
from peer import area, build
from test_custody import fixture


class Loss(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        build()

    def setUp(self):
        lab = area()
        self.lab = lab.__enter__()
        self.addCleanup(lab.__exit__, None, None, None)
        self.original = fixture(self.lab)
        self.copy = self.lab / 'working-copy'
        duplicate(self.original, self.copy)
        self.store = Points(self.copy)
        self.point = self.store.capture(28)

    def test_no_source_and_no_closure(self):
        self.copy.rename(self.lab / 'unavailable')
        with self.assertRaises(Hold):
            self.store.withdraw(self.point)
        with self.assertRaises(Hold):
            self.store.recover(self.point)

    def test_unrecorded_late_stop(self):
        (self.copy / 'independent/stop').write_text('later')
        with self.assertRaises(Hold):
            self.store.withdraw(self.point)
        with self.assertRaises(Hold):
            self.store.recover(self.point)

    def test_pending_effect_cannot_be_sealed(self):
        self.store.dirty()
        with self.assertRaises(Hold):
            self.store.withdraw(self.point)

    def test_lost_supervisor_or_rewound_control(self):
        old = self.store.tip
        self.store.withdraw(self.point)
        for tip in (old, self.store.tip):
            with self.assertRaises(Hold):
                Points(self.copy, tip).recover(self.point)
        self.store.tip = None
        with self.assertRaises(Hold):
            self.store.recover(self.point)
        self.store.tip = self.store._closed_tip
        (self.store.control / '000002').unlink()
        with self.assertRaises(Hold):
            self.store.recover(self.point)

    def test_incomplete_or_unverified_media(self):
        self.store.withdraw(self.point)
        for medium in (C, S, M, 'control.json', 'installation'):
            path = self.point / medium
            data = path.read_bytes()
            path.unlink()
            with self.assertRaises(Hold):
                self.store.recover(self.point)
            path.write_bytes(data)
        (self.point / 'control.json').write_bytes(b'{}')
        with self.assertRaises(Hold):
            self.store.recover(self.point)

    def test_verified_loss_then_fence(self):
        before = files(self.original)
        self.store.withdraw(self.point)
        self.assertFalse(self.copy.exists())
        restored = self.store.recover(self.point)
        self.assertEqual(before, files(restored))
        self.assertEqual(rows(self.original), rows(restored))
        self.assertEqual(before, files(self.original))
        self.store.dirty()
        with self.assertRaises(Hold):
            self.store.recover(self.point)
