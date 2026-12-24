# #699 管理対象 DAG の合成計測

[Issue #699](https://github.com/mikoto2000/rei/issues/699) の通常・管理 DAG を、同じ `SubAgentDagSpec` と Local Fake で比較する。通常は `SubAgentDagService.submit`、管理は `select` と `DagDelegation.execute` を呼ぶ。独立枝に同時に入る二つのエージェントは、同じ役割と制約を持つ別の管理ポリシーを使う。同一ポリシーの実行排他は製品どおりに適用される。

## 実行

Windows x64 はローカル NTFS、WSL2 x64 は Linux 側のローカル FS で実行する。JDK 25、Python 3.12、Maven とオフライン依存キャッシュを用意する。計測用コピーだけに #735 と共通の writer・Grant 計装と DAG 用のフックを適用する。ビルドと計測で home と tmp を隔離する。Java が使うモデルはインプロセスの Fake のみで、1購読ごとに既知使用量8の固定応答を返す。依存付きノードでは受領済みの先行出力マーカーを突き合わせる。

同じ計測機の Windows と WSL2、#701・#704・#709 の重い処理を同時に走らせない。`--lock-dir` には両側から同じディレクトリとして見えるホスト共用の場所を指定する。停止異常でロックが残った場合は、実行が終了したことを確認してからその空ディレクトリを片付ける。ビルドを行う時間枠も調整する。WSL2 の DB は `/mnt/c` や `/mnt/f` に置かない。

```text
python -B scripts/perf699/run.py plan
python -B scripts/perf699/run.py plan --profile smoke-history
python -B scripts/perf699/run.py build <新規ビルドディレクトリ> --maven <ローカルMaven>
python -B scripts/perf699/run.py run <ビルドディレクトリ> <新規NTFSまたはext4ラン> --execute --wall-seconds 90 --limit-mib 96
python -B scripts/perf699/summarize.py <完走ラン> <新規集計ディレクトリ>
```

既存プレーンパス直下の新規ランを使う。実行前に同一ファイルを指すハードリンクを試す。Windows でサンドボックスが作成を拒否する場合は、専用の合成実行に必要な権限を得る。本計測は別途調整済みの枠で、セルを一つずつ実行する。下記は履歴追加0の代表セル。シェルで山括弧の箇所を実パスに置き換える。

外部監視で arm ごとに開始条件を確認する場合は、監視器とともに `--arm-gate` を指定する。JVM は arm の準備前に `arm-gates/arm-NNN.ready` を作り、同じ場所の `arm-NNN.go` を待つ。監視器は負荷を確認してから対応するファイルを作る。待機もランの時間上限に含む。

```text
python -B scripts/perf699/run.py plan --profile cell --nodes 4 --shape fan-in --workers 2 --trace coarse
python -B scripts/perf699/run.py run <ビルドディレクトリ> <新規ラン> --execute --profile cell --nodes 4 --shape fan-in --workers 2 --trace coarse --wall-seconds 1800 --limit-mib 1024 --lock-dir <ホスト共用ディレクトリ>
```

ノード1/4/8/16、chain/independent/fan-in、worker 1/2、Fake 遅延0/10 msを指定できる。セルごとに初回1ペア、準備5ペア、計測40ペア。計測は10ペアごとに AB/BA を反転する。各ラン内で JVM を共有し、各 arm では新規の M/C/S と証跡を同じレシピで用意する。OS のキャッシュを操作しない。初期の表別件数と計画・出力がペアで一致することを集計で確認する。

追加0を同軸の対照として、`--axis graph|grant|operation --history 0|1|100|1000|10000|100000` を使う。graph は正規管理 DAG の1ノード履歴で、`--distribution same|spread` で Session を指定する。Grant は #735 の同一原資の上限再記録、Operation は #735 の同一原資に対する手動承認と終端・採用を正規 writer で通す。Grant と Operation の背景データは S に置き、測定対象の Local DAG に Plan 発行を付け加えない。履歴生成は各 arm で繰り返すため、件数が大きいセルは先に1ペアへ絞って時間・保存上限を確認する。履歴準備で契約上限を超えた場合は原本と停止理由を残してそのセルを打ち切る。

## 観測値

- `outer` は graph wall と Fake 区間。外部待ちの和集合を算出し、wall の補数を出す。`coarse` は起票、graph/node claim、採用、集約と guard・worker・#735 writer の段階値を加える。`detailed` は JDBC と証跡の読取りを別途取り、打切りや計装差が集計に混ざらないよう各モードで別セルとする。
- v1 の node claim は M 子 claim、v2 の確定点は wave の M トランザクションが戻った時点。各子の ready からの差分と worker 投入待ちを出す。Fake の応答観測から M 結果または M receipt 確定までを採用区間とし、管理経路では S adoption・保護版保存・version 1・C receipt の span も記録する。guard 取得待ちと保持、取得後検査は別 span。span には入れ子や重複がある。
- JDBC の件数は観測した M/C/S のドライバー呼出し。成功した行取得、SELECT・変更・PRAGMA・batch、begin・commit・rollback、例外で返った BUSY/LOCKED を区別する。内部で解消した busy 待ちとエンジン内部実行時間は JDBC 経過に含まれる。証跡読取りは ParentBoot と PlanRouteWitness の本文範囲。ファイル存在・同一性照合、S の保護本文と混ぜない。
- `capacity.ndjson` はラン全体の観測点容量。各 arm の `sample.json` と集計の `capacity.csv` に M/C/S の main/WAL/SHM、論理行数と列値の BLOB 換算長、ACK、保護本文、独立証跡の初期値と増分を出す。保護本文と ACK はそれぞれ S と C の内数。閉鎖後の媒体サイズは別列。
- `manifest.json`、`events.ndjson`、`invariants.json`、`counters.csv`、`summary.csv` と原本指紋を保存する。集計は順序・選択ノード・受領・会計・ペア・ドロップを検査する。正式な p50/p95/p99 とペア差は計測区間だけを使う。ペア差は各 arm 内の同じ段階の中央値を対応付ける。準備やスモークの段階値は `arm-latency.csv` で確認できる。

## 現在の範囲

予備試験は合成 Local 経路と発行前停止を確認する。Plan・混在、POSSIBLE や別原資の Operation、非 batch の ACK 増加、Windows/WSL2 の本計測と増加率、候補前後の比較は今後の範囲。権限変更・取消・片側復元・UNKNOWN の判定には既存の DAG 統合テストの対照を適用し、候補差分を作った時点で同じ障害注入点を再実行する。製品の計測対象コード、保存・照合契約、運用設定は基点のものを使う。
