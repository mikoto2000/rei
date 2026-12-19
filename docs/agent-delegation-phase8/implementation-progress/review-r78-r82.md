# Phase 8-C2 独立レビュー対応　R78〜R82

[初回実装](phase-08-c2.md)・[初回検証](phase-08-c2-verification.md)の後に確定した差分。試験、実測値、判定は[再検証](review-r78-r82-verification.md)を参照。対象は単独の管理 DAG、1〜16 node、並列上限2、EXCLUSIVE SHELL、呼出回数で制限する明示選択 Host に限る。通常配布の有効化は **NOT READY**。

## R78

既存 v1 は依存先の結果を最大2,048文字ずつ渡す。v2 の初版は digest だけを Local の task に追加しており、A の出力を知らない C がその内容を使えなかった。

- SavedPlan v2 は元の定義、直接の依存先と宣言順、元世代・起票元・設定・上限を固定する。Local への入力はその定義と、必須の各先行 node について元 owner が受領済みの版から一意に導出する。実行中の `received` と M の node receipt、C の元 slot・入力・受付、S の子と採用・版1、保護 ID と SHA-256、独立 witness、現在の権限を確認してから本文を使う。同じ hash だけでは別の node・graph の応答を流用できない。
- `DagDelegation.wave` は必要な先行版だけを読み、`localInput` は宣言順に node ID、版、全本文 digest、省略フラグ、出力の先頭2,048 UTF-16 単位までを JSON のデータとして渡す。サロゲート対の途中で切らない。task 合計が32,768単位を超えれば起票しない。個別モデルの制限も適用。後続の入力を二度作らず、依存先の応答本文を M の履歴・CLI に転記しない。Model の指示解釈には頼らず、親 Local の Tool 禁止、モデル束縛、Policy、単一購読を維持する。
- 未採用、PARTIAL、UNKNOWN、破損、不足した版は依存を解除しない。元 owner が S の固定済み応答を M にだけ再投影できる場合は R81 に従う。再配送や別 Run の resume は入力再構築も再送もしない。
- 後続が Plan HTTP の場合は**順序依存のみ**。明示した固定資料、期待出力、モデル、Plan の権限と Standing Grant を使う。Local で作ったデータ、先行本文、digest とも外部入力に追加しない。R37 の追加開示、8-D の能力は閉じたまま。

## R79

従来は batch が Future を取り消した後で親が止まるため、割り込みを無視した worker が停止前の権限を使えた。管理 wave は fail-fast 失敗、期限、親の取消、部分受付拒否、プール終了時に共通の停止を先に呼ぶ。割り込み済みの呼出元では停止処理に入る前に割り込み状態を退避し、その後戻す。Future は待機の解除用。worker の終了や未課金を示さない。

1. 全体は閉鎖要求で次の権限検査を止め、ParentBoot の同じ排他で独立 pending、C intent、S の CLOSED・epoch 更新・停止版1、C confirm、done を記録する。R56 の永続的な発行停止点は S commit。途中障害時は権限を閉じて照合を要する。root 公開と停止が交差した場合も bind 前と各 guard で再確認し、finally で停止を完了する。
2. 発行側は同じ排他で予約、claim、送信直前・購読直前、採用、固定版保存、受領、次 wave の claim を検査する。停止が後なら既送信として扱う。claim 後、handoff 前に現在性を失えば Operation と debit は残し、送信を許さない。late usage は元のキーにのみ追記する。
3. node・枝は同じ排他で対象を選択し M の CAS、当該 receipt の取消、再投影待ちの除去を行う。既受領版を維持し、未受領の UNKNOWN を成功に変更しない。停止済みの対象に live 権限を再発行する復旧経路はない。停止配送は排他の外で行い、worker を待つ間は根拠となるロックを保持しない。
4. ready 選択後も claim 時に停止を検査する。FAIL_FAST は wave を見送り、CONTINUE_INDEPENDENT は取消対象を外し、ほかの独立枝に限って進む。Goal 配下など複数階層の永続的な枝停止は R77 の別の受け入れ条件に従う。

