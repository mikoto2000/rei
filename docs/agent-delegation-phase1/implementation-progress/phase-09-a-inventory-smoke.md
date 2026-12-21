# #722 オフライン診断の合成スモーク

[#722](https://github.com/mikoto2000/rei/issues/722) の合成ケースと再現手順。配布形態の Spring Boot JAR を別 JVM で起動し、[Phase 9-A の診断入口](phase-09-a-inventory.md)で確認する。合成 fixture は起動時に専用領域へ生成する。手順で使う [`InventorySmoke`](../../../src/test/java/dev/mikoto2000/rei/subagent/inventory/InventorySmoke.java) は試験クラスパスから明示的に起動する。

## 証拠と確認範囲

| 区分 | 確認内容 |
|---|---|
| 統合済み Phase 9-A の合成回帰 | 正式 S43/C/M の読取り、旧世代の診断、媒体の前後一致、起動経路、既消費・不明・成果の保全について、[R113〜R117 統合検証](review-r113-r117-verification.md)に当時の基点・条件・結果を記録済み。 |
| 今回の固定合成回帰 | [`InventoryTest`](../../../src/test/java/dev/mikoto2000/rei/subagent/inventory/InventoryTest.java) の 3 件が成功。起動オプションの識別、未確定状態と既消費の集計、同数で組が異なる witness の照合を確認した。 |
| #722 の配布 JAR の実測 | Windows x64 **0 回**、WSL2 Linux x64 **0 回**。Windows は合成 fixture の準備に必要な所有権リンクの事前確認でアクセス拒否、WSL2 は一覧取得時のアクセス拒否で停止した。いずれも診断 CLI の結果や性能値は得られていない。 |
| #722 の未確認事項 | 各 DB と W の境界、SQLite 命令予算の較正、多件数 W の費用と突合、1万・10万件以上の応答時間とピークメモリ、一時書込みの OS 観測。下記の期待値は試験の合否基準。対応規模は未確定。 |

現行上限は DB ごとに **64 MiB**、W **4,096 エントリ**（所定の scope と読み飛ばす名前も算入）、SQLite は接続全体で **10,000 命令ごとに通知し 4,000 回目で中断**。診断が完走した場合も移行は HOLD。通常の CI と既存合成回帰を維持する。実機追加検証を省略した項目は未確認として扱う。

固定合成回帰の対象メソッドは `launchOptionIsNeverTakenFromChatOrAfterAnArgumentSeparator`、`unresolvedLineagesKeepDebtAndExposureAcrossAliases`、`correlatesDetachedWitnessesByScopeAndOperationNotCount`。JDK 25 の Maven `test` で、`-Dtest=InventoryTest#<メソッド名を+で連結>` を一つの引数として指定した。

## 開始条件

- Windows x64 はローカル NTFS、既存の WSL2 Linux x64 は Linux 側の ext4 を使用する。生成・一時ファイル・記録を置く各ボリュームと、WSL2 仮想ディスクを置く Windows 側のボリュームで、利用可能容量が **20 GiB 以上かつ全体の 15% 以上** あることを開始前と各ケース前に確認する。確認できない場合や作業中に下回った場合は停止する。
- 同じホストの別の計測を終えてから、Windows、WSL2 の順でケースを一つずつ実行する。各 OS の **15 分（900 秒）** は、その OS で最初の作業を開始してからの経過時間で数える。必要なビルド・転送、JAR 照合、fixture の生成、両出力形式の診断、前後照合、証拠保存まで含め、ケースごとに時計をリセットしない。ハーネスの 45 秒は診断 JVM 一つの待機上限で、終了要求後の待機に最大 5 秒を別途見込む。OS 全体の期限は実行担当者が監督し、残り時間で準備・起動・証拠保存が収まらない場合は次のケースを開始しない。期限に達した場合は試験のプロセスツリーを停止し、取得済みの記録を保全する。
- 追加一時領域は **両 OS の同時占有合計で 1 GiB（1,073,741,824 バイト）以下** とする。ホストに残した fixture と出力、転送用の JAR コピー、今回のビルドで増える領域、生成元と `offline`、SQLite と JVM の一時ファイル、観測ログを含め、物理占有のピークを見積もる。WSL2 のホスト側仮想ディスク増分と、その増分に含まれる Linux 側の同じ実データは二重計上しない。各ケースの開始前に残置分と次ケースの見積もりを合算し、計測可能な範囲で実行中の占有も確認する。上限に収まる見込みが立たない場合や負荷の高い場合は境界マトリクスに進まない。
- JDK 25、対象 commit にこの試験差分を適用してビルドしたテストクラスと依存クラスパス、承認済みの配布 JAR を用意する。JAR の承認記録は、ビルド元の exact commit、製品ソース・ビルド設定の差分確認、ビルド時に記録した配布 JAR の SHA-256 を含める。配布物は Windows と WSL2 で同じ 64 桁の値に照合する。期待値は承認記録から取り、試験対象として手元にあるファイルのハッシュで置き換えない。JAR は他プロセスが差し替えない私有領域に固定する。
- Maven のキャッシュが揃っている場合の作成コマンドは、Windows が `.\mvnw.cmd -o -Pfull -DskipTests package dependency:build-classpath '-Dmdep.outputFile=target/722-classpath.txt' '-DincludeScope=test'`、WSL2 が `./mvnw -o -Pfull -DskipTests package dependency:build-classpath -Dmdep.outputFile=target/722-classpath.txt -DincludeScope=test`。承認記録とクラスパスはビルド時の出力を使用する。
- 出力用に専用の空ディレクトリを用意する。Windows では実行アカウントの私有 ACL、WSL2 では所有者限定の `0700` にする。fixture の入力として渡すのはケース名だけ。通常の保存先、既存 SQLite、証跡、資格情報を指定する入口はない。S は既存の試験で使う正式 S43 の生成とエクスポート、C/M は正式な Repository と履歴スキーマの初期化を再利用する。生成された `offline` は独立したコピーで、診断への引数はその絶対パスになる。

## ケース

| ケース | fixture | 期待結果 |
|---|---|---|
| `matched` | S に2操作、W に同じ scope の同じ2操作 | 終了0、JSON と通常表示で `migration=HOLD`、一致・欠損・孤立は 2 / 0 / 0 |
| `missing`、`orphan`、`swapped` | W から1件削除、W に1件追加、または W の片方の ID を置換 | 終了0、同じ順で 1 / 1 / 0、2 / 0 / 1、1 / 1 / 1 |
| `absent` | W ディレクトリ全体を省略 | 終了0、W は未確認。集計3項目は省略 |
| `S:-1`、`S:0`、`S:+1`（C と M も同様） | 一媒体だけ 64 MiB の1ページ手前、ちょうど、1ページ超過。他は小規模 | 手前と同値で終了0・移行 HOLD。超過で終了5、`OWNERSHIP_UNAVAILABLE`、JSON の `data` は空。`S:+1` は通常表示でも HOLD |
| `W:-1`、`W:0`、`W:+1` | 4,095 / 4,096 / 4,097 エントリ。scope ディレクトリと読み飛ばす通常のメモファイルを含む | 手前と同値で終了0・移行 HOLD。超過で終了5、`OWNERSHIP_UNAVAILABLE`、`data` は空 |

容量ケースは一時テーブルを通常の SQLite 操作で確保し、生成時にテーブルを消す。データページは freelist に残るため、確定した fixture の正規スキーマと履歴件数を維持したまま物理サイズだけを変えられる。ページ数または実バイト数が合わなければ診断前に停止する。W の費用比較に使う多数の有効な witness は、上限を確認するこのケースと分けて扱う。

## 起動と原本

リポジトリのルートで実行する。JAR と専用出力ディレクトリは絶対パスで渡す。ハーネスは SHA-256 を、fixture の生成前および各診断 JVM の起動直前に照合する。未指定・形式不正・不一致では起動せず、初回の照合に失敗した場合は fixture も作らない。まず `matched` を1回実行し、成否・生出力と予算を確認してから、ケース名だけを変更して逐次実行する。

Windows PowerShell 7 では `$out`、`$jar`、`$approvedJarSha256` に専用出力先、JAR、承認記録のハッシュを設定する。長いクラスパスは Java の引数ファイルで渡す。

```powershell
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne $approvedJarSha256) {
    throw 'Packaged Rei JAR SHA-256 does not match approval'
}
$deps = (Get-Content -Raw -LiteralPath 'target/722-classpath.txt').Trim()
$cp = ('target/classes;target/test-classes;' + $deps).Replace('\', '/')
$javaArgs = Join-Path $out 'inventory-java.args'
Set-Content -LiteralPath $javaArgs -Encoding utf8NoBOM -Value "-cp `"$cp`""
java --enable-native-access=ALL-UNNAMED "-Djava.io.tmpdir=$out" "-Duser.home=$out" "@$javaArgs" dev.mikoto2000.rei.subagent.inventory.InventorySmoke $out $jar $approvedJarSha256 matched
```

WSL2 では `REI_722_OUT` と `REI_722_JAR` に絶対パスを、`REI_722_APPROVED_SHA256` に承認記録のハッシュを小文字で設定する。

```sh
observed_722=$(sha256sum < "$REI_722_JAR") || exit 1
if [ "${observed_722%% *}" != "$REI_722_APPROVED_SHA256" ]; then
  printf '%s\n' 'Packaged Rei JAR SHA-256 does not match approval' >&2
  exit 1
fi
cp_722="target/classes:target/test-classes:$(cat target/722-classpath.txt)"
java --enable-native-access=ALL-UNNAMED \
  "-Djava.io.tmpdir=$REI_722_OUT" "-Duser.home=$REI_722_OUT" \
  -cp "$cp_722" dev.mikoto2000.rei.subagent.inventory.InventorySmoke \
  "$REI_722_OUT" "$REI_722_JAR" "$REI_722_APPROVED_SHA256" matched
```

各実行が表示する `rei-inventory-smoke-*` に `fixture.json`、`before.json`、`after.json` と各形式の標準出力・標準エラー・起動ログ・終了コード・経過時間が残る。照合に通った場合は `PASS` を作る。成功レポートでは診断時の DB 指紋と、既消費・UNKNOWN・未確認曝露の合成期待値も照合する。前後比較は階層とバイト指紋、サイズ、作成時刻・更新時刻、ファイル識別子、所有者、ACL または POSIX モードを対象とする。アクセス時刻は OS の読取りで変動し得る。失敗時は原本を保持して停止し、完走ケースの合成コピーは原本を集めた後に片付けて、次のケースや WSL2 への切替えで予算を超えないようにする。

## 各 OS で診断を一回だけ行う予備試行

1. 同じホストでの他の計測や重いビルドの終了を担当者の結果で確認する。Windows で準備と診断を完了し、ログを確保してから WSL2 の可否を判定する。
2. Windows では、fixture の準備に使う [`ParentBoot`](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) が生成元の所有権ファイルにハードリンクを作成する。同じ試験領域内の新規の私有ディレクトリで、空ファイルだけを使って JDK 25 の `Files.createLink` を一度確認できる。拒否された場合は fixture の準備に必要な条件を満たさないため、ビルドと診断の前で停止し、終了結果とエラー原本を保存する。リンクは生成元の準備に必要で、診断に渡す `offline` には含めない。
3. 承認記録・配布 JAR・この差分を含むテストクラス・依存クラスパスを揃える。オフラインでビルドする場合は、既に展開済みの Maven 3.10.2 を使い、認証情報を含まない確認済みのユーザー／グローバル設定と使用を認められた既存キャッシュを明示する。Wrapper の取得や依存物の追加取得が必要な場合、または依存がオフラインで解決できない場合はビルドを止める。ビルドを行う場合は、一時ディレクトリも専用領域に固定し、使用予定領域と期限内に収まる見込みを作成前に確認する。
4. Windows x64 の出力、必要なビルド出力、JVM 一時領域を C: の専用領域に置く。各段階の開始前に空き容量を照合し、実行時は試験用のプロセスツリーを識別できる監督元で、最初の準備からの経過時間と C: の空きを数秒間隔でソフト監視する。下の容量照会は読取りのみ。候補の作業場所が別ボリュームなら、その使用側の容量も確認する。期限や容量条件に達したら対象の試験ツリーを停止し、同時点の観測を残す。ソフト監視では観測間の瞬間的なディスク占有までは保証できないため、見積もりと残置分に余裕を取る。

   ```powershell
   $volume = [IO.DriveInfo]::new('C')
   $freeBytes = $volume.AvailableFreeSpace
   $minimumBytes = [Math]::Max(20GB, [Math]::Ceiling(0.15 * $volume.TotalSize))
   [pscustomobject]@{
       timestamp = [DateTimeOffset]::Now
       availableBytes = $freeBytes
       totalBytes = $volume.TotalSize
       minimumBytes = $minimumBytes
       enoughSpace = ($freeBytes -ge $minimumBytes)
   }
   ```

5. Windows と WSL2 それぞれで、[起動例](#起動と原本)の最後のケース名を `swapped` に変え、一回だけ実行する。このケースは正規スキーマの S に2操作、W に同数の証跡を置き、片方の対応だけが異なる。ハーネスが起動する診断 JVM は一つで、判定は終了0、`OK`、`migration=HOLD`、witness の一致／欠損／孤立が **1／1／1**、前後照合一致、`PASS` 作成。診断の実入口は `java --enable-native-access=ALL-UNNAMED -jar <承認済みJAR> --delegation-inventory <生成したofflineの絶対パス> 43 --json`。ハーネス経由で前後の証拠を保存する。失敗や監視の停止条件に該当した場合は続けて起動しない。
6. WSL2 側は、正式な権限で `wsl.exe --list --verbose` から既存のバージョン2ディストリビューションを特定し、必要に応じて `wsl.exe --status` を確認する。許可済みの環境でのみ Windows 側の仮想ディスクの所在ボリュームとその空きを確認する。起動が許可された後、既存ディストリビューション内で `uname -m`、`findmnt -n -o FSTYPE --target "$REI_722_OUT"`、`df -P -k "$REI_722_OUT"` により x86_64、ext4、使用側の空き条件を照合する。一覧・状態・必要な容量確認が正式な権限でできなければ WSL2 の診断は保留する。既存の環境設定と権限を維持する。

両 OS で、基点 SHA と試験差分の SHA-256、配布 JAR の承認値と観測値、OS・JDK とファイルシステム、他の計測との非競合を確認した時刻、使用側と Windows ホスト側の空き、準備から保存までの経過時間を残す。ケースの原本は `fixture.json`、前後比較、`json/stdout`、`json/stderr`、`json/class-init.log`、`json/process.json`、`PASS` の有無。原本は試験領域で保全し、公開資料にはパスやログ本文を含めない。読取りしか行っていないかどうかの判定範囲は[読み取り専用性の証拠](#読み取り専用性の証拠)に従う。

所要は未実測の見積もり。ビルド済み資材があれば、各 OS の小規模 fixture 生成、JAR 検証、診断と保存は **10〜60 秒程度** を見込む。確認・配置に別途 **1〜3 分程度** を見込み、必要なオフラインビルドはキャッシュが揃っていても **数分〜10 分程度** の計画枠で扱う。ビルド時間や追加占有を確認できず、残り時間と 1 GiB に収まる根拠がなければその環境の試行は始めない。二つの予備試行では境界マトリクスと多数反復を開始しない。

## 上限の停止点を確認する

配布 JAR の終了コード 5 と `OWNERSHIP_UNAVAILABLE`、空の `data` は、途中集計を返さず失敗した証拠になる。上限が原因だったと判定するには、正式スキーマと通常の合成データを使い、[既存の判定分岐](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/OfflineCopy.java)を観測する同じ基点の計測版で、同じコピーを再照合する。配布 JAR と計測版それぞれの出自・SHA-256 を記録する。計測版で追加するのは判定結果の記録だけとし、上限・判定順序・権限検査・SQL・中断判定・CLI 契約を維持する。

| 条件 | 計測版で残す観測 | 判定 |
|---|---|---|
| 各 DB の容量 | 最初に拒否した既存のサイズ検査、媒体記号 S/C/M、上限前後のバイト数、および初回読取か再読取か | 他媒体と論理レコードを固定し、64 MiB 手前・同値で完走、1ページ超過で当該媒体のサイズ分岐が最初に拒否 |
| W の走査件数 | 最初に拒否した W の件数検査、走査回とカウンター | 同じ有効証跡で 4,095／4,096 エントリは完走、4,097 番目で件数分岐が最初に拒否 |
| SQLite の進捗上限 | 接続全体の 10,000 命令ごとの通知回数と、既存ハンドラー自身が中断を要求した印 | DB と W を容量内に固定して通常の合成履歴を較正する。3,999 回完走の対照と、4,000 回到達およびさらに行数を増やしたケースを比較し、後者の両方で 4,000 回目の要求と対応する SQLite 中断を照合 |

観測は合成ケース名・固定の停止点・媒体記号・回数／バイト数に絞り、パス・ID・本文・SQL・例外詳細を記録しない。SQLite の通知ごとのファイル出力は行わず、回数と要求の有無を保持して終了後に書き出す。各対照で配布 JAR と計測版の終了コード、JSON（`correlationId` を除く）、通常表示の HOLD、媒体の前後照合を比較する。観測した停止点が想定と違う場合や、先行した拒否を切り分けられない場合は原因未確定の HOLD とする。上限が原因と判定できた場合も移行は HOLD を維持する。

## 読み取り専用性の証拠

`before.json` と `after.json` の一致が示すのは、採取した二時点の保存状態が一致したこと。診断中に作成して削除された sidecar や、書き込んだ後に元へ戻した内容は、前後比較からは判定できない。標準の起動ログは診断経路の確認に使う。

一時書き込みまで確認する試行では、fixture の生成と私有化を完了してから、既に利用可能な OS の観測手段で、診断 JVM と子プロセスの起動から終了まで `offline` とその配下への操作を取得する。既存ファイルへの書込み・切詰め・置換、属性と権限の変更、副ファイルを含む作成・改名・削除、追跡可能なファイルへのマップ経由の変更を対象にする。書込み権限を要求した操作と実際に成功した変更は分けて記録する。fixture 準備や `offline` の外に出る JVM 一時ファイル・診断ログは対象階層への書込みと区別する。OS 側の種類・観測区間・取得漏れの有無を保存し、権限不足や観測の欠落がある場合はその範囲を未確認と記録する。

## 規模の評価へ進む条件

1. 1万件・10万件以上の試行では、履歴件数と物理サイズを独立に変える。多件数の有効な W について、一致・S 側のみ・W 側のみ・同数別 ID・W 全体欠損を測る。固定 seed、各表の行数、各 DB のページ数とサイズ、W のエントリ数を残す。OS 間の比較には同じ JAR と、一度生成して内容指紋が一致する合成コピーを使う。スモークで別々に生成した DB には生成時刻の違いがあり得る。
2. 診断全体の時間は起動ログを外した配布 JAR を別 JVM で測る。工程別は同基点の計測版で、初回読取・指紋・SQLite 展開、SQL、W 走査・突合、再読・再照合、出力を測る。Windows のピークワーキングセットと Linux の最大 RSS を S/C/M/W 同時使用時に採取する。各 OS の完走例と拒否例を分け、試行数と p50 / p95 / p99 を報告する。スモークの `wallMillis` は起動ログ付きの確認用であり、性能の結論には使わない。多数反復に進む前に予備試行と必要条件を報告する。
3. 上限超過または未対応の構成は HOLD。運用では隔離コピー一式を保全し、準備者が権限・世代・媒体の同一復元点を確認してから一式を再診断する。履歴の間引きや原本の変更は行わない。理由コードを追加する場合はパス・ID・本文・例外詳細を含めず、既存の終了コードを維持する。完走済みの OS・容量・件数の組を対応範囲として記録し、完走時も移行は HOLD。
4. 改善版は支配的と判明した工程に絞り、同じ fixture で CLI の判定・集計・媒体不変・権限拒否・保護済み／未受領／未統合成果を確認する。性能試験は [#716](https://github.com/mikoto2000/rei/issues/716) と seed と記録形式を共有し、[#713](https://github.com/mikoto2000/rei/issues/713) と計測時間を分ける。
