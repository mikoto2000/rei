# 復旧と親 LLM の委譲 Tool

## 状態と次に可能な操作

簡潔な表示は利用可能、設定不正、未認証、能力不足、承認待ち、起動中、実行中、停止要求済み、停止確認待ち、外部停止未確認、結果不明、部分成果あり、検証中／失敗、完了、受け入れ済み。後着結果があっても停止未確認を隠さない。`--details` では agent、Role、Profile、要求／確定方式／観測モデル、アカウント登録と課金、許可根拠、公開範囲、停止証拠の範囲、検証、usage・曝露、診断と次に可能な操作を出す。

| 操作 | 条件・効果 |
| --- | --- |
| `resume` | 同じ計画と認証登録、保存点と保留操作を照合。新試行と predecessor を記録。通常チャットの `/resume` は変更しない |
| `continue` | 所有を確認した外部 Session の終端または安全な継続点に追加 turn。新入力の認可・送信承認・残枠が必要 |
| `retry` | 未発行または副作用が安全に確定。既知の終端に対する新試行・操作・予約。結果不明を retry へ移さない |
| `reconcile` | 外部照会／取得は能力があるときのみ。結果・停止・副作用・usage を個別に照合し、既存の外部操作を再発行しない |
| `run-again` | 元の不明と照合結果、継続の可能性、二重費用、重大な副作用の評価、旧曝露と追加枠、新宛先・公開範囲を人間に提示。書込・commit・merge の未確定は拒否。独立した人間承認＋通常の認可・送信承認＋追加予約を条件に新 Delegation と Attempt を発行。元の不明を保持 |

停止は fence、該当範囲の stop 要求、証拠の取得・不明の保存。試行が起動中でも操作可能。close やタイムアウトから外部停止を推定しない。R1/R8 の追加操作は [予算仕様](policy-and-budget.md) の表示と承認を使う。

## 最小の親 Tool

| Tool | 入出力と制約 |
| --- | --- |
| `listSubAgents` | 現在の Project・目的に対する可視候補をページング（既定 10、最大 20）。Role 説明・候補 profile ID・実効能力の要約・外部送信と予算方式だけ。全設定や秘密をプロンプトに入れない |
| `delegateTask` | `agentId` または `roleId` の一方、`task`、任意の `context`, `expectedResult`, `profileId`, `modelId`, `sources`, `completion`, `requestedBudget`, `deadline`。任意条件は元の結果契約と上限を狭める。`sources` は Project 内の限定参照。認証値・環境・URL・実行ファイル・class・権限変更を schema で受け付けない |
| `delegateTasks` | 同じ item を最大 8 件、共通 deadline と親予約。子の独立結果・部分結果と状態を一括返却。一件の承認を別子・別宛先に流用しない |
| `getDelegationStatus` | 自分の可視 scope で delegation または attempt ID を読む。状態・検証・不明・次に可能な操作を返し、読み取りから外部再送・純粋でない resume をしない |

個別許可が必要なら request に plan ID と承認待ち原因を返し、親が承認を自己生成しない。人間専用の恒常許可、アカウント変更、上限変更、追加予算／曝露、U3、重大副作用、commit／merge を親 Tool に公開しない。Scheduler と Dot は server-side に検証した主体と grant を使う。

| 現行 | v1 の移し先 |
| --- | --- |
| SubAgent `delegateTask(s)`、Codex／Claude の単独・並列レビュー Tool | 上記の共通委譲に整理。provider 固有の Tool schema を廃止候補に |
| 実装仕様・修正提案・隔離実装・独立評価・merge | ホスト Workflow と別承認に残す。機能要件は保持し、Runtime を選ぶだけの Tool に統合しない |
| durable child／graph の照会、cancel、recovery と Run 管理 | 既存 Run／DAG の状態を共通相関で返す。安全に実行可能なホスト操作だけを既存権限で再利用 |
| 旧履歴 List/Get、旧 CLI セッション継続 | U4 に従い廃止候補。未確定の保全は別工程 |
| 承認・認証・ひな形・追加枠 | 人間向け管理 API/CLI。親から直接実行できない |

[現行 SubAgent Tool](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java) · [現行外部委譲 Tool](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java) · [CLI と API](cli-and-api.md)
