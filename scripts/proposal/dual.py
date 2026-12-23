"""One real fixed-review projection and one legacy proposal. All roots are fresh and synthetic."""
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'rehearsal'))
import fixtures
import peer
from custody import (C, S, DBS, Hold, Points, dbfile, digest, duplicate, encode, exclusive,
                     files, offline, require, rows)

MAIN = 'subagent.delegation.ProposalPeer'


def run(root, mode):
    with peer.launch(root, 43, mode, MAIN) as task:
        try:
            out, err = task.communicate(timeout=240 if mode == 'limits' else 90)
        except subprocess.TimeoutExpired:
            task.kill()
            task.wait()
            raise
        if task.returncode:
            raise RuntimeError((mode, task.returncode, err.decode('utf8', 'replace')[-1800:]))
        lines = out.decode('utf8', 'replace').splitlines()
        require(lines[-1] == 'PASS ' + mode, 'peer incomplete')
        return [line for line in lines if line.startswith('LIMIT ')]


def seed(lab):
    root = peer.empty(lab, 'working-copy')
    env = {k: os.environ[k] for k in ('PATH','SystemRoot','WINDIR') if k in os.environ}
    env.update(HOME=str(lab), USERPROFILE=str(lab), GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull)
    subprocess.run(['git','init','--quiet','--template=','--initial-branch=main','project'],
                   cwd=root, env=env, check=True, timeout=15)
    run(root, 'seed')
    offline(root)
    # Keep the originals as well as an exact projection in the diagnostic layout.
    shutil.copytree(root / 'credentials/delegation-witnesses', root / 'delegation-witnesses')
    (root / 'protected').mkdir()
    shutil.copyfile(root / 'project/docs/a.md', root / 'protected/input')
    (root / 'control.json').write_bytes(encode(dict(id='synthetic-A', release='HOLD', schema=43)))
    return root


def check(root, stopped=False):
    def c(query):
        return fixtures.read(root, C, query)

    def s(query):
        return fixtures.read(root, S, query)

    data = c('SELECT id,project_id,root,path,baseline,proposed,baseline_hash,proposed_hash,'
             'proposal_hash,status FROM text_change_sets ORDER BY id')
    require(len(data) == 2 and data[0][1:] == data[1][1:], 'different bindings')
    ids = [r[0] for r in data]
    _, project, folder, path, before, after, bh, ah, ph, status = data[0]
    require(len(set(ids)) == 2 and all(str(uuid.UUID(k)) == k for k in [project,*ids]), 'ids')
    require((path, before, after, status) == ('docs/a.md','original','proposed','PROPOSED')
            and (root / 'project' / path).read_bytes() == (root / 'protected/input').read_bytes()
            == b'original', 'input')
    require(bh == digest(before.encode()) and ah == digest(after.encode()) and
            ph == digest('\0'.join([project,folder,path,bh,ah]).encode()), 'hashes')
    old = c('SELECT id,previous,project,root,session,run,status,agent,result FROM external_reviews '
            'ORDER BY previous IS NOT NULL')
    require(len(old) == 2 and old[0][1] is None and old[1][1] == old[0][0] and
            all(r[2:5] == (project,folder,'session') and r[6:8] == ('SUCCESS','codex') for r in old)
            and old[0][5] != old[1][5] and len(json.loads(old[0][8])['findings']) == 1, 'legacy trace')
    legacy = json.loads(old[1][-1])['changeSetId']
    events = [json.loads(e) for e, in c('SELECT event FROM review_revisions')]
    require(len(events) == 2, 'fixed revisions')
    base, = [e for e in events if e['job']['purpose'] == 'REVIEW']
    fix, = [e for e in events if e['job']['purpose'] == 'PROPOSE']
    fixed = fix['result']['change']
    require(set(ids) == {legacy,fixed} and base['state'] == 'ACCEPTED' and base['receipt']
            and fix['state'] == ('CANCELLED' if stopped else 'PROPOSED') and not fix.get('receipt')
            and fix['job']['from']['id'] == base['job']['id']
            and fix['job']['from']['digest'] == base['result']['digest']
            and fix['job']['from']['finding'] and fix['job']['from']['revision'] == 1
            and c('SELECT count(*) FROM review_findings') == [(1,)], 'receipt')
    require(all(e['job']['owner'] == base['job']['owner'] and e['job']['rev'] == 1
                and e['job']['owner']['project'] == project and e['job']['owner']['root'] == folder
                and e['job']['owner']['principal'] == 'local-shell' for e in events), 'owner')
    approvals = c('SELECT id,status FROM tool_approvals')
    ops = s('SELECT id,attempt_id,observed_tokens FROM delegation_operations WHERE '
            "state='TERMINAL' AND result_ref IS NOT NULL AND validated_ref IS NOT NULL")
    attempts = s("SELECT id,approval FROM delegation_attempts WHERE state='COMPLETE' AND approval_consumed=1")
    require(len(approvals) == len(attempts) == len(ops) == 2 and
            set(approvals) == {(a,'DELEGATION_PREPARED') for _,a in attempts} and
            {i for _,i,_ in ops} == {i for i,_ in attempts} and
            {(i,t) for i,_,t in ops} == {(e['result']['operation'],34) for e in events} and
            s('SELECT count(*) FROM delegation_operations') == [(2,)] and
            s('SELECT count(*) FROM delegation_attempts') == [(2,)] and
            s('SELECT count(*) FROM delegation_grant_debits') == [(0,)] and
            s('SELECT count(*),sum(tokens) FROM delegation_parent_usage') == [(2,68)] and
            c("SELECT count(*) FROM checkpoint_parent_commands WHERE state='SAVED'") == [(2,)], 'ledger')
    require(files(root/'credentials/delegation-witnesses') == files(root/'delegation-witnesses'), 'witness')
    require((root/'independent/ownership-v1').is_file(), 'independent')
    return dict(findings=digest(encode(c("SELECT * FROM review_findings"))), legacy=legacy, fixed=fixed, project=project, binding=ph, before=bh, after=ah,
                receipt=digest(base['receipt'].encode()), history=digest(encode(old)),
                fixedReference=fix['result']['changeHash'], approvals=digest(encode(sorted(approvals))),
                accounting=digest(encode(sorted(ops))), review=base['result']['digest'],
                revision=1, finding=fix['job']['from']['finding'])


