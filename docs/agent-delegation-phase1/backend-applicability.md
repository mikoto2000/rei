# 現行実行経路への適用

静的な適合性評価。左の現行契約を維持し、右の設計差分は後続フェーズへ渡す。共通の Attempt、Execution Plan、Receipt を適用できるが、能力・検証・運用を経路ごとに残す。

| 経路 | 自然な対応／再利用 | アダプターと必要な変更 | 個別に保つ契約・未解決・後続要求 |
| --- | --- | --- | --- |
| Local 子の技術調査 | `BoundedToolLoop`、Role schema、証跡、親予算、独立コンテキスト | 既存子 Run／durable ID と Attempt を相関。推論・Tool の予約と検証記録を公開 | Tool の強制と証跡・意味検証はホスト。既存の再開と未知操作を引き継ぐ。親 Run と standalone の所有・予算の差をテスト。[SubAgentRunner:917](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L917) |
| Plan 構造化レビュー | 承認付き snapshot、分割、引用・厳密な完了条件 | ホスト管理の推論特化経路として transport を接続。グループと送信操作 ID を発行。受領と検証を投影 | 出力修復と Plan 専用 receipt、送信後 unknown を保持。提供元の停止／再取得は未確認。[ChatGptSubAgentBackend:187](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L187) |
| Codex App Server | RPC、限定 snapshot callback、追加予約、読み取りプロファイル | Plan 固有型から結果と状態証拠を適切な境界へ取り出す。interrupt 受付と対応する terminal を別記録 | 認証リース、fresh thread、read scope、累積 usage の差分。実 OS と推論停止は別検証。[PlanAppServerClient:220](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L220) [PlanAppServerRpc:510](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L510) |
| Codex CLI レビュー | Project 参照、専用プロファイル、CLI、再レビューと継続セッション | 固定 snapshot と異なる動的公開を明示し、実効範囲の証明を作る。`ExternalAgentResult` に失われる不明を上位台帳に記録 | process exit と外部停止を区別。旧セッション継続互換は要求しない。新基盤で開始したセッションは実効能力を確認して個別対応。[CodexExternalAgentExecutor:346](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L346) [ExternalReviewRepository:92](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L92) |
| Claude Code Tool-free レビュー | snapshot と隔離 cwd、購読認証、構造化結果 | プロセス／環境・外部送信・usage を試行記録へ変換する。購読の検査失敗後の再選択を拒否 | CLI 固有設定、バージョン、認証、履歴隔離の実効性を検証。[ClaudeCodeExternalAgentExecutor:537](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L537) |
| 隔離実装・独立評価・merge | 詳細要件、受領、Worktree、テスト・差分、独立評価、別承認 | Backend は提案する。Codex の仕様付き経路と Claude の直接隔離入口の差を Workflow で吸収、必要な仕様を明示 | Worktree は OS 隔離の代用にできない。検証した patch/commit、受付 ID、merge claim と事後照合を保護。[ImplementationRequestService:583](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L583) [IsolatedImplementationService:516](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L516) |
| 多角的レビュー・並列 | 複数の独立試行と共有枠、条件付き部分成果 | 順序、親取消、共通期限、Unknown、部分成果の採用を Workflow へ投影 | backend の並列許可とホスト並列予算はそれぞれ守る。多数決は証拠にならない。[ParallelSubAgentDelegator:30](../../src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java#L30) [ExternalAgentDelegationService:664](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L664) |
| DAG | 既存の依存グラフ、前段成果・hash、失敗ポリシー | ノードを論理委譲へ結び、後段の入力は受入条件を満たした版に固定 | 失敗枝の従属ノードを遮断し、独立枝のみ条件付き継続。再起動後に予約と不明操作を確認。[SubAgentDagService:409](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java#L409) |

通常チャットの固定接続と Run API は上位ホストとして維持。`/agent` 固有の操作面が置き換わっても、旧レビュー履歴の読み取り互換は要求しない。共有承認・予算、未確定の安全記録、Worktree と未マージ成果は保全する。[Phase 0 の永続化調査](https://github.com/mikoto2000/rei/blob/8b67f5453520aed9beaf89eaee3a3797248e1db1/docs/agent-delegation-phase0/persistence-inventory.md)
