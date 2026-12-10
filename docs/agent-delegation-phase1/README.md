# エージェント委譲基盤の基本設計

Phase 1-A〜1-C のレビュー反映版。U1〜U4 は確定済み。設計対象は GitHub `main` の `f6a329f924ec2067b89c2df715ca2a8114901aee`。Phase 0 の調査対象は `eaab00e11245289fec53ed33d1f28420bf69eb5f`、成果物は `8b67f5453520aed9beaf89eaee3a3797248e1db1`。[Phase 0 調査概要](https://github.com/mikoto2000/rei/blob/8b67f5453520aed9beaf89eaee3a3797248e1db1/docs/agent-delegation-phase0/README.md)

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
