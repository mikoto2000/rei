# Phase 8-C1　統合、検証と自己レビュー

[限定範囲・運用と復旧](phase-08-c1.md)・[受け入れ基準](../test-strategy.md)・[前回の履歴](review-r68-r72-verification.md)

## 作業Ⅰ　8-B と R68〜R72

**PASS**。[PR #697](https://github.com/mikoto2000/rei/pull/697) を main に merge commit 方式で統合した。開始時に `git fetch origin --prune`。ブランチの追跡先・先端、merge-base、両方向の差分、実ファイルと migration を確認した。

| 基準 | SHA または差分 |
|---|---|
| 開始時 origin/main、PR base | `643595ad3115364d34c097e72715314e92a3f82a` |
| 8-B | `2db64b0e7fa3ed3d535f45f5717dfc941af4a26e`。開始時 main から 15 コミット |
| R68〜R72 検証コード | `b4ad84c32ea5e5b810c5eb500267087981c0e327`。承認先端までの差は Markdown 24 件、+408 / -2 |
| 承認先端、PR 最終 head | `607c65920d435e3e33da9867fc8d94f7c465dacd`。8-B から 8 コミット、42 ファイル、+1,835 / -77。base との差は behind 0、ahead 23、51 ファイル、+4,551 / -133 |
| merge、統合後 origin/main、C1 起点 | `eacb960740ec179b7239568fe8937bcc9158561e`。親は開始時 main、承認先端の順。承認先端と同じ tree `b851ead2a5d0ea8e2ce70c94de8861864bed0f46`、差分 0 |

GitHub の branch protection と ruleset に追加必須チェックなし。対象の全 8 check（analysis、Lightweight CLI、Windows regression A / B、Native Client frontend / Rust、POSIX regression and launcher smoke test、test）を両方で確認した。

| 対象 | Java 静的解析 | Java 回帰 | Client 回帰 | 結果 |
|---|---|---|---|---|
| PR | [run](https://github.com/mikoto2000/rei/actions/runs/49063874791) | [run](https://github.com/mikoto2000/rei/actions/runs/49063874771) | [run](https://github.com/mikoto2000/rei/actions/runs/49063874764) | 8/8 成功 |
| main | [run](https://github.com/mikoto2000/rei/actions/runs/49065663977) | [run](https://github.com/mikoto2000/rei/actions/runs/49065664040) | [run](https://github.com/mikoto2000/rei/actions/runs/49065663983) | 8/8 成功 |

linux-glib は対象パス外、dependency-scan は手動・定期。未起動分は集計外。統合後の fetch と tree 一致で ParentSchema36、GrantSchema37、GrantWriter38、R63〜R72 の実装・試験・文書を保全した。統合後の CI を確認してから作業Ⅱに着手。

## 作業Ⅱ　Goal 統合

- ブランチ `codex/agent-delegation-phase8-c1`、Worktree `C:\Users\mikoto\.codex\worktrees\phase8-c1\rei`。ローカル main `9d281389953a1549bf0d89dafdfb778ecfa0701b` と既存 Worktree は変更していない。
- 実装完了時、最終検証前、提出時に fetch。最終確認した origin/main は `eacb960740ec179b7239568fe8937bcc9158561e`。追加差分なし。
- 検証対象 `f0561a7c2590e3755679e7652d326861c9c4560c`。提出先端と検証対象の差は文書のみ。C1 はローカルコミットまで。push、PR、merge、8-C2 以降の実装は行っていない。

## 受け入れと障害注入

主な追加先は [予約の特性化](../../../src/test/java/dev/mikoto2000/rei/goal/GoalDelegationReservationsTest.java)、[GoalDelegationTest](../../../src/test/java/dev/mikoto2000/rei/goal/GoalDelegationTest.java)、[共通の製品 Fixture](../../../src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java)、[Local](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java)、[Plan HTTP](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)。競合は別接続と Barrier、永続状態を確認する現在性 callback、SQLite trigger、制御した送受信で作った。待ち時間の偶然に依存しない。

| 検査 | 反例、観測と判定根拠 |
|---|---|
| 既存の特性化 | 先に通常 Goal の claim、pause / cancel 後の使用量と元の枠を固定。既存の GoalLoop、Stage、Gateway、Budget、Wait、Resume、Recovery を維持。新規の管理対象は一開始だけ |
| Host・owner | 同じ開始の二重選択、他の親 Run・Project・Session、別 principal、期限切れ、17 入力、未対応 backend、Goal ID の追加を拒否。失効後は callback と予約 0。通常 Goal の選択は空。別接続に保存済み起票だけを渡しても再開不可 |
| R57、CX | 同じ受付の replay は保存版を返し購読 1、親と Goal は各表示 1 で同じ物理減算 1。同じ Task の正規の二段は子 2・受領 2、三段目は拒否。stage・claim 変更時の発行 0。slot INSERT の失敗で slot と予約 0。S 登録直後と停止途中の失敗も既存 ParentActivationTest で検証 |
| A2、B2、C1 | 別接続から通常呼出と子を残り 1 で競合させ、成功は一方のみ、計 5/5。予約 COMMITTED 更新を失敗させると C は PREPARED 1、S は reserved=2、使用枠 1、購読 0。再試行拒否。既存親の最終枠競合、16 上限、Strict token、releaseClosed の証明、分割・修復も回帰 |
| 製品経路 | 正式な GoalLoopService と GoalChatGateway、ConversationInputRouter、ChatExecutionService、ToolLoop、SubAgentTools、実 checkpoint、SQLite、親と子の実予算、保護保存を使用。親モデルとプロジェクト選択等は制御。親は第一回で Tool を要求し、第二回では受領済みの結果を確認して達成ファイルを作成。既存 verifier が完了判定。両経路で親 2 と子 1 で used=3、COMMITTED 1、受領 1。CLI 再 run で新ジョブ 0 |
| Local | 実際の v1 Local に制御した一購読の stream を接続。R65 を継続。別試験で部分 3 → 9 と確定 9 を重複させても 9。採用後に cancel した子の遅着 15 を保存し受領 0 |
| Plan HTTP | 人間承認済み複数 Grant と同じ原資の手動 2 送信を先行。正常時は Goal の増分が loopback 1、Operation 1、独立 op 証跡、debit 1、観測 34 token、採用 1、版 1、受領 1。parent-only と共有上限縮小では Goal 追加送信 0。実効上限 3 では一つ目の Goal 後に二つ目を試し、後者は BLOCKED。競合の順序を固定し、別途既存の原資最終枠競合を回帰 |
| R56 と失効 | PREPARED / ACTIVE で失効なら追加 claim 0。初回の POSSIBLE 試験では claim 後の失効でも送信が 1。修正後は claim と debit が 1 ずつで送信 0。TERMINAL / COMPLETE は送信 1・受領 0、SAVED は採用 1・版 1・受領 0。送信時に実際の取消を入れた例では CANCELLED。停止済みの遅延 handle と停止後の採用禁止は共通回帰でも確認 |
| 不明・応答消失 | 通信断で発行 1、POSSIBLE と未確認曝露 1、受領 0、再送なし。Goal 受領 INSERT 失敗時は checkpoint も SAVED のまま、受領 0。同じ受付を再提示しても追加実行なし、修復後の受領 1。採用後に定義変更なら旧応答を投影しない |
| 停止と復旧 | 別 writer が確認なしに frozen を記録できた反例を修正。未確定なら cancel・reconcile・stop を拒否。確認 UPDATE 失敗時は intent を残して boot で同じ停止を確定。C だけ受付前に復元したコピーを S と照合して拒否。S の片側復元、独立ファイル不一致、別 JVM、R64 再入は既存の親と Grant 試験を再利用 |
| CLI | 個別 progress の拒否だけでは list に他 Session の管理対象が残っていたため SQL で限定。再実行が成功表示になる例を 6 に変更。各製品例で別 Session の進捗 3、再オープン時の停止と受領、再 claim 拒否を確認。停止テストでは同期 worker 自身を取り消した割り込みを新起動へ持ち越すとファイルロック再取得時に例外となった。試験の再起動境界だけで割り込みを消費した |

### 共有契約の点検

R34 の七条件を [8-B の判定表](review-r68-r72-verification.md#自己レビューと判定) に照合。独立用途、共有と個別、継続と候補、旧系列、発火・予算、競合・復元、縮退時の既存 owner を Goal 側で再定義しない。R58 の名称・再登録と系列、R68 の writer、R69 の欠落・復元・不明、R70 の保留、R71 の現行値縮小、R72 の Caller 境界は既存試験と新しい Goal の製品経路で確認した。R59〜R62 の後続業務そのものは今回の実装対象外。

**旧 JVM**　[旧版の作り方](review-r68-r72-verification.md#再現手順)に従い schema 36（開始時 main）と 37（8-B）のコードを git archive から別々にコンパイル。`python scripts/grant-writers.py 38` と GrantWriterProbe の別プロセスで 36→37、36→38、37→38 を再実行。旧 coordinator 保持中は移行を拒否。移行後は保持済み claim・観測・登録・旧版再起動をすべて拒否。旧 prepare 済みの直接 SQL は対照 37 で成立し、両方の 38 で拒否。旧バイナリの新旧混用を許可しない。

## 再現手順

検証対象の専用 checkout と JDK 25 を使用する。[8-B の検証環境と準備](phase-08-b-verification.md#再現手順)に従い、固定 Codex の exe、Copilot の runtime と tree、Linux 用 SDK runtime と JUnit launcher を用意する。機密を含まない専用試験環境を使用すること。単独の受け入れ試験と全体を別の実行として数える。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX=$verifiedCodexExe
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -Pfull '-Dtest=Goal*Test,ParentActivationTest,DelegationShellIntegrationTest#goalUsesOnePinnedChildBeforeIndependentVerification,PlanShellExecutionTest#goalNeedsExplicitSubjectAndOneDebit' test
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
& "$env:JAVA_HOME\bin\java.exe" '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux $artifact $launcher
git diff --check eacb960740ec179b7239568fe8937bcc9158561e HEAD
```

[Linux 選択](../../../scripts/DelegationLinux.java)に Goal の 9 クラスと Plan HTTP のパラメータ試験を追加。Local は既存のクラス選択に含む。Windows でコンパイルした両 scope のクラスと依存 jar を [WSL スクリプト](../../../scripts/delegation-wsl.py)で Linux 側の /tmp に配置する。任意の資格情報を与えない。Native は [DelegationNative](../../../scripts/DelegationNative.java) の設定照合に限定する。

## 最終検証

2026-12-13 JST。上記の検証対象 SHA に対する結果。Windows の内訳は全体に含む。別環境、旧版、開発時の Red や再実行は加算しない。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend 全体 | 10,297 | 10,287 | 0 | 0 | 10 |
| goal パッケージ | 172 | 172 | 0 | 0 | 0 |
| うち GoalDelegationTest | 14 | 14 | 0 | 0 | 0 |
| PlanShellExecutionTest | 139 | 139 | 0 | 0 | 0 |
| GrantBookTest | 49 | 49 | 0 | 0 | 0 |
| ParentActivationTest | 42 | 42 | 0 | 0 | 0 |
| DelegationShellIntegrationTest | 6 | 6 | 0 | 0 | 0 |
| LocalStreamUsageTest | 18 | 18 | 0 | 0 | 0 |
| ToolLoopSupportTest | 22 | 22 | 0 | 0 | 0 |
| StorageMigrationCoordinatorTest | 27 | 27 | 0 | 0 | 0 |
| SqliteDelegationLedgerTest | 14 | 14 | 0 | 0 | 0 |
| アーキテクチャ検査 | 7 | 7 | 0 | 0 | 0 |
| WSL2 Linux x64 | 435 | 435 | 0 | 0 | 0 |
| 軽量 CLI と launcher | 224 | 224 | 0 | 0 | 0 |

- Windows 11 x64、JDK 25。前回より 28 件増。新しい Goal 製品例 13 件は Shell の内数（Local 1、Plan 12）。Windows Skip は REI_TEST_WSL_CODEX なし 1、PlantUML JAR 未指定 1、任意の計測入力なし 7（書込 2、検索 2、HTTP、回答生成 I/O、ストレージ読取り各 1）、祝日 CSV なし 1。WSL2 での正式選択は独立に計上した。
- Maven package / verify 成功。Spotless 3,564 ファイル、要修正 0。Checkstyle 違反 0、SpotBugs 指摘 0・解析エラー 0、CI static-analysis-gate.ps1 成功。除外や閾値を変更していない。軽量 CLI は 218 と 6。Native 設定は main 292 / test 16、command 型 38、フィールド 79、関連型 15。Native バイナリは生成・起動していない。
- WSL2 Ubuntu 24.04、Linux x64。対象 54 コンテナ、abort 0。クラス ZIP SHA-256 は `766e74196873d12ad00cca03935e31b99cb99521f0c0ddeee9dd4f59b65c81fc`。前回選択から 88 件増。
- 文書の相対リンクと見出し、Java 参照と試験名、設計の 44 シナリオ・追加 25・R34 の 7 条件・R37 の 4 条件、9 依頼書と索引を照合。git diff --check を実施。
- 性能観測はテストの経過時間。Windows verify 53 分 36 秒、PlanShellExecutionTest 139 件 458.3 秒、GrantBookTest 49 件 76.78 秒、GoalDelegationTest 14 件 26.64 秒。WSL2 JUnit 325.76 秒。これらから実配備の待ち時間や履歴の増加率は推定できない。通常の進捗表示に Grant 全履歴の検証を加えていない。発行時の verifyGrants / projection を省略せず、上限内の Goal 予約の再照合は一つの C transaction にまとめた。大規模履歴での計測と排他時間の分析は別課題。

## 自己レビューと判定

適用範囲は管理対象に限る。起票の出所、異なる接続からの更新、権限を失う瞬間、証跡の欠落、再配送による費用と副作用をそれぞれ別の観点で点検した。

| 項目 | 判定 | 境界 |
|---|---|---|
| Characterization、既存 Goal | PASS | 通常の予約、stage、待機、再開、復旧、従来の達成判定 |
| Goal Caller、Activation | PASS | 元の owner、開始世代、claim、revision と一つの root。選択失敗時に親経路へ切り替えない |
| R57 | PASS | 永続 step と slot、固定入力、同一版 replay、別 step の区別 |
| Goal 予算 | PASS | 通常呼出と子で同一残高。移管状態と使用量の一回性 |
| Rei Local | PASS | 制御された一購読。外部操作を生成しない |
| Plan HTTP | PASS | 固定資料、承認済み Grant、実 loopback、証跡、採否 |
| Grant、共有原資 | PASS | 明示 subject、承認版、R34 と R71、現行上限と手動分の合算 |
| R56 | PASS | 停止 CAS と handoff、採用、業務 writer、子配送、後着観測の区別 |
| 結果投影 | PASS | 版 1・C の受領と checkpoint の同時確定。後続の達成は別判定 |
| UNKNOWN、復旧 | PASS | 未確認曝露を保持。自動再送なし。片側復元と未確定の停止は照合または閉鎖 |
| 永続化、CLI | PASS | C の追加表、S 38 を維持。元 Session での進捗と既存診断 |
| 8-A、8-B、既存六 Backend | PASS | 旧 writer、親所有、Grant、既存 chat・/resume、旧経路を含む全体回帰 |
| 品質、8-C1 全体 | PASS | 限定製品経路を独立レビューに提出可能。追加の利用者判断なし |
| 実環境 | NOT READY | 実際の認証、課金、隔離、外部停止、旧 writer の運用統制を確認していない |
| 8-C2 | 未着手 | 独立レビュー承認と main 統合後に次の依頼で判断 |

**制限**　選択済みの同じ Goal に複数回の新しい発行権を与えない。中断後の別 worker に自動で発行や再投影を委ねない。C と checkpoint の別 DataSource 配備、複数同時 Tool、他四 Backend の Goal 自動実行、汎用 production Host、全保存先同時の巻戻しは保証外。詳細は [C1 の記録](phase-08-c1.md)を参照。

## コミットとファイル

起点から古い順。最後の文書コミットはこの記録自身を含むため件名を示す。

```text
fb5fa81a3 Characterize Goal quota and late usage across pause, new claims and cancellation
25d098c6c Bind a trusted single Goal start and fixed sequential inputs to the installation parent
9ea0e9818 Transfer Goal quota once inside the existing parent fence and acknowledge results with checkpoint progress
fd6e00404 Drive the selected Local child through Goal chat, protected tool delivery and the existing verifier
4f0e2dd8a Require reviewed Goal grants and fence cancellation, unknown replies and late adoption through the product loop
b8c192c58 Show session-bound Goal receipts and remaining calls alongside parent diagnostics
da8a04cba Reject one-sided Goal restoration and cover lost delivery, interrupted transfer and last-slot races
2f3679fe8 Recheck Goal authority after durable claim and test each HTTP dispatch boundary
5a67a350a Fence Goal business writers and prevent implicit parent-run selection
30928b599 Scope managed Goal listings to the session and verify every product case across boot
f0561a7c2 Diagnose managed Goal redelivery and test lost slots and interrupted stop confirmation
Record Goal integration, PR 697, final acceptance results and recovery limits
```

変更一覧（追加行、削除行、パス）。実装と試験は 24 ファイル、+1,893 / -39。検証後の変更は文書のみ。

```text
3	1	docs/agent-delegation-phase8/README.md
2	0	docs/agent-delegation-phase8/cli-and-tool-contract.md
2	0	docs/agent-delegation-phase8/implementation-briefs/phase-08-c1.md
3	2	docs/agent-delegation-phase8/implementation-progress/README.md
187	0	docs/agent-delegation-phase8/implementation-progress/phase-08-c1-verification.md
82	0	docs/agent-delegation-phase8/implementation-progress/phase-08-c1.md
1	1	docs/agent-delegation-phase8/implementation-roadmap.md
2	0	docs/agent-delegation-phase8/parent-host-contract.md
2	0	docs/agent-delegation-phase8/test-strategy.md
10	0	scripts/DelegationLinux.java
52	0	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
6	2	src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java
9	2	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
7	10	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
8	4	src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java
23	2	src/main/java/dev/mikoto2000/rei/goal/GoalCommand.java
4	0	src/main/java/dev/mikoto2000/rei/goal/GoalDelegationReservations.java
499	0	src/main/java/dev/mikoto2000/rei/goal/GoalDelegations.java
26	2	src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java
30	2	src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java
48	5	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
93	8	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
8	0	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
4	1	src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java
1	0	src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
32	0	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
13	1	src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
348	0	src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java
1	0	src/test/java/dev/mikoto2000/rei/goal/GoalChatGatewayTest.java
29	0	src/test/java/dev/mikoto2000/rei/goal/GoalDelegationReservationsTest.java
503	0	src/test/java/dev/mikoto2000/rei/goal/GoalDelegationTest.java
18	0	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
121	0	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
```

合計 33 ファイル、追加 2,177 行、削除 43 行。
