# Phase 7-A 独立レビューの検証と自己レビュー

対象は R46〜R50。作業開始、最終検証前、提出前にリモートを確認した。詳細な判断と有効化条件は [正規のレビュー記録](review-r46-r50.md) にある。

## Git と変更範囲

| 項目 | 対象 |
| --- | --- |
| 開始時・最終検証前・提出時の `origin/main` | `1f287bdcf1e9d2dc842bb1c3230aa028e0cc55dc` |
| 作業基準 | `origin/codex/agent-delegation-phase7-a` の承認済み先端 `3f4faf35ad980db750cbf86dfd015dff69fd00af`。レビュー対象以降の変更は 0。main はこの先端の祖先で、main からの実ツリー差分は 39 ファイル。両方を含む先端を一度だけ使用した。 |
| 今回の最終検証対象 | `132af7ecf910520e78d4e54911f1b35cf6a4c4ee`。この後のコミットには文書のみを含む。 |
| 専用ブランチと Worktree | `codex/agent-delegation-review-r46-r50`、`C:\Users\mikoto\.codex\worktrees\review-r46-r50\rei` |

| コミット | 変更 |
| --- | --- |
| `fd331918b` | 固定 stdin、最初の write、同じ送信中の取消を特性化 |
| `2a3d70ff2` | 分割送信と失効確認、回収・有限 drain、入力異常の永続化 |
| `1c4066f88` | 圧力下の停止・失効・無読取と、未捕捉の子が pipe を保持する障害試験 |
| `d2faf3e50` | 軽量 CLI の試験用 PID 通知を atomic move で公開 |
| `f40f34a8e` | R46 の許可と実際の隔離・起動の条件 |
| `0abe9e025` | R47 の入力、停止、会計・保全の運用契約 |
| `6175fc35c` | R48 の JDK／OS 別の回収範囲 |
| `d91dbdb1d` | R49 のモデル、再試行、実行証拠 |
| `f5cfd86c1` | R50 の共通化判断、7-B の正式な手順、運用文書 |
| `8de760a1f` | 実際の承認行を起動後・入力前に取り消す製品試験 |
| `132af7ecf` | 停止時の終了コードを照合し、通知の取りこぼしを防止 |

製品変更は `CodexCliProcess`、`ExternalAgentProcessRunner.OwnedTree` と `CodexCliJournal`。旧 Executor は従来のプロセス終了経路を使う。テスト変更は `CodexCliProcessTest`、`PlanShellExecutionTest`、`CodexCliFixture`、`ManagedPlanClientFixture` と軽量 CLI の `DetachedWorker`。プロダクション設定、CLI/SDK 版、DB migration の変更はない。既存 schema 34 の instance・operation・epoch と証拠列を使用する。

更新文書は [設計索引](../README.md)、[実装進捗索引](README.md)、[7-A の運用](phase-07-a-codex-cli.md)、[共通化記録](phase-07-a-backend-sharing.md)、[ロードマップ](../phase1-f/implementation-roadmap.md)、[Phase 7 依頼書](../phase1-f/implementation-briefs/phase-07.md)、[Capability](../phase1-d/capability-contract.md)、[実行ライフサイクル](../phase1-d/execution-lifecycle-integration.md)、[有効化条件](../phase1-f/live-and-copilot.md)、[テスト戦略](../phase1-f/test-strategy.md)、[利用者手順](../../subagents.md)、[レビュー判断](review-r46-r50.md) と本記録。

## 障害・競合試験

