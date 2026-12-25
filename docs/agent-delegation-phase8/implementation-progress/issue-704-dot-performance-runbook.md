# #704 Dot 性能試験の実行手順

差分は opt-in のテスト、集計器、手順からなる。2026-12-25 JST の統合方針では、確認済みの
合成結果と手順を保全し、残計測を見送る。以下は再現用の手順。[R92 設計](issue-704-dot-performance-design.md) ·
[確認済み結果と未測定範囲](issue-704-dot-performance-results.md)
Dot、Goal、DAG、Scheduler は試験用の Project、Session、Run と製品の制御経路を使う。
Local は決定的な応答、Plan は 127.0.0.1 の固定テスト HTTP サーバーと試験用承認を使う。

## 採用する版と再校正

同じ専用 checkout の内容を両 OS で使い、各 OS でその版からビルドする。進行役の枠が空いた後、レビューで採用した製品 commit SHA と
ハーネス commit SHA を 40 桁で固定する。`pin-dot-r92.py` が checkout HEAD、作業ツリー、
製品ソース・Maven ビルド入力の一致、ハーネス tree、集計器の SHA-256 を確認する。
生成した `pins.json` は run と独立証跡に保存する。実行の前後で pin を照合し、同じ製品 SHA と
ハーネス SHA を使った Windows / WSL2 の run を採用候補とする。下のコマンド例は #764 統合後の製品基点を指定する。
`rei.dot.resourceGuard` は外部の負荷監視と連動させる場合に指定する。既存の専用ディレクトリに
seed と試行ごとの要求ファイルを作り、外部の許可を計時区間外で待つ。

計測入口の `DotPerformanceMeasurement` は明示選択用。Surefire の
`-Dtest=DotPerformanceMeasurement` と `rei.dot.perf=smoke` または `full` を指定する。

Windows PowerShell

```powershell
$product = '5c3e53ab718a327451534e75e0f02c06c8c8945c'
$harness = '<採用した40桁のハーネスcommit SHA>'
New-Item -ItemType Directory -Force C:/rei-r92 | Out-Null
python scripts/pin-dot-r92.py --product-sha $product --harness-sha $harness --output C:/rei-r92/pins.json
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
.\mvnw.cmd -o -Pfull "-Dtest=DotPerformanceMeasurement" "-Drei.dot.perf=smoke" "-Drei.dot.histories=0,1000" "-Drei.dot.phases=BEFORE,DURING" "-Drei.dot.modes=POLL,HOST,MIXED" "-Drei.dot.pins=C:/rei-r92/pins.json" "-Drei.dot.temp=C:/rei-r92/tmp" test
```

WSL2

```bash
product=5c3e53ab718a327451534e75e0f02c06c8c8945c
harness='<採用した40桁のハーネスcommit SHA>'
mkdir -p "$PWD/target/dot-r92-calibration"
pins="$PWD/target/dot-r92-calibration/pins.json"
python3 scripts/pin-dot-r92.py --product-sha "$product" --harness-sha "$harness" --output "$pins" &&
  ./mvnw -o -Pfull -Dtest=DotPerformanceMeasurement -Drei.dot.perf=smoke \
    -Drei.dot.histories=0,1000 -Drei.dot.phases=BEFORE,DURING -Drei.dot.modes=POLL,HOST,MIXED \
    "-Drei.dot.pins=$pins" "-Drei.dot.temp=$PWD/target/dot-r92-tmp" test
```

両 OS の再校正は終了履歴 0 / 1,000 件、POLL / HOST / MIXED、1 poller、各 1 反復、
保持期限直前と barrier 開始後の 12 セルずつを起点とする。JDK の更新版、JDBC、Maven profile、
媒体、seed 行数、S の製品 reader・writer と HOST が開く C の SQLite 実設定を対応させる。
S/C の `sqlite_version`、`journal_mode`、`user_version`、`schema_version`、
`busy_timeout`、`synchronous`、`wal_autocheckpoint` などを実接続から記録する。
POLL 単独での C は適用外。p99 はこの再校正の判定材料から外し、一致・空・cursor の結果、
HOST の非公開・再提示、保持後の件数、区間の記録、復元行の整合を確認する。

個別実行は `rei.dot.histories`、`rei.dot.phases`、`rei.dot.modes` で絞る。
背景二系列は明示指定のセルである。Local の背景単独は `BACKGROUND`。
`FULL_MIXED` は #764 後に限定セルを確認した。共有 C の旧診断と採用範囲は結果文書を参照する。
loopback Plan の小規模対照は同じ pins で `-Drei.dot.backends=PLAN -Drei.dot.modes=POLL,HOST,MIXED`
を指定する。Plan の背景併走 `FULL_MIXED` と `BACKGROUND` は試行前に拒否される。
Plan の遅延は `-Drei.dot.planDelayMs=3` のように与える。製品の別調査と再校正は合意した枠で実施する。

