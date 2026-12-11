# Phase 1-E 設定形式・配置・読み込み

技術推奨の v1 仕様案。四つの概念を独立した ID で参照する。同じ文書構造で一つの YAML に同居でき、別ファイルへの分割も同じ規則で扱う。`application.yaml` は既存接続・認証・管理者の上限を担当。全概念の個別ディレクトリ化はファイル数が増え、簡易インライン形式との併設は検証規則が二重化するため、単一形式を採用する。

## 配置・読み込み境界

- 管理された `REI_DATA_DIR/config/delegation/*.yaml` の直下だけを対象にする。ファイル名は文書の整理用。ID は種別内で全登録ファイルを通して一意。schema は同ルートの `schemas/` 内の通常ファイルへの相対参照、または同梱の固定 ID。外部 URL、絶対パス、補間、任意 Java class、任意コマンド、YAML のタグ・alias・merge key・複数文書は禁止。パスの各成分を検査し symlink／junction／reparse point、外部実体、読み取り中の差し替えを拒否する。
- 認証値は既存保護ストア、管理者が登録した環境／credential 参照、ベンダー自身の認証に残す。YAML は登録名・方式・非秘密の課金経路 ID のみ。CLI 実行体や SDK 内 Runtime は管理者の起動構成で登録した environment ID を選ぶ。Project 設定は v1 で定義レジストリの入力にしない。同梱サンプルは生成元としてのみ提供する。
- 管理者上限・入口・Project・Policy・SubAgent・要求の積集合。設定ファイルに競合した定義があれば優先順位で上書きせず拒否する。明示的な失効は設定とは別の管理サービスから適用する。既定参照先の無効化は、参照元を同じ reload 候補で無効化または変更する。許可候補に残った無効 Profile は候補表示に理由を付け、解決では拒否する。
- `api-version: rei.delegation/v1` が必須。トップの `roles/profiles/policies/agents` は省略時空配列で、少なくとも一つの定義が必要。型は厳密。各定義の `enabled` は省略時 `true`。ID は `[a-z][a-z0-9-]{0,62}`、参照も同型、集合内重複を拒否。ファイル 256 KiB、深さ 16、ディレクトリ最大 256 ファイル、各定義全体計 500、候補／tool／能力リスト各 32、prompt UTF-8 32 KiB、schema 256 KiB を上限案とする。重複キー、未知項目、参照欠落、無効定義を既定として有効にする構成、未対応 schema 版は診断付き拒否。
- `api-version` は schema 版、定義の revision は検証済み正規化内容の digest。平文の認証値や raw YAML は監査へ出さない。将来版は明示された reader だけで解釈する。エラーは `code, file, line, column, field, safeHint`。静的で確認できない能力は `UNVERIFIED` として保存できるが、実行時の必須判定を通さない。

## v1 のフィールド

`limits`、`access`、`budget` のサブ項目は [Policy と予算](policy-and-budget.md) を参照。次表で「必須」のない項目は省略可能。

| 定義 | フィールド、型、既定値 |
| --- | --- |
| Role | `id/name/system-prompt` は必須の文字列、`description` は文字列（既定空）。`requires/optional-capabilities` は能力 ID 配列、`tools` はホスト登録名の配列、いずれも既定空。`result` は `{ format: envelope-json | text, schema-ref?, evidence-tools?, required-tool-calls?, semantic-validation?, completion? }`。format 既定 envelope-json、schema-ref は envelope-json 専用、証跡配列は空、意味検証は false、completion は文字列。`limits: { timeout?, max-steps?, max-repairs? }` は予算を広げず、max-repairs 既定 0・範囲 0〜3。Tool 要求は操作許可にならない |
| Backend Profile | `id/type` は必須。type は `rei, plan-http, codex-app-server, codex-cli, claude-code, copilot`、インストール済みの型のみ有効。`settings` は型別の閉じた mapping。`model: { mode: explicit | backend-default | runtime-auto, id?, allowed-ids? }` 必須。id は explicit のみ必須、allowed-ids は選択をさらに狭める。`auth: { method, ref }` は型で要求される場合に必須。`billing-route` は管理者登録 ID、Rei 接続から確定できるときは省略可。`limits.connect-timeout` 既定 10s、最大 60s |
| Policy | `id` 必須、`scope`・`access`・`budget`・`limits`・`approval`・`standing-grants` は型付き mapping／配列。省略の外部公開・書込・Shell・再委譲は拒否。`tool-policy-ref` は既存 Tool Policy 参照。`scope` に主体、Project、Role、SubAgent、Profile、登録、モデル方式、課金、目的を宣言可能 |
| SubAgent | `id/role/policy/backend.default` は必須。`backend.allowed` は省略時 default のみ、指定なら default を含む一意集合。`backend.allow-model-override` は既定 false。`auto-select` は既定 false（人間が実行できる既定 Role 選択と別）。`limits` は上限を狭める。実効能力一覧は実行環境から計算し、YAML に申告で書かない |

