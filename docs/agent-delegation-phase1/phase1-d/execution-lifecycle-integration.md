# 試行の保存境界・停止・復旧

## 保存と所有

| 対象 | 提案する配置 |
| --- | --- |
| Run ID・所有者・可視状態 | 既存 `RunRegistry.registerChild` と `AgentRunContext`。子 Run が必要な場合だけ登録。既存の 30 分保持や短期状態を未確定外部操作の殺到防止に使わない。Goal・Task Manager が論理業務の所有者 |
| 最小の耐久試行集約 | Attempt ID、Delegation と既存 Run 参照、計画 fingerprint / 参照、状態版、所有 lease と fencing epoch、発行済み operation claim、受理した終端・曝露・usage 保留、通知位置。Delegation、Receipt、Evidence、Validation は通常は値または参照。単独で寿命を持つ承認・外部 Session 参照・Checkpoint だけ既存所有者または必要最小限の別ライフサイクルに置く |
| 承認・共有予算 | `ToolApprovalRepository` / 承認続行および Goal／Run の既存予算。別保存先を利用する場合も操作 ID で相関し、準備と確定を照合できる境界を用意 |
| Checkpoint と通知 | Local の `DurableSubAgentRepository`、既存 Checkpoint を再利用。ホストによる確定の投影は `AgentEventBus`。通知履歴の保持をもって試行状態の原本にしない |

