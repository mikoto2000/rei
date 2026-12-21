# #735 親なし managed claim の計装と合成スモーク

[#735](https://github.com/mikoto2000/rei/issues/735) の取り込み対象は、親なし managed claim の局所計装、固定入力による集計の検証、確認済み合成スモークの集計。計装は `scripts/perf735` から明示的にビルドする。通常の製品ビルドと起動は現行のソースを使う。

## 確認済みの合成スモーク

計測時の製品 SHA は `9bd02218fea146ce6ea371ee523b04e235ea59ce`。Windows x64、JDK 25、SQLite JDBC 3.54.1.0、S の schema 43。1 JVM・1 writer で新規設置を順に使い、外側計時のみと粗い内部計時を各1 claim。履歴作成用の claim は0件だった。[合成原本からの集計](first-pair-summary.json)

| 照合 | 結果 |
| --- | --- |
| 初期・結果 | 設置固有の識別子とパスを除く初期指紋は第2 claim 前に一致。終端・採用後の指紋も一致 |
| 会計・保全 | 各段で Attempt 1件、Operation 0→1件、debit 0→1件、既知使用量0。証跡4→7件の内訳は claim・終端・採用が各1件 |
| 波形 | 両 wave を受理。粗い波形では writer 待ちの終端と保持の始端が呼出し開始から30,900 ns。Grant 照合・封印・JDBC commit は保持内。粗い計時の欠落・ドロップは0 |
| 実行と容量 | 終了コード0、打切りなし。起動から2.031秒の監視点で終了を確認。容量5観測の最大は2,241,468 B |

各条件1件なので、この結果の適用範囲は当該合成条件の計装と結果の整合まで。生ログ、実行パス、個別 Operation ID は収録していない。集計には出所の SHA-256、分母、相対タイムスタンプ、論理的な指紋を収録した。

## 計時と集計

- `StorageDatabase.transactionGuarded` で S writer 要求、取得、解放直前を取る。待ちの終端と保持の始端に同じ取得時刻を使う。保持内の子区間は `GrantBook.verify`、`GrantBook.seal`、JDBC commit。照合内部や SQLite・OS の待機はこの計装の範囲外。
- 計装用コピーに時刻取得と固定長バッファへの記録を加える。既存の権限・会計・同期書込み・トランザクション境界を維持し、出力は計測後に行う。外側計時のみの段も同じ計装バイナリを使い、呼出し内の測定バッファを無効にする。
- 集計器は投入、戻り、外側検査済みを別の分母で追う。開始記録の欠落と明示的な未開始、打切りと確認済み失敗、停止の受付と外部確認を分ける。親の包含時間と子区間が重複する箇所は、親の排他的な内訳から子の時間を差し引く。完全な managed claim の波形には writer 待ち・保持の双方と共通の取得時刻が必要。
- 固定入力には Local の親 mutex と callback 内の writer の入れ子も含む。#716 原本の再集計では、同じ規模・経路・幅の系列を照合する。#716 の `enter` は親 mutex 取得後の検査を含む。

## 読み取り専用の再確認

リポジトリのルートで Python 3.12 を使う。以下は固定入力と保存済みファイルを読む。

```powershell
python -B scripts/perf735/test_preflight.py
python -B scripts/perf735/test_review_safety.py
python -B scripts/perf735/preflight.py sample scripts/perf735/fixed-wave.json
python -B scripts/perf735/preflight.py archive .
python -B scripts/perf716/validate716.py docs/agent-delegation-phase1/implementation-progress/issue-716
```

保存済みの合成原本一式を持つ場合は、`python -B scripts/perf735/summarize_smoke.py <原本ディレクトリ>` で公開用集計を標準出力に生成できる。このコマンドは状態指紋、会計、証跡差分、両 wave、容量観測を再照合する。公開用出力はコミットと指紋の16進形式、既知の Windows 11 x64・JDK 25・SQLite JDBC 3.54.1.0 の環境、型と範囲が確認できた数値に限定する。原本のパス、Operation ID、任意のメタデータは転記しない。不一致は出力前に拒否する。`first-pair-summary.json` の `original_sha256` は対応する原本の照合に使える。

## 合成スモークの再現手順

JDK 25 と Maven 3.9 以降、既定 `~/.m2/repository` のオフライン依存キャッシュ、Python 3.12 を用意する。対象コミットをチェックアウトする。最初のコマンドは plan の表示。ビルドは対象コミットの製品ソースを新規の `target/perf735-claim/build-*` に展開し、Maven のオフライン compile と計装コピーの javac を行う。Maven を PATH に置いていない場合は `build --maven` にインストール済み実行ファイルを指定できる。Maven の作業・出力先、設定、JVM の home と一時領域、書込み用キャッシュをその新規ツリーに固定する。呼出し元の Maven・Java オプションや個別設定は引き継がない。既存の依存キャッシュは検索専用の tail として使う。生成したクラス、クラスパス、ビルドログと指紋は `target` に残る。 [Maven Resolver のローカルリポジトリ連結](https://maven.apache.org/resolver-1.x/apidocs/org/eclipse/aether/util/repository/ChainedLocalRepositoryManager.html)

```powershell
python -B scripts/perf735/managed_claim.py
python -B scripts/perf735/managed_claim.py build
python -B scripts/perf735/managed_claim.py plan reproduce-01
```

以下の明示コマンドでのみ実行する。plan に出た新規の `target/perf735-claim/runs/reproduce-01` と、その配下の保存先を確認してから行う。既存の実行 ID は再使用できない。

```powershell
python -B scripts/perf735/managed_claim.py run reproduce-01 --execute
python -B scripts/perf735/summarize_smoke.py target/perf735-claim/runs/reproduce-01
```

- 合成入力、固定業務時刻、各段の新規 `storage` と `independent`、実行専用の home・temp を使う。親の名前解決先、reparse ポイント、対象コミット、計装と製品クラスの指紋を検査する。第1段を閉じてから第2段を開き、初期状態が一致した場合に第2 claim に進む。
- 監視器は120秒で打切りを開始し、約0.5秒ごとに観測した合計ファイル容量が32 MiBに達した場合と、ドライブの空きが保全用の20 GiBを下回った場合にも打ち切る。開始前には32 MiB の試験予算と追加の32 MiB をその空きに加えて確保する。記録されるのは観測点の容量。瞬間ピーク、累計の物理書込み、厳密なプロセス終了時刻の保証は実測範囲外。
- 正常終了と両 wave の受理を確認し、失敗・打切り・不一致は未確定で保存する。再使用を避けるため、試験ルートと途中までの原本を保持する。運用データや外部サービスへの接続は試験に含まれない。実行原本は `target` 配下で保全する。

## #733 履歴・独立証跡の反復比較

親なしの製品 Standing Grant claim で、履歴なし／終端24件／同じ24件のうち POSSIBLE 8件／同じ状態に独立証跡80件追加の4条件を比較する。測定前にすべての予約を取り、通常の Grant 管理経路で同じ上限値を再記録して証跡長を揃える。各条件2回を準備、8回を測定とし、周回ごとに順序を回す。既存の計装に曝露 SQL と Grant 照合内の現在投影を追加した。現在投影は照合の子区間で、排他的な照合時間から差し引く。通常のスモークと製品ビルドは既存のまま。

ビルドと120秒・32 MiBの監視は既存手順と共通。以下のうち plan と集計は読み取り専用。run は明示した場合に限り合成 JVM を起動する。打切り、欠測・重複、会計や証跡の異常のある実行は成功集計に入らない。

```powershell
python -B scripts/perf735/managed_claim.py plan history733-01 --profile history733
python -B scripts/perf735/managed_claim.py run history733-01 --profile history733 --execute
python -B scripts/perf735/summarize_history.py run target/perf735-claim/runs/history733-01
python -B scripts/perf735/test_history.py
```

[保存済みパイロットの検証済み集計](history733-summary.json)は、旧製品 SHA における Windows x64・親なし・単独 writer・最大34 Attempt の結果。証跡80件追加時の同周差は、実 claim の中央値 +71.981 ms、照合 +74.952 ms、曝露 SQL +0.002 ms。p95 は8標本の最大値。長さを揃えた履歴でもイベント構成は異なる。元の実行では約118秒を観測したが、この追加モードで120秒と32 MiBの既存枠を守って完走できるかは未検証。性能改善の候補・生ログ・DB・独立証跡は公開集計に含めない。

手元に保全原本がある場合は `python -B scripts/perf735/summarize_history.py archive <パイロットZIP> <パイロット生ログ>` で、ZIPのマニフェスト、履歴・会計、準備8件と測定32件の周回、区間の包含、公開項目を再照合する。

## 残る範囲

今回の取り込みでは、Local の実際の `ParentBoot` 所有権ゲート、親保持中の writer 内訳、1/2/4/8/16投入の M03/M07/M08/M10、Windows と WSL2 の追加対照、起動時検査、保留・停止・復元の定量評価を扱っていない。既存の Windows 隔離先では owner identity のハードリンク作成拒否が記録されている。親付き経路の固定トレースは集計器の検証に使用した。

性能改善、p95 1秒の調査基準への到達、計装影響、実環境有効化は未判定。この合成結果の取り込みには、候補コミットの独立レビューと通常 CI を適用する。[#716 の既存評価](../../docs/agent-delegation-phase1/implementation-progress/issue-716-performance-results.md)
