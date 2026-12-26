# #699 Windows 予備結果

2026-12-25 JST。Windows x64、NTFS、JDK 25、SQLite JDBC 3.54.1.0。対象製品ソースは `d7157ae1be8055db3fa6b36be171927a70c98dfa`。Phase 10-D〜F の既存クラスを再利用し、クラスを作った worktree の HEAD `0f306e42e` と対象との `src/main`、`pom.xml`、`.mvn` の差分が空であることを確認した。DAG 計装対象の Java は指定ベースから再生成して javac でコンパイルした。原本マニフェストに依存 JAR とクラスの指紋を記録した。

| 予備ラン | 判定 | 完走時間 | 観測点の最大ファイルサイズ |
| --- | --- | ---: | ---: |
| `issue-699-pilot02` | 1 node/1 worker、4 node fan-in/2 workers、履歴1 graph 付き 4 node 独立枝/1 worker の v1/v2 各1ペアと、発行前停止1件 | 55.250 s | 7,131,262 B |
| `issue-699-history01` | 1 node/1 worker で Grant 0/1、Operation 0/1 各1ペア | 34.625 s | 7,620,620 B |

4ノードの詳細ペアは v1/v2 ともに2 wave、worker 高水位2、Fake 購読4。v2 は `MATCHED` で4件を採用し、C の ACK 増分は0。保護された固定応答は4版・292 B、独立証跡は8ファイル・577 B増えた。本文読取りは623回・39,937 B。M の SELECT は v1 が134回、v2 が326回。v2 では C の SELECT 244回、S の SELECT 139回、S の commit 73回を観測した。発行前停止では Fake 購読、M graph、S admission、S Operation の追加が0だった。

Grant 追加1で Grant 履歴2→3、Operation 0。Operation 追加1で Operation 0→1、付随する Grant 履歴2→7。両系列で debit は0。各 Local DAG 自体の Operation/debit 増分は0。履歴系列にも同じ Local Fake を使った。

ここに載せた2ランは1セル各1ペア。正式な分位値と改善比較の集計対象は0件。WSL2 では Ubuntu 24.04 x64、Linux ローカル ext4、JDK 25、Python 3.12、Maven wrapper とローカル依存キャッシュの存在まで確認した。

初回の F: 試行は ReFS が Windows の親所有者照合要件を満たさず停止した。C: の NTFS では既定サンドボックスがハードリンクを拒否したため、予備計測のみ権限を得て専用ディレクトリで再実行した。最初の並列試行では、二つのノードに同じ管理ポリシーを割り当てたため、片方が `UNKNOWN` になった。正常系を比較する試行では、両経路で同じ2エージェントに同一制約の異なるポリシーを割り当てた。

本計測の初回は履歴追加0の4 node fan-in/2 workersを1 OS・1モードずつ実施し、92 arm ごとに最大30分・1 GiBを仮枠とする。開始前にそれぞれのボリュームで保全用余裕20 GiBに加えて仮枠の2倍を確認する。計測前に同一対象 SHA のオフラインビルドを別枠で実施し、両 OS の JDK ビルド・依存指紋・SQLite 設定を記録する。大きい履歴セルは1ペアで容量と所要を先に見積もる。重負荷を調整してから本計測を開始する。
