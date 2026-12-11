# 結果・Receipt・Evidence・イベント・エラー

```java
record BackendReport(AttemptId attempt, BackendTypeId backend,
                     ObservationSummary terminalSummary,
                     List<BackendObservation> missingFacts,
                     List<UntrustedArtifactRef> artifacts,
                     List<UsageObservation> usage,
                     List<Diagnostic> diagnostics,
                     Optional<BackendDetailRef> detail) {}
record BackendObservation(ObservationKey key, AttemptId attempt, OperationId operation,
                          Optional<ExternalOperationRef> external,
                          Instant observedAt, Instant receivedAt, ObservationFact fact) {}
record Receipt(AttemptId attempt, long revision, PlanDigest plan,
               ExecutionAssessment assessment, List<EvidenceRef> evidence,
               List<UntrustedArtifactRef> artifacts) {}
record Diagnostic(ReasonCode reason, FailureStage stage, String safeMessage,
                  Optional<EvidenceRef> restrictedDetail) {}
```

`ExternalOperationRef` は種別／版、登録、Project／Session 所有、外部 runtime namespace と Session/Thread/Turn を保持。可変 SDK オブジェクトは含めない。`ExecutionAssessment` は送信確度、Backend 終端と信頼源、停止の確認範囲、ホスト待機、受領済み／不足の部品、未知の理由、usage 不明の内訳を投影。外部応答は部分成果や複数グループを持てる。`EvidenceRef` は時刻・源・指紋・証明範囲・対象参照に結ぶ。資料の引用が一致しても外部停止や命令の正当性を証明できない。

| 段階 | 所有者・保存条件 |
| --- | --- |
| 外部応答と観測 | アダプターは情報源と相関を保って返す。未信頼レスポンス・自己申告や自然言語から権限を生成しない |
| Receipt | ホストが停止／受付／結果の証拠を照合し、保存版とともに生成。結果の成功宣言や検証の代用にはしない |
| 検証 | ホストが形式、Role schema、証跡・引用、意味、完了条件の順に判定する。検証不能・不合格・部分成果は独立して保持 |
| 採用 | Workflow が該当成果 hash、検証の判定、許容した部分スコープで決定。停止の採否フェンス後の遅延結果は通常採用しない |

固有型を直接混ぜると共通層が SDK に依存する。自由 JSON は診断に便利でも認可・状態処理で誤解釈しやすい。**共通の型＋アダプター所有の版付き固有詳細への保護参照**を使う。例えば Plan の groups と remaining scope、RPC diagnostic、CLI parser 用の capped metadata は固有型の codec で保持し、共通処理は共通フィールドだけ読む。生の応答は保護・容量制約・保持期限を設け、秘密、認証ヘッダー、自由記述の例外を通常ログへ出さない。[ChatGptSubAgentBackend:187](../../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L187) [ExternalAgentResult:22](../../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentResult.java#L22) [SubAgentResultValidator:11](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentResultValidator.java#L11)

## 診断分類

| いつ／どこ | 診断と扱い |
| --- | --- |
| 計画・開始前 | 設定不正、認証失効、認可拒否、能力不足／不明、Backend 一時利用不可、サービス利用枠不足、ホスト予算不足を区別。未送信とできるのは intent のない境界または明示証拠がある場合 |
| 発行・実行 | 送信前失敗、送信状態不明、Runtime 終端失敗、ホスト待機 timeout、外部停止不明、結果未受領・不明を区別。例外種別から retry 可否を決めない |
| 結果・内部 | 形式不正、証跡・意味検証失敗、内部障害／保存・cleanup 失敗。明示した evidence と状態に基づき後続操作を判定 |

## イベントと投影

内部 SDK/RPC イベントは観測。受付や計画・意図・承認・停止要求・検証・照合・不明はホスト決定。外部受付、実行開始／進捗、推論、Tool 要求／完了、使用量、停止受付／確認、結果・終端は観測を正規化した後に、相関と証拠を検査して保存する。

- 対象は Project、親／子 Run、Attempt／Operation、外部 Session／Turn。stable event ID または provider 序数があれば発行元と scope を合わせて重複排除する。ID の無い受信を本文 hash だけで同値にしない。usage については [会計キー](budget-integration.md) を適用する。
- `observedAt` と `receivedAt` を持ち、時計時刻だけで順序を決めない。保存済み版、外部の安定序数、操作系列と確定した裁定を優先する。遅延した進捗が終端を戻さない。欠落・未知型は安全な診断として扱い、重要終端が未確認なら不明を残す。
- 臨界状態は commit とともに通知キーを保存し、その版を AgentEventBus に発行する。保存前の観測を最終 UI 状態に使わない。障害後は同じキーで再配送可能にしてリスナーは重複を許容する。リスナー解放はローカル待機の解放であり外部停止の証拠ではない。
- 既存 `SUBAGENT_*` と `DELEGATION_*` はホストが確定した版から投影する。子 Run の既存 `RunStatus` を見せるための投影と、attach 可能な観測・業務成果を分ける。通常 Chat のイベント形式はそのまま。統合と旧型の撤去は Phase 1-F。

[AgentEventBus:8](../../../src/main/java/dev/mikoto2000/rei/event/AgentEventBus.java#L8) [AgentEventType:8](../../../src/main/java/dev/mikoto2000/rei/event/AgentEventType.java#L8) [AgentEventChatModel:21](../../../src/main/java/dev/mikoto2000/rei/llm/AgentEventChatModel.java#L21) [WebApiEventMapper:17](../../../src/main/java/dev/mikoto2000/rei/web/WebApiEventMapper.java#L17)

最終報告の summary は観測終端位置、欠落範囲、終端候補の参照を持つ。missingFacts は逐次送出できなかった補完だけを含み、証拠範囲、矛盾、会計は同じ取り込み口で評価する。[R7](review-r5-r9.md)
