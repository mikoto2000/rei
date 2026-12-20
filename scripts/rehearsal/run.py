"""Phase 9-B. Run from the repository root. No external source/restore path accepted."""
from pathlib import Path
import json
import shutil
import sys
import time
import uuid

from custody import (C, S, M, DBS, Points, Hold, dbfile, duplicate, files, image,
                     offline, preserved, require, rows)
from fixtures import (actor, dispatch, grants_restored, identities, legacy_grant, old,
                      protected, read, report, runtime, sql, witness, X)
from peer import area, build, CURRENT, peer
from test_custody import fixture


def expect_hold(action):
    try:
        action()
    except Hold:
        return
    raise AssertionError('unsafe acceptance')


def version(v):
    return 38 if v in ('c2', 'c3') else int(v)


def counters(root):
    return [read(root, S, 'SELECT count(*) FROM delegation_' + name)[0][0]
            for name in ('operations', 'grant_debits', 'decisions')]


def payload(root):
    # Metadata only. Actual column contents stay in memory and are compared by rows().
    counts = dict.fromkeys(['S', 'C', 'M', 'W', 'other'], 0)
    for key, entry in files(root).items():
        if entry:
            medium = {S: 'S', C: 'C', M: 'M'}.get(key, 'other')
            if key.startswith(('independent/', 'delegation-witnesses/', 'site/.storage/plan-route-witnesses/')):
                medium = 'W'
            counts[medium] += entry[0]
    return counts


SEEDERS = {fn.__name__: fn for fn in (old, dispatch, witness, runtime, identities, protected)}


def seed(root, gen, case):
    actor(root)
    if case in ('known', 'many', 'decision', 'none'):
        legacy_grant(root, gen, case)
    elif case in SEEDERS:
        SEEDERS[case](root, gen)
    else:
        from business import prepare
        return prepare(root, gen, case)
    offline(root)


def check(case, gen, root, data):
    m = data['metrics']
    holds = data['holds']
    require(data['migration'] == 'HOLD', 'migration')
    if version(gen) < 31:
        require(data['storageOrigin'] == 'PRE_EXISTING', 'existing origin')
    if case == 'old':
        require(m['legacyReviews'] == 1 and 'LEGACY_RESULT' in holds, 'legacy')
        require(read(root, C, 'SELECT status FROM tool_approvals') == [('APPROVED',)], 'consumed')
    if case in ('dispatch', 'witness'):
        require((root / 'delegation-witnesses' / X / 'legacy').read_text() == 'legacy', 'lane')
        require(m['legacyScopes'] == 1 and m['observedSubtotal'] == 29, 'paid scope')
        if case == 'witness':
            require('WITNESS' in holds and m['missingIssues'] == 1 and m['orphanIssues'] == 1, 'orphan')
    if case == 'runtime':
        k = {32:'APP', 33:'COPILOT', 34:'CLI', 35:'CLAUDE'}[int(gen)]
        a = data['accounting'][k]
        require((a['observedSubtotal'], a['missingJournals'], a['unknownUsage'],
                 a['unconfirmedExternal'], a['certainty']) == (17, 1, 2, 2, 'UNVERIFIED'), 'runtime')
        require(read(root, S, "SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'") == [(2,)], 'op')
    if case in ('known', 'many', 'decision', 'none'):
        grants_restored(root, case)
        require(('ALL_PLAN' in holds) == (case != 'known'), 'restriction')
        n = {'known': 1, 'many': 2}.get(case, 0)
        require(m['legacyDebits'] == n and m['unconfirmedExternal'] == n, 'charged')
        if n:
            require(m['observedSubtotal'] == n * 17 and m['unknownUsage'] == n, 'partial')
    if case == 'identities':
        require(m['multiRegistrationScopes'] == 1 and m['deniedScopes'] == 1
                and m['aliasesBeyondFirst'] == 1 and m['unconfirmedExternal'] == 1, 'alias')
    if case == 'protected':
        require(m['corruptSnapshots'] == 0 and m['observedSubtotal'] == 7, 'protection')
    if case in ('split', 'writer', 'due', 'host', 'findings', 'pending', 'git', 'context', 'rollback'):
        from business import inspect
        inspect(root, case, data)


