# Phase 8 実装依頼書 — 上位機能と隔離 Workflow

[最終総括](../../../agent-delegation-phase8/phase-08-final-assessment.md)と[要求・証拠対応表](../../../agent-delegation-phase8/phase-08-evidence.md)に採用範囲、R34 七判断、R37 四認可、未代替の能力を記録した。以下の当初要求は保持する。

この文書は Phase 8 全体の要求を保持する。[Phase 8-0 の分割計画案](../../../agent-delegation-phase8/implementation-roadmap.md)をレビューし、承認された単位の依頼書を使って、指定された範囲だけを実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P5、使用する P6/P7 経路、現行各 workflow parity |
| 目的・利用者に届く成果 | Goal/DAG/Scheduler から予算付き委譲、レビューと隔離実装を状態で操作できる |
| 対象 | activation key、親枠、Job、R34 同一口座に対する恒常許可の設計レビュー、レビュー全導線、隔離 Worktree/検証/独立評価/採否/Git |
| 対象外 | 旧 CLI 廃止、古いデータの処分、親 Tool に human 操作移譲 |
| 既存再利用・変更対象 | GoalRepository、RunRegistry、SubAgentDagService、ImplementationRequestRepository、ExternalReviewRepository |
| 新規実装と変更手順 | callers の owner pin、並列と失敗集約、承認 digest、Git CAS/reconcile。上位と業務を別レビュー |
| 中断条件 | human-only bypass、承認済み head 不一致、未解決の両 owner |
| 切り戻し | 入口ごとに新規を閉じ、既存 owner を drain。Git/data を保持 |
| 残留依存とリスク | 業務用の代替 Role は評価の独立性を別途確認 |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [upper-layer-integration.md](../upper-layer-integration.md) · [workflow-and-rollout.md](../workflow-and-rollout.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

人の承認を親 Tool へ移譲しない。評価・受領・Git 操作を独立させる。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。同時 fire、DAG resume、Goal budget、review/再 review/tutorial/提案、merge 異常と再照合。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## R34 の設計レビューゲート

着手時に [R34 の口座・Grant・Activation の契約](../../implementation-progress/review-r33-r36.md#r34-同一口座の恒常許可) に照らし、以下の七点の判断と根拠を Phase 8 の完了報告に残す。

1. 同一口座で Project・Session・Role・目的・公開範囲が異なる利用例を整理し、どの許可を独立して管理する必要があるか示す。
2. 口座共通の予算・曝露・管理者上限と、個別 Grant の認可・累積枠を分ける設計を比較する。両方の上限を同時に強制できるか示す。
3. R11 の lineage、`per-activation-attempts`、`lifetime-attempts` が改名・版更新・再承認・再起動・再配送をまたぐ根拠を示す。
4. 既存一系統の所有者・公開範囲・累積消費・承認・失効・使用量不明・曝露・監査の移行方法と、不明分の保留方法を示す。
5. Goal／Scheduler／Dot／DAG／親 LLM の各経路で、ホストが Activation を確認し、親枠と現在の権限を強制する対応表を示す。
6. 複数 Grant を有効化する場合の競合・重複認可・共有予算・障害再開の[試験と期待値](../test-strategy.md#r34-複数-grant-の設計検証)を定める。
7. 複数 Grant を扱えない構成では、一系統の安全制限と拒否理由を利用者が確認できることを示す。

設計レビューで認可・永続化・移行と試験の成立性を判定し、対応範囲と実装規模を決める。実装を採用する場合は Phase 8 内で独立してレビューできる単位に分割してよい。

## 追加開示の設計レビュー

ホスト Tool 実行と結果の外部送信の認可、内部推論・曝露の会計、重複と再起動を設計・障害試験の対象に含める。 [判断と検証条件](../../implementation-progress/review-r37-r40.md#r37)。

[R34 の複数 Grant、R37 の追加開示と課金主体の整合性](../../implementation-progress/review-r41-r45.md#後続の担当)。

上位 Run と複数 Grant を設計するときは、Grant の個別 lifetime と口座共通の消費・不明曝露を区別し、Copilot と Claude の単一支払主体・単一スコープ制限に照合する。[R55 の解除・試験条件](../../implementation-progress/review-r51-r55.md)

設計レビュー案は [R34 の七判断](../../../agent-delegation-phase8/standing-grant-design-r34.md) と [R37 の実行・追加開示](../../../agent-delegation-phase8/host-tool-and-disclosure-design-r37.md) に記録した。[P8-U1=C](../../../agent-delegation-phase8/confirmed-decisions.md) は確定済み。独立評価は必須とし、異なる実効モデルの要求を評価 Policy で指定する。[R56〜R62 の設計対応](../../../agent-delegation-phase8/review-r56-r62.md)と追加試験を各依頼書で適用する。限定経路の合格と旧経路の撤去は[別判定](phase-09.md#r62-経路別の切替と撤去判定)。
