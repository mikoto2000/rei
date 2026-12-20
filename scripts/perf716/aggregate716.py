"""Reject incomplete experiments. Keep distributions separate by OS, scale, phase and outcome."""
from collections import Counter, defaultdict
import csv
import hashlib
import json
import math
from pathlib import Path
from statistics import fmean, pstdev
import sys


def check(test, msg):
    if not test:
        raise ValueError(msg)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def decode(path):
    obj = json.loads(Path(path).read_bytes())
    data = obj["run"]
    check(sha(json.dumps(data, sort_keys=True, separators=(',', ':')).encode()) == obj['complete'],
          "changed data")
    return data


def stats(values):
    ordered = sorted(values)
    n = len(ordered)
    def q(p):
        return ordered[math.ceil(p*n/100)-1]
    numbers = [ordered[0], fmean(values), q(50), q(95), q(99) if n >= 100 else None,
               ordered[-1], pstdev(values)]
    return [n]+["" if x is None else round(x/1e6, 6) for x in numbers]


def expected(n):
    groups = {}
    if n == 1000:
        for route in "manual local goal dag timer dot review impl".split():
            groups["solo-"+route, 1] = 1
        for w in (1,2,4,8,16):
            groups["M03", w] = 2
        for name, width in (("M01",4),("M02",2),("M04",8),("M07",4),("M08",4)):
            groups[name, width] = 2
    if n >= 10000:
        groups["M09", 4] = 2
        groups["M10", 4] = 6 if n == 100000 else 2
    return groups


