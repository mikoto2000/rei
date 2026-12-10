# Registry・Profile 解決と認可済み実行要求

## 登録・固定・変更

```java
final class BackendRegistry {
    <P extends BackendConfig> RegisteredBackend<P> require(BackendKind<P> kind);
    List<BackendDescriptor<?>> descriptors();
}
interface ProfileResolver {
    Resolution resolve(SelectionInput selection, ScopeRef scope,
                       RequiredCapabilities requirements);
}
record ProfileBinding<P extends BackendConfig>(
    ProfileId id, ProfileRevision profileRevision, BackendKind<P> kind,
    BackendRevision backendRevision, ConfigFingerprint effectiveConfig,
    AuthRegistrationRef authRegistration, BillingRoute billingRoute,
    ModelSelection model, P config) {}
sealed interface ModelSelection permits PinnedModel, RuntimeSelected {}
record PinnedModel(String requestedId, String resolvedId) implements ModelSelection {}
record RuntimeSelected(ModelSelectionRule allowed) implements ModelSelection {}
```

Registry は Spring が注入する信頼済み Bean を起動時に列挙し、不変 map を作る。kind は型情報と ID の組で、Bean descriptor と Profile decoder の型不一致や重複を拒否。文字列から任意 class／実行ファイルを解決する入口を公開しない。Profile の版・有効性はカタログ側で管理し、候補全体の検証後に snapshot を原子的に切り替える。新 Profile や同型の別アカウントは Registry 登録を増やさない。

Resolver は既定候補／許可候補、主体と入口、Role・Workflow 要求、Profile の実際の登録・課金・環境を解決する。未知・無効種別、重複、認証失効、能力不足を診断として返し、別候補を勝手に選び直さない。要求されたモデル、解決された選択方式、応答で観測されたモデルの三つを区別する。Runtime 既定選択は上限となる方式・課金経路を事前に束縛できる場合のみ。観測モデルの不一致では後続の派遣・採用を停止して照合する。[SubAgentRegistry:48](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRegistry.java#L48) [RoutingExternalAgentExecutor:11](../../../src/main/java/dev/mikoto2000/rei/externalagent/RoutingExternalAgentExecutor.java#L11) [ChatEndpointCatalog:9](../../../src/main/java/dev/mikoto2000/rei/llm/ChatEndpointCatalog.java#L9) [RunLlmConnectionFactory:344](../../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L344)

リロードは新解決へだけ反映する。実行中は固定版を保持し、新規外部操作の前には有効性・失効・現行上限を再評価。実装更新で旧版を継続できなければ後続を止め、新しい計画を提示する。Callback や承認待ちも同様。認証 token refresh は同一登録で可。別認証登録・設定・Runtime 版・scope は新計画を必要とする。秘密の取得は adapter 内部で scope 付き lease に限定し共通 request に値を含めない。

## ホスト内の計画と Backend 向け projection

```java
record ExecutionScope(DelegationId delegation, AttemptId attempt,
                      ProjectId project, SessionId session, RunId parent, Optional<RunId> child) {}
record ExecutionPlan(ExecutionScope scope, PlanDigest digest, RoleRevision role,
                     ProfileBinding<?> binding, DisclosurePlan disclosure,
                     EffectiveGrant rights, BudgetSpec budget, Deadline deadline,
                     ResultContract result) {}
final class AuthorizedRequest<P extends BackendConfig> {
    // Public accessors only. Host-only creation from the persisted claim.
    ExecutionScope scope();
    OperationId entryOperation();
    PlanDigest planDigest();
    BackendBinding<P> binding();
    ExecutionInput input();
    ExecutionMode mode();
    Deadline deadline();
    BackendAccess access();
}
interface BackendAccess {
    CompletionStage<Permit> beforeOperation(OperationSpec operation);
}
```

説明用の抽象署名。`ExecutionInput` は投影した Role 指示、Task、最小限コンテキスト、送信対象の限定 Snapshot／動的範囲、結果要求の backend 向け部分を持つ。`ExecutionMode` は fresh または認証所有確認済みの session/turn 参照を持つ continuation。`BackendBinding` は限定済み設定・登録参照・課金およびモデルの束縛。生トークン、ホスト用承認台帳、親の会話全部、汎用 IO／ネットワーク／任意 Bean、他アカウントの秘密を渡さない。計画の digest は版付きの正規化表現から計算し、digest 自身や採番した各 Operation ID はハッシュ入力から外す。代わりに認可する複数操作の型、順序、上限、各 payload の確定条件を計画に含め、Operation ID は発行時に計画 digest と操作範囲へ束縛する。`BackendAccess` は当該ハンドルだけで有効な操作 gate。必要な場合だけ限定された snapshot reader / Tool callback と結ぶ。

1. host service が版付き canonical 計画、承認根拠、予算、所有、期限を保存する。`AuthorizedRequest` の生成は host の非公開 factory に限定し、外部 JSON／SDK 入力から直接復元しない。
2. `beforeOperation` は毎回、計画 digest・固定 Profile・認証登録・現行許可・scope・lease・期限・予定送信内容を照合して、関連予約・承認消費と operation intent を確定する。`Permit` は一回の具体的操作に限り、異なる payload や子への委譲には使えない。計画全体に対する個別承認は最初に一度だけ消費する。計画が許可した分割・反復の後段では、同じ承認を再消費せず、保存済み grant の範囲・失効を照合して各操作を一回だけ claim する。操作単体の別承認が必要ならその操作で消費する。起動そのものが外部副作用を起こすなら `start` の冒頭で必要。以後の送信、Tool、RPC が独立した副作用なら同じ gate を通す。
3. 固定 Snapshot は検証済みの保護された同一バイト列を渡す。動的アクセスは正規化・実体、読み書き範囲、拡張・ネットワーク制約を含む。型による生成制約はバグ防止。離れた worker、失効、競合は永続の比較更新と送信直前検査で防ぐ。信頼済みアダプターが迂回しないことを契約テストで確認し、OS 制約の証明は別途要求する。

[認可と Tool](capability-contract.md) · [保存と復旧](execution-lifecycle-integration.md)