## R80

| 記録 | 正本と確定順 |
|---|---|
| task・graph・子の上限 | M の元 plan と各 checkpoint。子と graph の呼出数は同一の M transaction 内で予約。表示の親残量は選択時からの上限であり、使用可能額の保証には使わない |
| 親の残枠 | 実行中の親 Run の共有予約。M transaction 内から消費しても M rollback には連動しない |
| 物理枠 | S の admission と Local の local_reserved、HTTP の shell activation の reserved。現在の枠を再確認し、意図2を commit、M と親の予約後に確認1を別途 commit。HTTP は必要な ordinal の数だけ予約 |
| Grant と曝露 | S の用途・版・activation に対応した Grant use、初回 claim の debit、ordinal ごとの Operation、独立発行証跡。共有原資の現在の上限と未確認実行を別経路から迂回させない |
| 使用量 | S の Local 観測小計と不明フラグ、HTTP の Operation と Grant 履歴。親への増分、M への flush は別の集約。後着で M の完了値を上書きしない。未報告は不明 |

元の問題は、親の拒否、M の commit 前後の失敗、S の確認失敗、使用量の転記失敗を、独立な node の通常失敗と区別できなかったこと。意図から確認までの未確定状態を既存の root guard で検査し、例外時は同じ graph で次の発行を止める。起動後に Local の使用量保存が失敗した場合も観測した増分を親へ一度渡し、S の不明を維持する。M の token 反映は子・graph を一括し、flush の再試行で二重加算しない。再起動時は S の意図、親停止、M の UNKNOWN 等を照合するだけで、live の残枠を復元しない。正常な最後の一枠競合では敗者が意図を書かず、既予約の勝者を止めない。目的の違う graph の局所的な会計障害と、原資共通の発行拘束を区別する。

## R81

従来の M の COMPLETED は当時の履歴を示す。`getSubAgentGraph` と正規の `subagent graph resume <id> <revision>` を受けた resume は v2 の履歴に現在の `integrity` を併記する。履歴の閲覧で発行権限は得られない。Project、実 root、Session、EXCLUSIVE SHELL の制限を維持する。汎用の子一覧・単体取得や consensus から v2 の生行を流用できない。

| 値 | 意味と対応 |
|---|---|
| MATCHED | 現在の照合対象が元の記録と一致。個別の実行結果・採用・使用量の確定有無は各状態で見る |
| UNVERIFIED | 実行中、証明を完了しなかった実行、旧履歴、未接続の検証器など。照合専用。権限や証跡を補わない |
| INCONSISTENT | 不一致、必須証跡の欠落、検証エラー。状態を保全し、元 DB と独立証跡を照合。破損した node 情報は返さないことがある |

- live の照合では bind 時の Agent、Profile、Plan、Attempt、lineage、Grant 版を記憶し、予約・購読・採用の確定と C・S の各遷移を比較する。M 受領だけを失った場合は、同じ live owner と投影待ち、取消なし、元版一致のときだけ再投影する。
- 受領と集約時の照合に続け、完了 M を保存して同じ guard 内で独立ディレクトリの `root-<root の digest>.dag` に M と C/S の SHA-256 を1回保存する。M は graph と全子の ID 順の版・内容、C は元受付順の発行元・lease・step・batch・slot・入力と応答、S は元 key、子、計画、物理枠、固定版、対象 Attempt、Grant debit、Operation と発行証跡を用いる。採用済み HTTP の終端・検証参照は固定し、後着し得る使用量は既存の会計に委ねる。保護本文のサイズと SHA-256 も読み直す。
- 読取りでは元の独立 root・子と停止版、C の確定、S の CLOSED と停止要求、pending と done を照合し、M の読取り中の変更も検出する。別 boot では正規の installation を `bindHistory` に渡して読取りだけを行う。起動時の復元では対象原資ごとに Grant 履歴も検証する。完了済み root の欠落 pending を正常な停止処理として再作成しない。元の所有権や DB 自体が読めない場合は取得を拒否する。
- `/subagent activation show <root> --format json` は当該 owner の **C/S と独立証跡** のみを `data.admissionIntegrity` で診断する。M を含む結果は graph 側で確認する。照会成功は R23 の 0、保留を data に示す。変更の不確定・競合は従来の 6。停止の配送確認、課金、利用可能な権限をこの表示から推測しない。
- schema 38 のまま。独立ファイル生成と M/C/S は別の確定境界である。集約直後の障害や未作成・失われた最終証跡を過去の M だけから再作成しない。独立保管域の書換えや全 DB と証跡の一斉巻き戻しまで検出する保証はない。

