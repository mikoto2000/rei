# Phase 2〜4 実装レビュー対応 R19〜R24

作業開始時の main は `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`、実装ブランチは `d85dee37b63c291c73b3369f8c5f03d89505ea10`。レビュー基準以降の追加差分はなく、main に含まれる PR #686 を継承した。

| ID | 方針・再現 | 実装と保証範囲 |
| --- | --- | --- |
| R19 | B。LAN の登録済み接続が loopback 条件で拒否される。 | `ChatConnectionService` と専用の `PinnedChatModels` transport で、静的分類と実際に dial するアドレスの検証を分ける。loopback/RFC 1918/ULA を許し、IPv4-mapped IPv6 は元の IPv4 と同じ条件。`.local` は回答全件を検査し、許可外の混在も拒否。プロキシ・redirect・SDK の自動再試行を使わず、通常チャットの transport は従来通り。下流転送は保証しない。 |
| R20 | A。モデルが提示済み Tool を呼ぶ前に Policy を縮める。 | `DelegationConfiguration.requireOperation` が固定済みリストと現在の Role/Policy を照合し、Profile/Agent・deny・期限・モデル回数を確認する。ホスト Tool の既存認可に続いて実行直前のフェンスを通す。モデル wrapper は初回・継続・検証・修復と実際に送る Tool 応答で同じフェンスを使う。既に認可・開始した操作は開始済みとして扱う。 |
| R21 | A。新旧の同名 ID を登録し、新 YAML を削除する。 | `MigratedAgentIds` は合格候補の ID を `.local-owners` に単調追加し、ロック・一時ファイル・atomic move 完了後に設定を公開する。削除・無効化・再起動後も暗黙の旧手動実行を拒否する。破損、古い記録への巻き戻し、作成途中では旧経路への振り分けを停止する。既存旧実行・Checkpoint・未移行入口の所有を維持する。 |
| R22 | A。`filesystem: none` とホストの read Tool を組み合わせる。 | Policy の直接アクセスとホスト callback の権限を別々に保持。Local の実効直接アクセスは `none`、`read` を要求した計画は拒否。既存 ToolPermissionGuard とパス・所有権の制約を維持。サーバー独自機能は付与しない。 |
| R23 | A。拒否・未対応・競合がすべて終了 2 になる。 | 型付き `DelegationProblem` と共通 `DelegationCliResult` で 0〜6 を分類。JSON envelope と診断・次操作を統一し、内部例外本文を表示しない。既存コマンドの運用入口は維持。 |
| R24 | A。修正後のコードを全体検証する。 | [検証記録](review-verification.md) にコード SHA と、全体回帰、品質、軽量 CLI の結果を記録する。 |

## 回帰テストで再現した条件

- R19 は `LocalDelegationNetworkTest` のアドレス境界と制御 DNS、`PinnedChatModelsTest` の loopback HTTP で、混在応答、応答変更、redirect、システムプロキシを検証する。実際の推論サービスは使用しない。
- R20 は `DelegationConfigTest` で latch による判定順序、権限の縮小と拡張、予算・期限、Profile 変更、不正 reload 後の失効を検証する。`DelegationShellIntegrationTest` はモデルから到着した Tool call が、reload 後に callback へ到達しないことを確認する。
- R21 は設定削除と再起動、所有権ファイル削除後の拒否、手動 Shell での誤フォールバックを確認する。`.local-owners` と `.local-owners.lock` は移行期間中のバックアップ対象。ホスト停止中に記録とマーカーを同時に破棄した環境は、未移行の初回起動と区別できない。
- R22 は直接 `read` の宣言が Runtime にアクセスを追加しないことと、`none` でのホスト Tool の独立した取り扱いを確認する。
- R23 は `DelegationCommandsTest` で 0〜6、診断コード、引数診断、例外本文の非露出、旧パーサーの互換性を検証する。`/subagent run` と `show` のような新旧共通入口は、解析に成功して新経路が選ばれた場合に envelope を返す。必須引数の不足など経路判定前の解析エラーは既存 Picocli 出力を使う。

撤去は [Phase 9](../phase1-f/implementation-briefs/phase-09.md) に配置し、継続実行や安全記録は所有権フェンスと分離する。Phase 5 では外部固有の認可・予約・送信・照合を改めて検証する。
