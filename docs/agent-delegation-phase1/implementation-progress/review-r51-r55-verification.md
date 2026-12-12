# Phase 7 最終レビューの検証記録

対象は Claude Code の R51〜R55。契約と運用は[レビュー判断](review-r51-r55.md)、Phase 7 の提供範囲は[6 Backend の能力一覧](phase-07-b-backend-sharing.md#phase-7-完了時の能力一覧)を参照する。

## Git と検証対象

開始時に `git fetch origin --prune` を実行した。`origin/main` は `da2aea3c2b2195db899f0b9cfe8c8593bddb6a6b`。リモートの Phase 7-B 先端は指定の `66b75a584625e2d505b706b65b7ce0d860f7e20a` と一致し、レビュー以降の追加は0件。merge-base は main 自身で、tree 差分40ファイルに schema 35・Claude アダプター・製品テスト・設計文書が存在した。従って両方を含む 66b75a584 を直接作業基準にできた。元の main を変更せず、専用ブランチ `codex/agent-delegation-review-r51-r55` を `C:\Users\mikoto\.codex\worktrees\review-r51-r55\rei` に作成した。

| コミット | 内容 |
| --- | --- |
| `6e39c6884` | 単体・製品経路でレビュー指摘を再現 |
| `4447b2641` | message、result、モデル別会計の相関、部分観測、上限、拒否後の証拠受領 |
| `29e668056` | SQLite 証拠更新と小計を分離、管理 CLI で報告額と請求不明を表示 |
| `114cc078d` | 固定版の根拠、R51〜R55 の判断 |
| `d41adad2a` | 購読機能の同等性、課金スコープ移行の条件 |
| `dc3d2d12b` | 全6経路の能力一覧とロードマップ・依頼書 |
| `c8d3efe46fefc5c9cfe87f849c8366b640f55869` | 同一応答内の追加試行とフォールバックの診断・有界保存。最終の製品・テストコード |

最終の文書コミットを含む HEAD は `git rev-parse HEAD` で取得できる。提出差分とファイル名は `git diff --name-status 66b75a584 HEAD`、コミット順は `git log --reverse --oneline 66b75a584..HEAD` で再現できる。

## Red と自己レビュー

- 初回は追加した製品テストに Jackson 3 の非推奨メソッドがあり、コンパイルで停止した。呼び出しを修正後、修正前 parser では25件中4件失敗、元の21件は成功した。別 request の識別、cache の欠落と異なる集計単位、金額だけの補完で差が出た。
- 同じ修正前コードの実プロセス試験では30件中3件失敗し、既存27件は成功した。トークンの有無にかかわらず UUID・推計額を保持する場合、追加 request を重複なく再オープンできる場合を確認した。初回修正後の63件はすべて成功した。
- 自己レビューで、同じ request/message の別モデルの混同、異なる終端からの補完、十進額の丸め、先行する異常の後の retry 表示を検査した。さらに API の iterations を照合し、同一応答内の追加試行・モデル切替を対象に4件の Red を確認した。同じ SHA の最終回帰を確保するため、途中コミットの Windows 回帰を中断し、実装と製品 Fixture の追加後に最初から実行した。
- 製品試験では正規承認・予約・claim・独立 witness・実 stdin/stream-json、保護保存と採否を通し、追加試行の拒否、元の UNKNOWN と未確認曝露、停止・資格失効・期限切れでの不採用を検査する。別 Session、別 Project・所有者の照会、既発行計画の再実行、別 Attempt への Session 二重帰属を拒否する。
- schema は35を再利用する。旧 flat JSON の報告額を既存行から読めることを隔離した試験 DB で確認する。7-A のコードで生成した試験用 schema 34 DB のコピーを最終コードで35へ更新し、バックアップは34、更新先だけに Claude 証拠表があること、両 DB と再オープン後も停止済み曝露を保持することを検査した。既存の所有権試験では復元後の発行排他も確認した。製品 SPI と他 Backend のイベント表現、ライフサイクル、承認・予算・Session 制約は変更していない。

## 再現手順

最終コードをチェックアウトし、Windows x64 の JDK 25 と Maven wrapper を使用する。フル回帰では既存のテスト手順どおりに、検証済みの無認証 Windows Codex 実行体を `REI_TEST_WINDOWS_CODEX`、Copilot 標準配布のローカル配置と tree SHA-256 をシステムプロパティに渡した。[7-B の配備・検証手順](phase-07-b-verification.md)

```powershell
.\mvnw.cmd -Pfull "-Dtest=ClaudeCodeEventsTest,PlanShellExecutionTest#claudeCodeUsesApprovedSessionAndRetainsUncertainUsage" test
.\mvnw.cmd -Pfull,quality "-Drei.test.copilot.runtime=$copilotRuntime" "-Drei.test.copilot.tree=$copilotTree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
git diff --check 66b75a584 HEAD
git diff --exit-code c8d3efe46 HEAD -- src terminal pom.xml .github config
```

WSL2 Ubuntu 24.04 では最終コードの classes/test-classes と依存 JAR を Linux 側の専用一時領域に複製し、そこへ Copilot の固定 Linux x64 Runtime を展開する。JDK 25 の JUnit Platform Launcher で両 CLI の stream/parser、実プロセスと停止、旧 Executor・購読レビュー・実装アダプター、Claude・Codex・Copilot の製品 Shell、Copilot 管理・Runtime を選択する。実行したセレクターは Worktree の `target/Phase7LinuxTests.java`、展開・起動手順は `target/phase7-linux.py` にある。Linux 側に同じ SHA を checkout した場合の主要2スイートは `./mvnw -Pfull '-Dtest=ClaudeCodeEventsTest,PlanShellExecutionTest#claudeCodeUsesApprovedSessionAndRetainsUncertainUsage' test` で再現できる。

## 変更ファイル

| 分類 | ファイルと変更 |
| --- | --- |
| 製品 | `delegationplan/ClaudeCodeAccounting.java` を追加。系列・有限保存・重複排除・推計額を担当。`ClaudeCodeEvents.java` が同じ操作の会計証拠と成果検証を分離。`CliJsonLines.java` は Claude に十進数の厳密読み取りを提供し、Codex の読み取り設定を維持 |
| 永続化・CLI | `storage/ClaudeCodeJournal.java` の更新条件と `delegationplan/PlanBudgetManagement.java` の報告金額表示。新規 migration・ランタイム設定・依存ライブラリの追加は0件 |
| テスト | `delegationplan/ClaudeCodeEventsTest.java`、`subagent/delegation/ClaudeCodeFixture.java` と `PlanShellExecutionTest.java`。旧 schema 35 行、再配送、整数・十進額、上限、異なる Session・モデル・request、製品での追加試行を含む |
| 設計・運用 | [設計索引](../README.md)、[進捗索引](README.md)、[7-B 運用](phase-07-b-claude-code.md)、[能力一覧](phase-07-b-backend-sharing.md)、[レビュー判断](review-r51-r55.md)、本検証記録、[利用者手順](../../subagents.md) |
| 実装計画 | [ロードマップ](../phase1-f/implementation-roadmap.md)、[Phase 7](../phase1-f/implementation-briefs/phase-07.md)、[Phase 8](../phase1-f/implementation-briefs/phase-08.md)、[Phase 9](../phase1-f/implementation-briefs/phase-09.md)、[有効化条件](../phase1-f/live-and-copilot.md)、[テスト戦略](../phase1-f/test-strategy.md) |

## 配布物と外部検証の範囲

再確認した SDK の公式配布 tarball の SHA-256 は `e05987035f3a12cf20f45f82e7dcbae2cc79d92fd57c49b1fc10d148a040a13a`。Windows x64 と WSL2 Linux x64 の固定版実行体をそれぞれ一時領域に複製し、公開済み digest と照合してから、資格情報を渡さず空の home で `--bare --version` を実行した。両方とも `2.1.341 (Claude Code)`。Windows の SHA-256 は `80d2f1b12bd1934b9f288bed736e910388289075671e373a6dbfd6ae5aa1c806`、Linux は `7ed575937424744e244f16560d71438c1f4e77f3d1487b24d153d2750eb4baaa`。実サービスへの推論・実請求・プロバイダー停止は未検証。製品経路は隔離したプロセス Fixture で検査した。

## 最終コードの実測

| 対象 | 結果 |
| --- | --- |
| Windows Backend 全体 | 1,530スイート、10,141件。成功10,131、失敗0、エラー0、Skip 10。前回から22件増。Skip は `config/test-expected-skips.json` の試験名と理由にすべて一致 |
| Claude と製品 Shell | イベント契約39/39、実プロセス製品経路31/31、全 Backend の製品 Shell 116/116。Claude の31件は116件の内数 |
| 既存経路 | Plan HTTP operation 1/1、App Server RPC 21/21、Copilot Runtime 6/6・管理5/5、Codex CLI process 7/7・events 7/7、旧 Codex Executor 11/11、SubAgentRunner 38/38、SQLite 台帳12/12・所有権6/6。旧 Claude の購読・実装経路、通常チャット・/resume、Goal 等の回帰を含む |
| WSL2 Ubuntu 24.04 x64 | 197/197成功、失敗・エラー・Skip・中断0。クラス束 SHA-256 `c2e9413545291ead42e24df1ae77dc2ad3bacb0bf7e780653f4e030faadbeae9`。Linux 側での JUnit 実行は約113秒 |
| 軽量 CLI | 独立 reactor の verify 成功。224/224、失敗・エラー・Skip 0 |
| アーキテクチャ | Guard 5、SourceReport 1、PackageArchitecture 1の全7件成功 |
| Native 静的照合 | 本番 JSON 291登録、コマンド37・対象フィールド69・record 等15。テスト JSON 16登録、コマンド7・フィールド21。実 Native バイナリ・ARM64・DGX Spark は未検証 |
| 全体 Spotless | Java 3,542ファイル、要変更0 |
| Checkstyle・SpotBugs | ともに0件。解析エラー・欠落クラス0。CI と同じ XML 検査も成功 |
| Maven package / verify | JAR 再パッケージと全ゲートを含め BUILD SUCCESS、31分43秒。実行ログは `target/r51-final-verify.log`、WSL は `target/r51-final-wsl.log`、軽量 CLI は `target/r51-final-cli.log` |

## 完了判定

| 項目 | 判定 | 成立範囲 |
| --- | --- | --- |
| R51 | PASS | 集計元の分離、未報告・ゼロと再配送、同じ系列の補完と矛盾検出 |
| R52 | PASS | 小計が不変・未報告でも UUID・モデル内訳・推計額を保存。所有者別照会、旧形式と再オープンを確認 |
| R53 | PASS | 追加 request・message・iteration は有界に記録し採用を拒否。再送・誤帰属・重複加算を防止 |
| R54 | PASS | 旧購読の機能同等性、明示的な課金変更同意、Session・履歴保全を Phase 9 の撤去条件に登録 |
| R55 | PASS | 単一曝露の制限、解除の立証、共有拘束の移行・復元条件を Phase 8・9 に登録 |
| Session owner／共通基盤 | PASS | schema 35、lease と instance の照合、R41・R47・R50 を既存経路とともに回帰 |
| 全体品質／Phase 7-B／Phase 7 全体 | PASS | 限定製品経路のローカル実装・テスト・自己レビューが完了し、独立レビューへ提出可能 |
| 実環境 | **NOT READY** | 標準 ClaudeCodeAdmission は閉じたまま。実資格・利用権・課金原資、隔離・実効 Tool-free、内部発行・外部停止・ホスト異常終了回収などの配備別立証が残る |
| Phase 8 | **独立レビュー承認後に着手可** | 今回は引き継ぎのみ。新しい購読実装・独立原資管理・旧経路撤去も後続。今回の追加利用者判断はない |

提出前の fetch でも `origin/main` は `da2aea3c2b2195db899f0b9cfe8c8593bddb6a6b`。追加統合は0件。文書13件の相対リンク228件・見出し参照34件と全差分の `git diff --check` を検査した。検証後の文書と最終実装 SHA で製品・テスト・設定の差分は0件。今回は専用 Worktree のローカルコミットまでとし、push・PR・merge および Phase 8 以降の実装は行っていない。
