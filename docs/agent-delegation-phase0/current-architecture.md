# 現行アーキテクチャ

本文と図は実装確認済み。図の矢印は代表的な実行時の呼び出し・データの流れを示す。Bean 登録や構築に関する依存は [責務と依存](responsibility-inventory.md) に記載した。

## コンポーネント

```mermaid
flowchart TD
    UI["Shell / Web / CLI / Native"] --> AD["Run 受付 / ChatSubmitService"]
    OR["Goal / Scheduler / MCP など"] --> AD
    AD --> CHAT["ChatExecutionService"]
    CHAT --> REI["Spring AI ChatClient / Advisor / Tool Calling"]
    REI --> LLM["LlmModelProvider / RunLlmConnection"]
    LLM --> HTTP["Chat Completions / Responses / Plan 接続"]
    REI --> SA["SubAgentTools / SubAgentRunner"]
    SA --> BTL["Local / BoundedToolLoop"]
    BTL --> LLM
    SA --> PLAN["ChatGptSubAgentBackend"]
    SA --> APP["CodexAppServerSubAgentBackend"]
    APP --> PLAN
    PLAN --> INF["PlanInference / HTTP or App Server"]
    REI --> EXT["ExternalAgentTools / ExternalAgentReviewAdvisor"]
    EXT --> SVC["ExternalAgentDelegationService"]
    SVC --> ROUTE["RoutingExternalAgentExecutor"]
    ROUTE --> C["Codex CLI"]
    ROUTE --> CL["Claude Code CLI"]
    EXT --> REQ["ImplementationRequestService"]
    REQ --> SVC
    SVC --> ISO["IsolatedImplementationService"]
    ISO --> ROUTE
```

