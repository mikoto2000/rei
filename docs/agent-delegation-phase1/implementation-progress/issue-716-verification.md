# #716　検証記録と再現手順

[計画](issue-716-performance-plan.md)・[総括](issue-716-final-assessment.md)・[計測コード](../../../scripts/perf716)・[原測定と集計](issue-716)

## 版と制約

2026-12-21 に fetch --prune。開始 main は `103eec49b5f54c8f07dc8177beb918c32b6f4fdb`。第一親の履歴で #717（77d488162）、#726（638a542d0）、#727（3f3770ae4）、#730 を確認。#730 後の [Java](https://github.com/mikoto2000/rei/actions/runs/50631066695)、[静的解析](https://github.com/mikoto2000/rei/actions/runs/50631066750)、[Client](https://github.com/mikoto2000/rei/actions/runs/50631066800) は再実行を含む9ジョブ成功。以後の追加変更は開始時点で0。ローカル main と元の作業ツリーの変更33件、別 checkout、公開先を操作しない。

評価実装は `1f0d0e266530c2bbe6f1e108fe84c2f8fef60277`。Windows の新規 checkout で製品とテストをコンパイルし、JDK 25 で 9-B peer と計測コードを別の target/rehearsal-classes に出力。既存テストの複製に、追加開示の二次承認直前で WAITING を再照会する呼出しを1か所挿入する。通常 Maven テストは原版を使う。テストツリーと製品、CI、依存物、DB 定義は変更しない。再利用した [peer](../../../scripts/rehearsal/peer.py) は使い捨ての合成設置、専用 home、許可した環境変数だけで JVM を起動する。

### 測定手順

