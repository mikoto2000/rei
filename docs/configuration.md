# 設定ガイド

[README に戻る](../README.md) · [操作ガイド](usage.md)

初回の起動手順は README を参照してください。このページでは、設定の保存方法と機能ごとの接続先・動作の調整を説明します。

以下の環境変数の例は Bash 用です。PowerShell では `$env:変数名 = '値'` の形式で設定してください。設定後は Rei を再起動してください。

`<rei-data-dir>` は [README の保存先](../README.md#設定とデータの保存先) を表します。

通常チャットのOpenAI API・ChatGPTサブスク・ローカルLLMは[共通接続の利用ガイド](chat-llm-connections.md)を参照してください。`rei.llm.features.chat.active/endpoints`、認証、モデル別の能力宣言、生成設定、CLI/GUIの切替と再開を説明しています。登録内容の変更には再起動が必要ですが、登録済み接続先・モデルの選択は次のRunから反映できます。実サービスの確認状況は[互換性マトリクス](chat-llm-compatibility.md)を参照してください。

## 外部設定ファイル

Rei は起動時に、組み込みの `application.yaml` に加えて、グローバル Rei Data Directory 配下の `<rei-data-dir>/application.yaml` を自動で読み込みます。ファイルが存在しない場合は無視されます。

設定の優先順位:

1. 環境変数
2. `<rei-data-dir>/application.yaml`
3. 組み込み `application.yaml`

外部設定ファイルのパス確認:

```text
/config path
```

テンプレート作成:

テンプレートには、Rei が使用する有効・無効の設定（`enabled` と `notification-enabled`）を含みます。
`rei.web.enabled` は API キーの有無から起動時に自動決定されるため含めません。

```text
/config init
```

`/config init --force` は既存ファイルを上書きするため、設定を作り直すときだけ使用してください。`/config init` は `<rei-data-dir>/application.yaml` と同じディレクトリに `<rei-data-dir>/additional-system-prompt.md` も作成します。
この Markdown ファイルに書いた内容は、既定の system prompt の末尾へ追記されます。空の場合は何も追加されません。

例:

```yaml
spring:
  ai:
    openai:
      base-url: http://127.0.0.1:11434
      chat:
        options:
          model: qwen3.5:9b
      image:
        options:
          model: gpt-image-1

rei:
  llm:
    max-output-tokens: 8192
    output-limit:
      # false でRunの呼出回数上限を無効化。進捗監視による停滞停止は維持。
      llm-call-budget-enabled: true
      # 出力分割と停滞再計画それぞれに独立した上限。共通LLM/token上限は維持。
      max-replans-per-goal: 2
      max-subgoals-per-replan: 8
      max-llm-calls-per-run: 120
      max-tool-argument-corrections-per-run: 10
  image:
    output-directory: ${rei.data-dir}/images
    size: 1024x1024
    response-format: auto
    timeout-seconds: 300
  web-search:
    enabled: true
  interest:
    enabled: true
    notification-enabled: true
    notification-cron: "0 0 12 * * *"
  feed:
    briefing-max-items: 3
```

## 音声入力の自動開始

`rei.voice.auto-start` の既定値は `false` です。設定を省略した起動では、従来どおりマイクを開きません。
対話Shellの起動時に毎回 `/voice on` を入力せず開始したい場合は、
`<rei-data-dir>/application.yaml` の既存の `rei` 配下に次を追加してください。

```yaml
rei:
  voice:
    auto-start: true
    device-id: "ここに /voice devices で確認した完全なIDを指定"
```

有効化前に、[音声モデルの準備手順](voice-input-turbo-fp32.md)に従って固定モデル一式を配置・検証してください。
`/voice device set ID` の選択はそのプロセス内だけなので、再起動後の自動開始には上記の `device-id` が必要です。
設定変更は次回の起動から反映されます。継続的に無効化する場合は `auto-start: false` に戻してください。

- 自動開始は対話Shellが端末・状態表示・送信先Project/Sessionを準備した後に、一度だけ試みます。未選択なら `/voice on` と同様にSessionを作成します。
- Spring Context/Web APIだけの起動や、標準入力のリダイレクト・パイプ、dumb端末では開始しません。入力が対話端末か確認できない環境でも開始しません。対話端末では `System.console()` の有無には依存しません。
- ローカルモデルの整合性検証と初期化は非同期です。準備中もテキスト入力を利用でき、`/voice off` で取り消せます。
- 選択マイク、検証済みモデル、既存の音声実行環境（現在はWindows x64）が必要です。既定マイクへの切替、モデルの自動取得、承認の省略は行いません。
- 不足・破損・初期化失敗は理由を表示し、録音を開始せずテキスト入力を続行します。開始済みの資源は停止・解放後にOFFへ戻します。解放自体の障害は既存のエラー表示で確認できます。
- `/voice off`、終了、準備中の設定・デバイス変更、手動の `/voice on`・`/voice test` を優先します。送信先が準備中に変わった場合も、自動的に新しいSessionへ切り替えません。失敗・取消後に自動再試行はせず、必要なら手動で `/voice on` を実行してください。

`auto-start: true` は起動時の録音開始を許可する設定です。LISTENING後の発話は通常の `/voice on` と同じ経路で会話へ送信されます。
認識確認、呼びかけ、会話スタイル、ツール実行の承認は既存設定を維持します。

## OpenAI 互換 API

利用する機能に合わせて設定してください。通常の対話には接続先・API キー・チャットモデルを指定します。文書検索には埋め込みモデル、画像生成には画像生成モデルが別途必要です。

```bash
export REI_OPENAI_BASE_URL=https://api.openai.com
export REI_OPENAI_API_KEY=your-api-key
export REI_OPENAI_CHAT_MODEL=gpt-5.4
export REI_OPENAI_EMBEDDING_MODEL=text-embedding-3-small
export REI_OPENAI_IMAGE_MODEL=gpt-image-1
```

`REI_OPENAI_BASE_URL` には OpenAI 互換 API のベース URL を設定してください。
サーバーによっては `https://host/v1` まで含める構成が必要です。

環境変数:

| 変数 | 要否 | デフォルト | 説明 |
| --- | --- | --- | --- |
| `REI_OPENAI_BASE_URL` | 接続先に合わせて指定 | `http://127.0.0.1:11434` | OpenAI 互換 API のベース URL |
| `REI_OPENAI_API_KEY` | 必須 | `dummy-key` | API キー |
| `REI_OPENAI_CHAT_MODEL` | 利用モデルに合わせて指定 | `qwen3.5:9b` | chat 用モデル名 |
| `REI_OPENAI_EMBEDDING_MODEL` | 文書検索時に指定 | `qwen3-embedding:8b` | embedding 用モデル名 |
| `REI_OPENAI_IMAGE_MODEL` | 画像生成時必須 | `gpt-image-1` | 既定接続先で使う画像生成モデル名 |
| `REI_IMAGE_RESPONSE_FORMAT` | 任意 | `auto` | 画像生成 API に `response_format` を送るかを制御。`auto`, `b64_json`, `none` |
| `REI_IMAGE_TIMEOUT_SECONDS` | 任意 | `300` | 画像生成 API の読み取りタイムアウト秒数 |

## embedding・rerank の接続先

embedding はチャットとは別の接続先・API キーを指定できます。URL とキーが空の場合は、
それぞれ `spring.ai.openai.base-url` と `spring.ai.openai.api-key` を引き継ぎます。

```yaml
spring:
  ai:
    openai:
      embedding:
        base-url: ${REI_OPENAI_EMBEDDING_BASE_URL:}
        api-key: ${REI_OPENAI_EMBEDDING_API_KEY:}
        embeddings-path: ${REI_OPENAI_EMBEDDING_PATH:/v1/embeddings}
        options:
          model: ${REI_OPENAI_EMBEDDING_MODEL:qwen3-embedding:8b}

rei:
  rerank:
    enabled: ${REI_RERANK_ENABLED:true}
    base-url: ${REI_RERANK_BASE_URL:}
    api-key: ${REI_RERANK_API_KEY:}
    model: ${REI_RERANK_MODEL:}
    path: ${REI_RERANK_PATH:/v1/rerank}
```

例えば embedding を `http://localhost:8001`、rerank を `http://localhost:8002` に分けるには、
`REI_OPENAI_EMBEDDING_BASE_URL` と `REI_RERANK_BASE_URL` にそれぞれの URL を設定します。
各パスには API のパスを指定します。ベース URL に `/v1` を含める場合はパスを `/embeddings`、`/rerank` に変更してください。

`/briefing today` で埋め込み API が HTTP 404 を返す場合は、embedding の接続先とパスが
サーバーの提供するエンドポイントと一致しているか確認してください。embedding のベース URL が空の場合は
共通の `REI_OPENAI_BASE_URL` が使われます。チャットとは別のサーバーで embedding を提供する場合は
`REI_OPENAI_EMBEDDING_BASE_URL` を指定します。ブリーフィングは関連文書の検索に失敗しても
警告をログに残し、関連文書なしで生成を続けます。

rerank は `enabled` が `true`（既定値）で、`base-url` を指定した場合に有効になり、`model` の指定が必須です。
`enabled: false` または環境変数 `REI_RERANK_ENABLED=false` で、接続設定を残したまま無効化できます。
`enabled` を省略した既存設定は従来どおり動作し、`base-url` が空の場合は実行しません。
API キーは独立しており、空の場合は Authorization ヘッダーを送りません。
API には `model`、`query`、文字列配列の `documents` を POST します。
レスポンスは全候補の `index`（0 始まり）と `relevance_score` を持つ `results` 配列を想定します。
文書検索では、候補チャンクを文書単位で集約し、その本文を rerank に送ってから上位件数を選びます。
表示する `score` は従来の検索スコアを維持し、順位だけを変更します。
未設定時や API エラー・不正な応答時には従来の順位を使います。接続タイムアウトは 10 秒、読み取りタイムアウトは 30 秒です。
Web 検索の順位には適用しません。

## 機能別 LLM 設定

LLM を利用する機能ごとに、既定の `spring.ai.openai` とは別の OpenAI 互換 API サーバーとモデルを指定できます。
`base-url` を空にした機能は、原則として既定の LLM 設定を使います。
例外として、`agent-skills`の`base-url`・`model`を両方省略すると、通常チャットで選択中の接続先・モデルを使います。文脈要約も既定の`summary-model-feature: chat`では同じ接続を使い、専用featureを選んでも接続先・モデルが両方空なら通常チャットへ追従します。受付済みRunでは受付時の接続を維持し、専用featureの接続先またはモデルの明示指定は優先します。
機能別に指定した接続先でエラーが発生すると、その機能の処理が失敗します。既定接続先へ同じ入力を再送してよい場合は、`rei.llm.features.<feature>.fallback-to-default: true` を設定してください。画像生成の機能名は `image-generation` です。再送先も入力を受信し、利用料が発生する場合があります。
Computer Use、Activity、非公開の証拠を扱う専用モデルは再送しません。Computer Use の解析失敗時はタスクを `MODEL_ERROR` で終了します。
機能別 `model` を指定している場合、フォールバック時はそのモデル名を既定 LLM へ引き継がず、既定 LLM 側のデフォルトモデルを使います。

```yaml
rei:
  llm:
    max-output-tokens: ${REI_LLM_MAX_OUTPUT_TOKENS:8192}
    output-limit:
      max-replans-per-goal: ${REI_LLM_OUTPUT_LIMIT_MAX_REPLANS_PER_GOAL:2}
      max-subgoals-per-replan: ${REI_LLM_OUTPUT_LIMIT_MAX_SUBGOALS_PER_REPLAN:8}
      max-llm-calls-per-run: ${REI_LLM_OUTPUT_LIMIT_MAX_LLM_CALLS_PER_RUN:120}
      max-tool-argument-corrections-per-run: ${REI_LLM_OUTPUT_LIMIT_MAX_TOOL_ARGUMENT_CORRECTIONS_PER_RUN:10}
    features:
      chat:
        base-url: ${REI_LLM_CHAT_BASE_URL:}
        api-key: ${REI_LLM_CHAT_API_KEY:}
        model: ${REI_LLM_CHAT_MODEL:}
      search:
        base-url: ${REI_LLM_SEARCH_BASE_URL:}
        api-key: ${REI_LLM_SEARCH_API_KEY:}
        model: ${REI_LLM_SEARCH_MODEL:}
      bluesky-reply:
        base-url: ${REI_LLM_BLUESKY_REPLY_BASE_URL:}
        api-key: ${REI_LLM_BLUESKY_REPLY_API_KEY:}
        model: ${REI_LLM_BLUESKY_REPLY_MODEL:}
      image-prompt:
        base-url: ${REI_LLM_IMAGE_PROMPT_BASE_URL:}
        api-key: ${REI_LLM_IMAGE_PROMPT_API_KEY:}
        model: ${REI_LLM_IMAGE_PROMPT_MODEL:}
      image-generation:
        base-url: ${REI_LLM_IMAGE_GENERATION_BASE_URL:}
        api-key: ${REI_LLM_IMAGE_GENERATION_API_KEY:}
        model: ${REI_LLM_IMAGE_GENERATION_MODEL:}
      output-limit-planner:
        base-url: ${REI_LLM_OUTPUT_LIMIT_PLANNER_BASE_URL:}
        api-key: ${REI_LLM_OUTPUT_LIMIT_PLANNER_API_KEY:}
        model: ${REI_LLM_OUTPUT_LIMIT_PLANNER_MODEL:}
```

`rei.llm.read-timeout`（環境変数 `REI_LLM_READ_TIMEOUT`）は、チャット API の通信でデータが届かない時間の上限です。既定は `5m`、設定範囲は `1ms`〜`1h` です。初回応答待ちとストリーム途中の無通信に適用され、データが届き続ける応答全体の時間は制限しません。共通接続・機能別接続・リクエスト記録時のチャット接続に適用します。遅いモデルで120秒付近のタイムアウトが続く場合は、新しい版へ更新して再起動し、必要に応じて `8m` などへ調整してください。Run の予算や機能固有の制限時間は別に適用されます。外部 API 側のタイムアウトは延長できません。

`[llm] request failed` が約301秒で発生し、エラーが `timeout` の場合は、既定の5分間に応答データが届かなかった可能性があります。初回トークンの記録がなければ初回応答待ちです。モデル接続先の稼働状況や処理待ちを確認し、必要なら外部 `application.yaml` の `rei.llm.read-timeout: 10m` などで待機時間を延ばして再起動してください。待機時間の延長だけでは接続先の問題は解消しません。LLM要求と実行全体のタイムアウトは、Web API経由の画面・CLIにも固定の原因と再開案内を表示し、内部例外の本文は公開しません。保存タスクは対象プロジェクトで `/resume list`、`/resume show <taskId>` により状態と再開可否を確認し、`/resume <taskId>` で明示的に再開できます。直前のツールが保存した結果を確認してから再開してください。

`max-output-tokens` は 1 回の LLM 呼び出しで生成させる最大トークン数です。
チャットモデルを使う機能では `rei.llm.features.<機能キー>.max-output-tokens` で共通値を上書きできます。ShowUI の位置特定は128トークン固定です。
出力上限に達した要求は、処理を分割して継続します。`output-limit` で再計画回数・分割数・呼び出し回数の上限を調整できます。

`rei.llm.output-limit.max-tool-argument-corrections-per-run` は、実行前に検出した不正なツール引数を LLM に返して修正させる回数です。既定は Run 全体で10回、`0` は自動修正を無効にします。環境変数は `REI_LLM_OUTPUT_LIMIT_MAX_TOOL_ARGUMENT_CORRECTIONS_PER_RUN` です。不正なツール呼び出し1件につき1回を消費し、1呼び出し内の複数の不備はまとめて1回です。別のツールや同時に出された別の呼び出しも同じ Run の予算を使います。LLM 呼び出し数・トークン上限も引き続き適用します。権限拒否や実行を始めた後の例外は修正対象になりません。

承認からの続行や自動再開では修正枠の消費を引き継ぎ、現在の設定上限から残りを計算します。上限に達した場合は、対象プロジェクトで `/resume <taskId>` を実行すると、現在の設定上限で修正枠が更新されます。累積修正回数と LLM 呼び出し数・トークンの上限は引き継ぎます。外部の `application.yaml` で上限を変更した場合は、Rei を再起動してから再開してください。

対応している機能キー:

| 機能キー | 対象 |
| --- | --- |
| `chat` | 通常チャット |
| `computer-use` | Computer Use の画像解析。ShowUI モードではクリック位置の特定 |
| `computer-use-planner` | ShowUI モードでの操作・対象画面の判断 |
| `search` | `/search` の回答生成 |
| `memory` | `/memory consolidate`、`/memory summarize` |
| `bluesky-reply` | Bluesky リプライ文生成 |
| `feed-summary` | RSS/Atom フィード要約 |
| `briefing` | 日次ブリーフィング生成 |
| `interest-discovery` | `/interest discover` の候補抽出 |
| `agent-skills` | Agent Skills の暗黙選択 |
| `output-limit-planner` | 出力上限到達時のサブゴール再計画 |
| `image-prompt` | 画像生成プロンプト生成 |
| `image-generation` | 画像生成 API |

主な環境変数（既定値は組み込み設定の場合）:

| 変数 | 説明 |
| --- | --- |
| `REI_LLM_CHAT_BASE_URL` / `REI_LLM_CHAT_API_KEY` / `REI_LLM_CHAT_MODEL` | 通常チャット用 |
| `REI_LLM_SEARCH_BASE_URL` / `REI_LLM_SEARCH_API_KEY` / `REI_LLM_SEARCH_MODEL` | 検索回答生成用 |
| `REI_LLM_MEMORY_BASE_URL` / `REI_LLM_MEMORY_API_KEY` / `REI_LLM_MEMORY_MODEL` | メモリ統合用 |
| `REI_LLM_MEMORY_MAX_OUTPUT_TOKENS` | メモリ統合・Work Context 抽出の出力上限。未設定時は `REI_LLM_MAX_OUTPUT_TOKENS` を継承 |
| `REI_LLM_BLUESKY_REPLY_BASE_URL` / `REI_LLM_BLUESKY_REPLY_API_KEY` / `REI_LLM_BLUESKY_REPLY_MODEL` | Bluesky リプライ用 |
| `REI_LLM_FEED_SUMMARY_BASE_URL` / `REI_LLM_FEED_SUMMARY_API_KEY` / `REI_LLM_FEED_SUMMARY_MODEL` | フィード要約用 |
| `REI_LLM_BRIEFING_BASE_URL` / `REI_LLM_BRIEFING_API_KEY` / `REI_LLM_BRIEFING_MODEL` | ブリーフィング用 |
| `REI_LLM_INTEREST_DISCOVERY_BASE_URL` / `REI_LLM_INTEREST_DISCOVERY_API_KEY` / `REI_LLM_INTEREST_DISCOVERY_MODEL` | 興味候補抽出用 |
| `REI_LLM_AGENT_SKILLS_BASE_URL` / `REI_LLM_AGENT_SKILLS_API_KEY` / `REI_LLM_AGENT_SKILLS_MODEL` | Agent Skills 選択用 |
| `REI_LLM_OUTPUT_LIMIT_PLANNER_BASE_URL` / `REI_LLM_OUTPUT_LIMIT_PLANNER_API_KEY` / `REI_LLM_OUTPUT_LIMIT_PLANNER_MODEL` | 出力上限到達時の再計画用 |
| `REI_LLM_IMAGE_PROMPT_BASE_URL` / `REI_LLM_IMAGE_PROMPT_API_KEY` / `REI_LLM_IMAGE_PROMPT_MODEL` | 画像生成プロンプト生成用 |
| `REI_LLM_IMAGE_GENERATION_BASE_URL` / `REI_LLM_IMAGE_GENERATION_API_KEY` / `REI_LLM_IMAGE_GENERATION_MODEL` | 画像生成 API 用 |

出力上限・再計画の環境変数:

| 変数 | デフォルト | 説明 |
| --- | --- | --- |
| `REI_LLM_MAX_OUTPUT_TOKENS` | `8192` | 1 回の LLM 呼び出しの最大出力トークン数 |
| `REI_LLM_OUTPUT_LIMIT_MAX_REPLANS_PER_GOAL` | `2` | 1 回の要求内で許可する再計画回数 |
| `REI_LLM_OUTPUT_LIMIT_MAX_SUBGOALS_PER_REPLAN` | `8` | Planner が返せる最大サブゴール数 |
| `REI_LLM_OUTPUT_LIMIT_MAX_LLM_CALLS_PER_RUN` | `120` | 1 回の要求内で許可する LLM 呼び出し回数 |

## Google Calendar と Google Tasks

Google Tasks は既定で有効です。利用しない場合は `REI_GOOGLE_TASK_ENABLED=false` を設定します。資格情報を用意した後、予定は `/schedule auth`、タスクは `/task auth` で認可してください。

Google Calendar または Google Tasks 連携を使う場合は、Google Cloud で Desktop app の OAuth クライアントを作成し、資格情報 JSON を `REI_GOOGLE_CREDENTIALS_PATH` に配置してください。

手順の概要:

1. Google Cloud Console で対象プロジェクトを作成または選択する
2. 利用する Google Calendar API / Google Tasks API を有効にする
3. OAuth 同意画面を設定する
4. `Credentials` から `OAuth client ID` を作成し、`Desktop app` を選ぶ
5. ダウンロードした JSON を `REI_GOOGLE_CREDENTIALS_PATH` に配置する

```bash
export REI_GOOGLE_CALENDAR_ENABLED=true
export REI_GOOGLE_CREDENTIALS_PATH="/absolute/path/to/google-credentials.json"
export REI_GOOGLE_CALENDAR_TIME_ZONE=Asia/Tokyo  # タイムゾーン
```

Google Calendar と Google Tasks の資格情報と認可情報は、デフォルトではグローバル Rei Data Directory 配下の `<rei-data-dir>` に保存されます。必要に応じて `REI_GOOGLE_CREDENTIALS_PATH` と `REI_GOOGLE_TOKENS_DIR` で上書きできます。

主な環境変数（既定値は組み込み設定の場合）:

| 変数 | 要否 | デフォルト | 説明 |
| --- | --- | --- | --- |
| `REI_GOOGLE_CALENDAR_ENABLED` | 任意 | `false` | Google Calendar 連携を有効化 |
| `REI_GOOGLE_CREDENTIALS_PATH` | 利用時必須 | `${rei.data-dir}/google-credentials.json` | OAuth クライアント資格情報 JSON |
| `REI_GOOGLE_TOKENS_DIR` | 任意 | `${rei.data-dir}/google-tokens` | OAuth token 保存先 |
| `REI_GOOGLE_CALENDAR_DEFAULT_CALENDAR_ID` | 任意 | `primary` | 既定カレンダー ID |
| `REI_GOOGLE_CALENDAR_TIME_ZONE` | 任意 | 空 | オフセットなし日時の解釈に使うタイムゾーン |

テンプレートから設定ファイルを作成した場合、資格情報とトークンの保存先は `google-calendar-credentials.json` / `google-calendar-tokens` です。設定ファイルの `rei.google.credentials-path` と `rei.google.tokens-directory` を確認してください。

### 認可の自動更新

Google Calendar と Google Tasks は OAuth 認証情報・トークン・更新処理を共有します。
認可後は、Rei の起動中に保存済みのアクセストークンの期限を5分ごとに確認し、
残り5分以内（期限切れを含む）ならリフレッシュします。更新結果は既存のトークン保存先に保存されます。
期限が不明な場合も更新を試みます。未認可・リフレッシュトークン未取得・両連携が無効の場合はスキップし、
バックグラウンドでブラウザ認証は開始しません。通信エラー等の更新失敗はログに記録し、次回確認時に再試行します。
認可が失効した場合は `/schedule auth`（Calendar 有効時）または `/task auth` で再認可してください。
手動更新の `/schedule refresh-token` も引き続き使用できます。

| 環境変数 | デフォルト | 用途 |
| --- | --- | --- |
| `REI_GOOGLE_TOKEN_REFRESH_ENABLED` | `true` | 自動更新の有効・無効 |
| `REI_GOOGLE_TOKEN_REFRESH_CHECK_INTERVAL` | `5m` | 期限の確認間隔 |
| `REI_GOOGLE_TOKEN_REFRESH_ADVANCE` | `5m` | 有効期限の何分前から更新するか |

Rei の停止中は更新されません。

## Web 検索

Web 検索は `providers` 配列で設定します。既定では DuckDuckGo のみ有効です。

DuckDuckGo がボット確認ページを返した場合は、検索結果ゼロ件とは区別して
`code=BOT_CHALLENGE` を WARN ログに記録します。確認ページはキャッシュから除去し、
設定された後続のプロバイダーがあれば検索を続けます。プロバイダーが DuckDuckGo のみの場合は
検索失敗として通知します。

DuckDuckGo だけ使う場合:

```bash
export REI_WEB_SEARCH_ENABLED=true
export REI_WEB_SEARCH_DUCKDUCKGO_BASE_URL=https://html.duckduckgo.com/html/
```

Brave も使う場合は `application.yaml` か profile 用 YAML で provider を追加してください。

```yaml
rei:
  web-search:
    enabled: true
    providers:
      - name: duckduckgo
        base-url: ${REI_WEB_SEARCH_DUCKDUCKGO_BASE_URL:https://html.duckduckgo.com/html/}
      - name: brave
        base-url: ${REI_WEB_SEARCH_BRAVE_BASE_URL:https://api.search.brave.com/res/v1/web/search}
        api-key: ${REI_WEB_SEARCH_BRAVE_API_KEY:}
```

主な環境変数（既定値は組み込み設定の場合）:

| 変数 | 要否 | デフォルト | 説明 |
| --- | --- | --- | --- |
| `REI_WEB_SEARCH_ENABLED` | 任意 | `true` | Web 検索を有効化 |
| `REI_WEB_SEARCH_TIMEOUT_SECONDS` | 任意 | `10` | HTTP タイムアウト秒数 |
| `REI_WEB_SEARCH_MAX_RESULTS` | 任意 | `5` | 取得する最大件数 |
| `REI_WEB_SEARCH_DUCKDUCKGO_BASE_URL` | 任意 | `https://html.duckduckgo.com/html/` | DuckDuckGo 検索 URL |
| `REI_WEB_SEARCH_BRAVE_BASE_URL` | Brave 利用時任意 | `https://api.search.brave.com/res/v1/web/search` | Brave Search API URL |
| `REI_WEB_SEARCH_BRAVE_API_KEY` | Brave 利用時必須 | 空 | Brave Search API キー |

## RSS フィード

RSS/Atom フィードは `<rei-data-dir>/application.yaml` または環境変数で設定できます。保存するのは本文ではなく、タイトル、URL、公開日時、取得日時などの最小メタデータだけです。

```yaml
rei:
  feed:
    briefing-max-items: 3
    cron: "0 0 4 * * *"
```

主な環境変数（既定値は組み込み設定の場合）:

| 変数 | 要否 | デフォルト | 説明 |
| --- | --- | --- | --- |
| `REI_FEED_BRIEFING_MAX_ITEMS` | 任意 | `3` | `/briefing today` と `feed summary` で各フィードから扱う最大記事数 |
| `REI_FEED_CRON` | 任意 | `0 0 4 * * *` | 記事を定期更新する日時。既定では毎日 4:00 |

## 興味に応じた通知

過去の会話履歴から興味がありそうな話題を抽出し、Web 検索した有益情報を定期表示する場合は、以下の通知設定を有効にします。通知は標準出力へ直接流し、通知文自体は会話メモリに保存されません。

`rei.interest.cron` は興味更新の定期抽出ジョブ、`rei.interest.notification-cron` は通知ジョブです。周期は独立して設定できます。

```yaml
rei:
  interest:
    enabled: true
    cron: "0 0 7 * * *"
    notification-enabled: true
    notification-cron: "0 0 12 * * *"
```

主な環境変数（既定値は組み込み設定の場合）:

| 変数 | 要否 | デフォルト | 説明 |
| --- | --- | --- | --- |
| `REI_INTEREST_ENABLED` | 任意 | `false` | 興味更新の定期抽出ジョブを有効化 |
| `REI_INTEREST_CRON` | 任意 | `0 0 7 * * *` | 興味を抽出する日時 |
| `REI_INTEREST_NOTIFICATION_ENABLED` | 任意 | `false` | 興味更新通知ジョブを有効化 |
| `REI_INTEREST_NOTIFICATION_CRON` | 任意 | `0 0 12 * * *` | 通知する日時 |

## MCP

MCP サーバーを有効にする場合は、JSON 設定ファイルを用意してください。

```bash
export REI_MCP_ENABLED=true
export REI_MCP_STDIO_SERVERS_CONFIG="file:/absolute/path/to/mcp-servers.json"
```

`REI_MCP_STDIO_SERVERS_CONFIG` には `file:` 付きの URI を指定します。`<rei-data-dir>/mcp-servers.json` は Claude Desktop 互換形式です。

```json
{
  "mcpServers": {
    "filesystem": {
      "command": "npx",
      "args": [
        "-y",
        "@modelcontextprotocol/server-filesystem",
        "/workspaces/rei"
      ]
    }
  }
}
```

登録した MCP ツールは起動時に読み込まれ、通常の AI ツールと同様にチャット中に自動利用されます。設定変更の反映には再起動が必要です。

主な環境変数（既定値は組み込み設定の場合）:

| 変数 | 要否 | デフォルト | 説明 |
| --- | --- | --- | --- |
| `REI_MCP_ENABLED` | 任意 | `false` | MCP client を有効化 |
| `REI_MCP_STDIO_SERVERS_CONFIG` | 利用時必須 | `file:${rei.data-dir}/mcp-servers.json` | MCP サーバー定義ファイル |

## Bluesky 投稿・自動返信

Bluesky 投稿機能と、対象ユーザーへの確率リプライ機能を利用できます。

```bash
export REI_BLUESKY_ENABLED=true
export REI_BLUESKY_HANDLE=your-handle.bsky.social
export REI_BLUESKY_APP_PASSWORD=xxxx-xxxx-xxxx-xxxx
export REI_BLUESKY_MAX_POST_LENGTH=300
export REI_BLUESKY_TIMEOUT_SECONDS=30
```

`application.yaml`（または `<rei-data-dir>/application.yaml`）に `rei.bluesky.reply` を定義すると、対象ユーザーの投稿を定期チェックし、条件を満たした投稿に自動返信します。

```yaml
rei:
  bluesky:
    timeout-seconds: 30
    reply:
      enabled: true
      dry-run: false
      check-interval-seconds: 300
      fetch-limit: 30
      exclude-replies: true
      exclude-reposts: true
      max-post-age-minutes: 120
      generation-timeout-seconds: 1200
      users:
        - handle: "alice.bsky.social"
          probability: 0.25
          max-replies-per-day: 3
```

補足:

- `dry-run: true` の場合、投稿 API は呼ばずログ出力のみ行います。
- 除外条件（repost/reply/古い投稿/既返信）と確率判定、日次上限判定を通過した投稿のみ返信します。
- `timeout-seconds` は Bluesky API への各 HTTP リクエストのタイムアウトです。
- `generation-timeout-seconds` は自動返信文を LLM で生成するときのタイムアウトです。
- 自動返信と手動の AI 返信では、LLM 本文に `</think>` が含まれる場合、最後の閉じタグより後だけを返信に使います（開始タグが欠ける場合にも対応）。未完了の think タグが残る場合や返信本文が空になる場合は、生成失敗として投稿しません。タグのない思考文は、この処理では判別できません。
- 前回の自動返信チェックが実行中の場合、次の定期実行はスキップして WARN ログへ理由を出力します。
- 自動返信と手動返信は、送信前に対象投稿の URI を SQLite に記録して重複送信を防ぎます。同じ DB を使う複数プロセス間でも有効で、URL 指定と URI 指定も同じ対象として扱います。既に返信した投稿への手動返信もスキップします。
- 送信中の通信例外などで成否が不明になった対象は、再起動後も再送を抑止します。送信直前の終了で未送信となる場合もあるため、再試行が必要なときは Bluesky 上の投稿状況を確認してください。API が明示的に失敗を返した場合は送信予約を解除します。
## 記憶の保存タイムアウト

ChatGPT の委譲総期限は `rei.chatgpt-plan.execution.timeout`（環境変数 `REI_CHATGPT_PLAN_EXECUTION_TIMEOUT`）です。既定 `10m`、上限 `30m`。実際はロールの `timeout` と短い方を使い、全グループと修復で共有します。最大値を使う場合は既存の `rei.chatgpt-plan` 配下に `execution.timeout: 30m` を追加し、reviewer ロールも `timeout: 30m` に揃えて再起動してください。[委譲の設定](chatgpt-plan-subagents.md#phase-3-上限付き実行修復比較)を参照してください。

会話が長くなったときの自動圧縮は、[コンテキスト自動圧縮](context-compression.md) を参照してください。
`rei.context-compression` でモデル上限、圧縮閾値、最近の会話・要約・Tool Result の予算を調整できます。
`rei.context-compression.retry-cooldown-seconds`（環境変数 `REI_CONTEXT_RETRY_COOLDOWN_SECONDS`、既定 `120`、指定可能範囲 `1`〜`3600`）は、同じ要約範囲の失敗後に再試行まで待つ基準秒数です。
連続失敗では2倍ずつ、最大8倍まで延ばします。待機中は要約の LLM 呼び出しを省き、保存済み要約を使います。待機状態は容量を制限したメモリ内キャッシュのため、再起動すると失われます。
`context.compression.failed` はタイムアウト、出力上限、削減率不足、通信・認証・保存エラーなどを区別し、Shell／簡易 CLI には安全な対処方法も表示します。要約の LLM request は `context-summary` と表示し、通常回答の `chat` と区別します。

`REI_MEMORY_CONFLICT_TIMEOUT_SECONDS`（既定: `60`）は、記憶候補を保存する前の競合確認の制限時間です。タイムアウトした候補は保存されず、警告が表示されます。

## 非公開 RSS / Atom

読み取り専用 Bearer token を環境変数で参照できます。[設定・CLI / API・安全境界](private-feeds.md)を参照してください。

## Claude Code 外部レビュー

native session継続は `REI_CLAUDE_PERSIST_SESSIONS`、修正案→Change Setは
`REI_CLAUDE_FIX_PROPOSALS_ENABLED`、並列reviewは `REI_CLAUDE_PARALLEL_REVIEW_ENABLED`、
隔離実装は `REI_CLAUDE_IMPLEMENTATION_ENABLED` で個別opt-in（すべて既定false）。
実装には管理者固定の `REI_CLAUDE_IMPLEMENTATION_TEST_COMMAND` が必要。
期限・UUID保存・provider別merge・既存設定ファイルへの追加は[Claude拡張](claude-code-extensions.md)を参照。

`rei.external-agents.claude.enabled` / `REI_CLAUDE_ENABLED` は既定false。`command` / `REI_CLAUDE_COMMAND` はnative `claude`（Windowsは `claude.exe`）。既存外部設定へclaude節を追加すると有効化できる。CLIは2.1.286以上、claude.aiのサブスクリプションで事前ログインし、API/cloud fallbackを行わない。対象のUTF-8 snapshot上限、Tool無効化、Run/Goal予算・履歴・取消は[Claude Code reviews](claude-code-reviews.md)を参照。

## Agent Runの受付上限

SubAgentの永続child checkpointは `REI_SUBAGENTS_DURABLE_ENABLED` で明示有効化（既定false）。
追加token上限は `REI_SUBAGENTS_DURABLE_MAX_TOTAL_TOKENS`（既定0、親Run/Goal予算は常に共有）。
保存容量、UNKNOWN照合、明示再開とTask参照は[Durable SubAgent](durable-subagents.md)を参照。

子の実行依存DAGはさらに `REI_SUBAGENTS_DAG_ENABLED`（既定false）を有効にする。
`REI_SUBAGENTS_DAG_TIMEOUT` は1–120秒（既定120s）。
入力制限、fail-fast、部分継続、保存結果hashと再開は[Durable child DAG](durable-subagent-dag.md)を参照。

保存childの回答・根拠比較は `REI_SUBAGENTS_CONSENSUS_ENABLED`（既定false）、
任意judgeはさらに `REI_SUBAGENTS_CONSENSUS_JUDGE_ENABLED`（既定false）で有効にする。
一致と正しさの区別、入力契約、共通予算は[SubAgent Consensus](subagent-consensus.md)を参照。

Goal/Dependencyの宣言的JSON条件は `REI_PREDICATES_ENABLED`（既定false）で有効にする。

Reflectionのlesson候補管理は `REI_REFLECTION_LESSONS_ENABLED`（既定false）。
人による明示レビュー、反復証拠、反例・修正・鮮度のgateを持ち、自動で長期記憶に保存しない。
操作と制限は [Reflection lessons](reflection-lessons.md) を参照。

通知の `REI_ATTENTION_DELIVERY_PROVIDER` は既定WEBHOOK、Slackを使う場合はSLACK。
`REI_ATTENTION_SLACK_ENABLED`（既定false）、`BOT_TOKEN`、`CHANNEL`、`CHANNELS`（同prefix）を設定する。
既存delivery enabled/Project allowlist/Policyも必要。Slackの送信先とsecretは管理者設定だけで指定する。
receipt・rate limit・UNKNOWN・retryとfixture設定は [Slack通知](slack-notification-provider.md) を参照。

### Repository Map / Change/Test Impact

Repository Map と Change Test Impact の TypeScript 索引は、未設定時は従来の `legacy` を使う。
`legacy` では Tree-sitter のネイティブライブラリはロードされない。

新方式を試すには `/config path` で外部 `application.yaml` の場所を確認し、既存の `rei:` に
次の設定を加える。

```yaml
rei:
  repository-map:
    typescript-parser: tree-sitter-ng
```

同じ配布物の Backend を停止して再起動すると、両ツールで末尾が `.ts` のファイル
（大文字小文字を区別せず `.d.ts` も含む）に新方式が適用される。`.tsx` や JavaScript などは従来の方式を使う。
従来方式に戻すにはキーを削除するか `legacy` を明示し、Backend を再起動する。
CLI や GUI の再接続だけでは反映されない。
環境変数で有効にする場合は `REI_REPOSITORY_MAP_TYPESCRIPT_PARSER=tree-sitter-ng` を Backend の
起動環境に設定する。既定に戻す際は、この環境変数も解除する。
指定できる値は `legacy` と `tree-sitter-ng` で、ほかの値は起動時にエラーになる。
Tree-sitter 版 V1 の動作保証対象は Windows x64。ARM64 では `tree-sitter-ng` の明示設定を
ネイティブライブラリのロード前に起動エラーとして扱い、設定を削除するか `legacy` を選んで
Backend を再起動するよう案内する。環境変数による新方式の指定も解除する。ARM64 で従来方式を
使う場合は、設定なしまたは `legacy` で起動する。
新方式の解析失敗は途中結果の警告として返される。従来方式への自動切り替えは行わない。

`rei.repository-map.persistent-index-enabled`（既定false）は Java のメタデータを永続化する。
解析結果・警告・走査上限は [多言語Map](multilanguage-repository-map.md) を参照。

### その他の設定
version/schema、AND/OR/NOT/型比較/MATCH、UNKNOWNと各上限は[Declarative predicates](declarative-predicates.md)を参照。

`rei.task-manager.enabled=true`（既定false）で認証済みHTTP/Nativeの横断Task一覧・個別操作を
有効化する。設定、保存期間、復元と操作の詳細は[Task Manager](task-manager.md)を参照。

長時間Run中の相談・READ並行・対象Runへの追加指示は `rei.conversation.concurrent-enabled=true`
で明示的に有効化する（既定false）。期限は `rei.conversation.timeout=PT5M`。
API・Shell・Native・状態保存の詳細は[並行会話Run](concurrent-conversation-runs.md)を参照。

既存 `ProjectRunQueue` の受付は、実行中を含めて同Project最大64 Run、
全Project合計最大256 Runに制限される。この上限は固定の安全上限で、追加設定は不要。
通常Chat、Goal、Scheduler、およびHTTPのBackground operationは同じqueueを使う。
上限到達時のHTTP受付は `429` と `Run admission capacity reached` を返す。
拒否されたRunは登録されず、受付成功のreceiptとして扱わない。
実行中Runの取消ではcleanup完了まで枠を保持し、待機Runの取消・完了・executor拒否では枠を解放する。
これは予約の件数上限やモデル予算とは別に、現在の実行queueを制限する。
# PlantUML renderer validation

`REI_DOCUMENT_RENDERER_ENABLED` is false by default. Administrator-selected absolute
canonical `REI_DOCUMENT_RENDERER_PLANTUML_JAR` and optional `REI_DOCUMENT_RENDERER_JAVA`
enable the bounded PNG validation Tool. Blank Java uses the running JVM executable.
Existing Artifact delivery configuration controls publishing verified PNG bytes.
See [renderer validation](document-renderer-validation.md) for limits, security and
the real-renderer test command. No renderer or model is installed automatically.

## 音声認識のLLM補正

`rei.voice.correction.enabled` は既定falseです。マイクOFF時の `/voice correction --enabled=true|false` はプロセス内の切替です。専用接続は `rei.llm.features.voice-correction` に設定し、省略すると通常会話の接続を継承します。有効時はASR原文・限定した文脈・辞書がリモートへ送られる場合があります。timeout、予算、辞書保存先、自動採用と重要操作の確認、メモリ内診断は [音声LLM補正](voice-llm-correction.md) を参照してください。

## sqlite-vec の自動取得

ベクトル DB を初めて開くときに sqlite-vec が未配置の場合、Rei は対応する
バージョンと OS のアーカイブを HTTPS で取得し、同梱の SHA-256 と照合します。
`REI_SQLITE_VEC_RELEASE_BASE_URL` で HTTPS ミラーを指定する場合も同じ SHA-256 が必要です。
自動取得の対象外のバージョンや管理者が配布したライブラリを利用する場合は、
検証済みのライブラリを `REI_SQLITE_VEC_EXTENSION_PATH` に指定してください。

## Web検索の取得件数

`rei.web-search.max-results`（`REI_WEB_SEARCH_MAX_RESULTS`）の既定値は8件です。既存の設定で5件などを明示していれば、その指定を優先します。本文取得数・総通信量・出力トークン上限は変更しません。


### Work Context の分割更新

Work Context は新しい Run の証拠だけを既存の項目へ統合します。
`rei.work-context.batch-evidence-tokens`（既定 `4000`、環境変数 `REI_WORK_CONTEXT_BATCH_EVIDENCE_TOKENS`）で
1回に抽出する証拠量を制限します。実際の分割予算は `max-input-tokens` の3分の1以下です。
前の分割の結果を次の抽出へ渡し、全分割の抽出・検証後に1リビジョンとして保存します。
途中で失敗・取消・競合が起きた場合、既存の保存内容と処理済み Run は変更しません。
証拠を黙って省略する代わりに、`max-extraction-batches`（既定 `16`、最大 `64`）を超える要求は
モデル呼び出し前に拒否します。大量の履歴は Run 単位で更新してください。

`rei.work-context.model-feature`（既定 `memory`、環境変数 `REI_WORK_CONTEXT_MODEL_FEATURE`）で抽出モデルを分離できます。
別の機能を指定する場合は `rei.llm.features.<機能名>` に接続先とモデルを明示してください。
タイムアウトを延ばす前に証拠バッチを小さくし、構造化JSONの生成に適したモデルで測定してください。

`batch-evidence-tokens` は分割の目安です。単一の証拠は分断せず、最終的な `max-input-tokens` の検証を通した入力だけを送ります。
`timeout-seconds` は全バッチで共有する抽出時間です。次のバッチには残り時間だけを割り当てるため、
分割数を増やしても1更新の待ち時間上限を引き延ばしません。
