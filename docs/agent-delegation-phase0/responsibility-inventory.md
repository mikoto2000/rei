# 責務・重複・上位依存

実装確認済み。共通化に関する判定は調査者による推論。

## 比較

| 責務 | SubAgent | ExternalAgent | 関係 |
| --- | --- | --- | --- |
| 要求・結果 | Local の role/task/context と `SubAgentResult`、外部子は `ChatGptSubAgentBackend.Request/Receipt` | provider/action/target 等の `ExternalAgentRequest`、`ExternalAgentResult`。並列結果、実装仕様と receipt は上位型 | 同目的・異契約。共通封筒に診断や業務成果を詰め替え過ぎると情報が消える |
| ID・親子 | 子 Run ID、親 Run ID、durable ID／DAG ID、Plan は request/receipt も相関 | レビュー履歴 ID、親 Run、継続 predecessor、CLI セッション、実装 ID／hash | 同目的・異契約。外部セッション ID は Run ID と独立 |
| コンテキスト | Local は独立 prompt、Role、明示 context。外部子は承認済み snapshot | Codex の Project と対象、Claude の snapshot、実装の確定仕様・manifest | snapshot の小さな部品は同目的。Project を見せる範囲と検証は異なる |
| 認可と送信 | ルート所有者、子 Tool、継承可能な許可、外部子送信の厳密な計画 | provider 固有の明示意思、承認、実行能力、対象・履歴、Git の別認可 | 異契約。認可処理を集約する場合も承認対象は個別 |
| 予算・並列 | 共有呼び出し枠、standalone、durable、batch/DAG、外部送信の admission | 条件付き親枠、制限つき parallel、provider の usage／CLI 期限 | 予算予約は同目的。CLI 1 実行とモデル 1 回の粒度が異なる |
| 停止・期限 | 子の購読停止、Plan HTTP 不明、App Server interrupt | 子プロセスの安全な片付けと結果の分類 | 異契約。停止通知の共通形には証拠源が要る |
| 障害・イベント | ローカル障害、Plan 分類と各グループ結果、SUBAGENT 系 | External 状態、外部レビュー・実装イベント、CLI 診断 | 同目的・異契約。完全な 1 対 1 対応はない |
| 結果検証 | JSON envelope・schema、実行証跡、任意意味検証、修復 | JSON 出力、snapshot／教材別検証、独立評価、Git 取り込み | 形式検証は同目的。成果の受理条件は別業務 |
| 永続化・監査・再開 | 子台帳の revision、Goal と共有予算、Plan セッション再開なし | 履歴・継続 ID、実装仕様・評価・隔離 receipt | 異契約。共通の再開ボタンを前提にできない |
| 選択・能力 | 既定 Local、二つの外部明示 ID、ロール要件と外部機能の照合 | provider ルーターと action/設定、各 CLI の事前検査 | 同目的。能力判定の基準と証拠が異なる |
| 専用業務 | DAG の fan-in、consensus 比較、証跡を用いた子結果契約 | 教材レビュー、過去レビュー継続、隔離 commit/評価/merge | 業務が異なる。実行アダプターの外に置ける |

