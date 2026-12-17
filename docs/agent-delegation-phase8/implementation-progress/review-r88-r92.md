# Phase 8-C4 独立レビュー対応 R88〜R92

[検証記録](review-r88-r92-verification.md)・[初回実装](phase-08-c4.md)・[初回検証](phase-08-c4-verification.md)・[運用](../../dot-polling-delegation.md)

固定 1 member、ordinal 0、並列 1、固定 submission 1 件。人間の部分検証から再判定できる。採用、成功通知、再開受付、worker 入場はそれぞれ高々 1 回。信頼された同一 Shell、同一設置の明示 Host と試験用 Local / loopback Plan HTTP に限る。実環境 **NOT READY**。既存 POLL と HOST は相互に引き継がない。S は storage.db、C は既存の依存・予定・checkpoint の保存先。どの行も独立ファイルも単独では実行権限にならない。

## R88 受付拒否と不明

旧版は claim 証跡の作成後に定員を確認し、S の受付と親版を別々に確定していた。残り一枠を別 Connection の POLL で確保すると HOST だけが PENDING のまま残った。現在は ParentBoot 排他内で、所有者・待機・現在権限を確認してから次の順で処理する。

| 保存結果 | 判断と効果 |
|---|---|
| 満枠、期限前失効、期限到達、checkpoint 更新 rollback | claim なし、元待機と固定依頼、C と S の root・子および独立ファイルの不存在を確認できる時だけ reject 証跡と REJECTED / EXPIRED を残す。permit を外し親の依存を FAILED に通知する。親予算を戻さない |
| 受付確定 | S transaction 内で定員・claim・lease・監査・親版を確定対象にし、最後に独立 claim を同期保存。COMMIT 成功を確認した呼出しだけが元の permit に版を公開する |
| 独立保存後の S rollback、確定応答消失 | 既存の証跡を保持。書ければ UNKNOWN、書けなければ食い違いで保留。確認できない commit から発行権を再作成しない |
| 親停止、claim 後の失効、root 部分確定 | 起票直前と既存の発行・採用境界でも再確認。停止・保留し、原資、Operation、Grant debit、後着会計を維持。root が S に見えないだけで未発行とはしない |

## R89 親再開の照合

旧版で S の status だけを ADMITTED に変更すると、run のない未実行 timer と一致と表示できた。履歴件数の比較だけでも同数の入替を検出できない。現在は [DotResumption](../../../src/main/java/dev/mikoto2000/rei/dot/DotResumption.java) を診断・開示・再配送・dispatch・worker の各境界で使う。

### 許容する対応

各行は前の行までの内容一致を必要とする。正常時の遷移を示す。停止時の例外は表の下を参照。

| 段階 | S の request・member・intent | C・Run | 独立証跡と分類 |
|---|---|---|---|
| 提出 | 固定 request・世代・receipt・応答版 1、NOT_REQUESTED、版・予定・run なし | 元 Run の WAITING、EXCLUSIVE、元 task の版 r | claim は r の event・snapshot・作成時刻を含む。submission、保護応答、停止版、会計を照合。提出前は UNVERIFIED |
| 検証と採用 | 最新検証が VERIFIED の時だけ採用可。採用から通知へ | 元の依存 ID・種別・起票 Run・対象・Project・Session・root に対応 | review 各版、adopt、notify を独立照合。親通知確定は理由・版・時刻を含む completion と COMPLETED が必要 |
| 確認直後 | REQUESTED、r、schedule と run なし | 予定なし、または同じ元 Run の未接続 PENDING 一件 | intent、予約済みなら timer。UNVERIFIED。同じ live permit で元の未完段階だけを進める |
| 予約 | REQUESTED、r、schedule 一件、run なし | PENDING → SCHEDULED。単発、同じ action・作成者・作成日時・due、履歴の状態・時刻・詳細が一致 | timer、linked、activated。接続中は UNVERIFIED、予約確定は MATCHED |
| 発火 | REQUESTED のまま → STARTED と同一 run | RUNNING の履歴詳細は当該 run。投入時の Entry 全体を照合 | dispatch 前の RUNNING は UNVERIFIED。dispatch は schedule・発火 run・履歴に束縛 |
| キュー | STARTED → ADMITTED、run 必須、resumed なし | r+1、元 Run と r からの READ_ONLY、同じ新 Run を登録。timer は RUNNING または COMPLETED | queue を投入前、admitted を受付後に保存。入場前は UNVERIFIED。timer 完了は親完了を示さない |
| 入場 | ADMITTED と同じ run を resumed に一度だけ記録 | 元 Run は待機中、現 Run は QUEUED、r+1 は RUNNING、音声なし。入場後は後続版が存在し得る | enter と S の確定を経て初めて処理開始。履歴一致は MATCHED。親の完了・再実行の許可を意味しない |


