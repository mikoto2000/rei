# Phase 6 固定 Snapshot の Codex App Server 委譲

Shell の利用者は、選んだファイルを固定し、公開内容を確認してから、一つの隔離プロセスで一つの turn を実行できる。プロセスが途中で消えても、同じ計画の再実行は拒否される。履歴は元の Project・Session の `attempt show` と `attempt reconcile` で確認できる。

## 対象 Runtime と確認の境界

| 項目 | 製品契約と証跡 |
| --- | --- |
| Windows | x86_64-pc-windows-msvc の Codex CLI 0.162.1、既存の Windows launcher と MXC。配布された exe の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。このバイナリの `app-server generate-json-schema --experimental` と、ダミー登録を使った実プロセステストで確認した。 |
| WSL | 明示設定の WSL/Linux launcher は既存の 0.154.0 契約を継承する。今回の Linux 側通信検証はプロトコル Fixture。実配布物で確認した環境は Windows x64。 |
| 起動 | 管理者が指定した launcher、隔離 home/cwd、固定の `app-server --listen stdio://`。版を probe し、起動期限と cleanup を持つ。Project のルートを Runtime の cwd に渡さない。 |
| 初期化 | JSONL の `initialize`、`initialized`、`permissionProfile/list`。バージョン・OS・許可された `rei-read` を照合する。 |
| 登録とモデル | 登録世代付き Plan provider カタログ、管理者が検証した provider principal と課金経路、実行中の `account/read` と `model/list` を照合する。専用 bearer を渡す構成で Runtime 内の別アカウントや経路上書きは拒否する。最終的に `thread/start` の応答でもモデルと provider を検査する。 |
| 制限 | `rei-read` の管理設定は root を拒否し、Runtime の最小依存と隔離ワークスペースを読み取り専用にする。Shell、ネイティブ Tool、再委譲、Tool のネットワークを制限する。スレッド応答でも `readOnly`、ネットワーク無効、承認方針、指示ソースが空であることを検査する。 |
| 停止・照合 | 接続中の `turn/interrupt` は best effort。今回のセッションは ephemeral で、終了時に home を片付ける。実装に `thread/read` のスキーマがあっても、別のプロセスから以前の thread の所有者・再取得を立証できない。再起動後の remote lookup、結果再取得、continuation は非対応。 |
| 実環境 | 実プロセステストは起動・メタデータ・thread の隔離・期限終了を検証する。実アカウントのモデル利用権、外部での推論、請求、課金停止は未検証。既定は無効。 |

