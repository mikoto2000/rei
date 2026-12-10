# CLI・Web API・Native Client の操作契約

以下は Phase 1-E の v1 提案。`/subagent` が委譲管理の入口。通常チャットの `/llm`、`/models`、`/model`、`/chatgpt`、`/doctor`、`/runs`、`/approval`、`/resume` は従来の役割を保つ。旧 `/agent` と旧専用操作の互換は要求しない。

## CLI の構文

全コマンド共通 `--format text|json`（既定 text）。表の構文は `/subagent` を省略。補完は使用可能な ID・scope と静的な enum のみで、補完自体はネットワークを使わない。外部管理照会を行う操作と許可は [管理仕様](management-and-discovery.md) に従う。実行系は許可された場合に外部 I/O／費用が発生し得る。

| コマンド | 動作・既定・補完 | 権限／外部通信・変更 |
| --- | --- | --- |
| `list` / `show <agent>` | agent の状態、role、既定 Profile、表示可能な候補。agent ID を補完 | 委譲読取、ローカル参照 |
| `roles [id]`, `profiles [id]`, `policies [id]`, `backends [type]` | 既定は一覧、ID があれば詳細。公開可能な型・能力・理由を表示 | 管理読取、ローカル |
| `plan <agent> --task <text> [--profile <id>] [--model <id>] [--source <ref>...]` | doc/Project の公開対象と課金をプレビュー。`--role <id>` は agent と排他。計画に版・期限・ID、承認要否を付ける | 実行候補の選択権限、永続プレビュー作成、外部送信なし |
| `run <agent> --task <text> [--profile <id>] [--model <id>] [--source <ref>...]` または `run --plan <id>` | 前者は plan＋許可なら受付、承認必要なら approval ID を返す。後者は同一計画の明示受付。ID を補完 | 派遣権限、必要に応じて承認、Runtime 起動・費用あり得る |
| `config validate [--file <path>]` / `config reload [--expect <revision>]` | 既定は登録レジストリ候補全体。file はファイルだけに限定した構文検査ではなく、同じルート内の候補として参照解決。reload は全検証後に切替 | 設定読取／設定管理、ローカルのみ。変更競合は `CONFLICT` |
| `config init role|profile|policy|agent <id> [--type <type>] [--out <path>]` | type は profile で必須。標準出力が既定、未確定値に説明つき placeholder | 読取、out 指定は設定管理・新規作成限定 |
| `backend models <profile> [--refresh または --offline]` または `backend models --type <type> [--connection <id>] [--environment <id>] [--account <ref>] [--refresh または --offline]` | 既定は有効キャッシュ優先。未ヒット時は許可済みメタデータ取得。refresh は強制照会、offline は Runtime 起動・ネットワーク不可。type 別必須項目を返す | 管理読取。外部 metadata は明示の権限が必要、推論なし |
| `backend status <profile> [--refresh]` または同じ draft flags | 保存された状態を表示。refresh のみ状態確認を実施 | 管理読取＋該当 probe の権限。認証フローは開始しない |
| `backend diagnose <profile> [--checks <connection,auth,models,capabilities>]` | 既定 connection/auth。capability は非推論検査だけ。外部接続前に影響を提示 | 診断権限。外部 metadata 通信あり得る |
| `backend test <profile> [--confirm-plan <id>]` | 既定は推論検査の plan と費用表示だけ。確認用 plan に別途承認が付いた場合だけ一回実行 | 人間・検査費用枠・課金経路の明示承認。外部推論あり得る |
| `backend auth login|logout --type <type> --account <ref> [--environment <id>] [--confirm-plan <id>]` | 対応型だけ管理フローを開始。未対応では公式手順を提示。Plan は `/chatgpt` を委譲先に使う。logout は影響と版を確認してから一回 | 人間の認証管理権限。状態変更・通信、推論なし |
| `attempt show <attempt> [--details]` | 部分成果、Receipt、停止・検証の別状態。外部参照は保護された相関 ID | 試行の所有確認、ローカル読取 |
| `attempt stop <attempt>` / `attempt reconcile <attempt> [--refresh]` | 取消フェンスを記録。reconcile 既定は保存した証拠で点検、refresh で許可された読取だけ | 取消または照合権限。外部停止要求／読取あり得る |
| `attempt resume|continue|retry <attempt> [--input <text>]` | continue のみ input 必須。固定 plan を再検査し、新しい副作用を伴う場合は承認へ | 派遣権限と現在の Profile への認可。外部 I/O／費用あり得る |
| `attempt run-again <attempt>` | U3 例外 plan を準備する人間専用操作。元の試行の状態は保持。直接派遣せず、承認後 `run --plan <id>` | 人間・独立した例外承認。準備自体は外部送信なし |
| `grant list [--project <id>]` / `grant apply|revoke <grant> [--expect <revision>]` | apply は登録済み grant を承認待ちへ。revoke は明示権限で即時失効 | 管理読取または人間の権限管理。ローカル状態変更 |
| `budget usage|holds|exposure <scope>` / `budget release-hold <hold> --reason <text>` / `budget add-budget|add-parallel <scope> --limit <n> --until <instant> --reason <text> [--unit <unit>]` | scope は表示可能な Run/Goal/Project/Account の限定参照。add-budget の unit 必須。変更操作は保存した対象版と承認計画を生成 | 読取または人間専用の予算管理。未知記録を消さない。推論なし |

