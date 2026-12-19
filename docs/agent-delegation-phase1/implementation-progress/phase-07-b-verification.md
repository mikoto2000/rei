# Phase 7-B　統合・検証・自己レビュー

## Git の作業基準

Phase 7-A と R46〜R50 を [PR #690](https://github.com/mikoto2000/rei/pull/690) で統合した。作業開始時の base は `1f287bdcf1e9d2dc842bb1c3230aa028e0cc55dc`。承認済み 7-A の `3f4faf35ad980db750cbf86dfd015dff69fd00af` は承認済みレビュー head `6c99a9471a85104a495c790d44b38800b5472deb` の祖先で、各 remote ref と一致した。統合では base と head を両親とする通常の merge commit を使用した。

PR の8ジョブが成功した。内訳は Windows Backend A/B、POSIX、partition、静的解析、軽量 CLI、Native frontend、Native Rust。ブランチ保護に個別指定された必須ジョブは0件。マージ後の `git fetch origin --prune` で得た `da2aea3c2b2195db899f0b9cfe8c8593bddb6a6b` と承認済み head の tree は両方とも `241a97f53d174e22b5e2536a0a3d9e4f07a67b9a`。マージ後の push に対する [Java](https://github.com/mikoto2000/rei/actions/runs/48955027125)、[Client](https://github.com/mikoto2000/rei/actions/runs/48955027211)、[静的解析](https://github.com/mikoto2000/rei/actions/runs/48955027128) も成功した。

7-B はこの merge commit から作ったローカルブランチ `codex/agent-delegation-phase7-b`。専用 Worktree は `C:\Users\mikoto\.codex\worktrees\phase7-b\rei`。製品・テスト・Native 設定の最終検証対象は `e5c34976a40e52c6f6ba95e3e316cb4bbe455fdf`。以後の文書コミットと検証コードの一致は `git diff --exit-code e5c34976a HEAD -- src pom.xml terminal .github` で確認できる。

## 実装コミット

| コミット | 内容 |
| --- | --- |
| `b8d55eb57` | 旧経路と公式版、認証・既存所有者の基準 |
| `3885db156` | 手動専用 Backend、v1 YAML、CLI と設定モデル |
| `24ad7a117` | schema 35、Operation ごとの Claude Session owner・会計・終端証拠 |
| `ba3adb8ed` | R47 の分割送信、所有プロセス、出力制限、有限 drain の共有 |
| `18a115304` | 固定入力、登録 API key、保守的な API 原資、手動承認からの製品経路 |
| `5c196fcd8` | Windows / Linux プロセス Fixture と製品 Shell E2E |
| `17e97dbb2` | Session の二重帰属・終端矛盾・部分会計・Native 静的登録、Codex の既存診断を維持 |
| `4a4a23be8` | init の認証元と実行版の照合、秘密を含む ID の除外、課金別名・所有者境界の検査 |
| `e5c34976a` | ローカルの失敗報告とネストした init から成果採用や外部曝露解放が発生するのを防止 |

### 変更ファイル

Java パッケージは `src/main/java/dev/mikoto2000/rei/` からの相対位置。テストは同じパッケージ構造の `src/test/java/` にある。ファイル名の末尾は `.java`。

| パッケージ | 対象 |
| --- | --- |
| delegationplan | ClaimedCliProcess、CliJsonLines、VerifiedCliExecutable、ClaudeCodeAdmission、ClaudeCodeBackend、ClaudeCodeEvents、ClaudeCodeInstallations、ClaudeCodeSnapshot、CodexCliEvents、CodexCliInstallations、CodexCliProcess、FixedSnapshotBackend、PlanAttemptAdministration、PlanBudgetManagement、PlanShellExecution |
| storage | ClaudeCodeJournal、PlanRouteWitness、SqliteDelegationLedger、StorageMigrationCoordinator |
| copilot、toolcontract、core/policy | CopilotAccounts、RegisteredCredentialFile、ToolPermissionPolicy |
| subagent、subagent/delegation | DelegationCommands、SubAgentCommand、DelegationAdministration、DelegationConfigLoader、DelegationDefinitions |
| tests | delegationplan/ClaudeCodeEventsTest、subagent/delegation/ClaudeCodeFixture、subagent/delegation/PlanShellExecutionTest |
| resources | 本番の META-INF/native-image/dev.mikoto2000/rei-picocli/reflect-config.json に Claude 設定・入力の3 record を追加 |

[設定・運用](phase-07-b-claude-code.md)、[共通化・引き継ぎ](phase-07-b-backend-sharing.md)、本記録、[設計索引](../README.md)、[進捗索引](README.md)、[ロードマップ](../phase1-f/implementation-roadmap.md)、[Phase 7 依頼書](../phase1-f/implementation-briefs/phase-07.md)、[テスト戦略](../phase1-f/test-strategy.md)、[利用者向け手順](../../subagents.md) を更新した。完全な差分は `git diff --name-status da2aea3c2..HEAD` で取得できる。DB migration は Claude 専用の証拠表を既存 coordinator に登録した schema 34 → 35 の一件。テストは専用一時 DB を使用した。

## 障害・競合と自己レビュー

| 境界 | 試験で確認する振る舞い |
| --- | --- |
| 旧経路 | ClaudeCodeReviewsTest、ClaudeImplementationAdapterTest、既存 Extensions 試験で購読認証、モデル、履歴、停止、実装・レビューの契約を特性化 |
| 製品入口 | v1 YAML → Picocli / Application Service → Role / Profile / Policy → 人間承認 → 予算予約・witness → Operation claim → SPI → 実プロセス → 保護保存・ホスト採否を通す。異なる資格情報・課金経路・既存所有権は開始前に拒否 |
| 入力・取消 | 承認前の未起動、承認後の元資料変更、R47 の初回 write 前の承認取消、pipe バックプレッシャー中の stop・承認取消・認証更新・期限切れ。元操作は一件、再発行を拒否 |
| Session owner | SQLite を開き直し Project・Rei Session・principal が異なる照会を個別に拒否。二件目の正規に承認された Operation が同じ外部 Session を報告しても、最初の証拠は保持し、二件目に会計・採用を帰属させない |
| ストリームと会計 | 改行単位の有界ストリームに Tool、追加 turn・別モデル、別 Session、破損 JSON、出力過大、exit 異常・終端欠測を注入。同じ result の再配送は一回分のみ計上、欠測は null。停止中も既知の使用量を回収する |
| 採否の最終フェンス | API key を渡したプロセスが OAuth や異なる版を報告したケースと、秘密を含む request/result ID の4件が修正前に失敗。モデル・Tool・停止理由・追加結果をモデルの正常終了に読み替えない。ローカル失敗 result で CLI が正常終了したケース、サブエージェントの init も個別に試験 |
| 後始末と OS | 既存の3世代 Fixture と R47 の inherited pipe・回収試験を再利用。Windows C# GUI subsystem の子、Linux Python の子を実際の Java ProcessBuilder で起動。順序は ready 通知、耐久受領点、制御時計で調整。製品 drain 2秒、未読 Fixture の自力終了15秒が実時間の上限 |
| 実 Runtime | 公式 2.1.341 で空の home、最小環境、資格情報なしの版・help・auth status を両 OS で確認。Windows は `--max-turns 1` の構文を auth status で確認し、不正オプションが別途拒否されることも比較した。実アカウントの推論・課金は対象外 |
| Native | main/test の登録を実コンパイル済みクラスと照合する。Native Image に対する新 Backend 起動は拒否。実 Native バイナリ、ARM64、DGX Spark は未検証 |

## 再現方法

Windows の JDK 25、Windows x64 版 Codex 0.162.1 の公式 exe、Copilot SDK 2.0.12 同梱の Runtime 1.0.125 を用いる。検証の対象コードを checkout した専用 Worktree で以下を実行する。

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX = '<公式 codex.exe の絶対パス>'
$copilot = '<公式 native/win32-x64 配備の絶対パス>'
$tree = 'bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$copilot" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
git diff --check da2aea3c2..HEAD
```

関連する製品・会計・旧経路の境界は次のように再現できる。

```bash
tests='ClaudeCodeEventsTest,ClaudeCodeReviewsTest,ClaudeImplementationAdapterTest,CodexCliProcessTest,CodexCliEventsTest,CodexExternalAgentExecutorTest,ExternalAgentProcessCleanupTest,OwnedAgentProcessTest,ProcessAncestryTest,BackgroundProcessManagerTest#spawnReturnsImmediatelyAndCapturesOutput,CopilotRuntimeTest,CopilotManagementTest'
tests="$tests,PlanShellExecutionTest#claudeCodeUsesApprovedSessionAndRetainsUncertainUsage+claudeProfileBindsCredentialAndRefusesPlanRegistration+spawnedCodexProfileRequiresAnEnvironmentAndFixedSnapshot+codexCliUsesOnlyItsApprovedProcess+copilotDisconnectAfterIdleKeepsEvidenceAndExposure+copilotUsesApprovedSnapshotAndRetainsUncertainCharges"
sh ./mvnw -Pfull "-Dtest=$tests" "-Drei.test.copilot.runtime=$COPILOT_LINUX_RUNTIME" \
  "-Drei.test.copilot.tree=$COPILOT_LINUX_TREE" test
```

WSL2 では最終コンパイル結果と依存 JAR を Ubuntu 24.04 側の一時領域に展開し、Linux の JDK 25 で同じクラスを実行する。実行体 Fixture、テスト home、SQLite、Copilot Runtime は Linux 側のファイルシステムに置く。公式 CLI の配布 hash は[運用記録](phase-07-b-claude-code.md)にまとめた。ライブ有効化には、実課金原資、旧経路との排他、OS の実効隔離、Provider 側の発行・停止、異常終了時の全子孫回収について配備別の立証が残る。

## 最終コードでの個別検証

Windows の製品 Shell による Claude 27件、stream-json の契約21件の計48件が成功した。判定は成功48、失敗0、エラー0、Skip 0。メインの外部推論を使わずに購読の既存経路を特性化した。新規 YAML は実装前に `BACKEND_UNSUPPORTED`、登録後は正しく解決し、Plan 登録を指定すると拒否された。元の Codex で利用者向け異常診断が変わった試験は共有処理の製品名を保持して解消した。

軽量 CLI は218件、launcher は6件、計224/224で verify に成功した。Picocli は設定のひな形・validate・reload・状態・一覧を、新規一時ディレクトリで7操作確認した。Native 静的照合は main の291登録、コマンド37・フィールド69・record 15、test の16登録、コマンド7・フィールド21で成功した。実バイナリの検証は Phase 11 に残る。

WSL2 Linux x64 では175/175が成功（131.158秒、失敗・エラー・Skip 0）。使用した最終コードの classes/test-classes アーカイブの SHA-256 は `aee535f1665d6e3fb710318e7de225085a5949d6a25b0942ebf76b5ab6e3fedf`、Linux Copilot 配置ツリーは `93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd`。既存 Codex R47、子孫回収、Copilot、旧 Claude と新 Claude を同じ JUnit 実行に含めた。

移行の追加検証では承認済み 7-A の実クラスで一時 schema 34 DB を作り、停止済みの曝露スコープを一件登録した。7-B の coordinator で schema 35 に移行後、生成されたバックアップが schema 34 と元の停止状態を保持し、新 DB だけに Claude 証拠表があることを読み取り専用接続で確認した。再オープンで再移行は発生せず、曝露の停止状態も維持された。

## Windows 全体回帰と提出時の照合

| 最終コード `e5c34976a` の対象 | 結果 |
| --- | --- |
| Windows Backend 全体 | 1,530スイート、10,119件。成功10,109、失敗0、エラー0、Skip 10。前回から49件増加（Claude E2E 27、イベント21、YAML 1） |
| Skip | 10件すべて `config/test-expected-skips.json` の試験名・理由と一致。オプションの実 Codex 2件・Copilot Runtime 1件は実行成功 |
| 製品 Shell | 112/112。旧来84件と Claude 製品27件、YAML 1件。単独契約21件も別スイートで成功 |
| 既存 Backend・復旧 | App Server RPC 21、Copilot 管理5・Runtime 6、旧 Codex Executor 11、Codex CLI process 7・events 7、Plan HTTP operation 1、SubAgentRunner 38、SQLite 台帳12・dispatch 所有権6。全体回帰にはチャット、/resume、Goal・DAG・Scheduler・Dot と既存実装・レビューも含む |
| ArchUnit とアーキテクチャ | 7/7（Guard 5、SourceReport 1、PackageArchitecture 1） |
| Spotless・Checkstyle・SpotBugs | Spotless 3,541ファイル、要変更0。Checkstyle 0件、SpotBugs 0件・解析エラー0・欠落クラス0。CI の XML gate で別途照合 |
| Maven | `-Pfull,quality verify` は29分24秒で BUILD SUCCESS。package / verify と軽量 CLI reactor はともに成功 |

事前の Red、途中のコミットで開始した回帰、選択試験の合計を Windows 全体の結果に含めていない。根拠は最終コードの `target/7b-verify-e5c34976a.log`、`7b-terminal-e5c34976a.log`、`7b-wsl-e5c34976a.log`、`7b-proof-green.log`、`7b-admin-e5c34976a.log`、`7b-native-e5c34976a.log`、Surefire XML と `target/static-analysis-gate.md`。作業開始・主要作業後・最終検証前・提出前にリモートを確認した。提出時の `origin/main` は `da2aea3c2b2195db899f0b9cfe8c8593bddb6a6b` で追加取り込みは0件。文書コミット `4d4f00975` とこの検証記録が製品検証 SHA に続く。最終の全コミットは `git log --reverse --oneline da2aea3c2..HEAD` で再現できる。

## 完了判定

| 対象 | 判定 | 根拠・範囲 |
| --- | --- | --- |
| 作業Ⅰ・7-A と R46〜R50 の統合 | PASS | PR #690 の8ジョブ、マージ後3 workflow と承認済み tree の一致 |
| 旧 Claude Code の特性化・新旧非回帰 | PASS | 購読用 Executor、レビュー履歴・既存実装入口を維持。新 Backend 無効で従来の契約を検査 |
| Runtime・配布物 | PASS | 固定版の公式 x64 配布物、実体・ツリーの hash、起動直前の照合と専用 home/cwd |
| 認証・課金・所有権 | PASS | Fixture の明示登録、認証世代・原資・witness。別名、実行時失効、非 pristine DB、認証元の不一致を検査 |
| v1 YAML・管理 CLI | PASS | 標準 type、静的管理と無効ひな形、明示モデルの offline 診断。refresh 非対応 |
| Claude Code 製品経路・Tool-free 固定資料 | PASS | 人間承認、予算、claim、SPI、所有プロセス、ホスト検証・採否を通した製品 E2E。実 OS の隔離実証は有効化条件 |
| Session owner | PASS | 元 Operation・instance・発行 epoch・所有 Scope、外部 UUID の一意制約と再オープン |
| プロセス・停止・回収 | PASS | 管理プロセスと捕捉済み子孫、R47 の未読・停止・失効・drain を2 OS で検証。ホスト強制終了後の完全回収は未検証 |
| 使用量・終端・結果不明 | PASS | エラー・不正相関・停止では元 Operation を保全。観測小計と usage unknown、推計金額、請求確定を区別 |
| R35・R38・R50 | PASS | 共通の SPI・採否を保持し、2 CLI の実利用箇所でプロセスと有界ストリーム処理を再利用 |
| 全体品質 | PASS | Windows 全体回帰、WSL2 関連試験、軽量 CLI、静的解析、package / verify と Native 設定の照合 |
| Phase 7-B / Phase 7 全体 | PASS / PASS | 手動の限定資料レビューを実装し、独立レビューに提出可能 |
| 実環境有効化 | NOT READY | 実資格情報、課金、実効隔離、外部発行回数と異常終了後の保証は配備別の立証待ち |
| Phase 8 | 独立レビュー承認後に着手可 | R34 と R37、上位 Run の所有者・公開範囲を手動経路とは別に検証する |

今回の設計・実装に追加の利用者判断はない。Phase 7-B は専用ブランチのローカルコミットまで。Phase 8・9・10-D〜F・11 の実装は未着手。

文書9件の相対リンク172件と見出し参照22件を照合し、欠落0件。`git diff --check` と製品・テスト・ビルド設定の検証 SHA との差分照合も成功した。
