# Phase 8 横断レビュー R108〜R112

[最終総括](../phase-08-final-assessment.md) · [要求別の根拠](../phase-08-evidence.md) · [再現・検証](review-r108-r112-verification.md)

## R108 共通契約と試験の対応

基準は #714 統合版。先に各 [実装・レビュー記録](README.md) と [8-0 の判断](../review-r56-r62.md) をたどり、同じ資源を争う実際の試験を選んだ。表は最終コード `b0e2a6f88a31c7d18a4e104dbc69d86be73897e5` の検査内容。独立した試験の値は足し合わせない。再起動には業務状態の再照会を含み、発行権は復元しない。

- P は [PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)、L は [DelegationShellIntegrationTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java)。Shell、親・業務の入口、制御 HTTP または Local の購読を通す。
- A は [ParentActivationTest](../../../src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java)、B は [GrantBookTest](../../../src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java)。別 Connection、停止、履歴復元と最終一枠の境界を直接操作する。B の競争相手の一部は台帳への直接入力で、各製品の全処理は P / L で別に確認する。
- C は checkpoint・業務 DB、S は storage.db、M は DAG の業務記録。独立保管域と一緒に照合する。[親 Host 契約](../parent-host-contract.md)と[保存順序](../persistence-and-recovery.md)を適用。全 Caller 同時負荷は #716 の対象。

| 横断契約 | 入口・代表試験 | 観測した判断と照合先 |
|---|---|---|
| 正規起票 | 親 LLM の P.parentModelCommitsOrderedCommandsBeforePlanTransport、GoalDelegationTest.selectedOnceAndBoundToOriginalOwner、L.scheduledLocalUsesTheOriginalReceipt、L.dotAdmission | 親の確定済み順序、Goal の開始・段階、予定の due と世代、Dot の固定 Job を元に受付。再配送で別の業務や新世代を作らない |
| 所有者 | A.callbacksCannotBorrowAnotherRootOrReplaceTheAuthority、P.fixedReview(wrong-owner)、L.dotRouteFence | Project・Session・principal、選択した Run と委任先の対応を検査。別 root の権限借用、他人の照会・計画、配送経路の差し替えを拒否 |
| 共通受付 | A.lostStepAndPartialBatchCannotBeReplaced、P.durableParentUsesOriginalOrdinalsAndSingleGrant、A.replayRepairsOnlyCheckpointAfterSavedResponse | root、slot、child、永続 admission と元 receipt を固定。S 保存後の再配送は不足する C のみ照合し、採用版を再生成しない |
| 認可 | B.hostPolicyChangeClosesTheRootBeforeItsPendingReservation、P.goalNeedsExplicitSubjectAndOneDebit(parent-only / policy)、P.sourceStops、下記停止例 | 親の許可だけでは別用途を発行できない。承認後も実効 Policy・元依頼の現在性が必要。直前拒否で追加送信なし |
| 共有原資 | P.twoReviewedPurposesShareManualAndParentCapacity、B.reducingAnExecutionCapNeverRewritesApprovedCapacityChargesOrHolds | 手動・親・別用途を共通原資で計数。製品例の shared.spent=5、対象 record.consumed=1。縮小時も既消費と保留を維持 |
| 多層予算 | GoalDelegationTest.parentAndGoalShareOnePhysicalReservationAndOneCheckpointReceipt、P.goalReservesOneOrdinalPerGroupAndRepair、B.repairAndSecondGroupUseOneGrantDebitAndOneAccountAttempt | 親と Goal は同じ予約。分割・修復は操作別 ordinal、同一 Attempt の引落は一回。別発火・累積上限も独立に検査 |
| 最終一枠 | P.goalAndDotShareTheLastSlot / goalAndTimerShareTheLastSlot、B.dagAndConcurrentCallersCannotSplitTheLastSharedSlot | Goal の HTTP 本文を制御サーバーが受信した直後、応答前に Dot または予定を起動。業務側の受領はその後。先行2送信に追加は Goal の1件。B は barrier で DAG・予定・Dot・手動等を競合させ、通常の送信1、claim 後中断は送信0・POSSIBLE 1。どちらも採用0 |
| 重複と部分確定 | A.duplicateDeliveryAndTwoChildrenContendForOneParentSlot、P.expiredParentRetainsExactlyTheCommittedPrefix、L.graphGuardsTheOriginalAdmissionBeforeReleasingDependencies | 二重受付と残枠超過を拒否。確定済みの範囲だけを残し、根拠の欠けた後続を発行しない |
| 停止 | P.parentStopAfterHandoffKeepsDebitAndDoesNotDispatchSibling、A.dagStopPrecedesDelayedWorkerEvenWhenItIgnoresInterrupt、P.scheduledPlanPinsApprovedContentAndGrant(stop)、P.dotFixedReview(sent)、P.stoppingReviewFencesItsApprovedImplementation | Caller ごとの停止と共通 root の停止を区別。発行済み debit は保持、停止に負けた子は不採用。既受領のレビューは消さない |
| UNKNOWN | P.goalNeedsExplicitSubjectAndOneDebit(disconnect)、P.dagUsesOneManagedGrantAndNoExtraExposure(disconnect)、L.incompleteStreamRetainsKnownParentCostWithoutCertifyingUsage、P.sourceAccounting | Goal の未確認外部操作1。Local の既知小計と欠損を別表示。開示では元・追加操作の証拠を分け、通信断を成功や再送許可にしない |
| 採用と投影 | A.projectionRechecksOriginalAuthorityAndNeverSubstitutesAnotherAnswer、L.dotHumanEvidence、P.fixedReview(adopt-stop)、下記成功例 | 子の固定応答、業務側受領、人間決定を別記録。停止後に未投影の指摘を作らず、受領済みの版を他の結果で置換しない |
| 復旧 | A.partialRestoreNeverRecreatesAuthority、L.graphHistoryRequiresCurrentEvidenceAcrossAllThreeStores、L.lostStartHistoryBlocksTheOriginalFiring、P.fixedReview(restore-backup)、下記再起動 | M / C / S・独立媒体の欠損は保留。受領前の C だけに戻すと HELD、report 非開示、S の COMPLETE 1 を保持し再発行なし |
| 旧経路共存 | B.unknownLegacyScopeHoldsEveryPlanRouteEvenAfterOwnerCancellation、SqlitePlanDispatchOwnershipTest、L.reloadPlanAndRunReachOnePinnedLocalRunnerFromTheShell、旧 Executor 回帰 | 不明原資は別名・別経路からも発行しない。旧 ID の所有と新規受付を分離。暗黙の切替・再送を追加しない。旧環境全体の同等性は未証明 |

