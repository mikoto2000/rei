# Phase 8-C3 独立レビュー対応 R83〜R87

対象は [8-C3 の限定レビュー](phase-08-c3.md)。実装時点の記録と[初回検証](phase-08-c3-verification.md)はそのまま残し、以下を追加の運用条件とする。[再現方法と最終検証](review-r83-r87-verification.md)も参照。実環境は **NOT READY**。U1〜U4、P8-U1=C、R1〜R82 の決定を維持する。

## 対応チェックリスト

- [x] 実際の C2 の保持接続、再オープン、通常 gateway、Tool、Web を確認し、C の writer を保護する。
- [x] 親起票前の拒否だけを証拠照合後に終了し、同一 Session の別予定を確認する。
- [x] finish の応答喪失と公開前の競合を分け、同じ選択だけで次回へ進む。
- [x] 先行証拠を途中で失う反例と二接続、DST、時計変更、重複受付を製品経路で試す。
- [x] 責務と性能評価を切り分け、全体回帰・品質と累積差分の独立再レビューを記録する。

## R83 保存と配備

C は `memoryConsolidationDataSource`、S は `storage.db`。C2 と C3 の S はともに schema 38。C の PENDING を変更できれば ARMED を一度も通らずに旧 gateway に到達した。C2 の起動や読取りにはこの種別の判別がなく、Java の新しい prefix 判定や S の版だけでは防止できない。

| 保存先 | 正規の更新者と入口 | 移行と旧版の境界 |
|---|---|---|
| C の予約 | `PersistentAgentScheduler` の登録・有効化・取得・終了・照合・イベント、`ScheduleReceipts` の定義・発火、`ScheduleDelegations` の停止・応答・次回確定 | 従来の世代印なしから `agent_schedule_writer(generation INTEGER PRIMARY KEY CHECK(generation=1)) STRICT` の1行へ。初回は `ScheduleReceipts` の C transaction 内で管理2表、履歴 index、世代と全 guard を揃える |
| C の入口 | 通常 `TimerCommand`、`SchedulerTools`、`ScheduleController`、`AgentScheduleDispatcher`、Dot 既存再開予約は上記 Scheduler を使う。checkpoint の元予定参照や履歴の移行読取りは予約を更新しない | `ScheduleWriter.client` は既存 transaction の実接続に 0 引数の SQLite 関数 `rei_schedule_writer` を登録。旧接続・新しく開いた旧版・素の SQL は関数なしで失敗。旧版の照会は読めるので認可された旧プロセスも配備前に止める |
| S | `StorageMigrationCoordinator`、既存の親・Grant・予算・Operation の writer | 38 を維持。R68 の旧 36/37 排除を再検証。C2 と同版の S 上で任意 SQL を防ぐ機能の追加はない |
| 保護応答・独立証跡 | 元の保護領域、`ParentBoot` と原資の witness | 新規 Scheduler の封印のみ後述の v2。既存 v1 と DAG は書き換えない |

C の対象は `agent_schedules` と `agent_schedule_` に `history`、`intervals`、`crons`、`events`、`bindings`、`firings` を続けた計7表。各表で INSERT / UPDATE / DELETE の前に関数値 1 を要求する。21 trigger と定義、世代を再オープン時にも照合する。旧版による通常予定の書込みも止まる。新版で通常予約・従来の Dot を運用する。C の予約本体の列変更、S の追加 migration、既存 receipt の再採番はない。

### 配備と復旧

1. 新規受付を閉じ、全 writer・Dispatcher・worker の停止を確認する。旧 JVM が既に得たアクションの取消や外部停止を DML 拒否から推測しない。通常運用で新旧版を並走させない。
2. 同じ静止点で C、S（SQLite の WAL を含む整合したバックアップ）、保護応答、独立の親・原資証跡、構成と所有情報を保全する。独立領域の現行証拠は別に保持する。稼働中の DB 本体だけのコピーは禁止。
3. 権限を限定した単一配備で新版を起動し、世代・guard・件数、既存の世代・receipt と S の消費・不明を照合する。競合 DDL、欠損・世代不一致なら受付を開かない。失敗時に世代と一部の trigger だけを確定しない。検証用に移行前相当のコピーを作る試験操作を本番の復旧手順に使わない。
4. 異常時は発行を停止し元 owner の照合を残す。C のみ、S のみ、独立証拠の欠落、commit 応答喪失を区別する。既存の確定内容と停止・会計を照合できない限り保留する。旧版へデータを戻したり、証拠や live permit を作り直したりしない。

想定は非協調の旧バイナリ、保持済み statement、片側の古い状態・欠損、I/O 障害。管理者による DDL 改変、UDF 偽装、全証跡を含む同時巻戻しや権限を持つ別プログラムの任意実行には、OS の保護と独立保管が必要。C の checkpoint 全体や S 全表に及ぶ排他とは区別する。

## R84 拒否と不明