新しい専用 checkout を上記評価実装で用意する。Windows x64、JDK 25、Python 3.12、Git、Maven オフライン依存物、Ubuntu-24.04 の WSL2 が必要。生成物・合成 DB の保管先は専用 target と WSL の /tmp。空きが20 GiBを切る場合は着手しない。手動で開始する。通常テストや他の測定と重ねない。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHONUTF8='1'
.\mvnw.cmd -o -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test' test-compile
python -B scripts/perf716/build.py
python -B scripts/perf716/material716.py bundle
# 出力した2つの SHA-256 を順に使う。失敗時はその場で停止する。
$pin=(Get-FileHash target/identity716.json).Hash.ToLowerInvariant()
$transport=(Get-FileHash target/transport716.zip).Hash.ToLowerInvariant()
python -B scripts/perf716/collect716.py $pin
wsl.exe -d Ubuntu-24.04 -- env JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 python3 -B scripts/perf716/material716.py $pin $transport
python -B scripts/perf716/aggregate716.py target target
python -B scripts/perf716/validate716.py target
```

コンパイル日時や改行、JDK、依存物が変わり得る。再生成時は新規 pin を採り、今回の出力と混ぜない。Windows と WSL2 に載せた材料は[目録](issue-716/identity716.json)で照合。classes 4,164、test-classes 2,545、専用出力21、依存物325の順序とハッシュを含む。転送 ZIP は Windows 側 target にあり、当該 checkout から再生成できる。pin は `92bf86fb2d66c1d31c10937e27fd512e8da7cb0708d2483fb8cdc40163a0ea9c`、転送 SHA-256 は `6b3f0b963a0ebd7430d2b29fccb67945e8320259fe429a21b42c16f637cc961e`。WSL 内で再検査し Linux 側に新規展開したファイルから起動する。時刻と乱数を含む DB、隔離 Git、承認記録、作業コピーは公開しない。各試行の lab は該当 JSON の run.environment.db 配下。保全する生データは Git 内の JSON とし、作業 DB はローカルの一時資材。個別の復元点は recovery の lab・point・manifest で突合できる。digest は内容の照合に使用し、第三者署名を保証しない。

保存済みの測定だけを再集計する場合は提出版のルートで以下を実行する。生成済みの CSV は target に再作成される。

```powershell
$proof='docs/agent-delegation-phase1/implementation-progress/issue-716'
New-Item -ItemType Directory -Force target | Out-Null
python -B scripts/perf716/aggregate716.py $proof target
python -B scripts/perf716/validate716.py $proof
Get-FileHash "$proof/*.json","$proof/*.csv","target/summary.csv","target/waves.csv"
```

## 予備試験の失敗と是正

- 合成 Dot 履歴を Python で直接 S に書いた試行は rei_grant_writer_40 がないため拒否された。既存の StoragePeer と StorageDatabase.transaction に通す。Windows の Python SQLite には dbstat がないため、共通比較はファイル長・実行計画・実測に限定する。
- 1千件 M01 の Goal claim で SQLITE_BUSY。C の接続は製品の MemoryDataSourceConfiguration と同じ SQLiteDataSource、busy_timeout 5000 に合わせた。同じ Session で RUNNING が重なると agent_goals_running_session の制約による拒否も発生。再試行を加えず、該当する制約とエラー番号5の段階だけを記録し、他の異常は中断する。前の段階で stop が失敗し RUNNING が1件残った試行がある。再発行・解消せず、後続の独立した投入群が一律に拒否されないよう各群に新しい Session を割り当てた。同一群の Goal は同じ Session を使う。
- 10万件で全1万 Goal を STOPPED とした試行は Project 上限256で新規作成を拒否。現行の数え方（COMPLETED と CANCELLED を除外）を維持し、STOPPED を最大100、その他を CANCELLED とした。追加 Operation の目標件数に変更なし。
- 追加開示の負の連番は proof と detail をピリオドで連結する。proof 単独の検査が HOLD となったため、9-B と同じ内容とファイル集合の検査に修正。13段階、状態15件の28件、二次承認前の応答送信0件を再確認した。
- 予備試験は本測定と混ぜない。Windows の長い一括ファイル生成コマンドが OS の長さ制限で起動前に失敗したため、分割して保存した。

- Windows 20万の補助実行1回目は2回の復元まで通過後、集計時に local reservations で停止。SQL 抽出直後のタプルと保存済み配列の比較が原因。ログで親/予約/起動=30/30/30を確認し、補助呼出しも主系列と同様に JSON を経由した。初回を除外して両環境で全再計測した。WSL の一時領域は終了後の容量確認時に既になかったため、補助試験は新規展開とした。
- 自己照合時の一時的な読取コマンドは相対パスの as_uri と、対照群 controls や復元後 volume を持たない系列への表作成時の参照でそれぞれ停止。絶対パスと追加系列専用の集計に直して再確認した。いずれも計測済みファイルへの書込みなし。

## 検証結果

| 対象 | 総数 | 成功 | 失敗 | エラー | Skip |
|---|---|---|---|---|---|
| Windows Backend | 11,123 | 11,113 | 0 | 0 | 10 |
| WSL2 関連 | 1,224 | 1,224 | 0 | 0 | 0 |
| 軽量 CLI | 230 | 230 | 0 | 0 | 0 |
| 9-B の専用回帰 | 20 | 20 | 0 | 0 | 0 |
| 集計の対照 | 3 | 3 | 0 | 0 | 0 |

- Maven 3.10.2、Windows JDK 25、Windows 11 Pro 10.0.26300、i9-12900、24論理 CPU、133,952,812 KiB。C ドライブは Samsung 990 PRO 4TB NVMe。WSL2 Ubuntu 24.04.5、kernel 6.18.58.1、24論理 CPU、65,715,104 KiB、/tmp は ext4、JDK 25.0.5.1。測定は両環境で同じクラス、SQLite JDBC 3.54.1.0。Python 3.12.10 / 3.12.3、Python SQLite 3.49.1 / 3.45.1、Git 2.55.0.windows.5 / 2.43.0。JVM に明示的な heap や GC チューニングなし。最大 heap 32,178,700,288 / 16,827,547,648 B。-Duser.home、-Djava.io.tmpdir は各 lab。OS キャッシュは落としていない。VM、DB の配置と開始 UTC は生データ内。Win→WSL の順で本試験を行った。
- Windows 1,568 XML を再集計。全体は9-B 同数で追加 Skip なし。Migration を含むクラス112件、Inventory 61件、PlanShellExecution 353件、DelegationShellIntegration 242件、implementation 59件、fixedreview 13件、goal 224件、dot 47件、checkpoint 250件はすべて成功（重複し得る抜粋）。従来の Skip は WslPlanAppServerProcess、DocumentRendererProcess、FileWriteBenchmark 2、ReadingEfficiencyBenchmark 2、StructuredHttpBenchmark、AnswerGenerationIoBenchmark、StorageReadReuse、OfficialHolidayCsv。
- Windows package / verify は初回成功（約83分）。ArchUnit 1、Architecture Guard 5、ArchitectureSourceReport 1成功。Spotless 全3,668件変更不要、Checkstyle と SpotBugs は0件、CI 静的解析ゲート PASS。静的解析ゲートの正常・異常系9件、partition と性能報告の対照、#727 の診断16件成功（意図した timeout を含む）。PowerShell の NoTypeInformation 非推奨警告あり。WSL2 127コンテナ、1,974.956秒、転送 SHA-256 `5c9a98d4a2428d56d071be0450cac1bbc4e7ffd6fab7d953739781eafe8e88ee`。軽量 CLI は224+6。Native は main 292、test 16、commands 39、fields 86、records 15の静的照合のみ。
- 回帰は計測コードの完成前から開始し、製品・テスト・ビルド入力は基点から全て同じ。計測コードは Maven 対象外で通常回帰に加えない。今回の S28 / S43 の custody・loss・evidence・history・manifest 20件は86.364秒、既存の保存済み85件ずつは18シナリオ・47構成・16中断・製品2・単体20を照合。主計測は初回完走。両環境の5規模と各7対照の digest、1,312行の分布、88区間の CSV 再生成一致。validate は分位境界、完了 digest、欠落・二重化・台帳差異など10変異を含む。補助系列は各1規模の本体のみ別検査。ログは専用 target の win716.log、related716.log、terminal716.log、qa9.log、native716.log、measure-windows.log、measure-linux.log、more-windows.log（除外）、more-windows2.log、more-linux.log。
- 正本 SHA-256 は Windows `ed3a61ca7b8c18df63c2843fa1a4d14c4912920388021174eb02e5b6a713980d`、Linux `a279d7d88bf01901cc29f3438df0c72530222f2397e3b27a758c4cf0a03ebabc`。20万追加 Windows `b0b8f5a909f41cbc60a575feb228b70c72a4fa63e212f1b51743f81d4229ae79`、Linux `c4e6f483e8e52988be2fc5f7a64ae5a7b4098f0cb258e155e75f02cedde8433c`。summary.csv `e58efd7e9ca9b89c320ca48e165207669808e1e21d011126eb659111da43ebbf`、waves.csv `fd61776e4ea6c958626d3ea164eae5833bd6502b24cb46a632789a183239383a`。保存形式はこのフォルダのみ固定。

## 回帰を再現する条件

旧 Windows 診断の16件を再現する場合は、[評価版 1f0d0e26 の専用テスト](https://github.com/mikoto2000/rei/blob/1f0d0e266530c2bbe6f1e108fe84c2f8fef60277/.github/ci/test-full-test.ps1) を含む当時の専用 checkout で `./.github/ci/test-full-test.ps1` を実行する。

- 初期値を含まない別の専用 checkout を使う。テスト専用 Windows Codex 版確認用 exe の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`、Copilot 2.0.12 の win32-x64 ツリーは `bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce`。既存の検証専用コピーから target/codex.exe、target/win32-x64 を用意した。実ユーザーのログインは使わない。WSL の転送は [既存手順](../../../scripts/delegation-wsl.py) に従う。コンパイル済み Windows の current と test、専用 Linux runtime と launcher を渡す。
- [9-B の再現手順](review-r118-r122-verification.md)の旧 S28（df502f9a4d4357448a03656ebc5259048196c9e8）の使い捨てビルドと現行 S43 と peer を使う。測定手順の最初の test-compile、build.py までを先に行い、v28 は下記コマンドで初めて作る。保存された両環境各85件の照合と、今回の単体20件の新規実行を分けた。全旧世代の再実行は含まない。

