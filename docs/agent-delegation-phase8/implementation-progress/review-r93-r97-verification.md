# Phase 8-D　R93〜R97 検証記録

[判断と保存順序](review-r93-r97.md)・[初回検証の記録](phase-08-d-verification.md)・[進捗](README.md)

## 基準

- 開始時に `git fetch origin --prune`。origin/main は `6370c4672be1cf152cfbd7b54124d2d120efcabf`。指定値との追加差分なし。#705 までの 8-A〜C と R92 以前を祖先に含む。初回の検証対象 `134ec6f6c168e59713d19b1acebf64549d4d9895` からリモートの 8-D 先端 `2288481afa0236f715dd0e977187b29cf782344f` までは文書 15 ファイルのみ（+321 / -3）。
- 上記の先端で専用の `codex/agent-delegation-review-r93-r97` を作成。Worktree は `C:\Users\mikoto\.codex\worktrees\review-r93-r97\rei`。元の main と初回の作業ツリーは開始時 clean。利用者の既存ツリーは変更しない。
- 製品コード・Java 試験の最終変更は `0f22d52b1b4ea135f7f314d1916872ad552dcdc1`。CI スクリプトを含む最終検証対象は `20950bf23fa300555ac1cd77807df48412bbed7c`。以降の提出用差分は文書に限定する。PR とマージ後の SHA、CI、文書自身を含む最終コミットは PR 履歴と提出報告で照合する。

## 反例と修正

最初に P/D 既存 64、HostToolRequest 14、HostDisclosure 1、PlanAppServerRpc 22、ManagedAppServerTurn 3 の計 104 件を実行し成功（約 7 分 15 秒）。初回実装や既存テストの前提を固定してから反例を追加した。

| 段階 | 修正前の観測と対応 |
|---|---|
| 初回 | 新規 25 件中 5 成功、18 失敗、2 エラー。forge で未確認 D を終端に変更しても復元を通過した。保護結果と採用参照を取り違えた診断で例外を再現。短縮後の再緩和でも書き込みが発生。署名対象の拡大、照合状態の分離、期限最小値、RPC 世代の拘束を追加 |
| 保存順序 | SQL の曖昧な列名、trigger を含む変更行数の扱い、試験での障害点を修正。commit の直前に故障させるため、独立ファイルを作成した後で S の記録を拒否する trigger に固定。成果・承認・原資・停止版・応答破損と採用直前の保護本文破損を追加。関連 139 件成功。初回の SpotBugs は 4 件（null 2、SQL 定数、内部参照）を検出。修正して 0 件。除外・閾値の変更なし |
| 初回独立判定 NO GO | D 発行前の SQLite バックアップ復元で曝露が 2→1。旧版の小計を表示し得た。同じ boot では切戻しを許した。別の起動世代を使う試験は偽陽性だった。停止の独立証跡、managed、承認 target、経路種別、診断値、元の lease 以外の観測、COVERAGE 消失、別スレッドでの失効、poll と bind 間および証明前の世代交代を含め、9+3 件で失敗後に成功。旧経路へ移る transaction 内で再照合する |
| 追加の独立確認 | 停止完了証跡だけの欠損を追加。所有行ごと失った場合、両方が TERMINAL に変わった。修正後は 0 件。Host の三表をまとめて失った場合の切戻し、待機禁止・絶対期限消失の一時観測も 4 件失敗後に関連 9 件成功。過程でレビュー実行が途中終了したため、完了した静的レビューで改めて判定した |
| 物理送信直前 NO GO | 23c845d87 では thread/start で正の予約証跡または op-* を失った後にも turn/start が届いた。また WSL2 の中間記録と初回の照合で lease、lease-drift、no-slot の停止後小計 17 の欠落を検出。5 件の失敗を確認し、実送信の直前に履歴と lease を再検査、元の実行個体の観測だけを証跡に追記。関連 12 件が成功 |

中間の Windows 全体試験は新たな指摘を反映するため fa539173b で 1,475 件、23c845d87 で 738 件の完了時点（いずれも失敗・エラー 0）で中断した。コンパイル中に先行させた個別テストのクラスパス不足もコンパイル完了後に再試行した。ba4a70609 の Windows 10,795 件（既存 Skip 10、失敗・エラー 0）、WSL2 1,059 件と軽量 CLI 224 件の後、SpotBugs が SourceDisclosure.rights の RuntimeException 再送出を 1 件検出した。失敗時に finally で当該世代を閉じる形にし、新しい SHA で全検証をやり直した。途中版の値を下記の最終回帰に合算しない。

