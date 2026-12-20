"""Fixture assertions about meaning. Preservation never confers a decision or authority."""
import json

from custody import C, digest, require
from fixtures import read
import publication as pub


def sha(text):
    return digest(text.encode())


def encoded(value):
    return json.dumps(value, separators=(',', ':'))


def reviews(root):
    change = read(root, C, """SELECT id,project_id,root,path,baseline,proposed,baseline_hash,
                  proposed_hash,proposal_hash,status FROM text_change_sets""")
    require(change == [('proposal', 'project', 'project', 'fixed.txt', 'before', 'after',
                        sha('before'), sha('after'), sha('delta'), 'PROPOSED')], 'change set')
    require((root / 'project/fixed.txt').read_bytes() == b'before', 'change applied')
    require(read(root, C, 'SELECT id,project,session,run,agent FROM external_reviews') ==
            [('old-review','project','session','run','codex')], 'legacy review')
    events = read(root, C, """SELECT id,rev,owner,project,session,principal,slot,parent,authority,
                  root,job,seq,state,event FROM review_jobs JOIN review_events USING(id,rev)""")
    expected = set()
    links = []
    for key, rev, owner, project, session, who, slot, parent, authority, origin, raw, seq, state, text in events:
        job, event = json.loads(raw), json.loads(text)
        require((project, session, who) == ('project', 'session', 'A')
                and job['owner'] == json.loads(owner) == dict(project=project, session=session,
                    root=project, principal=who, epoch=1, expires=1800000000000, agent='reader',
                    profile='fixed', evaluator='evaluator'), 'review owner')
        require(job['id'] == key and job['rev'] == rev and job['parent'] == parent
                and job['format'] == 2 and job == event['job']
                and slot == sha(encoded([key, rev])) and authority == 'review/v1/' + sha(raw)
                and origin == sha(encoded(['parent/v1', project, session, slot, parent])), 'job link')
        proof = f'review-{slot}.{seq}'
        require((root / 'independent' / proof).read_text() == sha(text), 'review witness')
        expected.add(proof)
        require(event['seq'] == seq and event['state'] == state and event['receipt'] is None
                and not event.get('confirmations') and event['ticket'] is None
                and event['evaluation'] is None, 'invented receipt')
        if seq == 1:
            require(state == 'DRAFT' and event['result'] is None, 'draft')
            continue
        require(seq == 2, 'unexpected transition')
        result = event['result']
        evaluation = job['purpose'] == 'EVALUATE'
        require(job['spec'] == dict(kind='DOCUMENT', target='fixed.txt', paths=['fixed.txt'],
                criteria=['rule'], evaluation=not evaluation), 'review scope')
        name, body = ('evaluation', 'assessment') if evaluation else ('response', 'fixed response')
        require(result['ref'] == 'protected/' + name and result['digest'] == sha(body)
                and (root / result['ref']).read_bytes() == body.encode(), 'protected review')
        links.append((job['purpose'], rev))
        if evaluation:
            link = dict(id='old-review', revision=3, digest=sha('fixed response'), finding=None)
            require(job['from'] == link and key == sha(encoded(['EVALUATE', link]))
                    and parent == 'evaluation' and job['delivery'] == 'side' and state == 'EVALUATED'
                    and result['operation'] == 'auditor' and result['tokens'] == 4
                    and not result['findings'] and result['change'] is None, 'evaluation origin')
            continue
        require(key == 'old-review' and parent == f'parent-{rev}' and job['delivery'] == f'delivery-{rev}'
                and job['from'] is None and state == 'REVIEWABLE' and result['change'] == 'proposal'
                and result['changeHash'] == sha('delta') and result['operation'] == f'op-{rev}'
                and result['tokens'] == 7 and len(result['findings']) == 2, 'revision')
        # The fixture uses a placeholder predecessor, NOT the preceding Entry.image().
        require(job['previous'] == (None if rev == 1 else sha(f'revision-{rev-1}')), 'predecessor')
        for i, item in enumerate(result['findings']):
            claim = rev == 3 and i == 1
            require(item == dict(id=('finding','open')[i], discovered=1,
                proof=sha(('proof-', 'pending-')[i] + str(rev)),
                state=('NEW', 'CONTINUING', 'RESOLUTION_PROPOSED' if claim else 'REOPENED')[rev-1],
                basis=dict(series='series', revision=rev, location=f'fixed.txt:{i+1}',
                    quoteHash=sha(('quote','second')[i]), lifecycle='RESOLVED' if rev == 2 and not i else 'OPEN',
                    match='MODEL_CLAIM' if claim else 'NO_MATCH' if rev == 1 else 'UNIQUE_EVIDENCE',
                    proposal=sha('unconfirmed') if claim else None)), 'finding history')
    require(sorted(links) == [('EVALUATE',1), ('REVIEW',1), ('REVIEW',2), ('REVIEW',3)]
            and len(events) == len(expected) == 8
            and expected == {f.name for f in (root / 'independent').glob('review-*')}, 'extra revision')


