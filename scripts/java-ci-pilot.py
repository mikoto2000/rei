"""Validate the dispatch-only pilot against the fixed, sanitized regression contract."""
import argparse
from collections import Counter
import csv
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sys
import xml.etree.ElementTree as ET

STOCK_SPEC = importlib.util.spec_from_file_location(
    "ci_regression_evidence", Path(__file__).with_name("ci-regression-evidence.py")
)
stock = importlib.util.module_from_spec(STOCK_SPEC)
sys.modules[STOCK_SPEC.name] = stock
STOCK_SPEC.loader.exec_module(stock)

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / ".github/ci/java-pilot-contract.json"
SKIPS = ROOT / "config/test-expected-skips.json"
ARCH_SELECTORS = ROOT / ".github/ci/java-architecture.txt"
MODES = ("control", "timed-09")

def need(ok, message):
    if not ok:
        raise ValueError(message)

def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))

def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()

def instant(value):
    date = datetime.fromisoformat(value)
    need(date.utcoffset() == timezone.utc.utcoffset(date), "Expected UTC timestamp")
    return date.timestamp()

def lanes(contract, mode):
    if mode == "control":
        return tuple(contract["control"])
    shards = contract["timePlan"]["shards"]
    names = tuple(row["name"] for row in shards)
    pinned = stock.architecture_selectors(ARCH_SELECTORS)
    need(names == tuple(f"shard-{i:02d}" for i in range(1, 10))
         and contract["timePlan"]["baseline"] == contract["baseline"]
         and [row["name"] for row in shards if row["architecture"]] == ["shard-01"]
         and pinned <= set(shards[0]["selectors"]), "Invalid timed nine-lane allocation")
    all_selectors = [selector for row in shards for selector in row["selectors"]]
    need(len(set(all_selectors)) == len(all_selectors), "Overlapping shard selectors")
    return names

def architecture_lane(mode):
    return "A" if mode == "control" else "shard-01"

def planned(contract, mode, lane):
    need(lane in lanes(contract, mode), "Unexpected pilot lane")
    if mode == "control":
        return contract["control"][lane]
    return next(row for row in contract["timePlan"]["shards"] if row["name"] == lane)

def selection(contract, lane):
    return "\n".join(planned(contract, "timed-09", lane)["selectors"]) + "\n"

def selection_digest(contract, mode, lane):
    return hashlib.sha256(selection(contract, lane).encode()).hexdigest() if mode == "timed-09" else None

def normalize(p):
    return p.read_bytes().replace(b"\r\n", b"\n").replace(b"\r", b"\n")

def rows_digest(rows):
    return hashlib.sha256(("\n".join(sorted(rows))+"\n").encode()).hexdigest()

def architecture(directory, contract):
    files = set(contract["files"])
    need(directory.is_dir() and {p.name for p in directory.iterdir()} == files
         and all(p.is_file() and not p.is_symlink() for p in directory.iterdir()), "Architecture must contain the exact 12 files")
    fixed = {p.name: hashlib.sha256(normalize(p)).hexdigest() for p in directory.iterdir()}
    need(all(fixed[k] == v for k,v in contract["invariantNormalizedSHA256"].items()),
         "Architecture rule, class, dependency or tools evidence changed")

    tracked_sources = []
    with (directory/"sources.tsv").open(encoding="utf-8-sig",newline="") as stream:
        rows = csv.DictReader(stream,delimiter="\t")
        need(rows.fieldnames == ["path","package","types","lines","kind"], "Invalid Architecture sources header")
        sources = {}
        for row in rows:
            path = row["path"]
            need(path not in sources and path.endswith(".java") and "\\" not in path
                 and not path.startswith("/") and ".." not in path.split("/"), "Unexpected Architecture source")
            kind,types,lines = row["kind"],int(row["types"]),int(row["lines"])
            need(set(row)==set(rows.fieldnames) and row["package"] and types>=0 and lines>=0,
                 "Invalid Architecture source fields")
            if kind=="generated":
                need(path.startswith(("target/generated-sources/","target/generated-test-sources/")),
                     "Unexpected generated Architecture source root")
            else:
                need(kind in ("production","test"),"Unknown tracked Architecture source kind")
                tracked_sources.append("\t".join(row[key] for key in rows.fieldnames))
            sources[path] = (kind,types,lines)
    need(len(tracked_sources)==contract["trackedSourceCount"]
         and rows_digest(tracked_sources)==contract["trackedSourcesSHA256"],"Tracked Architecture source inventory changed")
    production, tracked_types, counted = [], [], Counter()
    with (directory/"type-sizes.tsv").open(encoding="utf-8-sig",newline="") as stream:
        rows = csv.reader(stream,delimiter="\t")
        need(next(rows,None)==["path","type","startLine","endLine","lines"], "Invalid Architecture type-sizes header")
        for row in rows:
            path,typename,start,end,length = row
            first,last,size = map(int,(start,end,length))
            kind,_,lines = sources[path]
            need(typename and 1<=first<=last<=lines and size==last-first+1, "Invalid Architecture type interval")
            counted[path] += 1
            serialized = "\t".join(row)
            if kind!="generated":
                tracked_types.append(serialized)
            if kind=="production":
                production.append(serialized)
    need(sources and all(counted[path]==types for path,(_,types,_) in sources.items()),
         "Architecture source and type inventories differ")
    need(rows_digest(production)==contract["productionTypeRowsSHA256"],
         "Architecture production type inventory changed")
    need(len(tracked_types)==contract["trackedTypeCount"]
         and rows_digest(tracked_types)==contract["trackedTypeRowsSHA256"],"Tracked Architecture type inventory changed")
    return fixed