公式の入口は [Codex App Server](https://developers.openai.com/codex/app-server)。再現時は実際の配布物から生成した同版の `v2/GetAccountResponse.json`、`ModelListResponse.json`、`ThreadStartResponse.json`、`TurnStartResponse.json` と通知スキーマを使う。

## 設定と操作

以下は製品 E2E が読み込む v1 の構成例。Rei データディレクトリ下の `config/delegation/` に置く。登録名・モデル・経路は Fixture の値なので、実環境では自分の対応する値へ差し替える。

```yaml
api-version: rei.delegation/v1
roles:
  - id: inspect
    name: Inspect
    system-prompt: Review sources
profiles:
  - id: personal
    type: codex-app-server
    settings: {environment-ref: fixture}
    auth: {method: plan-registration, ref: default}
    billing-route: fixture-plan
    model: {mode: explicit, id: allowed}
policies:
  - id: docs
    access: {data-mode: fixed-snapshot, paths: [docs/**]}
    approval: {external: per-run}
agents:
  - id: inspect
    role: inspect
    policy: docs
    backend: {default: personal}
```

管理者設定では `rei.chatgpt-plan.enabled` を有効にし、`allowed-roles` に対象 Role を含める。`rei.chatgpt-plan.app-server` の `enabled`、`execution-mode`、`executable`、隔離用 `runtime-directory` は既存の起動設定を使う。認証は既存の正規登録を使用する。次のインストール単位の設定はテンプレートであり、値は運用者が検証したものを使う。

```yaml
rei:
  delegation:
    app-server-rollout:
      environments:
        - id: fixture
          installation-ref: codex-windows-x64
          launcher-authority: "${REI_VERIFIED_LAUNCHER_AUTHORITY}"
          platform: windows
          version: 0.162.1
          account: default
          registration: "${REI_VERIFIED_REGISTRATION}"
          provider-scope: "${REI_VERIFIED_PROVIDER_SCOPE}"
          billing-route: fixture-plan
          model: allowed
          evidence-sha256: "${REI_VERIFIED_EVIDENCE_SHA256}"
```

`backend status` で期待する版と launcher の設定指紋を取得できる。この指紋は起動設定を識別する。配布物の真正性・課金経路・実効隔離は独立して確認し、その記録のハッシュを `evidence-sha256` に設定する。新規導入に由来するデータ領域、旧経路で使用した履歴のない課金主体、復元対象の DB から独立した資格情報ディレクトリの発行証跡という R33 の条件を満たす環境だけが `activate` に進める。

```text
/subagent backends
/subagent backend models --type codex-app-server --environment fixture --account default --refresh
/subagent config init profile personal --type codex-app-server --account default
/subagent config validate
/subagent config reload
/subagent backend status personal
/subagent backend models personal --offline
/subagent backend route activate personal
/subagent plan inspect --task "仕様を確認" --source docs/a.md --expected-result '{"checked":true}' --format json
/subagent attempt disclosure <plan> --source source-1 --format json
/approval approve <approval>
/subagent run --plan <plan> --format json
/subagent attempt show <plan> --format json
/subagent budget usage <plan>
/subagent budget exposure <plan>
/subagent attempt stop <plan>
/subagent attempt reconcile <plan> --format json
/subagent backend route suspend personal
```

`config init` が返すひな形は無効状態で始まる。Profile 作成前のモデル照会にはインストール単位の登録を使う。カタログの `PLAN_PROVIDER_…` は provider による可視性を表す。RPC handshake と Runtime カタログは、正規承認と操作 claim を得て起動したプロセスで別に確認する。固定資料は承認後に元ファイルを編集しても置き換わらない。

Role が Tool を要求する構成は、CLI の `config validate` で `APP_SERVER_TOOLS_UNSUPPORTED` を返す。未承認の Runtime 内 Tool 要求も拒否する。起動を試みた後は、実行結果が未確定なら終了コード 6 と `OUTCOME_UNKNOWN` を返す。その場で分かった原因は JSON の `data.reason` に表示する。例は `RUNTIME_UNAVAILABLE`、`RUNTIME_VERSION_MISMATCH`、`HANDSHAKE_FAILED`、`AUTHENTICATION_UNVERIFIED`、`MODEL_UNAVAILABLE`。再起動後の判断には台帳に保存済みの発行段階と受領情報を使う。

一回の承認で許す範囲は、対象登録の単一ホスト、一つの Attempt、一つの新規 thread と turn、Tool なしの固定資料まで。内部モデル呼び出し数・外部同時数・課金額の厳密上限、恒常許可、親 Run の自動選択は拒否する。手動の独立実行は既存の Standalone 予約・共通曝露台帳を通る。Goal や親の既存予約から別の自動経路を作らない。

## 停止と障害時の読み方

| 台帳に残る事実 | 運用上の意味 |
| --- | --- |
| `LAUNCH` | 永続 claim と起動意図がある。起動結果・送信の成否は別に確認する。 |
| `THREAD_INTENT` / `THREAD` | thread 作成を発行できる地点を通過した、または検証済みの ID を受領した。 |
| `TURN_INTENT` / `TURN` | turn の発行意図、または受領済み turn がある。応答がなくても送信済みの可能性がある。 |
| `terminalStatus`、`finalItem`、`observedTokens` | 当該プロセス・thread・turn で確認した通知。使用量は累積最大値。未観測値は不明のまま残る。ホストの採用結果は `operations[].adopted` で確認する。 |
| `UNKNOWN` | 一つ以上の操作が未確定。ホストの停止、Runtime の終了、提供元の課金停止は別々に扱う。停止後の遅延結果で採用フェンスを解除しない。 |
| `reconcile` | 保存済みの証拠と lease 期限を読む。新規 turn の発行はない。保持枠の手動解放は完了証拠や使用量の補完にならない。 |

沈静化には `route suspend` を使う。再有効化で新しい承認世代が始まる。`route rollback` は対象が停止または採用済みで、未確定の外部操作がなくなった時点で旧レーンへ返す。再実行は元の turn の継続ではなく、既存 U3 手順による追加枠と別承認を要する。App Server の追加予算の単位は `attempts`。料金や内部呼び出し数の証明には使えない。

| 予算・曝露 | 管理コマンドの解釈 |
| --- | --- |
| 発行前に強制する上限 | 承認ごとに Attempt 1、Runtime 1、新規 thread 1・turn 1、Tool 0。管理者・Role・Policy・準備済み承認・計画残時間の最短で打ち切る。実行中の `attempt show` で `runtime.hostDeadline` を確認できる。[期限の設定例と停止時の扱い](review-r37-r40.md#r39)。 |
| 報告できる値 | `runtimeOperationsClaimed` は claim 済み操作数。`observedTokenSubtotal` は同じ turn 内の累積通知の最大値を示す。終端前の小計も確認できる。`unknownUsage` と `unconfirmedExternal` は別々に残る。 |
| 強制できない上限 | 内部の推論回数、提供元での実行時間・同時数・料金。厳密な呼び出し数・トークン数を設定した Standalone 枠では、有効な上限を尊重してこの Backend の実行を拒否する。 |
| 復旧 | `budget holds <plan>` で拘束を確認する。既存 U3 の追加枠と採否手順は [Phase 5 の利用例](phase-05-product.md#利用例) に従い、App の回数指定は `--unit attempts --limit 1` を使う。 |

[共通化と後続への引き継ぎ](phase-06-backend-sharing.md) · [検証記録](phase-06-verification.md)
