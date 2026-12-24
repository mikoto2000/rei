# #760　Copilot Session 継続情報の容量上限・期限回収の最終評価

**限定開発範囲は PASS**。起動単位の 64 枠、元計画と承認の早い方を期限とする回収、時計巻戻し耐性、障害時の保持と再試行、再起動時の空、並行安全、性能基準を合成環境で確認した。正式完了は PR の main 統合とマージ後 CI で確定する。

[設計](issue-760-session-retention-design.md) · [性能評価](issue-760-performance-results.md) · [検証記録](issue-760-verification.md) · [生データ](issue-760/)

## 実装

- 起動単位の `CopilotRetention` で未使用・計画作成中・承認待ちを同じ 64 枠で管理し、元計画と元承認の早い方を期限とする。壁時計と単調経過の遅い側を採用し、時計の巻戻しで失効済みの候補を復活させない。
- 前景の辞書操作時に期限を確認し、アイドル時は弱参照だけを持つ 10 秒間隔の予約で回収する。時刻取得失敗時は候補を保持して再試行し、実行中・参照中の候補は解放後も壊さない。
- 手動継続の受付から送信まで失効・停止を再検査し、既存の承認・予約・発行・claim・検証を維持する。`budget usage` と実行結果に保存状態と上限を表示し、永続台帳・監査証跡・Session 履歴は変更しない。

## 検証結果

| 対象 | 結果 |
|---|---|
| CopilotRetentionTest | 6/6 成功 |
| PlanShellExecutionTest | 全体回帰で 411/411 成功、`copilotContinue` 単独 20/20 成功 |
| DelegationShellIntegrationTest | 242/242 成功 |
| 全体回帰（Windows 一括実行） | 11,308 件中 成功 11,291、失敗 2、エラー 2、スキップ 13（終了コード 1） |
| 失敗の切り分け | `ComputerUseApplicationTest` はストレージロックのテスト間干渉で単体 2/2 成功。`RecentConversationHttpTest` は実行順依存のフレークで単体 2/2 成功。`WindowsShellExecutionTest` は `pwsh 7.7.0` の日本語環境で欠落コマンド診断が `COMMAND_NOT_FOUND` ではなく `UNKNOWN`（単体でも 1 件失敗、#760 の変更外） |
| 品質ゲート | 修正後は Spotless 0 件、Checkstyle 0 件、SpotBugs 0 件（解析エラー・欠損クラス 0）。対象テストを含む verify は終了コード 0、`.github/ci/test-static-analysis-gate.ps1` 9件 PASS、`.github/ci/static-analysis-gate.ps1` PASS |
| 性能評価 | Windows・WSL2 とも `checks.json` 全項目 `true`。64 件上限、期限回収後 0、対照 6,400、p95 は基準内、ディスク増 0、デッドロック・エラーなし |
| 独立実装レビュー | ローカル reviewer 2回は `INTERNAL_ERROR`、ChatGPT reviewer は `AUTH_INVALID` で未完了。親による差分・テストレビューでは確認できた範囲で欠陥なし |
| WSL2 追加製品試験 | 300 秒でタイムアウト（`CAPABILITY_UNVERIFIED` を含む部分ログ）。成功扱いにせず、性能測定は上記の WSL2 結果で別に確認 |
| 軽量 CLI | ローカル成果物未作成のため未実施。PR CI の Client regression を確認する |

## 残る条件と引き継ぎ

- 実 Runtime の再認証・新世代・実行中への再接続・実課金停止は未実証のまま（#759）。production Host と実 Runtime 追加開示は無効、OS 強制隔離・Native 実バイナリは UNVERIFIED を維持する。
- 継続情報は起動単位のプロセス内だけで、別 boot の自動復元は行わない。永続台帳・承認・予約・Grant・独立証跡は回収対象に含めない。
- Phase 11 の開始は従来どおり CONDITIONAL GO。本変更の実機有効化・配備・切替は含めない。
