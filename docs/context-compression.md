# コンテキスト自動圧縮

通常会話は直近の原文を予算内で渡し、以前の決定や調査結果が必要なときだけ履歴を参照します。直近原文の予算には `rei.context-compression.recent-tokens` を使い、送信時はモデル別の入力予算と `hard-limit` を適用します。既存の [原文選択](context-selection.md) とカーソルは保存されます。以下の採点・要約設定は旧方式の記録です。

通常のチャットで使う `searchEarlierConversation` と `readEarlierConversation` は、受付時の Project・会話・Run に固定されます。Tool Discovery が有効なときは `earlier-conversation` の操作セットから利用できます。Tool Discovery が無効で接続先のツール上限に空きがない場合は、登録済みのツールを維持し、履歴参照を追加しません。1 Run につき検索は2回、範囲取得は4回、検索結果は最大8件です。取得量は残り入力予算と累計4,000推定トークンで制限します。検索結果の `source` が出典、`reference` がその Run で使える範囲取得用の識別子です。範囲は Unicode コードポイント単位です。`no_match`、`unavailable`、`limit`、`partial` は取得状況を表します。返却原文は資料として扱います。

旧 JSONL は記録済みの Run ID と完了状態で帰属を確認します。独立通知は通知 ID で識別します。帰属不明の行は保存し、直近の投影と履歴取得の対象から外します。同じ会話のやり取りに保存された原文は引き続き参照できます。

チェックポイントは出典付きの引用を作業履歴とともに復元します。承認済みのモデル入力は承認時の内容で再送し、実際に送信する入力を基準に履歴取得の空き予算と重複を判定します。

`/history search` と履歴詳細、`/memory summarize`、`/sleep` はそれぞれの既存の入口から利用できます。

## 上限超過時の切り詰め（2026-10-31）

古い履歴・実行中の会話を削る際は、射影された各組のトークン数を記録し、削除分を
差し引きます。組ごとにプロンプト全体を再構築・再集計せず、配列の先頭も最後に一度だけ
削除します。履歴から実行中の会話への削除順、ツール呼出と応答の組、最新の組、
システム指示と現在の依頼は維持します。最後には従来どおり全体を再検証します。
200組の回帰ケースでは、推定呼出2,842回で従来と同じ末尾を生成しました。

## トークン概算の再利用（2026-10-31）

tokenizerを使う概算は、同じ本文・ツール定義を繰り返し評価する際に結果を再利用する。
キャッシュは各概算器のメモリ内だけに保持し、最大1,024件・合計1,048,576 UTF-16単位。
32,768文字を超える入力は保持せず、古い項目から追い出す。本文が変われば別に計算し、
失敗した計算結果は保持しない。並行評価中も重いtokenizer処理はキャッシュのロック外で行う。

概算値、wire escaping、入力上限、圧縮条件、LLMに渡す情報は変更しない。
同じ文章100回のfixtureでは実計算が1回になることを確認し、文字数・件数上限、
Unicode・JSON escaping・例外後の再試行・並行利用を検証する。
これはアプリ側の計算回数の改善であり、実LLMのprefill/decode時間の改善率は未計測。

## 履歴組み立ての効率化（2026-10-31）

`ContextHistoryAdvisor` は取得済みのTurn一覧からキャンセル方針を作り、同じ本文を
再取得しない。ログとTurnの対応、およびキャンセル済み時刻の判定には、依頼ごとに
時刻索引を1回作る。各ログに対する全Turn走査を時刻検索へ置き換え、時刻が同じ場合の
最初の所有Run、日時不明の旧データ、時計の逆戻り時の判定は維持する。

SQLiteのキャンセル有無は`EXISTS`、キャンセル方針はRun ID・状態・開始日時だけを
問い合わせ、要求・応答本文のJSONを復元しない。履歴詳細の本文取得APIは継続する。
これはLLMへ渡す情報量を減らす変更ではなく、同じ文脈を組み立てるアプリ処理の削減。
再現テストで履歴取得を2回から1回へ減らし、索引による判定と従来判定の一致、
同時刻・日時不明・SQLite再起動・キャンセル済み履歴の隔離を確認する。

