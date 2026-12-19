# Phase 1-D Agent Backend SPI と Java 構成

技術推奨。Java 例は署名とデータ形状の設計。実装の package 名や値型のファイル分割は調整できる。契約として維持するのは、認可済みリクエストだけを実行し、外部の観測とホストの決定を分け、対応を確認した追加能力だけを呼ぶこと。

## 共通入口とハンドル

```java
interface AgentBackend<P extends BackendConfig> {
    BackendDescriptor<P> descriptor();
    CompletionStage<BackendRun> start(AuthorizedRequest<P> request, ObservationSink sink);
}
interface BackendRun extends AutoCloseable {
    CompletionStage<BackendReport> outcome();
    @Override void close();
}
interface ObservationSink {
    void publish(BackendObservation observation);
}
record BackendDescriptor<P extends BackendConfig>(
    BackendTypeId type, BackendRevision revision, Class<P> configType,
    Set<CapabilityKey> implementedCapabilities) {}
```

| 型／操作 | 入出力、所有・寿命・障害契約 |
| --- | --- |
| `AgentBackend` | Bean は再入可能・スレッドセーフ。Runtime プールを持つ場合は隔離単位と lease を明示。`start` に渡すのは単一試行の認可済み不変 projection と専用 sink。開始時の例外は送信確度と分けて分類し、`dispatch intent` 後は「未送信」の証明がない限り不明へ進む。同じ request の再呼出しは自動化しない。実装固有の型 `P` は外側へ公開しない |
| `BackendRun` | 試行のメモリ内ハンドル。起動契約がハンドルを返した時点の参照で、外部受付の保証は含まない。ホストの起動スコープは start 前から保持し、取消、早期終端、late close を管理する。開始前に sink が登録済みなのでハンドル返却前の通知を受けられる。`outcome` は一度確定する読み取り stage。`close` はローカル側のリスナー・ファイル・ストリーム等の解放。短時間・冪等・並行安全。停止要求を意味しない。共有プロセスはプール所有で、子ハンドルは共有クライアント全体を停止しない |
| ホスト待機 | Coordinator が stage の派生待機を期限・Run 停止と組み合わせる。購読破棄や派生 Future の取消は元 stage の取消に伝播させない。結果なしで待機が終了した場合は台帳に記録し、停止／照合は能力別の操作で実行する |
| `ObservationSink` | callback は短時間でスレッドセーフ。試行相関、型、サイズ・量を検査して bounded mailbox に渡す。非重要進捗は集約可。終端、受付、費用の重要証拠を保存できない場合は観測欠落とし、結果・usage の確定を抑止する。例外や購読終了を外部終端に昇格させない |
| `BackendReport` | 外部の終端、結果、usage、診断に関する報告。採否、検証、承認、永続 Run 状態の更新権はない。ホストが検証して Receipt を作る。[結果・イベント](result-and-event-contract.md) |

