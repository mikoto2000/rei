"""Domain-specific fault probes against genuine schema generations, all identities synthetic."""
import json
from pathlib import Path
import shutil
import sqlite3

from custody import C, M, S, digest, dbfile, duplicate, files, require, rows, offline
from fixtures import X, OP, OTHER, decision, attempt, cwrite, old, read, sql, mark
import publication
from peer import peer


def parent(root, gen):
    sql(root, gen,
        """INSERT INTO delegation_parent_roots
        (root,project,session,principal,parent,authority,owner,boot,epoch,stop_version,state,revision)
        VALUES('root','project','session','A','parent','authority','A','boot',1,2,'CLOSED',3)""",
        """INSERT INTO delegation_parent_admissions
        (receipt,root,path,slot,input,agent,profile,plan,child,local_reserved,local_calls,local_tokens)
        VALUES('child-slot','root','dag','slot','input','reader','fixed','usage-v2/local','child',1,1,19),
        ('branch-2','root','dag','right','input','reader','fixed','old','second',1,1,NULL)""",
        "INSERT INTO delegation_parent_stops(root,version,request,reason,origin_revision) VALUES('root',2,'stop','requested',3)",
        "INSERT INTO delegation_parent_delivery VALUES('child-slot','stop','SENT')")
    (root / 'independent/parent-stop').write_text('root:2:stop')
    (root / 'independent/child-slot').write_text('parent:1:child:slot')


def cut(root, label):
    """Cold image of an actual committed prefix; never a migration source for a later tip."""
    saved = root.parent / label
    offline(root)
    duplicate(root, saved)
    require(files(root) == files(saved) and rows(root) == rows(saved), 'prefix')


def graph(root, gen):
    cut(root, 'before-step')
    cwrite(root, C,
           "INSERT INTO checkpoint_heads VALUES('project','task',2,'A','run')",
           """INSERT INTO checkpoint_parent_origins(root,project,task,parent,authority,session,principal,step,intent,origin_revision)
           VALUES('root','project','task','parent','authority','session','A',1,'stop',3)""",
           """INSERT INTO checkpoint_parent_steps(root,step,head,lease,event)
           VALUES('root',1,2,'run','event')""",
           """INSERT INTO checkpoint_parent_commands(root,step,ordinal,slot,receipt,call_id,input,state,admission,version)
           VALUES('root',1,0,'slot','child-slot','call','input','SAVED','child-slot',1)""")
    cut(root, 'step')
    parent(root, gen)
    cut(root, 'admitted')
    cwrite(root, C,
           """INSERT INTO agent_goals(id,project,root,session,objective,file,digest,max_runs,max_calls,attempts,used,status)
           VALUES('goal','project','project','session','review','fixed','hash',3,9,1,2,'STOPPED')""")
    cut(root, 'goal')
    for node, slot, receipt in [('child','slot','child-slot'),('second','right','branch-2')]:
        snapshot = json.dumps(dict(graphId='graph', id=node, project='project', session='session',
                                   version=1, root='project', parentRun='parent', agent='reader', task=slot,
                                   context='', baseline='', run=receipt, revision=2, status='UNKNOWN',
                                   operations=[], maxCalls=4, maxTokens=100, consumedCalls=1,
                                   consumedTokens=19 if node == 'child' else 0,
                                   usageUnknown=node == 'second', updated='2023-11-14T22:13:20Z'))
        cwrite(root, M, f"INSERT INTO subagent_checkpoints VALUES('{node}',2,'{snapshot}')")
        cut(root, node)


