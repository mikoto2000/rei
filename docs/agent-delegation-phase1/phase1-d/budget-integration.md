# Phase 1-D 予算との接続

```java
enum AccountingMode { STRICT, OBSERVED }
enum QuantityMode { DELTA, CUMULATIVE }
enum ObservationQuality { REPORTED, ESTIMATED, UNKNOWN }
record BudgetLine(BudgetUnit unit, AccountingMode mode, Limit limit,
                  EnforcementProofRef proof) {}
record UsageObservation(AccountingKey key, UsageScope scope, BudgetUnit unit,
    QuantityMode mode, ObservationQuality quality, Optional<Quantity> quantity,
    Optional<ProviderSequence> providerSequence, EvidenceRef source) {}
record HoldDecision(UnknownUsageId usage, long expectedRevision, ApprovalRef approval,
                   BudgetScopeRef scope, HoldAction action, String safeReason) {}
```

値型。currency／tokens／calls／wall time／concurrency は異なる単位で、単位のない加減算を許さない。金銭は通貨・精算スコープを保持する。`UNKNOWN` に量を入れず、明示的に非消費が証明できた場合だけゼロを記録する。Strict の指定には当該単位を事前強制する根拠が必要。Observed の明示許可は、ホストが抑止できる試行数、締切、並行、登録、課金経路を一緒に拘束する。

| 操作 | 接続 |
| --- | --- |
| 委譲・開始化 | 論理タスク数は Workflow。試行／外部操作の予約と intent は Coordinator。各 operation 上限、親残枠・DAG・Goal の保存済み消費を検査 |
| Rei 呼出し | `ModelCallBudget` と `OutputLimitRunBudget.LlmCallReservation` を再利用。各モデル・Tool の発行前に親予約を消費し、`StandaloneSubAgentBudget` や durable 子の上限を重ねる。修復と意味検証にも同じ枠 |
| 外部 | アダプターは仮の内部呼出数を算出せず、直接強制できる Adapter 操作と観測値を報告する。明示 quota/fee を取得できても厳密枠の証拠とは分ける |
| 期限・並行 | ホスト worker の枠と実行し続けている可能性を持つ外部曝露を区別。前者の timeout／解放で後者を減らさない。U3 も旧曝露と新枠の両方を数える |
| 確定・照合 | 使用量スコープ、単位、情報源、各報告の範囲・時刻・精度を照合し、既知量、不明、保留、運用解除を別状態で記録する |

会計キーは提供元と登録世代、operation/turn/session/account scope、単位、確実な sequence または provider report ID。増分は一度だけ適用する。累積は同じ scope と epoch の保存済み baseline／watermark から差分を計上し、過去の lower watermark は加算しない。累積と増分が重なる場合は重なりを証明できる時にだけ併用。順序や範囲を証明できない session/アカウント集計はその粒度の診断に残す。再接続、終端通知、遅延請求でも同じ処理。プロファイルの LLM 時間やモデル別集計を台帳にしない。

**R1 の一回性。** 対象の未知記録・予約・親上位枠の版を一貫して比較し、認可された人間の `HoldDecision` を固有キーで一回だけ受理する。解除は運用拘束の解除、追加枠は新しい上限の決定。元の Strict を維持できないときは新規運用枠に明示し、元 Strict の未確定消費を空きへ戻さない。外部曝露は運用解除の対象外。遅延 usage は元の scope に精算し、超過と現在の受付可否を通知する。親子で同じ未知消費に二重解除のキーを作れない。利用者表示には「使用量不明」「運用枠解除済み」「外部停止未確認」を別に出せる。

[ModelCallBudget:8](../../../src/main/java/dev/mikoto2000/rei/llm/ModelCallBudget.java#L8) [OutputLimitRunBudget:11](../../../src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java#L11) [StandaloneSubAgentBudget:14](../../../src/main/java/dev/mikoto2000/rei/subagent/StandaloneSubAgentBudget.java#L14) [DurableSubAgentRepository:352](../../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L352) [GoalRepository:29](../../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java#L29) [PlanAppServerClientTest:204](../../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L204)

R8 の追加運用枠を関連アカウント・Project・Profile・Goal 原資から一回だけ予約し、元の曝露・予算解除・停止確定を互いに上書きしない。 [R5〜R9](review-r5-r9.md)
