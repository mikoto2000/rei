# Phase 10 実装依頼書 — Copilot の段階統合

[横断設計](../../implementation-progress/phase-10-def-design.md)と[10-A〜F の評価](../../implementation-progress/phase-10-final-assessment.md)を参照。D は一件の追加承認、E は同一起動中の明示継続と管理親、F は合成環境の実装提案まで。未証明の実機能力を有効化する場合は[配備条件](../../implementation-progress/phase-10-to-11.md)を別途確認する。

## Phase 9 統合後の前提

[10-D 開始条件と D〜F の分担](../../implementation-progress/phase-09-to-10.md)を適用する。D の着手判断は合成・隔離環境に限定し、能力の実運用は個別審査とする。旧 Session や旧権限の移管は行わない。未切替と Local 限定を守り、新規発行を共通基盤に限定する。停止時は当該能力を閉じる。

10-D は [R97 の引き継ぎ](../../../agent-delegation-phase8/implementation-progress/review-r93-r97.md#r97) に従う。対象 SDK 固有の配送寿命、追加発行数、効果終端、停止を再実証し、App Server の制御試験を根拠に能力を公開しない。

[8-D の共通契約と固有条件](../../../agent-delegation-phase8/implementation-progress/phase-08-d.md#後続への引き継ぎ) を参照。10-D では応答先の寿命・効果終端を SDK 固有に検証する。

れいのエージェント委譲基盤で、Phase 10 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P4、P5、公式 SDK と環境、採用 version の証跡 |
| 目的・利用者に届く成果 | 管理診断から検証済み範囲の限定実行へ段階移行できる |
| 対象 | A〜F、discovery、auth/billing、SDK session/cancel/resume、common gates、opt-in smoke |
| 対象外 | 既定有効化、実課金 self-approval、unknown の自動再送 |
| 既存再利用・変更対象 | P4 管理、P5 予算/請求境界、既存 Copilot SDK 調査 |
| 新規実装と変更手順 | A→F を capability ごとに判定し disabled と discovery-only を保つ |
| 中断条件 | version、課金経路、権限、phase C/D の証跡が不足 |
| 切り戻し | Copilot flag を閉じる。既存 provider の選択は維持 |
| 残留依存とリスク | live 証拠が足りない capability は持ち越す |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [live-and-copilot.md](../live-and-copilot.md) · [backend-contract-tests.md](../backend-contract-tests.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

未検証の認証・課金・Tool 権限で推論を起動しない。採用以外の経路を維持する。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。locked SDK fixture、offline、unverified denial、isolation/permission、結果、cancel。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## 10-C と 10-D の Tool 境界

10-C は Tool-free の固定 Snapshot で実装できる。10-D は Phase 8 との実施順にかかわらず共通契約の成立と SDK 固有の制御能力を有効化前に確認する。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r37)。

## 次の Backend での共通化

10-C が先なら SDK 通知、外部参照、終了と採否を既存 SSE・RPC と比較し、具体的な利用箇所に基づく共通化レビューを担当する。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r38)。

## SDK と外部プロセスの対応

10-A で SDK と Runtime の配布・更新単位、10-B で登録との対応、10-C で承認した計画と実際の起動を検証する。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r40)。

## A〜C の実装記録

公式 Java SDK 2.0.12 と Runtime 1.0.125 の組み合わせを固定した。A〜C の設定、実装した能力、各環境の有効化条件、D〜F への引き継ぎは実装記録を参照する。 [10-A](../../implementation-progress/phase-10-a-sdk-and-runtime.md) · [10-B](../../implementation-progress/phase-10-b-administration.md) · [10-C](../../implementation-progress/phase-10-c-fixed-snapshot.md) · [R38 の結果](../../implementation-progress/phase-10-backend-sharing.md) · [品質検証](../../implementation-progress/phase-10-a-c-verification.md)

[10-E の再認証・所有権・重複排除と Runtime 回収の前提](../../implementation-progress/review-r41-r45.md#後続の担当)。
