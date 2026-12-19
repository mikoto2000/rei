# Phase 9-B へ渡す合成環境と停止条件

[9-A](phase-09-a-inventory.md) の出力を [正式依頼書](../phase1-f/implementation-briefs/phase-09-b.md) に渡す。以下は試験設計。復元・移行の機構、writer 停止、実データの取得は今回行っていない。

## 作成規約

- [InventoryTest](../../../src/test/java/dev/mikoto2000/rei/subagent/inventory/InventoryTest.java) の storage（現行 S を正規作成して単一ファイルへ出力）、unresolved、history、seal と旧世代の小型 DDL は**診断用**。B の復元には、世代ごとの実コードから生成した新しい一時 root で完全なスキーマ、当時の trigger・接続、業務データを作る。user_version だけを書き換えたコピーを完全な旧環境にしない。
- 基本セットは [保全表](phase-09-a-storage.md) の S/C/M、W と独立領域、設定、保護、合成 Git。所有者 A と異なる B、同じ表示名の別 ID、同じ原資 X の登録 x1/x2、独立性未確認 Y を作る。固定した Clock、制御応答、偽資格だけを使う。資料と提案は架空の一件から始める。実ネットワーク・課金禁止。
- 世代、配備版、停止対象 writer、保持接続、排他、期待 owner・alias、受付キーと前後版、使用量の既知小計と不明件数、未確定外部数、履歴の順序と参照、対応 digest・ref/OID、保護と独立記録の対応を非公開の期待値にする。事前、各確定直後、復元、切戻し後の四点で比較。再配送の前後で追加発行、追加消費、二重受領がすべて 0 であること。秘密や本文は検証記録に転記しない。

## シナリオ

S の数字は schema。C/M は同時代の業務スキーマと実際の履歴版を記録する。表の合格条件と上記の共通条件を両方満たすこと。停止試験では保留が再起動後も残ることを合格条件とする。

