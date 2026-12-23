# Phase 1-B 停止と結果不明の復旧

推奨案。停止は利用者と親に対する採否フェンスを先に永続化し、実行機構への停止要求はその後に発行する。停止と成果受け入れが競合する場合は、同じ版への一回の決定で順序を確定する。受け入れ後に確定した取消は既存の副作用を巻き戻さない。

```mermaid
sequenceDiagram
    participant U as 利用者
    participant H as ホスト
    participant B as Backend
    U->>H: 停止要求
    H->>H: 採否を閉じ、期限つき要求を記録
    H->>B: 停止を要求
    B-->>H: 要求受付または拒否
    alt 対応する終端の証拠あり
        B-->>H: 対象 Runtime 操作の停止を観測
        H-->>U: 観測したスコープで停止確認
    else 証拠なし
        H-->>U: 待機終了、停止状態は不明
    end
    opt 遅延結果
        B-->>H: 結果または使用量
        H->>H: 照合用に保護保存し、通常採用しない
    end
```

| 証拠源 | 確定できる範囲 |
| --- | --- |
| 購読 dispose、ホスト worker と子の終了 | ホストの待機・処理の境界。Tool が既に起こした副作用は別の記録で確認 |
| OS の exit／ProcessHandle | 対象プロセスの終了。子孫やサービス側は別。PID と起動識別子を照合 |
| SDK 応答で停止要求を受付 | 要求が認識されたこと。終端は別の観測を要求 |
| 認証済み RPC の該当 thread/turn の interrupted 終端 | Runtime の該当操作の停止。推論サービスの停止や精算は、提供者が別に証明した範囲に限定 |
| 提供元の相関付き推論終端／照会 | 観測対象範囲での停止・結果。契約に明記された範囲のみ採用 |
| タイムアウト、回線切断、イベント未着 | 停止と結果が不明。明示的に後続照合へ回す |