```powershell
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$sdk=(Resolve-Path target/win32-x64).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -o '-Pfull,quality' "-Drei.test.copilot.runtime=$sdk" "-Drei.test.copilot.tree=$tree" verify
./.github/ci/static-analysis-gate.ps1
./.github/ci/test-static-analysis-gate.ps1
./scripts/test-check-test-partition.ps1
./scripts/test-test-performance-report.ps1
.\mvnw.cmd -o -f terminal/pom.xml clean verify
python -B scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 -B scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
$version,$commit=(Get-Content scripts/rehearsal-versions.txt -First 1).Split(' ')
if($version -ne '28'){throw 'wrong version'}
New-Item -ItemType Directory target/v28 | Out-Null
git archive --format=tar --output=target/v28/source.tar $commit -- pom.xml src/main .mvn
tar -xf target/v28/source.tar -C target/v28
.\mvnw.cmd -o -f target/v28/pom.xml -Pfull compile
if($LASTEXITCODE){throw 'failed v28 build'}
Set-Content target/v28/compiled.txt $commit -Encoding ascii
python -B -c "import sys,unittest;sys.path.insert(0,'scripts/rehearsal');import peer;peer.frozen=True;unittest.main(module=None,argv=['test','-v','test_custody','test_loss','test_evidence','test_history','test_manifest'])"
python -B scripts/rehearsal/compare.py 2191720bb74656f06bbe073c990a86a084d74de23cf5d4167e6a24c6f0e8bb56 b778f1a1ddc722a2e990fb3f43e788ac4c14f158 docs/agent-delegation-phase1/implementation-progress/review-r118-r122
$cp=(Get-Content -Raw target/parent-cp.txt).Trim().Replace('\','/')
Set-Content -Encoding utf8NoBOM target/native.args ('-cp "target/classes;'+$cp+'"')
java '@target/native.args' scripts/DelegationNative.java
git diff --check 103eec49b5f54c8f07dc8177beb918c32b6f4fdb HEAD
```