| 試験 | 観測した結果 |
| --- | --- |
| Red → Green | 修正前の `CodexCliProcessTest` は 6 件中、送信中に再確認する 1 件だけが失敗した。変更後は同じ試験で送信失敗を検出し、固定した 160 KiB の正常入力は子が計算した SHA-256 と一致した。 |
| 最初の write 前の取消 | writer が初回の確認で拒否する単体試験に加え、製品経路の本物の `withPreparedFence` が起動を許した直後、Fixture の ready を待って別 Connection から同じ承認行を DENIED にした。子が最初のバイトを読んだ印はなく、発行は 1、drain は不成立、採用は拒否された。 |
| 入力の一部だけを読む／全く読まない | 144,009 バイトの資料を本番上限内で固定した。子は 1 バイトだけ読むか、全く読まずに正規 JSONL を出し、pipe を保持する。終端が SQLite に到着した時点で、stop、承認取消、認証登録失効、Policy の公開範囲縮小、時計による期限切れを起こした。固定入力の書込みは完了せず、`STDIN_INCOMPLETE` と `drained=0` で終了した。exit code が子の正常終了（0）や自律タイムアウト（15）と異なることも検査した。 |
| 入力未完・異常終了・後着 | 未読のまま正常 JSONL を書いて終了する子では正常結果を拒否した。別試験で停止後の終端・使用量を同じストリームから受領し、成果を閉じた。pressure ケースは DB を開き直して元の operation が一件、UNKNOWN、終端 completed、小計 7、確定使用量なし、unknownUsage=1 を確認し、同じ計画の再実行を拒否した。 |
| 継承 pipe と cleanup | 160 KiB の入力、fork/holder/release の明示通知で、子の起動とルートの終了が列挙間に入るよう制御。所有ルート終了後も writer/両出力が未確認の構成で、監視は 8 秒の試験上限内に戻り、exit 0 と `STDIN_UNCONFIRMED`・drained=0 を記録した。テスト側が最後に保持者へ release を通知。通常の停止ケースでは専用 home を削除した。 |
| 時間の扱い | 実 OS の pipe とプロセス終了に実時間が要る。製品の drain は最大 2 秒、Fixture の未読・待機は 15 秒で自力終了する。順序はファイル通知、実際の承認行、耐久受領点、制御時計で定める。仮想スレッドの interrupt によるネイティブ write 終了は前提にしない。 |

Windows の初期 console-subsystem Fixture では、継承試験の同期点に届く前に所有ルートが終了するケースがあった。標準入出力を Java の pipe に接続したまま C# Fixture を Windows GUI subsystem としてコンパイルし、検査対象の子だけを明示的に作成する形にした。軽量 CLI では既存テストが PID ファイル生成直後の空文字を読んで失敗した。試験用 worker が同一ディレクトリで完成した PID ファイルを atomic move するよう修正した。

## 再現

