# Phase 8-C1 統合と 8-C2 の検証

## 作業Ⅰ

[PR #698](https://github.com/mikoto2000/rei/pull/698) で C1 と R73〜R77 を通常マージ。判定 **PASS**。既存 PR の重複なし。開始時とマージ後に `git fetch origin --prune` を実施した。

| 項目 | SHA |
|---|---|
| 開始時の origin/main、PR base | `eacb960740ec179b7239568fe8937bcc9158561e` |
| C1 | `fcb8dcb542e390230aa9c699f01cbe3ac531dc04` |
| R73〜R77 の検証コード | `dc2022b373e476963a879ebdd58935d1be9b0b79` |
| 承認済み先端、PR 最終 head、第2親 | `862e7d7523efb1868d0017571b145a75836c9f98` |
| マージコミット、直後の origin/main、8-C2 基準 | `d93d4b705933cbbde5c00dff8d2fb8d82eee920c` |
| 承認済み先端とマージ後の共通ツリー | `bbe979728c6425fbd48319100e23a4bb4776c899` |

開始時の main は第1親で、C1 は承認済み先端の祖先。main から22コミット（C1 が12、レビュー対応が10）、逆方向0。合計45ファイル、追加3,731行、削除47行。レビュー対応部分は31ファイル、追加1,676行、削除126行。検証済みコード以降はレビュー検証記録1ファイルだけ。PR の先端再確認後に同じ SHA を指定してマージ。マージ後の承認済み先端との差分は0。schema 38、旧 writer 制限、Goal の開始と予約、固定受領、ACK、復元、[R77](review-r73-r77.md#r77) の引き継ぎを保全した。ローカル main の切替や更新は行っていない。

| イベント | Java 回帰4件 | Client 回帰3件 | 静的解析1件 |
|---|---|---|---|
| PR | [成功](https://github.com/mikoto2000/rei/actions/runs/49100357988) | [成功](https://github.com/mikoto2000/rei/actions/runs/49100357990) | [成功](https://github.com/mikoto2000/rei/actions/runs/49100357964) |
| main push | [成功](https://github.com/mikoto2000/rei/actions/runs/49101734129) | [成功](https://github.com/mikoto2000/rei/actions/runs/49101734073) | [成功](https://github.com/mikoto2000/rei/actions/runs/49101734074) |

いずれも Windows A・B、POSIX と launcher、test、軽量 CLI、Native Client frontend・Rust、analysis の8件。マージ時点の main は保護なし、必須 check の追加指定と適用 rules はなし。通常マージが可能だった。linux-glib は対象の vendored glib、Cargo.toml、workflow の変更がなく path 条件外。dependency-scan は定期・手動のみ。両方のイベントの完了を確認して作業を分離した。

## 作業Ⅱ

- 専用ブランチ `codex/agent-delegation-phase8-c2`、Worktree `C:\Users\mikoto\.codex\worktrees\phase8-c2\rei`。
- 最終検証対象 `998a0740714858ec0f37af5450a5155ce4a0739b`。実装・試験・スクリプトの差分は22ファイル、追加2,018行、削除81行。提出時の文書コミットは末尾の一覧と Git で確認できる。
- [実装・利用・復旧](phase-08-c2.md)に選択範囲、保存順、追加の照合と制限を記録した。実際の組込みを検証するため、SQLite M / C / S、独立領域、排他 ParentBoot、Run、YAML 管理、既存の承認と Plan 送信を使い、モデルと HTTP 相手を制御した。実アカウントや実課金は使用していない。

## 受け入れと障害注入

| 対象 | 操作と確認点 |
|---|---|
| 既存 DAG | SubAgentDagSpecTest、SubAgentDagServiceTest、ParallelSubAgentDelegatorTest。入力、cycle、依存、取消、待機、実行上限、graph と全 child 一括保存、途中失敗、別 graph 差替え、正確な人間指示と従来の resume |
| A1・R57・R77 | ParentActivationTest で同一 Task の二 slot、単一枝停止、別枝の同版再配送、再登録拒否、C の部分欠落・入力変更・巻き戻し、S の入力変更、独立 child 証跡の欠落を注入。修正前は5条件中4条件で拒否が不足。全受付の照合を追加し異常時の購読0を確認 |
| C2 Local | DelegationShellIntegrationTest の graph 系。A・B の購読を Latch で確認し、A を Future で保持して B の M 確定を待つ。C に4受付、最初の2購読、その後 C・D。結果は A・B・C・D 順、元 root 1、S の異なる版1受領4、Local 予約・購読4、外部 Operation 0。親と M は各4枠消費、M の小計320。Local 後続の入力でも各先行 digest を検査 |
| C2 部分続行 | A が UNKNOWN で C は BLOCKED。許可時には D で計3購読、FAIL_FAST と親枠2の条件では各2購読。最終1枠で購読・M 消費・S calls 各1。並列度1でも全4件完了。部分結果を採用していた失敗を先に固定し、DAG では SUCCESS だけ採用。node 停止と受領済み B の枝停止はそれぞれ未完了側を閉じる |
| B2・R34・R71 | PlanShellExecutionTest の DAG 9条件。既存の2送信を基準に、最後の共有枠・lifetime・activation は DAG の実 HTTP、debit、Operation、受領の増分各1。親専用 subject と実行上限の縮小は各0。切断は1発行・0採用・POSSIBLE 1。親停止は1発行・0採用。混在正常時は計2採用、HTTP 不明なら Local の1採用だけ。各再提示の追加送信0。実装中に Operation 1に対して graph 2枠消費を再現し、最初の claim より前の S 予約競合を修正した |
| CX・R56 | B 受領後の全体停止・親停止・権限喪失、別 boot への交代、M の欠落・結果 hash 変更、C 受付削除、S 応答版巻き戻し。購読は2件から増えず root 停止版1。選択後・開始前の停止では購読0、root 0。共通の claim、handoff、遅延 handle、使用量、再起動中の停止は既存親・Plan・Goal 回帰と合わせて照合 |
| CX・R76 の内容照合 | SQLite trigger で S 採用後の M 受領だけを一度失わせた。UNKNOWN を確認してから trigger を解除し、元版で投影、消費4・受領4。異なる二つの Run UUID から Barrier で同時 resume。元と同じ結果で両方の新規予算8を維持。別 Session は照会拒否。R76 の Goal ACK 自体は C1 回帰の対象 |
| R63〜R75 | 親の排他・再入・ローカル会計、複数 Grant の選択・取消・再登録・上限・原資・証跡、旧 JVM、Goal の開始と予約途中障害は既存試験を継続。Goal 配下の並列製品経路は今回の対象外で、Goal 回帰をその証明に使わない |

待機制御は Future、Latch、Barrier と DB 確定条件を使用。購読確認の上限15秒、投影待ち10秒、完了待ち30秒、同時再開の Barrier は5秒。上限は試験の異常検出用。発行可能な時間を延長しない。既存テストの時間依存を増やさず、独立したテスト用 Connection で行と実送信を照合した。

## 再現手順

検証対象の専用 checkout と JDK 25 を使用する。[8-B の検証環境と準備](phase-08-b-verification.md#再現手順)に従い、固定 Codex の exe、Copilot の runtime と tree、Linux 用 SDK runtime と JUnit launcher を用意する。機密を含まない専用試験環境を使用すること。`$verifiedCodexExe` は SHA-256 `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a` を照合し、`$verifiedCopilotDirectory` は SDK 2.0.12 の Windows x64 runtime 配置、`$linuxRuntimeJar` と `$linuxLauncherJar` は WSL2 から見える Linux x64 用 2.0.12 と JUnit Platform Launcher 6.1.3 のパスを与える。単独の受け入れ試験は全体の合計に加算しない。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -Pfull '-Dtest=SubAgentDag*Test,ParallelSubAgentDelegatorTest,ParentActivationTest,DelegationShellIntegrationTest,PlanShellExecutionTest#dag*,GrantBookTest' test
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
& "$env:JAVA_HOME\bin\java.exe" '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux $linuxRuntimeJar $linuxLauncherJar
git diff --check d93d4b705933cbbde5c00dff8d2fb8d82eee920c HEAD
```

[Linux 選択](../../../scripts/DelegationLinux.java)では既存の Goal と Plan の選択に加え、DAG・並列処理3クラスと Plan の DAG 9条件を選択。Local は既存のクラス選択に含む。Windows でコンパイルした両 scope のクラスと依存 jar を [WSL スクリプト](../../../scripts/delegation-wsl.py)で Linux 側の /tmp に配置する。任意の資格情報を与えない。Native は [DelegationNative](../../../scripts/DelegationNative.java) の設定照合に限定する。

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

2026-12-13 JST。上記の実装コミットで実行した。Windows は前回の 10,351 件に36件を追加した。Windows の各内訳は全体の内数。別環境の件数や開発時の実行を合算しない。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend 全体 | 10,387 | 10,377 | 0 | 0 | 10 |
| SubAgentDagServiceTest、SubAgentDagSpecTest、ParallelSubAgentDelegatorTest | 23 | 23 | 0 | 0 | 0 |
| Goal パッケージ | 224 | 224 | 0 | 0 | 0 |
| うち GoalDelegationTest | 66 | 66 | 0 | 0 | 0 |
| PlanShellExecutionTest | 150 | 150 | 0 | 0 | 0 |
| うち DAG | 9 | 9 | 0 | 0 | 0 |
| GrantBookTest | 49 | 49 | 0 | 0 | 0 |
| ParentActivationTest | 48 | 48 | 0 | 0 | 0 |
| DelegationShellIntegrationTest | 25 | 25 | 0 | 0 | 0 |
| うち DAG | 19 | 19 | 0 | 0 | 0 |
| LocalStreamUsageTest | 18 | 18 | 0 | 0 | 0 |
| ToolLoopSupportTest | 22 | 22 | 0 | 0 | 0 |
| StorageMigrationCoordinatorTest | 27 | 27 | 0 | 0 | 0 |
| SqliteDelegationLedgerTest | 14 | 14 | 0 | 0 | 0 |
| アーキテクチャ検査 | 7 | 7 | 0 | 0 | 0 |
| WSL2 Linux x64 | 546 | 546 | 0 | 0 | 0 |
| 軽量 CLI と launcher | 224 | 224 | 0 | 0 | 0 |

- Windows x64、JDK 25、Maven package / verify 成功。1,534クラスの集計と最終ログが一致。Skip は REI_TEST_WSL_CODEX 未指定1、実 PlantUML JAR 未指定1、任意の性能試験7（書込2、検索2、HTTP、回答生成、読取各1）、祝日 CSV 未指定1。前回と同じ10件であり、これらの実環境条件の追加保証はない。
- 軽量 CLI は218件と6件。WSL2 Ubuntu 24.04 は64コンテナ、abort 0、JUnit 366.097秒。クラス ZIP の SHA-256 は `4baeb273c729bec4ed017aaab4f57f5a019484330a1e092bae42c8bc53ae03f0`。両 OS において実資格情報や外部推論を必要としない試験範囲で検証した。
- 旧 JVM writer は初回に現行 compile と重なり StorageInUseException クラスが未生成で中断した。現行 test-compile 完了後、専用一時 DB で3組を再実行して成功。36→37 で既知の raw 書込み許容を再現、36→38 と 37→38 はともに拒否し、POSSIBLE 1件と未報告量を維持した。
- ArchUnit を含む検査に合格。Spotless は3,567ファイルで要修正0。Checkstyle 違反0、SpotBugs 指摘0、解析エラー0。CI の静的解析ゲートも両方0。開発時の依存違反は既存 ReadingRun と ModelCallReservation の境界に戻し、テストの wildcard import と依存受領の null 判定を修正した。閾値・除外を変更していない。
- Native は main 292、test 16、commands 38、fields 79、records 15 の静的照合。実バイナリの生成・起動は未実施。Copilot の Native 対応範囲に変更なし。
- 文書は Phase 8 と関連文書55件の相対リンク・見出し、Java 参照、試験名、44シナリオと追加25、R34 の7条件、R37 の4条件、依頼書9件と索引を照合。変更全体に `git diff --check` を実施した。

### 並列性と性能

Windows で4 node・並列2・2 wave の逆順完了試験は3.099秒。B の受領を A の解放前に確認したため、一方の LLM 応答待ちで他方の writer が塞がっていない。Plan の DAG は先行2送信、2 node・並列2、各シナリオ3.063〜4.525秒。最終一枠では一方だけ発行した。いずれも試験環境の準備を含む。PlanShellExecutionTest 全体は296.1秒、GrantBookTest は24.08秒、Windows verify は32分7秒。実配備の応答時間やロック待ち時間の推計には使用できない。

guard ごとに全受付の比較が増える。graph は最大16 node、M の現状態は一括読取り。Grant の照合と応答再投影の安全検査を残し、常時の進捗確認で再発行や履歴の再 seal をしない。長期の Grant 履歴、R76 の ACK 保存容量、より大きい履歴での writer 待機時間は個別に測定する必要がある。

## 自己レビューと判定

再配送する管理者、異なる worker、停止を要求する親、部分復元から復旧する運用者の順に、権限と観測の境界を確認した。

| 判定対象 | 判定 | 適用範囲 |
|---|---|---|
| Characterization・既存 DAG | PASS | 既存 v1、従来の予算・明示再開・業務順序 |
| graph 起票・SavedPlan | PASS | 単独の選択済み元親と計画版、M で全件一括 |
| R57・wave | PASS | C の全受付、元 ordinal と入力の固定、発行前の子単位の現在性と予約 |
| 並列予約 | PASS | 異なる worker、親・graph・原資の最終枠。未確定は留保 |
| Goal 配下 | 対象外 | R74 の逐次実行を維持。R77 の Goal 物理枠と Goal 受領の並列化は未提供 |
| Rei Local・Plan HTTP | PASS | 限定 Host、一購読、明示用途、実 loopback、混在 |
| Grant・共有原資 | PASS | 管理対象、個別と同一発火、履歴・共有拘束・現行上限 |
| 依存解放・部分継続・UNKNOWN | PASS | 正規版、A→C と B→D、独立枝を許す場合と閉じる場合 |
| R56 | PASS | 未完了 node・枝、graph・親停止、停止後の新規採用と開始を拒否 |
| 結果受領・graph 集約 | PASS | 同じ受領を増やさない。元の計画順と内容を照合 |
| resume・復旧 | PASS | v2 の別 owner は照合のみ。M の投影再試行は同じ live owner の既知の投影待ちに限定 |
| CLI・Tool | PASS | 既存の所有者限定照会、v2 progress と既存の親・Grant 診断。汎用 CLI からの v2 起動は提供しない |
| 8-A・B・C1・既存機能 | PASS | 既存6 Backend、通常チャット、旧経路、Goal、予算、権限と保存の全体回帰 |
| 品質・Phase 8-C2 | PASS | 単独 DAG の限定製品経路を独立レビューへ提出可能。新たな利用者判断なし |
| 実環境 | NOT READY | 実際の利用権・原資・隔離・外部停止・旧 writer の運用統制、実配備 Host を確認していない |
| 8-C3 | 未着手 | 独立レビュー承認と main 統合後、別の依頼で着手可能 |

全 DB と独立領域を同時に巻き戻した状態や、制御外の writer が稼働する配備は保証外。新規の自動再送、未確定消費の再付与、旧経路への自動切替、権限検査の省略を導入していない。U1〜U4、P8-U1=C、R56〜R77 の適用時期は維持する。作業Ⅱの push、PR、merge、後続実装は行っていない。

## コミットとファイル

起点から古い順。最後の文書コミットはこの記録自身を含むため件名を示す。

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
Record PR 698, standalone DAG operations, verification and recovery limits
```

変更一覧（追加行、削除行、パス）。実装と試験は 22 ファイル、+2,018 / -81。検証後の変更は文書のみ。

```text
3	1	docs/agent-delegation-phase8/README.md
2	0	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c2.md
4	3	docs/agent-delegation-phase8/implementation-progress/README.md
204	0	docs/agent-delegation-phase8/implementation-progress/phase-08-c2-verification.md
67	0	docs/agent-delegation-phase8/implementation-progress/phase-08-c2.md
3	1	docs/agent-delegation-phase8/implementation-roadmap.md
2	0	docs/agent-delegation-phase8/test-strategy.md
2	0	docs/durable-subagent-dag.md
4	0	scripts/DelegationLinux.java
34	0	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
1	1	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
3	3	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
1	1	src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java
18	0	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
172	10	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
58	7	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
3	3	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
665	0	src/main/java/dev/mikoto2000/rei/subagent/DagDelegation.java
71	1	src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java
24	1	src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java
161	40	src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java
6	4	src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java
4	1	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
36	0	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
4	0	src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
101	0	src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java
44	0	src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java
160	0	src/test/java/dev/mikoto2000/rei/subagent/delegation/DagFixture.java
318	1	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
130	8	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
```

合計 31 ファイル、追加 2,307 行、削除 86 行。
