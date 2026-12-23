# SubAgent

> **Phase 9 の変更**　旧 `/subagent init` と旧定義からの実行は終了しました。旧定義の照会・検査は利用できます。新規設定は `/subagent config init` を使います。 以下の旧操作は履歴です。現行の範囲と前提は[共通委譲の手順](agent-delegation-phase1/implementation-progress/phase-09-direct-operations.md)を参照してください。

SubAgent は、目的・独立コンテキスト・制限された Tool 権限を持つ一時的な実行環境です。
親「れい」は `delegateTask` で処理を委譲し、型付きの最終結果だけを受け取ります。
例えば「researcher に調べさせて」「reviewer にこのコードをレビューさせて」と依頼できます。
実際に委譲するかどうかは親 LLM が Tool を選択して決定します。

「この設計を多角的に検証して」のように依頼すると、組み込みのシステムプロンプトは、結論を左右する主張を複数の観点から確認するよう親に指示します。例えば、`reviewer` に実装との整合性と反例を別々に調べさせ、親が根拠を突き合わせます。適切なロールと `delegateTasks` が利用できれば、観点ごとに並列で依頼します。利用できる資料からの直接確認も行い、結論と根拠、残った不一致や未検証の点を報告します。

## 配置と追加

既定は `<rei-data-dir>/config/subagents/`。Windows の既定データディレクトリは
`%LOCALAPPDATA%/Rei`、`REI_DATA_DIR` で変更できます。
プロジェクト切替によって定義や権限が変わらない、既存のグローバル設定と同じ方式です。
外部 `config.yaml` で `rei.subagents.directory` に絶対パスを指定することもできます。
相対パスは起動時の作業ディレクトリを基準に一度解決します。

リポジトリの [researcher](../config/subagents/researcher.yaml) と
[reviewer](../config/subagents/reviewer.yaml)、[document-editor](../config/subagents/document-editor.yaml) を上記ディレクトリにコピーして利用してください。
サンプルを自動インストールしてユーザー設定を書き換えることはありません。
開発時は `rei.subagents.directory=config/subagents` でも利用できます。
文書・Mermaid/PlantUMLの編集案から保存差分・明示適用へ進める手順は [document-draft-agent.md](document-draft-agent.md) を参照してください。

```text
/subagent init java-expert
# 表示された YAML を編集
/subagent validate <file>
/subagent reload
/subagent list
/subagent show java-expert
```

`init` は ID を検証し、既存ファイルを上書きしません。生成後の編集と reload は明示的に行います。
同梱 reviewer と `/subagent init reviewer` の総期限は `30m` です。他の ID の初期値は `120s` です。
既存の reviewer 定義は自動更新されないため、その YAML の `timeout` を変更して `/subagent reload` してください。
ChatGPT 委譲では `rei.chatgpt-plan.execution.timeout` とロールの `timeout` の短い方が、
自動分割した全グループを通した総期限になります。30分のレビューでは両方を `30m` に揃えてください。
`/subagent` 単体は `list` と同じです。`show` は定義元パス、要求／有効 Tool、モデル、制限値を表示します。
通常表示では systemPrompt 本文を表示しません。validate はファイルを検査するだけで登録しません。
既存 Picocli の Shell コマンドに統合しており、新しい CLI フレームワークはありません。

## YAML schema

```yaml
id: reviewer
name: Reviewer
description: コードと設計を独立してレビューする
systemPrompt: |
  渡されたタスクを独立して検証し、根拠と結論を報告してください。
tools: [readMultiFile, grepMultiQuery]
maxSteps: 10
timeout: 30m
# model: my-model
```

| 項目 | 意味 |
| --- | --- |
| id | 必須。`[a-z][a-z0-9-]{0,63}`、ディレクトリ内で一意 |
| name / description | 必須の空でない文字列。親に公開する選択用情報 |
| systemPrompt | 必須。子専用の指示。親には全文を公開しない |
| tools | Tool 名のリスト。省略時は空。権限ではなく利用要求 |
| model | 任意。未指定なら現在のチャットモデル設定 |
| maxSteps | 必須の正整数。初回を含む論理 LLM 呼び出し回数の上限。provider 内部 retry/fallback は同一 step |
| timeout | 必須の正の時間。`ms` / `s` / `m` / `h`、例 `120s` / `30m` |
| resultSchema | 任意。`result` の JSON Schema。未指定でも共通 envelope を検証 |

