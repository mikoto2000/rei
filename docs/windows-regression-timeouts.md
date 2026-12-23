# Windows 回帰の期限超過と診断（#703）

基点は `638a542d0d5c1754071398ac3d85adc7be250ef7`。#726 のマージ時点の Windows 回帰は A / B / C がそれぞれ 4,156 / 6,556 / 411 件で、予定 Skip は全体で 13 件。通常時の短縮は別途 [テスト性能計測](test-performance.md) に記録している。ここでは同じ内容を実行した場合の時間変動と、期限超過時の証跡を扱う。 [基点コミット](https://github.com/mikoto2000/rei/commit/638a542d0d5c1754071398ac3d85adc7be250ef7)・[#726 集約](https://github.com/mikoto2000/rei/actions/runs/50570640309/job/156057060407)

## 既存 CI の観測

| 比較 | 観測 |
| --- | --- |
| #726 main、同一 SHA の B 3 試行 | 初回はスクリプトの 1,200 秒に到達。完了行は 945 クラス・6,520 件分あり、最後の開始行は `WorkContextServiceTest` だった。2 回目は Maven 17 分 47 秒で 6,556 件、DAG テスト 1 件が `COMPLETED` を期待して `UNKNOWN`。3 回目は 12 分 53 秒で 6,556 件、失敗 0、予定 Skip 11。 [初回](https://github.com/mikoto2000/rei/actions/runs/50570640309/job/156041569376)・[2 回目](https://github.com/mikoto2000/rei/actions/runs/50570640309/job/156047631389)・[3 回目](https://github.com/mikoto2000/rei/actions/runs/50570640309/job/156053261425) |
| #726 PR と main、他シャード | PR とマージのツリーは同一。PR の Maven は A 13 分 11 秒、B 15 分 28 秒、C 12 分 51 秒。main 初回の A は 18 分 26 秒、C は 12 分 39 秒で成功。main の B 3 試行は runner とイメージの版が同じで、Maven と Wrapper のキャッシュは全回ヒット。ホストとリージョンには違いがあり、準備は約 20〜23 秒、終了処理は約 3〜7 秒。時間差の大半は回帰ステップ内にあった。 [PR](https://github.com/mikoto2000/rei/actions/runs/50569068135)・[main](https://github.com/mikoto2000/rei/actions/runs/50570640309) |
| #724 | C の評価テスト整理と A のアーキテクチャ検査統合後の同一ツリーで、B の Maven は PR 19 分 19 秒、main 12 分 10 秒。どちらも 6,397 件でキャッシュはヒット。A も 18 分 22 秒から 15 分 20 秒へ変動した。この比較では短縮量を確定できない。 [PR](https://github.com/mikoto2000/rei/actions/runs/50542870938)・[main](https://github.com/mikoto2000/rei/actions/runs/50546057430) |
| #702 | Shell 2 クラスを B から A へ移動。初回の B は Issue 記録上ジョブ開始から 35 分でキャンセルされ、注釈上の上限は 30 分。ログ API は `404 BlobNotFound` で、スクリプト期限到達と回収の有無は不明。同一 SHA の再実行は 18 分 23 秒・6,349 件で成功。main は 17 分 07 秒で成功。 [初回](https://github.com/mikoto2000/rei/actions/runs/49966768706/job/154014989830)・[再実行](https://github.com/mikoto2000/rei/actions/runs/49966768706/job/154031142721)・[main](https://github.com/mikoto2000/rei/actions/runs/49974509271) |
| #700 | main 初回は時間超過が記録されている。初回の詳細ログは未取得。再実行は 16 分 39 秒・6,531 件で成功。 [再実行](https://github.com/mikoto2000/rei/actions/runs/49784511887/job/153389574197) |

#726 の初回と 3 回目で共通の 945 クラス中、794 クラスで初回の所要時間が長かった。`WindowsShellExecutionTest` は 142.70 秒と 86.38 秒、`PdfDeliveryTest` は 93.06 秒と 43.73 秒だった。最後の開始行は観測の境界を示す。停止箇所、ホスト負荷の寄与、#702 の回収状況、DAG の失敗原因はこの記録から特定できない。 [初回](https://github.com/mikoto2000/rei/actions/runs/50570640309/job/156041569376)・[3 回目](https://github.com/mikoto2000/rei/actions/runs/50570640309/job/156053261425)

#746 は PR と main が同一 tree で、B は PR で 1,077.208 秒で成功し、main では旧スクリプトの 1,200.004 秒で終了コード `124` になった。遅れは複数の区間で観測され、元の期限超過の原因は未確定。 [#746 の B](https://github.com/mikoto2000/rei/actions/runs/51217622382/job/158199442129) · [main の B](https://github.com/mikoto2000/rei/actions/runs/51224175710/job/158221259883)

## 現行の Windows 回帰

