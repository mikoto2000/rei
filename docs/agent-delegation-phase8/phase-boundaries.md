# 範囲と切替判定

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

C1 の [業務再評価と新規発行の境界](implementation-progress/review-r73-r77.md#r74)、[C2 の業務正本と並列契約](implementation-progress/review-r73-r77.md#r77) を適用する。[8-C2 の単独 DAG](implementation-progress/review-r78-r82.md) は統合済み。Goal 配下の並列実行は対象外。

[R68〜R72](implementation-progress/review-r68-r72.md) は 8-B の限定製品経路に適用。業務側の起票は 8-C1 以降、旧配備の保留解消と経路撤去の可否は [Phase 9](implementation-progress/review-r68-r72.md#r70) に残す。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。8-A の対象は制御された二経路。新規 Caller の選択と実環境の有効化は別に審査する。

| 基本設計または現行契約 | Phase 8 の具体化と理由 | 残すゲート |
|---|---|---|
| [上位機能](../agent-delegation-phase1/phase1-f/upper-layer-integration.md) は一括計画。現在は一 Run 一受付の Shell | A で親の元 receipt と子 Run を分け、B の原資制限を独立審査。C は DB・停止単位別に四分割 | 既存 Run、Goal、通常チャットと /resume、旧 checkpoint 読取は維持 |
| R34 の一系統と R43・R55 の暫定拘束 | 管理 Plan HTTP の固定レビューで複数用途を実装。実原資の同一性を証明できない scope は広げない | [Phase 9](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md) の R33 移行、R54 購読同等性、R55 の承認済み分割・統合、実配備前の支払主体 lineage 検証 |
| R37 は暫定 Tool-free | D で要求・実行・開示・追加発行を別々に確認。静的レビュー E は D を待たない | [Phase 10](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-10.md) の D は Copilot 固有 Tool、E は継続・復旧・自動化、F は専用実装能力 |
| [Workflow](../agent-delegation-phase1/phase1-f/workflow-and-rollout.md) は評価・受領・Git を分離。旧実装は先に commit | F の新入口で commit 前に止める。編集はホスト、提案者は read-only。権限拡張を避ける | 旧入口の変更・撤去、既存 receipt の一般移行を行わない |
| 実装と実環境で別判定 | Fixture が通る範囲で進め、証明のない能力は拒否 | [Phase 11](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-11.md) の実配備・配布・運用判断 |

## 受付の共存

明示の新入口か opt-in 対象の新規要求だけを選ぶ。entrypoint、操作、cohort と owner を受付前に固定する。既存 ID・親 Run・承認・旧 Session・Git claim は元の実行者へ。障害・無効化後に別経路へ自動転送しない。同一原資の停止が必要なら全関連入口を閉じる。比較は保存済みデータの読取り限定。切戻しは当該入口の新規受付停止、稼働中の停止・drain、元 owner の照会・照合・保全。別 writer の導入や古い DB への書戻しは不可。

Phase 9 に引き渡すのは、入口別の代替可否、旧新 ID と発行 owner、旧経路使用済み口座、未確定操作と承認、witness、旧 Session 継続・機能差、未マージ成果、切替と戻し方。旧新規受付停止、残件の照合、発行権の移転、旧撤去を段階審査する。R33 の既存環境、特に schema 31 前の領域は承認された移行まで有効化しない。U4 は撤去後の独立した承認。共有・監査・未確定・ユーザー成果は削除対象にしない。

## 実環境を閉じる条件

[Live 条件](../agent-delegation-phase1/phase1-f/live-and-copilot.md)に従い、配布物・launcher・依存物と起動時実体、実主体・資格世代・利用権・モデル・課金経路、同一原資の新旧排他と履歴、OS 隔離、直接アクセスと実効 Tool、固定入力、自動再試行と実発行回数、外部停止・課金停止、後着・重複、異常終了後の子孫回収と所有者確認を配備ごとに立証する。PID やディレクトリ名だけで回収しない。Windows、Linux / WSL2、ARM64、DGX Spark の証拠を相互流用しない。Native 設定の静的検査を実バイナリ検証に代用しない。R44 の JVM 限定判断を保ち、R45 の支援 UX は必須ゲートに追加しない。未立証の配備を開けないまま後続の独立作業は審査できる。

## 切替の判断資料

[R62 の経路比較](isolated-implementation-workflow-design.md#r62-既存契約との比較)に従い、限定実装、実配備、機能同等性、撤去を別々に記録する。8-E / F の合格で切り替えず、[Phase 9 の判定](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md#r62-経路別の切替と撤去判定)へ渡す。R60 の待機は元 channel 内で完結する場合だけ。Copilot 固有のホスト Tool、継続・再接続と隔離実装はそれぞれ 10-D、10-E、10-F に残す。
