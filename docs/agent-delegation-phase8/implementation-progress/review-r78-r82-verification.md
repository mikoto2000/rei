# Phase 8-C2　R78〜R82 再検証

[変更と保証範囲](review-r78-r82.md)・[初回 8-C2 の検証](phase-08-c2-verification.md)の追補。検証に実アカウント、実課金、外部モデル、本番 DB は使用しない。

## 基準

- 開始時の `origin/main` は `d93d4b705933cbbde5c00dff8d2fb8d82eee920c`。PR #698 を含む。最初に `git fetch origin --prune`。旧検証 `998a0740714858ec0f37af5450a5155ce4a0739b` からレビュー対象 `9bd8cbf5e1481ce37d749a9458531e54d284cda2` までは文書9件のみ。main に対して0遅れ・11先行、31ファイル。レビュー対象から専用 Worktree `C:\Users\mikoto\.codex\worktrees\review-r78-r82\rei` に `codex/agent-delegation-review-r78-r82` を作成。
- 最終実装 `60d15ed222e50fe3dd6c4d8ae4be268d51593286`。最終検証開始前の fetch でも main 不変。以後は文書のみ。ローカル main、元 checkout、他の Worktree の変更なし。storage.db は schema 38、migration 追加なし。
- 初期確認は既存の57件。先に TODO を記録したコミットは `4a289ee92`。実行時の証拠をテスト用 DB で個別に壊し、失敗を確認してから修正した。対象試験は全体回帰と別に加算しない。

## 反例と測定値