[Java ワークフロー](../.github/workflows/java.yml) は、Windows A/B/C で Maven Wrapper の `test` を PowerShell から直接実行し、Maven の終了コードを返す。期限は GitHub Actions のジョブ全体に適用する 30 分。Maven は `-Pfull`、専用 TEMP/TMP、既存のシャード割当で実行する。

Surefire はテストの標準出力・標準エラーをランナー内の `target/surefire-reports/*-output.txt` に保存する。公開の回帰ログには、Surefire の開始行をもとに照合した追跡済みテストクラス名と Maven の終了コードだけを出す。アサーションや例外の本文はランナー内の Surefire レポートに留める。成功したシャードがアップロードするテスト証拠は、プロパティ・テスト出力本文等を取り除いた `target/regression-tests/*.xml`。A のアーキテクチャ成果物も回収する。CSV の分析には取得した XML を [テスト性能集計](../scripts/test-performance-report.ps1) に渡す。 [Surefire の出力設定](https://maven.apache.org/surefire/maven-surefire-plugin/test-mojo.html#redirectTestOutputToFile)

次の通常 PR では、Windows A/B/C、POSIX、静的解析、最終集約と A のアーキテクチャ成果物を確認する。成功時 XML の基準は A/B/C が 4,184 / 6,622 / 411 件。#746 の成功した PR とテスト ID、欠落・重複、予定 Skip 13 件の ID と理由を突き合わせる。B の一括完走と通常ログの内容はこの run で確認する。実行時間を比較する場合は run・attempt・job、runner イメージ、キャッシュ、準備・アップロード時間を併記する。 [基準の Java 回帰](https://github.com/mikoto2000/rei/actions/runs/51217622382)

## 以前の Windows 監視と診断の記録

以下は過去の実行で使った Windows 専用ハーネスの記録。 [旧ハーネスのソース](https://github.com/mikoto2000/rei/blob/69e543064f53ece934b8cb6e2686bfac93caabca/.github/ci/full-test.ps1)

`full-test.ps1` は開始時、実行中の約 15 秒ごと、既定の期限のおよそ 30 秒前、ラッパー終了または期限到達時、回収後に観測値を診断ワーカーへ渡す。ワーカーは `target/ci-full-diagnostics/<実行ID>/ci-full-diagnostics.jsonl` と CI ログに記録する。ジョブの成果物に指定するのは、その実行が保存できた JSONL だけ。完了件数、直近の開始・完了クラス、実行時間、Windows Job Object 内のプロセス数と累積 CPU 時間、読み書きバイト数を記録する。I/O 値は対象プロセスのカウンタで、ホスト全体の負荷や物理ディスクの転送量は runner 側で確認する。

Windows B の失敗時に付く Surefire XML の無名集計は、既存の終了レコードを保存した後、`phase` が `surefire-report-counts` の別レコードに記録する。終了コードとプロセス回収の結果は `phase` が `finished` のレコードで確認する。無名集計が省略された場合、XML の有無や件数は未確認と扱う。

同じレコードの `surefireTestFailures` には、Maven の失敗完了行と新しい XML の両方で一致したクラス名と種別 (`failure` / `error`) の組だけを載せる。Windows B の通常の起動では、検証した `java-shard-a.txt` の内容を専用の一時ファイルに複製し、Maven にそのパスを指定する。回収までファイルへの書き込みと置換を防ぎ、診断にもその除外内容を使う。終了後に元の一覧の内容が異なる場合、一覧を取得・検証できない場合、または追加の Maven 起動設定を検知して従来の引数を使った場合は、`roster_unavailable` として XML の件数だけを記録する。

標準の起動条件には `actions/setup-java` が設定する単独の `MAVEN_ARGS=-ntp` を含む。ほかの Maven 引数、`MAVEN_DEBUG_OPTS`、追加の Maven 設定、想定外の JVM 設定、有効なユーザープロファイルの `mavenrc` フックがある場合は、元の起動設定のまま匿名集計を続ける。 [setup-java の `-ntp` 設定](https://github.com/actions/setup-java/blob/v6/src/maven-args.ts#L11-L24) · [Maven 3.10.2 の Windows 起動処理](https://github.com/apache/maven/blob/maven-3.10.2/apache-maven/src/bin/mvn.cmd)

Maven の失敗候補があり、`surefireTestFailures.status` が `roster_unavailable` の場合は、`rosterUnavailableReason` で名前付き診断を出せなかった段階を確認する。

| 固定値 | 確認できた段階 |
| --- | --- |
| `launch_unverified` | 標準の起動条件を確認できず、除外一覧のコピーを準備しなかった。 |
| `snapshot_unavailable` | 起動時に一覧を取得・検証できなかったか、コピーの作成・検証に失敗した。 |
| `snapshot_time_limit` | 起動時のコピー準備が既存の待機上限に達した。 |
| `checkout_unavailable` | 終了時に元の一覧から、比較可能なサイズの内容を取得できなかった。 |
| `checkout_mismatch` | 終了時に取得した元の一覧の内容が、起動時のコピーと一致しなかった。 |

理由は名前付き診断を省略した段階を示す。XML の走査状態は `surefireReportCounts.status` で確認し、Maven の失敗原因は別の証拠で調べる。

対応する XML を優先して確認し、最大 8 組を記録する。一つのクラスで両種別が一致すれば両方を記録し、一方だけ一致した場合は一致した種別だけを記録する。`status` で証拠の不足と走査上限を区別し、走査状態と `entriesLimited` で打ち切りの有無を確認する。出力が示すのは照合できた範囲であり、Maven の失敗原因や実行時の全テスト集合の確定には追加の証拠が必要となる。

標準出力と標準エラーはパイプから読み、Windows の一時ディレクトリに実行ごとの `rei-ci-full-<実行ID>` を作って保存する。ディレクトリの作成時に DACL の継承を遮断し、実行者・組み込み Administrators・SYSTEM だけにアクセスを許可する。生ログはその権限を継承する。保存先を開けない場合や保存キューが満杯の場合はパイプを読み進め、保存できない分を破棄する。欠落は `droppedRawStdoutBytes` と `droppedRawStderrBytes` に記録する。CI ログと専用 artifact に含めるのは、引数、環境変数、テスト出力本文を除いた許可項目だけ。 [DACL を指定するディレクトリ作成 API](https://learn.microsoft.com/en-us/dotnet/api/system.io.filesystemaclextensions.create)

Surefire の出力は 1 回につき最大 256 KiB を読み、クラス名はチェックアウトの Java テストソースと照合する。入れ子のクラス名は外側のソースクラスに揃える。追跡が追いつかない場合は直近の範囲を読み、`skippedStdoutBytes` と `skippedLongLines` を記録する。正確なテスト集合と結果は成功時の XML で確認する。

Windows Job Object への登録後に Maven を開始する。1,200 秒の期限到達時は観測値をキューに入れ、診断 I/O の完了を待たずに停止を要求して `124` を返す。ラッパーが先に終了した場合も、Job Object に残った子孫を回収する。回収の確認は最大 10 秒間ポーリングし、Job Object を閉じた後に限り、診断の書き出しを最大 1 秒だけ待つ。診断の初期化・読み取り・書き込みに障害があった場合も、Maven の終了コードと回収処理は独立して決まる。保存に時間がかかる場合は最後に書き込めた行までが証跡となる。Windows ジョブ全体の上限は 30 分、診断アップロードの上限は 2 分。runner がジョブ全体を強制終了した場合はアップロードが実行できないことがある。

同一 SHA・同一シャードで比較するときは、run・attempt・job、runner イメージ、リージョン、キャッシュ、準備とアップロードの所要時間をジョブ情報で照合する。JSONL の経過時間と進捗で、回帰中の遅延とラッパー終了後の回収を追う。完走した試行の XML は [テスト性能集計](../scripts/test-performance-report.ps1) と [シャード検査](../scripts/check-test-partition.ps1) で比較する。

合成フィクスチャは Windows 上の PowerShell 7 で `./.github/ci/test-full-test.ps1` を実行する。通常の入口から終了コード 0・7・124、子孫の回収、大量出力、診断 I/O の例外と 15 秒の滞留、同一チェックアウト内の同時実行を検証する。生ログと親ディレクトリについて、所有者、DACL の継承、許可される三つのプリンシパルを照合する。

## DAG の期限と再開

基点の `timeoutCanResumeRemainingChildrenWithoutResettingOriginalBudget` は初回と再開に同じ 1 秒設定を使う。ローカルの基点実行では、初回消費の期待値 2 に対して 0 で失敗した。#726 で観測された再開時の `UNKNOWN` が生じた箇所は未確定。 [基点のテスト](https://github.com/mikoto2000/rei/blob/638a542d0d5c1754071398ac3d85adc7be250ef7/src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java#L205)

会計と再開のテストでは、初回の 2 子がモデルを購読してから、実際の期限切れ処理と同じ割り込みをフィクスチャが送る。両方の子の処理が終わってから永続化済みのグラフを実ワーカーで再開する。待機にはテスト専用の上限があり、初回消費 2、累計 5、親の残数 3、旧リビジョンでの再開拒否を検証する。実時間の期限によるワーカーの中断と待機中の子の抑止は既存の `timeoutCancelsWorkersAndDoesNotStartQueuedChildren` が検証する。

同じクラスのキャンセル検証では、ローカルのクラス実行時に 2 秒のポーリングが先に終わり、子が購読する前のキャンセルが `owner()` の活動チェックで例外になった。このフィクスチャでは、親のキャンセルフラグだけを立てると処理中のワーカーに通知されず、従来は 1 秒の期限切れに依存していた。変更後は親をキャンセルサービスに登録し、モデル購読の通知後に親のフラグとワーカーへの停止要求を送る。永続化されたグラフが参照できることと、後続の子が始まらないことを検証する。
