# Phase 1-A 基本ドメインモデル

## 推奨する概念と所有者

| 概念 | 定義・所有者・寿命 | 現行対応 |
| --- | --- | --- |
| SubAgent | 利用者に見える委譲先定義。Role 参照、既定または候補 Profile、Policy 参照。有効版を管理者が登録し、親や人間が許可範囲から選ぶ | `SubAgentRegistry` と委譲 Tool、外部入口を収束 |
| Role | 管理者が版管理するタスク契約。ID・名前・説明・指示、必須／任意能力、Tool 要求、成果型・schema・証拠・意味検証・完了条件、実行の上限要求 | `SubAgentDefinition` |
| Agent Runtime | 推論と Tool を組み合わせて実行するハーネス。ホストまたは外部提供元が管理 | Rei、Codex App Server / CLI、Claude CLI。Plan HTTP は推論経路 |
| Agent Backend | Runtime をホストへ接続し、dispatch・観測・証拠の変換を担うアダプター。実装版を管理者が管理し、実行ハンドルは試行に属す | `SubAgentRunner` の Local 部分、`PlanInference` の利用部、各 executor |
| Backend Profile | 管理者が版管理する具体的な Runtime、実行環境、認証参照、推論接続・モデル選択方式。候補選択後に計画へ固定 | LLM 接続、Plan 設定、CLI 設定のうち宛先・実行構成 |
| LLM Provider / Model | Provider は推論接続・要求を管理。Model は要求 ID／既定選択／外部管理と観測値を区別する値。Provider 内 ID を全接続で一意と扱わない | `LlmModelProvider`、`RunLlmConnection`、応答 metadata |
| Policy / Capability | Policy は管理者・人間・入口が持つ許可と制限。Capability は Runtime・モデル・環境の適合性に関する有効期限つきの情報。実効値は計画作成時に評価 | `ToolPermissionGuard`、役割制約、LLM 宣言、各 transport gate |
| Workflow | ホストが所有する手順と受け入れ条件。委譲結果を組み合わせ、業務副作用を発行する。テンプレートと実行 ID を区別 | DAG、レビュー、隔離 Worktree と評価・merge |
| Task / Delegation | Task は依頼内容・完了条件の値。Delegation はその課題を委譲したホスト所有の論理記録で、親・所有範囲・試行履歴を持つ。独立した Task 台帳は既存 Goal / Task Manager と重複するため導入前提にしない | 子への要求、durable 子、外部レビュー／実装の要求 |
| Run / Execution Attempt | Run は既存ホスト側の可視実行単位。Attempt は具体的な計画で派遣された責任・監査の単位。論理委譲は複数試行を持てる。各試行は親 Run を記録し、必要な既存追跡経路で子 Run に結ぶ | `RunRegistry`、各実行 ID と子 Run。ID の統合生成は不要 |
| External Session / Checkpoint | 外部 Session は opaque な backend・登録・環境スコープ付き参照。Checkpoint はホストまたは backend の検証可能な保存境界を指す別の記録 | CLI セッション ID、RPC thread/turn と durable 子・通常 Checkpoint |
| Execution Plan / Approval | 計画は試行前に凍結する権限・入力・期待値。承認は用途・所有者・計画 fingerprint・期限に束縛する決定 | Plan 送信承認、実装仕様 hash、Tool 承認、接続固定 |
| Result / Receipt / Evidence | Result は未信頼の回答や成果参照。Receipt は何を観測・送信・記録したかをホストが提示する受領記録。Evidence はソース・対応 ID・時刻・観測範囲・内容 hash を持つ根拠 | `SubAgentResult`、Plan Receipt、外部レビュー・隔離 receipt |
| Validation / Acceptance | Validation は結果の形式・根拠・完了条件をホストで評価する処理と判定。Acceptance は Workflow が特定の検証済み成果に下す業務判断。merge は独立した副作用 | `SubAgentResultValidator`、`SubAgentEvidence`、`ImplementationRequestService` の評価 |

[SubAgentDefinition:28](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDefinition.java#L28) [LlmModelProvider:17](../../src/main/java/dev/mikoto2000/rei/llm/LlmModelProvider.java#L17) [RunLlmConnection:6](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnection.java#L6) [RunRegistry:21](../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java#L21) [SubAgentResultValidator:11](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentResultValidator.java#L11) [IsolatedImplementationService:52](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L52)

## 現行 YAML からの責務配分

| 現行項目 | 推奨する所有者 |
| --- | --- |
| `id/name/description/systemPrompt` | Role。登録済み SubAgent の ID と Role ID は必要な場合だけ別表示 |
| `tools/evidenceTools/requiredToolCalls` | Role の要求と証拠要件、Policy の実行許可、Backend の実装を照合 |
| `resultSchema/semanticValidation` | Role の結果契約。検証器はホスト。業務上の独立評価は Workflow |
| `model`、account、endpoint、起動方式、環境 | Backend Profile。Rei 型は LLM 接続参照、外部型は Runtime 管理・明示モデル・既定許可等。該当する項目だけを持つ |
| `maxSteps/timeout/maxRepairs` | Role に必要上限、Workflow に期限配分、Policy に強制上限、Backend に計量可能性。異なる単位は標準化しても換算しない |
| `inheritApprovals` | Policy。親の承認を狭い範囲で消費できる条件として定義 |

登録済み SubAgent が通常の利用者向け選択単位。Role を一度定義し、登録側で Role に対する既定 Profile と許可候補を持てる。同じ Role の複製は不要。人間・親の指定はその候補と現在の Policy の積集合に絞る。選択方式やアカウント差は構成の解決で扱う。詳細な優先順と YAML は Phase 1-E。実行受付は現在の所有者と候補を検査し、計画を固定する。リロードは次の選択に反映する。実行中の計画は保持し、失効や現行 Policy の縮小は以降の操作を停止できる。待機後も元の計画・認証登録・承認を再検証し、変更を取り込む場合は新計画で承認を求める。通常チャットの `/resume` は従来の接続・進捗照合を引き続き所有する。[認可](authorization-and-policy.md) · [復旧](execution-recovery.md)