| 項目 | Red と修正点 | 判定の根拠 |
|---|---|---|
| R78 | Local に本文なしで19件中1件失敗。直接依存の固定版だけを順序付きで渡した | A と B の異なる目印を C で指定順に検出。D は B だけ。2,048単位の境界、digest 不一致と合計上限、命令文の混入を検査。mixed-order の実送信に先行目印・digest なし。正常系4購読、4受領、320 tokens、外部0 |
| R79 | fail-fast、期限、部分受付拒否で停止前の割り込みにより遅延処理が各1件進んだ。R56 を先行 | ParallelSubAgentDelegatorTest の割り込み無視 worker、ParentActivationTest の遅延4地点。予約前・購読前は購読0、採用前・版保存前は購読1、採用数は版保存前だけ1、全て版確定0・Operation 0。採用前の停止後に届いた17 tokens は S に残る |
| R79 再評価 | B の投影待ち停止でも4件成功していた。ready 後の C 停止でも FAIL_FAST が D を起票していた | 停止後は B が UNKNOWN、D が BLOCKED、A・C 受領2、S の採用済み版3を維持。C だけの停止は FAIL_FAST が計2購読、独立継続が計3購読。完了済み B を含む枝停止でも B は受領済みのまま。親・graph の停止、失効、片側復元では2購読から増えない |
| R80 | S の意図後の親拒否、M commit 前・後、flush、親への転記に障害を注入。追加発行または例外を再現。別途 S usage 保存失敗で購読3 | 下表の通り。最初の拡大検証170件では最後の1枠の敗者まで意図を記録し勝者の購読が0になった。guard 内の事前確認を追加して予約1、購読1。再試験50件成功 |
| R81 | M 完了・S 固定版欠落でも診断なし。通常の子 Tool に v2 の生行が5件出た。独立 pending だけを消すと再 boot で復元された | DagFixture.checkHistory で M revision・消費・巻戻し・依存差替、C の受付欠落・slot・receipt・入力・版・digest、S の版・採用・子・計画・予約・停止版、子 witness を個別に不一致と判定。通常の子一覧は0件、単体取得は拒否。欠落 pending は再作成せず boot 拒否。元の正常版では別 boot・別 Run も MATCHED、破損後 resume は INCONSISTENT、新規予算8を保持 |
| R81 再評価 | 実行中の S の plan・profile 差替で完了、予約・購読改変で4購読。採用済み HTTP の validated_ref 欠落も MATCHED。逆に正当な後着使用量で INCONSISTENT | 変更後は4種類とも先行2購読で停止。混在 graph で C の slot 差替を Tool 側の get と管理 CLI で検出。正規の observeTerminal で同じ23 tokens を2回通知して計23、MATCHED を維持。採用参照欠落は INCONSISTENT。外部送信の増分0 |
| R82 | 規模と履歴に依存する反復検査を確認。機能障害としての再現は求めず、現行の検査を維持 | [責務と測定計画](review-r78-r82.md#r82)、[Issue #699](https://github.com/mikoto2000/rei/issues/699)。p50 / p95、ロック待ち、busy、保存容量は未測定 |

### 予約・会計の障害注入

初期親枠4。子1件を対象とし、いずれも root 停止版1、Operation 0、M は UNKNOWN・使用量不明、再配送の追加購読0。S の2は未確定の意図を示す符号で、2回の消費を意味しない。

| 障害 | 親消費 | M 消費 | S local_reserved | 購読 | 観測 |
|---|---:|---:|---:|---:|---|
| 親拒否 | 0 | 0 | 2 | 0 | 追加発行保留 |
| 親消費後に M rollback | 1 | 0 | 2 | 0 | 親枠を戻さない |
| M commit 後に応答消失 | 1 | 1 | 2 | 0 | 同じ受付を再予約しない |
| M usage flush | 1 | 1 | 1 | 1 | S に80、M 集約0で不明を明示 |
| 親への使用量転記 | 1 | 1 | 1 | 1 | 不明を維持 |
| S usage 書込み | 1 | 1 | 1 | 1 | S に不明、親に正の小計を維持 |

### 共有原資と送信

- GrantBookTest の最後の1枠競合は総枠2で先行1件を確定し、元 Attempt を閉じてから開始する。最初の fixture は先行を ACTIVE に残し、同時発行防止により DAG の予約が拒否された。前提を修正し、実装の上限・既存保留条件は維持した。DAG と手動、2 DAG のどちらでも新規予約1、親消費1、loopback 送信1、Operation 累計2。debit は実際に claim した DAG の件数だけ。両候補を準備しても採用・固定版は0。
- Policy 縮小は予約1、親消費1、追加 Operation・送信・debit 0。claim 後に閉鎖を要求すると追加 Operation 1、debit 1、送信0、POSSIBLE 1。送信後に停止すると送信1、debit 1、遅延終端17 tokens、採用0。外部の停止や課金停止をローカルの停止から推定しない。
- PlanShellExecutionTest の graph 部分は先行の2送信を除く。許可時は外部1 Operation、1 debit、1送信、同一 graph の再配送は増分0。用途外・Policy 拒否は全て0。切断では POSSIBLE 1、外部受領0、混在時の Local は独立に受領。送信先は試験内の loopback のみ。

## 累積受け入れ

| 条件 | 実装・検証根拠 |
|---|---|
| C2 | SubAgentDagService の graph・全 child の M 一括保存、SavedPlan v1 維持と v2 の世代・revision 固定。SubAgentDagServiceTest の末尾 rollback・他 graph・owner・明示 resume、DelegationShellIntegrationTest の A→C、B→D、逆順、fan-in、部分継続、障害、同時 resume |
| A1 | ParentActivation の元 hostSlot 受付、C の事前一括確定、現在の実行権限、Local 購読と Plan 送信の同じ停止境界。ParentActivationTest、製品 Shell、ToolLoopSupportTest で別 Session 拒否、別 slot の別子、再配送・応答消失を確認 |
| B2 | GrantReservations、PlanShellActivations、SqliteDelegationLedger の原資上限・ordinal・debit・独立証拠。GrantBookTest と製品 Shell で競合、失効、複製、分割・修復、保留を検証。Goal 物理枠は既存 GoalDelegationTest の範囲 |
| CX | 片側復元、元 owner に限る再投影、二つの新 Run からの同時 resume、閉鎖と遅延結果、別 boot、検証不能時の追加消費0。R56〜R77 のうち C2 に適用する部分。R34 の七条件、R58、旧 writer、独立証跡、LEGACY_UNRESOLVED、現在 Policy、C1 の停止と ACK は既存回帰で確認。後続 Caller と Goal 配下並列は対象外 |

## 自己レビューと独立レビュー

起票・権限公開から採否・集約、保護保存、履歴照合まで main との差分を通読し、外部開示、worker の割り込みと root 排他、予約と使用量の境界を再検討した。別コンテキストの読取り専用静的レビューを実施。初回は NO GO。指摘された実行中の受付、投影待ちの取消、汎用 Tool、停止証跡、HTTP 終端参照、S の使用量障害を上記のケースで再現・修正した。再レビューでは ready 後の FAIL_FAST と後着会計を追加修正し、独立静的判定は GO。試験の実行・判定は実装担当が行った。最終の同期箇所と例外の明示化は静的レビュー後のため、実装担当が差分を再確認した。

## 最終回帰

2026-12-16 JST、JDK 25。Windows の Surefire XML 1,534ファイルの集計が Maven 最終ログと一致。個別行は Windows の内数で、WSL2 と軽量 CLI は別集計。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 10,417 | 10,407 | 0 | 0 | 10 |
| Architecture | 7 | 7 | 0 | 0 | 0 |
| DAG | 27 | 27 | 0 | 0 | 0 |
| DelegationShellIntegrationTest | 41 | 41 | 0 | 0 | 0 |
| DelegationShellIntegrationTest DAG | 35 | 35 | 0 | 0 | 0 |
| Goal | 224 | 224 | 0 | 0 | 0 |
| GoalDelegationTest | 66 | 66 | 0 | 0 | 0 |
| GrantBookTest | 54 | 54 | 0 | 0 | 0 |
| LocalStreamUsageTest | 18 | 18 | 0 | 0 | 0 |
| ParentActivationTest | 52 | 52 | 0 | 0 | 0 |
| PlanShellExecutionTest | 151 | 151 | 0 | 0 | 0 |
| PlanShellExecutionTest DAG | 10 | 10 | 0 | 0 | 0 |
| SqliteDelegationLedgerTest | 14 | 14 | 0 | 0 | 0 |
| StorageMigrationCoordinatorTest | 27 | 27 | 0 | 0 | 0 |
| ToolLoopSupportTest | 22 | 22 | 0 | 0 | 0 |
| WSL2 Linux x64 | 576 | 576 | 0 | 0 | 0 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 |

- Windows は初回から30件増、verify 36分04秒。DAG・並列は3クラスの合計。Goal 224、うち委譲66は維持。CI と同じ静的ゲート、ArchUnit、package、verify はすべて PASS。Spotless 3,567ファイルで変更必要0（最終回はキャッシュ判定）、Checkstyle 0、SpotBugs 指摘0・解析エラー0。
- 開発中に使用量の障害テストで共有予約 interface に存在しないメソッドを使ったため、実際の親予算を検査するよう直した。後着の試験で既存 fixture が34を報告していたため、当該応答だけ使用量を未報告にしてから元台帳で通知した。対象17件が成功した `73bb1adda` の品質検査は SpotBugs の同期2件・例外再送出1件で失敗。ロックを lambda 内の更新部に移し、保全失敗は原因付きの IllegalStateException とした。除外・閾値・Skip の変更なし。修正後に全体回帰・静的解析・別環境試験を実施した。
- WSL2 Ubuntu 24.04 x64 は初回から30件増、70コンテナ、abort 0、JUnit 383.117秒、最終クラス ZIP の SHA-256 は `cfd2db4c724566a8850e4ac91f08dcc15945c5b5c09cf9a73d04940fafa24f70`。Windows 上でコンパイルしたクラス・jar を Linux 側の一時領域で実行した。軽量 CLI は218＋6件、25.170秒。
- 旧 JVM は36→37 の既知の raw 書込み可を再現。36→38 と37→38 はともに拒否、各組で旧プロセスの claim、観測、書込み、再起動を拒否。Native は main 292、test 16、commands 38、fields 79、records 15 の設定静的照合のみ。実バイナリ生成・起動と本番の配備・課金・隔離は対象外。
- R82 の軽量計測は Windows の JUnit XML。4 node・2 worker・逆順終了の試験は3.451秒。Plan DAG 10条件は3.108〜5.318秒。製品 Shell 全体322.6秒、GrantBookTest 33.34秒。fixture の準備と後始末を含む。初回の逆順3.099秒と単発値だけで傾向や上限を判断しない。上限内での機能停止は見られなかった。

### Skip の照合

初回と同じ10件。実物や任意の性能条件を今回保証したものには含めない。

- `WslPlanAppServerProcessTest.startsRestrictedThreadWithoutTurnThenClosesNativeProcessAndDeletesOwnHome`　`REI_TEST_WSL_CODEX` 未指定
- `DocumentRendererProcessTest.realPlantUmlErrorAndPngAreVerifiedAndDeliveredThroughExistingStore`　`rei.test.plantuml.jar` 未指定
- `FileWriteBenchmarkTest.measureDocumentDiffPages`　`fileWrite.diffPageSamples` 未指定
- `FileWriteBenchmarkTest.measureLargeDocumentApply`　`fileWrite.largeDocumentSamples` 未指定
- `ReadingEfficiencyBenchmarkTest.searchResumeMeasuresInventoryVerificationByCursor`　`rei.benchmark.search-resume` 未指定
- `ReadingEfficiencyBenchmarkTest.searchInitialMeasuresTimeToFirstPageByCandidateCount`　`rei.benchmark.search-initial` 未指定
- `StructuredHttpBenchmarkTest.compareShellAndStructuredApiAgainstIdenticalFixture`　`httpapi.benchmark` 未指定
- `AnswerGenerationIoBenchmarkTest.measure`　`rei.io.benchmark` 未指定
- `StorageReadReuseTest.measureRepeatedReads`　`rei.io.read-benchmark` 未指定
- `OfficialHolidayCsvTest.validatesDownloadedOfficialCsv`　`holiday.csv` 未指定

## 再現

固定配布物の hash と環境変数、旧版2つの archive と compile は [初回の再現手順](phase-08-c2-verification.md#再現手順)に従う。最終実装 SHA の専用 checkout を用い、PowerShell で次を実行する。旧 writer 検査と bundle は現行 test-compile 完了後に行う。

```powershell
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
git diff --check d93d4b705933cbbde5c00dff8d2fb8d82eee920c HEAD
git diff --exit-code 60d15ed222e50fe3dd6c4d8ae4be268d51593286 HEAD -- . ':(exclude)docs/**'
```

## 判定

R78・R79・R80・R81 は PASS。R82 は今回の文書化・課題管理・軽量計測について PASS。Phase 8-C2、8-A・B・C1、通常 Goal・DAG、全体回帰・品質は PASS。最終レビューは GO。追加の利用者判断なし。実環境は NOT READY。C3、Goal 配下の並列実行、8-D 以降は未着手。

提出時は内容を変えずに通常の merge commit を用いる。GitHub 上の PR と main で Java 4、Client 3、静的解析1の成否を別々に確認する。dependency-scan は schedule と workflow_dispatch のみ。linux-glib は vendor の glib-0.18.5、client/src-tauri/Cargo.toml、当該 workflow の変更のみで起動し、今回の差分は該当しない。統合結果と CI の URL は PR と最終報告で管理する。

## 検証対象までのコミット

```text
c99a577fd Characterize durable DAG rollback, repeated tasks and independent branches
2ef63c1cc Bind immutable DAG slots to the checkpoint root and fence branch cancellation
146f5b0b2 Route opted-in DAG waves through guarded Local reservations and versioned node delivery
0fb42c802 Require an explicit DAG grant and guard the pre-claim exposure gap
a54c0d51b Reproject missing DAG receipts under the live fence and exercise mixed and stopped branches
0ed11dc02 Report graph evidence and usage without reopening a managed graph on resume
de8e1f84a Recheck DAG admissions across checkpoints and storage before worker handoff
1cc46b045 Exercise DAG receipt and worker contracts in the Linux suite
9c66a34cc Fence unfinished DAG branches and require successful structured results before adoption
998a07407 Bind Local fan-in to accepted digests and verify graph ownership after reboot
9bd8cbf5e Record PR 698, standalone DAG operations, verification and recovery limits
4a289ee92 List regression cases and acceptance gates for R78 through R82
70cad518c Use bounded verified predecessor data only in declared Local DAG dependencies
c8ee5efe8 Close the managed DAG fence before interrupting parallel workers
379143d58 Fence partially acknowledged DAG budget transfers and preserve observed consumption
6ee93e8e4 Verify historical DAG receipts against the sealed checkpoint, admissions and stop evidence
e6f27bfda Bind live DAG admissions and cancel pending node projections before dependency release
06040706a Check protected HTTP outcomes and stop witnesses on recovery and isolate managed history
73bb1adda Recheck fail-fast at wave claim and retain late HTTP accounting independently
60d15ed22 Make usage locking explicit and preserve storage failure context
```

## 累積変更ファイル

提出用文書を含む main との差分。R は既存の検査を共通化した改名。

```text
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-c2.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-c3.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c2-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c2.md
M	docs/agent-delegation-phase8/implementation-progress/review-r73-r77.md
A	docs/agent-delegation-phase8/implementation-progress/review-r78-r82-verification.md
A	docs/agent-delegation-phase8/implementation-progress/review-r78-r82.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	docs/durable-subagent-dag.md
M	scripts/DelegationLinux.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
M	src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
R066	src/main/java/dev/mikoto2000/rei/storage/GoalAdmissionProof.java	src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
M	src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java
A	src/main/java/dev/mikoto2000/rei/subagent/DagDelegation.java
M	src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java
M	src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentConsensusService.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/LocalStreamUsage.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
M	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
M	src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegatorTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java
A	src/test/java/dev/mikoto2000/rei/subagent/delegation/DagFixture.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
```
