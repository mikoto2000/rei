# エージェント委譲基盤の基本設計

[Phase 10 の評価](implementation-progress/phase-10-final-assessment.md)と[配備・有効化に必要な証拠](implementation-progress/phase-10-to-11.md)を追加した。D〜F の合成検証は実配備の権限を与えない。

Phase 1-A〜1-C のレビュー反映版。U1〜U4 は確定済み。設計対象は GitHub `main` の `f6a329f924ec2067b89c2df715ca2a8114901aee`。Phase 0 の調査対象は `eaab00e11245289fec53ed33d1f28420bf69eb5f`、成果物は `8b67f5453520aed9beaf89eaee3a3797248e1db1`。[Phase 0 調査概要](https://github.com/mikoto2000/rei/blob/8b67f5453520aed9beaf89eaee3a3797248e1db1/docs/agent-delegation-phase0/README.md)

[Phase 1-E レビュー R10〜R15](phase1-e/review-r10-r15.md) · [Phase 1-F 着手時の差分](phase1-f-delta-assessment.md)

[Phase 1-F 実装・移行・テスト計画](phase1-f/README.md) · [実装ロードマップと依頼書](phase1-f/implementation-roadmap.md)

[Phase 2〜4 の実装記録](implementation-progress/README.md) · [Local SubAgent の利用手順](../local-delegation.md)

[Phase 5 独立レビュー（条件付き PASS）](implementation-progress/review-r33-r36.md) · [Phase 8 の恒常許可レビュー](phase1-f/implementation-briefs/phase-08.md#r34-の設計レビューゲート) · [Phase 9 の既存環境移行](phase1-f/implementation-briefs/phase-09.md#r33-の移行完了条件)

## 決定済み方針

SubAgent を共通の委譲主体とする。Role、Backend Profile、Policy、Workflow を分離する。Rei の LLM Provider と通常チャットを維持し、外部 Runtime は独自の推論基盤を使える。隔離実装・評価・取り込みはホスト Workflow が所有する。仕様変更が可能な既存操作と、保全が必要な既存データ・安全契約をそれぞれ扱う。

## 推奨案

- 登録上の SubAgent は Role・許可された Profile・Policy の組み合わせ。試行ごとに、解決済みの宛先、認証登録、モデル選択方式、権限、公開範囲、結果契約を実行計画へ固定する。
- 論理委譲に実行試行を関連付ける。試行の送信境界、停止の証拠、結果受領、検証、業務上の受け入れを別々の事実として記録する。送信の可能性がある試行は、復旧時も結果不明を保持する。
- 外部送信の承認は同じ計画と同じ公開範囲に結び付ける。予算は実際に観測・強制できる単位で予約し、未知の使用量、予約拘束、運用上の解除、追加枠、外部実行曝露を区別する。

| 文書 | 範囲 |
| --- | --- |
| [今回の差分調査](phase1-delta-assessment.md) · [U1〜U4](confirmed-decisions.md) · [R1〜R4](review-resolution.md) | レビュー反映 |
| [Phase 0 以降の差分](phase0-delta-assessment.md) | 基準と現行実装の差 |
| [基本ドメインモデル](domain-model.md) · [責務境界](responsibility-boundaries.md) | Phase 1-A |
| [実行ライフサイクル](execution-lifecycle.md) · [停止・復旧](execution-recovery.md) | Phase 1-B |
| [認可・承認](authorization-and-policy.md) · [安全性・能力](security-and-capabilities.md) · [予算会計](budget-accounting.md) | Phase 1-C |
| [現行経路への適用](backend-applicability.md) · [Copilot SDK](copilot-sdk-fit.md) | 実装との照合・静的適合性 |
| [設計選択と自己レビュー](design-decisions.md) · [利用者判断](user-decision-points.md) | 推奨と運用上の未決定事項 |
| [後続フェーズへの要求](next-phase-requirements.md) | Phase 1-D〜1-F |

各文書は現行実装、決定済み方針、設計上の推奨、暫定案、未確認を文中で示す。型名と状態名は設計上の用語。レビューと利用者判断が完了した後に実装フェーズへ進む。

## Phase 1-D の詳細設計

| 文書 | 内容 |
| --- | --- |
| [SPI と Java 構成](phase1-d/backend-spi-design.md) | 最小 SPI、追加能力、ハンドル、非同期 |
| [Registry と実行要求](phase1-d/execution-request-design.md) | 解決・型・計画・認可済み projection |
| [試行・停止・復旧](phase1-d/execution-lifecycle-integration.md) | 保存境界と 9 件の障害シーケンス |
| [Capability と Policy](phase1-d/capability-contract.md) | 判定、Tool、ファイルと承認 |
| [結果・イベント](phase1-d/result-and-event-contract.md) · [予算接続](phase1-d/budget-integration.md) | 証拠・診断・会計と未知 |
| [既存実行経路](phase1-d/existing-backend-mapping.md) · [Copilot](phase1-d/copilot-backend-mapping.md) · [拡張性](phase1-d/extensibility-assessment.md) | 既存資産と追加時の影響 |
| [契約テストと自己レビュー](phase1-d/backend-contract-test-requirements.md) · [Phase 1-E〜1-F](phase1-d/next-phase-requirements.md) | 残存リスクと引き継ぎ |

Phase 1-D は実装着手前の詳細レビュー案。基盤コードに変更はない。

## Phase 1-D レビュー反映

[今回の基準差分](phase1-e-delta-assessment.md) · [R5〜R9 の反映](phase1-d/review-r5-r9.md)。U1〜U4 と R1〜R4 は維持。

## Phase 1-E 詳細設計

| 文書 | 内容 |
| --- | --- |
| [設定と YAML](phase1-e/configuration-design.md) · [Profile とモデル解決](phase1-e/profile-resolution.md) | 正式仕様案、配置、検証・再読込、選択順 |
| [管理の Java 境界](phase1-e/architecture.md) · [モデル取得・認証・診断](phase1-e/management-and-discovery.md) · [外部公開仕様](phase1-e/backend-public-contracts.md) | 実行 SPI と管理の分離、Profile 作成前の照会 |
| [Policy と予算](phase1-e/policy-and-budget.md) · [CLI・API とひな形](phase1-e/cli-and-api.md) | 恒常許可、Strict/Observed、サーバー側の管理責務 |
| [復旧と親 Tool](phase1-e/recovery-and-tools.md) · [設定・操作例 A〜J](phase1-e/usage-scenarios.md) | 取消、U3、曝露、定期・並列・隔離実装 |
| [自己レビュー・テスト・Phase 1-F](phase1-e/review-tests-and-handoff.md) | 初期範囲と後続機能、検証、保全 |

追加の利用者判断事項はない。実装と実アカウントの検証は今回の対象外。

## Phase 6 独立レビュー

R37〜R40 の判断、期限、後続フェーズの有効化条件を参照する。 [判断と検証条件](implementation-progress/review-r37-r40.md#r37)。

## Phase 7-A の実装

[Codex CLI の固定資料レビュー](implementation-progress/phase-07-a-codex-cli.md)・[Backend 間の再利用](implementation-progress/phase-07-a-backend-sharing.md)・[検証結果](implementation-progress/phase-07-a-verification.md)

Phase 7-A の独立レビューでは R47 の入力停止を修正し、R46・R48〜R50 の有効化条件と 7-B の作業順序を確定した。 [R46〜R50 の判断](implementation-progress/review-r46-r50.md)・[今回の検証](implementation-progress/review-r46-r50-verification.md)

## Phase 10-A〜C の実装

[SDK と配備](implementation-progress/phase-10-a-sdk-and-runtime.md) · [登録・モデル・v1 YAML](implementation-progress/phase-10-b-administration.md) · [固定資料の実行と切り戻し](implementation-progress/phase-10-c-fixed-snapshot.md) · [3 Backend の比較](implementation-progress/phase-10-backend-sharing.md) · [検証と判定](implementation-progress/phase-10-a-c-verification.md)

[独立レビューの判断と現行の有効化条件](implementation-progress/review-r41-r45.md)。 [最終検証と個別判定](implementation-progress/review-r41-r45-verification.md)。

## Phase 7-B の実装

Claude Code による手動固定資料レビューの運用、外部 Session の所有権、全6 Backend の対応能力を記録した。 [設定と運用](implementation-progress/phase-07-b-claude-code.md)・[能力比較と引き継ぎ](implementation-progress/phase-07-b-backend-sharing.md)・[検証結果](implementation-progress/phase-07-b-verification.md)

Phase 7 のレビュー対象には、[Claude の会計・認証・課金判断](implementation-progress/review-r51-r55.md)、[6 Backend の能力一覧](implementation-progress/phase-07-b-backend-sharing.md#phase-7-完了時の能力一覧)、[最終検証](implementation-progress/review-r51-r55-verification.md)がある。

現行の[Phase 8 限定範囲](../agent-delegation-phase8/phase-08-final-assessment.md)と[Phase 9 の依頼順](phase1-f/phase-09-roadmap.md)を参照する。[Phase 8-0 の詳細設計案](../agent-delegation-phase8/README.md)に、Phase 7 統合後の現行調査、R34・R37 の設計レビュー、分割実装依頼書をまとめた。[P8-U1=C の確定判断](../agent-delegation-phase8/confirmed-decisions.md)と[R56〜R62 の反映先](../agent-delegation-phase8/review-r56-r62.md)を併読する。
