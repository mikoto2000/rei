# エージェント委譲基盤 Phase 0

調査対象はローカル main の開始時 HEAD `eaab00e11245289fec53ed33d1f28420bf69eb5f`。元の作業ツリーの未コミット変更と、ローカルで観測した origin/main の先行 9 コミットは調査対象から外した。本調査は実装・テストの静的読解に基づく。

## 要約

- 通常チャットと Local SubAgent では、れいがツールとコンテキストを管理する。通常チャットの ChatGPT Plan 接続でもこの責任はれいにある。推論を供給する `LlmModelProvider` と、Run に合わせて Advisor と Tool を組み立てる層の境界は既にある。[LlmModelProvider:17](../../src/main/java/dev/mikoto2000/rei/llm/LlmModelProvider.java#L17) [AiConfiguration:433](../../src/main/java/dev/mikoto2000/rei/core/configuration/AiConfiguration.java#L433)
- Plan SubAgent と Codex App Server SubAgent は外部送信・承認・結果検証の実装を共有する。後者の公開型が前者の型に結合しており、Local の実行契約とも異なる。[CodexAppServerSubAgentBackend:11](../../src/main/java/dev/mikoto2000/rei/subagent/CodexAppServerSubAgentBackend.java#L11) [SubAgentRunner:79](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L79)
- ExternalAgent のレビュー、継続レビュー、隔離実装はそれぞれ異なる。隔離実装の事前仕様・評価・マージはホストのワークフローとして維持する価値がある。[ExternalAgentDelegationService:620](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L620) [ImplementationRequestService:398](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L398) [IsolatedImplementationService:484](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L484)
- 統合の優先課題は、ローカル停止と外部停止、外部終了と検証済み成果を区別する契約、および承認時の宛先・入力・能力を実行と結び付ける契約。外部送信後の結果不明を再実行へ変換すると、処理や利用枠の消費が重複し得る。[ライフサイクル](lifecycle-inventory.md) · [安全性](security-contracts.md)

## 文書と確認範囲

| 依頼の調査項目 | 文書 | 主な確認種別 |
| --- | --- | --- |
| 4.1・4.2・4.3、主要実行図 | [現行アーキテクチャ](current-architecture.md) | 実装確認済み |
| 5。主要実行経路の能力 | [バックエンド比較](backend-inventory.md) | 実装確認済み・未確認 |
| 4.4・4.8。重複と上位機能 | [責務と依存](responsibility-inventory.md) | 実装確認済み・調査者による推論 |
| 4.5。受付・実行・停止・再開 | [ライフサイクル](lifecycle-inventory.md) | 実装確認済み |
| 4.6。認可・隔離・信頼境界 | [安全性](security-contracts.md) | 実装確認済み・テスト確認済み・未確認 |
| 4.7。設定・認証・モデル | [設定と認証](configuration-inventory.md) | 実装確認済み・未確認 |
| 4.9。保持データと再開の図 | [永続化](persistence-inventory.md) | 実装確認済み・調査者による推論 |
| 4.10。テストと不足 | [テスト調査](test-inventory.md) | テスト確認済み・未確認 |
| 7。再利用・障害・構想評価 | [統合評価](integration-assessment.md) | 調査者による推論 |
| 8。Phase 1 で決める事項 | [設計論点](design-discussion-points.md) | 調査者による推論 |

「テスト確認済み」は記述されたテスト・アサーションの確認を表す。「実行確認済み」は実行して観測した内容に限る。「設計資料のみ」は資料の記載を表す。「未確認」は実装から判定できなかった能力、実行環境の保証、未追跡の周辺経路を含む。ソースへのリンクは調査時 SHA の行位置を示す。実アカウント、外部推論、外部エージェント、利用枠を消費する呼び出しは調査に使っていない。
