# Phase 9-A　検証とレビュー

[診断手順](phase-09-a-inventory.md)・[比較](phase-09-a-routes.md)・[保全対象](phase-09-a-storage.md)・[次工程のシナリオ](phase-09-a-scenarios.md)

以下は初回提出時の履歴。後続の [R113〜R117 統合検証](review-r113-r117-verification.md) と分けて読む。

## 基準

- 作業開始時に `git fetch origin --prune`。origin/main と承認済み #717 は `77d4881622a7208fee3f0609d1b657b6b429d8a5`。Phase 8 検証コード `b0e2a6f88a31c7d18a4e104dbc69d86be73897e5` は祖先で、以降のツリー差は文書だけ。二重取込みなし。
- `codex/agent-delegation-phase9-a`、専用 `p9a/rei`。最終検証コード `e7071f9924f8e770cd1a50035218595b47d2976b`。検証成果の記録は別コミット。元の main、他の Worktree、既存変更に触れず、送信・PR・マージなし。
- 対象はソース・設計・テスト・隔離した合成環境。ユーザーの DB、実行中の設置、既存の業務 repo や実アカウントを読み取っていない。管理診断による metadata 取得・Backend 呼出・実課金なし。既存回帰の無認証 Runtime 試験や loopback Fixture と区別する。

## 受け入れと再現例

[InventoryTest](../../../src/test/java/dev/mikoto2000/rei/subagent/inventory/InventoryTest.java) に19件を追加した。最初に coordinator で準備した現行合成 S から読取境界を特性化。公開メソッド未実装、旧領域の状態や小計の不足、必要な保留不足、view 置換と内容不一致の見逃しを順に失敗として確認して実装した。旧式の書込みが writer で拒否されたので合成 seed は準備用 StorageDatabase.transaction に限定。診断中は coordinator、書込用 Connection、repository 初期化を通らない。

| 依頼の試験 | 直接確認した結果 |
|---|---|
| 現行と旧形式 | S40 は storage_migrations と rollout_origin を取得。S30 は PRE_31、欠損 C/M、operations 未確認。S36 は grants を保ったまま ALL_PLAN。S37 の縮約 DDL は帰属ありと全 Plan 各1、元 owner 不足。履歴改変なし |
| 権限・範囲 | 相対パス、不足引数、混在区切りのネットワーク名を拒否。明示対象なし、世代標識不一致、M 一つの公開読取で情報を返さない。旧通常引数・区切り後に診断を起動しない |
| 入力不整合 | 実世代の相違、DB なし、WAL 形式・sidecar、破損ヘッダ、台帳に代わる view は停止。snapshot の本体差を検出。検査で原本を正常化しない |
| R33・R70 | PRE_EXISTING / LEGACY、旧系列の debit 1、UNKNOWN 1、POSSIBLE 1、小計17、未検証結果1。再読も同判定。Grant 別名で消費をリセットしない |
| R43 と観測 | 同じ原資・異なる登録の 2 CLI は登録再確認 1、小計11+13=24、未確定使用量2。台帳の13を重複加算せず、精算未確認を維持 |
| 独立証跡 | 同数のまま W の op 名を変えると一致1→0、孤立1。payer 差替えも指紋で検出。S は不変。旧形式や独立領域全体の復元保証はない |
| 旧新の ID と業務残件 | 同名の別用途を区別。未受領レビュー1、未使用承認1、公開記録1、未統合版1、未完了 Git claim 1、C→S 欠損1。内容だけ変えた履歴は同件数でも C 指紋が変わる |
| 比較・候補 | 実サービスの旧通常提案と固定レビュー提案が別 ID で同じ変更を束縛。読取照合に限り候補。旧世代に戻した場合・本文不一致・証拠なしは HOLD。直接実装は未代替 |
| 製品入口 | 別 JVM の main で成功と不正形式を検査。専用ディレクトリ外の通常起動用データパスは新規作成なし。起動済みクラスの記録と出力を照合し、SpringApplication、migration、Plan 実行、ExternalAgent、HTTP Client 等の初期化なし。通常チャットと受付処理のコードは変更なし |

### 副作用の確認方法

診断準備後にコピー内を列挙し、相対名、最終変更時刻、fileKey、ファイル全体の SHA-256 を保存。子 JVM 正常・異常経路の後に同じ一覧と比較した。C/S/M 全バイト（schema、受付、承認、Grant、所有、予約、消費、結果と履歴を含む）、W、保護ファイル、所有者標本、模擬 ref、未統合ファイルとも差分0、新規 DB・sidecar なし。別途、旧系列と債務入りの S では二回の結果全体と媒体指紋を比較。個別の改変実験は前後不変の検査区間と分けた。再照会で変化し得る封筒の correlationId は比較しない。

