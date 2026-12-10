# v1 設定で Rei Local SubAgent を使う

従来 Shell の `/subagent` から操作します。軽量 CLI は `--mode=legacy-shell` で従来 Shell を起動できます。Web API、Native Client、軽量 CLI のリモート管理は従来の定義を扱います。

## 既存接続を確認する

既存の `rei.llm.features.chat.endpoints` の登録名を使います。Local の実行対象は、利用者・管理者がローカルで動作することを確認した、認証なしの名前付き loopback 接続です。次の設定は既存 `endpoints` 配下の `local` の例です。管理済みの LLM が実際に待機するアドレスとポート、モデル、対応能力を指定してください。通常チャットの `active` は変更不要です。

```yaml
local:
  base-url: http://127.0.0.1:8080/v1
  model: your-configured-model
  authentication: none
  server-capabilities:
    chat-completions: supported
    streaming: supported
    function-calling: supported
```

```text
/subagent backend models --type rei --connection local
/subagent backend models --type rei --connection local --offline
```

`models` は有効なキャッシュを優先し、無ければ対象接続のメタデータを取得します。`--refresh` は再取得、`--offline` は保存済みキャッシュのみ。キャッシュなしは `UNVERIFIED`、取得できた空リストは `EMPTY`、取得失敗は `UNAVAILABLE` です。モデル名の一覧と実行能力は独立です。

## 設定を配置する

[同梱 3 Role の移行例](../config/delegation/local-review.yaml) を `REI_DATA_DIR/config/delegation/` にコピーし、`connection-ref` を実環境の登録名に合わせます。YAML は `api-version: rei.delegation/v1` と `roles`、`profiles`、`policies`、`agents` を使います。複数ファイルに分ける場合は種別ごとの ID と参照を揃えてください。Role の既定結果は JSON envelope。配布例の読み取り Policy では、researcher に定義されているウェブ検索・Knowledge Base の Tool は提示されません。

```text
/subagent config init role my-role
/subagent config init profile local-review --type rei --connection local
/subagent config init policy read-local
/subagent config init agent my-reviewer
/subagent config validate
/subagent config reload --format json
/subagent backend status local-review
/subagent list
/subagent show reviewer
```

ひな形は標準出力に表示する無効状態の定義です。参照や能力を確認してから有効化してください。`config validate` と補完は Runtime を起動しません。不正な reload ではエラーの診断と有効な旧 revision を返します。悪化した設定を直す間、独立して特定 Profile を停止できます。

```text
/subagent config disable-profile local-review
/subagent config enable-profile local-review
```

この設定とは独立した停止は再起動後も有効です。有効化後に設定が無効だったり能力が不足していたりする場合、実行は拒否されます。

## 計画を確認して実行する

対象 Project と Session を [Shell で選択](shell-session-commands.md) してから、同じ agent を plan と run に渡します。run がその時点の設定から固定した計画、Run ID、実行状態、観測モデル、JSON envelope のタスク状態を結果に含めます。実行成功と成果受領は個別に判定します。

```text
/subagent plan reviewer --task "docs/ の設計文書をレビューする" --format json
/subagent run reviewer --task "docs/ の設計文書をレビューする" --format json
```

許可 Profile は `--profile` で指定できます。モデルの上書きは `allow-model-override` と `allowed-ids` の両方で許可した場合だけです。新設定の登録 ID がローカル手動入口に存在する場合、既存 runner には新経路から 1 回だけ到達します。通常チャットの `/resume` は既存の操作です。

対象機能と未導入の拡張は [Phase 4 の検証記録](agent-delegation-phase1/implementation-progress/phase-04.md) を参照してください。
