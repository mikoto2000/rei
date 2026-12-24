# 固定レビューの性能計測 #709

選択済み Host の `ReviewCommand` を Plan HTTP の loopback fixture で実行する。`ReviewFixture` と `PlanShellExecutionTest` を元に一時テストクラスをコンパイルする。観測付き実行は製品ソースのコピーに区間観測を挿入し、クラスパスの先頭に置く。観測なし実行は同じテストクラスを使い、製品は既存のビルド成果物からロードする。製品コード、スキーマ、承認設定は変更しない。

設計はローカルの `ceaf63228` にある `docs/agent-delegation-phase8/implementation-progress/issue-709-performance-design.md` を参照する。[Issue と受入条件](https://github.com/mikoto2000/rei/issues/709)

## 実行

JDK 25、Python 3.11 以上、対応するローカルファイルシステムが必要。Windows は NTFS、WSL2 は Linux 側のローカルディスクに作業と出力を置く。各セルは固有の home、tmp、C、S、独立媒体、Project と Session を初期化する。子 JVM は最小限の環境変数だけを受け取り、Fake の接続先は `127.0.0.1` に固定する。テストユーザーの合成設定を作る。

基点上でオフラインの `test-compile` と `dependency:build-classpath` を一度準備する。コンパイル済み成果を利用する場合は、当該 SHA の製品・テスト入力、依存順序、由来を照合する。Maven のコマンドは重負荷枠の調整後に実行する。

```console
./mvnw -o -DskipTests test-compile dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/parent-cp.txt
```

Windows では `mvnw.cmd` を使用する。下の例は既存の `target` と JDK を使う。出力パスは新規ディレクトリとして作成される。

```powershell
python -B scripts/perf709/run709.py --mode smoke --java-home $env:JAVA_HOME --build target --dependencies target/parent-cp.txt --out target/perf709-smoke --cell-timeout 45 --revision-provenance 'offline build of d7157ae1b'
python -B scripts/perf709/run709.py --mode pilot --list --out target/perf709-preview
python -B scripts/perf709/run709.py --mode main --list --out target/perf709-preview
```

`--cell` を複数回指定すると対象セルを絞れる。`main` は進行役と合意した時間枠を `--exclusive-window` に指定して起動する。同じ物理ホスト上の Windows、WSL、ビルド、他 Issue の重い計測には別の枠を使う。標準の本計測条件は各セル 10 回ウォームアップ、100 標本、独立した設置 2 回、1 系列 1,800 秒、空き 20 GiB 確認。深い版の代表セルは単独枠で `--warmup 2 --samples 8 --repeat 2` を起点にして所要時間とピークを確認する。短い主セルの p99 を判断に使うときは `--samples 1000` で別枠を取る。

集計だけをやり直す場合は次を実行する。

```console
python -B scripts/perf709/run709.py --mode aggregate --out target/perf709-smoke
```

## 記録と判定

| 成果物 | 内容 |
| --- | --- |
| `manifest.json` | Git HEAD / tree、基点、成果物の由来、入力 SHA-256、依存順序、CPU 枠、JVM、標本計画、空き容量 |
| `cell-*/samples.ndjson` | 単調時計 ns、各区間の自己時間・包括時間・親 ID・thread・revision、Fake の要求と応答のバイト数、台帳、停止・保存の観測 |
| `cell-*/cell.json` と `stderr.log` | 終了理由、JVM 起動を含む全体時間、失敗時の証拠 |
| `summary.json` | 同じセル・操作・結果ごとの nearest rank。標本 100 未満は p99 を省略し、1,000 未満は参考値 |
| `verification.json` | 実行前後で成果物と依存ハッシュが一致したか、選択したセルが完了したか |

`first` は当該セルでの最初の `status`。JVM は起動済みで、fixture の準備中に同じ製品コードも走る。`cell.json` の全体時間には JVM 起動、fixture 準備、サンプル処理、終了が含まれる。JVM の純粋な起動時間はこの値から推定しない。

`c.transaction` は Spring transaction の壁時計。`s.transaction.hold` は Java の書き込みモニター内で、開始・commit・rollback は子区間に記録する。SQLite の物理ロック保持は未観測。`installation.wait` / `hold`、`rootGuard.wait` / `hold` と `stop.wait` / `hold` は Java モニター。`independent.reviewWitness` は不存在検査を含み、`independent.checkFile` の遅延は対象チェック呼び出しにだけ注入する。`s.protectedRead` は S 内蔵の実バイトを数える。`http.infer` はホストでの送受信と SSE 処理を含む区間。Fake の応答組み立て時間を別に記録する。包括時間は入れ子を含むため、異なる親区間や thread の総和をコマンドの壁時計に加えない。

原資背景は #716 と同じ 10 件に 1 件の UNKNOWN と 100 件に 1 件の Grant を使用する。対象レビューを製品経路で準備した後、合成背景を追加する。`same` は対象の実 `exposure_scope`、`other` は別 scope。背景行は過去の有効なレビュー証拠として扱わない。台帳は対象経路の承認、Fake の呼び出し、受領、停止前後差と合わせて走査する。

持越し 255 / 256 / 257 の製品経路では、資料の宣言ターゲットを切り替えて旧指摘を `OUT_OF_SCOPE` として保持する。同一系列で旧 128 指摘を送るケースでは `PlanDisclosure` の 16,384 文字制限に達するため、発行前の拒否と合成台帳の差分を記録する。両ケースで製品の上限をそのまま使う。

機能対照は同じ基点で観測なしと観測ありを走らせる。最小試行の結果だけでは長期のボトルネック、物理 SQLite ロック保持、保管期限、改善前後の同等性を判定できない。実測後に、責務分割を採る根拠と残す検証を別途決める。

正系復元は試験設置の停止点から採取した C/S の SQLite ページを、同じ隔離先で `ParentBoot` を閉じて戻す。所有者と独立媒体のファイル ID を維持し、独立媒体の保全コピーと突合する。旧版、受領、独立評価、保存済み提案を復元前後で照合し、独立証跡の欠損を `HELD` / `UNKNOWN` と台帳差分ゼロで確認する。設定変更時の承認・期限・所有者の拒否と古い C/S は既存の合成対照を使う。別の設置への所有権再付与は試験しない。
