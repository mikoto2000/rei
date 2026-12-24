# Phase 10 全体検証記録

[評価](phase-10-final-assessment.md) · [証拠](phase-10-evidence.md) · [独立レビュー](phase-10-final-review.md) · [Git 一覧](phase-10-changes.md)

## 基準と対象

2026-12-24 JST。`git fetch origin --prune` の結果は `3f684c0c403547fab6904ba91ed8a37bad9bfee3`、[#758](https://github.com/mikoto2000/rei/pull/758) に一致。D と E の完了時、F の実装後、最終検証前の fetch で追加変更なし。作業ツリーは `C:/Users/mikoto/.codex/worktrees/p10def/rei`、ブランチは `codex/agent-delegation-phase10-def`。元の main や別の作業ツリーでは操作しない。

|段階|開始|実装と試験の末尾|記録を含む終点|
|---|---|---|---|
|横断設計|3f684c0c4|独立設計確認|0567f49b2a7b620acb1159544e358ddefbc5df23|
|[D](phase-10-d.md)|0567f49b2|b928aad10da4cf883ffde57dc1eff8bcf882ab94|5ea49e00c073c4f0d9219cedc13ec5214bb72408|
|[E](phase-10-e.md)|5ea49e00c|d26c7c05a268ec558d391d31304e09709f5390fd|7afae51b38b2e1dad46d7463f86e1a8a156d0bf5|
|[F](phase-10-f.md)|7afae51b3|d881e3602043b826aca83a9b6ccd1b29ca63e502|7e32ed0d3abf5a662ea67871c770cb5381520591|

最初の全体検証は `7e32ed0d3abf5a662ea67871c770cb5381520591`。Windows 11,297件中11,287成功、10 Skip、WSL2 1,311成功、軽量版233成功。Windows の verify はテスト後の SpotBugs 8件で失敗した。修正は応答先と効果の null 拒否、要求読取りの同期、初期化と結果公開の可視性、Host の SQL 束縛。SQL の選択を文字列側に残すと2件が残ったため、固定文ごとにメソッドを呼び分けた。除外・品質閾値・試験の待ち時間は変更していない。先行再検査で SpotBugs 0。独立再レビューと fetch を経て実装終点を確定した。

**最終検証は `4d8406f040463512f6073520418de183c77e761c`**。提出 HEAD までの差分は文書のみ。個別試験では変更した Java を段階コンパイルし、JUnit Platform のメソッド・引数指定や Maven surefire:test で短く確認。途中の失敗と再試験は各段階の記録に示した。最終検証では個別試験の classes、test-classes、classpath、Surefire 出力を退避。配備済みの無認証検証用バイナリを保持し、Maven で両スコープを新規コンパイルした。個別試験、同一試験の再実行、別 OS を合算しない。

## 同一コードの結果

|対象|総数|成功|失敗|エラー|Skip|
|---|---:|---:|---:|---:|---:|
|Windows Backend|11,297|11,287|0|0|10|
|WSL2 Linux x64|1,311|1,311|0|0|0|
|軽量 CLI、launcher|233|233|0|0|0|
|9-B 関連単体|20|20|0|0|0|
|一件置換の関連単体|12|12|0|0|0|

* Windows は Surefire XML 1,574 ファイル。前回比は Windows と WSL2 各 +53、軽量版 ±0。main 由来の増減なし。PlanShellExecutionTest の Copilot は 10-C の29＋切断1と、追加した D の21、E の継続15と管理親4、F の13の計83。すべて成功。Windows と WSL2 の実行対象にこの六つのメソッドを含めた。
* Windows 内訳の例は CopilotManagementTest 5、CopilotRuntimeTest 6、DelegationShellIntegrationTest 242、PlanShellExecutionTest 406、ImplementationWorkflowTest 47、DirectCutoverTest 27、InventoryTest 29、StorageMigrationCoordinatorTest 27、HostDisclosureTest 1、GrantBookTest 67、ParentActivationTest 52、GoalDelegationTest 66、DotParentOwnershipTest 3、SubAgentDagServiceTest 10、ScheduleWriterTest 2。ArchUnit の PackageArchitectureTest 1 と ArchitectureGuardTest 5 も含む。
* Windows の Maven full,quality は2時間7分で BUILD SUCCESS。package、Spring Boot repackage、verify を完了。Spotless 対象3,693件、修正不要。Checkstyle 14.5.0、SpotBugs 4.10.5 ともに指摘0。SpotBugs 解析エラーと欠損 class も0。
* Windows は Surefire XML の全件を [.github/ci の A](../../../.github/ci/java-shard-a.txt) から [C](../../../.github/ci/java-shard-c.txt) を分け、A の元一覧外を B として仕分けた。`$` 以降の入れ子を除いたクラス名で割り当て、元の testcase は変更しない。CI で予定する [13 Skip](../../../config/test-expected-skips.json) のうち WindowsPlanAppServerProcessTest の2件と CopilotManagementTest の provisionedRuntimeHandshakesWithoutCredentialsOrInference は配布物を指定して実行し、成功を確認した。この3件だけを除いた一時一覧で理由・件数・重複・割当を [集計スクリプト](../../../scripts/check-test-partition.ps1) と照合。A 4,184、B 6,649、C 464、合計11,297、重複なし。Skip は WSL Codex、PlantUML、公式休日 CSV の各1と計測系7。実際の GitHub Actions の3ジョブは未実行。
* Maven 成功と解析 XML を確認後、`CHECKSTYLE_OUTCOME` と `SPOTBUGS_OUTCOME` に `success` を渡して `.github/ci/static-analysis-summary.ps1`、`static-analysis-gate.ps1`、`test-static-analysis-gate.ps1` を実行。`scripts/test-check-test-partition.ps1` と `scripts/test-test-performance-report.ps1` も検査した。すべて成功。PowerShell の NoTypeInformation に既存の非推奨警告あり。
* WSL2 は Ubuntu-24.04、kernel 6.18.58.1-microsoft-standard-WSL2、OpenJDK 25.0.5.1。Windows のコンパイル結果を転送した ZIP の SHA-256 は `a9278fb00edffad09bad302f816db54dbb98b1452fd1bea17b8b8126beacfa1f`。/tmp にクラス、JAR、Runtime とテスト領域を配置。139 コンテナ、2,117.238 秒、abort 0。軽量版は CLI 227、launcher 6。
* 台帳の合成検査は [証拠対応表](phase-10-evidence.md) を参照。合成 bare Git の一連の発行と再起動後の照合は `copilot-implementation-ledger review=3 sdk=1 sdkSubtotal=14 local=1 adopted=5 possible=0 merged=1`。元の Local 経路の `handoff-ledger review=3 observed=102 local=2 tokens=20 adopted=5 possible=0 merged=1` とは別の試験。後者の会計を Copilot に転記しない。
* Native 設定の静的検査は main 291、test 16、commands 39、fields 86、records 15。GraalVM の実ビルド・実動作は未確認。Windows と WSL2 の実 Runtime は無認証 handshake と停止だけ。実データ、実 Provider、実アカウント・課金、OS の実効隔離、実ホストの crash と全媒体巻戻しの実証は行っていない。

文書の相対リンク・見出し、基準からの `git diff --check` は[提出時の照合](phase-10-changes.md)に記録。

## 移行・復元と過去の証拠

[前回の比較基準と再現手順](phase-09-final-verification.md#再現条件)のうち、旧版は [rehearsal-versions.txt](../../../scripts/rehearsal-versions.txt) の 28、36、37、c2、c3、39、40 だけを利用。保管された検証ビルドの compiled.txt を完全 SHA と照合し、classes とその記録だけを専用 target に複製した。旧バイナリを全面再ビルドしていない。現行の probe は今回の classes で再コンパイルした。

* Grant 36→37、37→38、36/37→43。保持済み claim、観測、書込、旧 JVM 再起動を拒否。36→37 の直接 DML は既知の受理事例。現行への切替では旧 writer の事前停止を維持する。Scheduler は隣接・現行各7状態で gateway 0。Dot は C3→39、39→40、C3/39→43 で旧 repository・MCP・保持文・直接 DML を拒否し旧受領・レビューを保全。
* [9-B 保存証拠](review-r118-r122-verification.md)は `b778f1a1ddc722a2e990fb3f43e788ac4c14f158` で Windows と Linux 各85記録の一致を確認。18シナリオ、47構成、16中断、製品2を再演したとは数えない。今回の単体20件は別に実行した。[一件置換](phase-09-proposal-verification.md)も `e050f574dbfc4e4f894274f364491dc988279cb5` の audit と、現行コードによる paired、restored、上限16条件を分けた。#716 の大規模試験は前回の承認済み記録を使用した。

## 再現

Windows 11 x64 build 26300、OpenJDK 25+36、Maven Wrapper 3.10.2。Git、PowerShell、Python、事前取得済みの依存物を使用。[10-A](phase-10-a-sdk-and-runtime.md)の Windows 配置を target/sdk-win に置く。検査用 Codex は 0.162.1、SHA-256 `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。専用の空の検証領域で実行し、非ゼロ終了を確認した場合はログを保全して原因を切り分ける。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHONUTF8='1'
$env:REI_DATA_DIR=Join-Path $PWD 'target\synthetic-default'
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path 'target/codex.exe').Path
$sdk=(Resolve-Path 'target/sdk-win').Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -o -B '-Pfull,quality' "-Drei.test.copilot.runtime=$sdk" "-Drei.test.copilot.tree=$tree" '-Dmaven.test.redirectTestOutputToFile=true' verify
.\mvnw.cmd -o -B -f terminal/pom.xml clean verify
.\mvnw.cmd -o -B dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt'
python -B scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 -B scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
$cp="target/classes;"+(Get-Content -Raw target/parent-cp.txt).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
```

Windows の分割照合は、Maven が成功し、新しい全件レポートが揃った状態で実行する。既存の出力と混在させない。下記はこの検証で使った分類手順。配布物を指定しない CI では本来の Skip 一覧を使う。

```powershell
$ErrorActionPreference='Stop'
@'
from pathlib import Path
import json,shutil
import xml.etree.ElementTree as et
d=Path('target/split')
d.mkdir()
for s in 'ABC':(d/s).mkdir()
def names(tag):
    return {f.removesuffix('.java').replace('/','.') for f in Path('.github/ci/java-shard-'+tag+'.txt').read_text().splitlines() if f and not f.startswith('#')}
a,c=names('a'),names('c')
skips=json.loads(Path('config/test-expected-skips.json').read_text(encoding='utf-8-sig'))
tested=[v for v in skips if v['Suite'].endswith('WindowsPlanAppServerProcessTest') or v['Method']=='provisionedRuntimeHandshakesWithoutCredentialsOrInference']
assert len(tested)==3 and len(skips)==13
ok=set()
stats=[0]*4
for report in Path('target/surefire-reports').glob('TEST-*.xml'):
    root=et.parse(report).getroot()
    suite=root.get('name')
    canonical=suite.split('$')[0]
    subset='C' if canonical in c else ('A' if canonical in a else 'B')
    for n,k in enumerate(['tests','failures','errors','skipped']):stats[n]+=int(root.get(k))
    for case in root.findall('testcase'):
        if not list(case.findall('skipped')) and case.find('failure') is None and case.find('error') is None:
            ok.add((suite,case.get('name')))
    shutil.copyfile(report,d/subset/report.name)
assert all((t['Suite'],t['Method']) in ok for t in tested)
(d/'local-skips.json').write_text(json.dumps([v for v in skips if v not in tested]))
print('full backend inventory',stats)
'@ | python -B -
if($LASTEXITCODE){throw 'inventory'}
./scripts/check-test-partition.ps1 -ShardA target/split/A -ShardB target/split/B -ShardList .github/ci/java-shard-a.txt -ShardC target/split/C -ShardCList .github/ci/java-shard-c.txt -ExpectedSkips target/split/local-skips.json *>target/partition-final.log
Get-Content target/partition-final.log -Tail 5
```

旧 writer、補足検証、pin 照合の引数は [Phase 9 の再現条件](phase-09-final-verification.md#再現条件)の後半と同一。Linux と旧 writer の検証は Windows の test-compile 完了後に並行実施。手元の target に windows-final.log、wsl-final.log、terminal-final.log、native-final.log、grants / schedule / dot の各 -final.log、r20-final.log、compare-final.log、supp-final.log、audit-final.log、ci-final.log、partition-final.log、個別検証ログを保管した。ログは生成物であり再実行や clean で変わる。

## 保存結果の識別

専用 Worktree の `target` 配下に残した今回の出力に対する SHA-256。時刻や試験 ID を含むため、再実行時に同じ値を要求しない。

|出力|SHA-256|
|---|---|
|`windows-final.log`|`dbadb1b14e10a1d68d176ffa8884aafe98c4ac7155d8014a0ee8c9b5f978b946`|
|`wsl-final.log`|`4e0bde4239e4e2411c15180898a78df8580bc6177c3b26638f11169bc0f2565b`|
|`terminal-final.log`|`68286ad0d6e6dbb67adb178bb8d83be9c09aec0abf756d6c5860bdd9b1799f8a`|
|`grants-final.log`|`3f39bd790afe4e603e26f87f394ca80ecf1a10523c4aed4a2930e277ed479e29`|
|`schedule-final.log`|`aa516d258da57ba429116338e35071c019348f4cc465e609ad58ef3ccd385dc9`|
|`schedule-adjacent-final.log`|`aa516d258da57ba429116338e35071c019348f4cc465e609ad58ef3ccd385dc9`|
|`dot-final.log`|`45165f664fbaa4bb618837e43501605a1f765dcf6f5392cffbcb3fc2d157d8fc`|
|`dot-adjacent-final.log`|`869a3e23399cd35cfcb67c33ede480f589629edb3b7fea720fb317b1807da57e`|
|`native-final.log`|`ae9a7da05558ce5e3bf05d126fcc59a89fb4172a6a11d0663a6f987631d107ad`|
|`spotbugsXml.xml`|`a1af3404c8fa40860846c4ffefc13c3ea28d2f5f095485591f4f26190bf810d0`|
|`checkstyle-result.xml`|`1ad5d6693a9af2fa11a6f0de1e35ad63e37ae9a144d8650a1b354c91bd91736f`|
|`ci-final.log`|`39ebbddd626ed4b6f63454503a1067ad818487ffa35d9aaba45d99f205d29e18`|
|`partition-final.log`|`0e1c4f2a0b6202e103df21aa47ac0152b92382243131c07c1217503aeb866df2`|
|`compare-final.log`|`3893a570e5f12dda64b95c7a51681240ce73c08d6177a4d37a917e1c71f44d97`|
|`supp-final.log`|`38216fa2867d6f1a81a273123525bc32956a4a574f2f192aea844a544bb64dc8`|
|`audit-final.log`|`4629e4a322f1376100da5858a91a2c08527438a15fec4d92eb6109f508397a6d`|
|`r20-final.log`|`5012cf196d12ac6b56600d0e5e61cc6f84d5682ef07d03243b8048e5d00ccfc3`|
