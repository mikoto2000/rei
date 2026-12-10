# Phase 9 実装依頼書 — 新規受付切替と旧データ保全

れいのエージェント委譲基盤で、Phase 9 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P8 と路線別同等性、復元 rehearsal |
| 目的・利用者に届く成果 | 単一の新規入口で既存 ID も照会し、処分対象を dry-run できる |
| 対象 | U0〜U3 owner cutover、read-only legacy、U4 dry-run/保全・別承認 |
| 対象外 | dirty worktree、Git ref、資格情報、共用 table のデータ削除 |
| 既存再利用・変更対象 | 既存 repositories、StorageMigrationCoordinator、Worktree とバックアップ契約 |
| 新規実装と変更手順 | 各入口を切替、出入りの ledger を比較、drain と retention、対象ごと復元 rehearsal |
| 中断条件 | 未解決 attempt、in-flight owner、hold、バックアップ実証無し |
| 切り戻し | U3 は新規のみ復旧。U4 は個別承認・backup 復元。新 ID を旧で処理しない |
| 残留依存とリスク | 不可逆処分は別許可。active references が残る限り gate を保留 |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [workflow-and-rollout.md](../workflow-and-rollout.md) · [persistence-design.md](../persistence-design.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

二重受付と他 owner の書き換えを防ぐ。実データの処分を個別承認・復元実証前に行わない。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。旧 ID resume/cancel、二重受付ゼロ、quarantine/retry/復元、backup integrity。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## R21 の移行フェンス撤去

旧 Shell の手動受付を停止し、移行済み・旧実行中・再開対象の ID を照合してから、新基盤が単独で受付を所有することを試験する。成立後に `MigratedAgentIds`、`DelegationConfiguration` の所有権永続化、`DelegationAdministration` と `SubAgentCommand` の新旧ルーティング、および `.local-owners` と `.local-owners.lock` を撤去対象にする。実運用ファイルの処分は独立の承認ゲートで扱い、deny overlay や Run・Checkpoint・承認・予算・安全記録へ適用しない。
