# 管理サービス、モデル取得、認証と診断

## Java 管理境界

`subagent.management` の Application Service が CLI・Web の両入口を受け持つ。実行 Registry の信頼済み descriptor から型 ID を読み、管理用 adapter の対応するポートだけを解決する。Profile Catalog は検証済み設定 snapshot と非秘密の状態を返す。書込は別権限。Phase 1-D の `AgentBackend` と `BackendRun` に管理メソッドを加えない。

```java
interface ModelDiscovery {
    CompletionStage<CatalogResult> list(DiscoveryTarget target, ProbeContext probe);
}

interface AuthInspection {
    CompletionStage<AuthStatus> inspect(DiscoveryTarget target, ProbeContext probe);
}

interface ConnectionDiagnostics {
    CompletionStage<DiagnosticResult> probe(DiscoveryTarget target, ProbeContext probe);
}
```

| 担当 | 契約・既存接点 |
| --- | --- |
| `ConfigurationService` | `validate(candidate)`, `reload(expectedRevision)`。型別の静的 decoder、同じ参照検証、正常版の原子的切替。`TemplateService.render(kind, type, id, refs)` は決定的な文書生成のみ |
| `CatalogService` | `types()`、`profiles(scope)`、`describe(id)` と `resolveCandidates(scope, agent)`。結果は認可後の projection。実効能力の保護済み根拠は期限付きで参照し、Resolver を代替しない |
| 各管理ポート | `DiscoveryTarget` は Profile 指定または未保存 Draft。`ProbeContext` は認可済み対象・期限・取消 signal・分類を持つ。アダプターは非同期・並行安全、対象と資格情報の lease を持つ。read probe が一時的に失敗しても別アカウントへ再試行しない |
| `AuthenticationActions` | 対応する型にのみ `beginLogin / checkFlow / logout` 相当を用意。他型には公式手順を案内。state change、human presence、対象の世代、短命 flow ID を検査。資格情報へのアクセスは credential adapter の限定 lease のみ |
| `InferenceProbeService` | 検査用の固定した少量の入力、費用枠、プレビュー、明示承認。通常の `diagnose` からは起動しない。推論を必要とする capability はこの操作を別途要する |

管理操作も [R5 の限定経路](../phase1-d/review-r5-r9.md)を経由する。静的検査・ローカル状態の参照・外部メタデータ照会・認証変更・課金し得る推論を分ける。設定候補が不正なら外部通信前に失敗。ネットワーク read は許可済み `models`、明示の `--refresh` または `diagnose` に限定し、profile test は個別認可を要求。models の `--offline` は Runtime 起動も外部通信も許可しない。メタデータ通信は到達先と認証を表示し、サービスの制限やログ発生の可能性を明示する。既定 read probe は 10 秒・設定上限 60 秒、結果待機の取消と外部処理停止を区別する。診断は `INVALID, UNSUPPORTED, UNVERIFIED, UNAVAILABLE, AUTH_REQUIRED, DENIED, RATE_LIMITED, TIMEOUT, CONFLICT` を共通化し、生例外やレスポンスは返さない。

## Profile 作成前を含むモデル取得

`models <profile>` は固定した type・環境・接続・登録・課金経路で照会。`models --type <type> [--connection <id>] [--environment <id>] [--account <ref>]` は未保存の `DraftTarget`。型が要求する参照を不足項目として返し、既定アカウントや URL を推測しない。公開で認証不要の catalog が確認済みなら `PUBLIC_CATALOG` として表示し、登録アカウントの利用可否は不明にする。

結果は `CatalogResult(target, source, fetchedAt, freshness, completeness, status, items, diagnostic)`。各 item にモデル ID、表示名、既定候補、選択方式、提供元の宣言、検証済み能力と範囲、許可／利用可否、型別の安全な metadata を持つ。`OK/EMPTY/UNSUPPORTED/AUTH_REQUIRED/UNAVAILABLE/UNKNOWN/PARTIAL` を区別。提供元一覧、登録の利用権、管理者許可、Profile 候補、Role 適合、直前の実効検査は別の列で表す。

