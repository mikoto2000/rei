# 統合の評価

本書は調査者による推論。根拠となる現行契約は [責務と依存](responsibility-inventory.md) · [安全性](security-contracts.md) · [ライフサイクル](lifecycle-inventory.md)。

## 再利用資産

| 分類 | 実装資産 | 利用条件 |
| --- | --- | --- |
| ほぼそのまま再利用 | 既存 Tool 認可、所有者モデル、認証バインディング、SubAgent Schema 検証、正規化パス、予算予約 | 各 entry point の権限・所有者・期限を保つ。[ToolPermissionGuard:17](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java#L17) [RunLlmConnectionFactory:332](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L332) [SubAgentResultValidator:11](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentResultValidator.java#L11) |
| アダプターを介して再利用 | Local の `BoundedToolLoop`、`PlanInference`、App Server RPC、CLI executor と process runner | ベンダーの error/usage/stop 証拠を保持。[BoundedToolLoop:33](../../src/main/java/dev/mikoto2000/rei/core/chat/BoundedToolLoop.java#L33) [PlanInference:12](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanInference.java#L12) [PlanAppServerRpc:29](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L29) [ExternalAgentExecutor:6](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentExecutor.java#L6) |
| 責務分割が必要 | `ChatGptSubAgentBackend`、`SubAgentRunner`、`ExternalAgentDelegationService` | 送信計画・承認・予算・検証とトランスポート、レビュー／Git 業務を切り分ける |
| 共通化候補 | 親子の相関、実効能力確認、事前予約、状態通知、限定 snapshot の部品 | ファイルアクセス・承認範囲と状態の意味をタグや証拠として保持 |
| 固有のまま維持 | Plan OAuth/HTTP SSE、Codex RPC の sandbox・interrupt、Claude CLI 購読判定、Codex CLI プロファイル | 製品／バージョン依存の検査をバックエンド責務に置く |
| 業務として維持 | 結果検証、DAG・consensus、教材レビュー、外部レビュー継続、隔離実装・評価・マージ | 拡張が実行アダプターを通過しても、業務の受付権限・adoption を共通成功に還元しない |
| 将来の廃止候補 | `/agent` 専用ルーター・Advisor・Tool の重複公開面 | 機能と既存台帳の読出し・監査を置換できた段階 |
| 判断保留 | CLI 既存セッションの互換アダプター、SubAgent 外部専用の durable モデル | 実利用データと明示継続の要件を先に確認 |

## 統合の障害と優先順位

| 重要度 | 問題と根拠 | 影響・リスク | Phase 1 の検討 |
| --- | --- | --- | --- |
| 最優先 | 外部停止とローカル停止の粒度が異なる。[ChatGptSubAgentBackend:113](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L113) [ExternalAgentResult:145](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentResult.java#L145) | リトライ・課金・結果採用・監査が誤った終端を前提にする | 実行試行と確定証拠、送信確度、結果不明を first-class にする |
| 最優先 | スナップショット承認と Project を公開する CLI で信頼境界が異なる。[ChatGptSubAgentBackend:1306](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1306) [CodexExternalAgentExecutor:346](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L346) | 「レビュー可」だけで送信や Tool の権限を過剰に付与 | 実効能力＋Policy と承認対象を型で保持 |
| 最優先 | 仕様・評価・receipt・merge claim が複数の保存境界に分散。[ImplementationRequestRepository:136](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java#L136) [IsolatedImplementationService:516](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L516) | 履歴消失、二重実行・merge、変更を受理済みと誤認 | 旧データ読み取りと隔離ワークフローの境界を先に決める |
| 高 | App Server が Plan 名の Request/Receipt、Runner が具象 provider を参照。[CodexAppServerSubAgentBackend:21](../../src/main/java/dev/mikoto2000/rei/subagent/CodexAppServerSubAgentBackend.java#L21) [SubAgentRunner:79](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L79) | 新規 backend 追加時に分岐、Tool schema、認可ガイダンス、設定、テストが連動 | 外部子から型と実効能力の抽出を試す |
| 高 | 共有枠の流用と Tool ループの内部呼び出しは数え方が異なる。[ExternalAgentDelegationService:1071](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L1071) [SubAgentRunner:571](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L571) | Replan・修復・待機・未報告 usage の消費を過少計上 | 予約単位と未知の会計を明記 |
| 高 | 設定・認証・モデル判定が複数の管理面に分散。[ChatEndpointCatalog:9](../../src/main/java/dev/mikoto2000/rei/llm/ChatEndpointCatalog.java#L9) [PlanClient:35](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanClient.java#L35) [CodexProperties:10](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexProperties.java#L10) | モデル一覧にあるだけで要求を実行可能と判定 | discovery、申告された能力、実効検証を表す共通結果 |
| 中 | 状態・イベントが上位とクライアントに露出し、テストも入口単位で重複。[AgentEventType:8](../../src/main/java/dev/mikoto2000/rei/event/AgentEventType.java#L8) [WebApiEventMapper:17](../../src/main/java/dev/mikoto2000/rei/web/WebApiEventMapper.java#L17) | UI・DAG・Goal・承認続行の互換性が個別に崩れる | 共通投影を段階導入し、既存イベントをしばらく読めるようにする |

## 構想の妥当性

SubAgent を「委譲実行の入口」とする方向は妥当。小さな Backend SPI で、実行要求・dispatch・停止・状態観測・結果を共通化する余地がある。Rei Runtime と外部 Runtime の能力差は、特に Tool 実行と停止の証拠、継続、使用量の粒度に残る。統合対象はまず委譲の封筒と境界に絞ると検証しやすい。

Role、Backend Profile、Policy、Workflow に分ける案は、現行の role に混在する制約と外部実装に混在する業務を整理できる。ロールの成果契約は backend の能力検査へ渡し、許可は Policy が決める。実装・マージは専用ワークフローとして残す。`LlmProvider` は Rei Runtime が使う推論抽象として維持できる。通常チャット全体の SPI 移行は、委譲を共通化する最初の条件から外すのが妥当。

モデル一覧と診断には統一した表示が可能だが、能力が不明な場合の拒否と、認証状態を変更する操作を分ける。CLI に存在しない catalog を推測して補うことや、全 backend に汎用会話・全 Tool・継続／再開を必須とすることは、実行契約を過剰に広げる。[設計論点](design-discussion-points.md)
