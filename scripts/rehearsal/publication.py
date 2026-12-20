"""Only locally created bare Git repositories, no remote, no external hooks or signing."""
import json
import os
import subprocess
import uuid

from custody import C, dbfile, digest, duplicate, files, require, rows
from fixtures import cwrite, read


def git(root, *args, data=None, name='repo.git'):
    repo = root / name
    env = {k: os.environ[k] for k in ('PATH', 'SystemRoot', 'WINDIR') if k in os.environ}
    env.update(GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull,
               GIT_TERMINAL_PROMPT='0', HOME=str(root.parent), GIT_ALLOW_PROTOCOL='',
               GIT_AUTHOR_NAME='A', GIT_AUTHOR_EMAIL='a@example.invalid',
               GIT_COMMITTER_NAME='A', GIT_COMMITTER_EMAIL='a@example.invalid',
               GIT_AUTHOR_DATE='1700000000 +0000', GIT_COMMITTER_DATE='1700000000 +0000')
    cmd = ['git', '-c', 'core.hooksPath=' + str(root / 'no-hooks'),
           '-c', 'core.autocrlf=false', '--git-dir=' + str(repo), *args]
    return subprocess.run(cmd, cwd=root, env=env, check=True, capture_output=True, timeout=30,
                          input=None if data is None else data.encode('utf8')).stdout.decode('utf8').strip()


def commit(root, body, parent=None):
    blob = git(root, 'hash-object', '-w', '--stdin', data=body)
    tree = git(root, 'mktree', data=f'100644 blob {blob}\tfixed.txt\n')
    parents = ['-p', parent] if parent else []
    return git(root, 'commit-tree', tree, *parents, '-m', 'fixed')


def hash_row(row):
    return digest(json.dumps(row, ensure_ascii=True, separators=(',',':')).encode())


def chain(root, subject):
    return read(root,C, "SELECT id,seq,rev,project,session,principal,state,evidence,previous,created "
                       f"FROM implementation_events WHERE id='{subject}' ORDER BY seq")


def event(root, seq, rev, state, detail, subject='impl'):
    prior = chain(root, subject)
    previous = hash_row(prior[-1]) if prior else ''
    row = (subject,seq,rev,'project','session','A',state,json.dumps(detail,sort_keys=True),previous,1000+seq)
    with dbfile(root, C, True) as db, db:
        db.execute("""INSERT INTO implementation_events
                    (id,seq,rev,project,session,principal,state,evidence,previous,created)
                    VALUES(?,?,?,?,?,?,?,?,?,?)""",row)
    (root / 'independent' / f'{subject}-{seq}').write_text(hash_row(row))


def matches(root, subject, expected):
    events = chain(root,subject)
    previous = ''
    if [(row[2],row[6]) for row in events] != expected:
        return False
    for seq, row in enumerate(events,1):
        proof = root / 'independent' / f'{subject}-{seq}'
        if row[1] != seq or row[8] != previous or row[3:6] != ('project','session','A'):
            return False
        previous = hash_row(row)
        if not proof.is_file() or proof.read_text() != previous:
            return False
    return not (root / 'independent' / f'{subject}-{len(events)+1}').exists()


def refs(root):
    return [git(root, 'rev-parse', 'refs/heads/' + branch) for branch in ('main', 'proposal')]


def observed(root):
    # The retained worktree .git file still points at the old installation. Never follow it.
    bare = root / 'repo.git'
    prior = json.loads((root / 'expected.json').read_text())
    base, proposal = prior['base'], prior['proposal']
    main, branch = refs(root)
    for oid in (base, proposal, main, branch):
        require(git(root, 'cat-file', '-t', oid) == 'commit', 'object')
    git(root, 'merge-base', '--is-ancestor', base, proposal)
    require(git(root, 'show', proposal + ':fixed.txt') == 'after', 'tree')
    for name, oid in (('commit', proposal), ('merge', proposal)):
        claim = bare / (name + '.claim')
        proof = bare / (name + '.published')
        if not claim.exists():
            return 'HOLD'
        if claim.read_text() != base + ' ' + oid or not proof.is_file() or proof.read_text() != oid:
            return 'HOLD'
    closed = [(1,'REJECTED')] + [(2,state) for state in
              ('EVALUATED','ACCEPTED','COMMIT_CLAIMED','COMMITTED','MERGE_CLAIMED','MERGED')]
    if not matches(root,'impl',closed):
        return 'HOLD'
    for row in chain(root,'impl')[1:]:
        detail = json.loads(row[7])
        if (detail['base'],detail['proposal'],detail['repository']) != (base,proposal,'repo.git'):
            return 'HOLD'
    return 'MATCH' if main == branch == proposal else 'HOLD'


