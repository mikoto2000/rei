# Phase 9-C 開始再評価　検証とレビュー

[判断](phase-09-c-readiness.md) · [比較表](phase-09-c-candidates.md) · [性能課題](phase-09-c-performance-impact.md) · [提案](phase-09-c-scope-proposal.md)

## 基準と履歴

2026-12-23 JST。`git fetch origin --prune` 後の `origin/main` = `67724bd668c63e85222e281de6a637eb3885cf10`。同じ SHA から `codex/agent-delegation-phase9-c-readiness` を専用 Worktree `C:/Users/mikoto/.codex/worktrees/phase9-c-readiness/rei` に作成。原本のローカル main は `9f7e050ae` のまま。検証対象の製品・試験は基準版、成果物は文書のみ。

|過去の証拠|統合版（第一親で確認）|再利用の限界|
|---|---|---|
|Phase 8 最終 [#717](https://github.com/mikoto2000/rei/pull/717)|77d488162|限定提供と R108〜112 の決定。全機能の同等性ではない|
|9-A [#726](https://github.com/mikoto2000/rei/pull/726)|638a542d0|[93a47be8a の検証](review-r113-r117-verification.md)。R113 小計の単位、114 履歴、115 三軸、116 正式 S40/43、117 診断上限|
|9-B [#730](https://github.com/mikoto2000/rei/pull/730)|103eec49b5f54c8f07dc8177beb918c32b6f4fdb|[b778f1a1d の検証](review-r118-r122-verification.md)。Windows・WSL2 各85成功、47構成。旧版 manifest と結果を当時の隔離証拠として使用|
|#716 [#734](https://github.com/mikoto2000/rei/pull/734)|e0030617c|1f0d0e266 の性能・復元。#746 より前。現行の計測結果に置き換えない|

`git merge-base --is-ancestor` で上の4件と #744・742・745・747・748・750・746・754 を確認。`git log --first-parent 103eec49b..67724bd66` と対象ファイル差分を照合。#730 から inventory、TextChangeSetService/Repository、ExternalAgent、fixedreview、storage に変更なし。scripts/rehearsal は #742 の custody.py だけ変更。#746 は C の Goal 停止・元世代と照会に影響。#731 のツール生成、#739 の自律下書きと `/resume` の一覧、会話予算と #743 の履歴・文脈の差を保持し、親の実入力や checkpoint の同一性を推定しない。追加の CI 変更と計測器は移行証明を追加しない。

## GitHub 確認

対象リポジトリ内で Issue 番号を PR のタイトル・本文から検索、Issue 本文とコメント、PR の対象・検証記述、マージ版、push の workflow と非成功時の job を突合。[16件別の判断](phase-09-c-performance-impact.md)。#732 参照の [#753](https://github.com/mikoto2000/rei/pull/753) は Open・未統合、診断案に留まる。Windows B 関連 #749 (6369e9ec9)、#751 (cafb54e43)、#752 (1e80cd1f2) の独自監視は #754 で置換された。

- #717・726・730・734・744・745・747・748 の各マージ版は Java regression・Java static analysis・Client regression が成功。#742 [Windows B 失敗](https://github.com/mikoto2000/rei/actions/runs/50750884358)、#750 [B キャンセル](https://github.com/mikoto2000/rei/actions/runs/50866198189)、#746 [B 失敗](https://github.com/mikoto2000/rei/actions/runs/51224175710)の各 Java regression は成功に算入しない。これらの static と client は成功。B の失敗ステップだけから個別製品不具合や遅延の原因は特定できない。
- #754 の main は [Java](https://github.com/mikoto2000/rei/actions/runs/51274671087)・[静的解析](https://github.com/mikoto2000/rei/actions/runs/51274671034)・[Client](https://github.com/mikoto2000/rei/actions/runs/51274671013) 成功。[PR](https://github.com/mikoto2000/rei/actions/runs/51243014242) の Windows 11,217件・予定 Skip 13件と基点の一致、main B の6,622件・18分39秒は #703 コメントに基づく。個別性能・復元再試験の代用にしない。

## 今回の追加検証

Windows、専用 checkout、JDK 25・Maven Wrapper 3.10.2 オフライン、Python 3.12.10。合成データのみ。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
.\mvnw.cmd -o -Pfull '-Dtest=InventoryTest#oldAndFixedProposalsShareOnlyTheStoredProposalContract,TextChangeSetTest,GoalStopSqliteTest,GoalHttpTest#pendingCancellationCanBeQueriedAndConfirmedThroughHttpWithoutAnotherNotification' test
$env:TMP=(Resolve-Path -LiteralPath target).Path
$env:TEMP=$env:TMP
python -B -m unittest discover -s scripts -p test_rehearsal_custody_offline.py -v
```

|不足を確認する理由|実施内容|結果|
|---|---|---|
|A の唯一の E が残るか|InventoryTest の実サービス二系、同じ束縛・別 ID。正式 S43 と S40 模擬、世代混在拒否|1/1。CANDIDATE と migration HOLD が併存。両入口の業務試験ではない|
|T0 の照会・操作の境界|TextChangeSetTest の stale、他 Project・別 root、競合、再起動、guard 付き履歴保全、書込不明、人間照合|10/10。旧提案の権限移管や復元後の新規受付には拡張しない|
|B10 後の #746|GoalStopSqliteTest と GoalHttpTest の指定メソッド。競合・再送・旧世代・証拠欠落・遅延確定・照会|15/15 と1/1。委譲閉鎖の合成対照。実 Host の復元は未確認|
|B 後に #742 が変更した媒体走査|[OfflineCustody](../../../scripts/test_rehearsal_custody_offline.py) の境界、型付き多重集合、独立 tip と拒否、付随ファイル|制限下の初回は4件ともエラー。専用 target を一時領域に指定して再実行し4/4。製品 lease や実 hardlink は試験外|

最終実行 Java 27件、Python 4件、失敗・エラー・Skip 各0。全体回帰、WSL2、実配備、全旧版ビルド、47構成再演、#716 再計測は行わない。いずれも過去の成功を本版の再実行とせず、欠ける正規の同一標本と権限・復帰の証明は HOLD とした。

### B14 の直接対照

[生成元 findings](../../../scripts/rehearsal/business.py) の INSERT 部分のみを抽出し、固定文字列の digest を計算してメモリ内 SQLite で一行を照合した。[検査側](../../../scripts/rehearsal/evidence.py)と [ReviewSeed](../../../scripts/rehearsal/ReviewSeed.java) も照合。前後の hash は一致、id と project はともに UUID 形式外、提案 hash は不一致。以下は専用 checkout 直下からの再現例。旧試験の改変なし。

```python
from pathlib import Path
import hashlib, sqlite3, re
h=lambda b:hashlib.sha256(b).hexdigest()
sql=Path('scripts/rehearsal/business.py').read_text('utf-8').split('cwrite(root, C, f"""INSERT INTO text_change_sets(')[1].split('"""')[0]
sql=re.sub(r'\{digest\(b"([a-z]+)"\)\}',lambda m:h(m[1].encode()),sql)
db=sqlite3.connect(':memory:')
db.execute("CREATE TABLE text_change_sets("+sql.split(')')[0]+")")
db.execute("INSERT INTO text_change_sets("+sql)
i,p,r,f,b,a,bh,ah,ph,s,_=db.execute('select * from text_change_sets').fetchone()
canon=lambda v:bool(re.fullmatch('[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}',v))
expected=h('\0'.join([p,r,f,bh,ah]).encode())
assert bh==h(b.encode()) and ah==h(a.encode()) and s=='PROPOSED'
assert not canon(i) and not canon(p) and ph!=expected and ph==h(b'delta')
print("baseline/proposed OK, id/project UUID false, saved",ph,"expected",expected)
```

保存値 `4f4a9410ffcdf895c4adb880659e9b5c0dd1f23a30790684340b3eaacb045398`、A の式の値 `c59f71b88b77e954c0d7d710675c251e579e751f0744a7cf1b1323e0cce0473e`。この不一致は R120 で意図的に保全された合成例の限界。B の過去の合格に変更なし。

## 自己レビューと独立レビュー

再評価、範囲案、検証記録と索引の6ファイルを確認し、補足後の同じ差分を `6250d2ffa3efe29e66e43d6fb250f824739b2c07` に記録した。この節と下表はその後の記録。自己レビューでは、現行コードで inspect 時に APPLYING の照合が起きること、旧レビュー行や発行履歴が残る設置で CANDIDATE を流用できないこと、#746 による C の世代・未確定停止の追加を確認した。診断、復元、業務上の許可を独立に判定した。

別担当 independent9c が依頼書 第15節 の18観点を独立確認。**再評価の妥当性は GO、実装開始は全件 HOLD**。阻害指摘0。下記の非阻害指摘を反映し、6ファイル・追加298行を再レビューして残存指摘なし。

|観点|照合した内容・反映結果|
|---|---|
|1〜4 基準・要件・課題|最新 main、主要12統合版の CI、正式依頼とロードマップ、16 Issue の本文・状態・コメントと関連 PR。#732 の製品変更と #733 の計測限定、過去の非成功 CI を区別|
|5〜8 候補・A/B|R115 の内容だけの一致、R118〜122 の18例、B14 の不適格な合成参照を確認。旧提案の明示依頼、固定側の本人受領・別計画、ID と時刻を含む参照 hash を補足|
|9〜11 保全・切り戻し|元担当、独立証跡、予約・消費、未確定・未受領・未統合を維持。固定側単独の再配送と旧新の排他を区別。旧 ID の照会、127/128件の保存境界を補足|
|12〜14 性能・追加試験・不足|候補別の負荷・規模、Goal の C の差を確認。独立担当は Java 27件の報告ファイル、Python 4件と直接照合の記録・元資料を確認。独立担当による試験の再実行はなし|
|15〜18 範囲・判定・配備・判断|T0 と T1、legacy・inspect・export の代替案を確認。U2〜4 の段階条件、版変更時の再判定と利用者判断を明記。限定提案は未承認|

提出前の fetch でも origin/main は `67724bd668c63e85222e281de6a637eb3885cf10`。対象6ファイルの追加範囲で相対リンク82件（節参照1件を含む）、表の列数、コードフェンス、`git diff --check` を確認。製品・テスト・設定・DB の差分はない。

## 今回の完了判定

|項目|判定|適用範囲|
|---|---|---|
|最新 main の確認・既存成果の保全|各 PASS|基準版と元の作業ツリーを維持|
|正式開始条件の整理・個別性能課題の状況確認|各 PASS|I・S・L と16課題。全性能課題が解決したという判定は含まない|
|経路別同等性評価・移行復元証拠の確認|各 PASS|評価作業の完了。旧機能全体の同等性は PARTIAL、正規の同一標本での証明は不足|
|追加検証|PASS|Java 27、Python 4、B14 直接対照|
|切替候補の確定|NOT_READY|許可表0件|
|実装範囲案|CONDITIONAL|正規二 ID での追加立証と、独立して受け付けられる業務の特定が先|
|独立レビュー|GO|補足反映後の再確認済み|
|Phase 9-C 実装着手|HOLD|全候補。9-C 以降未着手|
|実環境有効化・実移行|NOT READY・HOLD|U0/U1 の範囲を維持|
|旧経路撤去・旧データ処分|HOLD・HOLD（別承認）|受付済み操作を移管せず原本を維持|