通常の Chat / Agent Run の LLM request 境界で、LLM に渡す Projection だけを縮小する。
永続 Conversation Log、ConversationTurnStore、Working Set は削除・置換しない。
既定で有効。`REI_CONTEXT_COMPRESSION_ENABLED=false` で従来の経路に戻せる。

## 調査結果と設計

- `ChatMemoryConfiguration` の最大100件は `MessageWindowChatMemory` の制限。JSONL の Conversation Log と JSON の ConversationTurnStore は別の永続履歴であり、この変更では保持件数を変更しない。
- 従来の `PromptChatMemoryAdvisor` は履歴を system prompt の文字列へ埋め込むため、圧縮対象の境界が分からない。CHAT では `ContextHistoryAdvisor` が完全な会話ログを sequence 付きの Message として読み出す。途中介入や補助コマンドの結果も含み、ログがない場合は永続 turn を使う。既存の bounded ChatMemory への入出力も維持する。
- `ContextBudgetManager` は未接続だった。request の入力予算と token 推定へ接続し、既存の section 優先順位の逆順ソートも修正した。
- `StagnationChatModel` が明示的な LLM → Tool → LLM ループを所有している。ここで毎回 Projection を作り直し、Tool 実行・イベント発行・進捗更新を終えてから次の request を作る。
- Working Set は従来 UserMessage に付加されていた。圧縮経路では独立した system section とし、LLM request ごとに最新状態を読み直す。Task State、Action Plan、ユーザーの追加指示などの非履歴 context も要約しない。
- `/memory summarize` は長期記憶の候補生成が目的。データモデルは統合せず、共通の `LlmModelProvider` を使用する。要約では memory / skill / tool advisors を通さない。
- Tool Event の本文は120文字程度の要約であり、原文の保存先として使えない。既存の project state 配下に小さな raw result store を追加した。

## 処理フロー

```text
Conversation Log / legacy Turns → ContextHistoryAdvisor → 通常の context advisors
                                                  ↓
User / 完了済み Tool Result → StagnationChatModel の request 境界
                                                  ↓
                  ContextAssembler（会話単位で直列化）
                     ├─ Working Set を別枠で更新
                     ├─ Tool Result 原文保存 / deterministic compact 化
                     ├─ 保存済み Summary + 未圧縮 Messages
                     └─ ContextBudgetManager で推定・判定
                                      ↓ threshold 超過
                            古い prefix の incremental 要約
                                      ↓
                       hard limit 再判定 / recent window 縮小
                                      ↓
                                     LLM
```

元の loop prompt は変更しない。Tool dispatcher には原文の prompt を渡し、モデルだけに Projection を渡す。
会話と実行中の Tool 往復は sequence の寿命が異なるため、会話 Summary と Run observations の二つの cursor を持つ。
次の会話では以前の Run observations も履歴データとして取り込み、会話要約へ統合できる。
これらはいずれも Working Set とは別である。

## 発動条件・設定

`rei.context-compression` で設定する。

| 設定 | 既定値 | 意味 |
|---|---:|---|
| `enabled` | true | 自動圧縮の有効化 |
| `model-context-limit` | 1000000 | モデルの context window |
| `completion-reserve` | 8192 | 出力予約。request の maxTokens が大きければそちらを使用 |
| `tool-reserve` | 4096 | Tool schema 予約。実際の schema 推定が大きければそちらを使用 |
| `safety-margin` | 4000 | 推定誤差への余裕 |
| `threshold` | 900000 | 入力の推定 token 数がこの値を超えると要約を検討 |
| `hard-limit` | 950000 | モデルに送信できる入力 token 数の上限 |
| `recent-tokens` | 12000 | 会話 / Tool 往復それぞれの最近の原文を残す予算 |
| `summary-tokens` | 12000 | 各 Summary の本文 token 上限（Java 単体の既定値は3000） |
| `summary-generation-reserve` | 8192 | 本文とは別に、思考などに確保する生成 token 数。0または `summary-enable-thinking: false` で追加予約を無効化 |
| `minimum-compression-gain` | 0.1 | 最低10%の削減を要求 |
| `tool-result-threshold` | 8000 | 一般ログを抜粋する推定 token 数。ファイル本文・delegateTask / delegateTasks の結果には適用しない |
| `tool-result-tokens` | 2000 | 一般ログの診断・head・tail 本文の予算（参照ヘッダーは別途計測） |
| `summary-timeout-seconds` | 60 | 要約 request の制限時間 |
| `retry-cooldown-seconds` | 120 | 同じ要約範囲の失敗後、再試行まで待つ基準秒数。1〜3600 |

