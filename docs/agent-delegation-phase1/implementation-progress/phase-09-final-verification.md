# Phase 9 最終検証・統合記録

[最終評価](phase-09-final-assessment.md) · [要求と証拠](phase-09-evidence.md) · [独立レビュー](phase-09-final-review.md)

## 統合対象と CI

2026-12-24 JST に origin を prune 付きで取得した。main は `d9253a2de31bfcae5ebd0184197bdf313210167a`。`codex/agent-delegation-phase9-direct-cutover` の先端は承認済みの `600311f35313e383bde74a260a06af7594d108b8`。共通祖先が開始時 main と一致。16コミット、114ファイル。最終検証 `54889851e3d4908580fd30067531f625306b4906` からは[文書6件のみ](https://github.com/mikoto2000/rei/compare/54889851e3d4908580fd30067531f625306b4906...600311f35313e383bde74a260a06af7594d108b8)。

[当時の独立再審査](phase-09-direct-verification.md)は設計 `97a2b77b7` と修正後の実装 `54889851e` に対応し、両方 GO。C01〜20 の証拠と、旧発行印・S43 の欠損・曖昧な所有への修正、旧 Runner の拒否位置と Native の整理を照合した。schema 43。依存定義と CI の変更なし。WSL2 選択は4クラス追加、ArchUnit の例外は削除135、追加0。

|時点|Java|Client|静的解析|判定|
|---|---|---|---|---|
|[PR #757](https://github.com/mikoto2000/rei/pull/757)|[51456606567](https://github.com/mikoto2000/rei/actions/runs/51456606567)|[51456606521](https://github.com/mikoto2000/rei/actions/runs/51456606521)|[51456606602](https://github.com/mikoto2000/rei/actions/runs/51456606602)|9ジョブ成功|
|通常マージ後|[51460441033](https://github.com/mikoto2000/rei/actions/runs/51460441033)|[51460441022](https://github.com/mikoto2000/rei/actions/runs/51460441022)|[51460441014](https://github.com/mikoto2000/rei/actions/runs/51460441014)|初回 B 打切り・集計失敗、再実行後9ジョブ成功|

- [初回 B](https://github.com/mikoto2000/rei/actions/runs/51460441033/job/159024150186) はジョブ注記で上限30分超過を確認。個別ログの取得は 404、初回の B は成果 XML なし。遅延したクラス・根因は特定できない。[初回集計](https://github.com/mikoto2000/rei/actions/runs/51460441033/job/159043819890)は終了1。成功した A・C を再試験したとは数えない。
- コード・試験・上限を変更せず失敗ジョブを再実行。[B](https://github.com/mikoto2000/rei/actions/runs/51460441033/job/159044228798) は 08:45:28〜09:01:36 JST、[集計](https://github.com/mikoto2000/rei/actions/runs/51460441033/job/159053062636)も成功。[PR 時点](https://github.com/mikoto2000/rei/actions/runs/51456606567/job/159023581494)と同じ A 4,184、B 6,649、C 411、重複なし、計11,244、予定 Skip 13。#703 の観測限界を引き継ぐ。
- [マージ](https://github.com/mikoto2000/rei/commit/f65057dfe7e7303b337959b487e0608ce5b3908e) の親は開始時 main と提出先端の順。両方の CI 通過後に再取得した。提出先端とマージのツリーはともに `64ecac3da7d2c6fe3cb8319543b60869f7f789e5`。この時点で案C'' 統合完了。

## 対象と証拠の再利用

統合済み `f65057dfe7e7303b337959b487e0608ce5b3908e` を最終製品検証版とする。専用ブランチは `codex/agent-delegation-phase9-final`。下記はすべてこの版の祖先。履歴の結果と現在の再実行を加算しない。

|基準|利用した証拠|現在の差と再検査|
|---|---|---|
|[8](../../agent-delegation-phase8/phase-08-evidence.md) `b0e2a6f88` → #717、[10-A〜C](review-r41-r45-verification.md) `adde82ac0` → #689|限定した親受付、業務経路、SDK の証拠|現在の製品 Shell、親・通常機能、SDK・プロセスの関連試験で確認。実環境は含めない|
|[9-A](review-r113-r117-verification.md) `93a47be8a` → #726|原資別・媒体別診断と旧世代の対照|診断の製品パッケージに差分なし。#747 の追加計測入口とテスト差分を区別。InventoryTest を再実行|
|[9-B](review-r118-r122-verification.md) `b778f1a1d` → #730|固定 pin で両 OS 各85記録の一致を再確認。18シナリオ、47構成、16中断、製品2、単体20|証拠取得後の custody.py の変更を含む現行で旧 S28 と現行の関連20件、旧 writer を再試験。全16構成のビルド・47構成の全演習は再実行せず|
|[一件置換](phase-09-proposal-verification.md) `e050f574d` → #756|元 pin の audit で両 OS の checksum、履歴、承認、保存差、B09 を再照合。scripts/proposal に差分なし|旧側はテストに移ったため、現行クラスで Windows の単体12件と paired / restored、保存境界16条件を再実行。実運用の旧受付を再登録していない|
|案C'' `54889851e` → #757|全製品・試験・設定が同一。合成 DB の独立照合履歴を維持|新規 checkout で以下を実行。#716 の大規模試験、個別の長期性能試験、外部推論・課金は行わない|

## 統合版で新しく実施した試験

|試験|件数|成功|失敗|エラー|Skip|
|---|---:|---:|---:|---:|---:|
|Windows 全体|11,244|11,234|0|0|10|
|うち DirectCutoverTest|27|27|0|0|0|
|うち StorageMigrationCoordinatorTest|27|27|0|0|0|
|うち InventoryTest|29|29|0|0|0|
|うち DelegationShellIntegrationTest|242|242|0|0|0|
|うち PlanShellExecutionTest|353|353|0|0|0|
|WSL2 Ubuntu 24.04 x64|1,258|1,258|0|0|0|
|軽量 CLI 227・launcher 6|233|233|0|0|0|
|9-B 単体5モジュール|20|20|0|0|0|
|一件置換の関連単体|12|12|0|0|0|

- すべて初回成功。Windows 1,574 XML、軽量版39 XML を前回の検証用出力と比較。classname、name、成否・Skip の組を出現回数付きで突合して追加・消失とも0。例として ParentActivationTest 52、GrantBookTest 67、GoalDelegationTest 66、SubAgentDagServiceTest 10、ScheduleWriterTest 2、DotParentOwnershipTest 3。統合時の追加変更、テストの削減、期待 Skip の追加なし。
- ローカル XML を外側クラスで分割し A 4,184、B 6,649、C 411、重複なし。CI の13件から検証資材を指定して Windows App Server 2件と Copilot 1件も走らせた。集計用の一時ファイルだけでその3件を除外して `check-test-partition.ps1` に渡した。実際の Skip は別環境の App Server、PlantUML、外部祝日 CSV と任意計測7件。リポジトリの基準は不変。
- WSL2 は Linux 一時領域で135コンテナ、1,942.827秒。転送 ZIP の SHA-256 は `2f880162830cf52729834bad0cb82298b97375a00756c4f2f4321404f081a376`。前回とは ZIP の指紋が異なるため CRC と各エントリの内容を照合し、6,790件で名前・内容の差なし。
- 旧 writer の検証は上表と別。Grant は 36→37、37→C2、36/37→43。旧接続の claim・観測・書込・再起動を拒否。36→37 だけは生の DML を許す旧挙動も再現し、旧 writer 停止の必要性を確認した。Scheduler は C2→C3 と現行の各7状態、gateway 0。Dot は C3→39、39→40、C3/39→43 で旧 repository、MCP、保持済み文、直接 DML を拒否し、旧受領とレビューを保持した。
- 新規の一件置換は二提案の束縛を照合し、最新復元、古い点・別配置の HOLD と上限16条件を確認。9-B の過去の両 OS 記録と今回の部分再実行は別の検証である。
- ArchUnit 1件、Architecture Guard 5件、構成レポート1件成功。Spotless 3,690ファイル、Checkstyle と SpotBugs の指摘0。Maven package / verify（約96分）、軽量版 clean verify、静的解析 gate と異常対照、分割・性能レポート対照が成功。Native 設定は main 291、test 16、commands 39、fields 86、records 15 の静的照合のみ。

### 製品 JAR による追加照合

`rei-0.0.1-SNAPSHOT.jar` は SHA-256 `a56d0f222280f8331ddd9c26766e4f960803235bca198fbc3a97428a19b86745` で前回の独立審査物と一致。PropertiesLauncher と DirectCutover があり、旧直送サービス、旧 Codex executor、廃止済み補完型の混入なし。[前回の合成混在データ](phase-09-direct-verification.md#保存内容の直接照合)の処理前目録と一致するコピーを新しい場所に用意した。実設置は使用していない。

1. [管理手順](phase-09-direct-operations.md)で別 JVM の status、dry-run。NOT_STARTED、OFFLINE_CONFIRMATION_REQUIRED、予約・発行なし、承認済み1、共有変更案1、externalHold=true。保全1,554,261バイト、必要容量の目安69,519,189バイト。診断前後の9ファイルと225項目が一致した。
2. 今回の合成設置の確認値だけを指定して apply、別 JVM で status。両方 COMPLETE_LOCAL_ONLY。Python sqlite3 の immutable 接続で S・C・M の各表と sqlite_schema を含む225項目の型付き行の表現をソートし、件数・SHA-256 を比較。C の完了レビュー1件180バイトと未発行依頼1件170バイトのみ1→0。残る223項目、C 以外の8ファイルに差分なし。共有提案と承認は各1件を維持した。
3. 切替制御領域を除き、保全コピーは処理前と全項目一致。全 DB の integrity_check は ok、foreign_key_check は0行。再提示で C のファイル指紋も変化なし。実際の電断・全媒体同時巻戻し・実環境での復元時間は確認していない。

[独立審査](phase-09-final-review.md)で横断判定を記録する。評価の提出範囲は文書に限定し、統合後の PR、CI とツリー照合を当該 PR の統合記録に残す。

## 再現条件

Windows、JDK 25、Python、Git、ローカル Maven キャッシュ、Ubuntu-24.04 x64 の JDK 25 と Python を使用。検証用の Codex と SDK は[案C'' の再現手順](phase-09-direct-verification.md#再現)のハッシュに固定した。実アカウントや利用者領域を指定しない。空の target の専用 checkout に検証専用の配布物を用意する。各コマンドの終了値を確認し、試験失敗時はその結果を別に記録する。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHONUTF8='1'
$env:REI_DATA_DIR=(Join-Path $PWD 'target\synthetic-default')
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$sdk=(Resolve-Path target/sdk-win).Path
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

[版一覧](../../../scripts/rehearsal-versions.txt)のうち 28、36、37、c2、c3、39、40 の行だけを使う。`scripts/rehearsal-build.ps1` と同じく版ごとに新規 target/v<版> に git archive で pom.xml、src/main、.mvn を展開し、Wrapper の `-o -B -f <展開先>/pom.xml -Pfull compile` が成功した場合にだけ SHA を compiled.txt に保存する。各検証が使う target 内の peer と通常ビルドの classes は別。実行時は test-compile 後に一部を並行させた。

```powershell
python -B scripts/grant-writers.py 43 --adjacent
python -B scripts/schedule-writers.py
python -B scripts/schedule-writers.py --adjacent
python -B scripts/dot-writers.py
python -B scripts/dot-writers.py --adjacent
python -B scripts/perf716/build.py
python -B -c "import sys,unittest;sys.path.insert(0,'scripts/rehearsal');import peer;peer.frozen=True;unittest.main(module=None,argv=['test','-v','test_custody','test_loss','test_evidence','test_history','test_manifest'])"
$docs='docs/agent-delegation-phase1/implementation-progress'
python -B scripts/rehearsal/compare.py 2191720bb74656f06bbe073c990a86a084d74de23cf5d4167e6a24c6f0e8bb56 b778f1a1ddc722a2e990fb3f43e788ac4c14f158 "$docs/review-r118-r122"
python -B scripts/proposal/prepare.py
python -B -c "import sys;sys.path.insert(0,'scripts/proposal');import proof;print(proof.unit());print(proof.dual.examine());print(proof.limits())"
Copy-Item "$docs/phase-09-proposal-evidence/*.json" -Destination target
python -B scripts/proposal/proof.py audit bb7dba6bceabe08d0bdd98e3bf2bfb8f3b995d01addd850adc4e0fc94dd51e9d e050f574dbfc4e4f894274f364491dc988279cb5
```

静的解析は実際の Maven 成否と XML を確認してから [.github/ci](../../../.github/ci) の static-analysis-summary、static-analysis-gate、test-static-analysis-gate を使用。試験分割・性能集計の対照は [scripts](../../../scripts) の test-check-test-partition、test-test-performance-report。GitHub の test ジョブは元の期待 Skip 一覧を使う。文書は基準との差分について相対リンク・見出し・表を検査し、`git diff --check` と文書以外の差分ゼロを確認する。