[R15](review-r10-r15.md#r15-モデル取得の操作性) のとおり、有効キャッシュが無い場合は既定でも認可済み metadata を問い合わせる。`--refresh` と `--offline` は排他。

キャッシュキーは type/adapter 版、environment・接続先 fingerprint、Profile 版または draft binding、認証登録世代・Workspace、課金経路、照会 filter と可視 scope。原本を権限なく共有せず返却前に再評価。TTL 5 分、最大 30 分を便宜的な上限案とする。検索主体ごとの公開範囲を制限し、同一キーは single flight。`--refresh` は通常 TTL を飛ばすがレート制限と権限検査を通る。資格情報の同一登録内更新では必要に応じて再確認、失効・再登録・接続変更はキャッシュを無効化。取得失敗時に同一 scope の過去結果を `STALE` として表示可能だが、権限判定には使わない。

| 型 | 現行実装の再利用と公開仕様による候補 |
| --- | --- |
| Rei | 既存 `OpenAiCompatibleModelsService` と `ChatEndpointCatalog`。接続によって一覧非対応もある。OpenAI の `GET /models` は基本 metadata。[OpenAI API](https://developers.openai.com/api/reference/resources/models/methods/list) |
| Plan HTTP | 既存 `PlanClient` と `/chatgpt models`、Plan の明示登録。通常 Chat の接続選択と別。カタログを能力保証に使わない。[Plan 公開仕様](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference) |
| Codex App Server | 公開 `model/list` と `account/read`。選択した provider で取得する。Rei の現行 RPC ではモデル選択や起動検査を再利用し、専用管理取得は追加設計。SIWC で返る bundled catalog と実際の Plan 利用権は別。[App Server](https://learn.chatgpt.com/docs/app-server) · [SIWC](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server) |
| Codex CLI | 公開 CLI にモデル指定と `codex login status` がある。独立した機械可読の完全なモデル列挙は調査した CLI 公開仕様では未確認。App Server の一覧を暗黙に流用しない。[CLI](https://learn.chatgpt.com/docs/developer-commands?surface=cli) · [0.175.0](https://github.com/openai/codex/releases/tag/rust-v0.175.0) |
| Claude Code | 公開 CLI は `--model`、`claude auth status` と公式ログイン手順を持つ。CLI だけでのアカウント別の完全な機械可読一覧は未確認。既存の購読確認・隔離 cwd を維持。[CLI](https://code.claude.com/docs/en/cli-reference) · [v2.1.341](https://github.com/anthropics/claude-code/releases/tag/v2.1.341) |
| Copilot | 公開 Java SDK の `listModels`、`getAuthStatus`、セッション model。接続済み registration/Workspace に限定する。SDK 上のモデル一覧は OS や課金上限の保証ではない。Rei への導入は対象外。[v2.0.11](https://github.com/microsoft/copilot-sdk/releases/tag/v2.0.11) · [Phase 1-D](../phase1-d/copilot-backend-mapping.md) |

公開仕様は 2026-12-11 JST に確認した。CLI の公開リリースと最新ドキュメントの掲載機能が、れいで設定済みの実バイナリで一致するかは未確認。非公開 API や資格情報の読み出しで一覧を補わない。

## 認証と接続管理

`auth.method` は `plan-registration, runtime-managed, credential-ref`。`auth.ref` は管理者登録の参照で、外部表示名／メールアドレス、主体・Workspace、世代、課金経路を混同しない。Rei は既存 LLM 接続から認証を解決する。確認済みの認証なしローカルは auth を省略できる。登録 ID と接続 scope は機密性を評価した形で表示する。

| 状態／操作 | 管理時と実行への反映 |
| --- | --- |
| 認証不要／認証済み | 要否と状態を表示する。モデル・利用枠・capability は別途検証 |
| 未認証／期限切れ／再認証 | 対象 registration に対する既存手順を案内。`/chatgpt`、管理された環境参照、公式 CLI のブラウザ認証を再利用 |
| 無効／不明／一時不可／用途不適合 | 同じ UI で区分と次の確認操作を出す。曖昧な主体では派遣を拒否 |
| 同一登録内の access/refresh token 更新 | 登録と主体・Workspace・課金 scope が同じ場合のみ lease から更新。plan と承認の digest に生値を入れず、観測を再確認 |
| 主体／登録／Workspace／課金変更、ログアウト・失効 | 世代更新または無効化。旧 lease・候補/cache を失効し、新規操作を拒否。承認待ちの計画と恒常許可は再判定、Checkpoint と外部 Session の自動付替えを拒否。受付済み処理は停止・照合 |
| ログイン／ログアウト | 状態変更の権限、対象、影響する profile/稼働、ブラウザ手順と audit を示す。外部既存 CLI の資格情報を直接取得・移動・削除しない。取消は自分の flow のみ |

[OpenAI 互換モデル取得](../../../src/main/java/dev/mikoto2000/rei/core/service/OpenAiCompatibleModelsService.java) · [Plan client](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanClient.java) · [保護資格情報ストア](../../../src/main/java/dev/mikoto2000/rei/chatgpt/ProtectedCredentialStore.java) · [Doctor の能動診断](../../../src/main/java/dev/mikoto2000/rei/doctor/DoctorActiveService.java)
