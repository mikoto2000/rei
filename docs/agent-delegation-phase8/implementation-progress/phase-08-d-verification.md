# Phase 8-D　受け入れと検証

[提供境界と運用](phase-08-d.md)・[試験表](../test-strategy.md) に従う。制御 RPC の成否、実バイナリの観測、実配備の認定を別に扱う。

## 作業基準と再現

開始時の fetch --prune 後の origin/main と作業基準は 6370c4672be1cf152cfbd7b54124d2d120efcabf。PR #705 の第 2 親は a38863322c3b0dc9b6c3fdb27becb592baebe276 で、承認版とのツリー差分は空。78d55dafbd99d74596b4e5c063e886a8a4638bfb も包含。二重適用はない。専用ブランチ codex/agent-delegation-phase8-d、Worktree は C:/Users/mikoto/.codex/worktrees/phase8-d/rei。元の checkout とローカル main を更新していない。

[8-C4 の再現手順](phase-08-c4-verification.md#再現手順) にある JDK 25、Windows x64、検証済み Codex と Copilot 2.0.12、Maven、軽量 CLI、WSL2 Ubuntu-24.04、CI、writer、Native 静的照合を使用する。次の相違を適用する。

- 旧版生成の versions に v39=6370c4672be1cf152cfbd7b54124d2d120efcabf を追加。今回は変更前の基準でコンパイルしたものを保存し、vc3、vc2、v37、v36 は既存の検証用出力を複製した。旧版の出力を最終集計には含めない。
- grant-writers.py の引数は 40。dot-writers.py は 38・39 の JVM を検査する。Codex は hash を検証した実行体を target/codex.exe に置く。WSL2 はコンパイル済みコードと依存物を Linux の一時領域に展開する。Windows の実行体とは分ける。
- 最終検証は専用 target 内の classes、test-classes、surefire-reports を退避し、再コンパイルする。外部アカウント・実課金・本番 DB は使用しない。

~~~powershell
git fetch origin --prune
git rev-parse origin/main HEAD
git diff --exit-code a38863322c3b0dc9b6c3fdb27becb592baebe276 6370c4672
.\mvnw.cmd -Pfull '-Dtest=HostToolRequestTest,HostDisclosureTest,PlanAppServerRpcTest,ManagedAppServerTurnTest,PlanShellExecutionTest#oneFixedSource+sourceStops+sourceAccounting' test
python scripts/host-tool-loopback.py reply 35
foreach ($mode in 'duplicate','invalid','stop','lost','eof') { python scripts/host-tool-loopback.py $mode 2 }
python scripts/grant-writers.py 40
git diff --check 6370c4672 HEAD
~~~

## 実バイナリと制御 RPC

[公式 0.162.1](https://github.com/openai/codex/releases/tag/rust-v0.162.1)、[同版の ServerRequest](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/schema/json/ServerRequest.json#L463-L491)、[型と採用理由](../host-tool-and-disclosure-design-r37.md#選定根拠) を照合。[実機用スクリプト](../../../scripts/host-tool-loopback.py) は SHA-256 dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a の Windows x64 実行体を空の home / cwd で起動し、送信先をループバックの合成 Responses に固定した。実アカウントや実際のモデル呼び出しは使っていない。

| 試験 | 観測 |
|---|---|
| reply | thread/start に関数一つを宣言。item/started の dynamicToolCall、item/tool/call の同一 threadId・turnId・callId=call_1、namespace=null、RPC id は数値 0。35 秒保留中は POST 1 件。元 id に inputText の合成応答を返すと item/completed と 2 件目の POST で応答を確認。合成累積値 30 → 60、turn/completed を観測 |
| duplicate | 合成入力内の異なる item に同じ call_id を指定。2 秒の観測で二つ目の要求はなく、割込みで POST 1 件。一般の重複配送保証は導けない |
| invalid | 宣言外の path 引数でも要求が届く。応答せず割込み、POST 1 件。schema 宣言はホスト検査の代替にできない |
| stop、lost | 待機中の割込みで interrupted、別の試行では所有プロセスを強制終了。各 POST 1 件。外部実行・課金の停止は未証明 |
| eof | stdin を閉じて 6 秒後も残存したため所有プロセスを強制終了した。EOF による自動回収は仮定しない |

起動ごとに異なる thread / turn で同じ数値 id が現れる。再接続、元実体消失後の返信、id 再利用の安全性は未証明。宣言した関数以外に request_user_input が Provider 入力へ残った。35 秒は試行値で、任意の人待ちや一回性の保証ではない。実機用 Channel を閉じる。制御 RPC が証言する未応答状態と効果別の終端・D 内訳は、実バイナリの通知にはない。実効隔離、再試行、モデル・実原資、停止後の回収、使用量完全性、追加推論と両効果の終端を構成ごとに再検証するまで実配備しない。


## 変更の根拠と試験の進め方

初期状態の関連 40 件を通した後、通常の Session に動的要求を送っても資料もエラー frame も送らない特性を固定した。既存の maxReads=0、管理下の起動経路、逐次 claim を共用する。通常の Role に Tool 実行権を追加していない。

| 段階 | 最初に確認した失敗と対応 |
|---|---|
| 保存境界 | 39 に保存構造がなく migration の期待に届かなかった。40 の正規移行を追加。旧 writer 試験の参照版とコンパイル時定数の混在を解消し、関数名の世代と旧版が接続時に登録する関数を照合した |
| D1 | 依頼型の反例 14 件と製品経路 6 件から開始。初回に本文が送られる経路を分離し、関数宣言と承認済み追加枠を別にした。Linux 用版を想定していた試験 launcher を対象の Windows 版と揃えた |
| D2 | 初回の 13 件中 9 件が失敗。終了後も候補が見える問題を修正し、待機中も親停止を検出するようにした。固定資料変更・マスク、別決定、拒否、閲覧の帰属を再検査した |
| D3 | 停止系 19 件中 1 件で claim 前の例外後に使用量が欠落した。例外経路にも有限の観測を適用。EOF 後の再 poll で存在しない後続通知を受理する反例も固定し、EOF 後の書込みと poll を閉じた |
| D4 | 初回 22 件で host 内訳が取得できなかった。投影、効果別終端、独立証跡と片側復元の検査を追加。追加反例で事前決定前の早すぎる予約、待機の実際の poll、lease と枠の変更を検出し、決定照合を予約前に移動、元 lease を固定した |
| 品質 | 中間の Checkstyle の wildcard import、SpotBugs のスレッド間可視性・null・DDL 構築および finally で例外が隠れる指摘を修正した。閾値・除外・既存 Skip は変更していない |

## 受け入れの対応

実装順の D1 は事前決定、D2 は固定 frame と個別決定、D3 は停止・失効、D4 は追加発行の会計・復旧。下表の D1〜D3 は正式試験表の識別子。専用構成での合否は元 channel の生存と効果終端を独立に確認できる場合に限る。入力は隔離した固定資料、制御キュー、SQLite と独立ファイルを使用。実機用の入口は閉じている。

| 試験 | 制御経路での検査と限界 |
|---|---|
| D1 | HostToolRequestTest と oneFixedSource で型、相関、権限、サイズ、別閲覧者、未選択、禁止引数を拒否。既存 Path とリンク検査は固定化時に適用し、要求から新しい path を作らない |
| D2 | human、refuse、revoke、no-disclosure、changed-frame、wrong-viewer、pre-missing。承認 CLI と別クライアントからの閲覧、承認時の最終 UTF-8、元資料変更後の送信一致を照合 |
| D3 | sourceAccounting で receipt、保存・確定応答消失、witness 後の rollback、別 boot、片側復元、再配送、終端・使用量の保存失敗。保存失敗時に受信済み量の完全復元は保証できない。不明を残し、再発行しない |
| A2 | 元の ParentActivation と停止・採否 CAS、四 Caller の既存試験を併用。親停止、失効、発行前後、停止先行の採用ゼロ。通常の resume に新しい権限はない |
| R59a | limit、no-request は計画段階で 3、strict と no-wait は 4、初回送信もゼロ。repeat、receive-again で K と D を増やさない。単発決定限定。Grant lifetime・用途・最終一枠競合は既存経路の試験で検査 |
| R59b | shrink、no-slot、denied-issue、claim-stop、after-stop、disconnect。claim と送信、受領を区別。未確認の追加操作を既存の一枠に畳み込まない |
| R59c | only-p、only-d、neither、bad-subtotal、no-tokens。累積の重複と逆行、D の内数、効果ごとの終端を区別 |
| R60a | pre、human、while-waiting、clock-edge。待機中の照会と元 deadline の直前、同じ応答先への一回性を確認 |
| R60b | sourceStops と late、pending-exit、new-actor、new-model。停止・期限・別実体・別 turn・別 RPC・同じ見かけで型の違う id、元または追加決定の失効で送信再開を禁止。拒否・エラー・空応答の送信もゼロ |
| R60c | rollback-clock、lease、lease-drift、timed。時計を戻しても単調時計で閉鎖し、lease の変更で有効期間を延ばさない。停止後の使用量は有限受領。EOF で打ち切る |

試験で使用した親は隔離した checkpoint と本物の親受付を結ぶ試験構成で、権限の変化は制御した。親や委譲先に人間用 CLI を委譲する仕組みはない。Standing Grant による待機・失効、上位の親子予算配賦は専用経路では入口自体を設けていない。別の一般配布 Caller や実 Runtime でこの表の全条件を通したとの認定は行わない。

## 安全性と計数の直接照合

PlanShellExecutionTest の各試行の usage と exposure、保護 DB、制御した受け渡し点を照合した。各行は独立した一試行。要求・実行・取得・候補は順に RECEIVED、EXECUTING、STORED、FROZEN の確定件数。実行は intent、取得は取得結果の保存成功であり、保存失敗時の実メモリへの読取り回数を推定しない。本人は初回 P と追加 D の人間による許可件数、S は D の APPROVED の残存件数、発行は D の claim と WRITTEN の順。操作は P を含む Operation。曝露は未確認数。使用量は turn ごとの観測小計で、すべて unknownUsage=1、確定 token と費用は null。

| 試行 | 要求/実行/取得/候補 | 本人 P/D | S | 発行 | 操作 | 曝露 | 使用量 | 採用 |
|---|---|---|---:|---|---:|---:|---:|---:|
| pre、human、repeat、receive-again 各回 | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 0 | 70 | 1 |
| invalid（事前決定済み） | 0/0/0/0 | 1/1 | 0 | 0/0 | 1 | 1 | 17 | 0 |
| unauthorized（実行不可） | 1/0/0/0 | 1/0 | 0 | 0/0 | 1 | 1 | 17 | 0 |
| no-disclosure | 1/1/1/0 | 1/0 | 0 | 0/0 | 1 | 1 | 17 | 0 |
| refuse（本人拒否 1）、parent-stop | 1/1/1/1 | 1/0 | 0 | 0/0 | 1 | 1 | 17 | 0 |
| late（停止後の許可） | 1/1/1/1 | 1/1 | 0 | 0/0 | 1 | 1 | 17 | 0 |
| pre-stop | 1/1/1/1 | 1/1 | 1 | 0/0 | 1 | 1 | 17 | 0 |
| claim-stop、claim-lost、written-lost | 1/1/1/1 | 1/1 | 1 | 1/0 | 2 | 2 | 17 | 0 |
| after-stop | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 2 | 70 | 0 |
| disconnect、usage-fail | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 2 | 不明 | 0 |
| terminal-fail、neither | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 2 | 70 | 0 |
| only-p、only-d | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 1 | 70 | 0 |
| no-tokens（両効果あり） | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 0 | 不明 | 1 |
| new-boot（正常復元） | 1/1/1/1 | 1/1 | 1 | 1/1 | 2 | 0 | 70 | 1 |
| restore（S の決定イベント欠損） | 1/1/1/1 | 1/1 | 0 | 0/0 | 1 | 1 | 17 | 0 |
| proof-missing、rollback | 1/1/1/1 | 1/1 | 1 | 0/0 | 1 | 1 | 17 | 0 |

- 各行は Attempt 1、Grant debit 0、単発の二枠、追加の上位親子予算消費なし、終了後の D 予約 0。同一 run 再提示時の送信・消費増分は 0。while-waiting の待機中は P 1、曝露 1、D 予約 1、追加送信 0。初回の許可前、pre-missing の D 許可前、枠一つだけの設定は送信 0。親子の最終枠や他 Caller と共有する上限は従来の予算試験で確認する。
- claim-stop は試験で引渡し前の停止を確認。written-lost は制御先が受けた後に応答が消えた。どちらもホストが残せた WRITTEN は 0、運用上は UNKNOWN。再試行で解消しない。restore は欠損を承認取消とみなさず、新しい boot で拒否した。rollback は経路 witness に対し S の追加 claim が未確定のため、表示値だけで原資を再開しない。
- 40、70、70、旧 40 の最大累積 70 のうち D は 30。追加して 100 としない。未報告や保存失敗で小計がない場合にも 0 としない。部分終端は片方の曝露を維持し、成果を採用しない。

## 軽量計測

最終コードの human 各 1 回で System.nanoTime の隣接差を ms で記録。JVM、SQLite、OS、試験プロセスの負荷を含む。実推論・実際の人の所要時間は測っていない。単一点であり、平均・上限・配備時の応答保証には使えない。

| 到達点間の処理 | Windows x64 | WSL2 x64 |
|---|---:|---:|
| 要求記録済み → 実行 intent（親・権限再照合を含む） | 68.47 | 67.23 |
| 実行 intent → 保護資料の再読込み・分類・保存 | 159.79 | 222.58 |
| 資料保存 → frame の上限・digest・保護保存 | 115.21 | 71.71 |
| 固定 → 本人決定要求と待機の保存 | 109.62 | 75.07 |
| 待機 → 試験用の別クライアントで本人操作・準備 | 212.45 | 68.67 |
| 準備 → 決定と現在性の照合・記録 | 181.29 | 89.55 |
| 決定 → D の claim と証跡・再検査 | 338.97 | 110.57 |
| claim → 応答と WRITTEN | 126.62 | 50.76 |

固定 frame は両方 340 B、試験中の storage.db 本体は Windows 528,384 B、WSL2 527,360 B。既存 schema と他データを含み、WAL と独立ファイルは別。1 件の純増量は未分離。Windows の HostToolRequestTest 全 14 件は 8 ms（JUnit のクラス全体）。相関・最初の受付、初期予約、マスクは資料固定時などにも行い、単独コストは測っていない。while-waiting の pending → idle は 150.81 / 41.23 ms、after-stop の claim → WRITTEN 通過は 127.93 / 62.37 ms。割込完了や外部停止までの時間は示さない。

DB transaction、独立 witness、ParentBoot のロック保持だけを分離する計測は行っていない。発行付近は同じ排他下で証跡書込みと検査を連続実行するため、運用評価では同時実行時の競合と停止遅延を別途測定する。安全検査は維持する。[DAG #699](https://github.com/mikoto2000/rei/issues/699)、[Scheduler #701](https://github.com/mikoto2000/rei/issues/701)、[Windows #703](https://github.com/mikoto2000/rei/issues/703)、[Dot #704](https://github.com/mikoto2000/rei/issues/704) は従来の課題。追加候補は claim 前後の独立ファイル照合と長期保管件数に対する起動コスト。Issue 操作は行っていない。

## 最終検証

対象は 134ec6f6c168e59713d19b1acebf64549d4d9895。開始時、主要作業後、検証開始前、全体回帰後に origin/main を再確認し、6370c4672be1cf152cfbd7b54124d2d120efcabf から追加差分なし。コード、テスト、script は同じ SHA。追加の報告コミットは docs 内のみ。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip | 経過 | 8-C4 比 |
|---|---:|---:|---:|---:|---:|---|---:|
| Windows x64 Backend | 10,740 | 10,730 | 0 | 0 | 10 | verify 56 分 36 秒 | +80 |
| WSL2 Ubuntu-24.04 x64 | 1,004 | 1,004 | 0 | 0 | 0 | JUnit 17 分 38.454 秒 | +104 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 | verify 32.188 秒 | 0 |

- Windows は Surefire XML 1,537 ファイル、軽量 CLI は 39 ファイルの testcase と照合した。新規は oneFixedSource 13、sourceStops 19、sourceAccounting 32、HostToolRequest 14、HostDisclosure 1、PlanAppServerRpc 1。WSL2 では新規のほか従来の RPC 21 と ManagedAppServerTurn 3 も選択に加えた。制御ケース 64 のうち計画で拒否する 4 件を除く 60 件で両 OS の件数、段階、送信状態、使用量・不明・内数、曝露等の 22 項目が一致した。
- Windows の既存 Skip は REI_TEST_WSL_CODEX、rei.test.plantuml.jar、holiday.csv 未設定の各 1 と、明示指定する計測 7（FileWrite 2、ReadingEfficiency 2、StructuredHttp、AnswerGenerationIo、StorageReadReuse）。WSL2 の関連回帰は Windows 側で Skip された WSL 実機テストの代替認定には使わない。
- Maven package / verify 成功。Spotless Java 3,588 ファイル、修正必要 0。architecture パッケージ 7（PackageArchitectureTest を含む）成功。Checkstyle 14.4.0 と SpotBugs 4.10.5 は各 0、CI の static-analysis-gate.ps1 成功。Native 設定照合は main 292、test 16、commands 39、fields 86、records 15。実 Native バイナリのビルド・動作は未検証。既存の Copilot 制限も維持。
- 旧版の別 JVM での schedule-writers、grant-writers、dot-writers は成功。36・37 から 40 への claim、観測、書込み、旧版起動を拒否。38・39 から 40 でも保持済み statement、旧 repository / MCP と直接 DML を拒否し、従来の receipt と人間判断を保全。36 → 37 の対照試験で素の DML が通った事実を 40 の保証と混同しない。
- 公式実行体の合成 loopback 6 条件は別集計。実アカウントの使用・実課金・本番 Host / DB 操作は行っていない。Windows の実機入出力を WSL の実機保証へ転用しない。

### 既存経路と自己レビュー

重複を含む内訳。DelegationShellIntegrationTest 242、PlanShellExecutionTest 234。同じ設定での no-tools、maxReads=0 を含む RPC 22、ManagedAppServerTurn 3、Windows 起動 3 とプロセス 2、既存 App Server Shell 15。Rei Local の SubAgentRunner 38 と Local 経路、Plan HTTP の PlanHttpOperation 1 と ManagedPlanPreparation 3、Copilot・Codex CLI・Claude Code の主な Shell パラメータ試験は各 29・27・31 件。新機能の選択を他 Backend に広げていない。

| 範囲 | 回帰を確認した例 |
|---|---|
| 8-A・8-B | ParentActivation 52、GrantBook 67、SqliteDelegationLedger 14、SqlitePlanDispatchOwnership 6、StorageMigrationCoordinator 27。専用原資と予約を必要とし、通常の逐次制限を維持 |
| Goal・DAG | goal パッケージ 224（GoalDelegation 66）、DAG 3 クラス 27、Shell での Goal 12・DAG 10 |
| Scheduler | 予定発火の Local 72、Plan と共有枠 11。temporal 157 中 156 成功、休日 CSV 1 Skip |
| Dot | dot パッケージ 47、Dot HTTP 1、migration 3、Local 129、Plan 7、Goal と最終枠 1。R88〜R91 の拒否と確定不明、否定検証、再開条件を変更していない |

全体回帰後、専用構成の選択点、四認可、二つの承認の binding と発行直前の照合、元 channel、停止と採用 CAS、既存の claim 条件、独立証跡と再起動時の照合を再確認した。次の制約をレビュー対象として残す。

1. 事前承認が確定するのは一つの固定内容・宛先・応答書式と回数。未知の RPC id を実測済みとはしない。別承認は元要求の型付き id を含む最終 frame を表示し、保護版と送るバイトを照合する。承認サービスだけに許可が残っても元の親、現在権限、期限、元 RPC が成立しなければ送れない。
2. 権限と親の現行世代を供給するのは試験構成。既存の本人 CLI の決定を用いるが、任意の外部 Host の身元や代理操作を新しく証明する仕組みは提供しない。利用可能な production 登録方法はない。待機中に人間を自動的に代行する機能はない。
3. 外部停止、実体寿命、隠れた再試行、課金、遅配の完全性、効果別終端の実証が残る。停止後の既知量を取り込めるのは元 channel の受領範囲まで。永続化以前の障害で受信値を復元できない場合は UNKNOWN を残す。過去の記録から新しい応答権は作らない。

### 判定

開始条件と既存設計の照合、8-A〜C、既存 6 Backend、品質は **PASS**。実装 D1〜D4 は制御経路で実施。正式試験 D1〜D3、A2、R59a〜c、R60a〜c は上記の限定条件で **PASS**。四認可、単発の本人判断、追加枠、停止、復元もこの範囲に限る。実機契約、実機を含む R37・R60、限定製品経路および **8-D 全体は PARTIAL**。独立レビュー提出 **GO**、実環境 **NOT READY**。追加の利用者判断なし。後続は [引き継ぎ](phase-08-d.md#後続への引き継ぎ) に限る。push、PR、main 統合は未実施。

## 提出差分

検証対象までの実装・試験コミットと文書コミットを示す。最終の文書一覧照合はこの表の後に確定した。最終 HEAD はローカルコミット後の報告で示す。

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
~~~

全変更ファイル（A は追加、M は変更）。実装・検査 31 ファイルで 3,125 行追加、69 行削除。文書は 15 ファイル。全 46 ファイルで 3,446 行追加、72 行削除。関連 60 文書の相対リンク 1,154 件（見出し参照 206 件を含む）を照合した。

~~~text
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-10.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/host-tool-and-disclosure-design-r37.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-d.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-e.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-d-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-d.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	scripts/DelegationLinux.java
M	scripts/DotWriterProbe.java
M	scripts/dot-writers.py
A	scripts/host-tool-loopback.py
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
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
M	src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java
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

~~~powershell
git log --reverse --oneline 6370c4672..HEAD
git diff --shortstat 6370c4672 HEAD
git diff --exit-code 134ec6f6c HEAD -- . ':(exclude)docs/**'
git diff --check 6370c4672 HEAD
git status --short --branch
~~~
