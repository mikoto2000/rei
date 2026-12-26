# #699 管理対象 DAG の計測結果

2026-12-25 JST。隔離した合成 Local DAG で計測器を検証し、完走したセルを記録する。今回の統合対象は計測器と資料。残セルは見送りとし、本番の有効化や性能改善の採否には使わない。[Issue #699](https://github.com/mikoto2000/rei/issues/699)

## 比較条件

- 通常 DAG（v1）と管理 DAG（v2）に同じ4ノード fan-in・2 worker・固定応答の Local Fake を使った。各 arm は新規の M／C／S と独立証跡で開始した。詳細計装による履歴0は OS ごとに初回1・準備5・計測20ペア。履歴100は初回1・計測1ペア、Grant と Operation は追加0・100の各1ペア。graph 100件は同一 Session に準備した。
- Windows x64 は NTFS と OpenJDK 25+36-3489、WSL2 x64 は Ubuntu 24.04 の native ext4 と OpenJDK 25.0.5.1。SQLite JDBC は 3.54.1.0。M／C は DELETE、S は WAL、synchronous はいずれも FULL。Windows と WSL2 の詳細履歴0は改行を正規化した生成 Java と実行依存294 JAR の指紋が一致した。
- Windows の粗粒度履歴0は初回1・準備5・計測40ペアで、製品基点は `d7157ae1be8055db3fa6b36be171927a70c98dfa`、計測コミットは `092d2a95c8e7e1f2634aa4a790d258c2ed06b0a8`。詳細条件の製品基点は `5c3e53ab718a327451534e75e0f02c06c8c8945c`、計測コミットは `44eff33fcd1743af539d6a1dbeb3ee706cca53cf`。OS、JDK、製品基点、計装の影響を個別に帰属する比較は未実施。

## 遅延と照合

履歴0・詳細計装の p50 / p95、単位は ms。graph 指標は各20標本、node 指標は各80標本。

| 段階 | Windows 通常 | Windows 管理 | WSL2 通常 | WSL2 管理 |
| --- | ---: | ---: | ---: | ---: |
| 全体 | 620 / 716 | 3,889 / 4,803 | 270 / 293 | 1,786 / 1,967 |
| 起票 | 156.6 / 205.3 | 9.6 / 16.7 | 16.5 / 21.1 | 9.7 / 12.3 |
| graph claim | 9.0 / 16.6 | 8.6 / 12.1 | 10.4 / 14.0 | 10.5 / 13.5 |
| node ready → claim | 52.6 / 88.9 | 77.0 / 265.8 | 16.8 / 24.6 | 29.3 / 85.3 |
| Fake 応答 → 永続化 | 46.1 / 56.9 | 761.6 / 940.7 | 56.2 / 67.5 | 354.2 / 405.0 |
| 集約 | 11.5 / 14.0 | 413.6 / 559.6 | 10.5 / 14.6 | 138.9 / 147.5 |
| Fake 応答待ちの区間和 | 0.36 / 0.47 | 0.51 / 0.80 | 0.40 / 0.52 | 0.62 / 0.86 |
| worker キュー待ち | 0.11 / 0.30 | 0.12 / 0.36 | 0.08 / 0.36 | 0.15 / 0.30 |

管理 DAG の root guard は取得待ちが Windows 39.3 / 106.9 ms、WSL2 13.7 / 58.3 ms、保持が Windows 47.0 / 75.1 ms、WSL2 17.9 / 39.8 ms（各1,460 span）。S writer の保持は同じ条件で15.8 / 22.4 ms、12.2 / 14.9 ms。span は入れ子や並行区間を含む。Windows 粗粒度40ペアの全体 p50 / p95 は通常 682 / 907 ms、管理 3,907 / 4,559 ms。

| 履歴系列 | 条件 | 通常 DAG | 管理 DAG |
| --- | --- | ---: | ---: |
| graph・Windows | 100 | 552 ms | 3,540 ms |
| graph・WSL2 | 100 | 274 ms | 1,796 ms |
| Operation・WSL2 | 追加0 → 100 | 681 → 303 ms | 2,265 → 1,955 ms |
| Grant・WSL2 | 追加0 → 100 | 709 → 312 ms | 2,475 → 2,193 ms |

履歴表は各条件1計測ペアの値。履歴による遅延の増減と p95 は判断を保留する。詳細計装で観測した1 graph あたりの M／C／S の SELECT は通常 **134／0／0**、管理 **326／244／139**。管理の親証跡読取りは **623回・39,937 B**。graph・Operation・Grant の各100件対照でこれらの件数は同じだった。計測した Local 経路での Grant 証跡本文読取りと、JDBC が返した BUSY／LOCKED は観測0件。

完走した主系列の管理 arm はすべて `MATCHED`、使用量 `UNKNOWN` は0件。発行前停止の合成対照1件では Fake 購読、M graph、S admission、S Operation の増分は各0件だった。[Windows の予備試験](pilot-results.md)

## 保存量

履歴0の1 graph で、通常 DAG の M DB は +8 KiB。管理 DAG は M +12 KiB、S +2 KiB、保護応答4版・292 B、独立証跡8ファイル・577 B。C DB 本体と ACK は増分0。保護本文は S の内数。

| 準備時の増分 | DB 本体 | 保護本文・証跡など |
| --- | --- | --- |
| graph 100・Windows | M +412 KiB、C +304 KiB、S +240〜241 KiB | 保護応答100版・7,190 B、独立証跡500ファイル・38,500 B |
| graph 100・WSL2 | M +412 KiB、C +284 KiB、S +240〜241 KiB | 保護応答100版・7,190 B、独立証跡500ファイル・38,500 B |
| Operation 100・WSL2 | S +411〜413 KiB | 付随 Grant 履歴 +500、Grant 証跡500ファイル・66,000 B |
| Grant 100・WSL2 | S +35 KiB | Grant 履歴 +100、Grant 証跡100ファイル・13,200 B |

## 未測定として残す範囲

1. **比較分布**。通常／管理の同条件で全ノード数・形状・worker 数をそろえた分布、意図的に外部応答を遅らせた正式比較、同一ビルドでの計装負荷差。
2. **照合と競合**。合成 loopback の Plan／混在と Grant を直接使う経路、SQLite の制御された writer 競合、SQLite 内部で解消された待機。
3. **長期保存**。100件超の増加率、非 batch の ACK 増加、別 Session／別原資や POSSIBLE の長期対照。現行は project ごとに保護版256行の上限がある。WSL2 の graph 100件・4 arm は準備込み281.5秒で、1,000件・4 arm への単純外挿は約47分。
4. **改善候補の比較**。発行、停止・取消、片側復元、権限変更、UNKNOWN 発生時の照合を保つ候補を実装し、前後比較と障害対照を独立レビューする工程が残る。改善の効果と採否は未判定。

## 原本と検証

完走原本と中断原本は worktree 外のローカル保全領域に置く。下表の Run ID は保全ディレクトリの識別子。Windows の `verified/sha256.txt` は `raw` 以下、`all-evidence.sha256` はラン全体、WSL2 の `native-originals.sha256` は native ext4 の `raw` 以下を照合する。リポジトリには集計と照合表の指紋を収録する。

| Run ID | 照合表 | 件数 | 照合表の SHA-256 |
| --- | --- | ---: | --- |
| `issue-699-windows-window02` | `verified/sha256.txt` | 279 | `91fffb91a00d7fa590bf9eea0a252bd914c21ebbd1d661717b0b99460604630c` |
| `issue-699-windows-window03` | `verified/sha256.txt` | 159 | `31862510c7587edad78b7b3b523a717481defb5eea86b25f51384f9a35717bf1` |
| `issue-699-windows-window07` | `all-evidence.sha256` | 2,115 | `aaa6cb844fc04ffcd45ea4e9eb8245bdd4d739d00c524d8bf0182605ca003d02` |
| `issue-699-wsl-window04` | `native-originals.sha256` | 1,202 | `00570ef8e136201a502d00ebf7ab2e9887df6200667fe1123f72cdc74f25377f` |
| `issue-699-wsl-window08` | `native-originals.sha256` | 2,098 | `b1b19ea24c7dc743899486df9502a0e17bcd05ed1f764d20545e68fc437654d0` |
| `issue-699-wsl-window09` | `native-originals.sha256` | 1,110 | `6dca733909f12f9fd6d439b436785313f1feb525c1369313e4e6b9e23507fc0f` |
| `issue-699-wsl-window10` | `native-originals.sha256` | 310 | `6632ba92617ac9aedb675896fdcf1ab1dad08b259434fdb1b7cbfd8e59075f1a` |

保全原本から完走9ラン・227 arm を再集計し、保存済み集計との内容一致を確認した。Grant と Operation の追加0／100は履歴量ごとにペアを再照合した。実行計画20セルと #735 の Python 回帰33件を確認した。中断ランは完走集計から除外した。
