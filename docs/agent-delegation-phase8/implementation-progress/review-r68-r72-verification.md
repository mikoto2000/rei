# R68〜R72　検証と自己レビュー

[指摘、変更と保証範囲](review-r68-r72.md)・[初回の実装記録](phase-08-b.md)・[初回の検証記録](phase-08-b-verification.md)

## 作業基準

| 項目 | 確認内容 |
|---|---|
| 開始時の origin/main | `643595ad3115364d34c097e72715314e92a3f82a`（PR #696、schema 36） |
| 独立レビュー対象、作業基準 | `2db64b0e7fa3ed3d535f45f5717dfc941af4a26e`（schema 37）。origin とローカルの codex/agent-delegation-phase8-b が一致 |
| 前回の検証コード | `ef3e4d8879715096552ecda547c960270b845caa`。初回提出まで Markdown 5 ファイルのみ |
| 最終検証コード | `b4ad84c32ea5e5b810c5eb500267087981c0e327`（schema 38）。この後の提出用追記は docs のみ |
| ブランチ | `codex/agent-delegation-review-r68-r72` |
| Worktree | `C:\Users\mikoto\.codex\worktrees\review-r68-r72\rei` |

開始時に `git fetch origin --prune`。main に対し 15 コミット先行、遅れ 0、22 ファイル差。基準に 8-A と R63〜R67 が含まれるため再適用なし。主要修正後、全体検証の各開始前、提出前にも fetch し、最終 origin/main は開始時と同じ `643595ad3115364d34c097e72715314e92a3f82a`。実装側の統合競合なし。

## 反例と修正

| 契約 | 修正前・調査 | 修正後の観測 |
|---|---|---|
| Characterization | 旧コードで GrantBook 13、台帳 14、所有権 6、migration 27、製品 2 | 合計 62 成功。以下はこの基準に加えた検査 |
| R68 | detachedWriterCannotChangeReservedOrChargedState の先頭の予約更新が成立。独立 JDBC の prepared statement も 36→37 で有効 | 38 で予約、原資付替え、Grant、debit、終端、曝露、lane、保護参照、意図なし INSERT を拒否。Operation・debit・予約各 1。現行担当は取消と遅着 11 token 保存可 |
| R68 排他 | active lease と意図的に解放した lease で旧プロセスを比較 | oldWriterCannotRaceTheLastSharedReservation で旧予約 0、現行側が最後の枠を確保。missingDeploymentLeaseClosesEnrollmentAndClaimButKeepsCancellation で新規登録・claim 0、取消可 |
| R69 | 初回の故障注入は検査側に誤りがあり、修正した 19 ケース中 14 が Red。既存検査でも拒否できた欠落を区別した | inconsistentHistoryOrProjectionNeverAuthorizesAnotherAttempt は連番・履歴・receipt・ceiling・版・旧現値・失効・予約・debit・使用版・Operation・終端・経路・独立ファイル等の 19 入力で再予約なし。正常な反復照合も実施 |
| R69 部分確定 | databaseFailureAfterWitnessCannotBeRetriedOrResealed で同期後に例外。mismatchedProofStillAcceptsLateEvidenceAndBlocksAdoption で既存証跡を破損 | rollback 後も先行 mark の内容は不変で再試行不可。遅着 19 token は保全し成果採用を拒否 |
| R69 追加点検 | 復元で停止、外部上限、登録だけが変わる 3 例を追加し、当初はいずれも不一致を見逃した | 復元で OPEN に戻した行、登録・上限の差、拒否ビット解除を検出。緊急停止後 UNKNOWN と POSSIBLE、終端 3 token、debit 1 を確認。終端・採用・親の再投影を分ける |
| R70 | scope と解除可否の診断 2 件が Red。`*` に空の集計を返していた | 36 の保留による実原資と全 Plan の閉鎖を別々に検査。旧名、発火、決定、失効、操作、消費を保持。取消・停止・17 token の追記後も解除せず、他 owner に一覧を返さない |
| R71 | 管理審査だけで実行条件を代替できていた。未公開のままの審査を拒否するテストが Red | 設定範囲 10、承認 8、設定 11 拒否。既消費 4 と予約 2 のまま 3 で超過、19 への緩和後も 8。旧版再提示・失敗・再起動時 UNVERIFIED、Operation 0 |
| R71 競合 | claim 後の callback、送信後、修復・次群直前、親の予約前で変更 | transport 未起動でも POSSIBLE・debit 1。送信後は実 loopback 1、遅着 17 token、成果採用拒否。追加 claim は直前の操作数と元 debit のまま。親受付後の latch で管理変更を先行し親残 2、debit・操作 0 |
| 管理者と Host | Shell の失効試験が改名時の正規再審査にも及び、事前試験 96 件中 1 件が PROFILE_DENIED | 再審査側に正規管理者を残し、もう一方では失効後 compare が 3、承認済み実行は独立。管理者 5、実行値 9、有効 5。製品試験で 3 への縮小と緩和を確認 |
| 品質 | 途中の差分コンパイルでは古い schema 定数を保持した試験が 23 件失敗。SpotBugs が可変 SQL 1 件を検出 | 依存する試験クラスも再コンパイルして 65/65。projection の SQL を各固定文で prepare し関連 21/21 と SpotBugs 0。閾値・除外変更なし |