[ChatSubmitService:14](../../src/main/java/dev/mikoto2000/rei/application/run/ChatSubmitService.java#L14) [AiConfiguration:70](../../src/main/java/dev/mikoto2000/rei/core/configuration/AiConfiguration.java#L70) [SubAgentRunner:79](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L79) [ExternalAgentConfiguration:15](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentConfiguration.java#L15) [ExternalAgentDelegationService:301](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L301)

## 通常チャット

```mermaid
sequenceDiagram
    participant U as Shell / Web
    participant A as Run 受付
    participant C as ChatExecutionService
    participant R as ChatClient / Advisors
    participant M as 固定接続の ChatModel
    participant T as ToolPermissionGuard / Tool
    U->>A: Project、Session、入力
    A->>C: 所有者と Run ID
    C->>C: 接続固定、Checkpoint、Run コンテキスト
    C->>R: 履歴、ポリシー、Tool 定義
    loop モデル呼び出しと Tool 応答
        R->>M: call / stream
        M-->>R: 応答または Tool 要求
        opt Tool 要求
            R->>T: 引数検証と認可
            T-->>R: 結果または承認待ち
        end
    end
    R-->>C: テキスト、失敗または待機
    C-->>U: Run 状態とイベント
```

`LlmFeature` が用途を識別し、`LlmModelProvider` が標準・用途別モデルを解決する。`LlmChatClientProvider` は ChatClient の解決口で、`AiConfiguration` が Advice やコールバックを組み立てる。`ChatRunConnections` と `RunLlmConnectionFactory` がスコープ別の選択から API、モデル、認証バインディング、設定を捕捉する。履歴 Advisor は会話と要約およびキャンセル済み履歴のフィルタを扱う。通常チャットの Plan は Plan 用アカウント要求を取り付けた固定 Responses 経路で、ツールはれいが実行する。Responses では本番 Policy が選べる構成と機能を制限する。`RunAwareToolCallingAdvisor` は Spring AI の Tool Calling ループと Run スコープを接続する。`BoundedToolLoop` は Local 子などが明示的に用いる別ループ。[LlmFeature:4](../../src/main/java/dev/mikoto2000/rei/llm/LlmFeature.java#L4) [LlmChatClientProvider:45](../../src/main/java/dev/mikoto2000/rei/llm/LlmChatClientProvider.java#L45) [ChatRunConnections:40](../../src/main/java/dev/mikoto2000/rei/llm/ChatRunConnections.java#L40) [RunLlmConnectionFactory:36](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L36) [RunAwareToolCallingAdvisor:18](../../src/main/java/dev/mikoto2000/rei/llm/RunAwareToolCallingAdvisor.java#L18) [ContextHistoryAdvisor:118](../../src/main/java/dev/mikoto2000/rei/core/contextbudget/ContextHistoryAdvisor.java#L118) [ResponsesProductionPolicy:8](../../src/main/java/dev/mikoto2000/rei/llm/ResponsesProductionPolicy.java#L8) [PlanRequestChatModel:11](../../src/main/java/dev/mikoto2000/rei/llm/PlanRequestChatModel.java#L11)

旧モデル構成の `FallbackChatModel` と、Run 固定経路の再試行は別。`ToolLoopSupport` のストリーム再試行は受信進捗を扱い、`BoundedToolLoop` は回数枠と一時エラーを判定する。固定接続では再開時にも認証・接続の一致を検証する。使用量・要求/応答イベントは `AgentEventChatModel`、共有呼出枠は `OutputLimitRunBudget`、計測の読出しはプロファイルログを参照。[FallbackChatModel:14](../../src/main/java/dev/mikoto2000/rei/llm/FallbackChatModel.java#L14) [ToolLoopSupport:50](../../src/main/java/dev/mikoto2000/rei/core/chat/ToolLoopSupport.java#L50) [BoundedToolLoop:96](../../src/main/java/dev/mikoto2000/rei/core/chat/BoundedToolLoop.java#L96) [RunLlmConnectionFactory:340](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L340) [AgentEventChatModel:20](../../src/main/java/dev/mikoto2000/rei/llm/AgentEventChatModel.java#L20) [OutputLimitRunBudget:11](../../src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java#L11) [ProfileEventLogStore:27](../../src/main/java/dev/mikoto2000/rei/event/ProfileEventLogStore.java#L27)

## Local SubAgent

```mermaid
sequenceDiagram
    participant P as /subagent run または親 Tool
    participant R as SubAgentRunner
    participant B as BoundedToolLoop
    participant T as 許可された Tool
    participant V as 結果検証
    P->>R: ロール、タスク、任意の子コンテキスト
    R->>R: ロール固定、子 Run、予算、Tool 選択
    R->>B: 子専用 prompt とモデル
    loop 予算と期限内
        B->>T: 認可された Tool 呼び出し
        T-->>B: 結果と実行証跡
    end
    B-->>R: 出力
    R->>V: JSON、必須呼び出し、証跡、意味
    opt 修復可能
        V-->>R: 検証エラー
        R->>B: 制約付き再試行
    end
    R-->>P: SubAgentResult
```

Local はロール定義からコンテキストを作成し、親の全会話を流用しない。親 Tool カタログとロール要求を照合し、定義の設定に従って親承認を継承する。スキーマ検証と証跡照合の後、設定された意味検証を実行できる。修復も期限と予算を共用する。最終結果は `SubAgentOutput` およびエラー・証跡を含む子結果として返る。呼出／トークンは親 Run 予約か standalone 枠を使用し、Local の条件付き永続実行では子台帳にも計上する。[SubAgentRunner:748](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L748) [SubAgentRunner:571](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L571) [SubAgentToolPolicy:11](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentToolPolicy.java#L11) [SubAgentEvidence:21](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentEvidence.java#L21) [SubAgentSemanticValidator:25](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentSemanticValidator.java#L25) [SubAgentResult:25](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentResult.java#L25)

## ChatGPT Plan SubAgent

```mermaid
sequenceDiagram
    participant P as 明示コマンド / 親 Tool
    participant B as ChatGptSubAgentBackend
    participant H as ホスト認可 / 承認
    participant M as PlanClient / HTTP SSE
    P->>B: role、account、model、sources、expectedOutput
    B->>H: 所有者、許可リスト、送信計画
    H-->>B: 正確な計画への承認
    loop 許可されたグループと検証ラウンド
        B->>M: マスク済み snapshot と出力条件
        M-->>B: SSE の終端観測と usage
        B->>B: スキーマ、期待条件、引用の検証
    end
    B-->>P: Receipt と各グループの結果
```

手動と自動で入口・設定条件が異なる。任意のローカル `context` を渡さず、明示参照を集めてマスキング・分割し、同一計画承認と共有期限・予算で順に処理する。ロールの必須 Tool・実行証跡・ローカル意味検証を要求すると受け付けない。外部専用の条件・引用・レビュー品質判定と反復は別契約。[SubAgentTools:302](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java#L302) [ChatGptSubAgentBackend:495](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L495) [ChatGptSubAgentBackend:1297](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1297) [PlanClient:446](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanClient.java#L446)

## Codex App Server SubAgent

```mermaid
sequenceDiagram
    participant P as 明示コマンド / 親 Tool
    participant C as CodexAppServerSubAgentBackend
    participant B as ChatGptSubAgentBackend
    participant A as PlanAppServerClient
    participant R as Codex App Server
    P->>C: codex-app-server の明示指定
    C->>B: 同じ Request と Receipt 契約
    B->>B: 送信計画、承認、予算
    B->>A: マスク済み snapshot
    A->>A: プロセス認可とアカウントリース
    A->>R: stdio RPC、制約付き thread と turn
    opt 承認済み資料の読み取り
        R->>A: マスク済み資料の相対パス
        A-->>R: 読取許可と予算を確認して本文を応答
    end
    R-->>A: 通知と終端観測
    A-->>B: 応答と停止診断
    B-->>P: 検証後の Receipt
```

ネイティブ Windows と明示設定の WSL に起動経路がある。`PlanConfiguration` が `PlanAppServerClient` を同じ外部委譲実装に注入する。各呼び出しで一時 thread を開始する。App Server は初回入力から資料本文を外し、許可されたパスに対する `rei_read_source` 呼出時にマスク済み本文を供給する。読取許可・同一資料の重複読取・追加予約を確認する。HTTP Plan は本文を送信入力に含める。CLI ExternalAgent へのフォールバックはない。[PlanAppServerClient:189](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L189) [PlanAppServerClient:220](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L220) [PlanAppServerRpc:197](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L197)[PlanConfiguration:37](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanConfiguration.java#L37) [CodexAppServerSubAgentBackend:11](../../src/main/java/dev/mikoto2000/rei/subagent/CodexAppServerSubAgentBackend.java#L11) [PlanAppServerClient:117](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L117) [PlanAppServerRpc:199](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L199)

## Codex 外部レビュー

```mermaid
sequenceDiagram
    participant P as /agent codex / 親 Tool
    participant D as ExternalAgentDelegationService
    participant C as CodexExternalAgentExecutor
    participant R as codex exec
    P->>D: 現在の人間の依頼、対象
    D->>D: 人間の明示許可、Project、レビュー ID
    D->>C: ExternalAgentRequest
    C->>R: 読取プロファイル、Project、指示
    R-->>C: JSONL 出力、exit、usage
    C-->>D: 解析済みレビュー結果
    D-->>P: 履歴とイベント、レビュー結果
```

Codex は Project を実行環境へ渡す。教材レビューは専用仕様・スキーマを介す。修正提案・継続の入力や履歴の扱いは通常レビューと異なる。[ExternalAgentReviewAdvisor:143](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentReviewAdvisor.java#L143) [ExternalAgentDelegationService:644](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L644) [CodexExternalAgentExecutor:233](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L233)

## Claude Code 外部レビュー

```mermaid
sequenceDiagram
    participant P as /agent claude / 親 Tool
    participant D as ExternalAgentDelegationService
    participant C as ClaudeCodeExternalAgentExecutor
    participant R as Claude Code CLI
    P->>D: 現在の人間の依頼、対象
    D->>C: 認可済みレビュー要求
    C->>C: 対象スナップショット、隔離 cwd、実行前検査
    C->>R: スナップショット付き入力、Tool 無効の CLI
    R-->>C: 終端 JSON、usage
    C->>C: 結果検証、元ファイル対照
    C-->>D: 結果と条件付きセッション参照
    D-->>P: 履歴とイベント、レビュー結果
```

[ClaudeCodeExternalAgentExecutor:137](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L137) [ClaudeCodeExternalAgentExecutor:537](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L537) [ExternalReviewRepository:162](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L162)

## 隔離実装委譲

```mermaid
sequenceDiagram
    participant U as 人間 / 主エージェント
    participant Q as ImplementationRequestService
    participant I as IsolatedImplementationService
    participant B as Codex / Claude Code CLI
    participant G as Git / 独立評価
    alt Codex の詳細仕様付き経路
        U->>Q: 仕様準備、ID・版・hash 確認
        Q->>I: 承認済み仕様と基準 commit
    else Claude の明示コマンド経路
        U->>I: 委譲サービス経由で許可された対象とテスト設定
    end
    I->>G: 隔離 worktree を作成
    I->>B: 制約付き提案要求
    B-->>I: 変更提案
    I->>G: 対象・差分・テストを照合し隔離 commit
    I-->>U: receipt、patch hash、評価待ち
    opt Codex の仕様付き経路
        U->>Q: 受け入れ評価を記録
    end
    U->>I: 明示 merge と正確な receipt / hash
    I->>G: 独立評価・状態再確認、one-shot merge
    I-->>U: 確定結果または照合が必要な状態
```

Codex の `/agent codex implement` は対象だけの即時派遣を行わず、仕様準備・要件確認へ進む。自然言語 Tool でも同じ仕様サービスを使う。Claude の `/agent claude implement` は明示対象と管理者設定のテストを検査し、直接隔離フローを開始する。[ExternalAgentDelegationService:343](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L343) [ExternalAgentDelegationService:352](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L352)CLI への委譲、差分受け入れ、隔離 commit、親ブランチへの取り込みは異なる操作。[ImplementationRequestService:214](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L214) [ImplementationRequestService:583](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L583) [ExternalAgentDelegationService:301](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L301) [IsolatedImplementationService:484](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L484)

## 入口と資料の読み合わせ

- `/agent <codex|claude> review [target]`、`implement <target>`、`implementation <id>`、`merge <id> <patchHash>` と Codex 専用の `material-review` は `ExternalAgentReviewAdvisor.before` が現在の人間入力から処理する。会話からは決定・要件に相当する行だけを上限付きで取り出し、結果を未信頼 JSON として親への入力に加える。自然言語の委譲では、親 Tool が明示意思と provider を認可し、レビュー、再レビュー、継続、修正提案、並列、履歴取得を用途ごとに扱う。[ExternalAgentCommandRequest:12](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentCommandRequest.java#L12) [ExternalAgentReviewAdvisor:223](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentReviewAdvisor.java#L223) [ExternalAgentTools:348](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java#L348) [ExternalAgentTools:258](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java#L258)
- Local と外部子の単体入口は `/subagent run` と `delegateTask`、複数は `delegateTasks`。一括は最大 8 件・全体 2 並行、待ち時間も共通期限に含む。DAG は依存で波を作り、前段結果を後段コンテキストへ渡す。失敗ポリシーに応じて停止または独立分岐を続ける。Consensus と同一タスク比較は根拠を並べ、真偽の自動決定には使わない。[SubAgentCommand:219](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentCommand.java#L219) [SubAgentTools:345](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java#L345) [SubAgentDagSpec:22](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagSpec.java#L22) [SubAgentDagService:409](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java#L409) [SubAgentConsensusService:21](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentConsensusService.java#L21)
- 資料との時点差。ExternalAgent の旧フェーズ説明には実装・他 provider・並列・継続が対象外とあるが、現行の分岐と Tool はこれらを提供する。Plan の MVP 説明にも手動のみ・修復なしの記述がある。現行は許可リスト付き自動委譲、並列入口、条件付き修復・反復も提供する。これらの資料はフェーズの記録として扱った。[ExternalAgentDelegationService:664](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L664) [ChatGptSubAgentBackend:79](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L79) [ChatGptSubAgentBackendTest:293](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L293) [外部委譲の旧フェーズ](../external-agent-delegation.md) · [Plan の段階別記録](../chatgpt-plan-subagents.md)
