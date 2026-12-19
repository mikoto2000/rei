# Phase 8-C2　単独 DAG の並列委譲

実装対象は排他的な人間の Project Run から、信頼済み Host が選択する一つの graph。Local の二枝、管理された Plan HTTP、両者の混在を扱った。[実装依頼書](../implementation-briefs/phase-08-c2.md)と[依存関係](../implementation-roadmap.md)に従い、Goal 配下の組合せは選択していない。C1 の単一開始、固定入力、逐次予約、Goal 受領と達成判定は [R74〜R77](review-r73-r77.md) の範囲を維持する。

実配備は **NOT READY**。標準配布では Host を選択しない。新しい常駐サービス、設定を切り替えただけで発行する入口、別の DAG engine は追加していない。運用判断と試験件数は[統合・検証記録](phase-08-c2-verification.md)を参照。

## 既存経路と選択

[SubAgentDagSpec](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagSpec.java) の cycle・不明依存・件数・文字数・並列度検査を共用する。最大16 node、各依存8件、並列1または2。従来の `delegateTaskGraph` は SavedPlan v1、既存 registry、実行定義と Git 基準、子 checkpoint、親の共有枠、明示的な残作業再開を維持する。新しい binding がない v1 は従来の JSON 形状を使う。最後の child 保存を失敗させたときの M 全体 rollback と、同一 Task を持つ別 node と独立な後続を [特性化試験](../../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java) で固定した。

[SubAgentDagService](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java) の `select` は管理 Host の Application 入口。通常の Tool 呼出しだけでは選択されない。Host は [R67 の契約](../parent-host-contract.md) に従って、最初の実行前に次を用意する。

1. durable と dag が有効な EXCLUSIVE・SHELL の実 Run、Project・root・Session、local-shell 主体、元 Run が取得した C の checkpoint lease。親に別の Activation が bind 済みなら拒否。現段階の上限は呼出数と時間。新経路の token 強制上限付き Run は拒否する。
2. 同一 installation の排他 ParentBoot、同一の管理設定と実行サービス、現在性を失えば例外を送出する短い権限検査。権限変更は共通の変更入口で直列化し、接続・モデル・許可範囲・資格の現在性は Host が検査する。失効通知の実装がない配備では選択しない。
3. 人が確定した graph。node の任意 context は拒否。Local は固定 v1 Agent と Tool なしの一購読能力を要求する。並列二枝には同時実行可能な別 Policy を使用する。一つの Policy を複数占有しない。
4. 外部 node だけを node ID から StandingPlanDispatch.Input に結ぶ。Agent、Task、明示モデル、登録口座、資料参照、期待出力を照合する。管理対象の原資、既存の正規な人間承認、用途と開示を許す `dag` subject の Standing Grant、現在の R71 上限が必要。親専用の Grant、失効、曖昧な選択、設定外経路を拒否する。手動・Goal・他 Backend への代替発行は行わない。

Host 接続例は [Local](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java) と [Plan HTTP](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) にある。次は既存オブジェクトを渡す Java での操作順。テスト用の許可やモデルを配備の証拠に使わない。

```java
var graph = graphs.select(run, spec, checkpointId, installation, administration,
    standingDispatch, externalInputsByNode, currentAuthority);
String graphId = graph.id();
var result = graph.execute();
var progress = graphs.get(run.runContext(), graphId);
```

別の管理操作から同じ handle に `stopNode("A")`、`stopBranch("B")`、`stop()` を送る。選択済みの再配送には同じ handle と graph ID を使う。二重 execute は実行中なら拒否し、結果保存後は照会だけ行う。新規 select は新規の論理要求。履歴照会や既存計画再配送で作り直さない。

## 保存と発行の順序

