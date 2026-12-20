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

## Windows 回帰の診断

`full-test.ps1` は開始時、実行中の約 15 秒ごと、既定の期限のおよそ 30 秒前、ラッパー終了または期限到達時、回収後に `target/ci-full-diagnostics.jsonl` へ追記する。各行を保存してから CI ログに出す。実行中に取得するのは完了件数、直近の開始・完了クラス、実行時間、Windows Job Object 内のプロセス数と累積 CPU 時間、読み書きバイト数。I/O 値は対象プロセスの I/O カウンタで、ホスト全体の負荷や物理ディスクの転送量を表す指標は runner 側で別途確認する。

Surefire の出力は 1 回につき最大 256 KiB を読み、クラス名はチェックアウトの Java テストソースと照合する。入れ子のクラス名は外側のソースクラスに揃える。追跡が追いつかない場合は直近の範囲を読み、`skippedStdoutBytes` と `skippedLongLines` を記録する。この場合の進捗は観測できた範囲で、正確なテスト集合と結果は成功時の XML で確認する。標準出力と標準エラーの原本は作業領域の `target/ci-full.*.log` に残る。CI ログと専用 artifact の対象は、引数、環境変数、テスト出力本文を除いた JSONL のみ。

Windows Job Object への登録後に Maven を開始する。1,200 秒の期限到達時は終了要求より先に診断を保存し、終了コード `124` を返す。ラッパーが先に終了した場合も、その Job Object に残った子孫を回収する。回収の確認は最大 10 秒間ポーリングする。Windows ジョブ全体の上限は 30 分のまま、診断のアップロードには開始後の成功・失敗いずれにも最大 2 分を割り当てる。runner がジョブ全体を強制終了した場合はアップロードが実行できないことがある。

同一 SHA・同一シャードで比較するときは、run・attempt・job、runner イメージ、リージョン、キャッシュ、準備とアップロードの所要時間をジョブ情報で照合する。JSONL の経過時間と進捗で、回帰中の遅延とラッパー終了後の回収を追う。完走した試行の XML は [テスト性能集計](../scripts/test-performance-report.ps1) と [シャード検査](../scripts/check-test-partition.ps1) で比較する。

合成フィクスチャは Windows 上の PowerShell 7 で `./.github/ci/test-full-test.ps1` を実行する。通常の入口を別の PowerShell プロセスから呼び、終了コード 0 と 7、大量の標準出力・標準エラー、ラッパー終了後の子の回収、5 秒の期限と終了コード 124 を検証する。

## DAG の期限と再開

基点の `timeoutCanResumeRemainingChildrenWithoutResettingOriginalBudget` は初回と再開に同じ 1 秒設定を使う。ローカルの基点実行では、初回消費の期待値 2 に対して 0 で失敗した。#726 で観測された再開時の `UNKNOWN` が生じた箇所は未確定。 [基点のテスト](https://github.com/mikoto2000/rei/blob/638a542d0d5c1754071398ac3d85adc7be250ef7/src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java#L205)

会計と再開のテストでは、初回の 2 子がモデルを購読してから、実際の期限切れ処理と同じ割り込みをフィクスチャが送る。両方の子の処理が終わってから永続化済みのグラフを実ワーカーで再開する。待機にはテスト専用の上限があり、初回消費 2、累計 5、親の残数 3、旧リビジョンでの再開拒否を検証する。実時間の期限によるワーカーの中断と待機中の子の抑止は既存の `timeoutCancelsWorkersAndDoesNotStartQueuedChildren` が検証する。

同じクラスのキャンセル検証では、ローカルのクラス実行時に 2 秒のポーリングが先に終わり、子が購読する前のキャンセルが `owner()` の活動チェックで例外になった。このフィクスチャでは、親のキャンセルフラグだけを立てると処理中のワーカーに通知されず、従来は 1 秒の期限切れに依存していた。変更後は親をキャンセルサービスに登録し、モデル購読の通知後に親のフラグとワーカーへの停止要求を送る。永続化されたグラフが参照できることと、後続の子が始まらないことを検証する。
