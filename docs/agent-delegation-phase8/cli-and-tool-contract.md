# 利用者操作と Tool の境界

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

8-E は [R98〜R102 の契約](implementation-progress/review-r98-r102.md) を適用する。人が受領後に一件ずつ confirm-resolution を行う。親 Tool の結果取得には引用元各版の許可を要する。

追加開示では [R94 の照合状態](implementation-progress/review-r93-r97.md#r94) を確認する。保存状態 COMPLETE からの成果再提示はしない。

8-D の response は同じ本人・元の限定経路だけ。通常配布では選択できない。 [8-D の適用条件](implementation-progress/phase-08-d.md#利用と停止)

管理対象の所有者照会と既存 polling の区別は[8-C4 の実装記録](implementation-progress/phase-08-c4.md#適用範囲と操作)を参照。実環境 NOT READY。

[管理予定の診断](implementation-progress/review-r83-r87.md#r84-拒否と不明)では未起票の証明がある REJECTED は NOT_ISSUED と表示する。先行 receipt、due、残数の不整合は保留 6。Host 不在で通常経路に切り替えない。

管理 DAG は [履歴照合と公開範囲](implementation-progress/review-r78-r82.md#r81) に従う。汎用の子取得から v2 の元行は取得できない。

[Goal の残枠と移管明細](implementation-progress/review-r73-r77.md#r75)、[受領の整合性と照合手順](implementation-progress/review-r73-r77.md#r76) を参照。進捗の内容一致と業務達成を区別する。

実装済みの 8-C1 の操作と利用制限は [Goal の手順](implementation-progress/phase-08-c1.md)を参照。通常配布での選択は無効。

8-B の [管理操作と実効値](implementation-progress/review-r68-r72.md#r71)で審査担当の maximum と原資の executionLimit を区別する。[旧系列の照合](implementation-progress/review-r68-r72.md#r70)は owner 限定。保留解除と Host の実行 Policy 更新を一般 CLI や Tool に公開しない。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。通常配布では親を一般開放しない。root の照会・照合は発行や再接続を許可しない。

[既存 Shell](../agent-delegation-phase1/implementation-progress/phase-05-product.md)を基準にする。以下の操作表は 8-0 時点の**設計案**。当時の未実装候補を含む。実装済みのコマンドと引数は[各段階の実装記録](implementation-progress/README.md)を参照する。入力 ID は常に認証済み Project / Session / principal と突合する。

## 共通の送受信

[DelegationCliResult](../../src/main/java/dev/mikoto2000/rei/subagent/DelegationCliResult.java).Envelope の apiVersion = `rei.delegation/v1`、code、message、data、diagnostics、actions、correlationId を継承。新操作の `--format json` は同じ構造。[DelegationProblem](../../src/main/java/dev/mikoto2000/rei/toolcontract/DelegationProblem.java) 準拠で 0 は成功・受付（ACCEPTED は完了を意味しない）、1 内部・実行失敗、2 入力・設定不正、3 認可拒否・承認必要、4 能力非対応・未検証、5 一時利用不可・期限・取消要求、6 版競合・結果不明。照会成功は 0 で data に保留状態、未確定な変更結果は 6。既存の経路判定前の Picocli エラー、旧出力と終了コードを変更しない。

表の「本人」は owner の操作権を持つ人。「親」は権限内の host callback。「人」は人間専用の確認画面・認証済み操作。「管理」は運用権限。「自動」はホストが確認した起票。人の代行は不可。照会は毎回現在権限を確認、承認・予約・外部通信なし。機密本文は明示された保護閲覧だけ。存在を開示できない ID は一律拒否。変更には host の command receipt、期待 revision と canonical 入力 hash。作成は受理前に発行した要求キー、既存対象の遷移は (対象,版,目的,決定) で重複排除。同じ入力は既存結果、異なる入力は 6。下表は主な拒否例を番号で表す。

## 管理と上位操作

| 作業・操作 | 主体・入力 | 作用と承認 | 再配送・出力 / 主診断 |
|---|---|---|---|
| A 既存 `/subagent plan`、`run --plan` | 本人、agent・task・profile・source、plan ID | 固定計画と開示、単発人間決定または既存範囲の許可後に予約・発行 | 同一 plan を再発行しない。attempt、承認要求 3、競合 6 |
| A `/subagent activation show <receipt>` 案 | 本人、元受付 | 上位 ID、親と子、消費の安全な表示だけ | revision と照合先。別 owner 3 |
| A 既存 `/subagent attempt disclosure / show / stop / reconcile` | 本人、attempt、開示は source 指定 | 開示・状態、停止フェンス、ローカル照合。再送なし、停止に再承認不要 | 同じ版に一度。停止要求 5、未知 6 |
| A 既存 `attempt run-again` | 人、旧 attempt と独立性 | U3 適合時だけ別計画、別承認と枠 | predecessor 一意。旧未知を維持、共有副作用 6 |
| B 既存 `/subagent grant list / apply / revoke` | 本人、設定名と期待版。新規系列は管理者の原資・用途確認も必要 | list は mode と lineage 履歴。apply で許可対象を提示、`/approval approve` 後に同じ apply で確定。revoke は即時失効 | 同一 decision 一回。重複 6、未承認 3、single 制限 4 |
| B 既存 `budget usage / holds / exposure` | 本人、attempt | 口座の共通拘束、当該 Grant 全期間・発火・親別の残、既知小計と unknown を区別 | 当人の関連だけ、所有権不明 5 |
| B 既存 `budget release-hold / add-budget / add-parallel` | 運用権限のある人、attempt・理由・量・単位・期限 | 別承認後の同じ操作だけ。未対応 Backend へ拡張しない | operation と種別で一回。Strict 不成立 4 |
| A〜F `backend route activate / suspend / rollback`、safety、config | 管理、人の Shell、profile・対象・revision | 配備確認と停止管理。入口ごとの受付を閉じる案。承認・原資移行を代替しない | 現行状態か不一致 6。証拠不足 4。validate / offline は静的 |
| C1 既存 `/goal run / progress / verify / cancel / reconcile` | 本人または正規継続、goal ID・claim | 目標の進行と検証。外部は Goal 明示 Grant。照合は人のみ | 元開始と保存 step。進捗・保留、失効 3 / 未知 6 |
| C2 `delegateTaskGraph / getSubAgentGraph / resumeSubAgentGraph` | 親、仕様 / graph ID / revision。resume は既存の正確な人間要求 | graph 保存、状態、残 node。外部は DAG 明示 Grant | node receipt と結果 hash、依存保留 6。新しい slash command は不要 |
| C3 [管理対象の /timer](implementation-progress/phase-08-c3.md#shell) | 本人・Project・Session。新経路の登録は Host、一覧は list --managed | 人の有効化と自動 Grant を別に確認。cancel は将来分、stop は元 run を指定。LLM に管理機能を渡さない | show・history・reconcile で元 due、世代、実開始、停止、使用量、採否、照合結果。保留 6 |
| C4 既存 `/dot request / requests / status / result / cancel / verify / resume` | 本人、request ID と検証対象。親は許可された依頼だけ | 人の検証・再開と自主実行の許可を分離。polling 側は従来の MCP 権限のみ | request / submission receipt、検証・再開状態、権限 3 / 重複内容差 6 |
| D `/subagent attempt disclosure` 拡張案 | 本人、attempt と開示 ID、期待版 | 加工済み内容・宛先・費用影響を確認。追加決定は既存 Approval、拒否・期限で送らない | 同じ送信権一つ。許可不足 3、待機不能 4 |

## 業務 CLI 案

各行の先頭に E は `/review`、F は `/implementation` を付ける。`id` は業務 request。すべての変更は対象 revision と上記 receipt を照合。approval ID と対象 digest は画面で確認させる。評価と受領・Git の決定を同じクリックで同時発行しない。

| 作業・動詞 | 主体・入力 | 副作用と承認 | 出力 / 拒否 |
|---|---|---|---|
| E request / tutorial request | 本人・親、対象・基準・教材順 | 起票のみ | id、rev / 範囲 2 |
| E plan | 本人、id・資料・profile | 固定計画、単発承認要求 | plan と公開目録 / 変更 6 |
| E run | 本人、id と plan | 承認済み一回発行 | attempt / 3・6 |
| E status | 本人・親、id | 履歴・検証済み参照、詳細は本人のみ | 版・指摘・保留 / 3 |
| E accept | 人、id・結果 digest | 受領 CAS | 受領版 / 評価不足 3・競合 6 |
| E rerun | 本人、id・旧指摘・新資料 | 新 revision の起票。再計画・別承認まで未実行 | 旧新対応 / 6 |
| E propose-fix | 本人・親、id・finding | 提案依頼。外部生成は別 plan / run、Change Set まで | 依頼または提案参照 / 3・6 |
| F request | 本人・親、仕様・由来 | 起票のみ | id または要確認点 / 2 |
| F plan | 本人、id・repo・範囲・recipe | base と計画固定、実行なし | plan digest / 4・6 |
| F status / diff | 本人、id。親は status の許可済み結果のみ | 保護閲覧 | 進捗・差分 digest / 3 |
| F approve-run | 人、id・plan digest | 既存承認の実行決定を束縛 | 決定 ID / 3・6 |
| F run | 本人、id・承認版 | 隔離領域、提案とホスト適用 | 子と patch 参照 / 4・6 |
| F cancel | 本人、id | 未実行を閉じ子停止。削除なし | 取消受付 / 5・6 |
| F test | 本人、id・patch digest | 承認内 recipe のみ。追加実行は新しい許可 | 検証と artifact / 1・3 |
| F evaluate | 本人、id・artifact | 独立評価受付。追加外部開示は別承認 | verdict と根拠 / 3・4 |
| F accept / reject | 人、id・artifact・評価版 | 採否 CAS、Git は動かない | 受領または却下 / 6 |
| F commit | 人、id・artifact・期待 ref / head | 専用決定を取得して一回の claim | OID / 3・6 |
| F merge | 人、id・commit・期待両 ref と base | 別決定、保護検査、CAS | 統合 OID / 3・6 |
| F reconcile | 人、id・claim | 証拠と ref の照合・結果補記だけ | 確定または保留 / 6 |

親 callback は A の認可済み delegateTask、C の起票・参照、E/F の request・権限内 status / 結果参照・提案依頼に限定。外部 Runtime は D の専用関数以外に触れない。管理、本人の開示、承認、業務採否、Git、U3 は登録時と実行直前の両方で拒否する。旧 `/agent`、`/material-review`、通常チャットの会話選択・Checkpoint 再開に新構文を重ねない。

## 既存チャネルとの接続

R14 の `prepareImplementation` は F request の作成と仕様・実行条件 preview、`getImplementationStatus` は F status の read-only 表示に対応させる案。既存の prepareCodexImplementation / requestCodexImplementation の意味を変更しない。新しい親 Tool に実行権を付けない。review 作成・参照でも同じ制約を適用する。Web は認証した principal、expected revision、idempotency key を共通 Application に渡し、Native は状態確認と人の承認画面を優先。機能未提供の画面を代理決定で補わない。`/resume` には [ResumeConversationCommand](../../src/main/java/dev/mikoto2000/rei/ui/shell/ResumeConversationCommand.java) の会話選択 alias と [ResumeCommand](../../src/main/java/dev/mikoto2000/rei/checkpoint/ResumeCommand.java) の既存タスク操作がある。いずれも変更しない。

## 診断と通知の追加案

| 表示先 | 本人に返す状態と次の操作 | 管理者の照合情報 |
|---|---|---|
| activation show / attempt show / 親通知 | 「停止要求を受け付けました」「発行と採用を停止しました」を区別。子ごとの停止要求、Runtime 受付、外部終了不明、課金不明、既採用・投影抑止を別表示。未確認は reconcile | 元停止 intent、S 確定版・receipt、epoch、未配送、復元差異と隔離理由 |
| 親の Tool 応答 | 同一受付なら同じ receipt と許可済み状態のみ。内容差は競合 6、対応不明は照合、別 owner は 3。通知は owner・宛先・状態版で一回 | step、元順序、digest、Checkpoint 版、送達不明。通知から再実行しない |
| grant list / apply / revoke | [R58](standing-grant-design-r34.md#r58-用途の確定と管理操作) の継続または独立新設、purpose、系列、表示名、設定版と承認版、失効、同一性不明・保留、残枠。新設と再承認は専用の人の確認画面 | 権限のある原資審査担当に限り旧系列との比較根拠・時点・判断履歴。表示名から自動選択不可 |
| budget usage / holds / exposure | Attempt、親残枠、Tool、発行済み Operation、占有中の実体・turn、未終端 Operation、予約中・未確認曝露、観測小計、確定・不明を単位別に表示。各上限・残数・Strict / Observed、他 owner 由来は共通拘束の有無のみ | 同一物理枠への関連、P/D と予約変換、終端の対象、usage の重複排除 |
| 追加開示 | 宛先、必要な人間決定、最短期限と残時間、送信枠、実体消失・送信権閉鎖を表示。「遅れて承認しても送信されません」。本文は権限付きの明示閲覧だけ | K と D、決定参照、失効理由、送信未確認。RPC 生データ・秘密を通知しない |
| implementation status / evaluate | 主体独立性、実効 Policy と SAME / DISTINCT / UNKNOWN、選定・除外理由、受領不可の理由。限定完成、実機、経路別同等性、撤去 HOLD と維持入口 | 根拠版、候補集合・評価者の監査参照、Git claim。本人にも別所有者の候補・評価本文を公開しない |

通知は保存済み状態の案内に限る。管理者でも他者の資料・消費明細・評価内容の閲覧は別権限が必要。親 Tool から Grant 管理、追加承認、評価者変更、業務受領、Git 決定を実行できない。

## 8-E の操作例

明示した Host での /review、別評価、再レビュー、提案、親の四操作は [8-E の記録](implementation-progress/phase-08-e.md) を参照。

## 8-F の本人操作

[正確な引数、応答、停止と照合](implementation-progress/phase-08-f.md#本人の操作)を参照。新しい implementation は明示登録した本人の Shell に限る。親 Tool の追加、通常配布への登録、権限移譲は行わない。

## 8-F 独立レビューの反映

試験 Host の [cancel の応答、旧版照会と次版起票](implementation-progress/review-r103-r107.md) を参照。本人向けの操作に限定し、モデル用 Tool を追加しない。
