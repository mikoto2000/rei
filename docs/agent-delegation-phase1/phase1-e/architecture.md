# 管理と実行の依存関係

```mermaid
flowchart TD
    CLI["CLI と管理 YAML"] --> S["委譲 Application Service"]
    WEB["Web API と Native Client"] --> S
    PARENT["親 LLM の限定 Tool"] --> S
    S --> C["検証済み Catalog snapshot"]
    S --> M["任意の管理ポート"]
    S --> R["Profile Resolver と Policy"]
    M --> V["既存モデル取得・認証・診断"]
    R --> A["実行計画と承認"]
    A --> G["発行 gate と試行記録"]
    G --> B["既存の実行 SPI で派遣"]
    B --> E["外部観測を Receipt へ"]
```

## Java 実装境界の提案

次は署名例。具象クラスを分割する根拠は所有と更新頻度。Role、Profile、Policy、SubAgent に個別 Repository を作らず、同じ検証済み snapshot の read view を共有する。

```java
interface DelegationCatalog {
    CatalogSnapshot snapshot(CatalogQuery query, PrincipalScope caller);
}

interface DelegationConfiguration {
    ValidationReport validate(ConfigCandidate candidate, PrincipalScope caller);
    ReloadResult reload(Revision expected, PrincipalScope caller);
    TemplateOutput render(TemplateRequest request, PrincipalScope caller);
}

interface DelegationApplication {
    PlanResult plan(PlanRequest request, PrincipalScope caller);
    SubmissionReceipt submit(PlanRef plan, RequestKey key, PrincipalScope caller);
    ActionResult act(AttemptAction action, PrincipalScope caller);
    AttemptView describe(AttemptId attempt, PrincipalScope caller);
}
```

- `CatalogSnapshot` は四つの ID lookup と版を持つ不変 read model。`CatalogQuery` は見える範囲を狭めるだけ。既存 `SubAgentRegistry` の原子的な候補評価を再利用し、Profile だけ外部の LLM Catalog 参照を持つ。更新時は Config service 経由で比較更新。reload と revocation は別の管理判定。
- `DelegationConfiguration` は Launcher／Shell と API の設定操作が利用。validator は loader、型別 decoder、同じ versioned schema を使う。validate/render は副作用なし。reload は全体検証済み snapshot を一回切替、output file の保存は CLI の限定新規書込。失敗を code・field path・safe hint にする。
- `ProfileResolver` は snapshot revision と要求 capability を明示入力とし、候補と固定構成の解決を担う。管理ポートは期限付き観測を供給するが、解決・計画・認可の代わりをしない。管理 probe/caches は [管理サービス](management-and-discovery.md) のスコープで別に所有する。
- `DelegationApplication` は HTTP/Shell/Native/Tool の共通入口。PrincipalScope は入口側の認証から生成し、Tool request に含まれる文字列から復元しない。read view と副作用アクションは別の認可。確定済み応答と受付キーを保存し、重複・競合・保留を同じ JSON code に写像する。

Java 実行依存は `subagent.management` → 既存 Registry／LLM／Plan auth と型別 management adapter、CLI/Web/Tool → Application Service → 計画／承認 → 実行 SPI。管理 adapter は backend descriptor の種別を共有するが、実行 handle や生の実行 credential を呼出側に貸し出さない。同期ファイル読取は管理サービス内に閉じ、外部 probe は期限と取消つき非同期。Catalog の read と reload は不変版を通して並行安全にする。[Profile 解決](profile-resolution.md) · [R9 の境界](../phase1-d/review-r5-r9.md)