実効 hard limit は `min(hard-limit, model-context-limit - completion - tools - safety)`。
threshold がその上限以上の場合は実効上限の直前に下げる。設定値の `hard-limit` は
`threshold` 以上にする必要があるため、`hard-limit` を 900000 未満に設定する場合は
`threshold` も合わせて設定する。System Prompt 等は実際の Message として計測する。
従来の環境変数 `REI_CONTEXT_MODEL_LIMIT` と `REI_CONTEXT_HARD_LIMIT` は、外部 YAML
などで対応する設定キーを明示していない場合に使われる。`REI_CONTEXT_COMPRESSION_THRESHOLD`
は Spring が直接バインドするため、外部 YAML より優先される。コマンドライン引数で
同じキーを明示した場合は、その値が優先される。

コンテキストウィンドウが 1000000 token 未満のモデルを使う場合は、実際の上限を
`model-context-limit` または `model-context-limits` で明示する。モデル別の設定例を示す。

```yaml
rei:
  context-compression:
    model-context-limits:
      "small-model": 32768
```

既存のモデル設定に context window の値はないため、モデル名から推測しない。
モデル / サーバーが提供する実際の window に合わせて設定する。fallback モデルがより小さい場合は、共通の安全な上限を設定する。

`TokenEstimator` は差し替え可能。既定は ASCII 約4文字/token、非ASCII 約2token/codepoint、message / tool-call の overhead と media 予約を加える概算。
正確な tokenizer ではない。最終 prompt を再計測し、保護対象だけで上限を超える場合は `CONTEXT_HARD_LIMIT` を返す。

要約 request の生成上限は、`summary-enable-thinking: false` を明示した場合は本文上限のみ、それ以外は `summary-tokens + summary-generation-reserve` とする。本文上限と生成上限を同じ値にすると、思考を出力 token に含めるモデルは要約本文の完成前に上限へ達することがあるため、別の予算として扱う。入力 window の計算でも、この生成上限全体を予約する。上限まで長く書くことを避けるため、要約指示では本文上限の半分、最大2000 tokensを目標とする。

受信後は、モデルが報告した出力 token 数から明示された思考 token 数を除き、本文を `summary-tokens` で検査する。思考内訳が不明・不正なら全出力 token 数で保守的に検査し、使用量自体が返らない場合は `TokenEstimator` による推定を使う。Run / Goal の使用量には思考を含む全使用量を計上する。

`summary-generation-reserve` の環境変数は `REI_CONTEXT_SUMMARY_GENERATION_RESERVE`。モデルの対応する最大出力に合わせて設定する。生成上限の増加は本文の保存上限を増やさず、完了を保証するものでもない。出力が `length` で終了した不完全な要約は引き続き採用しない。

## Summary・原文の保存

`<rei.data-dir>/projects/<projectId>/state/context/`（project なしでは `<rei.data-dir>/state/context/`）:

- `summaries/<scope UUID>.json`: summary、throughSequence、updatedAt。temp file と atomic replace で保存。
- `results/<conversation UUID>/<result UUID>.json`: toolName、toolCallId、完全な rawResult。