[CommandCancellationService:18](../../src/main/java/dev/mikoto2000/rei/core/service/CommandCancellationService.java#L18) [ExternalAgentProcessRunner:33](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentProcessRunner.java#L33) [PlanAppServerRpc:510](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L510) [ChatGptSubAgentBackend:1010](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1010)

## 外部送信後の結果不明と照合

```mermaid
flowchart TD
    A["操作意図と予約を保存"] --> S["外部へ送信"]
    A --> U["意図保存後のホスト障害"]
    S --> N["通信切断・期限・保存前障害"]
    U --> Q["再起動時に照合待ち"]
    N --> Q
    Q --> V["対応 ID で状態や結果を照会"]
    V --> K["確証があれば結果・使用量を別々に確定"]
    V --> X["確証がなければ不明を維持"]
```

| 障害位置 | 取り扱い |
| --- | --- |
| 送信前キャンセル、dispatch intent なし | 未送信。作成済み準備副作用と予約を点検し、非消費が証明できる単位だけ解放 |
| intent 保存後の障害、送信直後の切断、実行中 timeout | 送信の可能性あり。lease の再取得だけで再送しない |
| CLI exit、外部受領後で永続化前に障害 | exit で応答が取得できるとは限らない。外部再取得または検証可能な作業記録から照合する |
| 副作用、使用量、merge が不明 | 影響範囲ごとの報告を分離。Git の ref・対象 commit・blocker・claim を読み取り照合。usage はサービス側の相関付き情報がなければ未知 |

正確な operation key、宛先・登録世代、期間、同一 payload まで提供者が保証する範囲では、同じ操作の照合や冪等な再提示が可能。キーは照会能力や課金重複防止を自動的に意味しない。契約の期限切れ・不明・利用不能では、読み取りの手動照合と不明表示を維持する。対象の実行 ID を知らない場合は、事前操作キーで検索できることを能力として別に確認する。外部データから終端を再取得しても、取消済み成果を通常採用へ戻す根拠にはしない。[DurableSubAgentRepository:489](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L489) [IsolatedImplementationService:516](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L516)

## 再開・継続・再試行

```mermaid
flowchart LR
    C["検証済み Checkpoint"] --> R["Resume"]
    R --> A["新しいホスト試行 / 継続点を記録"]
    E["終端した外部セッション"] --> N["Continuation"]
    N --> B["同じセッションへの新規 turn"]
    F["安全に終端した旧試行"] --> T["Retry"]
    T --> D["新しい試行と新しい派遣"]
    U["結果不明の旧試行"] --> Q["Reconcile"]
    Q --> F
```

`Reconcile → Retry` は照合で安全な終端が確認できた場合の矢印。U3 の明示的新規実行は別操作。旧試行を不明のまま保持する。

| 操作 | 条件と能力 | 権限・設定・予算 | 関連付け・表示 |
| --- | --- | --- | --- |
| Resume | 再開点が検証可能で、保留中の副作用を解決済み。ホスト checkpoint 復元または対象限定の Runtime 能力 | 同じ計画・登録・モデル選択方式で再認可し、残枠から追加予約。失効時は再承認。設定変更は新計画 | predecessor と checkpoint を紐付け、復元点と残枠を表示 |
| Continuation | 観測可能な既存セッションへの追加 turn。前の実行が新しい副作用と競合しない | 既存セッションと宛先を固定し、新規入力を認可・必要なら承認。追加枠を消費。設定変更は明示的新計画 | session/turn と前回 ID を紐付け、何を追加送信するか表示 |
| Retry | 未送信が証明済み、または既知の終端で副作用の重複を排除できる | 新しいキーと試行。計画を再認可し新たな予約。変更がある場合は人間の許可と再承認。消費を返金した前提にしない | 同じ論理委譲の新規試行として以前の診断を保持 |
| Reconcile | 送信・停止・成果・副作用・使用量が不明。照会能力が無ければ読み取りによる手動確認 | 読取り権限で照会。課金を伴う照会は予算・承認の対象。派遣・merge を発行せず、確認者と根拠を保存 | 元の試行に観測を追加して表示。外部状態、利用量、採否を個別表示 |

通常チャットの `/resume` は既存の Run／Checkpoint 操作。委譲の四操作を同じ文字列や単一操作に割り当てる詳細は Phase 1-E 以降へ引き継ぐ。[ResumeCommand:24](../../src/main/java/dev/mikoto2000/rei/checkpoint/ResumeCommand.java#L24) [SubAgentDagService:218](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java#L218) [ExternalAgentDelegationService:620](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L620)

## 再起動から照合まで

```mermaid
sequenceDiagram
    participant W as 新しいホスト worker
    participant L as 試行・予約台帳
    participant R as 外部 Runtime または Git
    W->>L: 旧 lease、操作意図、予約を確認
    L-->>W: 外部派遣の可能性あり
    W->>R: 読み取り照会
    R-->>W: 終端と副作用の証拠、または照合不能
    W->>L: 範囲付き確定または不明を保存
```

## Resume の実行条件

```mermaid
flowchart LR
    C["Checkpoint と predecessor を照合"] --> V["保留副作用・登録・承認・残枠を照合"]
    V -->|継続可| A["新しい試行に復元点を記録して続行"]
    V -->|未解決| H["派遣せず承認または照合へ"]
```

## Continuation の実行条件

```mermaid
flowchart LR
    C["既存セッションと直前の終端を照合"] --> V["追加入力を同じ宛先に束縛"]
    V --> A["再認可・必要な承認・予算を記録"]
    A --> X["同セッションの新規 turn を送信"]
```

## U3 照合不能後の明示的新規実行

旧 Delegation と Attempt は不明のまま保持し、新しい Delegation と Attempt に別 ID を発行する。新しい Delegation は旧 Attempt、照合結果、業務上の影響判定と人間の例外決定を指す。例外決定は新計画・旧試行の版・承認者と期限に束縛し、一回だけ claim する。

照合を試み、旧処理の並行継続を想定しても重複による重大な副作用が無いことを根拠付きで確認する。読み取り専用という表示は根拠にならない。書込・外部更新・commit・merge の未確定は例外対象外。二重費用を提示し、人間による決定に加え、新計画の通常認可、外部送信承認、追加予算と並列枠を独立評価する。恒常許可、親 LLM、Scheduler に例外決定を委任しない。旧試行の拘束や状態を補正しない。
