# Phase 9 実装依頼書 — 新規受付切替と旧データ保全

れいのエージェント委譲基盤で、Phase 9 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P8 と路線別同等性、復元 rehearsal |
| 目的・利用者に届く成果 | 対応する既存領域・旧経路利用済み口座をデータを保って移行し、単一の新規入口で既存 ID を照会し、処分対象を dry-run できる |
| 対象 | U0〜U3 owner cutover、read-only legacy、U4 dry-run/保全・別承認 |
| 対象外 | dirty worktree、Git ref、資格情報、共用 table のデータ削除 |
| 既存再利用・変更対象 | 既存 repositories、StorageMigrationCoordinator、Worktree とバックアップ契約 |
| 新規実装と変更手順 | 各入口を切替、出入りの ledger を比較、drain と retention、対象ごと復元 rehearsal |
| 中断条件 | 未解決 attempt・in-flight owner・hold の保全、Strict 上限、所有権を証明できない対象は保留。バックアップ復元未実証の対象は処分を保留 |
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

## R33 の移行完了条件

[既存環境の移行手順・保全対象](../../implementation-progress/review-r33-r36.md#r33-既存環境の移行) を実装する。着手時に旧 worker と提供元の停止・照会能力を確認し、対応条件を明示する。以下を満たした証跡を提出する。

- スキーマ 31 前から利用する領域と旧発行経路が使用済みの口座を含む fixture で、通常チャット・Checkpoint・所有権・承認・予算・未マージ成果物を保持して、新経路から新規要求を受け付けられる。新規環境だけでの成功では完了にしない。
- 旧受付停止、照合と不明分の保全、発行所有権と独立証跡の移行、有効化、復旧・切り戻し、撤去を個別に実行・検証する。新旧 worker が競合しても同一操作を二重発行せず、承認・共有予算を二重利用しない。SQLite 復元でも発行権を巻き戻さない。
- 移行可能な対象と保留対象を識別できる。後者では発行を閉じ、理由・残る曝露・照合の再開条件を表示する。結果不明・使用量不明・停止未確認と関連する証跡を再起動後も追跡できる。
- 安全に切り戻せる条件と拒否する条件、旧経路を撤去できる条件を運用手順と試験で示す。実データの破棄には U4 の独立承認ゲートを適用する。[移行試験](../test-strategy.md#r33-既存環境からの移行試験)

旧 Claude の受付を停止する前に、購読の同等性、Session・履歴、認証・課金変更の明示同意を検証する。スコープ分割時には帰属未確定分と独立 witness を保全し、復元後も二重発行を拒否する。[R54・R55 の移行条件](../../implementation-progress/review-r51-r55.md)