会話 cursor は JSONL の会話内 sequence を基準にする。新規ログには単調増加の sequence を追加し、再起動や時計の巻き戻りでも cursor を維持する。sequence がない既存ログは読み取り時に順序を割り当て、ファイルは書き換えない。
ログと legacy turn の cursor 名前空間を分離する。各履歴レコードに原文と Run observations 用のスロットを割り当てる。
Run cursor は同じ Run 内の request segment と message 位置。出力上限によるサブゴールへの分割でも sequence を再利用しない。
event stream の sequence とは独立している。既に summary に反映された範囲は再要約しない。

再起動時は Summary を読み直す。Run 自体の再開は既存同様に対象外。
ログも ConversationTurnStore もない従来の会話は bounded ChatMemory を互換入力として使う。既に失われた過去の memory を復元する処理は追加していない。
`/history` と既存の履歴検索は元の保存先を引き続き使う。

## Tool Result

小さい結果は同じ Message のまま。大きい結果では command / status / exitCode / failure / test summary 等を選び、head と tail、tool 名、call ID、rawResultRef を保持する。
JSON の stdout / stderr 内の改行も診断行の抽出に利用する。LLM による追加要約は行わない。
Tool 完了時に原文を保存し、returnDirect の結果も保存する。

AI は `readRawToolResult(rawResultRef, offset, limit)` で原文をページ取得できる。limit は1〜16000文字。
取得先は現在の conversation に限定する。巨大出力の取得自体も次の request で再度予算評価される。
本文を通常ログやイベントへ出力しない。raw store は既存履歴と同様にローカルの原文データである。

## キャンセル・並行性・失敗時

- 同じ conversation の read → 要約 → commit を interruptible な striped lock で直列化する。
- 要約は親の reactive subscription の interruptible worker で実行する。親の dispose により要約 stream も停止する。
- 保存前の cancellation check と commit は Run の monitor 内で行い、cancel 後の遅延保存を防止する。
- 要約 request も Run の LLM call budget を消費する。上限超過・キャンセルを通常の要約失敗として握りつぶさない。
- 各境界で会話・Runにつき最大1回の要約。要約入力もモデルの window に合わせて prefix を制限する。
- 失敗、空出力、出力上限、削減率不足、要約 timeout では既存 Summary を保持する。
- 同じ要約範囲で失敗した直後は LLM 呼び出しを繰り返さない。`retry-cooldown-seconds`（既定120秒）から待機を始め、連続失敗ごとに2倍、最大8倍まで延ばす。再試行待ちの通知は一度だけ出し、各 request で同じ通知を増やさない。
- タイムアウト・出力上限・要約の長さ・削減率不足で失敗した場合は、次の要約対象を半分に縮める。最小の候補予算は `summary-tokens` の2倍と1024の小さい方とし、完結した Tool 往復の境界を守る。最初の完結した往復だけでも予算に収まらない場合は、要約用の履歴データをページに分割する。ツール呼出しの引数・応答・役割・IDを含む全内容を順番に渡し、各ページは入力予算内に収める。ページをまたぐ処理もツールを実行せず、全ページ成功後にだけ往復全体のカーソルを保存する。途中失敗・取り消し・予算到達時は旧要約と原履歴を保持する。
- 再試行状態は会話の要約範囲、Run、モデル、圧縮設定を区別する。容量を制限したメモリ内キャッシュで管理し、再起動すると待機状態は失われる。保存済み Summary と原履歴は残る。
- hard limit 超過時は Projection の古い会話・完結した Tool 往復を順に外す。Tool call/result の対を分断せず、最新の一往復を保持する。
- それでも収まらなければ明示エラー。System / 現在のユーザー入力 / Working Set を黙って削除しない。

## イベントと UI

`context.compression.started` / `.completed` / `.failed` / `.skipped` を既存 Agent Event API に追加。
beforeEstimatedTokens、afterEstimatedTokens、compressedMessageCount、summaryThroughSequence、固定の reason と安全な details を含む。
token 数は要約する prefix と以前の Summary の合計に対する値で、request 全体の推定値は debug log で確認できる。
owner / runId / timestamp / sequence は既存規約を使い、JSONL audit と SSE / Web DTO を通る。
要約本文・Tool 原文・プロバイダーの応答本文や例外メッセージは payload に含めない。details は対処方法と token 数・上限・再試行待ち時間などに限る。