これで受付と枠の競合、停止と投影の先後、媒体の欠損と復元を別々に観測できる。Goal に並列 DAG を内包する試験、動的チーム、追加起票、実 Runtime 開示、任意コード実行は提供範囲外。D の試験では専用の制御 RPC と P.sourceReview / oneFixedSource を使い、親から任意関数を起動しない。

## R109 同じ設置での固定レビューから Git まで

従来の proposal-audit-stop は未承認実行を拒否して終了し、別の単独試験が Git までを確認していた。新しい2件は [ReviewFixture](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java) から [ImplementationWorkflowTest](../../../src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java) へ同じ owner、C、S、ParentBoot、ReviewService を渡す。検証対象の業務状態を直接書き込まない。

### P.acceptedReviewProceedsToIndependentImplementationAndMerge

1. 固定資料 docs/a.md の original と基準 accuracy を revision 1 に固定し、手動の Plan HTTP を実行する。先に受領を試みて拒否を確認し、別計画・別承認の評価を経て同じ指摘と結果 digest を受領する。再受領でも ACCEPTED は1件。
2. 当該 finding に対して別承認で修正を提案する。Change Set は PROPOSED のまま1件。資料は original のまま。レビュー・評価・提案の3件で予約3、HTTP 送信3、終端3、34 × 3 = 102 観測、Grant debit 0。
3. 実装の元 Request・revision・結果 digest・指摘 ID・基準・評価・受領 receipt・Change Set ID・manifest・baseline を照合する。合成 bare repo の note.txt へは CODE_FACT で同じ元資料の digest を結ぶ。提案文をそのまま適用しない。レビューの receipt を実装承認に流用すると拒否。実装の plan に新しい approve-run が必要。
4. 制御 Local の author が変更を提案し、Host が検査・適用。run 再配送でも同じ patch。固定 literal-v1 検査で VERIFIED_CHECKS、ログ2件、固定 Artifact と独立した judge の評価を照合する。P8-U1=C の DISTINCT_FIRST、C1 の基準 digest、追加行 +after、変更後の版、literalVerified を検査する。
5. EVALUATED だけで commit はできない。人間の成果受領、commit、merge 各操作の履歴を順に検査し、それぞれの ref、二親、最終本文 after と元の review を照合する。評価・commit・merge を再配送しても同じ ID。Local の予約・購読は各2、既知10 × 2、使用量不明0、実装の受領と両 publication は各1。
6. 元の ParentBoot を閉じて S と設置を再オープン。元のレビュー証拠 MATCHED、実装 MERGED、元の関連、Artifact、merge OID、使用証拠を再照会する。C の SAVED 5、S の CLOSED 5 と adopted 5、外部 POSSIBLE 0。ホスト再起動後の新しい実行は要求しない。

### P.stoppingReviewFencesItsApprovedImplementation

同じ手順で実装 APPROVED を1件作った直後に元レビューを停止。実装 run は競合、現在性 HELD、自身の取消後は STOPPED。Local 起動0、両 ref は base、MERGED 0。C の既受領1・提案1、S の元3予約・既知102、追加の外部曝露0を保持する。元レビュー停止と実装側停止の権限は別。既存の非採用、証拠欠損、Git 境界での部分確定は [R103〜R107 の検査](review-r103-r107-verification.md) を継続する。

## R110〜R112

- R110 は [最終要求・証拠表](../phase-08-evidence.md) と[総括](../phase-08-final-assessment.md)に集約。初回の成否、設計案と当時の対象 SHA は履歴として維持する。
- R111 は [Phase 9 の正式な工程と配備ゲート](../../agent-delegation-phase1/phase1-f/phase-09-roadmap.md) を参照。上位要求を維持し、9-A〜E の実装には入らない。
- R112 は [横断評価 #716](https://github.com/mikoto2000/rei/issues/716) を登録した。共通の待ち時間、保存量、整合復元、保持と Windows / WSL2 の分位比較が対象。個別課題と [実 Runtime の必須条件 #706](https://github.com/mikoto2000/rei/issues/706) は独立して残す。
