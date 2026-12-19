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

## R33 既存環境からの移行試験

Phase 9 では旧実装由来の fixture と停止・照会能力を切り替えられる fake を使用する。[移行完了条件](implementation-briefs/phase-09.md#r33-の移行完了条件) に対応して、次の観測結果を残す。

| 条件・障害注入 | 合格となる観測 |
| --- | --- |
| スキーマ 31 前の領域（既存テーブル保持を含む）／旧経路が取得した口座。正常な旧操作を drain | 対応対象をそれぞれ既存データのまま有効化できる。移行前後の履歴、Checkpoint、所有者、承認・消費、証跡、未マージ成果が一致する。 |
| 結果照会不能・使用量欠落・停止未確認がある口座と、照合可能な別口座 | 不明分と曝露を保持し、Strict が証明できない対象だけを理由付きで保留する。Observed の追加枠・U3 は個別の判断を要求し、旧予約を解放しない。遅着証拠は旧 ID と照合できる。 |
| 各操作の前後でクラッシュ・再起動。旧 worker の遅延発行と新 worker の受付を競合させる | 双方の発行数、承認消費、共有予算の引落しを operation ごとに観測し、同一の発行・消費が高々一回。再開は同じ段階・owner から行う。 |
| 別世代の DB バックアップを復元し、独立証跡が先行・不一致・欠損する場合を作る | 古い所有者で再発行できない。照合不能なら閉じる。照合・drain 後の安全な切り戻しと、未確定発行が残る切り戻しの拒否を両方示す。 |
| 旧経路撤去の dry-run とバックアップ復元 | 読み出し中の参照・保留と共有データを保護し、U4 の独立承認が必要な対象を識別できる。 |

## R34 複数 Grant の設計検証

[Phase 8 の設計レビュー](implementation-briefs/phase-08.md#r34-の設計レビューゲート) では下表を試験計画に含める。複数 Grant を有効化する構成では各試験を受入条件とする。

| 条件・競合 | 合格となる観測 |
| --- | --- |
| 一口座・異なる Project／用途の承認済み Grant 二つが口座の残り一回を同時要求 | 最大一回だけ発行する。もう一方は予算不足。新 Grant の追加で既消費・不明使用量・停止未確認の曝露が変わらない。 |
| 同じ operation に重複する Grant、異なる経路からの再配送、予約と claim の間で停止・再起動 | 重複した権限は合算されない。認可が曖昧なら拒否。一意な場合も claim・外部発行は一回、選ばれた Grant・Activation・共有予算の各消費は一回。部分失敗を新しい操作として再送しない。 |
| Grant 単体・Activation・親 Run／Goal・管理者の各枠を一つずつ使い切る。権限を縮小・失効する | 他の枠に余裕があっても、上限到達・権限外・失効の各ケースで次の発行を拒否する。Strict が強制不能なら閉じ、Observed の追加枠には独立した明示許可が要る。 |
| 改名・表示 ID 差替え・再適用・版変更・再承認・再起動・取消後の再有効化、上位の Job／Activation 再作成 | lineage と累積使用、旧曝露が残る。Goal／Scheduler／Dot／DAG／親 Tool のすべてで正規の受付、再配送、無権限の別 Session を比較し、親や Backend が権限を増やせない。 |
| 旧一系統に承認・失効・不明分を残して移行する構成と、一系統を維持する構成 | 移行前後で所有者・公開範囲・監査と消費の総量を照合でき、残高は複製されない。未対応構成では二つ目を拒否し理由を表示する。 |

## App Server の期限・停止

仮想時計で起動・RPC・turn の残時間、最短上限、失効・停止後の lease、UNKNOWN と後着証拠の非採用を検証する。別 DB の人間承認の取消、登録と設定変更、HTTP・Local の回帰を含む。 [判断と検証条件](../implementation-progress/review-r37-r40.md#r39)。

[実 SDK と stdio Fixture による順不同・重複・停止・失効と再オープンの試験](../implementation-progress/review-r41-r45.md#r41)。

7-A の停止試験には、固定入力が pipe の容量を超える場合、部分読取・無読取、両出力を残した先行終了、子孫に継承された pipe を含める。停止と権限変更は Fixture の通知／耐久台帳の受領点で同期し、同一計画の再送拒否と DB 再オープンまで検査する。 [R47](../implementation-progress/review-r46-r50.md#r47)

7-B では別 Operation における外部 Session ID の再出現、拒否・中断後の使用量、固定 stdin と停止・権限失効を実プロセスで検査する。Codex CLI と Claude の両方で共有された R47 の pipe 処理を通す。 [実施内容](../implementation-progress/phase-07-b-verification.md)

Claude の会計変更では message/request、主ループ result、モデル別累計を個別に試験し、実プロセス経由の再配送・停止・DB 再オープンを確認する。[R51〜R55 の検証](../implementation-progress/review-r51-r55-verification.md)
