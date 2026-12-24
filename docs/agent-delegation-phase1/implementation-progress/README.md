# Phase 2〜4 実装記録

[Phase 10 最終評価](phase-10-final-assessment.md) · [横断設計](phase-10-def-design.md) · [固定資料の追加開示](phase-10-d.md) · [Session 継続と管理親](phase-10-e.md) · [隔離実装](phase-10-f.md)

[要求と証拠](phase-10-evidence.md) · [全体検証](phase-10-final-verification.md) · [独立レビュー](phase-10-final-review.md) · [Git 一覧](phase-10-changes.md) · [Phase 11 と残課題](phase-10-to-11.md)

[Phase 9 最終評価](phase-09-final-assessment.md) · [要求と証拠](phase-09-evidence.md) · [統合と検証](phase-09-final-verification.md) · [独立レビュー](phase-09-final-review.md) · [課題別の判断](phase-09-final-issues.md) · [10-D 以降への引き継ぎ](phase-09-to-10.md)

Phase 10 の限定開発範囲は 2026-12-24 の [#761](https://github.com/mikoto2000/rei/pull/761) の main 統合（`d7157ae1be8055db3fa6b36be171927a70c98dfa`）とマージ後 CI で正式完了した。実環境は NOT READY のまま。

## Phase 9 改訂　案C''（優先）

[切替の診断・初期化・復旧と提供終了](phase-09-direct-operations.md)・[実装と検証結果](phase-09-direct-verification.md)

単独利用で旧案件の継続を求めないため、段階移行・完全互換を終了。9-A・B 正式完了を維持。9-C で停止・初期化・一括切替、9-D で残存のみ照合、9-E で旧専用受付と依存を撤去する。三工程を同一版で検証する。以下の旧判定と要件は変更履歴として残す。旧 HOLD を遡及変更しない。
[新旧要求対応と提供範囲](../implementation-progress/phase-09-direct-cutover.md)・[設計](../implementation-progress/phase-09-direct-design.md)・[完了条件](../implementation-progress/phase-09-direct-acceptance.md) を参照。

| 工程 | 記録 |
| --- | --- |
| 設計準備 | [PR #686 と resume](resume-delta.md) · [R16〜R18](review-r16-r18.md) |
| Phase 2 | [現行契約と保存境界](phase-02.md) |
| Phase 3 | [Local の縦方向実装](phase-03.md) |
| Phase 4 | [v1 設定・管理・CLI と検証](phase-04.md) |
| 全体 | [統合検証と品質](verification.md) |
| 利用者向け | [Local SubAgent の操作](../../local-delegation.md) · [同梱 Role の設定例](../../../config/delegation/local-review.yaml) |

[レビュー R19〜R24](review-r19-r24.md)

## Phase 5 の現行差分

[Phase 5 の main 統合記録](phase-05-delta.md) と [外部実行の実装記録](phase-05.md) を参照。

[Phase 5 の継続実装、再検証、製品有効化に残る条件](phase-05-continuation.md)。

[Phase 5 の製品接続・検証結果](phase-05-product.md) · [独立レビュー R33〜R36](review-r33-r36.md)。R33 は Phase 9 の既存環境移行、R34 は Phase 8 の恒常許可設計レビューで扱う。R35・R36 は後続への引き継ぎ。

## Phase 6

固定 Snapshot の [実装](phase-06.md) と [当初の検証](phase-06-verification.md) に続く独立レビューを記録した。 [判断と検証条件](review-r37-r40.md#r37)。

## Phase 7-A

Codex CLI の手動固定資料レビューを追加した。 [製品経路と運用](phase-07-a-codex-cli.md)・[4 Backend の比較と 7-B への引き継ぎ](phase-07-a-backend-sharing.md)・[検証と判定](phase-07-a-verification.md)

7-A レビュー後の stdin と停止・照合の契約、および実環境の未確認事項は [R46〜R50](review-r46-r50.md) を参照。 [今回の検証と個別判定](review-r46-r50-verification.md)

## Phase 10-A〜C

Windows x64 の公式 Runtime 起動と、公式 Java SDK を通す固定 Snapshot 委譲を実装した。運用例と対象別の判定を参照する。 [SDK と Runtime](phase-10-a-sdk-and-runtime.md) · [登録とモデル](phase-10-b-administration.md) · [固定 Snapshot](phase-10-c-fixed-snapshot.md) · [R38](phase-10-backend-sharing.md) · [検証記録](phase-10-a-c-verification.md)

[A〜C 独立レビューの判断と後続工程](review-r41-r45.md)。 [最終検証と個別判定](review-r41-r45-verification.md)。

## Phase 7-B

[Claude Code の製品経路と運用](phase-07-b-claude-code.md)・[R50 の共通化と後続への引き継ぎ](phase-07-b-backend-sharing.md)・[統合・検証・自己レビュー](phase-07-b-verification.md)

[Phase 7 の最終レビュー R51〜R55](review-r51-r55.md)・[回帰と品質ゲート](review-r51-r55-verification.md)

[Phase 8-0 の調査・設計記録](../../agent-delegation-phase8/design-review.md)と[分割計画案](../../agent-delegation-phase8/implementation-roadmap.md)。8-A 以降の実装実績には含めない。

## Phase 8 と Phase 9

[Phase 8 限定範囲の正式完了](../../agent-delegation-phase8/phase-08-final-assessment.md)・[Phase 9 の判定](../phase1-f/phase-09-roadmap.md)

[Phase 9-A 独立指摘 R113〜R117](review-r113-r117.md)・[正式スキーマと統合検証](review-r113-r117-verification.md)

9-A の [診断手順](phase-09-a-inventory.md)・[経路比較](phase-09-a-routes.md)・[保全表](phase-09-a-storage.md)・[9-B 用シナリオ](phase-09-a-scenarios.md)・[検証と独立レビュー](phase-09-a-verification.md)。9-B の[停止した合成環境の移行・復元](phase-09-b.md)・[18シナリオの照合](phase-09-b-scenarios.md)・[検証と独立判定](phase-09-b-verification.md)を参照。9-C〜E は未着手。

[9-B の独立レビュー R118〜R122](review-r118-r122.md)と[資材・再検証記録](review-r118-r122-verification.md)を参照。別配置の所有権、実環境への移行、旧受付の撤去は保留。

[#716 共通基盤の混在負荷・履歴と復元の評価](issue-716-final-assessment.md)・[測定と再現手順](issue-716-verification.md)。9-C の開始は対象ごとに判定する。

[#760 Copilot Session 継続情報の容量上限・期限回収](issue-760-final-assessment.md)・[設計](issue-760-session-retention-design.md)・[性能](issue-760-performance-results.md)・[検証](issue-760-verification.md)。Phase 10 正式完了後の独立した改善として実装し、限定開発範囲を PASS した。

[Phase 9-C 開始再評価](phase-09-c-readiness.md)（2026-12-23、`67724bd66`）は **HOLD**。保存済み一件置換の束縛は隔離比較まで。正規の二 ID と元担当・権限・旧 writer 排除を同じ整合点で結ぶ復元・切り戻し証拠が不足。合成切替の許可表は空。Release U0/U1 のみ GO。

[候補・18シナリオ](phase-09-c-candidates.md) · [性能課題](phase-09-c-performance-impact.md) · [追加立証と限定範囲案](phase-09-c-scope-proposal.md) · [検証と独立レビュー](phase-09-c-readiness-verification.md)

**追補（#755 統合後）** [一件置換提案の再判定](phase-09-c-readiness-reassessment.md)・[実測](phase-09-proposal-scenarios.md)・[検証記録](phase-09-proposal-verification.md)。正規の二 UUID を同時に隔離復元できた。業務条件、旧 writer 排除、復帰先の現権限が揃わず 9-C は HOLD。
