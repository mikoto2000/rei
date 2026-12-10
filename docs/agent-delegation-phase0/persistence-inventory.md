# 永続化・再開と移行影響

表の保存先・読み書き・用途は実装確認済み。撤去時の影響は調査者による推論。

```mermaid
flowchart TD
    IN["受付と Run 管理"] --> RR["RunRegistry / 受付 receipt"]
    RUN["ChatExecutionService"] --> CP["Checkpoint heads / revisions"]
    CP --> RES["Resume と接続再バインド"]
    RUN --> EV["Project のイベント / 会話記録"]
    RUN --> AP["Tool approvals / continuations"]
    LOCAL["Local 子 / DAG"] --> CH["subagent_checkpoints"]
    CH --> CR["所有者・revision を照合した再開"]
    EXT["外部レビュー"] --> RV["external_reviews / continuations"]
    RV --> EC["条件付き CLI セッション継続"]
    IM["実装要求と評価"] --> RQ["implementation_requests / evaluations"]
    IM --> WT["Worktree / receipt / merge claim"]
    OA["Plan OAuth"] --> KS["保護ストア / 登録"]
    KS --> PP["Plan HTTP / App Server lease"]
```

| 資産 | 保存形式・所有範囲・利用者 | 旧実装撤去時の影響 |
| --- | --- | --- |
| ロール／接続／外部設定 | ロール YAML、通常 `application.yaml` と外部設定、`rei.subagents`・`rei.llm`・`rei.chatgpt-plan`・`rei.external-agents`。管理者設定を registry/catalog/Bean が読む。[SubAgentProperties:12](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentProperties.java#L12) [LlmProperties:10](../../src/main/java/dev/mikoto2000/rei/llm/LlmProperties.java#L10) [ExternalAgentConfiguration:10](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentConfiguration.java#L10) | 利用中ロールのツール、根拠、timeout、モデルの意味を対応付ける。旧設定の読取り／変換が必要かを実データで判断 |
| 受付と Run | SQLite `conversation_admissions`、`chat_receipts` は Session 排他・受付の照合。`rei_run_registry` は Run snapshot を保持。[ConversationAdmissionMigration:20](../../src/main/java/dev/mikoto2000/rei/storage/ConversationAdmissionMigration.java#L20) [RunRegistry:229](../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java#L229) | 過去 ID、可視性、照会・重複受付を保つ |
| 通常 Checkpoint | SQLite heads/revisions/event keys。実行や待機中の進捗、接続、操作等の材料。`PersistentCheckpointService` と再開コマンドが利用。[PersistentCheckpointRepository:103](../../src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java#L103) [PersistentCheckpointService:582](../../src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointService.java#L582) [RunLlmConnectionFactory:315](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L315) | 接続の復元不能を事前に分類。旧記録を別アカウントで再送しない |
| Local child・DAG | `subagent_checkpoints` に JSON と revision。親／root／Session 所有者、結果・操作・枠・不明、DAG の plan と子 ID。`SubAgentRunner` と `SubAgentDagService` が読み書きする。[DurableSubAgentRepository:144](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L144) [SubAgentDagService:62](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java#L62) | 照会と明示 resume、照合記録の読出しが必要。新規作成から切り替える段取りが可能 |
| 外部 SubAgent | ホスト Run・イベントと返却 Receipt。送信済みグループと端末状態の扱いを持つが、Local durable checkpoint と同じグラフや外部セッションを再開する記録を確認していない。[ChatGptSubAgentBackend:187](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L187) [ChatGptSubAgentBackend:1477](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1477) | Receipt と親結果の読み取り契約が必要。イベントだけで再送可否を判断しない |
| 外部レビュー | `external_reviews` と `external_review_continuations`。Project、root、Session、parent Run、provider、前回、status、結果。保存時に長さ制限・資格情報除去。条件付き CLI ID と Claude 隔離セッションを利用。[ExternalReviewRepository:70](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L70) [ExternalReviewRepository:233](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L233) [ClaudeCodeExternalAgentExecutor:146](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L146) | 履歴、教材レポート、既存 CLI 継続とその一回性を保つ。古い provider 既定値も調べる |
| 実装仕様・評価と結果 | `implementation_requests`・`implementation_acceptance_evaluations`。所有範囲、spec hash、base、認可、receipt を記録。隔離フォルダに Worktree、JSON receipt、merge claim。[ImplementationRequestRepository:77](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java#L77) [IsolatedImplementationService:516](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L516) [ExternalAgentConfiguration:25](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentConfiguration.java#L25) | 保留・不明・評価済み成果を取り違えない。Git ref とファイル台帳をまとめて保護する |
| 承認 | `tool_approvals` の Project/Session/Run/Tool/digest/期限。`approval_continuations` は続行内容・状態・所有プロセスを保持。[ToolApprovalRepository:225](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolApprovalRepository.java#L225) [ApprovalContinuationStore:383](../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationStore.java#L383) | 古い決定を異なる digest 解釈で再利用しない。監査・失効可否を維持 |
| 会話・イベント・監査 | `turns`、`agent_events`、プロファイルログ、MCP audit、レビュー／実装別台帳。Project と Run が相関。[SessionTurnMigration:43](../../src/main/java/dev/mikoto2000/rei/storage/SessionTurnMigration.java#L43) [EventMigration:42](../../src/main/java/dev/mikoto2000/rei/storage/EventMigration.java#L42) [McpStorageMigration:22](../../src/main/java/dev/mikoto2000/rei/storage/McpStorageMigration.java#L22) [ProfileEventLogStore:27](../../src/main/java/dev/mikoto2000/rei/event/ProfileEventLogStore.java#L27) | 既存イベント型・選別・画面、保存参照と retention を確認する |
| 認証と使用量 | Plan は `credentials.bin` 等の保護ストア。CLI の既存認証環境は別。Run のメモリ上の予約、Goal／durable の消費枠、外部結果の報告 usage は保存粒度が異なる。[ProtectedCredentialStore:131](../../src/main/java/dev/mikoto2000/rei/chatgpt/ProtectedCredentialStore.java#L131) [PlanProperties:32](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanProperties.java#L32) [OutputLimitRunBudget:11](../../src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java#L11) [DurableSubAgentRepository:352](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L352) | 資格情報の再登録要否を明示。残高、不明 usage、既に行った claim をリセットしない |

設計資料のみの補足として、全体の SQLite と外部ファイルの配置・バックアップ方針を参照できる。バックアップで外部プロバイダーのセッションまで復元できるかは未確認。[保存構造](../storage-architecture.md) · [バックアップ](../storage-backup-restore.md)