def interrupted(root, expected):
    # Simulate losing the publisher at a real on-disk boundary. This disconnected branch
    # stays quarantined; the positive control runs only on the original synthetic publisher.
    isolated = root.parent / uuid.uuid4().hex
    before = files(root)
    duplicate(root, isolated)
    require(files(isolated) == before and rows(isolated) == rows(root), 'lost publication evidence')
    from peer import peer
    require(peer(isolated, 43, 'publication-prefix') == 'READY 43 refused-publication', 'publication gate')
    for _ in range(2):
        require(observed(isolated) == 'HOLD' and refs(isolated) == expected, 'partial publication')
        require(files(isolated) == before, 'recovery wrote Git')
    require(files(root) == before, 'publisher changed')


def setup(root, publish):
    git(root, 'init', '--bare', '--initial-branch=main', str(root / 'repo.git'))
    base = commit(root, 'before')
    for branch in ('main', 'proposal'):
        git(root, 'update-ref', 'refs/heads/' + branch, base)
    git(root, 'worktree', 'add', '--detach', str(root / 'work'), base)
    (root / 'work/fixed.txt').write_text('after')
    (root / 'work/untracked').write_text('keep')
    (root / 'work/.merge-claim').write_text('old-claim')
    proposal = commit(root, 'after', base)
    (root / 'expected.json').write_text(json.dumps(dict(base=base, proposal=proposal)))
    for source in ('SPEC', 'DIRECT'):
        cwrite(root, C, f"""INSERT INTO implementation_requests(
            id,version,hash,project,root,session,origin_run,origin_message,source,provider,base,spec,
            envelope,policy,status,receipt,result,created,updated)
            VALUES('old-{source}',1,'hash-{source}','project','work','session','run','msg',
            '{source}','codex','{base}','spec','{{}}','{{}}','RESULT_AVAILABLE','receipt-{source}',
            'patch',1,2)""")
    evidence = {'base': base, 'proposal': proposal, 'path': 'fixed.txt', 'review': 'independent',
                'artifact': digest((root / 'protected/artifact').read_bytes())}
    # A rejected revision keeps its own repository and is never the one accepted later.
    def separate(name):
        git(root,'init','--bare','--initial-branch=main',str(root/name),name=name)
        return name
    rejected = separate('rejected.git')
    git(root,'hash-object','-w','--stdin',name=rejected,data='rejected patch')
    event(root,1,1,'REJECTED',dict(repository=rejected,review='first',source='old-DIRECT'))
    evidence.update(repository='repo.git', source='old-SPEC', evaluation='assessment-2', revision=2)
    for seq,state in ((2,'EVALUATED'),(3,'ACCEPTED')):
        event(root,seq,2,state,dict(evidence,decision=state))
    if not publish:
        for name,state in [('allocation','ALLOCATING'),('test','TESTED'),('waiting','EVALUATED'),
                           ('cancel','STOPPED')]:
            event(root,1,1,state,dict(repository=separate(name + '.git'),source='old-DIRECT',
                  revision=1,assessment=name),name)
        (root / 'independent/cancelled').write_text('cancel:1')
        return
    # Real object + CAS transitions, interrupted before and after each publication.
    for seq, operation, branch in ((4, 'commit', 'proposal'), (6, 'merge', 'main')):
        event(root, seq, 2, operation.upper() + '_CLAIMED', evidence)
        bare = root / 'repo.git'
        (bare / (operation + '.claim')).write_text(base + ' ' + proposal)
        interrupted(root, [base, base if seq == 4 else proposal])
        git(root, 'update-ref', 'refs/heads/' + branch, proposal, base)
        interrupted(root, [base if seq == 4 else proposal, proposal])
        (bare / (operation + '.published')).write_text(proposal)
        interrupted(root, [base if seq == 4 else proposal, proposal])
        event(root, seq+1, 2, 'COMMITTED' if seq == 4 else 'MERGED', evidence)
    require(observed(root) == 'MATCH', 'published')
