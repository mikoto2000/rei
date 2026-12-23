# Phase 9-C　性能・運用課題の影響

[開始判定](phase-09-c-readiness.md) · [経路と T0/T1](phase-09-c-candidates.md) · [版・CI・追加確認](phase-09-c-readiness-verification.md)

2026-12-23 JST の GitHub 本文、コメント、関連 PR、main 第一親と取り込み差分を照合。16件中 Open 7、Closed 9。コメントありは [#703 の完了報告](https://github.com/mikoto2000/rei/issues/703#issuecomment-7984222636) 1件。他は0件。下表の PR は統合済み、旧工程の PR は当時の証拠の出所。新たな性能対処 PR と数えない。SHA は特記以外はマージ版。Open について「未完」は専用の完了証拠を確認できない意味で、作業の有無は推定しない。

## 対象別の影響

T は小規模・隔離・外部呼出しなしの提案対照。表中 N = NOT_APPLICABLE、F = FOLLOW_UP、C = CONDITIONAL、P = PRE_ENABLEMENT、B = BLOCKER。右端は該当する別候補または規模を広げたときの判定。B は明記した条件の対象に限定。数値は各版での観測であり、合格閾値は新設しない。

|課題・状態|対応段階・証拠|T|対象と未解決事項|
|---|---|---|---|
|[#699](https://github.com/mikoto2000/rei/issues/699) Open|専用計測未完。[#700](https://github.com/mikoto2000/rei/pull/700) の R82（998a07407）と #716 の一要素・依存枝|N|DAG C。固定小 wave に限る。1/4/8/16 node・worker 別の再照合、長期 guard 容量は P|
|[#701](https://github.com/mikoto2000/rei/issues/701) Open|長期評価未完。[#702](https://github.com/mikoto2000/rei/pull/702)（608ba23b6）Windows 固定時計、未到来256・無関係1万の空50回中央値1.488 ms|N|Scheduler C。再 claim 拒否の対照まで。同時 due、別 Session の tick と長期反復は P|
|[#703](https://github.com/mikoto2000/rei/issues/703) Closed|CI 運用変更済み・検証済み。[#727](https://github.com/mikoto2000/rei/pull/727)・[#740](https://github.com/mikoto2000/rei/pull/740)・[#749](https://github.com/mikoto2000/rei/pull/749)・[#751](https://github.com/mikoto2000/rei/pull/751)・[#752](https://github.com/mikoto2000/rei/pull/752) を経て [#754](https://github.com/mikoto2000/rei/pull/754) 67724bd66、Windows A/B/C を Wrapper 直起動、30分ジョブ上限。通常 CI 成功|F|全候補 F。元の変動原因は未特定、再発時に当該ログで再調査。製品の時間保証に使わない|
|[#704](https://github.com/mikoto2000/rei/issues/704) Open|長期未完。[#705](https://github.com/mikoto2000/rei/pull/705)（e09cf1f31）WSL2 一覧10回の6番目、終了履歴0/千で3.879/3.882 ms|N|Dot C。POLL/HOST の密な併走、保持期限前後、復帰と容量は P|
|[#706](https://github.com/mikoto2000/rei/issues/706) Open|有効化証明待ち。[#708](https://github.com/mikoto2000/rei/pull/708)（134ec6f6c）制御 RPC と B13 まで|N|実 App Server 追加開示 P。実効隔離、Tool、追加送信・回数保証なし。未確認能力前提の実経路は対象外|
|[#707](https://github.com/mikoto2000/rei/issues/707) Open|負荷評価未完。[#708](https://github.com/mikoto2000/rei/pull/708) の Windows 承認確定→claim 約339 ms は単発、#716 は決定前の照会|N|P/D C。大量応答・独立証跡・承認待ちの分離が必要|
|[#709](https://github.com/mikoto2000/rei/issues/709) Open|長期未完。[#710](https://github.com/mikoto2000/rei/pull/710)（0f4e13fce）rev2〜4 の詳細 status 各3回計969〜1456 ms、#716 は rev3 を含む|T0 N、T1 C|8-E C。固定小履歴に限定。指摘再照合と版・証跡増加の分布は P|
|[#713](https://github.com/mikoto2000/rei/issues/713) Closed|[計測入口](../../agent-delegation-phase8/implementation-progress/issue-713-reproduction.md)のみ。[#744](https://github.com/mikoto2000/rei/pull/744) 2fc02adbf、固定12件成功。edee6c602 の Windows/WSL2 各1標本、追加 CLI 標本0|N|隔離実装・Git C。長期、同時処理、NTFS、保持ピーク・復元未完。実配備 P|
|[#716](https://github.com/mikoto2000/rei/issues/716) Closed|[#734](https://github.com/mikoto2000/rei/pull/734) e0030617c。横断評価完了、性能 NEEDS_IMPROVEMENT。改善は下記に分離|F|共通 F。混在と停止の原観測を適用先別に判断|
|[#722](https://github.com/mikoto2000/rei/issues/722) Closed|[再現器](phase-09-a-inventory-smoke.md)のみ。[#747](https://github.com/mikoto2000/rei/pull/747) a288b7ef7、固定3件成功。配布 JAR 実測は所有リンクと WSL 一覧の権限で両 OS 0回|C|診断必須で上限超過・不完全なら B。DB 各64 MiB、W 4,096エントリ、SQLite 10,000命令間隔の4,000回目で停止。提案4,096行は別制限|
|[#728](https://github.com/mikoto2000/rei/issues/728) Open|R122 継続検証を保留。[#730](https://github.com/mikoto2000/rei/pull/730) の旧16構成、47組と版照合の履歴あり|F|全候補 F。manifest・保存期限・再生成・失効管理。版が合わず当該証明を再現できない場合は I3 を保留|
|[#732](https://github.com/mikoto2000/rei/issues/732) Closed|[#746](https://github.com/mikoto2000/rei/pull/746) 69e543064。停止確定・照会を製品に実装。合成競合で検証済み、混在・実外部未完。下記参照|N|Goal の元実行・委譲閉鎖を切替前後に証明できない対象は B。単独の照会・保留は利用可|
|[#733](https://github.com/mikoto2000/rei/issues/733) Closed|[#748](https://github.com/mikoto2000/rei/pull/748) f78a19fee。[履歴別計測器](../../../scripts/perf735/README.md)と集計のみ。固定36件、計装 javac。**本体高速化は未対応のまま終了**|N|共有原資 claim C。短履歴、全照合維持。大規模で期限内の確定を実証するまで P。枠を証明できない対象は B|
|[#735](https://github.com/mikoto2000/rei/issues/735) Closed|[#745](https://github.com/mikoto2000/rei/pull/745) 540011bcd。計測資材のみ、固定28+3件。旧9bd02218 の親なし各1件、各1 Operation・1 debit、証跡4→7|N|高並列 C。新 HEAD の実 claim、親付き、計装影響と排他改善未確認。停止・整合性が崩れる組合せは B|
|[#736](https://github.com/mikoto2000/rei/issues/736) Closed|[#742](https://github.com/mikoto2000/rei/pull/742) eb95e9d55。[走査改善](issue-736-offline-verification.md)は実装、限定検証済み。基準9f7e050ae、Windows 固定試料で Python 割当ピーク 8,401,487→275,821 B。256 KiB 逐次 hash|C|全候補 C。大規模の両 OS 復元総時間・製品照合未完。最新整合点から安全に戻せない対象は B|
|[#737](https://github.com/mikoto2000/rei/issues/737) Closed|[#750](https://github.com/mikoto2000/rei/pull/750) 215f18e60。[事前診断](issue-737-capacity-preflight.md)実装。Windows 固定16成功・実 hardlink 1 skip、既存4成功。Linux inode は固定応答|C|保持・退避・復元・検査用の容量不足や確認不能は B。製品での強制、WSL2 実測、20万以上は未検証、実配備 P|

完了した調査、部分改善、計測資材、残課題を分けた。今回「対応不要」とする性能課題はない。T が N でも外部推論やレビュー生成を加えた時点で当該行を再適用する。

## #732 の証明範囲

[停止の復旧手順](../../goal-uncertain-run-recovery.md)・[GoalStop](../../../src/main/java/dev/mikoto2000/rei/goalstop/GoalStop.java)・[競合対照](../../../src/test/java/dev/mikoto2000/rei/goal/GoalStopSqliteTest.java)。#716 の元事象は GoalRepository で claim した後の停止、外部発行なし。主系列 Windows/WSL2 の BUSY 25/1 のうち停止9/1、追試でも停止6/2 と同数の RUNNING。#746 より前の値。

- 受付、永続状態、元 Run 終了、委譲閉鎖、外部状態を分ける。同じ要求 ID と実行世代・元 Run を照合し、閉鎖証拠が揃った確定の永続化を有限に再試行。HTTP POST は確定200、保留・受付未確認202、拒否409。GET で照会し、同じ要求の明示再送とは分ける。元世代不一致、受付未確認や証拠不足で新しい発行に進まない。Goal が確定しても外部 UNKNOWN は残す。
- PR の合成 SQLite では解放後10秒以内、停止通知1、追加 POST・発行0、欠損時は保留。Java 228、Remote CLI 68、Vitest 167 と合成 HTTP、後の C fixture 修正後の対象66は別記録。今回も実 SQLite 接続の競合と再オープン、遅延 callback、委譲、証拠不足、MockMvc POST→GET を確認。UI の別 ID 拒否と再表示は PR 証拠。実 ParentBoot の独立証跡、混在負荷の再現、外部停止・課金、実 Native 通信は未確認。
- [GoalCommand](../../../src/main/java/dev/mikoto2000/rei/goal/GoalCommand.java) の stop-target / cancel / stop-status は要求 ID・対象世代を区別する。[GoalRepository](../../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java) は C の agent_goals に execution_generation / run_generation、agent_goal_stops に要求・世代・Session・Run・結果を保持し、未確定は goal・世代ごとに一意。9-A の goals / goalCalls の件数・使用合計ではこの組を確認できない。S43 が同じでも C の差を再点検する必要がある。
- B10 は旧版 STOPPED の再 claim 拒否。#746 後の未確定要求、同じ Run と世代、親の停止版・閉鎖証跡を一緒に復元した対照はない。ここが Goal 固有の不足。過去の BUSY が現行でも同頻度で残るとは判断しない。

## 再利用する測定の境界

[総括](issue-716-final-assessment.md)・[分析と各工程の標本](issue-716-performance-analysis.md)・[分布](issue-716-performance-results.md)・[復元](issue-716-recovery-results.md)・[検証版](issue-716-verification.md)。基点 #730、評価版 `1f0d0e266`、合成 Windows x64/WSL2 Linux x64、追加0〜10万を2巡、補助20万。次の値は現在の main の再測定値ではない。

- 同一原資1千→10万→20万の claim 中央値は Windows 12.50→215.55→416.98 ms、WSL2 13.28→84.46→157.06 ms。#733 の[別集計](../../../scripts/perf735/history733-summary.json)は c6f8e09c1、Windows 単独 writer・親なし最大34 Attempt、4条件・準備2/測定8。証跡80件増の中央値差は claim +71.981、照合 +74.952、曝露 SQL +0.002 ms。新モードの実 Java 完走と120秒・32 MiB は未確認。大規模の原因を単一 SQL に帰さない。
- M03 1千件の1→16並列で成功 p95 は Windows 523→2,165 ms、WSL2 426→1,704 ms。#735 は高並列改善の比較にならない。受付量を上げる根拠には使わない。
- 24復元試行、10万で約89.59 MiB、停止済み隔離復元 Windows 18.92〜19.25秒、WSL2 2.91〜2.99秒。20万で約178.91 MiB。R11 は10万以上で診断上限。媒体走査のメモリ削減から全列照合時間・業務再開時間を算出しない。必要資料を捨てて枠に収めることも認めない。
