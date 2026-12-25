# 1 依頼あたりの推論リクエスト調査

[Issue #769](https://github.com/mikoto2000/rei/issues/769) の調査。基点はローカルの `origin/main`、`1cc51ca90571fe7d2e468bb201d484bccab33322`（#768 マージ時点）。この版の製品コードに、固定応答、一時ファイル、ループバック上の SSE を接続した。全 13 依頼・14 Run で 31 dispatch を観測した。通常会話は 1 回、履歴の検索・原文取得・回答は 3 回。既知の 2 ファイルを別々に選んだ場合は 3 回、1 つの応答で選んだ場合は 2 回だった。実運用での発生頻度、短縮時間、費用は未計測。

## 集計方法

1. 入力は `(sessionId, turnId)` と起点 Run で識別する。まず Run ごとに集計し、継続や子 Run は明示的な所有関係または `agent.run.started.payload.parentRunId` をたどって元の依頼に足す。隣接時刻から親子を推定しない。親を特定できない Run は未帰属として報告する。Run がないローカルコマンドは、実行したことをケース台帳か試験で確認する。
2. [AgentEventChatModel](../src/main/java/dev/mikoto2000/rei/llm/AgentEventChatModel.java) の `llm.request.started` を `(runId, payload.requestId)` で一意に数える。停止・障害ガード通過後、delegate に進む時点をここでは dispatch と呼ぶ。SDK や transport の動きとプロバイダーでの処理は、この発行点から確定できない。
3. 開始の `feature` と `requestedModel` を残し、同じキーで `llm.response.completed` または `llm.request.failed` へ左結合する。応答の `model` は独立した軸で、メタデータがなければ `UNKNOWN`。同型・同一 payload の再掲は 1 件とし、重複行数を記録する。開始の内容が競合する場合、完了と失敗が競合する場合、終了時刻が開始より前の場合は集計に異常を示し、所要時間の統計から外す。開始のない終端とキー欠測は別に数える。
4. [Timing](run-timing.md) の `LLM` span を `(runId, span.id)` で結ぶ。取消・切断時は `CANCELLED` または `DISCONNECTED` の span があり得る。いずれも照合できない終端欠落の理由は不明。ガード前に始まる span があるため、span 総数から dispatch は数えない。[BoundedToolLoop](../src/main/java/dev/mikoto2000/rei/core/chat/BoundedToolLoop.java) の論理要求は `requestId`、試行は数値の `attempt` で照合する。`RETRY` span は待機の証拠として扱う。論理 ID が渡らない経路では未照合として残す。
5. 結合した終端から時間の件数・中央値・合計を出す。`duration` がある旧形式では `durationMs` に優先し、欠落・負値・非整数を除く。`firstResponseMillis` または初回チャンク行の時間は SDK チャンクへの到達で、最初の生成トークンの時刻とは限らない。Timing では Run 実経過、閉じた span の延べ時間、Run に切り詰めた区間の和集合、延べから和集合を引いた重複分を計算する。Run をまたぐ相対時刻を重ねない。並列区間の延べ時間から利用者の短縮時間を換算しない。

[Profile](profile-log.md) のタイプ別行数は取り込みの照合に使える。既存のモデル別表は所要時間付きの終端行を数えるため、重複・開始なしの失敗・終端のない取消では dispatch 集計と差が出る。[既存のレビュー集計](../scripts/analyze-review-performance.py) の `llmStarted` は同じ開始キーを使う。今回の [集計器](../scripts/analyze-inference-investigation.py) は、テストが射影した JSONL 専用で、Run 台帳行・明示的な親と用途・両モデル・終端・Timing を突合する。

[採取コード](../src/test/java/dev/mikoto2000/rei/llm/InferenceInvestigationCapture.java) は合成テストに限定し、種別、合成 ID、時刻、用途、架空モデル、数値、親 ID、状態だけを書き出す。本文、引数、ファイル内容、例外本文、通信ボディ、資格情報は出力対象外。Fake 自身のアサーションで出典、ファイル版・範囲・内容、配送結果を照合した。

## 依頼別の観測

同一入力に対応する子 Run を合算する前の一覧。表の終端件数／中央値／合計（ミリ秒）と、下記の親 Run の並列区間・実経過は、初回採取 `capture-final` の集計値。0 ms はイベントの整数ミリ秒精度。Fake・JVM 初期化・試験の待機を含むため性能比較には使わない。全件で開始 ID と Timing span が照合できた。

- 初回採取 `capture-final` の集計原本は `aggregate.json`。SHA-256 は `8cb047756d4866d79bd4b3573deb8171e84bc55a18612a19b8d2b6cc4a8e3033`。
- 試験コードを固定した `9ebe55a9f079c0e987ba4ca7792ffbe7a127e6c5` での再採取 `capture-head` の集計原本は `aggregate-head.json`。SHA-256 は `65d543207698d5774db2ea2ae285a1f126b2628dd0480faab81250c40ce1103a`。

再採取でも依頼・Run 別の dispatch 数、用途、モデル、終端分類は一致した。終端時間の中央値・合計は `files-split`、`history-excerpt`、`history-limits`、`history-stale`、`loopback-retry`、`normal` の 6 ケースで変動した。親 Run の並列区間の重複分も初回の 1.342 ms から再採取の 0.932 ms に変わった。

| ケース | dispatch | 完了／失敗／終端なし | 終端時間 | 往復の理由 |
| --- | ---: | --- | --- | --- |
| `normal` | 1 | 1／0／0 | 1／0／0 | 通常 HTTP チャット。検索と圧縮の発行なし。 |
| `history-local-batch` | 2 | 2／0／0 | 2／1／2 | 直近原文と同じ応答内のローカルツール 2 件で回答。古い履歴を検索しない。 |
| `history-excerpt` | 2 | 2／0／0 | 2／1／2 | 検索結果の出典で足りる。原文の追加取得なし。 |
| `history-source` | 3 | 3／0／0 | 3／1／3 | 検索で得た参照を使って別ラウンドで原文を取得し、根拠付き回答。 |
| `history-stale` | 2 | 2／0／0 | 2／1／2 | 別ターンの参照を拒否し、確認不能を回答。 |
| `history-limits` | 4 | 4／0／0 | 4／1／4 | 不一致の検索を続け、上限で終了。早期停止できるかは検索条件の差と利用者が必要とする範囲による。 |
| `files-split` | 3 | 3／0／0 | 3／1／29 | a と b を別の応答で指定し、最後に回答。 |
| `files-siblings` | 2 | 2／0／0 | 2／0／0 | 1 回の応答に単一対象の読み取りを 2 件指定。 |
| `files-multi` | 2 | 2／0／0 | 2／0／0 | 1 回の応答に 2 対象を持つ `readMultiFile` を 1 件指定。 |
| `files-repeat` | 3 | 3／0／0 | 3／0／0 | 2 対象の配送成功後、同版・同範囲の a を再要求。再読結果まで照合した冗長対照。 |
| `loopback-retry` | 2 | 1／1／0 | 2／157／314 | 途中まで SSE を受信し、停止した本文を破棄して再試行。 |
| `bounded-retry` | 2 | 1／1／0 | 2／0.5／1 | Fake の再試行可能エラーから復帰。 |
| `edges-parent` | 2 | 1／0／1 | 1／2／2 | 2 ストリームを重ね、片方を取消。 |
| `edges-child` | 1 | 1／0／0 | 1／0／0 | 同じ依頼に明示的に接続した子 Run の同期呼び出し。 |

用途は `edges-parent` の `agent-skills` 1 件を除き `chat`。指定モデルは履歴・通常が `fixture`、ファイルが `fixture-read`、HTTP 再試行が `test`、その他が `fixture-requested`。応答モデルを返したのはループバックの `test` と、Fake が明示した `fixture-responded`。例えば子 Run の 1 件は `fixture-requested` を指定し `fixture-responded` を受け取った。

- **履歴。** [RecentConversationHttpTest](../src/test/java/dev/mikoto2000/rei/web/RecentConversationHttpTest.java) は認証付きのローカル HTTP 入口で、一時 Project／Session の合成履歴を使う。通常経路の [ContextCompressionConfiguration](../src/main/java/dev/mikoto2000/rei/core/contextbudget/ContextCompressionConfiguration.java) は直近原文を渡す。必要時に [RecentConversationHistory](../src/main/java/dev/mikoto2000/rei/core/contextbudget/RecentConversationHistory.java) の `searchEarlierConversation` → `readEarlierConversation` を選ぶ。検索と取得はローカル処理で、増えた推論はツール選択・判断・回答の各ターン。古い原文のケースでは別セッションの候補、失敗した履歴、現在の入力を検索結果から除外し、取得した原文と出典を検証した。スキル選択は条件付きの独立した呼び出しであり、この通常会話はスキルなしの対照。選択条件は [スキル選択の調査](skill-selection-latency.md) を参照。
- **ファイル。** [InferenceFileRoundsTest](../src/test/java/dev/mikoto2000/rei/core/InferenceFileRoundsTest.java) は通常の `StagnationChatModel`、読み取りを許可した共通の `ToolPermissionGuard`、上限 5 の LLM 呼び出し予算、同じ実ファイル読み取り callback を通す。4 条件の予算消費は順に 3／2／2／3、callback 実行数は 2／2／1／2。結果の版・行範囲・内容と回答を比較した。どの小ファイルにも `nextRead` は出ていない。別途 [FileReadContinuationIntegrationTest](../src/test/java/dev/mikoto2000/rei/core/FileReadContinuationIntegrationTest.java) で実際の部分行が抜け・繰り返しなく続き、版変更で古い継続を拒否することを確認した。複数対象では共通上限で次ページが増える可能性があり、今回の件数差はページ上限内の結果。続き、版変更、配送失敗、引数修正、再開に伴う読み取りは同版・同範囲の配送済み再読とは区別する。
- **ツール選択。** [Tools](../src/main/java/dev/mikoto2000/rei/core/Tools.java) と [ToolUsagePolicy](../src/main/java/dev/mikoto2000/rei/core/configuration/ToolUsagePolicy.java) は、既知のパスに `readMultiFile`、位置の検索に `grepMultiQuery`、検索箇所と前後の原文に `searchAndRead` を用意している。検索→取得が独立した 2 ラウンドなら、同じ範囲を `searchAndRead` で 1 ラウンドにする余地がある。今回、実ツールを使う既存試験とコード経路は確認し、grep→read 対 `searchAndRead` の dispatch 差は未計測。承認再開付き [ToolLoopSupport](../src/main/java/dev/mikoto2000/rei/core/chat/ToolLoopSupport.java) は同応答の兄弟 call を順に処理する。送信を減らすのは次のモデル応答を待つ回数であり、ツール並列化を前提としない。
- **再試行と HTTP。** [StreamTimeoutRetryHttpTest](../src/test/java/dev/mikoto2000/rei/llm/StreamTimeoutRetryHttpTest.java) では POST 到着 2、予算消費 2、異なる開始 ID 2、失敗と完了が各 1。同じ試験内でも計数の意味は独立しており、等しいことを一般の集計ルールにしない。この試験ではアプリの retry マーカーが 1 で、2 dispatch と照合できたが、論理試行 ID を span から復元できなかった。`bounded-retry` では 2 dispatch が同じ論理要求の試行 1・2 に結合され、RETRY 待機が 1、消費したステップが 2。通常テキストの [ChatCompletionsAdapter](../src/main/java/dev/mikoto2000/rei/llm/ChatCompletionsAdapter.java) と [PinnedOpenAiClients](../src/main/java/dev/mikoto2000/rei/llm/PinnedOpenAiClients.java) は SDK `maxRetries(0)` を設定する。[PinnedChatModels](../src/main/java/dev/mikoto2000/rei/llm/PinnedChatModels.java) は transport の接続失敗時自動再送と redirect を無効化する。別経路、送信前取消、SDK 内部、実サーバーへの到達はこの試験から推定しない。
- **境界ケース。** [InferenceInvestigationEdgesTest](../src/test/java/dev/mikoto2000/rei/llm/InferenceInvestigationEdgesTest.java) は子の親リンクを実イベント型で付けた。親子合計は 3、内訳は `chat` 2・`agent-skills` 1。親は完了行を 1 回再掲し、集計は 1 件とした。もう一方は開始があり終端行がなく、Timing で取消と判定した。ガードで止めた別の試行は delegate 呼び出し 0、開始なしの失敗 1。採用前停止の証拠はこの Fake のみに限る。親 Run の LLM 延べ 4.417 ms、和集合 3.075 ms、重複 1.342 ms、実経過 10.770 ms。子は別の時間軸で集計した。実際の委譲経路の頻度や競合条件は対象外。
- **状態表示と補助推論。** [ClockTools](../src/main/java/dev/mikoto2000/rei/temporal/ClockTools.java) の `getCurrentTime` は現行で直接返却を指定していない。表示だけなら選択→整形の 2 回が候補。既存のループで `returnDirect` を使うと、ツール選択の初回推論は残り、最終 follow-up を省ける。引数補正・配送拒否や結果を使った判断を伴う場合はこの短縮を前提にしない。[GoalCommand](../src/main/java/dev/mikoto2000/rei/goal/GoalCommand.java) の明示した `/goal show` は 0 モデル呼び出しで、既存試験はチャットへの呼び出しなしを検証する。[ActionPlanAdvisor](../src/main/java/dev/mikoto2000/rei/core/actionplan/ActionPlanAdvisor.java)、[ProgressEvaluator](../src/main/java/dev/mikoto2000/rei/core/stagnation/ProgressEvaluator.java)、[GoalChatGateway](../src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java) の状態処理・ファイル検証はコード経路。[OutputLimitReplanner](../src/main/java/dev/mikoto2000/rei/llm/OutputLimitReplanner.java) の条件付き再計画は `output-limit-planner`、[SubAgentSemanticValidator](../src/main/java/dev/mikoto2000/rei/subagent/SubAgentSemanticValidator.java) と [PatchSemanticReviewer](../src/main/java/dev/mikoto2000/rei/core/PatchSemanticReviewer.java) は条件付きの意味判定を別途発行する。判定が `chat` を共有する場合は発行点で区別する必要がある。今回これらの発行頻度は測っていない。

[#741](https://github.com/mikoto2000/rei/issues/741) の公開集計は、切替前の約 27 分時点で圧縮 6 回、要約 47 回。現行の既定は直近原文を使い、通常経路に当時の自動採点はない。[#768](https://github.com/mikoto2000/rei/pull/768) は既定経路から外れる旧 `ContextAssembler.compress` の通常選択上限を、設定値と最低改善率の厳しい方にする。旧履歴の有界再構築は設定上限を使い、保存前の利得検査は残る。今回確認した通常・履歴 HTTP ケースに圧縮イベントはなかった。

[既存レビュー比較](../.kiro/docs/review-batch-performance-20261122.md) と [公開記事](https://zenn.dev/mikoto2000/articles/c529fd3525691e) の **4 → 1 回、中央値 30.527 → 20.783 秒** は、座標解決済み 4 ファイルの評価区間（各 3 試行）。固定応答で同じ 4 指摘が保存された比較である。今回の通常チャットのベースライン、別候補のレイテンシ見積もりには使わない。

## 改善候補

| 優先度 | 候補 | 効果と採用条件 |
| --- | --- | --- |
| 1 | 既存の複数読み取り・検索ツールを選ぶ条件の改善 | 同じ結果が得られる 2 ファイル例で 3 → 2 dispatch。兄弟 call をまとめた時点で 2 であり、単一の multi-target call は callback をさらに 1 件減らす。実利用で逐次選択の頻度を確認してから案内を調整する。出典、権限、誤引数、切り詰め、カーソルと次ページ、再開後の成功済み兄弟、共有予算を照合する。 |
| 2 | 明示的な読み取り専用表示の直接返却 | 固定形式で結果が確定する時刻表示などに限定すれば、選択→表示の follow-up 1 回を省ける見込み。モデルの選択も不要な入口は既存のローカルコマンド方式。失敗・停止・配送拒否・表示形式・監査、解釈が必要な複合依頼の動作を検証してから採用する。 |
| 3 | 補助推論の識別と根拠が同じ判定の有無の確認 | 削減件数・時間は未推定。本文を採らず発行点と用途を紐付ける。同じ入力の版・範囲と同じ判断目的が確認できた場合だけ再利用を検討する。必要な独立検証、修復後の再判定、結果の合否、停止条件を維持する。 |

いずれも認証、Project／Session 所有権、ツール権限、承認、監査、停止、ステップ・トークン予算、結果検証を採用条件にする。実 LLM の利用頻度・選択精度・待ち時間・課金への効果を得るには、別途許可された測定が必要。

## 再現手順

依存アーティファクトがローカルに揃った JDK 25、Maven Wrapper、Python 3.12 でリポジトリ直下から実行する。採取先は新規の一時ディレクトリ。オフライン Maven と試験内のローカル HTTP のみを使う。実行時に使った手順では、基点で同一製品ソースを一度コンパイルし、変更された 5 Java テストファイルのみ `javac -parameters` で再コンパイルして `surefire:test` を実行した。以下は通常の Maven ライフサイクルで再現する版。

```powershell
$out = Join-Path ([IO.Path]::GetTempPath()) ('rei-769-' + [Guid]::NewGuid().ToString('N'))
$tests = 'InferenceFileRoundsTest,InferenceInvestigationEdgesTest,AgentEventChatModelTimingTest,RecentConversationHttpTest,StreamTimeoutRetryHttpTest,SubAgentModelRetryTest,FileReadContinuationIntegrationTest,OpenAiSdkConfigurationTest,PinnedChatModelsTest'
./mvnw.cmd -o -Pfull "-Drei.investigation.output=$out" "-Dtest=$tests" test
if ($LASTEXITCODE -ne 0) { throw 'Evidence test failed' }
$captures = (Get-ChildItem -LiteralPath $out -Filter '*.jsonl').FullName
python scripts/analyze-inference-investigation.py @captures
if ($LASTEXITCODE -ne 0) { throw 'Evidence aggregation failed' }
$more = 'FileOperationsOptimizationTest,FileBatchArgumentRepairTest,ToolLoopSupportTest,GoalChatGatewayTest#shellStopAndStatusUseTheSavedGenerationForAQueuedRun'
./mvnw.cmd -o -Pfull "-Dtest=$more" surefire:test
```

対象 117 試験と追加の 45 試験が成功した。各採取回の 14 JSONL は、それぞれ同じ入力で 2 回集計し、回ごとに出力 SHA-256 が一致した。固定した元データを使い、終了時刻の逆転、終端欠落、重複開始、旧 `duration` 優先と負値、親未解決の対照も個別に検算した。再採取時は合成 ID と時刻が変わる。

| 受け入れ条件 | 確認 |
| --- | --- |
| 1. 依頼／用途別に再現できる集計 | Java 生成イベント、Timing、delegate・予算・POST の独立カウンタを突合し、同一原本の再集計で一致。 |
| 2. 往復理由と必要／冗長の根拠 | 通常、履歴の検索・取得、ファイルの同版再読、必要なページ継続、失敗再試行、補助推論の発行点を確認。 |
| 3. 効果、優先度、品質条件 | ファイル 3／2／2 の対照を同権限・同予算・同結果で確認。直接返却と補助推論は後続候補として検証条件を記載。 |
| 4. リポジトリ資料 | この章の再現手順と合成テスト、許可リスト射影、集計器を収録。 |
