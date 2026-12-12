# Phase 8-A　検証と自己レビュー

[機能・操作・復旧手順](phase-08-a.md)と[受け入れ基準](../test-strategy.md)に対応する記録。実環境の利用権、課金、権限隔離を検証する試験は含まない。

## 8-0 統合の証跡

- 開始時の fetch は `git fetch origin --prune`。main は `13d55ff9f1a0aa7d2c8407cbe17c10f186f8b542`。設計先端 `b96b07d76ae71d268cc5c2b304ff3943d31cbe27` の 21 コミットと、その後のレビュー対応 20 コミットを確認。承認済みレビュー先端 `fa2f68c3fe68742d556000ad388b6727e514a8f6` と PR 最終 HEAD は一致した。
- 既存 PR なし。設計とレビューを含む [PR #695](https://github.com/mikoto2000/rei/pull/695) を作成し、差分、マージ可能性、保護ルール、CI を確認して通常の merge commit で統合した。変更は文書 36 件。マージ直後の origin/main は `9b03489773f2cb086d784c41b8b70c06789c2497`、両ツリーは `4e933d6ff247bd34a1c361e383960410d4a7c1eb`、差分ゼロ。9 依頼書と P8-U1=C、R56〜R62 の判断が維持された。
- [PR 検査 1](https://github.com/mikoto2000/rei/actions/runs/48999914278)・[2](https://github.com/mikoto2000/rei/actions/runs/48999914394)・[3](https://github.com/mikoto2000/rei/actions/runs/48999914374)、[main 検査 1](https://github.com/mikoto2000/rei/actions/runs/49001480532)・[2](https://github.com/mikoto2000/rei/actions/runs/49001480565)・[3](https://github.com/mikoto2000/rei/actions/runs/49001480499) はそれぞれ 8 件成功。Java Windows A/B・POSIX・集約、軽量 CLI、Native フロントと Rust、Java 静的検査。Linux GLib バックポートは対象パス外、依存関係の脆弱性検査は手動・定期のみで今回は未実行。
- 統合前の静的検査は文書 36、相対リンク 742、アンカー 82、Java 参照 164、メソッド 99、テスト名 54、依頼書 9、シナリオ 44、エラー 0。設計時点の[検証記録](../review-r56-r62-verification.md)は履歴として保存した。

## 8-A の作業境界

- 統合完了後の基準と最終検証開始前の origin/main は `9b03489773f2cb086d784c41b8b70c06789c2497`。主要作業後にも fetch し、追加差分なし。作業ブランチ `codex/agent-delegation-phase8-a`、Worktree `C:\Users\mikoto\.codex\worktrees\phase8-a\rei`。元の作業場所と local main での checkout、reset、merge は行っていない。
- 最終コード `b625b9c20fda48779679a13128e3bd1720348ea8`。途中の `be378b02f` での WSL2 242 件や Windows の中間実行は下記の最終集計に含めない。提出用の追記は文書のみ。HEAD と最終 fetch は提出報告を参照。
- 8-A はローカルのみ。push、PR、main 統合なし。8-B 以降の実装はない。通常の六 Backend、既存ルート、旧親を移行・有効化していない。

## 試験と観測結果の対応

使用した実装試験は [ParentActivationTest](../../../src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java)、[PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)、[DelegationShellIntegrationTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java)、[ToolLoopSupportTest](../../../src/test/java/dev/mikoto2000/rei/core/chat/ToolLoopSupportTest.java)、[SqliteDelegationLedgerTest](../../../src/test/java/dev/mikoto2000/rei/storage/SqliteDelegationLedgerTest.java)。テストごとの一時 SQLite を使った。境界の進行は同期通知、ラッチ、記録の照合で制御した。外部プロセス試験の 15 秒は子 JVM の異常時に試験を終える上限。

| 条件 | 確認した境界と判定根拠 |
|---|---|
| A1 | 親モデルの第 1 要求から永続 step を確認。HTTP・Local の各二件、実 Tool、親受領二件、次の親要求まで。親二回と子二回で共通枠四つ。同一要求再配送の子増分はゼロ。スコープ偽装と存在しない ID の照会を拒否 |
| A2 | worker が取得した開始権、購読、実送信、終端観測、採用、応答保存の前後で停止・失効。古い実行権で後続の発行や投影はできない。別の Run に保護継続を移しても旧入口に出さない |
| A3 | 既存の親予約と Local の予約中断 2 に新規消費なし。採用後の停止、版再照会、未 ACK からの再起動を照合。外部通知と受領の同時確定は対象外 |
| R56a | 未登録停止、子登録後の失効、HTTP の PREPARED・ACTIVE では新規送信と debit なし。POSSIBLE で失効時は未送信でも debit 一件・UNKNOWN と不明使用量を維持。実 HTTP 受信で停止した場合は一件送信、二件目ゼロ |
| R56b | pending・C intent・S commit・列挙・子配送直後の例外で再オープン。停止一版と配送を照合。別 JVM のロック、同 JVM の別 boot、所有記録消失・置換、S/C 片側・証跡不整合を検査 |
| R56c | TERMINAL で失効したら使用量を保持し採用ゼロ。COMPLETE と SAVED では確定済み検証参照を保持、親 ACK ゼロ。現在権限を再確認し閉鎖後の投影は拒否 |
| R56d | 購読直前停止で開始ゼロ、開始後の停止で使用量 17 を保持、採用拒否。明示 Local は外部 Attempt なし。ホスト Tool は一切開放しない |
| R57a | 未確定 step の置換を拒否。一括 slot 保存途中の重複で全件 rollback。子登録後・予約時の障害で callback、予約を再取得しない |
| R57b | 重複配送、最終一枠競合、保存済み版の再取得、承認継続の prefix と ACK を検査。S 保存前の失敗と保存後を分けて C 受領前に再起動。旧世代は照会に限定 |
| R57c | 同じ入力の別 ordinal で HTTP 二子・二 Attempt・二 debit・二送信。両方とも検証参照と版 1。既存手動実行分は差分から除外。Local は別の二子で Operation なし |
| R57d | digest・元参照・ID の変更、元所有者を失った継続、別スコープと親停止後を拒否。UUID の補完値はキーに使わない。再選択、別版での回答なし |

### 失敗を起点にした修正

- 最初に中断した親予約と完了済み Tool prefix を既存経路上で特性化し、順次、親用の永続記録、HTTP、Local を追加した。親の子 ID を使うことで既存の UNIQUE を緩めず二件の正規受付を実現した。
- 保護された継続が復元時に旧ループへ入れる可能性を閉じた。元の schema、能力、assistant、prefix の対応が必要。失効後の版取得でも再検査する。
- 35 → 36 の試験で一時 DB の migration marker を残したため同じ版の INSERT が失敗した。テスト内の旧版生成を修正。保護 Snapshot と UNKNOWN、既存 ID、バックアップと移行反復を検証した。既存 Grant、原資制限、配備所有権の検査には既存の SQLite 回帰群も用いた。
- 所有ファイルの欠落と置換、停止途中の診断五件の計七件が失敗することを先に確認。所有の同一性確認を追加し、初期化し直す経路を閉じ、C・独立 pending と S の停止確定を分けて再検証した。
- 設定変更と親権限の失効を単に送信直前に検査するだけでは、開始・採用との順序が薄い。管理入口に同じ外側排他を接続し、更新前に進行中の親を閉じる。コールバックから停止完了を待たない。HTTP の六段階では独立した SQLite 読取りを使い、特定の commit を観測した時点で親の現在性検査を失敗させた。

## 再現手順

JDK 25 と同一の検証済み無認証実行体を使用。以下のパス変数には各環境の正規の絶対パスを与える。実際に使用した Windows x64 Codex は SHA-256 `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`、Copilot は SDK 2.0.12 の win32-x64 ツリー。起動試験用で認証済みの実推論はしない。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
$copilot=$verifiedCopilotDirectory
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$copilot" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
```

親の試験を単独で再実行する場合は次を使用する。

```powershell
.\mvnw.cmd -Pfull '-Dtest=ParentActivationTest,DelegationShellIntegrationTest,ToolLoopSupportTest,SqliteDelegationLedgerTest,PlanShellExecutionTest#parentModelCommitsOrderedCommandsBeforePlanTransport+parentStopAfterHandoffKeepsDebitAndDoesNotDispatchSibling+durableParentUsesOriginalOrdinalsAndSingleGrant+expiredParentRetainsExactlyTheCommittedPrefix' test
```

WSL2 Ubuntu-24.04 x64 では検証用一時スクリプトで Maven の test classpath、classes、test-classes、Runtime と Fixture を Linux の一時領域にコピー。ホームを分離し JUnit Platform Launcher 6.1.3 と Java 25 で Jupiter を実行。Linux SDK JAR の SHA-256 は `8b18fbe9b69a2e635923c212121be0a5446257ea362fdc4211d29542034f5c76`。前回の 197 件に ParentActivationTest、ToolLoopSupportTest、DelegationShellIntegrationTest、上記 PlanShellExecutionTest の四メソッドを追加。全 Windows 試験の代替にはしていない。

```powershell
.\mvnw.cmd dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/phase7-classpath.txt'
python target/phase7-zip.py
wsl.exe -d Ubuntu-24.04 -- python3 target/phase7-linux.py
python target/phase7-native.py
```

最後の四行は検証済み Worktree の target にあるローカル補助ファイル用で、リポジトリには含めていない。Native 照合はコンパイル済みクラスの picocli annotation と production/test の reflect-config.json の照合。実 Native バイナリのビルド・実行、Windows と Linux 以外の環境、電断や共有 FS の障害は未検証。


## 最終結果と自己レビュー判定

**8-0 統合 PASS、8-A は限定構成で PASS、実環境 NOT READY。** 新しい入口の実証範囲は、単一所有者、専用ローカル領域、明示された永続親、個別実行可能な委譲 batch、単一 Grant の HTTP または一購読の Tool なし Local。独立レビューに提出可能。8-B にはこの成果の独立レビュー、統合と次の依頼が必要。今回の利用者判断追加はない。

| 最終コードでの検査 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows x64 Backend | 10,176 | 10,166 | 0 | 0 | 10 |
| うち製品 Shell | 125 | 125 | 0 | 0 | 0 |
| うち親 Activation | 22 | 22 | 0 | 0 | 0 |
| うち Local 含む Shell 統合 | 3 | 3 | 0 | 0 | 0 |
| うち ToolLoopSupport | 22 | 22 | 0 | 0 | 0 |
| うち移行 coordinator | 27 | 27 | 0 | 0 | 0 |
| うち SQLite 委譲台帳 | 13 | 13 | 0 | 0 | 0 |
| うちアーキテクチャ検査 | 7 | 7 | 0 | 0 | 0 |
| WSL2 Linux x64 関連試験 | 253 | 253 | 0 | 0 | 0 |
| 軽量 CLI 218 + launcher 6 | 224 | 224 | 0 | 0 | 0 |

Windows の Skip は WSL App Server 1、DocumentRenderer 1、FileWrite 2、ReadingEfficiency 2、StructuredHttp 1、AnswerGenerationIo 1、StorageReadReuse 1、OfficialHolidayCsv 1。別実行の WSL2 の件数で Windows の Skip を成功へ置換していない。

- Maven full,quality の package・verify は BUILD SUCCESS、29 分 9 秒。JAR 生成済み。Spotless は Java 3,551 ファイルを対象にキャッシュ利用、要修正 0。Checkstyle 0、SpotBugs 0、解析エラー 0。CI の `.github/ci/static-analysis-gate.ps1` でも両レポートを照合。ArchUnit を含むアーキテクチャ検査は上表のとおり。
- Native 用設定の静的照合は本体 292 登録中、対象コマンド 38 クラス・71 フィールド、関連型 15 件。test 16 登録中、対象 7 クラス・21 フィールド。実 Native や Copilot の Native 対応を認定しない。
- WSL2 の実行時クラス一式の SHA-256 は `4c4f4bfedb8e11c5bf06dd0f2f66847fe635f9053e869e5f38d928def0d49eb6`。Linux Runtime ツリーは `93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd`。Boot のロックと親契約を含む。ログはこの Worktree 内の target/final8.log、terminalFinal8.log、linuxFinal8.log。実行ごとに更新される。
- 文書の相対リンク・見出し・ソース参照を再検査。9 依頼書、44 シナリオ、R34・R37、P8-U1=C の参照を維持。提出時に git diff --check を再確認する。

### 台帳の直接照合と補助的な障害注入

Windows 全体の件数とは別に、最終クラスで親 HTTP 九件を再実行。JUnit の一時 DB を保持し、読取専用で親 admission に紐づく行だけを集計した。手動実行分の Operation は含めない。表の「採用」は親側の adopted。子 Attempt の COMPLETE と親の採用は区別する。未観測小計は NULL のまま。

| 中断点 | 子 | 予約済み | debit | Operation | 観測 tokens | POSSIBLE | 採用 | 版 1 | ACK |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 正常・同じ入力の二位置、再配送あり | 2 | 2 | 2 | 2 | 68 | 0 | 2 | 2 | 2 |
| 正常・親モデルからの二位置 | 2 | 2 | 2 | 2 | 68 | 0 | 2 | 2 | 2 |
| PREPARED | 1 | 未確定 | 0 | 0 | NULL | 対象なし | 0 | 0 | 0 |
| ACTIVE | 1 | 1 | 0 | 0 | NULL | 対象なし | 0 | 0 | 0 |
| POSSIBLE または実送信後の停止、各一件 | 1 | 1 | 1 | 1 | NULL | 1 | 0 | 0 | 0 |
| TERMINAL | 1 | 1 | 1 | 1 | 34 | 0 | 0 | 0 | 0 |
| COMPLETE | 1 | 1 | 1 | 1 | 34 | 0 | 0 | 0 | 0 |
| SAVED | 1 | 1 | 1 | 1 | 34 | 0 | 1 | 1 | 0 |

三つの補助試験は target 内のローカル実行で、Maven 全体と二重計上していない。上記九件が 9/9。R57c の表と同じ合計を試すため、二つの正常試験で三回目以降の応答の total_tokens だけを既存 Fixture の 34 から 10 に変更した一時コピーも 2/2 成功。双方とも合計 20、予約・debit・Operation・採用・受領は各 2、未確認曝露は 0。製品コードとコミット対象の標準 Fixture は変更していない。

さらに同じ製品クラスと ParentActivationTest の一時 DB を使った以下の五件が 5/5 成功。補助プログラムは target/Matrix8.java、一時 DB は検証用である。

1. pending 保存先がファイルを作れない状態のとき、停止成功を返さず、停止 receipt は 0、次の callback に進まない。
2. 二つの子を登録し、配送表への二行目 INSERT に SQLite trigger で ABORT。列挙 transaction は 0 件に戻り停止版は 1。障害を除いた再起動で同じ版の二件が FENCED。
3. 一件目の配送直後に例外。FENCED と PENDING が一件ずつ、再起動で停止版 1 のまま二件とも FENCED。
4. 子登録後・ハンドル登録前に停止。遅延したハンドルは一回取消、購読・採用は 0。
5. C の response 更新を trigger で拒否し、S 版 1 と C 未補記を確認。障害を除いた同一 batch の再配送で元値を返し、開始回数 1 のまま C が SAVED。再生成した ID と異なる prefix は拒否。

### 個別判定と制限

| 項目 | 判定 | 境界 |
|---|---|---|
| Characterization・上位受付 | PASS | 元の予約途中状態、承認継続と owner、元 ordinal を固定 |
| R56・停止競合 | PASS | 上記単一ホストで停止版・発行・採用・子の配達を検証。旧世代の起動は拒否 |
| R57・結果投影 | PASS | 同一所有者と保護版を証明できる再配送のみ。証明できない継続は新規発行なし |
| Plan HTTP・親予算 | PASS | 既存の単一 Grant、実際の親予約・承認・台帳・witness と loopback HTTP |
| Rei Local | PASS | 明示 v1、追加 Tool なし、制御可能な非待機モデル購読 |
| 永続化・CLI | PASS | 35 → 36、再オープン、所有者照会、部分失敗、片側復元の拒否 |
| A1〜A3・R56a〜d・R57a〜d | PASS | 上記実経路・制御した故障、競合と補助照合の組合せ |
| 既存機能・全六 Backend・品質 | PASS | Windows 全体、WSL2 関連試験、軽量 CLI、静的検査。既存の Skip は別記 |

独立レビューでは、Host 選択と現在性検査を注入する責務、管理設定変更による対象親全体の閉鎖、S の停止 CAS と承認 fence の順、部分保存の照合を重点確認する。通常チャットで Host 未設定の経路は親用 mutex を取得しない。実運用負荷での定量的な応答性比較は未実施。

親モデルの試験は制御した ChatModel から製品の StagnationChatModel と ToolLoopSupport、実際の Repository へ接続する。通常配布で Host が自動的に選択される試験ではない。権限を失った Run から Checkpoint を新 Run として開き直し、結果を自動再投影する能力は提供しない。閉鎖後は照合のみ。S の応答保存前に失われた結果を推測しない。管理者によるストレージ複製、実際の電断・強制終了、異なるホストでの排他、実アカウントでの推論・課金・外部停止、未検証 Provider の非待機購読は今回の証跡では保証しない。実配備判定を変更せず、旧経路撤去も保留する。

## 実装コミットとファイル一覧

基準から検証対象コードまで。a098fed9a と e64bae749 は診断と所有者側の両方が必要な連続した変更。中間コミットを単独で配備しない。

```text
56017789f test: pin interrupted parent debit and completed tool prefix before activation changes
2d2e1925a feat(storage): migrate to schema 36 for parent ownership, child receipts and stop delivery
85522f35f feat: fence parent activations across checkpoint slots, storage receipts and exclusive boot
930bf1c51 feat: persist ordered parent calls before callback and acknowledge inside checkpoint commit
aaa9dd3ef feat: bind separate child runs to one parent grant through Plan HTTP handoff and adoption
dfb19ca1b feat: run explicitly admitted tool-free v1 Local children with one guarded subscription
2a27c4510 feat(cli): show owned parent receipts, delivery, usage and unconfirmed exposure
41a4839fa fix: fence local reservations, recheck projections and reject restored or pre-stopped roots
baa1cf2d1 fix: keep protected approval continuations on their original parent path
be378b02f test: cover parent model loops, handoff stop, migration and competing last slot
a098fed9a fix: detect displaced boot locks and distinguish pending stops from committed fences
e64bae749 fix: pin the locked owner and fence live parents before authority changes
b625b9c20 test: expire parents at six committed stages and reconcile the original HTTP dispatch
```

```text
A	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointService.java
M	src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java
M	src/main/java/dev/mikoto2000/rei/core/chat/RunContinuation.java
M	src/main/java/dev/mikoto2000/rei/core/chat/ToolLoopSupport.java
M	src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationStore.java
M	src/main/java/dev/mikoto2000/rei/core/stagnation/RunExecutionContext.java
M	src/main/java/dev/mikoto2000/rei/core/stagnation/StagnationChatModel.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
M	src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java
A	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
A	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
A	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
A	src/main/java/dev/mikoto2000/rei/storage/ParentSchema.java
M	src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java
M	src/main/java/dev/mikoto2000/rei/storage/ProtectedDelegationSnapshots.java
M	src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
M	src/main/java/dev/mikoto2000/rei/subagent/DelegationCommands.java
M	src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentCommand.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/AuthorizedRequest.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationService.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/FixedPlanShell.java
A	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
A	src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
M	src/main/resources/META-INF/native-image/dev.mikoto2000/rei-picocli/reflect-config.json
M	src/test/java/dev/mikoto2000/rei/core/chat/ToolLoopSupportTest.java
A	src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java
M	src/test/java/dev/mikoto2000/rei/storage/SqliteDelegationLedgerTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
A	src/test/java/dev/mikoto2000/rei/subagent/delegation/ParentFixture.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
```

文書差分は `docs/agent-delegation-phase8/` の README.md、implementation-roadmap.md、implementation-briefs/phase-08-a.md、implementation-progress/ の README.md、phase-08-a.md、phase-08-a-verification.md の六件。提出 HEAD を含む一覧は作業ツリーで次のコマンドから取得できる。

```powershell
git log --reverse --oneline 9b03489773f2cb086d784c41b8b70c06789c2497..HEAD
git diff --name-status 9b03489773f2cb086d784c41b8b70c06789c2497 HEAD
git diff --name-only b625b9c20fda48779679a13128e3bd1720348ea8 HEAD
git diff --check 9b03489773f2cb086d784c41b8b70c06789c2497 HEAD
```
