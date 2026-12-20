"""Two additional S43 product controls for #13, with the real positive and negative sequences."""
from contextlib import closing
import sqlite3

from custody import C, S, Points, files, require, rows, offline
from fixtures import read
from peer import area, peer, empty


def product():
    from run import refuse_change, substitute
    for mode in ('human', 'after-stop'):
        with area() as lab:
            launcher = empty(lab, 'launcher')
            require(peer(launcher,43,mode,main='subagent.delegation.DisclosurePeer') == 'PRODUCT',
                    'controlled peer')
            # Closed product image. Normalize the offline export layout once, before sealing.
            root = launcher
            (root / 'data').rename(root / 'site')
            (root / 'source.db').rename(root / C)
            (root / 'control.json').write_text('{"installation":"synthetic-A","mode":"disabled"}')
            for name in ('delegation-witnesses', 'protected'):
                (root / name).mkdir(exist_ok=True)
            offline(root)
            with closing(sqlite3.connect((root/'approvals.db').as_uri() + '?mode=rw', uri=True)) as db:
                require(db.execute('pragma journal_mode=delete').fetchone() == ('delete',), 'approval WAL')
                require(db.execute('pragma integrity_check').fetchone() == ('ok',), 'approvals')
            initial = rows(root)
            events = read(root, S, 'SELECT seq,stage,proof,detail FROM delegation_host_events ORDER BY seq')
            key, = read(root, S, 'SELECT root FROM delegation_host_calls')[0]
            prefix = 'independent/source-' + key + '.'
            for seq, stage, proof, detail in events:
                expected_proof = proof if seq > 0 else proof + '.' + detail
                require(seq and proof and (root / (prefix + str(seq))).read_text() == expected_proof,
                        'lost sequence')
            require({p.relative_to(root).as_posix() for p in root.glob(prefix + '*')}
                    == {prefix + str(row[0]) for row in events}, 'orphan proof')
            stages = [stage for seq, stage, proof, detail in events if seq > 0]
            expected = ('RESERVED RECEIVED EXECUTING STORED FROZEN WAITING APPROVED CLAIMED '
                        'WRITING WRITTEN').split()
            if mode == 'human':
                expected.extend(('ACCEPTED','COVERAGE','ADOPTED'))
            require(stages == expected and events[0][0] < 0, 'evidence')
            ops = read(root,S,'SELECT state FROM delegation_operations')
            require(ops == [('TERMINAL' if mode == 'human' else 'POSSIBLE',)] * 2, 'P/D')
            require(read(root,S,'SELECT observed_tokens FROM delegation_app_sessions') == [(70,)], 'subtotal')
            store = Points(root)
            point = store.capture(43)
            for seq in (-1,len(expected)):
                refuse_change(store, point, prefix + str(seq), substitute)
            for flag in (False,True):
                target = Points(root,store.tip).clone(point,rollback=flag)
                require(rows(target) == initial and files(target) == files(root), 'P/D transfer')
            print('PRODUCT',mode,'positive',len(stages),'negative',len(events)-len(stages),
                  'operations',len(ops),'subtotal',70,'MATCH', flush=True)