モデル指定は既存チャット provider 内のモデル ID です。現在のモデル、chat feature の設定モデル、
または管理設定 `rei.subagents.models` に列挙したモデル ID をローカルで解決します。
例: `rei.subagents.models: [my-model]`。YAML から接続先・API key・Java クラスは指定できません。
validation は provider への通信を行わないため、実際のモデル稼働状態は実行時に判明します。

SafeConstructor を利用し、任意クラス生成、重複キー、コレクション alias、不明項目、
不正な型・時間・Tool・モデル参照を拒否します。ファイルは 256 KiB、ネストは 10 段までです。
設定エラーはファイルと設定項目・理由を通知します。起動時に不正設定があっても本体を停止せず、
空の Registry で起動します。reload は全件検査に成功した場合のみ immutable snapshot を差し替えます。
失敗時は現在の正常な一覧を維持します。一覧は ID 順。実行中の子は開始時に取得した定義を使い続けます。

## Tool Policy

`SubAgentToolPolicy` の一箇所に許可を集約しています。

- `readMultiFile`, `grepMultiQuery`, `searchAndRead`, `readPdfFile`
- `webSearch`, `webSearchAndRead`, `searchKnowledge`

既存 taxonomy は Tool 説明文の preferred/workflow/primitive 区分で、強制可能な分類型はありません。
Phase 1 では名前と実在する組み込み callback の両方を照合します。新しい Tool が増えても自動許可しません。
Shell / Process、ファイル書込、ドメイン更新、Utility / Demo、MCP、`delegateTask` は許可しません。
ファイル検索内部の固定 `git ls-files` は既存実装を利用しますが、任意コマンド引数の Tool は公開しません。

`effectiveTools = requestedTools ∩ allowedTools ∩ availableCallbacks` です。
不明・禁止 Tool は黙って除去せず設定エラーにします。実行時も再検査し、
LLM が未公開の Tool を要求した場合はバッチ全体を実行前に拒否します。
Tool 引数のファイルアクセス範囲やネットワークアクセス制限は既存 Tool と同じです。
これは OS サンドボックスを追加する機能ではありません。

## 実行と履歴

`delegateTask(agent, task, context?)` は以下の情報を返します。
`agentId`, `subAgentRunId`, `status`, `output`, `startedAt`, `completedAt`, `structuredOutput`, `validationErrors`。
状態は `COMPLETED`, `FAILED`, `UNKNOWN_AGENT`, `MAX_STEPS_EXCEEDED`, `TIMEOUT`, `CANCELLED` です。

`delegateTask` / `delegateTasks` の結果が大きい場合は、先頭・末尾の抜粋ではなく、元の結果JSONの連続ページを親へ渡します。`truncated=true` の間は `rawResultRef` と `nextOffset` を使って `readRawToolResult` を呼び、`hasMore=false` まで全断片を取得してください。ページの `content` は単独の完全なJSONとは限らず、順番に連結した結果から指摘・各子の状態を解釈します。元の全文は保存され、小さい結果は従来のJSONのままです。これはファイルの読了や指摘の検証を証明するreceiptにはなりません。

子の入力は YAML の systemPrompt、共通／個別 Schema と JSON 出力指示、task、明示的 context です。
親の ChatMemory、ConversationLog、Skill・Working Set・計画・要約 Advisor を使いません。
子内部の Tool 結果は実行内のメッセージリストだけに保持し、main history へ追加しません。
親が受け取るのは委譲結果です。Working Set は継承せず、ファイル Tool 用の一時 Working Set と
キャッシュを生成して終了後に破棄します。ファイルの基準位置とイベントの projectId は親から固定して引き継ぎます。

上限に達してなお Tool loop が必要なら `MAX_STEPS_EXCEEDED` とし、正常終了にしません。
timeout は最終出力までの全ループに適用し、Reactor subscription を dispose して
実行中の通信ストリームを cancel、Tool ワーカーを interrupt します。
親キャンセルは `CommandCancellationService` の子登録を通じて伝播します。
`SubAgentRunner.cancel(subAgentRunId)` も用意しています。各境界で停止状態を再検査し、次の LLM／Tool を開始しません。
外部ライブラリや同期 I/O が interrupt を無視する場合、その実行中の呼び出しの即時停止までは保証できません。
停止後に結果を採用したり、後続 Tool を起動したりはしません。

## イベントと現在の制約

