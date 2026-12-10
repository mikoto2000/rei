# 基本設計レビューへの対応

| 指摘 | 解決 | 確認する性質 |
| --- | --- | --- |
| R1 高 | 未知の使用量と拘束を直交させ、運用解除・追加枠・外部稼働曝露を分離。[予算](budget-accounting.md) | Strict の余裕を水増しせず、同じ拘束を二重解除せず、後着 usage を元操作へ照合できる |
| R2 中 | 登録済み SubAgent に Role 参照・既定 Profile・許可候補と Policy。親は候補だけを選択し、積集合で権限を評価。[ドメイン](domain-model.md) | Role を複製せず、Profile 選択で権限を広げない |
| R3 中 | 恒常許可を正式契約化。操作単位の再認可・失効・範囲超過待機、決定種別を監査。[認可](authorization-and-policy.md) | 自動化しながらも変更済み計画や未許可データを送信できない |
| R4 中 | RunRegistry・AgentRunContext・durable 子・イベントを再利用。耐久化を試行と発行 claim に限定。[責務境界](responsibility-boundaries.md) | 保留状態の復元と一回性を保ち、完全な Event Sourcing や汎用 Workflow Engine を必要としない |

前回のレビュー案を保存している固定コミットと、今回変更した設計の差をレビューできる状態にする。物理スキーマと具体的な撤去は Phase 1-F、運用 UI と設定形式は Phase 1-E の対象。

[Phase 1-D レビュー R5〜R9](phase1-d/review-r5-r9.md) に、追加指摘の選択肢・強制範囲・残る検証を記録する。

## 後続レビュー

[Phase 1-E レビュー R10〜R15](phase1-e/review-r10-r15.md)
