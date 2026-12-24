# Phase 2 以降の実装ロードマップ

[Phase 10 の評価](../implementation-progress/phase-10-final-assessment.md)に基づき、10-A〜C の承認を維持する。D、E、F は各限定経路が成立し、各段階全体は PARTIAL。[Phase 11 の前提](../implementation-progress/phase-10-to-11.md)を満たす検証だけが次の対象。実運用は NOT READY。

[Phase 9 の最終評価](../implementation-progress/phase-09-final-assessment.md)と[次の能力の開始条件](../implementation-progress/phase-09-to-10.md)を優先する。旧経路との並存、旧業務の移転や旧版への復帰を後続の要件にしない。旧系列の拘束を維持できない対象は閉じたままとする。

## Phase 9 改訂　案C''（優先）

単独利用で旧案件の継続を求めないため、段階移行・完全互換を終了。9-A・B 正式完了を維持。9-C で停止・初期化・一括切替、9-D で残存のみ照合、9-E で旧専用受付と依存を撤去する。三工程を同一版で検証する。以下の旧判定と要件は変更履歴として残す。旧 HOLD を遡及変更しない。
[新旧要求対応と提供範囲](../implementation-progress/phase-09-direct-cutover.md)・[設計](../implementation-progress/phase-09-direct-design.md)・[完了条件](../implementation-progress/phase-09-direct-acceptance.md) を参照。

Phase 8 の[限定範囲の判定](../../agent-delegation-phase8/phase-08-final-assessment.md)を前提に、Phase 9 は[9-A〜E の五工程](phase-09-roadmap.md)に分ける。Release U0・U1 だけが GO。[9-A の診断と比較](../implementation-progress/phase-09-a-inventory.md)を実装。9-B の[合成環境の復元演習](../implementation-progress/phase-09-b.md)と[検証範囲](../implementation-progress/phase-09-b-verification.md)を記録。9-C〜E は未着手。

**推奨は最小の共通基盤を Rei Local に縦につなぎ、次に Plan HTTP で外部契約を検証する順序。** 基盤を先に完成させる方法は抽象型を早く安定させられるが、現実の入力・外部不明・停止と乖離しやすい。Local の成功だけでは発行・照合・sandbox を保証できないため、外部派遣は Phase 5 まで無効にする。

