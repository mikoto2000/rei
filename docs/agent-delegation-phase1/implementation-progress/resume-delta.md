# PR #686 と委譲設計への影響

起点は main の `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`。設計成果は `4c827134b78a0a19b5aef310bf553ab76d788d47`、その旧コード基準は `f6a329f924ec2067b89c2df715ca2a8114901aee`。設計文書パスのみを取り込んだ。

| 対象 | 差分と Phase 2〜4 の扱い |
| --- | --- |
| 通常チャット / ResumeCommand | コマンド本体と接続選択の API は変更されていない。通常チャットの Run 作成と Session/Project の関連、選択済み RunLlmConnection をそのまま利用する。新委譲の手動実行は通常チャットの /resume、Continuation、Retry、Reconcile に接続しない。 |
| Checkpoint とプロトコル | 永続 checkpoint が Project/Session と protocol history の所有を継続検証する。既存 revision と同じ参照は反復 resume でも保持。欠落した末尾 Tool call は replay 対象から除外し、復元時の修復をイベントで通知する。 |
| 承認・Tool・予算 | 承認 continuation の保存上限を維持。進捗カウンタの checkpoint 化に接続情報を複製しない。新規委譲は親の既存 Run 予算と Tool gate を再利用し、元の承認を新しい試行の権限として借用しない。 |
| 上位・外部 | durable SubAgent、Goal、Scheduler、Dot、Backend 選択に直接変更はない。既存 ID の再開と上位の予算 ownership を変更しない。 |
| 関連検証 | PersistentCheckpointServiceTest、CheckpointProtocolResumeTest、ChatExecutionFailureDiagnosticsTest、ApprovalProtocolHistoryTest、ResponsesReplayContractTest、ModelMessagePayloadStoreTest、Terminal RunEventOutputTest を回帰対象にする。 |

新しい試行は実行入口と親 Run に相関させる。修復イベントは既存 Run の観測情報であり、新しい委譲の成功や送信再試行の根拠にしない。現在の作業範囲で利用者方針の変更は不要。
