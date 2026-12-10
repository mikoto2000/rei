# 実行バックエンドの能力

実装確認済みのホスト契約を比較する。○ 対応、△ 条件付き対応、× 非対応、— 対象外、? 未確認。外部製品の潜在能力は含めず、このリポジトリの入口から使える機能を比較した。モデル・認証の詳細は [設定](configuration-inventory.md) を参照。

| 項目 | 通常チャット | Local SubAgent | Plan SubAgent | Codex App Server SubAgent |
| --- | --- | --- | --- | --- |
| 目的 | 主会話、ホスト Tool | 独立ロール委譲 | 構造化された外部委譲 | 制限付き Codex 委譲 |
| ループ / 推論 | れい / 固定接続先 | れい / 選択モデル | れいが送信・反復 / Plan HTTP | れいが送信・検証 / Codex turn |
| モデル / 認証 | ○ プロファイル、API キー・登録済み Plan 等 | △ ロール指定・用途別 / 選択されたモデル構成 | ○ 明示 model/account / Plan OAuth | ○ 明示 model/account / Plan OAuth lease |
| コンテキスト | ○ Advisor、履歴、Work Context | ○ 独立ロール・タスク・指定入力 | ○ snapshot と出力条件、分割可 | ○ 同じ snapshot 契約 |
| Tool / ファイル | △ ホストの ToolPolicy | △ 許可カタログと認可、証跡 | × 外部 Tool、△ ホスト snapshot | △ `rei_read_source` で承認済み snapshot のみ |
| Shell | △ 認可されたホスト Tool | × 任意 Shell の委譲 | × | × この用途の許可契約 |
| 外部送信 / 承認 | △ プロファイル／Tool ごとの policy | △ モデル送信と Tool 承認の継承 | △ 宛先と送信計画に承認 | △ 同左とプロセス実行許可 |
| サンドボックス | △ Tool ごとの制御 | △ JVM 内コールバック制御 | — 外部プロセスなし | △ RPC read-only 構成と起動環境 |
| 構造化出力 / 検証 | △ Tool 引数、上位用途別 | ○ role JSON Schema、証跡、任意意味検証 | ○ Schema、条件、引用、限定的品質検証 | ○ 同じ外部委譲検証 |
| 状態 / イベント | ○ Run と SSE | ○ Child status / SUBAGENT 系 | ○ Receipt state / SUBAGENT 系 | ○ 同左、RPC 診断 |
| 予算 / 使用量 | ○ Run 枠と usage、? 提供者の全量 | ○ 親共有または standalone、△ usage | ○ 親共有または standalone、△ 観測 usage | ○ 同左、△ RPC が返す usage |
| 並列 | △ Project/Session/Run 制御 | △ 一括上限・DAG 条件 | △ 一括と admission、グループは順次 | △ 一括と admission、RPC 制約 |
| キャンセル | ○ ホスト、? リモート停止 | ○ 親／子停止、? 推論側停止 | △ ローカル停止と終端不明 | △ interrupt を試行、確認不能あり |
| セッション永続化 / 再開 | ○ れい履歴・条件付き Checkpoint | △ durable 子と DAG | × 外部セッション再開 | × RPC 参照を通常の継続セッションにしない |
| 継続入力 | △ Run 入力、承認／待機続行 | × 直接の対話継続、△ Checkpoint | × ユーザー追加入力、内部反復あり | × 同左 |

根拠は [アーキテクチャ](current-architecture.md) の経路別参照と、[ParallelSubAgentDelegator:30](../../src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java#L30) [SubAgentDagSpec:20](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagSpec.java#L20) [ChatGptSubAgentBackend:113](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L113) [PlanAppServerRpc:510](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L510)。

| 項目 | Codex ExternalAgent レビュー | Claude Code ExternalAgent レビュー | 隔離実装（Codex / Claude Code） | ローカル教材レビュー / Plan 単発 |
| --- | --- | --- | --- | --- |
| 目的 | レビュー、修正提案、教材 | レビュー、修正提案 | 提案から隔離成果を作り評価 | 教材の静的・任意推論評価 / 単発診断 |
| ループ / 推論 | Codex CLI / Codex | Claude CLI / Claude | ホスト手順＋CLI / 各 CLI | れい / なしまたは固定モデル、Plan 単発は Plan HTTP |
| モデル / 認証 | △ CLI 設定・起動環境 | △ CLI 設定、購読認証を確認 | △ provider 設定に従う | △ 用途別 / 単発は account・model |
| コンテキスト | △ 依頼、対象、Project、必要時 snapshot/履歴 | ○ 限定 snapshot と隔離 cwd | ○ 確定仕様、対象、snapshot・manifest | ○ 教材抽出 / テキスト |
| Tool / ファイル | △ CLI read-only・deny profile | × CLI Tool、△ ホスト snapshot | △ CLI 提案方式、ホスト差分適用 | △ ホスト教材読取 / × |
| Shell | △ CLI サンドボックスに依存 | × Tool 経由の Shell | △ ホストの Git・設定済みテスト | × |
| 外部送信 / 承認 | △ 明示依頼と委譲権限 | △ 明示依頼と委譲権限 | △ 実行承認と後段 merge 承認 | △ LLM モード／単発だけ |
| サンドボックス | △ Codex read-only | △ CLI 設定と隔離 cwd | △ Worktree、提案制約、実行環境 | △ 教材パス制約 / — |
| 構造化 / 検証 | △ JSONL、用途別 schema | ○ 終端 JSON・レビュー検証 | ○ 仕様、差分、テスト、独立評価 | ○ ローカルレポート / — |
| 状態 / イベント | ○ 外部レビュー結果・発行イベント | ○ 同じ履歴・イベント | ○ 要求、receipt、merge 状態 | △ ホスト Run / 単発応答 |
| 予算 / usage | △ 設定による継承、CLI 報告 | ○ 親枠に接続、△ CLI 報告 | △ Run 枠と期限 | △ LLM モード / Plan 利用枠 |
| 並列 / 停止 | △ 設定あり、プロセス停止 | △ 設定あり、プロセス停止 | △ 個別隔離、期限・キャンセル | ? 並列運用 / △ ホスト待機停止 |
| セッション永続化 / 再開 | △ CLI ID とレビュー履歴 | △ CLI ID と snapshot 条件 | △ 仕様・receipt、結果不明の照合 | — |
| 継続入力 | △ 明示継続と再検証 | △ 明示継続と再検証 | × 同じ CLI セッションへの追加入力 | × |

[ExternalAgentDelegationService:664](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L664) [ExternalAgentDelegationService:1071](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java#L1071) [CodexExternalAgentExecutor:75](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L75) [ClaudeCodeExternalAgentExecutor:85](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L85) [IsolatedImplementationService:52](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L52) [BeginnerReviewService:250](../../src/main/java/dev/mikoto2000/rei/externalagent/BeginnerReviewService.java#L250) [ChatGptCommand:153](../../src/main/java/dev/mikoto2000/rei/chatgpt/ChatGptCommand.java#L153)

その他に、同じ通常チャット基盤を入口に持つバックグラウンド Run と、外部委譲を仲介する Dot がある。定期実行や Dot は別のモデルバックエンドを追加するものではない。[BackgroundRunSubmitService:30](../../src/main/java/dev/mikoto2000/rei/application/run/BackgroundRunSubmitService.java#L30) [DotDelegationService:21](../../src/main/java/dev/mikoto2000/rei/dot/DotDelegationService.java#L21)