## 追加の20万件の再現

計画5段階の結果ファイルを変更せず、同じ版・分布・検査のまま M09 と M10 各2区間と復元2試行を追加した。容量と長さに余裕があったため。比較への追加は補助系列に限る。WSL の /tmp はディストリビューションの停止後に消えるため、ZIP をもう一度照合して専用領域に展開し、終了前に生データを退避した。主系列の Linux 一時 DB は停止後に存在しないことを確認した。Windows の作業 DB は専用 checkout に残す。以下は今回実行した手順。再ビルドした場合は2つの digest を新規生成した値に置き換える。

```powershell
$pin='92bf86fb2d66c1d31c10937e27fd512e8da7cb0708d2483fb8cdc40163a0ea9c'
$more=@'
import sys,time,datetime,platform,shutil
from pathlib import Path
sys.path.insert(0,"scripts/perf716")
import collect716 as c,aggregate716 as a,run716 as r
pin=sys.argv[1]
osname=platform.system()
path=Path("target")/(osname+"-200000.json")
assert not path.exists() and shutil.disk_usage("target").free>20*1024**3
sha=c.material716.verify(pin)
meta=c.environment()
start=datetime.datetime.now(datetime.timezone.utc).isoformat()
t=time.monotonic()
cpu=c.load()
x,root=r.attempt(200000)
r.product_checks(x)
r.recovery(x,root)
x.update(start=start,seconds=time.monotonic()-t,cpu_ticks=[cpu,c.load()])
a.analyze(a.json.loads(c.encode(x)),osname,[],[])
assert c.material716.verify(pin)==sha
data=dict(system=osname,sha=sha,pin=pin,environment=meta,levels=[x])
with path.open("xb") as f:
    f.write(c.encode(dict(run=data,complete=c.digest(c.encode(data)))))
print(osname, x["seconds"], c.digest(path.read_bytes()))
'@
$more |python -B - $pin *> target/more-windows2.log
$v=$LASTEXITCODE;Get-Content target/more-windows2.log -Tail 3;if($v){exit $v}
$preamble=@'
import sys,json,os,hashlib,zipfile,tempfile,shutil
from pathlib import Path
cwd=Path.cwd()
pack=Path("target/transport716.zip")
assert hashlib.file_digest(pack.open("rb"),"sha256").hexdigest()==sys.argv[2]
tmp=Path(tempfile.mkdtemp(prefix="perf716-",dir="/tmp"))
with zipfile.ZipFile(pack) as z:
    assert all((tmp/p).resolve().is_relative_to(tmp) for p in z.namelist())
    z.extractall(tmp)
os.chdir(tmp)
deps=json.loads(Path("target/identity716.json").read_bytes())["material"]["deps"]
Path("target/parent-cp.txt").write_text(":".join(str(tmp/"libs"/str(i)/v/p) for i,(p,v,_) in enumerate(deps)))
os.environ.update(HOME=str(tmp),TMPDIR=str(tmp))
tempfile.tempdir=str(tmp)

'@
$save=@'
with path.open("rb") as src,(cwd/path).open("xb") as out:
    shutil.copyfileobj(src,out)
'@
($preamble + "`n" + $more + "`n" + $save) |wsl.exe -d Ubuntu-24.04 -- env -i LANG=C.UTF-8 PATH=/usr/bin:/bin JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 python3 -B - $pin 6b3f0b963a0ebd7430d2b29fccb67945e8320259fe429a21b42c16f637cc961e *> target/more-linux.log
$v=$LASTEXITCODE;Get-Content target/more-linux.log -Tail 4;if($v){exit $v}
Get-FileHash target/*-200000.json
```