- WAITING の head は owner と lease_run がともに空であることを確認する。キューからの入場直前には head が r+1 であり、現在の checkpoint 所有 JVM と予定の run の両方が lease と一致する必要がある。同じ版のまま lease を失っても入場できない。拒否された worker は別 Run の head を中断扱いで更新しない。入場後や停止後は履歴として照合し、古い lease を実行権にしない。
- dispatch 中の排他を worker も取得する。キュー投入の直後に実行が始まっても、ADMITTED の S 確定と独立証跡がそろうまで入場できない。原本は event key と revision の一致を要求し、読める旧版へのフォールバックは証明に使わない。元 Run の WAITING、同一 owner・epoch・現在の member 権限、期限、親受付、設定の許可も入場時に再評価する。予約時の MATCHED は別 boot の live permit を作らない。
- 停止は stop ファイルと stopped を照合する。未発火の intent は CANCELLED にできる。ADMITTED 後の停止では元受付を維持し、入場させず、終了処理で head が進んでも元の受付版を照合する。受理済みかつ未入場なら UNVERIFIED。timer 自体の取消は C transaction 内で同じ設置の permit を失効させる。ここで Host のロックを取りに行かない。取消の rollback も安全側に倒す。取消・失敗を再配送時に観測した場合は closed で再開を閉じる。別 boot に再構成権限はない。
- UNKNOWN や途中段階から新しい権限は生成しない。想定する履歴の欠落、余分な後段証跡、run・revision・receipt の相違、取消済みの復元、ADMITTED なのに未発火といった矛盾は INCONSISTENT として保留する。正常な intent / timer / activation の応答消失は、同じ生存 permit と確定済みの同じ段階を照合できる範囲でのみ進める。C 保存後に独立証跡がない場合は保留する。別 Run を推定せず、同じ dispatch から再度 submit しない。

限定試験では元の WAITING の保存に ConversationAdmissionStore を使い、制御キューで入場を確認する。production の RunRegistry と ConversationInputRouter の両方に同じ受付ストアを設定した構成では、同じ Session の WAITING と READ_ONLY 再開が競合して SessionBusy になる可能性がある。この構成は合格範囲外。実配備前に競合と取消を実証する。制約を緩和せず、既存 POLL の配線は維持する。

## R90 否定的判断

従来は VERIFIED 以外の独立証跡がなく、S を PENDING_REVIEW に戻すと部分検証を見失った。今回の履歴は [DotReviews](../../../src/main/java/dev/mikoto2000/rei/dot/DotReviews.java) に定義した。