正規受付は元の Project・Session・予定・due・世代を C に確定する。receipt は `firing/v1`、予定 ID、定義 revision、世代、元 due の hash。実開始時刻、run は別に記録する。S の owner は委任者 `local-shell`、サービスは `rei-scheduler`。worker 自身や管理 API の利用だけでは権限を得ない。

| 確定点 | 帰結と許される操作 |
|---|---|
| 取得前 | Host 未選択・未設置、または外側 transaction 中は正常な管理対象を取らない。呼出元の未確定 transaction での登録も拒否。通常 gateway への振替なし。定義破損は隔離する |
| CLAIMED | 応答喪失で worker がなければ自動配送しない。閉じた Host からも DISPATCHING に進まない。発行前の明示 stop は STOPPED。本人による終了確認にも未起票の証明が必要 |
| DISPATCHING かつ親なし | その遷移を取った live worker だけが未起票を検査できる。初回・次回の期限、権限、選択、設定更新中の拒否で証明できれば、C の発火を REJECTED、root を NULL、予定を FAILED に同時変更。照合は NOT_ISSUED。同じ Session の後続を妨げない |
| 起票の途中、親作成後・予約前、予約後または送信の可能性あり | 証明が不足すれば UNKNOWN。中断点が CLAIMED / DISPATCHING のままの場合も新規発行しない。親停止確定がある UNKNOWN は本人の明示確認で予定だけ閉じられる。予約、曝露、既採用版、使用量は残す。親なしの真正の不明は強制解除しない |
| 成果採用後 | RESULT、封印、ACK、COMPLETED を区別。元の封印と親停止が MATCHED の場合だけ未記録の finish を補う。応答を生成し直さない |

`ParentBoot` の排他内で設置、独立保管域、live root、root 本体・pending・done・schedule・child の不在を検査する。C の origin、step、command と S の root、元 run、子受付、停止、配送、関連する試行・消費を検査し、最後に C の同じ発火・開始履歴・定義・空の結果を条件更新する。親起票の前にも不在を検査し、S だけの root に証拠を追加しない。親の不在だけでは判断できない。親子の関連を壊す任意の多重改変を、孤立した使用量行の検索だけで証明することはできない。独立の所有記録と正規 writer の順序が前提となる。

