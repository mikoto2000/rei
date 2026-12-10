# Phase 2〜4 実装レビュー対応 R19〜R24

作業開始時の main は `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`、実装ブランチは `d85dee37b63c291c73b3369f8c5f03d89505ea10`。レビュー基準以降の追加差分はなく、main に含まれる PR #686 を継承した。

| ID | 方針・再現 | 実装と保証範囲 |
| --- | --- | --- |
| R19 | B。LAN の登録済み接続が loopback 条件で拒否される。 | `ChatConnectionService` と専用の `PinnedChatModels` transport で、静的分類と実際に dial するアドレスの検証を分ける。loopback/RFC 1918/ULA を許し、IPv4-mapped IPv6 は元の IPv4 と同じ条件。`.local` は回答全件を検査し、許可外の混在も拒否。プロキシ・redirect・SDK の自動再試行を使わず、通常チャットの transport は従来通り。下流転送は保証しない。 |
| R20 | A。モデルが提示済み Tool を呼ぶ前に Policy を縮める。 | `DelegationConfiguration.requireOperation` が固定済みリストと現在の Role/Policy を照合し、Profile/Agent・deny・期限・モデル回数を確認する。ホスト Tool の既存認可に続いて実行直前のフェンスを通す。モデル wrapper は初回・継続・検証・修復と実際に送る Tool 応答で同じフェンスを使う。既に認可・開始した操作は開始済みとして扱う。 |
| R21 | A。新旧の同名 ID を登録し、新 YAML を削除する。 | `MigratedAgentIds` は合格候補の ID を `.local-owners` に単調追加し、ロック・一時ファイル・atomic move 完了後に設定を公開する。削除・無効化・再起動後も暗黙の旧手動実行を拒否する。破損と作成途中は fail closed。既存旧実行・Checkpoint・未移行入口の所有を維持する。 |
| R22 | A。`filesystem: none` とホストの read Tool を組み合わせる。 | Policy の直接アクセスとホスト callback の権限を別々に保持。Local の実効直接アクセスは `none`、`read` を要求した計画は拒否。既存 ToolPermissionGuard とパス・所有権の制約を維持。サーバー独自機能は付与しない。 |
| R23 | A。拒否・未対応・競合がすべて終了 2 になる。 | 型付き `DelegationProblem` と共通 `DelegationCliResult` で 0〜6 を分類。JSON envelope と診断・次操作を統一し、内部例外本文を表示しない。既存コマンドの運用入口は維持。 |
| R24 | A。修正後のコードを全体検証する。 | [検証記録](review-verification.md) にコード SHA と、全体回帰、品質、軽量 CLI の結果を記録する。 |

競合テストは latch で reload 後の Tool 判定を再現する。LAN テストは制御した DNS と loopback HTTP を使用する。実際の LAN 推論サーバーは使用しない。撤去は [Phase 9](../phase1-f/implementation-briefs/phase-09.md) に配置し、継続実行や安全記録は所有権フェンスと分離する。Phase 5 では外部固有の認可・予約・送信・照合を改めて検証する。
