# 既存の入口・資産と Runtime 移行

本計画の実装開始点は P2。各行の検証は新しい公開入口経由で実施し、旧入口の互換試験と対にする。クラスが所属するパッケージや実装名は現行ソースで確認し、移設は所有権切替後に行う。

| 現行資産 | 移行先・単一所有者 | 互換契約と切替段階 |
| --- | --- | --- |
| `SubAgentRunner`, `SubAgentToolPolicy`, `SubAgentResultValidator`, 証拠・意味検証、修復 | Local Runtime と共通 Result pipeline | Tool の積集合、修復回数、timeout、JSON 検証を P2 で特性化、P3 で同じ fixture を新入口へ。 |
| `StandaloneSubAgentBudget`, `SubAgentDagService`, `ParallelSubAgentDelegator`, `DurableSubAgentRepository` | 予算台帳、Delegation Service、旧 checkpoint reader | DAG の子 ID・依存・並列上限を P4/P8 で確認。旧親の途中から新子を起こさない。 |
| `RunRegistry`, 永続 checkpoint、`ApprovalContinuationStore`, `ToolApprovalRepository` | 既存 Run/承認の所有者、Delegation から ID 参照 | polling、resume、cancel、重複承認の扱いを保持。P4 で旧継続物を確認。承認 ID を新 attempt に転用しない。 |
| `ChatGptSubAgentBackend`, `ChatGptSubAgentPartitionTest` の責務 | Plan HTTP Runtime | P5。認証・rate limit・partition、メタデータ、cancel の現行差を固定。旧の backend 選択と新 Profile 選択を同一 call で評価しない。 |
| `PlanAppServerClient`, `CodexAppServerRoutingTest` の責務 | Codex App Server Runtime | P6。owned thread/turn、通知、resume/cancel、切断・credential 変更の相関を保存。プロトコル未対応時は能力を落とす。 |
| `CodexExternalAgentExecutor`, `CodexImplementationAdapter` | Codex CLI Runtime と Workflow adapter | P7/P8。command 粒度、cwd、stdout/stderr、timeout と子プロセス cleanup を再利用。子孫の終了が不明なら reconcile。 |
| `ClaudeCodeReviews`, `ClaudeImplementationAdapter`, session store | Claude Code Runtime と Workflow adapter | P7/P8。session ID を所有者と結び、別 Profile/AccountBinding で resume しない。人の login は runtime invocation と分離。 |
| Copilot SDK | Copilot Runtime | P10。能力・実行経路ごとに opt-in。既存提供経路は保持。 |
| `ExternalReviewRepository`, review 履歴・会話・継続 | レビュー Workflow と旧の読み取り adapter | P8/P9。親 Tool は提案・照会まで。旧 review ID は旧 reader、新 ID は Workflow。 |
| `ImplementationRequestRepository`, isolated implementation service、Git/merge claim | 実装 Workflow と worktree/Git executor | P8/P9。独立評価、承認者、head/base、merge claim を追跡。旧作業の Git 基準点と worktree を保存。 |
| `GoalRepository` と Scheduler | Goal/Scheduler 所有者、Delegation の stable activation key caller | P4/P8。再起動時も同じ activation を再配送。cron 修正や表示名変更で lifetime quota を作り直さない。 |
| 既存 CLI・管理 API・Tool・REPL・TUI | CLI/API は新入口への adapter。旧コマンドは同じ gate | staged per-entry cutover。互換 alias は単一の canonical action に解決。ヘルプと capabilities を API の同じ registry から表示。 |

## Backend ごとの切替と停止

| Backend | 先行 gate | 正常系 / cancel / resume | 旧への復帰条件 |
| --- | --- | --- | --- |
| Local | fixture の結果・Tool・artifact と承認 parity | ローカル allowlist、timeout と cancel、checkpoint は保存済み状態から | 未開始の新規要求のみ。新 attempt は既存 ID で収束。 |
| Plan HTTP | model discovery、binding、billing route、明示 grant、mock 401/429/5xx | request ID と cancel capability。cancel API がない場合はローカル待ち終了と remote 状態を別記録。resume は既知 handle を照会できる場合に限る。 | 新規 routing を停止。送信不明は照合し、旧 backend 経由の再送を禁止。 |
| App Server | handshake / protocol pin、resource owner、probe は明示操作 | thread/turn ID と stream cursor、切断後照会、out-of-order/重複、cancel acknowledgement | binding 単位停止。新側の orphan を reconciliation queue に保持。 |
| Codex CLI | executable/version/provider、独立 worktree、引数/env の allowlist | process tree・終了・出力上限、外部 ID が確認できなければ resume unsupported | kill の確認まで逃がさない。旧 CLI への自動 fallback は行わない。 |
| Claude | version と session mode、独立 cwd、認証 owner | stdout parser、session owner、review/implementation operation ごとに cancellation | backend が完了不明なら照会または管理者確認。 |
| Copilot | [Capability 判定](live-and-copilot.md) を A〜F 順に通過 | SDK session/tool permission/auth/billing evidence ごとに限定 | feature flag を閉じ、旧 provider routing は維持。 |

各 backend の「実装済み」「設定解決済み」「診断済み」「実行可能」は独立して表示する。互換入口も新 Profile を暗黙に補完しない。外部 ID だけを根拠に別の principal に復旧を許さない。

## Phase 9 の旧系列と発行所有権

原資別に [旧版と全入口](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r68) を照合する。旧 ExternalAgent、管理 CLI、稼働中の worker とその再起動を含めて単独所有を実証する。同じ scope の別経路を一部だけ移行して拘束を回避しない。R33・R54・R55 の機能同等性と利用者判断を維持する。
