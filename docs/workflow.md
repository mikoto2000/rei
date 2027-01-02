# Dynamic Workflows の定義と実行の設計

この文書は [Issue #712](https://github.com/mikoto2000/rei/issues/712) の Dynamic Workflows について、定義形式、検証規則、実行モデル、既存機能との関係を定めます。手順書の画面での確認方法は [手順書の静的プレビュー](native-plan-preview.md) を参照してください。

## 責務の分離

| 対象 | 何を表すか | 例 |
| --- | --- | --- |
| Team（[Agent Team](agent-team.md)） | 組織。担当者の構成と実行順 | 2 人のレビュー班 |
| Workflow | 処理手順。工程、工程間の依存、入出力、担当の表示 | 草稿 → 仕様レビューとテストレビュー → 集約 |
| 永続 Goal（`goal` パッケージ） | 目的と完了判定。作業の反復単位 | 達成条件 `criteria` と `completion` |
| 工程管理（`task` パッケージ） | 進捗の最小単位 | 作業一覧の `OPEN` / `DONE` |
| Waiting / Dependency（`core.dependency`） | 待機条件と依存の永続管理 | 条件待ち |

Workflow は Team を組織として定義済みのものを参照先の候補として表示するだけで、Team のメンバー構成を変更しません。Workflow の工程は Goal の段階（`goal.stages`）とは別物で、Workflow の実行結果が Goal の完了判定を自動で満たすことはありません。工程に担当を書いても、その名前は表示用のラベルであり、登録済み Agent や Team への実行接続は解決しない限り行いません。

## 定義形式（`rei.workflow-plan/v1`）

UTF-8 の単一 JSON オブジェクトです。`null`、コメント、末尾カンマ、BOM、重複キー、未知のキー、不正な Unicode は拒否します。詳細なフィールド表と画面は [手順書の静的プレビュー](native-plan-preview.md) にあります。

| 位置 | 必須 | 任意 |
| --- | --- | --- |
| 文書 | `schemaVersion`（`rei.workflow-plan/v1`）、`title`、`steps` | `description` |
| 工程 | `id`、`title`、`description` | `dependsOn`、`inputs`、`outputs`、`assignee` |
| 入力 | `id`、`description` | `from`（`stepId`、`outputId`） |
| 出力 | `id`、`description` | |
| 担当 | `kind`（`agent` または `team`）、`label`（表示名） | |

## 検証規則

- 文書サイズは 64 KiB、入れ子はルートを含めて 8 段までです。
- 工程は 1〜32 件、依存は工程あたり 16 件・文書全体で 128 件、入出力は工程あたり 16 件までです。
- ID は `[a-z][a-z0-9_-]{0,63}`、タイトルと担当ラベルは各 120、説明は各 2,000 Unicode コードポイントまでです。
- 工程 ID は文書内で一意です。入力と出力の ID は同じ一覧内で一意です。
- `dependsOn` には別の工程 ID を書き、重複、自分自身、存在しない工程、循環を拒否します。
- 入力の `from.stepId` は依存先に記載し、`from.outputId` は依存先の出力に記載します。
- 担当の `label` は表示名で、Agent / Team の存在は検証しません（実行接続の段階で別途解決します）。
- 権限の自動拡大、外部通信、永続書き込み、Run / Tool の実行は行いません。

## 実行モデル（初期実装）

検証済みの定義は依存関係に従って同じ層の工程が並列になり得る逐次スケジュールへ変換できます。`WorkflowScheduler` は次を扱います。

1. 工程を 1 件ずつ `PENDING` 状態で登録する。
2. 依存がすべて `SUCCEEDED` になった工程だけを `READY` にし、工程 ID の昇順で 1 件ずつ返す。
3. 実行結果として `SUCCEEDED` / `FAILED` を受け取り、依存先の準備集合を進める。
4. `CANCELLED` を受け取った時点で残りの工程を `NOT_RUN` にする。

失敗や停止の後の成功結果は受け付けません。状態は呼び出し側（メモリ）でのみ保持し、この段階では永続化しません。実行結果の集約と失敗・停止時の表示は、引き続き利用者と実行経路の側で行います。

### 状態

| 状態 | 意味 |
| --- | --- |
| `PENDING` | 未着手。依存待ちを含む |
| `READY` | 依存がすべて `SUCCEEDED` で実行可能 |
| `RUNNING` | 実行引受済み |
| `SUCCEEDED` | 実行成功 |
| `FAILED` | 実行失敗。依存先は実行されない |
| `NOT_RUN` | 失敗・停止により実行しない |
| `CANCELLED` | 実行中に停止指示を受けた |

## 既存の実行経路との関係

- Agent と Team の登録、`/team run`、`/subagent plan`、承認、共有予算、停止、証跡は既存の契約のままです。
- Workflow の工程結果を Agent / Team の Run に接続する処理は、この段階では行いません。接続する場合は、既存の委譲の権限・承認・予算・停止・検証をそのまま通す必要があります。
- LLM による定義案の生成は、生成結果をこの検証を通してから利用者に確認させます。未検証の定義は実行しません。
- 実環境での受入検証、実機の読み上げ、実 LLM や実サービスはこの設計の対象外です。

## 関連資料

- [手順書の静的プレビュー](native-plan-preview.md)（画面、フィールド表、サンプル）
- [Agent Team の利用ガイド](agent-team.md)（担当者の定義と実行）
- [Issue #712](https://github.com/mikoto2000/rei/issues/712)（全体の完了条件）