Shell／簡易 CLI は次のように理由と詳細を表示する。通知は回答のストリームが終わってから表示する。

```text
[context.compression] failed: summary_timeout (要約の制限時間を超えました。…)
[context.compression] skipped: retry_backoff (…)
[llm] request sent (context-summary)
```

要約の LLM purpose は `context-summary` とし、通常回答の `chat` と区別する。使用するモデルと Run／Goal の予算は従来と同じであり、要約だけ別枠の予算になるわけではない。

| reason | 原因と確認する項目 |
|---|---|
| `summary_input_budget` | 要約対象が入力上限を超過。モデルの context limit と対象範囲 |
| `summary_empty` | 空の要約。モデルの応答・出力設定 |
| `summary_too_long` | 要約が保存する token 上限を超過。`summary-tokens` |
| `summary_insufficient_gain` | 削減率不足。`minimum-compression-gain` と `summary-tokens` |
| `summary_output_limit` | モデルの出力上限で終了。思考 token を含む出力設定 |
| `summary_timeout` | 要約の制限時間超過。接続先・`summary-timeout-seconds` |
| `summary_authentication` | 認証・アクセス拒否。接続先の認証・権限 |
| `summary_rate_limit` | 利用枠・呼び出し制限。接続先の利用枠 |
| `summary_model_unavailable` | モデル・接続先を利用できない。モデル名・API・稼働状態 |
| `summary_transport` | 通信失敗。ネットワーク・接続先 |
| `summary_storage` | 要約の保存失敗。データ保存先の容量・権限 |
| `summary_invalid_response` | 不正な応答形式。ツール呼び出しを含まないテキスト応答が必要 |
| `summary_unknown` | 未分類のエラー。モデル設定と接続先のログ |
| `retry_backoff` | 直前の失敗による再試行待ち。details の待ち時間 |

Java Projection と Native Client は unknown event を無視して cursor を進めるため、互換性を維持する。
今回は新しい UI パネルを追加していない。

## 検証・残課題

新規テストは budget 未到達、旧 prefix だけの要約、rolling summary、再起動、履歴保持、縮退、削減率不足、hard limit、Working Set 分離、Tool境界、raw結果保存、診断情報、event DTO、並行要求、実ストリームのキャンセル、ChatClient 統合を対象とする。
TDD の最初の失敗は estimator/policy 未実装、assembler 未実装、loop接続未実装、Web DTO の数値欠落として確認した。

残課題はモデル固有 tokenizer / media の精密な計測、raw result store の容量・保管期限ポリシー、圧縮状況専用 UI、大規模ログ読み取りの索引化。
保存済み原文を削除する cleanup はこの変更では実装しない。

## 後続の共有token予算

RunContextを持つ要約LLMは、既存の呼出回数に加えて[Run／Goalの報告token予算](context-summary-token-budget.md)を消費する。上限超過・使用量不明を通常fallbackへ隠さず、要約後に上限へ達した親モデルを開始しない。不採用・lengthの要約も報告済み使用量を保持する。両上限が既定0なら従来のusage欠落を許容する。


## 長い実行の要約入力を制限する

`rei.context-compression.summary-input-tokens`（既定 `24000`、環境変数
`REI_CONTEXT_SUMMARY_INPUT_TOKENS`）は、前回要約と今回要約する履歴の推定トークン数を制限します。
会話モデルの巨大なウィンドウとは独立した上限です。Tool Call と応答の組は分割せず、
成功した接頭部分だけを保存済み要約へ移し、残りは次回以降に処理します。
システム指示・生成枠・安全余裕は別途確保します。単独の組が収まらない場合は、下記のページ化で処理し、失敗時も原履歴を保持します。

