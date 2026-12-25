# #704 Dot 合成計測の結果と統合範囲

2026-12-25 JST。計測器、再現手順、確認できた合成結果を統合対象とし、残りの性能計測を見送る。以下は確認済みの範囲を示す。統合候補は独立レビューを経て判断する。[設計](issue-704-dot-performance-design.md) · [実行手順](issue-704-dot-performance-runbook.md)

## 版と環境

- 製品基点は `5c3e53ab718a327451534e75e0f02c06c8c8945c`。共有 C の依存照会と checkpoint 保存・再開の修正は #764 / #766 で先に統合された。#704 の差分は opt-in のテスト器、集計器、文書に限定する。製品ソースと CI 設定の差分はない。[#764](https://github.com/mikoto2000/rei/issues/764) · [#766](https://github.com/mikoto2000/rei/pull/766)
- #764 後の初期校正と 0 / 1,000 件の併走はハーネス `82473c88f61f10204202a37867096803824869d6`、tree `e3ed1cd970d2cfef44e9c19b89f4c073181eed8e`。以降の採用 run は `747ff330395df43f775175cbc382af03943e65f5`、tree `9c7978b4c6a51f1b39be450e04bbbd613d122705`。追加した任意の資源ゲートは seed・試行の開始前にだけ待機する。
- Windows x64 の NTFS は JDK `25+36-3489`、WSL2 Ubuntu 24.04 x64 の native ext4 は `25.0.5.1+2-1-24.04.1-Ubuntu`。同じホストで直列実行し、JVM は論理 CPU 2、heap 上限 768 MiB。SQLite JDBC 3.54.1.0／SQLite 3.54.1、S は schema 43・WAL（reader 1000、writer 4000 auto-checkpoint）、C は rollback journal `delete`。S/C の busy timeout は 5 秒。
- 使い捨ての合成 S/C・独立 witness と Local Fake を使用。表の系列はセルごとに各 1 反復、warmup 0、POLL は各 poller 2 ループ、期限対象 50%、JFR 無効。背景は共有 S/C/ParentBoot 上で Scheduler → Goal → DAG を直列実行し、Dot 側は `MIXED`、背景側は `BACKGROUND` を同一 run の対照とした。

## 確認できたセル

| 条件 | Windows NTFS | WSL2 ext4 | 照合 |
| --- | ---: | ---: | --- |
| 0 / 1,000 件、`BEFORE / DURING`、POLL・HOST・MIXED | 12/12 | 12/12 | POLL 復元各 8 件 |
| 0 / 1,000 件、`DURING`、MIXED・BACKGROUND・FULL_MIXED | 6/6 | 6/6 | 共有 C の限定併走と同一 run の対照 |
| 10,000 件、同じ `DURING` 併走系列 | 3/3 | 3/3 | POLL 復元各 2 件 |
| 100,000 件、同じ `DURING` 併走系列 | 3/3 | 3/3 | POLL 復元各 2 件。追加ファイル観測最大 232.93 / 281.15 MiB |
| 1,000 件、`AFTER`、同じ併走系列 | 3/3 | 3/3 | barrier 前の保持完了と、依頼 250 件・結果 500 件の tombstone、残存監査 750 件 |
| 1,000 件、`AFTER`、1 / 8 poller と共通背景対照 | 5/5 | 未測定 | 1 poller は各 6 呼び出し、8 poller は各 48 呼び出し・最大同時 8 |
| 1,000 件、`AFTER`、HOST 単独・正式バックアップ復元 | 1/1 | 1/1 | 復元先 S/C の整合性・会計、同一設置場所の再起動と witness 欠損時の拒否 |

