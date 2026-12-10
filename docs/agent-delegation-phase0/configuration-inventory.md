# 設定・認証・モデルディスカバリー

実装確認済み。名前付き通常チャット接続は `rei.llm.features.chat.endpoints`。`ChatEndpointCatalog` が構成を正規化し、`RunLlmConnectionFactory` はモデルとプロトコル、機能、認証・宛先を捕捉する。既存の用途別設定は `LlmFeature` と `LlmModelProvider` を通る。`LlmEndpointCapabilities` は宣言に基づく解決で、モデル一覧や実地での成功を代用しない。ChatGPT 利用枠のモデル一覧とバックエンドの許可リストは別に適用される。[ChatEndpointCatalog:74](../../src/main/java/dev/mikoto2000/rei/llm/ChatEndpointCatalog.java#L74) [LlmProvider:4](../../src/main/java/dev/mikoto2000/rei/llm/LlmProvider.java#L4) [LlmApiType:4](../../src/main/java/dev/mikoto2000/rei/llm/LlmApiType.java#L4) [LlmAuthentication:4](../../src/main/java/dev/mikoto2000/rei/llm/LlmAuthentication.java#L4) [LlmFeature:4](../../src/main/java/dev/mikoto2000/rei/llm/LlmFeature.java#L4) [LlmEndpointCapabilities:9](../../src/main/java/dev/mikoto2000/rei/llm/LlmEndpointCapabilities.java#L9)

## コマンドと構成の入口

| 入口 | 現行の責務 |
| --- | --- |
| `/llm chat list/show/use` | 接続一覧／実効設定／選択。`/llm capture` は別の要求キャプチャ機能。[LlmCaptureCommand:211](../../src/main/java/dev/mikoto2000/rei/llm/capture/LlmCaptureCommand.java#L211) |
| `/models`、`/model` | 選択接続のモデル一覧とモデル選択。OpenAI 互換 catalog と Plan は接続側のデータ源が違う。[ModelsCommand:36](../../src/main/java/dev/mikoto2000/rei/core/command/ModelsCommand.java#L36) [ModelCommand:14](../../src/main/java/dev/mikoto2000/rei/core/command/ModelCommand.java#L14) [OpenAiCompatibleModelsService:17](../../src/main/java/dev/mikoto2000/rei/core/service/OpenAiCompatibleModelsService.java#L17) [ChatConnectionService:16](../../src/main/java/dev/mikoto2000/rei/llm/ChatConnectionService.java#L16) |
| `/chatgpt login/status/models/resume/logout/infer` | 本人ブラウザ認証、登録済み別名選択、状態・モデル一覧、アプリ受付再開、登録失効・削除、明示単発推論。`resume` は外部 Run 再開を意味しない。[ChatGptCommand:123](../../src/main/java/dev/mikoto2000/rei/chatgpt/ChatGptCommand.java#L123) [ChatGptCommand:153](../../src/main/java/dev/mikoto2000/rei/chatgpt/ChatGptCommand.java#L153) |
| `/subagent list/show/reload/validate/init` と Web | ロール一覧・定義検査、候補全体の reload、ロールひな形。モデル指定は解決許可が必要。`rei.subagents` と `rei.chatgpt-plan` 系で実行権限と宛先を設定する。[SubAgentCommand:404](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentCommand.java#L404) [SubAgentController:88](../../src/main/java/dev/mikoto2000/rei/web/SubAgentController.java#L88) [SubAgentRegistry:48](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRegistry.java#L48) |
| `rei.external-agents.codex`、`.claude` | 実行コマンド、有効化、時間・並列・機能設定。CLI 設定と実行前検査があり、共通モデルカタログは見当たらない。[CodexProperties:5](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexProperties.java#L5) [ClaudeCodeProperties:5](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeProperties.java#L5) |
| `/doctor` と Web 診断 | 受動診断と明示的な能動診断。カテゴリ・許可・実装対象を区別し、全 Agent Backend への動的なモデル能力照会口として使えない。[DoctorCommand:14](../../src/main/java/dev/mikoto2000/rei/doctor/DoctorCommand.java#L14) [DoctorService:41](../../src/main/java/dev/mikoto2000/rei/doctor/DoctorService.java#L41) [DoctorActiveService:60](../../src/main/java/dev/mikoto2000/rei/doctor/DoctorActiveService.java#L60) [DoctorController:83](../../src/main/java/dev/mikoto2000/rei/web/DoctorController.java#L83) |

ロール YAML は `id/name/description/systemPrompt`、`tools/model/maxSteps/timeout`、`resultSchema/evidenceTools/maxRepairs/requiredToolCalls/semanticValidation/inheritApprovals` を扱う。SafeConstructor、ファイルサイズ、構造深さ、重複、未知キー、Tool allowlist、モデル解決を検査する。スキーマ・証跡の設定には相互条件がある。登録はディレクトリの YAML を候補として一括検証し、失敗時は現行 snapshot を保持する。外部 backend は role YAML のフィールドで自由登録する仕組みではなく、許可済み ID を実行入口で選択する。[SubAgentDefinitionLoader:24](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDefinitionLoader.java#L24) [SubAgentDefinitionLoader:63](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDefinitionLoader.java#L63) [SubAgentDefinition:219](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDefinition.java#L219) [SubAgentRegistry:79](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRegistry.java#L79) [SubAgentTools:307](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java#L307)

## 能力表

○ 対応、△ 条件付き、× 現行入口で非対応、— 対象外、? 不明。能力取得はモデル単位の宣言・観測を区別した。利用量は応答で観測する値を扱う。

| 実行経路 | 一覧 | 明示 / 既定モデル | モデル能力 | 認証状態 / アカウント | 接続 / 推論テスト | 利用枠 / 使用量 | 静的 / 動的検証 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 通常・OpenAI 互換 Chat Completions | ○ endpoint catalog | ○ / ○ | △ 宣言・解決 | △ 構成 / △ 固定 profile | △ models 等 / △ 通常 Run | ? / △ 応答 usage | ○ / △ |
| 通常・通常 Responses | △ 同じ接続カタログ | ○ / ○ | △ 明示宣言・本番 gate | △ profile / △ profile 選択 | △ / △ 許可 Run | ? / △ | ○ / △ |
| 通常・ChatGPT Plan | ○ account catalog | ○ / △ 選択・登録に依存 | △ 用途 policy と宣言 | ○ / ○ 明示登録 | △ models / △ Run・単発コマンド | ? 残量の一般照会 / △ usage と quota エラー | ○ / △ |
| Local SubAgent | △ 親の機構を参照 | ○ role / ○ 用途別 | △ Tool 能力も別検査 | △ 選択推論構成 / △ | △ 基盤と同じ / △ 子実行 | ? / △ | ○ role / △ 実行時条件 |
| Plan SubAgent | ○ Plan catalog と許可先提示 | ○ / × 外部委譲は明示 | △ Role 適合と allowlist | ○ / ○ | △ status・models / △ 別の単発または委譲 | ? / △ | ○ / ○ 送信前 |
| App Server SubAgent | △ Plan・許可先の情報。RPC 固有の全モデル一覧は未確認 | ○ / × | △ RPC 構成と利用形態 | ○ Plan / ○ lease | △ process/RPC 初期化 / △ turn | ? / △ RPC | ○ / ○ 手順内 |
| Codex 外部レビュー・実装 | ? | ? 明示 UI / △ CLI 既定 | △ サポートする操作・CLI 検査 | ? 一般照会 / × れいの選択 | △ CLI 検査 / × 専用推論テスト | ? / △ CLI | △ / ○ 起動前検査 |
| Claude 外部レビュー・実装 | ? | ? 明示 UI / △ CLI 既定 | △ CLI バージョン・設定検査 | ○ 購読確認 / × れいの選択 | △ CLI 検査 / × 専用推論テスト | ? / △ CLI | △ / ○ 起動前検査 |

[ResponsesProductionPolicy:8](../../src/main/java/dev/mikoto2000/rei/llm/ResponsesProductionPolicy.java#L8) [RunLlmConnectionFactory:344](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L344) [PlanClient:49](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanClient.java#L49) [PlanAppServerClient:32](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L32) [ClaudeCodeExternalAgentExecutor:537](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L537) [CodexExternalAgentExecutor:283](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L283)

Plan の保護保存と CLI の既存認証状態の取り扱いは [永続化](persistence-inventory.md) に記載。ロール以外も対象とする将来の Backend Profile テンプレート生成は設計論点。Microsoft Copilot Java SDK は今回の現行実行表の対象外。
