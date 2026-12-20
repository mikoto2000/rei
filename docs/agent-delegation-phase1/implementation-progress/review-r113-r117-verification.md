# R113〜R117　Phase 9-A 統合検証

[修正と診断仕様](review-r113-r117.md)・[初回提出の検証](phase-09-a-verification.md)

## 作業基準

開始時に `git fetch origin --prune`。提出済みの `0c80c0f0828deea6f899072ce622a49a8e7ad0f2` から専用 Worktree r113/rei と codex/agent-delegation-review-r113-r117 を作成した。初回検証は `e7071f9924f8e770cd1a50035218595b47d2976b`。Phase 8 統合 `77d4881622a7208fee3f0609d1b657b6b429d8a5` 以降の11コミットを保持した。

開始時の origin/main は `05d3db2f52a03217fce0701c5373cbc02d92dba1`。#720 の `a7dc34d201e12a5ef1c6c5d4d6545d14db1fe19b` に #721 が追加された。専用ブランチで通常マージ `e7910a3a73a5a2aefa3daa49ab8a2a5085b5af80`。この統合時点では ReiApplication は main 冒頭の診断分岐だけが上流との差。通知、Run 相関、継続、取消、実行中 Run への入力、応答順序を維持。旧39件の結果は今回の集計に含めていない。

最初の修正後 `28911aeea83460180b615ab2e6849c87a3f55818` で Windows の試験10,989件（Skip 10）、WSL2 1,220件、軽量 CLI 230件は成功したが、verify は Spotless で失敗。#720 由来の Shell 失敗通知の条件式について既定の整形が2行を1行にした（b796852aa）。条件・呼び出し順に差はない。初回の3分割検査は合格後にコンソール出力のみのモードで未生成の補助 JSON を読もうとした。以後は検査自身の終了と出力で確認する。

再 fetch で上流が `ec3f8b1b68f63def246ba310b5c44a5abf01acbd` まで進んだ。Maven 3.10.2、Checkstyle 14.5.0 とゲート、RE2/J 1.9 と HeuristicSourceIndex、OpenAI Java 4.116.0、JLine 4.7.1、フロントエンドと Tauri 依存物を保持。通常マージ `882af9fd6123ef33efabde072ff443230f3e525e` を再検証の基準にした。更新後の Checkstyle はローカルに無くオフラインの事前検証が失敗したため、既定の Maven 取得先から依存物を取得。Spotless・Checkstyle の事前検証に成功し、旧 classes と検証出力を分離して再実行した。

この回の verify は成功。続いて #724（`c0397692dcb7c4ef35ee18e4bab9054a09819b9a`）で Windows CI の分割、評価試験の抽出があった。WSL2 でも AssessmentTest を追加し、旧6例を置き去りにしない。e355dfa5a で Windows 10,991件（Skip 10）・WSL2 1,222件、verify 成功。Windows が開始時に使った ae9609daf と e355dfa5a の差は WSL2 選択スクリプト1行だけ。

その後 #725（`9fb1f257ef736047adf3aa8fc676ed3b92206068`）が S を40から43に更新。c696537db で合流し、重要度評価・原文選択と保存形式を維持した。正式 S43 は従来の診断で終了2を再現。世代範囲と履歴検査を更新し、件数だけを読む試験と S44 拒否を追加。旧 S40 も従来の限定比較を維持し、S41/42 は演習保留。Dot の旧版・復元試験も期待する現行版を43に合わせた。`2db3ca867800ee6c31dc2649d6080d8110ce7f6f` で28件の診断試験は成功。独立点検で S40 の履歴判定に不足が見つかり、途中で Windows verify を打ち切った。この時の WSL2 結果も最終集計に含めない。

S40 の S39 完了行を S41 に入れ替えても全体で40件のため CANDIDATE とした事例と、正しい履歴に余分な行を追加した場合を試験化。修正前は27/29。世代内の完了番号の連続性と余剰行を別々に検査し、修正後は29/29。再検証対象は `93a47be8a18d69bbf32740d85ab7eedecbdd9b5c`。

## 変更前の再現と合否の根拠

