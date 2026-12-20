# Phase 9-B　独立レビュー R118〜R122 の対応と判定

[正式18シナリオ](phase-09-a-scenarios.md)・[初回実装](phase-09-b.md)・[初回の実測](phase-09-b-scenarios.md)・[再検証結果と独立判定](review-r118-r122-verification.md)

## 判定の境界

合成・隔離環境の R118〜R121 は各 PASS、R122 は後続登録済み。独立再レビュー GO。実環境への移行は保留する。

この演習で確認するのは、停止した合成データの移行、隔離先への復元と照合、成立しない場合の保留である。下表の PASS は拒否が必要な場合に拒否されたことも含む。製品コード、DB 定義、migration、CI の基準、運用権限は変更していない。

| 指摘 | 初回の限界 | 今回の範囲 |
|---|---|---|
| R118 | 重複 INSERT の拒否だけでは業務上の再配送を判定できない | 復元後の実 Repository と受付条件、同一設置での履歴照合を追加 |
| R119 | 通常複製は元媒体の再検査を要する | 消失前の停止証明、最新の全媒体と独立証明がある場合に限り隔離復元 |
| R120 | 旧列への射影だけでは新規行、承認や来歴の意味を確定できない | 世代別の追加内容、指摘・評価・成果・公開履歴を照合。判定を四つに分離 |
| R121 | 件数だけでは試験の置換や異版混在が分からない | 版、クラス、スクリプト、依存物、個別の試験、実行終了を固定して直接比較 |
| R122 | 大規模履歴や継続的運用の条件は未評価 | [#728 継続的検証・資材管理・実行効率](https://github.com/mikoto2000/rei/issues/728) を登録。今回の完了条件から分離 |

## R118　復元後の製品経路

証明の層を分ける。[CurrentChecks](../../../scripts/rehearsal/CurrentChecks.java)、[DueSeed](../../../scripts/rehearsal/DueSeed.java) の replay、[business](../../../scripts/rehearsal/business.py) の重複挿入と writer 拒否は保存層の対照。全列・行の多重集合と独立領域の内容比較は保全の検査。通常の Java 全回帰は既存機能の対照。以下は別途 [run](../../../scripts/rehearsal/run.py) が復元した S43・C・M を開いて行う [製品経路の試験](../../../scripts/rehearsal/RestoredChecks.java)である。復元直後と再照会後の診断、全行、操作・消費・決定の件数、独立ファイルを照合する。

- 10 では GoalRepository で project、session、使用2、STOPPED を確認して claim を拒否。ParentOrigin の child-slot は SAVED。元の親・権限・slot による再 claim は停止意図と競合する。M の二つの短い合成 ID は DurableSubAgentRepository の UUID 検査で拒否される。M の revision 2・UNKNOWN の保全を別途照合する。正規 UUID の子を再開した証明には使わない。
- 12 は due 60000、発火 61000、親再開記録 62000 の後、lease 内の 63000 で検査する。管理予定の元 run が RUNNING のまま claimDue は空。既存の合成定義 r1 は正規の検証条件を満たさず ScheduleReceipts.claim は false。正規の発火成功を仮定しない。[DotCheck](../../../scripts/rehearsal/DotCheck.java) では旧 POLL と固定 HOST の owner 分離、SUBMITTED と ADMITTED、違う投稿の競合、旧受領文字列の復号拒否、投影なしの投稿拒否、未検証結果での startResume 拒否を確認する。
- 14〜16 で復元した別配置は、所有印を持つ実 ParentBoot の照合で拒否し、登録が空のままであることを確認する。旧レビューは元 ID・実行者・指摘、固定版は製品 DTO で各 revision の未受領、旧 SPEC / DIRECT は ImplementationRequestRepository で元 ID・版・receipt と再 claim 拒否を確認する。16 の隔離した commit / merge 各3境界でも起動拒否と旧要求を調べる。無効時コマンドの終了4は表示の対照に限る。サービス未設置であり、accept・commit・merge・reconcile 本体が復元先で動いたとは扱わない。
- さらに [元設置での対照](../../../scripts/rehearsal/test_history.py)を専用の別の S43 合成設置で行う。全 writer の閉鎖後、C の原本を隔離退避し、同一バイトの C を同じ位置に戻す。S、所有印の実体、独立証跡、設置パスを保持し、全媒体の一致を再確認した場合のみ元の所有元で読み直す。別配置に権限を付けない。[ReviewSeed](../../../scripts/rehearsal/ReviewSeed.java) で ReviewHistory.latest の最新版・未受領と旧版拒否、重複開始拒否、欠けた受領根拠の ReviewEvidence.inspect 拒否を確認する。[HistoryProbe](../../../scripts/rehearsal/HistoryProbe.java) は実 ImplementationHistory.append による保護保存と独立 witness を load で再検査し、別 session、旧 seq、再受領の前提、未確定 claim の確定扱いを拒否する。履歴の状態名は合成であり、人間決定そのものや正規 Git 公開の証明に使わない。

## R119　正常複製・障害復元・切り戻し

[Points](../../../scripts/rehearsal/custody.py) の clone は、従来どおり元媒体の存在、停止、全媒体の一致、保全した独立 tip を要求する。バックアップ作成には製品 lease と3 DB の排他が必要。新しい書き込みの前に dirty を追記し、それより古い点を無効にする。

17・18 の追加障害では、唯一の合成 writer が停止し内容が確定した後、移行用コピーだけを退避し、元の作業コピーのパスを利用不能にする。停止前後で最新目録と一致し、書き込みが閉じていることを独立制御系列と生存中の監督側で確定する。recover は失われた作業コピーを参照せず、封印済みの最新点から新しい隔離先にだけ復元する。コピー後の全ファイル、DB 整合性、行、制御系列、診断と追加拘束を照合する。初期の合成原本に変更を加えない。

| 条件 | 結果 |
|---|---|
| 元媒体健全、停止済み、最新点と全媒体一致 | 通常の隔離複製と同じ最新版への切り戻しが可能 |
| 作業コピー消失、消失前から停止を管理、最新点・独立系列・全媒体を検証可能 | その内容の隔離復元まで可能 |
| 停止証明なし、監督側を喪失、途中の書き込み、最新性不明、制御系列の巻戻し、媒体・保護物の欠損や改変 | HOLD。ディスク上の古い tip から停止証明を再生成しない |
| 旧版へ戻すと受領、消費、失効、停止や未確定外部を落とす | HOLD。新旧の自動切替、再送、発行権や承認の再作成を行わない |

[6件の障害対照](../../../scripts/rehearsal/test_loss.py)を追加した。停止前の突発故障、同時に失われた独立証跡、監督外 writer、全媒体を同時に巻き戻せる環境は保証外。性能値の対象は合成コピーの検査のみで、実運用の復旧時間・復旧時点を保証しない。

## R120　内容と業務証拠

[projections](../../../scripts/rehearsal/projections.py) で各更新の前後を検査する。旧列の多重集合に加え、新しく行を持つ表や旧データへの追加列は期待値を制限する。移行履歴は元の完了行を保存して連続した完了版と同一バッチの時刻・バックアップ先を照合する。S31 の既存起源、S37 の旧 Grant 集計とバイト列のハッシュ、未解決 owner・別名・用途と拘束、C の writer 世代、S41/42 の未対応要約と UNRESOLVED を区別する。S42/43 の BLOCKED と turn source は既存内容として残す。余分な業務行や欠損は [陰性対照](../../../scripts/rehearsal/test_evidence.py) で拒否する。

[evidence](../../../scripts/rehearsal/evidence.py) では次を独立に照合する。

- 14 は元の旧レビューと同名の別系列を区別する。job・owner・指摘・全8イベントと製品が記録した独立ハッシュ、rev 3 を指す別評価、保護本文、変更前後と提案の digest が一致する。rev 2 の RESOLVED に個別確認がなく、rev 3 に MODEL_CLAIM がある。提案 ID は UUID ではなく、delta の hash は 9-A が求める project・root・path・前後 hash の NUL 区切りから求めた値とは異なる。前版参照も revision-N の合成値で直前の Entry.image() ではなく、ticket もない。旧版の証明として転用できない。受領・解消・適用を確定しない。
- 15・16 は却下版の repository と次版の仕様・成果・評価・受領表示、Git の親子・木・両 ref、独立した合成履歴を照合する。旧 receipt や ACCEPTED だけで正当性を補わない。未統合、取消、評価待ちを保持する。16 は claim、ref 更新、公開印の各中断点で HOLD とし、元の合成 publisher で履歴までそろった対照だけが MATCH。実 Git の物理的な一致と、製品による権限確認・公開承認は別に判定する。

## 18シナリオの個別結果

試験状態と業務状態を分離する。各行の P は保存内容一致、U は業務上の正当性 UNVERIFIED、I は最新整合点から隔離照合だけが可能、H は受領・再公開・再実行 HOLD を表す。欠損や不整合を注入したコピーそのものは復元不可。これらは演習内の判定で、[9-A の三軸](review-r113-r117.md)である内容の同等性、演習候補、設置全体の移行可否はそのまま維持する。全47構成で移行判定は HOLD。

| 正式番号と区分 | 構成 | 試験 | 保存 | 業務 | 復元 | 実行 | 照合・保留の根拠 |
|---|---:|---|---|---|---|---|---|
| 01 旧領域 | 3 | PASS | P | U | I | H | S31 で既存起源、旧レビューの理由・ID、承認状態と停止済み子を維持 |
| 02 利用済み原資 | 2 | PASS | P | U | I | H | 旧 lane と独立印、既知29、別登録による発行拒否 |
| 03 外部結果不明 | 4 | PASS | P | U | I | H | 各 backend の既知17、未知2、未確認外部2、POSSIBLE のまま |
| 04 旧独立形式 | 2 | PASS | P | U | I | H | missing と orphan 各1、旧配置の独立印を補完しない |
| 05 旧 owner 不明 | 1 | PASS | P | U | I | H | 旧決定のみ、空の principal、全 Plan 保留 |
| 06 既知原資 | 1 | PASS | P | U | I | H | X の未解決系列、旧名、予約、失効、debit と小計17 |
| 07 不明原資 | 2 | PASS | P | U | I | H | ゼロ又は複数 scope なら * を保ち全 Plan 保留 |
| 08 別名 | 1 | PASS | P | U | I | H | 旧 owner、別名・改名と共通枠の拘束 |
| 09 保護物 | 12 | PASS | P | U | I | H | 同長破損、結果参照と独立証跡の差替え・欠損を拒否 |
| 10 C/S/M | 5 | PASS | P | U | I | H | 片側巻戻し拒否、停止済み Goal、受付済み DAG の競合 |
| 11 writer | 5 | PASS | P | U | I | H | 旧接続・別 JVM・未登録 DML は別試験と併せて確認 |
| 12 予定と Dot | 1 | PASS | P | U | I | H | 発火元、世代、lease、受領と再開状態維持、二重配送拒否 |
| 13 追加開示 | 1 | PASS | P | U | I | H | P/D の2操作、既知41、独立印。別枠の正規2対照では既知70 |
| 14 未受領 | 1 | PASS | P | U | I | H | 3版・6指摘・別評価、受領なし、前版と変更根拠が合成値 |
| 15 未統合 | 1 | PASS | P | U | I | H | 却下版・未統合版・未追跡物・取消の対応、評価表示に権限なし |
| 16 Git | 1 | PASS | P | U | I | H | 2操作各3境界を保留、元の両 ref と独立履歴照合 |
| 17 整合点 | 3 | PASS | P | U | I | H | 旧・新 coordinator の中断、未解決要約、閉鎖後のコピー消失 |
| 18 切り戻し | 1 | PASS | P | U | I | H | 消費・失効・停止・人間判断後の旧点拒否、最新点に未確認外部1を保持 |

## R121 と R122　再利用と残存条件

[手順と実測](review-r118-r122-verification.md)に再現単位と限界を記録する。[#716](https://github.com/mikoto2000/rei/issues/716) に混在負荷・長期運用・障害復元用の合成材料を引き継ぐ。[#722](https://github.com/mikoto2000/rei/issues/722) は移行診断性能、[#728](https://github.com/mikoto2000/rei/issues/728) は演習自体の資材の再作成、保存期間、実行頻度、障害時保全、時間・ピークメモリ・容量と再現性を扱う。今回は大規模負荷試験や CI の試験削減を行わない。

Phase 8 の限定提供と 9-A は正式完了。8-D 全体・旧機能全体の同等性は PARTIAL。production Host・実 Runtime 追加開示は無効、OS 強制隔離と Native 実バイナリは UNVERIFIED。実環境 NOT READY。Release U0/U1 は GO、U2/U3 は HOLD、U4 は HOLD・別承認。旧経路撤去 HOLD、旧データ処分 HOLD・別承認。利用者判断 U1〜U4、P8-U1=C、R33・R56/57・R62・R68〜70・R93〜96・R101/R106 案Bを含む確定事項を変更しない。9-C 以降、10-D〜F、11 には未着手。切替時は旧受付担当、元 owner による照会、未解決拘束と独立した最新性証明を維持し、新規分の切替可否を別途確認する。
