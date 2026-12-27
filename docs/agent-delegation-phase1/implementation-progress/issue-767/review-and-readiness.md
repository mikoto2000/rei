# #767 独立レビューと次回実行の準備

この文書と Windows 証跡は初回候補 `d969d225dc0fca3ad5b818589cf95121b34b0020` の記録。基点は `8c0a6289200d208aebe5f53ed7c3e0e0b9dbd71f`、基点ツリーは `439a1b04475b55c96d8ac970614f0a780dc62484`。初回候補のコミット・ツリー・確定差分のハッシュはローカルの `target/review767/candidate.json` に記録した。 [Windows 検証記録](../issue-767-retention-verification.md) · [初回試験とソースの SHA-256](correctness-windows.json) · [独立レビュー指摘への対応と再試験](review-followup.md)

## 差分の確認点

| 指摘 | レビュー対象 | 確認済みの証拠 |
|---|---|---|
| 1. ヒープ | `Retention760.java` の重複しない登録 ID と実保持数、旧 JSON・CSV・性能報告の訂正 | 小規模の計測器自己試験で重複と誤件数の拒否を確認。旧 5,992 B は実保持8件の履歴 |
| 2. 並行 | 原子的な制御時計、作業・回収スレッドの共通期限、同期区間内の最大件数 | 4×8回の Windows 合成確認で、受付・照会・解放・回収と最大64件を確認 |
| 3. 判定と採証 | `run760.py` の環境・反復照合、回収 p95、ディスク、別 JVM、時刻・予約故障 | Python 5件。Windows の Java 計測器自己試験5項目と、正常終了・強制終了後の合成復旧を確認 |
| 4. 任意保存 | `CopilotRetention` の予約取消しと再予約、`PlanShellExecution` の確定成果・台帳・独立証跡・会計の事前照合 | RED 15件（成功7、失敗6、エラー2）。最終 GREEN 109件。予約拒否直後は基点1件、修正版0件 |

既存関連回帰406件は、SpotBugs 指摘に対応する前の版で全件通過。主要クラスの SHA-256 を比較すると、その後の製品クラスの変更は `CopilotRetention` の時刻例外の分類に限られる。最終 GREEN 109件は、この変更を含む保持単体9件、手動 CLI の故障注入12件、既存 Copilot CLI 88件。軽量 CLI 240件は基点から展開した reactor で通過。最終版の Checkstyle・SpotBugs は各0件、Spotless と静的解析ゲートも通過した。

## 実行枠の事前条件

- 2026-12-27 JST の確認では Windows 側の C: は固定 NTFS で、確認時の空きは約185.8 GB。OpenJDK 25+36-3489 と Python 3.12.10 を確認した。作業は専用 worktree 配下の C: に置く。オフライン Maven キャッシュと設定は `target/correctness767/maven-repository`、`target/correctness767/offline-settings.xml` にある。
- Ubuntu 24.04 は停止中の WSL2。VHDX がある F: の空きは約672.4 GB、ホスト側は ReFS。ゲスト内の Linux ローカル領域の種別・空き容量、x64、JDK 25、Python 3 と `findmnt`・`timeout` は、実行が調整された時点で確認する。計測と製品試験の子プロセスは Linux 側の専用一時領域に置く。
- 確認時に旧 #760 計測 JVM と既存 Rei JVM が稼働していた。両方とも状態を維持した。#762 のビルド・試験・計測や他の測定負荷との重複を避ける時間枠を確認してから、本測定または WSL2 製品回帰を開始する。
- 性能本測定は候補のクリーンな worktree から、Windows で `python scripts/perf760/run760.py windows wsl2 summary` を実行する。必要に応じて上記キャッシュと設定を `REI760_MAVEN_REPOSITORY`、`REI760_MAVEN_SETTINGS` に指定する。JDK 25、G1、512 MiB、両 OS 各3独立 JVM、各組2,000標本、4×1,000の既定条件を保持する。単一 run ID に全反復を取り、SHA・ツリー・クラスと条件の指紋を照合する。
- WSL2 の #767 製品回帰には、Windows 最終版のクラスとローカル依存を用いる合成試験専用の選択を準備した。従来の `delegation-wsl.py linux` は実 Runtime の provisioned handshake 用プロパティを渡すため、今回の実 Runtime 不使用の実行にはローカルの合成試験用ランチャーを使う。従来の選択一覧と入口は保持する。
- WSL2 の選択は Copilot の保持単体・手動コマンド・関連経路（Windows で109件）と、委譲シェル・親・台帳・合成 Runtime・オフライン管理（同318件）を別々に実行できる形にした。Windows の過去の Surefire XML と各セレクターを照合し、両ランチャーをキャッシュ済み JUnit 6.1.3 でコンパイルした。従来の試験一覧にある実 Runtime provisioning はこの合成枠に含めていない。
- ローカルの `target/review767/wsl-synthetic/launch.py` は引数なしで候補の入力だけを検査する。承認された実行枠では、WSL2 から `--run focused` または `--run related` と合意済みの `--timeout-seconds` を指定する。ゲストの要件を確認したうえでクラスと JAR を Linux ローカルにコピーし、個別試験状態を含む JUnit ログ・実行 ID・終了コード・依存指紋を保存する。前回の300秒タイムアウトは引き続き未完了として扱う。

Windows／WSL2 の性能本測定、WSL2 製品回帰、Windows 全体回帰、実スケジューラの遅延、独立再レビュー、PR／統合後 CI は未確認。準備段階で性能値は採取していない。 [#767](https://github.com/mikoto2000/rei/issues/767)

## Windows の標準 CLI での起動確認

固定 NTFS 上の短いパスに専用 checkout、Maven Wrapper の展開先、依存キャッシュを用意する。`JAVA_HOME` に JDK 25、`MAVEN_USER_HOME` に専用 Wrapper ディレクトリ、`REI760_MAVEN_REPOSITORY` と `REI760_MAVEN_SETTINGS` に専用の依存キャッシュとオフライン設定を指定する。実行前に `.mvn/wrapper/maven-wrapper.properties` の Maven 版と URL に対応する `bin/mvn.cmd` が展開済みであることを確認する。Wrapper のパスは `MAVEN_USER_HOME/wrapper/dists/apache-maven-<version>/<distributionUrl の SHA-256>/bin/mvn.cmd`。展開先と依存キャッシュは、長い JAR ファイル名も含めて Windows のパス長に収まる場所に置く。

```powershell
python -B scripts/perf760/run760.py prepare
```

`prepare` はオフライン Maven で入力を準備し、実測と同じクラスパス順、JVM 引数、Windows Job を使って `Retention760 --self-check` を実行する。通常の checkout では製品のコンパイルが発生する。`target/perf767/<run-id>/` の `maven-exit.json`、`javac-exit.json`、`prepare.json`、`self-check.log` でコンパイルと自検査 JVM の退出、入力とログの指紋を確認できる。この入口で性能反復や WSL2 は実行されない。

性能の原本は実測時の run ID と固定候補にひも付けて保持する。既存 run の集計を確認するときは、固定証跡を保全したコピーで `summary --run-id <run-id>` を実行する。
