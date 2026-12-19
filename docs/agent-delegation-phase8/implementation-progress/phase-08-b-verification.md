# Phase 8-B の検証と自己レビュー

対象は[同じ Plan 口座の複数 Standing Grant](phase-08-b.md)。基準の履歴、途中の試験、最終検証を分けて記録する。

## 作業Ⅰ　統合

- `git fetch origin --prune` 後の main は `9b03489773f2cb086d784c41b8b70c06789c2497`。8-A は `52d019e9b225d9dd568810b93fafd12b6d2b82c0`、R63〜R67 の承認済み先端は `ca8de8772ac16f1a7b2d436c823bda4461642c95`。前者を後者が包含。遅れ 0、先行 14 + 14、累積 70 ファイル、レビュー分 47 ファイル。検証対象 `1ffa593aa4ac51783ccdc8d93a009ed339745487` からの差は review-r63-r67-verification.md だけ。
- [PR #696](https://github.com/mikoto2000/rei/pull/696) の最終 HEAD は承認済み先端と同一。既存の重複 PR なし。必須チェックの指定がなくても実際に起動した全ジョブを確認した。[Java](https://github.com/mikoto2000/rei/actions/runs/49030527034)・[静的解析](https://github.com/mikoto2000/rei/actions/runs/49030527041)・[Client](https://github.com/mikoto2000/rei/actions/runs/49030527105) 計 8 ジョブ成功後に通常マージ。
- マージ後に再 fetch。マージ commit と origin/main は `643595ad3115364d34c097e72715314e92a3f82a`。親は開始時 main と承認済み先端。承認済みツリー `c75c68e91e73aa178bd174b5f713ec6d4509704a` と差分なし。schema 36 と ParentSchema、R63〜R67、一般配布の親経路の既定無効を維持した。
- マージ後の [Java](https://github.com/mikoto2000/rei/actions/runs/49032581797)・[静的解析](https://github.com/mikoto2000/rei/actions/runs/49032581784)・[Client](https://github.com/mikoto2000/rei/actions/runs/49032581781) も 8 ジョブ成功。両実行とも Windows 分割回帰、POSIX、ランチャー、集約、静的解析、軽量 CLI、Native frontend/Rust が対象。対象パス外の Linux GLib、定期・手動の脆弱性検査はこの PR / push で起動していない。統合 PASS 後に作業Ⅱを開始。

## 作業Ⅱ　検証対象

`codex/agent-delegation-phase8-b` を統合後の main から作成。専用 Worktree は `C:\Users\mikoto\.codex\worktrees\phase8-b\rei`。主要実装後と最終検証前にも fetch し、追加差分なし。実装・試験・スクリプトの最終検証対象は `ef3e4d8879715096552ecda547c960270b845caa`。文書は検証後に別コミットし、提出時の HEAD・行数・main の最終照合は提出報告に記載する。

## 契約別の試験

[GrantBookTest](../../../src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java)、[SqliteDelegationLedgerTest](../../../src/test/java/dev/mikoto2000/rei/storage/SqliteDelegationLedgerTest.java)、[PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) を中心に実施。最初の単一 Grant・親・移行・管理の 96 件、追加の特性化後の台帳 14 件など、途中の件数は最終結果に足さない。

| 対象 | 変更前・障害注入 | 修正後に検査した事実 |
|---|---|---|
| 特性化 | 既存の単一 Grant の通常発行、親の 2 ordinal、失効、改名。possibleGrantOperationOccupiesTheManualSlotEvenForAnotherOwnerAfterRevoke を追加 | claim 前 debit 0、後 1。取消後の POSSIBLE は別 Project の手動 claim を阻止 |
| B1 | losingWriterDoesNotEvenTakeAReservation は口座、系列、手動混在の全 3 ケースで当初 2 件が予約に成功 | 別接続、CyclicBarrier で同時開始。成功 1、敗者の追加予約 0、先行分以外の Operation 1、同一 claim 再使用不可。勝者は実 loopback へ HTTP 1 件、対応する op 証跡あり |
| B2 | twoStepSlotsRaceOneGrantActivationBeforeDebitingTheSharedParent。2 つの子をバリアで同期 | 実 Checkpoint・ParentBoot・異なる child の受付 2、残り 2 から親残 1、予約 1、元 root の debit 1、送信 1。別途 duplicateDeliveryAndTwoChildrenContendForOneParentSlot で重複と親最終枠を検査 |
| B2 修復 | repairAndSecondGroupUseOneGrantDebitAndOneAccountAttempt で初回結果を棄却 | 再検証と第 2 群で計 3 操作、3 slot、通算 Attempt 1、系列 debit 1、COMPLETE。後続の手動枠なし |
| B3・R58a | changingProfileAndRecreatingGrantRetainsConsumption。取消、YAML 削除、名称・目的微修正・Profile 交換、本人再承認と再削除・復元 | 同一 purpose・lineage、別名 2、承認版 2、消費 3、残 0。送信増分なし。元の設定へ戻しても旧申請で再開不可 |
| B3・R58b | oneIndependentReviewWinsTheSameHistoryAndRetainsPriorNames、unresolvedIdentityAndOldApprovalCannotReactivateOrSplit | 同じ履歴版の独立新設は一件。同一目的、Session 変更、保留、古い receipt を拒否。管理だけで発行なし |
| B4・R58c | migrationKeepsUnattributableDebitsAndUnknownWithoutInventingAVersion。移行中に ROWS_IMPORTED で中断、再試行、再オープン | 失効 1、旧名と旧 activation、同じ Operation ID と POSSIBLE、過去版 0、manifest 1、帰属未確認で新規停止。分割・統合は 4 |
| 片側復元 | staleSnapshotBeforeClaimCannotIssueAgainstTheNewerIndependentJournal。claim 直前の DB を上書き復元すると当初は再 claim が成立 | 予約意図と claim に独立証跡を追加。復元後の再 claim と旧 writer 形式の直接 INSERT を拒否。R63 の物理所有・別 JVM・独立領域置換の試験は別に維持 |
| 固定版 | 当初、durableParentUsesOriginalOrdinalsAndSingleGrant の手動と親の使用版 JOIN が 0 件 | 同じ決定と発火・debit に 3 件対応。versionReplacementCannotSubstituteForAReservedPlanOrReleaseDebit で旧版を保持し、未発行を STOPPED、終端後の旧 worker を拒否 |
| 失効 | revokeInThePostCommitFencePreventsHandoffAndKeepsTheOtherGrantBlocked が claim 後、送信前に取消。staleLimitCasAndRevocationAfterReservationCannotBeSpent は上限縮小と旧版の再提出 | 送信 0、UNKNOWN、別 Grant・手動の追加予約 0。遅着 11 token は記録、採用不可。上限縮小後の旧申請拒否 |
| 保留・重複 | conflictingPendingPurposeAlsoClosesAlreadyReservedGrants で、自己レビュー時に保留用途と重なる予約済み claim が通った | 重複を履歴から検査し、旧計画を閉鎖。送信と Operation は 0 |
| 製品 | twoReviewedPurposesShareManualAndParentCapacity。最初の複数定義で未審査の single 申請が通る問題も試験化 | 未接続 4、審査なし 3、偽 receipt・古い取消版 6。別 Project の資料拒否。先行手動 1 + A の手動 1 と親 2 + B の 1 で通算 5。A の取消後も B の版 1 と個別残を保持。次の発行 3 |

競合の順序はバリア、実際の writer、claim 前後のコールバックで制御。実時間上限は試験ハングの検出用。ループバック HTTP は 10 秒、応答取得 15 秒、親競合は最大 30 秒。単体の承認フェンス差し替えは保存境界の試験用。製品試験は既存 /approval、保護資料、Plan HTTP、親 Tool、投影と ACK を通す。

A1〜A3、R56a〜d、R57a〜d、R63〜R66 は[前回の試験対応表](review-r63-r67-verification.md#必須障害試験)に従い、ParentActivationTest、DelegationAdministrationTest、LocalStreamUsageTest、ToolLoopSupportTest、親経路の製品試験を再実行した。R67 は[Host の契約](../parent-host-contract.md)と既定無効を維持。別途実環境の起票を実証したものではない。

## 再現手順

Windows 11 x64、NTFS、OpenJDK 25+36、PowerShell。検証済み Codex CLI 0.162.1 の Windows x64 実行体、Copilot SDK 2.0.12 の Runtime 1.0.125 の展開済み native/win32-x64、Linux x64 の SDK JAR、JUnit Platform Launcher 6.1.3 を用意する。変数と JAR の取得手順は [R66 の再現手順](review-r63-r67-verification.md#再現手順) を参照。実アカウント、実送信先、本番 DB は不要。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
if ((Get-FileHash $verifiedCodexExe).Hash -ne 'dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a') { throw 'Codex hash' }
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt'
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
& "$env:JAVA_HOME\bin\java.exe" '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux $artifact $launcher
```

各コマンドの終了コードを確認する。WSL2 Ubuntu 24.04 x86_64、JDK 25、Linux の /tmp（ext4）へ展開。[正式選択](../../../scripts/DelegationLinux.java) に GrantBookTest と二つの製品試験を追加した。[バンドル作成と検証](../../../scripts/delegation-wsl.py)・[Native 静的照合](../../../scripts/DelegationNative.java) の契約はそのまま。全体検証後に再現する場合も同じ SHA の classes と test-classes を使う。

## 修正と再検証

- 移行を含む特性化から開始し、失敗を先に確認した競合、復元、保留用途について上表の経路を修正してから同じ試験を再実行した。DDL の初期案で SpotBugs が可変 SQL の実行を指摘した。prepared statement に移しても動的に組み立てた SQL という問題が残った。
- Windows 初回全体 `18740453c314f24306aebe63ec270174cdbff085` は 10,233 件、成功 10,220、失敗 1、エラー 2、Skip 10。管理申請を持たない直接台帳の取消で、従来の失効拒否より先に lease を無効化していた。管理申請があるときにのみ Attempt を閉じるように修正し、直接台帳では現行の失効投影で拒否する順序を維持した。
- 二つのエラーは CliCatalogControllerTest。Picocli の共通ヘルプが承認版の `--version` を版表示に使用するため、承認版の引数を `--grant-revision` に変更。対象の台帳 14、Grant 13、製品 2、カタログ 4 は 33/33 成功。中間の成功を最終件数へ加えていない。
- `ea80de70f5ba148b6c00a19c5f49546069b59a86` では 10,233 件、成功 10,223、失敗・エラー 0、Skip 10。SpotBugs の SQL_PREPARED_STATEMENT_GENERATED_FROM_NONCONSTANT_STRING が 1 件残り verify は失敗。ParentSchema と同様に固定の CREATE TABLE と CREATE TRIGGER を分け、ソース内の定義と sqlite_schema を個別に検査する。除外・閾値変更なし。修正後の移行と Grant 40/40、SpotBugs 所見・解析エラー 0 を確認してから全体を再検証した。

## 最終検証

| 2026-12-13 JST | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 10,233 | 10,223 | 0 | 0 | 10 |
| うち製品 Shell | 127 | 127 | 0 | 0 | 0 |
| うち GrantBookTest | 13 | 13 | 0 | 0 | 0 |
| うち親 Activation | 42 | 42 | 0 | 0 | 0 |
| うち Local 含む Shell 統合 | 5 | 5 | 0 | 0 | 0 |
| うち Local 使用量会計 | 18 | 18 | 0 | 0 | 0 |
| うち ToolLoopSupport | 22 | 22 | 0 | 0 | 0 |
| うち migration coordinator | 27 | 27 | 0 | 0 | 0 |
| うち SQLite 委譲台帳 | 14 | 14 | 0 | 0 | 0 |
| うちアーキテクチャ検査 | 7 | 7 | 0 | 0 | 0 |
| 軽量 CLI（218 + launcher 6） | 224 | 224 | 0 | 0 | 0 |
| WSL2 Linux x64 関連 Jupiter | 311 | 311 | 0 | 0 | 0 |

- Windows の Skip は環境変数 REI_TEST_WSL_CODEX 未設定 1、PlantUML JAR 未指定 1、ベンチマーク入力の未指定 7（ファイル書込 2、読取り 2、HTTP 1、回答生成 I/O 1、ストレージ読取り 1）、祝日 CSV 未指定 1。Windows の WSL 用 App Server 実行体の試験は Linux での関連試験とは別である。
- Maven package / verify、ArchUnit、全体 Spotless（3,558 ファイル、最終回は全件キャッシュ一致、修正対象 0）、Checkstyle、SpotBugs、CI 静的解析ゲート PASS。Checkstyle 違反、SpotBugs 所見と解析エラーは各 0。Native 用 reflect-config は main 292、test 16。38 command 型、79 picocli フィールド、関連 15 型を静的照合。実バイナリのビルド・動作保証を含まない。
- WSL2 へ渡した classes ZIP の SHA-256 は `aba030226ff482f0884a5949e9aec86b6e1fc1139b6c6aa416750f0510ed4ebc`。同一実装でのログは専用 Worktree の target/releaseB.log、cliGateB.log、linuxB.log。試験データ、依存物、ログをコミットに含めない。
- 文書は 44 ファイル、相対リンク 908 件、見出し参照 95 件、実装依頼書 9 件、テスト戦略の 44 ケースを検査。リンク先、表の列、コードブロック、参照した Java 型・メソッド、シナリオ ID にエラー 0。`git diff --check` も確認。

## 自己レビューと完了判定

| 項目 | 判定 | 根拠と制限 |
|---|---|---|
| 作業Ⅰ | PASS | マージ後の二親、ツリー、CI が一致 |
| Characterization | PASS | 単一申請、取消後の曝露、親・手動と[全経路の点検](phase-08-b.md#全発行経路と会計) |
| R34 条件1 | PASS | 独立審査と各 owner の決定。A と B の Project、Session、Role、Agent、資料、消費、失効を分離。Shell の本人は local-shell に限定し、別 principal は保存層で検査 |
| R34 条件2 | PASS | 物理 scope を固定。手動・親を含む全発行を同じ上限と曝露で制約。確認不能な writer との混在はサポート外 |
| R34 条件3 | PASS | 旧名・新名は同じ系列。競合・一致なし・失効・残数不足で他候補へ切替えない。親からの ID・別の権限を信用しない |
| R34 条件4 | PASS | schema 36 の元表 15 表で全列の照合を実施。記録済みの旧 owner・取消・POSSIBLE・保護参照等を保存。復元できない版の新設は禁止 |
| R34 条件5 | PASS | per-activation と lifetime は同じ最初の debit。親予算、口座、修復 slot はそれぞれの単位で検査 |
| R34 条件6 | PASS | B1、B2 の競合、権限変更と claim の競合、B4 の再適用と片側復元。失効済み worker の採用を拒否 |
| R34 条件7 | PASS | 保留・所有不一致・旧 writer では発行を閉じる。安全な読取り・取消・照合を維持。自動再送なし |
| R58 | PASS | 継続と独立の判断には認証した管理者を要求。保留・旧名・根拠・履歴版を保存。将来の分割と統合は拒否 |
| 承認 revision | PASS | 決定、入力、receipt と旧版を不変にし、Attempt に固定。更新で既存計画は置き換わらない |
| 共有予算・共有曝露 | 各 PASS | S の予約と発行で同一原資を再集計。消費は Attempt 単位、POSSIBLE は Operation 単位。失効で解除せず U3 の元操作と追加枠を維持 |
| 親予算 | PASS | 元の受付とカウンターを再使用。再配送時の増分なし。reserved=2 から自動再予約しない |
| 製品経路 | PASS | 二用途を同時に有効化。実際の CLI、承認、親、SQLite、独立領域、HTTP、保護結果、投影を通す。外部接続は loopback |
| 永続化 | PASS | coordinator のバックアップ、付加的移行、CAS、一意制約、更新禁止、独立証跡を使用。全記録の同時巻戻しは配備側の保全が必要 |
| CLI | PASS | 管理者比較と owner 用一覧を分離。不正 receipt・古い版・未接続・保留を区別。復元不明に上書き操作なし |
| R43・R55 | PASS | Copilot・Claude の既存の課金主体制限を変更せず、複数 Grant を有効にしない |
| Phase 8-A | PASS | R56〜R67 の契約を再利用。停止後の遅着・親再配送・排他・Local 会計と既存経路を再検証 |
| 全体品質 | PASS | 上記最終検証の範囲 |
| Phase 8-B | PASS | 管理された Plan HTTP 経路で独立レビューへ提出可 |
| 実環境 | NOT READY | 管理者本人性、同一業務の監査、配備固有の全 writer、資格・課金・隔離・外部送信、独立領域の復旧を要実証 |
| Phase 8-C1 | 独立レビュー・統合後に着手可 | 今回は未着手。後続は[引き継ぎ](phase-08-b.md#後続への引き継ぎ)を参照 |

### 点検した境界

- 権限変更は既存の排他から S の writer へ入る。新しい管理者コールバックは、認証済みの現在の管理権と最大値の判定だけを行う。管理操作への再入、別 root の guard の流用、ロック内で人間の入力を待つ実装は許可しない。競合試験でハングなし。全実行順の無停止性を証明したものではない。
- 残枠を表示する読取りと、新たな送信を許可する検査を分けた。S の commit 後と実送信前の境界でも失効を再検査する。会計・監査の受領と採用権限を分け、送信可能性を残す。過去の Operation と照合不能な予約は人による確認が必要。
- 移行 transaction 内では S の元表を検査する。他 DB の承認・監査・バックアップ、独立 witness の物理同一性は[移行手順](phase-08-b.md#移行時の照合表)に従い、閉鎖した配備で別に確認する。試験には一時 DB とテスト用保護領域を使用した。本番の移行・認証・課金・外部推論は未実施。
- 旧 `/agent`、通常チャット、`/resume`、6 Backend の回帰は全体検証で扱う。実配備の新しい有効化や、個々の上位 Caller の再設計を含まない。別の利用者判断は不要。作業Ⅱはローカルコミットまで。

## コミットとファイル

統合後から検証対象まで。

```text
420453dbb test(storage): characterize shared exposure after single grant revocation
10e2dbb52 feat(storage): migrate standing grant evidence to schema 37 and quarantine unknown history
56442d336 feat(storage): serialize purpose reviews and retain owner aliases with independent receipts
0e7b7ccb5 feat(delegation): bind immutable owner approvals to the original attempt and activation
a0fb77efa feat(storage): enforce payer and activation capacity before parent reservation and dispatch
b63b72550 feat(cli): separate managed purpose review and owner approval for Plan grants
0bcbb23f4 fix(storage): fence stale restores and earlier issue writers before transport
4ae2a31fe fix(delegation): require managed enrollment and preserve exhausted purposes across config recreation
e11b076a2 test(delegation): race two durable admissions against one root slot and run grant cases on Linux
98d707545 fix(delegation): retire superseded plans and deny conflicts across pending purpose history
18740453c test(storage): verify one debit across repair and groups with prepared schema DDL
e1109bdd5 fix(storage): preserve direct single-grant revocation semantics outside managed applications
ea80de70f fix(cli): distinguish grant revision from Picocli version help
ef3e4d887 fix(storage): create fixed grant tables and triggers using distinct SQLite DDL
```

```text
3	0	scripts/DelegationLinux.java
130	19	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
93	20	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
756	0	src/main/java/dev/mikoto2000/rei/storage/GrantBook.java
104	0	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
230	0	src/main/java/dev/mikoto2000/rei/storage/GrantSchema.java
26	0	src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java
23	0	src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java
64	58	src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
3	1	src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
34	2	src/main/java/dev/mikoto2000/rei/subagent/DelegationCommands.java
12	0	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
8	0	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfiguration.java
17	1	src/main/java/dev/mikoto2000/rei/toolcontract/FixedPlanShell.java
686	0	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
28	0	src/test/java/dev/mikoto2000/rei/storage/SqliteDelegationLedgerTest.java
260	10	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
17 files changed, 2477 insertions(+), 111 deletions(-)
```

別途、以下を文書のみの提出コミットで更新する。

```text
docs/agent-delegation-phase8/README.md
docs/agent-delegation-phase8/implementation-roadmap.md
docs/agent-delegation-phase8/implementation-progress/README.md
docs/agent-delegation-phase8/implementation-progress/phase-08-b.md
docs/agent-delegation-phase8/implementation-progress/phase-08-b-verification.md
```
