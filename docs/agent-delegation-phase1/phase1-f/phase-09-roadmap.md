# Phase 9 の実装順と Release 判定

## 9-A〜E の開発完了条件

[#757](https://github.com/mikoto2000/rei/pull/757) で旧受付の撤去と限定した切替機構を統合した。[最終評価](../implementation-progress/phase-09-final-assessment.md)と[要求ごとの証拠](../implementation-progress/phase-09-evidence.md)に対する独立 GO、評価成果の通常統合、統合後 CI とツリー一致をもって開発完了とする。実設置への適用・データ処分はこの判定の対象外。[10-D 以降の開始条件](../implementation-progress/phase-09-to-10.md)に引き継ぐ。

## Phase 9 改訂　案C''（優先）

単独利用で旧案件の継続を求めないため、段階移行・完全互換を終了。9-A・B 正式完了を維持。9-C で停止・初期化・一括切替、9-D で残存のみ照合、9-E で旧専用受付と依存を撤去する。三工程を同一版で検証する。以下の旧判定と要件は変更履歴として残す。旧 HOLD を遡及変更しない。
[新旧要求対応と提供範囲](../implementation-progress/phase-09-direct-cutover.md)・[設計](../implementation-progress/phase-09-direct-design.md)・[完了条件](../implementation-progress/phase-09-direct-acceptance.md) を参照。

9-C〜E の[製品変更・受入試験と独立レビュー](../implementation-progress/phase-09-direct-verification.md)を記録した。実配備と実データの初期化は別途判断する。[事前診断・切替・障害時の手順](../implementation-progress/phase-09-direct-operations.md)に従う。

## 改訂前の工程と判定（経緯参照用）

[9-B の独立レビュー R118〜R122](../implementation-progress/review-r118-r122.md)と[資材・再検証記録](../implementation-progress/review-r118-r122-verification.md)を参照。別配置の所有権、実環境への移行、旧受付の撤去は保留。

[上位依頼書](implementation-briefs/phase-09.md)と[運用上の条件](workflow-and-rollout.md)を全工程に適用する。R111 は作業を五つに分けた。9-A は[隔離コピーの診断と比較](../implementation-progress/phase-09-a-inventory.md)を実装。[検証と独立判定](../implementation-progress/phase-09-a-verification.md)を参照。9-B の[合成環境の復元演習](../implementation-progress/phase-09-b.md)と[検証範囲](../implementation-progress/phase-09-b-verification.md)を記録。9-C〜E は未着手。[Phase 8 の限定合格範囲](../../agent-delegation-phase8/phase-08-final-assessment.md)ごとに比較し、証明と承認の揃った対象だけを次へ進める。上位依頼の同等性と復元実証は切替の前提。9-A と B でその根拠を作る。

9-A の [R113〜R117](../implementation-progress/review-r113-r117.md) で会計・未受領の判定を更新。隔離演習候補と移行許可を分ける。9-B 開始前に独立再レビュー・main 統合・統合後 CI の結果を確認する。

## 工程と受け渡し

| 正式依頼 | 着手に必要な入力 | 受け渡す成果 |
|---|---|---|
| [9-A 棚卸し](implementation-briefs/phase-09-a.md) | Phase 8 限定完了、対象・読取権限の確定 | 入口別の所有表・機能差・保留理由 |
| [9-B 復元演習](implementation-briefs/phase-09-b.md) | A の独立 GO・main 統合、承認済みの対応表と[旧世代の隔離再現](../implementation-progress/phase-09-a-scenarios.md) | 世代別バックアップ、復元・切り戻しの実測、解消手順 |
| [9-C 切替機構](implementation-briefs/phase-09-c.md) | 対象の同等性、B の復元証明、旧 writer 排除 | 限定切替試験と二重受付ゼロの証拠 |
| [9-D 統合と撤去判定](implementation-briefs/phase-09-d.md) | C の証拠、対象の残件一覧 | 所有者別の drain 結果、入口別の可否と復帰点 |
| [9-E 処分準備](implementation-briefs/phase-09-e.md) | D の判定、保持義務と所有境界 | 読取専用の候補差分、復元証明、個別決裁案 |

## Release 判定

[利用者の方針 U1=B・U2=B・U3=B・U4=C](../confirmed-decisions.md)は全期間不変。下表の U は配備の段階で、工程の完了によって自動昇格しない。GO は準備に進める範囲を示し、9-A での確認は合成データと隔離環境に限定する。

| Release | 現在 | 移行に必要な証拠と決裁 | 停止・復帰 |
|---|---|---|---|
| U0 棚卸し | GO | 対象・権限・復元対象を確定。元 owner のまま採取 | 変更せず終了 |
| U1 読み取り専用比較 | GO | U0 記録と隔離再現を確認。副作用・外部照会ゼロで差を列挙 | 比較を止める |
| U2 選択切替 | HOLD | 対象の契約差・所有不明ゼロ、A〜C の証明、運用者による対象と期間の承認 | 新規を閉じ、確定済み owner を保ち未受付分だけ復帰 |
| U3 入口統合 | HOLD | U2 実績、D の旧新規停止・残件照合、R21 と R62、経路別の統合承認 | 新規のみ復帰。旧照会は維持 |
| U4 処分 | HOLD・別承認 | U3 受け入れ、E の dry-run、保存条件充足、復元実証と対象ごとの別権限での承認 | 不一致で中断。復元計画を事前確認し、不可逆性を明示 |

承認版、対象、配備、原資、復元点のいずれかが変化すれば再判定。移行、旧受付停止、旧実装・フェンス撤去、データ処分を別々に記録する。UNKNOWN・未確認曝露・独立証跡を失う巻き戻しは禁止。旧 ID を新 owner に転送せず、新 ID を旧実行しない。保留対象の同一原資・共通 writer への波及も判定する。

## 共通の進め方

各依頼の開始時に fetch、前段の承認 SHA と最新 main の比較、専用 Worktree の作成、影響調査を行う。既存の受付、所有権、予算・停止、台帳、移行 coordinator を再利用し、現行特性化、失敗例、最小変更、再検証の順で進める。テスト、品質ゲート、差分、照合値、操作者向け手順、残件と独立レビューを対象版ごとに提出する。未解決のものは保全し、次の実装依頼を自動開始しない。

8-D の制御 RPC、8-E の手動固定資料、8-F の合成 repository は代替証明にならない。10-D の限定 Tool、10-E の Session 継続・復旧・自動委譲、10-F の隔離実装は個別実証後に比較表を更新する。11 の配布・Native・実環境・旧 writer 排除の最終実証を先取りしない。実配備は NOT READY、旧機能同等性は PARTIAL、旧経路撤去は HOLD。