設定更新の freeze は新規起票を禁止する。排他内での未起票証明と、そのために必要な確定済み先行履歴の検査は可能。既存の UNKNOWN から REJECTED へ推論で戻す操作は提供しない。停止・照合手順は [Shell](phase-08-c3.md#shell) を参照。

## R85 次回の実行許可

C の確定とメモリへの公開は別々に失敗し得る。旧実装では確定応答が失われると次の ARMED があっても許可が進まず、COMPLETED の照合も通過するだけだった。

1. `finish` が元 run、元の定義、RESULT / ACK の封印、開始履歴を検査する。新しい C transaction で COMPLETED と履歴を一度だけ書き、残回数を減らし、次回があれば due、generation、previous、ARMED を同時更新する。
2. この中で旧 permit と次回定義、当回の確定行を保持した `Handoff` を作る。この提案には実行能力がない。別接続から見える永続状態と一致せず、または transaction の中なら次の permit を公開できない。
3. commit 後の worker、次回取得済みの Dispatcher、本人による元 run の reconcile のいずれも同じ `publish` を通す。同じ生存中の Installation・選択、直前の確定行と証拠、次回の定義、状態、期限、権限を再検査し、旧 permit から条件付きで置換する。競合で既に進んだ世代を戻さない。旧世代だけでの起動も永続行からの再選択もしない。
4. 別 boot は提案・選択を破棄し、既存確定結果の照合だけが可能。commit 前失敗では次回の権限を作らず、既存の封印から当回を閉じ直す。commit 後応答喪失では同一 owner の提案だけを利用する。再照合は remaining や Grant を再消費しない。

RUNNING の cancel は将来分に限る。C writer を取って FUTURE_CANCELLED を追加し、生存中の Host に該当 run を記憶する。当回の権限検査では同じ run の取消を許容する。他接続から未確定行が読めない間も当回を止めない。繰越を決める finish は C writer 内で取消記録との一致が必須。履歴だけの巻戻しや commit の成否を証明できない場合は保留する。実行中の停止は別の stop から R56 を使い、外部停止を推定しない。

## R86 現在性と時刻

発火の最初に照合してから子の実行開始までに child witness を失うと、従来は2回目も購読できた。各 `Delivery.current` で現在の許可、定義、当回の開始履歴・所有、発火連鎖の世代・previous・receipt と先行回の MATCHED を再検査する。親起票・ハンドル・予約・claim・外部への引渡し・購読・採否で既存の親の検査点を使う。検査中に停止・失効した場合も元の許可を確認する。前回の証拠を喪失した時点までの副作用は取り消せない。購読後・採用前に封印を失った例では発行済みの2枠を保持し、採用は初回の1件に留める。

- C の定義、元 due、開始と完了、元の親受付・固定応答、S の版と閉鎖・停止版、独立 root・child・`.schedule` を照合する。外部は既存の Operation 状態・発行 witness・Grant 消費を使う。未確定のまま完了を装わない。
- Scheduler の新規封印は既存の projection と batch に加え、1枠の Local または Plan の観測済み token 下限を記録する。不明の内部値は -1。Plan では該当 Operation・子 run に対応する親反映 receipt と当初の値も digest に束縛する。後着会計による増加は許し、下限割れ、既知から不明への退行、親反映の欠損は拒否。金額確定を意味しない。旧 v1 は元の証明範囲の照合のみ。既存 boot の許可を復元しない。
- 参照は各検査時点での証明。全保存先を一つの transaction として扱わない。通常の書込みは所有権・親排他・条件更新で制御し、保護領域の無制限な同時改変や物理送信直後の喪失まで不可逆な処理を取り消せる保証はない。証拠の欠落後は原本を保ち、新規発行・採用を止める。
- show は未取得の次世代についても世代数、previous、due、残数、履歴を照合する。不整合は held、終了コード 6。selected は live 選択の表示であり、新規発行の許可証明にはならない。owner 不一致は 3。
- cron の欠落時刻は飛ばし、反復時刻は異なる UTC instant として扱う。通常の規則は維持。管理対象だけは時計が過去に戻っても完了時計と元 due の遅い方を起点に次回を計算する。長時間実行中の穴を埋めない。最終回で残数は 0、繰越なし。

## R87 責務と性能

| 正本 | 責務 |
|---|---|
| `PersistentAgentScheduler`・`AgentScheduleDispatcher` | 時計・規則・Session 排他、取得と通常経路の分岐、完了・履歴、次回計算 |
| `ScheduleWriter`・`ScheduleReceipts` | C の物理接続と世代、定義・revision、発火 receipt と繰越 |
| `ScheduleDelegations` | 本人と service の対応、Host 選択と世代、配送、当回停止・将来取消、各正本の照合と結果の受領 |
| `ParentBoot`・`ParentActivation`・`CheckpointParentOrigin` | 親起票、子の一回受付、予約・停止の排他、元手順・固定応答版と独立証拠 |
| `PlanStandingGrants`・`GrantBook`・`GrantPolicy` | 人の決定、対象・権限、共有枠・lifetime・失効。Caller の名前で上限を増やさない |
| 既存の Attempt・Operation 台帳、保護保存 | 実際の発行、使用量、不明曝露、採否。履歴の補完では再送しない |

同一系列の先行回を各発火につき一巡すると n(n−1)/2。1・10・50・100回では 0・45・1,225・4,950。これは説明用の比較回数。現在性の検査点は複数あり、実際の SQL 数、I/O、所要時間はこの値から求められない。最大100回の有限系列でも後半の負荷が増える。従来の空の claimDue（未到来256件、履歴1万件、中央値1.488ms、p95 2.087ms）は実行経路の測定には使わない。

[Scheduler 性能評価 #701](https://github.com/mikoto2000/rei/issues/701) を新設し、[DAG #699](https://github.com/mikoto2000/rei/issues/699) は継続。今回の2回系列の観測は[検証記録](review-r83-r87-verification.md#軽量計測)に記す。後続では Windows x64 と WSL2 Linux x64 で通常と管理対象の各系列の初回・最終回を分け、予定総数・同時発火・Session・Grant と Operation 履歴を変える。起票・claim・採用・finish の p50/p95、tick 遅延、履歴・show・reconcile、DB query、transaction・親排他の保持時間、SQLite busy、独立読取りと封印検査数、DB・保護応答・証跡容量を記録する。性能目的の検査省略・破棄・無効化条件のないキャッシュは認めない。

Windows regression B の時間は CI の別問題。PR #700 統合後の初回タイムアウトと同じ SHA の再実行を参考に、増加する2つの Shell 試験クラスを A に移した。期限延長や対象除外はない。割当検査と実際のジョブ時間で再評価する。これで過去の変動原因が解消したとは判断しない。

## 後続への引き継ぎ

8-C4 は Dot 自身の元受付・submission・実行世代と所有者を定義し、旧 writer と保持済み接続を試す。既存再開予約を維持し、発行前の無副作用と真正の UNKNOWN、永続確定と live permit の公開、同一 owner 限定の照合、履歴と現在証拠を分ける。R56・R57、現在の認可と共通予算、部分確定を再利用し、検査コストも測る。Dot での実装は未着手。

Phase 9 は旧 writer の停止と配備所有、既存定義・台帳・停止・証跡と世代の対応を移行条件とする。自動再選択・旧経路への振替・不明の解除は行わない。実環境は本番 Host の認証・権限更新、独立保管・復元、配備排他、停止回収、実際の原資と外部実行の各有効化条件を別途検証するまで閉じる。
