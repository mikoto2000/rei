# #737 保存容量の事前診断

停止済みの隔離試料を対象に、媒体の占有と、バックアップ・隔離復元・照合で増える容量を `scripts/perf737/capacity.py` で確認する。実装基点は GitHub の `main` **`f78a19fee6f4c558cf5a0fb8515bbe096de31e6d`**。この前段の判定対象は、入力した作業計画の容量だけ。製品の移行・復元・運用判定には接続していない。

## 媒体と必要量

| 項目 | 計上方法 |
|---|---|
| S・C・M と副ファイル | DB 本体と、同じ場所にある `-wal`、`-shm`、`-journal` を個別計上。SQLite 接続やチェックポイントを行わない。副ファイルを目録に載せても復元入力の適格性は変わらない。 |
| 独立証跡と管理記録 | `witness` に独立 witness、`evidence` に所有・閉鎖記録などを指定。 |
| 保護資料、利用者成果、Git | `protected`、`artifacts`、`git` に別々のファイルやディレクトリを指定。DB 内に保存される資料は DB の容量に含まれる。Git の共通領域・オブジェクトと worktree を明示し、階層の重なりを避ける。 |
| 既存バックアップ・一時ファイル | `backup`、`temporary` に既存のファイルを指定。使用済みの容量は OS の空きに反映済み。 |
| 今後のコピー・一時領域 | `copy` は普通の独立コピーを想定し、コピー先の割当単位でファイル名ごとに切り上げる。`scratch` は同時に占有する一時領域の上限、`reserve` はメタデータ・保留記録・見積もり誤差のための余裕。パスごとの小さいファイルの端数も含めて入力する。 |

媒体合計は、見えているファイルだけの集計。同じボリュームの同一ファイル ID はボリューム内で一度だけ数え、カテゴリをまたぐ場合は各カテゴリの小計に出る。`file_names` は指定範囲のファイル名数、`unique_files` は重複を除いたファイル数、`logical_bytes` は後者の長さの合計。`allocated_file_bytes` は OS のファイル割当ブロック統計が揃う場合だけ出る。Windows のこの実装では既存ファイルの割当量は `null`。ディレクトリ、ファイルシステムのメタデータ、reflink や圧縮の共有ブロック、スナップショットの実占有はこの値から求められない。

空きはコピー先で実行主体が利用可能なバイト数。Windows は固定ドライブで `GetDiskFreeSpaceExW` の呼出者向け空きと `GetDiskFreeSpaceW` のクラスタサイズ、Linux は `statvfs` の `f_bavail` と `f_frsize` を使う。同一ボリュームを複数の宛先から観測した場合は最小値を使う。工程ごとに、その時点まで残るバックアップや復元コピーと、その工程で同時に増える一時領域を合計する。RAM はこのディスク見積もりの外で計測する。

## 合成環境での使い方

Python 3.10 以上。対象を停止済みで他プロセスが変更しない私有ディレクトリに固定し、明示パスを持つ計画 JSON を標準入力で渡す。入力を公開ログに出さない。以下は Linux の例。Windows では同じ構造でローカル固定ドライブの絶対パスを指定する。コピー先には既存のディレクトリを使う。

```json
{
  "databases": {"S": "/lab/source/S.db", "C": "/lab/source/C.db", "M": "/lab/source/M.db"},
  "media": {
    "witness": ["/lab/witness"], "evidence": ["/lab/closure"],
    "protected": [], "artifacts": ["/lab/patches"], "git": ["/lab/git-objects"],
    "backup": [], "temporary": []
  },
  "allocations": [
    {"kind": "copy", "categories": ["S", "C", "M", "witness", "evidence", "artifacts", "git"], "destination": "/lab/backup", "from": "backup", "through": "verify"},
    {"kind": "copy", "categories": ["S", "C", "M", "witness", "evidence", "artifacts", "git"], "destination": "/lab/restore", "from": "restore", "through": "verify"},
    {"kind": "scratch", "bytes": 4096, "destination": "/lab/restore", "from": "verify", "through": "verify"},
    {"kind": "reserve", "bytes": 16384, "destination": "/lab/backup", "from": "backup", "through": "verify"},
    {"kind": "reserve", "bytes": 16384, "destination": "/lab/restore", "from": "restore", "through": "verify"}
  ]
}
```

入力時にカテゴリをすべて指定し、対象が明示的に存在しないカテゴリには空配列を指定する。コピーのカテゴリと寿命は実施する作業に合わせる。副ファイルのカテゴリは例えば `S_wal`。既存バックアップからコピーする計画は、対象世代だけを `backup` に指定し、そのカテゴリをコピー元にする。上例の余裕は小型試料の説明値。WAL を含むコピー、複数世代を同時に保持する場合、別ファイルを使う照合にはそれぞれの見積もりが必要になる。製品の閉鎖済みコピー要件は [custody.py](../../../scripts/rehearsal/custody.py) に従う。

