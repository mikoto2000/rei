# 実行状態・停止・再開

実装確認済み。下表の「終了」は観測者ごとに意味が異なる。Web の `RunStatus`、子結果の status、外部受領結果、永続レコードは同一の列挙値を共有していない。[RunStatus:4](../../src/main/java/dev/mikoto2000/rei/application/run/RunStatus.java#L4) [SubAgentResult:242](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentResult.java#L242) [ChatGptSubAgentBackend:113](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L113) [ExternalAgentResult:145](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentResult.java#L145)

| 経路 | 受付・設定・認可 | 実行・待機・追加入力 | 検証・正常・部分・失敗 |
| --- | --- | --- | --- |
| 通常チャット | Session 受付、重複受付検査、選択固定、Run 登録 | `RUNNING`。Tool 承認と依存待ちは Run の待機経路へ。Run input は実行中の入力を扱う | 終端と Checkpoint を整合させてから完了を知らせる。応答上限・待機・障害は別扱い。上位 Goal の完了は別判定 |
| Local SubAgent | role と子予算・Tool を確定。親 Run に紐づく子 ID、または standalone | ローカルループ。明示設定の親承認継承。会話への継続入力は持たない | `validatedRun` の JSON、証跡・意味検証、制限内修復を通す。`SubAgentOutput` の部分結果と Run 失敗分類を区別 |
| Plan SubAgent | `CREATED → AUTHORIZED`。Project・Role・account・model・全送信計画を確認 | `RUNNING → VERIFYING`。グループを順次処理。設定された修復・反復は同一期限・予算。外部への自由な追加入力はない | `COMPLETED` は受領出力の検証後。`INCOMPLETE`、`FAILED`、`OUTCOME_UNKNOWN` とグループ残件を区別 |
| App Server SubAgent | 同じ契約と追加プロセス認可 | 起動、初期化、thread、turn。限定 Tool 応答は RPC の一部 | 端末通知の結果を同じ検証器へ返す。ネイティブ Tool 継続は追加の計上を伴う |
| ExternalAgent レビュー | 保存されるレビュー ID と親 Run。明示依頼、provider、Project、対象範囲を検査 | CLI、合計／無通信タイムアウト、並列集約。継続は条件を満たした過去レビューを指定する別要求 | CLI 結果・警告・失敗を保存。教材の schema や Claude の snapshot 対照は用途別。レビュー成功から採用や修正の完了は導けない |
| 隔離実装 | 仕様・ハッシュ・承認、基準 HEAD、実行 claim | 専用 Worktree と期限。評価／merge は別要求 | 検証済み隔離 commit と semantic acceptance、merge は別の段階。merge claim 後の失敗で `UNKNOWN` 等を残す |

[ChatExecutionService:892](../../src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java#L892) [RunController:60](../../src/main/java/dev/mikoto2000/rei/web/RunController.java#L60) [SubAgentRunner:917](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L917) [ChatGptSubAgentBackend:891](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L891) [PlanAppServerRpc:510](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L510) [ImplementationRequestService:398](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L398) [IsolatedImplementationService:516](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L516)

| 経路 | 停止要求と確認の境界 | 再開と結果不明 |
| --- | --- | --- |
| 通常チャット | ホストは購読・Tool・子に停止を伝え、キャンセル済み Run の結果や mailbox を通常採用しない。HTTP 切断から提供者停止は判断不能 | Checkpoint／待機再開と固定接続の再検証。Goal・Scheduler の不明結果には専用復旧処理 |
| Local | 親・子の停止、タイムアウトで購読と Tool worker を停止へ導く。既に起きた Tool の副作用は残り得る | durable 有効時、操作記録・世代・消費枠を保つ。未確定操作は reconciliation を要求。再開は別の子 Run を claim |
| Plan HTTP | 送信前取消の確認と送信後の不明を区別。通信切断／期限でリモート実行が継続し得る | 結果不明を自動再送しない。グループや修復は承認済み計画の一部 |
| App Server | `turn/interrupt` を試行し通知から観測。送信済みで停止が確認できない場合は不明。プロセスを閉じる操作とサービス側停止は別 | RPC trace を診断に用いる。汎用の thread resume は公開しない。`turn/interrupt` の送信や RPC 応答だけで停止を確定せず、対応する thread/turn の interrupted 通知を待つ分岐がある |
| Codex / Claude CLI | 監視側はプロセスと検証済み子孫の片付けを試みる。CLI の `CANCELLED`／タイムアウトはサービス側の停止受領を表さない | 永続 `STARTED`／継続 claim により未確定を識別。`ExternalAgentResult.Status` 自体には `UNKNOWN` がない。再レビューと既存セッション継続は個別経路 |
| 隔離実装 | キャンセル時に親 merge を行わない。merge 開始後は one-shot 記録と Git の事後調査が必要 | 保存済み仕様・receipt と status は照会できる。外部への確定不能な再送・merge の自動再試行を安全な再開として扱えない |

[CommandCancellationService:18](../../src/main/java/dev/mikoto2000/rei/core/service/CommandCancellationService.java#L18) [ChatExecutionService:978](../../src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java#L978) [RunLlmConnectionFactory:326](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L326) [DurableSubAgentRepository:489](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L489) [ChatGptSubAgentBackend:1010](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1010) [PlanAppServerRpc:510](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L510) [ExternalAgentProcessRunner:33](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentProcessRunner.java#L33) [ExternalReviewRepository:118](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L118)

`SUBAGENT_*` は子の状態を親 Run へ伝える。`DELEGATION_*` はレビューの業務結果も担う。ストリーム進捗・Run 端末通知・使用量イベントの保存や投影は上位で消費される。後続の選択肢を残すには、`停止要求`、`確認済み停止`、`確認不能`、`外部応答終端`、`成果検証済み`、`上位完了` をそれぞれ保持する必要がある（調査者による推論）。[AgentEventType:8](../../src/main/java/dev/mikoto2000/rei/event/AgentEventType.java#L8) [ChatGptSubAgentBackend:1477](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1477) [WebApiEventMapper:17](../../src/main/java/dev/mikoto2000/rei/web/WebApiEventMapper.java#L17)

## 承認待ちの見え方

通常 Run は続行可能な承認を `ApprovalContinuationService` へ記録する。Plan 子の受領型は承認待ちの独立 enum を持たず、読取・送信の権限例外に分類済み診断を付け、親／承認システムへ判断を戻す。Codex 仕様付き実装は実装要求そのものの `AWAITING_APPROVAL` を保持する。継続入力、承認操作、業務台帳の状態を UI の単一「待機」で表せても、内部の再開条件は異なる。[ApprovalContinuationService:304](../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationService.java#L304) [ChatGptSubAgentBackend:1024](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1024) [ImplementationRequestService:384](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L384)
