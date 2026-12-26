# Issue #701 管理対象 Scheduler の合成性能試験

対象は [Issue #701](https://github.com/mikoto2000/rei/issues/701)。製品基点は `d7157ae1be8055db3fa6b36be171927a70c98dfa`。引き継ぎ設計は `592a56f5b8e303557a21f0c8c7c8733faad9a798` の `docs/agent-delegation-phase8/implementation-progress/issue-701-scheduler-performance-design.md`。内部計時は [#735 の測定境界](../perf735/README.md)と同様に writer 取得待ちと保持区間を分ける。#699、#704、#709 と比較できるよう、単調 ns、SQLite 接続別 PRAGMA、環境、独立系列数と切上げ順位を記録する。

## 実行範囲

専用の Project、Session、C/S、独立証跡を試行ごとに作成する。Local は既存の Fake モデル、Plan は既存の合成承認と `127.0.0.1` の HTTP Fake を用いる。通常 timer は Dispatcher の試験用 gateway を利用し、HTTP 対照は同じ loopback の応答本文を別の固定 endpoint から取得する。Local の通常 timer 対照は固定応答と同じ人工待ちを使用する。製品側の検査、永続化、現在性判断は各経路でそのまま通す。詳細計装は opt-in 試験 JVM のみに適用される。

| 系列 | 記録する条件 |
| --- | --- |
| 反復 | 1/10/50/100。1 は2回設定の初回。各世代を保存し、初回・最終回の集計を個別に出す。100回設定の第1/10/50/100回は `checkpoints` 系列で比較できる。 |
| 予定総数と空 tick | 1/10/50/100件の登録に対し到来1件。到来0件は別系列。 |
| Grant と Operation の履歴 | 既存の承認済み Plan HTTP fixture 上で Grant 履歴、同一原資の Operation、別原資の Operation を追加。準備中の追加件数と計測前後の在庫を保存する。 |
| 同時到来 | 同一 Dispatcher で予定総数100、同時 due 1/10/50/100。同一/別 Session と、1 ms 後に到来する別 Session の通常 timer sentinel を比較する。波の最終行は sentinel。専用の busy 対照は worker を待機させた間の追加 tick が claim を起こさないことを確認する。 |
| C 競合 | C を共有する独立 Scheduler と接続を barrier で起動。1/2/8 呼出し。同一 Session の排他と別 Session の異なる claim を照合する。 |
| 時刻 | cron 2回、5秒の固定遅延による第2 tick、明示 tick による仮想 due。固定遅延系列は Java の試験用 Scheduler から製品 `tick()` を呼び、余分な Spring アプリを起動しない。 |
| 契約 | 既存の Local/Plan 回帰と最終枠を独立した `regression` profile から選択する。通常系列は C の完了、S の採用・Operation・debit と独立 `.schedule` の件数を検査する。短い `contract` は停止・失効・期限切れ・C/S 片側復元・証跡欠損・通信断・再配送・遅延会計を個別に選択する。 |

DB は JDBC 実行時間、SQL 本文を含まない比較用指紋、SQLite エラー、JDBC commit/rollback を記録する。root guard と S writer は monitor 命令の直前・直後の時刻から待ちと保持を記録する。重複を含む合計と区間の和集合を別々に集計する。管理の `finish` とその内部の timer 更新、個別の採用、Shell `history`/`show`/`reconcile` を区別する。Plan の人工待機、loopback 受信、本文書込みは別の区間として記録する。worker の人工待機外の経過時間には未分類の待機を含む。

`inventory.csv` は DB と付随ファイル、証跡、保護済み BLOB の論理バイトと行数を記録する。保護 BLOB は S に含まれる内数。ファイルキーで判別できる場合のみハードリンクを数え直したバイト数を出す。DB サイズの最大値は採取した時点の観測値。物理割当バイトと累積 I/O は対象外。内部計装のフック、JDBC ドライバーの型、集計列を変更した場合は、1発火で計装有り/無しを比較してから本計測に進む。

## 起動手順

JDK 25、Python 3.12、Maven とオフラインの依存一式を用意する。Windows x64 は固定 NTFS、WSL2 Linux x64 は native ext4 に DB と witness 用の出力先を置く。Windows と WSL2 が同じホストの場合は同じ物理ホストの計測枠として扱う。計測前に各 OS と VHDX の格納先の空き、CPU/I/O の並行作業を確認する。

まず dry run でケース一覧を出せる。

```text
python -B scripts/perf701/run.py
python -B scripts/perf701/run.py --profile matrix --cell 1 --warmups 0 --trials 1
```

本ビルドは進行役との調整後に、対象 SHA のクリーンな専用 checkout で行う。既定 Maven リポジトリのオフラインキャッシュを用いる。JUnit Launcher jar が Maven の test クラスパスに含まれないときは、同版をキャッシュから探す。

```text
mvn -o -ntp -DskipTests clean test-compile dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/perf701-classpath.txt
python -B scripts/perf701/run.py --stamp-build
```

進行役が選んだ共通 lock と、隔離用ディレクトリ配下の未使用の出力名を指定する。Windows と WSL 間では同じファイルに解決される lock を使用する。JVM の home と temp も各試行の出力先に作る。

実行時は `run.py` が `SchedulerMeasurement` の `localScheduler`、`planScheduler`、`schedulerSnapshot` をセルごとに明示選択する。このクラスは通常の Surefire のクラス名パターンの対象外で、計測器が渡す試験用プロパティで入口を有効にする。

```text
python -B scripts/perf701/run.py --profile probe --cell 1 --execute --out <isolated-dir>/perf701-local-01 --host-lock <shared-dir>/perf-host.lock --classpath target/perf701-classpath.txt
python -B scripts/perf701/summarize.py <isolated-dir>/perf701-local-01
```

本計測はセル単位で実施する。標準はウォームアップ3系列、計測20独立系列。波内の位置は独立した波の同じ位置同士を集計する。初回と最終回の各分位は独立系列から算出する。順序は各 OS の進行役が割当に反映し、組合せ・試行は manifest に保存する。

予備と短い契約回帰の上限は1 JVM、ヒープ768 MiB、1試行60秒、保存96 MiB と空き20 GiB。計測枠に合わせて、例として1試行30分・512 MiB の上限を `--timeout 1800 --max-mib 512 --warmups 0 --trials 1` で設定できる。23試行を保持する場合、この容量上限と20 GiBの空き保全には約31.5 GiBが必要。監視時点の容量と空きを1秒間隔で記録し、打切り時も原本を残す。

`manifest.json`、各試行の `result.json`、`fixture.properties`、`events.csv`、`samples.csv`、`inventory.csv`、標準出力と標準エラーを保管する。集計器は失敗、欠落、識別子の重複と逆順を拒否し、撤去せずに失敗原本を調査できる。

記録済みの Local 10発火と同じセルを再現する場合のコマンド。

```text
python -B scripts/perf701/run.py --profile matrix --cell 2 --warmups 0 --trials 1 --timeout 600 --max-mib 128 --execute --out <isolated-dir>/perf701-local-10 --host-lock <shared-dir>/perf-host.lock --classpath target/perf701-classpath.txt
```

## 履歴 seed と短い契約回帰

Grant 対照では既存の合成管理者が Shell の `grant limit` を実行し、現在の上限を変えずに Grant 履歴と独立証跡を追加する。Operation seed は同じ製品台帳で保護済みの手動承認、予約、claim、終端、採用を確定する。固定の合成資料と既知ゼロの観測量を使用し、計測対象の Grant debit を追加しない。別原資は独自の試験用 route と容量だけを取得する。対象原資の Operation 1件には製品契約上 Grant 履歴5件が伴うため、Grant 履歴5N件の対照も設ける。件数を揃えた対照でも履歴のイベント構成には差がある。通常の0追加ケースと 1,000/10,000 件の行を比較する。予備は各1件。

契約回帰は JUnit の選択ケース名を照合する。停止は送信前と loopback 受信後、失効は承認済み Grant の revoke を使う。片側復元では Local 初回完了後に試験用 Boot を閉じ、C または S だけを発火前のコピーへ戻す。Boot の復旧拒否を確認し、元 run の再配送と次の tick でも発行・採用が増えないことを確かめる。遅延会計は既存の scheduler 停止フェンス下で後着の同一終端を2回適用するケースを再利用する。

```text
python -B scripts/perf701/run.py --profile contract
python -B scripts/perf701/run.py --profile contract --cell 10 --execute --out <isolated-dir>/perf701-late --host-lock <shared-dir>/perf-host.lock --classpath target/perf701-classpath.txt
```

反復と同時 due は各発火の検査後に出力を追記する。監視が60秒で打ち切った場合は `result.json` に打切り理由と `checkpointed_completed_rows`、保存済み CSV と部分 DB を残す。完走集計は打切り原本を拒否する。波の全体時間には追記を含み、その区間の和集合を差し引いた経過時間も算出する。

## 検証結果

完走した試行の環境、合成集計、原本の照合情報、未測定条件は [結果と保全記録](results.md) を参照する。
詳細計装は JDBC の実行呼出しを数える。行取得の `ResultSet.next` は計測対象外。
