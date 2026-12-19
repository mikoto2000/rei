# Phase 8-F　受け入れ、全体検証、自己レビュー

[実装と操作](phase-08-f.md) · [受け入れ条件](../test-strategy.md) · [比較基準](review-r98-r102-verification.md)

## 基準と検証対象

開始時の `git fetch origin --prune` で origin/main は `121a0daa05325e65a345b6e8a37d3bc639d4e13f`。[PR #710](https://github.com/mikoto2000/rei/pull/710) 統合済み。承認 HEAD `11e930af975f0d8bce9e19741d6bb85f13e4aeac` と統合先は同じ tree `b79264966ac5bb14d940a40771e3cecfdf75e849`。前回の検証コード `af3d6a1673b7a1d05836795584057ef6060acfaf` から承認版までの差は文書2件。統合履歴、8-A〜E と R1〜R102 の包含、統合後の Java static analysis、Java regression、Client regression の成功を確認した。8-D 全体は PARTIAL、実 Runtime 追加開示は無効。

同じ origin/main から専用ブランチ `codex/agent-delegation-phase8-f` と `C:/Users/mikoto/.codex/worktrees/phase8-f/rei` を作成。元の main、未コミット変更と他の Worktree を変更していない。最終検証直前の fetch でも同一。コード・テスト・スクリプトの検証対象は `edee6c602a21b9168bf45ba5b4b33c7b7e0ed9c6`。以降は文書のみ。

## 反例と修正

- 旧提案、実装依頼、二 Adapter、IsolatedImplementationService を先に実行し、34件成功。旧経路が明示 merge 前に Worktree 内でコミット済みであることを固定した。新しい commit 事前承認をこの経路に依存させなかった。
- Policy の evaluation 節が未知キーで失敗する例から v1 を拡張。省略時の既存版を維持し、空の節、null、誤った値や弱い条件を拒否。独立性がない場合は異なるモデルでも不可。
- 再起動後に先行 commit の公開証跡だけを外すと merge が成功していた。期待する競合 6 に対し修正前は 0。repo 所有と先行公開の証跡を継続確認し、補完や再実行を禁止した。
- 実ファイル更新直後の PATCHED 追記を SQLite trigger で失敗させると、APPLYING に outcome がなかった。領域確保・適用の完了証拠がない場合は UNKNOWN とし、使用量と現物を保全する。正常系の全行照合、否定的評価と合わせ再試験3件成功。
- 検査処理の直接参照によるアーキテクチャ規則違反は FixedPatchChecks の注入と DB 所有者照合に変更。SpotBugs の初回10件はリストの不変コピー、接続元の扱い、未設定値の明示拒否で修正。除外追加なし。開発途中の診断試験を最終件数に加算しない。

## 受け入れと台帳

[製品試験](../../../src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java)は JUnit 一時領域、別の C と S、独立証跡、実 Git、明示した手動コマンドと Local Backend を使用。応答・登録は制御し、実モデル、実利用者の repo、実資格情報、外部課金、本番 DB は使用しない。[選定試験](../../../src/test/java/dev/mikoto2000/rei/implementation/SelectionTest.java)と既存の config / Shell / 旧サービスの試験を併用した。

| 対象 | 確認した内容 |
|---|---|
| F1・R56 | 空の目的、未承認、異なる digest、同一承認の再発行、他 Session、旧 revision、期限切れ、隔離不足、保護先、別 Worktree を拒否。実装開始前の取消で子ゼロ。範囲外の提案で旧本文を維持 |
| F2・R57 | test の失敗・中断、異なる成果、証拠の変更、否定的評価、評価後の権限変更では受領不可。CyclicBarrier で二つの受領が競合しても一件。却下後の評価照会で追加発行なし |
| F3 | 正常な二決定の後に source、target と二親を照合。claim 後の権限失効、object 後の相手 ref 移動、公開後の結果 INSERT 失敗と停止を注入。成功済みの場合だけ reconcile で補記、再配送で追加 ref 更新なし |
| A2・CX | 子開始前、評価の購読中、テスト開始後、Git の段階間で停止または障害。Clock、Latch、Barrier、独立 Connection と段階通知を使用。停止後の採用なし。既存 Caller の再配送・停止契約も既存試験を継続 |
| R61a | 主体・管理者の別名、権限不適格、読取専用でない候補を除外。人の受領で代替不可 |
| R61b | 三条件と SAME / DISTINCT / UNKNOWN、逆順の登録、単独の同一・不明候補、固定優先度を比較。required の証明不足で評価開始ゼロ |
| R61c | 設定・下限、失効と登録変更、実モデル fallback を検査。呼出し済みの10 tokens を残して評価を閉じる |
| R61d | 不利な評価、再選定の要求、同じ版の再配送、異なる artifact や評価 digest、ファイル変更を検査。追加予約なし |
| R62a | 提案・テスト・評価・人間受領・別々の Git 判断の連鎖。各操作の権限と結果を分けて照合 |
| R62b | 旧 Codex / Claude の各 Adapter と既存レビュー、実装済みの新しい Local 経路での課金原資変更拒否。購読や実 API の切替は行っていない |
| R62c | 他者の dirty と旧 claim の保全、未受領・未マージ時の拒否、C 片戻し、S 受付の変更、証跡欠損。実環境からのデータ移行と撤去は対象外 |
| R93〜R101 | 権限・停止と採用を分離。既存 Review の評価と受領、個別引用、提案、実 baseline を通す handoff を製品試験に接続。実装計画を作成しても未承認の実行はゼロ。単独仕様からの全経路試験と区別する |

正常ケースでは C の一つの id と rev=1 について REQUESTED から MERGED までの24行の順序と24個の独立証跡を直接照合する。保護本文を再読し、TESTED の digest、二回の検証ログ、評価入力・選定理由・結果版を突合する。S は相異なる子2件、各 local_reserved=1、local_calls=1、local_tokens=10、local_unknown=0、adopted=1、version=1。C の root 付き行2、受領1、commit / merge 各 claim 1と結果1。宣言 SHA、旧 receipt、既存の承認に依存しない。Git の実 ref と親 OID、専用所有証跡と公開証跡も照合する。

## 全体検証

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip | 前回比 | 所要時間 |
|---|---:|---:|---:|---:|---:|---:|---|
| Windows x64 Backend | 10,903 | 10,893 | 0 | 0 | 10 | +31 | Maven verify 約81分 |
| WSL2 Ubuntu-24.04 x64 関連 | 1,164 | 1,164 | 0 | 0 | 0 | +30 | JUnit 35分52.543秒 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 | ±0 | Maven verify 39.952秒 |

前回は順に約70分、27分18.450秒、29.331秒。並行実行、負荷と追加試験があり、差を F 単独の影響と断定しない。OS 間の件数は重なるので合算しない。追加の F 製品経路25件と選定5件は両 OS、旧経路の追加特性化1件は Windows。既存の設定・レビュー試験にも検査を追加した。

- Windows の Surefire XML 1,541件。A 4,130（±0、Skip 2）、B 6,418（+31、Skip 8）、C 355（±0、Skip 0）。割当漏れ・重複・想定外 Skip なし。既存の WslPlanAppServerProcessTest、DocumentRendererProcessTest、FileWriteBenchmarkTest 2件、ReadingEfficiencyBenchmarkTest 2件、StructuredHttpBenchmarkTest、AnswerGenerationIoBenchmarkTest、StorageReadReuseTest、OfficialHolidayCsvTest。リモート CI は起動していない。
- ImplementationWorkflowTest 25件（278.458秒）、SelectionTest 5件、DelegationConfigTest 10件、ParentActivationTest 52件、DelegationShellIntegrationTest 242件、PlanShellExecutionTest 351件、StorageMigrationCoordinatorTest 27件。旧 ImplementationRequestServiceTest 23件、IsolatedImplementationServiceTest 5件、二 Adapter 各1件、TextChangeSetTest 10件、LegacyReviewResumeTest 3件も成功。
- WSL2 は Windows と同じコンパイル結果を Linux 一時領域に展開。bundle と展開後の Classes SHA-256 は `9a23347f01914311d71bf655f3a02a2180c3ef16dbc1e12b0bc5506d606e6d8b`。両 OS の implementation-ledger は roots=2、local=2、tokens=20、accepted=1、git=2。review-ledger は各112行、異なる内容104種類で、重複回数を含めて一致。
- ArchUnit、Architecture Guard 5件、ArchitectureSourceReportTest、Maven package / verify 成功。Spotless 全3,615ファイル、修正必要0、キャッシュ省略0。Checkstyle 0、SpotBugs 0、解析エラー0、CI 静的解析ゲート成功。分割・解析・性能レポート検査スクリプトも成功。
- 別 JVM の schedule / grant / dot writer 試験成功。保持済み statement、旧 claim・観測・書込と再起動、Dot の旧 repo / MCP を拒否。36→37 の比較では raw 更新可、対象の36/37→40と39→40では raw 更新も拒否。旧 receipt・レビュー保持。S の開始・終了 schema は40。C への追加は implementation_events のみ。
- 軽量 CLI は rei-cli 218件と rei-launcher 6件。Native は既存設定の静的照合のみ（main 292、test 16、commands 39、fields 86、records 15）。新しい Host の実 Native 動作、Copilot の Native 対応を実証したものではない。
- 変更13文書の相対リンクと Markdown 見出し参照、`git diff --check`、検証コードと提出版の docs 以外の差分ゼロを確認。提出前の `git fetch origin --prune` でも origin/main は開始時と同一。

## 性能と責務

正常系の初回成功と同じ受付の再配送を、それぞれ CLI 呼出しから戻りまで測った。単位 ms、回帰中の各1標本。実装・評価は制御した Local 応答、test は使い捨てコピーの確保を含む。モデルの実推論時間やサービスの応答保証ではない。

| 操作 | Windows | WSL2 |
|---|---:|---:|
| 起票 / 計画 / 承認 | 91 / 693 / 742 | 82 / 105 / 73 |
| 領域確保・提案・反映 / 差分 | 3,459 / 270 | 1,152 / 122 |
| 二度の検証と成果固定 | 2,456 | 374 |
| 評価 / 同版照会 | 2,301 / 362 | 1,207 / 111 |
| 受領 | 605 | 202 |
| commit / 再配送 | 5,157 / 856 | 856 / 143 |
| merge / 再配送 | 6,050 / 1,175 | 831 / 156 |
| merge 後の状態と Git の照合 | 975 | 175 |
| 別試験で評価中に停止 | 348 | 225 |
| 正常系の保護本文合計（bytes） | 15,481 | 15,398 |

各 OS で同じ会計、同じ回数の採用と公開を確認した。保存量にはパスや identity の差を含む。Git 操作に伴うプロセス起動・検査の内訳は未分離。停止受付の時間には OS 異常終了時の回収を含まない。

追加の Windows 一回測定では同じ製品クラスを使用し、target の一時テストコピーに計測点を置いた。正常系と再起動の2件は成功し、全体回帰の件数には含めていない。

- 履歴24行と保護本文の再読・全証跡照合5回で合計1,223 ms。ParentBoot の close から再作成と公開済み commit の status まで1,777 ms。マシン再起動や媒体全体の復元時間ではない。
- C の Connection で setAutoCommit(false) から commit 終了まで80区間、平均13.743 ms、最小0.514 ms、最大127.322 ms。ファイルロックや親排他だけの占有時間とは区別する。
- 正常系の保護本文15,486 B。作業中のファイル長合計で C 147,456 B、data 配下589,063 B、proof 2,632 B、bare 1,504 B、work 129 B、検証コピー合計12 B。ログは保護本文に含む。ディスク割当量でも長期増分でもない。
- 既存の DAG #699、Scheduler #701、Windows CI #703、Dot #704、追加開示 #707、レビュー履歴 #709 と区別する。F 固有の後続計測は複数版の全履歴再読、repo 単位の排他・停止待ち、Git 子プロセス数、検証コピーと未統合成果の保全容量、媒体間の復元時間。履歴、領域、実行、選定、検証、Git を分離し、ImplementationService が判断の順序を管理する。長期負荷・多重配備は未検証。#706、#707、#709 を未解決のまま維持する。

## 再現

Windows x64、JDK 25、Git の SHA-256 repository 対応、WSL2 Ubuntu-24.04 x64。新しい出力先で旧クラス・XML・静的解析キャッシュを混ぜない。[前回の条件](review-r98-r102-verification.md)と[別 JVM 用旧版](phase-08-d-verification.md#作業基準と再現)に従い、v36、v37、v39、vc2、vc3 を用意する。検証済みの Windows Codex 0.162.1 は target/codex.exe、SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。$verifiedCopilotDirectory は 2.0.12 の native/win32-x64。

~~~powershell
git fetch origin --prune
git rev-parse HEAD origin/main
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
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
python scripts/schedule-writers.py
python scripts/grant-writers.py 40
python scripts/dot-writers.py
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
git diff --check origin/main HEAD
git diff --exit-code edee6c602a21b9168bf45ba5b4b33c7b7e0ed9c6 HEAD -- . ':(exclude)docs/**'
~~~

Windows の3分割は単一 verify の新規 XML を以下のように再分類する。リモートの3ジョブの実行結果とは区別する。前回同様、明示的に有効にした Windows 試験に限りローカル照合用の想定 Skip から外す。CI の一覧・Skip 定義を変更しない。

~~~powershell
$ErrorActionPreference='Stop'
$root=Join-Path (Resolve-Path target) ('ci-check-'+[guid]::NewGuid())
New-Item -ItemType Directory -Path "$root/A","$root/B","$root/C" | Out-Null
$orig=Get-Content .github/ci/java-shard-a.txt
$sub=Get-Content .github/ci/java-shard-c.txt
foreach($file in Get-ChildItem target/surefire-reports -Filter 'TEST-*.xml') {
    $name=($file.BaseName.Substring(5).Split('$')[0].Replace('.','/')+'.java')
    $part=if($sub -ccontains $name){'C'}elseif($orig -ccontains $name){'A'}else{'B'}
    Copy-Item -LiteralPath $file.FullName -Destination "$root/$part/" -ErrorAction Stop
}
$localSkips=@(Get-Content config/test-expected-skips.json -Raw|ConvertFrom-Json|Where-Object {$_.Suite -notmatch '\.(WindowsPlanAppServerProcessTest|CopilotManagementTest)$'})
if($localSkips.Count -ne 10){throw 'Local count'}
$localSkips|ConvertTo-Json -AsArray | Set-Content -LiteralPath "$root/local-skips.json"
./scripts/check-test-partition.ps1 -ShardA "$root/A" -ShardB "$root/B" -ShardC "$root/C" -ShardList .github/ci/java-shard-a.txt -ShardCList .github/ci/java-shard-c.txt -ExpectedSkips "$root/local-skips.json"
~~~

## 自己レビューと判定

| 項目 | 判定と境界 |
|---|---|
| 開始条件・承認済み成果、既存実装 Characterization | PASS。旧処理と新しい判断の境界を固定 |
| Review 起点の依頼、正規依頼、仕様・revision・計画、実行承認 | PASS。証拠だけを引き継ぎ、未承認の実行を拒否 |
| root Activation、durable admission、R56・R57、予算・会計・UNKNOWN | PASS。Local の二つの目的別受付。旧購読や外部の新規枠を使わない |
| 隔離作業領域、Rei Local 提案、Host 検査・適用 | PASS。専用合成領域の一件限定。OS の強制隔離は UNVERIFIED |
| 固定 recipe、artifact、P8-U1=C、R61a〜d、人間受領・却下 | PASS。機械検査、別の実効主体と別 Run の評価、本人の判断を分離。実主体の証明は試験登録に限る |
| 個別 commit、個別 merge、Git 照合、停止・再配送・復元 | PASS。専用 ref のみ。未公開・不明時は保持。全媒体の同時喪失からの復旧は保証しない |
| R93〜R101 継承、永続化・migration、F1〜F3・A2・関連 CX | PASS。既存の停止、会計、現在性の回帰と片側障害を含む |
| 旧実装、既存六 Backend、8-A〜E 非回帰、全体品質 | PASS。テスト対象の契約。実課金・外部 Runtime の実効性確認は含まない |
| R62a〜c | 限定経路と旧経路維持の試験・比較は PASS。実際の利用者別の移行は未検証 |
| 8-F 限定実装 | PASS。独立レビューへの提出 GO。追加の利用者判断なし |
| 実配備・旧機能同等性・旧経路撤去 | NOT READY / PARTIAL / HOLD |
| 8-D 全体・実 Runtime 追加開示 | PARTIAL / 無効 |
| Phase 9・10-D〜F | 未着手。開発成果の push、PR、main 統合なし |

Phase 8 全体の最終合格は保留する。A〜C の親と各 Caller、D の限定開示、E の固定資料、F の別用途の判断が併存しても、D の実 Runtime の制御・隔離は未証明。F は独立レビュー前で、合成一件の受領は既存環境の切替を許可しない。全体の再評価には Caller の組合せ、同一原資の競合、停止と復元、実効隔離、旧経路との同等性を含める。必要な後続条件は[経路別比較](phase-08-f.md#r62-の経路別比較)を参照。

## 全コミット一覧

基準から順に14件。最後の文書コミットは自己参照を避けて件名を記し、SHA は提出報告に記載する。

~~~text
a897404df test(implementation): pin the legacy pre-merge worktree commit
eac0b5227 feat(delegation): validate explicit evaluation diversity and preserve omitted policy defaults
342c4da82 feat(implementation): bind single-purpose Local admission to the current checkpoint revision
783b7adf8 feat(implementation): preserve request lineage, verified review references and witnessed phase decisions
55a0e5b95 feat(implementation): pin synthetic Git identity and verify bounded detached replacements with a data-only recipe
d0b698df5 feat(implementation): seal Local child evidence and validate independent criterion assessments
518ecece1 feat(implementation): connect manual Shell approval, Local proposal, fixed artifact, assessment and two witnessed Git decisions
e8cb71177 fix(implementation): fence the repository, pinned model and prior publication through recovery
b51225358 test(implementation): cover handoff, diversity, simultaneous receipt, partial restores and Git fault boundaries
7f192bc8d test(implementation): fence in-flight cancellation, changed funding, stray worktrees and merge races
011e56704 Harden checkpoint binding, candidate snapshots and missing host diagnostics
edee6c602 Hold interrupted allocations and writes, verify every transition through publication
a7351680b docs(implementation): document isolated operation, recovery and R62 cutover limits
HEAD docs(implementation): record Phase 8-F acceptance, regression and self-review
~~~

## 全変更ファイル一覧

実装・試験・スクリプト30件、文書13件。基準は origin/main。

~~~text
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
docs/agent-delegation-phase8/README.md
docs/agent-delegation-phase8/backend-capability-matrix.md
docs/agent-delegation-phase8/cli-and-tool-contract.md
docs/agent-delegation-phase8/implementation-briefs/phase-08-f.md
docs/agent-delegation-phase8/implementation-progress/README.md
docs/agent-delegation-phase8/implementation-progress/phase-08-f-verification.md
docs/agent-delegation-phase8/implementation-progress/phase-08-f.md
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
src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java
src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java
src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java
src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java
src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationDefinitions.java
src/main/java/dev/mikoto2000/rei/toolcontract/FixedPatchChecks.java
src/test/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationServiceTest.java
src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java
src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java
src/test/java/dev/mikoto2000/rei/implementation/SelectionTest.java
src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigTest.java
src/test/java/dev/mikoto2000/rei/subagent/delegation/ImplementationLocal.java
~~~
