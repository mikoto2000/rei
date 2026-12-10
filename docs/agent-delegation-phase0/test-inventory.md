# テストによる保証

テスト確認済みはソースによる確認。分類は、実コードを接続しているか、外部境界を代替しているかを基準にした。静的に照合したテストがサービスの現在の挙動を実証するわけではない。

| 契約 | テストと観測範囲 | 残る境界 |
| --- | --- | --- |
| 通常接続・Responses Policy | transport fixture が pinning、注入クライアントでの制限回避不可、送信前拒否、選ばれた接続への送信、全体期限を確認。[PinnedResponsesTransportTest:55](../../src/test/java/dev/mikoto2000/rei/llm/PinnedResponsesTransportTest.java#L55) [PinnedResponsesTransportTest:129](../../src/test/java/dev/mikoto2000/rei/llm/PinnedResponsesTransportTest.java#L129) [PinnedResponsesTransportTest:150](../../src/test/java/dev/mikoto2000/rei/llm/PinnedResponsesTransportTest.java#L150) [PinnedResponsesTransportTest:269](../../src/test/java/dev/mikoto2000/rei/llm/PinnedResponsesTransportTest.java#L269) | 実プロバイダーの対応・利用量・切断後停止。ライブ用シナリオの存在と本調査での実行を区別 |
| Local 子の許可・証跡 | 実 runner と fixture の callback/model で Tool の制約、証跡の採取、親承認の一回性、MCP read-only を確認。[SubAgentRunnerTest:1111](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L1111) [SubAgentRunnerTest:654](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L654) [SubAgentRunnerTest:929](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L929) [SubAgentParentApprovalTest:30](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentParentApprovalTest.java#L30) | 権限切替と承認続行の競合、外部プロセスの境界 |
| Local 検証・修復・予算 | 修復しても証跡を再実行せず、上限とエラーを保持。実親チャット・Goal 連携テストが共有消費を確認。[SubAgentRunnerTest:560](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L560) [SubAgentRunnerTest:1351](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentRunnerTest.java#L1351) | 全連携・消費不明経路での一貫性 |
| Local durable / DAG | SQLite・fixture。再起動、所有者喪失、保留 Tool、残予算、別グラフの代入拒否を確認。[DurableSubAgentRepositoryTest:128](../../src/test/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepositoryTest.java#L128) [DurableSubAgentRepositoryTest:152](../../src/test/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepositoryTest.java#L152) [SubAgentDagServiceTest:252](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java#L252) [SubAgentDagServiceTest:288](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java#L288) | ホスト kill 境界の実運用、周辺 DB／プロセスの相互障害 |
| Plan 外部委譲 | 代替推論で宛先・指示への承認束縛、Project 境界、送信後 timeout／取消、未知時の非再送を確認。[ChatGptSubAgentBackendTest:515](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L515) [ChatGptSubAgentBackendTest:670](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L670) [ChatGptSubAgentBackendTest:793](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L793) [ChatGptSubAgentBackendTest:323](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L323) | 外部ネットワーク・実サービスの結果は未確認 |
| App Server | routing fixture と RPC fixture。未提供時の fallback 禁止、認証 lease 無効化、累積 usage の差分計上、Tool 継続枠不足の停止を確認。[CodexAppServerRoutingTest:41](../../src/test/java/dev/mikoto2000/rei/subagent/CodexAppServerRoutingTest.java#L41) [PlanAppServerClientTest:98](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L98) [PlanAppServerClientTest:204](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L204) [PlanAppServerClientTest:247](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L247) | ネイティブ Windows／WSL と実バイナリの sandbox・interrupt 完了・プロセス子孫 |
| CLI 認可とプロセス | 実ファイルのパス検査、subprocess cleanup の ProcessHandle fixture。Claude の CLI 入力と環境の検査は代替 runner を含む。[ExternalAgentPolicyTest:59](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentPolicyTest.java#L59) [ExternalAgentProcessCleanupTest:69](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentProcessCleanupTest.java#L69) [ClaudeCodeReviewsTest:162](../../src/test/java/dev/mikoto2000/rei/externalagent/ClaudeCodeReviewsTest.java#L162) [ClaudeCodeReviewsTest:313](../../src/test/java/dev/mikoto2000/rei/externalagent/ClaudeCodeReviewsTest.java#L313) | CLI 製品／OS 全体でのファイル・通信遮断とプロセス外の停止 |
| レビューと隔離成果 | 保存済み STARTED、不明結果の保持と履歴境界。実装アダプター・評価のテストは外部提案を代替できる。[ExternalReviewHistoryTest:156](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java#L156) [ExternalReviewHistoryTest:212](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java#L212) [CodexImplementationAdapterTest:17](../../src/test/java/dev/mikoto2000/rei/externalagent/CodexImplementationAdapterTest.java#L17) [ClaudeImplementationAdapterTest:17](../../src/test/java/dev/mikoto2000/rei/externalagent/ClaudeImplementationAdapterTest.java#L17) [ExternalAgentEvaluationIntegrationTest:40](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentEvaluationIntegrationTest.java#L40) | Worktree 更新競合、中断境界、外部サービスの自己申告とホスト許可の差 |

`pom.xml` の既定対象と integration/e2e/live の分類は [開発ガイド](../../DEVELOP.md#テストと静的解析) を参照。Responses の live fixture・シナリオ例。[ResponsesLiveStoredAnswerTest:19](../../src/test/java/dev/mikoto2000/rei/llm/ResponsesLiveStoredAnswerTest.java#L19) [ResponsesApprovalLiveScenario:16](../../src/test/java/dev/mikoto2000/rei/llm/ResponsesApprovalLiveScenario.java#L16)

## Phase 1 の Characterization Test 候補

調査者による推論。既存テストの意図を保ち、アダプター抽出の直前に小さい差分で追加する。

| 優先 | 再現する境界 | 共通 Backend Contract Test に入れる条件 |
| --- | --- | --- |
| 高 | 承認後の profile／登録／snapshot／role 差替え、承認前・送信直前・送信直後の取消 | 送信を持つ backend で入力・宛先の支配、停止状態と dispatch 証拠、結果採用禁止 |
| 高 | プロセス exit とリモート停止の相違、送信後 TIMEOUT、未報告 usage | 停止証拠の有無、未知状態保持、残枠の消費、別宛先 fallback 禁止 |
| 高 | 結果保存直前の停止・プロセス死、二重継続や二重 merge claim | 共通部分は一回性・回復時の結果秘匿。merge は業務テストのまま |
| 高 | 要求能力と実効 Tool の照合、Local からの権限昇格拒否 | 対応外能力の事前拒否、資格情報と生例外の秘匿 |
| 中 | 部分完了、順序、DAG fan-in、既存保存データ読取 | 共通の子成果一覧だけを抽象化。DAG とレビュー判断は専用テスト |
| 中 | SDK／CLI の version 差、実 OS sandbox の保証 | アカウントを使わないローカル harness と、明示 opt-in の live 試験を分ける |
