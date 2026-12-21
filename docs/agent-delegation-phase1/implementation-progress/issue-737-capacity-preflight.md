# #737 保存容量の事前診断

停止済みの隔離試料を対象に、バックアップを新規作成し、独立した復元コピーを作って照合する計画を `scripts/perf737/capacity.py` で確認する。実装基点は GitHub の `main` **`f78a19fee6f4c558cf5a0fb8515bbe096de31e6d`**。この前段の判定対象は、指定した媒体と計画の容量。製品の移行・復元・運用判定には接続していない。

## 媒体と必要量

| 項目 | 計上方法 |
|---|---|
| S・C・M と副ファイル | DB 本体と、同じ場所にある `-wal`、`-shm`、`-journal` を個別計上。存在する項目は通常ファイルが必須。ディレクトリなどの異常を見つけたら `HOLD`。SQLite 接続やチェックポイントは行わない。 |
| 独立証跡と管理記録 | `witness` に独立 witness、`evidence` に所有・閉鎖記録などを指定。 |
| 保護資料、利用者成果、Git | `protected`、`artifacts`、`git` に別々のファイルやディレクトリを指定。DB 内に保存される資料は DB の容量に含まれる。Git の共通領域・オブジェクトと worktree を明示し、階層の重なりを避ける。 |
| 既存バックアップ・一時ファイル | `backup`、`temporary` に既存のファイルを指定。使用済みの容量は OS の空きに反映済み。 |
| 今後のコピー・一時領域 | `copy` は独立コピーを想定し、ファイル名ごとにコピー先の割当単位へ切り上げる。新規コピーのルートと、空ディレクトリを含む配下のディレクトリは、それぞれ `directory_bytes_per_entry` を割当単位に切り上げて計上する。`scratch` は同時に占有する一時領域の上限、`reserve` はディレクトリの計上とは別に必要なメタデータ・保留記録・見積もり誤差の余裕。各項目に `bytes` と新規ファイル・ディレクトリ数の上限 `inodes` を指定する。新規作成が発生しないと確認できる場合は `inodes: 0` を使える。 |

媒体合計は、見えているファイルだけの集計。同じボリュームの同一ファイル ID はボリューム内で一度だけ数え、カテゴリをまたぐ場合は各カテゴリの小計に出る。`file_names` は指定範囲のファイル名数、`unique_files` は重複を除いたファイル数、`logical_bytes` は後者の長さの合計。発見したディレクトリ数は `directories` に出る。`allocated_file_bytes` は OS のファイル割当ブロック統計が揃う場合だけ出る。Windows のこの実装では既存ファイルの割当量は `null`。ディレクトリやファイルシステムのメタデータ、reflink・圧縮・スナップショットの実占有はこの値から求められない。