def analyze(item, system, summary, waves):
    n = item["n"]
    key = [system,n]
    groups = defaultdict(list)
    per_block = defaultdict(list)
    for raw in item["samples"]:
        phase, lanes, block, name, nanos, result = raw.split(',')
        lanes, block, nanos = int(lanes), int(block), int(nanos)
        check(nanos >= 0 and result in {"ok","reject","session-limit","busy-create","busy-claim",
                                       "busy-active","busy-stop"}, "invalid outcome")
        groups[phase,lanes,name,result].append(nanos)
        if phase.startswith(("M","solo-")) and (name.startswith("route-") or name in ("last","wall")):
            per_block[phase,lanes,block].append((name,nanos,result))
    for (phase,w,metric,outcome), times in sorted(groups.items()):
        summary.append(key+[phase,w,metric,outcome]+stats(times))
    for op in "P02 P03 P04 P05 P06 P07 P08 P08-create P09 P10 P11 P12 list".split():
        check(len(groups["basic",1,op,"ok"])==10, "missing "+op)
    check(len(groups["first",1,"P01","ok"])==len(groups["reopen",1,"P13","ok"])==1, "boot")
    check(len(groups['control',1,'P13-common','ok'])==2, 'common restart')
    exp = {(g,w,i):32 for (g,w),repeat in expected(n).items() for i in range(repeat)}
    if n==1000:
        exp.update({("M06",w,w):w for w in (2,4,8,16)})
    check(set(exp)==set(per_block), "missing or additional blocks")
    mixes = {
        "M01":"manual goal dag local", "M02":"timer dot",
        "M03":"manual goal dag local timer dot read witness",
        "M04":"manual goal dag local timer dot review impl",
        "M07":"stop revoke read local", "M08":"manual witness local read",
        "M09":"manual read witness stop", "M10":"manual goal dag local timer dot review impl"}
    for k, count in sorted(exp.items()):
        row = per_block[k]
        wall, = [ns for name,ns,value in row if name=="wall"]
        status = Counter(value for name,ns,value in row if name!="wall")
        check(sum(status.values())==count and wall>0, "incomplete wave")
        if k[0]=="M06":
            check(status["ok"]==1 and status["reject"]==count-1, "last slot")
        else:
            names = mixes.get(k[0],k[0].removeprefix("solo-")).split()
            actual = Counter(metric for metric,ns,value in row if metric!="wall")
            check(actual == Counter("route-"+names[i % len(names)] for i in range(count)), "wrong mix")
            check(all(value=="ok" or metric=="route-goal" and value!="reject"
                      for metric,ns,value in row), "wrong refusal")
        failures = sum(v for s,v in status.items() if s.startswith("busy-"))
        waves.append(key+list(k)+[count,status["ok"],status["reject"],status["session-limit"],failures,
                                  wall, round(count*1e9/wall,4),round(status["ok"]*1e9/wall,4)])
    a = item['after']
    count,reserved,current = map(int,item['counts'].split(','))
    check(count==reserved>0 and current>0 and a['parents']==[[count,count,count,count,count*7]]
          and a['saved']==[['SAVED',count]] and a['owner']==[['CLOSED',count]], "local reservations")
    check(all(row[2:]==[1,1] for row in a['race']) and len(a['race'])==(4 if n==1000 else 0),"cap")
    check(item["before"]["all"] == [[n,n or None,n//10 if n else None]], "initial")
    check(all(a[k]==item["before"][k] for k in ("dot","due","review","receipts","impl")), "history")
    check(a["invalidDebit"] == a["unlinked"] == [[0]], 'debit')
    check(a["blocked"]==[[0]] and a['issued']==[[0]], 'active goal')
    check(all(row[2]==31*row[1] and row[3]==(row[1] if row[0]=='COMPLETE' else 0) for row in a["late"]),
          'late adoption')
    manual = sum(row[1] for row in a["late"])
    check(sum(t[1] for t in a["operations"])==a["all"][0][1]==n+manual+len(a["race"]), 'accounting')
    check(sum(t[1] for t in a["operations"] if t[0]=="POSSIBLE")==n//10+len(a["race"]), 'possible')
    check(sum(t[2] or 0 for t in a["operations"])==17*(n-n//10)+manual*31, 'known usage')
    check(len(item["recovery"])==2 and item["trace"], "recovery")
    x,y = item["recovery"]
    check(x["lab"] != y["lab"] and x["manifest"]==y["manifest"], 'backup sources')
    for trial in item["recovery"]:
        check(trial["R04"]==sum(v[1] for v in item["volume"].values()), 'capacity')
        check(len(trial["inventory"])==3, "missing inventory")
        for report in trial["inventory"]:
            elapsed, code, state = report.split(',')
            check(int(elapsed)>0 and ((int(code)==0 and state=="OK") or
                  (int(code)!=0 and state=="OWNERSHIP_UNAVAILABLE" and item['volume']['S'][1]>64*1024**2)),
                  'inventory')
    for col in ('S','C','M','fixed','artifact','witness','git'):
        check(item['volume'][col][1]>0, 'empty medium')
    for i in range(1,12):
        if i!=4:
            metric = f"R{i:02d}"
            summary.append(key+["recovery",1,metric,"measured"]+stats([x[metric],y[metric]]))


def aggregate(folder):
    pin = sha((folder/"identity716.json").read_bytes())
    head = json.loads((folder/"identity716.json").read_bytes())["head"]
    summary, waves = [], []
    for system in ["Windows","Linux"]:
        run = decode(folder/(system+".json"))
        check(run['pin']==pin and run['sha']==head and run['system']==system,"identity")
        check([x['n'] for x in run["levels"]]==[0,100,1000,10000,100000], "scale")
        check(set(run["controls"])==set("M05 receive timer dot multi dag delivery".split()),"control")
        c = run["controls"]
        check(len(c["M05"]["WAITING"])==4 and len(c["M05"]["FENCE"])==16 and
              c["M05"]["host"][-1]=="ADOPTED", "controlled callback")
        check(sorted(x.split(',')[1] for x in c["receive"]["RACE"])==["0","6"], "human race")
        for item in run["levels"]:
            analyze(item,system,summary,waves)
    return summary,waves


def save(folder, out):
    summary, waves = aggregate(folder)
    for name, columns, data in [
        ("summary", "system n phase lanes metric result count min_ms mean_ms p50_ms p95_ms p99_ms max_ms sd_ms", summary),
        ("waves", "system n phase lanes block count ok refused session_limit busy wall_ns offered_per_sec ok_per_sec", waves)]:
        with (out/(name+".csv")).open("w",newline="",encoding="utf8") as stream:
            writer = csv.writer(stream,lineterminator="\n")
            writer.writerow(columns.split())
            writer.writerows(data)
    print("MATCH", len(summary), len(waves))


if __name__ == "__main__":
    save(Path(sys.argv[1]), Path(sys.argv[2]))
