"""Offline exercises only. No path, authority or installation is accepted from an operator."""
from collections import Counter
from contextlib import ExitStack, closing, contextmanager
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import stat
import time
import uuid

from peer import CURRENT, launch

S = 'site/storage.db'
C = 'memory-consolidation.db'
M = 'memory.db'
DBS = (S, C, M)


class Hold(Exception):
    """Never repair a source or infer that an unobserved operation did not happen."""


def require(ok, reason):
    if not ok:
        raise Hold(reason)


def digest(data):
    return hashlib.sha256(data).hexdigest()


OWNER = 'site/.parent-owner'
IDENTITY = OWNER + '.identity'


def files(root):
    """Retain empty directories too. Only the product owner pair may share an inode."""
    result = {}
    def visit(p):
        info = p.lstat()
        require(not stat.S_ISLNK(info.st_mode) and
                not getattr(info, 'st_file_attributes', 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT,
                'linked entry')
        key = p.relative_to(root).as_posix()
        if stat.S_ISDIR(info.st_mode):
            result[key] = None
            for child in p.iterdir():
                visit(child)
        else:
            require(stat.S_ISREG(info.st_mode), 'not regular')
            if key in (OWNER, IDENTITY):
                require(info.st_nlink == 2 and (root / OWNER).is_file() and (root / IDENTITY).is_file()
                        and (root / OWNER).samefile(root / IDENTITY), 'owner identity')
            else:
                require(info.st_nlink == 1, 'shared entry')
            require(not key.endswith(('-journal', '-shm', '-wal', '.lock.tmp')), 'sidecar')
            checksum = hashlib.sha256()
            # Avoid reading empty lock files, which may be locked past EOF on Windows.
            if info.st_size:
                buffer = bytearray(min(max(info.st_size, 8 * 1024), 256 * 1024))
                with p.open('rb') as handle, memoryview(buffer) as chunk:
                    while count := handle.readinto(chunk):
                        checksum.update(chunk[:count])
            result[key] = [info.st_size, checksum.hexdigest()]
    visit(root)
    if 'independent/ownership-v1' in result or OWNER in result or IDENTITY in result:
        require(all(k in result for k in (OWNER, IDENTITY, 'independent/ownership-v1',
                                           'independent/installation')), 'owner history')
    return result


def duplicate(root, path):
    # Never link a restore to the original. Recreate just the private, internal owner pair.
    def copy(src, dst):
        if Path(src) == root / IDENTITY:
            return dst
        if Path(src) == root / 'site/.storage/instance.lock':
            # Windows forbids a read past EOF while the coordinator holds this file.
            require(Path(src).stat().st_size == 0, 'nonempty lock')
            Path(dst).touch(exist_ok=False)
            return dst
        return shutil.copy2(src, dst)
    shutil.copytree(root, path, copy_function=copy, symlinks=True)
    if (root / IDENTITY).is_file():
        os.link(path / OWNER, path / IDENTITY)
        require(not (path / OWNER).samefile(root / OWNER), 'shared owner')


def dbfile(root, medium, mutable=False):
    require(medium in DBS, 'medium')
    mode = '?mode=rw' if mutable else '?mode=ro&immutable=1'
    return closing(sqlite3.connect((root / medium).as_uri() + mode, uri=True, timeout=0))


def offline(root):
    """Close/checkpoint the lab writers *before* establishing the comparison baseline."""
    for name in DBS:
        with dbfile(root, name, True) as db:
            require(db.execute('PRAGMA journal_mode=DELETE').fetchone() == ('delete',), 'live WAL')


def image(root, version):
    with dbfile(root, S) as db:
        require(db.execute('pragma user_version').fetchone() == (version,), 'wrong version')
        actual = list(db.execute('SELECT version,status FROM storage_migrations ORDER BY version'))
        require(actual == [(i, 'COMPLETE') for i in range(1, version + 1)], 'migration gap')
    for name in DBS:
        with dbfile(root, name) as db:
            require(list(db.execute('pragma integrity_check')) == [('ok',)], 'integrity')
            require(not list(db.execute('pragma foreign_key_check')), 'broken key')


def rows(root):
    """A typed multiset over every column, including NULL, blob and duplicate rows."""
    result = {}
    for name in DBS:
        with dbfile(root, name) as db:
            for table, in db.execute("SELECT name FROM sqlite_schema WHERE type='table'"):
                quoted = '"' + table.replace('"', '""') + '"'
                data = db.execute('SELECT * FROM ' + quoted)
                result[name, table] = (tuple(col[0] for col in data.description), Counter(data))
    return result


def preserved(old, new, root, business=False):
    # DDL may add columns and tables. No existing column/value or row multiplicity may disappear.
    for key, (columns, records) in old.items():
        require(key in new, 'lost table ' + key[1])
        now, values = new[key]
        require(set(columns) <= set(now), 'lost columns ' + key[1])
        keep = [now.index(c) for c in columns]
        projection = Counter()
        for row, count in values.items():
            projection[tuple(row[k] for k in keep)] += count
        require(not records - projection, 'lost evidence ' + key[1])
        if key[1] not in ('storage_migrations', 'sqlite_sequence', 'context_selection_legacy'):
            require(records == projection, 'added history ' + key[1])

    from projections import expected
    expected(old, new, root, business)


@contextmanager
def exclusive(root):
    # All peers are closed by the driver. Acquire the product lease and also refuse live SQLite readers.
    with launch(root, CURRENT, 'lock') as writer:
        try:
            require(writer.stdout.readline().strip() == b'EXCLUSIVE', 'writer live')
            with ExitStack() as stack:
                for name in DBS:
                    db = stack.enter_context(dbfile(root, name, True))
                    require(db.execute('pragma journal_mode').fetchone() == ('delete',), 'journal')
                    db.execute('BEGIN EXCLUSIVE')
                yield
        except sqlite3.OperationalError as e:
            raise Hold('active connection') from e
        finally:
            if writer.poll() is None:
                writer.communicate(b'1', timeout=20)
        require(writer.returncode == 0, 'lease release')


def encode(data):
    return json.dumps(data, sort_keys=True, separators=(',', ':')).encode()


def publish(path, data):
    with path.open('xb') as handle:
        handle.write(data)
        handle.flush()
        os.fsync(handle.fileno())


class Points:
    """Private test supervisor. Its append-only records are outside all restored trees.

    In a fresh supervisor the trusted latest tip must be supplied independently.
    No restoration in place, no activation, no adopting a restored branch as the original.
    """
    def __init__(self, root, tip=None):
        self.source = root
        self.lab = root.parent
        self.control = self.lab / 'control'
        self.control.mkdir(exist_ok=True)
        self.tip = tip
        self.times = {}
        self._closed_tip = None
        # Fixed once, before acquisition. Only a newly populated synthetic fixture or a
        # separately checked migration may establish this in-memory reference.
        self.expected = files(root) if tip is None else None

    def check(self):
        events = sorted(self.control.iterdir())
        if not events:
            require(self.tip is None, 'no independent proof')
            return None
        previous = None
        for index, event in enumerate(events, 1):
            require(event.name == '%06d' % index, 'order')
            require(event.is_file() and not event.is_symlink() and event.stat().st_nlink == 1,
                    'invalid proof file')
            body = event.read_bytes()
            try:
                data = json.loads(body)
            except ValueError as error:
                raise Hold('malformed proof') from error
            require(isinstance(data, dict) and 'previous' in data, 'invalid proof')
            require(data['previous'] == previous, 'lineage')
            previous = digest(body)
        require(self.tip == previous, 'lost latest proof')
        return data

    def advance(self, changes):
        data = dict(changes, previous=self.tip)
        path = self.control / ('%06d' % (len(list(self.control.iterdir())) + 1))
        publish(path, encode(data))
        self.tip = digest(encode(data))

    def dirty(self):
        # Before a new write, fence all older points even if every other medium is rolled back.
        self.check()
        self._closed_tip = None
        self.advance({'pending': True})
        self.expected = None

    def expect(self, root, inventory):
        require(root.parent == self.lab and self.check().get('pending'), 'unguarded transition')
        self.source = root
        self.expected = inventory

    def capture(self, version, fault=lambda _: None):
        start = time.monotonic_ns()
        root = self.source
        prior = self.check()
        require(prior is None or prior.get('pending'), 'missing write barrier')
        path = self.lab / uuid.uuid4().hex
        before = files(root)
        require(before == self.expected, 'unapproved image')
        require(all(k in before for k in (*DBS, 'installation', 'delegation-witnesses',
                                          'control.json', 'independent', 'protected')), 'incomplete set')
        require((root / 'installation').read_text() == 'synthetic-A', 'wrong owner')
        with exclusive(root):
            image(root, version)
            duplicate(root, path)
            fault(path)
            require(files(root) == before == files(path), 'unstable point')
            image(path, version)
            require(rows(path) == rows(root), 'copy content')
        require(files(root) == before, 'changed on release')
        self.advance({'point': path.name, 'version': version, 'inventory': digest(encode(before))})
        self.times['backup'] = (time.monotonic_ns() - start) / 1e6
        return path

    def clone(self, point, rollback=False, candidate=None):
        start = time.monotonic_ns()
        record = self.check()
        require(record and point.parent == self.lab and record.get('point') == point.name,
                'stale or pending')
        expected = record['inventory']
        if candidate is not None:
            require(candidate.parent == self.lab, 'foreign installation')
            point = candidate
        require(digest(encode(files(self.source))) == expected, 'newer local evidence')
        require(digest(encode(files(point))) == expected, 'restore mismatch')
        destination = self.lab / uuid.uuid4().hex
        # The source is still fully stopped. Re-establish control before accepting a restore.
        with exclusive(self.source):
            require(digest(encode(files(self.source))) == expected, 'source changed before lease')
            duplicate(point, destination)
        copied = time.monotonic_ns()
        require(files(point) == files(destination) and digest(encode(files(destination))) == expected,
                'changed during restore')
        image(destination, record['version'])
        require(rows(point) == rows(destination), 'content')
        require(self.check() == record and digest(encode(files(self.source))) == expected,
                'concurrent advance')
        self.times['rollback' if rollback else 'restore'] = (copied - start) / 1e6
        self.times['check'] = (time.monotonic_ns() - copied) / 1e6
        return destination


    def withdraw(self, point):
        """Sole lab writer retires its disposable working copy before simulated loss.

        The independent latest checkpoint AND a live writer-fence witness are required.
        Never issue a witness after loss, from a backup, or from disk records alone.
        """
        source = self.source
        require(source.exists() and source.parent == self.lab and source != point
                and (source.name == 'working-copy' or
                     (len(source.name) == 32 and source.name.isalnum()))
                and not source.is_symlink(), 'working copy unavailable')
        record = self.check()
        require(record and point.parent == self.lab and record.get('point') == point.name
                and not record.get('closed'), 'no current point')
        with exclusive(source):
            image(source, record['version'])
            require(files(source) == files(point) and digest(encode(files(source))) == record['inventory'],
                    'intervening effect')
            require(self.check() == record, 'control changed')
        # Only the synthetic driver can write. No further peers may run against this copy.
        quarantine = self.lab / ('withdrawn-' + uuid.uuid4().hex)
        source.rename(quarantine)
        require(digest(encode(files(quarantine))) == record['inventory']
                and self.check() == record, 'unverified shutdown')
        self.advance(dict(point=point.name, inventory=record['inventory'], version=record['version'],
                          closed=True))
        self._closed_tip = self.tip

    def recover(self, point):
        """Offline recovery to a new island. Do not read the withdrawn medium."""
        start = time.monotonic_ns()
        require(self._closed_tip and self.tip == self._closed_tip, 'no independent closure')
        record = self.check()
        require(record and record.get('closed') is True and point.parent == self.lab
                and record.get('point') == point.name and not point.is_symlink(), 'no sealed point')
        require(point.is_dir() and digest(encode(files(point))) == record['inventory'], 'damaged backup')
        restored = self.lab / uuid.uuid4().hex
        duplicate(point, restored)
        image(restored, record['version'])
        require(digest(encode(files(restored))) == record['inventory']
                and files(restored) == files(point) and rows(restored) == rows(point), 'incomplete recovery')
        require(self._closed_tip == self.tip and self.check() == record, 'stale recovery')
        self.times['loss_recovery'] = (time.monotonic_ns() - start) / 1e6
        return restored
