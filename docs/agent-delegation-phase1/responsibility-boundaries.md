# Phase 1-A 責務と依存

決定済み方針を責務に当てはめた概念図。矢印は実行責任の呼び出し方向を示す。

```mermaid
flowchart TD
    Chat["通常チャットと既存 Run"] --> O["Orchestration"]
    Goal["Goal / Scheduler / Dot"] --> O
    O --> W["ホスト Workflow"]
    W --> F["委譲受付と試行調整"]
    F --> P["計画解決・認可・実効能力"]
    F --> L["試行台帳・予算・復旧"]
    F --> B["Backend アダプター"]
    F --> V["結果検証"]
    V --> W
    B --> R["Rei Runtime"]
    B --> E["外部 Runtime"]
    R --> I["既存 LLM Provider"]
    Chat --> I
```

| 境界 | 推奨する担当 |
| --- | --- |
| Orchestration | 人間・親 Run・Goal・Scheduler・Dot の受付、親制約、依存関係、承認再開の入口、利用者向け投影 |
| Workflow | Role と完了条件の選択、並列・DAG の業務ルール、レビュー採否、隔離 Workspace、テスト・独立評価・commit／merge |
| 委譲共通処理 | 計画、認可、予算、試行台帳、停止・証拠、結果の型・範囲検証。調整役は個別サービスを呼び、プロトコルや業務判断を埋め込まない |
| Backend | 固有の起動と接続、実行・停止・照会、実効設定の証拠、外部の ID、usage やエラーの変換。親や Workflow の成功を決定する権限は持たない |
| LLM Provider | 推論リクエストの構築と transport、接続・モデル・推論能力。外部 Runtime の子の会話や停止契約を所有しない |
| 通常チャット | 既存 Agent ループ・LLM・履歴・Run admission を維持。既存ツールの入口から委譲要求を出す |

**Plan HTTP の位置付け。** 現行の外部子はホスト側が snapshot 分割、推論反復、応答検証を管理するため、Rei が管理する制限付き推論実行として扱う。Plan の HTTP transport を直接 Runtime と呼ばない。Local の任意 Tool ループとは能力・送信契約が違うため、Phase 1-D で同じ Rei 実装クラスへ併合する前提を置かない。App Server は外部 turn と限定 callback を持ち、通常チャットの Plan は既存の固定 Responses 接続として維持する。[PlanInference:12](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanInference.java#L12) [ChatGptSubAgentBackend:68](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L68) [PlanAppServerClient:32](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L32) [PlanRequestChatModel:11](../../src/main/java/dev/mikoto2000/rei/llm/PlanRequestChatModel.java#L11)

DAG と並列レビューは委譲先と結果の採用条件を Workflow が決める。末端の試行受付、予算と取消は共通処理を利用する。隔離実装は仕様の確定、提案、ホスト検査、独立評価、承認済み merge を別操作にし、Backend に Project の取り込み権限を渡さない。[適用可能性](backend-applicability.md)
