# Phase 1-F 実装・移行・テスト計画

**条件付きで実装着手可能。** 設計レビュー後、現行の契約と保存境界を固定する Phase 2 から着手する。最初に Rei Local を Phase 3 で縦に通し、Phase 5 の限定 Plan HTTP で外部送信境界を証明する。

| 文書 | 範囲 |
| --- | --- |
| [Phase 1-E レビュー](../phase1-e/review-r10-r15.md) · [最新差分](../phase1-f-delta-assessment.md) | R10〜R15、調査基準 |
| [ロードマップと各実装依頼書](implementation-roadmap.md) | Phase 2〜11 の依存と段階成果 |
| [保存と復旧](persistence-design.md) | SQLite、トランザクション、再送防止、保全 |
| [設定移行](configuration-migration.md) | 同梱 Role の旧→新、プロファイル、検証 |
| [コンポーネント・Runtime](component-and-backend-migration.md) | 現行資産、能力、入口と所有者 |
| [上位機能](upper-layer-integration.md) · [Workflow と切替](workflow-and-rollout.md) | 隔離実装、レビュー、新旧同時稼働、U4 |
| [テスト戦略](test-strategy.md) · [Backend 契約](backend-contract-tests.md) · [Live と Copilot](live-and-copilot.md) | fixture、競合・障害、個別 opt-in |
| [着手判定と自己レビュー](acceptance-and-review.md) | 判断根拠、未立証ゲート |

この文書群は実装・移行実行・外部 Runtime の利用・実データ削除の計画を定義する。各操作の実行は依頼書と個別承認・検証に従う。

上位機能と業務は [Phase 8 最終総括](../../agent-delegation-phase8/phase-08-final-assessment.md)、[Phase 9 実装順](phase-09-roadmap.md)と [Phase 8 設計索引](../../agent-delegation-phase8/README.md)を参照する。