| Phase | 規模 | 前提 | 実際に得られる成果 | 着手資料 |
| --- | --- | --- | --- | --- |
| 2 | M | 本設計レビュー・利用者承認 | 現行契約、DB 接続境界、切替原資の特性を確認 | [依頼書](implementation-briefs/phase-02.md) |
| 3 | L | 2 | 既存接続から Rei Local を通した最初の縦切り | [依頼書](implementation-briefs/phase-03.md) |
| 4 | M | 3 | v1 YAML、検証・再読込、最小の CLI と管理・モデル照会 | [依頼書](implementation-briefs/phase-04.md) |
| 5 | L | 3、4 | 厳密／観測枠と不明照合を持つ固定 Snapshot の Plan HTTP | [依頼書](implementation-briefs/phase-05.md) |
| 6 | M | 5 | App Server の限定 Tool、RPC 相関、停止証拠 | [依頼書](implementation-briefs/phase-06.md) |
| 7 | L（7-A、7-B） | 5、4 | [7-A Codex CLI の製品経路](../implementation-progress/phase-07-a-codex-cli.md)・[7-B Claude Code の製品経路](../implementation-progress/phase-07-b-claude-code.md)を実装。実環境は配備ごとに判定 | [依頼書](implementation-briefs/phase-07.md) |
| 8 | L（上位・業務を分割） | 5、6、7 は使用する経路分 | Goal/DAG/Scheduler/Dot、[R34 同一口座の複数 Grant 設計レビュー](../implementation-progress/review-r33-r36.md#r34-同一口座の恒常許可)、レビューと隔離 Workflow | [全体要求](implementation-briefs/phase-08.md)・[8-0 と 8-A〜F の分割案](../../agent-delegation-phase8/implementation-roadmap.md)・[R56〜R62 の追加条件](../../agent-delegation-phase8/review-r56-r62.md) |
| 9 | L（A〜E で分割） | 8、切替前に各既存経路同等性と復元実証 | 新規受付の単一所有、[R33 既存領域・旧利用口座の移行と保留](../implementation-progress/review-r33-r36.md#r33-既存環境の移行)、旧経路停止、条件付き U4 撤去 | [依頼書](implementation-briefs/phase-09.md)・[R62 の経路別判定](implementation-briefs/phase-09.md#r62-経路別の切替と撤去判定) |
| 10 | L（A〜F で分割） | 4・5 の共通契約と実環境 readiness。6〜9 の完了は必須でない | Copilot の管理から制限付き実行まで段階追加 | [依頼書](implementation-briefs/phase-10.md) |
| 11 | M | 8〜10 の利用可能な範囲 | 非回帰、運用診断、リリース検証 | [依頼書](implementation-briefs/phase-11.md) |

S は局所、M は複数クラスとテスト、L は複数機能または保存境界。工数・納期は見積もらない。L は安全ゲートの機能塊で、複数の小さなコミットまたは個別レビューに分ける。所有を変える各フェーズは無効状態から開始し、前段の入口は動作可能なまま。切替時だけ対象入口の旧受付を排他停止する。

```mermaid
flowchart LR
    P2["2 現行契約"] --> P3["3 Rei Local 縦切り"]
    P3 --> P4["4 設定と管理"]
    P4 --> P5["5 Plan HTTP の限定実行"]
    P5 --> P6["6 App Server"]
    P5 --> P7["7 Codex CLI / Claude"]
    P6 --> P8["8 上位と業務"]
    P7 --> P8
    P8 --> P9["9 単一受付と旧撤去"]
    P5 --> P10["10 Copilot 限定追加"]
    P9 --> P11["11 最終ゲート"]
    P10 --> P11
```

## 最初の縦方向実装

Phase 2 では対象を変更する直前に、既存契約の不足 fixture と DB connection／旧・新で共有する予約原資を確認する。最初の機能実装は Phase 3。既存のローカル接続に固定した一つの Profile、Role／Policy／登録済み agent を用い、手動入口→候補解決→認可済み要求→Local Backend→`SubAgentRunner` / `BoundedToolLoop`→envelope と schema 検証→既存 Run・予算・イベントまで通す。Tool は許可済み読み取り、既存独立コンテキストと親枠を同じ所有者に相関する。最初は既存設定からのテスト用の参照組み立てを使い、公開 v1 YAML は Phase 4。通常チャットや未移行 Role、既存 durable 再開は従来入口を維持する。

Local 経路の拒否、停止、異常結果は既存保証を保持する。外部接続、外部自動委譲、外部不明後の再送、実装 Workflow への書込、管理 UI はこの段階で有効にしない。Phase 5 で限定 Plan HTTP を実際の intent／claim・送信承認・不明・予算へ繋ぎ、fixture で証明してから個別有効化する。[有効化と切り戻し](workflow-and-rollout.md)

## 到達点

- **初期利用可能**。Phase 3 の局所縦切り後、Phase 4 で一般利用向けの YAML と CLI が揃う。通常チャットは従来のまま。
- **外部自動委譲可能**。Phase 5 以降に人間による限定実行を先行させ、Phase 8 までに対応先の grant、曝露・未知・復旧、上位 Job の単一受付を証明した種別だけ有効にする。
- **既存機能の統合**。Phase 8 で業務・上位機能の同等性。Phase 9 で旧受付停止・照合・保全・撤去、専用データの破棄には別ゲート。
- **Copilot 実用化**。Phase 10 は Plan の共通契約と個別 readiness を満たした時点で実装可能。SDK API の存在で自動化・書込を認めない。
- **将来拡張**。GUI の管理編集、対話ウィザード、動的チーム、Runtime 交換を初期条件に含めない。

## 実装フェーズの共通作業規約

開始時に fetch した最新 origin/main と前フェーズの設計・成果 SHA の差を確認し、前提差を整理して専用 branch/Worktree を作る。対象契約を旧入口の characterization で固定し、t_wada 流の Red → Green → Refactor で挙動ごとに実装する。論理単位でコミットし、関連テストと DEVELOP.md に従う品質検証を実施する。自己レビューでは実効権限・副作用・回復・残留依存と後続への影響を確認する。各 Phase の完了後は結果と保留・再開条件を提出し、次フェーズに対する利用者の実装指示を待つ。

| 優先順 | 根拠と分割箇所 |
| --- | --- |
| P2〜4 | subagent / storage / 管理 CLI の小さな縦切り。新旧入口と共に日常利用価値を早く得る。 |
| P5〜7 | ledger と backend contract を優先。CLI は provider ごとのコミットとレビューで分割する。 |
| P8〜9 | 上位呼出し、業務 Workflow、cutover、U4 の四つを別の変更単位にする。所有権変更と破棄は別ゲート。 |
| P10〜11 | 実験と本番 capability を段階化し、必須リリースゲートと optional 機能を個別判定。 |

## ホスト Tool のレビュー順序

Phase 7 と 10-A〜C は Tool-free で着手できる。共通契約は Phase 8 までにレビューし、先行する 10-D ではホスト Tool 有効化前に成立させる。 [判断と検証条件](../implementation-progress/review-r37-r40.md#r37)。

[R41〜R45 の担当フェーズと着手条件](../implementation-progress/review-r41-r45.md#後続の担当)。

7-A の独立レビューでは stdin の失効と有限待機を検証し、実環境の隔離・回収・モデル証拠を開通条件に追加した。7-B は旧 Claude Code の特性化を起点に、専用の認証・Session owner と共通プロセス処理を接続した。 [レビュー判断](../implementation-progress/review-r46-r50.md)・[7-B の作業順序](implementation-briefs/phase-07.md#7-b-の作業順序)

Phase 7 の両 CLI は限定製品経路の実装・レビュー対応を完了し、独立レビューに提出する。Phase 8 は Grant と原資、Phase 9 は認証同等性と旧所有権の移行を確認する。[R51〜R55](../implementation-progress/review-r51-r55.md)・[完了判定](../implementation-progress/review-r51-r55-verification.md)

## Phase 9 の旧系列と発行所有権

8-B の [R70](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r70) は保留設計まで。[旧条件](implementation-briefs/phase-09.md#phase-9-の旧系列と発行所有権)で想定した一律の移管は行わない。旧版排除、復元、原資の帰属が確認できない設置は保留し、運用の可否は別途判断する。
