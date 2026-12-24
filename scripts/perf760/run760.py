"""Synthetic before/after measurement for #760 on Windows and WSL2."""
from pathlib import Path
import csv
import json
import os
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
TARGET = ROOT / 'target'
WORK = TARGET / 'perf760'
OUT = ROOT / 'docs/agent-delegation-phase1/implementation-progress/issue-760'
DISTRO = 'Ubuntu-24.04'
WSL_DIR = '/tmp/rei760'


def java_home():
    configured = os.environ.get('JAVA_HOME')
    if configured and (Path(configured) / 'bin' / 'java.exe').exists():
        return Path(configured)
    found = shutil.which('java')
    if found:
        return Path(found).resolve().parent.parent
    raise SystemExit('java not found')


def dependencies():
    text = (TARGET / 'cp760.txt').read_text('utf-8-sig').strip()
    return [part for part in text.split(';') if part]


def windows_classpath():
    parts = [str(WORK / 'classes'), str(TARGET / 'classes')] + dependencies()
    return os.pathsep.join(parts)


def posix(path):
    text = Path(path).as_posix()
    if len(text) > 1 and text[1] == ':':
        text = '/mnt/' + text[0].lower() + text[2:]
    return text


def compile_harness():
    classes = WORK / 'classes'
    classes.mkdir(parents=True, exist_ok=True)
    classpath = str(TARGET / 'classes') + ';' + ';'.join(dependencies())
    subprocess.run(
        [str(java_home() / 'bin' / 'javac.exe'), '-proc:none', '-encoding', 'UTF-8',
         '-cp', classpath, '-d', str(classes),
         str(ROOT / 'scripts/perf760/Retention760.java')], check=True)
    return classes


def run_windows(samples, cycles, overload, threads, per_thread):
    OUT.mkdir(parents=True, exist_ok=True)
    target = OUT / 'Windows.json'
    subprocess.run(
        [str(java_home() / 'bin' / 'java.exe'), '-cp', windows_classpath(),
         'dev.mikoto2000.rei.delegationplan.Retention760', str(target), str(WORK / 'disk'),
         str(samples), str(cycles), str(overload), str(threads), str(per_thread)], check=True)
    return target


def run_wsl(classes, samples, cycles, overload, threads, per_thread):
    stage = WORK / 'wsl-stage'
    if stage.exists():
        shutil.rmtree(stage)
    shutil.copytree(TARGET / 'classes', stage / 'classes')
    shutil.copytree(classes, stage / 'classes', dirs_exist_ok=True)
    archive = WORK / 'wsl760.zip'
    with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as bundle:
        for file in sorted(stage.rglob('*')):
            if file.is_file():
                bundle.write(file, file.relative_to(stage))
    classpath = ':'.join([WSL_DIR + '/classes'] + [posix(part) for part in dependencies()])
    target = OUT / 'Linux.json'
    OUT.mkdir(parents=True, exist_ok=True)
    script = (
        'set -euo pipefail\n'
        f'rm -rf {WSL_DIR}\nmkdir -p {WSL_DIR}\n'
        f'python3 -c "import zipfile;zipfile.ZipFile(\'{posix(archive)}\').extractall(\'{WSL_DIR}\')"\n'
        f'java -version 2>&1 | head -1\n'
        f'printf "%s\\n" "-cp" "{classpath}" "dev.mikoto2000.rei.delegationplan.Retention760" '
        f'"{posix(target)}" "{WSL_DIR}/disk" "{samples}" "{cycles}" "{overload}" {threads} {per_thread} '
        f'> {WSL_DIR}/args.txt\n'
        f'java @{WSL_DIR}/args.txt\n'
    )
    script_path = WORK / 'wsl760.sh'
    script_path.write_text(script, encoding='utf-8', newline='\n')
    subprocess.run(['wsl.exe', '-d', DISTRO, '--', 'bash', posix(script_path)], check=True)
    return target


def ms(nanos):
    return round(nanos / 1_000_000, 3)


