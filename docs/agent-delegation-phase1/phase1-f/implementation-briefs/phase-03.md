# Phase 3 実装依頼書 — Rei Local の縦切り

れいのエージェント委譲基盤で、Phase 3 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P2 の fixture とデータ配置レビュー |
| 目的・利用者に届く成果 | 既存接続と一つの Role を通常入口から選び既存 JSON 結果を受け取る |
| 対象 | 読み取り専用の manual entry、Role/Profile/Policy 解決、Local adapter、結果・Run 投影 |
| 対象外 | 外部呼出し、公開 v1 設定、外部 lifetime budget、既存入口の撤去 |
| 既存再利用・変更対象 | SubAgentRunner、SubAgentToolPolicy、Result validator、既存 Run・親枠 |
| 新規実装と変更手順 | 最小の core 型と Local adapter を追加、旧入口と比較、fault 発生時の terminal result を固定 |
| 中断条件 | Tool 権限差、結果契約差、旧 Run の owner 破壊 |
| 切り戻し | 新入口の設定を閉じ、新旧 ID は元 owner で参照 |
| 残留依存とリスク | 一接続に制限。Role ごとの全操作実行は P4 以降 |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [configuration-migration.md](../configuration-migration.md) · [component-and-backend-migration.md](../component-and-backend-migration.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

現在の Tool/Result/親権限より実効範囲を広げず、外部 Runtime を起動しない。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。3 Role、許可/拒否、cancel、timeout、修復、重複 request の fixture。既存 SubAgentRunnerTest を保持。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。
