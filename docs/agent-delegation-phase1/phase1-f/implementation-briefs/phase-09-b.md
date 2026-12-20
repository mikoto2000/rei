# Phase 9-B 正式実装依頼書　移行・復元リハーサル

[9-B の独立レビュー R118〜R122](../../implementation-progress/review-r118-r122.md)と[資材・再検証記録](../../implementation-progress/review-r118-r122-verification.md)を参照。別配置の所有権、実環境への移行、旧受付の撤去は保留。

[Phase 9 上位依頼書](phase-09.md)と[共通手順・段階ゲート](../phase-09-roadmap.md)を全て適用する。分割時の要件を以下に保持する。実施内容は[復元点の設計](../../implementation-progress/phase-09-b.md)と[検証記録](../../implementation-progress/phase-09-b-verification.md)を参照。

## 着手条件

9-A の世代別一覧を承認し、旧環境を隔離 Fixture で再現できること。原本に書かない。

[R113〜R117](../../implementation-progress/review-r113-r117.md) の独立 GO・main 統合・統合後 CI 成功と、対象・権限の確定が必要。三軸のうち CANDIDATE は限定した内容の比較だけを許す。18シナリオで未報告・帰属不足・旧形式の Local と独立記録、未受領・未統合、発行履歴の片側欠損を照合する。

## 作業範囲

- schema 31 より前から使用された領域、旧経路利用済み口座、旧 witness、schema 37 の LEGACY_UNRESOLVED、現行世代を含める。旧 Host・全 writer・保持済み接続を止めて排他を証明し、各 DB、独立領域、保護成果、Git 所有記録を同じ復元点で退避する。
- StorageMigrationCoordinator と元 owner の履歴を照合する。R70 に従い旧 lineage、失効・消費、使用量不明、UNKNOWN、曝露を保全する。既存証拠の管理者照合と将来分の人間の許可を分離し、原資不明の全 Plan 保留を自動解除しない。
- 各確定境界で中断し、片側復元・旧版再接続・独立媒体欠損・二重受付を試す。切り戻しは整合する複製に限る。

## 受け入れ試験と提出物

移行前後と復元後の ID、承認・停止版、消費、未確定操作、保護応答、業務成果、独立証跡、元 owner を件数と内容で突合する。再配送で追加発行ゼロ、旧 writer の拒否と保留診断を実証し、復元時間、対象版、復旧限界を C に渡す。

## 停止と切り戻し

不一致・保全漏れ・旧接続残存なら発行を閉じて隔離コピーを保存する。推測による証跡補完、配備の切替、現用媒体の巻き戻しは禁止。
