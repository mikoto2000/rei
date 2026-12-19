# エージェント委譲基盤　Phase 8 設計・実装・最終判定

現在の提供範囲と完了条件は[最終総括](phase-08-final-assessment.md)、実装・試験は[要求別の証拠](phase-08-evidence.md)を正本とする。後続は[Phase 9 の段階ゲート](../agent-delegation-phase1/phase1-f/phase-09-roadmap.md)に従う。以下の個別経緯と設計時の予定は当時の記録。

8-D は [R93〜R97 の限定範囲](implementation-progress/review-r93-r97.md) と [検証記録](implementation-progress/review-r93-r97-verification.md) を参照。実 Runtime の追加開示は無効。

8-B の現行契約は [R68〜R72](implementation-progress/review-r68-r72.md) と[検証・自己レビュー](implementation-progress/review-r68-r72-verification.md)を参照。[PR #697](https://github.com/mikoto2000/rei/pull/697) で main に統合。

8-C1 の [Goal 起票と利用手順](implementation-progress/phase-08-c1.md)・[検証と自己レビュー](implementation-progress/phase-08-c1-verification.md) は初回提出の記録。[R73〜R77 対応](implementation-progress/review-r73-r77.md)と[再検証](implementation-progress/review-r73-r77-verification.md)を含め [PR #698](https://github.com/mikoto2000/rei/pull/698) で統合した。

8-C2 の [単独 DAG](implementation-progress/phase-08-c2.md)・[統合と検証](implementation-progress/phase-08-c2-verification.md) に続く[独立レビュー対応 R78〜R82](implementation-progress/review-r78-r82.md)と[再検証](implementation-progress/review-r78-r82-verification.md)を参照。Goal 配下の並列実行は選択していない。実環境は NOT READY。8-C2 と R78〜R82 は [PR #700](https://github.com/mikoto2000/rei/pull/700) で統合済み。

8-C3 は [予定発火と再配送](implementation-progress/phase-08-c3.md)・[検証](implementation-progress/phase-08-c3-verification.md)の限定経路を実装。[R83〜R87 の運用条件と引き継ぎ](implementation-progress/review-r83-r87.md)・[再検証](implementation-progress/review-r83-r87-verification.md)を参照。実環境は NOT READY。8-C4 は [固定 Dot Job](implementation-progress/phase-08-c4.md) と [検証](implementation-progress/phase-08-c4-verification.md) を参照。[R88〜R92 と四 Caller](implementation-progress/review-r88-r92.md)・[最終検証](implementation-progress/review-r88-r92-verification.md) の限定範囲に限り、独立レビュー GO、main 統合、統合後 CI 成功をもって 8-C4 と 8-C を正式完了とする。[PR #705](https://github.com/mikoto2000/rei/pull/705) で統合した。8-D は [限定開示](implementation-progress/phase-08-d.md) と [検証](implementation-progress/phase-08-d-verification.md) を参照。制御 RPC に限定し、実機契約は PARTIAL、実環境は NOT READY。8-E は[固定資料レビュー](implementation-progress/phase-08-e.md)と[検証記録](implementation-progress/phase-08-e-verification.md)に [R98〜R102](implementation-progress/review-r98-r102.md) と[再検証](implementation-progress/review-r98-r102-verification.md)を加え、独立 GO、main 統合、統合後 CI 成功で手動固定経路を正式完了とする。[PR #710](https://github.com/mikoto2000/rei/pull/710) の統合と CI 成功を確認した。8-F は[合成 repo での限定実装](implementation-progress/phase-08-f.md)と[検証記録](implementation-progress/phase-08-f-verification.md)を参照。[R103〜R107](implementation-progress/review-r103-r107.md) を含め [PR #714](https://github.com/mikoto2000/rei/pull/714) で統合した。8-D 全体は PARTIAL、実配備は NOT READY、旧経路の撤去は HOLD。

8-A の独立レビュー対応は [R63〜R67](implementation-progress/review-r63-r67.md) と[今回の検証](implementation-progress/review-r63-r67-verification.md)を参照。後続の接続条件の正本は[親 Host 契約](parent-host-contract.md)。通常配布では未選択、実環境は NOT READY。

[PR #695](https://github.com/mikoto2000/rei/pull/695) で 8-0 を統合。[PR #696](https://github.com/mikoto2000/rei/pull/696) で 8-A・R63〜R67 を統合。8-B の[複数 Grant](implementation-progress/phase-08-b.md) と各段階の結果は[実装進捗](implementation-progress/README.md)を参照。

**以下は 8-0 設計レビュー提出時の記録。** [PR #691](https://github.com/mikoto2000/rei/pull/691) に統合された六つの Backend を、既存の親 Run・業務から安全に使うための案。実装を調査した main は `13d55ff9f1a0aa7d2c8407cbe17c10f186f8b542`。この文書群の追加クラス、テーブル、操作は提案であり、権限の付与や有効化を行わない。

## まず確認すること

1. [現行調査と根拠](current-implementation-inventory.md)で、親 Plan HTTP、Goal 予約、三つの DB、旧実装の commit 時点を確認する。
2. [上位実行と Activation](upper-execution-and-activation.md)で、元の発火・個別の受付・試行・外部発行を分ける。親が消えても証拠と責任を残す。
3. [R34 七判断](standing-grant-design-r34.md)では個別の許可を分離し、原資の消費と未確定曝露は全利用者に共通の上限で検査する。[R37 四つの認可](host-tool-and-disclosure-design-r37.md)では資料取得が成功した後も、開示と追加推論を止められるようにする。
4. [実装順と合格条件](implementation-roadmap.md)、[確定判断 P8-U1=C](confirmed-decisions.md)、[レビュー対応と設計の正本](review-r56-r62.md)、[今回の検証・自己レビュー](review-r56-r62-verification.md)を確認する。当時の実装順であった 8-B と 8-C1 はともに統合済み。

独立レビュー対象は `b96b07d76ae71d268cc5c2b304ff3943d31cbe27`。当時の[選択肢](user-decision-points.md)と[初回の自己レビュー](design-review.md)は履歴として参照する。

## 詳細設計と依頼書

| 単位 | 主題 | 個別の実装依頼書 |
|---|---|---|
| A | 親の Run と安定した receipt | [親の委譲](implementation-briefs/phase-08-a.md) |
| B | 口座を共有する複数の許可 | [Grant](implementation-briefs/phase-08-b.md) |
| C | [上位四経路](goal-dag-scheduler-dot-integration.md) | [Goal](implementation-briefs/phase-08-c1.md)・[DAG](implementation-briefs/phase-08-c2.md)・[Scheduler](implementation-briefs/phase-08-c3.md)・[Dot](implementation-briefs/phase-08-c4.md) |
| D | 限定ホスト Tool と追加開示 | [Tool](implementation-briefs/phase-08-d.md) |
| E | [レビューの履歴・採否と同等性](review-workflow-design.md) | [レビュー](implementation-briefs/phase-08-e.md) |
| F | [隔離実装・独立評価・Git](isolated-implementation-workflow-design.md) | [隔離実装](implementation-briefs/phase-08-f.md) |

共通の正本は [DB と復旧](persistence-and-recovery.md)、[六 Backend の能力比較](backend-capability-matrix.md)、[CLI と Tool](cli-and-tool-contract.md)、[受け入れ試験](test-strategy.md)、[Phase 9・10・11 との境界](phase-boundaries.md)。個別の依頼書からも参照できる。

[Phase 1 の確定方針](../agent-delegation-phase1/confirmed-decisions.md)と[全体要求](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-08.md)を維持する。設計承認、各単位の着手指示、製品経路の合格、実環境の有効化、旧経路の切替はそれぞれ独立した判断とする。

## 8-F 独立レビューの反映

8-F の [R103〜R107 の操作と制限](implementation-progress/review-r103-r107.md) と [再検証](implementation-progress/review-r103-r107-verification.md) を参照。別の合成 repository で明示的に改版する。実配備は NOT READY、旧経路の撤去は HOLD。
