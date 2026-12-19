# 利用シナリオ A〜J

すべて設計上の例。`local`、`personal`、`plan-example-model`、`copilot-example-model`、環境 ID と課金 ID は説明用の登録名。実際の名前は catalog と登録内容を確認して差し替える。以下は同じ登録ルートの別ファイルとして組み合わせる例で、同じ ID の追加時は既存定義を編集する。[フィールド仕様](configuration-design.md)

## A ローカル技術調査

[最小構成 YAML](configuration-design.md) の `researcher` を記述する。既存 `local` 接続を参照し、ネットワークを追加しない。自然言語で同じ技術調査を依頼する場合は `auto-select: true` と Tool の可視範囲を使う。

```text
/subagent backend models --type rei --connection local --refresh
/subagent config validate
/subagent config reload
/subagent run researcher --task "構成を調査して"
```

## B・C・D・E 同じ reviewer を外部経路で使う

```yaml
api-version: rei.delegation/v1
roles:
  - id: reviewer
    name: 設計レビュー
    system-prompt: 指定された資料に基づき問題と根拠を列挙する。
policies:
  - id: snapshot-review
    access:
      data-mode: fixed-snapshot
      paths: [docs/**]
    approval:
      external: per-run
profiles:
  - id: plan-personal
    type: plan-http
    auth: { method: plan-registration, ref: personal }
    billing-route: personal-plan
    model: { mode: explicit, id: plan-example-model }
  - id: claude-personal
    type: claude-code
    settings: { environment-ref: claude-managed }
    auth: { method: runtime-managed, ref: claude-personal }
    billing-route: claude-plan
    model: { mode: backend-default }
  - id: codex-snapshot
    type: codex-app-server
    settings: { environment-ref: codex-managed }
    auth: { method: plan-registration, ref: personal }
    billing-route: personal-plan
    model: { mode: explicit, id: plan-example-model }
  - id: copilot-personal
    type: copilot
    settings: { environment-ref: copilot-managed }
    auth: { method: runtime-managed, ref: copilot-personal }
    billing-route: copilot-plan
    model: { mode: explicit, id: copilot-example-model }
agents:
  - id: reviewer
    role: reviewer
    policy: snapshot-review
    backend:
      default: plan-personal
      allowed: [plan-personal, claude-personal, codex-snapshot, copilot-personal]
```

B。Plan 認証は既存 `/chatgpt` を使い、登録と利用可能なモデルを調べて明示 ID を設定する。送信の preview では固定内容・登録と課金を確認する。

```text
/chatgpt status
/subagent backend models --type plan-http --account personal --refresh
/subagent plan reviewer --task "設計をレビュー" --source docs/design.md
/approval show <approval-id>
/approval approve <approval-id>
/subagent run --plan <plan-id>
```

C。CLI の status を確認。完全な一覧が未対応なら `UNSUPPORTED` を表示し、検証できる既定モデル方式か、型が許可する明示 ID を使う。Codex CLI の動的 Project 参照を利用する場合は固定 snapshot と別の Policy／agent を登録し、動的公開範囲と実効 sandbox が確認できる場合に限る。

```text
/subagent backend status claude-personal --refresh
/subagent backend models claude-personal --refresh
/subagent backend diagnose claude-personal --checks connection,auth
/subagent plan reviewer --profile claude-personal --task "レビュー" --source docs/design.md
```

D。Copilot が実装済みの想定で、Profile 作成前に環境と既存登録を指定する。取得した ID を生成した YAML に入れ、静的・動的検証を別々に行う。対応が証明できない固定 Snapshot や sandbox を required とする場合は派遣を拒否する。

```text
/subagent backend status --type copilot --environment copilot-managed --account copilot-personal --refresh
/subagent backend models --type copilot --environment copilot-managed --account copilot-personal --refresh
/subagent config init profile copilot-personal --type copilot
/subagent config validate
/subagent config reload
/subagent backend diagnose copilot-personal --checks connection,auth,capabilities
/subagent plan reviewer --profile copilot-personal --task "レビュー" --source docs/design.md
```

E。Role の結果 schema は一度だけ定義する。上の reviewer では Policy が外部の固定 Snapshot だけを許可するため、Rei のローカル調査は `reviewer-local` を同じ Role で登録する。固定 Snapshot をホストが生成し、外部送信なしで同一契約に適合する Rei Profile があれば同じ agent の許可候補に追加できる。Capability が不足する候補は拒否する。