`--confirm-plan` は承認を発行する引数ではなく、既存承認に束縛された plan を指定する。決定自体は既存 `/approval` を再利用し、承認用途と digest を区別する。通常 Run の `/resume` と委譲専用 `attempt resume` は別入口。Run の表示は `/runs` に既存の相関を維持する。

## ひな形・非対話・出力

`config init` は Role／Profile／Policy／agent の同じ v1 形式を生成する。Profile は型別 settings と必須 auth/接続参照を提示。結果の不明箇所はコメントと安全な placeholder で示し、未解決値や capability を利用可能と主張しない。placeholder を含む文書は有効化できない。`--out` は設定ルート内の新規ファイルだけを原子的に作成し、同名・symlink を拒否。生成、モデル照会、認証、保存・reload は独立。モデル指定は一覧の正確な ID を貼るか、公式上許容される方式を選択して静的検証する。

text は要約と次に可能な一操作。JSON は `{ apiVersion, code, message, data, diagnostics, actions, correlationId }` 固定フィールドと版付き detail。Shell／非対話 CLI は同じコードを使う。exit は `0` 完了／受付済み、`2` 入力・設定不正、`3` 拒否／承認待ち、`4` 未対応・未確認能力、`5` 一時不可・期限、`6` 競合／結果不明、`1` 内部障害。課金テスト、認証ブラウザ、例外承認を TTY 無しで自動補完しない。スクリプトは JSON の `code` で `APPROVAL_REQUIRED`、`OUTCOME_UNKNOWN`、`UNSUPPORTED` 等を区別する。

## API と Native Client

サーバーの Application Service が同じ候補、認可、版、エラーを所有する。CLI は構文と表示の変換、Web API は認証・Project 所有・JSON/SSE と HTTP の写像、Native Client はその投影と承認導線を担当する。Native/CLI にベンダー固有の認可を複製しない。初期は設定の編集を管理ファイルと CLI に限定し、Web を使う場合でも通常 Chat 認証だけで管理を許可しない。

| API 境界の提案 | 権限・整合性 |
| --- | --- |
| `GET /api/v1/delegation/agents`、`GET /api/v1/delegation/attempts/{id}` | 非秘密 projection、所有者・Project フィルタ、版付き receipt |
| `POST /api/v1/delegation/plans`、`POST /api/v1/delegation/plans/{id}/submit` | 受付キーと計画版を検査。同一キー・異なる内容は conflict。承認待ちは `202` と状態コード |
| `POST /api/v1/delegation/attempts/{id}/actions` | 型付き stop/reconcile/resume/continue/retry/run-again。既存承認 API と相関し、本人の行為をサーバー認証から決定 |
| `GET /api/v1/delegation/management/{types,profiles}`、`POST /api/v1/delegation/management/probes` | 管理 read/probe の専用権限、明示通信。設定の生 YAML、資格情報、機密環境は返さない |
| 既存 Run／EventBus／SSE | 保存済み revision を通知。SSE 途切れは UI が照会を再開し、外部操作を再送しない。認可／予算の管理写像を共通 DTO で表示 |

[管理サービス](management-and-discovery.md) · [利用者向け状態と復旧](recovery-and-tools.md) · [現行 SubAgent API](../../../src/main/java/dev/mikoto2000/rei/web/SubAgentController.java)

## Phase 2〜4 の具体化

Local CLI の `apiVersion` は `rei.delegation/v1`。`data` は結果または空オブジェクト、`diagnostics` と `actions` は配列、`correlationId` は Run ID または操作発行時に生成した UUID。終了コードの詳細は [利用手順](../../local-delegation.md#診断と実行経路) を参照。