POLL の受領票は 1 poller セルの最初の計測試行で停止済み S のコピーから照合する。復元時刻を 91 日後に進め、
本文の削除、同一 receipt の返却、異なる内容の拒否、失効 claim の `UNKNOWN` 維持を確認する。
`-Drei.dot.hostRestore=true -Drei.dot.modes=HOST` は代表試行で S の正式バックアップと C、
独立 witness、Dot マーカーの停止済みコピー、同じ場所での再起動、submission witness 欠損時の
照会と拒否を追加する。正式 S バックアップには、checkpoint 後の照合済み一時コピーを使う。
その一時コピーだけを rollback journal に切り替え、オンラインバックアップの検査中に
空の WAL の有無が変わらないようにする。復元先の DB は整合性と会計行を照合する。
実行可否の確認は製品の場所の検証を維持した同一試験 installation の再起動で行う。

既存の `DotPersistenceConcurrencyTest`、`DotSnapshotRetentionTest`、`DotResumeIntegrationTest`、
`DotCapacityTest` と `PlanShellExecutionTest#goalAndDotShareTheLastSlot` は並行 claim、
保持、欠損・停止・旧 checkpoint、最終枠の正しさを独立して校正する。#699 の形状・worker 比較、
#701 の反復系列、#703 の CI 時間と診断は各担当の証跡を参照する。

## 本計測の入力と実行枠

進行役と実行枠を確定し、重いビルドや他 Issue の本計測と時分割する。同じ物理ホストの Windows と WSL2
も順次実行する。`rei.dot.perf=full` は履歴 0 / 1k / 10k / 100k、poller 1 / 8 / 32、
`BEFORE,DURING,AFTER` を受け付ける。既定の履歴は 0 / 1,000 件で、10,000 件と 100,000 件は
別 run で `rei.dot.histories` に明示する。まず履歴と `rei.dot.phases` で
分割し、対応する対照を同じ run 内に含める。`rei.dot.repeats` と `rei.dot.warmups` で
標本数を指定する。HOST の p99 を参考値として得るには、各代表セル 100 反復以上の別枠を見込む。
`rei.dot.calls` で閉ループ poller の反復を増やせる。負荷の頭打ちが観測できた点と
試験上限は結果で区別する。

履歴は世代 43 の writer 経由で作った合成の終了 POLL 依頼・受領票・監査。指定比率のうち偶数行は 90 日の
依頼保持境界、奇数行は 30 日の結果保持境界に配置する。90 日側の結果は既に tombstone。
各試行は同じ seed の新しいコピーを使い、POLL は一致・cursor の続き・空の Project を回す。
固定 member が管理する HOST は通常の起票・公開、claim、提出、検証、通知、再開、入場を通る。
`rei.dot.expiry=0,10,50,100`、`rei.dot.partials=0,1,4,16`、`rei.dot.reject=true`、
`rei.dot.responseChars=256`、`rei.dot.planDelayMs` は追加系列に使う。

## 到着時刻と重複区間

POLL/HOST/retention の独立系列は再校正後に採取する。10,000 件と 100,000 件は別の実行枠に分ける。

| 区間 | 計測する入口と対照 |
|---|---|
| 解放前 | HOST の member 選択、起票・公開、POLL の固定在庫と背景 fixture の準備。`host.select` と `host.requestAndPublish` に時間を記録し、併走差の対応から外す。 |
| `workload.release` から `workload.wall` の終了まで | 一度だけ barrier を開く。POLL には一致・cursor・空一覧の閉ループが到着し、HOST は配送・検証・親再開の入口を流す。POLL `claim/submit/replay` や復元はこの後に分ける。HOST の各再開 stage は Scheduler の tick 後に始まり、POLL / Goal / DAG との重複は記録された区間で確認する。`DURING` は独立の保持 transaction を同じ barrier から開始する。 |
| 背景 | 共有 S・C・ParentBoot 上で Scheduler の tick → Goal 1 件 → DAG 1 件（4 node、1 worker）を一つの背景タスクが順に実行する。背景同士は直列。`BACKGROUND` が背景の対照で、Dot 側の対照は同じ poller 数の `MIXED`。 |
| workload 終了後 | POLL の lifecycle sentinel の claim・提出・再提示、保持後の照合と復元。背景の終了待ち後に開始する。同期区間は `host.background.schedulerGate`、保持区間は `retention.*` に残す。 |

集計器は `trialTiming` に入口の `arrivalOffsetNs` と `endOffsetNs`、重複区間の両端と
該当する stage の index を出す。いずれも試行内の解放時刻からの相対 ns。負値は解放前を示す。
POLL の次の到着は直前の返却に続くため、外部からの固定到着時刻を共有する系列とは区別する。
未到達 stage は区間がない。失敗した試行の実際の区間は診断用に残す。

