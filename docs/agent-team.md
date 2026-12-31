# Agent Team の利用ガイド

Agent Team は、登録済みの v1 Agent をまとめて、選択中の Project と Session から同じ依頼を実行するための設定です。Agent は Role、Policy、許可された Profile を結び付けます。Profile の Backend とモデルは実行方法を決めます。Team にはメンバーとリーダーを記載します。

`/team` は対話 Shell で使います。初期版では各 Agent の既定 `rei` Profile を使います。初回切替、設置単位の実行許可、名前付き Local 接続の条件は、単独の手動委譲と共通です。[SubAgent 委譲の前提条件](subagent-delegation-prerequisites.md)

## 定義と登録

Rei のデータディレクトリにある `config/teams/` に、1 Team につき 1 個の UTF-8 の `.yaml` を置きます。Agent の参照先は `config/delegation/` から読み込んだ v1 定義です。先に `/subagent config reload` で Agent 定義を反映します。

| フィールド | 内容 |
| --- | --- |
| `api-version` | `rei.team/v1` |
| `id` | Team の一意な ID |
| `name`、`description` | 表示名と説明 |
| `leader` | 主担当として表示するメンバーの ID |
| `members` | 実行順で並べた 1〜16 件の `{id, agent}`。メンバー ID は Team 内で一意です |

ID は英小文字で始まる 1〜63 文字で、英小文字、数字、ハイフンを使えます。未知のフィールド、重複キー、YAML のアンカー・エイリアス、未登録の Agent、存在しないリーダーを拒否します。

[Team のサンプル](testdata/agent-team/fixture-team.yaml)と[対応する Agent 定義](testdata/agent-team/fixture-agents.yaml)は、合成コードのテスト観点と設計観点を確認する 2 人の Team です。Agent 側の `fixture-local` とモデル ID は、設置済みで許可されている名前付き Local 接続とモデルに合わせてください。サンプルの Role にツール権限はありません。

`/team init review-team fixture-tests fixture-review` でも YAML を作成できます。最初の Agent ID をリーダーとし、引数順にメンバーを作ります。同名ファイルが存在する場合は上書きしません。ファイルを編集する場合は、メンバー ID に Agent ID とは別の ID も指定できます。

```text
/subagent config reload
/team validate
/team reload
/team list
/team show fixture
/team run fixture --task "Fixture.java の境界値テストと設計上の改善点を検討してください。合成仕様は n < 0 なら 0、その他は n を返す関数です。"
```

`validate` はファイルを検査し、`reload` は検査に通った定義一式を反映します。検査に失敗した再読込では直前の有効版を保持します。Agent が削除された場合、その Agent を参照する Team は実行前検査で拒否されます。起動時も Team 定義を検査します。診断は Shell の `/team validate` で確認できます。

## 実行結果と停止

`run` は Team と Agent の版を固定し、全員の既定 Profile と実行条件を調べてから、YAML の順に 1 人ずつ実行します。各メンバーに同じタスクを渡します。リーダーも指定順で実行し、結果の主担当として表示します。進捗行には Team とメンバーの Run ID を表示し、最後の集約には採用した出力、メンバーの状態、成功数、版、Profile とモデルを含めます。根拠を要求する Role では、既存の結果検証を通った根拠が出力に含まれます。Local の証跡はメンバー Run ID で照合できます。集約結果は Shell に表示します。

Tool が必要な Role では、各メンバーの実際の呼び出しに現在の権限と承認が適用されます。Team 全体で単独委譲のモデル呼び出しとトークンの上限を共有します。呼び出し上限が 0 の場合も、メンバーごとの上限の合計が Team の上限です。期限は Team 全体で 10 分で、各 Role と Policy の個別期限も適用されます。[単独委譲の予算設定](standalone-subagent-budget.md)

実行中は Shell の Esc、または `/cancel <teamRunId>` で停止を要求できます。実行に失敗した時点で、残りのメンバーは `NOT_RUN` になります。停止・期限・有効版の変更で採用できなかった結果は集約に含めず、それまでに採用した結果は表示します。結果を確認できないメンバーは `UNKNOWN` と表示します。Team は同じ実行の中で当該メンバーを再発行しません。外部 Backend を既定に持つ Agent を含むメンバーは、既存の `/subagent plan` と本人承認、固定資料、原資、停止、証跡の条件をそのまま適用します。承認前は外部発行をせず、メンバーの Run を `APPROVAL_REQUIRED` として集約に表示します。外部の固定資料・個別承認・実行は、引き続き `/subagent plan` と `/subagent run --plan` の経路でも確認できます。

Team は担当者の構成を定義します。永続 Goal は目的と完了判定、工程管理は工程と依存関係、Waiting / Dependency は待機条件を扱います。将来の Workflow は工程の担当として Team ID を参照できます。初期版のメンバー間で出力の引き渡し、共有タスク取得、動的な編成は実行しません。
