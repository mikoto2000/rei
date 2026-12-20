"""Closed acceptance list. Do not derive expected identities from the run log."""
import json

from custody import require, encode, digest

UNITS = """
test_custody.Custody.test_incomplete_or_rolled_back_authority
test_custody.Custody.test_must_own_all_three_writers
test_custody.Custody.test_no_implicit_rollback
test_custody.Custody.test_no_promotion_on_interrupted_copy
test_custody.Custody.test_restore_checks_independent_tip_and_every_medium
test_history.RestoredHistory.test_receipt_and_publication_guards_on_original_owner
test_loss.Loss.test_no_source_and_no_closure
test_loss.Loss.test_unrecorded_late_stop
test_loss.Loss.test_pending_effect_cannot_be_sealed
test_loss.Loss.test_lost_supervisor_or_rewound_control
test_loss.Loss.test_incomplete_or_unverified_media
test_loss.Loss.test_verified_loss_then_fence
test_evidence.Projection.test_projection_is_closed_to_new_business_records
test_evidence.Projection.test_semantic_mismatch_even_if_copy_intact
test_manifest.Accountability.test_missing_duplicate_and_unexpected
test_manifest.Accountability.test_wrong_boundary_or_product
test_manifest.Accountability.test_material_or_revision_mix
test_manifest.Accountability.test_nonzero_unknown_or_truncated
test_manifest.Accountability.test_incomplete_or_mixed_row
test_manifest.Accountability.test_changed_bytes_and_dependencies
""".split()

BOUNDARIES = [f'BOUNDARY {version} {stage} {verdict}' for version in (40, 43)
              for stage, verdict in [
                  ('COPYING', 'COPYING HOLD/RESTORED'), ('COPIED', 'COPYING HOLD/RESTORED'),
                  ('VERIFIED', 'VERIFIED HOLD/RESTORED'), ('APPLYING', 'APPLYING HOLD/RESTORED'),
                  ('SCHEMA_WRITTEN', 'APPLYING HOLD/RESTORED'), ('ROWS_IMPORTED', 'APPLYING HOLD/RESTORED'),
                  ('COMPLETE', 'COMPLETE HOLD/RESTORED'), ('PAGES_REPACKED', 'FRESH/HOLD')]]
PRODUCT = ['PRODUCT human positive 13 negative 15 operations 2 subtotal 70 MATCH',
           'PRODUCT after-stop positive 10 negative 13 operations 2 subtotal 70 MATCH']
SCENARIOS = [
    'old 28 29 30', 'dispatch 30 31', 'runtime 32 33 34 35', 'witness 31 33',
    'decision 36', 'known 36', 'none 36', 'identities 37',
    'protected 29 30 31 32 33 34 35 36 37 39 40 c2',
    'split 36 37 c2 39 40', 'writer 37 c2 c3 39 40', 'due 39', 'host 40',
    'findings 40', 'pending 40', 'git 43', 'context 41 42 43', 'rollback 40']
CASES = [(n, gen, line.split()[0]) for n, line in enumerate(SCENARIOS, 1) for gen in line.split()[1:]]
CASES.append((7, '36', 'many'))
AXES = dict(content='PRESERVED', business='UNVERIFIED', recovery='ISOLATED_ONLY', execution='HOLD')
TIMES = 'old_backup old_rollback migrate backup restore rollback check'.split()


def case_id(n, gen, case):
    return f'REHEARSAL {n} {gen} {case}'


def expected():
    return sorted(['UNIT ' + name for name in UNITS] + PRODUCT + BOUNDARIES
                  + [case_id(*case) for case in CASES])


def natural(value):
    return type(value) is int and value >= 0


def validate(line):
    if line in PRODUCT + BOUNDARIES or line in ('UNIT ' + name for name in UNITS):
        return line, None
    require(line.startswith('REHEARSAL '), 'unexpected result')
    row = json.loads(line.split(' ', 1)[1])
    require(line == 'REHEARSAL ' + json.dumps(row, sort_keys=True), 'noncanonical result')
    n, gen, case = row['id'], row['origin'], row['case']
    require(natural(n) and (n, gen, case) in CASES, 'unexpected generation')
    keys = set('id origin case before after ledger subtotal unknown external delta result axes'.split() + TIMES)
    if n in (10,12,14,15,16):
        keys.add('replay')
        require(row['replay'] == case, 'missing product replay')
    if n in (17,18):
        keys.update(['loss', 'loss_recovery'])
        require(row['loss'] == 'SEALED_COPY_ONLY' and natural(row['loss_recovery']), 'missing loss')
    require(set(row) == keys and row['axes'] == AXES and row['result'] == 'PASS', 'incomplete case')
    for field in ('before', 'after'):
        sizes = row[field]
        require(set(sizes) == {'S','C','M','W','other'} and all(map(natural, sizes.values()))
                and min(sizes[m] for m in 'SCM') > 0, 'missing sizes')
    require(all(natural(row[t]) for t in TIMES) and encode(row['delta']) == b'[0,0,0]'
            and isinstance(row['ledger'], list) and len(row['ledger']) == 3
            and all(map(natural, row['ledger'])) and natural(row['unknown']) and natural(row['external'])
            and (row['subtotal'] is None or natural(row['subtotal'])), 'incomplete observation')
    return case_id(n, gen, case), {k:row[k] for k in keys - set(TIMES + ['before','after','loss_recovery'])}


def result(lines, identity, environment, code):
    items = [dict(run=identity, line=line, outcome='PASS') for line in lines]
    return dict(run=identity, environment=environment, records=items,
                completion=dict(exit=code, digest=digest(encode(items)), count=len(items)))


def summary(report, identity, system):
    require(set(report) == {'run', 'environment', 'records', 'completion'}
            and report['run'] == identity, 'foreign material or run')
    env = report['environment']
    require(set(env) == {'system','kernel','arch','python','java','git','sqlite'}
            and env['system'] == system and env['arch'].lower() in ('amd64','x86_64')
            and all(type(v) is str and v.strip() for v in env.values()), 'unknown environment')
    if system == 'Linux':
        require('wsl2' in env['kernel'].lower(), 'expected WSL2')
    records = report['records']
    require(isinstance(records, list) and encode(report['completion']) ==
            encode(dict(exit=0, digest=digest(encode(records)), count=len(records))), 'incomplete run')
    seen = {}
    for item in records:
        require(set(item) == {'run','line','outcome'} and item['run'] == identity
                and item['outcome'] == 'PASS', 'unconfirmed or mixed')
        key, observation = validate(item['line'])
        require(key not in seen, 'repetition ' + key)
        seen[key] = observation
    require(sorted(seen) == expected(), 'missing tests ' + str(set(expected()) - seen.keys()))
    return seen
