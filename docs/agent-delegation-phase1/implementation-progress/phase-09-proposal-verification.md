# 一件置換補足検証の記録

[開始判定](phase-09-c-readiness-reassessment.md) · [B01〜B09](phase-09-proposal-scenarios.md) · [保全境界](phase-09-proposal-recovery.md)

## 統合と対象の固定

2026-12-23 JST。origin を prune 付きで取得。基点 `67724bd668c63e85222e281de6a637eb3885cf10`、承認済み `6250d2ffa3efe29e66e43d6fb250f824739b2c07` と `9d945a377728f4f476e7f22f92aa6b91b2b3fea5` の2件、文書6ファイル・329行追加。提出 HEAD とリモート、[独立 GO](phase-09-c-readiness-verification.md)、82相対参照（見出し1）、表130行、差分検査を照合。追加の main 差分なし。

[PR #755](https://github.com/mikoto2000/rei/pull/755) を同じ HEAD で通常マージ。親は上記基点、提出 HEAD の順。マージ後 origin/main `a4184a42c7fdbae61e49f7f916619bbbf1256de5` の tree は提出 HEAD と同じ `e8330cf661a5a87a1257afbc947439d298137174`。承認済み成果を保全した。

|段階|Java 5|静的 1|Client 3|結果|
|---|---|---|---|---|
|PR|[51317851171](https://github.com/mikoto2000/rei/actions/runs/51317851171)|[51317851093](https://github.com/mikoto2000/rei/actions/runs/51317851093)|[51317851131](https://github.com/mikoto2000/rei/actions/runs/51317851131)|9/9 成功|
|main|[51321859856](https://github.com/mikoto2000/rei/actions/runs/51321859856)|[51321860043](https://github.com/mikoto2000/rei/actions/runs/51321860043)|[51321859788](https://github.com/mikoto2000/rei/actions/runs/51321859788)|9/9 成功|

失敗・タイムアウト・再実行なし。main 成功後に専用 worktree と `codex/agent-delegation-phase9-proposal-rehearsal` を作成した。作業Ⅱの新規検証コードは `e050f574dbfc4e4f894274f364491dc988279cb5`。製品、テスト本体、設定、schema、9-B 原本に差分なし。以降の記録更新では検証対象のコードを変更しない。

## 再現手順

検証コードの SHA をクリーンに取得した **空の target の専用作業コピー** で実行。JDK 25、Git、Python 3.12、Maven の取得済み依存、Ubuntu-24.04 の WSL2 に JDK 25 と Python 3.12 を用意。Windows は core.autocrlf=input。生成物は使い回さない。検証資材と出力は試験用、既存設置を指定しない。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHONUTF8='1'
.\mvnw.cmd -o -Pfull test-compile dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt'
.\mvnw.cmd -o -Pfull '-Dtest=ExternalReviewHistoryTest,ExternalFixProposalTest,TextChangeSetTest,TextChangeSetToolTest,ReviewIdentityTest,ImplementationWorkflowTest,PlanShellExecutionTest#fixedReview+acceptedReviewProceedsToIndependentImplementationAndMerge+stoppingReviewFencesItsApprovedImplementation,InventoryTest' test
$env:TMP=(Resolve-Path target).Path
$env:TEMP=$env:TMP
python -B scripts/proposal/prepare.py
$sha=git rev-parse HEAD
$pin,$zip=(python -B scripts/proposal/proof.py bundle $sha) -split ' '
python -B scripts/proposal/proof.py run $pin $sha
wsl.exe -d Ubuntu-24.04 -- /usr/bin/python3 -B scripts/proposal/proof.py linux $pin $sha $zip
python -B scripts/proposal/proof.py audit $pin $sha
```

各行で exit 0 を要求し、失敗時は先に原因を確認する。実測は test-compile 完了後、関連 Surefire 回帰と補足 JVM は独立領域で並行。後者のクラス・依存・スクリプトは実行前後で同一を要求した。[prepare](../../../scripts/proposal/prepare.py) は既存 Shell 試験の試験用コピーで設置前のパスだけを S/C 配置と作成済み合成 Git に合わせ、既存検査を保持。[検証用 JVM](../../../scripts/proposal/ProposalPeer.java) の classpath でのみ先頭に置く。既存試験コピーとは別に新規 Java を javac 25 `-Werror -Xlint:all,-processing,-path,-classfile`、新規 Python を AST 検査。[proof](../../../scripts/proposal/proof.py) が各スクリプトと Git 原本のバイト一致、版・依存327件・三つのコンパイル出力目録を固定。WSL2 は ZIP の SHA-256 を検査して Linux の /tmp に展開し、プロセス・作業領域も Linux 側とした。異なる仮想環境で同じ UUID を期待しない。

## 証拠と限界

[manifest](phase-09-proposal-evidence/proposal-lock.json) は `bb7dba6bceabe08d0bdd98e3bf2bfb8f3b995d01addd850adc4e0fc94dd51e9d`、転送 ZIP は `5e6380e2f19553c39f2bb5c8b6e8b89c81c140839476dd901ba975f9d0b21335`。旧版の19出力を要求する 9-B 全体判定器の成功を名乗らない。既存の fingerprint、identity、inventory と独立した対象リストを使う。バッチ・環境・SHA・pin・各記録・件数・順序・完了 checksum を照合し、2環境で4 UUID を要求。時刻、事例別の結果、照合値を JSON に保全した。実行後に一時 DB を配布しないため、第三者が行単位で追試するには新規に実行する。起点が同じでも新しい試行は新しい batch になる。署名や実配備の監督証明を提供しない。

最終 batch `af24547ec9134efc9a16d8e059cf252a`。記録ファイルは [Windows](phase-09-proposal-evidence/proposal-Windows.json)（SHA-256 `93e745e366d1b72eea2fe6cd7c29cce8747a9274f482173db8f937756048a50a`）と [Linux](phase-09-proposal-evidence/proposal-Linux.json)（`6f0b88dc61e40330d98e30b521e5312cfc04f1c34c39b9a38f6be01b3f2e3390`）。Windows 11 AMD64 / Java 25 / Python 3.12.10 / SQLite 3.49.1、WSL2 Linux x86_64 / Java 25.0.5.1 / Python 3.12.3 / SQLite 3.45.1。SQLite は Python 側。時刻は JSON で UTC。

## 実行した検査

- Windows の関連回帰は Maven BUILD SUCCESS。176件成功、失敗・エラー・Skip 0。旧レビュー10・提案5、TextChangeSet 10・Tool 2、ReviewIdentity 9、ImplementationWorkflow 47、PlanShellExecution の固定レビュー・隔離実装境界64、Inventory 29。製品と既存試験が同一のため検証用コードと独立の Maven 実行を再利用。
- 両 OS それぞれ 9-B 関連12件成功、失敗・エラー・Skip 0。元位置復元1、manifest 6、offline 保全4、証拠の意味不一致1。S43 の生成・再照会・排他・障害・復元と16条件の保存試験は追加の実プロセス試験で、上の件数には含めない。異常の正常拒否・経路差の再現を合格とした。B01〜09 の業務判定は[実測表](phase-09-proposal-scenarios.md)。
- 補足 audit は両結果を照合。追加で一時メモリの Windows 記録を一項目ずつ変更し、1件欠落、重複、異なる batch、異なる SHA、復旧目録差異、上限条件欠落、checksum 破損の7条件を全て拒否。最後以外は checksum を再計算した。未署名の任意の捏造に対する耐性を主張しない。
- 全体回帰、軽量 CLI、静的品質は上の main CI を再利用。追加した検証資材には原本・構文・コンパイル・実行・結果検査を実施。新規 Skip、判定閾値変更なし。全旧世代、全47構成、全性能負荷、Native 実バイナリ、実設置・実 Runtime・実認証の試験は実施していない。

## 初回と再実行・自己レビュー

- 初期コンパイルで package 可視の所有検査を参照できず、同一 package の [試験用確認](../../../scripts/proposal/OwnerProof.java) に分離。既存 Shell テスト複製に厳格な lint を掛けると既存の未使用リソース警告が出るため、既存コピーは通常の javac、新規 Java には上記の厳格検査を適用。既存 Maven ゲートに変更なし。
- 元位置の再開を MATCHED とする試験期待が誤り。現行 profile を有効化していないので HELD かつ詳細なしを要求し、保護内容を別の読取で検査した。表の比較では review_findings が view で KeyError。実表全行の照合を残し view の内容を別途 digest で検査した。
- 初回の両 OS 組（6a63a8087、記録 ff7487fe0）で成立後、新規スクリプト末尾の混在改行を検出。LF に統一し Git blob と全資材を照合するよう改修。改行正規化直後の dirty 判定で bundle が停止。Git 差分ゼロを確認して index を更新し再作成。3ファイルとも最終組で置換した。途中の結果を成功数に合算していない。
- 自己レビューで、レビューの本人受領と提案採用、別配置での照合と実行、相互に異なる二 UUID の再提示、上限で残る行、無権限時の停止、閉鎖証明を区別して再確認。B05 と B08 は正しい拒否が得られても到達範囲は一部。業務同等性を拡張しない。前回 GO は今回の補足の承認に転用しない。

## 判定の内訳

|対象|判定|適用範囲|
|---|---|---|
|作業Ⅰ・CI|PASS|承認済みツリーの一致と PR / main の全ジョブ|
|B01〜04・06〜07|PASS|合成の正規生成・比較・隔離復元・再提示・保存境界|
|B05・B08|PARTIAL|監督下の排他と停止後の証拠保全まで。配備した全 writer の排除、復帰先での発行権は未証明|
|B09|NOT_READY|別の切替対象なし|
|内容保全、保存内容、業務|PRESERVED / EQUIVALENT / PARTIAL|一件置換の内容と業務前提を分離|
|業務証拠|VERIFIED|合成試験で両経路それぞれの正規履歴を確認。経路間の主体・原資・現在権限の対応は未立証|
|隔離復元|ISOLATED_ONLY|元の設置での監査と隔離コピーの完全性に限定|
|全体品質、9-A・9-B 補足検証|PASS / PASS|依頼の試験、拒否の再現、差の特定と再評価が完了。9-A/B 正式完了を維持|
|9-C 着手、実有効化、実切替、旧撤去|HOLD / NOT READY / HOLD / HOLD|実装許可を出さず、[後続の選択肢](phase-09-c-readiness-reassessment.md)を提示|

作業Ⅱの提出はローカルコミットまで。検証コードの SHA と提出版のスクリプト・資材40件が同一で、対象製品に差分がないことを検査した。成果物3点の照合、相対リンク、見出し参照、表の列数、`git diff --check` で異常なし。

## 独立レビュー

**GO**。対象は 67ec99eac446ed3c3a33a6048612a8b9f8c6e852 と review 中に追記した復元・検証の2文書。再起動時の親閉鎖と明示取消を区別し、業務証拠 VERIFIED の範囲を明記した後に独立担当が再確認。未解決の阻害指摘なし。GO の対象は補足検証と HOLD 判断であり、切替や 9-C 実装の承認ではない。

|依頼第18節|確認内容と結論|
|---|---|
|1〜3|GitHub の #755 と main a4184a42c、PR と main 各9ジョブ成功、対象版と一件置換への限定を確認|
|4〜9|Windows の新規合成組で旧新のサービス、受付・受領・所有者、正規 UUID と hash、元資料と会計を照合。保存内容だけ EQUIVALENT、業務 PARTIAL|
|10〜12|全行・全媒体、監督証明、排他・復旧を確認。元位置と別配置を区別し、旧 writer 排除は PARTIAL|
|13〜16|再提示と二重発行の防止、容量差、停止の時点、現権限のない復帰先での拒否を確認。安全条件を維持|
|17〜20|8課題の状態、B01〜09、独立対象なしと案Cの要件整理・案Aの立証併用を確認。Phase 9-C は HOLD|

独立担当が Windows で dual.examine、保存16条件、9-B 関連12件、両結果の audit を再実行。初回は独立に追加した観測が元位置の read 後も親 OPEN と期待して失敗。観測時点を分けて接続を明示的に閉じ、試験本体は変えず再実行した。7時点で SQLite と全通常ファイルを直接照合。独立試料は旧 f6513182-cb47-4b41-a383-502d5a8626fe、固定 761cc3ae-c600-4a48-bf62-663084d9a748、共通 hash 先頭 c3e5f1b8022e。134表、目録64→69、通常ファイル44→48→49、イベント11→12、操作2件・計68 tokens、承認消費2、最新・復旧目録先頭 1db74d7304c2 一致。提出 batch とは別の追試。

WSL2 と Maven は独立担当による再実行なし。両 OS 結果、40資材・3目録・327依存、転送 ZIP 7,167件の CRC と SHA、Surefire XML 176件、文書差分・参照を提出証拠として確認した。
