# Phase 7 実装依頼書 — Codex CLI と Claude Code

れいのエージェント委譲基盤で、Phase 7 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P4、P5、各 executable/auth/version inventory |
| 目的・利用者に届く成果 | 個別の CLI Profile で、実装・レビュー経路の選択に必要な能力を確認できる |
| 対象 | 2 adapter、process cleanup、隔離 cwd/home、auth alias、限定 review |
| 対象外 | 一般 Shell、非隔離の編集、未審査の merge、CLI 一括切替 |
| 既存再利用・変更対象 | CodexExternalAgentExecutor、ClaudeCodeReviews、existing implementation adapters |
| 新規実装と変更手順 | Codex と Claude を別コミット。executable と process boundary を固定し、Claude の session owner を保存 |
| 中断条件 | 実行体 drift、分離不足、子プロセスの停止を証明できない |
| 切り戻し | 種別単位で閉じる。未確定 process/session は照合待ち |
| 残留依存とリスク | Windows と他 OS の process 管理の差、catalog unsupported |

## 7-A と 7-B の進捗

7-A は Codex CLI の手動固定資料レビューを製品経路に接続した。実環境は配備別の立証待ち。7-B は Claude Code の専有プロセスと Session owner を接続した。手動の固定資料レビュー、認証・原資、終端・使用量の保証範囲を記録した。 [7-B の実装](../../implementation-progress/phase-07-b-claude-code.md)・[6 Backend の比較](../../implementation-progress/phase-07-b-backend-sharing.md)・[7-B の検証](../../implementation-progress/phase-07-b-verification.md)。 [7-A の設定と運用](../../implementation-progress/phase-07-a-codex-cli.md)・[共通処理と引き継ぎ](../../implementation-progress/phase-07-a-backend-sharing.md)・[検証](../../implementation-progress/phase-07-a-verification.md)

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [component-and-backend-migration.md](../component-and-backend-migration.md) · [backend-contract-tests.md](../backend-contract-tests.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

登録済みの実行体・隔離環境だけを使用し、子プロセスを管理外で継続させない。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。fixture process、exit reason、stream 制限、descendant kill、owner mismatch、承認取り消し。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## CLI の Tool 制御境界

Codex CLI と Claude Code について、直接アクセス、固有 Tool、ホスト Tool、Rei 内検証を個別に確認する。固定 Snapshot の Tool-free 経路を先行できる。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r37)。

## 次の Backend での共通化

CLI の終了、停止確認、部分出力、使用量を既存の SSE・RPC の意味に照合する。Phase 7 が先なら共通化レビューを担当する。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r38)。

## CLI の配布物

Codex CLI と Claude Code ごとに、管理された実行体・依存物と実際のインストール領域を特定する。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r40)。

[各 CLI の停止・回収、後着観測、口座単位の曝露、R35/R38 の検証事項](../../implementation-progress/review-r41-r45.md#後続の担当)。

## 7-B の作業順序

1. 旧 Claude Code の実行入口、認証、停止、結果保存を特性化する。
2. 採用 CLI の Session owner、イベント、出力・使用量、モデル・retry、Tool、プロセス回収と実効隔離を調べる。
3. 管理・固定 Snapshot・人間承認・予算・claim から保護保存、採否、照合まで製品経路を通す。
4. Codex CLI と同じ責務を持つ実際の呼出箇所を特定する。
5. stdin の失効、出力 drain、終了・回収等を障害試験で比較し、意味が一致する部分だけを抽出する。
6. 新旧 Codex CLI と Claude Code の製品経路を両 OS で回帰検証する。

判断対象は [R50 の引き継ぎ表](../../implementation-progress/review-r46-r50.md#r50) に記載した。

Phase 7 の提出範囲は両 CLI の手動・承認付き固定資料レビュー。実環境の有効化は配備ごとに判定する。[全6経路の能力比較](../../implementation-progress/phase-07-b-backend-sharing.md#phase-7-完了時の能力一覧)・[レビュー対応と最終検証](../../implementation-progress/review-r51-r55-verification.md)