| ID・旧環境 | 準備する世代と合成操作 | 保全・復元後に照合するもの | 停止点と未解決時の範囲 |
|---|---|---|---|
| 01 正常な旧領域 | S28〜30 と C/M、旧 /agent 履歴1件、未使用承認1件、停止済み子 | 旧 ID で元 owner が同じ履歴を読める。S31 経由後も既存起源、承認未消費 | 新規領域扱い、owner 不明で全設置 HOLD |
| 02 利用済み原資 | S30/31、X に LEGACY と W の legacy。x2 にも X を指定 | lane、旧要求と登録世代・既消費が不変。新管理経路から発行なし | 別名枠、片側だけの管理化で X 全体 HOLD |
| 03 外部結果不明 | S32〜35、claim 直後に中断し op 記録を残す。各 Journal に既知小計と欠損 | POSSIBLE、UNKNOWN、未確認外部、停止要求、観測部分を同じ Operation に保持。終端を捏造しない | 予約解放、課金ゼロ化、自動再送なら原資 HOLD |
| 04 旧独立形式 | S31/33 と旧 .storage 配置、W の旧印、payer ファイルなし。op を同数別 ID と入替え | 旧原本の全バイトと持主を保持。欠損と orphan が残る。不一致のまま再生成なし | 新旧 W の対応、支払主体不明で関連全経路 HOLD |
| 05 owner 不明 | S36 の旧決定だけ、対応する C 申請・元 principal が欠損 | 仮名から自動所有させない。後継 B の照会・発行・受領拒否 | 正規本人の証拠が揃うまで当該系列、原資も不明なら全 Plan |
| 06 R70 原資既知 | S36→37、旧 Grant の X に debit、失効、旧申請と UNKNOWN を与える | LEGACY_UNRESOLVED の lineage、alias、既消費、予約と X 拘束。不明の版を追加しない | 旧決定欠損・枠増加なら X HOLD。他原資の安全は別確認 |
| 07 R70 原資不明 | 旧 lineage に 0 または複数 scope の履歴。S37 と現行で比較 | `*` と全 Plan 保留。元の各 Attempt / activation / 失効・利用量を照合 | 一つに推定、保留解除、旧承認再発行なら全 Plan 停止 |
| 08 同名・別名 | .local-owners に削除済み v1 ID、旧同名定義、同じ X に世代更新、別用途・別名 Grant。Claude と Copilot の改名例 | R21 の旧手動拒否と旧照会、R34 の用途別と共通枠、R43/R55 の拘束を保持 | 別名による新枠、購読の API 化、保持記録破損で関係経路 HOLD |
| 09 保護欠損 | S29〜40 の snapshot、result_ref、親 child 記録を一つずつ欠損・同長差替え | 破損を検出し元 ID と不採用を維持。R103 の停止限定権限で実行は不可 | 受領・再取得・証跡の推測補完で root HOLD |
| 10 C/S/M 分離 | S36〜40。checkpoint step、Goal、DAG wave の確定ごとに C、S、M、親の独立領域の一つだけ旧版 | root、slot、receipt、owner・停止版と枝ごとの既知/不明、結果版を照合 | 同件数でも受領順・digest・停止記録が違えば全関係枝 HOLD |
| 11 旧 writer | S37→38、C2→C3（S38 共通）、S38→39、39→40。旧 Host・作成済 statement・再 open を残す | [Grant](../../../scripts/grant-writers.py)、[Scheduler](../../../scripts/schedule-writers.py)、[Dot](../../../scripts/dot-writers.py) と同じ拒否と正常 writer を対照。C のレビュー writer も確認 | 未停止、排他未証明、旧接続からの一件の変更でも当該設置 HOLD |
| 12 予定・Dot | C 発火確定、S member・submission・resume intent の直後に中断 | 元 due と generation、lease、投稿と親再開が一度。旧 POLL と HOST に二重配送なし | 再起動による新規発行権復活、受領食違いで予定・依頼 HOLD |
| 13 P/D | S40 と source-連番。P と D の途中で一方の終端・小計だけを戻す | 要求、固定応答、四認可、二操作、COVERAGE、現在像、独立 proof と保存済み曝露を保持 | 証拠不足なら専用原資全体 HOLD。実 Runtime 追加開示は無効 |
| 14 未受領 | C の旧レビューと同名 8-E rev、別評価、REVIEWABLE、未確認解消、提案を作る | finding の継続・再発・旧本文、Project 内の前後・提案 hash、提案 ID と未受領のままの状態を照合 | 旧受領の推定、異なる版への適用で系列・提案 HOLD |
| 15 未統合 | 旧仕様・直接要求、専用 Worktree、未追跡物、却下・受領済み未統合と C の複数 rev | 旧 receipt、業務の参照元、評価、基準、対象ファイル・保護・作業物、取消後の保全を照合 | 成果欠落、次版への判定流用なら対象 repo HOLD |
| 16 Git 境界 | 旧 .merge-claim と合成 bare 側の commit / merge claim、ref 更新前後と公開証跡の前後で中断 | 期待する両 ref、OID・object・到達性と履歴を照合。MERGED 行だけで公開扱いしない | 片側確定・予期しない移動は再 commit / merge せず repo HOLD |
| 17 復元点 | 旧・現行の StorageMigrationCoordinator のコピー、検証、適用、版確定境界で中断 | 各媒体と進捗・バックアップを同一の検証済み復元点から隔離複製へ。移行前後の内容差が意図した版差だけ | 世代欠損・全媒体の巻戻しを否定できない場合は全設置 HOLD |
| 18 切り戻し | 隔離複製で新たな消費・失効・停止・人間決定と未確定外部を記録した後に戻し方を検査 | 新たな拘束を含む整合複製が必要。受付済み ID の担当固定、旧 owner 照会、新規のみの復帰条件を記録 | 古い DB への上書きや発行権復活が必要なら復帰不可。共有 writer 全体 HOLD |

## B の出口とその先

B は運用者ごとの証明、復元時間、再試行限界、復旧不能範囲、履歴の正規解消候補と本人判断の不足を 9-C に渡す。B 開始には 9-A の独立 GO、main 統合、世代・対応表の承認、隔離した旧動作の再現と権限確認が必要。C の選択切替、D の旧新規受付停止・残件解消、E の処分準備は別審査。実データ処分には Release U4 の別承認が要る。