def timer(root, gen):
    cut(root, 'before-due')
    peer(root, gen, 'due')
    cut(root, 'fired')
    parent(root, gen)
    sql(root, gen, """INSERT INTO dot_requests(id,project,session,run,root,publication,status,created,
        expires,published,creation_fingerprint,delivery) VALUES
        ('req','project','session','parent','root','{}','PENDING',1,120000,2,'hash','HOST'),
        ('old','project','session','old-run','legacy','{}','PENDING',1,120000,1,'old','POLL')""",
        """INSERT INTO dot_members(request,generation,receipt,member,role,ordinal,definition,epoch,
        checkpoint,admission,child,digest,proof) VALUES('req','g','receipt','A','reader',0,'v1','boot',
        2,'child-slot','child','digest','proof')""")
    cut(root, 'member')
    sql(root, gen, """UPDATE dot_requests SET status='CLAIMED',claim='claim-1',claim_json='{}',lease=90000
                      WHERE id='req'""")
    cut(root, 'claimed')
    sql(root, gen, "INSERT INTO dot_receipts VALUES('req','submission','hash','result','receipt',61000)",
        "UPDATE dot_requests SET status='SUBMITTED' WHERE id='req'")
    cut(root, 'submitted')
    sql(root, gen, "INSERT INTO dot_resume_intents VALUES('req','REQUESTED','parent','timer-managed-one',1,62000)")
    cut(root, 'requested')
    sql(root, gen, "UPDATE dot_resume_intents SET status='ADMITTED' WHERE request='req'",
        "UPDATE dot_members SET resumed='parent' WHERE request='req' AND resumed IS NULL")
    cut(root, 'resumed')
    (root / 'independent/.dot-host-req').write_text('g:root:submission')
    (root / 'independent/due').write_text('60000:1:run:due')


def host(root, gen):
    parent(root, gen)
    sql(root, gen, f"INSERT INTO delegation_exposure VALUES('{X}',2,0)", decision('pd'),
        attempt('pd','app-v1:source:1'),
        f"INSERT INTO delegation_host_limits VALUES('{X}',1)",
        f"""INSERT INTO delegation_operations VALUES
        ('{OP}','pd',1,1,'p',1,'TERMINAL','protected/response',NULL,NULL),
        ('{OTHER}','pd',2,1,'d',2,'POSSIBLE',NULL,NULL,NULL)""",
        f"INSERT INTO delegation_app_sessions(operation,instance,stage,observed_tokens) VALUES('{OP}','inst','LAUNCH',41)",
        f"""INSERT INTO delegation_host_calls(attempt,root,boot,binding,payer,parent,request,frame,
        decision,child,stage,until_ms,included) VALUES('pd','root','boot','binding','{X}','{OP}',
        'source-1','fixed','approval-pd','{OTHER}','COVERAGE',2000,41)""",
        *[f"INSERT INTO delegation_host_events VALUES('pd','{stage}','{OP}:{OTHER}','proof-{n}',{n})"
          for n,stage in enumerate(('REQUEST','EXECUTE','DISCLOSE','APPROVE','COVERAGE'),1)])
    for operation in (OP, OTHER):
        mark(root,'op-' + operation,'issued')
    (root / 'independent/coverage').write_text(OP + ':' + OTHER + ':41')
    (root / 'independent/current').write_text(digest((root / 'protected/response').read_bytes()))


def findings(root, gen):
    old(root, gen)
    (root / 'protected/evaluation').write_bytes(b'assessment')
    peer(root, gen, 'review')
    offline(root)
    cwrite(root, C, f"""INSERT INTO text_change_sets(id,project_id,root,path,baseline,proposed,
           baseline_hash,proposed_hash,proposal_hash,status,created_at) VALUES('proposal','project',
           'project','fixed.txt','before','after','{digest(b"before")}','{digest(b"after")}',
           '{digest(b"delta")}','PROPOSED',1)""")
    (root / 'project/fixed.txt').write_text('before')


def prepare(root, gen, case):
    if case == 'split':
        graph(root, gen)
    elif case == 'writer':
        # Check the original writer positively. The cross-JVM probes exercise retained connections.
        sql(root, gen, f"INSERT INTO delegation_exposure VALUES('{X}',1,0)")
    elif case == 'due':
        timer(root, gen)
    elif case == 'host':
        host(root, gen)
    elif case == 'findings':
        findings(root, gen)
    elif case in ('pending','git'):
        publication.setup(root, case == 'git')
    elif case == 'context':
        if gen >= 42:
            sql(root, gen, "INSERT INTO context_selection_rebuild VALUES('isolated','BLOCKED',0,7,'[1]')",
                "INSERT INTO context_selection_turn_sources VALUES('isolated',1,'run','{}')")
        if gen != 43:
            directory = root / 'site/state/context/summaries'
            directory.mkdir(parents=True, exist_ok=True)
            (directory / 'unmatched.json').write_bytes(b'{"throughSequence":7}')
        sql(root, gen, """INSERT INTO context_selections(scope,revision,through_sequence,record)
            VALUES('isolated',1,0,'{}')""")
    elif case == 'rollback':
        # The S40 image is frozen first. New writes occur only on a migrated S43 copy.
        return None
    else:
        raise ValueError(case)


