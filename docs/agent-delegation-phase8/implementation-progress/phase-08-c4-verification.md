# Phase 8-C4　検証と自己レビュー

## 作業基準

- 対象 [限定 Dot Job と四 Caller の比較](phase-08-c4.md)。基準は [#702](https://github.com/mikoto2000/rei/pull/702) の `b870b673c08601cb9566078e68a388137f9c6cd9`。開始時に fetch --prune し、承認 `c6fdb8badd922b035fee9832df3f51b828298fe7` は祖先で、実ツリー差分 0。二重適用や競合解消は発生しなかった。
- `codex/agent-delegation-phase8-c4`、`C:\Users\mikoto\.codex\worktrees\phase8-c4\rei`。元の F ドライブ checkout とローカル main、他の Worktree は編集しなかった。旧版のコンパイル物と検証済み Runtime は読取りのみ利用した。
- 検証対象 `e09cf1f31857ada1df1b9810c914ff271441e912`。作業単位ごとと全体検証前に origin を再確認。専用 Worktree が clean であることを確認して新しい classes、test-classes、Surefire 出力で実施。後続の記録コミットとの比較対象は docs 以外の全ファイル。

## 受け入れ試験

[試験表](../test-strategy.md) の適用範囲と各テストを対応付ける。DotJobFixture は実際の Shell 設定解決、会話受付、Run、checkpoint、依存、親 Host、S と C、独立 witness、既存 timer、再開キューを通す。現在 Project / Session 等はテスト用に制御し、推論先は Local の制御可能なモデルと loopback HTTP に限定。OS 上の本人性や外部サービスの信用を立証するテストではない。

| 条件 | 製品経路と正常系 | 反例・競合・復元と直接照合 | 限界 |
|---|---|---|---|
| C4 | DotDelegationService、DotHost、DotRequestRepository、DotResumeService。DelegationShellIntegrationTest.dotFixedReview / dotRecovery / dotFaults / dotReceipts | 二つの配送と外部 claim を Barrier で競合。別 member、Role、入力、別 Session、Agent からの検証を拒否。提出後の内容交換、期限、取消、原本欠落、同じ予約再提示を試験。独立 Connection と旧 JVM でも照合 | 固定一名。複数名の順序変更は ordinal 制約と request 主キーで対象外 |
| A3 | ParentBoot、ParentActivation、PersistentCheckpointService の worker 入場。Local と HTTP の確定済み候補を親の人間承認後に一度だけ受領 | claim 前後、登録後、購読・送信後、提出前後、レビュー直後、採用後、通知後、intent・予約・キュー投入後の停止。確定済み採用・消費は保持。C または S の欠落、停止版復元、別 boot、worker 直前の版変更を拒否。ParentActivationTest は共通部分の補完 | 強制終了、Provider の停止は未証明。入場済みの処理は取消だけで巻き戻さない |
| B3 | PlanShellExecutionTest.dotFixedReview は人の審査と管理 Grant、固定資料、原資、実 HTTP、使用量、受領・再開。goalAndDotShareTheLastSlot は Goal と Dot の競合 | wrong、policy、sent、disconnect、restored、submittedLoss。GrantBookTest の dot-dot / dot-manual / dot-dag / dot-timer / dot-claimed / dot-late / dot-policy で同一原資・既 claim・後着会計・縮小を照合。既存 B の枯渇・旧用途・別名・再承認・再起動試験も全体に含む | 他 Caller との全組合せを実 HTTP で競合させたわけではない。実原資は使用しない |
| CX | 同じ依頼、同じ元受付、同じ提出、同じ検証・通知・再開要求を再提示 | 確定後の応答消失を投げ、保存数と実発行数を比較。証跡不一致時の status と採用・再開拒否を照合。通常 0 と不整合 6 を CLI の共通分類に接続。C1〜C3 の対応は各既存製品回帰 | E の接続は範囲外。一般の外部配信に対する exactly-once の保証はない |

### 保存先と増分

| 局面 | 直接確認した値 |
|---|---|
| 起票、固定、再配送 | 同一 ID の返却内容が一致。親 LLM 枠消費 1。request 1、固定 member 1、ordinal 0。作成 transaction 失敗時は request・member とも 0。構成や検証条件を差し替える再提示は失敗 |
| POLL と HOST | 別 repository の一覧、取得・claim・submit を拒否。管理対象の正常発行は競合時も一回。従来の同時 claim は一勝者。両方式への二重発行 0。旧接続は schema 更新後の変更 0 |
| Local 正常 | 閉じた root 1、dot 子受付 v1 かつ adopted 1、local_reserved と local_calls が各 1、実購読 1。Operation と Grant debit は 0 |
| Plan 正常 | HTTP 1、dot 子の Attempt に紐付く Operation と debit 各 1。選択後に資料を変更。送信前の用途違い・失効は発行 0。送信後停止・通信断でも Operation と debit は各 1、親採用 0 |
| 提出から入場 | receipt 1、CLAIM / VERIFY / ADOPT / NOTIFY の監査各 1、adopted / notified / resumed を保持する同じ行 1。intent ADMITTED 1、元 creator の予約 1、キュー 1、実 worker READ_ONLY 1。正常な重複配送で増分すべて 0 |
| 取消・復元 | 人の検証前は採用 0、採用後の取消では採用 1、通知前なら通知 0。キュー投入後停止で worker 本体 0。root 起票中断時は C 原本 0 または 1、S root 0、依頼 UNKNOWN 1、再発行 0。提出失敗は購読 1、提出 0。review 失敗は PENDING_REVIEW 1。通知失敗は採用 1 と通知なし |

隣接する確定点を Clock、Barrier、Future、同期 hook、制御キュー、SQLite の失敗 trigger、証跡欠損・片側だけの行の巻戻しで構成した。テストごとに関連するカウンターを検査する。全状態を一つの集計 SQL から推定していない。片側復元のテストは欠落・巻戻しの注入であり、全媒体の災害復旧演習とは区別する。

## TDD と自己レビュー

1. 着手時の既存 Dot は 44 件。polling receipt、再オープン、混在配送の特性化と TODO を先に置いた。初期の旧 Connection は更新可能で、C3 世代の timer writer は S 保護の追加後も予約を取り消せた。schema 39 の共通保護と C の追加 trigger で拒否を再現した。
2. 作成、claim、元の許可、結果保存、検証、採用、通知と停止を累積差分で追跡。判定応答消失で検証が二重にならないよう内容を固定。初回選択の Role を差し替えた反例で、選択時の installation、review、agent、Role、Profile、Backend、手順、期待結果の照合を追加。現行権限を発行・採用・再開でも照合する。
3. 再開 intent と timer 保存直後の応答消失、CLI envelope の反例を修正。元の待機版、通知・予約・dispatch・enter の独立証拠を使い、応答消失の照合を同一 live permit に制限した。試験用の旧接続で C 行を削除すると writer 保護が先に拒否したため、復元反例には現行の ScheduleWriter を使用した。
4. 破損した結果の検査が本人の停止も妨げた。owner 証拠を独立させ、結果を開示せずに停止と不整合診断ができるよう修正。Web から Shell 本人の結果を読めた反例を追加し、既存 Web 操作を POLL に限定。MCP に機能を追加していない。
5. 起票中断後に ParentBoot 自体が閉じる場合は二回目の deliver も拒否される。再発行 0 と台帳を確認するようテストを修正した。起票前の確証ある拒否だけを終了扱いとした。権限不明、予約中断、独立証拠欠損、復旧不能な owner の保留は人手で照合する。
6. 既存 ParentBoot の mutex 下で保存先の検査と短い確定操作を順に行う。S の writer を持ったまま新規 Host を起動しない。worker の完了待ちを停止フェンスに持ち込まない。実行・採用・再開の競合では有限の Future 待機を用いた。全ロック順序の形式証明や長期負荷評価は未実施。
7. 初回の ArchUnit は DotHost / DotJob から他パッケージへの循環依存増加を検出した。既存の ParentCommands、ReadingRun、Dot の repository と再開サービスを境界にした。Checkstyle 2 件と SpotBugs 7 件、その後の SpotBugs 4 件は import、null 判定、例外、SQL、repository の transaction 境界を修正。静的ゲートを再実行して両方 0。除外、基準、タイムアウトの緩和はない。

8. 全体検証初回（670996d7a91b0a7ebee6a9175ab37e1901252aec）の WSL2 は 971.204 秒、820 件中 819 成功、1 失敗、Skip 0。Scheduler の scheduledLocalUsesTheOriginalReceipt の 64 番目 upgrade で、新しい世代印を残して全 trigger と元世代印を削除したため、現行の検査が破損を検出した。ScheduleFixture.upgrade でその状態の拒否を明示してから、両世代印が存在しない旧 DB を再現した。製品側の変更・除外はない。旧版 Windows は 6,432 件（失敗・エラー 0、Skip 7）時点で当該試験用 JVM を停止し Maven は中断終了。対象 1 件の単独再試験が成功した後、修正後の SHA で全体を最初から実行した。これら初回値は最終成績に含めない。

## 再現手順

Windows x64、JDK 25、専用 checkout と空の target を想定する。既存検証用の Codex 実行ファイルと Copilot Runtime の配置先を変数に指定する。今回は基準版を変更前に独立してコンパイルし vc3 に保存した。v36、v37、vc2 は前回の同一版コンパイル物を専用領域に複製した。以下に旧版の再生成方法も含める。WSL2 は Ubuntu-24.04 の Linux 側に bundle を展開する。実推論や本番 DB は使わない。

~~~powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$versions=@{vc3='b870b673c08601cb9566078e68a388137f9c6cd9';v36='643595ad3115364d34c097e72715314e92a3f82a';v37='2db64b0e7fa3ed3d535f45f5717dfc941af4a26e';vc2='d98cf8c9b01c62252c96adb2fed1c52cdcba09c3'}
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
python scripts/grant-writers.py 39
python scripts/dot-writers.py
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
git diff --check b870b673c08601cb9566078e68a388137f9c6cd9 HEAD
git diff --exit-code e09cf1f31857ada1df1b9810c914ff271441e912 HEAD -- . ':(exclude)docs/**'
~~~

## 最終検証

2026-12-17、JDK 25、実装・テスト・スクリプト `e09cf1f31857ada1df1b9810c914ff271441e912`。最終検証と提出時の origin/main は `b870b673c08601cb9566078e68a388137f9c6cd9`。追加統合なし。Surefire の最終出力は Backend 1,535 ファイル、軽量 CLI 39 ファイル。件数は testcase 単位で集計した。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip | 前回との差・時間 |
|---|---:|---:|---:|---:|---:|---|
| Windows Backend | 10,580 | 10,570 | 0 | 0 | 10 | +68 件。verify 43 分 47 秒、前回比 15 分 07 秒短い |
| WSL2 Linux x64 | 820 | 820 | 0 | 0 | 0 | +114 件。JUnit 12 分 02.307 秒、前回比 7 分 03.406 秒短い |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 | ±0。verify 20.752 秒 |

Windows の内訳には重複がある。下記は temporal の既存 1 Skip を除いて全件成功。秒数は明記がなければ当該メソッドの testcase 時間の合計。

| 内訳 | 件数・測定 |
|---|---|
| dot パッケージ | 47、12.381 秒。親委譲 6、通常再開 6、repository 5、MCP 3、human 2、永続競合 4 を含む |
| Dot 関連の個別試験 | DotMigrationTest 3、DotHttpTest 1 |
| Shell 統合 | DelegationShellIntegrationTest 162（+49）、クラス全体 409.5 秒。Dot Local 49、207.330 秒。固定 18、復旧 6、障害 15、証明 10 |
| Plan Shell | PlanShellExecutionTest 170（+8）、クラス全体 447.0 秒。Dot HTTP 7 件 45.538 秒、Goal 競合 1 件 7.147 秒 |
| 共有基盤 | GrantBook 67（+7）、ParentActivation 52、SqliteDelegationLedger 14、StorageMigrationCoordinator 27 |
| temporal | 157 件、156 成功。PersistentAgentScheduler 11、AgentScheduleDispatcher 16、CronSchedule 7、ScheduleWriter 2、ScheduleRecovery 2 |
| 既存 Scheduler 製品 | Local 72、Plan 11。既存の timer 予約と今回の Dot 配送・承認は別の経路 |
| Goal・DAG | goal パッケージ 224、うち GoalDelegation 66。DAG / 並列 27 |
| アーキテクチャ | 7 件。PackageArchitectureTest を含む。baseline 差し替えなし |

- 既存の 10 Skip は REI_TEST_WSL_CODEX、rei.test.plantuml.jar、holiday.csv 未設定が各 1。指定時に行う計測 7 件は fileWrite.diffPageSamples、fileWrite.largeDocumentSamples、rei.benchmark.search-resume、rei.benchmark.search-initial、httpapi.benchmark、rei.io.benchmark、rei.io.read-benchmark。追加 Skip なし。WSL2 の JUnit は Windows の WSL 実体起動試験とは別で、bundle SHA-256 は `9af9cdf884496872c52ee51f237110d5639e92ffe8792c337eb28feea569602f`。
- package と verify 成功。Spotless は 3,578 ファイルで要変更 0、Checkstyle と SpotBugs は CI の static-analysis-gate.ps1 でも各 0。Native 用静的照合は main 292、test 16、commands 39、fields 86、records 15。実 Native バイナリは未検証。
- 旧 JVM は 36→37 の対照、36→39 と 37→39 の旧 claim / observation / write / 起動と raw DML を検査。C2 Scheduler の既存接続・再接続・Tool・Web・dispatcher は 7 状態、gateway 0。C3 実ソースの 38→39 は create、get、一覧、claim、submit、review、cancel、result、publish、再開 intent・予約・start、MCP、保持済み PreparedStatement、直接 DML と timer 取消を試験。独立した読取りで HOST は PENDING のまま、旧 POLL の VERIFIED、fingerprint と NOT_REQUESTED を保全。正式 backup の空領域への復元も確認した。
- リンク検査は Phase 8 以下、既存 Dot / Scheduler 文書、Phase 9 依頼書の計 55 ファイルについて相対パスの存在と見出し slug を照合。git diff --check と検証対象からの非文書差分を提出直前にも確認する。

## 性能と残存制限

- WSL2 の一時 DB で未取得一件、終了履歴 0 / 1,000 件を用意した。既存 list を 10 回ずつ実行し、昇順 6 番目は 3.879 / 3.882 ms、最大 4.286 / 4.179 ms。status,id の索引、期限消去の部分索引と監査時刻の索引を利用できる構成とし、本文消去済みの行を再更新しない。少量の同一環境での観測で、長期傾向を保証しない。
- 同じ WSL2 で DotJobFixture の正常ケースは、起票・親待機後の確認開始から重複・拒否確認、worker 実行、直接計数まで Local 2,085 ms、Plan 3,606 ms。終了時の storage.db 本体はそれぞれ 475,136 / 501,760 bytes。WAL、C、保護ファイル等を含む総容量や、一依頼の純増分ではない。Windows のクラス時間にも初期化や障害注入を含む。並行した検証負荷やキャッシュの差があり前回比を製品高速化の証明に使わない。
- [#699](https://github.com/mikoto2000/rei/issues/699) と [#701](https://github.com/mikoto2000/rei/issues/701) に関連する追跡候補は 1 万・10 万件の保持、同時 polling・claim、同一原資競合、親 guard の保持時間、witness 読取り回数、固定版・監査・WAL 容量、intent から worker 入場までの p95 / p99。元 owner の timer 列挙は 100 件超で拒否し、全 Grant の走査を通常 polling に持ち込まない。権限照合を短縮する変更はしていない。複数 member の規模試験は適用外。
- [#703](https://github.com/mikoto2000/rei/issues/703) のリモート Windows regression B は今回実行していない。ローカル最終回帰にタイムアウト、再試行、閾値変更なし。最初の WSL2 失敗は旧版再現データの不備。これらは独立した判断とする。

## 判定

限定範囲の C4・A3・B3・CX、通常 Dot・MCP、既存 A / B / C1〜C3、全体回帰、品質ゲートは PASS。独立レビューへの提出可。固定一名、信頼されたローカル Shell、明示的な組み立て、既存 timer と試験先に限る。復元後の自動続行、外部停止保証、外部承認や課金の実証、複数人運用、実配備は含まない。実環境は NOT READY。追加利用者判断なし。独立承認と main 統合まで 8-C4 と 8-C の正式完了を留保する。8-D 以降の実装・push・PR・merge は実施していない。

## 変更ファイルとコミット

基準から検証対象まで 50 files changed, 3400 insertions(+), 161 deletions(-)。検証記録を確定する最後の文書コミットは自己参照を避けるため最終報告に記載する。変更パス集合は変わらない。

~~~text
ed3dcf6b8 Characterize Dot polling receipt replay and record C4 acceptance plan
5f5e682aa Guard Dot and shared delegation writes against retained schema 38 connections
04681bafb Bind one fixed member to the request transaction and exclude mismatched polling deliveries
7911bdac3 Bind Dot to the waiting checkpoint, one protected parent slot and a dedicated Plan subject
73c64b373 Connect explicit Dot host admission to fixed Local and Plan reviews, verification and parent resumption
06248249a Fence C3 timer writers and probe schema 38 peers, retained DML and restoration
87e753def Race a Dot reservation against the last physical slot and late usage
4315730ba Validate fixed receipts across lost replies and stop at each Dot acceptance boundary
a4397cabd Reconcile the original Dot timer across lost replies and fence checkpoint worker entry
bf0baeaa5 Exercise the last shared slot with competing Goal and Dot reviews
68726cb3c Bind the original Role to the reviewed member and prove side-effect-free rejection before closing a job
dd0043a85 Index payload retention and measure polling against closed Dot history
32822a42f Isolate web polling, preserve owner stop on corrupt results and verify Dot restore boundaries
670996d7a Include Dot, HTTP product review and competing Goal coverage on Linux
1c9215d36 Document fixed Dot delivery, recovery, four caller contracts and review evidence
e09cf1f31 Reject incomplete writer metadata before exercising the pre-guard Scheduler upgrade

M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-d.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c4-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c4.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	docs/dot-polling-delegation.md
M	scripts/DelegationLinux.java
A	scripts/DotWriterProbe.java
A	scripts/dot-writers.py
M	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointService.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
M	src/main/java/dev/mikoto2000/rei/dot/DotCommand.java
M	src/main/java/dev/mikoto2000/rei/dot/DotDelegationService.java
A	src/main/java/dev/mikoto2000/rei/dot/DotHost.java
A	src/main/java/dev/mikoto2000/rei/dot/DotJob.java
M	src/main/java/dev/mikoto2000/rei/dot/DotRequestRepository.java
M	src/main/java/dev/mikoto2000/rei/dot/DotResumeService.java
A	src/main/java/dev/mikoto2000/rei/storage/DotWriter.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantWriter.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/ScheduledReview.java
M	src/main/java/dev/mikoto2000/rei/temporal/ScheduleWriter.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
M	src/main/java/dev/mikoto2000/rei/web/DotController.java
M	src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java
M	src/test/java/dev/mikoto2000/rei/dot/DotCreationReplayTest.java
A	src/test/java/dev/mikoto2000/rei/dot/DotJobFixture.java
M	src/test/java/dev/mikoto2000/rei/dot/DotPersistenceConcurrencyTest.java
M	src/test/java/dev/mikoto2000/rei/storage/DotMigrationTest.java
M	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java
~~~
