# #767 Copilot Session 継続情報の検証記録

2026-12-27 JST。GitHub の main とローカルの基点を `8c0a6289200d208aebe5f53ed7c3e0e0b9dbd71f` で照合した。専用ブランチは `codex/issue-767-copilot-retention-evidence`。実行枠を調整し、Windows の Java correctness を再開した。Windows／WSL2 の性能本測定は別の時間枠で実施する。 [#767](https://github.com/mikoto2000/rei/issues/767) · [#760 の性能値訂正](issue-760-performance-results.md)

## 指摘ごとの状況

| 指摘 | 修正前の確認 | 追加した証拠 | 実行状況 |
|---|---|---|---|
| 1. ヒープ測定 | 2回目の `fill` が `v0` で重複し、8件のまま採取。旧 5,992 B のラベルを訂正 | 各反復の `memory`。製品と旧二辞書で同じ合成 ID・候補状態を使い、GC を要求する前後の件数、使用バイト、空からの差分を記録。製品回収後0件、対照1,000件も記録 | 旧コードを静的確認。Windows／WSL2 の実保持64件の測定値は未取得 |
| 2. 並行処理 | 可視性の保証がない時計、回収担当の終了証拠の欠落を確認 | `concurrency`。一つの原子的な時刻状態、参加者共通の進行点と実時間の期限、スレッド別の完了操作数、例外・生存・デッドロック、同期区間内の最大件数。満杯拒否と解放後の再受付を各ラウンドで確認 | Windows の小規模確認は成功。両 OS の本実測は未実施 |
| 3. 判定と証拠 | 旧 JSON に各不備を一つずつ与えても旧判定が成功 | `checks.json` の行ごとの期待値・観測値・状態・証拠。ディスク件数・容量・パス・内容、同一 JVM、別 JVM の正常終了・強制終了、回収時間、時計／予約故障を個別に評価 | Python 合成 RED／GREEN と Windows の Java 計測器の correctness は確認。本測定は未実施 |
| 4. 任意保存の故障 | 時刻例外が手動結果の返却を中断し、同期的な予約拒否後に登録が残ることを RED で確認 | `CopilotRetentionTest` と `PlanShellExecutionTest#copilotContinueRetentionFailure`。合成 peer を使い、CLI 結果、正規成果・台帳・会計、独立発行記録、送信数を照合 | Windows で RED／GREEN を確認。内訳は下記 |

## 判定条件と証拠

| 判定 | 判定器の項目と測定範囲 |
|---|---|
| 容量、状態混在、過負荷 | `capacity.*`。0・8・63・64件、未使用／計画作成中／承認待ち、65件目の拒否、解放後の受理、期限後0件、借用した値の保全、一回性。管理器を再利用する100サイクル以上と連続6,400回以上の過負荷で、受理・拒否・残留・旧対照を照合 |
| ヒープ | `memory.product` と `memory.control`。0・8・64件の前後と登録数を照合。合成候補の履歴は空で、Attempt と4項目の Session 情報を持つ。GC 後のバイト値は JVM 全体の参考値で、閾値を置かない |
| 受付、状態、継続 | `timing.admit*`、`timing.state*`、`timing.continue*`。500回のウォームアップと入力生成を計時から外す。通常8件、上限付近は受付前63件、照会と継続前64件。各組1,000標本以上、製品 p95 ≤ 対照 p95 + 1 ms |
| 解放、並行 | `timing.release` と `concurrency.*`。並行4×1,000回以上で各処理の p95 ≤ 10 ms、最大64件、残予約0件、例外・デッドロック・残存スレッド0。旧二辞書でも単独解放を採取 |
| 回収処理と期限 | `timing.reap8`、`timing.reap64` は各1,000標本以上、予約処理だけで8・64件から0件、p95 ≤ 1 ms。1 ms は元設計の追加管理時間枠から実測前に設定。旧対照の回収処理は `NOT_APPLICABLE`。`expiry.logical` は予約が10秒間隔で予定どおり実行される合成時間で確認。実スケジューラの遅延は未測定 |
| ファイルと復旧 | `disk.*` は空の専用領域の件数、容量、パス、種別、内容を照合。`restart.*` は同一 JVM 内の管理器再生成、正常終了・強制終了した別 JVM からの復旧を個別に検査。強制終了時は合成残留領域の内容を後続 JVM が変更していないことを確認 |
| 障害 | `failure.clock`、`failure.ticker`、`failure.reservation`。既存値を保全し、時刻が読めない間は認可を閉じる。予約拒否時は今回の登録を取り消し、再予約拒否では既存候補を保全。予約サービスが受理できない間はアイドル時の回収が遅れ、復旧後に前景操作が再予約できる |
| 製品回帰 | Surefire XML と WSL2 の製品試験ログで個別に判定。実行結果の成功・保護された summary、終端 operation、正規 Session 行、独立証跡、消費済み承認・予約を照合。時刻／初回予約故障で `NOT_RETAINED`、欠損や失効・停止・操作の `UNKNOWN` では保護診断と再送禁止を維持することを検査 |

## 再現手順と未確認事項

1. 軽量の判定器試験は `python -B -m unittest discover -s scripts/perf760 -p test_run760.py`。旧判定では8件止まり、回収担当未終了、並行最大65件、同長の内容変更、別 JVM の証拠欠損、回収 p95 10 ms を Windows・WSL2 それぞれで受理した。新判定器は合成試験5件に成功し、各合成負例を `FAIL` または `NOT_RUN` にした。新しい会計の SQL は SQLite の合成正例と5種類の不整合で照合した。今回の合成結果は製品・性能の合格を表さない。
2. RED は基点に新試験と試験用コンストラクタの注入経路を適用して実施した。Windows の対象試験は `mvnw.cmd -B -Pfull,quality "-Dtest=CopilotRetentionTest,PlanShellExecutionTest#copilotContinue+copilotContinueRetentionFailure+copilotUsesApprovedSnapshotAndRetainsUncertainCharges+copilotParent+copilotDisclosure+copilotImplementation+copilotDisconnectAfterIdleKeepsEvidenceAndExposure,DelegationShellIntegrationTest" verify` で再現できる。WSL2 の #767 製品回帰は、実 Runtime を必要とする既存枠と実行条件を照合し、合成試験専用の選択を使う。 [独立レビューと事前準備](issue-767/review-and-readiness.md)
3. 対象ソースを記録できるコミット済み作業ツリーで `python scripts/perf760/run760.py windows wsl2 summary` を実行する。JDK 25、G1、512 MiB 固定で両 OS 各3 JVM、各組2,000標本。対照と製品の実行順を反復ごとに交互にする。実行ごとの JSON、`summary.csv`、`checks.json` は `issue-767/<run-id>/`、ローカルのログは `target/perf767/<run-id>/`。別途集計するときは `python scripts/perf760/run760.py summary --run-id <run-id>`。片方の環境だけの実行や一部の反復は合格にならない。
4. Windows の全体回帰 `mvnw.cmd -B -Pfull,quality verify` と WSL2 の製品回帰は未実施。軽量 CLI `mvnw.cmd -B -f terminal/pom.xml test`、関連回帰、静的解析と品質ゲートの今回の記録は下記。前回の Windows 11,308件（失敗2、エラー2、スキップ13）と WSL2 追加製品試験の300秒タイムアウトはいずれも #760 の記録。 [旧検証](issue-760-verification.md)
5. 4指摘の独立再レビュー、承認済み SHA とツリーの照合、PR CI・統合後 main CI は未実施。実資格情報、課金、本番データ、実 Runtime 有効化を伴う評価はこの合成手順の対象外。 [#759](https://github.com/mikoto2000/rei/issues/759)

[計測器](../../../scripts/perf760/Retention760.java) · [判定器](../../../scripts/perf760/run760.py) · [判定器の合成試験](../../../scripts/perf760/test_run760.py)
## Windows の correctness 実行

2026-12-27 JST。OpenJDK 25+36-3489、固定 NTFS の C:、試験開始時の空き187.4 GB。作業ツリー内の `target/correctness767/` に基点ソース、Maven キャッシュのコピー、各試行の home・一時領域・合成 DB を置いた。依存解決はオフライン、外部呼出しはテスト内で起動したループバック peer のみ。既存の #760 計測 JVM と Rei JVM をプロセス一覧で識別し、競合するビルドがないことを確認した。いずれの既存プロセスも停止していない。

共有 Maven キャッシュのファイルロックとサンドボックス内のループバック制限で止まった試行は以下に含めない。キャッシュを専用領域へコピーし、ループバックを使う試験をホスト側の隔離設定で再実行した。基点の RED は本番経路を修正前に保ち、テストから保持管理器を渡すコンストラクタと、同じ値の回収間隔定数だけを移植した。

| 対象 | 実行 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| 基点 RED の追加試験と対照 | 15 | 7 | 6 | 2 | 0 |
| 修正版 GREEN の保持単体・CLI 故障注入 | 21 | 21 | 0 | 0 | 0 |
| 静的解析指摘への対応前の既存関連回帰 | 406 | 406 | 0 | 0 | 0 |
| 軽量 CLI の独立 reactor | 240 | 240 | 0 | 0 | 0 |
| 例外分類を明示した最終差分の保持単体・Copilot CLI 回帰 | 109 | 109 | 0 | 0 | 0 |

RED の単体エラーは時刻読み取りと初回予約拒否。CLI の失敗は時刻・予約故障時の確定済み成果の返却、および検証済み参照・Session 行・独立証跡・会計を欠く場合の成功拒否。正常対照、Attempt 欠損の拒否、停止、認可失効、承認取消、切断での `UNKNOWN` は基点でも通過した。GREEN は同じ CLI 12ケースと、追加分を含む保持管理器の単体9件が通過した。

予約拒否直後を直接照会した。基点は `RejectedExecutionException` が伝播し、保持は1件だった。修正版は `keep=false` を返し、保持は0件だった。既存の関連回帰は Copilot CLI 88件、委譲シェル統合242件、Copilot 管理4件、合成 Runtime 6件、親 activation 52件、SQLite 台帳14件。実 Runtime を起動する provisioning の試験は対象選定に含めていない。

静的解析の初回は Checkstyle 0件、SpotBugs 1件だった。時刻取得で一般の `RuntimeException` を再送出する箇所を見直し、任意保存が扱う時刻障害を `DateTimeException` と `IllegalStateException` に明示した。取消しや保護診断を原因に持つ例外、および未対応の実行時例外は伝播する。再コンパイル後、保持単体9件、CLI 故障注入12件、Copilot CLI の既存88件を再実行した。軽量 CLI の初回は隔離コピーに共通の `src/main/java` が不足していた。基点の共有ソースを展開した再試行で全240件が通過した。

計測器を JDK 25 でコンパイルし、自己試験5項目と小規模な正しさ確認を実行した。上限64、4×8回の並行処理、論理時刻の回収、同一 JVM・別 JVM の正常／強制終了、合成残留領域、時計と再予約の故障復旧が通過。GC 後のヒープ値と性能分位点の本測定は未実施。

最終版は Checkstyle・SpotBugs がともに0件、変更範囲の Spotless と静的解析ゲートが成功した。コンパイル済み主要クラスの指紋を照合すると、406件の回帰後に変わったのは時刻例外の分類を修正した `CopilotRetention` だけだった。最終版の109件はこの変更後のクラスで実行した。既存の #760 計測 JVM は今回の競合確認時に稼働していたため、性能実行枠とは区別して記録する。

[Windows correctness の集計と指紋](issue-767/correctness-windows.json) · [ローカル RED ログ](../../../target/correctness767/red-native-maven.log) · [ローカル GREEN ログ](../../../target/correctness767/green-final-maven.log) · [ローカル既存回帰ログ](../../../target/correctness767/related-regression-maven.log) · [計測器の自己試験](../../../target/correctness767/harness-correctness-final/self-check.json) · [計測器の正しさ確認](../../../target/correctness767/harness-correctness-final/fixtures.json)
