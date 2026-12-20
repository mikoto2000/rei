# Phase 9-B　検証手順・自己点検・独立判定

> 初回の履歴を保持する。現行の[判定条件](review-r118-r122.md)と[再現手順・結果](review-r118-r122-verification.md)を参照。

[対象と権限](phase-09-b.md) / [ケースごとの実測・復旧限界](phase-09-b-scenarios.md)

## 再現

再現は Windows x64 の専用 checkout、JDK 25、Python 3.12、Git、Maven の取得済みの依存物、Ubuntu-24.04 の JDK 25 と python3 を使用する。旧版の [一覧](../../../scripts/rehearsal-versions.txt)を取得できる履歴を用意する。新しい出力先でビルドを完了してから演習用クラスを転送する。演習用スクリプトに DB や作業場所の指定はない。既存の設置に対しては使わない。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHONUTF8=1
.\mvnw.cmd -o -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test' test-compile
./scripts/rehearsal-build.ps1
python -B scripts/inventory-generations.py
python -B scripts/grant-writers.py 43 --adjacent
python -B scripts/schedule-writers.py
python -B scripts/schedule-writers.py --adjacent
python -B scripts/dot-writers.py
python -B scripts/dot-writers.py --adjacent
python -B scripts/rehearsal/test_custody.py
python -B scripts/rehearsal/run.py > target/rehearsal.log
python -B scripts/rehearsal/linux.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 -B scripts/rehearsal/linux.py linux > target/rl.log 2>&1
python -B scripts/rehearsal/compare.py
```

各手順が失敗したらそこで止める。部分確認は run.py の後に例えば `10 12` と指定できる。合否集計には全件の成功が必要。compare.py は全 ID・起点・種別の組合せの欠落と重複、16中断・2製品対照、台帳、観測小計、使用量不明、未確認外部数、増分を比較する。生成ごとに変わる ID、絶対パス、時刻や byte 数の OS 間一致は要求しない。各 OS 内では元の値をそのまま比較する。

旧 JVM 版を準備するには、各コミットの git archive が成功し、Maven の compile が完了することが必要。失敗した出力を再利用しない。linux.py は Windows で生成した classes・現在の test-classes と検証資材をまとめ、WSL2 側の /tmp 配下に展開する。Maven 依存物もローカルにコピーし、その場で Java peer をコンパイルする。WSL 側で旧 pom からビルドし直す試験とは区別する。

### 全体回帰

回帰には旧版の実データを渡さない。Windows 用の固定済み無認証試験実行体だけを指定した。Codex 0.162.1 の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。Copilot は SDK 2.0.12 の Windows x64 配置と WSL2 用の固定 jar。実アカウントの認証、推論、課金を行わない。

```powershell
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$sdk=(Resolve-Path target/sdk-2.0.12/native/win32-x64).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -o '-Pfull,quality' "-Drei.test.copilot.runtime=$sdk" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -o -f terminal/pom.xml clean verify
python scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
./.github/ci/static-analysis-gate.ps1
./.github/ci/test-static-analysis-gate.ps1
./scripts/test-check-test-partition.ps1
./scripts/test-test-performance-report.ps1
```

3分割は Windows 一式の Surefire XML を対象に、suite の外側クラスから .java パスへ戻す。java-shard-c.txt 該当が C、残る java-shard-a.txt 該当が A、他は B。未加工 XML を target/local-audit 下の別ディレクトリに分類する。config/test-expected-skips.json のうち今回 Windows で稼働した WindowsPlanAppServerProcessTest の2件と CopilotManagementTest の1件だけを除いた一時リストを使う。リポジトリの基準を変更しない。

```powershell
./scripts/check-test-partition.ps1 -ShardA target/local-audit/A -ShardB target/local-audit/B -ShardC target/local-audit/C -ShardList .github/ci/java-shard-a.txt -ShardCList .github/ci/java-shard-c.txt -ExpectedSkips target/local-audit/expected.json
git diff --check 638a542d0d5c1754071398ac3d85adc7be250ef7 HEAD
```

## 初回の不合格と再検査

| 観測 | 処置 |
|---|---|
| ParentBoot の独立領域を S の配下に置くと拒否。Windows では保持中の空 lock を通常コピーできない | 独立領域を兄弟に配置。サイズ0を確認して空ファイルを復元先に作成。owner の hardlink は別複製内だけで再構築 |
| 旧 Attempt に対応する決定・保護行の欠落で外部キー検査が失敗。DAG では不完全な Checkpoint が読めない | 合成履歴と必須の operations を補正。拒否の検査と制約は維持 |
| 旧 review writer の拒否理由と Spring の重複例外、別名試験での制約順序が想定と異なった | 登録済み関数の世代、同じ発火キーの UNIQUE 失敗、発行意図のない追加操作への trigger 拒否を実際の原因で判定 |
| Windows の Git mktree が CR をパスに含めて拒否 | stdin を UTF-8 の byte 列で送り、実際の detached 作業域と未追跡物を比較 |
| 中断試験の旧版表示が43に固定 | javac での定数インライン化を除去し、実際にロードしたクラスから取得。新旧の進捗と版を照合 |
| 追加開示の対照で一時 DB を閉じる前に試験を終了し削除が失敗。正規化した配置が supervisor の一段下だった | 接続を明示的に閉じ、作成元・所有印を確認して当該合成残置物だけを回収。専用 root に統一。中間試験の Path import 欠落も修正 |
| Maven 再コンパイル中に別工程の writer peer が停止。転送した最初の WSL クラス群に ParentBoot などが欠落し javac が失敗 | コンパイル完了後に取得。別 bundle に作り直して Windows とのクラス出力照合を追加し、両 OS で新しい一式を検査。初回結果は最終集計に含めない |

開発中の Windows 一括試行では、独立指摘の修正前に起動済みの JVM 用クラス（指摘2版）と更新後の Python 検査（3版）が混在して14で停止した。この試行は採用していない。修正後の専用コンパイル先と確定済みソースで、全18行を初めから実行する。試験実行中のスクリプト変更を避ける。

## 製品経路との突合と自己レビュー

- 既存の StorageMigrationCoordinatorTest、GrantBookTest、SqlitePlanDispatchOwnershipTest（特に aRenamedCopilotPayerCannotEscapeTheIndependentWitnessAfterRestore）、DelegationConfigTest の remembersAnAssignedAgentAfterRemovalAndRestartAndRejectsMissingRecord、DelegationShellIntegrationTest の MIGRATED_AGENT_UNAVAILABLE を対照にする。R21・R33・R34・R43・R55・R70 の証明は役割が異なる。別名の単純な文字列比較を課金の証明にしない。
- 10〜13 は graphHistoryRequiresCurrentEvidenceAcrossAllThreeStores と graphGuardsTheOriginalAdmissionBeforeReleasingDependencies、Dot 親再開、PlanShellExecutionTest の oneFixedSource / sourceStops / sourceAccounting / sourceReview を併用する。実際の権限縮小・停止・復元拒否と、閉鎖した保存単位の完全性を別々に検査する。
- 14 は不完全な過去像を含む。ReviewSeed の rev2 は CONTINUING と lifecycle=RESOLVED を持つが、receipt・本人の confirmations が欠ける。元の異常を含めて保全する。これを解消済みと認定せず、受領や再発の正当性を推測しない。正規の確認と再発は [ReviewFixture](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java) と ReviewIdentityTest.omissionsAndScopeChangesDoNotEraseAConfirmedResolution を対照とする。
- 09・15・16 は ImplementationWorkflowTest の stopWithMissingEvidenceClosesAdmissionAndPreservesGap、revisionTwoOwnsAnotherRepositoryAndCannotReplayRevisionOne、commitAndMergePublicationSurviveBusinessInsertFailure を併用。保存像の「基準」は base OID と対象パス。R105 の判定根拠は AssessmentTest の verifiesMatchingLiteralEvidence と aModelVerdictAloneDoesNotProveTheCriterion が対象。
- 検査を受ける複製と、その正しさを判断する期待値・先端を分離した。停止後の照会で台帳外への書込みが生じないことも全件で再検査する。S 単体で W や Git の復元を代替できない。旧世代の無条件採用や再接続機能は追加していない。

## 最終検証対象と結果

2026-12-20、専用ブランチ `codex/agent-delegation-phase9-b`、`C:/Users/mikoto/.codex/worktrees/p9b/rei`。開始時と検証前、検証後の fetch で origin/main は `638a542d0d5c1754071398ac3d85adc7be250ef7`。実装・試験・転送・集計コードの最終版は **`30a5508c8e705e90a926ce176051f84edafb1ee0`**。これ以後の変更は文書のみ。新規 production コード・migration・依存物・CI 設定・Maven 試験の追加変更は0。S43 を維持。

Windows 全体 verify は 00aa356fa の直後、db8c9b0d9 に収めた2ファイルが作業ツリーにある時点で開始した。WSL2 の既存回帰、軽量 CLI、Native 静的照合も演習の改良と並行した。変更したのは Maven の source / test / 検証ジョブの入力に含まれない独立した演習スクリプトと文書だけ。基準からの src、pom.xml、terminal、config、.github と既存 Linux ランナーの差分は空で、既存回帰の対象は提出版と同一。初期実装の一括演習を転記せず、変更された演習・転送・集計は全て最終コードで再実行した。Windows の最終一式と Linux 転送用クラス・リソース6,709件の差分0を確認。

| 検査 | 総数 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 11,123 | 11,113 | 0 | 0 | 10 |
| WSL2 Linux x64 既存回帰 | 1,224 | 1,224 | 0 | 0 | 0 |
| 軽量 CLI・launcher | 230 | 230 | 0 | 0 | 0 |
| 9-A InventoryTest（Windows 内数） | 29 | 29 | 0 | 0 | 0 |
| 整合点単体試験 Windows / WSL2 各 | 5 | 5 | 0 | 0 | 0 |
| 18シナリオの生成元別組合せ Windows / WSL2 各 | 47 | 47 | 0 | 0 | 0 |
| 中断対照 Windows / WSL2 各 | 16 | 16 | 0 | 0 | 0 |
| 追加開示対照 Windows / WSL2 各 | 2 | 2 | 0 | 0 | 0 |

- 比較基準から既存試験の増減なし。新規演習は独立したプロセスなので Maven の件数に加算しない。ログは target の win-final.log / rl-final.log と custody-final.log。比較時は別領域の target/rehearsal.log / rl.log にそれぞれコピー。**MATCH**。全47件の会計・観測・発行・再配送増分、2製品対照と16中断が両 OS で一致。既存製品の監査行も多重集合一致（review 121 / implementation 2 / revision 1 / handoff 1）。履歴の欠損を成功に含めてよいのは、元から存在した欠損が保持され復帰を拒否した場合だけ。
- Windows 内数は StorageMigrationCoordinatorTest 27、GrantBookTest 67、SqlitePlanDispatchOwnershipTest 6、DelegationConfigTest 10、DelegationShellIntegrationTest 242、PlanShellExecutionTest 353、ReviewIdentityTest 9、ImplementationWorkflowTest 47、AssessmentTest 7。上記の R103・R106 の3メソッド、改名・削除後の所有、確認済み解消の保持を XML で再確認。既存6 Backend、Phase 8 各経路・旧機能・Session と 9-A を含む。
- 旧版生成は16ビルド。旧診断の S36/37/39/40 が成功。writer 対照は S36→37、37→C2、36/37→43、C2→C3 と C2→現行、C3→39、39→40、C3/39→43。旧版の claim・観測・再 open・保持済み SQL 拒否、7状態と gateway=0、旧 POLL と投稿・予定の保全を検査。S36→37 で raw DML が通ることも予定された対照結果。従って権限のある全 writer の停止と排他が確認できない場合は HOLD。
- 中断試験は [boundaries.py](../../../scripts/rehearsal/boundaries.py) で S28 から S40 と S43 の各 COPYING、COPIED、VERIFIED、APPLYING、SCHEMA_WRITTEN、ROWS_IMPORTED、COMPLETE。JVM halt(73) 後、COPIED は COPYING、トランザクション内の2点は APPLYING のまま。検証済み以降は StorageBackup.verify、進捗と残存ファイルを照合。PAGES_REPACKED は新規初期化でだけ追加し、既存 S28 で実行したとは数えない。
- ローカル3分割の検査は XML 1,568本、A 4,156（Skip 2）、B 6,556（8）、C 411（0）。重複、漏れ、想定外 Skip なし。CI の時間枠内完走や GitHub 上での再実行は未確認。SubAgentDagServiceTest 10件、timeoutCanResumeRemainingChildrenWithoutResettingOriginalBudget は Windows 1.71秒で成功。WSL2 選択にも同クラスあり。前回の COMPLETED / UNKNOWN 差は再現せず原因未確定。#699・#703 には同 SHA・同分割・並行負荷での経過時間、予算期限、停止版・再開前後の受付と証跡、実行順を採取する調査を残す。
- Maven full,quality の package / verify は BUILD SUCCESS。ArchUnit の PackageArchitectureTest 1、ArchitectureGuardTest 5、Spotless 合格。Checkstyle 0、SpotBugs 0、CI 静的解析ゲートと不正・欠損レポート拒否、3分割・性能報告の自己試験合格。Native 設定静的検査 main 292 / test 16 / commands 39 / fields 86 / records 15。実 Native と OS 強制隔離は未検証。既存の Copilot 制限も継続。

## 独立点検の経過

実装に関与していない別担当が db8c9b0d9 と原表を照合した。初回は追加検証が必要と指摘。旧 payer と残予約、媒体別の確定点・lease・親再開、指摘状態と評価、別 repository、Git 履歴の全行連鎖、移行後の切り戻し、再配送後の DB 外の再照合を追加。30a5508c8 の再点検では実装上の指摘を解消。14 と15 の保存試験の限界と正規の製品遷移を上記の通り区別した。最終審査は別に記録する。

## コミットと変更ファイル

検証記録の確定前までを順に示す。記録そのものの確定コミットとその後の文書追記を含む全履歴は、専用ブランチで `git log --reverse --oneline 638a542d..HEAD`、提出時の実装一致は `git diff --exit-code 30a5508c8 HEAD -- . ':(exclude)docs/**'` で確認できる。明細は提出報告にも添える。

```text
3205233b8 Phase 9-B: pin historical writers and characterize isolated S/C/M startup
a6b7b14a8 Back up quiescent synthetic installations and verify independent restoration points
7b3ff5f49 Exercise adjacent grant, schedule and Dot writer transitions
86237508c Require a pinned source image and reject lost authority before restore
a8b29a226 Seed historical ledgers and exercise restored owners, grants and receipt fences
e67065f88 Rehearse cross-store faults, protected disclosure and interrupted Git publication
00aa356fa Compare eighteen scenarios and crash boundaries on Windows and Linux
db8c9b0d9 Reacquire coordinator and database exclusion at restore time
1b3c68dd8 Test absent payer evidence, reserved capacity and unresolved grant ownership
9cfd002e3 Verify individual business commits, historical evaluation and publication chains across rollback
30a5508c8 Check completeness and cross-platform ledger evidence for every rehearsal
b88b45041 Record generation-specific rehearsal results, boundaries and prerequisites for later routing
64fcc2365 Document final Windows, WSL2, CLI and static checks with reproduction steps
```

変更は以下の全32ファイル。試験用 DB、ログ、実行体、旧クラス、生成物は含まない。

```text
docs/agent-delegation-phase1/implementation-progress/README.md
docs/agent-delegation-phase1/implementation-progress/phase-09-b-scenarios.md
docs/agent-delegation-phase1/implementation-progress/phase-09-b-verification.md
docs/agent-delegation-phase1/implementation-progress/phase-09-b.md
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-b.md
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-c.md
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md
docs/agent-delegation-phase1/phase1-f/phase-09-roadmap.md
scripts/dot-writers.py
scripts/grant-writers.py
scripts/rehearsal-build.ps1
scripts/rehearsal-versions.txt
scripts/rehearsal/CurrentChecks.java
scripts/rehearsal/DisclosurePeer.java
scripts/rehearsal/DueSeed.java
scripts/rehearsal/InventoryPeer.java
scripts/rehearsal/OwnerCheck.java
scripts/rehearsal/ReviewSeed.java
scripts/rehearsal/StoragePeer.java
scripts/rehearsal/boundaries.py
scripts/rehearsal/business.py
scripts/rehearsal/compare.py
scripts/rehearsal/custody.py
scripts/rehearsal/disclosure.py
scripts/rehearsal/fixtures.py
scripts/rehearsal/linux.py
scripts/rehearsal/peer.py
scripts/rehearsal/publication.py
scripts/rehearsal/run.py
scripts/rehearsal/test_custody.py
scripts/schedule-writers.py
```

## 正式な独立レビューと提出判定

実装を担当していない独立レビュー担当 review9b が、実装・試験版 `30a5508c8e705e90a926ce176051f84edafb1ee0` と検証記録を含む審査 HEAD `64fcc2365e3495a3ecfdf95dc11f7789e7e10bbb` を読み取り専用で確認した。**20項目すべて GO。必須指摘の残件なし。Phase 9-B は合成・隔離した限定範囲で PASS。**

| 依頼 §16 | 独立担当者が照合した根拠 | 判定 |
|---|---|---|
| 1 開始 | 承認された媒体・権限と専用一時領域の制限 | GO |
| 2 main と 9-A | #726、承認版の祖先関係、R113〜117 の独立判断、分岐元と S43 | GO |
| 3 旧環境 | 旧16ビルドの各 SHA、当時の定数、各 build.log、C2 と C3 の区別 | GO |
| 4 復元点 | S/C/M の排他、証跡・構成・保護・Git、先端、全保存行、世代、外部キー | GO |
| 5 所有 | 元 owner の照会、B の拒否、登録世代7/8、旧 payer の拘束と欠落 | GO |
| 6 既存拘束 | 承認、失効、既消費と残予約、停止版、後発拘束の保全 | GO |
| 7 不明と曝露 | 各 Runtime の17 / 2 / 2、旧 P/D の41 / 1 / 2、未報告の区別 | GO |
| 8 R33・R62・R70 | 既存起源と LEGACY、三軸、X と *、旧版を推測しないこと | GO |
| 9 writer | 旧 Grant・予定・Dot・固定レビューの拒否。S37 の raw 対照、取得・復元時の排他 | GO |
| 10 成果 | 旧本文、未確認の解消、別評価と未受領、版ごとの repo、取消、製品試験 XML | GO |
| 11 Git | ref、OID、到達性、全行の連鎖、claim 前後、片側差替えと公開障害の対照 | GO |
| 12 シナリオ | 01〜18 PASS。各 OS の47構成、16中断、2製品対照を再集計、表と一致 | GO |
| 13 保留 | 新たな supervisor による再拒否、原本・失敗像の不変と先端の後退拒否 | GO |
| 14 切り戻し | 追加効果後は旧 S40 と以前の S43 を拒否、最新点からの別複製だけ | GO |
| 15 再配送 | 両 OS 計94行ですべて増分0、業務行・診断・DB 外の全内容を再照合 | GO |
| 16 三軸 | 診断29件と migration HOLD。比較可能性を実移転の許可に用いない | GO |
| 17 引き継ぎ | 対象版、再接続・復帰条件と残課題。時間表19行と容量を再計算し一致 | GO |
| 18 回帰・品質 | XML 1,568本、Windows 11,123件、WSL2 1,224件、CLI 230件、監査125行、品質ゲート、9文書の164リンクと見出し24件 | GO |
| 19 実環境 | NOT READY、production Host と実 Runtime 追加開示は無効。旧経路撤去 HOLD、処分 HOLD・別承認 | GO |
| 20 版の一致 | 30a5508c8 から審査 HEAD は文書9件のみ。非文書差分なし、git diff --check 成功 | GO |

独立担当者は試験を再実行せず、保存済みの結果と内容を再集計した。外部 CI の直接照会、実環境、OS 強制隔離、実 Native、長期運用性能は審査対象外。並行した既存回帰の入力が不変であることを確認した。DAG の前回不一致の原因は未確定のまま。

審査後の変更は本節と履歴の追記だけで、判定を記録するコミット自体は審査対象に含まれない。提出時に別途非文書差分と審査後の変更範囲を検査する。9-C は対象別の前提を確認して別途判断する。今回の実装・審査はここまで。専用 Worktree とブランチを保持し、push、PR、main 統合は実施しない。