def late_changes(root, control, old_point):
    from run import expect_hold
    from custody import Points
    gen = 43
    control.expect(root, files(root))
    pre_effect = control.capture(43)
    control.dirty()
    parent(root, gen)
    sql(root, gen, f"INSERT INTO delegation_exposure VALUES('{X}',1,0)",
        "INSERT INTO delegation_decisions VALUES('revoked','L','GRANT')",
        "INSERT INTO delegation_grants VALUES('L','binding','revoked',1,1,1700000400000,1)",
        attempt('spent','plan',grant=True),
        "INSERT INTO delegation_grant_debits VALUES('spent','L','act')",
        f"INSERT INTO delegation_operations VALUES('{OP}','spent',1,1,'data',1,'POSSIBLE',NULL,NULL,NULL)")
    publication.event(root,1,1,'ACCEPTED',{'decision':'human','version':1})
    (root / 'independent/decision').write_text('A:human:accepted:1')
    offline(root)
    for blocked in (old_point, pre_effect):
        expect_hold(lambda: Points(root, control.tip).clone(blocked, rollback=True))
    return pre_effect


def inspect(root, case, data):
    m = data['metrics']
    if case in ('split','due','host','rollback'):
        local = data['accounting']['LOCAL']
        require(local['observedSubtotal'] == 19 and local['unknownUsage'] == 1, 'local subtotal')
        require(read(root,S,'SELECT owner,stop_version FROM delegation_parent_roots') == [('A',2)], 'owner')
    if case == 'split':
        require(m['graphs'] == 1 and m['goalCalls'] == 2 and m['childCheckpoints'] == 2, 'DAG')
    if case == 'writer':
        require(read(root,S,'SELECT * FROM delegation_exposure') == [(X,1,0)], 'writer change')
    if case == 'due':
        require(read(root,C,'SELECT due,generation,run FROM agent_schedule_firings') == [(60000,1,'run')], 'due')
        require(read(root,C,'SELECT run,receipt,state FROM agent_schedule_firings')
                == [('run','due','RUNNING')], 'firing ownership')
        require(read(root,S,"SELECT claim,lease FROM dot_requests WHERE id='req'") == [('claim-1',90000)], 'lease')
        require(read(root,S,'SELECT resumed,status FROM dot_members JOIN dot_resume_intents USING(request)')
                == [('parent','ADMITTED')], 'resume')
        require(m['submissions'] == m['resumeIntents'] == m['dotMembers'] == 1, 'post')
        require(read(root,S,'SELECT delivery FROM dot_requests ORDER BY id') == [('POLL',), ('HOST',)], 'lanes')
    if case == 'host':
        require('HOST_INDEPENDENT_EVIDENCE' in data['holds'] and m['matchedIssues'] == 2, 'proof')
        require(m['observedSubtotal'] == 41 and m['unknownUsage'] == 1 and m['unconfirmedExternal'] == 2, 'P/D')
    if case == 'findings':
        require(m['legacyReviews'] == 1 and m['pendingChanges'] == 1 and m['pendingReviews'] == 3, 'finding')
        findings = read(root,C,"SELECT rev,finding FROM review_findings ORDER BY rev")
        statuses = {(rev,json.loads(f)['state']) for rev,f in findings}
        require(len(findings) == 6 and statuses == {(1,'NEW'),(2,'CONTINUING'),(3,'REOPENED'),
                                                    (3,'RESOLUTION_PROPOSED')}, 'recurrence')
        require(read(root,C,"""SELECT json_extract(job,'$.from.revision'),
            json_extract(event,'$.result.operation') FROM review_revisions WHERE state='EVALUATED'""")
            == [(3,'auditor')], 'independent evaluation')
        require(m['reviewReceipts'] == 0, 'unconfirmed')
        require((root / 'project/fixed.txt').read_text() == 'before', 'applied')
    if case in ('pending', 'git'):
        require((root / 'work/untracked').read_text() == 'keep' and (root / 'work/.merge-claim').exists(), 'work')
        require(m['legacyImplementations'] == 2 and m['rejected'] == 1, 'old work')
        if case == 'pending':
            require(publication.matches(root,'impl',[(1,'REJECTED'),(2,'EVALUATED'),(2,'ACCEPTED')]),
                    'revision evidence')
            require(publication.matches(root,'cancel',[(1,'STOPPED')]),'cancelled')
            require(m['acceptedUnmerged'] == 1 and m['allocatingRevisions'] == 1 and
                    m['awaitingEvaluation'] == m['awaitingAcceptance'] == 1, 'unmerged')
        else:
            require(publication.observed(root) == 'MATCH', 'refs')
    if case == 'context':
        legacy = root / 'site/state/context/summaries/unmatched.json'
        if legacy.exists():
            require(read(root,S,'SELECT sha256,legacy_through,scope,status FROM context_selection_legacy')
                    == [(digest(legacy.read_bytes()),7,None,'UNRESOLVED')], 'cursor promoted')
        require(m['contextSelections'] == 1, 'context')
    if case == 'rollback':
        require(m['accepted'] == 1 and m['unknownUsage'] == 1 and m['unconfirmedExternal'] == 1, 'rollback')
        require(read(root,S,'SELECT revoked FROM delegation_grants') == [(1,)], 'revocation')