初回の Windows 全体実行（`b41490058a58cf2d7d4c8b2673082bacc0722e25`）は 10,269 件、失敗 0、エラー 3、Skip 10。計測用 JDBC ラッパー越しの SQLite 関数登録で StreamingPersistenceTest が 2 件、通知欠損の準備で無関係な委譲表まで落としていた AutonomousNotificationMigrationTest が 1 件失敗した。`Connection.unwrap` で実接続へ登録し、欠損対象を outbox のみに絞った。両クラスと旧接続拒否を別出力先の JUnit で 14/14 確認し、実装修正後に全体を再実行した。

主な試験は [GrantBookTest](../../../src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java) と [PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)。バリア、latch、固定時計、実 Connection と送信前 callback を使用。タイムアウトは停止不能検出用で、sleep による順序制御は使っていない。

## 旧 JVM と migration

Windows x64 build 26300、OpenJDK 25+36、sqlite-jdbc 3.54.1.0。各旧 SHA の実装を git archive からコンパイルし、同一依存 classpath で別プロセスとして実行した。旧版の配布済み Native や実アカウントは使っていない。新旧 coordinator と台帳は製品コード。試験用バリアで保存先を保持し、先行 claim 済みと未 claim の二つの lease を渡す。直接 SQL は旧製品の通常操作とは別の反例。

| 旧→移行先 | 旧 coordinator が保持中の移行 | lease だけ閉じて移行した後の旧 claim・旧終端・原資登録・旧版再起動 | 移行前 prepare 済みの直接 UPDATE |
|---|---|---|---|
| 36→37 | 拒否 | すべて拒否 | 成立 |
| 36→38 | 拒否 | すべて拒否 | 拒否 |
| 37→38 | 拒否 | すべて拒否 | 拒否 |

全組で Operation 1、POSSIBLE、使用量 NULL。今回の許可範囲で確認できたのはこの保存境界まで。過去の全バイナリ、実配備の接続、既に発行した外部処理の停止を証明しない。別に `oldReceiptOnlyJournalRemainsHeldAfterUpgradeAndReopen` でテスト用 DB の版と証跡を旧状態にした。バックアップは初回のみ、旧 manifest contents・決定 ID・発行 ID・debit の維持と証跡の非補完を確認。36 からの移行中断と再適用、空からの作成、片側復元も対象。

## 再現手順

