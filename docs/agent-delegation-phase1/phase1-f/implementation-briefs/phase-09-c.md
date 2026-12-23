# Phase 9-C 正式実装依頼書　対象別の切替機構

## 改訂指示　案C''

停止と排他、読取専用診断、明示確認、退避、旧専用行の初期化、新基盤の発行境界を実装する。C01〜15、18 を確認する。
[確定判断と要求の変更](../../implementation-progress/phase-09-direct-cutover.md)、[切替設計](../../implementation-progress/phase-09-direct-design.md)、[受入基準](../../implementation-progress/phase-09-direct-acceptance.md) を正とする。実環境の操作は別承認。

## 以下は変更前の依頼書（経緯参照用）

[9-B の独立レビュー R118〜R122](../../implementation-progress/review-r118-r122.md)と[資材・再検証記録](../../implementation-progress/review-r118-r122-verification.md)を引き継ぐ。最新の停止証明、旧 owner・担当・履歴・独立証跡が欠ける場合は HOLD。隔離照合の成功から受領、再公開、発行や経路切替を許可しない。

[Phase 9 上位依頼書](phase-09.md)と[共通手順・段階ゲート](../phase-09-roadmap.md)を全て適用する。今回の分割時点では未着手。後続の個別依頼で次を実施する。

## 着手条件

A の同等性と B の整合復元・切り戻しを立証した対象だけを合成試験の許可表に載せる。[B からの引き継ぎ](../../implementation-progress/phase-09-b.md#9-c-への引き継ぎ)と[停止条件別の証拠](../../implementation-progress/phase-09-b-scenarios.md)を使用する。未確認の owner・原資、残存 writer、旧受付、復帰先の権限を確認できない対象は除く。実環境の U2 は別承認。

## 作業範囲

- 入口・Runtime・原資単位で新規受付の所有者、切替版と境界を固定する。既存の排他と witness を用い、処理到着時の版を再確認する。共有上限・停止は両経路に適用する。
- 旧 ID は元 owner の許可範囲で照会・停止・再開する。新 ID は新 owner が保持する。再開非対応なら照会と保留に限る。
- 切替直前・途中・直後の並行受付、再配送と失効、片側確定、再起動を注入する。

## 受け入れ試験と提出物

承認・予約・発行・採用が二重にならず、UNKNOWN と曝露を保つこと。新規受付だけを停止・切り戻しできることを元 ID 照会と組み合わせて示す。対象別の U2 審査資料と D 用の残件照会を提出する。

## 停止と切り戻し

owner 不明、版不一致、Strict 上限の不成立時は受付を保留。処理済み ID の移管、暗黙の旧実行、U2 実配備の自動承認は禁止。
