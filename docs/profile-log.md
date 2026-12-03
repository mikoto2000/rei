# Profile Log Specification

## Overview

プロファイルログは、Rei の Agent Event を後から集計・グラフ化するための追記専用ログです。
アプリケーション起動中に発行された Agent Event は、データディレクトリ内の管理ログへ JSON Lines 形式で保存されます。

このログは実行時の観測と性能分析を目的とします。会話履歴の永続化は `.rei/conversation-logs/` が担当し、プロファイルログには本文系 payload の全文を保存しません。

## File

- 保存先: データディレクトリの `logs/activity-archives/`、Project 所有イベントは `projects/<project-id>/logs/activity-archives/`。対象ファイルは `storage.db` の `activity_segments` で管理します。
- 明示ファイル指定や旧形式の `profile.log` も読み込み可能です。`/profile path` で現在の対象を確認できます。
- 形式: UTF-8 の JSON Lines
- 書き込み方式: 1 イベント 1 行の append-only
- 作成タイミング: 最初の Agent Event 書き込み時
- 読み込み時の扱い: 空行は無視し、不正な JSON 行は警告ログを出してスキップします

## Event Entry Schema

各行は `ProfileEventLogEntry` として保存されます。

```json
{
  "id": "event-id",
  "sequence": 1,
  "timestamp": "2026-08-16T16:30:20Z",
  "type": "agent.run.completed",
  "version": 1,
  "sessionId": "session-id",
  "turnId": "turn-id",
  "runId": "run-id",
  "correlationId": "correlation-id",
  "parentEventId": "parent-event-id",
  "payloadType": "AgentRunCompletedPayload",
  "payload": {
    "runId": "run-id",
    "duration": 123,
    "completionTokens": 10,
    "timeToFirstTokenMillis": 20.0,
    "outputTokensPerSecond": 4.0,
    "endToEndTokensPerSecond": 3.0
  }
}
```

### Fields

| Field | Type | Description |
| --- | --- | --- |
| `id` | string | Agent Event の一意 ID |
| `sequence` | number | EventBus が付与する単調増加番号 |
| `timestamp` | string | イベント発生日時。ISO-8601 の Instant |
| `type` | string | `AgentEventType.value()` の文字列表現 |
| `version` | number | Agent Event schema version |
| `sessionId` | string or null | 会話・セッション単位の ID |
| `turnId` | string or null | ユーザー入力 1 回に対応する ID |
| `runId` | string or null | Agent Loop 実行単位の ID |
| `correlationId` | string or null | 関連イベントを結ぶ ID |
| `parentEventId` | string or null | 親イベント ID |
| `payloadType` | string or null | payload record の Java simple class name |
| `payload` | object | payload を JSON object 化した値 |

## Payload Redaction

プロファイルログでは、本文やツール入出力の全文を保存せず、文字数だけを保存します。

| Original Field | Stored Field |
| --- | --- |
| `delta` | `deltaLength` |
| `text` | `textLength` |
| `argumentsSummary` | `argumentsSummaryLength` |
| `resultSummary` | `resultSummaryLength` |

上記以外の payload field は、Jackson による object 変換結果をそのまま保存します。

## Duration Aggregation

`/profile summary` の duration 集計は、payload に次の field があるイベントだけを対象にします。

- `duration`
- `durationMs`

集計値は event type ごとに `count`, `avg`, `min`, `max`, `total` をミリ秒単位で表示します。

### LLM のモデル名とモデル別時間

新しいテキスト LLM イベントには次の項目を保存します。

| Event | Field | Meaning |
| --- | --- | --- |
| `llm.request.started` | `requestedModel` | 呼び出しの要求モデル。要求オプションを優先し、未指定なら委譲モデルの既定オプションを参照します |
| `llm.response.completed` | `model` | プロバイダーが応答 metadata で報告したモデル |
| `llm.request.failed` | `model` | 失敗前の部分応答で報告されたモデル。応答前の失敗では不明 |

