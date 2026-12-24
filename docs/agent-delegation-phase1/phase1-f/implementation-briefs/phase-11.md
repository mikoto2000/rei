# Phase 11 実装依頼書 — リリース判定と運用引継ぎ

[Phase 10 最終評価](../../implementation-progress/phase-10-final-assessment.md)と[能力別の検証・停止条件と関連 Issue](../../implementation-progress/phase-10-to-11.md)を引き継ぐ。実 Runtime の本人性・課金、追加開示の配送と効果別終端、再接続・回収、OS 強制隔離、媒体復元、混在負荷・長期保存を配備ごとに判定する。Native 実体の適合と JVM 限定提供の選択も記録する。未確認の経路を閉じた状態での判定を許容する。

[Phase 9 の引き継ぎ](../../implementation-progress/phase-09-to-10.md)と[配備上の残件](../../implementation-progress/phase-09-final-issues.md)を優先する。旧経路の製品上の撤去と実際の設置の切替を分ける。旧受付の再開は切り戻し手段から除外し、最新の消費、停止、独立証跡と元 owner の照合を維持する。実データ初期化と保全媒体の処分には個別承認を要する。

れいのエージェント委譲基盤で、Phase 11 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | M |
| 着手前提 | P8〜P10 の採用範囲、P9 の owner 証跡 |
| 目的・利用者に届く成果 | 利用可能 Profile と未対応 capability、状態と停止・照会を確認できる |
| 対象 | gate evidence、CI、運用 runbook、限定 release/canary とレビュー |
| 対象外 | 新 Runtime、追加機能、未承認 live/データ処分 |
| 既存再利用・変更対象 | 既存 integration/quality/terminal、U0〜U4 evidence、P4 管理診断 |
| 新規実装と変更手順 | 事故時 stop/reconcile、急な reload、切戻し、allowlist、保留一覧を演習 |
| 中断条件 | 未解決の外部送信副作用、owner drift、必要な必須 gate が赤 |
| 切り戻し | release flag を閉じ、起動済み owner を drain。optional capability を無効 |
| 残留依存とリスク | Copilot は承認済み capability のみ。運用が照合 ID を引き継ぐ |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [acceptance-and-review.md](../acceptance-and-review.md) · [test-strategy.md](../test-strategy.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

必須 gate の回帰と実効 owner の不明を有効化で覆い隠さない。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。全 mandatory/characterization 緑、CI ネットワーク 0、主要権限と budget 再試験。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

[リリース判定項目：Native 対応の採否、JVM 限定配布と通常機能の回帰](../../implementation-progress/review-r41-r45.md#r44)。