- 100,000 件の seed は Windows 76.90 MiB、WSL2 76.82 MiB。WSL2 では WAL を実行中に 48.51 MiB 観測した。ファイル容量はサンプル内の最大値であり、短時間のピークは欠測。POLL の復元は受領票の再提示・内容改変拒否と失効 claim の `UNKNOWN` 維持を照合した。
- Windows の 1 / 8 poller で一致一覧の中央値は、MIXED が 59.82 / 195.31 ms、FULL_MIXED が 32.51 / 180.97 ms。単発の閉ループ観測で総呼び出し数も異なる。先行試行は Cargo を検出して自己停止し、完了した 2 セルの原本を再開後の 5 セルと分けて保全した。
- HOST 正式復元は、停止済みコピーの整合性・会計、同一合成設置場所での `MATCHED`、submission witness 欠損の `INCONSISTENT` と再開・検証の拒否を両 OS で確認。Local Fake と worker 入場は各 1 回、外部 debit は 0。WSL2 の外側ラッパーは事前確認の終了値を引き継いだため 1 を報告した。監視対象・JVM の終了値 0、原本の `trialOutcome=OK` と転送ハッシュを個別に照合した。
- `FULL_MIXED` は先行の共有 C の保留を上記の限定セルで再現しなかった。対応差は実際に重なった呼び出しに限る。WSL2 の 1,000 / 10,000 / 100,000 件の DURING セルでは DAG が完走しても HOST と交差せず、該当する対応差は欠測。#764 前の初回エラー欠測と製品側の調査は別記録に保全した。[共有 C の調査](issue-704-dot-coexistence-investigation.md)

## 見送った範囲と判定の限界

- p99、長期反復、定周期、32 poller や飽和、WSL2 の複数 poller、未実施の保持 phase・履歴の交点、loopback Plan の採用版系列、JFR 診断は未測定。100 未満の p99 は欠測。単発値から分布の比較、OS 間の性能差、運用 SLA、飽和点を判定しない。
- 8 poller の復元、HOST の履歴・部分確認・否定・保護応答サイズの追加条件、復元先の別設置場所での起動、S/C の片側差し替え、他の証跡や保護応答の欠損は未測定。正式バックアップと復元単体の経過、全媒体同時巻き戻し、実クラッシュ時の耐久性も今回の確認範囲外。
- ネイティブ SQLite writer の正確な取得・解放時刻、全 ParentBoot 占有時間、責務横断の重複コストと改善要否、全 stage の対応差は未確定。#699 の形状、#701 の反復、#703 の CI 指標は各 Issue の資料に委ねる。

## 原本と軽量検証

作業ツリー外の `issue-704-evidence` に各 run の manifest、facts、spans、summary を保全した。証跡の公開対象は上記の合成集計、固定版、次の SHA-256 索引。個別ログ、DB、witness、復元コピー、ローカル絶対パスは原本側で管理する。各保全単位の `raw-sha256.json` は個別ファイルの SHA-256 を持つ。

| 作業ツリー外の保全単位 | 索引の SHA-256 |
| --- | --- |
| `post-764-82473c88` | `a79b083971ff6e5bc7ef6721e8e2f924bb44af8e4ac4857f74e1eaac27cbf146` |
| `10k-20261225-074100` | `ecbec9487997b19cad19f2f6d3f5ff00476ee18e025b312843314082b095ee11` |
| `100k-20261225-084100` | `5d6d8a806a819ba8d42dbfbca4fa47b46767d6ee902cc89807a69d0b04b74f24` |
| `100k-windows-20261225-092606` | `8fb2e80de117fa0b610df7197281b42c1245ca6758067228bd5b3109ce4e7d10` |
| `after-20261225-102608` | `4879b2f39f75a01542c4b1e6fdf871b81afd12db8f499ac4b4d6bd37bc598d97` |
| `after-windows-20261225-115153` | `f08e6c83d32a505cd33d743f4b37c25260ab0aa99326845f9c28259019606a8d` |
| `pollers-20261225-124611` | `c5f33da3ac34bdf775db48864c66e0340806b052b3580bd9ef0006cd84b348af` |
| `pollers-20261225-134615` | `ddf33079f7dd75e4187bdc125670754a9f0c3d61d8aa9c20a1cc1682932bd9a0` |
| `host-restore-20261225-144600` | `36960ccd0f20589c7a5661cfe782b2b38cf84cdd55c7ca4d0d5e4ef60ae220b2` |
| `host-restore-wsl2-20261225-175000` | `51aa30452cb64116e1a1d52044bbe2c63d4f46d52d53495b2db20df5e44a4325` |

上の 10 索引に対応する原本 56 ファイルと、#764 前の別校正 `calibration-5990a0ca` の 8 ファイルを再照合した。集計器の合成回帰 7/7、キャッシュ済みクラスでの保持・並行 claim・再開回帰 13/13 が通過した。JVM の選択は `DotPersistenceConcurrencyTest`、`DotSnapshotRetentionTest`、`DotResumeIntegrationTest` のみ。
