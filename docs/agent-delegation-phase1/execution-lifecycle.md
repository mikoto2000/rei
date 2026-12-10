# Phase 1-B 実行ライフサイクル

推奨案。論理委譲を再試行しても Delegation ID を変えず、実行開始・引継ぎごとに新しい Attempt ID と predecessor を関連付ける。子 Run を記録する場合はその Run ID も別列に持つ。Project、Session、元の親 Run は所有権の基準。後続操作を発行した Run、Workflow／DAG ノード、Checkpoint と Approval は型付き参照で保持する。外部参照は Backend、環境、認証登録、Session／Thread、操作／Turn の名前空間で照合する。[RunRegistry:21](../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java#L21) [DurableSubAgentRepository:297](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L297) [ExternalReviewRepository:92](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L92)

## 保存する事実と更新規約

単調な試行台帳を中心に、独立して更新される観測を必要な箇所だけ分ける。以下は物理 schema ではなく、許される更新とその前提。ホストは試行の版と所有 lease を照合して追記し、既存 Run の投影へ確定状態を再通知できるようにする。試行の最新観測と通知位置を保存し、完全な Event Sourcing は要求しない。

| まとまり | 代表値と遷移 |
| --- | --- |
| 受付と計画 | 受付済み → 計画固定 → 実行資格あり。認可は拒否／確認待ち／許可／失効の決定履歴。拒否・失効は前段階に戻さず、新計画／または同一計画の新承認を明示 |
| 実行試行 | 準備済み → 開始意図を保存 → 終端観測または照合待ち。外部境界を通る操作単位に `未送信を証明`／`送信の可能性`／`外部受付を確認` を保持。ローカル Tool の副作用は外部送信と区別して操作記録を作る |
| Backend 観測 | 未観測、稼働、成功・失敗・中断の終端。実行機構／外部プロセス／外部 Runtime／推論は証明されたスコープを併記。観測順と受信順を分け、遅延した稼働通知で確定を巻き戻さない |
| ホスト待機と停止 | 待機・待機解除・ホスト処理終了。停止要求 ID と締切、受付／拒否／対象不明の応答、観測範囲付き停止証拠を保持。待機解除やプロセス終了は外部停止の代用にしない |
| 成果 | 未受領 → 受領記録 → 段階別検証（合格・不合格・適用外・未確認） → タスク完了条件 → Workflow の受け入れ。取消競合は採否権を停止側に移し、遅延成果を隔離する |

開始意図が保存されていなければ当該操作は dispatch できない。dispatch 直前に crash する窓も `送信の可能性` として扱う。未確定の書込・外部更新・commit・merge が残る間は、新規派遣で迂回できない。U3 の例外は旧記録を残す独立した新規委譲として扱う。外部の「完了」イベントだけでホストの成果状態を更新しない。終了根拠が矛盾すれば矛盾を保存して照合へ回す。表示は「承認待ち」「実行中」「停止確認待ち」「結果不明」「検証中」「部分成果あり」「受け入れ済み」などへ射影し、停止確認済みの範囲を必要時に表示する。[U3 の契約](execution-recovery.md)

## 通常の委譲と承認待ち

```mermaid
sequenceDiagram
    participant P as 親 Run / Workflow
    participant H as ホスト
    participant A as 利用者 / 承認
    participant J as 永続記録
    participant B as Backend
    P->>H: 論理委譲の受付
    H->>J: 所有権と凍結計画を保存
    opt 個別の承認が必要
        H->>A: 宛先・範囲・費用・計画を提示
        A->>J: 計画に束縛した承認
    end
    H->>H: 現行ポリシー・登録・計画を照合
    alt 同じ計画が実行可能
        H->>J: 予算予約・承認消費・開始意図を保存
        H->>B: 計画で許可された操作を派遣
        B-->>H: 受付・実行観測・結果
        H->>J: 観測と結果を保存
        H-->>P: 永続版に対応する Receipt
    else 失効・変更・拒否
        H->>J: 派遣なしで停止または再計画
    end
```

送信や外部副作用を発行する claim を比較更新し、承認消費と予約を一貫させる。可能なら同じコミット単位に保存する。別保存先を使う場合は recoverable な intent、確定前の派遣禁止、失敗時の照合を契約とする。SDK の session 作成自体が外部操作を起こす場合、その作成も対象に含める。リース期限切れはローカルの所有者喪失を表し、未知の操作の引継ぎ許可にはならない。

## 結果検証と成果の受け入れ

```mermaid
flowchart TD
    T["Backend 終端の観測"] --> R["未信頼 Result の保存"]
    R --> S["形式と Role スキーマ"]
    S --> E["引用と実行証跡"]
    E --> M["必要な意味検証"]
    M --> C["タスク完了条件"]
    C --> W["Workflow が成果を受け入れる"]
    S --> X["検証失敗または検証不能"]
    E --> X
    M --> X
    C --> Y["部分結果として表示"]
    W --> G["副作用は別の認可を評価"]
```

終端通知と結果は順不同で保存できる。検証・受け入れは結果 hash と検証ルール版・根拠に束縛する。部分結果は完了したスコープと根拠を持ち、独立採用が Workflow で許可される時だけ利用する。検証不合格の修復は事前に許可された回数・送信範囲・新規操作予約内で実行する。根拠にない完了、未検証成果、未知の副作用を成功扱いしない。[SubAgentRunner:917](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L917) [ChatGptSubAgentBackend:1297](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1297)

## 記録と通知

| タイミング | 先に保存する事実 |
| --- | --- |
| 受付・承認待ち | 受付相関キー、所有者、スコープ、計画 fingerprint、承認状況、期限 |
| 外部操作の前 | 試行 ID、lease、計画参照、操作 ID、idempotency key と適用条件、予約、承認消費、送信意図。送信本文は必要最小限の保護保存 |
| 受付通知・停止・結果 | 外部参照、観測ソース、時刻、範囲・確度、応答参照と hash、停止の採否フェンス、使用量観測 |
| 検証・照合・終端 | 根拠付き verdict、未知の内訳・残枠、照合主体、終端理由、Webhook／表示等の通知発行位置 |

永続した版を通知の基準とし、再起動時は保存済みの実行状態から冪等に通知を再発行できるようにする。購読途切れや同じ通知の再配送を外部操作の再発行に使わない。通知未達と操作未実行を別の事実として保存する。[復旧](execution-recovery.md) · [予算](budget-accounting.md)

## 承認待ちの間に設定が変わる場合

```mermaid
flowchart LR
    P["計画を承認待ちとして保存"] --> A["人間が計画を承認"]
    A --> S["旧版の実効条件・認証登録を再検査"]
    S -->|同一かつ有効| D["同計画を claim して実行"]
    S -->|有効条件の変更| N["新しい計画を提示"]
    S -->|利用不可| X["派遣せずに停止"]
```
