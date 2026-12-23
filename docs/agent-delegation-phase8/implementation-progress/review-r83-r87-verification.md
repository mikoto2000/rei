# Phase 8-C3　R83〜R87 検証記録

[レビュー判断と復旧手順](review-r83-r87.md)と合わせて参照。独立レビュー対象の旧記録は [C3 初回検証](phase-08-c3-verification.md)。この記録は専用の一時 DB・保護領域・制御モデル・loopback が対象。実環境は **NOT READY**。実資格情報、外部推論・実課金、本番 DB、実環境配備、8-C4 以降の実装は対象外。

## 作業基準

- 2026-12-17 JST。`git fetch origin --prune` 後の `origin/main` は [PR #700](https://github.com/mikoto2000/rei/pull/700) の `d98cf8c9b01c62252c96adb2fed1c52cdcba09c3`。C3 の直前基準であり、C3 ブランチの祖先。
- `origin/codex/agent-delegation-phase8-c3` は指定の `0f87ea9f318e183348542dd0b7f1c312a67c2666`。既検証 `608ba23b692ce9a18ca15372db0e42e97e6e9050` との差は文書2ファイルだけ。C3 の16コミットを再適用せず、その先端から `codex/agent-delegation-review-r83-r87` を `C:\Users\mikoto\.codex\worktrees\review-r83-r87\rei` に作成した。
- 実装・試験とスクリプトの最終対象は `6d625a64bbb3ca974743fa50bac08f149ec27f7d`。最終検証前にも fetch、main の追加なし。旧ビルド出力・試験レポートと補助ランナーを退避してソースからビルドした。文書更新後の HEAD、PR・CI、実際の merge の親と tree は提出報告に記す。

## 受け入れ試験

[試験戦略](../test-strategy.md)の条件を C3 に適用する。各列は異なる範囲を検証する。通常経路や共通試験だけで管理対象の成立を判断しない。

| 条件 | 通常経路の特性化と非回帰 | 共通基盤 | 管理対象の製品経路 |
|---|---|---|---|
| C3 | PersistentAgentSchedulerTest、AgentScheduleDispatcherTest、CronScheduleTest、ScheduleRecoveryTest。単一 claim、時刻変更、失敗、遅延、同じ Session の排他 | C の元 due・実開始・世代・定義と R57。ScheduleWriterTest と旧 JVM | Local の dstGap、dstOverlap、competing、missed、rollback、cron、race、commit、lost、boot。Plan の lifetime、revoke。実行中・UNKNOWN は次回を取らない |
| A2 | 通常の停止・再開、DotResumeIntegrationTest、通常チャットと /resume の回帰 | ParentActivationTest、GoalDelegationTest、LocalStreamUsageTest、PlanShellExecutionTest のハンドル・停止・採用 CAS、失効・部分確定 | early、active、expired、policy、denied、missingPermit、changing、changingNext、afterSubscription、各 prior、Plan の stop・disconnect。R56 の停止と後着証拠を分離 |
| B3 | 手動 Plan と通常のモデル選択を維持 | GrantBookTest、PlanShellExecutionTest。七条件、同意更新、用途重複、改名、失効、旧系列、別 boot、共有上限、後着会計 | 固定資料、誤 subject、Policy 縮小・失効、lifetime、Goal 競合。GrantBookTest の最後の1枠を手動・DAG 等と争う経路も含む。別 Grant を探して再発行しない |
| CX | 既存の timer、Tool、Web の利用者境界と通常履歴。Goal・DAG の再配送回帰 | CheckpointParentOrigin、S の固定応答と停止版、独立 root・child・原資・封印 | 同じ run の再提示、commit 前後、reconcile 複数回、witness・storage・restore・history・各 prior、CLI show 0、別 Session 3、showChain・showDue・showRemaining 6。旧版を新規成果にしない |

### 実測と反例

次は [ScheduleFixture](../../../src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java) と製品 Shell での観測。DB の条件件数、履歴、購読カウンタ、loopback 受信数を使った。外部経路の準備用2送信は Scheduler の件数から除く。各行は個別の実験で、未計測の列を 0 と置かない。

| 条件 | 修正前または注入点 | 修正後に確認した値 |
|---|---|---|
| R83 | [C2 の peer](../../../scripts/ScheduleWriterProbe.java) で C3 の PENDING を SCHEDULED に変更、旧 tick で RUNNING、gateway 1 | 移行前に開いた接続と prepared statement、再オープン、新規接続の旧 writer を拒否。7状態で gateway 0、C 全予約表の行差分 0 |
| R84 | denied で親なしの UNKNOWN と RUNNING が残留 | 同じ claim を2回提示しても親・子・購読 0、予定 FAILED。同じ Session の次の正常予定で購読1。freeze の初回・次回も先行0・1のまま拒否し、後続は各 +1 |
| 未起票と不明 | missingPermit、badService、badDelegator、badPolicy、witnessOnly、cOnly、sOnly、restoredRoot、rootReply | 発火1、子・Attempt・Operation・debit・親使用量・購読 0、残2。C 親/S 親は cOnly 1/0、sOnly と restoredRoot 0/1、起票応答喪失 1/1、他 0/0。missingPermit のみ REJECTED、残り UNKNOWN。別 Session の通常予定は取得可。S だけの状態で独立 root を追加しない |
| 閉じた Host・未確定 C | boot.close 後の tick、登録・tick の外側 transaction | 取得前なら ARMED、取得後の配送前なら CLAIMED を維持。次 boot で拒否または停止確認し、後続は購読1。外側 transaction の登録を拒否し、tick の親・購読 0 |
| Local 成功と再配送 | 開始遅延 540,000ms。COMPLETED 挿入失敗、ACK 欠落、同一 run の競合 | 初回 root・子・予約・購読・採用・固定版 各1、80 tokens、Operation・debit 0。2回照合後も購読・子 +0、次の正規発火後に購読・子・完了履歴は累計各2 |
| R85 | reply は実際に C を commit してから例外。従来は次回 selected=false | 同一 owner の照合2回で次回選択を回復。publish では commit 直後に worker を止め別 Dispatcher が取得。親・採用済み子・予約・購読 各2、残0。公開前取消・期限・失効・boot 変更・証拠欠落は各1、残1 |
| 取消競合 | 保存失敗後の取消履歴だけを欠落。追加修正前は逆に取消 commit 前の当回購読が 0 | cancelLoss は残った80 tokens と採用1を保持、照合から再開不可。cancelInFlight は書込確定直前に別接続で当回検査、当回の購読・採用 各1、将来分取消・完了、次回なし |
| R86 | 初回照合後に過去の child を欠落させると購読が2。親反映 receipt だけの欠落でも Plan の送信が2 | 過去の child・封印・開始・完了・定義・親 command・世代行・停止版・採用版・使用量の障害で Local の購読と採用は累計1。Plan の priorSeal・priorStop・priorParentUsage は送信・Operation・debit・採用 各1。購読後の封印欠落は既発行2、採用1 |
| 管理予約の時刻・競合 | 時計巻戻しで次の due が同一になった反例、実行中の15分進行、2接続の同時 tick | 反復時刻は 05:30Z と 06:30Z、欠落時刻を飛ばして翌有効日 06:30Z。世代2までの due は異なる2件。閉鎖 root・採用・予約・購読 各2、残0。間の穴を再実行しない |
| Plan | 承認後に元資料変更。通常、上限、通信断、停止、権限縮小、失効 | 元本文を確認。通常は2回で送信・Operation・debit・採用・完了履歴 各2。lifetime は再提示・次回後も各1。停止・通信断は送信・Operation・debit 各1、採用・完了履歴 0。通信断の未確認外部1は本人確認後も残る。縮小・失効は全て0 |

### 旧 writer と復旧

- [実行スクリプト](../../../scripts/schedule-writers.py)は JDK 25。旧クラスは d98cf8c9 の main を単独コンパイルし、新旧アプリケーションのクラスを別々の JVM に置く。旧 JVM を先に起動、接続を保持し、標準入出力で新版の移行・登録を待つ。[新版 peer](../../../scripts/ScheduleSeed.java) は実際の登録・有効化・取得を使い、閉じた状態の一部は DML 保護試験用に作る。旧版は実 Scheduler・Dispatcher・Tool・Web Controller と制御 gateway を使用。Shell 全体の起動や実際のネットワーク送信は行わない。
- PENDING / ARMED / RUNNING / COMPLETED / UNKNOWN / STOPPED / CANCELLED で list・get・history、activate・claimDue・cancel・finish・reconcile、直接書込みを試した。状態上対象外の操作は元の拒否や取得なしも含む。旧接続の直接変更が SQLite 関数不在で失敗することと、全行比較を別に要求した。旧版から読める点に注意。
- ScheduleWriterTest は既存の通常・Dot 用 action と管理行、全7表の直接 DML、コピー再オープン、trigger 欠落、移行途中の衝突を検査。upgrade は実際に完了・次回 ARMED となった一時 C のコピーから新規の世代・trigger だけを外した移行前相当の状態を作る。再移行前後の予定、binding、発火、履歴、interval の全列と旧書込み拒否を確認した。
- S の互換性比較は36→37で既知の raw 更新許容も再現。36→38 と 37→38 は保持済み claim・観測・更新、新規旧起動、直接更新を拒否。S の新規 schema 追加はない。C と S の片側欠落・独立証拠の欠損試験と合わせて判断した。

## 再現手順

専用 checkout と空のビルド出力を使用する。今回の最終回は target の classes、test-classes、surefire-reports だけを退避し、旧版出力と検証済み配布物を保持した。旧 JVM も試験用一時領域に限定。Java 25 と [旧 JVM の手順](phase-08-c2-verification.md#再現手順)、[配布物](phase-08-c3-verification.md#再現手順) を使う。下記の `$verifiedCodexExe` は Windows x64 の SHA-256 `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。`$verifiedCopilotDirectory` は SDK 2.0.12 の検証済み win32-x64 展開先。

```powershell
git fetch origin --prune
git rev-parse origin/main HEAD
$env:JAVA_HOME='C:\Java\jdk-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$versions=@{v36='643595ad3115364d34c097e72715314e92a3f82a';v37='2db64b0e7fa3ed3d535f45f5717dfc941af4a26e';vc2='d98cf8c9b01c62252c96adb2fed1c52cdcba09c3'}
foreach ($item in $versions.GetEnumerator()) {
  $dir="target/"+$item.Key
  New-Item -ItemType Directory -Path $dir
  git archive --format=tar --output="$dir/source.tar" $item.Value -- pom.xml src/main .mvn
  tar -xf "$dir/source.tar" -C $dir
  .\mvnw.cmd -f "$dir/pom.xml" -Pfull compile
  if ($LASTEXITCODE) { throw 'old build' }
}
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
python scripts/schedule-writers.py
python scripts/grant-writers.py 38
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
git diff --check d98cf8c9b01c62252c96adb2fed1c52cdcba09c3 HEAD
git diff --exit-code 6d625a64bbb3ca974743fa50bac08f149ec27f7d HEAD -- . ':(exclude)docs/**'
```

主要な再現は `.\mvnw.cmd -Pfull '-Dtest=ScheduleWriterTest,DelegationShellIntegrationTest#scheduledLocalUsesTheOriginalReceipt+lostStartHistoryBlocksTheOriginalFiring,PlanShellExecutionTest#scheduledPlanPinsApprovedContentAndGrant+goalAndTimerShareTheLastSlot,GrantBookTest#dagAndConcurrentCallersCannotSplitTheLastSharedSlot' test`。旧版への流入再現は C 保護を追加する前の `804841b17` でクラスを構築し `python scripts/schedule-writers.py red` を使用する。通常は green だけを実行する。

## 自己レビューと独立再レビュー

- 全体を元予定の取得、親起票、子・原資の予約、発行、採否・受領、次回の順に追った。管理用の action を通常 gateway に渡さない。初回の選択は登録確定後。未確定な外側 transaction からの公開・同期配送を拒否する。C writer 内で新しい親の排他を取得せず、未起票の確認は親排他から C の条件更新に進む。履歴参照は閉じた先行回に限る。worker を待ちながら排他を保持しない。
- 最初の反例は denied・reply・prior の3失敗。時計巻戻しの別の反例も追加した。保持 statement の再利用手順を各対象用の移行前作成に変更。commit の停止位置を決める試験で新たな読取 transaction が残る問題は、判別用の読取りを commit 前へ移して修正した。実際の commit と応答喪失を分けている。
- 累積差分の別担当による読み取り専用レビュー。`cab18ca55` は NO GO。設定更新中の未起票拒否、閉じた Host、外側 transaction、取消履歴の欠落、ARMED の診断、管理予定の移行試験を追加確認した。親反映の欠落と S 単独復元も修正。`47942bc9c` は将来分の取消確定前に当回が止まるため NO GO。commit を止めた反例で修正前の購読0を確認し、当回検査と finish を分離した。`6d625a64b` の累積コード判定は GO。担当者の静的レビューと以下の実行試験は別の証拠とした。
- 先行品質検査ではテストの wildcard import と Delivery の共有フィールド2件の同期警告を検出。明示 import、可視性と既存の停止排他を併用し、除外を増やさず修正した。保持した試験ログは最終集計に混ぜていない。

## 軽量計測

実モデル・実課金は含まない。`ScheduleFixture.timeCases` で固定 Clock、1予定2回、同期 executor、同一 Project・Session、初期状態の独立した試験用 DB を使い、`System.nanoTime` で tick 全体を計測。初回は先行0件、最終回は先行1件。春の DST 欠落、秋の重複の2ケースであり、同一条件の反復測定や長期性能の合否判定ではない。

| 実行環境 | ケース | 初回 ms | 最終回 ms |
|---|---|---:|---:|
| Windows x64 | dstGap | 3750.087 | 6707.694 |
| Windows x64 | dstOverlap | 2938.004 | 7957.050 |
| WSL2 Ubuntu 24.04 x64 | dstGap | 1619.101 | 1919.326 |
| WSL2 Ubuntu 24.04 x64 | dstOverlap | 1586.526 | 2664.383 |

Windows 全体の通常ログには tick の INFO がなかったため、同一のコンパイル済みクラスの該当2件を JUnit Platform Launcher 6.1.3 の selectIteration（0始まりの44・45）で別途実行し2件成功。集計には加算しない。WSL2 は正式試験のログを使用。両計測とも Windows 全体回帰の実行中。負荷、I/O 条件と起動順序が異なるため OS の優劣や原因を推定しない。全期間の query 数、SQLite busy、長い系列や多数同時の p95、容量増加は[後続評価](https://github.com/mikoto2000/rei/issues/701)で測定する。C3 の空 tick や CI のビルド時間も別の指標。

## 最終検証

Windows は `6d625a64bbb3ca974743fa50bac08f149ec27f7d` の Maven と Surefire XML の testcase 集計。パッケージや製品経路は Windows 全体の内数で重複がある。WSL2、軽量 CLI は別集計。

| 検証 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 10,512 | 10,502 | 0 | 0 | 10 |
| temporal | 157 | 156 | 0 | 0 | 1 |
| ScheduleWriterTest | 2 | 2 | 0 | 0 | 0 |
| PersistentAgentSchedulerTest | 11 | 11 | 0 | 0 | 0 |
| AgentScheduleDispatcherTest | 16 | 16 | 0 | 0 | 0 |
| CronScheduleTest | 7 | 7 | 0 | 0 | 0 |
| ScheduleRecoveryTest | 2 | 2 | 0 | 0 | 0 |
| Scheduler Local | 72 | 72 | 0 | 0 | 0 |
| Scheduler Plan | 11 | 11 | 0 | 0 | 0 |
| Goal | 224 | 224 | 0 | 0 | 0 |
| GoalDelegationTest | 66 | 66 | 0 | 0 | 0 |
| DAG・並列3クラス | 27 | 27 | 0 | 0 | 0 |
| PlanShellExecutionTest | 162 | 162 | 0 | 0 | 0 |
| DelegationShellIntegrationTest | 113 | 113 | 0 | 0 | 0 |
| GrantBookTest | 60 | 60 | 0 | 0 | 0 |
| ParentActivationTest | 52 | 52 | 0 | 0 | 0 |
| DotResumeIntegrationTest | 6 | 6 | 0 | 0 | 0 |
| SqliteDelegationLedgerTest | 14 | 14 | 0 | 0 | 0 |
| StorageMigrationCoordinatorTest | 27 | 27 | 0 | 0 | 0 |
| LocalStreamUsageTest | 18 | 18 | 0 | 0 | 0 |
| ContextCompletionTest | 22 | 22 | 0 | 0 | 0 |
| architecture | 7 | 7 | 0 | 0 | 0 |
| WSL2 | 706 | 706 | 0 | 0 | 0 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 |

- Windows の Surefire XML 1,535ファイルを合算。前回から Local +45、Plan +3、writer +2 の計 +50。Local はパラメータ71条件と開始履歴欠落、Plan は10条件と Goal 競合。Windows の Shell 2クラス全体は順に310.5秒、510.7秒。ローカルでの経過時間で CI の時間上限とは別。
- 既存 Skip は Windows から WSL 実体を起動する `REI_TEST_WSL_CODEX`、`rei.test.plantuml.jar`、`holiday.csv` 未指定の各1件。明示指定で実行する計測7件は `fileWrite.diffPageSamples`、`fileWrite.largeDocumentSamples`、`rei.benchmark.search-resume`、`rei.benchmark.search-initial`、`httpapi.benchmark`、`rei.io.benchmark`、`rei.io.read-benchmark` 未指定。WSL2 側の実行とは別に扱う。新規除外なし。
- Windows の Maven full,quality verify（package、Boot repackage を含む）は58分54秒で成功。Spotless 3,574ファイルで変更要求 0、Checkstyle 0、SpotBugs 0、CI 静的解析ゲートも両方 0。Markdown は Phase 8 全体、通常 Scheduler、Phase 9 依頼書の52ファイルで相対リンクと見出しを検査。git diff --check と検証コミットからの文書外差分は 0。

- WSL2 Linux x64 は前回比 +50件。78 containers、706件、失敗・中断・Skip 0。JUnit 1,145.713秒。クラス ZIP の Windows と Linux 側 SHA-256 は `c96e4b9f368ce958c8ffe25ebf71b7113b3bcf16813fdaad9b4354e7b38871bd`。依存 jar、テスト用 Runtime とクラスを Linux 側の一時領域へ転送。[正式なセレクタ](../../../scripts/DelegationLinux.java)が管理 Local・Plan の各条件と新たな ScheduleWriterTest を含む。
- 軽量 CLI は 218＋6件、22.902秒、失敗・エラー・Skip 0。Native 設定静的照合は main=292、test=16、commands=39、fields=86、records=15。Native バイナリのビルド・実行や実環境での能力は確認していない。
- PR 側と main 側では [Java](../../../.github/workflows/java.yml) 4ジョブ、[Client](../../../.github/workflows/clients.yml) 3ジョブ、[静的解析](../../../.github/workflows/static-analysis.yml) 1ジョブを確認する。Windows A/B のプロセス上限は [当時の1,200秒](https://github.com/mikoto2000/rei/blob/d98cf8c9b01c62252c96adb2fed1c52cdcba09c3/.github/ci/full-test.ps1) のまま。[Linux GLib](../../../.github/workflows/linux-glib.yml) は指定 vendor、Tauri の Cargo.toml、同 workflow の変更なし。[dependency-scan](../../../.github/workflows/dependency-scan.yml) は定期・手動のみ。実際の run URL・各結果は統合報告に記す。

## 変更一覧

作業基準 main からの累積52ファイル。A は追加、M は変更。提出報告の最終文書コミットでこの一覧を含む。

```text
M	.github/ci/java-shard-a.txt
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-c3.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-c4.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c3-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c3.md
A	docs/agent-delegation-phase8/implementation-progress/review-r83-r87-verification.md
A	docs/agent-delegation-phase8/implementation-progress/review-r83-r87.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	docs/persistent-agent-scheduler.md
M	scripts/DelegationLinux.java
M	scripts/DelegationNative.java
A	scripts/ScheduleSeed.java
A	scripts/ScheduleWriterProbe.java
A	scripts/schedule-writers.py
M	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
M	src/main/java/dev/mikoto2000/rei/subagent/DelegationCliResult.java
A	src/main/java/dev/mikoto2000/rei/subagent/delegation/ScheduledReview.java
M	src/main/java/dev/mikoto2000/rei/temporal/AgentScheduleDispatcher.java
M	src/main/java/dev/mikoto2000/rei/temporal/PersistentAgentScheduler.java
A	src/main/java/dev/mikoto2000/rei/temporal/ScheduleDelegations.java
A	src/main/java/dev/mikoto2000/rei/temporal/ScheduleReceipts.java
A	src/main/java/dev/mikoto2000/rei/temporal/ScheduleWriter.java
M	src/main/java/dev/mikoto2000/rei/temporal/TimerCommand.java
A	src/main/java/dev/mikoto2000/rei/toolcontract/DelegationStatus.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
M	src/main/resources/META-INF/native-image/dev.mikoto2000/rei-picocli/reflect-config.json
M	src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java
M	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/AgentScheduleDispatcherTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/CronScheduleTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/PersistentAgentSchedulerTest.java
A	src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java
A	src/test/java/dev/mikoto2000/rei/temporal/ScheduleWriterTest.java
```

### コミット

C3 の先行16件と独立レビュー対応。以下にこの検証記録のコミット、統合時の merge commit が続く。

```text
83b25dbe3 Characterize repeated wall times, competing claims and missed ticks before C3
587e00b78 Record managed timer generations in the claim transaction and exclude chat fallback
4c41bd759 Share the guarded fixed batch with a distinct scheduler subject and original C lease
19b1ec05d Dispatch one explicitly authorized Local review per timer and reconcile sealed results
898b5406a Pin scheduler Plan HTTP disclosure and reviewed grant across distinct timer firings
5a9ae0f49 Exercise scheduled, manual and DAG competition and late accounting under one shared ceiling
f1c0e8768 Use timer controls and R23 diagnostics only for the authenticated owning session
b2f12107a Fence lost acknowledgements and damaged histories, separate future cancellation from active stops
a25dccf75 Compete for the last shared slot during a Goal handoff and replay the HTTP claim
189e5ab2f Exercise scheduler paths on Linux and measure idle ticks with unrelated history
fe318fa85 Register the managed timer options and include them in the native metadata check
765ace943 Use existing run boundaries and fixed plan budgets and share R23 presentation across callers
00744ff00 Copy R23 actions and envelope at their construction boundary
ffab48d82 Document scheduler authority, receipt recovery, acceptance evidence and C4 handoff
608ba23b6 Keep managed-only stop out of the ordinary timer completion list
0f87ea9f3 Record final scheduler verification, measured timings and review limits
1520d0452 List scheduler review counterexamples and acceptance checks before implementation
ae07fe34f Reproduce C2 activation and dispatch against a live C3 schedule in separate JVMs
ff8673164 Check retained C statements, migration failure and restored timer data
804841b17 Expose pre-open blockage, lost generation handoff and stale child proof
bb1f3f689 Fence scheduler DML in C with a verified connection generation and preserve the original transaction
fc50c5f3b Release only proven pre-open failures under the parent fence and skip unselected timers
51d5da31d Converge finish, redelivery and reconciliation on the live owner's exact committed generation
e9b4611fe Inject partial root commits, prior proof loss, managed DST, clock rollback and competing ticks
8e86a5f86 Recheck preceding evidence at live guards and bind the known usage floor to new schedule seals
cab18ca55 Format touched scheduler guards and failure fixtures with project Spotless
edfeb1410 Move both growing scheduler product suites to the shorter Windows shard without changing coverage or deadlines
5383c6faf Reproduce configuration freeze at initial and subsequent due times and fix explicit imports
6dbb2043c Allow proven terminal rejection during authority freeze without reopening admission
c1b0b06e5 Guard live Scheduler handoff against closed Hosts, nested claims and lost cancellation
47942bc9c Verify unopened roots and reflected Plan usage and exercise partial restore and commit fences
6d625a64b Allow the current run while future cancellation commits and verify its receipt before advancing
d9579324d Document scheduler writer rollout, rejection, handoff, proof costs and follow-up #701
```