Windows 11 Pro x64（build 26300）は Oracle JDK 25+36 を使用。パスには検証済みの公式配布物を指定する。Copilot のテストは無認証の Runtime 起動とローカル RPC Fixture を使う。

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX = '<0.162.1 Windows x64 公式 EXE の絶対パス>'
$copilotRuntime = '<2.0.12 の native/win32-x64 の絶対パス>'
$copilotTree = 'bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$copilotRuntime" "-Drei.test.copilot.tree=$copilotTree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
git diff --check 3f4faf35ad980db750cbf86dfd015dff69fd00af..HEAD
```

WSL2 Ubuntu 24.04 x64（kernel 6.18.58.1-microsoft-standard-WSL2）は OpenJDK 25.0.5.1+2。最終ビルドの classes/test-classes、依存 JAR、公式 Copilot Linux Runtime、Fixture を Linux の一時ファイルシステムに置き、JUnit Platform Launcher で実行した。Linux 側の作業コピーから同じセレクタを指定する Maven の再現例を示す。Runtime ツリーの照合値は `93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd`。

```sh
tests='ExternalAgentProcessCleanupTest,ProcessAncestryTest,OwnedAgentProcessTest,BackgroundProcessManagerTest#spawnReturnsImmediatelyAndCapturesOutput,CodexCliProcessTest,CodexCliEventsTest,CodexExternalAgentExecutorTest,CopilotRuntimeTest,CopilotManagementTest,PlanShellExecutionTest#spawnedCodexProfileRequiresAnEnvironmentAndFixedSnapshot+codexCliUsesOnlyItsApprovedProcess+copilotDisconnectAfterIdleKeepsEvidenceAndExposure+copilotUsesApprovedSnapshotAndRetainsUncertainCharges'
./mvnw -Pfull "-Dtest=$tests" "-Drei.test.copilot.runtime=$copilot_runtime" "-Drei.test.copilot.tree=$copilot_tree" test
```

R49 は両 OS の公式 0.162.1、空の専用 home/cwd、認証変数なしで `codex features list` を実行した。Rei の固定 TOML の UTF-8 SHA-256 は `304c14870778ec4ac0cfc2e3ded06b5fde9e8b2d5f573c43e08a83b23be54abf`。この TOML と同じ設定から該当の feature キーだけを除いた対照でも測定した。

## 最終結果

| 検証 | 成功・失敗・未実施 |
| --- | --- |
| Windows Backend 全体 | 1,529 suites、10,070 件。成功 **10,060**、失敗 0、エラー 0、Skip 10。Phase 7-A 基準から試験を 11 件追加した。Surefire XML と Maven の件数は一致し、Skip は既定リストと名前・理由が一致した。公式配布物を用いる任意の 3 件も実行した。 |
| Codex CLI と製品 Shell | プロセス 7/7、JSONL 7/7、製品経路 27/27。製品経路を含む Shell 全体は 84/84。捕捉・回収、親子照合、旧 Codex Executor、Plan HTTP、App Server RPC、Copilot SDK、Rei Local、SQLite の台帳・所有権を含む全体回帰で失敗 0。 |
| WSL2 x64 | 最終クラスの ZIP SHA-256 は `8e0cbc845577ec43acb435e554cce7e34be615043524ab13b138406276ec4658`。選択した 107/107 が成功（158.749 秒）。失敗、エラー、Skip、中断 0。 |
| 軽量 CLI | rei-cli 218/218、launcher 6/6、計 224/224。失敗・エラー・Skip 0。 |
| 品質 | アーキテクチャ 7/7（Guard 5、source report 1、package 1）。Spotless 3,529 ファイルで要変更 0。Checkstyle と SpotBugs は各 0 件、解析エラー・欠落クラス 0。CI の独立した XML 照合も成功。Maven package / verify は 43 分 43 秒で成功した。 |
| Native 設定 | 最終クラスに対して main の JSON 288 件、command 37、picocli field 69、record 12 を照合。test の JSON 16 件、command 7、field 21 も一致した。Native 実バイナリの動作と ARM64 実機は未検証。 |
| 文書・Git | 更新した Markdown 13 ファイルの相対リンク 187 件と見出し参照 30 件を照合。`git diff --check` に問題なし。提出前 fetch で新しい main はなく、追加統合は不要だった。 |

専用 Worktree の `target/r46-132af7ecf-verify.log`、`-terminal.log`、`-wsl.log`、`-count.log`、`-native.log`、`-events.log`（同一接頭辞）と Surefire XML に最終結果を保存した。途中で追加試験を入れる前の回帰結果は上表の集計に含めていない。

## 個別判定と後続

| 項目 | 判定 | 根拠と残る作業 |
| --- | --- | --- |
| R46 | PASS | 実行許可と実プロセスへの隔離の対応を配備別の有効化条件にした。実環境用 Admission は未提供。 |
| R47 | PASS | 初回・途中の失効、部分送信、バックプレッシャー、継承 pipe を両 OS の実プロセスで検証した。DB 再オープン後も不明曝露と小計を保存し、停止後の採用・再発行を拒否する。送信済みのバイトや捕捉外の子の writer を即時撤回する保証はない。 |
| R48 | PASS | JDK の時刻照合・OS 固有の終了処理と捕捉漏れを区別し、クラッシュ時の回収を有効化条件に記録した。 |
| R49 | PASS | 固定版ソース・schema・両 OS の無認証バイナリ診断と parser の異常受領を照合した。Provider 側のモデル、再送、実際の回数と課金の実証は有効化前に行う。 |
| R50 | PASS | 7-B で実際の利用箇所と異常系を確認してから抽出する対象、CLI 固有契約、正式な作業順序を記録した。 |
| 品質・Phase 7-A レビュー対応 | PASS | 最終コードで全体回帰・品質ゲートを完了した。 |
| 実環境 | **NOT READY** | 標準配布は拒否を維持する。実アカウント、外部推論・課金、OS 強制隔離、ホスト異常終了後の回収、Provider 停止は今回の実証外。 |
| Phase 7-B | 着手可 | 今回のレビュー成果を基準として別作業で開始できる。後続フェーズの実装は未着手。追加の利用者判断はない。 |\n