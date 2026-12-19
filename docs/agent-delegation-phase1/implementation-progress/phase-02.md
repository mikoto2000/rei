# Phase 2 — 現行契約と保存境界

基準コードは PR #686 を含む `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`、設計成果は `4c827134b78a0a19b5aef310bf553ab76d788d47`。[最新 main と resume](resume-delta.md) · [R16〜R18](review-r16-r18.md)

## 既存契約と検証

| 境界 | 主な既存テスト | 継続する契約 |
| --- | --- | --- |
| Local/Role | SubAgentRunnerTest、SubAgentIntegrationTest、SubAgentModelDefaultsTest、SubAgentResultValidatorTest、SubAgentEvidenceTest、SubAgentSemanticValidationTest | 独立 context、接続方式、Tool loop、JSON envelope/schema、証跡・意味検証・修復、結果通知 |
| 親子 Run と予算 | SubAgentSharedRunBudgetTest、StandaloneSubAgentBudgetTest、DurableRunRegistryTest、CancellationLifecycleTest | 既存親 Run の原資を共有し、手動の単独実行だけ standalone。終了・取消を別に観測 |
| 承認/保存 | SubAgentParentApprovalTest、DurableSubAgentRepositoryTest、ApprovalContinuationTest、ApprovalProtocolHistoryTest | 親承認と Tool scope、承認の一回性、既存 owned checkpoint |
| resume | PersistentCheckpointServiceTest、CheckpointProtocolResumeTest、ResponsesReplayContractTest、ChatExecutionFailureDiagnosticsTest、ModelMessagePayloadStoreTest | 通常チャットへ上記 PR の replay と snapshot 改修を保持 |

既存 fixture を変更せず、同梱 Role 3 件の tool/schema/limits の独立した契約と、SQLite Bean/connection/transaction 境界を特性化した。

## 保存の所有者

- `DataSourceConfiguration` の `dataSource` は `memory.db`。会話 JDBC と `DurableSubAgentConfiguration` の `subagent_checkpoints` が利用。
- `MemoryDataSourceConfiguration` の `memoryConsolidationDataSource` は `memory-consolidation.db`。Web/Slack の永続 RunRegistry、PersistentCheckpointRepository、GoalRepository、ToolApprovalRepository、ApprovalContinuationStore、既存外部レビューと実装依頼が明示参照。RunRegistry の完了保持は 30 分。Web 設定により in-memory RunRegistry も通常動作。
- `StorageDatabase` の `storage.db` は Project イベント採番と永続ストアを含み、`StorageMigrationCoordinator` が起動時の schema・instance lock・バックアップを担当。writer transaction は同じ DB root で再入を拒否し、rollback を独立に実施する。
- 同じ既存 Bean でも呼び出しごとに別 JDBC connection。物理 DB が同一でも暗黙に一つの transaction にできない。Phase 3 は新しい永続原資を作らず既存の親 Run の予約と単独用 budget を使う。承認の移植、新旧 owner をまたいだ retry、外部発行台帳はこの Phase に持ち込まない。

## 判定

**PASS**。既存の選択回帰は 39 スイート・660 件が成功。追加の Role、保存境界、PR #686 の診断および payload のテストも成功。実行は Maven integration profile のテスト用データルートと一時 SQLite。Phase 2 ではプロダクションコードの変更や実データの処分を行っていない。Phase 3 は Local の単一実行ルートから始め、既存 checkpoint/Workflow の所有者を維持する。

設計取り込み `89d3af5dc`、resume 差分 `b2660e4a8`、レビュー `b7a06b73f`。検証用コミットは本ファイルの履歴を参照。
