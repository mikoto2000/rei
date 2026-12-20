"""Expected migration effects for the closed set of laboratory generations."""
from collections import Counter
from datetime import datetime
from hashlib import sha256
from pathlib import Path
import re

from custody import S, C, dbfile, digest, require


def grant_manifest(root):
    # Independently reproduce GrantSchema's SQLite byte framing and row order.
    result = ''
    with dbfile(root, S) as db:
        for suffix in ('grants grant_requests decisions grant_debits attempts operations exposure '
                       'shell_activations verified_plan_routes dispatch_routes protected_attempts '
                       'snapshots preparations budget_actions parent_admissions').split():
            h = sha256()
            count = 0
            for row in db.execute('SELECT * FROM delegation_' + suffix + ' ORDER BY rowid'):
                count += 1
                for value in row:
                    raw = value if isinstance(value, bytes) else str(value).encode()
                    h.update((-1 if value is None else len(raw)).to_bytes(4, 'big', signed=True))
                    if value is not None:
                        h.update(raw)
            result += f'{suffix}={count}/{h.hexdigest()}\n'
    return result


def migrations(old, new, root):
    key = S, 'storage_migrations'
    previous = old[key][1]
    history = new[key][1]
    for records in (previous, history):
        require(Counter(row[:2] for row in records.elements()) ==
                Counter((n, 'COMPLETE') for n in range(1, records.total() + 1)), 'migration sequence')
    start, end = previous.total(), history.total()
    require(28 <= start <= end <= 43, 'unsupported generation')
    group = None
    for v, _, name, at in sorted((history - previous).elements()):
        require(isinstance(name, str) and isinstance(at, str) and at.endswith('Z'), 'migration proof')
        path = Path(name)
        require(path.parent == Path('.storage/backups') and (root / 'site' / path).is_dir(),
                'migration backup')
        try:
            datetime.fromisoformat(at.replace('Z', '+00:00'))
        except ValueError as exc:
            raise ValueError('invalid migration completion') from exc
        if group != (name, at):
            require(group is None, 'unexpected batch split')
            group = name, at
    return start, end


def expected(old, new, root, business):
    start, end = migrations(old, new, root)
    additions = {}
    if start < 31 <= end:
        additions[S, 'delegation_rollout_origin'] = [(1, 0)]
    if start < 37 <= end:
        additions[S, 'delegation_grant_manifest'] = [(37, grant_manifest(root))]
        with dbfile(root, S) as db:
            grant = db.execute("SELECT target FROM delegation_decisions WHERE kind='GRANT'").fetchall()
            if grant:
                require(grant == [('L',)], 'unknown legacy lineage')
                identities = db.execute('SELECT project,session,principal,name,lineage '
                                        'FROM delegation_grant_requests').fetchall()
                require(identities in ([], [('project', 'session', 'A', 'alias', 'L')]), 'legacy alias')
                additions[S, 'delegation_grant_aliases'] = identities
                owner = identities[0][:3] if identities else ('', '', '')
                scopes = db.execute("SELECT DISTINCT exposure_scope FROM delegation_attempts "
                                    "WHERE grant_lineage='L'").fetchall()
                scope = scopes[0][0] if len(scopes) == 1 else '*'
                authority = list(new[S, 'delegation_grant_authorities'][1].elements())
                require(len(authority) == 1 and re.fullmatch('legacy-[0-9A-F]{32}', authority[0][1] or ''),
                        'legacy purpose')
                additions[S, 'delegation_grant_authorities'] = [
                    ('L', authority[0][1], scope, *owner, 0, 'LEGACY_UNRESOLVED', None)]
    if business:
        for table in ('agent_schedule_writer', 'agent_schedule_dot_writer'):
            if (C, table) not in old:
                additions[C, table] = [(1,)]
    legacy = 'state/context/summaries/unmatched.json'
    if start in (41, 42) and end == 43 and (root / 'site' / legacy).is_file():
        additions[S, 'context_selection_legacy'] = [
            (legacy, digest(b'{"throughSequence":7}'), 7, None, 'UNRESOLVED')]
    for key, rows in additions.items():
        if rows:
            require(key in new, 'missing projection ' + key[1])
    for key, (columns, records) in new.items():
        fields, prior = old.get(key, ((), Counter()))
        if key == (S, 'storage_migrations'):
            continue
        if fields and records and fields != columns:
            # Existing populated projections must not silently acquire authority.
            extra = [c for c in columns if c not in fields]
            require(not extra, f'unexpected populated columns {key[1]} {extra}')
        if key in additions or not fields or key[1] in ('sqlite_sequence', 'context_selection_legacy'):
            require(records == prior + Counter(additions.get(key, [])), 'new projection ' + key[1])
