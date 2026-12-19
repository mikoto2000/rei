# Phase 7-A　検証と自己レビュー

## 基準と再現

作業開始時に `git fetch origin --prune` を実行した。基準は PR #689 の merge commit `1f287bdcf1e9d2dc842bb1c3230aa028e0cc55dc`。前段の承認済み先端 `0f49688c05c97cb88872a315a93b1de535e077b3` と `5c06adac34ff0b2af5a480d5e08d12e9026ffa66` はともに祖先で、後者とのツリー差分は空だった。前回検証対象 `adde82ac0907522660e43abd161ae1174bfadee6` を含む。専用ブランチは `codex/agent-delegation-phase7-a`、Worktree は `C:\Users\mikoto\.codex\worktrees\phase7-a\rei`。

最終検証対象は `1ba84e8d517cc6dfbb19e848df82705dd7f7eefd`。製品コードの先端は `c1507b6afc0770af73cf3bb41dc79796e648dc21`。機能ごとのコミットは次の通り。

| コミット | 内容 |
| --- | --- |
| `92bcb264d` | 手動専用 Profile、管理設定、権限、旧・新 YAML 境界の特性化 |
| `363529729` | Schema 34、観測と会計・照合の表示 |
| `a112c6b04` | 0.162.1 JSONL の相関、部分観測、有限の入力制限 |
| `3731f79d4` | 承認・witness・claim から管理プロセスへの接続 |
| `0c84ebcd9` | 実行体 Fixture、承認・停止・DB 再オープンの製品テスト |
| `eec384027` | 明示的な foreign ID の拒否、使用量内訳、版確認の分離、stdin の固定バイト、子孫回収と障害試験 |
| `bf1a3dbf5` | 運用・既存機能と共通化・引き継ぎの記録 |
| `eab9710b5` | 観測状態の読み書きを同期し、schema の生成 SQL をコンパイル時定数化 |
| `f61f62e41` | claim 後の起動失敗、stdin 切断、停止後の pipe 証拠を実プロセスで検査 |
| `fc491e2c3` | 旧バックグラウンドプロセスの回帰試験を両パイプの到着順に依存しない形に修正 |
| `c1507b6af` | 親 PID 再利用時の回収所有権を各親子間で照合し、Fixture 自身が通知した子と孫の終了を検査 |
| `1ba84e8d5` | 旧 cleanup の Mockito Fixture に親ハンドルと開始時刻を与え、実際の子が回収される契約を検査 |

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX = (Resolve-Path 'target/phase7-dist/codex-x86_64-pc-windows-msvc.exe').Path
$copilotDist = '<2.0.12 公式 win32-x64 配備ディレクトリの絶対パス>'
$copilotTree = 'bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$copilotDist" "-Drei.test.copilot.tree=$copilotTree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
git diff --check origin/main...HEAD
git diff --name-only origin/main...HEAD
```

関連するテストだけを再現する場合は `-Pfull` と `-Dtest=CodexCliEventsTest,CodexCliProcessTest,ExternalAgentProcessCleanupTest,ProcessAncestryTest,OwnedAgentProcessTest,CodexExternalAgentExecutorTest,SqlitePlanDispatchOwnershipTest,PlanShellExecutionTest` で `test` を実行する。Windows の子プロセス Fixture は OS の .NET Framework 4.x の C# コンパイラを使用する。Linux では専用ディレクトリに生成した Python 3 の実行体を直接起動する。両方とも argv、stdin、専用 cwd、許可した環境変数、起動回数を子側で検査する。

## 試験範囲

| 対象 | 確認した契約 |
| --- | --- |
| 旧経路・特性化 | 新 type が未登録の段階で新 YAML ケースが `BACKEND_UNSUPPORTED` になり、旧 Executor 11 件は成功。同じ 13 件が管理実装後にすべて成功。既存 `/agent`、実装、レビュー、モデル予算、停止、保存は旧ルートのテストを使用。 |
| 管理 CLI | 実装バイトコードで `backends`、`profiles`、`profiles personal`、ひな形出力、そのまま validate/reload、無効 Profile の status を実行。7 操作成功。モデル未検証は正規の終了コード 4 とデータを返す。 |
| 製品経路 | 20 ケース。元資料の変更、承認前拒否、再発行拒否、Plan 登録・課金経路・モデルの照合、ファイル差し替え／欠損、不正版、claim 後の障害、CLI 失敗・Tool・追加 turn・出力破損／過大、停止・承認取消・期限切れ、DB 再オープン、停止・照合・会計・曝露・suspend を検査。 |
| ストリーム | 単一 thread・turn、同じ累積値、ツール後の小計、合成ゼロ、別 thread、UTF-8、重複キー、異常な nesting、不完全な行を試験。明示的な foreign ID を持つ終端が修正前に成功に化ける Red を確認し、採否と会計の双方から排除した。 |
| プロセス | Windows / Linux で実際に 3 世代のプロセスを起動し、孫の ready 通知の後に既知の 2 子孫とルートの回収を検査。試験の安全弁は ready 10 秒・子孫の自律終了 20 秒。追加の実プロセス試験では intent 保存直後の実行体撤去、読み手が stdin を読まずに正常結果を返して終了するケース、ホスト停止後に pipe に残った終端・使用量を観測するケースを検査した。製品の stdout/stderr 待機は EOF または 2 秒。 |
| 会計・復旧 | 原資は既存 Plan subject に結び付く。再登録・名称だけの独立枠は追加していない。DB の元 operation、instance、epoch だけが観測を所有し、停止や失効後に元成果を採用しない。正の観測 token と確定不明、CLI 終端と未確認外部曝露を別々に検査。 |

WSL2 Ubuntu 24.04 では最終バイトコードを Linux 側の一時領域に展開し、依存 JAR、子プロセス・テスト home も Linux 側に置いた。classes/test-classes の ZIP は SHA-256 `0f166ca29c81cba9b65630afb935fb53101a794f70ba5f10995b51377e796fe0`。Codex 関連 44 件、旧プロセス回収 7 件、親子関係 3 件、既存バックグラウンドプロセスの両パイプ観測 1 件、前回と同じ Copilot 関連 41 件の計 **96/96**（71.163 秒）。失敗・エラー・Skip 0 件。RPC 切断を注入するテストの診断出力は JUnit の失敗件数に含めない。

WSL2 の同じ選択は、Linux 側の checkout、JDK 25、Python 3、公式 Copilot Linux x64 配備で次のように指定できる。今回の 2 OS 比較には、同一のコンパイル済みクラスを JUnit Platform に渡した。

```bash
tests='BackgroundProcessManagerTest#spawnReturnsImmediatelyAndCapturesOutput,ExternalAgentProcessCleanupTest,ProcessAncestryTest,OwnedAgentProcessTest,CodexCliProcessTest,CodexCliEventsTest,CodexExternalAgentExecutorTest,CopilotRuntimeTest,CopilotManagementTest'
tests="$tests,PlanShellExecutionTest#spawnedCodexProfileRequiresAnEnvironmentAndFixedSnapshot+codexCliUsesOnlyItsApprovedProcess+copilotDisconnectAfterIdleKeepsEvidenceAndExposure+copilotUsesApprovedSnapshotAndRetainsUncertainCharges"
sh ./mvnw -Pfull "-Dtest=$tests" "-Drei.test.copilot.runtime=$COPILOT_LINUX_RUNTIME" \
  -Drei.test.copilot.tree=93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd test
