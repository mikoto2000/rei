# Phase 8-0 設計レビュー対応の検証記録

2026-12-13（日本時間）。[指摘と設計の対応](review-r56-r62.md)の自己レビュー。今回の PASS は設計上の判定に限る。利用者判断は [P8-U1=C](confirmed-decisions.md)。独立レビューの再承認と実装結果を先取りしない。

## 作業基準

| 対象 | 確認値 |
|---|---|
| 開始時 git fetch origin --prune / 提出前 git fetch origin | origin/main はともに `13d55ff9f1a0aa7d2c8407cbe17c10f186f8b542`。PR #691 以降の追加差分なし |
| 設計の起点 | `b96b07d76ae71d268cc5c2b304ff3943d31cbe27`。レビュー対象・ローカル設計先端・origin/codex/agent-delegation-phase8-design 一致。main から 21 先行、遅れ 0、未統合。これを包含し重複適用なし |
| 専用ブランチ | `codex/agent-delegation-review-r56-r62` |
| Worktree | `C:\Users\mikoto\.codex\worktrees\review-r56-r62\rei` |
| 検証記録を除く設計先端 | `27554e9e5771a9a8a9f9e373768fb649839b770c` |
| 本書を含む提出 HEAD | 専用 Worktree で `git rev-parse HEAD`。検証記録自身を含む SHA は最終報告に記載 |

## 静的調査と自己レビュー

| 対象 | 読み合わせた根拠と修正・反例 | 設計判定 |
|---|---|---|
| R56 | PlanReviewWorkflow、FixedSnapshotOperation、PlanShellExecution、StorageDatabase、SqliteDelegationLedger、ToolApprovalRepository、ClaimedCliProcess。旧記述の「承認から S」の順を補正。S monitor が外側、claim transaction は supplier 前に完了。停止受付と確定、連続開始と分離開始を分けた。元 DB だけ閉じた時の別 worker を排除し、Local の開始と投影にも適用 | PASS |
| R57 | StagnationChatModel、BoundedToolLoop、RunLlmConnectionModel、RunExecutionContext、ToolLoopSupport、SubAgentTools、RunRegistry、PersistentCheckpointService、ApprovalContinuationStore。実行後保存や claimToolId の UUID 補完では復旧時に取り違える。元応答の位置と一回の受領を保存する | PASS |
| R58 / R34 | DelegationCommands、DelegationAdministration、PlanStandingGrants の申請・適用・取消、grant_debits。七点を独立用途、原資、系列、旧移行、発火、競合、縮退で再照合。用途審査・消費系列・設定版・決定版を分離。新設や失効後の改名による口座上限の迂回を拒否 | PASS |
| R59 | ledger の POSSIBLE と PlanBudgetManagement の操作合算、PlanShellActivations の親転記を照合。親完了で子も消す例と、累積に子内訳を足す例を除外。未発行時の外部 FK を別の発行関連に移した | PASS |
| R60 / R37 | Codex App Server 0.162.1 の thread/start、item/tool/call、ServerRequest と DynamicToolCallResponse を固定版で照合。PlanAppServerRpc の pendingRefusal と ManagedAppServerTurn の禁止条件を区別。要求・実行・公開・発行の四条件を確認し、消失した RPC には拒否も返さない | PASS |
| P8-U1 / R61 | DelegationDefinitions・DelegationConfigLoader と六経路の実モデル観測を照合。独立性を固定し、モデル関係の不明と実行許可の欠落を区別。異なる Profile や量子化で required を満たした扱いにしない | PASS |
| R62 | ImplementationRequestService、ImplementationProposal、IsolatedImplementationService と旧両 Executor を照合。旧の編集対象、先行 commit・merge の対象、購読と API の差を正式な撤去判断に反映 | PASS |
| 永続化 | S の CAS・外側排他と C/M の別 commit、独立証跡、片側復元、再開禁止と既存 owner の照合を各境界で確認。物理変更は未実施 | PASS |
| 実装計画 | 公開 9 単位のまま。A 後の C は Local を先行でき、外部自動時のみ B 必須。静的 E は D に依存せず F のレビュー起点だけ E 必須。Copilot の 10-D〜F、実配備の 11 は別判定 | PASS |