追加系列のみの保存済み結果を再検査する場合も上で定義した $proof を使う。

```powershell
@'
import sys,json,hashlib
from pathlib import Path
sys.path.insert(0,"scripts/perf716")
import aggregate716 as a
d=Path(sys.argv[1])
pin=hashlib.sha256((d/"identity716.json").read_bytes()).hexdigest()
for os in ("Windows","Linux"):
    v=a.decode(d/(os+"-200000.json"))
    assert v["pin"]==pin and v["system"]==os and v["sha"]==json.loads((d/"identity716.json").read_bytes())["head"]
    x,=v["levels"]
    assert x["n"]==200000
    summary,waves=[],[]
    a.analyze(x,os,summary,waves)
    print(os, [s for s in summary if s[2:5]==["basic",1,"P06"]],waves)
'@ | python -B - $proof
```

## 自己レビュー

性能短縮のために承認・独立証明・復元時の全行比較を省略していない。実運用と合成の区別、M05 と M06 の母集団、BUSY による停止未達、P13 の交絡、追加系列の別扱い、復元後の発行禁止を照合した。Windows 6規模の元 DB と12の復元先を再読し、12点の manifest と direct の結果が一致。両 OS の全規模で未確認 token は NULL、RUNNING は busy-stop、READY は busy-claim と同時 Session 制約の合計に一致。補助実行に対する集計の入力形式を直し、専用 checkout で次の照合も行った。保存 DB は Git に含めないため、以下は当該 Windows 設置が残る場合の手順。

