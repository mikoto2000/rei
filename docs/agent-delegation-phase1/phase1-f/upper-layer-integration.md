# 上位機能と入口の統合

caller は Role 等の登録や Runtime client を直接保持せず、`plan → present/authorize → submit → observe/cancel/reconcile` を利用する。予算を新しく作る場所とデータを所有する場所を分ける。caller は task と親制約、Delegation は操作・実効権限と結果、既存 Run/Workflow は利用者に見せる進捗・採否を所有する。

| 入口・機能 | policy と owner | 状態の引継ぎ・試験 |
| --- | --- | --- |
| 通常チャット / parent Tool | 明示派遣の preview/request と許可済みの自動派遣を分ける。親の Tool 最大権限を積集合に入れ、子 Task/Tool の再委譲は個別許可。 | 通常 LLM connector は維持。子の独立 context、親中止、親への構造化結果、子 Tool の承認枠を比較。 |
| 手動 CLI / Web / Native | principal と Project の検証後、同じ canonical action と idempotency key。GUI は v1 で状態と承認を優先。 | error code、safe hint、authz、status read-only、二重クリック・再接続を試験。 |
| Run | 親 Run の既存 ID と使用量枠。Attempt は子 Run を参照、進捗を既存 event stream に投影。 | 終了・取消・親 detach を分離。30 分で Run 投影が失われても未知 attempt を保持。 |
| Goal | Goal は再評価／再試行と予算原資を所有。次の Goal attempt は先行実行の未知を自動で回避しない。 | pause/resume/cancel/restart で Goal/Delegation の相関と台帳を比較。 |
| DAG・並列 | node ごとに stable admission key、同じ activation と親枠。dependent node は必須成果確定後に解放。 | 依存失敗、独立 node、concurrency、restart 時の同一受付、複数 child の out-of-order。 |
| Scheduler | job ID、予定発火時刻・発火世代で stable activation。許可の無い発火は待機/拒否と監査。 | retry、misfire、同時発火、個別 timezone の予定時刻、grant 枯渇。 |
| Dot Job / チーム | 既存 Job/Dot の持続 ID、Project/主体と明示 Role 選択。承認代理、role 増殖による quota bypass を拒否。 | Job 再配送で同じ receipt、固定メンバーの権限、途中の失効。動的チームは将来。 |
| Checkpoint / Resume | checkpoint は所属 owner を記録。旧 checkpoints は旧 reader と owner、新 attempt は保存した epoch と operation key。 | 過去の config/auth を暗黙に選び直さず不一致を表示。 |
| レビュー・隔離実装 | [Workflow](workflow-and-rollout.md) の業務 phase。委譲結果と独立評価、人の受入を独立記録。 | actor、plan digest、artifact digest、head/ref、merge claim を各 checkpoint で照合。 |

Phase 7 統合後の具体案は[上位受付と元発火](../../agent-delegation-phase8/upper-execution-and-activation.md)・[Caller 別の保存と再開](../../agent-delegation-phase8/goal-dag-scheduler-dot-integration.md)に記載した。
