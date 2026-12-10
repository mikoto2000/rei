# Phase 8 実装依頼書 — 上位機能と隔離 Workflow

れいのエージェント委譲基盤で、Phase 8 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P5、使用する P6/P7 経路、現行各 workflow parity |
| 目的・利用者に届く成果 | Goal/DAG/Scheduler から予算付き委譲、レビューと隔離実装を状態で操作できる |
| 対象 | activation key、親枠、Job、レビュー全導線、隔離 Worktree/検証/独立評価/採否/Git |
| 対象外 | 旧 CLI 廃止、古いデータの処分、親 Tool に human 操作移譲 |
| 既存再利用・変更対象 | GoalRepository、RunRegistry、SubAgentDagService、ImplementationRequestRepository、ExternalReviewRepository |
| 新規実装と変更手順 | callers の owner pin、並列と失敗集約、承認 digest、Git CAS/reconcile。上位と業務を別レビュー |
| 中断条件 | human-only bypass、承認済み head 不一致、未解決の両 owner |
| 切り戻し | 入口ごとに新規を閉じ、既存 owner を drain。Git/data を保持 |
| 残留依存とリスク | 業務用の代替 Role は評価の独立性を別途確認 |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [upper-layer-integration.md](../upper-layer-integration.md) · [workflow-and-rollout.md](../workflow-and-rollout.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

人の承認を親 Tool へ移譲しない。評価・受領・Git 操作を独立させる。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。同時 fire、DAG resume、Goal budget、review/再 review/tutorial/提案、merge 異常と再照合。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。
