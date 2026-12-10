# Backend Contract Test と自己レビュー

今回の成果はテスト設計。既存テストのソースと fixture を読み、実行テストや SDK 導入は行っていない。後続は変更直前に Characterization Test を固め、t_wada 流の TDD と細粒度コミットで進める。

| テスト層 | 障害注入・期待する結果 |
| --- | --- |
| 全 Backend 共通／host fixture | 未認可 request、未確認必須能力、Profile・認証登録・課金先・scope／snapshot の差し替え、許可期限切れを拒否。旧 grant／一回承認の再利用と昇格、未知・一時不可からの別 Backend 切替を拒否。秘密と生例外の非露出を確認 |
| 共通／永続ストア | claim、枠、承認と intent の確定前には dispatch なし。開始後・送信直後・結果保存直前の障害、lease 失効と旧 worker の競合を注入。不明を保持し自動再送しない。保存後通知前は通知だけ再発行 |
| 共通／観測 fixture | callback 早着・遅延・重複・順不同、event stream の終了、停止と成果の競合、close の冪等性、副作用終了とローカル待機の分離をテスト。遅延成果の採用を防ぐ |
| 共通／会計と運用 | 累積・増分・terminal の二重計上、未報告、拘束の二重解除、遅延使用量、外部曝露と並列枠を確認。U3 の人間承認・二重費用表示・別 ID・追加枠と未確定書込／merge 拒否を検証 |
| 能力別／adapter fixture | Stop ACK と対象 terminal の乖離、lookup not supported／unauthorized／timeout の区別、異なる session 所有者の拒否、resume に副作用がある場合の claim、対応範囲内のキー照会、期限切れの冪等キーを検証。未対応操作の呼出し自体を防ぐ |
| 実環境で別途検証 | CLI/RPC の実プロセス隔離・ネットワーク・cwd、外部 Runtime / 推論通知の相関、SDK 設定と OS 強制範囲、サービス時間・料金・確実な usage。fixture で実際のサンドボックスや課金上限を証明しない |

既存試験からは以下を先に特性固定する。[SubAgentRunnerTest:1310](../../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L1310) [ChatGptSubAgentBackendTest:731](../../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L731) [ExternalReviewHistoryTest:212](../../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java#L212) [PlanAppServerClientTest:247](../../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L247) [ExternalAgentProcessCleanupTest:24](../../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentProcessCleanupTest.java#L24)

## 設計自己レビュー

| 観点 | 確認結果・残る課題 |
| --- | --- |
| 基本設計 | U1〜U4 と R1〜R4 を基本設計へ反映。旧 ExternalAgent 固有データと共有 / 安全記録を分離。追加の利用者判断はない |
| SPI と再利用 | 最小の実行 SPI と少数の追加契約。型付き Profile を解決した後に変換し、ベンダー SDK を共通層に持ち込まない。既存 Run／Goal／DAG／Scheduler／Dot、権限、Tool Loop、budget を再利用 |
| 障害と安全 | 発行意図と claim による一回性、恒常許可の失効、停止と採用、未知後の承認済み新規委譲を分離。DB と外部処理の原子性は保証できず、不明確認と照合の UX が残る |
| 予算・永続化 | Strict の保証を実効強制に限定、未知の会計と運用解除を区別。既存 store 上のトランザクション境界を実装前に特性検証する |
| 保守性 | ディスカバリーと durable schema を先取りせず、SDK・CLI の能力差を条件付きテストで表す。静的設計なので OS、外部停止、実費、提供者の照合は未検証 |

追加調査は、外部操作を重複排除できない場合の性質、runtime の実効 filtering と権限外のネットワーク、公開 SDK の stop 相関、共有保存先の一回性を優先。phase 1-F のリリースゲートに反映する。

R5〜R9 の追加ケースを含める。ArchUnit による生 transport 依存検査、早期／遅着起動、証拠の重複と欠落、曝露枠の二重承認、生成境界と改ざん要求を検証する。 [R5〜R9](review-r5-r9.md)