副作用ゼロの根拠は上記の直接照合、クラス初期化の確認、JFR による子 JVM の ProcessStart と SocketRead / SocketWrite の検査、許可された SELECT とローカル読取りだけの呼び出し経路。HTTP・課金・Git 実行先へ進む分岐がない。ネットワークキャプチャや実支払記録、稼働環境での並行試験の結果ではない。模擬 ref はファイルで、実 Git の所有と公開は既存の隔離 Git 試験が別に担当する。

## 回帰の再現

JDK 25、Windows x64。依存物はローカルに準備してオフライン実行。[前回の手順](../../agent-delegation-phase8/implementation-progress/review-r108-r112-verification.md#再現)の固定 Runtime、v36 / v37 / v39 / vc2 / vc3 を用意する。`$env:REI_TEST_WINDOWS_CODEX` は 0.162.1、SHA-256 `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。`$sdk` は SDK 2.0.12 の Windows 用配置、`$repo` は WSL から見た Maven repository。旧クラス・レポート・キャッシュを分離してから実行した。

~~~powershell
.\mvnw.cmd -o -Pfull test-compile dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
.\mvnw.cmd -o -Pfull '-Dtest=InventoryTest,PackageArchitectureTest,ArchitectureGuardTest' test
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -o '-Pfull,quality' "-Drei.test.copilot.runtime=$sdk" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -o -f terminal/pom.xml verify
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
python scripts/schedule-writers.py
python scripts/grant-writers.py 40
python scripts/dot-writers.py
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
./.github/ci/static-analysis-gate.ps1
./.github/ci/test-static-analysis-gate.ps1
./scripts/test-check-test-partition.ps1
./scripts/test-test-performance-report.ps1
git diff --check origin/main
~~~

絞り込みの再現は Maven 表記。開発中は javac と JUnit Platform Launcher でも直接起動した。WSL2 はクラスの往復 hash を比較し、Linux 側の一時領域に展開。Windows 分割は Surefire の TEST-*.xml ごとに外側クラスを .github/ci/java-shard-a.txt、java-shard-c.txt の順で判定し残りを B とする。check-test-partition.ps1 に -ShardA/B/C、-ShardList、-ShardCList、-ExpectedSkips を指定する。ローカルでは実行した WindowsPlanAppServerProcessTest、CopilotManagementTest の条件付き Skip を期待値から外し、既存10件を厳密照合する。CI 設定は変更しない。

## 自己レビューと修正履歴

- 初期の SpotBugs で fileName の null 可能性2件と元接続の解放1件を検出。明示確認と unwrap 前の try-with-resources に変更した。予備の独立点検で起動引数、UNC、旧世代の保留、複数登録、両 CLI 小計、Host 独立記録と payer の観測範囲を修正した。
- 最初の Windows 全体回帰は `2dd26e262` で PackageArchitectureTest が新規 wiring 依存を検出して打切り。既存の SubAgentCommand に静的な管理受付を集約し、限定再試験は診断19件＋アーキテクチャ6件成功。基準緩和なし。最終成績は修正後のコードだけを採用する。
- 修正前の WSL2 先行試験（2dd26e262 と 5e929f7db）は各 1,211 成功・同じ1件が失敗。SQLite JDBC 3.54.1.0 の OSInfo が Linux で ProcessRunner 経由で uname を呼ぶため、ProcessBuilder の初期化を一律禁止した試験が失敗した。診断用 JVM で実際の起動を JFR 計測し、Unix 上でこのスタックからの uname -o / uname -m だけを許容する。ソケット読書きは閾値 0 ms で観測し、1件でも失敗とする。従来の Spring・migration・Backend・Socket 初期化禁止を維持した。Windows の当該試験と WSL2 の19件で再確認。中間版 5e929f7db の Windows 回帰を打ち切り、試験だけを変更した e7071f992 を再ビルドした。古いビルドの成績は合算しない。
- 追加点検で DAG の受付 receipt と child を別々に照合することを実装に合わせ、旧コマンド、権限拒否と画像不良の区別、ALLOCATING 中断と S32〜34 の小計不足を手順に明記した。
- 診断にデータ依存の SQL、登録変更、認証読取、所有権獲得、履歴修復、送信、Backend プロセス起動を追加していない。FK 全体や旧版の解釈、旧設定、Git 到達性、W 全連鎖、外部精算を自動証明しない。対象外・欠損・一部だけ読めた対象の拘束を残す。

## 最終検証結果

- WSL2 Ubuntu-24.04 Linux x64 は 1,212件成功、失敗・エラー・Skip・中断0。所要 41分59.509秒。転送前後のクラス一式の SHA-256 は `0e4079fb6159fd441f538a93402c1e05c4fe36bdb41f66ac4d8e42e85ca42581` で一致。前回比 +19。実行資材を Linux 側に展開した。
- 軽量 CLI は単体218件と統合6件、計224件成功、失敗・エラー・Skip 0。schedule / grant 40 / dot の旧 writer 試験、CI ゲート・分割・性能報告の自己試験は各 exit 0。Native 用設定の静的照合も exit 0（main=292、test=16、commands=39、fields=86、records=15）。実バイナリ、実 OS 隔離は UNVERIFIED。
- Windows Backend の JDK 25 / Maven `-Pfull,quality verify` は BUILD SUCCESS（約1時間48分）。10,951件、成功10,941、失敗0、エラー0、既定 Skip 10。前回比 +19、追加の InventoryTest は19/19。実装 Workflow 52、GrantBook 67、StorageMigrationCoordinator 27、DelegationShellIntegration 242、PlanShellExecution 353、Architecture Guard 5、ArchUnit 1 は全件成功。既存の Phase 8-A〜F、R108/R109、旧入口と6 Backend を含む。
- Skip は WslPlanAppServerProcessTest、DocumentRendererProcessTest、StructuredHttpBenchmarkTest、AnswerGenerationIoBenchmarkTest、StorageReadReuseTest、OfficialHolidayCsvTest が各1、FileWriteBenchmarkTest と ReadingEfficiencyBenchmarkTest が各2。Windows 向けの既存期待値と一致。
- 1,542件の Surefire XML を集計し、Windows A 4,130（Skip 2）、B 6,412（8）、C 409（0）。分割検査は重複・漏れ・想定外 Skip なし。ローカルで CI と同じ検査を行った。GitHub Actions を起動していない。
- 両 OS の review-ledger 121行（112種類）、implementation-ledger 2行、revision-ledger 1行、handoff-ledger 1行の計125行が出現回数まで完全一致。実課金量の評価を含まない。
- Spotless は3,621ファイル全て適合。Checkstyle 0、SpotBugs 指摘0・解析エラー0、CI 静的解析ゲートも両解析0。package 後の `rei-0.0.1-SNAPSHOT.jar` を別の私有 S30（storage_migrations の完了行のみ）で実行。JSON は OK / PRE_31 / HOLD、通常表示は `Release U0/U1   S30   PRE_31   migration=HOLD`。DB の SHA-256 は不変で通常起動のデータディレクトリ生成なし。
- 文書は変更対象、DEVELOP.md、Phase 9 個別依頼一式とロードマップを含む15ファイルの相対参照274件、うち見出し27件を照合し、未解決0。`git diff --check` 成功。

## 差分の追跡

| コミット | 変更単位 |
|---|---|
| `6de2159d5` | S40 の単独画像と起源の特性化 |
| `9a6634645` | 起動前分岐、私有コピー、メモリ内診断 |
| `b85ec3e18` | 台帳、業務記録、独立証跡の照合 |
| `813e0cd12` | 提案の束縛と経路の分類 |
| `c299f72ea` | 権限、子 JVM、画像・内容の検証 |
| `2dd26e262` | 事前指摘の修正、部分小計、旧版と登録の保留 |
| `5e929f7db` | SubAgentCommand からの管理受付 |
| `e7071f992` | JFR による OS 判定と外部作用の区別 |
| `df89c5e26` | 入口、保全、診断、設計進捗と復元シナリオ |
| `f5a1e4c47` | 回帰・副作用の照合と実装記録 |

変更ファイル全件。以下の同じ行のファイルは左欄のディレクトリからの相対名。

| 配置 | ファイル |
|---|---|
| リポジトリ直下 | DEVELOP.md |
| scripts | DelegationLinux.java |
| src/main/java/dev/mikoto2000/rei | ReiApplication.java、subagent/SubAgentCommand.java、toolcontract/RegisteredCredentialFile.java |
| 同 subagent/inventory | Comparison.java、Inventory.java、InventoryCommand.java、OfflineCopy.java |
| src/test/java/dev/mikoto2000/rei/subagent/inventory | InventoryTest.java |
| docs/agent-delegation-phase1/phase1-f | implementation-roadmap.md、phase-09-roadmap.md、implementation-briefs/phase-09.md、implementation-briefs/phase-09-a.md |
| docs/agent-delegation-phase1/implementation-progress | README.md、phase-09-a-inventory.md、phase-09-a-routes.md、phase-09-a-storage.md、phase-09-a-scenarios.md、phase-09-a-verification.md |

追加 migration、schema、実行設定、依存、CI 基準の変更はない。検証後の文書記録を含む確定一覧は `git log --reverse --oneline 77d488162..HEAD`、`git diff --name-only 77d488162...HEAD`。自身のコミット ID と提出 HEAD は提出報告に記す。

## 残件

[Windows CI の変動 #703](https://github.com/mikoto2000/rei/issues/703) と [共通基盤の長期評価 #716](https://github.com/mikoto2000/rei/issues/716) は別課題。DAG #699、Scheduler #701、Dot #704、実 Runtime 条件 #706、開示 #707、レビュー #709、実装 #713 も継続する。今回の根拠はリポジトリ内の [Phase 8 の引き継ぎ](../../agent-delegation-phase8/phase-08-final-assessment.md) で、外部サービスへの照会・Issue 更新はしていない。

## 独立最終レビュー

**GO（9-A の限定範囲）**。実装を担当していないレビュー担当が、開始基準 `77d4881622a7208fee3f0609d1b657b6b429d8a5` から `f5a1e4c478ea2d491f070d06a143e7481e15c486` までの実装・試験・文書と証拠を再確認した。先の修正は反映済み、必須の残指摘なし。検証コード以後は文書だけ。担当者は Windows の XML 1,542件を独立集計し、WSL2、CLI、分割、台帳125行、静的解析、旧 writer、Native 設定と JAR の結果を照合した。

| 依頼第15節の項目 | 判定と確認根拠 |
|---|---|
| 1 製品経路 | GO。ReiApplication から SubAgentCommand の明示分岐、子 JVM と JAR で S30 が PRE_31 / HOLD |
| 2 読取と副作用 | GO。メモリ上の query_only、全媒体の前後比較、JFR とクラス初期化。OS 検出と Backend 起動を区別 |
| 3 権限と保護 | GO。私有 ACL・owner・世代・経路、広い読取権を拒否、保護値とパスを出力しない |
| 4 保全 | GO。旧世代、R70、既消費、UNKNOWN・POSSIBLE、部分観測、W、未受領・未統合・claim を確認 |
| 5 網羅性 | GO。入口、6 Backend、Runtime、認証世代、支払主体、DAG の照合キーと旧版の制約を記載 |
| 6 誤った昇格の防止 | GO。C の一置換の保存内容だけ条件付き。設置と経路は HOLD |
| 7 9-B 入力 | GO。18例に、世代、準備、停止、照合と保留範囲あり |
| 8 範囲の限定 | GO。移行、復元機構、切替、撤去、処分なし |
| 9 既存契約 | GO。Phase 8 の業務と認可・会計、利用者判断と R101・R106 を維持 |
| 10 配備と Release | GO。8-D・旧機能全体 PARTIAL、実環境 NOT READY、撤去・U2・U3 HOLD、U4 HOLD・別承認 |

## 開始後に観測した main 差分

別途更新された追跡参照 `origin/main` は `a7dc34d201e12a5ef1c6c5d4d6545d14db1fe19b`（#720）。基準との共通祖先は #717。Shell の失敗通知と Run の関連付け、継続時の通知先、取消イベントの識別など20ファイルの変更。共通の変更先は ReiApplication.java だけで、先頭の診断分岐と後段の Shell 処理は別箇所。承認済み開始点を維持し、9-A への取込み、main への統合はしていない。

実装担当が追加で `git merge-tree --trivial-merge` の表示を確認し、target/compat720 内だけで #720 の変更ファイルと共通ファイルの三者比較結果（`git merge-file -p`）をコンパイルした。JDK 25、既存 classpath と Lombok 処理を使い、InventoryTest、ReiApplicationCommandNotificationTest、EventJsonCodecTest の計39件成功。これは局所的な互換性確認で、#720 を含む全体回帰・独立 GO ではない。統合時はその時点の main に対して再検証する。

9-A の評価作業は PASS。9-B は未着手。main 統合後、対応表の承認、旧世代の隔離再現と権限確認を経て開始可否を判断する。