新しい専用 checkout で、上記の検証 SHA を使用する。[前回の環境設定と実行コマンド](phase-08-b-verification.md#再現手順) に従い Windows の固定実行体・SDK tree を照合する。Windows は `.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify`、`.\mvnw.cmd -f terminal/pom.xml verify`。`.\.github\ci\static-analysis-gate.ps1`、[Native 設定静的照合](../../../scripts/DelegationNative.java)、[WSL2](../../../scripts/delegation-wsl.py)も同じ手順で実施する。[Linux 選択](../../../scripts/DelegationLinux.java)は GrantBookTest 全体と製品 2 件を既に含む。

旧版比較は [JVM probe](../../../scripts/GrantWriterProbe.java) と [制御スクリプト](../../../scripts/grant-writers.py) を利用する。現在版のコンパイル後、空の target/v36 と target/v37 を作れる状態で次を実行する。標準入力の合図ごとに子 JVM が進行する。試験 DB は一時ディレクトリに限る。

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
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt'
python scripts/grant-writers.py 38
```

## 最終検証

`b4ad84c32ea5e5b810c5eb500267087981c0e327`、2026-12-13 JST。Windows の内訳は全体に含む。別環境と旧版比較の件数を合算しない。

| 検査 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend 全体 | 10,269 | 10,259 | 0 | 0 | 10 |
| 製品 Shell | 127 | 127 | 0 | 0 | 0 |
| GrantBookTest | 49 | 49 | 0 | 0 | 0 |
| 親 Activation | 42 | 42 | 0 | 0 | 0 |
| Local を含む Shell 統合 | 5 | 5 | 0 | 0 | 0 |
| Local 使用量会計 | 18 | 18 | 0 | 0 | 0 |
| ToolLoopSupport | 22 | 22 | 0 | 0 | 0 |
| SQLite migration coordinator | 27 | 27 | 0 | 0 | 0 |
| SQLite 委譲台帳 | 14 | 14 | 0 | 0 | 0 |
| アーキテクチャ | 7 | 7 | 0 | 0 | 0 |
| 軽量 CLI（218 + launcher 6） | 224 | 224 | 0 | 0 | 0 |
| WSL2 Linux x64 関連 | 347 | 347 | 0 | 0 | 0 |

- Windows の Skip は WSL 用 Codex 実行体の環境変数 1、PlantUML JAR 1、計測用入力の未指定 7（書込 2、読取り 2、HTTP 1、回答生成 I/O 1、ストレージ読取り 1）、祝日 CSV 1。WSL2 の正式選択は別集計。live は対象外。
- Windows Maven package / verify、ArchUnit、全体 Spotless（3,561、要修正 0）、Checkstyle 0、SpotBugs 0・解析エラー 0、CI 静的解析ゲート PASS。Native 設定は reflect-config が main 292 / test 16、command 型 38、フィールド 79、関連型 15 の静的照合 PASS。
- Ubuntu-24.04 の一時領域へ展開し、依存物・Runtime も Linux 側に配置。授受した classes ZIP の SHA-256 は `1188f50901a80ed89065b307a768ed898859e5ecbbca3a2e27a5d8c2813fd3ce`。ログは専用 Worktree の target 以下の release72final.log、cli72final.log、legacy38final.log、linux72.log。ログとバイナリは提出に含めない。
- 文書検査は Phase 8 と関連する Phase 1 の 48 ファイル。相対リンク 1,000、見出し等 151、Java メソッド参照 99、実装依頼書 9、シナリオ 44。参照、表の列、コードブロック、R34・R37 と索引の整合を検査。`git diff --check` と検証対象からのコード差分なしを提出時に再確認する。

## 自己レビューと判定

[初回の受け入れ条件](phase-08-b-verification.md#契約別の試験)に対応する同じ試験を今回の実装で再検証した。履歴値は合計に含めない。

| 条件 | 評価と根拠 |
|---|---|
| R34-1 独立用途 | R58b の審査 CAS、管理者・二つの owner・用途別の人間決定。別 Project の資料と偽 receipt を拒否 |
| R34-2 共有と個別 | B1 の口座、系列、手動混在の最終枠競合。二重予約と実送信を検査し、通算上限を Policy でさらに制限 |
| R34-3 継続と候補 | B3・R58a/b。改名と Profile 交換、失効後の承認版 2 でも元の消費 3、残 0。重複や保留時は既存予約も閉鎖し自動差替えなし |
| R34-4 旧系列 | B4・R58c。36 の用途や承認版を捏造せず、同じ発火・失効と未確認分を保全。分割・統合、保留解除は未提供 |
| R34-5 発火・予算 | B2 の親二受付と重複・親最終枠。修復と第 2 群で 3 Operation、3 slot、1 Attempt・1 debit。縮小後は追加発行前に拒否 |
| R34-6 競合・復元 | claim 前の DB 巻戻し、独立先行・欠損・内容置換、親の失効と権限縮小。DB 単独の整合では再開不可 |
| R34-7 縮退 | 失効・不明・旧版の発行、別許可への自動移行を閉鎖。旧 owner の取消、停止、診断、相関済み証拠は維持 |
| R58 と製品経路 | twoReviewedPurposesShareManualAndParentCapacity と changingProfileAndRecreatingGrantRetainsConsumption で YAML、管理 CLI、人間承認、親の起票、実 HTTP loopback、保護保存、親投影と会計を通す |
| Phase 8-A | A1〜A3、R56a〜d、R57a〜d、[R63〜R66 の五つの障害回帰](review-r63-r67-verification.md#必須障害試験)を維持。R67 の Host を一般配布に登録していない |
| 既存経路 | single、6 Backend、通常チャット、/resume、旧 /agent、既存 Goal・DAG・Scheduler・Dot・レビュー・隔離実装は回帰試験の範囲。R43・R55 の原資分割なし |

**総合 PASS**　R68〜R72、R34 の七条件、R58、8-A 非回帰、限定製品経路、永続化、全体回帰と品質は今回の範囲で PASS。Phase 8-B は最終独立レビューへ提出可能。承認と利用者指示による main 統合を経てから 8-C1 に着手できる。push・PR 作成・統合は未実施。

**判定の限界**　R68 は管理単機の保存境界、R69 は片側復元・不整合、R71 は正規 Host が現在版を同期する限定構成。R70 は保留維持と将来の手順、R72 は責務整理まで。実環境は **NOT READY**。production Host と本人性、旧経路・全 writer の実配備排除、旧配備移行、旧保留の正規解消、実資格、実アカウント、実課金、外部推論、Provider 側の停止、電断・強制終了、Native 実バイナリ、ARM64 / DGX Spark、共有 FS、別ホスト、DB と全独立先の同時復元は未検証。資格情報・本番 DB を使用していない。U1〜U4、R1〜R67、P8-U1=C の変更と新たな利用者判断はない。追加の実装は 8-B のみに限り、8-C1 以降には未着手。

## コミットとファイル

独立レビュー対象から検証対象までを古い順に示す。末尾の文書コミットはこの記録自身を含むため件名で示す。

```text
e3e022741 test(storage): exercise real historical JVMs across the migration lease and schema boundary
7287ebef3 fix(storage): fence stale delegation writers with schema 38 and the live migration lease
38db20434 fix(storage): bind grant history, live authority, reservations and claim evidence to versioned witnesses
e481079b8 fix(delegation): enforce a lease-bound current policy across multi-grant issuance and adoption (R71)
095e24a4f fix(storage): preserve verified closure, route and exposure evidence and distinguish unresolved holds (R69 R70)
b41490058 refactor(storage): prepare each projection query with a fixed SQL literal
b4ad84c32 fix(storage): register grant guards on unwrapped SQLite connections and isolate the outbox fixture
docs(delegation): record R68-R72 verification, Host constraints and Phase 9 migration gates
```

変更ファイル（追加行、削除行、パス）。検証対象と提出物の差は文書のみ。

```text
4	0	docs/agent-delegation-phase1/phase1-f/component-and-backend-migration.md
4	0	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
4	0	docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md
4	0	docs/agent-delegation-phase1/phase1-f/persistence-design.md
4	0	docs/agent-delegation-phase1/phase1-f/workflow-and-rollout.md
2	0	docs/agent-delegation-phase8/README.md
2	0	docs/agent-delegation-phase8/backend-capability-matrix.md
2	0	docs/agent-delegation-phase8/cli-and-tool-contract.md
2	0	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-b.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c1.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c2.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c3.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c4.md
1	0	docs/agent-delegation-phase8/implementation-progress/README.md
2	0	docs/agent-delegation-phase8/implementation-progress/phase-08-b.md
181	0	docs/agent-delegation-phase8/implementation-progress/review-r68-r72-verification.md
174	0	docs/agent-delegation-phase8/implementation-progress/review-r68-r72.md
1	1	docs/agent-delegation-phase8/implementation-roadmap.md
2	0	docs/agent-delegation-phase8/parent-host-contract.md
3	1	docs/agent-delegation-phase8/persistence-and-recovery.md
2	0	docs/agent-delegation-phase8/phase-boundaries.md
2	0	docs/agent-delegation-phase8/standing-grant-design-r34.md
2	0	docs/agent-delegation-phase8/test-strategy.md
84	0	scripts/GrantWriterProbe.java
78	0	scripts/grant-writers.py
9	0	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
110	21	src/main/java/dev/mikoto2000/rei/storage/GrantBook.java
75	0	src/main/java/dev/mikoto2000/rei/storage/GrantPolicy.java
148	0	src/main/java/dev/mikoto2000/rei/storage/GrantProof.java
1	0	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
112	0	src/main/java/dev/mikoto2000/rei/storage/GrantWriter.java
17	0	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
35	12	src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java
14	0	src/main/java/dev/mikoto2000/rei/storage/PlanSafetyControls.java
37	1	src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java
65	12	src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
33	1	src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java
7	1	src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
2	11	src/test/java/dev/mikoto2000/rei/storage/AutonomousNotificationMigrationTest.java
562	14	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
38	2	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
```

合計 42 ファイル、追加 1,835 行、削除 77 行。