```powershell
@'
import sys,json,hashlib
from pathlib import Path
sys.path.insert(0,"scripts/perf716")
import run716 as r,aggregate716 as a
folder=Path("docs/agent-delegation-phase1/implementation-progress/issue-716")
for name in ('Windows.json','Windows-200000.json'):
 j=a.decode(folder/name)
 for b in j['levels']:
  def read(p):
   assert json.loads(r.encode(r.direct(p)))==b['after']
  lab=Path('target').resolve()/b['lab']
  read(lab/'source')
  for t in b['recovery']:
   p=Path('target').resolve()/t['lab']
   read(p/t['restored'])
   assert r.digest(r.encode(r.files(p/t['point'])))==t['manifest']
  print(b['n'],"OK")
for name in ('Windows.json','Linux.json','Windows-200000.json','Linux-200000.json'):
 j=a.decode(folder/name)
 for b in j['levels']:
  c=b['after']
  assert all(row[2] is None for row in c['operations'] if row[0]=='POSSIBLE')
  assert all(len(z['manifest'])==64 for z in b['recovery'])
  g=dict(c['goals'])
  reasons=[v.split(',')[-1] for v in b['samples']]
  assert g.get('RUNNING',0)==reasons.count('busy-stop')
  assert g.get('READY',0)==reasons.count('busy-claim')+reasons.count('session-limit')
  assert all(k not in reasons for k in ('busy-create','busy-active'))
  assert len(c['late'])==2
  assert all(int(x['R10'])>=int(x['R07'])>0 for x in b['recovery'])
  assert all(s.split(',')[1]==('0' if b['n']<=10000 else '5') for x in b['recovery'] for s in x['inventory'])
 print(name,'status and stop OK')
'@ | python -B -
```

## 独立レビュー

初回対象 `7e219882b66c1bd09eac73206d56d7b3c88bc92c`。実装と分離した担当が読み取り専用で確認し **GO**。評価方法と提出証拠に対する判定。実環境の有効化、性能 SLA、移行の許可は含まない。

| 依頼 §18 | 確認範囲と根拠 |
|---|---|
| 1〜3 | P/M/S/R の要求、事前コミット ac3f46b77 の暫定基準・縮退条件、11課題の分担と旧資材再利用を照合。Issue 本文・状態の取得は実装担当の記録を確認 |
| 4〜7 | S43 への直接投入と製品の呼出し、背景の分布、主5規模と20万、1〜16並列の同一 S/C/ParentBoot を確認。全経路同時発行は未評価 |
| 8〜9 | JSON 4本・pin・完了 digest と ZIP のスクリプト、コンパイル3組と依存物325件を照合。操作等12,204標本を独自再集計し主 CSV 1,312行・88区間の全列が一致。p99 の制限を確認 |
| 10〜11 | Windows 元6組・復元先12組を直接再読。元の親受付計384件と復元各組の S/C コマンド、固定応答版・参照・本文 hash、root/child 証跡、消費、未確認曝露、Goal、保護資料を照合。7製品対照の M05 28件、人間受領1件、timer/dot 各 Goal 受領1件等を確認。12点のファイル・容量・閉鎖・後続拘束・破損候補と両 OS の24試行の記録を突合 |
| 12〜14 | OS 別条件、6区間の資源変化と容量を照合。Windows の不変 DB で SQL 3種を6規模各初回+10回再計測。計画・結果一致。exposure 中央値は順に0.0023、0.0146、0.1451、9.5576、105.9919、212.4526 ms、seek 0.0011〜0.0016 ms |
| 15〜16 | A1、A3 優先、測れた範囲と推定の区別を確認。長期連続運転、上位の救済、外部停止と別 owner の実復帰は未確認 |
| 17〜18 | Windows 1,568 XML と軽量 CLI 39 XML を独自再集計。WSL2 とゲートはログ確認。専用実行、計測版以降の差分、文書参照と差分検査を確認 |
| 19〜20 | 既存安全判定を維持。性能は NEEDS_IMPROVEMENT、9-C は該当対象未確定のため HOLD、#716 を一律の開始条件としない |

独立担当が再実行したのは読み取り専用 SQL、再集計と直接照合。Java の負荷試験・障害注入・復元・全体回帰は提出した結果の検証に限定し、消失した WSL の一時 DB は再読していない。阻害指摘0。非阻害3件のうち M02 の合成発火履歴と Local の不明状態を[測定結果](issue-716-performance-results.md)で明示し、もう1件の初期化・停止・再起動の反復を下記で補った。

