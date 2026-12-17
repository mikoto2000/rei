# Phase 8-C3　検証と自己レビュー

対象は [予定発火と再配送](phase-08-c3.md)。既存の利用者判断 U1〜U4、P8-U1=C、R1〜R82 の範囲。独立レビューは未承認。実環境は **NOT READY**。

## 作業基準

- 2026-12-17 JST。開始時に `git fetch origin --prune` を実施。`origin/main` は `d98cf8c9b01c62252c96adb2fed1c52cdcba09c3`。[PR #700](https://github.com/mikoto2000/rei/pull/700) 統合済み。承認済み `f411af5fd4747ecffcfc5a1e4b7293f9d50dbe45` は祖先、両 tree の差分 0。二重取込みなし。ローカル main と既存 Worktree は変更しない。
- `codex/agent-delegation-phase8-c3` を専用の `C:\Users\mikoto\.codex\worktrees\phase8-c3\rei` に作成。最終検証前に再 fetch。実装・試験・検証スクリプトの対象は `608ba23b692ce9a18ca15372db0e42e97e6e9050`。文書追加後の HEAD、提出時 fetch と差分検査は提出報告に記す。

## 受け入れ試験

| 条件 | 確定点と製品経路 | 直接確認する証拠 |
|---|---|---|
| C3 | `PersistentAgentScheduler.claimDue`、`AgentScheduleDispatcher.tick`、`ScheduleDelegations`。`CronScheduleTest`、`PersistentAgentSchedulerTest`、`AgentScheduleDispatcherTest`、`ScheduleRecoveryTest` | 固定 Clock、二 Connection、C の RUNNING、run、元 due と世代、残回数、同一 Session 排他、DST・時計変更、停止中の集約。旧 timer と Dot の再開は既存回帰 |
| A2 | `ParentBoot`、`ParentActivation`、`CheckpointParentOrigin` と実行時の権限。`ParentActivationTest`、`DelegationShellIntegrationTest`、`PlanShellExecutionTest` | ハンドル前、予約、claim、送信、購読、採否、別 boot と停止。C の手順、S の epoch・stop_version、固定 version、後着証拠と保留 |
| B3 | `PlanStandingGrants`、`GrantReservations`、`GrantBookTest` と `PlanShellExecutionTest` | Scheduler subject、固定 Snapshot、原資・lifetime 上限、Policy 縮小、再承認・複数目的・改名・失効・旧系列。既存の管理と台帳の試験も含む |
| CX | [ScheduleFixture](../../../src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java)、[GoalParentFixture](../../../src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java)、独立 DB とファイル | 同一発火の再配送と ACK 欠落、部分確定、履歴・S・独立証跡の各不一致。停止前の採用済み結果だけを保持。対象は C3、既存 C1・C2 の回帰まで |

### 保存先と増分

テスト専用の C、正規の S と独立保管域を使う。Caller 共通の試験と個別 Scheduler の E2E を区別する。次の数字はテスト内の SQL、呼出しカウンタ、loopback の受信本文、照合結果に対するアサーションに基づく。全体件数に重複加算しない。

| 試験 | 観測 |
|---|---|
| Local 正常、interval / cron | 1回目は元 due が登録から60秒後、開始は600秒後。差は540,000 ms。root 1、子受付 1、local_reserved=1、local_calls=1、観測80、採用1、version=1。外部 Operation と debit は0。照合を2回行っても子・購読の増分0。次の正規発火で購読・子・COMPLETED は各累計2 |
| 二 worker | due の競合は一人だけ取得。同じ Entry を Barrier で並行配送し、完了後にも再配送。解放通知3、当回の root・購読・子は各1。旧 run から新規枠を作らない |
| Plan HTTP | 先行2送信を差し引く。承認後に元ファイルを書き換えても送信は original のまま。1回目に34 tokens の観測を確認。正常2回は追加送信、Operation、debit、採用版、COMPLETED 各2。lifetime 枯渇は各1で止まり、元 Entry の再配送でも追加送信0 |
| Grant 拒否と通信断 | 対象外 subject は root 0。Policy 縮小、失効は外部送信・Operation・debit・採用0。通信断と送信後の停止は送信・Operation・debit 各1、採用・完了0。通信断は外部未確認1のまま。人の不確定承認後も残り、次の tick で再送しない |
| 共有最後の一枠 | `GrantBookTest` は総枠2、先行消費1。Scheduler 対手動、別 Project の Scheduler、DAG の各組で、追加予約1・親消費1・受信1・Operation 累計2。debit は実際に claim した管理子の件数。採用0。Goal 送信時に timer を配送する別の製品試験は C の親2、Goal の送信・受領・debit 各1、timer の Operation・debit・採用各0 |
| 停止と後着 | 購読前の待機を Latch と Future で制御。親 stop_version=1 の後に worker を進めても子・購読0。共有枠試験で予約後に Policy 縮小すると送信0。claim 後の閉鎖は POSSIBLE 1、送信0。送信後の停止では17 tokens の終端を二度通知して観測合計17、採用0 |
| 登録・編集・取消 | 旧 activate、他 Session、別 subject、期限切れ、未選択 Host、失効、手順変更で不正な委譲0。取消先行なら次回なし。取得後に将来分だけ取り消すと当回は1回完了、次回なし。本人 show は JSON 0、別 Session history は3、保護本文を出力しない |
| 片側失敗 | 履歴または receipt 挿入 ABORT は発火行0、購読0。afterCommit 例外は元 CLAIMED を保持、DB 再オープン後も root・購読0。root 起票後の手順保存失敗は停止1、子0。予約確認失敗は意図2を保持し購読0。使用量保存失敗は購読1、local_unknown=1、採用0 |
| 復旧 | 結果 ACK または finish の失敗後、既存の照合だけで完了。封印欠落時は UNVERIFIED、完了履歴0。開始履歴を配送前に失えば root 0。完了履歴削除、C 手順の digest 変更、S の固定版巻戻し、child witness 欠落では INCONSISTENT、次回購読0。別 boot は元の MATCHED を照会できても旧選択での追加購読0 |

障害注入の片側復元は関連行を欠落・旧版相当に戻す方法。マシン電断や本番全量バックアップを使う試験ではない。別 Project・owner・古い epoch・Grant expiry・用途重複・複数候補・per-activation・旧系列・承認版変更・割込みに依存しない停止は共通の回帰も根拠とし、全組合せを個別 timer で繰り返したとは扱わない。

## TDD と自己レビュー

- [着手時の TODO](phase-08-c3.md#実装前の確認リスト) と特性化を先行。最初の特性化 33件。普通の chat への混入を試すと呼出し数が期待 0 に対し 1。ID 分離後に 0。Local 初回は親予約の取り方による CAPABILITY_UNVERIFIED を確認し、実際の予約を渡した。Plan の失効操作は fixture が config と承認版を欠き 6 になったため既存の明示指定を使用した。
- 完了履歴を削除した反例で MATCHED のまま次へ進んだ。開始と完了履歴の両方を照合し、当回に関しては発行前から開始履歴を検査するよう修正した。元の開始だけを消す試験も修正前の不正起票を確認。異常な最古の定義で次の正常予定を取得できなかった反例は、内容不整合の隔離と SQL 失敗の rollback を分離して解消した。
- ACK の更新を中断すると採用済み結果を照合できなかった。C の投影、独立封印、ACK を分け、既存の封印だけを照合する。封印を削除する反例では自動修復しない。取得後の将来分取消は当回を止めない。早期停止、動作中の親停止、外部停止未確認、所有者が不明を承認して予定を閉じる操作も独立に確認した。
- 競合では claim の C writer と主キー、稼働中の同一 run の map、配送条件更新、親の独立 witness と S の受付を順に再確認。別 boot は一切の旧 permit を引き継がない。先行する履歴や原資上限が一致しない場合は追加発行を行わない。結果受信は親の排他内、finish は閉鎖と証跡確認後の C writer。worker 自身の完了待ちで同じロックを占有しない。tick を塞がない executor の選択と、権限変更の通知は Host の責任。
- Goal との競合を追加した際、共用 C を一つの origin だけとみなす fixture を修正した。Goal と Scheduler の両方で停止意図と確認が揃った 2 件を要求し、送信・消費を増やさない。テスト内の注入例外や通信断は最終的な Surefire の成否と分ける。
- 先行 SpotBugs 8件は依存先に渡す操作の限定、null と初期化順、例外の明示で解消。Native 設定で新オプションの未登録を検出し、TimerCommand の静的検査と `managed`・`format` の 2 項目を追加。先に開始したビルドは中断した。
- `fe318fa85` の全体検証では PackageArchitectureTest が循環依存と core への集中を検出。通常の実行境界で具体的な run を組み立て、管理側は既存の ReadingRun を使用する。物理枠は StandaloneSubAgentBudget.forFixedPlan、共通メッセージは DelegationStatus を再利用。許可リストを変更せず、アーキテクチャと競合など3件、Local 26件、外部7件で再確認した。共通の応答に対する追加 SpotBugs 4件は List と Map の防御的コピーで修正した。
- `00744ff00` での Windows 全体は 10,462 件中 1 失敗、エラー 0、Skip 10。管理専用 stop を汎用候補へ足したため ContextCompletionTest が従来の補完契約の変更を検出した。Host や ID が未確定の通常候補を維持し、管理操作は元の明示指定で扱う。既存テストを変更せず 22 件が成功。補完修正後のコミットで改めて全体を実行した。
- 最終回は旧 classes、test-classes、Surefire レポートを専用 Worktree の target 下に退避し、ソースからビルド。事前の実行・中断回・他 SHA の結果は最終集計に含めない。除外、閾値やタイムアウトは変更していない。

## 再現手順

JDK 25、テスト専用の環境を使用する。配布物の照合、旧 36・37 の checkout とコンパイルは [C2 の手順](phase-08-c2-verification.md#再現手順) に従う。実資格情報を設定しない。`$verifiedCodexExe` の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。Copilot SDK は 2.0.12、Linux 側は Ubuntu 24.04 x64、JUnit Platform Launcher 6.1.3。live は対象外。

```powershell
git fetch origin
git rev-parse origin/main HEAD
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
& "$env:JAVA_HOME\bin\java.exe" '@target/native.args' scripts/DelegationNative.java
python scripts/grant-writers.py 38
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux $linuxRuntimeJar $linuxLauncherJar
git diff --check d98cf8c9b01c62252c96adb2fed1c52cdcba09c3 HEAD
git diff --exit-code 608ba23b692ce9a18ca15372db0e42e97e6e9050 HEAD -- . ':(exclude)docs/**'
```

主要な製品ケースだけを実行する場合は `.\mvnw.cmd -Pfull '-Dtest=DelegationShellIntegrationTest#scheduledLocalUsesTheOriginalReceipt+lostStartHistoryBlocksTheOriginalFiring,PlanShellExecutionTest#scheduledPlanPinsApprovedContentAndGrant+goalAndTimerShareTheLastSlot,GrantBookTest#dagAndConcurrentCallersCannotSplitTheLastSharedSlot,dev.mikoto2000.rei.temporal.*Test' test`。WSL2 の試験は [正式なセレクタ](../../../scripts/DelegationLinux.java)で timer、時刻、Local、Plan、Goal 競合と Grant を含む。

## 最終検証

`608ba23b692ce9a18ca15372db0e42e97e6e9050`。Windows は Maven と Surefire XML 1,534 ファイルの testcase が一致。Windows の内数は重複する。WSL2、軽量 CLI は別集計。Scheduler Local は 26 条件と開始履歴欠損、Scheduler Plan は 7 条件と Goal 同時発火を含む。

| 検証 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows | 10462 | 10452 | 0 | 0 | 10 |
| temporal | 155 | 154 | 0 | 0 | 1 |
| PersistentAgentSchedulerTest | 11 | 11 | 0 | 0 | 0 |
| AgentScheduleDispatcherTest | 16 | 16 | 0 | 0 | 0 |
| CronScheduleTest | 7 | 7 | 0 | 0 | 0 |
| EventTriggerTest | 11 | 11 | 0 | 0 | 0 |
| ScheduleRecoveryTest | 2 | 2 | 0 | 0 | 0 |
| SchedulerToolsTest | 3 | 3 | 0 | 0 | 0 |
| Scheduler Local | 27 | 27 | 0 | 0 | 0 |
| Scheduler Plan | 8 | 8 | 0 | 0 | 0 |
| Dot | 44 | 44 | 0 | 0 | 0 |
| DotResumeIntegrationTest | 6 | 6 | 0 | 0 | 0 |
| Goal | 224 | 224 | 0 | 0 | 0 |
| GoalDelegationTest | 66 | 66 | 0 | 0 | 0 |
| DAG | 27 | 27 | 0 | 0 | 0 |
| PlanShellExecutionTest | 159 | 159 | 0 | 0 | 0 |
| PlanShellExecutionTest DAG | 10 | 10 | 0 | 0 | 0 |
| DelegationShellIntegrationTest | 68 | 68 | 0 | 0 | 0 |
| DelegationShellIntegrationTest DAG | 35 | 35 | 0 | 0 | 0 |
| GrantBookTest | 60 | 60 | 0 | 0 | 0 |
| ParentActivationTest | 52 | 52 | 0 | 0 | 0 |
| LocalStreamUsageTest | 18 | 18 | 0 | 0 | 0 |
| ToolLoopSupportTest | 22 | 22 | 0 | 0 | 0 |
| SqliteDelegationLedgerTest | 14 | 14 | 0 | 0 | 0 |
| StorageMigrationCoordinatorTest | 27 | 27 | 0 | 0 | 0 |
| Architecture | 7 | 7 | 0 | 0 | 0 |
| ContextCompletionTest | 22 | 22 | 0 | 0 | 0 |
| WSL2 Linux x64 | 656 | 656 | 0 | 0 | 0 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 |

- Windows は [直前の結果](review-r78-r82-verification.md#最終回帰) から +45 件。時刻と Dispatcher 4、Local 27、Plan 8、共有枠6。Skip は前回と同じ10件。temporal の1件は任意の祝日 CSV 未指定で、Dispatcher・繰返し・復旧・製品試験に新たな Skip はない。
- `REI_TEST_WSL_CODEX` 未設定、`rei.test.plantuml.jar` 未設定、`holiday.csv` 未設定が各1。個別に指定する性能試験は `fileWrite.diffPageSamples`、`fileWrite.largeDocumentSamples`、`rei.benchmark.search-resume`、`rei.benchmark.search-initial`、`httpapi.benchmark`、`rei.io.benchmark`、`rei.io.read-benchmark` の7件。実体・追加データや測定条件を与えていない。この Windows 側 App Server の WSL 実体試験は次の Linux 側 JUnit とは別。
- WSL2 は前回比 +80 件、77 containers、失敗・中断・Skip 0。JUnit 462.161秒。Windows のクラス ZIP と Linux 側で照合した SHA-256 は `26a916d956cdccdacbf9906c6384d0d241cae4556e5e0dd3ce4edd63513004e9`。実行用のクラス・依存 jar は Linux の一時領域に配置。軽量 CLI は 218＋6 件、22.457秒。
- 旧版 JVM は 36→37 の raw 書込み可を再現。36→38、37→38 の raw 書込みは拒否。各組の旧 claim・観測・書込み・再起動を拒否。probe で SQLite JDBC の native access に関する JDK の警告あり。Native は本番292・テスト16、39 commands・86 fields・15 records の設定静的照合に合格。実 Native の生成・起動、ARM64、実資格情報・外部課金・本番配備は対象外。
- `-Pfull,quality verify` は 35分18秒、package と Spring Boot JAR の再構成に成功。ArchUnit を含む7件、Spotless 3,572ファイル（要変更0、キャッシュ判定）、Checkstyle 違反0、SpotBugs 指摘0・解析エラー0。CI 静的解析スクリプトでも同じレポートを確認した。

- 文書は Phase 8 配下、Phase 9 依頼書と通常 timer の計50ファイル。コードブロックと外部 URL を除外し、相対リンク1,002件、うち見出し参照162件の対象を確認。エラー0件。提出前の origin/main は開始時と同じ `d98cf8c9b01c62252c96adb2fed1c52cdcba09c3`。検証対象からの差はこの文書と利用手順の2ファイルのみ。

## 性能と残存リスク

- [Issue #699](https://github.com/mikoto2000/rei/issues/699) の追跡候補。固定 Clock で未到来の予定256件、無関係な履歴10,000件を入れた専用 SQLite に対して `.\mvnw.cmd -Pfull '-Dtest=CronScheduleTest#idleClaimsDoNotDependOnUnrelatedHistory' surefire:test`。空の claimDue 50回は中央値 1.488 ms、p95 2.087 ms。計測値を合否の閾値にしていない。tick は status と due の既存 index、Session の部分一意制約を使い、履歴を全件取得しない。
- 予定を実際に配送する時は同じ ID の最大100世代を対象に再照合し、確認不能なら停止する。ID と sequence による履歴参照、C・S と witness の確認があり、回数が多い定期実行では総コストが増える。Grant の全原資・全履歴を空 tick のたびに検査しない。実発行時は該当原資の現在性、過去消費、独立証跡の検査を残す。
- Windows XML の fixture 準備・後始末込みで Local 27件は 0.300〜2.300秒、Plan 8件は 2.574〜6.517秒。PlanShellExecutionTest は 322.6→358.0秒、GrantBookTest は 33.34→38.51秒。件数と同時負荷にも影響される。全体 verify は前回 36分04秒、今回 35分18秒。WSL2 の JUnit は前回 383.117秒、今回 462.161秒。異なるコードでの途中測定もあり、これだけで製品性能の改善や悪化は断定できない。
- 既知の Windows regression B は main で初回1,200秒を超過し、同一コード・同一制限の再試行で成功した。今回のローカル verify は CI の分割 job と異なる。制限は据置き。今後は同時発火、長期履歴・原資ごとの件数、SQLite busy、writer と親排他の保持時間、witness 読取り数、予定確認遅延、使用量・ACK・保護応答の容量を分けて測定する。CI のばらつきは別途、同条件の反復と shard ごとの分布で判断する。Issue の外部更新は行っていない。

## 判定

C3、A2、B3、CX はこの Caller に適用する限定構成で PASS。Windows 全体、WSL2 関連、軽量 CLI、品質ゲート PASS。単一の本人と明示済み Host、有限の時刻予約、1発火1件の Local または管理 Plan HTTP が対象。未選択時や証拠の片側欠損では再開不能な保留が残る。独立レビュー提出は GO、承認・main 統合待ち。追加の利用者判断なし。実環境は **NOT READY**。8-C4 以降の実装、push、PR 作成、merge は行っていない。

## 変更ファイルとコミット

[PR #700](https://github.com/mikoto2000/rei/pull/700) からの累積。`A` は追加、`M` は変更。実装・テスト・スクリプトは 27 ファイル（+2,366 / −152）。計 41 ファイルの内訳は次のとおり。

```text
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-c4.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c3-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c3.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	docs/persistent-agent-scheduler.md
M	scripts/DelegationLinux.java
M	scripts/DelegationNative.java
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
M	src/main/java/dev/mikoto2000/rei/temporal/TimerCommand.java
A	src/main/java/dev/mikoto2000/rei/toolcontract/DelegationStatus.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
M	src/main/resources/META-INF/native-image/dev.mikoto2000/rei-picocli/reflect-config.json
M	src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java
M	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/AgentScheduleDispatcherTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/CronScheduleTest.java
A	src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java
```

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
```

検証集計と補完の利用説明を反映した文書のみの最終コミットと全体の行数は提出報告を参照。