1. 人間の確認、Project / Session、固定の依頼者と現行権限、親の依存状態を再確認する。親 LLM、子、worker、MCP に代理検証を許さない。正規化済み note、status、satisfied の内容を識別し、過去版を含む同じ入力は重ねて保存しない。
2. S の review_note は最新のサニタイズ済みメモ・満足条件と、各版の内容 hash 列を保存。過去の平文を増やさない。独立した review1、review2 … に、元依頼の所有者を含む identity、固定 submission の proof、ACK、保護応答 digest、版、直前の証跡、判定、内容 hash を束縛。reviewed は最新の証跡。全版を再計算し、次版が存在しないことも検証する。過去版を上書きしない。
3. 部分検証のみ別内容で継続可能。REJECTED / FAILED は終端。否定通知は同じ判断と依存の FAILED・理由・版を照合する。S 確定後に C 通知が失敗した時は同一所有者・同一判断で未完の通知だけを許し、確定後の片側復元は保留。VERIFIED の採用、親への成功通知、明示的な再開確認はそれぞれ独立している。
4. 再提示時にも採用・親通知の各段階で再開状態を照合する。S の notified は通知意図であり、C の通知完了は別途確認する。肯定と否定のどちらでも、C の依存更新と fact 追加の transaction 内で、commit 前に event・timestamp・理由・版を含む独立証跡を保存する。配送済みフラグは照合対象外。証跡作成前に確実に rollback し依存が未完なら UNVERIFIED として同じ通知だけを補える。通知後の S 監査失敗、C の片側復元や event 差し替えで既存通知を再生成しない。確定前の証跡だけが残った場合も保留する。
5. 証跡だけの残存、別提出からの流用、保持期限後の原本欠落を肯定へ変換しない。POLL の verify には履歴形式や HOST の再判定制約を持ち込まない。schema 39 を維持し追加 migration はない。新形式の証拠がない従来の限定 HOST 行を推測で変換しない。同 schema の旧 Host との混在は許容しない。

## R91 部分確定と運用

初回は S 保存の後、C dependency と S bind を済ませてから所有者を証明していた。途中で失敗すると同じ人も確認できなかった。現在は次の境界を分ける。

| 境界 | rollback・応答消失・復元時の扱い |
|---|---|
| S request と member | 同一 transaction。確定前に元 Run の issuance と request の origin に Project、Session、root、元 Run、期限、receipt を記録。行がなければそこから受付を作らない。独立記録だけ残っても再発行しない |
| C dependency | 失敗・応答消失は S の未公開行と C の元 Run と target を確認。UNKNOWN を再配送しない |
| S bind | task・dependency・元権限の結び付きが欠けていれば保留。origin で本人の照会・停止は可能 |
| owner 保存 | bind 後の ownerKey を確認。未作成でも origin を照合できれば本人のみ停止可能 |
| request 保存 | 固定内容と member・epoch を照合。証拠が欠ければ停止と診断に限定 |
| permit 公開 | 全証明を確認した設置だけが保持。応答が消えても同じ元受付を読み、消えた権限を再作成しない |
| 親 WAITING | 所有権と停止を同じ排他で検査。親が移行できなければ公開・実行を止める |
| request 公開 | S の published=2 と published 証跡、親受付、C 依存が必要。片側だけで claim しない |
| checkpoint 待機版 | 元 task の WAITING と親 Run、S の親受付がそろうまで起動しない。失敗時は保留または未発行を証明して拒否 |

同一 Project / Session の Shell でも owner と origin のどちらも証明できない時は、診断 ADMIN_RECONCILIATION_REQUIRED、配送種別と整合性だけを返す。依頼・応答の開示と停止を拒む。別 Project / Session には所有者情報を返さない。再起動時も同じ証跡が必要。本人確認の前提は引き続き信頼された単一利用者のローカル Shell。

S の request と member の挿入後、origin 保存前に storage.db と同じディレクトリへ `.dot-host-<digest>` を request と元親 Run の各キーで排他作成し、ファイルを同期する。空の印は再利用の拒否にのみ使い、起票、所有、開示、停止を許可する証明には使わない。別の POLL 専用 Repository でも create と claim で確認する。S の rollback や DB だけの復元時に残る印は保持する。不完全な予約は再利用できない。無関係の POLL は利用できる。独立証跡とこれらの印を含めて保全し、DB の復元時に印を上書き・消去しない。ディレクトリごとの巻き戻しや電源断でのディレクトリエントリの耐久性は実配備前の確認事項。

管理者は新規起動を凍結し、旧 writer と別 Host を停止する。S、C、独立領域を同時点で保全し、元 ID、設置、依存、親版、子受付、外部操作、消費、検証、停止、再開を順に照合する。証明できない場合はそのまま隔離し、証跡の作り直し、手動の行更新、別経路への再送、原資の解放は行わない。完全な同時巻き戻しや管理者による全保存先の改変を検知できるとはしていない。

