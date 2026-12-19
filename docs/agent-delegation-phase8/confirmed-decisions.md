# Phase 8 の確定判断

## P8-U1　独立評価者の最低条件

**利用者が C 案を採用。評価主体の独立性を必須とし、異なる実効モデルの要求だけを評価 Policy で指定可能にする。** [A・B の比較と当初の推奨](user-decision-points.md)を履歴として残す。[U1〜U4](../agent-delegation-phase1/confirmed-decisions.md)を変更しない。8-F の合成環境での実装は完了。実効モデルや配備能力の実証、個々の成果の受領・Git 操作の承認は別途必要。

### 変更できない条件

- 実装者と実効主体の異なる登録評価者。専用の別 Run・評価 Role・新規コンテキストを使い、実装の会話、推論履歴や Session を継承しない。表示名・Profile 別名で自己評価を隠せない。親 LLM の単独判定は無効。
- ホストが登録済み候補から決定し、実装者・親は選択、差替え、再試行による合格探しを行えない。評価用には計画で固定した基準と artifact digest に一致する最小限の読み取り専用資料だけを渡す。編集・テスト起動・Git 操作や基準改変を許さない。
- 判定と根拠、実効主体、評価 Attempt・成果版を保持。人の受領・却下、commit、merge はそれぞれ別の人間決定。YAML、管理者設定、同一モデルの許容でこの三項を解除できない。

## 技術設計と実証範囲

選定方式は [8-F の R61](isolated-implementation-workflow-design.md#r61-選定と実効モデルの再照合) に定義する。v1 Policy の `evaluation.model-diversity` を allowed / preferred（既定）/ required とし、SAME / DISTINCT / UNKNOWN を比較する設計。これは実装向け技術選定であり、利用者判断は上記 C。[DelegationConfigLoader](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java) と [Selection](../../src/main/java/dev/mikoto2000/rei/implementation/Selection.java) に実装済み。合成環境での選定・検証は[8-F](implementation-progress/phase-08-f-verification.md)と[横断試験](implementation-progress/review-r108-r112.md)を参照。証明不足時に止める対象は該当評価・受領・Git。8-A に評価機能への依存は追加しない。
