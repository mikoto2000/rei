# Phase 9 案C'' の利用者判断と提供範囲

2026-12-24 JST。利用者が指定した一人用の方式を正式採用する。旧サブエージェントを廃止し、旧固有データは初期化を許容し、新規委譲は共通基盤へ一括で切り替える。実データの削除と配備は未承認。今回の対象は合成・隔離環境での製品実装と検証。

[基本・詳細設計](phase-09-direct-design.md) · [受入条件](phase-09-direct-acceptance.md) · [工程](../phase1-f/phase-09-roadmap.md)

## 要求の変更

|従来|新しい判断と理由|保全条件|
|---|---|---|
|R62 全機能の代替・案件別切替|単独利用で旧機能を使う頻度が低く、完全互換・長期並存・段階移行を求めない。今後の依頼は正式な v1 入口に限定|未対応は明示拒否。従来の [HOLD](phase-09-c-readiness-reassessment.md) は当時のまま|
|旧 Run・Session 継続、未完了依頼・未受領レビュー・未統合案の移送|継続と旧形式変換は不要。旧専用の受付・履歴・中間物は破棄可能|所有と参照を確定できる許可表だけ。共有先、実 Git、使用量、停止、既消費、証跡の破棄は不可|
|R21 の併存管理と R33 の旧案件配信|旧入口から復帰させない。履歴は業務継続に使わない|予約済み名、独立 witness、発行所有権、R68〜70、UNKNOWN、承認と共有上限は維持。別名への載せ替えなし|
|D の長期残件運用、E の全互換後の撤去|C と同じ版で D の残存確認と E の製品入口撤去を行う|実配備、初期化承認、保全コピーの廃棄は別判断。障害復旧は最新状態を保つ|

[Phase 8 最終判定](../../agent-delegation-phase8/phase-08-final-assessment.md)、[証拠表](../../agent-delegation-phase8/phase-08-evidence.md)、[R108〜112](../../agent-delegation-phase8/implementation-progress/review-r108-r112.md)、[9-A](phase-09-a-inventory.md)・[9-B](phase-09-b.md) は正式完了の範囲を維持。8-D 全体 PARTIAL、production Host・実 Runtime 追加開示無効、OS 強制隔離・Native 実バイナリ UNVERIFIED、実環境 NOT READY。

## 廃止・提供・依存の境界

分類は [旧経路表](phase-09-a-routes.md) と [保存境界の実測](phase-09-proposal-scenarios.md) を基準に、新版の受付に適用する。[切替と復旧の手順](phase-09-direct-operations.md)を参照。実証範囲は検証記録で確定する。

|入口・要素|分類|実施方針|
|---|---|---|
|通常会話、Provider、モデル選択、Session、/resume、通常の Tool と取消|SUPPORTED|既存 Chat、Run、Project・checkpoint を維持。旧 /agent 指令を一般の推論依頼に変換しない|
|/subagent の v1 設定、診断、Rei Local 手動|SUPPORTED|DelegationAdministration → DelegationService → LocalAgentBackend → 認可済み runPinned。旧定義にフォールバックしない|
|/subagent plan・run --plan|LIMITED|既存5外部 Backend に限定。計画、明示承認、原資・予約、claim、期限、停止・台帳を維持。旧外部の精算を証明できない設置は外部発行 HOLD|
|Goal、DAG、Scheduler、Dot の通常業務、固定レビュー、隔離実装|LIMITED|そのまま維持。8-A〜F の明示した親・管理枠・本人判断の条件を変えない。旧 Tool の動的な代替を追加しない|
|旧 /agent、Web の旧外部操作、外部 Tool、Advisor、旧 Codex・Claude 直結|REMOVED|受付と Spring 配線を撤去。入力に終了理由を返す。通常 Backend や診断の executable 設定、Git の process runner、教材の通常処理は共用なので維持|
|旧 /subagent init と対応する Web・軽量 CLI の新規作成|REMOVED|利用者の追加確認により旧形式の生成のみ終了。既存定義の参照・検査・再読込、v1 config init を保持|
|旧 /subagent run の直接定義、--backend 直送、旧親子・再開・動的並列の発行|REMOVED|旧定義の検査・管理は既存データの安全な照会用のみ。共通 Runner に残る旧実行を製品構成で閉じ、管理経路を維持。旧チェックポイントを再発行しない|
|旧 Session の移送、旧判断での受領・適用・merge、自由な CLI、旧機能の暗黙代替|UNSUPPORTED|通常の編集・Git 機能と切り離す。旧 Proposal は新しい本人受領ではない|
|実 Host Tool、Session 継続、隔離機能拡張、Native リリース|DEFERRED|10-D〜F、11 へ。今回着手しない|

E で廃止するものは旧サービスの製品登録、直結 executor の組立、モデルへの旧操作公開、旧 CLI 送信と Web 転送。旧専用実行クラスは依存が閉じた範囲で試験用へ移す。新しい固定仕様の検証、履歴 repository、権限拒否リスト、旧 writer を使う履歴生成試験は維持する。旧設定による再開スイッチは設けない。旧来の表や保全用の型、他の利用先がある設定キー、通常機能の依存物を一括削除しない。

## 残る条件

[性能評価](issue-716-final-assessment.md)と[課題別の根拠](phase-09-c-performance-impact.md)を再確認した。#706 は追加開示、#728 は資材の継続検証でともに Open。#716 と対応 PR #734 は評価済みだが長期性能の問題が残る。#722 の診断限界、#732 の Goal 停止、#733・735 の計測と本体改善の差、#736 の逐次照合、#737 の退避容量を尊重する。Closed は実配備の証明にならない。今回の小規模オフライン確認を長期負荷・実復旧時間に外挿しない。
