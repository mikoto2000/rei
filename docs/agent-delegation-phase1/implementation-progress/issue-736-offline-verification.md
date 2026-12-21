# #736 媒体走査の逐次読み取り

`custody.files()` は、非空ファイルごとに最大 256 KiB のバッファを再利用し、EOF までの全バイトを SHA-256 に渡す。空のロックファイルは開かずにハッシュを求める。走査の位置と回数、リンク・副ファイルの検査、SQLite の整合性と全列・全行照合、最新の独立証跡と閉鎖証明の確認を維持する。

## 再現

候補のルートで Python 3.11 以上を使う。`peer.py` の読込みに既存の `JAVA_HOME` 設定を使う。試験と計測は一時ディレクトリ内に固定試料を作成し、終了時に削除する。Java プロセスの起動は不要。基準測定には `9f7e050ae7c754f00062ce538979651276ac6c87` のクリーンなチェックアウトを `../rei-base` に用意し、同じ一時ボリュームで順に実行する。

```text
python -B -m unittest discover -s scripts -p test_rehearsal_custody_offline.py -v
python -B -m unittest discover -s scripts/rehearsal -p test_manifest.py -v
python -B scripts/perf716/scan736.py ../rei-base
python -B scripts/perf716/scan736.py .
```

## 合成試験結果

Windows x64 10.0.26100、NTFS、Python 3.12.10、SQLite 3.49.1。固定パターンの6ファイルを使い、総論理サイズは 9,175,042 B。最大の1ファイルは 8 MiB + 1 B。各版で初回1回と後続4回を逐次実行し、時間と Python 割り当てピークは別々の走査で記録した。OS キャッシュは消去していない。

| 媒体走査 | 基準 | 候補 |
|---|---:|---:|
| 初回 | 27.57 ms | 26.83 ms |
| 後続4回の範囲 | 9.20–10.14 ms | 7.50–9.55 ms |
| Python 割り当てピークの最大 | 8,401,487 B | 275,821 B |

全走査のサイズ・ハッシュ・空ディレクトリは期待値と一致した。合成回帰4件では空ロックとチャンク境界、S/C/M の SQLite コピーと行の多重度、最新記録、旧点・閉鎖証明なし・欠損・同長改変・独立記録消失・副ファイル等の拒否を確認した。集計契約6件も通過した。その他のローカル検査は Responses のオフライン事前検証10件、アクティビティ履歴修復6件、テスト報告と分割の検査2本が通過した。

| 判定 | 今回確認した範囲 |
|---|---|
| 内容保全 | 合成オフラインコピーで一致 |
| 業務証拠 | `UNVERIFIED` |
| 隔離復元 | `HOLD` |
| 実行可否 | `HOLD` |

上表のメモリは `tracemalloc` の観測値。プロセス木、SQLite ネイティブ領域、JVM、Git のピークは未計測。製品経路の整合点発行、隔離復元、復元後診断・再照会、正式18シナリオ、1千〜20万件の両 OS 同条件比較は今回の取り込みでは未確認。#730 の保存証拠は当時の SHA の履歴として参照する。実環境有効化は `NOT READY`、旧経路撤去は `HOLD`。 [#736](https://github.com/mikoto2000/rei/issues/736) · [#730 の当時の再検証](https://github.com/mikoto2000/rei/blob/b778f1a1ddc722a2e990fb3f43e788ac4c14f158/docs/agent-delegation-phase1/implementation-progress/review-r118-r122-verification.md)