## R82

| 責務 | 取得順と読取り範囲 |
|---|---|
| SubAgentDagService | M に元世代の graph と全子を一括保存し、wave 選択、計画順集約、照会を担当。履歴の M を先に読み、M の transaction を保持して親の排他を待たない |
| DagDelegation | 選択内容、元 M 行、wave ごとの入力、受領待ち、親への移管と usage 投影を調整。依存参照と集約で正規投影を再確認する |
| ParallelSubAgentDelegator | batch の入場制限と最大2 worker。権限検査は起票スレッドから貸し出さず、親の callback から同じ受付を指定する |
| ParentBoot・ParentActivation | installation の mutex で停止と発行を直列化。所有権、root witness、C の現在性、Host の設定・M、C の元 batch、子 witness、S を検査。C、M、S それぞれの transaction は独立。HTTP の予約はその内側で writer を取り、S 意図を確定してから M と親へ進む。Local の起動・採用では親の排他の内側で設定を検査。外部応答の待機と worker の join は guard の外 |
| ParentAdmissionProof・台帳 | Goal と共有する対象 root の S 読取り。対象の採用時と発行時に原資を検証。通常の履歴照合は最大16受付、対象 Attempt ごとに最大16 Operation と必要な witness、保護版に限定。起動時の原資照合は同一 scope をまとめる |

n を node 数、g を root guard 通過回数、e を依存辺数とする。各 guard は M の一括読取りと C/S の受付照合、最大 n 子の独立ファイル確認を含む。行数として概ね O(g × n)。各 node が定数回 guard を通る場合だけでも O(n²) 相当となり、依存の再投影、複数 ordinal、失敗処理で g はさらに増える。依存参照は同じ wave ではまとめ、異なる wave では再検査する。入力構築には e と読んだ本文量が効く。これらは索引、DB サイズ、保護保存、Grant 履歴の走査、OS のファイル待ちを含む時間計算ではない。特に履歴の長い共有原資での発行・検証と、同じ installation を争う worker の待機に注意する。

[性能評価と改善 #699](https://github.com/mikoto2000/rei/issues/699) は未解決のまま追跡する。同じ資料・モデル fixture で node 数1、4、8、16と worker 数1、2を組み合わせ、通常 DAG と管理 DAG を比較する。graph・Grant・Operation の履歴量と競合を段階的に増やし、独立 witness 読取り数、DB query 数、transaction と root guard の保持時間、worker 待ち、SQLite busy、起票・claim・採用・集約の p50 / p95 を測る。長期の DB・独立証跡・ACK 履歴・保護応答版の容量を追う。現在性を失うキャッシュ、検査の省略、根拠のない削除は行わない。

## 引き継ぎ

8-C3 の Scheduler は予定発火単位の所有権・再配送キーを固有に定義する。明示した依存先以外の開示禁止、停止先行、部分確定の保留、履歴と現在証明の分離、照合コスト測定を引き継ぐ。Goal 配下の並列 DAG、動的追加、後続 Caller、旧系列の移行は未実装。9 では M/C/S と独立保管域の復元順、既存保留と承認・利用済み枠、writer 排除を維持し、旧履歴に証跡を後付けしない。