```yaml
api-version: rei.delegation/v1
agents:
  - id: reviewer-local
    role: reviewer
    policy: read-local
    backend:
      default: local-research
```

```text
/subagent run reviewer-local --task "ローカルでレビュー"
/subagent plan reviewer --profile codex-snapshot --task "限定資料をレビュー" --source docs/design.md
```

## F・G 夜間・並列

F は [night-review Policy YAML](policy-and-budget.md) と次の agent を使う。Policy の scope.agents はここで使う nightly-reviewer を指す。既存 Scheduler に Project と agent/目的を登録し、grant の版を人間が承認する。夜間は scope 内の候補だけ自動選択。失効・資料範囲外は待機または拒否。

```yaml
api-version: rei.delegation/v1
agents:
  - id: nightly-reviewer
    role: reviewer
    policy: night-review
    auto-select: true
    backend: { default: plan-personal }
```

```text
/subagent grant apply nightly-docs
/approval show <approval-id>
/approval approve <approval-id>
/subagent grant list --project rei
/subagent budget usage <goal-scope>
```

G は B・C の Profile 候補と [共有予算設定](policy-and-budget.md) を用い、許可済み親 Run の `delegateTasks` に同じ reviewer の plan/Claude を 1 件ずつ指定する。Role schema と検証は子単位、利用枠は親と共有。CLI で各子の結果を確認し、片方の合格結果で他方の不明を上書きしない。

```text
/subagent attempt show <plan-attempt> --details
/subagent attempt show <claude-attempt> --details
/subagent budget usage <run-scope>
```

## H・I 不明と設定変更

H は B・C の設定を引き続き使い、YAML を変更して旧実行をリセットしない。停止と usage を別々に照合する。重大な副作用が未確定なら `run-again` を拒否する。条件を満たすときだけ既存承認操作で例外と新計画を承認し、必要なら同じ scope に追加枠を申請する。

```text
/subagent attempt show <attempt> --details
/subagent attempt reconcile <attempt> --refresh
/subagent budget holds <account-scope>
/subagent budget exposure <account-scope>
/subagent attempt run-again <attempt>
/subagent budget add-parallel <account-scope> --limit 1 --until <instant> --reason "照合不能時の追加運用"
/approval show <approval-id>
/approval approve <approval-id>
/subagent run --plan <new-plan-id>
```

I は次の変更を既存 Profile 定義への編集として行う。定義が競合する別ファイルを追加しない。default を無効にする場合は参照側の agent も無効化するか、明示した新 default に更新して検証する。承認待ちでは新しい plan を作り直す。

```yaml
api-version: rei.delegation/v1
profiles:
  - id: copilot-personal
    enabled: false
    type: copilot
    settings: { environment-ref: copilot-managed }
    auth: { method: runtime-managed, ref: copilot-personal }
    billing-route: copilot-plan
    model: { mode: explicit, id: copilot-example-model }
```

```text
/subagent config validate
/subagent config reload --expect <old-revision>
/subagent grant revoke nightly-docs --expect <grant-revision>
/subagent attempt show <attempt> --details
```

## J 隔離実装

Role と Policy の例。`claude-personal` は説明用の既存 Profile。実効 OS 証拠が無ければ拒否する。`side-effects: explicit` でも親 Worktree への書込・commit/merge を自動許可しない。

```yaml
api-version: rei.delegation/v1
roles:
  - id: implementer
    name: 隔離実装
    system-prompt: 承認された仕様に基づき、隔離領域だけに変更案を作る。
policies:
  - id: isolated-implementation
    access:
      data-mode: isolated-workspace
      filesystem: isolated-write
      paths: [src/**]
    approval:
      external: per-run
      side-effects: explicit
agents:
  - id: implementer
    role: implementer
    policy: isolated-implementation
    backend: { default: claude-personal }
```

```text
/implementation request --spec <spec>
/implementation plan <id>
/implementation approve-run <id>
/implementation run <id>
/implementation diff <id>
/implementation test <id>
/implementation evaluate <id>
/implementation accept <id>
/implementation commit <id>
/implementation merge <id>
/implementation reconcile <id>
```

隔離 Worktree の割当と計画は Workflow 側が所有し、通常の親が裸の task だけで隔離領域を指定できない。ホストが要件、差分、テスト、独立評価、採否を確認し、commit／merge の専用承認へ進む。[隔離実装との接続](../phase1-d/existing-backend-mapping.md)