現行試験の比較対象は ToolLoopSupportTest、StagnationChatModelTest、ApprovalContinuationTest、DurableRunRegistryTest、PersistentCheckpointServiceTest、SubAgentToolsTest、PlanShellExecutionTest、SqliteDelegationLedgerTest、PlanAppServerRpcTest、ImplementationRequestServiceTest、ImplementationProposalTest、IsolatedImplementationServiceTest、CodexImplementationAdapterTest、ClaudeImplementationAdapterTest など。既存の保存失敗、失効、重複、復旧、管理 RPC、隔離・Git の期待値を参照した。[追加試験](test-strategy.md#レビュー追加試験)は実装時に作成する。

**Phase 8-0 は設計 PASS、最終独立レビューに提出可。** 8-A は対象設計の承認と着手依頼後に開始可能。R56・R57 の競合を実装で実証する前に発行を開かない。全 writer の排他、復元、応答時間、Provider での追加発行・終端、モデル由来、OS 隔離、Git 競合、経路別同等性は未実証。新経路の実環境は NOT READY、実動作 UNVERIFIED。撤去は HOLD。追加の利用者判断なし。

## 文書検証

- Phase 8 の 28 文書と Phase 1 の関連 8 文書を UTF-8 で読取り。Markdown の相対リンクを各親ディレクトリから解決し、重複接尾辞を含む見出し、表の列数、コードフェンス、索引、9 依頼書の参照を検査。履歴は初回 design-review の本文を維持し案内だけを追加。旧 P8-U1 の選択肢は履歴に限定した。
- Java はリンク先と同名型の宣言、リンク直後のメソッド名と括弧、試験名は src/test のファイルと静的照合。ビルドによる型検証とは区別する。U1〜U4 と R1〜R55 は判断記録ごとに、R34 の七点と R37 の四認可は正式依頼と見出し・本文の両方で照合した。
- 静的検査 PASS。36 文書、相対リンク 742 件、見出し参照 82 件、Java リンク先 164 ファイル、リンク直後のメソッド参照 99 件、既存テスト名 54 件。試験 ID は既存 19 件と追加 25 件、計 44 件で重複なし。参照漏れ・検査エラー 0 件。
- Git は `git diff --check b96b07d76ae71d268cc5c2b304ff3943d31cbe27 HEAD`、`git diff --name-status b96b07d76ae71d268cc5c2b304ff3943d31cbe27 HEAD`、`git status --short --branch` で範囲と作業状態を確認。差分検査 PASS、文書のみ、専用 Worktree は clean。原作業ツリー・ローカル main・他 Worktree は変更せず、push・PR・merge なし。
- 設計のみ。Java、軽量 CLI、品質ゲート、Native、実 Runtime・外部推論・課金、実資格、本番 DB、migration、障害注入は未実施。Phase 7 の数値は履歴。実装コード、テストコードの変更なし。8-A 以降に未着手。

## 設計変更とコミット

以下の設計変更に、本書の検証記録コミットを加える。完全な一覧は `git log --reverse --oneline b96b07d76ae71d268cc5c2b304ff3943d31cbe27..HEAD` で取得できる。

```text
d3881eb6a docs: R56 親停止の確定点と writer 順序・部分障害時の閉鎖を定義
3f14c8739 docs: R57 親の Tool 実行前に step と slot を確定し応答消失から照合する設計
66dcf0e8c docs: R58 用途の同一性審査と Grant 系列の継承を管理操作に結び付ける
9f02e768c docs: R59 親子 Operation の専用予約と turn 使用量・曝露の境界を定義
55d75335b docs: R60 追加承認を元 RPC の残期限と送信権に束縛
ef816e7f7 docs: P8-U1 の C 案を確定し初回の選択肢と自己レビューを履歴に区分
4edb28a02 docs: R61 評価 Policy と六つの Backend の証拠で実効モデルを判定
fe1dd606c docs: R62 隔離実装の能力差と Phase 9 の経路別撤去判定を分離
b3c512c47 docs: 8-A と 8-B に停止・再配送・用途審査の実装順と判定を追加
072788d5b docs: Goal・DAG・Scheduler・Dot の各起票と停止に R56・R57 を適用
671bd8f62 docs: 8-D〜F の追加発行・業務受領・独立評価の合格条件を更新
55c133a1d docs: R56〜R62 の障害注入と期待件数を受け入れ試験に追加
78bb954a2 docs: 受付から業務成果までの永続化順序と未発行の開示記録を明確化
40d56fa74 docs: 診断・通知と分割計画を各レビューの通過条件に接続
4084bd449 docs: Phase 1 の索引・全体依頼・切替計画を確定判断に合わせる
16d4b593e docs: P8-U1 と R56〜R62 の採用根拠・実証条件を設計索引から参照
ec8bff52b docs: 自己レビューで Tool ID の再生成と親子の終端・会計境界を補足
03e7a2af8 docs: R56 の起動前停止・失効入口と連続 handoff の競合順を明記
27554e9e5 docs: 審査入力と競合テストの待ち合わせ条件を自己レビューで補正
```

## 変更ファイル

全 33 件。A は新規 3 件、M は更新 30 件。

```text
M docs/agent-delegation-phase1/README.md
M docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-08.md
M docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md
M docs/agent-delegation-phase1/phase1-f/workflow-and-rollout.md
M docs/agent-delegation-phase8/README.md
M docs/agent-delegation-phase8/backend-capability-matrix.md
M docs/agent-delegation-phase8/cli-and-tool-contract.md
A docs/agent-delegation-phase8/confirmed-decisions.md
M docs/agent-delegation-phase8/current-implementation-inventory.md
M docs/agent-delegation-phase8/design-review.md
M docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
M docs/agent-delegation-phase8/host-tool-and-disclosure-design-r37.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-a.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-b.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-c1.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-c2.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-c3.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-c4.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-d.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-e.md
M docs/agent-delegation-phase8/implementation-briefs/phase-08-f.md
M docs/agent-delegation-phase8/implementation-roadmap.md
M docs/agent-delegation-phase8/isolated-implementation-workflow-design.md
M docs/agent-delegation-phase8/persistence-and-recovery.md
M docs/agent-delegation-phase8/phase-boundaries.md
A docs/agent-delegation-phase8/review-r56-r62-verification.md
A docs/agent-delegation-phase8/review-r56-r62.md
M docs/agent-delegation-phase8/review-workflow-design.md
M docs/agent-delegation-phase8/standing-grant-design-r34.md
M docs/agent-delegation-phase8/test-strategy.md
M docs/agent-delegation-phase8/upper-execution-and-activation.md
M docs/agent-delegation-phase8/user-decision-points.md
```