```powershell
Get-Content -Raw -LiteralPath plan.json | python -B scripts/perf737/capacity.py
python -B scripts/perf737/test_capacity.py
```

```sh
python3 -B scripts/perf737/capacity.py < plan.json
python3 -B scripts/perf737/test_capacity.py
```

終了 0 の `CAPACITY_OK` は指定した計画の概算が照会時の空きに収まったことを示す。照会による予約はない。終了 2 の `HOLD` では、計画全体の固定理由か、工程と匿名ボリューム、必要量・可用量・不足量および固定理由を返す。観測できない数値は `null`。各ボリュームの最も大きい必要量を確認し、欠落や不足を解消できるまで作業を保留する。承認済みの別領域に変更するか、作業を延期する。再試行前に対象の停止、既存確定点、媒体、最新の空きを確認する。製品で処理中に容量不足になった場合の保全と再試行は別途検証する。

## 根拠と残作業

- #716 の原本では 10万 Operation の閉鎖済みバックアップが約 **89.59 MiB**、20万では約 **178.91 MiB**。20万で元媒体と独立バックアップ・隔離コピーを各1組置いた場合の論理小計は約 **536.73 MiB**。元媒体が同じボリュームに既に存在するなら追加コピー2組の小計は約 **357.82 MiB**。いずれも運用時の空き推奨値には使わない。原本の実測対象は `1f0d0e266530c2bbe6f1e108fe84c2f8fef60277`。100 Operation ごとに未受領本文2 KiB、未統合 patch 4 KiB、proof 64 Bを増やす固定分布。同件数でも成果や独立証跡の構成が異なれば保存量は変わる。 [#716 測定結果](https://github.com/mikoto2000/rei/blob/51699194a494405a2e33fc7e0019d297f6f54ca7/docs/agent-delegation-phase1/implementation-progress/issue-716-performance-results.md) · [#716 復元結果](https://github.com/mikoto2000/rei/blob/51699194a494405a2e33fc7e0019d297f6f54ca7/docs/agent-delegation-phase1/implementation-progress/issue-716-recovery-results.md) · [OS 別 JSON 原本](https://github.com/mikoto2000/rei/tree/51699194a494405a2e33fc7e0019d297f6f54ca7/docs/agent-delegation-phase1/implementation-progress/issue-716)
- #742 の `custody.files()` は全媒体を走査し、`duplicate()` は隔離コピーを作る。製品の `StorageBackup.copy()` の「入力3倍＋64 MiB」は製品移行の事前判定。この前段はどちらの経路も呼ばず、工程の追加占有を別に見積もる。 [#742](https://github.com/mikoto2000/rei/pull/742) · [StorageBackup](../../../src/main/java/dev/mikoto2000/rei/storage/StorageBackup.java#L105)
- 合成試験はケースを直列実行し、一時領域64 MiB以下、各 OS 全体5分以内。S/C/M は各1行・4 KiBページの停止済み SQLite から始める。対照は S に8行追加する場合と、DBを固定して未受領本文・未統合成果相当を増やす場合。副ファイルは長さだけを持つ合成ファイル。境界の不足は空き照会の差し替えで再現する。
- 今回の Windows のネイティブ照会は同一ボリューム、別ボリュームと異なる割当単位は固定応答で検証する。Windows の実ハードリンク作成が拒否された場合はその統合ケースを保留し、ファイル ID の固定試験を実行する。製品での所有権リンク・NTFS の条件は既存のまま。WSL2 を用いる場合は、許可済みの既存ディストリビューション、Linux 側 ext4 と Windows 側仮想ディスク格納領域の空きを確認してから試験する。 [既知の Windows / WSL2 制約](phase-09-a-inventory-smoke.md#各-os-で診断を一回だけ行う予備試行)
- 規模別の推定誤差、実運用の余裕、20万件以上の再測定、両 OS 同条件比較、製品復元中の `ENOSPC` と契約・保全、正式18シナリオ、全体回帰と独立レビューは未確認。#722 の製品診断の各 DB 64 MiB、witness 4,096件、SQLite の10,000命令ごと最大4,000回の上限は既存のまま。本スクリプトも各 DB 64 MiBを超えると `HOLD` とし、witness 内容と SQLite は開かない。実環境有効化は `NOT READY`、旧経路撤去は `HOLD`。 [#722](https://github.com/mikoto2000/rei/issues/722) · [Phase 9-C の開始条件](../phase1-f/implementation-briefs/phase-09-c.md)