## 初期化と停止の追加反復手順

主計測とは別の新規設置を同じ実装で1組ずつ作成。初回系列では P01、混在後 P13 がそれぞれ1標本、P11-ledger が5標本しかなかったため、主5規模で負荷投入までを再実行した。再起動・初期化を各計2標本、停止を各計10標本とし、初回と追試の順序が分かるように分けて保存した。20万は探索用1系列のまま。既に2復元を終えた障害試験と単発の別設置製品対照は繰り返さない。初回の CSV と主系列は変更しない。ログは target/repeat-windows.log、target/repeat-linux.log。

```powershell
$pin='92bf86fb2d66c1d31c10937e27fd512e8da7cb0708d2483fb8cdc40163a0ea9c'
$more=@'
import sys,time,datetime,platform,shutil
from pathlib import Path
sys.path.insert(0,"scripts/perf716")
import collect716 as c,aggregate716 as a,run716 as r
pin=sys.argv[1]
osname=platform.system()
path=Path("target")/(osname+"-repeat.json")
assert not path.exists()
sha=c.material716.verify(pin)
data=dict(system=osname,sha=sha,pin=pin,environment=c.environment(),levels=[])
for scale in c.LEVELS:
    assert shutil.disk_usage("target").free>20*1024**3
    start=datetime.datetime.now(datetime.timezone.utc).isoformat()
    t=time.monotonic()
    cpu=c.load()
    x,root=r.attempt(scale)
    r.product_checks(x)
    x.update(start=start,seconds=time.monotonic()-t,cpu_ticks=[cpu,c.load()])
    assert x["trace"]
    for phase,op,k in (("first","P01",1),("basic","P11-ledger",5),("control","P13-common",2),("reopen","P13",1)):
        v=[s for s in x["samples"] if s.split(",")[0]==phase and s.split(",")[3]==op and s.endswith(",ok")]
        assert len(v)==k
    data["levels"].append(x)
    print("verified",scale,x["seconds"],flush=True)
assert c.material716.verify(pin)==sha
with path.open("xb") as f:
    f.write(c.encode(dict(run=data,complete=c.digest(c.encode(data)))))
print(osname,c.digest(path.read_bytes()))
'@
$more |python -B - $pin *> target/repeat-windows.log
$v=$LASTEXITCODE;Get-Content target/repeat-windows.log -Tail 3;if($v){exit $v}
$preamble=@'
import sys,json,os,hashlib,zipfile,tempfile,shutil
from pathlib import Path
cwd=Path.cwd()
pack=Path("target/transport716.zip")
assert hashlib.file_digest(pack.open("rb"),"sha256").hexdigest()==sys.argv[2]
tmp=Path(tempfile.mkdtemp(prefix="perf716-",dir="/tmp"))
with zipfile.ZipFile(pack) as z:
    assert all((tmp/p).resolve().is_relative_to(tmp) for p in z.namelist())
    z.extractall(tmp)
os.chdir(tmp)
deps=json.loads(Path("target/identity716.json").read_bytes())["material"]["deps"]
Path("target/parent-cp.txt").write_text(":".join(str(tmp/"libs"/str(i)/v/p) for i,(p,v,_) in enumerate(deps)))
os.environ.update(HOME=str(tmp),TMPDIR=str(tmp))
tempfile.tempdir=str(tmp)

'@
$save=@'
with path.open("rb") as src,(cwd/path).open("xb") as out:
    shutil.copyfileobj(src,out)
'@
($preamble + "`n" + $more + "`n" + $save) |wsl.exe -d Ubuntu-24.04 -- env -i LANG=C.UTF-8 PATH=/usr/bin:/bin JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 python3 -B - $pin 6b3f0b963a0ebd7430d2b29fccb67945e8320259fe429a21b42c16f637cc961e *> target/repeat-linux.log
$v=$LASTEXITCODE;Get-Content target/repeat-linux.log -Tail 4;if($v){exit $v}
Get-FileHash target/*-repeat.json
```

