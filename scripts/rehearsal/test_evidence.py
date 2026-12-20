"""Negative controls. The altered evidence can be intact as bytes and still be wrong."""
from collections import Counter
from copy import deepcopy
import unittest

from custody import Hold, S, C, offline, preserved, rows
from peer import area, build, peer
from test_custody import fixture


class Projection(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        build()

    def test_projection_is_closed_to_new_business_records(self):
        with area() as lab:
            root = fixture(lab)
            old = rows(root)
            peer(root, 43, 'business')
            offline(root)
            migrated = rows(root)
            preserved(old, migrated, root, business=True)
            for table in ('delegation_grant_history', 'delegation_grant_manifest',
                          'delegation_rollout_origin', 'context_selection_legacy', 'storage_migrations'):
                bad = deepcopy(migrated)
                fields, records = bad[S, table]
                records[('unexpected',) * len(fields)] += 1
                with self.assertRaises(Hold, msg=table):
                    preserved(old, bad, root, business=True)
            for key in ((C, 'agent_schedule_writer'), (S, 'delegation_grant_manifest')):
                bad = deepcopy(migrated)
                bad[key][1].clear()
                with self.assertRaises(Hold):
                    preserved(old, bad, root, business=True)
            bad = deepcopy(migrated)
            bad[S, 'unanticipated'] = (('receipt',), Counter([('new',)]))
            with self.assertRaises(Hold):
                preserved(old, bad, root, business=True)

    def test_semantic_mismatch_even_if_copy_intact(self):
        import run
        from evidence import assess
        from fixtures import cwrite
        for case in ('findings', 'pending', 'git'):
            with area() as lab:
                root = fixture(lab, 43)
                run.seed(root, 43, case)
                offline(root)
                self.assertEqual(assess(root, case)['execution'], 'HOLD')
                if case == 'findings':
                    cwrite(root, C, "UPDATE text_change_sets SET proposed='other'")
                elif case == 'pending':
                    (root / 'protected/artifact').write_bytes(b'other artifact')
                else:
                    cwrite(root, C, "UPDATE implementation_requests SET receipt='other'")
                with self.assertRaises(Hold):
                    assess(root, case)
