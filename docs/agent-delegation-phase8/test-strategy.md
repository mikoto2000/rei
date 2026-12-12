# Phase 8 受け入れ試験

以下は**後続で作る試験**。既存の根拠は[現行調査](current-implementation-inventory.md)。今回の実行結果ではない。各行は public 入口からの期待値と、台帳を直接検査する条件を組にする。

## 特性化と TDD

| 単位 | 現在利用できる試験 | 変更前に追加で固定する境界 |
|---|---|---|
| A | DelegationServiceTest、SubAgentParentApprovalTest、PlanShellExecutionTest、DurableRunRegistryTest | 同 owner 別 slot と Run UNIQUE、managed.owns の分岐、Shell 専用と現在の親判定、detach 中の通知 |
| B | SqliteDelegationLedgerTest、SqlitePlanDispatchOwnershipTest、DelegationApprovalReceiptTest | 一系統の owner 拘束、grant の上書き前情報、旧 debit と scope の全体集計、reserved=2 の途中終了 |
| C1 | ManagedPlanPreparationTest、GoalDelegationReservationsTest、GoalRecoveryTest | 通常の親予約が同じ Goal を含む場合の減算回数と再評価 |
| C2 | SubAgentDagServiceTest、ParallelSubAgentDelegatorTest | graph / child 一括保存と resume UUID、現行 partial の独立枝 |
| C3 | PersistentAgentSchedulerTest、AgentScheduleDispatcherTest | claimDue の予定値、interval / cron の coalesce と不確定発火 |
| C4 | DotCreationReplayTest、DotPersistenceConcurrencyTest、DotResumeIntegrationTest | owner、submission 重複、検証と再開の時差、Goal 付き親の拒否 |
| D | PlanAppServerRpcTest、ManagedAppServerTurnTest | 旧限定 reader と managed maxReads=0、拒否応答・割込順、相関欠落 |
| E | ExternalReviewHistoryTest、MaterialReviewCommandTest、BeginnerReviewServiceTest、ClaudeCodeReviewsTest | 旧 Session 一回継続、指摘の対応、提案保存と履歴反映の切断 |
| F | ImplementationRequestServiceTest、IsolatedImplementationServiceTest、CodexImplementationAdapterTest、ClaudeImplementationAdapterTest | 旧 commit 時点、merge-claim、dirty 保全、既存の親評価と客観判定 |

変更前の Characterization に続き、t_wada 流で一つの失敗を期待理由まで確認し、最小実装で Green、責務を整理して再実行。単体は純粋なキー・権限積・状態遷移、契約は実 Repository と Adapter、統合は独立 Connection・再起動、E2E は v1 設定と CLI / Application、実承認、台帳、制御した transport / process、観測、結果確認まで通す。

## 受け入れケース