## 四 Caller の再評価

比較の根拠は [Goal](review-r73-r77.md)、[DAG](review-r78-r82.md)、[Scheduler](review-r83-r87.md)、上記の Dot 契約と[同一実装版の検証](review-r88-r92-verification.md)。Goal は目標と Planning Loop、DAG は依存と集約、Scheduler は時刻と次回、Dot は人間検証と親再開を所有する。

| 契約 | Goal | DAG | Scheduler | Dot |
|---|---|---|---|---|
| 正規起票 | 人の Goal と選択 Run | 単独 graph 全体 | 定義と予定時刻 | Shell の入力と固定 member |
| 元世代・定義 | Goal と step | SavedPlan v2 | 定義版・due・発火世代 | 固定定義・generation |
| 所有者と現在権限 | 目標・実行者と構成 | 同じ親と依存・Policy | 元 owner・先行世代と Policy | origin・親待機・member・本人と epoch |
| root Activation | openGoal | openDag | openFiring | openDot |
| durable admission | step・順序 | 固定 node と slot | 発火 receipt の一枠 | 元 Job の dot/v1/0 |
| 親予算・原資 | 元枠を移管 | graph 上限・個別予約 | 一発火一枠 | 親委譲と一 Job 一枠 |
| Standing Grant | goal 用 | dag 用 | scheduler 用 | dot 用 |
| 曝露・使用量 | 原資に未知分を保持 | 兄弟間も共有 | 次回も既消費を引継ぐ | 別名の増枠不可、後着会計保持 |
| 停止・取消 | 選択と親の停止 | root と枝の停止 | 将来分と進行中を分離 | stop・root・worker 入場 |
| UNKNOWN | 受領不明を保留 | 予約済み node を隔離 | 未起票証明と区別 | 未公開・発行不明を再送しない |
| 固定応答 | 保護版と ACK | 保護版・依存 hash | 保護版・発火証明 | 保護版・submission・検証列 |
| 成果受領 | Goal の記録 | C の SAVED と M の receipt | 発火元で次回を確定 | 検証・採用・通知を分離 |
| 再配送 | 元 step | 受領済み node を再発行しない | 同じ due の増分なし | 同じ提出・判断・timer |
| 部分確定 | 予約と ACK を検査 | 未集約を保留 | 先行発火・世代版を確認 | origin から限定診断 |
| 片側復元 | ACK 不一致で停止 | M / C / S を照合 | C / S と世代の証明 | C / S と独立履歴、最新の版と内容 |
| 旧 writer 排除 | S の保護・旧 Host 停止 | 同左と元保存先の排他 | S と C の予定七表 | S の五表、C の既存 timer、旧 Host 停止 |

R34 の七条件、R56〜R58、R68〜R71、R83〜R86 を維持。GrantBook は用途を分け、同一原資を共有する。共通 Host の排他と保護応答・会計を再利用する。Goal 配下の並列 DAG、Goal 付き Dot、複数 member、動的チーム、全 Caller の同時実発行は合格範囲に含めない。

## R92 と後続

[Issue #704](https://github.com/mikoto2000/rei/issues/704) に測定条件、再現手順、受け入れ指標を登録した。0 件と 1,000 件の短い試験から長期性能は推定しない。1 万・10 万件以上、retention、POLL / HOST と四 Caller の競合、SQLite と ParentBoot の待ち時間、p50 / p95 / p99、証跡・監査・保護版・再開の容量を確認する。DotHost の権限制御、DotJob の保護版照合、DotReviews の版数、DotResumption の整合性検査、DotResumeService の C 接続の費用を分ける。履歴検査の省略はしない。

[DAG #699](https://github.com/mikoto2000/rei/issues/699)・[Scheduler #701](https://github.com/mikoto2000/rei/issues/701)・[Windows regression B #703](https://github.com/mikoto2000/rei/issues/703) は個別に継続。[8-D](../implementation-briefs/phase-08-d.md) と [Phase 9](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md) は引き継ぎのみ。