def refuse_change(points, point, name, mutate):
    # Damage only the transfer copy. Keep source, last verified point and failed image.
    damaged = points.lab / uuid.uuid4().hex
    duplicate(point, damaged)
    mutate(damaged / name)
    changed = files(damaged)
    require(changed != files(point), 'ineffective fault')
    for _ in range(2):
        reader = Points(points.source, points.tip)
        expect_hold(lambda: reader.clone(point, candidate=damaged))
    require(files(damaged) == changed, 'evidence destroyed')


def substitute(path):
    data = path.read_bytes()
    require(len(data) > 0, 'bad fault')
    path.write_bytes(data[:-1] + bytes([data[-1] ^ 1]))


def stale_approval(path):
    with dbfile(path.parent, C, True) as db, db:
        require(db.execute("UPDATE tool_approvals SET status='PENDING'").rowcount == 1, 'approval')


def run(number, gen, case):
    with area() as lab:
        original = fixture(lab, gen)
        control = seed(original, gen, case)
        offline(original)
        before = files(original)
        previous = rows(original)
        first = counters(original)
        store = control or Points(original)
        point = store.capture(version(gen))
        baseline = store.clone(point, rollback=True)
        require(rows(baseline) == previous, 'rollback')
        stats = {'id': number, 'origin': str(gen), 'case': case, 'before': payload(point),
                 'old_backup': round(store.times['backup']), 'old_rollback': round(store.times['rollback'])}
        pre = report(original, version(gen))
        if version(gen) < 31:
            require(pre['storageOrigin'] == 'PRE_31', 'old origin')
        work = store.clone(point)
        store.dirty()
        start = time.monotonic_ns()
        if case == 'old':
            peer(work, 31)
            offline(work)
            image(work, 31)
            preserved(previous, rows(work), work)
            previous = rows(work)
            require(report(work, 31)['storageOrigin'] == 'PRE_EXISTING', 'S31 origin')
        if case in ('known', 'many', 'decision', 'none'):
            peer(work, 37)
            offline(work)
            image(work, 37)
            grants_restored(work, case)
            preserved(previous, rows(work), work)
            previous = rows(work)
        migrated = peer(work, CURRENT, 'business' if version(gen) < 40 else 'prepare')
        require(migrated.endswith('true' if version(gen) < 43 else 'false'), 'coordinator backup')
        offline(work)
        stats['migrate'] = round((time.monotonic_ns() - start) / 1e6)
        image(work, 43)
        after = rows(work)
        preserved(previous, after, work, business=version(gen) < 40)
        migrated_files = files(work)
        for name, value in before.items():
            if name not in DBS and (not name.startswith('site/.storage/') or 'plan-route-witnesses' in name):
                require(name in migrated_files and migrated_files[name] == value, 'independent media changed ' + name)
        if case == 'rollback':
            from business import late_changes
            pre_effect = late_changes(work, store, point)
            after, migrated_files, first = rows(work), files(work), counters(work)
            require(first == [1,1,1], 'late effects')
        projection = report(work, 43)
        check(case, gen, work, projection)
        store.expect(work, migrated_files)
        latest = store.capture(43)
        expect_hold(lambda: store.clone(point, rollback=True))
        if case == 'rollback':
            expect_hold(lambda: store.clone(pre_effect, rollback=True))
        if case == 'identities':
            refuse_change(store, latest, '.local-owners', substitute)
        if case == 'old':
            refuse_change(store, latest, C, lambda path: stale_approval(path))
        if case in ('none','known','many','decision'):
            refuse_change(store, latest, S, lambda path: shutil.copyfile(point / S, path))
        refuse_change(store, latest, 'control.json', substitute)
        if case in ('runtime', 'witness', 'dispatch'):
            key = next(k for k, v in files(latest).items() if v and k.startswith('delegation-witnesses/'))
            refuse_change(store, latest, key, Path.unlink)
        if case == 'protected':
            def corrupt(path):
                damaged = path.parents[1]
                sql(damaged, CURRENT, "UPDATE delegation_snapshots SET body=zeroblob(size)")
                require(report(damaged, 43)['metrics']['corruptSnapshots'] == 1, 'same length')
            refuse_change(store, latest, S, corrupt)
            for ref in ("NULL", "'result-2'"):
                refuse_change(store, latest, S, lambda path: sql(path.parents[1], CURRENT,
                              "UPDATE delegation_operations SET result_ref=" + ref))
            for file in ('protected/snapshot', 'protected/response', 'protected/artifact', 'independent/child'):
                for fault in (substitute, Path.unlink):
                    refuse_change(store, latest, file, fault)
        if case in ('split', 'writer', 'due', 'host', 'findings', 'pending', 'git', 'context', 'rollback'):
            from business import faults
            faults(case, store, latest, point)
        restored = Points(work, store.tip)
        checked = restored.clone(latest)
        require(rows(checked) == after and files(checked) == files(work), 'restore')
        require(projection == report(checked, 43), 'diagnostic drift')
        # Reopen under the original principal. Reissue must fail, not generate another operation.
        evidence = lambda: {k: v for k,v in files(checked).items() if k not in DBS}
        previous_evidence = evidence()
        peer(checked, CURRENT, 'verify')
        if case in ('split', 'due', 'findings', 'pending', 'git'):
            route = peer(checked, CURRENT, 'replay-' + case)
            require(route == 'READY 43 refused-' + case, 'missing restored product probe')
            stats['replay'] = case
        offline(checked)
        require(evidence() == previous_evidence, 'replay changed evidence')
        require(after == rows(checked) and counters(checked) == first, 'replay changed ledger')
        replayed = report(checked, 43)
        require(replayed == projection, 'replay projection')
        check(case, gen, checked, replayed)
        require(files(original) == before, 'source changed')
        require(files(store.clone(latest, rollback=True)) == files(work), 'latest rollback')
        if case in ('context', 'rollback'):
            # 'work' is the driver's disposable migration copy. Never withdraw 'original'.
            require(store.source == work and work != original, 'wrong withdrawal target')
            store.withdraw(latest)
            require(not work.exists(), 'loss not exercised')
            expect_hold(lambda: Points(work, store.tip).recover(latest))
            expect_hold(lambda: store.recover(point))
            if case == 'rollback':
                expect_hold(lambda: store.recover(pre_effect))
            recovered = store.recover(latest)
            require(files(recovered) == migrated_files and rows(recovered) == after
                    and counters(recovered) == first and report(recovered, 43) == projection,
                    'lost constraints after loss')
            check(case, gen, recovered, projection)
            require(files(original) == before, 'source changed by loss exercise')
            stats['loss'] = 'SEALED_COPY_ONLY'
        from evidence import assess
        stats['axes'] = assess(checked, case)
        require(stats['axes'] == assess(work if case not in ('context','rollback') else recovered, case),
                'assessment drift')
        m = projection['metrics']
        stats.update({k: round(v) for k, v in {**store.times, **restored.times}.items()})
        delta = [n - prior for n, prior in zip(counters(checked),first)]
        stats.update(after=payload(latest), subtotal=m.get('observedSubtotal'), unknown=m.get('unknownUsage'),
                     external=m.get('unconfirmedExternal'), ledger=first, delta=delta, result='PASS')
        print('REHEARSAL', json.dumps(stats, sort_keys=True), flush=True)


CASES = {
    1: [(n,'old') for n in (28,29,30)],
    2: [(n,'dispatch') for n in (30,31)],
    3: [(n,'runtime') for n in range(32,36)],
    4: [(n,'witness') for n in (31,33)],
    5: [(36,'decision')],
    6: [(36,'known')],
    7: [(36,'none'), (36,'many')],
    8: [(37,'identities')],
    9: [(n,'protected') for n in range(29,41) if n != 38] + [('c2','protected')],
    10: [(v,'split') for v in (36,37,'c2',39,40)],
    11: [(v,'writer') for v in (37, 'c2','c3',39,40)],
    12: [(39,'due')],
    13: [(40,'host')],
    14: [(40,'findings')],
    15: [(40,'pending')],
    16: [(43,'git')],
    17: [(v,'context') for v in (41,42,43)],
    18: [(40,'rollback')]
}


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('assertions required')
    build()
    ids = list(map(int, sys.argv[1:])) or list(CASES)
    if 13 in ids:
        from disclosure import product
        product()
    if 17 in ids:
        from boundaries import interrupt
        interrupt()
    for n in ids:
        for v, case in CASES[n]:
            run(n, v, case)
