# Phase 7-B レビュー判断 R51〜R55

対象は Claude Code 2.1.341 の手動・固定資料レビューである。人間承認、予算予約、operation claim、独立 witness と schema 35 の Session owner を経て発行した一つのプロセスだけを観測する。実環境は **NOT READY**。限定製品経路の判定と回帰試験の件数は[検証記録](review-r51-r55-verification.md)に示す。

## R51　使用量の単位

固定した Agent SDK 0.3.341 の配布物の `package.json` には `claudeCodeVersion: "2.1.341"` がある。対応する `sdk.d.ts` の SDKAssistantMessage、SDKResultSuccess、SDKResultError、ModelUsage、NonNullableUsage と、公式のメッセージ・課金説明を照合した。実機の無認証検証は [7-B の履歴](phase-07-b-verification.md) を参照。非公開の CLI 内部リトライ、実口座での使用量の完全性、実際の請求との一致は確認できていない。[固定版](https://github.com/anthropics/claude-code/releases/tag/v2.1.341)・[型定義](https://unpkg.com/@anthropic-ai/claude-agent-sdk@0.3.341/sdk.d.ts)・[公式の会計説明](https://code.claude.com/docs/en/agent-sdk/cost-tracking)

| 観測元 | 集計範囲 | Rei での使い方 |
| --- | --- | --- |
| assistant.message.usage | API メッセージ／step。同じ message ID で複数ブロックが配信される。request_id は任意。公式資料では step の出力トークンが暫定値となる場合がある | 同じ Session 内の message ID と任意の request ID で区別する。値のない項目を後から補完できる。既報値と異なる再配送には訂正順序の保証がなく、異常として先の値を保全する |
| result.usage | メインループの当該ターン。Task 子エージェントや補助呼び出しを除く | 元の result UUID に基づく独立した観測。同じ結果の再配送を加算しない。assistant の cache や出力を result に補入しない |
| result.modelUsage | query のモデル別累計。補助、子エージェント、打ち切り時の推計を含み得る。resume や clear で対象期間が変わる | 固定モデルの許可項目だけを内訳に保持。thinkingTokens は outputTokens の内数、TTL 別 cache 作成は cacheCreationInputTokens の内数。主ループ小計への加算はしない |
| result.total_cost_usd | query の CLI 報告推計額。異常終了直後の result には合成ゼロが入り得る | 初回の有効な報告額と同値の再配送・欠損の補完を許す。確定請求額と Provider 発行回数は不明のまま |

各観測内で input、output、cache read、cache creation の既報の非負整数を扱う。API の通常入力・cache 読み取り・cache 書き込みは別区分である。明示のゼロを保持し、null と省略では既知値を消去しない。全欠損では小計が存在しない。負数・型不正・64 bit の値または加算のオーバーフローは拒否する。数値の変化を差分とする契約はない。部分オブジェクトで入力・出力の必須情報が最後まで揃わなければ成果採用を閉じる。金額の比較では十進数の精度を維持する。[API Usage](https://platform.claude.com/docs/en/api/messages/create)・[cache の入力区分](https://platform.claude.com/docs/en/build-with-claude/prompt-caching)

`observedTokenSubtotal` は第一のメッセージ系列または主ループ result で単独に得た最大の既報小計で、`subtotal_source` がその出典を指す。異なる系列の値を足し合わせない。例えば assistant の 100＋20 だけが届き、result に金額 0.01 USD だけがある場合、小計は120、CLI 報告額は0.01、確定使用量・請求額は不明となる。実際の消費の下限・上限をこの小計から請求に適用できない。

## R52　追加証拠の保存と照会

以前は result にトークン項目がないと、先行する sample が存在するだけで金額・UUID・内訳を落としていた。現在は同じ操作の parser が、観測ごとに検証済みの証拠全体を journal へ渡す。以前の SQL でも既存 subtotal が NULL なら JSON を更新できた。一方、既知小計に対して次の subtotal が NULL の場合は更新を抑えていた。現在の SQLite は小計の単調性と証拠 JSON の更新を独立に処理する。変更可能な writer は元の instance・operation・epoch に束縛される。別 Session の一意制約と所有者照会は引き続き有効。schema 35 のままで migration や既存行の書換えは不要。旧形式の JSON にも既存の `reported_cost_usd` があれば予算照会で読む。

- `/subagent attempt show <plan> --format json` と `attempt reconcile` で、Session、message、terminal、anomaly、exit、drain と runtime の usage JSON を照会する。v2 は messages、result_usage、model_usage を分け、相反する会計では先の値と異常を残す。
- `/subagent budget usage <plan> --format json` には observedTokenSubtotal、unknownUsage、reportedCostUsd、confirmedCostUsd がある。confirmedCostUsd は null。外部終端を証明できない操作は `budget exposure` の unconfirmedExternal に残る。
- 証拠 JSON は schema 上限2,048文字。1プロセスにつき最大3組の message/request、メッセージ配列は1,050文字まで。result の識別子・小計・内訳・金額と異常表示の余地を確保する。上限超過は truncated、成果拒否、使用量不明となる。文字数が大きい入力の切り貼りによって無効な JSON を作らない。
- 保存対象は照合済み UUID、文字種と長さを検査した ID、許可した数値と診断に限定する。資格情報混入を検査し、本文、任意モデル名、Tool 引数、Provider エラー、生の標準出力・標準エラーは転記しない。

## R53　追加実行と相関

外部 Session を一意に所有する専用プロセス内でだけ追加観測を受け取る。別 request または別 message の観測では成果を拒否し、正しい Session と検証済み ID に相関した項目は別系列として有限保存する。同じ系列の再配送は一度分の観測である。追加分を確定使用量や確定呼び出し回数に換算しない。request ID の省略は専用の「未報告」の組に置く。モデル不一致では固定モデルと異なる旨を記録し、任意文字列を公開しない。

固定版の assistant は API の BetaMessage を運ぶ。API の `usage.iterations` では、同じ request/message に複数試行が含まれ、`fallback_message` 単独でも切替を示し得る。報告された配列長と先頭2項目の許可カウンタ・種別・モデル一致を、その観測元の内訳として保存する。複数項目、別モデル、fallback・compaction・未知種別は採用を閉じる。上位カウンタへの加算や確定した請求回数への換算はしない。無報告から再試行ゼロを推定しない。[API の試行とフォールバック](https://platform.claude.com/docs/en/build-with-claude/refusals-and-fallback)

追加 turn、retry、supersedes、resume reason、親 Tool・agent の入れ子は許可外。入れ子・別 Session の本文や会計を元の操作へ付け替えない。後続の正常 result は先の成果拒否を解除しない。元の操作を再送せず、停止・失効後は所有済み pipe の有限 drain と台帳の監査権限だけを使う。報告された終端、ホストの成果採用、外部停止、課金停止は個別に判定する。[プロセスと停止の契約](review-r46-r50.md#r47)

## R54　購読経路の移行

旧 `/agent claude` は ClaudeCodeExternalAgentExecutor が公式 CLI の購読ログイン状態を照合し、API／cloud 課金を除外する。保存済み Session は元の所有者・作業範囲・履歴に限定して継続できる。新 Backend は登録済み Anthropic API key と世代・明示モデル・BillingRoute を束縛した新規 Session に限定する。購読枠、API の請求契約、所属組織、モデル利用権、費用負担者の対応は、同じログイン名やモデル一覧からは判断できない。[旧経路の手順](../../claude-code-reviews.md)・[認証方式](https://code.claude.com/docs/en/authentication)

Phase 9 の旧受付停止・撤去前に、既存利用者ごとの購読・課金・Session 継続の同等性を確認する。選択肢は、公式に許可された未改変 CLI の本人ログインを隔離・所有権と両立させる、成立まで旧経路を維持する、または費用の変化を示して本人の明示同意を得て別契約へ移行する、の三つである。第三者製品による購読 token の収集・保存・代理利用に依存する方式は選べない。既存の購読に API key を自動適用しない。[公式の認証・利用条件](https://code.claude.com/docs/en/legal-and-compliance)

撤去判定には、旧新の認証・支払者と利用権、履歴・Session owner、未確定操作と外部曝露、独立 witness、一方の受付停止中に他方が重複発行しない証拠を必要とする。同等性未成立かつ本人の明示同意がない経路は維持する。旧専用データの削除は U4 の独立承認を要する。

## R55　単一曝露スコープの解除条件

全 API 登録が `anthropic-api-shared` を共有する。Profile、実行体、認証世代・Account ID、課金経路名、別名を変えても枠は増えない。実際に独立した支払者にも同じ拘束が及ぶため、他の登録の未確定曝露で実行が止まる場合がある。

| 判断 | 管理対象 | 次に検証する事項 |
| --- | --- | --- |
| R34 | Plan の同一口座に対する複数 Grant | Phase 8 で Grant ごとの期限・失効と、口座共通の予算・曝露を検証 |
| R43 | Copilot の独立 witness 配備ごとの単一支払主体 | 安定した支払主体と登録 lineage、改名、別名、復元・二重登録 |
| R55 | Claude の全 API 登録の単一スコープ | Phase 8 で上位 Run・Grant と共有原資の関係、Phase 9 で正規の分割・統合・移行 |

解除には API key、Workspace、Organization 等の提供元管理単位と実際の支払者・共有利用枠・利用権を突合し、独立した原資または重複を防ぐ検証済み lineage を証明する。管理者が自由に発行する UUID や組織 ID だけでは解除しない。移行には明示承認、元の認証世代・発行 ownership・独立 witness、累積消費と不明使用量・未確認曝露の保全が必要。別名追加・改名・ローテーション・同時発行・中断復旧・片側バックアップ復元を試験する。帰属不明の過去分を各支払者に任意配分できない間は共通拘束を継続する。[R34](review-r33-r36.md)・[R43](review-r41-r45.md#r43)