新規の汎用 Repository 群を作る理由はない。既存 SQLite 上で試行／操作の版付き情報を保持する拡張を第一候補とする。現状の Run と durable 子が共通の発行 claim・承認消費・予算予約を一貫して確定する仕組みは確認できていない。既存実装がこの整合性を満たせない場合だけ、最小の試行・操作保存境界を追加する。物理スキーマは Phase 1-F。[RunRegistry:102](../../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java#L102) [RunRegistry:359](../../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java#L359) [AgentRunContext:20](../../../src/main/java/dev/mikoto2000/rei/core/chat/AgentRunContext.java#L20) [DurableSubAgentRepository:297](../../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L297) [AgentEventBus:8](../../../src/main/java/dev/mikoto2000/rei/event/AgentEventBus.java#L8)

## 状態更新と発行

ホストだけが永続状態を更新する。初期準備では所有・計画・必要承認を永続化し、発行直前に operation ID、旧版、lease、期限、実効 capability、承認根拠、予算を照合する。承認消費と予約・発行意図・claim は単一の確定境界を持つ。別 store の準備は可だが確定記録が読めるまでは許可ハンドルを発行しない。部分障害の復旧は同じ operation key で準備を照合する。外部 I/O は DB と原子的に commit できない。

認可済み transport で一意の claim を得た実行だけが、同じバイト列／公開範囲と宛先に発行できる。lease epoch をローカルで再検査し、古い worker の新規発行を塞ぐ。最後の検査から外部着信までの競合は残るので、古い claim があるときは新 worker が照会・停止はできても同じ操作を再送できない。旧 worker の通知は所有更新に使わず、相関が取れた観測だけ復旧側の受領口から追加する。冪等キーがある場合も、適用範囲や二重副作用防止の根拠なしに再送しない。

| 操作 | 所有境界と失敗時 |
| --- | --- |
| 停止 | ホストが採否フェンスを先に確定し、`StopControl` の scope を検査。対応外なら待機解除し、外部停止は不明。Stop ACK と同 turn の終端を別に保存 |
| 待機解除／close | ホスト observer／資源だけを閉じる。外部処理・曝露・費用を消さない |
| Resume | 保存済み点、同一 Profile、認可、残枠を検証し、新 attempt と predecessor を作る。追加処理が起きる resume は発行 gate の対象 |
| Continuation | 同一外部 Session への新入力・新 turn。セッション所有と既知終端、承認と予算を再検査。外部 SDK の既存セッション attach を読み取りとみなさない |
| Retry | ホストの判断だけ。関連操作が未送信または安全な終端と確認できた場合に新操作・新予約。実行残存が不明なら行わない |
| Reconcile | 読み取りの状態照会・再取得、または人間の根拠追加。能力無しは不明を保存。操作を自動再発行しない |
| U3 | 旧 Delegation/Attempt の不明と曝露を保持し、別 Delegation/Attempt に例外決定・照合・業務影響根拠を紐付ける。旧副作用が未確定なら拒否。新規の許可・承認・予算・一回性を独立評価 |

完了・停止が競合する場合は、結果受領ではなく Workflow の採否と停止フェンスを同じ版で裁定する。確定版の後に利用者へ通知し、永続キーで再配送を許容する。単なる Backend の成功から commit／merge は行わない。

## 障害境界のシーケンス

### 1. 意図保存前の障害

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    W->>J: 準備と予算の検査
    Note over W,J: intent の commit 前に障害
    R->>J: 操作意図と claim の有無を検査
    J-->>R: intent なし
    R->>J: 未発行として準備予約だけを照合
```

### 2. 意図保存後・物理送信前の障害

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    W->>J: 承認消費・予約・発行意図を確定
    J-->>W: 送信許可
    Note over W,B: 呼出し前に障害
    R->>J: 外部発行の有無は再起動から証明不能
    R->>J: 送信の可能性あり、照合待ち
```

### 3. 送信直後の切断

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    W->>J: 発行意図を確定
    W->>B: 操作発行
    Note over B,W: 応答前に通信が切断
    W->>J: 受付・成果・usage は不明
    R->>B: 対応能力がある場合だけ読取り照会
```

### 4. 外部処理中のホスト障害

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    W->>J: 外部の受付参照を保存
    B-->>W: 稼働観測
    Note over W: 障害でハンドルを喪失
    R->>J: 参照と予約を復元
    R->>B: 照会し、必要なら新たに認可した停止要求
    R->>J: 既知の範囲と不明を保持
```

### 5. 結果受領後・保存前の障害

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    B-->>W: 結果と終端証拠
    Note over W,J: 受領データを commit する前に障害
    R->>J: 保存なしを確認
    R->>B: 安全な再取得に対応する場合だけ照会
    R->>J: 再取得結果または不明を保存
```

### 6. 保存後・通知前の障害

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    W->>J: 状態版と通知キーを同時確定
    Note over W,J: 通知前に障害
    R->>J: 保存済み状態と未通知キーを復元
    R-->>U: 同じキーで通知
```

### 7. 停止要求と結果受領の競合

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    par 停止要求
        U->>W: 取消
        W->>J: 採否フェンスを比較更新
    and 結果が到着
        B-->>W: 終端と結果
        W->>J: 観測と受領を保存
    end
    W->>J: 採用に必要な版と有効フェンスを再検査
    W-->>U: 先行した裁定と停止確認範囲を表示
```

### 8. lease 失効と別 worker

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    W->>J: epoch 付き発行意図を claim
    Note over W,J: worker の lease が失効
    R->>J: 新 epoch で照合役を claim
    J-->>R: 旧発行意図が残存
    R->>B: 既存操作の読取り照会
    R->>J: 証拠を追記し、新規発行は行わない
```

### 9. 不明後に人間が新規実行を許可

```mermaid
sequenceDiagram
    participant U as 人間または通知先
    participant W as 実行 worker
    participant J as ホスト記録
    participant B as Backend
    participant R as 復旧 worker
    R->>J: 旧 attempt への照合と副作用評価を保存
    R-->>U: 不明と二重費用を提示
    U->>R: 新計画への例外承認
    R->>J: 旧状態を保持、新 Delegation と Attempt に相関
    R->>J: 独立した認可・送信承認・追加枠と claim を確認
    R->>B: 新操作を発行
```

[Copilot の終了後の監査と採用フェンス](../implementation-progress/review-r41-r45.md#r41)。

Codex CLI の発行後は、stdin 送信・両出力の受領・成果採用を独立して扱う。 [R47 の発行境界と有限待機](../implementation-progress/review-r46-r50.md#r47)