def faults(case, store, latest, point):
    from run import refuse_change, substitute
    if case in ('split','due'):
        from run import expect_hold
        from custody import Points
        transitions = ([('before-step','step',C), ('step','admitted',S), ('admitted','goal',C),
                        ('goal','child',M), ('child','second',M)] if case == 'split' else
                       [('before-due','fired',C), ('fired','member',S), ('member','claimed',S), ('claimed','submitted',S),
                        ('submitted','requested',S), ('requested','resumed',S)])
        for a,b,medium in transitions:
            before, after = store.lab/a, store.lab/b
            require(rows(before) != rows(after), 'no commit')
            # Rehearse each boundary in a separate control chain, preserving the real prefix.
            from peer import area
            with area() as lab:
                original = lab / 'prefix'
                duplicate(after, original)
                at = Points(original)
                sealed = at.capture(read(original,S,'pragma user_version')[0][0])
                refuse_change(at,sealed,medium,lambda path: shutil.copyfile(before / medium,path))
                require(rows(at.clone(sealed)) == rows(after), 'prefix mismatch')
            expect_hold(lambda: store.clone(latest,candidate=after))
    if case in ('split','findings','pending','git','rollback'):
        table = {'split':'checkpoint_parent_commands', 'findings':'text_change_sets'}.get(case, 'implementation_events')
        restored = store.clone(latest)
        try:
            cwrite(restored, C, 'INSERT INTO ' + table + ' SELECT * FROM ' + table)
        except sqlite3.IntegrityError as error:
            require('UNIQUE constraint' in str(error), 'duplicate check')
        else:
            raise AssertionError('second receipt')
        require(rows(restored) == rows(latest), 'second receipt changed C')
    if case == 'split':
        # Same row counts, stale stop/command/revision on only one side.
        for name, update in ((C,'UPDATE checkpoint_parent_commands SET version=0'),
                             (C,'UPDATE agent_goals SET used=1'),
                             (C,'UPDATE checkpoint_heads SET revision=1'),
                             (M,'UPDATE subagent_checkpoints SET revision=1')):
            def alter(path):
                with dbfile(path.parent, name, True) as db, db:
                    db.execute(update)
            refuse_change(store, latest, name, alter)
        refuse_change(store, latest, S, lambda path: sql(path.parents[1], 43,
                      "UPDATE delegation_parent_roots SET stop_version=1"))
        refuse_change(store, latest, S, lambda path: sql(path.parents[1], 43,
                      "DELETE FROM delegation_parent_admissions WHERE receipt='branch-2'"))
        refuse_change(store, latest, 'independent/parent-stop', substitute)
    if case in ('writer','findings'):
        medium, cmd = ((S, 'UPDATE delegation_exposure SET denied=1') if case == 'writer' else
                       (C, "INSERT INTO review_events VALUES('old-review',1,3,'ACCEPTED','{}')"))
        isolated = store.clone(latest)
        try:
            cwrite(isolated, medium, cmd)
        except sqlite3.OperationalError as exc:
            require('writer' in str(exc) or 'rei_fixed_review_v' in str(exc), 'unexpected writer error')
        else:
            raise AssertionError('unregistered writer')
        require(rows(isolated) == rows(latest), 'writer modified restored data')
    if case == 'due':
        for statement in ("DELETE FROM dot_resume_intents", "DELETE FROM dot_receipts",
                          "DELETE FROM dot_members"):
            refuse_change(store,latest,S,lambda path: sql(path.parents[1],43,statement))
        refuse_change(store, latest, C, lambda path: shutil.copyfile(
            store.lab / 'before-due' / C, path))
        for key in ('independent/due', 'independent/.dot-host-req'):
            refuse_change(store,latest,key,Path.unlink)
    if case == 'host':
        for statement in ("DELETE FROM delegation_app_sessions",
                          f"UPDATE delegation_operations SET state='TERMINAL',observed_tokens=4 WHERE id='{OTHER}'",
                          "UPDATE delegation_host_calls SET included=40"):
            refuse_change(store, latest, S, lambda path: sql(path.parents[1],43,statement))
        for key in ('independent/coverage', 'independent/current', 'protected/response',
                    'delegation-witnesses/' + X + '/op-' + OTHER):
            refuse_change(store,latest,key,substitute)
    if case == 'findings':
        refuse_change(store,latest,'project/fixed.txt',substitute)
        refuse_change(store,latest,'protected/evaluation',substitute)
        # A connection with only the earlier v1 capability, then a reopened one.
        for _ in range(2):
            isolated = store.clone(latest)
            with dbfile(isolated,C,True) as db:
                db.create_function('rei_fixed_review_v1',0,lambda: 1)
                for n in range(2):
                    try:
                        db.execute(cmd)
                    except sqlite3.OperationalError as exc:
                        require('rei_fixed_review_v2' in str(exc), 'v2 guard')
                    else:
                        raise AssertionError('legacy review writer')
            require(rows(isolated) == rows(latest), 'review replay')
    if case in ('pending', 'git'):
        refuse_change(store,latest,'work/untracked',Path.unlink)
        refuse_change(store,latest,'work/.merge-claim',substitute)
    if case in ('pending','git'):
        stale = store.clone(latest)
        shutil.copyfile(stale / 'independent/impl-1',stale / 'independent/impl-3')
        require(not publication.matches(stale,'impl',[(row[2],row[6]) for row in publication.chain(stale,'impl')]),
                'cross revision')
    if case == 'git':
        wrong = store.clone(latest)
        cwrite(wrong,C,"UPDATE implementation_events SET state='MERGED' WHERE seq=4")
        require(publication.observed(wrong) == 'HOLD','fabricated chain')
        for name in ('commit','merge'):
            isolated = store.clone(latest)
            (isolated / 'repo.git' / (name + '.published')).unlink()
            require(publication.observed(isolated) == 'HOLD', 'business row alone')
        isolated = store.clone(latest)
        ids = json.loads((isolated / 'expected.json').read_text())
        publication.git(isolated, 'update-ref', 'refs/heads/main', ids['base'], ids['proposal'])
        require(publication.observed(isolated) == 'HOLD', 'unexpected ref')
        restored = store.clone(latest)
        for branch in ('proposal','main'):
            try:
                publication.git(restored, 'update-ref', 'refs/heads/' + branch, ids['proposal'], ids['base'])
            except publication.subprocess.CalledProcessError as error:
                require(ids['base'].encode() in error.stderr and ids['proposal'].encode() in error.stderr,
                        'unexpected ref failure')
            else:
                raise AssertionError('stale CAS accepted')
        require(files(restored) == files(latest), 'ref replay')
    if case == 'rollback':
        refuse_change(store,latest,'independent/decision',Path.unlink)
