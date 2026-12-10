# テスト計画と実行順序

P2 は下表の **Local・結果、親子予算、Run、承認、既存 resume と DB の境界**に絞り、既存 fixture を優先する。外部 Runtime と業務 Workflow の特性化は変更直前の Phase 5〜10 に行う。後続では同じ入力を新入口に渡し、構造・権限・副作用を比較する。パス・日時・ID は正規化し、差分は意図した新契約と対応付ける。

| 群 | 現行 characterization と保持 | 追加必須・完了条件 |
| --- | --- | --- |
| Local/Result | `SubAgentRunnerTest`, `SubAgentIntegrationTest`, `SubAgentResultValidatorTest`, `SubAgentEvidenceTest`, `SubAgentSemanticValidationTest`, `SubAgentParentApprovalTest` | 3 同梱 Role を fixture、Tool の積集合と権限拒否、型/schema/証拠/意味、サイズ、repair 上限、text の明示 opt-in。結果確定後の再読取で再実行ゼロ。 |
| 状態/予算 | `StandaloneSubAgentBudgetTest`, `SubAgentDagServiceTest`, `ParallelSubAgentDelegatorTest`, `DurableSubAgentRepositoryTest`, `CancellationLifecycleTest` | grant activate 再配送・rename/reload/restart/renew/expiry、shared quota・unknown、2 connection/worker、取消競合、各 operation key 一意。 |
| 管理 | `ApprovalContinuationTest` と現行 CLI/API の status/help/認可エラー | read-only と explicit action の一覧、6 backend の missing prerequisite、last-known-good と診断、deny の順序と権限、reenable の scoped effect、offline spy。 |
| Plan/App | `ChatGptSubAgentBackendTest`, `ChatGptSubAgentPartitionTest`, `PlanAppServerClientTest`, `CodexAppServerRoutingTest` | 契約 fixture、401/403/429/5xx、切断・out-of-order 通知、未知の retry 禁止、App thread/turn 照合、cancel/resume と capability。 |
| Process | `CodexExternalAgentExecutorTest`, `ClaudeCodeReviewsTest`, `ExternalAgentProcessCleanupTest` | fixture executable の cwd/env/exit、parent/child cleanup、stdout/stderr 上限、resume の account owner mismatch。 |
| Workflow | `ExternalReviewHistoryTest`, `ExternalAgentEvaluationIntegrationTest`, `CodexImplementationAdapterTest`, `ClaudeImplementationAdapterTest` | request→merge/reconcile、spec/head変更による承認失効、独立評価、拒否、human-only、各 review 導線と再レビュー、dry-run U4。 |
| Owner と層 | legacy ワークロードの ID/件数、現行 quality profile の回帰 | ArchUnit で core→backend/CLI/Spring/process を禁止、legacy 経路から Runtime 直呼び禁止、policy gate を経る入口、DB adapter 以外の SQL を禁止。 |

## 決定的な競合・クラッシュ試験

| 注入位置 | 実装方法 | 期待値 |
| --- | --- | --- |
| quota read 前と claim 境界 | 2 process/connection と barrier、同一 grant/activation key | 1 attempt・1 debit・1 start。別 activation も lifetime/shared の残りを超えない。 |
| claim 後、handoff 前 | transaction commit 直後に process を停止、時刻を fake clock で進める | 送信したか不明なら保留。明示的な未送信証跡がある場合だけ同一 attempt を再開。 |
| remote execute 後、handle 保存前 | fake Runtime に受付 ledger を残し response を失わせる | status から同一 key を照合。非対応 Runtime では UNKNOWN が持続。 |
| reload/revoke/dispatch 並行 | barrier で valid config swap の直前に durable deny commit | deny 後の start は 0。進行中 cancel と完了は version/CAS で 1 つだけ確定。 |
| result 書込後、上位通知前 | fake delivery を停止し worker restart | outbox 再送、同じ result digest と caller event key、通知重複の副作用なし。 |
| Git merge 後、DB finalization 前 | temp Git repo/protected branch fixture で成功後 abort | expected head/ref の照合で既存 commit を確定。差があれば手動照合。 |

sleep に依存せず latch、fake clock、forked process、実 SQLite temporary DB、fixture transport を使用。各成否について DB row、outbound call、Git ref、process tree の観測を残す。read-only status のテストでは実行用 transport と credential provider を fail-on-call に寄せる。metadata 実行用 spy は default/refresh/offline を区別する。

## CI の順序

1. .mvnw.cmd test -q で単体・characterization・backend fixture。失敗時は移行対象入口と旧入口の両方で再現。
2. .mvnw.cmd verify -Pintegration で SQLite 競合、アダプタ、Git worktree、承認→完了を temporary workspace で検証。
3. .mvnw.cmd -f terminal/pom.xml test でコマンド help、実効設定・モデル表示の CLI parity。
4. .mvnw.cmd -Pquality verify で ArchUnit、型境界と従来の品質 gate。
5. Live は [別枠](live-and-copilot.md)。CI 必須 job は既定で通信・実アカウント・実課金を要求しない。

失敗結果と再現キーを証跡に含める。fixture が赤い場合は削除や skip で通さず、既存回帰か仕様の変更かを明示して review に戻す。

## Phase 5 の継続検証

固定送信に実際の Shell 承認、別 connection の Goal 予約、保護本文と登録済み Plan のテスト Transport を接続する。claim の直前・直後で取消と未発行の扱いを比較し、再起動後の重複発行と予算の回復を確認する。[実施結果と残課題](../implementation-progress/phase-05-continuation.md)
