# Capability・Policy・Tool の接続

```java
enum Support { SUPPORTED, UNSUPPORTED, UNKNOWN, UNAVAILABLE }
enum EvidenceGrade { DECLARED, RUNTIME_OBSERVED, HOST_ENFORCED, OS_ENFORCED }
record CapabilityClaim(CapabilityKey key, Support support, ScopeConstraint scope,
                       ConditionSet conditions, EvidenceRef evidence, EvidenceGrade grade,
                       Instant checkedAt, Instant validUntil, Optional<ReasonCode> reason) {}
record RequiredCapability(CapabilityKey key, ScopeConstraint requiredScope,
                          Guarantee requiredGuarantee) {}
record EffectiveCapability(CapabilityKey key, ScopeConstraint permittedScope,
                           EvidenceRef proof, Instant validUntil) {}
record EffectiveGrant(Set<EffectiveCapability> capabilities,
                      Set<OperationGrant> operations, PolicyRevision revision) {}
```

値型。複数の根拠が必要な capability は限定された根拠集合を `EvidenceRef` が参照する。保証は強制主体の序列で判断せず、例えば OS の cwd 分離とホスト snapshot 固定は別要件。Registry descriptor は実装がポートを持つかを宣言し、Profile の有効設定、モデル、利用環境、実効 Runtime の観測は別の入力。公開ポートの有無は boolean 相当で足りる。動的公開範囲・確実な Stop・トークン上限は scope、方式、期日、強制主体と観測証拠を要求。

Role／Workflow の要求 → 実装・Profile・モデル・環境の積集合と証拠を検証 → 現行許可の積集合 → 確定した権限を計画に含める。Policy 判定は capability を生成できず、独立に狭めるだけ。必須要件の未対応・未確認・一時利用不可・Policy 拒否は別診断になり、権限判断は実行直前にも評価する。再検査で証拠が足りなければ派遣しない。Role の schema、引用、判断の正しさは別のホスト検証。[LlmEndpointCapabilities:9](../../../src/main/java/dev/mikoto2000/rei/llm/LlmEndpointCapabilities.java#L9) [SubAgentToolPolicy:11](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentToolPolicy.java#L11) [PlanAppServerRpc:230](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L230)

## 実行方式と狭い callback

| 方式 | 共通計画とアダプターの接点 |
| --- | --- |
| Rei 直接 Tool Calling | ホスト `BoundedToolLoop` 等。定義公開、許可候補、引数の直前検査、実行、観測・証跡を段階別に記録。既存 ToolPermissionGuard と親の一回性承認を利用 |
| Tool-free 推論 | callback を登録しない。タスクと固定 Snapshot の公開範囲を拘束し、送信ごと gate |
| 承認済み Snapshot callback | アダプターに該当参照を付与し、ホストが正規化パス・承認 hash・提供回数・枠・現行許可を照合。同一バイト列を返し、Project を丸ごと公開しない |
| Runtime 固有の読み取り／隔離作業 | SDK／RPC 固有の権限設定と実効証拠を保持。cwd やプロンプトのみで安全性を推定しない。同期的に観測できない Tool 実行にも、公開可能な範囲を事前承認する必要がある |
| 制限付き書込 | 対象、実効 OS／Runtime 制約、差分許容を拘束。対象外書込は能力不足または拒否。差分を適用するホスト Workflow は別認可を通る |
| 検証／merge | Workflow が差分、テスト、独立評価を行う。Backend には受け入れ判断・merge権限を渡さない |

権限要求 callback は、試行、操作 ID、正規化引数、実効 capability、対象効果を検査し、ToolPermissionGuard に接続する。事前承認または狭い恒常許可で同期的に決められることを標準とする。人間待ちを長時間同期 callback に載せるとデッドロック・期限超過・実行状態の不明を招く。Runtime が明示的な durable pause/continue と期限付きの承認応答を証明できる場合だけ非同期許可を適用。対応しない場合は操作を拒否し、続行が必要ならホストが保存された状態と再実行の安全性を判定する。拒否だけで稼働停止や副作用なしを推定しない。[ToolPermissionGuard:17](../../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java#L17) [ApprovalContinuationService:304](../../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationService.java#L304) [PlanAppServerClient:220](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L220) [ExternalAgentPolicyTest:59](../../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentPolicyTest.java#L59)

U1 の監査は `StandingGrant(id, revision)` と `OneTimeApproval(id, revision)` を区別する。期限切れや scope 超過は待機または拒否し、決定待ちの plan revision を固定して再開する。プレビューや Policy 判定から実際の Tool 呼び出しまでに対象が変われば新判定が必要。

認可済み transport と限定 callback が個別操作の発行を仲介する。Runtime の内部操作は実効 sandbox と事前公開範囲の検証を通す。 [R5〜R9](review-r5-r9.md)

## 外部 Runtime のホスト Tool

Phase 6 の Tool-free 能力は暫定である。ホスト Tool 実行と追加開示の能力は個別に立証する。 [判断と検証条件](../implementation-progress/review-r37-r40.md#r37)。

[SDK の観測・停止・請求の保証範囲](../implementation-progress/review-r41-r45.md#r41)。

Codex CLI の実環境 Capability は、承認した配備から、隔離して起動した実プロセスとその回収までを照合して判定する。 [R46 の実行許可条件](../implementation-progress/review-r46-r50.md#r46)