```

公式 CLI の無認証試験は Windows・Linux ともに `--version`、`exec --help`、`features list`、`debug models --bundled` が 0、`login status` は未ログインを表示して 1。固定設定を使い、実際のアカウントの探索・ログイン・モデル実行は行っていない。[配布物・環境ごとの hash](phase-07-a-codex-cli.md#採用版と実行体)

## 最終品質

| 最終検証 | 結果 |
| --- | --- |
| Windows x64 全体 | **1,529 suites、10,059 件。成功 10,049、失敗 0、エラー 0、Skip 10**。Surefire XML と最終 Maven 集計が一致。既存基準から 33 件増加。Skip の名前と理由はすべて想定リストと一致し、公式配布物を使う任意の 3 件も実行した。 |
| 製品 Shell | **77/77**。Codex CLI 20 件、従来の Copilot 製品試験 30 件を含む。 |
| プロセスと観測 | Codex JSONL 7/7、起動・stdin・後着観測 3/3、子孫回収・親子関係 4/4、旧プロセス回収 7/7、旧 Codex Executor 11/11、バックグラウンドプロセス 10/10。 |
| 既存 Backend・永続化 | Plan HTTP operation 1/1、App Server RPC 21/21、Copilot Runtime 6/6・管理 5/5、SubAgentRunner 38/38、DelegationShellIntegration 1/1、SQLite migration coordinator 27/27、ledger 12/12、ownership 6/6。いずれも全体件数に含む。 |
| WSL2 Linux x64 | 上記の関連 96/96。失敗・エラー・Skip 0。 |
| 軽量 CLI | rei-cli 218/218、launcher 6/6 の計 **224/224**。失敗・エラー・Skip 0、独立 reactor の verify 成功。 |
| 品質・配布物 | アーキテクチャ試験 7/7。Spotless は 3,529 ファイル・要変更 0。Checkstyle、SpotBugs、解析エラー、欠落クラスはすべて 0。CI の静的解析ゲートにも合格。Maven package / verify が **36 分 23 秒**で成功し、Spring Boot JAR に新 Backend、schema 34 の journal、既存 Copilot SDK 2.0.12 の同梱を確認した。 |
| Native 設定 | 最終バイトコードで main JSON 288 項目、command 37・picocli field 69・record 12、test JSON 16 項目、command 7・field 21 を照合。実 Native バイナリは未検証。 |
| 文書・Git | 更新 8 文書、相対リンク 141、見出し参照 14 の不整合 0。提出前の fetch 後も `origin/main` は `1f287bdcf1e9d2dc842bb1c3230aa028e0cc55dc` で変更なし。検証後のコミットには検証記録だけを含める。 |

実行記録は専用 Worktree の `target/phase7-1ba84e8d5-verify.log`、`phase7-1ba84e8d5-wsl.log`、`phase7-1ba84e8d5-terminal.log`、Surefire XML と静的解析 XML に保存した。

### 修正と再検証の経緯

- 早期の SpotBugs 解析でイベント状態の同期と動的 SQL に各 1 件の指摘が出た。イベント単位の更新と最終観測の読み出しを同期させ、DDL はコンパイル時定数にした。再コンパイル中に走らせた予備解析は欠落クラスを検出したため無効とし、コンパイル完了後に再実行した。CI ゲートで Checkstyle・SpotBugs ともに 0 件。
- Windows の先行全体回帰で、既存の `BackgroundProcessManagerTest.spawnReturnsImmediatelyAndCapturesOutput` が 1 回失敗した。stdout の ready を見ただけで別の読取スレッドの stderr も届いたと仮定したテストだった。両方を最大 5 秒の同じ条件で待つよう修正した。起動時間の上限、RUNNING の確認、両方の内容の検査を維持した。Windows の単独 10 ケースと WSL2 の該当ケースが成功した。

- 別の Windows 全体試験では、3 世代の Fixture が ready を通知した時点で `ProcessHandle.descendants()` が 5 件を返し、正確に 2 件と仮定した試験が失敗した。余分な 3 件の由来は未確定。Fixture が直接通知した子と孫の ID・親子関係・終了を実証する試験にした。中間親の開始時刻がルートより古く、末端の開始時刻だけは新しい場合、旧判定が回収を許す Red を別途再現した。ルートまで各リンクの生存と開始順を検査する修正により、同じ試験と実プロセス回収試験が成功した。旧 cleanup の肯定ケースは Mockito の子が親ハンドルを返さず失敗したため、実際の親子関係を Fixture に補った。既存 7 件と所有権・実プロセス試験の計 11 件を Windows で再確認した。

## 個別判定

| 項目 | 判定 | 根拠と適用範囲 |
| --- | --- | --- |
| 既存 CLI の棚卸し・特性化 | PASS | 旧 Executor、モデル指定、旧入口のテストと新 type の併存を確認。 |
| Runtime・配布物管理 | PASS | Windows・WSL2 の固定版の hash・起動、置き換え・版不一致・欠損時の拒否。読み取り専用配備と同時差し替え防止は live gate。 |
| 認証・課金・所有権 | PASS | 登録世代・Plan 原資と既存の独立 witness を再利用。旧経路と同一原資で独立発行できる実環境には許可を出さない。 |
| v1 YAML・管理 CLI | PASS | 共通 envelope、無効ひな形、設定再読込・状態照会、明示モデルの offline 診断、route の操作。 |
| Codex CLI Backend 製品経路 | PASS | YAML から Shell、実承認、予算、claim、SPI、ローカル実行体と検証・採否・DB 再オープンまでを通す 20 ケース。 |
| Tool-free・固定 Snapshot | PASS | 固定 stdin と明示モデルをダイジェストで束縛。Fixture で Tool 異常を拒否し、標準配布では OS 隔離が未証明の能力を閉じる。 |
| プロセス・停止・回収 | PASS | 通常終了、3 世代の回収、発行後の例外、停止と有限 drain を両 OS で確認。ホスト強制終了・離脱子孫は未検証。 |
| 使用量・終端証拠・結果不明 | PASS | 元の operation の観測小計、使用量不明、実行失敗、停止後の終端受信、採否の独立を確認。 |
| R35・R38 共通化 | PASS | 4 Backend の共通の発行・保護保存・採否と各 transport の観測を照合。[共通化記録](phase-07-a-backend-sharing.md) |
| 新旧経路の非回帰 | PASS | 通常チャット、既存委譲、旧 Codex・Claude Code、Plan HTTP・App Server・Copilot・Local を含む全体回帰が成功。 |
| 全体品質 | PASS | Windows 全体、WSL2 関連、軽量 CLI、静的解析、package / verify が成功。 |
| Phase 7-A | PASS | 人間承認済み固定資料の製品経路を Fixture で実証し、制限・手順・引き継ぎを記録。 |
| 実環境有効化 | NOT READY | 実認証・課金・隔離・旧経路との排他・Provider 発行回数・ホスト異常時の回収は未実証。 |
| Phase 7-B | レビュー後に着手可 | Claude Code の認証、出力、Tool、Session 所有権は個別検証。7-A の有効化を前提としない。 |

## 変更対象

| 分類 | ファイル |
| --- | --- |
| 管理と権限 | `DelegationDefinitions`、`DelegationConfigLoader`、`DelegationAdministration`、`DelegationCommands`、`SubAgentCommand`、`ToolPermissionPolicy` |
| 配備・プロセス | `CodexCliInstallations`、`CodexCliAdmission`、`CodexCliProcess`、`CodexCliEvents`、`ExternalAgentProcessRunner`、`PlanClient`、`WslPlanAppServerLauncher` |
| SPI・固定資料・採否 | `CodexCliBackend`、`CodexCliSnapshot`、`FixedSnapshotBackend`、`PlanShellExecution`、`PlanAttemptAdministration`、`PlanBudgetManagement` |
| 永続化 | `StorageMigrationCoordinator`、`CodexCliJournal`、`SqliteDelegationLedger`。33 → 34 で既存 operation を外部キーとする 1 表を追加。テストは一時 DB だけを使用。 |
| テスト | `CodexCliEventsTest`、`CodexCliProcessTest`、`BackgroundProcessManagerTest`、`ExternalAgentProcessCleanupTest`、`ProcessAncestryTest`、`OwnedAgentProcessTest`、`SqlitePlanDispatchOwnershipTest`、`CodexCliFixture`、`PlanShellExecutionTest` |
| 文書 | [運用・制限](phase-07-a-codex-cli.md)、[共通化・引き継ぎ](phase-07-a-backend-sharing.md)、本記録、[設計索引](../README.md)、[実装索引](README.md)、[ロードマップ](../phase1-f/implementation-roadmap.md)、[Phase 7 依頼書](../phase1-f/implementation-briefs/phase-07.md)、[利用者向け案内](../../subagents.md) |

## 未検証の範囲

実環境は **NOT READY**。登録した配布物の検証と、ツールやファイルを実行主体から OS レベルで隔離する権限は別々に検査する。標準配布には後者を許可する実装がないため、管理設定だけでは実推論を始められない。実契約の帰属、旧ログインとの排他、同時差し替え、OS の強制終了・電断での離脱子孫、Provider 内部の retry と課金停止は未実証。ARM64・DGX Spark・Native 実バイナリも未検証。Phase 7-B は今回のコード・検証のレビューを受けて別依頼で着手できる。後続フェーズは未着手。
