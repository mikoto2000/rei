# R108〜R112 検証・独立再レビュー

[対応内容](review-r108-r112.md) · [最終判定](../phase-08-final-assessment.md) · [要求と試験](../phase-08-evidence.md)

## 作業基準

- 開始時に git fetch origin --prune を実行。origin/main は `f7c7befc3bf9a82c994c75cd7192d15bac6fbba8`。[#714](https://github.com/mikoto2000/rei/pull/714) の提出ツリーと一致。前回の全体回帰版 `a33c6d77604acc3329f7adf1909bd275af83c424` は祖先。差は当時の Windows 割当リスト A / C と文書のみ。
- 専用 Worktree p8final/rei、ブランチ codex/agent-delegation-phase8-final-review。最終コード `b0e2a6f88a31c7d18a4e104dbc69d86be73897e5`。直前に再 fetch して基準不変を確認。試験選択を含む4ファイルだけを変更した。以降は文書のみ。
- 検査対象は合成資料、隔離したテスト用 DB と独立領域、制御応答、合成 Git。利用者の実 repository への新経路適用、実課金・実アカウント推論、実 Runtime 追加開示、production Host、旧切替・処分は対象外。

## 追加した受け入れ試験

- JUnit Launcher で Goal 対 Dot の共有最終枠と既存 F 単独 Git の2件成功を確認。既存の handoff に実装承認を要求した2件は APPROVED が期待1に対し実際0で失敗。製品経路を新たな人間決定まで進め、停止例と成功例、F 単独の3件が成功。失敗は試験が従来カバーしていなかった手順に由来する。
- P.acceptedReviewProceedsToIndependentImplementationAndMerge と P.stoppingReviewFencesItsApprovedImplementation を既存クラスに追加。ReviewFixture と ImplementationWorkflowTest を接続し、既存の履歴・独立証跡・評価・Git 判断の検査を共有した。DelegationLinux に両方のセレクタを追加。既存の試験選択、Skip、品質閾値は維持。時刻待ちを追加していない。

## 再現

[旧版の用意と実行コマンド](review-r103-r107-verification.md#再現)に従う。JDK 25、Windows の無認証試験用 Codex 0.162.1 と Copilot SDK 2.0.12 の固定配備、v36 / v37 / v39 / vc2 / vc3 を使う。専用ビルドで旧 classes、レポート、解析キャッシュを分離し、正式な Windows verify から得たクラスを WSL2 Ubuntu-24.04 の Linux 側に展開する。

~~~powershell
.\mvnw.cmd -Pfull '-Dtest=PlanShellExecutionTest#acceptedReviewProceedsToIndependentImplementationAndMerge+stoppingReviewFencesItsApprovedImplementation' test
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
python scripts/schedule-writers.py
python scripts/grant-writers.py 40
python scripts/dot-writers.py
java '@target/native.args' scripts/DelegationNative.java
.\.github\ci\static-analysis-gate.ps1
git diff --check f7c7befc3 HEAD
~~~

最初の行は2件だけの再現用。全体回帰時は選択を付けずに実行した。Windows の XML を[3分割する検査](phase-08-f-verification.md#再現)では当該版の .github/ci のリストを使い、実ランナーの成否は別に記録する。

## 自己レビューと独立審査

自分で製品コードとの差分、両経路の決定順、台帳の件数、拒否側の非発行、再起動後の照会と過去の判定を点検した。業務 receipt と HTTP のリクエスト受信を分け、実装の追加承認とレビュー受領の非代替性を確認した。

別担当による事前の独立審査では、製品経路、停止、段階ゲートと #716 に重大な指摘はなかった。指摘を受けて最終一枠の競合を開始する位置、Grant の保留理由と解除不可の検査、個別課題の登録と長期評価、CLI 設計案と現行コマンド、S の schema 40 と過去世代の区別を訂正・補強した。

## 実行結果

初回に補助検査をコンパイルと並行起動したため、未生成クラスを参照した旧 writer 3系統と Native 照合が失敗した。ビルドがテスト実行段階に入ったことを確認し、同じ SHA で軽量 CLI を含む補助一式を再実行した。旧 writer 全件、Native 設定の静的照合（main 292、test 16、commands 39、fields 86、records 15）、静的解析ゲート・分割・性能レポートの自己試験が成功。Native 実バイナリは UNVERIFIED。

| 対象 | 件数 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows 全体 | 10,932 | 10,922 | 0 | 0 | 10 |
| WSL2 正式セット | 1,193 | 1,193 | 0 | 0 | 0 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 |

- Windows は前回比 +2、WSL2 も +2、CLI は 218 + 6。重複する環境別の件数は合算しない。Windows の単一 verify は約89分。ArchUnit の PackageArchitectureTest 1件、ArchitectureGuardTest 5件、package、Spotless 3,616ファイル、Checkstyle 違反0、SpotBugs 指摘・解析エラーとも0で成功。
- Windows は ParentActivationTest 52、GrantBookTest 67、GoalDelegationTest 66、DelegationShellIntegrationTest 242、PlanShellExecutionTest 353、ImplementationWorkflowTest 52、SelectionTest 5 が成功。SQLite 移行・復元、SqliteDelegationLedgerTest 14、SqlitePlanDispatchOwnershipTest 6、既存6 Backend、旧 CodexExternalAgentExecutorTest 11、ClaudeCodeReviewsTest 18、通常経路の回帰を含む。
- Skip は WslPlanAppServerProcessTest、DocumentRendererProcessTest、FileWriteBenchmarkTest 2、ReadingEfficiencyBenchmarkTest 2、StructuredHttpBenchmarkTest、AnswerGenerationIoBenchmarkTest、StorageReadReuseTest、OfficialHolidayCsvTest。既存条件のまま。
- WSL2 実行は37分9.334秒。搬送前後のクラス SHA-256 は `a76a9d1742463cfe944d9e88de2423bb509a63bbdc0cb744421d2caa9890074c`。両 OS の review-ledger 121行（112種類）、implementation-ledger 2行、revision-ledger 1行、handoff-ledger 1行の計125行が種類別の出現回数まで一致。引き継ぎの値は review=3、observed=102、local=2、tokens=20、adopted=5、possible=0、merged=1。実課金の測定は含まない。
- CI 用の静的解析ゲートでも両解析0件。1,541 XML を現行の Windows 分割へ割当し、A 4,130（Skip 2）、B 6,393（8）、C 409（0）、合計10,932。check-test-partition で重複・割当漏れ・想定外 Skip なし。ローカルの XML 分類と GitHub Actions での実行は別判定。
- Phase 8 の全 Markdown と変更した関連文書、Phase 9 の依頼書・ロードマップの計82文書で相対リンク1,591件、うち見出し参照249件を照合し、未解決0。git diff --check 成功。

## 独立再レビューの結論

**GO**。実装担当と別のレビュー担当が `9fcc920f7dec2b52ec338f21443618cd281300a8` で事前指摘の反映、R108〜R111、#716、確定方針、段階ゲート、限定提供と未達の区別を確認した。1,541 XML・3分割・125行の台帳・検証ログ、リンク、試験と文書の対応を独立に再照合し、統合を妨げる指摘はない。レビュー側で取得できなかった作業ツリー状態は実装担当が専用 Worktree で確認した。

限定経路と横断契約は PASS。8-D 全体 PARTIAL、実配備 NOT READY、旧経路撤去 HOLD。最終検証コードからこの判定の記録までの差は文書のみ。提出 HEAD、差分一覧、PR の全ジョブ、通常のマージコミットと二親、ツリー一致、マージ後 CI の確定結果は PR と統合報告に残す。全ゲートを満たした時点で正式完了とする。
