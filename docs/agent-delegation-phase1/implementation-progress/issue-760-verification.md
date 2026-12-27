# #760 検証記録

[設計](issue-760-session-retention-design.md) · [性能](issue-760-performance-results.md)

> #767 で旧ヒープ測定のラベルと旧判定の適用範囲を訂正した。両 OS の実測と製品回帰の再検証は #767 に記録する。 [#767 の検証記録](issue-767-retention-verification.md)

## 作業Ⅰ（Phase 10）の確認結果（再利用）

* 提出ブランチ `codex/agent-delegation-phase10-def` の HEAD は承認済み `0f306e42e951bd0732793380ad6decf089823ee9`。
* 統合 PR [#761](https://github.com/mikoto2000/rei/pull/761) は `d7157ae1be8055db3fa6b36be171927a70c98dfa` で main にマージ済み。マージコミットのツリー `2f849e447a56927c1d76efd2e13d56aa9e8bb647` は承認済み HEAD のツリーと一致。
* マージ前 PR CI 9 ジョブ成功、マージ後 main CI 3 ワークフロー（Java static analysis / Client regression / Java regression）成功。
* Phase 10 限定開発範囲の正式完了は PR #761 のコメントに記録済み。

## 作業Ⅱ（#760）の起点と実装

* 起点 main `d7157ae1b`。専用ブランチ `codex/issue-760-copilot-session-retention`。
* 設計 `243cf118d`、独立設計確認 `5e191421b`（GO、必須指摘なし）。
* 実装: `516fc6aa6`（未使用・計画作成中・承認待ちを同じ 64 枠で管理し元の期限で回収）、`e15c20503`（手動継続の受付から送信まで失効を再検査し保存状態を表示）、`c9787087a`（元の承認から新計画と発行直前の検査まで期限を短い側に固定）。
* 追加修正: `CopilotRetention` のロックを専用の private `Object lock` に変更し、SpotBugs の `USO_UNSAFE_OBJECT_SYNCHRONIZATION` 3件と Spotless の書式違反を解消した。

## 試験（実行済み）

* `CopilotRetentionTest`（単体 6 メソッド）: exit 0。
* `PlanShellExecutionTest#copilotContinue`: `-Pfull` で 20 件成功（2026-12-24）。
  * `PlanShellExecutionTest` は `@Tag("integration")` なので既定の除外グループでは 0 件になる。`-Pfull` が必要。
* 計測ハーネス `scripts/perf760/Retention760.java` と `run760.py`。初回実測で両 OS とも全項目 true。
  * ハーネス側の不備２点を修正: 並行時のタスクキューを `ConcurrentLinkedQueue` にし、自己再スケジュールするタイマーをループで取り続けないようにした。反復サイクルの期限を現在時刻起点にした。
  * 修正後の本測定と文書化は回帰試験の終了後に実施（計時の妨害を避けるため）。

## 全体回帰

* `mvnw.cmd -B -Pfull,quality verify` を 2026-12-24 22:37:32 に開始。2026-12-25 01:01:38 に終了コード 1 で終了（約148分、PID 63848）。標準出力の読取りは途中で文字化けし、ログの尾部は取得できない。
* 全1,575 XML、11,308テスト、成功11,291、失敗2、エラー2、スキップ13。`PlanShellExecutionTest` 411件成功（3457.75秒）、`DelegationShellIntegrationTest` 242件成功。
* 失敗・エラーは `ComputerUseApplicationTest`（2エラー）、`WindowsShellExecutionTest`（1失敗）、`RecentConversationHttpTest`（1失敗）。
  * `ComputerUseApplicationTest`: `target/test-performance/data` のストレージが別アプリに占有され ApplicationContext 起動失敗（`StorageInUseException`）。単体再実行では 2/2 成功（64.4秒）。全実行時のテスト間干渉と判断。
  * `RecentConversationHttpTest`: 2回目の送信で HTTP 202 ではなく「Session already has an active Run」。単体再実行では 2/2 成功（8.65秒）。テスト間干渉または実行順依存のフレークと判断。
  * `WindowsShellExecutionTest`: `pwsh 7.7.0` の欠落コマンド診断が `COMMAND_NOT_FOUND` ではなく `UNKNOWN`（expected `<COMMAND_NOT_FOUND>` but was `<UNKNOWN>`、`WindowsShellExecutionTest.java:75`）。単体でも 3件中1失敗（38.3秒）。日本語 PowerShell 出力と診断カテゴリの環境差で、#760 の変更ファイル外。
* 失敗3クラスを退避: `target/full-verify-evidence/`（`PlanShellExecutionTest`/`DelegationShellIntegrationTest` の成功XMLを含む）。
* 品質ゲート（`mvnw.cmd -B -q -Pquality -DskipTests verify`）は 2026-12-25 01:38:08 に終了コード 1 で終了。Checkstyle 0件、SpotBugs 3件（`USO_UNSAFE_OBJECT_SYNCHRONIZATION`: `CopilotRetention$Entry.requireLive` / `restrict` / `invalidate` が外側インスタンスのモニタをロック）だった。SpotBugs の解析エラー・欠損クラスは0。`CopilotRetention` のロックを専用の private `Object lock` に変更し、`bind` の if 文を Spotless 形式へ分割して解消した。
* 修正後の個別実行＋品質ゲート（`mvnw.cmd -B -Pfull,quality -Dtest=CopilotRetentionTest,PlanShellExecutionTest#copilotContinue verify`）: 終了コード 0。`CopilotRetentionTest` 6件成功、`PlanShellExecutionTest#copilotContinue` 20件成功（計26件、失敗・エラー0）。Spotless 0件、Checkstyle 0件、SpotBugs 0件（解析エラー・欠損クラス0）、BUILD SUCCESS。
* 性能評価: 2026-12-25 02:51〜02:52 に修正後ハーネスで再測定。`PERF760_EXIT=0`、Windows・WSL2 とも `checks.json` の全チェックが `true`（64 枠、期限回収後 0、対照 6,400、性能・並行・ディスク・再起動・障害保持）。詳細は [性能評価](issue-760-performance-results.md)。
* 分割照合の自己試験: `pwsh scripts/test-check-test-partition.ps1` と `scripts/test-test-performance-report.ps1` は PASS（2026-12-25）。
* 文書リンク: 変更・新規文書の `issue-760*` 相対参照（README を含む）はすべて存在。
* 静的解析ゲート: `.github/ci/test-static-analysis-gate.ps1` は9件 PASS、`.github/ci/static-analysis-gate.ps1` は PASS（Checkstyle 0件、SpotBugs 0件）。
* 独立実装レビュー: ローカル reviewer 2回は `INTERNAL_ERROR`、ChatGPT reviewer は `AUTH_INVALID` で未完了。親による差分・テストレビューでは確認できた範囲で欠陥なし。
* WSL2 追加製品試験: `python scripts/delegation-wsl.py bundle` は成功（Classes SHA-256 `bb172365e65443dd8258ca2c2b80e0b3552c993ec18c5b739df949da76343588`）。`wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux ...` は 300 秒でタイムアウト（exit -1）。部分ログに `CAPABILITY_UNVERIFIED` を含むため成功扱いにしていない。WSL2 の性能測定は上記で完了。
* 軽量 CLI は `terminal/launcher` と `target/backend-package` が未作成のためローカル未実施（PR CI の Client regression を確認する）。