def context(mode):
    fields = {"run":os.environ["GITHUB_RUN_ID"], "attempt":os.environ["GITHUB_RUN_ATTEMPT"],
              "sha":os.environ["GITHUB_SHA"], "mode":mode}
    need(all(re.fullmatch(r"[1-9][0-9]*",fields[key]) for key in ("run","attempt")) and
         re.fullmatch(r"[a-f0-9]{40}",fields["sha"]), "Invalid Actions context")
    return fields

def prefix(run):
    return f"java-pilot-{run['run']}-{run['attempt']}-{run['mode']}-"

def phases(clock):
    b,e,x=(instant(clock[key]) for key in ("mavenStartedUtc","mavenFinishedUtc","exportFinishedUtc"))
    need(b<e<=x and x-b<1800 and type(clock.get("mavenExit")) is int and clock["mavenExit"]==0,
         "Missing, failed, or out-of-window Maven and export record")
    return b,e,x

def xml_files(directory):
    return {p.name:p for p in directory.glob("TEST-*.xml") if p.is_file() and not p.is_symlink()}

def hashes(directory):
    return {name:digest(file) for name,file in xml_files(directory).items()}

def raw_cases(files, start, end):
    cases = {}
    for file in files.values():
        need(start<=file.stat().st_mtime<=end,"Stale raw XML")
        data = file.read_bytes()
        need(b"<!DOCTYPE" not in data.upper(),"DOCTYPE in raw XML")
        suite = ET.fromstring(data)
        rows = suite.findall("testcase")
        need(suite.tag=="testsuite" and len(rows)==int(suite.attrib["tests"])
             and not int(suite.attrib["failures"]) and not int(suite.attrib["errors"]), "Invalid or failed raw suite")
        count = 0
        for row in rows:
            key = suite.attrib["name"],row.attrib["name"]
            need(key[1] and key not in cases and row.find("failure") is None and row.find("error") is None,
                 "Duplicate or failed raw testcase")
            skipped = row.find("skipped")
            if skipped is None:
                cases[key] = "Passed",""
            else:
                lines = (skipped.text or "").strip().splitlines()
                reason = skipped.get("message") or (re.sub(r"^org\.opentest4j\.TestAbortedException:\s*","",lines[0].strip()) if lines else "")
                cases[key] = "Skipped",reason
                count += 1
        need(count==int(suite.attrib["skipped"]),"Inconsistent raw skips")
    return cases

def jdk():
    release = (Path(os.environ["JAVA_HOME"])/"release").read_text(encoding="utf-8")
    found = re.search(r'^JAVA_VERSION="([a-zA-Z0-9._+-]+)"$',release,re.MULTILINE)
    need(found is not None,"Missing JDK release identity")
    return found[1]

def stamp(contract, run, lane, raw, evidence, art, published_arch, timing):
    expected = planned(contract,run["mode"],lane)
    owns_arch = lane==architecture_lane(run["mode"])
    b,e,x = phases(timing)
    paths = xml_files(evidence)
    need(paths and len(paths)==len(list(evidence.iterdir())) and all(e<=path.stat().st_mtime<=x for path in paths.values()),
         "Missing, stale or unexpected sanitized XML")
    originals = xml_files(raw)
    clean = stock.read_evidence([evidence]).cases
    need(originals.keys()==paths.keys() and raw_cases(originals,b,e)==clean,"Raw and sanitized lane evidence differ")
    artifacts = architecture(art,contract["architecture"]) if owns_arch else {}
    need(not owns_arch or all(b<=p.stat().st_mtime<=e for p in art.iterdir()),"Stale Architecture artifacts")
    need(owns_arch or not art.exists(),"Unexpected Architecture producer")
    need(not (published_arch.exists() or published_arch.is_symlink()),"Unexpected existing Architecture publication path")
    need(stock.summary(clean)=={k:expected[k] for k in ("testCases","skipped","sha256")},
         "Unexpected lane testcase identities or outcomes")
    receipt = {**run,"lane":lane,"clock":timing,"selectionSHA256":selection_digest(contract,run["mode"],lane),
               "xmlSHA256":hashes(evidence), "rawXMLSHA256":hashes(raw), "architectureSHA256":artifacts,
               "image":os.environ.get("ImageOS",""), "imageVersion":os.environ.get("ImageVersion",""), "java":jdk(),
               "mavenWrapper":digest(ROOT/".mvn/wrapper/maven-wrapper.properties")}
    if owns_arch:
        pending = published_arch.with_name(published_arch.name+".pending")
        pending.mkdir()
        for name in sorted(artifacts):
            shutil.copyfile(art/name,pending/name)
        need({p.name:hashlib.sha256(normalize(p)).hexdigest() for p in pending.iterdir()}==artifacts,
             "Verified Architecture files changed before publication")
    stock.write_json(evidence/"receipt.json",receipt)
    if owns_arch:
        pending.rename(published_arch)