| 指摘 | 初回・途中の観測 | 修正と確認 |
|---|---|---|
| R113 | 混在で89のうち App の7が落ちて82。別 journal 表欠損で小計消失。異種・孤立行を識別できず3件失敗 | [InventoryTest](../../../src/test/java/dev/mikoto2000/rei/subagent/inventory/InventoryTest.java) の distinguishesAbsentJournal、absentTable、foreignAndOrphan。個別読取、確定性・未報告・帰属・曝露を別集計。混在小計89、衝突時86、台帳投影24。既存 CLI 二経路は24、不明2 |
| R114 | 旧結果や確保途中の個別件数がなく2件失敗 | oldReceipts と unfinishedStages。正式な旧業務表と複数 rev で旧受領保留、変更中、確保途中、評価・採否待ち、未統合、commit と merge の未完了を識別。停止後も保全 |
| R115 | 各行に migration がなく失敗。以前は移行履歴で内容判定も変化 | oldAndFixedProposals で一件置換の実サービスから別 ID を作成。M/W なしで EQUIVALENT・CANDIDATE・HOLD、S 履歴・必要な表欠損では内容だけ維持。本文変更は候補外 |
| R116-A | 縮約 DDL だけでは正式世代の差を検証できない。初回に S36 の dot_requests を未導入と誤認 | 正式な DotStorageMigration と DotWriter を照合。従来表は0件、S39 追加の dot_members は S36/37 で欠損。訂正後は3世代成功 |
| R116-B | 旧試験時の基準に #721 が含まれなかった | #720 と #721 を含むコードを対象に通常起動、起動前の正常・拒否、全体試験で照合 |
| R117 | 大規模な静止コピーの処理は未実証 | [#722](https://github.com/mikoto2000/rei/issues/722) を登録。[#716](https://github.com/mikoto2000/rei/issues/716) と分担。測定・改善は後続 |

先行独立点検で Host の保存行がなくなると安全上の曝露が0、旧 Local 使用量が確定扱い、孤立した発行履歴でも候補という不足が判明。8cf69e2a0 の verify はコンパイル中に止めた。絞り込みで親子終端時の拘束が4に対して2、Host 情報の脱落、Local 不明が2に対して1を確認。孤立 alias の最初の投入は writer 制約で拒否された。隔離した故障注入用コピーに限って別表を用意し、CANDIDATE が返る事象を再現した。製品の writer と制約は変更していない。4経路の Host 判別と保守的な拘束、LOCAL の独立集計、発行領域の空確認を追加し、27/27 成功。別担当も先行指摘3点の解消を確認した。

## 正式スキーマと読取専用性

旧ライターの[準備手順](../../agent-delegation-phase8/implementation-progress/phase-08-c4-verification.md)と[追加版](../../agent-delegation-phase8/implementation-progress/phase-08-d-verification.md)に従う。v36、v37、vc2、vc3、v39 は先行検証用のビルド出力を複製。v40 は #725 合流前に検証した e355dfa5a の target/classes を target/v40/target/classes に保存した。旧クラスを今回の試験件数に含めない。

- [旧版生成](../../../scripts/inventory-generations.py)は別 JVM の各世代の StorageMigrationCoordinator で空の専用領域を生成する。user_version と migration 完了数、起源、表と列の有無を[現行診断で照合](../../../scripts/InventoryGeneration.java)した。旧 Grant 帰属導入前の S36 は ALL_PLAN、S37 は lineage 照会可、S39 は固定 Dot メンバー表あり。S39 までは Host 表なし。S40 は Host 表あり・0件。4世代とも観測小計なし、該当操作0、FRESH_AT_31、移行 HOLD。検査したのは正式旧 S の新規生成像。利用歴のある全旧環境を再現したものではない。
- currentRepositoriesAndReviewViews は S43 の正式 coordinator、C の旧 Review・Implementation、変更提案、Checkpoint、Episode FTS、固定 Review の3 view、実装履歴、M の DurableSubAgentRepository を通す。生成時だけ ParentBoot を使用。診断前に閉じる。各対象は正規の空表と確認し、無関係な view を参照しない。既存の診断対象への view 置換拒否も維持する。
- 縮約 DDL、世代不一致、旧系列、合成の未確定操作は独立に試験。前後の媒体をファイル名、fileKey、mtime、SHA-256 で比較。製品の子 JVM はクラス初期化と JFR で検査し、SQLite の OS 判別以外の外部起動、ソケット処理、暗黙の初期化と書換えがないことを照合する。実 DB・実課金・実認証・利用者の作業物は対象外。

## 再現手順

[初回検証の配備条件](phase-09-a-verification.md#回帰の再現) と同じ Windows x64、JDK 25、Codex 0.162.1、SDK 2.0.12 配置ツリー。新規出力に対し次を実行。旧 writer の準備は上記参照。

~~~powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$sdk=(Resolve-Path target/sdk-2.0.12/native/win32-x64).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -o -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
.\mvnw.cmd -o '-Pfull,quality' "-Drei.test.copilot.runtime=$sdk" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -o -f terminal/pom.xml clean verify
python scripts/inventory-generations.py
python scripts/grant-writers.py 43
python scripts/schedule-writers.py
python scripts/dot-writers.py
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
./.github/ci/static-analysis-gate.ps1
./.github/ci/test-static-analysis-gate.ps1
./scripts/test-check-test-partition.ps1
./scripts/test-test-performance-report.ps1
git diff --check origin/main...HEAD
~~~

Windows 3分割は Surefire XML の外側クラスを java-shard-c、java-shard-a の順に判定し残りを B とする。[分割検査](../../../scripts/check-test-partition.ps1) に -ShardA/B/C、-ShardList、-ShardCList、-ExpectedSkips を指定。ローカルで実行した WindowsPlanAppServerProcessTest と CopilotManagementTest の条件付き3件だけを期待 Skip のコピーから外す。リポジトリの期待値・CI 構成に変更なし。

## 最終コードの検証結果

対象は `93a47be8a18d69bbf32740d85ab7eedecbdd9b5c`。検証後の fetch でも origin/main は `9fb1f257ef736047adf3aa8fc676ed3b92206068`。Windows のクラスと Linux 側に展開した bundle の SHA-256 はともに `a003b992e803822da38fc2a94368521194c77105892b8a489d8588434e34d9d1`（同じ zip を照合）。

| 実行 | 件数 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 11,123 | 11,113 | 0 | 0 | 10 |
| WSL2 Ubuntu 24.04 x64 選択試験 | 1,224 | 1,224 | 0 | 0 | 0 |
| 軽量 CLI・launcher | 230 | 230 | 0 | 0 | 0 |

- 前回の Windows 10,951 件からの純増172件のうち、main 由来162件（#720・721 で30、#724 で2、#725 で130）、診断19→29件で10。WSL2 は1,212件に評価試験の純増2件と診断10件を加えた。[Linux 選択一覧](../../../scripts/DelegationLinux.java) による。軽量 CLI は上流変更で6件増え、cli 224、launcher 6。新規 Skip なし。
- 全体に含む Windows の試験例は ReiApplicationCommandNotificationTest 22、ChatCommandAsyncTest 3、StorageMigrationCoordinatorTest 27、GrantBookTest 67、DelegationShellIntegrationTest 242、PlanShellExecutionTest 353、ImplementationWorkflowTest 47、AssessmentTest 7。通常起動と診断、旧業務・既存6 Backend、Phase 8 の Goal・DAG・Scheduler・Dot・Host・Review・実装を含む。Windows と WSL2 の監査行の多重集合は一致（review 121、implementation 2、revision 1、handoff 1）。
- 正式旧世代4件の生成・診断と媒体不変を確認。Grant は36・37から43への更新後に旧 JVM の保持済み操作・再起動・直接書込を拒否。36→37 の比較対照では直接書込が可能である既存差も確認。Scheduler は保持済み statement・新規接続・tool・web・dispatcher、Dot は c3・39 から43で旧 repository・MCP・直接書込を拒否、受領とレビューを維持した。
- Windows で同一の全体試験の XML 1,568本を分割して割当を検査。A 4,156（Skip 2）、B 6,556（8）、C 411（0）。総数一致、重複・漏れ・予期しない Skip なし。検査スクリプトの自己試験も成功。GitHub 上での3分割実行は PR とマージ後に別途確認する。
- Maven package・verify 成功。ArchUnit 1、Architecture Guard 5、Spotless 3,668ファイル、Checkstyle 0件、SpotBugs 0件・解析エラー0、CI 静的解析ゲート成功。Native 静的照合は main 292、test 16、commands 39、fields 86、records 15。実 Native バイナリと OS 強制隔離は未検証。関連17文書の相対リンク306件（見出し30件を含む）と git diff --check に問題なし。
- R113〜R116 は要求範囲で PASS、R117 は課題登録済み。実環境は NOT READY、撤去 HOLD、9-B は未着手。旧機能全体の同等性は PARTIAL。最終統合は独立 GO と GitHub の検査を条件とする。

## 独立再レビュー

実装を担当していない別担当による最終判断は **GO**。対象 `f7b0fcab7345e8961d197159fd20ef4793f35b88`、検証コード `93a47be8a18d69bbf32740d85ab7eedecbdd9b5c`、main `9fb1f257ef736047adf3aa8fc676ed3b92206068`。必須指摘はすべて解消した。

| 依頼 §12 | 独立に確認した根拠 | 判断 |
|---|---|---|
| 1〜3 | PlanBudgetManagement・ParentDiagnostics・HostReceipts と診断を比較。旧受領・履歴・Git 未確定の区分、孤立発行や履歴混在による演習保留と三軸の独立性を確認 | GO |
| 4〜6 | 旧版4世代の生成結果、現行 S/C/M と view・FTS、起動分岐、上流4 PR・初回11コミットの祖先関係、#722 の計測・保全条件を確認 | GO |
| 7〜8 | OfflineCopy の私有権限とメモリ上の query_only、媒体照合、子 JVM・JFR、旧 writer、Phase 8・6 Backend・旧経路の回帰試験の結果を照合 | GO |
| 9〜10 | 初回提出資料・レビュー記録・18シナリオ・9-B 依頼書の開始条件、制限と別承認を確認 | GO |
| 11〜12 | Surefire XML 1,568本、分割、Skip 理由、両 OS の監査125行を独立集計。WSL2・軽量 CLI・各品質ゲートのログ、17文書の306リンク、差分と git diff --check を照合。検証後は文書2件だけ | GO |

担当者は読取専用でコード・記録を確認し再集計した。全体試験の二重実行、実環境、OS 強制隔離、Native 実バイナリ、性能実証は行っていない。GO 後は本記録だけを加える。PR・マージ後の CI とツリー照合は GitHub の統合記録で確認する。


## 累積差分

起点は 9fb1f257e。最終の記録コミット自身を含む一覧は PR の Commits と Files changed で照合する。

~~~text
6de2159d5 test: characterize offline schema 40 and rollout evidence in isolated SQLite
9a6634645 feat: inspect private offline generations before application startup
b85ec3e18 feat: correlate ledger, business histories and detached issue witnesses without releasing holds
813e0cd12 feat: classify retained proposal bindings separately from route replacement
c299f72ea test: verify offline launcher isolation, access refusal and protected image integrity
2dd26e262 fix: preserve partial usage and fence ambiguous generations, owners and route registrations
5e929f7db fix: route offline diagnostics through the existing SubAgentCommand entry point
e7071f992 test: verify actual child processes and socket events across Windows and Linux
df89c5e26 docs: map legacy routes, custody and rollback scenarios for Phase 9-A
f5a1e4c47 docs: record Phase 9-A regression and read-only evidence
0c80c0f08 docs: record independent Phase 9-A approval and main compatibility check
e7910a3a7 Merge main through #721 into the Phase 9-A review candidate
0f86f2dc0 R113: separate observed tokens, unavailable journals and unconfirmed external operations
720ab6282 R114: distinguish pending legacy artifacts and revision-specific acceptance and Git claims
d653c09ab R115: gate rehearsal on storage evidence independently of digest equivalence and migration
8cf69e2a0 R116: verify official S36, S37, S39 and current S/C/M read-only exports
28911aeea R113 R115: retain independent Host bounds, legacy local uncertainty and orphaned issuance holds
266fa108b Document R113–R117 evidence, migration holds and the scope of #722
b796852aa R116: align the merged Shell callback with Spotless formatting
882af9fd6 Merge main dependency updates through #666 for final regression
ae9609daf Merge #724 Windows shard and assessment coverage into the review candidate
e355dfa5a R116: run the assessment cases extracted in #724 on WSL2 as well
c696537db Integrate #725 context-selection schema and preserve Phase 9-A diagnostics
2db3ca867 R116: diagnose #725 schema 43 offline and preserve the official S40 baseline
93a47be8a R115: require a complete, generation-bounded migration history
e236c902d Document R113 through R117 final regression and acceptance
f7b0fcab7 Record the Linux test list link in the final documentation count

M	DEVELOP.md
M	docs/agent-delegation-phase1/implementation-progress/README.md
A	docs/agent-delegation-phase1/implementation-progress/phase-09-a-inventory.md
A	docs/agent-delegation-phase1/implementation-progress/phase-09-a-routes.md
A	docs/agent-delegation-phase1/implementation-progress/phase-09-a-scenarios.md
A	docs/agent-delegation-phase1/implementation-progress/phase-09-a-storage.md
A	docs/agent-delegation-phase1/implementation-progress/phase-09-a-verification.md
A	docs/agent-delegation-phase1/implementation-progress/review-r113-r117-verification.md
A	docs/agent-delegation-phase1/implementation-progress/review-r113-r117.md
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-a.md
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-b.md
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md
M	docs/agent-delegation-phase1/phase1-f/phase-09-roadmap.md
M	scripts/DelegationLinux.java
M	scripts/DotWriterProbe.java
A	scripts/InventoryGeneration.java
M	scripts/dot-writers.py
A	scripts/inventory-generations.py
M	src/main/java/dev/mikoto2000/rei/ReiApplication.java
M	src/main/java/dev/mikoto2000/rei/subagent/SubAgentCommand.java
A	src/main/java/dev/mikoto2000/rei/subagent/inventory/Comparison.java
A	src/main/java/dev/mikoto2000/rei/subagent/inventory/Inventory.java
A	src/main/java/dev/mikoto2000/rei/subagent/inventory/InventoryCommand.java
A	src/main/java/dev/mikoto2000/rei/subagent/inventory/OfflineCopy.java
A	src/main/java/dev/mikoto2000/rei/subagent/inventory/UsageInventory.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/RegisteredCredentialFile.java
M	src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java
A	src/test/java/dev/mikoto2000/rei/subagent/inventory/InventoryTest.java
~~~