空きはコピー先で実行主体が利用可能なバイト数。Windows は固定ドライブで `GetDiskFreeSpaceExW` の呼出者向け空きと `GetDiskFreeSpaceW` のクラスタサイズを使う。Windows のファイル ID は重複排除に使い、POSIX の inode 枠は `NOT_APPLICABLE` と表示する。NTFS のメタデータやファイル作成上の制約はこの照会では評価しない。Linux は `statvfs` の `f_bavail` と `f_frsize` でバイト数、`f_favail` で空き inode を照会する。コピーごとに新規のルートを1つ、配下にコピーするファイル名と観測したディレクトリを各1つ数える。必要な inode がある計画で、総 inode 数や空き inode が有効な値として取得できない場合は `HOLD`。同一ボリュームを複数の宛先から観測した場合は最小値を使う。工程ごとに、その時点まで残るコピーと、その工程で同時に増える一時領域を合計する。RAM はディスク容量と別に扱う。 [Linux statvfs](https://man7.org/linux/man-pages/man3/statvfs.3.html)

## 合成環境での使い方

診断・合成試験ともに Python 3.11 以上。対象を停止済みで他プロセスが変更しない私有ディレクトリに固定し、明示パスを持つ計画 JSON を標準入力で渡す。入力を公開ログに出さない。以下は Linux の例。Windows では同じ構造でローカル固定ドライブの絶対パスを指定する。コピーの `destination` には新規のコピーを作る既存の親ディレクトリを指定する。 [Python unittest](https://docs.python.org/3.11/library/unittest.html#unittest.TestCase.enterContext)

```json
{
  "databases": {"S": "/lab/source/S.db", "C": "/lab/source/C.db", "M": "/lab/source/M.db"},
  "media": {
    "witness": ["/lab/witness"], "evidence": ["/lab/closure"],
    "protected": [], "artifacts": ["/lab/patches"], "git": ["/lab/git-objects"],
    "backup": [], "temporary": []
  },
  "allocations": [
    {"kind": "copy", "categories": ["S", "C", "M", "witness", "evidence", "artifacts", "git"], "directory_bytes_per_entry": 8192, "destination": "/lab/backup", "from": "backup", "through": "verify"},
    {"kind": "copy", "categories": ["S", "C", "M", "witness", "evidence", "artifacts", "git"], "directory_bytes_per_entry": 8192, "destination": "/lab/restore", "from": "restore", "through": "verify"},
    {"kind": "scratch", "bytes": 4096, "inodes": 1, "destination": "/lab/restore", "from": "verify", "through": "verify"},
    {"kind": "reserve", "bytes": 16384, "inodes": 2, "destination": "/lab/backup", "from": "backup", "through": "verify"},
    {"kind": "reserve", "bytes": 16384, "inodes": 2, "destination": "/lab/restore", "from": "restore", "through": "verify"}
  ]
}
```

入力時にカテゴリをすべて指定する。S・C・M と1ファイル以上の独立 witness が必須。その他の媒体は存在しないと確認できた場合だけ空配列にする。両方のコピーに、既存容量だけを計上する `backup` と `temporary` を除く全観測カテゴリを指定する。副ファイルのカテゴリは例えば `S_wal`。バックアップは `backup` から、復元コピーは `restore` から開始し、双方を `verify` 終了まで保持する。媒体やコピーの欠落、短い保持期間、観測できていないカテゴリのコピー指定は `HOLD`。既存バックアップだけを使う復元計画は、この前段の対応範囲外。製品の閉鎖済みコピー要件は [custody.py](../../../scripts/rehearsal/custody.py) に従う。

`directory_bytes_per_entry` は、コピー先と同じファイルシステム・名前や項目数を含む同等の配置を根拠にした、ディレクトリ1個あたりの計画上限を指定する。診断器はこれを独立に実測しない。値に根拠がない場合は省略して `DIRECTORY_BUDGET_UNCONFIRMED` とする。コピー先の割当単位、または観測したコピー元ディレクトリの論理長・割当量を下回る値は `DIRECTORY_BUDGET_TOO_SMALL`。各コピーについて、同じ `destination` に正の `reserve.bytes` がコピーの開始から照合終了まで必要。途切れる工程は `RESERVE_MISSING`。どの条件でも必要量は未確認となり `HOLD` を返す。上例の数値は説明値。作業固有の中間ファイル・追加ディレクトリや保留記録は実際の計画に合わせて計上する。

```powershell
Get-Content -Raw -LiteralPath plan.json | python -B scripts/perf737/capacity.py
python -B scripts/perf737/test_capacity.py
```

```sh
python3 -B scripts/perf737/capacity.py < plan.json
python3 -B scripts/perf737/test_capacity.py
```

終了 0 の `CAPACITY_OK` は、観測と宣言値に基づく計画上の見積もりが照会時の空きに収まったことを示す。実機での書き込み成功や空きの確保を保証するには、対象のファイルシステムでの測定と別途の運用判断が必要。終了 2 の `HOLD` では、計画全体の固定理由か、工程と匿名ボリュームごとに必要・可用・不足・残余の値と固定理由を返す。`components_bytes.directories` にコピーのディレクトリ占有、`components_bytes.reserve` に余裕を表示する。残余は可用量から必要量を引いた正の分。不足時は残余が0になり、同値では双方が0になる。観測できない数値は `null`。相対パスなどの不正な宛先は `INVALID_DESTINATION`、存在やアクセスを確認できない宛先は `DESTINATION_UNAVAILABLE`、非対応環境は `DESTINATION_FILESYSTEM_UNSUPPORTED`。バイトと inode の同時不足は `reasons` に両方出る。各ボリュームの最大必要量を確認し、欠落や不足を解消できるまで作業を保留する。承認済みの別領域に変更するか、作業を延期する。再試行前に対象の停止、既存確定点、媒体、最新の空きを確認する。製品で処理中に容量不足になった場合の保全と再試行は別途検証する。

## 根拠と残作業

- #716 の原本では 10万 Operation の閉鎖済みバックアップが約 **89.59 MiB**、20万では約 **178.91 MiB**。20万で元媒体と独立バックアップ・隔離コピーを各1組置いた場合の論理小計は約 **536.73 MiB**。元媒体が同じボリュームに既に存在するなら追加コピー2組の小計は約 **357.82 MiB**。いずれも運用時の空き推奨値には使わない。原本の実測対象は `1f0d0e266530c2bbe6f1e108fe84c2f8fef60277`。100 Operation ごとに未受領本文2 KiB、未統合 patch 4 KiB、proof 64 Bを増やす固定分布。同件数でも成果や独立証跡の構成が異なれば保存量は変わる。 [#716 測定結果](https://github.com/mikoto2000/rei/blob/51699194a494405a2e33fc7e0019d297f6f54ca7/docs/agent-delegation-phase1/implementation-progress/issue-716-performance-results.md) · [#716 復元結果](https://github.com/mikoto2000/rei/blob/51699194a494405a2e33fc7e0019d297f6f54ca7/docs/agent-delegation-phase1/implementation-progress/issue-716-recovery-results.md) · [OS 別 JSON 原本](https://github.com/mikoto2000/rei/tree/51699194a494405a2e33fc7e0019d297f6f54ca7/docs/agent-delegation-phase1/implementation-progress/issue-716)
- #742 の `custody.files()` は全媒体を走査し、`duplicate()` は隔離コピーを作る。製品の `StorageBackup.copy()` の「入力3倍＋64 MiB」は製品移行の事前判定。この前段はどちらの経路も呼ばず、工程の追加占有を別に見積もる。 [#742](https://github.com/mikoto2000/rei/pull/742) · [StorageBackup](../../../src/main/java/dev/mikoto2000/rei/storage/StorageBackup.java#L105)
- 合成試験はケースを直列実行し、一時領域64 MiB以下、各 OS 全体5分以内。S/C/M は各1行・4 KiBページの停止済み SQLite から始める。対照は S に8行追加する場合と、DBを固定して未受領本文・未統合成果相当を増やす場合。witness の記載漏れの再現では S/C/M を512 Bページで作り直す。1,024 B単位でコピー本体に **8,192 B**、新規ルート2個と必須余裕に **4,096 B**、合計 **12,288 B** を計上する。witness を外すと容量照会の前に `COPY_MEDIA_MISSING`。Linux の inode 枯渇は空きバイト **102,400 B**、空き inode **0** の固定応答で再現する。DB または各副ファイルの位置に置いたディレクトリは `DB_MEDIA_NOT_REGULAR`。ルートと配下2個ずつのディレクトリがある対照は、コピー2つの保持時にディレクトリだけで **24,576 B** を計上する。
- 今回の Windows のネイティブ照会は同一ボリューム、別ボリュームと異なる割当単位は固定応答で検証する。Windows の実ハードリンク作成が拒否された場合はその統合ケースを保留し、ファイル ID の固定試験を実行する。製品での所有権リンク・NTFS の条件は既存のまま。WSL2 を用いる場合は、許可済みの既存ディストリビューション、Linux 側 ext4 と Windows 側仮想ディスク格納領域の空きを確認してから試験する。 [既知の Windows / WSL2 制約](phase-09-a-inventory-smoke.md#各-os-で診断を一回だけ行う予備試行)
- 規模別の推定誤差、実運用の余裕、20万件以上の再測定、両 OS 同条件比較、製品復元中の `ENOSPC` と契約・保全、正式18シナリオ、全体回帰と独立レビューは未確認。#722 の製品診断の各 DB 64 MiB、witness 4,096件、SQLite の10,000命令ごと最大4,000回の上限は既存のまま。本スクリプトも各 DB 64 MiBを超えると `HOLD` とし、witness 内容と SQLite は開かない。実環境有効化は `NOT READY`、旧経路撤去は `HOLD`。 [#722](https://github.com/mikoto2000/rei/issues/722) · [Phase 9-C の開始条件](../phase1-f/implementation-briefs/phase-09-c.md)