def gate(contract, run, artifacts, report):
    labels = lanes(contract,run["mode"])
    names = {prefix(run)+lane for lane in (*labels,"architecture")}
    need(artifacts.is_dir() and {p.name for p in artifacts.iterdir()}==names
         and all(p.is_dir() and not p.is_symlink() for p in artifacts.iterdir()), "Missing or foreign run/attempt artifact")
    arch = architecture(artifacts/(prefix(run)+"architecture"),contract["architecture"])
    combined = {}
    metadata = {}
    for label in labels:
        directory = artifacts/(prefix(run)+label)
        receipt = read(directory/"receipt.json")
        need(all(receipt[key]==value for key,value in run.items()) and receipt["lane"]==label, "Foreign run, attempt, SHA or lane")
        timing = receipt["clock"]
        b,e,x = phases(timing)
        content = hashes(directory)
        need(content and set(content)|{"receipt.json"}=={p.name for p in directory.iterdir()}
             and content==receipt["xmlSHA256"] and content.keys()==receipt["rawXMLSHA256"].keys()
             and all(re.fullmatch(r"[a-f0-9]{64}",h) for h in receipt["rawXMLSHA256"].values()),
             "Unwitnessed or modified lane XML")
        need(receipt["selectionSHA256"]==selection_digest(contract,run["mode"],label),"Selection fingerprint differs")
        own_arch = label==architecture_lane(run["mode"])
        need(receipt["architectureSHA256"]==(arch if own_arch else {}),"Architecture evidence is missing or bound to another lane")
        cases = stock.read_evidence([directory]).cases
        plan = planned(contract,run["mode"],label)
        need(stock.summary(cases)=={k:plan[k] for k in ("testCases","skipped","sha256")} and not combined.keys() & cases.keys(),
             f"Lane identity, outcome, skip reason or duplicate differs: {label}")
        if run["mode"]=="timed-09":
            need({stock.selector(key) for key in cases}==set(plan["selectors"]),f"Selected group mismatch: {label}")
        combined.update(cases)
        metadata[label] = {**stock.summary(cases),"mavenSeconds":round(e-b,3),"exportSeconds":round(x-e,3),
                           **{key:receipt[key] for key in ("image","imageVersion","java","mavenWrapper")}}
    stock.verify_skips(combined,SKIPS)
    need(stock.summary(combined)==contract["baseline"],"Full ID and skip digest differs")
    stock.write_json(report,{**run,"verified":True,"baseline":stock.summary(combined),
                             "lanes":metadata,"architecture":arch})

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command",required=True)
    for name in ("matrix","includes","stamp","gate"):
        cmd = commands.add_parser(name)
        cmd.add_argument("mode",choices=MODES)
        if name in ("includes","stamp"):
            cmd.add_argument("lane")
        if name in ("includes","gate"):
            cmd.add_argument("output",type=Path)
        if name == "stamp":
            cmd.add_argument("raw",type=Path)
            cmd.add_argument("evidence",type=Path)
            cmd.add_argument("architecture",type=Path)
            cmd.add_argument("published_architecture",type=Path)
            cmd.add_argument("clock",type=Path)
        if name == "gate":
            cmd.add_argument("artifacts",type=Path)
    args = parser.parse_args()
    contract = read(CONFIG)
    try:
        if args.command == "matrix":
            print(json.dumps({"lane":lanes(contract,args.mode)},separators=(",",":")))
        elif args.command == "includes":
            need(args.mode=="timed-09","Only the timed plan generates includes")
            with args.output.open("x",encoding="utf-8",newline="\n") as output:
                output.write(selection(contract,args.lane))
        elif args.command == "stamp":
            stamp(contract,context(args.mode),args.lane,args.raw,args.evidence,args.architecture,
                  args.published_architecture,read(args.clock))
        else:
            gate(contract,context(args.mode),args.artifacts,args.output)
    except (ValueError, OSError, KeyError, ET.ParseError) as exc:
        parser.exit(1,f"{parser.prog}: {exc}\n")

if __name__=="__main__":
    main()