`CompletionStage` を境界に置き、Loop は Reactor の時間・購読管理をアダプター内部に残す。同期 CLI とプロセス I/O は容量制限した virtual-thread executor 等に隔離し、SDK callback と Spring Web スレッドを塞がない。ハンドル close 後の遅延結果は権限・保管期限内なら監査用に受付可能だが、失った listener からの再取得を保証しない。close の失敗は安全診断、漏れはホスト所有資源の後片付けに回す。ハンドルそのものの永続化や再接続は行わない。[BoundedToolLoop:33](../../../src/main/java/dev/mikoto2000/rei/core/chat/BoundedToolLoop.java#L33) [ExternalAgentProcessRunner:33](../../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentProcessRunner.java#L33) [PlanAppServerClient:32](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L32)

## 実行時の追加能力

```java
interface StopControl {
    CompletionStage<StopReply> requestStop(AuthorizedStop request);
}
interface ExecutionLookup {
    CompletionStage<LookupReport> lookup(AuthorizedLookup request);
}
interface ResultRetrieval {
    CompletionStage<BackendReport> retrieve(AuthorizedLookup request);
}
interface RuntimeRecovery<P extends BackendConfig> {
    CompletionStage<BackendRun> resume(
        AuthorizedResume<P> request, ObservationSink sink);
}
```

| 能力 | 所有・適用条件・戻り値 |
| --- | --- |
| `StopControl` | 生きているハンドルの scope または所有権が証明できる外部参照に対応。要求が認可され、一意の stop operation を claim した後で呼ぶ。`StopReply` は受付・拒否・到達不明と観測証拠。stop 完了は別途一致する terminal を待つ。RPC 受付失敗を終端にしない |
| `ExecutionLookup` / `ResultRetrieval` | 要求された scope、外部参照または operation key を照合し、既存状態／結果だけを読み取れる範囲。権限と必要枠を検査。`not found` は契約が証明する範囲だけ。読取り時に Runtime が保留作業を始める API は対象外 |
| `RuntimeRecovery` | 外部状態からの復元オプションが実証される場合だけ。resume 自体が処理を発行するなら新しい操作 claim、承認と残枠が必要。Local Checkpoint 復元は既存ホスト手順から開始する |
| Continuation | `start` の型付き mode に所有権確認済み外部 Session 参照を付ける。新入力・新 turn の認可と予算が必要。能力を確認してから呼ぶ。失敗時に fresh session へ暗黙切替しない |
| 冪等キー・操作キー | 能力証明に範囲、宛先、期限、同一 payload、課金・副作用への効力を明記。標準 handle メソッドを増やさない。キーだけで照会や再送を許可しない |
| 使用量照会・逐次イベント | 仮想の汎用購読 SPI を増設せず `ObservationSink` を共通に使う。usage 照会口は具体的な利用経路ができた時点で `ExecutionLookup` か別 capability に追加。能力が無ければ不明を保持 |
| ディスカバリー・認証 | Phase 1-E の管理サービス。Live の run SPI を利用せず、無認証情報でできる範囲と副作用を明示する。[引き継ぎ](next-phase-requirements.md) |

Stop は CLI のローカルプロセス限定でも実装可。stop 未対応、認可拒否、一時障害、結果不明は別の戻り値／診断。任意操作が無い実装に空のメソッドを置かない。追加契約は登録された明示ポートをホストが照合し、同一 Profile バインディングを再確認する。参照を受け取る任意ポートは要求ごとに独立した認可と期限を必要とする。Retry／U3／Reconcile の判断、予算変更、受け入れは Coordinator／Workflow の操作。


### 追加操作の型

```java
record StopReply(StopDisposition disposition, Optional<EvidenceRef> evidence) {}
enum StopDisposition { ACKNOWLEDGED, REJECTED, DELIVERY_UNKNOWN }
record LookupReport(LookupDisposition disposition, List<BackendObservation> observations) {}
enum LookupDisposition { FOUND, NOT_FOUND_IN_SCOPE, UNAVAILABLE, UNKNOWN }
sealed interface LookupTarget permits ExternalRefTarget, OperationKeyTarget {}
```

`AuthorizedStop` と `AuthorizedLookup` の host-only factory は確定済みの `AttemptId`、操作用 `OperationId`、所有者、Profile と認証登録の固定参照、`LookupTarget` または現在の handle、停止対象 scope、期限、必要な費用予約を束縛する。`AuthorizedResume` は加えて検証済み継続点／Session、predecessor、再開時に許す副作用の計画と claim を持つ。値は不変、lease の有効性は発行直前に実行時検査する。未対応は解決時に拒否し、ポートが存在する場合の `UNAVAILABLE` と区別する。

## パッケージと依存方向

| 候補 | 内容と依存 |
| --- | --- |
| `subagent` 既存入口 | `/subagent`、Tool、親経路。Profile 候補・Role を host service に渡す。ベンダー固有分岐を増やさない |
| `subagent.execution` | 計画解決、試行調整、認可検査、予算・台帳パス、Registry。既存 Run・ToolPermission・Goal／DAG 等へ接続。データは Java 値型を優先 |
| `subagent.spi` | 実行ポート、不変リクエスト、観測、明示した追加能力。SDK、Spring AI、Spring Bean、SQLite に依存しない。認可済み projection は subagent.execution の公開 final 値型を参照し、生成は同じ package のホスト内部に限定する |
| `subagent.backend.*` | `local`、`plan`、`codexapp`、`codexcli`、`claude`、将来の `copilot`。既存 class/transport を呼び、SPI へ変換。パッケージ移動は後続 |
| 既存 `goal` 等と `externalagent` 内の業務 | Orchestration、Workflow、検証、隔離と Git。必要な箇所から host の委譲入口を使う。通常 Chat／LLM は既存経路を維持 |

共通一枚型は非対応 API が増える。完全に機能ごとの SPI は利用経路の少ない認証・ディスカバリー・usage まで先取りする。必須 2 メソッドと小さい追加ポートを採用し、既存実装で具体的な利用者がいる契約だけに型を設ける。[Registry と実行要求](execution-request-design.md) · [拡張性](extensibility-assessment.md)

## 依存関係

```mermaid
flowchart TD
    O["Chat / Goal / DAG / Scheduler / Dot"] --> H["既存 Run とホストの委譲制御"]
    H --> R["Registry と認可済み計画"]
    H --> J["試行と操作 claim / 予算"]
    R --> S["SPI と限定操作 gate"]
    S --> A["Rei / Plan / Codex / Claude / Copilot の各 adapter"]
    A --> X["既存推論・SDK・プロセス"]
    A --> H
    H --> W["ホストの検証と Workflow の採否"]
```

[R5〜R9 の詳細](review-r5-r9.md)が発行・起動・観測の改訂契約。

## Phase 2〜4 Local の実効能力

Local の `local-only` は [接続先クラスの制限](../../local-delegation.md#既存接続を確認する)。サーバーの内部動作や推論データの下流転送は観測しない。Runtime 直接ファイルアクセスの提供範囲とホスト Tool の能力を別々に評価し、YAML の設定から能力を推測しない。

## Phase 5 の現行差分

固定単一操作の Plan HTTP 接続と現行の能力境界を [Phase 5 の実装記録](../implementation-progress/phase-05.md#plan-http-と現行の制約) に記録した。

## 次の Backend での共通化

外部操作の発行・観測・外部終端・採否を新 Backend の実利用箇所で比較し、共通 SPI への追加を判断する。 [判断と検証条件](../implementation-progress/review-r37-r40.md#r38)。
