"""Negative controls for the aggregator. Nothing here produces a completed receipt on disk."""
import json
from pathlib import Path
import tempfile
import unittest

from custody import Hold
import contract as c
import manifest


class Accountability(unittest.TestCase):
    def setUp(self):
        self.run = dict(sha='a'*40, batch='one', manifest='1'*64, system='Windows')
        self.env = dict(system='Windows', kernel='lab', arch='AMD64', sqlite='lab',
                        python='lab', java='lab', git='lab')
        self.lines = ['UNIT ' + n for n in c.UNITS] + c.PRODUCT + c.BOUNDARIES
        for n, gen, name in c.CASES:
            row = dict.fromkeys(c.TIMES, 1)
            sizes = dict.fromkeys(['S','C','M','W','other'], 1)
            row.update(id=n, origin=gen, case=name, axes=c.AXES, before=sizes, after=sizes,
                       delta=[0]*3, ledger=[0]*3, unknown=0, external=0, subtotal=None, result='PASS')
            if n in (10,12,14,15,16):
                row.update(replay=name)
            if n in (17,18):
                row.update(loss='SEALED_COPY_ONLY', loss_recovery=2)
            self.lines.append('REHEARSAL ' + json.dumps(row, sort_keys=True))
        self.check(self.report())

    def report(self, code=0):
        return c.result(self.lines, self.run, self.env, code)

    def check(self, report):
        c.summary(report, self.run, 'Windows')

    def test_missing_duplicate_and_unexpected(self):
        for lines in (self.lines[1:], self.lines[:-1], self.lines + self.lines[:1],
                      self.lines[1:] + ['UNIT extra']):
            with self.assertRaises(Hold):
                self.check(c.result(lines, self.run, self.env, 0))

    def test_wrong_boundary_or_product(self):
        for key in (c.BOUNDARIES[0], c.PRODUCT[1]):
            with self.assertRaises(Hold):
                self.check(c.result([l if l != key else l+'x' for l in self.lines], self.run, self.env, 0))

    def test_material_or_revision_mix(self):
        for key in self.run:
            changed = dict(self.run, **{key:'different'})
            with self.assertRaises(Hold):
                self.check(c.result(self.lines, changed, self.env, 0))
            bad = self.report()
            bad['records'][-1]['run'] = changed
            bad['completion']['digest'] = c.digest(c.encode(bad['records']))
            with self.assertRaises(Hold):
                self.check(bad)

    def test_nonzero_unknown_or_truncated(self):
        for code in (1, -9, None, False, '0'):
            with self.assertRaises(Hold):
                self.check(self.report(code))
        incomplete = self.report()
        del incomplete['completion']
        with self.assertRaises(Hold):
            self.check(incomplete)

    def test_incomplete_or_mixed_row(self):
        for key, value in [('delta',[0,1,0]), ('result','SKIP'), ('axes',{}), ('origin','mixed')]:
            row = json.loads(self.lines[-1].split(' ',1)[1])
            row[key] = value
            with self.assertRaises(Hold):
                self.check(c.result(self.lines[:-1] + ['REHEARSAL ' + json.dumps(row,sort_keys=True)],
                                    self.run, self.env, 0))

    def test_changed_bytes_and_dependencies(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for name in ('Peer.class','run.py','dependency-1.jar'):
                target = root / name
                target.write_bytes(b'original')
                first = manifest.inventory(root)
                if target.suffix == '.jar':
                    before = manifest.dependency(target)
                target.write_bytes(b'replaced')
                self.assertNotEqual(first, manifest.inventory(root))
                if target.suffix == '.jar':
                    self.assertNotEqual(before, manifest.dependency(target))