`model` は実際の応答を記録します。ストリームの後続チャンクがモデル名を省略しても、同じ呼び出しで取得済みのモデル名を保持します。usage が空でもモデル名は記録します。イベント発行時のモデル識別子は128文字以内の英数字と `._:/@+-` に限定し、`://` を含む URL 形式は受け付けません。取得できないモデルは `UNKNOWN` として記録します。

`/profile` と `/profile summary` のモデル別表は、応答モデル別から指定モデル別に変更しました。見出しは `LLM requested models(ms):` です。集計単位はれいが記録した LLM 呼び出し1件で、`llm.response.completed` または `llm.request.failed` の所要時間で件数・平均・最小・最大・合計を表示します。時間は終端の `durationMs` を使い、旧形式の `duration` がある場合は従来どおりそちらを優先します。開始・最初のチャンク・Run 終端や、終端を持たない取消は、この表の所要時間に含みません。重複する終端は従来どおり個別に数えます。

既存の集計範囲で、呼び出しごとに生成した UUID の `requestId` を使い、終端を `llm.request.started` に照合します。開始に記録された `requestedModel` をそのまま集計キーに使い、同じモデル名を複数の接続先で使った場合は同じ行に合算します。同じ指定モデルの開始記録が重複しても、終端の件数には影響しません。開始や照合キーの欠落、指定モデルの欠落・空白・型違い、開始記録間の矛盾がある呼び出しは「不明」に計上します。現在の設定、接続先の既定値、応答モデル名での補完は行いません。

旧ログでは指定モデルを取得できず、「不明」が増えることがあります。既存のログ形式をそのまま利用でき、マイグレーションは不要です。応答モデル名は従来どおり終端イベントに残ります。

例えば A を指定し、内部で B にフォールバックして5秒で応答した場合、A に1件・5秒を計上します。この値には待機や内部フォールバックも含まれるため、実際に応答したモデル単体の推論性能は測れません。並列処理では延べ時間が実経過時間を超える場合があります。独立した検索プロバイダー等、LLM イベントを発行しない経路は対象外です。

## Commands

`/profile` は `/profile summary` と同じ出力です。

| Command | Description |
| --- | --- |
| `/profile path` | プロファイルログのパスを表示します |
| `/profile summary` | event type ごとの件数・所要時間と、指定モデル別の LLM 所要時間を表示します |
| `/profile chart` | 時間バケットごとのイベント件数を ASCII 棒グラフで表示します |
| `/profile mermaid` | event type ごとの件数を Mermaid `xychart-beta` で出力します |

### `/profile chart` Options

| Option | Default | Description |
| --- | --- | --- |
| `--bucket-seconds` | `60` | 集計間隔の秒数。1 未満は 1 に丸めます |
| `--width` | `40` | 棒グラフの最大幅。1 未満は 1 に丸めます |

### `/profile mermaid` Options

| Option | Default | Description |
| --- | --- | --- |
| `--limit` | `12` | 表示する event type 数。件数の多い順に出力します |

## Graphing Workflow

1. Rei を通常通り起動します。
2. Agent Event が発行されると管理ログへ追記されます。
3. `/profile summary` で event type と duration を確認します。
4. `/profile chart --bucket-seconds 30` で時系列のイベント量を確認します。
5. `/profile mermaid` の出力を Mermaid 対応 Markdown へ貼り付けると棒グラフとして表示できます。

## Compatibility Notes

- JSONL の各行は独立したイベントとして扱います。
- 将来 payload schema が増えても、既存の reader は未知 field を payload map 内の値として扱います。
- `type` は `AgentEventType.value()` の文字列を保存するため、Java enum 名ではなく wire value を外部連携に使います。
- `sequence` はプロセス内 EventBus ごとの単調増加番号です。複数プロセスや複数ログファイルを横断した一意性は保証しません。