## 自己レビューと独立再レビュー

実際の発行点から S の transaction、元の親、承認、lease、独立ファイルまで逆に照合した。取り消し後の再取得、別の Caller への投影、上限の再拡張、途中確認だけでの送信、停止後の二重消費を許さないことを確認した。P の送信、D の送信、証拠保存、採用を別々の確定点に分け、保護保存の失敗を成功として扱わない。診断は改変時にも固定本文を出さない。schema 40 の既存列を使い、旧履歴を自動生成しない。初回から残る課題は [#706](https://github.com/mikoto2000/rei/issues/706) と [#707](https://github.com/mikoto2000/rei/issues/707) に分けた。

**独立静的再レビューは ba4a70609 に対して限定統合 GO**。P の物理送信前に正負の履歴と op-*、lease を照合し、欠損後の初回送信と再試行が 0 件になること、停止後の観測から権限や終端を復元しないことを確認。待機上限、元の配送世代、既定無効、no-tools 分離にも残る統合阻害事項は認めなかった。差分が rights のみの 0f22d52b1 でも再度 **GO**。全ての検査を通った場合だけ続行でき、例外を隠さず、失効した待機時間や権限を回復しないことを確認した。独立担当はコードと試験の静的照合のみ。実行結果は下記で別に判定する。

## 再現手順

[初回の検証環境と旧版の作成手順](phase-08-d-verification.md#作業基準と再現) を使用。Windows x64、JDK 25、検証済みの Codex 0.162.1 と Copilot SDK Runtime 2.0.12 の Windows x64 展開物を準備する。Codex の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。古い class、test-classes、Surefire XML を除外して検証した。外部推論、実資格情報、課金、本番 DB は使用しない。以下の対象絞り込みは診断用。集計は全体 verify を使用した。

~~~powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -Pfull '-Dtest=HostToolRequestTest,HostDisclosureTest,PlanAppServerRpcTest,ManagedAppServerTurnTest,PlanShellExecutionTest#oneFixedSource+sourceStops+sourceAccounting+sourceReview' test
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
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
git diff --check 6370c4672be1cf152cfbd7b54124d2d120efcabf HEAD
./scripts/test-test-performance-report.ps1
./scripts/test-check-test-partition.ps1
git diff --exit-code 0f22d52b1b4ea135f7f314d1916872ad552dcdc1 20950bf23fa300555ac1cd77807df48412bbed7c -- src pom.xml terminal
git diff --exit-code 20950bf23fa300555ac1cd77807df48412bbed7c HEAD -- . ':(exclude)docs/**'
~~~

## 最終回帰

以下は製品コードと Java 試験を確定した 0f22d52b1 の実測値。続く CI の分割で変更したファイルと確認結果は [Windows CI](#windows-ci) を参照。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip | 時間 |
|---|---:|---:|---:|---:|---:|---|
| Windows Backend | 10,795 | 10,785 | 0 | 0 | 10 | verify 56 分 55 秒 |
| WSL2 Ubuntu-24.04 Linux x64 | 1,059 | 1,059 | 0 | 0 | 0 | JUnit 20 分 21.889 秒 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 | verify 27.612 秒 |

- Windows 初回の 0f22d52b1 は約 71 分、10,795 件中 10,784 成功・失敗 0・エラー 1・Skip 10。変更対象外の VoiceHealthLifecycleTest.resumeGapStopsEvenWhenAsrFinishesBeforeNextCaptureFrame（171 行）で 3 秒後に FAILED を期待し LISTENING を観測した。capture 側の時刻記録と fixture の時計変更の順序が考えられるが原因未確定。同じ class の単独実行を 5 回（計 20 件）と同一 SHA・設定の全体再実行を行い成功。待機時間、対象、assertion と Skip は変えていない。
- Windows Surefire XML 1,537 ファイル、軽量 CLI 39 ファイル（218 + 6）と照合。増分は Windows、WSL2 とも sourceReview の 55 件。Skip は REI_TEST_WSL_CODEX、PlantUML jar、holiday.csv の未指定各 1 と明示実行の計測 7（FileWrite 2、ReadingEfficiency 2、StructuredHttp、AnswerGenerationIo、StorageReadReuse）。
- Maven package / verify、ArchUnit を含む architecture 7、Spotless 3,589 Java ファイル（修正必要 0）、Checkstyle、SpotBugs、CI の static-analysis-gate.ps1 成功。両解析の指摘 0。Native 設定は main 292、test 16、commands 39、fields 86、records 15 の静的照合のみ。Native バイナリ・本番配備を認定しない。
- 旧 JVM の Schedule / Grant / Dot writer 検査が成功。36→37 の比較対照と 36・37・C3・39 から現行版への更新を区別。現行版で旧 repo、MCP、保持済み statement、直接 DML を拒否。既存記録は保全。StorageMigrationCoordinator 27、ParentActivation 52、GrantBook 67、SqliteDelegationLedger 14、SqlitePlanDispatchOwnership 6。追加 migration なし。
- DelegationShellIntegrationTest 242（806.6 秒）、PlanShellExecutionTest 289（969.2 秒）。後者に一件開示 13、停止 19、会計 32、今回 55。HostToolRequest 14、HostDisclosure 1、PlanAppServerRpc 22、ManagedAppServerTurn 3。8-A・B・C の親、Grant、Goal、DAG、予定発火、Dot と既存 CLI・MCP の回帰が成功。
- 既存六 Backend と no-tools に新しい選択元を公開しない。通常チャットを含む全体回帰で SubAgentRunner 38、PlanHttpOperation 1、ManagedPlanPreparation 3、既存 App Server 15、Copilot 29、Codex CLI 27、Claude Code 31 の主な製品試験を確認。
- R93〜R96 と制御 RPC による限定製品経路は PASS。R97 は追跡課題を登録済み。実 Runtime の追加開示は無効、8-D 全体 PARTIAL、実環境 NOT READY。8-E は統合後、固定一件から着手可能。後続実装は行っていない。

文書検査は Phase 8 配下と Phase 9・10 の依頼書、Live 設計の計 61 文書を対象に相対リンク 1,186 件、うち見出し 210 件を照合し、欠損 0。初回検証記録を維持し、提出前に git diff --check と検証 SHA 以降の文書外差分を確認する。

## 担保する範囲

| 条件 | 検証した組合せ |
|---|---|
| D1、D2 | HostToolRequest の型・相関、要求・実行・開示・発行の分離、human、pre、no-disclosure、changed-frame、wrong-viewer、refuse。元資料変更後も固定した frame を本人が別クライアントで確認 |
| D3、A2 | receipt-fail、terminal-fail、rollback-effect / adopt、effect-lost / owner、audit-prefix、停止・期限・再配送。親停止、失効、停止先行時に通常成果として採用しない |
| R59a | limit、no-request、strict、no-wait は計画拒否で初回送信 0。追加で p-proof / p-issued は既に P の claim があるが turn/start は初回・再試行とも 0。repeat、receive-again で D を重複消費しない |
| R59b、R59c | claim-stop、after-stop、disconnect、only-p、only-d、neither、bad-subtotal、no-tokens。消費と曝露、turn 累積と D の内数を分離 |
| R60a〜c | while-waiting、late、new-actor、same-id、lease、rollback-clock に加えて time-*、peek-*、rpc-*。制御時計と応答待機点を使用。10 秒直前を許し、期限ちょうどと直後は拒否。承認待機だけを過ぎた送信後の正当な終端は受け取る。EOF 後は poll も interrupt も禁止 |

## 台帳の直接照合

`SourceFixture.verifyEffects` は Shell 実行後の S から、root、Attempt、ordinal ごとの Operation、保護参照、元の決定、書込意図、累積使用量、内数、COVERAGE、検証済み結果、停止版、状態証跡数を読み取る。CLI の usage と再実行拒否後の exposure も比較する。P の実送信を拒否した 2 件は再試行時の wire 0 件も確認した。

- 表は各実行の直後。audit-* と forge による実行後の障害注入はこの後に行う。全行で元の root は CLOSED、停止版 1。Grant debit 0、追加の再消費なし。T は TERMINAL、? は POSSIBLE、– は未発行またはデータなし。枠は claim した保守的件数。固定・決定は保存された参照の有無、承認は APPROVED 到達、書込意図は WRITING、戻りは WRITTEN、受領は ACCEPTED。REFUSED は submit 内の明確な未送信で、引渡し意図があっても物理送信はない。
- 小計は観測済みの累積、内数はそのうち D に帰属する量。全ケースで確定値 null、unknownUsage 1。欠損時は 0 と扱わない。効果証明は COVERAGE 行の有無で、片側だけの証明もある。保護参照は各結果の存在、採用は P の検証済み参照。照合 M は MATCHED、I は INCONSISTENT。独立像数は負の連番で S に残る件数。effect-owner では所有行ごと失っても外部証跡から 2 枠と 70 を保全した。
- 実行後に確認した破損は forge、audit-result / validated / frame / raw-frame / digest / missing-op / state / state-tail / history / coverage / usage / approval / binding / payer / root / stop / pending / done / witness / replace / managed / display / prefix / disguise / tables / all。内容照合は INCONSISTENT、曝露は 2、本人の成果本文なし、rollback と再起動時の再開を拒否。無関係な Session・principal は参照不可。boot がないときは UNVERIFIED。audit-closed は正当な停止後の履歴照合、audit-loose は元の実行個体以外の観測拒否と正当な切戻しの対照群。

| 試験 | S の Attempt | P/D | 枠 | 固定/決定/承認 | 書込意図/戻り/受領 | 通信 | 小計/内数 | 保護参照 P/D | 効果証明 | 採用 | 曝露 | 照合 | 独立像数 |
|---|---|---|---:|---|---|---|---|---|---:|---:|---:|---|---:|
| after-stop | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/0 | SUBMITTED | 70/– | 0/0 | 0 | 0 | 2 | M | 13 |
| approval-lost | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| audit-all | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-approval | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-binding | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-closed | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-coverage | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-digest | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-disguise | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-display | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-done | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-frame | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-history | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-loose | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-managed | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-missing-op | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-payer | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-pending | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-prefix | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-raw-frame | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-replace | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-result | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-root | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-state | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-state-tail | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-stop | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-tables | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-usage | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-validated | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| audit-witness | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| bad-subtotal | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/– | 0/0 | 0 | 0 | 2 | M | 14 |
| changed-frame | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 11 |
| channel | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| claim-lost | UNKNOWN | ?/? | 2 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 2 | M | 12 |
| claim-stop | UNKNOWN | ?/? | 2 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 2 | M | 12 |
| clock-edge | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| denied-issue | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| denied-request | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| disconnect | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/0 | SUBMITTED | 不明/– | 0/0 | 0 | 0 | 2 | M | 9 |
| duplicate-key | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| effect-lost | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | UNKNOWN | 70/30 | 0/0 | 0 | 0 | 2 | I | 14 |
| effect-owner | UNKNOWN | ?/? | 2 | 0/0/– | 0/–/– | UNKNOWN | 70/– | 0/0 | 0 | 0 | 2 | I | 0 |
| expired | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| foreign-turn | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| forge | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 0/0 | 1 | 0 | 2 | M | 14 |
| frame-fail | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| human | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| invalid | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| late | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| lease | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 8 |
| lease-drift | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 8 |
| lost | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 不明/– | 0/0 | 0 | 0 | 1 | M | 8 |
| neither | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 0/0 | 1 | 0 | 2 | M | 14 |
| new-actor | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| new-boot | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| new-model | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| no-disclosure | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| no-slot | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 8 |
| no-tokens | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 不明/– | 1/1 | 1 | 1 | 0 | M | 13 |
| only-d | UNKNOWN | ?/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 0/1 | 1 | 0 | 1 | M | 15 |
| only-p | UNKNOWN | T/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/0 | 1 | 0 | 1 | M | 14 |
| oversize | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| p-issued | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | UNKNOWN | 不明/– | 0/0 | 0 | 0 | 1 | I | 7 |
| p-proof | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | UNKNOWN | 不明/– | 0/0 | 0 | 0 | 1 | I | 7 |
| parent-stop | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| peek-absent | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| peek-expired | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| peek-wall | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| peek-zero | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| pending-exit | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| pre | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| pre-missing | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| pre-stop | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| prior-adopt | STOPPED | T/T | 2 | 1/1/1 | 1/1/1 | UNKNOWN | 70/30 | 1/1 | 1 | 0 | 2 | I | 15 |
| prior-write | UNKNOWN | ?/? | 2 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 2 | I | 12 |
| proof-missing | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 11 |
| receipt-fail | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| receive-again | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| refuse | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| repeat | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| restore | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 11 |
| revoke | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| revoke-p | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| rollback | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 1 | I | 11 |
| rollback-adopt | STOPPED | T/T | 2 | 1/1/1 | 1/1/1 | UNKNOWN | 70/30 | 1/1 | 1 | 0 | 2 | I | 14 |
| rollback-clock | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| rollback-effect | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | UNKNOWN | 70/30 | 0/0 | 1 | 0 | 2 | I | 12 |
| rpc-bind | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| rpc-call | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| rpc-cut | UNKNOWN | ?/? | 2 | 1/1/1 | 1/0/0 | UNKNOWN | 不明/– | 0/0 | 0 | 0 | 2 | M | 9 |
| rpc-gone | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| rpc-proof | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/– | 0/0 | 0 | 0 | 2 | M | 14 |
| rpc-recycle | UNKNOWN | ?/? | 2 | 1/1/1 | 1/0/0 | REFUSED | 17/– | 0/0 | 0 | 0 | 2 | M | 12 |
| rpc-thread | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| rpc-throw | UNKNOWN | ?/? | 2 | 1/1/1 | 1/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 2 | M | 12 |
| rpc-vanish | UNKNOWN | ?/? | 2 | 1/1/1 | 1/0/0 | REFUSED | 不明/– | 0/0 | 0 | 0 | 2 | M | 9 |
| same-id | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| shrink | UNKNOWN | ?/– | 1 | 1/1/1 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| store-fail | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| swapped | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| terminal-fail | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/– | 0/0 | 0 | 0 | 2 | M | 12 |
| time-again | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| time-edge | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| time-many | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| time-response | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| time-wall | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| time-write | UNKNOWN | ?/? | 2 | 1/1/1 | 0/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 2 | M | 12 |
| timed | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| tool-after | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/0 | SUBMITTED | 70/– | 0/0 | 0 | 0 | 2 | M | 13 |
| turn-end | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 不明/– | 0/0 | 0 | 0 | 1 | M | 10 |
| unauthorized | UNKNOWN | ?/– | 1 | 0/0/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |
| usage-fail | UNKNOWN | ?/? | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 不明/– | 0/0 | 0 | 0 | 2 | M | 10 |
| while-waiting | COMPLETE | T/T | 2 | 1/1/1 | 1/1/1 | SUBMITTED | 70/30 | 1/1 | 1 | 1 | 0 | M | 15 |
| written-lost | UNKNOWN | ?/? | 2 | 1/1/1 | 1/0/0 | UNKNOWN | 17/– | 0/0 | 0 | 0 | 2 | M | 12 |
| wrong-viewer | UNKNOWN | ?/– | 1 | 1/1/0 | 0/0/0 | NOT_CLAIMED | 17/– | 0/0 | 0 | 0 | 1 | M | 11 |

### 初回との差分

両 OS とも実行時の制御ケースは 64→119。計画で拒否した 4 件を除き、usage-source と effects-source を 115 件ずつ突合した。正規化した診断値（実行ごとに異なる Attempt、requestKey、frameDigest、決定・Operation の ID、絶対待機時刻を除く）と SQL からの 15 項目は Windows / WSL2 間で差分 0。digest の個別一致は同一実行の保護本文に対して検査する。人間承認時の固定 frame は両 OS とも初回と同じ 340 B。試験中の S 本体は Windows 528,384→536,576 B、WSL2 527,360→536,576 B。履歴が増えた場合のサイズや性能はこの一件の値から推定しない。

初回の両 OS に共通する 60 件は小計、確定値の不明、消費と曝露に差がない。written-lost の末尾は CLAIMED から WRITING に変更。changed-frame、lease、lease-drift、no-slot、rollback、proof-missing、restore は不整合時に未送信を断定せず NOT_CLAIMED から UNKNOWN に変更した。その他の共通項目は一致。追加情報は evidence、writeAttempts、不整合時に照合できた独立小計・件数。表の I 行の表示は実行権や採用根拠にならない。

## Windows CI

[PR #708 の最初の Java 回帰](https://github.com/mikoto2000/rei/actions/runs/50293742921) は fe94969a3 で Windows B が 6,372 件（Skip 11）、POSIX も成功した。A は次のとおり。完了件数は進捗の重複行を除外した 460 スイート分で、途中の PlanShellExecutionTest は合算していない。

| A の実行 | 合計 | 成功 | 失敗 | エラー | Skip | 上限 | 直前の DelegationShellIntegrationTest |
|---|---:|---:|---:|---:|---:|---:|---:|
| [初回](https://github.com/mikoto2000/rei/actions/runs/50293742921/job/155130120711) | 3,293 | 3,291 | 0 | 0 | 2 | 1,200 秒 | 562.7 秒 |
| [同じ SHA・条件の再実行](https://github.com/mikoto2000/rei/actions/runs/50293742921/job/155143485436) | 3,293 | 3,291 | 0 | 0 | 2 | 1,200 秒 | 516.1 秒 |

[基準 main の A](https://github.com/mikoto2000/rei/actions/runs/50072580006/job/154388895053) でも 19 分 47 秒を要した。委譲 Shell の 242 件は当時 377 秒、同じジョブの PlanShellExecutionTest は 170 件から今回 289 件に増えた。PaperProcessingTest も 57〜245 秒と変動する。個々の環境差の原因は断定できないが、二度とも長い製品試験を直列に置いた A の全体期限に達した。未完了部分を成功とみなさず、同じ再実行の繰り返しを止めた。

20950bf23 で [元の A 一覧](../../../.github/ci/java-shard-a.txt) 612 クラスを A 610 と [C 2](../../../.github/ci/java-shard-c.txt) に分けた。B は従来の補集合。マトリクス全体、POSIX、集計の全成功を要求する。各ジョブの期限、対象、期待 Skip 一覧、既存の解析と検査は維持した。C の欠落、対象外クラス、A や B との重複、Skip 欠落と理由の変更を拒否する試験を追加。既存のレポート検査と分割検査に成功。Windows 全体 XML の再配分で A 4,130、B 6,372、C 293 の 10,795 件、重複と未割当 0。ローカルは明示した Windows の実行体で 3 件多く実行するため、再配分の確認にはローカル用の期待 Skip 10 件を使用した。CI は従来の 13 件の ID と理由を照合する。

独立担当が 20950bf23 を再度静的に確認し、限定統合 GO。src と pom.xml が同一、C の分離による検査の緩和なし。B は引き続き Surefire の既定検出に依存する。分割後の実行件数、同じ実装と変更後のスクリプトに対する全再検証の所要時間は [PR #708](https://github.com/mikoto2000/rei/pull/708) と最終報告に記録する。

## Git の内訳

初回実装から最終検証対象までを古い順に記載。後続の文書コミット自身は PR の Commits を参照。差分一覧は基準 main に対する初回実装・レビュー対応・この検証記録を含む。

~~~text
1c32e952b 既存 no-tools の拒否を固定し採用版の実プロセスを loopback で検査する
97123846b 限定開示と元枠の保存を schema 40 に追加し schema 39 以前の writer を拒否する
f4a7dd1c5 固定資料一件の厳格な要求型と RPC id を保持した応答 frame を定義する
890fc2a54 元の親・lease・独立証跡に同一 turn の限定要求と二枠目の claim を束縛する
9fea4e65d 専用 channel にだけ一件を宣言し要求の再配送と応答の受領を相関する
635de34ca 単発決定の固定計画から本文を分離し承認済み一件の応答を元の要求へ返す
3dcb27f48 固定応答の追加人間決定と親停止・期限による閲覧終了を検証する
5d5ff8ad2 親停止・失効・RPC 喪失時に発行を閉じ後着使用量を有限に受領する
8591f8cbe 固定版で重複要求・不正引数・標準入力切断を追加観測する
72b232810 ターン小計と効果別曝露を分離し独立証跡・片側復元・障害を照合する
aed2958cc 元 channel の EOF 後は停止要求を含む書込みと観測を終了する
134ec6f6c 事前決定を予約前に照合し待機中の枠・lease・主体と応答 digest を固定する
4e809eb0e 8-D の限定開示・実機の未証明条件・会計照合と最終検証を記録する
2288481af 提出記録に文書コミットを含めて変更一覧と行数を照合する
132a68c93 R93〜R96 追加開示の片側復元・失効・通信障害の反例を製品経路に追加
202081dfa R93 操作ごとの終端・採用・観測を独立証跡に束縛し書込意図を保全
32c22c0df R94 配送・診断で現在の証跡を照合し追加開示成果の二次投影を閉鎖
d7972737f R95 R96 待機期限を縮小し同一接続の一回限りの応答先で最終検査
1fc05380c 独立レビュー反例を再現する DB 復元・同一 boot 切戻し・期限と RPC 世代の試験を追加
84b47052c R93 R94 DB 片側復元時の消費を保全し所有行欠損時の終端確定と切戻しを拒否
5256a8ddf R95 別スレッドの閲覧で確認した期限切れも同じ世代では復活させない
766837e7f R96 受信時の世代を応答・効果別終端と使用量の照合まで固定
fa539173b 停止証跡と Host 所有行の欠損・効果別終端を SQLite から直接検証
5944f3b88 R93 R95 専用枠の欠損と待機無効化の観測を回帰に追加
40d48e8b7 R93 専用枠を失った原資を通常経路へ戻さない
23c845d87 R95 待機禁止と有効期限の喪失も当該世代の権限を閉じる
6ae7cbbc2 R93 R94 初回実送信前の証跡喪失と停止後の遅着小計を再現
ba4a70609 R93 R94 初回送信まで証跡を再検査し照合不能時も元の観測を保全
0f22d52b1 R95 閲覧時の権限確認に失敗した世代を finally で閉じる
fe94969a3 R93〜R97 限定統合の判断、反例と検証結果、後続の有効化条件を記録
20950bf23 Windows 全件回帰の長い製品試験を別ジョブに分けて全クラスと Skip を照合する
~~~

~~~text
M	.github/ci/full-test.ps1
A	.github/ci/java-shard-c.txt
M	.github/workflows/java.yml
M	DEVELOP.md
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-10.md
M	docs/agent-delegation-phase1/phase1-f/live-and-copilot.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/host-tool-and-disclosure-design-r37.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-d.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-e.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-d-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-d.md
A	docs/agent-delegation-phase8/implementation-progress/review-r93-r97-verification.md
A	docs/agent-delegation-phase8/implementation-progress/review-r93-r97.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	scripts/DelegationLinux.java
M	scripts/DotWriterProbe.java
M	scripts/check-test-partition.ps1
M	scripts/dot-writers.py
A	scripts/host-tool-loopback.py
M	scripts/test-check-test-partition.ps1
A	src/main/java/dev/mikoto2000/rei/chatgpt/HostToolRequest.java
M	src/main/java/dev/mikoto2000/rei/chatgpt/ManagedAppServerTurn.java
M	src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java
M	src/main/java/dev/mikoto2000/rei/core/policy/ToolApprovalRepository.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/AppServerSnapshot.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanAttemptAdministration.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanBudgetManagement.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
A	src/main/java/dev/mikoto2000/rei/delegationplan/SourceDisclosure.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantWriter.java
A	src/main/java/dev/mikoto2000/rei/storage/HostDisclosure.java
A	src/main/java/dev/mikoto2000/rei/storage/HostReceipts.java
A	src/main/java/dev/mikoto2000/rei/storage/HostSchema.java
A	src/main/java/dev/mikoto2000/rei/storage/HostState.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
M	src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java
M	src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java
M	src/main/java/dev/mikoto2000/rei/storage/ProtectedDelegationSnapshots.java
M	src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/DelegationApprovalPort.java
M	src/test/java/dev/mikoto2000/rei/chatgpt/AppServerTurnFixture.java
A	src/test/java/dev/mikoto2000/rei/chatgpt/HostToolRequestTest.java
M	src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpcTest.java
A	src/test/java/dev/mikoto2000/rei/delegationplan/SourceFixture.java
A	src/test/java/dev/mikoto2000/rei/storage/HostDisclosureTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
~~~
