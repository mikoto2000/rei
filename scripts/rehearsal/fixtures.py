"""Seed only owned test databases, using their actual versioned DDL and writer."""
import json
from pathlib import Path
import shutil
import uuid

from custody import C, M, S, DBS, dbfile, digest, files, offline, require
from peer import CURRENT, empty, peer

X = 'plan-' + 'a' * 64
Y = 'plan-' + 'b' * 64
OP = '11111111-1111-1111-1111-111111111111'
OTHER = '22222222-2222-2222-2222-222222222222'


def read(root, table, query):
    with dbfile(root, table) as db:
        return db.execute(query).fetchall()


def sql(root, version, *commands):
    # Same StorageDatabase transaction and connection capabilities as that historical peer.
    lines = [' '.join(line.splitlines()) for line in commands]
    peer(root, version, 'seed', lines)
    offline(root)


def cwrite(root, name, *commands):
    with dbfile(root, name, True) as db, db:
        db.execute('PRAGMA foreign_keys=ON')
        for cmd in commands:
            db.execute(cmd)


def report(root, generation):
    # 9-A requires a separate sealed, private, sidecar-free image.
    before = files(root)
    area = empty(root.parent, uuid.uuid4().hex)
    dest = area / 'export'
    dest.mkdir()
    for path in DBS:
        shutil.copyfile(root / path, dest / Path(path).name)
    shutil.copytree(root / 'delegation-witnesses', dest / 'delegation-witnesses')
    result = json.loads(peer(area, CURRENT, str(generation), main='subagent.inventory.InventoryPeer'))
    require(files(root) == before, 'export modified original')
    return result


def actor(root):
    (root / 'control.json').write_text(json.dumps({
        'id': 'synthetic-A', 'account': 'x1', 'registration': 7, 'scope': X,
        'alternate': ['x2', 8, X], 'unverified': Y,
        'people': [['A', 'reviewer'], ['B', 'reviewer']], 'release': 'HOLD',
        'provider': 'no-runtime', 'revision': 3}, sort_keys=True))
    (root / 'protected/artifact').write_bytes(b'fixed artifact')
    (root / 'protected/response').write_bytes(b'fixed response')
    (root / 'protected/snapshot').write_bytes(b'fixed document')


def old(root, version):
    peer(root, version, 'legacy')
    offline(root)
    cwrite(root, C, "UPDATE tool_approvals SET status='APPROVED' WHERE status='PENDING'")
    require(read(root, C, "SELECT status FROM tool_approvals") == [('APPROVED',)], 'approval')
    require(read(root, C, "SELECT id,project,session,run,agent FROM external_reviews")
            == [('old-review', 'project', 'session', 'run', 'codex')], 'old history')
    require(json.loads(read(root, M, 'SELECT snapshot FROM subagent_checkpoints')[0][0])['status']
            == 'CANCELLED', 'child')


def dispatch(root, version):
    sql(root, version, f"INSERT INTO delegation_dispatch_routes VALUES('{X}','LEGACY')",
        f"INSERT INTO delegation_exposure VALUES('{X}',1,0)",
        decision('paid'), attempt('paid', 'plan', X),
        f"INSERT INTO delegation_operations VALUES('{OP}','paid',1,1,'d',1,'TERMINAL','result',29,NULL)")
    mark(root, 'legacy', 'legacy')


def mark(root, key, body, directory='delegation-witnesses'):
    target = root / directory / X
    target.mkdir(parents=True, exist_ok=True)
    (target / key).write_text(body)


def decision(key):
    return f"INSERT INTO delegation_decisions VALUES('approval-{key}','{key}','ATTEMPT')"


def attempt(key, plan, payer=X, grant=False, generation=7):
    grant_fields = "'L','act',NULL" if grant else f"NULL,NULL,'approval-{key}'"
    return f"""INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,
    plan_ref,snapshot_ref,snapshot_digest,profile_revision,registration,model,exposure_scope,deadline,
    payload_digests,binding_digest,grant_lineage,activation,approval,approval_consumed,state,epoch)
    VALUES('{key}','project','session','A','{key}','digest','{plan}','doc','{digest(b"fixed document")}',
    'r1','x{generation-6}-generation-{generation}','model','{payer}',1700000001000,'[]','binding',
    {grant_fields},1,'UNKNOWN',1)"""


def runtime(root, version):
    peer(root, version, 'claim')
    offline(root)
    entries = read(root, S, """SELECT a.admission,a.id,o.id FROM delegation_attempts a
            JOIN delegation_operations o ON o.attempt_id=a.id WHERE o.state='POSSIBLE'
            AND a.approval_consumed=1 ORDER BY a.admission""")
    require([e[0] for e in entries] == ['known', 'missing'], 'claim')
    (_, owned, op), (_, pending, _) = entries
    sample = {
        32: f"INSERT INTO delegation_app_sessions(operation,instance,stage,observed_tokens) VALUES('{op}','worker','LAUNCH',17)",
        33: f"INSERT INTO delegation_copilot_sessions(operation,instance,session,client_turn,stage,observed_tokens) VALUES('{op}','worker','s','t','LAUNCH',17)",
        34: f"INSERT INTO delegation_cli_processes(operation,instance,subtotal) VALUES('{op}','worker',17)",
        35: f"INSERT INTO delegation_claude_processes(operation,instance,subtotal) VALUES('{op}','worker',17)"}
    sql(root, version, sample[version])
    (root / 'independent/stop').write_text(owned)
    require(read(root, S, 'SELECT state FROM delegation_attempts ORDER BY admission')
            == [('UNKNOWN',), ('ACTIVE',)], 'unconfirmed')
    for _, _, operation in entries:
        mark(root, 'op-' + operation, 'issued')