[SubAgentTools:307](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java#L307) [SubAgentRunner:79](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L79) [CodexAppServerSubAgentBackend:21](../../src/main/java/dev/mikoto2000/rei/subagent/CodexAppServerSubAgentBackend.java#L21) [ExternalAgentRequest:22](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentRequest.java#L22) [ExternalAgentResult:22](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentResult.java#L22) [RoutingExternalAgentExecutor:11](../../src/main/java/dev/mikoto2000/rei/externalagent/RoutingExternalAgentExecutor.java#L11) [ParallelSubAgentDelegator:30](../../src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java#L30) [ExternalAgentDelegationService:664](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L664)

## ExternalAgent 内部の責務

| 種別 | 現行の担当 |
| --- | --- |
| Runtime アダプター | `ExternalAgentExecutor` と `RoutingExternalAgentExecutor`、Codex/Claude CLI の起動構成と出力解析、`ExternalAgentProcessRunner` |
| 委譲制御 | `ExternalAgentDelegationService` の明示認可、Project・履歴・相関、予算、並列、キャンセル、イベント |
| レビュー業務 | Tool／Advisor／コマンド、通常・再レビュー・継続・修正提案、教材向け構造化結果。独立した初心者向け `/material-review` は `BeginnerReviewService` が担当 |
| 実装業務 | `ImplementationRequestService` の仕様準備・認可・評価、`IsolatedImplementationService` の Worktree・差分・Git・merge |
| 安全性 | 上記に分散。`ExternalAgentAuthorization`、`ToolPermissionGuard`、パスと snapshot の検証、CLI の設定、履歴のマスキング、merge の独立承認 |

[ExternalAgentTools:11](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java#L11) [ExternalAgentReviewAdvisor:22](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentReviewAdvisor.java#L22) [ExternalAgentAuthorization:10](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentAuthorization.java#L10) [ExternalAgentProcessRunner:33](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentProcessRunner.java#L33) [BeginnerReviewService:45](../../src/main/java/dev/mikoto2000/rei/externalagent/BeginnerReviewService.java#L45) [ImplementationRequestService:35](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L35) [IsolatedImplementationService:32](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L32)

## 上位機能と入口

| 上位機能 | 実際の接点と影響 |
| --- | --- |
| 計画・停滞・反復 | Goal の bounded Planning Loop は `GoalLoopService` の受付から既存 Chat 経路に入り、`StagnationChatModel` 等が Run 内の進行を制御する。[GoalLoopService:465](../../src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java#L465) [既存の設計記録](../persistent-goal-loop.md)外部推論をチェックポイントだけから再派遣する一般機構は確認できない。日次計画の `DailyPlanningService` は独立した秘書用途 |
| Goal／Agent Task Manager | `GoalLoopService` は通常 Run と完了ゲートを管理。親 Run／Goal の予算を子が消費する経路があり、Task Manager は Run と状態を消費する。子 Run ID や親 ID の意味が変わると追跡に影響 |
| Scheduler／Waiting・Dependency | スケジュール dispatch と依存待機は既存の Run 受付・再開に接続する。業務の部分完了、Waiting、UNKNOWN の解釈が変わると再実行判定に影響 |
| Dot | 外部依頼の明示判定に ExternalAgent の認可ヘルパーを参照するが、独自の配置・永続化と復帰を持つ |
| DAG・並列委譲 | SubAgent の計画・子結果・共有予算を消費する。ExternalAgent の並列レビューは別入口・制限・集約結果 |
| Checkpoint / Resume・承認 | 通常 Run の接続・副作用結果と Local 子の台帳は別。承認続行はツール・Run コンテキスト と保存内容に依存 |
| Work Context／Memory | 通常 ChatClient の Advisor 組み立てと履歴層が主な接点。子と外部 snapshot に自動で全履歴が入ると扱わない |
| Activity Timeline／プロファイリング | 既存 Run・イベント投影・ProfileEventLog を介す。Timeline に各 backend の全詳細が反映されるかは未確認 |
| GitHub Event Trigger | webhook から既存スケジュール・実行層への接点。個別 backend を直接選ぶ機構は確認していない |
| Shell／軽量 CLI／Web／Native | 同じ受付と Run API/SSE を消費する面、従来 Shell 固有のコマンド、SubAgent 設定 API を区別。各コマンドのクライアント別実装範囲は個別に確認が必要 |
| MCP | ingress 自身の principal・Project・監査を持ち、通常 Run に接続。Local 子にも読取専用権限を保つテストがある |

[StagnationChatModel:34](../../src/main/java/dev/mikoto2000/rei/core/stagnation/StagnationChatModel.java#L34) [DailyPlanningService:39](../../src/main/java/dev/mikoto2000/rei/planning/DailyPlanningService.java#L39) [GoalLoopService:18](../../src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java#L18) [TaskManagerService:41](../../src/main/java/dev/mikoto2000/rei/application/task/TaskManagerService.java#L41) [AgentScheduleDispatcher:28](../../src/main/java/dev/mikoto2000/rei/temporal/AgentScheduleDispatcher.java#L28) [GoalWaitService:38](../../src/main/java/dev/mikoto2000/rei/goal/GoalWaitService.java#L38) [DotAuthorization:20](../../src/main/java/dev/mikoto2000/rei/dot/DotAuthorization.java#L20) [DotResumeService:36](../../src/main/java/dev/mikoto2000/rei/dot/DotResumeService.java#L36) [RunContinuation:16](../../src/main/java/dev/mikoto2000/rei/core/chat/RunContinuation.java#L16) [ContextHistoryAdvisor:32](../../src/main/java/dev/mikoto2000/rei/core/contextbudget/ContextHistoryAdvisor.java#L32) [WorkContextAdvisor:19](../../src/main/java/dev/mikoto2000/rei/workcontext/WorkContextAdvisor.java#L19) [DependencyAwaiter:13](../../src/main/java/dev/mikoto2000/rei/core/dependency/DependencyAwaiter.java#L13) [GoalChatGateway:31](../../src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java#L31) [ProfileEventLogStore:27](../../src/main/java/dev/mikoto2000/rei/event/ProfileEventLogStore.java#L27) [GitHubWebhookService:163](../../src/main/java/dev/mikoto2000/rei/github/GitHubWebhookService.java#L163) [RunController:18](../../src/main/java/dev/mikoto2000/rei/web/RunController.java#L18) [SubAgentController:26](../../src/main/java/dev/mikoto2000/rei/web/SubAgentController.java#L26) [McpIngressPolicy:10](../../src/main/java/dev/mikoto2000/rei/mcp/McpIngressPolicy.java#L10) [SubAgentRunnerTest:929](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L929)