次のコマンドは保存した追加系列の検査。前記の $proof と JAVA_HOME を使う。Windows の作業 DB が手元にある場合に限り原本も照合する。

```powershell
@'
import json,sys,hashlib
from pathlib import Path
sys.path.insert(0,"scripts/perf716")
import aggregate716 as a,run716 as r
d=Path(sys.argv[1])
for os in ("Windows","Linux"):
    x=a.decode(d/(os+"-repeat.json"))
    ref=a.decode(d/(os+".json"))
    assert x['system']==os and (x['sha'],x['pin'])==(ref['sha'],ref['pin'])
    assert [b['n'] for b in x['levels']]==[0,100,1000,10000,100000]
    for b,old in zip(x['levels'],ref['levels']):
        assert b['lab']!=old['lab'] and b['before']==old['before']
        assert b['after']['operations']==old['after']['operations']
        for k in ('before','after'):
            b[k]={s:list(map(tuple,z)) for s,z in b[k].items()}
        r.product_checks(b)
        m={}
        for s in b['samples']:
            g,w,i,op,t,h=s.split(',')
            m.setdefault((g,op),[]).append(int(t))
        if os=='Windows' and Path("target",b['lab'],"source").exists():
            assert r.direct(Path("target",b["lab"],"source").resolve())==b["after"]
        print(os,b['n'],[a.stats(m[k])[:4] for k in [('first','P01'),('basic','P11-ledger'),('reopen','P13')]])
'@ |python -B - $proof
```

追加結果の SHA-256 は Windows `5c4dd7b94960f7dc3e7d57fee10745673a23373cd57408bac47e095b0acb392c`、WSL2 `a1dd8f3a574c0a6a2710488e53bfbb3a863aba4c245a9a035096ba85cf74e3b0`。各5規模・全10設置で初回と異なる lab、初期台帳同値と終了時の操作状態別件数・使用量・採用数の一致を確認。Windows 追加5組は原本を再読した。

## 独立再レビューと提出検査

対象 `0e8f2686301bec55303cf2b9e53357909a3d5372`。追加系列も **GO**、初回指摘3件解消、阻害事項0。独立担当は追試10設置10,822標本を独自に集計し、補足表10行の全列、P06、Windows 1千件の非 idle 32.5%、投入・環境・pin・digest と初期台帳を照合した。独立再集計の初回は Windows の出力文字コードで停止し、UTF-8 に切り替えて全件照合。1千件16並列の成功分 p95 は2,234.16 / 2,082.72 ms。追試の停止段階の BUSY は6 / 2件で RUNNING と一致した。

Windows 追試5組を読み取り専用で確認し、親受付354件の両 DB、保存応答本文・版と独立証跡、各7 token 小計と不明フラグ、原資、Goal、保護物を突合。1千件の最終枠は30件中4消費で Grant 勝者1件。WSL の追試は保存記録を検査し、独立担当による Java 負荷、復元、全体回帰の再実行は含めない。主系列・追加20万・追試で計23,026標本の再集計となる。

提出前の再 fetch でも origin/main は `103eec49b5f54c8f07dc8177beb918c32b6f4fdb`。実装・試験・計測コードの最終検証は `1f0d0e266530c2bbe6f1e108fe84c2f8fef60277` と同じ内容。初回レビュー以降の変更は文書と追試 JSON、再レビュー後は判定記録のみ。提出時は git diff --check、文書リンク・見出し、保存データと測定版の同一性を確認する。全コミットとファイルの正確な一覧は提出版のリポジトリで以下から再生成できる。

```powershell
git log --reverse --format="%H %s" 103eec49b5f54c8f07dc8177beb918c32b6f4fdb..HEAD
git diff --name-status 103eec49b5f54c8f07dc8177beb918c32b6f4fdb HEAD
git diff --exit-code 1f0d0e266530c2bbe6f1e108fe84c2f8fef60277 HEAD -- . ':(exclude)docs/**'
```