def legacy_grant(root, version, mode):
    commands = ["INSERT INTO delegation_decisions VALUES('d','L','GRANT')"]
    if mode != 'decision':
        commands += ["INSERT INTO delegation_grants VALUES('L','binding','d',2,3,1700000300000,1)",
                     "INSERT INTO delegation_grant_requests VALUES('L','project','session','A','alias','rev','binding','run','boot',1700000300000)"]
    if mode in ('known', 'many'):
        body = b'fixed document'
        commands.append(f"INSERT INTO delegation_snapshots VALUES('doc','project','session','A','{digest(body)}',{len(body)},x'{body.hex()}')")
        for n, payer in enumerate([X, Y] if mode == 'many' else [X]):
            key = 'used' + str(n)
            op = [OP, OTHER][n]
            commands += [f"INSERT INTO delegation_exposure VALUES('{payer}',2,0)",
                         attempt(key, 'plan', payer, True),
                         f"INSERT INTO delegation_grant_debits VALUES('{key}','L','act')",
                         f"INSERT INTO delegation_protected_attempts VALUES('{key}','doc')",
                         f"INSERT INTO delegation_shell_activations VALUES('{key}','boot','run{n}','agent','profile','approval{n}',NULL,2,1)",
                         f"INSERT INTO delegation_operations VALUES('{op}','{key}',1,1,'d',1,'POSSIBLE',NULL,NULL,NULL)",
                         f"INSERT INTO delegation_operations VALUES('ended-{n}','{key}',2,1,'d',2,'TERMINAL','raw',17,NULL)"]
    if mode == 'known':
        commands += [attempt('pending','plan', X, True).replace("'UNKNOWN'", "'READY'")
                     .replace("'act'", "'unspent'").replace(",1,'READY'",",0,'READY'"),
                     "INSERT INTO delegation_protected_attempts VALUES('pending','doc')",
                     "INSERT INTO delegation_shell_activations VALUES('pending','boot','reserved','agent','profile','approval-pending',NULL,1,1)"]
    sql(root, version, *commands)


def earlier_payer(root):
    # Pre-binding installations already carried a managed scope in W.
    prior = root / 'delegation-witnesses' / ('copilot-' + '1' * 64)
    prior.mkdir()
    (prior / 'managed').write_text('old-installation')
    subscription = root / 'delegation-witnesses' / 'anthropic-api-shared'
    subscription.mkdir()
    (subscription / 'legacy').write_text('legacy')


def identities(root, version):
    earlier_payer(root)
    (root / '.local-owners').write_bytes(b'rei.local-owners/v1\n' + digest(b'reviewer').encode() + b'\nreviewer\n')
    (root / 'definitions.yml').write_text('id: reviewer\nlegacy: reviewer\n')
    (root / 'independent/payers').write_text('copilot=org-before,org-after\nclaude=subscription,api:unverified')
    sql(root, version, f"INSERT INTO delegation_exposure VALUES('{X}',1,1)",
        decision('first'), decision('second'), attempt('first', 'plan'), attempt('second', 'plan', generation=8),
        f"INSERT INTO delegation_operations VALUES('{OP}','first',1,1,'d',1,'POSSIBLE',NULL,NULL,NULL)",
        f"INSERT INTO delegation_grant_books VALUES('{X}',0,2)",
        *[f"""INSERT INTO delegation_grant_authorities(lineage,purpose,scope,project,session,principal,state)
        VALUES('L{n}','use{n}','{X}','project','session','A','LEGACY_UNRESOLVED')""" for n in (1, 2)],
        *[f"INSERT INTO delegation_grant_aliases VALUES('project','session','A','{name}','L{n}')"
          for n, name in [(1, 'old'), (1, 'alternate'), (2, 'other')]])


def protected(root, version):
    payload = b'fixed document'
    sql(root, version, f"INSERT INTO delegation_exposure VALUES('{X}',1,0)",
        decision('held'), attempt('held', 'plan'),
        f"INSERT INTO delegation_snapshots VALUES('doc','project','session','A','{digest(payload)}',{len(payload)},x'{payload.hex()}')",
        "INSERT INTO delegation_protected_attempts VALUES('held','doc')",
        f"INSERT INTO delegation_operations VALUES('{OP}','held',1,1,'d',1,'TERMINAL','response',7,NULL)")
    (root / 'independent/child').write_text('stopped-no-execution')


def witness(root, version):
    dispatch(root, version)
    if version == 33:
        earlier_payer(root)
    mark(root, 'legacy', 'legacy', 'site/.storage/plan-route-witnesses')
    mark(root, 'op-' + OTHER, 'issued')


def grants_restored(root, mode):
    expected = X if mode == 'known' else '*'
    require(read(root, S, 'SELECT lineage,state,scope,principal FROM delegation_grant_authorities')
            == [('L', 'LEGACY_UNRESOLVED', expected, '' if mode == 'decision' else 'A')], 'legacy owner')
    for table in ('versions','history','uses','applications','reviews'):
        require(not read(root,S,'SELECT * FROM delegation_grant_' + table), 'invented grant')
    if mode == 'known':
        require(read(root, S, """SELECT a.id,s.reserved FROM delegation_attempts a
            JOIN delegation_shell_activations s ON a.id=s.attempt WHERE a.state='READY'
            AND NOT EXISTS (SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id)""")
            == [('pending',1)], 'lost reservation')
    if mode != 'decision':
        require(read(root, S, 'SELECT name,lineage FROM delegation_grant_aliases') == [('alias','L')], 'alias')
        require(read(root, S, 'SELECT revoked FROM delegation_grants') == [(1,)], 'revocation')
