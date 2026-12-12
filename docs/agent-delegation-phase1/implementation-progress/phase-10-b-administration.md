# 10-B　Copilot 登録とモデル管理

管理者が Runtime 配置、GitHub 主体、課金先を登録し、利用者は v1 YAML で参照を選ぶ。初期値は `rei.delegation.copilot.enabled=false`。通常チャットの接続・モデル選択や `/chatgpt` の認証登録と独立している。

## 管理者の登録例

次は Windows x64 の Spring Boot 設定例。`fixture`、`fixture-model`、`fixture-payer` は製品 E2E で使う識別子であり、実アカウントを示さない。実環境に適用する場合は実在する登録とレビュー済みの値に置き換える。資格情報・証拠ファイル・管理者設定は利用者の委譲 YAML の外に置く。

```yaml
rei:
  delegation:
    copilot:
      enabled: true
      allowed-roles: [inspect]
      witness-directory: C:/ReiOperator/copilot-witness
      installations:
        - id: local
          distribution-sha256: 906f1296d2270979fbdd31ddbb2c98f128495202fc66febf9258725f4b0169d3
          runtime:
            directory: C:/ReiOperator/copilot/2.0.12/native/win32-x64
            classifier: win32-x64
            version: "1.0.125"
            tree-sha256: bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce
      accounts:
        - id: default
          credential-file: C:/ReiOperator/secrets/copilot-token
          credential-sha256: <資格情報ファイルの小文字SHA-256>
          generation: first-registration
          principal: fixture
          billing-owner: fixture-payer
      environments:
        - id: fixture
          install-ref: local
          account: default
          billing-route: fixture-plan
          metadata-allowed: true
          models: [fixture-model]
```

この段階で許可する外部操作は、明示した環境の認証主体確認とモデル一覧取得。推論には下記の追加証拠が必要。`witness-directory` は storage DB と独立した、管理者が管理する絶対パス。ChatGPT Plan も有効な配備では既存の独立 witness を共有する。

資格情報登録はリンクを含まない正規パス、所有者のみの POSIX 権限または所有者・SYSTEM・Administrators に限った Windows ACL を要求する。SHA-256 の対象は改行を含む元のバイト列。長さ・形式・hash を検証して公式 SDK に明示的に渡す。SDK は所有する Runtime の専用環境変数 `COPILOT_SDK_AUTH_TOKEN` に渡す。アカウント名、認証世代、資格情報 digest が異なる場合は旧計画を失効させる。同じ課金主体の別名は同じ曝露スコープを使う。SDK の既存ログイン利用、ブラウザ OAuth の開始、Enterprise Server の独自ホスト、BYOK は今回の経路の対象外。

## v1 YAML と CLI

```yaml
api-version: rei.delegation/v1
roles: [{id: inspect, name: Inspect, system-prompt: Review sources}]
profiles:
  - id: personal
    type: copilot
    settings: {environment-ref: fixture}
    auth: {method: credential-ref, ref: default}
    billing-route: fixture-plan
    model: {mode: explicit, id: fixture-model}
policies:
  - id: docs
    access: {data-mode: fixed-snapshot, paths: [docs/**]}
    approval: {external: per-run}
agents: [{id: inspect, role: inspect, policy: docs, backend: {default: personal}}]
```

```text
/subagent backends
/subagent config init profile personal --type copilot --account default
/subagent backend models --type copilot --environment fixture --account default --offline
/subagent backend models --type copilot --environment fixture --account default --refresh
/subagent config validate
/subagent config reload
/subagent profiles
/subagent backend status personal
/subagent backend models personal --offline
```

`config init` は無効なひな形を標準出力へ書く。設定ファイルへの配置後、`validate` と `reload` を行う。一覧・診断・ひな形・検証・reload・offline は推論や Runtime 起動を伴わない。`authentication=REGISTERED` はローカル登録の状態。`status` の `sdkVersion` と `expectedRuntimeVersion`はホストが要求する版を表す。起動時に実測値を照合する。`billingVerification` と `dispatch` を別々に表示する。

`models` は新鮮なキャッシュがあればそれを返す。キャッシュはプロセス内、TTL 5 分。通常取得のキャッシュミスと `--refresh` は `metadata-allowed` を要求し、所有する一時 Runtime を起動し `getAuthStatus()` の host・login、`listModels()` を照合する。推論 Session を作成しない。`--offline` は未取得を `UNVERIFIED`、期限切れを stale として返し、失効登録の古い一覧は使用できない。起動・課金の証拠は再取得と別に評価する。同時更新には世代を付け、古い応答から失効した一覧を復活させない。

## 登録の変更

資格情報が失効したら該当経路を `/subagent backend route suspend personal` で停止し、`attempt show` と `budget exposure` で残存する外部実行を確認する。事前にローテーションできる場合は、旧登録のまま先に suspend する。新しい credential-file・digest・generation と当該世代の運用証拠を管理者設定に反映し、Spring Boot の設定を読み直すため Rei を再起動する。`/subagent config reload` の対象は v1 委譲ファイル。再起動後はモデルを再取得し、新しい登録を有効化して、新規計画を正規の承認に通す。

## 利用権・課金と証拠

Copilot 利用権、モデルへのアクセス、組織ポリシー・予算、請求主体を運用担当者が実際の契約単位で確認する。AI credits 等の適用はプランや条件に依存する。モデル一覧や token 数からドル額・残高・Premium Request 消費量は導けない。`assistant.usage` で観測した料金関連値の取り扱いは [10-C](phase-10-c-fixed-snapshot.md) に記載した。[GitHub の請求体系](https://docs.github.com/en/billing/concepts/product-billing/github-copilot-licenses)

有効化する環境に `activation-evidence`（絶対パス）と `activation-evidence-sha256`（管理者が配備した JSON 全体の小文字 SHA-256）を追加する。証拠を取得した対象ごとに下表のフィールドを用意する。ファイル上限は 32 KiB。fixture の証拠は実配備では使用できない。

| JSON フィールド | 記録内容 |
| --- | --- |
| `binding` | 登録値と完全一致するオブジェクト。`environment`、`model`、`account`、`generation`、`credentialSha256`、`principal`、`billingOwner`、`billingRoute`、`installRef`、`distributionSha256`、`treeSha256`、`installDirectory`（その OS の `Path.toString()`）、`classifier`、`runtimeVersion`、`sdkVersion`。 |
| `expires` / `reportSha256` | 将来の UTC Instant と、運用担当者が保存した検証報告の SHA-256。アプリは形式と証拠の pin を検査する。報告の内容や署名を自動で監査する機能はない。 |
| `verified` | 報告で実証した各項目を真偽値で記録する。必要項目は `managed-read-only-install`、`isolated-home-and-cwd`、`tool-free`、`fixed-context-only`、`single-provider-issue`、`no-model-fallback`、`copilot-entitlement`、`model-entitlement`、`billing-owner`、`network-isolation`、`runtime-crash-recovery`、`billing-lineage`。 |

証拠の期限切れ、資格情報やインストール先の変更、未登録モデル、登録主体不一致は推論を閉じる。対象環境の読み取り専用化、プロセス隔離、Provider 側の発行回数、請求経路を本作業で検証していないため、**実環境は NOT READY**。

[課金主体名を変える前の照合と移行条件](review-r41-r45.md#r43)。
