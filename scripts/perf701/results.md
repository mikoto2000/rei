# #701 Scheduler の合成検証結果

2026年12月25日（JST）時点。完走した合成試行を記録し、残りの性能計測は見送った。試験器と再現手順は [README](README.md) にある。

## 条件

- 旧測定は製品基点 `d7157ae1`、計測器 `f04dae317`。更新後は `5c3e53ab` の製品ソースと Maven 設定が一致する `44eff33f` の既存製品クラスと同じ計測器を使用した。
- Windows x64 は NTFS と OpenJDK 25、WSL2 x64 は native ext4 と OpenJDK 25.0.5.1。SQLite JDBC は両環境とも 3.54.1.0。同じ物理ホスト上で時間枠を分けた。
- 反復試行は予定1件、直列、追加履歴0件、人工待ち設定0 ms。C と S は別の SQLite ファイル。各試行は専用の合成 Project、Session、台帳、独立証跡を使った。Plan の通信先は `127.0.0.1` の Fake に固定した。
- 更新後の WSL2 試行は、45秒以上の安定負荷を確認してから起動した。実行枠は30分、追加保存1 GiB、空き20 GiB以上。表の値は各1試行で、JVM 起動から終了までの経過時間。

## 完走した試行

| 製品・環境 | セル | 詳細計装 | JVM経過 |
| --- | --- | --- | ---: |
| 旧・Windows NTFS | Local 10発火 | なし | 105.812秒 |
| 旧・Windows NTFS | Local 10発火 | あり | 109.906秒 |
| 旧・WSL2 ext4 | Local 10発火 | なし | 31.645秒 |
| 旧・WSL2 ext4 | Local 10発火 | あり | 30.472秒 |
| 旧・WSL2 ext4 | Local 50発火 | なし | 522.049秒 |
| 更新後・WSL2 ext4 | Local 10発火 | なし | 30.569秒 |
| 更新後・WSL2 ext4 | Local 10発火 | あり | 31.540秒 |
| 更新後・WSL2 ext4 | Local 50発火 | なし | 532.679秒 |
| 更新後・WSL2 ext4 | Fake Plan HTTP 10発火 | あり | 34.721秒 |
| 更新後・WSL2 ext4 | 同一 Session 管理2件＋別 Session 通常1件 | なし | 6.192秒 |

Local 反復の C 完了・S 採用・独立 `.schedule` 証跡は発火数と一致し、Operation・debit は各0件だった。更新後の非計装で worker 初回・最終回は10発火で1.319秒・4.358秒、50発火で1.259秒・19.760秒。WSL2 の旧・更新後 Local 10 詳細はいずれも87,225イベント、欠落0件だった。

Fake Plan は C 完了・S 採用・独立証跡が各10件で、試行前からの合成 Operation と debit の増分は各10件。詳細イベントは102,188件、欠落0件だった。worker 初回・最終回は1.322秒・4.008秒。Fake が要求を読み終えてから応答本文を書き終えるまでの区間は1.216 ms・0.646 msだった。

同時到来では、同一 Session の管理2件を処理した後、仮想時刻で1 ms後に到来した別 Session の通常タイマーが完了した。管理側は C 完了・S 採用・独立証跡が各2件、Operation・debit は各0件。3件の処理と証跡書き出しは2.158秒、通常タイマーの claim 遅延は2.143秒だった。

## 統合時の軽量検証

既存の製品クラスを使って統合候補の試験ソースを部分コンパイルし、S の片側復元、送信後停止、Grant 失効、停止後の遅延会計の合成契約回帰4件が成功した。集計器の単体テスト11件も成功した。性能の再計測は見送った。

詳細計装と固定遅延の計時行を `probe-counts.txt` と照合し、欠落や同じ試行の重複を集計前に拒否する。詳細計装の有無は JDBC などの計装行で判定する。Local と Fake Plan HTTP の固定遅延は、詳細計装の有無を切り替えた合成データで集計を確認した。完走原本10件の再集計では修正前と全項目が一致し、完走原本と起動前停止記録の SHA-256 計11件も照合した。

計測専用の3入口を `SchedulerMeasurement` に分離した。対象2クラスの通常の JUnit 検出では、この3入口を除く60メソッドが一致し、3入口はメソッドの明示指定で検出できた。Windows CI の集約器を使った合成XML検証では、既存の許可済み skip 13件を受理し、旧入口に由来する未許可の skip 3件をそれぞれ拒否した。

## 未測定と解釈の範囲

更新後の管理2件を別 Session に分ける対照は、Windows 側の負荷ゲートにより JVM 起動前に停止した。Local 50の詳細計装、100発火、大規模な同時到来、共有 SQLite、履歴の大規模 seed、HTTP クライアント送信から初回応答までの時間も未測定。表は選択したセルの完走結果であり、包括的な性能基準、回帰判定、計装コスト、OS 間の優劣、Session 間の公平性を判断できる反復数や条件を備えていない。

## 原本の照合

原本は専用 worktree の外にある作業者のローカル証跡領域に保管し、WSL2 の原本も native ext4 上の同名ディレクトリに保全した。次の識別子と SHA-256 で照合できる。公開する資料は合成集計と照合情報に限る。

| 保全ディレクトリ識別子 | 照合ファイル | SHA-256 |
| --- | --- | --- |
| `perf701-windows-local10-window03` | `sample-001/result.json` | `7858c9028b075fcc2848eb76d82a62d66b50feba879af5a244b4a9fec7c276a4` |
| `perf701-windows-local10-detailed-window01` | `sample-001/result.json` | `671142a904e148ec83d6a9ec2c3464797123d87c994884268fd6ec07ee55dbc6` |
| `perf701-wsl2-local10-window03` | `raw-evidence.tar.gz` | `1826d60bd55569ce13db30d11ecc289ee4b6086e0824e2300e24d2cdb6367c33` |
| `perf701-wsl2-local10-detailed-window01` | `raw-evidence.tar.gz` | `eac4a1602bd66406919623dd5e6e7c5717c0de451318d9c52e5c6507b2dd756d` |
| `perf701-wsl2-local50-window02` | `raw-evidence.tar.gz` | `89cd46d505f22744ed0be31091f838dc6f491d822f4bde61eb4c757f100d9e5e` |
| `perf701-wsl2-main5c3-local10-window02` | `raw-evidence.tar.gz` | `bcb3462a3fbc97b845862832c5d83f95a723b761afcc1bfb4ffbd4b593fc841a` |
| `perf701-wsl2-main5c3-local10-detailed-window01` | `raw-evidence.tar.gz` | `fb81edd6ed0f004d143a4a6882ced786c44438ce5d351bf4f05a7cd9378bafa6` |
| `perf701-wsl2-main5c3-local50-window01` | `raw-evidence.tar.gz` | `8d24a9da76701bfe9c2b2af734947b9d4d7cf285283345a873be2ec0f7339c2f` |
| `perf701-wsl2-main5c3-plan10-detailed-window01` | `raw-evidence.tar.gz` | `d2d4591e8587610624ce016f3e4b9414ea2c0a70dead846af9e3ddf5702b60f2` |
| `perf701-wsl2-main5c3-wave-same2-window01` | `raw-evidence.tar.gz` | `8a18e29ffcdff48b2e6fc6c23df9c04b01f3e74bf2bdd63da2f3061348fbf54d` |
| `perf701-wsl2-main5c3-wave-separate2-window01` | `preflight-audit.json` | `e7b0a707e02727f7d9909e2be019efab24332f0e7e4f3d14432877a0c3881d6d` |