[DagDelegation](../../../src/main/java/dev/mikoto2000/rei/subagent/DagDelegation.java) は管理対象の graph と既存親コマンドを結ぶ。業務正本は [DurableSubAgentRepository](../../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java) の M。C は [CheckpointParentOrigin](../../../src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java) と元の checkpoint、S は [ParentActivation](../../../src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java)、親受付、共通台帳と保護保存。独立領域に installation・root・child・停止、経路と Grant の witness を維持する。M と C はそれぞれ既存の DataSource と writer を使用し、S は StorageDatabase の transaction を使用。別 DB 間での原子性は前提にできない。S は **38 のまま**。M の既存 snapshot に v2 を識別して格納し、DDL・migration・履歴移行は不要。

| 境界 | 確定する記録と失敗時の扱い |
|---|---|
| M 一括保存 | graph と全 child を同じ transaction に保存。SavedPlan v2 に graph ID、元世代、親、root、task、設定版、期限、親枠の上限、全 node、依存、Policy、Backend と入力 digest、child 対応を固定する。保存済み JSON の SHA-256 による `dag/v2/` 基準と、CAS ごとに進む行 revision を区別。途中失敗では子を開始しない |
| root と C 受付 | 元 Project・Session・親・checkpoint・graph に対する root。authority に元 graph と計画基準を含む。元親 Run に一回 bind し、全 node の READY を一つの順序付き batch に保存。callerPath は `dag`、hostSlot は `dag/v1/<計画内の0始まり位置>/<node ID>`。root・path・slot の receipt と、authority・正規入力を含む digest を別に照合する。wave 位置、Task、到着順、worker UUID は識別子に使わない |
| wave | ready の先行全件の正規受領を照合。親排他内で当該 wave の M の QUEUED を全件 CAS、子の run 欄に受付 receipt を固定する。実際の子 Run と Attempt は同じ receipt の S 行から対応付ける。全行を記録する前に worker に渡さない |
| worker | [既存並列処理](../../../src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java) で並列数と親実行を制限。worker ごとに元の順序番号を選び、C の READY を CLAIMED にする。S の admission は正規の子・Agent・Profile・計画・Attempt の確定時に結合し、C に同じ receipt を戻す。ScopedValue はこの実行区間でだけ使う。受付や予算の復元根拠にはしない |
| 予約・開始 | 下記の個別予約後に Local 購読、または共通 Operation claim と独立証跡、handoff。開始、採用、投影の各 guard で現在の権限、期限、lease、元の M 行、C 全受付、S の結合、独立証跡を確認。部分保存や入力不一致で閉じる |
| 受領 | 終端・使用量と成果採用を分離。Local の構造化 SUCCESS、Plan の正規検証・採用を要求する。S の保護応答版 1、C の SAVED、M の node receipt の順。受領には元世代と計画基準、node、root、receipt、子、保護参照、digest、wave、版、依存別 hash を含む。M の結果 hash は receipt 自体を検査し、保護成果 digest と区別する |
| 次 wave・集約 | 受領数だけで判定せず、先行各版を再照合。Local に渡す先行情報は ID と採用 digest だけ。Plan の入力資料へ動的に追加しない。集約は SavedPlan 順で一回。Goal 受領・達成には接続しない |

## 予算と並列性

- graph 上限は元の親残と node ごとの上限合計の小さい方。Local は1、Plan は最大16の枠を見積もり、実際の正規予約に応じて消費する。親・graph・node は同じ発行の各制約であり、課金の三重計上はしない。M の子と graph の更新は一つの writer で親の予約結果と照合し、親拒否なら M を rollback。親消費後の別 DB 障害は未確定として留保する。
- Local の S は `local_reserved=2` で意図を残し、親予約後に1、購読前に local_calls を一回更新。R65 の小計と不明を親に通知し、M の pending と照合する。停止後は元の S に届いた観測を維持する。pending を確定ゼロに置換しない。
- Plan は 8-B の適格 Grant 一意選択、lineage、承認 revision、lifetime と発火別枠、共有原資の既消費、未確定予約、外部曝露、管理者の実行時上限を使う。同じ root の別 node にも同じ発火枠を適用する。[GrantReservations](../../../src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java) で DAG 予約時、同じ原資の先行する reserved=2 または発行可能な reserved=1 を S writer 内で確認する。先行 claim が POSSIBLE として見える前の競合もここで防ぐ。完了後の別の正規要求はその時点の制約で再評価する。
- 二つの worker が動けても、両者が発行できるとは限らない。競合に負けた子は業務受付が残り得るが、追加の消費や実送信は認めない。波全体への一括課金はしない。試験の実送信数は比較用の先行2件と DAG 増分を分けた。

