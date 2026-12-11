# Phase 6 実装依頼書 — Codex App Server

れいのエージェント委譲基盤で、Phase 6 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | M |
| 着手前提 | P5 と実装対象 version・handshake 確認 |
| 目的・利用者に届く成果 | App Server の限定 Snapshot を選び、thread/turn と結果・停止を追跡できる |
| 対象 | App adapter、protocol capability、通知順序、停止と read-only reconcile |
| 対象外 | full filesystem、任意 home/CLI、billing の暗黙決定 |
| 既存再利用・変更対象 | PlanAppServerClient、CodexAppServerRoutingTest、P5 claim/gate |
| 新規実装と変更手順 | RPC 相関 ID、owner、cursor、切断後の能力検査、tool-free から段階有効化 |
| 中断条件 | thread/turn owner 不明、権限/予算を確認できない |
| 切り戻し | 新 App routing を閉じ、既知 ID を既存 owner で収束 |
| 残留依存とリスク | protocol version と catalog は利用権の代用にできない |

## 実装結果と運用条件

Windows 0.162.1 の実プロセスでメタデータと隔離を確認し、固定 Snapshot の手動実行を専用 Backend に接続した。限定 Tool は設定検証と実行時の双方で拒否する。ephemeral thread の所有権を再起動後に再確認できないため、照合はホスト台帳の記録を使う。承認、共有予算、claim と採否は Plan HTTP と同じ実装を使う。旧経路からの移行は R33、複数 Grant は R34 の計画を維持する。

[設定・実行・停止](../../implementation-progress/phase-06.md) · [R35 と後続への引き継ぎ](../../implementation-progress/phase-06-backend-sharing.md) · [品質基準](../../implementation-progress/phase-06-quality-baseline.md) · [検証結果](../../implementation-progress/phase-06-verification.md)

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [component-and-backend-migration.md](../component-and-backend-migration.md) · [backend-contract-tests.md](../backend-contract-tests.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

同一 thread/turn を別 principal で参照せず、停止証拠がない場合は未知を維持する。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。handshake mismatch、duplicate/out-of-order、timeout、restart、cancel、旧 Plan の非回帰。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## 実環境への切替

既定無効の経路を有効化する前に、OS ごとの配布物と起動時の同一性、更新時の再検証を実証する。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r40)。