`subagent.started` / `subagent.completed` / `subagent.failed` を既存 Agent Event Bus へ発行します。
payload に親・子 Run ID、agent ID、最大 120 文字の redact 済みタスク要約、状態、時間、失敗理由を保持します。
Envelope の runId は子、correlationId は親です。Tool イベントは既存の `tool.*` を子の所属で発行します。
Shell は開始・終了に加え、子の LLM リクエスト・応答・失敗、Tool 呼び出し・完了・失敗などのイベントを表示します。
内部イベントには `[subagent:エージェント名/実行ID]` を付け、同じ定義の複数実行も区別します。
開始イベントがない場合は実行 ID のみを表示します。履歴の簡易表示でも子のイベントを確認できます。
子の回答・思考の token stream は親の回答に混ぜず、親の UI 状態も変更しません。

永続化するのは既存の監査イベントで、子専用の会話履歴は保存しません。
複数RunのIDと状態は独立しています。delegateTasksで独立した依頼をboundedに並列実行できます。
再帰委譲、Agent間会話、動的生成、DAG planner、協調プロトコル、GUI、remote agentsは未対応です。

## 出力の構造検証（Phase 1）

すべての子の最終出力は次の JSON envelope にします。Markdown、code fence、前後の説明文は不可です。

```json
{"status":"SUCCESS","summary":"調査完了","result":{},"warnings":[]}
```

4 項目は必須で、未知の envelope 項目は拒否します。`status` は `SUCCESS` / `FAILURE` / `PARTIAL`、
`summary` は長さ 1 以上の文字列、`result` は object、`warnings` は文字列配列です。
Schema 未指定の場合は `result` 内の任意のプロパティを許可します。
自由文の結論やURLの実在性は検証しません。任意のevidenceToolsで実際のTool応答と引用を照合し、maxRepairsで検証失敗時の回答修復を有効にできます。設定と保証範囲は後述の専用ドキュメントを参照してください。

Runner は最終出力を厳密に parse し、共通 envelope → 個別 `result` Schema の順でローカル検証します。
検証済み JSON のみ `output` に保持し、型付き envelope を `structuredOutput` に格納します。
有効なすべての検証に通れば外側の実行状態は `COMPLETED` です。内側の `FAILURE` は子が報告するタスク失敗、
`PARTIAL` は部分結果であり、外側の実行状態とは別です。
parse／Schema 違反が修復されず残った場合は `FAILED`、`structuredOutput: null`、安全な固定メッセージと
`validationErrors: [{"path":"/result/findings/0/severity","message":"Schema constraint violated: enum"}]`
を返します。不正 raw output やライブラリ例外本文は含めません。path は JSON Pointer（root は空文字）です。
既存 `subagent.failed` イベントを発行し、新規イベントは追加しません。
検証失敗ログには agent ID とエラー件数のみを記録します。

### 個別 Schema の指定

```yaml
resultSchema: schemas/reviewer-result.schema.json
# または、アプリに同梱された Schema:
# resultSchema: classpath:/subagents/schemas/reviewer-result.schema.json
```

相対パスは YAML の親ディレクトリが基準です。正規化後の実体がそのディレクトリ内にある通常ファイルのみ許可します。
`..`、絶対パス、URL、外部への symbolic link、専用領域以外の classpath 参照は拒否します。
パスには英数字、`_`、`-`、`.`、`/` を使用し、拡張子は `.json` にします。
Schema は Draft 2020-12。`$schema` は省略可能です。`$defs` と同一文書内の `$ref` を利用できますが、
別ファイル・URL・classpath への外部 `$ref` は取得せず、設定エラーにします。
個別 Schema の `additionalProperties: false` は必要な object ごとに指定してください。

Loader は Schema を読み、meta-schema 検証とコンパイルを行います。存在しないファイル、不正 JSON、
不正 Schema、解決できない参照は定義エラーとなり、reload で現在の snapshot を置換しません。
コンパイル済み Schema は定義とともに保持し、実行ごとのファイル読み直しや無制限のパス別キャッシュはありません。
Schema の変更は `/subagent reload` で反映します。

Parser は 1,048,576 UTF-16 code units、ネスト 100、数値トークン 1,000 文字を上限とし、重複キーや複数 JSON も拒否します。
Schema ファイルは 256 KiB までです。返却するエラーは 100 件、path は 256 文字＋省略記号までに制限します。
ライブラリの詳細メッセージは値を含み得るため、制約名だけを通知します。
このサイズ制限は最終出力の parse 前に適用します。既存 LLM ストリーム集約自体のメモリ上限を追加するものではありません。

### 既存定義の移行

`resultSchema` 未指定の YAML と既存 Java コンストラクタは引き続き使用できます。
Runner が共通 JSON 契約を system prompt の末尾へ追加するため、定義を登録し直す必要はありません。
ただし自由文の最終出力は今後 `FAILED` になります。独自 prompt に「自由文／Markdown のみで返す」などの
競合する指示がある場合は JSON envelope に移行してください。検証を迂回する opt-out は設けていません。
同梱 reviewer / researcher は個別 Schema と整合する prompt へ更新済みです。