def check(doc):
    capacity = doc['capacity']
    timing = doc['timing']
    concurrency = doc['concurrency']
    restart = doc['restart']
    failure = doc['failure']
    limit = doc['environment']['limit']
    checks = {}
    checks['bounded'] = (capacity['productMaxRetained'] <= limit
                         and capacity['productOverloadMaxRetained'] <= limit
                         and capacity['productOverloadAccepted'] == limit)
    checks['collected'] = (capacity['productRetainedAfterExpiry'] == 0
                           and capacity['productOverloadAfterExpiry'] == 0
                           and capacity['productLeftover'] == 0
                           and capacity['productPendingTimersAfterDrain'] == 0)
    for op in ('Admit', 'State', 'Continue'):
        for tier in ('Normal', 'NearLimit'):
            name = f'product{op}{tier}'
            control = 'control' + name[len('product'):]
            checks['p95_' + name] = (timing[name]['p95'] <= timing[control]['p95'] + 1_000_000)
    checks['p95_concurrency'] = (concurrency['admit']['p95'] <= 10_000_000
                                 and concurrency['state']['p95'] <= 10_000_000)
    checks['p95_release'] = timing['productRelease']['p95'] <= 10_000_000
    checks['no_deadlock'] = not concurrency['deadlock'] and not concurrency['errors']
    checks['disk_zero'] = doc['diskDelta'] == 0
    checks['restart_empty'] = (restart['newBootState'] == 'NOT_RETAINED'
                               and restart['newBootCandidate'] is True
                               and restart['newBootSize'] == 0)
    checks['failure_retained'] = (failure['retryScheduledAfterFailure'] == 1
                                  and failure['retainedAfterFailedReap'] == 'CANDIDATE'
                                  and failure['retainedAfterRecovery'] == 0)
    return checks


def summarize():
    rows = []
    summary = {}
    for environment, name in (('Windows', 'Windows.json'), ('WSL2', 'Linux.json')):
        document = json.loads((OUT / name).read_text('utf-8'))
        checks = check(document)
        summary[environment] = {'environment': document['environment'],
                                'checks': checks,
                                'pass': all(checks.values())}
        timing = document['timing']
        rows.append([environment, 'capacity', 'productMaxRetained',
                     document['capacity']['productMaxRetained']])
        rows.append([environment, 'capacity', 'productOverloadRetained',
                     document['capacity']['productOverloadRetained']])
        rows.append([environment, 'capacity', 'productCollected',
                     document['capacity']['productCollected']])
        rows.append([environment, 'capacity', 'controlRetained',
                     document['capacity']['controlRetained']])
        rows.append([environment, 'memory', 'productDeltaAt64',
                     document['memory']['productDeltaAt64']])
        rows.append([environment, 'memory', 'controlDeltaAt1000',
                     document['memory']['controlDeltaAt1000']])
        for key, value in timing.items():
            if value is None:
                continue
            rows.append([environment, 'timing', key, ms(value['p50'])])
            rows.append([environment, 'timing', key + '.p95', ms(value['p95'])])
            rows.append([environment, 'timing', key + '.p99', ms(value['p99'])])
        for key in ('admit', 'state'):
            rows.append([environment, 'concurrency', key + '.p95', ms(document['concurrency'][key]['p95'])])
        rows.append([environment, 'disk', 'delta', document['diskDelta']])
        for key, value in checks.items():
            rows.append([environment, 'check', key, value])
    OUT.mkdir(parents=True, exist_ok=True)
    with (OUT / 'summary.csv').open('w', encoding='utf-8', newline='') as handle:
        writer = csv.writer(handle)
        writer.writerow(['environment', 'group', 'metric', 'value'])
        writer.writerows(rows)
    (OUT / 'checks.json').write_text(json.dumps(summary, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    return summary


def main():
    samples = int(os.environ.get('REI760_SAMPLES', '2000'))
    cycles = int(os.environ.get('REI760_CYCLES', '100'))
    overload = int(os.environ.get('REI760_OVERLOAD', str(64 * 100)))
    threads = int(os.environ.get('REI760_THREADS', '4'))
    per_thread = int(os.environ.get('REI760_PER_THREAD', '1000'))
    targets = sys.argv[1:] or ['windows', 'wsl2', 'summary']
    classes = compile_harness() if ('windows' in targets or 'wsl2' in targets) else None
    if 'windows' in targets:
        run_windows(samples, cycles, overload, threads, per_thread)
    if 'wsl2' in targets:
        run_wsl(classes, samples, cycles, overload, threads, per_thread)
    if 'summary' in targets:
        summary = summarize()
        if not all(entry['pass'] for entry in summary.values()):
            raise SystemExit('criteria failed')


if __name__ == '__main__':
    main()
