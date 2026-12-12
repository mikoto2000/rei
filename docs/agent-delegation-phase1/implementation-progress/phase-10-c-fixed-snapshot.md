# 10-C　固定資料の承認・実行・停止

対象は人間がシェルから起動する Tool-free の資料レビュー。開始前に [10-B の環境・資格情報・課金証拠・モデル一覧](phase-10-b-administration.md) をそろえる。以下の例はテスト用プロジェクト `docs/a.md`、Agent `inspect`、Profile `personal` を使う。`<plan>`、`<approval>` は `plan` が返す ID に置き換える。保存・閲覧・停止は同じ Project、Session、principal の所有権に従う。

```text
/subagent backend route activate personal
/subagent backend status personal --format json
/subagent plan inspect --profile personal --task review --source docs/a.md --expected-result '{"checked":true}' --format json
/subagent attempt disclosure <plan> --source source-1 --format json
/approval approve <approval>
/subagent run --plan <plan> --format json
/subagent attempt show <plan> --format json
/subagent budget usage <plan>
/subagent budget holds <plan>
/subagent budget exposure <plan>
```

`disclosure` で承認対象の資料本文を確認する。`plan` は Role 指示、期待成果、送信資料・正規化パス・SHA-256、モデル・登録・課金経路・環境同一性を保護保存する。`CopilotSnapshot.digest` はこの binding、送信する指示と実際の SDK prompt、実行モードを結び付ける。承認後にソースを編集しても、実行は固定した内容を使う。元ファイルを再読込して送信する経路はない。

## 発行、会計、採否

| 境界 | 永続化した事実と拒否条件 |
| --- | --- |
| admittance | `ToolPermissionGuard`、承認 DB、予算、storage 台帳で通常の計画を検査する。承認消費・予算予約・操作 claim・lease/epoch を経由する。発行と成果採用の両方で現在の権限と所有者を再検査する。 |
| `LAUNCH` | 共通 handoff と独立 witness で発行主体を確定し、operation に instance、session、client turn を関連付ける。管理された stdio プロセスを起動し、認証主体・version・protocol を検証する。 |
| `CREATE_INTENT` / `CREATED` | モデル、固定した system 指示、private cwd、Tool-free の Session 設定で `createSession` を呼ぶ。指定した Session ID と応答を照合する。 |
| `SEND_INTENT` / `RECEIVED` | 送信前に durable intent と fencing epoch を確認する。ホストは `session.send` を一度呼ぶ。受付 ID と `user.message` を照合する。SDK の `sendAndWait` には非対応メソッド時の代替発行があるため使用しない。内部の実際の Provider 呼出回数は運用証拠の対象。 |
| SDK の観測 | Session callback の user message、client turn、turn 開始、モデル、final message、turn 終了、idle を関連付ける。別 turn・追加メッセージ・Tool・Permission 異常は成果に採用しない。中間テキストを成果として公開しない。終端イベント、受付、使用量の部分観測は台帳に保存する。 |
| ホストの採否 | `ProtectedPlanOutcomes` で終端証拠を保護保存し、Role の JSON envelope、期待値、固定資料の引用・参照・hash、資格情報の混入を検証する。再度承認・停止を照合してから採用する。外部終了と検証済み結果の参照はそれぞれ別に保存される。 |

Session は作業ツリーや実 home を見せない設定で作成し、`enableConfigDiscovery=false`、`SystemMessageMode.REPLACE`、空の Tool リスト、Tool turn 0、Permission 拒否を指定する。MCP・skills・plugins・agents・Git・記憶・追加ディレクトリ等の経路を閉じる。実行ファイル自身を信頼できるか、OS の読み取り制限や Provider 送信時の余分な情報がないかは環境証拠で別途確認する。

ホストが厳密に数えられる単位は占有する operation と SDK の送信。Provider 内部の LLM 呼出数・同時数・請求額の厳密上限は公開しない。`assistant.usage` は API call ID を照合し、入力・出力 token の観測小計を記録する。重複観測を二重加算せず、欠損は null。quota snapshot の used requests は累積値、model multiplier、nano-AIU、AI credit status は SDK の任意観測であり、請求の確定情報ではない。非ゼロの retry index 等は契約外と診断し既観測分を残す。

## 停止・照合・切り戻し

```text
/subagent attempt stop <plan>
/subagent attempt show <plan> --format json
/subagent attempt reconcile <plan>
/subagent budget exposure <plan>
/subagent backend route suspend personal
/subagent config disable-profile personal
```

停止でホストの後続発行・成果採用をフェンスする。接続中の Session には `abort` を best effort で要求する。`abort_requested` は要求、`abort_accepted` は SDK 呼出の受理、`idle_event` は対応する終端観測。これらを独立に記録する。受付応答の喪失、Runtime・SDK の切断、送信後の失効、ホスト期限、外部停止が未確認の場合は `UNKNOWN` と外部曝露を保持する。保存済み状態は再起動後も同じ所有者から `show`・`reconcile` できる。Provider 側の照会、replay、再送、自動修復には接続しない。

`suspend` または `rollback` で新規発行を止める。最終的な運用停止は `rei.delegation.copilot.enabled=false` にする。既存の承認・台帳・保護 Snapshot・曝露を保持したまま切り戻せる。SQLite 33 は `delegation_copilot_sessions` を追加する。既存 v32 の ownership を継承し、migration coordinator のバックアップと schema 検証を通す。旧バイナリで新しい DB を開くダウングレードは切り戻し手順に含まれない。

## 引き継ぎ

- **10-D** は R37/R22 に従って、Tool の実行主体、追加開示、個別承認、Tool 会計と Permission callback を設計・検証してから有効化する。
- **10-E** は Session 継続・resume・敵対する再送と課金の重複、再認証、cursor と再接続の保証を要する。現行は単一 Session・単一送信・手動承認。
- **10-F** は OS 隔離、管理された実装作業領域と取り込み・評価を要する。今回の一時 home は隔離 Workflow の実装ではない。

[idle・停止後の 500 ms 観測、使用量小計、採否の現行契約](review-r41-r45.md#r41)。
