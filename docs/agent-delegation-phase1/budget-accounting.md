# Phase 1-C 予算・使用量・共有枠

推奨案。予算は計画に対する許容上限で、予約は試行／操作ごとの仮確保、使用量は根拠つきの事後観測。提供元が通知する概算とホストが強制できる値を区別する。

| 単位 | 責任・保証 |
| --- | --- |
| 論理タスク数 | Workflow の受付時に按分し、同じ Delegation の Retry で増やさない |
| Backend 実行試行・turn | ホストが開始前に確保。外部 turn の内部推論回数とは別。Continuation は新しい送信枠 |
| LLM 呼出回数 | Rei では実際の推論直前に予約し、修復・意味検証・再計画と共有。外部内部の不透明な呼出は観測できた範囲のみ |
| Tool 呼出回数 | れいが介在する Tool の開始前に予約。外部組み込み Tool は強制の証拠がある場合に保証 |
| トークン | input/output/total の意味、合算・累積、適用範囲を保持。合計上限は安定した事前拘束が証明できる場合のみ |
| 推論時間 | 報告された推論時間とホスト待機時間を分ける。並列の合計と壁時計時間は異なる |
| 全体期限・並列数 | 絶対期限は待機、キュー、反復を含む。ホスト稼働枠と、外部で未確定の同時実行曝露を別に管理。ホスト期限は外部処理時間の上限を証明しない |
| 外部利用枠・金銭 | アカウント単位の quota、課金単位、通貨、見積と確定値を保存。価格表・単価・内部呼出数が不明なら厳密上限を宣言しない |

## 予約と事後会計

- 計画受付で絶対期限と上位枠を確定し、各操作の開始前に試行／操作 ID で予約する。Goal／親 Run／DAG／兄弟の共用枠は同一の原資を参照し、並列予約は競合で二重計上しない。子への枠割当は再生産可能な新予算を意味しない。
- 予約は claim の成立と共に永続化し、開始済み・消費確定・非消費証明による解放・使用量不明を区別する。dispatch 可能性が生じた後の timeout、失敗、取消、ホスト障害では自動返金しない。ホスト worker の解放と外部稼働曝露の解放を別々に判断する。
- usage は観測元、provider call/turn/session、登録、単位、増分／累積、観測時刻を記録。累積の場合は同じ範囲の確定 baseline と差分を照合し、重複通知・再開・終了通知との二重計上を防ぐ。後日判明する使用量は照合で確定する。
- 予約や消費が保存された後にクラッシュしたら、再起動時はその版を復元する。派遣意図が無いことを証明できる予約は回収可能。未確定予約は拘束し続け、手動判断でも履歴上の未知を確定ゼロへ変換しない。
- Retry／Continuation／修復は残予算から新規消費。Resume は既存消費と保留枠を継承する。DAG の独立枝だけを続ける場合も全体の期限と共有予算をリセットしない。

厳密上限の予算には、その単位を事前強制できる Backend／設定を要求する。事後 usage だけの Backend は、試行数・期限・公開範囲を制限した別の運用枠でのみ許可し、上限超過可能性と課金先を利用者に示す。暫定案は opt-in。外部内部のトークンや費用の「推定上限」を安全上の境界に使わない。

現行資産は予約・未知の扱い・保存 ledger の単位で再利用する。Profile の要求モデル別時間集計は診断用で、課金台帳の代わりにできない。[OutputLimitRunBudget:11](../../src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java#L11) [StandaloneSubAgentBudget:14](../../src/main/java/dev/mikoto2000/rei/subagent/StandaloneSubAgentBudget.java#L14) [DurableSubAgentRepository:352](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L352) [SubAgentRunnerTest:1351](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L1351) [PlanAppServerClientTest:204](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L204) [差分調査](phase0-delta-assessment.md)