| ID | 入力・障害注入 | 必ず観測する結果 |
|---|---|---|
| A1 | 親 LLM の認可済み Plan HTTP と Local を別々に実行。返答消失後の再配送、同じ Task の別 slot、別 Session からの偽装 | 同じ receipt と発行一回、別 slot は別の子、越境拒否。親枠と停止版を全子で共有 |
| A2 | ハンドル取得前、claim 前後、採用 CAS 前後で親停止・異常・detach、期限・認証・Policy 縮小 | 停止先行は採用ゼロ。既発行は UNKNOWN と後着証拠、採用先行は履歴不変。通常 /resume に新規発行なし |
| A3 | 承認直後、通常 Run 予約途中、投影直前で停止し DB を再オープン | 既決定と予約を使い回さず、採用後は同じ版を一回だけ反映。通知不明は明示 |
| B1 | A/B の別 Project・別 Grant が同じ scope の最終一枠、次に同じ lineage の別発火が lifetime 最終一枠を競合 | 各々で成功最大一件。scope、grant_debits、親 receipt と実送信を照合。旧 CLI・別 Profile・別名からも上限不変 |
| B2 | 同一 Activation の二 node、同じ Operation の複製、分割と修復、親の最後の一枠競合 | 発火上限を越えず、Attempt は初回だけ debit、各 ordinal は一意。元の Goal と親ラッパーで二重引落なし |
| B3 | 重複目的、枯渇と別候補、取消・再承認・改名・設定削除・boot 変更、別用途への再登録 | 合算・差替えなし。旧版、失効、消費と UNKNOWN を保持し、別用途には新しい人間決定が必要 |
| B4 | 旧一系統を未確定ありで移行し再適用。旧情報欠落、片側 DB 復元、witness だけ新しい、期限後の再 claim | 再適用で総数・ID・参照不変。帰属不明は scope 停止。新しい Grant に残枠が複製されない |
| C1 | Goal の通常呼出と子が競合、pause / resume、stage 変更、再評価、待機、取消、再作成 | 同じ物理枠は一回、未発行証明なしの返却ゼロ。UNKNOWN 子を飛ばさず、完了条件は既存 gate で判定 |
| C2 | A→C、B→D を逆順完了、A 不明、部分継続と停止設定、wave 間再起動、同時 resume | C 保留、D は許可時だけ一回。graph の元 ID と残枠を維持し、古い revision を拒否 |
| C3 | 同じ due に二 worker、DST、遅延、長時間実行、重複イベント、再起動、Grant 失効 | 元予定に一受付、履歴の実開始は別。過去回を埋めず、保留発火を自動再実行しない |
| C4 | Dot の同じ依頼を別 worker・member で再配送、同じ submission で本文交換、期限後の通知、再開 intent 障害 | 同内容は同じ receipt、入替・代理承認拒否。人の検証前は未採用。MCP と委譲の二重発行なし |
| D1 | 正常一件、別 thread / turn / call、名前空間、余分な引数、path・リンク・秘密・サイズ、直接 Shell 要求 | 許可した固定資料だけ実行、権限外は本文送信ゼロ。未承認の空エラーも送らない |
| D2 | 実行可・開示不可、追加承認後の元資料変更、待機中の失効、送信前の停止 | 実行回数と送信回数を別集計。承認 frame と完全一致する場合だけ一回。期限・失効時ゼロ |
| D3 | 実行後保存前、保存後送信前、送信直後の切断、同要求再配送、追加 turn、遅延 usage | K と D が各一意。元と追加の曝露、既知小計を保全。重複応答なし。予算不成立は送信拒否 |
| E1 | 通常 / 資料 / 固定 repo / 教材を個別に request から受領。根拠欠落、ページ順違い、却下 | 正しい版だけ受領可能。検証不能を未確認と表示し、Backend 成功で業務完了しない |
| E2 | 旧指摘の再レビュー、差分変更、旧結果遅着、修正提案直後に切断 | 指摘対応・未解消保持、Change Set 一件。再送・実装・Git なし。旧購読と Session が維持される |
| F1 | 一時 repo で仕様変更、元 tree の dirty、別 Worktree、リンク、想定外ファイル、test 失敗と停止 | 旧許可拒否、利用者領域不変、未受領成果保全。実行者に Git 権限なし |
| F2 | 同一評価者の別名、テスト後改変、評価の再配送、親による受領、異なる artifact | 独立性・同一 digest・人間決定のいずれかが欠ければ commit ゼロ |
| F3 | 正常な評価→受領→commit→merge。各 claim 前後で ref 移動、保護変更、オブジェクト作成後、ref 更新直後に停止 | 二つの独立決定。CAS 敗者は変更ゼロ。成功済みは reconcile で補記のみ、曖昧なら UNKNOWN。実 repo は使用禁止 |

## 競合と品質の判定

テストでは Clock と単調時間、二つの独立接続、Latch / Barrier、書込み直前・直後で停止可能な Fixture を使う。各段の writer 取得前に同期し、保持中に相互待ちを作らない。配送順を反転し、再オープン後に DB と witness、送信 spy、親枠を比較。[障害表](persistence-and-recovery.md)の全行で未発行証明と不明を分ける。実プロセス試験だけ有限 deadline と回収の上限を記録する。Thread.sleep による順序制御は禁止。

実装開始時に最新 main、[DEVELOP](../../DEVELOP.md)、POM と CI を確認。[直前の再現記録](../agent-delegation-phase1/implementation-progress/review-r51-r55-verification.md)の Windows 10,141 件（成功 10,131、失敗・エラー 0、Skip 10）、Shell 116、Claude 31 / event 39、WSL2 197、軽量 CLI 224、構造検査 7 は履歴値。増減の理由と実行環境を示す。

最終実装 SHA で Windows JDK 25 の `.\mvnw.cmd -Pfull,quality verify` と `.\mvnw.cmd -f terminal/pom.xml verify` を基準に実行する。Runtime Fixture の前提と追加プロパティは上記再現記録と最新 CI に合わせる。全体単体・統合、SQLite migration と復元、ArchUnit、全体 Spotless・Checkstyle・SpotBugs、package / verify、Native 設定静的照合、利用可能な WSL2 では Linux 側に配置した関連検証を含める。通常 chat / Provider / Tool / resume、旧親、旧 CLI、Goal・DAG・timer・Dot、六 Backend、管理と復旧を非回帰対象とする。実資格・実課金・本番 DB は使わない。失敗・未実施・Skip の根拠は個別に報告し、古い成功を転記しない。
