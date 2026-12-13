# Phase 8-C1 R73〜R77 の検証と自己レビュー

2026-12-13 JST。[対応判断・C1 受け入れ表・C2 引き継ぎ](review-r73-r77.md) と合わせて確認する。[初回検証](phase-08-c1-verification.md)の結果は初回の履歴として維持した。

## 作業基準

| 確認 | 結果 |
|---|---|
| 作業開始時の origin/main | `eacb960740ec179b7239568fe8937bcc9158561e`。8-B と R68〜R72 を [PR #697](https://github.com/mikoto2000/rei/pull/697) で統合済み |
| レビュー対象と作業起点 | `origin/codex/agent-delegation-phase8-c1` の `fcb8dcb542e390230aa9c699f01cbe3ac531dc04`。main より 12 件先行、遅れ 0、33 ファイル、+2,177 / -43。独立レビュー対象と一致 |
| 初回の検証対象 | `f0561a7c2590e3755679e7652d326861c9c4560c` から起点までは Markdown 9 件のみ。再適用や追加統合は不要 |
| 専用ブランチ | `codex/agent-delegation-review-r73-r77` |
| Worktree | `C:\Users\mikoto\.codex\worktrees\r73-r77\rei` |
| 今回の最終コード | `dc2022b373e476963a879ebdd58935d1be9b0b79`。以降の記録追加は文書だけ |
| 保存先 | 一時 DB と独立領域のみ。S 38 → 38、C は既存スキーマ。新規 migration なし |

## 特性化と障害注入

ここでの件数は開発中の個別実行で重複を含む。最終回帰には加算しない。変更対象は [GoalDelegationTest](../../../src/test/java/dev/mikoto2000/rei/goal/GoalDelegationTest.java)、[GoalParentFixture](../../../src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java)、[PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)。テスト専用の一時ファイルと SQLite、実際の親 Host と loopback HTTP を使用した。競合は latch、独立 writer、制御した callback と永続境界で同期した。

| 段階 | Red / 特性化 | 修正後の観測 |
|---|---|---|
| R73 | 22 件中 4 件失敗。commit 後・仮公開後の先行停止を成功扱い、公開途中の claim、失効回復後の再使用 | Local 製品経路を含む 23 件成功。root、frozen、親 command、receipt、予約、実購読数も比較 |
| R75 | 障害 12 件中 7 件失敗。6 件は診断不足、1 件は commit 失敗を親が捕捉したときの PREPARED と S 予約確定の食い違い | 関連 33 件成功。別途 3 ordinal の製品経路 1 件成功 |
| R76 | 55 件中 20 件失敗。件数だけの通過、欠落の診断不足、別 DataSource の選択 | 55 件、Local 1 件、Plan 13 件の計 69 件成功 |
| R76 再点検 | 読み手の再接続後に変更した目的で達成可能。通常の履歴整理で ACK 版を失う。停止の元 revision、同一 ACK revision の横流し、完了済み Tool の再提示で破損を検出できない | 各反例を先に再現。定義照合 4 件、整理・停止版 14 件、順序・再提示 6 件の各組が成功 |
| R74 | 17 件のうち取消後の検証 1 件が `verification_unavailable`。同じ試験スレッドに旧 worker の割り込みが残っていた | 既存の割り込み解除を独立した照会の前に移した。テスト側だけの修正後 17 件成功 |
| R77 | C1 の同期予約と DAG の並列予約は保証範囲が異なる | 依存表、正式依頼書、試験表の条件を対応付けた |

### R73 の試験対応

| 番号 | 主な再現位置と試験 |
|---|---|
| 1、2 | `cancellationBeforeSelectionRejectsTheOldReadyRow`、`concurrentStopDuringSelectionSeesOnlyCommittedOrigins`。起票前と C writer 内で競合させる |
| 3、4 | `stopWinsBeforeSelectionCanReturn`。committed / published を個別に確認 |
| 5〜8 | `aProvisionalPermitOrAForeignRepositoryCannotClaim`、`selectedOnceAndBoundToOriginalOwner`。単一起票と claim、owner 不一致、二重 open、遅延 Dispatch |
| 9、10 | `stopDuringOpenClosesTheOriginalRoot`、`admissionFollowedByStopCancelsLateHandleWithoutSubscription`。root 閉鎖確認 1、遅延 handle の取消 1、子開始 0 |
| 11〜14 | `aRevokedPermitCannotBeResurrectedByARecoveredCallback`、`changedStageRevisionOrLostClaimClosesBeforeTheCallback`、`lostOwnerAndNewBootReconcileWithoutRestoringWork`、`anotherWriterCannotCancelOrFreezeAnUnfencedGoal` |
| 15 | GoalChatGatewayTest、GoalLoopServiceTest、GoalBudgetChatIntegrationTest と従来の Goal 回帰 |

### R75 と R76 の直接照合

当初の R75 試験では別 Goal を同じ Project・Session で同時に claim し、11 件中 10 件が既存 UNIQUE 制約で停止した。別 Session に分けて再実行し、診断不足 6 件を確認。commit 例外を握りつぶす親のケースを加えた後の Red が上表の 7 件。制約や集計からの除外は変更していない。

- `transferFaultsCannotReopenTheSameOrdinal` で prepare 前、used 更新直後、commit、例外捕捉、親の false / 例外、二重移管、S 確定、権限失効、別 Goal、repair 留保の 11 条件を比較。C rollback は新規消費 0。commit 失敗は PREPARED 1、commit 後の失敗は COMMITTED 1。準備中は S=2、確定後の失効は S=1。開始・業務受領 0。再オープン後も used と予約数が変わらない。別 thread の通常呼出と子受付の移管を `nestedWorkerCannotTransferTheParentReceipt` で区別した。
- GoalDelegationReservationsTest で同じ予約、別 digest、移管前の解放、停止後の観測を確認。ManagedPlanPreparationTest の `cancelUnissued` から既存の `releaseClosed` を通し、未発行閉鎖後だけ一回解放。SqliteDelegationLedgerTest でも発行済みの拒否を確認。C1 は自動解放しない。
- `goalReservesOneOrdinalPerGroupAndRepair` は製品 Shell の手動送信 2 回と Goal の資料 2 群・修復 1 回を区別。Goal の実送信 3、Operation 3、元 receipt の ordinal 1〜3 に各 34、計 102 トークン、Goal used は親 2 と子 3 の計 5、Grant debit 1、受領 1。`goalNeedsExplicitSubjectAndOneDebit` は通常、subject 不許可、Policy 失効、切断、停止、残枠、6 箇所の失効を分離。元の POSSIBLE は照合後も保持し、正しいファイルが現れても UNKNOWN を飛ばさない。
- `destinationFailureRollsBackTheCheckpointAckAndRedeliveryOnlyReadsTheSavedVersion` と `rollbackAfterBothInsertsAndRestartCannotReissue` は receipt INSERT の前後に trigger で ABORT。C の raw-results / ACK / 受領を一緒に rollback し、S の応答版と一回の既発行は維持。前者は同じ稼働中の保存済み版を再利用、後者は再起動後の新規発行を拒否。`twoSourcesPointingAtTheSameFileCannotShareTheAck` はファイル名が同じ別 DataSource を起票前に拒否。
- `completeCountsNeverReplaceReceiptEvidence` は 19 条件。ACK 消失、受領消失、step / receipt / response / digest / revision / ordinal、旧世代、別主体、C 両側の同時 digest 書換え、予約消失、S の採用・固定版・予約・子・停止版、独立 child 消失を注入。`restoredCheckpointCannotBeResealedAroundNewerAdmissions` は先行 C の別コピー、`restoredStorageWithAClaimButWithoutTheSavedVersionCannotComplete` は S 側だけを保存前相当へ戻した部分復元模擬。通常の transaction 障害と記録改変を区別する。
- `changedPreviousReceiptClosesTheNextModelStep`、`corruptAckCannotBeReplayedAsACompletedTool`、`anEarlierStepCannotBorrowTheLastAckRevision` で前件破損後の次段・再提示と ACK 順序を検査。`reopenedReadersMayVerifyButCannotIssueOrRepairReceipts` は受領確定後に reader を失い、再接続して照合した後も実行を再開しない。`historyCleanupRetainsTheManagedRawResultsButRemovesOrdinaryHistory` と `aDifferentStopRevisionCannotAuthorizeCompletion` が通常整理・停止版を固定する。

## 再現手順

検証対象の専用 checkout と JDK 25 を使用する。[8-B の検証環境と準備](phase-08-b-verification.md#再現手順)に従い、固定 Codex の exe、Copilot の runtime と tree、Linux 用 SDK runtime と JUnit launcher を用意する。機密を含まない専用試験環境を使用すること。`$verifiedCodexExe` は SHA-256 `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a` を照合し、`$verifiedCopilotDirectory` は SDK 2.0.12 の Windows x64 runtime 配置、`$linuxRuntimeJar` と `$linuxLauncherJar` は WSL2 から見える Linux x64 用 2.0.12 と JUnit Platform Launcher 6.1.3 のパスを与える。単独の受け入れ試験は全体の合計に加算しない。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -Pfull '-Dtest=Goal*Test,ParentActivationTest,DelegationShellIntegrationTest#goalUsesOnePinnedChildBeforeIndependentVerification,PlanShellExecutionTest#goalNeedsExplicitSubjectAndOneDebit+goalReservesOneOrdinalPerGroupAndRepair+unmetGoalCanVerifyLaterWithoutAnotherDebit' test
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
& "$env:JAVA_HOME\bin\java.exe" '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux $linuxRuntimeJar $linuxLauncherJar
git diff --check fcb8dcb542e390230aa9c699f01cbe3ac531dc04 HEAD
```

[Linux 選択](../../../scripts/DelegationLinux.java)では既存の Goal と Plan の選択に加え、グループ別予約と未達後の再評価を選択。Local は既存のクラス選択に含む。Windows でコンパイルした両 scope のクラスと依存 jar を [WSL スクリプト](../../../scripts/delegation-wsl.py)で Linux 側の /tmp に配置する。任意の資格情報を与えない。Native は [DelegationNative](../../../scripts/DelegationNative.java) の設定照合に限定する。

旧版は次の準備を追加する。未使用の target/v36、target/v37 を使い、前記の classpath 作成と現行 test-compile 後に [旧 writer 検査](../../../scripts/grant-writers.py) を実行する。[JVM probe](../../../scripts/GrantWriterProbe.java) はこのスクリプトでコンパイルされる。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
foreach($v in @('36','37')){
  $commit=if($v -eq '36'){'643595ad3115364d34c097e72715314e92a3f82a'}else{'2db64b0e7fa3ed3d535f45f5717dfc941af4a26e'}
  $dir="target/v$v"
  New-Item -ItemType Directory -Path $dir -ErrorAction Stop | Out-Null
  git archive --format=tar --output="$dir/source.tar" $commit -- pom.xml src/main .mvn
  if ($LASTEXITCODE) {throw 'git archive'}
  tar -xf "$dir/source.tar" -C $dir
  if ($LASTEXITCODE) {throw 'tar'}
  .\mvnw.cmd -f "$dir/pom.xml" -Pfull compile *> "$dir/build.log"
  Get-Content "$dir/build.log" -Tail 8
  if ($LASTEXITCODE) {throw 'old build'}
}
python scripts/grant-writers.py 38
```

## 最終検証

Windows x64、JDK 25、Maven Wrapper、WSL2 Ubuntu 24.04 Linux x64 を使用。開始時、主要修正後、最終検証前、提出前に origin を取得した。origin/main は `eacb960740ec179b7239568fe8937bcc9158561e` で変化なし。承認済み成果の適用漏れ、重複適用、競合解消、追加取り込みはない。

**品質修正と再実行**　`d96a8b6d1c7008f535a7a552080ac79ee237ab1b` の Windows 全試験は失敗・エラー 0 だったが、SpotBugs が未接続 reader の `NP_NULL_ON_SOME_PATH` と再送出の `THROWS_METHOD_THROWS_RUNTIMEEXCEPTION` を検出し、verify は失敗。明示的な拒否と finally で例外時の閉鎖を保証し、元例外を維持した。関連 3 件と Spotless / SpotBugs を再試験後、下表の全検証を `dc2022b373e476963a879ebdd58935d1be9b0b79` で実行した。WSL2 の初回再起動は旧 SHA を指定したガードで開始前に停止。修正後の HEAD に合わせて再実行し、以下には最終実行だけを記載した。除外、閾値、Skip 条件は変更していない。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend 全体 | 10,351 | 10,341 | 0 | 0 | 10 |
| Goal パッケージ | 224 | 224 | 0 | 0 | 0 |
| GoalDelegationTest | 66 | 66 | 0 | 0 | 0 |
| PlanShellExecutionTest | 141 | 141 | 0 | 0 | 0 |
| GrantBookTest | 49 | 49 | 0 | 0 | 0 |
| ParentActivationTest | 42 | 42 | 0 | 0 | 0 |
| DelegationShellIntegrationTest | 6 | 6 | 0 | 0 | 0 |
| LocalStreamUsageTest | 18 | 18 | 0 | 0 | 0 |
| ToolLoopSupportTest | 22 | 22 | 0 | 0 | 0 |
| StorageMigrationCoordinatorTest | 27 | 27 | 0 | 0 | 0 |
| SqliteDelegationLedgerTest | 14 | 14 | 0 | 0 | 0 |
| アーキテクチャ検査 | 7 | 7 | 0 | 0 | 0 |
| WSL2 Linux x64 | 489 | 489 | 0 | 0 | 0 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 |

内訳に重複がある。Windows は C1 初回比 +54（Goal +52、製品 Shell +2）。Skip は設定依存の WSL Codex 1、実 PlantUML 1、任意ベンチマーク 7、外部の祝日 CSV 1。WSL2 の正式回帰は別の入口で、Windows の Skip を成功に読み替えていない。Linux 配置前後のクラス SHA-256 は `3f1ff72875c0dce6f924e17a6a13b551e2efc4d6a81a1a8fa9085d35aaeab468` で一致。58 コンテナ、Skip と中断 0。R63 の owner / identity と各コピー・同時変更も確認した。軽量 CLI は 218 + 6。

- Maven `-Pfull,quality verify` が package を含め成功。ArchUnit、全体 Spotless、Checkstyle 違反 0、SpotBugs 指摘 0・解析エラー 0、CI 静的解析ゲート PASS。Windows 全体の所要時間 30 分 52 秒 はビルドと回帰を含む。運用時の latency 測定ではない。
- 保存回帰には WAL の確定行を含む backup と空の専用領域への復元、壊れた backup の拒否、移行前後の照合、既存 schema 38 の writer 検査を含む。旧 JVM 36 → 37、36 → 38、37 → 38 はすべて保持中の claim / 観測 / 書込と新規起動を拒否。制御用の直接 SQL は旧 37 では通り、38 では両方拒否。これは S の R68 検証であり、全実配備中の旧プロセスの排除を証明しない。C の別 writer と起票・停止の試験は別に実施した。
- Native 設定の静的検査は main 292、test 16、commands 38、fields 79、records 15。Native バイナリの生成・実行は行っていない。

文書 52 件で相対リンク 1,108 件、見出し参照 178 件、Java メンバー 99 件、試験クラス名 73 件を解決した。9 依頼書とロードマップ、44 ケース ID の一意性、R34・R37、P8-U1=C、表の列数、コードフェンスを点検し、エラー 0。起点からの `git diff --check` も成功。初回 C1 検証文書は変更していない。

## 自己レビューと判定

| 判定項目 | 判定 | 根拠・制限 |
|---|---|---|
| R73、Goal Caller、Activation、R56 | PASS | 起票と仮公開、token と開始世代、一回の元 root、選択・停止の先後、遅延権限と handle の遮断を確認。確定前の意図と S 閉鎖を区別 |
| R74、R57、既存 Goal | PASS | [ケース A の照合表](review-r73-r77.md#r74)のとおり。元受付を参照し、未達・停止・UNKNOWN から自動発行しない。通常の反復・承認待ち・明示再開を維持 |
| R75、Goal 予算 | PASS | 正規親予約と同じ物理枠、commit の成否と移管・子開始を区別。補償は既存の正規条件のみ。使用量不明と後着観測を保持 |
| R76、結果受領、永続化、UNKNOWN | PASS | 同一 DataSource、原子的 ACK と受領、C / S・独立記録・保護版の照合、通常整理後の復元を確認。元の停止や不明を再起動で解除しない |
| R77 | PASS | [C2 の契約](review-r73-r77.md#r77) と正式依頼書を更新。並列実装と安全性実証は含まない |
| Rei Local、Plan HTTP | PASS | 固定した Local と loopback Plan の限定製品経路。未選択・失効した能力や明示 subject のない Grant を使わない |
| Grant、共有原資 | PASS | R34・R71 の共有制約と lifetime / per-activation、原資別上限、複数 Operation で一回の debit。既存 R69 の検査を維持 |
| 8-A、8-B と既存機能 | PASS | 親 Host、共有口座、六 Backend、従来の Goal・通常チャット・/resume・旧経路の回帰を実施。U1〜U4、R1〜R72、P8-U1=C の変更なし |
| 全体回帰・品質、Phase 8-C1 | PASS | 限定製品経路の最終独立レビューに提出可能。追加の利用者方針決定なし |
| 実環境 | NOT READY | 機能の有効化は行わない |
| main と 8-C2 | 未統合・未着手 | 最終独立レビュー承認と利用者の統合指示を待つ。統合後に次の実装依頼で着手可 |

**残る検証範囲**　production Host の配備、本人性・審査権限、全 writer の運用排除、旧配備の移行と LEGACY_UNRESOLVED の解消、実認証・利用権・課金、実接続の内部 retry・Provider 停止、実効隔離、電断・実機の異常終了、Native 実バイナリ、ARM64 / DGX Spark、共有 FS・別ホスト、全正本と独立領域の同時復元は未確認。実アカウントによる推論・課金や本番 DB への操作は行っていない。今回の試験から大規模な履歴での性能保証は導かない。独立記録の検査負荷は [R76](review-r73-r77.md#r76) に記載。別 Worktree やローカル main を変更せず、push、PR 作成、merge は行っていない。

## コミットとファイル

起点から古い順。最後の文書コミットはこの記録自身を含むため件名を示す。

```text
adb6410a8 Fence Goal selection publication and invalidate stale dispatch authority (R73)
d6e5fea9f Expose partial transfers and require a committed Goal receipt on the reserving worker (R75)
71bba9e02 Exercise separate Goal ordinals for Plan HTTP groups and repair under one Grant debit
f6e69d7ad fix(goal): verify the original checkpoint ACK, adopted response and budget across recovery (R76)
44eb43385 test(goal): distinguish fixed steps, re-evaluation, pause and prior UNKNOWN (R74)
e2263d5f6 fix(checkpoint): retain managed ACK revisions during cleanup and match stop revisions (R76)
d96a8b6d1 fix(goal): reject reused ACK revisions and inconsistent completed-tool replay (R76)
9af546d2f docs(goal): map C1 acceptance and recovery, define DAG handoff and parallel receipt checks (R74, R77)
dc2022b37 fix(goal): fail explicitly on missing proof and preserve revocation on exceptional exits
docs(goal): record R73-R77 final regression, quality gates and self-review
```

変更一覧（追加行、削除行、パス）。実装と試験は 15 ファイル、+1,341 / -124。検証後の変更は文書のみ。

```text
1	1	docs/agent-delegation-phase8/README.md
2	0	docs/agent-delegation-phase8/backend-capability-matrix.md
2	0	docs/agent-delegation-phase8/cli-and-tool-contract.md
2	0	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c1.md
4	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c2.md
1	0	docs/agent-delegation-phase8/implementation-progress/README.md
2	0	docs/agent-delegation-phase8/implementation-progress/phase-08-c1.md
196	0	docs/agent-delegation-phase8/implementation-progress/review-r73-r77-verification.md
112	0	docs/agent-delegation-phase8/implementation-progress/review-r73-r77.md
1	1	docs/agent-delegation-phase8/implementation-roadmap.md
2	0	docs/agent-delegation-phase8/parent-host-contract.md
2	0	docs/agent-delegation-phase8/persistence-and-recovery.md
2	0	docs/agent-delegation-phase8/phase-boundaries.md
2	0	docs/agent-delegation-phase8/test-strategy.md
2	0	docs/agent-delegation-phase8/upper-execution-and-activation.md
2	0	scripts/DelegationLinux.java
92	29	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
18	0	src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java
238	23	src/main/java/dev/mikoto2000/rei/goal/GoalDelegations.java
6	6	src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java
123	0	src/main/java/dev/mikoto2000/rei/storage/GoalAdmissionProof.java
8	1	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
89	48	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
6	0	src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java
1	1	src/main/java/dev/mikoto2000/rei/storage/ProtectedDelegationSnapshots.java
6	1	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
7	2	src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
44	7	src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java
662	0	src/test/java/dev/mikoto2000/rei/goal/GoalDelegationTest.java
39	6	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
```

合計 31 ファイル、追加 1,676 行、削除 126 行。