`settings` の型別 v1 項目は、`rei` が `connection-ref` 必須、既存 `rei.llm.features.chat.endpoints` または管理された用途接続の参照。Plan HTTP は `plan-http` として `settings` 省略可、Plan 登録参照必須で通常 Chat の Plan profile と区別。App Server／Codex CLI／Claude／Copilot は `settings.environment-ref` 必須、認証方式と登録・課金経路は対応する環境で検証する。認証方式の列挙は [認証仕様](management-and-discovery.md)。[R10](review-r10-r15.md#r10-登録の起点と利用開始) の管理者登録と有効化手順を併用する。Profile の接続 timeout は外部処理／費用の上限を意味しない。

| 既存 SubAgentDefinition | 移動先 |
| --- | --- |
| id/name/description/systemPrompt | Role と登録済み SubAgent の参照 |
| model | Backend Profile `model`。LLM の接続情報を複製しない |
| requestedTools | Role `tools` ＋既存 Tool Policy の権限検査 |
| maxSteps/timeout/maxRepairs | Role の `limits` と Policy・SubAgent・親の上下限 |
| resultSchema/evidenceTools/requiredToolCalls/semanticValidation | Role `result` と既存 validator |
| inheritApprovals | Policy の子 Tool 継承可否。親の承認範囲を一回だけ消費 |
| source | 読み込み metadata。利用者 YAML へ絶対パスを保存しない |

[現行 YAML loader](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDefinitionLoader.java) · [現行 Role 型](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDefinition.java) · [接続 catalog](../../../src/main/java/dev/mikoto2000/rei/llm/ChatEndpointCatalog.java)

## 最小構成 YAML

```yaml
api-version: rei.delegation/v1
roles:
  - id: researcher
    name: 技術調査
    system-prompt: 根拠のある調査結果をまとめる。
    tools: [readMultiFile]
profiles:
  - id: local-research
    type: rei
    settings:
      connection-ref: local
    model:
      mode: backend-default
policies:
  - id: read-local
    access:
      data-mode: local-only
      tool-allow: [readMultiFile]
agents:
  - id: researcher
    role: researcher
    policy: read-local
    auto-select: true
    backend:
      default: local-research
```

`local` は既存のローカル接続登録の例。`local-only` はホストで確認できる非外部送信の経路にしか適用できない。グローバルに既定の上限・Tool Policy を別途適用する。

## 静的検証・切替・失効

詳細な reload 診断と独立 deny は [R12](review-r10-r15.md#r12-yaml-失敗と即時停止) を参照。

1. 起動時に安全な読取から構文・型・全参照・仮名を検証し、全候補の snapshot を生成。初回に候補が壊れていれば委譲管理面だけを無効化して診断を返し、通常チャットを維持する。
2. `validate` は外部通信・Runtime 起動なし。`diagnose` は選択した runtime/version、認証、モデル一覧や capability の検査。`test` は別の明示操作で推論を実行する。未確定の能力は不明。ひとまとめの検証操作から暗黙に課金通信を行わない。
3. `reload` は候補全体が通ったときだけ比較更新で切替。フォルダの書込が途中なら拒否し、直前の正常版を保持。Runtime 更新、明示的な無効化・失効は別の資格・権限判定でも評価する。Policy の縮小・登録失効・恒常許可取消は最後に読めた YAML を根拠に迂回しない。
4. 実行中は元計画を維持し、次の外部操作で実効許可・登録・期限を照合。承認待ちは固定版が引き続き有効なら同一計画を再検査し、変更版を採る場合は新計画へ。失効受付済みの外部試行は停止／照合を行う。[Phase 1-D の発行契約](../phase1-d/review-r5-r9.md)

## Phase 2〜4 見直し

`access.filesystem` は Runtime 側の直接アクセス。`none` はホストの Tool 権限とは独立し、`read` を宣言しても Local がその機能を持つとは判定しない。Local 接続の判定と v1 CLI 診断は [実装レビュー](../implementation-progress/review-r19-r24.md) を参照。
