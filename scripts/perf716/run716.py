"""Isolated opt-in experiment. Must run from the repository root or a verified Linux bundle."""
from pathlib import Path
from time import perf_counter_ns as tick
import json
import os
import secrets
import shutil
import sqlite3
import threading
from contextlib import contextmanager
from monitor716 import monitor
import subprocess
import sys
import tempfile
import uuid

sys.path.insert(0, str(Path("scripts/rehearsal").resolve()))
import peer
import publication
from custody import (C, M, S, DBS, Points, Hold, files, image, duplicate, offline,
                     require, dbfile, exclusive, digest, encode)
from fixtures import actor, read
from test_custody import fixture


def timed(dest, key, action):
    start = tick()
    result = action()
    dest[key] = tick() - start
    return result


def seed(root, n):
    actor(root)
    (root/"protected/evaluation").write_bytes(b"assessment")
    peer.peer(root, 43, "history-seed")
    peer.peer(root, 43, "due")
    offline(root)
    # S43 columns. Standalone synthetic timer and Dot receipts from rehearsal/business.py.
    statements = f"""
        INSERT INTO dot_requests(id,project,session,run,root,publication,status,created,
            expires,published,creation_fingerprint,delivery) VALUES
            ('req','project','session','parent','root','{{}}','PENDING',1,120000,2,'hash','HOST'),
            ('old','project','session','old-run','legacy','{{}}','PENDING',1,120000,1,'old','POLL');
        INSERT INTO dot_members(request,generation,receipt,member,role,ordinal,definition,epoch,
            checkpoint,admission,child,digest,proof) VALUES('req','g','receipt','A','reader',0,'v1','boot',
            2,'child-slot','child','digest','proof');
        UPDATE dot_requests SET status='CLAIMED',claim='claim-1',claim_json='{{}}',lease=90000 WHERE id='req';
        INSERT INTO dot_receipts VALUES('req','submission','hash','result','receipt',61000);
        UPDATE dot_requests SET status='SUBMITTED' WHERE id='req';
        INSERT INTO dot_resume_intents VALUES('req','ADMITTED','parent','timer-managed-one',1,62000);
        UPDATE dot_members SET resumed='parent' WHERE request='req';
        INSERT INTO delegation_exposure VALUES('meter',{max(32, n//10 + 32)},0);
        CREATE TEMP TABLE seq(i INTEGER PRIMARY KEY);
        INSERT INTO seq WITH RECURSIVE ids(i) AS (SELECT 1 WHERE {n}>0 UNION ALL
          SELECT i+1 FROM ids WHERE i<{n}) SELECT * FROM ids;
        INSERT INTO delegation_decisions SELECT 'click'||i,'past'||i,'ATTEMPT' FROM seq;
        INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,
            plan_ref,snapshot_ref,snapshot_digest,profile_revision,registration,model,exposure_scope,
            deadline,payload_digests,binding_digest,approval,approval_consumed,state,epoch)
            SELECT 'past'||i,'project','session','local-shell','past'||i,printf('%064x',i),
              'plan','snapshot','{digest(b'fixed document')}','revision','registration','model','meter',1700000001000,
              json_array(printf('%064x',i)),printf('%064x',i),'click'||i,1,
              CASE WHEN i%10=0 THEN 'UNKNOWN' ELSE 'COMPLETE' END,1 FROM seq;
        INSERT INTO delegation_operations
            SELECT 'op'||i,'past'||i,1,1,printf('%064x',i),1,
              CASE WHEN i%10=0 THEN 'POSSIBLE' ELSE 'TERMINAL' END,
              CASE WHEN i%10<>0 THEN 'response' END, CASE WHEN i%10<>0 THEN 17 END,
              CASE WHEN i%10<>0 THEN 'reviewed' END FROM seq;
        INSERT INTO delegation_decisions SELECT 'grant'||i,'g'||i,'GRANT' FROM seq WHERE i%100=0;
        INSERT INTO delegation_grants SELECT 'g'||i,printf('%064x',i),'grant'||i,
            1,2,1700000000000,1 FROM seq WHERE i%100=0;
    """
    from fixtures import sql
    sql(root, 43, *(s for s in statements.split(";") if s.strip()))
    # Fixed 10:1 Operations per Goal and 100:1 per retained file set.
    with dbfile(root, C, True) as db, db:
        db.executemany("""INSERT INTO agent_goals(id,project,root,session,objective,file,digest,
            max_runs,max_calls,attempts,used,status)
            VALUES(?,'project','project','session','review','fixed','hash',3,9,1,2,?)""",
            (("goal-"+str(i), "STOPPED" if i<100 else "CANCELLED") for i in range(n//10)))
    for i in range(n//100):
        payload = f"unreceived-{i}".encode().ljust(2048, b".")
        (root/"protected"/f"fixed-{i}").write_bytes(payload)
        (root/"protected"/f"patch-{i}").write_bytes(payload*2)
        (root/"independent"/f"proof-{i}").write_text(digest(payload*3))
    image(root, 43)


def execute(root, mode, main="storage.Load", trace=None):
    with peer.launch(root, 43, mode, main) as proc:
        stop = threading.Event()
        if trace is not None:
            sampler = threading.Thread(target=monitor, args=(root, proc, trace, stop))
            sampler.start()
        try:
            out, err = proc.communicate(timeout=1800)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
            raise
        finally:
            stop.set()
            if trace is not None:
                sampler.join()
        if proc.returncode:
            raise RuntimeError((mode, proc.returncode, err.decode(errors="replace")[-2300:],
                                out.decode(errors="replace")[-600:]))
        lines = out.decode(errors="replace").splitlines()
        require(lines[-1] == "DONE", "unfinished")
        return lines


def direct(root):
    queries = {
        "all": (S, "SELECT count(*),sum(approval_consumed),sum(state='UNKNOWN') FROM delegation_attempts"),
        "operations": (S, "SELECT state,count(*),sum(observed_tokens),count(validated_ref) FROM delegation_operations GROUP BY state ORDER BY state"),
        "grants": (S, "SELECT count(*),sum(revoked) FROM delegation_grants"),
        "debits": (S, "SELECT count(*) FROM delegation_grant_debits"),
        "decisions": (S, "SELECT count(*) FROM delegation_decisions"),
        "race": (S, """SELECT exposure_scope,count(*),sum(approval_consumed),count(o.id)
              FROM delegation_attempts a LEFT JOIN delegation_operations o ON o.attempt_id=a.id
              WHERE exposure_scope LIKE 'race-%' GROUP BY exposure_scope ORDER BY 1"""),
        "late": (S, """SELECT a.state,count(*),sum(o.observed_tokens),count(o.validated_ref)
              FROM delegation_attempts a JOIN delegation_operations o ON o.attempt_id=a.id
              WHERE a.admission LIKE 'book-%' GROUP BY a.state ORDER BY 1"""),
        "parents": (S, """SELECT count(*),count(distinct receipt),sum(local_reserved),sum(local_calls),
                    sum(local_tokens) FROM delegation_parent_admissions"""),
        "invalidDebit": (S, """SELECT count(*) FROM delegation_attempts a LEFT JOIN delegation_grant_debits d
          ON a.id=d.attempt_id WHERE (a.grant_lineage IS NOT NULL AND a.approval_consumed=1)
          <> (d.attempt_id IS NOT NULL) OR (d.attempt_id IS NOT NULL AND
          (d.lineage<>a.grant_lineage OR d.activation<>a.activation))"""),
        "unlinked": (S, """SELECT count(*) FROM delegation_attempts a
          WHERE a.approval_consumed<>(SELECT count(*) FROM delegation_operations o WHERE o.attempt_id=a.id)"""),
        "blocked": (C, "SELECT count(*) FROM (SELECT session FROM agent_goals WHERE status='RUNNING' GROUP BY project,session HAVING count(*)>1)"),
        "issued": (C, "SELECT count(*) FROM agent_goal_attempts"),
        "saved": (C, "SELECT state,count(*) FROM checkpoint_parent_commands GROUP BY state ORDER BY 1"),
        "goals": (C, "SELECT status,count(*) FROM agent_goals GROUP BY status ORDER BY 1"),
        "receipts": (C, "SELECT count(*) FROM review_events WHERE state='ACCEPTED'"),
        "review": (C, "SELECT count(*) FROM review_revisions"),
        "impl": (C, "SELECT state,count(*) FROM implementation_events GROUP BY state ORDER BY 1"),
        "dot": (S, "SELECT status,revision FROM dot_resume_intents"),
        "due": (C, "SELECT state,count(*) FROM agent_schedule_firings GROUP BY state"),
        "owner": (S, "SELECT state,count(*) FROM delegation_parent_roots GROUP BY state ORDER BY 1"),
    }
    return {k: read(root, db, sql) for k, (db, sql) in queries.items()}


def attempt(n, smoke=False):
    lab = Path(tempfile.mkdtemp(prefix="rei-9b-", dir=Path("target").resolve()))
    (lab/"owner").write_text(secrets.token_hex(24))
    print(lab, n, flush=True)
    result = dict(n=n, lab=lab.name)
    root = timed(result, "init", lambda: fixture(lab, 43))
    timed(result, "seed", lambda: seed(root, n))
    timed(result, "git", lambda: publication.setup(root, False))
    offline(root)
    result["before"] = direct(root)
    require(result["before"]["all"][0] == (n,n if n else None,n//10 if n else None), "initial history")
    print("seeded", n, flush=True)
    result["initial"] = volume(root)
    result["trace"] = []
    lines = execute(root, str(n)+("-smoke" if smoke else ""), trace=result["trace"])
    offline(root)
    result["after"] = direct(root)
    result["vm"] = next(x[3:] for x in lines if x.startswith("VM "))
    result["samples"] = [x[7:] for x in lines if x.startswith("SAMPLE ")]
    result["resources"] = [x[9:] for x in lines if x.startswith("RESOURCE ")]
    result["counts"] = next(x[7:] for x in lines if x.startswith("COUNTS "))
    print(result["after"], result["counts"], flush=True)
    return result, root

def product_checks(result):
    n, now = result["n"], result["after"]
    launch, reserve, checks = map(int, result["counts"].split(","))
    require(now["parents"] == [(launch, launch, reserve, launch, 7*launch)]
            and launch == reserve > 0 and checks > 0, "parent or child budget")
    require(now["saved"] == [("SAVED", launch)] and now["owner"] == [("CLOSED", launch)], "replay")
    race = now["race"]
    require(all(scope == f"race-{width}" and consumed == ops == 1
                for scope, width, consumed, ops in race), "last slot")
    for state, count, tokens, adopted in now["late"]:
        require(tokens == count*31 and adopted == (count if state == "COMPLETE" else 0), "late")
    manual = sum(row[1] for row in now["late"])
    possible = n//10 + len(race)
    require(now["all"][0][1] == n + manual + len(race), "double spend")
    require(sum(r[1] for r in now["operations"]) == n + manual + len(race), "operation")
    require(sum(r[1] for r in now["operations"] if r[0] == "POSSIBLE") == possible, "exposure")
    require(sum(r[2] or 0 for r in now["operations"]) == 17*(n-n//10)+manual*31, "usage")
    require(now["invalidDebit"] == now["unlinked"] == [(0,)], "debit or operation")
    require(now["blocked"] == [(0,)] and now["issued"] == [(0,)], "goal reservation")
    for name in ("dot", "due", "receipts", "review", "impl"):
        require(now[name] == result["before"][name], "redelivery " + name)


def volume(root):
    sizes = {}
    for name, value in files(root).items():
        if not value:
            continue
        category = {S: "S", C: "C", M: "M"}.get(name, "other")
        if name.startswith(("independent/", "delegation-witnesses/")):
            category = "witness"
        if name.startswith("protected/"):
            category = "artifact" if name.startswith(("protected/patch-", "protected/artifact")) else "fixed"
        if ".git/" in name or name.startswith("work/"):
            category = "git"
        total = sizes.setdefault(category, [0, 0])
        total[0] += 1
        total[1] += value[0]
    return sizes


def profile(root, n):
    with dbfile(root, S) as db:
        queries = {
            "exposure": """SELECT count(*) FROM delegation_operations o JOIN delegation_attempts a
                     ON a.id=o.attempt_id WHERE a.exposure_scope='meter' AND o.state='POSSIBLE'""",
            "seek": "SELECT state FROM delegation_attempts WHERE id='past1'",
            "states": "SELECT state,count(*) FROM delegation_attempts GROUP BY state"}
        data = {}
        for name, query in queries.items():
            trace = {"plan": list(db.execute("EXPLAIN QUERY PLAN " + query)), "times": []}
            for i in range(11):
                t = tick()
                rows = list(db.execute(query))
                trace["times"].append(tick() - t)
            trace["result"] = rows
            data[name] = trace
        require(data["exposure"]["result"] == [(n//10,)], "stale possible")
        data["sqlite"] = sqlite3.sqlite_version
        if db.execute("SELECT sqlite_compileoption_used('ENABLE_DBSTAT_VTAB')").fetchone()[0]:
            data["dbstat"] = list(db.execute("SELECT name,sum(pgsize) FROM dbstat GROUP BY name ORDER BY 2 DESC LIMIT 10"))
        return data


def hold(action, reason):
    try:
        action()
    except Hold as e:
        require(reason in str(e), str(e))
        return
    raise AssertionError("unexpected recovery")


def export(root):
    area = peer.empty(root.parent, uuid.uuid4().hex)
    dest = area / "export"
    dest.mkdir()
    for medium in DBS:
        shutil.copyfile(root/medium, dest/Path(medium).name)
    shutil.copytree(root/"delegation-witnesses", dest/"delegation-witnesses")
    lines = execute(area, "inventory", "subagent.inventory.Inventory716")
    answers = [x[7:] for x in lines if x.startswith("REPORT ")]
    require(len(answers) == 3, "incomplete report")
    return answers


def confirm_media(root, n):
    for i in range(n//100):
        content = (root/"protected"/f"fixed-{i}").read_bytes()
        patch = (root/"protected"/f"patch-{i}").read_bytes()
        require(digest(content + patch) == (root/"independent"/f"proof-{i}").read_text(), "proof")
    require(publication.observed(root) == "HOLD", "unpublished")


def recovery(result, root):
    n = result["n"]
    result["volume"] = volume(root)
    result["plans"] = profile(root, n)
    result["recovery"] = []
    # Independent supervisors and destinations. Each starts from a closed copy on the same volume.
    original = files(root)
    for run in range(2):
        lab = Path(tempfile.mkdtemp(prefix="rei-9b-", dir=peer.TARGET))
        (lab/"owner").write_text(secrets.token_hex(24))
        source = lab/"working-copy"
        duplicate(root, source)
        require(original == files(source), "clone")
        data = {"lab": lab.name}
        with observed_lock(source, data):
            pass
        ctl = timed(data, "R02", lambda: Points(source))
        point = timed(data, "R03", lambda: ctl.capture(43))
        manifest = timed(data, "R05", lambda: files(point))
        require(original == manifest, "medium")
        data["R04"] = sum(v[0] for v in manifest.values() if v)
        data["manifest"] = digest(encode(manifest))
        data["point"] = point.name
        damaged = lab/"partial"
        duplicate(point, damaged)
        (damaged/"independent"/"installation").write_text("broken")
        timed(data, "R09", lambda: hold(lambda: ctl.clone(point, candidate=damaged), "restore mismatch"))
        timed(data, "closure", lambda: ctl.withdraw(point))
        hold(lambda: Points(source, ctl.tip).recover(point), "no independent closure")
        restored = timed(data, "R06", lambda: ctl.recover(point))
        data["restored"] = restored.name
        timed(data, "R08", lambda: confirm_media(restored, n))
        data["inventory"] = timed(data, "R11", lambda: export(restored))
        require(files(restored) == original, "diagnostic changed source")
        lines = timed(data, "R10", lambda: execute(restored, "restore"))
        data["R07"] = int(next(x[7:] for x in lines if x.startswith("REPLAY ")))
        offline(restored)
        require(direct(restored) == result["after"], "added consumption or transfer")
        require(files(point) == original, "lost point")
        ctl.dirty()
        hold(lambda: ctl.recover(point), "no independent closure")
        hold(lambda: ctl.clone(point, rollback=True), "stale or pending")
        result["recovery"].append(data)
        print("restored", n, run, data["inventory"], flush=True)



@contextmanager
def observed_lock(source, data):
    start = tick()
    with exclusive(source):
        data["R01"] = tick() - start
        yield
