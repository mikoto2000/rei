"""Cold and warm samples, raw counts and completion digest. Never resume a partial attempt."""
from pathlib import Path
import os
import platform
import subprocess
import sys
import time
import tempfile
import secrets
import shutil
from datetime import datetime, timezone

import run716 as r
import material716
from custody import require, encode, digest
import peer

LEVELS = [0, 100, 1000, 10000, 100000]
CASES = ["M05", "receive", "timer", "dot", "multi", "dag", "delivery"]


def environment():
    def cmd(*args):
        return subprocess.check_output(args, stderr=subprocess.STDOUT).decode(errors="replace").strip()

    env = dict(os=platform.platform(), machine=platform.machine(), python=platform.python_version(),
               java=cmd(str(peer.TOOLS/'java'), '-version'), git=cmd('git','--version'),
               pythonSqlite=r.sqlite3.sqlite_version, cpu=os.cpu_count(), db=str(peer.TARGET),
               free=shutil.disk_usage(peer.TARGET).free)
    if os.name == "nt":
        env["processor"] = os.environ.get("PROCESSOR_IDENTIFIER")
    else:
        env["storage"] = cmd('df', '-Th', '/tmp')
        env["memory"] = Path('/proc/meminfo').read_text().splitlines()[:3]
        env["processor"] = next(x for x in Path('/proc/cpuinfo').read_text().splitlines()
                                if x.startswith('model name'))
    return env


def control(mode):
    lab = Path(tempfile.mkdtemp(prefix="rei-9b-",dir=peer.TARGET))
    (lab/"owner").write_text(secrets.token_hex(24))
    root = peer.empty(lab, mode)
    cls = "implementation.Receive716" if mode == "receive" else "subagent.delegation.Controls716"
    lines = r.execute(root, mode, cls)
    data = dict(lab=lab.name)
    for name in ("WAITING", "FENCE", "EVALUATED", "RACE", "SCENARIO", "handoff-ledger"):
        data[name] = [s[len(name)+1:] for s in lines if s.startswith(name+" ")]
    from contextlib import closing
    with closing(r.sqlite3.connect((root/"data/storage.db").as_uri()+"?mode=ro",uri=True)) as db:
        data["accounts"] = db.execute("SELECT count(*),sum(approval_consumed) FROM delegation_attempts").fetchone()
        data["ops"] = db.execute("SELECT state,count(*),sum(observed_tokens) FROM delegation_operations GROUP BY state").fetchall()
        data["admissions"] = db.execute("SELECT count(*),sum(local_calls),sum(local_tokens) FROM delegation_parent_admissions").fetchone()
        if mode == "M05":
            rows = db.execute("SELECT seq,stage,proof,detail FROM delegation_host_events ORDER BY seq").fetchall()
            key = db.execute("SELECT root FROM delegation_host_calls").fetchone()[0]
            prefix = f"source-{key}."
            for seq, stage, proof, detail in rows:
                expected = proof if seq > 0 else proof + "." + detail
                require(seq and proof and (root/"independent"/(prefix+str(seq))).read_text() == expected,
                        "witness")
            require({p.name for p in (root/"independent").glob(prefix+"*")} ==
                    {prefix+str(row[0]) for row in rows}, "unexpected witness")
            data["evidence"] = [len(rows), digest(encode(rows))]
            data['host'] = [x[1] for x in rows if x[0]>0]
            require(data["host"] == ("RESERVED RECEIVED EXECUTING STORED FROZEN WAITING APPROVED CLAIMED "
                                     "WRITING WRITTEN ACCEPTED COVERAGE ADOPTED").split(), "host order")
            require(len(data["WAITING"])==4 and len(data["FENCE"])==16, "callback")
        if mode == "receive":
            require(sorted(x.split(',')[1] for x in data["RACE"])==["0","6"], "receipt")
        else:
            k = {"M05":2, "multi":5}.get(mode,3)
            require(data["ops"] == [("TERMINAL", k, 70 if mode=="M05" else k*34)], "usage")
            if mode == "delivery":
                require(data["handoff-ledger"] == ["review=3 observed=102 local=2 tokens=20 adopted=5 possible=0 merged=1"],
                        "delivery")
    return data


def load():
    if os.name == "nt":
        import ctypes
        from ctypes.wintypes import FILETIME
        counters = [FILETIME() for _ in range(3)]
        require(ctypes.windll.kernel32.GetSystemTimes(*(ctypes.byref(c) for c in counters)), "cpu")
        return [(c.dwHighDateTime << 32)+c.dwLowDateTime for c in counters]
    return [int(x) for x in Path('/proc/stat').read_text().splitlines()[0].split()[1:9]]


def collect(pin):
    osname = platform.system()
    out = peer.TARGET / (osname+'.json')
    require(not out.exists(), "result already exists")
    batch = secrets.token_hex(12)
    record = dict(system=osname, sha=material716.verify(pin), batch=batch, pin=pin,
                  environment=environment(), levels=[], controls={})
    def unit(fn, key):
        require(shutil.disk_usage(peer.TARGET).free > 20*1024**3, 'free space')
        start = datetime.now(timezone.utc).isoformat()
        cpu = load()
        begin = time.monotonic()
        item = fn()
        item.update(start=start, seconds=time.monotonic()-begin, cpu_ticks=[cpu,load()])
        with (peer.TARGET / f"{batch}-{key}.json").open('xb') as f:
            f.write(encode(item))
        print(key, item["seconds"], flush=True)
        return item
    for n in LEVELS:
        def level():
            item, root = r.attempt(n)
            r.product_checks(item)
            require(item["trace"], "resource monitor unavailable")
            r.recovery(item, root)
            return item
        record["levels"].append(unit(level,n))
    for mode in CASES:
        record["controls"][mode] = unit(lambda: control(mode),mode)
    require(material716.verify(pin)==record['sha'], "build changed")
    with out.open("xb") as f:
        f.write(encode({"complete":digest(encode(record)),"run":record}))
    print(osname, "COMPLETE", digest(out.read_bytes()),flush=True)


if __name__ == "__main__":
    collect(sys.argv[1])
