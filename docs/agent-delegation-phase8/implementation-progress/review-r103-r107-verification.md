# Phase 8-F　R103〜R107 の検証と統合条件

[判断と運用](review-r103-r107.md)・[初回の検証](phase-08-f-verification.md)・[R107 の後続 Issue #713](https://github.com/mikoto2000/rei/issues/713)

## 基準と範囲

開始時に `git fetch origin --prune` で確認した main は `121a0daa05325e65a345b6e8a37d3bc639d4e13f`（[PR #710](https://github.com/mikoto2000/rei/pull/710)）。初回 Phase 8-F の remote 先端 `3e3af82d82da44bef28781d767502357ddf4e35e` がこの main を含み、初回検証対象 `edee6c602a21b9168bf45ba5b4b33c7b7e0ed9c6` 以降は文書だけ。再適用せず、初回先端から専用 Worktree の `codex/agent-delegation-review-r103-r107` で作業した。最終回帰前の main は同じ。今回の検証対象は `a33c6d77604acc3329f7adf1909bd275af83c424`。初回提出までの差分は文書のみ。その後の CI 割当検証は下記に分けて記す。

[試験入口](../../../src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java)で明示組立の製品用コマンド、本人の ReadingRun、実際の C、S、独立証跡、ParentBoot と Local Backend、専用合成 Git を使用した。応答と登録条件は制御している。実資格情報、実課金、実ユーザーの repository を使う実行、本番 DB、production Host の有効化は行っていない。

## 特性化と反例

既存の製品試験4件で修正前の境界を確認。開発中の選択試験は最終件数へ加算しない。最初に以下の5件が失敗した。

| 指摘 | 修正前に観測したこと | 修正後に確かめたこと |
|---|---|---|
| R103 | 独立履歴の一行欠損と STOPPED の INSERT 拒否で各々 cancel が 6 | 本人と版の証明を成果証跡から分けた。親停止と業務記録の可否を別に返し、再提示しても欠損を補完せず STOPPED は最大1件 |
| R104 | 一度 status で期限切れになっても時計を戻すと run が 0 | 絶対・単調の短い期限、永続終端、同一 boot の残量ゼロで旧承認を拒否。再起動、設定緩和、公開済み commit の照合と merge 拒否も確認 |
| R105 | 引用なしでモデルの VERIFIED をそのまま採用可能 | 個別基準 digest、版、追加行、固定検査と別 Attempt を関連付けた。削除行、ヘッダー、重複、対象外の説明、不足申告はいずれも受領不可 |
| R106 案B | 却下済みの同一 repository を次版で登録できた | 新たな登録・epoch・人間の承認が必要。旧版の計画、実装承認、評価、base、Git 判断を拒否。検査失敗後にも旧所有証跡を要求 |

## 独立指摘と再試験

1. 一次 NO GO。業務停止を書けない状態から独立要求だけを失うと run が通った。実装者と評価者の `denyProfile` を status が観測しても再許可で run / accept が通った。同一版 request の拒否、世代許可だけの復元と時計逆行、所有者を証明できない cancel の診断も追加し、修正前6件失敗、修正後は関連を含む10件成功。実効 binding の拒否を失効として記録し、要求・確認・世代のいずれからも停止を検出する。
2. 過去版の S だけを10から8に変えた際、照合せず HISTORICAL としていた。保護済み10を維持し、照合保留と次版を表示する。旧形式の評価 ID を新規フィールドで変えない。確認の証跡だけを外しても再生成しない。関連9件成功。
3. 再点検で、独立要求も STOPPED も記録できない場合の受付成功と、親の C 意図だけが確定した後に S が OPEN のまま欠けた pending を再生成する問題を確認。故障注入で修正前は期待 6 に対し 0、期待 REQUESTED に対し CONFIRMED。修正後は親二つの停止を試みた上で未保存なら 6、元の pending がなければ保留した。SQLite trigger、Latch と原本の退避・復帰で関連5件成功。独立担当もコードと試験で解消を再確認した。

## 製品経路と直接照合

- F1・R56 は本人、固定仕様、承認、旧版の再配送、確保前の停止、範囲外編集の拒否を確認。F2・R57 は検査の失敗・中断、独立評価、本人の採否競合、否定的判断と不足根拠、保護本文と現物の不一致を確認。F3 は二つの本人判断と Git の親・両 ref、claim 後の失効、object 作成後の競合、公開後の C 保存障害を確認した。
- A2・関連 CX では実装と評価の購読中に停止、C の確認だけ失敗、S の停止 INSERT 失敗、C の片戻し、親証跡の欠損、公開後の照合を区別した。実行中の停止後に通常の採用へ戻さず、UNKNOWN と消費と公開済み ref を保全する。
- R61a〜d は [SelectionTest](../../../src/test/java/dev/mikoto2000/rei/implementation/SelectionTest.java) と設定・製品経路で主体・権限、同一／別／不明の lineage、固定した多様性条件、実測モデル変更と再選定の拒否を確認。P8-U1=C の必須評価を維持した。R98〜R100 の引用・不足・旧版を分ける考え方を用い、8-E の固定レビュー履歴とは別に検査する。
- R62a〜c は工程別の決定、旧 Codex と Claude Code の Adapter・課金原資の比較、保全・復元と未統合成果の試験まで。[初回の比較表](phase-08-f.md#r62-の経路別比較)を維持する。実配備の同等性や撤去の承認には使わない。
- 案Bの試験で C の旧版全 evidence 参照、却下・評価 ID、旧作業本文と両 ref が不変であることを確認。新旧の C で異なる root は4、S の implementation 受付4、予約合計4、観測40 tokens。提案・評価を再配送しても呼出しは計4、却下1・受領1、次版の commit・merge のみ成立。旧版の S を変更しても保護値が残り、次版の MERGED 行だけを戻すと status と再 merge は拒否。旧・新の現物は維持された。

## 初回の全体検証と再実行

最初の対象 `fde83fee81ee4fa7b93b86e606b6e74ab7fb3f06` は Windows 10,930件（10,920成功、Skip 10、失敗・エラーなし）、WSL2 1,191件成功、軽量 CLI 224件成功。ただし SpotBugs が ImplementationService の actor と設定の確認時に汎用例外を投げ直す2箇所を検出し、Maven verify は **失敗**。実効的には失効記録で拒否が先に成立していた。失効の永続化と終了3の専用例外を返す処理を明示した。修正後、権限失効の4件、Architecture Guard と ArchUnit の6件、Checkstyle と SpotBugs を通し、全体検証も新しい出力でやり直した。試験削減、Skip 追加、除外や閾値の変更はない。

初回の補助試験起動時に、ログ名に SHA を設定する外側の処理に誤りがあった。ログ名を修正して同じ対象で再実行し、最終対象についても個別の SHA 付きログで収集した。以前の集計を最終対象の成功件数に加えていない。

## 最終回帰

集計元は a33c6d77604acc3329f7adf1909bd275af83c424 の新しい Surefire XML と WSL2 の JUnit 結果、terminal の両モジュール。対象の実装・試験・検証スクリプトはこの SHA に固定した。

| 対象 | 総数 | 成功 | 失敗 | エラー | Skip | 初回8-F比 |
|---|---:|---:|---:|---:|---:|---:|
| Windows x64 Backend | 10,930 | 10,920 | 0 | 0 | 10 | +27 |
| WSL2 Linux x64 正式対象 | 1,191 | 1,191 | 0 | 0 | 0 | +27 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 | ±0 |

- Windows の単一 verify は約82分。新しい XML 1,541件を初回提出時の CI リストに従って再分類し A 4,130（Skip 2）、B 6,445（8）、C 355（0）。合計10,930、割当漏れ・重複・想定外 Skip なし。Skip は WslPlanAppServerProcessTest、DocumentRendererProcessTest、FileWriteBenchmarkTest（2）、ReadingEfficiencyBenchmarkTest（2）、StructuredHttpBenchmarkTest、AnswerGenerationIoBenchmarkTest、StorageReadReuseTest、OfficialHolidayCsvTest。リモート実行とは分けて評価した。
- 製品経路52件、選定5件、DelegationShellIntegrationTest 242件、PlanShellExecutionTest 351件成功。8-A〜E、R56〜57・R93〜101、6 Backend（Rei Local、Plan HTTP、Codex App Server、Copilot SDK、Codex CLI、Claude Code）、旧経路を全体回帰に含む。旧 CodexExternalAgentExecutorTest 11件、ClaudeCodeReviewsTest 18件も成功。通常チャットや旧入口の切替なし。
- WSL2 Ubuntu-24.04 の正式セットは29分11.682秒。展開前後のクラス SHA-256 は `e6c6eb7023055b0a741845aa1a96e8a32c7fe10184ab83271957e77381ff83cf`。両 OS の review-ledger 112行（異なる値104種）は重複数込みで一致。implementation-ledger は root 2、Local 2、20 tokens、受領1、Git 2。revision-ledger は前記の案Bの値と一致。実モデルの処理時間や料金を示す値ではない。
- SQLite migration・復元と schedule / grant / dot の別 JVM 旧 writer は成功。schema 40 のまま。軽量 CLI は218件と6件。Maven package / verify、ArchUnit、Architecture Guard 5件、ArchitectureSourceReportTest、Spotless 全3,616ファイル（修正・キャッシュ省略とも0）、Checkstyle 0、SpotBugs 0・解析エラー0。CI 静的解析ゲートと静的解析・分割・性能集計の自己試験も成功。
- Native 設定の静的照合は main 292、test 16、commands 39、fields 86、records 15。Native バイナリの生成・動作と OS 強制隔離は未検証。Windows と WSL2 の比較に実環境の有効化判断は含めない。

## 再現

[初回の配備条件・全コマンド・3分割の再現手順](phase-08-f-verification.md#再現) と同じ JDK 25、検証済み Codex 0.162.1、Copilot 2.0.12 の固定ツリー、旧 writer 用 v36 / v37 / v39 / vc2 / vc3 を用意し、対象 SHA を切り出した専用 Worktree で実行する。旧 classes、解析キャッシュと XML を混ぜない。WSL2 はこのビルドのクラスを Linux 一時領域に展開する。下記の `$verifiedCopilotDirectory` と `$repo` は上記の配備条件に合わせる。

~~~powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\.github\ci\test-static-analysis-gate.ps1
.\scripts\test-check-test-partition.ps1
.\scripts\test-test-performance-report.ps1
python scripts/schedule-writers.py
python scripts/grant-writers.py 40
python scripts/dot-writers.py
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
git diff --check 121a0daa05325e65a345b6e8a37d3bc639d4e13f HEAD
git diff --exit-code a33c6d77604acc3329f7adf1909bd275af83c424 3d28944017afb9e609587059f8bca1a91d5e8dac -- . ':(exclude)docs/**'
~~~

## 初回 PR の時間超過と割当の再検証

[PR #714](https://github.com/mikoto2000/rei/pull/714) の初回先端 3d28944017afb9e609587059f8bca1a91d5e8dac の [Windows B](https://github.com/mikoto2000/rei/actions/runs/50466643029/job/155718160950) は windows-latest、Temurin 25、full で LocalStreamUsageTest 開始まで進み、Maven のプロセス期限1,200秒を超過した。記録済みの各試験に失敗・エラーはなく、全件が終わらず集計ジョブも失敗した。A は18分30秒、C は7分39秒で終了。新規クラスは既定で B に入り、ImplementationWorkflowTest の52件は196.1秒ですべて成功していた。他のクラスの実行時間にも変動があり、このクラスだけが原因とは断定しない。

割当の検証対象は 1b328e310eeee339ff7c59cb59376b1d3ebca358。初回先端からの変更は [A の全体リスト](../../../.github/ci/java-shard-a.txt) と [C の部分リスト](../../../.github/ci/java-shard-c.txt) に同じクラスを1行ずつ追加しただけ。A は全体リストから C を除き、B は全体リストを除き、C がこの52件を一度だけ実行する。製品・テスト・実行スクリプト・Skip・閾値・制限時間は変更していない。

分割検査の自己試験と上記の1,541 XML による再照合が成功。変更後のローカル割当は A 4,130、B 6,393、C 407、計10,930。割当漏れ・重複なし、想定 Skip 10、試験増減なし。全体回帰の実装 SHA と CI 割当の SHA を区別し、提出先端でリモートの全ジョブの成功を統合条件にする。

~~~powershell
git diff --exit-code a33c6d77604acc3329f7adf1909bd275af83c424 HEAD -- . ':(exclude)docs/**' ':(exclude).github/ci/java-shard-a.txt' ':(exclude).github/ci/java-shard-c.txt'
git diff --exit-code 1b328e310eeee339ff7c59cb59376b1d3ebca358 HEAD -- . ':(exclude)docs/**'
~~~

この割当と記録について独立再レビューで **GO 継続** を確認した。A 610 XML、B 928、C 3。対象クラスは C だけに含まれる。変更文書15件、相対リンク424件、見出し参照96件、未解決0。

## 自己レビューと独立再レビュー

自己レビューでは停止の受け付けと実停止、期限切れ後の読戻しと発行、モデル判断と基準の裏付け、旧版の照会と新しい権限を別々に追跡した。R103〜R106、F1〜F3、A2 と関連 CX、R61 と R62 の限定試験・比較、既存経路の非回帰、全体回帰・品質は限定範囲で PASS。R107 は [#713](https://github.com/mikoto2000/rei/issues/713) で追跡し、長期性能は未評価。

実装担当と別の担当者による最終独立再レビューは **GO**（信頼済み試験 Host・合成 repository 限定）。検証対象から 9869de525 と提出予定の記録まで文書だけであることを確認した。R103 の二重障害と pending の照合、R104 の権限剥奪と時計、R105 の個別根拠、R106 の版別所有・再承認を再点検。独立に再集計した Windows の1,541 XML、両 OS の台帳114行、旧 writer、静的解析、15文書の相対リンク422件と見出し参照96件に不一致・未解決なし。git diff --check も通過。判定を記録する文書を最後に追加した。PR の全必須ジョブ、通常の merge commit、提出ツリーと統合ツリーの一致、統合後 CI の結果は PR と統合報告で追跡する。

8-D 全体 PARTIAL、実 Runtime 追加開示と production Host 無効、実環境 NOT READY、旧機能同等性 PARTIAL、撤去 HOLD。[横断評価と Phase 9 への引き継ぎ](review-r103-r107.md#r107-と引き継ぎ)を別判断として残す。Phase 8 全体の最終評価は未実施。Phase 9 と 10-D〜F は未着手。

## 全コミット一覧

初回実装から CI 割当変更までの26件。末尾に本記録のコミット「docs(implementation): record PR timeout and verified Windows shard allocation」を加える。提出 HEAD とマージ SHA は PR の履歴に記録する。

~~~text
a897404df12ba2556e4ff402d25d8930c1ea4647 test(implementation): pin the legacy pre-merge worktree commit
eac0b5227ccba2242ff08fd6feedf1350cc64711 feat(delegation): validate explicit evaluation diversity and preserve omitted policy defaults
342c4da82822f7059f9784d575ccabedde17bb21 feat(implementation): bind single-purpose Local admission to the current checkpoint revision
783b7adf817e256ab98c2a61bcbb6cd8e73b72fc feat(implementation): preserve request lineage, verified review references and witnessed phase decisions
55a0e5b959d7d0c924adf12c9ce8928352a41e7e feat(implementation): pin synthetic Git identity and verify bounded detached replacements with a data-only recipe
d0b698df55274e66472f220460dbf19b1e0117f7 feat(implementation): seal Local child evidence and validate independent criterion assessments
518ecece1f2a4da59c3c506a95d2337b1eb732ee feat(implementation): connect manual Shell approval, Local proposal, fixed artifact, assessment and two witnessed Git decisions
e8cb71177d21965ec95acea85708a4860a07eb9f fix(implementation): fence the repository, pinned model and prior publication through recovery
b51225358ee3184e1c106063251566233e6e1da2 test(implementation): cover handoff, diversity, simultaneous receipt, partial restores and Git fault boundaries
7f192bc8dbb54d297b22a3f7f6a7c58b2b1dee0f test(implementation): fence in-flight cancellation, changed funding, stray worktrees and merge races
011e56704ac37e40b261a04727916ec74e261d16 Harden checkpoint binding, candidate snapshots and missing host diagnostics
edee6c602a21b9168bf45ba5b4b33c7b7e0ed9c6 Hold interrupted allocations and writes, verify every transition through publication
a7351680bba3a18c24657ef71fb8809e80a4d44c docs(implementation): document isolated operation, recovery and R62 cutover limits
3e3af82d82da44bef28781d767502357ddf4e35e docs(implementation): record Phase 8-F acceptance, regression and self-review
64a2020f45716c95b2bc3edff26e626c9d666ce6 test(implementation): reproduce interrupted stops, reversible expiry, unsupported verdict and reused revision owner
cdd9b096297841abbd6827da94dc0162b583b087 fix(implementation): fence owner stops independently of evidence and reconcile interrupted parent cancellation (R103)
e24935df0576b596e8cd79f1a08fec7fc8b59bf2 fix(implementation): make observed expiry and revocation terminal across approval replay (R104)
757633b89e36900c4211df1188d528c54515466a fix(implementation): require criterion-bound additions and distinguish literal checks from model judgments (R105)
0bf26149df667e3e477c49f5372a3ce683f32301 fix(implementation): require newly registered repository for explicit revision continuation (R106 B)
ad56e433d5f3f244e934a1f2cd313bc5ecb06d7f fix(implementation): keep partial stops and observed profile revocations closed (R103, R104)
e4f8e0d0952eb4b419733826ec051c61fbb694f3 fix(implementation): preserve original assessment digests and hold historical usage drift (R105, R106)
fde83fee81ee4fa7b93b86e606b6e74ab7fb3f06 fix(implementation): require durable stop acknowledgement and original parent intent on retry (R103)
a33c6d77604acc3329f7adf1909bd275af83c424 fix(implementation): report typed denial after persisting actor or configuration revocation
9869de525c90ae813dfdd8f499f64d7580402e55 docs(implementation): define partial stop, expiry, criterion evidence and revision B handoff (R103–R107)
3d28944017afb9e609587059f8bca1a91d5e8dac docs(implementation): record R103-R107 regression and independent review
1b328e310eeee339ff7c59cb59376b1d3ebca358 ci: assign the 52 isolated implementation workflow tests to Windows shard C
~~~

## 全変更ファイル一覧

開始時 main に対する49ファイル。本記録自身を含む。

~~~text
.github/ci/java-shard-a.txt
.github/ci/java-shard-c.txt
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
docs/agent-delegation-phase8/README.md
docs/agent-delegation-phase8/backend-capability-matrix.md
docs/agent-delegation-phase8/cli-and-tool-contract.md
docs/agent-delegation-phase8/implementation-briefs/phase-08-f.md
docs/agent-delegation-phase8/implementation-progress/README.md
docs/agent-delegation-phase8/implementation-progress/phase-08-f-verification.md
docs/agent-delegation-phase8/implementation-progress/phase-08-f.md
docs/agent-delegation-phase8/implementation-progress/review-r103-r107-verification.md
docs/agent-delegation-phase8/implementation-progress/review-r103-r107.md
docs/agent-delegation-phase8/implementation-roadmap.md
docs/agent-delegation-phase8/isolated-implementation-workflow-design.md
docs/agent-delegation-phase8/parent-host-contract.md
docs/agent-delegation-phase8/persistence-and-recovery.md
docs/agent-delegation-phase8/test-strategy.md
scripts/DelegationLinux.java
src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
src/main/java/dev/mikoto2000/rei/core/GitPatchInspector.java
src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java
src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java
src/main/java/dev/mikoto2000/rei/fixedreview/ReviewService.java
src/main/java/dev/mikoto2000/rei/implementation/Assessment.java
src/main/java/dev/mikoto2000/rei/implementation/Evidence.java
src/main/java/dev/mikoto2000/rei/implementation/ImplementationCommand.java
src/main/java/dev/mikoto2000/rei/implementation/ImplementationHistory.java
src/main/java/dev/mikoto2000/rei/implementation/ImplementationHost.java
src/main/java/dev/mikoto2000/rei/implementation/ImplementationService.java
src/main/java/dev/mikoto2000/rei/implementation/LocalAttempt.java
src/main/java/dev/mikoto2000/rei/implementation/ManagedGit.java
src/main/java/dev/mikoto2000/rei/implementation/Selection.java
src/main/java/dev/mikoto2000/rei/implementation/WorkArea.java
src/main/java/dev/mikoto2000/rei/storage/ImplementationLifetime.java
src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java
src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java
src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java
src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java
src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationDefinitions.java
src/main/java/dev/mikoto2000/rei/toolcontract/FixedPatchChecks.java
src/main/java/dev/mikoto2000/rei/toolcontract/ParentOrigin.java
src/test/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationServiceTest.java
src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java
src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java
src/test/java/dev/mikoto2000/rei/implementation/SelectionTest.java
src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigTest.java
src/test/java/dev/mikoto2000/rei/subagent/delegation/ImplementationLocal.java
~~~