`MIXED` の各 stage の対照は HOST 単独または同じ poller 数の POLL 単独。
`FULL_MIXED` の Dot 側は `MIXED`、背景側は `BACKGROUND` を対照にする。
対応差は対象の相手と実際に時間が重なった呼び出しを、同じ反復番号・stage・担当・呼び出し順の
対照に対応づける。集計には利用可能数、重複を観測した数、両側の採用標本数を出す。親再開の同期待ち、
HOST の milestone、POLL 内部の検索区間など、外側と重複して数える部分は対応差の母集団から外す。
過去の証跡に解放時刻がない場合、stage の区間重複に基づく対応差は欠測とする。
`manifest.json` に SHA、環境、規模、暖機・反復、`facts.ndjson` に SQLite 実版、PRAGMA、
SQL 計画、前後件数、DB/WAL/SHM・witness 容量と診断を保存する。`DURING` では barrier 後に
最初に保持 transaction の処理部へ入った観測元を記録する。`poll.list.search` は一覧の
リポジトリ時間から先行 `maintain` の区間を除いた値で、Java の検証・読み取り・行の組み立てを含む。
`poll.list.match` などは監査も含む MCP 入口全体の値。

```text
python scripts/summarize-dot-r92.py <run-directory> > summary.json
jfr print --json --stack-depth 32 --events rei.DotTrial,jdk.MethodTrace,jdk.JavaMonitorEnter,jdk.GarbageCollection <run-directory>/trace.jfr > trace.json
python scripts/summarize-dot-r92.py <run-directory> --jfr-json trace.json > diagnostic-summary.json
```

`-Drei.dot.trace=true` は計測器の負荷を伴うため、原因調査の代表セルだけで使う。
JDK 25 の MethodTrace から照合メソッドと JDBC 呼び出しを集計し、JavaMonitorEnter は
記録された競合待ちを示す。native SQLite writer の正確な取得・解放時刻、ParentBoot の全占有時間、
保持中の最大 WAL と OS の確保領域はこのプローブでは欠測。比較には同じ OS、同じ計測設定、
同じ反復番号を使い、失敗セルと暖機を分布から除く。`UNKNOWN`/保留や異常確定を観測した時点で、
保持した試行を調べるまで同じ条件の反復を止める。

通常分布、対応差、JFR 分布の p99 は最近順位法を用いる。
n < 100 は欠測（`null` / `missing`）、100–999 は参考（`reference`）、
1,000 以上は報告値（`reported`）。対応差と比率の p99 の区分は双方の採用標本数の小さい方で決める。
JFR の n は計測されたイベント数で、独立した試行数とは区別する。
集計結果の集計器 SHA-256 は pins と照合する。版を固定する前の証跡は `legacy_unpinned` と識別する。
合成ログの回帰は `python scripts/test_summarize_dot_r92.py -v` で実行する。

## 実行枠の見積もり

Windows の予備 seed は 0 件 532,480 バイト、1,000 件 1,318,912 バイトだった。直線外挿では
100,000 件の S は約 76 MiB。WAL、索引、追跡、復元コピーを含む実測は 10,000 件から確認する。
最初の代表系列は Windows 固定 NTFS / WSL2 Linux の各ローカル領域に 2 GiB を確保し、
1 / 8 / 32 poller のセルを分けて実行できる枠を設ける。Local の HOST を含む小規模セルは
実行・初期化込みで 20〜30 秒程度、loopback Plan の代表セルは約 34 秒。HOST 100 反復を含む
1 セットはまず約 35〜60 分を見込む。100k、競合時の WAL、WSL2 の時間と容量は前段の実測で再見積もりする。

## #764 前の予備試験

版固定・重複区間を追加する前の予備試験では、Windows の固定 NTFS、JDK 25、SQLite 3.54.1 で Local の先行 12 セル、loopback Plan の MIXED 1 セル、
および HOST の停止済み媒体確認と submission witness 欠損確認が完走した。
Ubuntu 24.04 の WSL2 x64、ext4、JDK 25.0.5.1 でも 0 件の Local MIXED 1 セルが完走した。
Windows と WSL2 の予備試験は JDK のパッチ版と初期化条件が異なるため、性能差の判断は条件をそろえた本計測に委ねる。
Local の背景単独では 6 回の試験用発行が完了した。背景と Dot の併走では HOST が
`DELIVERY_UNCONFIRMED` で停止し、保存済みの HOST は `UNKNOWN` だった。Scheduler の firing
は `DISPATCHING`、受領票・採用・通知・再開・外部 Operation・debit は各 0。
同一ポリシー対照で発行前の `POLICY_BUSY` を確認した。試験器を調整した対照では共有 C の通常の
checkpoint 保存と依存照会の競合が残った。Windows と WSL2 の最小再現、区別した測定器側の要因、
修正候補を [併走時の保留と共有 C の調査](issue-704-dot-coexistence-investigation.md) に記録した。製品側の非機密報告は [別 Issue の下書き](issue-704-shared-c-follow-up-draft.md) を参照する。
試行の初期化後に切り替えた製品設定は合成 installation 内だけに適用した。

#764 後の限定校正と 10,000 / 100,000 件を含む確認結果、未測定の残条件、原本ハッシュは
[結果と統合範囲](issue-704-dot-performance-results.md) に記録した。
