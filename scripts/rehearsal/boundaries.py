"""Stop the real JVM at each coordinator callback. No re-entry on the crash image."""
import json

from custody import S, Points, digest, files, image, offline, preserved, require, rows
from fixtures import actor, old
from peer import area, empty, peer
from test_custody import fixture


def residue(root):
    # Hash closed sidecars too, without opening a SQLite connection on the interrupted database.
    return {p.relative_to(root): digest(p.read_bytes()) for p in root.rglob('*') if p.is_file()}


def interrupt():
    from run import expect_hold, refuse_change, substitute
    for target in (40, 43):
        with area() as lab:
            root = fixture(lab)
            actor(root)
            old(root, 28)
            offline(root)
            original = files(root)
            initial = rows(root)
            supervisor = Points(root)
            point = supervisor.capture(28)
            for stage, journal in [
                    ('COPYING','COPYING'), ('COPIED','COPYING'), ('VERIFIED','VERIFIED'),
                    ('APPLYING','APPLYING'), ('SCHEMA_WRITTEN','APPLYING'),
                    ('ROWS_IMPORTED','APPLYING'), ('COMPLETE','COMPLETE')]:
                crash = supervisor.clone(point)
                peer(crash, target, stage, code=73)
                evidence = residue(crash)
                state = json.loads((crash / 'site/.storage/migration-state.json').read_bytes())
                require((state['sourceVersion'], state['targetVersion'], state['stage'])
                        == (28, target, journal), 'progress ' + stage)
                require(state['backup'], 'missing backup reference')
                # This is a disconnected trial branch with no admission or runtime. Even the
                # COMPLETE callback alone must not promote it. Retain the failed candidate.
                restarted = Points(root, supervisor.tip)
                expect_hold(lambda: restarted.clone(point, candidate=crash))
                copy = restarted.clone(point, rollback=True)
                require(files(copy) == original and rows(copy) == initial, 'partial restore')
                require(residue(crash) == evidence, 'crash altered')
                if stage in ('VERIFIED', 'APPLYING', 'SCHEMA_WRITTEN', 'ROWS_IMPORTED', 'COMPLETE'):
                    # Verify the coordinator archive separately. S alone does not authorize rollback.
                    peer(crash, target, 'archive')
                    require(residue(crash) == evidence, 'verification altered media')
                print('BOUNDARY', target, stage, journal, 'HOLD/RESTORED', flush=True)
            # Repacking only applies before S18. Exercise initial creation separately.
            fresh = empty(lab, 'initial')
            peer(fresh, target, 'PAGES_REPACKED', code=73)
            expect_hold(lambda: supervisor.clone(point, candidate=fresh))
            print('BOUNDARY', target, 'PAGES_REPACKED', 'FRESH/HOLD', flush=True)
            for key in ('site/.storage/migration-state.json', S):
                refuse_change(supervisor, point, key, substitute)
            restored = supervisor.clone(point)
            peer(restored, target)
            offline(restored)
            image(restored, target)
            preserved(initial, rows(restored), restored)
            require(files(root) == original, 'source drift')