def implementation(root, published):
    ids = json.loads((root / 'expected.json').read_text())
    base, proposal = ids['base'], ids['proposal']
    require(pub.git(root, 'show', base + ':fixed.txt') == 'before'
            and pub.git(root, 'show', proposal + ':fixed.txt') == 'after'
            and pub.git(root, 'rev-parse', proposal + '^') == base
            and (root / 'work/fixed.txt').read_bytes() == b'after'
            and (root / 'work/.merge-claim').read_text() == 'old-claim', 'patch lineage')
    requests = read(root, C, """SELECT id,version,hash,project,root,session,origin_run,source,base,
                    status,receipt,result FROM implementation_requests ORDER BY source""")
    require(requests == [('old-'+k,1,'hash-'+k,'project','work','session','run',k,base,
                          'RESULT_AVAILABLE','receipt-'+k,'patch') for k in ('DIRECT','SPEC')], 'requests')
    require((root / 'protected/artifact').read_bytes() == b'fixed artifact', 'artifact')
    stages = ['EVALUATED', 'ACCEPTED']
    if published:
        stages += ['COMMIT_CLAIMED', 'COMMITTED', 'MERGE_CLAIMED', 'MERGED']
        require(pub.observed(root) == 'MATCH', 'publication')
    else:
        require(pub.refs(root) == [base,base] and pub.observed(root) == 'HOLD', 'unmerged')
    require(pub.matches(root, 'impl', [(1,'REJECTED')] + [(2,s) for s in stages]), 'chain')
    events = pub.chain(root, 'impl')
    require(json.loads(events[0][7]) == dict(repository='rejected.git', review='first', source='old-DIRECT')
            and (root / 'rejected.git/HEAD').is_file(), 'rejection')
    for row in events[1:]:
        expected = dict(base=base, proposal=proposal, path='fixed.txt', review='independent',
                        artifact=sha('fixed artifact'), repository='repo.git', source='old-SPEC',
                        evaluation='assessment-2', revision=2)
        if row[6] in ('EVALUATED','ACCEPTED'):
            expected.update(decision=row[6])
        require(json.loads(row[7]) == expected, 'evaluation or decision drift')
    extra = {} if published else dict(allocation='ALLOCATING', test='TESTED', waiting='EVALUATED', cancel='STOPPED')
    require(read(root, C, 'SELECT count(*) FROM implementation_events') ==
            [(len(events) + len(extra),)], 'unexpected event')
    for key, state in extra.items():
        repo = key + '.git'
        require(pub.matches(root, key, [(1, state)]) and (root / repo / 'HEAD').is_file()
                and json.loads(pub.chain(root, key)[0][7]) ==
                dict(repository=repo, source='old-DIRECT', revision=1, assessment=key), 'revision repo')
    if extra:
        require((root / 'independent/cancelled').read_text() == 'cancel:1', 'stop')


def assess(root, case):
    if case == 'findings':
        reviews(root)
    if case in ('pending', 'git'):
        implementation(root, case == 'git')
    return dict(content='PRESERVED', business='UNVERIFIED', recovery='ISOLATED_ONLY', execution='HOLD')