## 停止と照合

[ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) の開始・停止排他を外側とし、C・S・M の短い writer をそれぞれ終えてから次に進む。M の writer 内で親 guard に逆入しない。共通排他外で worker の join、購読結果と HTTP の待機、停止配送を行う。競合した時の扱いは次の通り。

- node 停止は親排他の下で未完了行を M の CANCELLED に確定し、receipt ごとに開始・採用・受領を閉じる。枝停止は選択 node と推移的な子孫の未完了分を同じ M transaction で閉じる。確定済みの受領は残す。停止配送は排他解放後に Attempt と handle に行う。登録が遅れればその場で cancel。停止は外部終端や課金停止の証明にならない。
- graph・親停止は新しい wave を閉じる。R56 の独立 pending、C intent、S の root 停止 CAS commit、C 確認、独立 done、排他解放、子配送を維持する。新しい親を開いて未確定操作を補わない。
- A→C、B→D で A が UNKNOWN なら C は保留。B が先に受領されても、D を選べるのは CONTINUE_INDEPENDENT で親・共有制約が成立する場合だけ。FAIL_FAST、残枠なし、全体停止では D も発行不可。独立枝が成功しても UNKNOWN を全体成功に変えない。
- S 採用後に M 投影だけが失敗したとき、当該 live owner が保持した投影待ちだけを wave 完了時に再照合する。同じ C 受付、S の保護版・権限、M の元の子と依存証拠が一致すれば既存の版を CAS で受領する。バックアップ巻き戻しや権限喪失時は照合に限定する。旧 worker の残存、欠落した証拠、他版の成果を推測で補完しない。

## 照会と切り戻し

1. 元の Project・Session で `getSubAgentGraph(graphId)` を使う。v2 の progress で元世代、計画基準、親、root、並列上限、RUNNING 行数、graph 残、親残の上界、既知トークンと不明、依存、slot、入力 digest、予約、受領済み wave・版・子・digest、保留理由を確認する。未受領の wave は0。RUNNING は業務行の状態であり、外部実行数は別に照合する。親残上界は選択時残から graph 消費を引いた値で、追加発行の許可には利用できない。
2. 同じ owner の既存管理操作で `/subagent activation show <root> --format json` と `/subagent grant list --activation <root> --format json` を照合する。slot と receipt から子 Run、Attempt、Grant 版、予約、停止確定、配送、外部未確認を特定。対象計画で budget usage / holds / exposure を照会する。R23 の既存形式を維持。今回の DAG 試験では Application と M・C・S を直接照合し、管理 CLI の共通部分は既存の回帰で検証した。
3. 人間の正確な指示は `subagent graph resume GRAPH_ID REVISION`。REVISION は照会された最新の行 revision。v2 は **RECONCILE_ONLY**。別 Run で再開しても元の発行権を再構成せず、二つの並行照会からも新規予約しない。boot 交代では既存 root を閉じる。失効した worker や欠損した保存先から自動実行しない。
4. 中断時は Host の選択を閉じ、元 root と子を停止・照合する。M、C、S、保護保存と独立領域を保全し、復元時は書込を止めて整合する版を照合する。片側の状態から witness や ACK を作り直さない。旧経路への自動再送やデータの削除をしない。

8-C3 ではスケジュールごとの正規発火と再配送、owner と期限、専用 subject、予算、停止を独立に確認する。DAG の graph ID や時刻だけを流用しない。Goal 配下の並列化を選ぶ場合は改めて [R77](review-r73-r77.md#r77) の Goal 物理枠、元 root、個別予約、Goal 受領、停止版の製品試験を要する。今回これらの後続実装は行っていない。