def reject(fn, reason):
    try:
        fn()
    except Hold as error:
        require(reason in str(error), 'incorrect refusal: ' + str(error))
    else:
        raise AssertionError('expected refusal ' + reason)


def examine():
    with peer.area() as lab:
        root = seed(lab)
        witness = check(root)
        require(Path(fixtures.read(root, C, 'SELECT root FROM text_change_sets')[0][0])
                == root / 'project', 'original root')
        diagnostic = fixtures.report(root,43)
        comparison = diagnostic['comparison']['changeBinding']
        require(comparison['equivalence'] == 'EQUIVALENT' and comparison['rehearsal'] == 'HOLD'
                and comparison['migration'] == 'HOLD' and diagnostic['metrics']['verifiedChangeBindings'] == 2, 'diagnosis')
        print('paired', flush=True)
        store = Points(root)
        with exclusive(root):
            peer.peer(root,43,code=74)
        for db in DBS:
            with dbfile(root,db,True) as handle:
                handle.execute('BEGIN IMMEDIATE')
                reject(lambda: store.capture(43), 'active connection')
        require(store.check() is None, 'published while locked')
        before = rows(root)
        require(fixtures.read(root,S,'SELECT state,stop_version FROM delegation_parent_roots')
                == [('OPEN',0)]*2, 'initial roots')
        first = store.capture(43)
        initial = store.tip
        pristine = files(first)
        copy = store.clone(first)
        require(check(copy) == witness and rows(copy) == before and files(copy) == files(root), 'restore')
        with dbfile(copy,C,True) as db:
            try:
                db.execute("INSERT INTO review_events VALUES('probe',1,3,'ACCEPTED','{}')")
            except sqlite3.OperationalError as err:
                require('rei_fixed_review_v' in str(err), 'wrong writer guard')
            else:
                raise AssertionError('unregistered review writer')
            finally:
                db.rollback()
            # Isolated negative control. A no-op UPDATE probes whether C itself fences legacy writes.
            try:
                changed = db.execute('UPDATE text_change_sets SET status=status').rowcount
                require(changed == 2, 'unexpected legacy writer surface')
            finally:
                db.rollback()
        require(rows(copy) == before, 'probe mutated data')
        run(copy, 'foreign')
        print('restored', flush=True)
        # Same-location C control as R118. Retain real owner pair, independent records and all originals.
        store.dirty()
        reject(lambda: store.clone(first, rollback=True), 'stale or pending')
        (root / C).rename(lab / 'prior.db')
        shutil.copyfile(first / C, root / C)
        require(files(root) == files(first) and rows(root) == before, 'same owner copy')
        run(root,'read')
        offline(root)
        require(check(root) == witness, 'read consequences')
        run(root,'stop')
        offline(root)
        require(check(root,True) == witness, 'stop consequences')
        new = files(root)
        past = {k:v for k,v in pristine.items() if k not in DBS}
        require(all(new.get(k) == v for k,v in past.items()), 'lost original evidence')
        additions = set(new) - set(pristine)
        stops = {k[:-5] for k in additions if k.startswith('independent/root-') and k.endswith('.done')}
        require(len(stops) == 2 and all(k+'.pending' in additions for k in stops)
                and len([k for k in additions if k.startswith('independent/review-')]) == 1
                and len(additions) == 5 and fixtures.read(root,S,
                    'SELECT state,stop_version FROM delegation_parent_roots') == [('CLOSED',1)]*2,
                'stop proof')
        store.expect(root, new)
        latest = store.capture(43)
        reject(lambda: store.clone(first,rollback=True), 'stale or pending')
        reject(lambda: store.clone(latest,candidate=first), 'restore mismatch')
        damaged = lab / 'damaged'
        duplicate(latest,damaged)
        (damaged/'independent/ownership-v1').rename(lab/'retained-proof')
        reject(lambda: store.clone(latest,candidate=damaged), 'owner history')
        back = store.clone(latest, rollback=True)
        require(rows(root) == rows(back) and files(root) == files(back) and check(back,True) == witness,
                'latest point')
        final = rows(root)
        require(not before[C,'review_events'][1] - final[C,'review_events'][1] and
                final[C,'review_events'][1].total() == before[C,'review_events'][1].total()+1,
                'exactly one cancellation')
        for table in ('external_reviews','text_change_sets','tool_approvals','review_jobs'):
            require(final[C,table] == before[C,table], table)
        for table in ('delegation_operations','delegation_parent_usage','delegation_grant_debits'):
            require(final[S,table] == before[S,table], table)
        last = store.tip
        store.dirty()
        (root / C).rename(lab / 'latest.db')
        shutil.copyfile(back / C,root / C)
        require(files(root) == files(back), 'same current installation')
        run(root,'stopped')
        offline(root)
        now = rows(root)
        require(check(root,True) == witness and now == final, 'latest inquiry')
        require(files(first) == pristine and files(latest) == new and
                {k:v for k,v in files(root).items() if k not in DBS} ==
                {k:v for k,v in new.items() if k not in DBS}, 'retained media')
        # Close again after the real owner's query. Only a still-live supervisor can seal the copy.
        store.expect(root, files(root))
        sealed = store.capture(43)
        reject(lambda: store.recover(sealed), 'no independent closure')
        store.withdraw(sealed)
        reject(lambda: store.recover(first), 'no sealed point')
        island = store.recover(sealed)
        require(rows(island) == final and check(island,True) == witness, 'sealed recovery')
        require(files(island) == new, 'sealed inventory changed')
        return dict(closure=store.tip, verified=diagnostic['metrics']['verifiedChangeBindings'],
                    seedEntries=len(pristine), seedInventory=digest(encode(pristine)),
                    recoveredInventory=digest(encode(files(island))), stale='HOLD', foreign='HOLD',
                    locks=len(DBS), unguarded=changed, stops=len(stops), added=len(additions),
                    eventCounts=[x[C,'review_events'][1].total() for x in (before,final)],
                    pair=witness, first=initial, latest=last, inventory=digest(encode(files(back))),
                    media=len(files(back)), tables=len(final), comparison=comparison)


if __name__ == '__main__':
    print(examine())