既存の networknt `json-schema-validator:3.0.0`（Spring AI / MCP の推移依存）を再利用し、直接依存として明示しました。
別の validator は追加していません。computer-use では OpenAI の `response_format` が使われていますが、
SubAgent は provider 共通の Tool loop と fallback を使うため、それを強制せず prompt と必須ローカル検証で実装しています。

## 実行証跡の検証

任意のevidenceTools設定でRunnerの実応答と引用を照合できます。設定と保証範囲は [実行証跡検証](subagent-evidence-validation.md) を参照してください。

## 検証エラーの修復

任意のmaxRepairs設定で、共通の呼び出し予算とtimeoutの範囲内で最終JSONを修復できます。設定と結果履歴は [検証エラーの修復](subagent-validation-repair.md) を参照してください。

## 並列委譲

CHATのdelegateTasksは独立した依頼をまとめて実行し、個別結果を入力順に返します。制限と停止時の扱いは [複数SubAgentへの並列委譲](parallel-subagent-delegation.md) を参照してください。

## Goalの共有LLM呼び出し予算

Goal内のdelegateTask / delegateTasksでは、子の初回呼び出し・各Tool cycle・validation repairを親Goalの永続予算へ事前予約します。並列workerも同じ予約を利用します。予約が拒否されたらモデルを呼ばずFAILED / SHARED_LLM_BUDGET_EXHAUSTEDを返します。失敗・キャンセルで予約を返却しません。元のvalidation履歴も保持します。

予約はホストのToolContext経由で渡し、ToolのJSON入力には公開しません。親履歴・Working Setの共有は行いません。Goal予算のない通常のChat/手動委譲は従来のmaxSteps/timeoutを維持します。共通token上限やSkill selectorなど別経路への継承は対象外です。

意味検証の任意設定は [SubAgentの意味検証](subagent-semantic-validation.md) を参照。

読み取り系の一回限り承認を親から使用する設定は [親承認継承](subagent-parent-approval.md) を参照。

## Codex CLI による固定資料のレビュー

`codex-cli` は手動の固定資料レビュー用 Profile です。`/subagent backend models <profile> --offline` で設定モデルを確認できます。標準配布では実推論は無効で、配備の登録だけでは有効になりません。既存の `/agent codex` は従来の設定で利用できます。[設定例・人間承認・停止と照合・実環境の条件](agent-delegation-phase1/implementation-progress/phase-07-a-codex-cli.md)

Codex CLI の固定資料レビューを停止した後は、`/subagent attempt show <plan> --format json` で入力の異常・終端・観測小計を、`/subagent budget exposure <plan>` で残った外部曝露を確認できます。入力の終了や課金を確認できない場合は、同じ計画を再送せず `/subagent attempt reconcile <plan>` で照合します。 [入力診断の読み方](agent-delegation-phase1/implementation-progress/review-r46-r50.md#r47)

## Copilot による固定資料のレビュー

この機能は JVM 版（Spring Boot JAR）の手動委譲で利用する設計です。管理者が配布物、利用権、課金経路、隔離と異常終了時の回収を実証した構成が必要です。GraalVM Native Image 版で Copilot の起動を選ぶと、推論前に `CAPABILITY_UNVERIFIED` と診断します。[JVM 版の管理設定](agent-delegation-phase1/implementation-progress/phase-10-b-administration.md)・[対応範囲とリリース判断](agent-delegation-phase1/implementation-progress/review-r41-r45.md#r44)

## Claude Code による固定資料のレビュー

`claude-code` は手動で人間が資料と送信先を承認する限定レビュー用の Profile です。`/subagent backend status <profile> --format json` で設定と有効化状態を確認できます。標準配布の実環境判定は **NOT READY** です。旧 `/agent claude` は既存の購読認証を使用します。新経路のモデル確認、公開前の資料確認、元の Session からの停止・使用量照会を運用手順にまとめています。[設定例と手順](agent-delegation-phase1/implementation-progress/phase-07-b-claude-code.md)

Claude Code の `attempt show` / `reconcile` は元の Session の会計証拠を表示する。`budget usage` の `reportedCostUsd` は CLI 推計額、`confirmedCostUsd` は未確定を表す null。全 API 登録が同じ曝露枠を共有するため、独立した支払者の登録も他の未確認操作により停止する場合がある。[照会・移行条件](agent-delegation-phase1/implementation-progress/review-r51-r55.md)
