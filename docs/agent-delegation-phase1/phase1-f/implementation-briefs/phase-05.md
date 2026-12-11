# Phase 5 実装依頼書 — Plan HTTP の限定外部実行

れいのエージェント委譲基盤で、Phase 5 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P3、P4、SQLite 境界レビューと実効権限 |
| 目的・利用者に届く成果 | 固定 Snapshot に読取限定の外部 Profile を選び、結果と未確定を識別する |
| 対象 | Plan adapter と grant、ledger claim、storage migration、sticky unknown/reconcile、メタデータ |
| 対象外 | 全 Runtime、動的 Tool、無制限の外部自動化、live の既定実行 |
| 既存再利用・変更対象 | ChatGptSubAgentBackend、既存 Plan account、SQLite coordinator、approval |
| 新規実装と変更手順 | 同一 Tx で claim/debit、開始前 deny、固定 disclosure 承認、401/429/timeout mapping、resume/reconcile |
| 中断条件 | 台帳二重消費、実外部効果不明後に再送、課金証跡無し |
| 切り戻し | 新規受付を閉じ、未知は台帳と元 backend で照合。DB の backup を確認 |
| 残留依存とリスク | 送信先の過去要求照会・cancel 非対応時は能力を落とす |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [persistence-design.md](../persistence-design.md) · [backend-contract-tests.md](../backend-contract-tests.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

承認・永続予約・フェンスより前に外部送信しない。UNKNOWN は再送可能状態に変換しない。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。2 workers と DB crash、shared/unknown、expiry/renew、送信後未知、cancel、通常チャット非回帰。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## Phase 5 の現行差分

最新 main との調整は [統合記録](../../implementation-progress/phase-05-delta.md)、実装済み境界と保留は [実装記録](../../implementation-progress/phase-05.md) に記録する。

継続分の承認・Goal 予約・Snapshot の接続、および次の作業単位へ進む条件は [Phase 5 継続実装](../../implementation-progress/phase-05-continuation.md) に記録する。

製品接続には手動 Shell と、承認済みの恒常許可を利用する既存 `delegateTask` を使用する。外部口座の切替、独立実行、障害注入と後続 Backend の適用条件は[製品接続の記録](../../implementation-progress/phase-05-product.md)を参照。
