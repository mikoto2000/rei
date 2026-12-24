# #704 Dot 性能試験の実行手順

設計は [R92 設計](issue-704-dot-performance-design.md) を参照する。基点は
`d7157ae1be8055db3fa6b36be171927a70c98dfa`。差分は opt-in のテスト、集計器、手順からなる。
Dot、Goal、DAG、Scheduler は試験用の Project、Session、Run と製品の制御経路を使う。
Local は決定的な応答、Plan は 127.0.0.1 の固定テスト HTTP サーバーと試験用承認を使う。

## 小規模確認

JDK 25 と依存を用意した専用 checkout で実行する。Windows は固定 NTFS、WSL2 は Linux
ファイルシステム上に試験専用のディレクトリを用意する。証跡保存先と作業領域は用途に応じて指定する。
既定テスト実行では R92 のハーネスをスキップする。

Windows PowerShell

```powershell
$revision = git rev-parse HEAD
.\mvnw.cmd -o -Pfull "-Dtest=DotPerformanceTest" "-Drei.dot.perf=smoke" "-Drei.dot.sha=$revision" "-Drei.dot.temp=C:/rei-r92/tmp" test
```

WSL2

```bash
./mvnw -o -Pfull -Dtest=DotPerformanceTest -Drei.dot.perf=smoke \
  "-Drei.dot.sha=$(git rev-parse HEAD)" "-Drei.dot.temp=$PWD/target/dot-r92-tmp" test
```

小規模確認の既定は終了履歴 0 / 1,000 件、POLL / HOST / MIXED、各 1 反復、1 poller、
保持期限直前と競合開始の 12 セル。個別実行は `rei.dot.histories`、`rei.dot.phases`、
`rei.dot.modes` で絞る。Local の背景比較は `BACKGROUND,FULL_MIXED`、Plan は
`-Drei.dot.backends=PLAN -Drei.dot.modes=MIXED -Drei.dot.histories=0 -Drei.dot.phases=BEFORE`
を指定する。Plan の遅延は `-Drei.dot.planDelayMs=3` のように与える。

POLL の受領票は各セルの代表試行で停止済み S のコピーから照合する。復元時刻を 91 日後に進め、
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
`BEFORE,DURING,AFTER` を受け付ける。まず `rei.dot.histories` と `rei.dot.phases` で
分割し、対応する対照を同じ run 内に含める。`rei.dot.repeats` と `rei.dot.warmups` で
標本数を指定する。HOST の p99 用には各代表セル 100 反復以上の別枠を見込む。
`rei.dot.calls` で閉ループ poller の反復を増やせる。負荷の頭打ちが観測できた点と
試験上限は結果で区別する。

履歴は世代 43 の writer 経由で作った合成の終了 POLL 依頼・受領票・監査。指定比率のうち偶数行は 90 日の
依頼保持境界、奇数行は 30 日の結果保持境界に配置する。90 日側の結果は既に tombstone。
各試行は同じ seed の新しいコピーを使い、POLL は一致・cursor の続き・空の Project を回す。
固定 member が管理する HOST は通常の起票・公開、claim、提出、検証、通知、再開、入場を通る。
`rei.dot.expiry=0,10,50,100`、`rei.dot.partials=0,1,4,16`、`rei.dot.reject=true`、
`rei.dot.responseChars=256`、`rei.dot.planDelayMs` は追加系列に使う。
Goal・DAG・Scheduler 対照は共有 S・C・ParentBoot 上で Scheduler の 1 tick、Goal 1 件、
4 node・1 worker の DAG 1 件を流す。試験器の初期化と Scheduler の登録は負荷投入前に行う。
各 caller の試験用 Local ポリシー ID を分け、権限は同じ Local 限定・ツールなしとする。
HOST の予約は背景 Scheduler の最初の tick 後に行い、
その待機を独立した stage に記録する。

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

## 実行枠の見積もり

Windows の予備 seed は 0 件 532,480 バイト、1,000 件 1,318,912 バイトだった。直線外挿では
100,000 件の S は約 76 MiB。WAL、索引、追跡、復元コピーを含む実測は 10,000 件から確認する。
最初の代表系列は Windows 固定 NTFS / WSL2 Linux の各ローカル領域に 2 GiB を確保し、
1 / 8 / 32 poller のセルを分けて実行できる枠を設ける。Local の HOST を含む小規模セルは
実行・初期化込みで 20〜30 秒程度、loopback Plan の代表セルは約 34 秒。HOST 100 反復を含む
1 セットはまず約 35〜60 分を見込む。100k、競合時の WAL、WSL2 の時間と容量は前段の実測で再見積もりする。

## 予備試験の判定

Windows の固定 NTFS、JDK 25、SQLite 3.54.1 で、Local の先行 12 セル、loopback Plan の MIXED 1 セル、
および HOST の停止済み媒体確認と submission witness 欠損確認が完走した。
Ubuntu 24.04 の WSL2 x64、ext4、JDK 25.0.5.1 でも 0 件の Local MIXED 1 セルが完走した。
Windows と WSL2 の予備試験は JDK のパッチ版と初期化条件が異なるため、性能差の判断は条件をそろえた本計測に委ねる。
Local の背景単独では 6 回の試験用発行が完了した。背景と Dot の併走では HOST が
`DELIVERY_UNCONFIRMED` で停止し、保存済みの HOST は `UNKNOWN` だった。Scheduler の firing
は `DISPATCHING`、受領票・採用・通知・再開・外部 Operation・debit は各 0。
同一ポリシー対照で発行前の `POLICY_BUSY` を確認した。試験器を調整した対照では共有 C の通常の
checkpoint 保存と依存照会の競合が残った。Windows と WSL2 の最小再現、区別した測定器側の要因、
修正候補を [併走時の保留と共有 C の調査](issue-704-dot-coexistence-investigation.md) に記録した。
試行の初期化後に切り替えた製品設定は合成 installation 内だけに適用した。

100k 件、WSL2 の全系列、飽和点、5 秒定周期、HOST の過去履歴系列、S/C の片側差し替えと保護応答欠損を含む
全復元表は未実測。保全した試行の独立検査と実行枠の確定を経て、残セルと採否を判断する。