要約専用モデルを使う場合は `summary-model-feature` に `rei.llm.features` の機能名を指定します。
既定の `chat` は会話と同じ接続先・選択中モデルを使います。他の機能を選ぶ場合は、その機能の
接続先・モデルを明示し、`summary-model-context-limit`（既定 `128000`）を実際のモデルに合わせてください。
専用機能の接続先・モデルを両方省略すると、通常チャットの接続先・モデルへ追従します。受付済みRunでは受付時の接続を維持します。専用機能の接続先またはモデルを明示した場合は、その設定を優先し、親会話のモデル名を引き継ぎません。呼び出し・トークン予算は親 Run の枠を消費します。

実運用で入力が十万トークン規模になる場合、例として `threshold: 120000`、`hard-limit: 160000`、
`summary-input-tokens: 24000` から測定できます。モデルの文脈長をそのまま圧縮開始閾値にせず、
応答時間、要約失敗数、入力トークン数で調整してください。既定閾値を変更する必要はありません。

### 大きなツール往復の要約

`summary-input-tokens` は単一のツール往復より小さくても使用できます。通常は完結した往復の境界で対象を減らし、最初の往復自体が大きい場合だけ、要約専用の非実行データをページ化します。過去の要約も含めて省略せずに処理し、各ページの本文要約上限は `summary-tokens`、3000、入力予算の1/4の最小値です。ツールの実行用メッセージと元の履歴は分割・変更しません。

全ページで同じRun／Goal／独立要約予算を消費し、`summary-timeout-seconds` もページごとにリセットせず全体で共有します。安全上、1回の圧縮は最大64ページです。失敗時に部分要約を保存したり、未処理の応答を処理済みにしたりしません。ページ数・呼出回数・時間予算が不足する場合は縮退と診断を維持し、成功を保証するものではありません。

中間ページと最終保存は、同じ本文トークン数の判定を使います。提供元の有効な本文使用量（別に報告された思考トークンを除く）があればそれを使い、不明・0・負の場合は安全側の概算に戻します。日本語などの概算値が本文使用量より大きいだけで、中間要約を拒否しません。次の入力ページを組む際は引き続き概算で上限を確認します。

ページ本文の許容上限と、モデルに求める短さの目標を分けます。目標は本文上限の1/4（最大1000 tokens、最小1）で、継続に必要な決定・制約・未完了事項・参照を優先し、全識別子やログの列挙を避けます。中間要約が実際に上限を超えた場合、または提供元が出力上限で打ち切った場合は、同じページと前回要約を使い、本文上限を保ったまま目標だけ半分にした再圧縮を1回だけ行います。本文の途中切断はしません。再圧縮も同じ呼出回数・使用トークン・全体期限の予算を消費します。認証エラー・タイムアウト・キャンセル・Runの予算停止は再圧縮しません。2回目も打ち切られた場合は `summary_output_limit`、許容上限を超えた場合は `summary_too_long` で終了し、保存済み要約とカーソルを保持します。失敗の詳細にはページ番号・試行番号・実際の本文上限・目標を数値で含めます。設定上限の引き上げは不要です。

### 思考だけで生成上限に達する場合

`summary_output_limit` は、要約本文が長い場合だけでなく、本文を出す前の思考で生成枠を使い切った場合にも発生します。`chat_template_kwargs.enable_thinking` に対応したサーバーでは、次の設定で要約要求だけ思考モードを無効化できます。

```yaml
rei:
  context-compression:
    summary-enable-thinking: false
```

環境変数は `REI_CONTEXT_SUMMARY_ENABLE_THINKING` です。未指定なら提供元の設定を引き継ぎ、追加パラメータを送信しません。共有の通常会話モデルや他機能の設定は変更せず、既存の `extraBody` とテンプレートの他の項目も保持します。対応しない提供元には指定しないでください。変更には更新済みビルドでの再起動が必要です。出力打ち切り時に不完全な要約を保存しない動作と、既存の入力・出力・時間予算は維持します。

`summary-enable-thinking: false` を明示すると、要約要求の生成上限には思考用の `summary-generation-reserve` を加算せず、本文の許容上限をそのまま使います。たとえばページ上限3000 tokensならAPI上限も3000です。未指定・`true` では従来どおり思考用の予約を加算します。上限で打ち切られた本文を保存せず、ページ全体の成功後にだけカーソルを進める規則は共通です。
