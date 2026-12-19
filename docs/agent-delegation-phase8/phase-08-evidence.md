# Phase 8 最終要求・証拠対応表

[総括](phase-08-final-assessment.md) · [横断試験と観測値](implementation-progress/review-r108-r112.md) · [最終検証](implementation-progress/review-r108-r112-verification.md)

検証版 V は `b0e2a6f88a31c7d18a4e104dbc69d86be73897e5`。全表の現行実装・試験は V、文書の判定とリンク検査は最終提出版を指す。初回の条件・反例・当時の SHA は各節の履歴を参照。既存の PASS、FAIL を上書きしない。PASS の単位は各行の限定された契約であり、右端に残した能力を含めない。PARTIAL は範囲の一部が未達、UNVERIFIED は実証不足。設計判断の成立と実配備を分ける。

[本体](../../src/main/java/dev/mikoto2000/rei)・[試験](../../src/test/java/dev/mikoto2000/rei)のクラス名で引ける。P = PlanShellExecutionTest、L = DelegationShellIntegrationTest、A = ParentActivationTest、B = GrantBookTest、F = ImplementationWorkflowTest。括弧内はモード。履歴と独立証跡は [保存設計](persistence-and-recovery.md)、元 owner と権限は [親 Host](parent-host-contract.md) が基準。後続の数字は Phase。実配備の再判定には [運用上の条件](phase-08-final-assessment.md) も全件に適用する。

## 上位要求と受け入れ ID

[正式依頼](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-08.md)・[試験戦略](test-strategy.md)・[実装単位別の検証索引](implementation-progress/README.md)を照合した。試験戦略の初期例と選択した製品範囲に差がある場合は、限定ケースと未代替部分を分ける。

| 要求 | 実装範囲・根拠 | 検証根拠 V | 判定 | 残件・担当・解除条件 |
|---|---|---|---|---|
| 8-0 分割・正本 | [設計判断](review-r56-r62.md)、単一親と段階接続 | [設計レビュー](review-r56-r62-verification.md) と本表 | PASS | 範囲変更は個別の再審査 |
| 8 親・並列・発火・業務操作 | ParentBoot を共有し A〜F の選択経路を接続 | R108 の同一原資競合、R109 の連続経路 | PASS | 旧全導線との互換は9-Aの比較後に判断 |
| 8 全レビュー導線・一般実装 | ReviewService と ImplementationService の限定入口 | E1〜F3、旧 ExternalAgent 回帰 | PARTIAL | 旧購読・継続、任意 repo 等は未代替。9-A、10-E/F、11で再評価 |
| A1 受付・再配送 | ParentCommands と ParentActivation の固定 slot | P.durableParentUsesOriginalOrdinalsAndSingleGrant、L.localFromParentModelUsesCheckpointAndSharesFourSlots、A.duplicateDeliveryAndTwoChildrenContendForOneParentSlot | PASS | 11 で実接続の一購読・配送本人性を確認 |
| A2 停止・権限縮小 | ParentBoot と claim、停止版と採用 CAS | A.lateHandleIsCancelledExactlyOnceWithoutSubscription、P.expiredParentRetainsExactlyTheCommittedPrefix、B.shrinkAfterDispatchKeepsTerminalEvidenceWithoutAdopting | PASS | 外部停止は別証明。11 まで曝露保持 |
| A3 投影・再開 | checkpoint への元応答の受領、保留 | A.responseReplayDoesNotReenterCallbackAndStopWinsBeforeProjection、L.dotResumeProof、P.fixedReview(adopt-stop) | PASS | 9-B で旧 checkpoint の照合 |
| B1 原資と系列の競争 | GrantBook・GrantReservations の二層上限 | B.dagAndConcurrentCallersCannotSplitTheLastSharedSlot、B.twoStepSlotsRaceOneGrantActivationBeforeDebitingTheSharedParent、P.twoReviewedPurposesShareManualAndParentCapacity | PASS | 11 で実原資の同一性を立証 |
| B2 発火内の多段操作 | GrantReservations、操作と Attempt の別計数 | B.repairAndSecondGroupUseOneGrantDebitAndOneAccountAttempt、P.goalReservesOneOrdinalPerGroupAndRepair | PASS | 未登録の組合せは拒否を維持 |
| B3 失効と別名 | GrantProof・GrantPolicy、元版を維持 | B.versionReplacementCannotSubstituteForAReservedPlanOrReleaseDebit、P.changingProfileAndRecreatingGrantRetainsConsumption | PASS | 9-B で旧 lineage の帰属を審査 |
| B4 移行時の保留 | GrantSchema・GrantWriter、旧 debit 保持 | B.migrationKeepsUnattributableDebitsAndUnknownWithoutInventingAVersion、B.oldReceiptOnlyJournalRemainsHeldAfterUpgradeAndReopen | PASS | 保留解除・実移行は9-Bの復元実証待ち |
| C1 Goal | GoalDelegations、単一開始、固定1〜16件の逐次 | GoalDelegationTest、P.unmetGoalCanVerifyLaterWithoutAnotherDebit、L.goalUsesOnePinnedChildBeforeIndependentVerification | PASS | 別 Run 追加発行・並列なし。9-Aで機能差を保持 |
| C2 DAG | SubAgentDagService、管理対象の単独グラフと枝停止 | L.graphAcceptsBothSlotsBeforeParallelLocalSubscriptionsAndReceivesInPlanOrder、P.dagUsesOneManagedGrantAndNoExtraExposure、SubAgentDagServiceTest | PASS | 旧 resume と管理経路を分離。Goal 配下は対象外、#699 で測定 |
| C3 Scheduler | ScheduleDelegations、元 due、明示選択、有限枠 | L.scheduledLocalUsesTheOriginalReceipt、P.scheduledPlanPinsApprovedContentAndGrant、[C3 対応表](implementation-progress/review-r83-r87-verification.md) | PASS | 9-B で旧接続・世代を再現、#701 |
| C4 Dot | DotHost、固定一名、元 WAITING、POLL / HOST の排他 | L.dotAdmission / dotReceipts / dotResumeProof、P.dotFixedReview | PASS | 動的チームなし。9-B で配備復元、#704 |
| D1 要求相関・資料制限 | HostDisclosure、固定一件、制御 RPC | HostToolRequestTest、P.oneFixedSource | PASS | 実機と任意 FS は許可しない。#706 が必要 |
| D2 送信直前の再認可 | SourceDisclosure、待機中の停止・失効 | P.sourceStops、PlanAppServerRpcTest | PASS | 実配送の世代・停止は #706 で再検証 |
| D3 操作会計・復元 | 元操作と追加操作を別証拠で拘束 | P.sourceAccounting / sourceReview、HostDisclosureTest | PASS | 実 Runtime 無効、8-D 全体 PARTIAL。#706 と #707 は別 |
| E1 固定レビューの受領 | ReviewService、手動 Plan HTTP、固定本文・教材・repo 資料 | P.fixedReview、ReviewReportTest、[対象差](implementation-progress/phase-08-e-verification.md) | PASS | 宣言 SHA の Git 実体、教材全体・旧レビュー全導線は未証明。9-A |
| E2 指摘継承・提案 | ReviewHistory、TextChangeSetService、保存と適用を分離 | P.fixedReview(repo-rerun / abort-save / proposal-audit-stop)、R109 | PASS | 未解消を保全。9-A で購読・旧 Session を別評価 |
| F1 隔離と検査 | WorkArea、限定テキスト、合成 bare repo | F.failedTestAndUnownedDirtyWorktreeNeverOpenGit / proposalOutOfBoundsNeverWrites | PASS | OS 強制隔離は UNVERIFIED。10-F・11 で実証 |
| F2 独立評価 | Selection・Assessment、具体的根拠と受領を分離 | SelectionTest、F.changedArtifactAndPolicyBlockReceipt / aModelVerdictAloneDoesNotProveTheCriterion | PASS | 実効モデル由来は11で確認 |
| F3 Git | ManagedGit、個別承認・claim・CAS | F.independentReceiptAndSeparateGitDecisions / objectOnlyAndConcurrentRefMoveAreNotSuccessfulPublication / commitAndMergePublicationSurviveBusinessInsertFailure | PASS | 実 ref 操作、既存資産引継ぎは未許可。9-A・10-F |
| CX 再配送・復元 | ParentAdmissionProof と各業務 owner、受領の再投影を制限 | R108 表、R109 再照会、C1〜C4・E・F の各復元例 | PASS | 管理 DAG の権限再構成なし。9-B の整合演習と #716 の長期検証が必要 |

## R34 七判断と R37 四認可

[同一口座の設計比較](standing-grant-design-r34.md)、[実装後の writer 対応表](implementation-progress/review-r68-r72.md#writer-対応表)、[限定開示の設計](host-tool-and-disclosure-design-r37.md)、[実際の接続](implementation-progress/phase-08-d.md) に対応する。

| ID・要求 | 選択と実装 | 根拠 V | 判定 | 残件・担当・解除条件 |
|---|---|---|---|---|
| R34.1 用途 | Project・Session・Role・開示先の異なる目的を独立審査。PlanStandingGrants、GrantBook | P.twoReviewedPurposesShareManualAndParentCapacity | PASS | 重複候補の任意選択は不可。追加は新しい審査 |
| R34.2 予算分離 | 口座分割や許可合算を避け、共通消費・管理上限・曝露と個別認可を同時検査 | B1、B.reducingAnExecutionCapNeverRewritesApprovedCapacityChargesOrHolds | PASS | 旧 writer 混在は9-Bまで保留 |
| R34.3 系列 | 版変更と再起動後も lineage と per-activation / lifetime の debit を保持 | B2・B3、B.rebootAndFailedOrReplayedPolicyUpdatesLeaveNoFallback | PASS | 系列不明は再発行せず9-Bへ |
| R34.4 旧 single | GrantSchema で元の権限、承認・失効、消費・不明・曝露を保全。欠損を補完しない | B4、B.unknownLegacyScopeHoldsEveryPlanRouteEvenAfterOwnerCancellation | PASS | 移行時保留まで。9-B の正規解消が必要 |
| R34.5 発火 | ParentActivation が親の slot と各業務の元受付を束縛 | R108 受付・予算行、A1・C1〜C4 | PASS | 別 boot で権限を再生成しない |
| R34.6 競合 | GrantProof が履歴の不一致を止め、共通予約で最終枠を排他 | B1〜B4、B.databaseFailureAfterWitnessCannotBeRetriedOrResealed | PASS | 実設置の整合バックアップは9-B |
| R34.7 縮退 | [GrantBook の表示](../../src/main/java/dev/mikoto2000/rei/storage/GrantBook.java#L826-L840) で single / multi と共通枠を確認。旧帰属不明は held と理由を表示して解除不可 | B.managementReviewAloneCannotSupplyAnExecutionPolicy、B.migrationKeepsUnattributableDebitsAndUnknownWithoutInventingAVersion で holdScope=BILLING_SCOPE、releaseAvailable=false、消費1、possible 1 | PASS | 他 Backend への拡大なし。新規経路は再審査 |
| R37.1 要求 | HostToolRequest、関数・資料と thread / turn / call を限定 | D1 | PASS | 実 protocol は #706 |
| R37.2 実行 | SourceDisclosure の限定 handler と現在の読取権 | D1・D2 | PASS | 任意 Shell、直接 FS は対象外 |
| R37.3 公開 | 宛先、保護した最終送信内容と追加承認の一致 | D2 | PASS | 実配備の隔離・認可は #706、10-D は別審査 |
| R37.4 外部発行 | HostDisclosure、追加推論の予約・claim・独立証拠、空応答も制約 | D3、PlanAppServerRpcTest | PASS | 実際の発行回数・停止は #706 |

## R56〜R112 の追跡

各節のリンク先は当時の設計・実測。表内の ID は上記試験行または横断試験表を参照する。R82・R87・R92・R97・R102・R107 は当時の責務整理と課題登録を完了した。下表の PARTIAL は実機または長期評価を含めた能力の現状であり、当時のレビュー対応の合否を変更しない。長期性能自体は UNVERIFIED とする。

| ID | 契約・実装の境界 | 根拠 V | 判定 | 残件・担当・解除条件 |
|---|---|---|---|---|
| [R56](review-r56-r62.md) | 親停止と発行・採用を ParentBoot 内で直列化 | A2、A.unfinishedStopClosesOnReopen | PASS | 11 で配備排他を確認 |
| R57 | ParentCommands で元 call、順序と receipt を固定 | A1、A.lostStepAndPartialBatchCannotBeReplaced | PASS | 未確定 slot を自動補完しない |
| R58 | GrantBook の目的審査と個別系列 | R34.1、B.oneIndependentReviewWinsTheSameHistoryAndRetainsPriorNames | PASS | 旧系列は9-Bで審査 |
| R59 | 追加送信に独立した発行意図と曝露 | D3 | PASS | 実発行回数は #706 |
| R60 | 生存する応答先と有限の承認 | D2、R95・R96 | PASS | 再接続不可。#706 |
| R61 | Host による独立選定とモデル再照合 | F2、SelectionTest | PASS | 11 で由来と配備を証明 |
| R62 | 旧入口別に採用・Git・切替条件を分離 | [境界](phase-boundaries.md)、F3、R111 | PASS | 撤去は9-Dで同等性・残件を判定 |
| [R63](implementation-progress/review-r63-r67.md) | ParentOwnerLock と所有ファイルの実体 | A.replacingOwnershipNamesDoesNotTransferTheLiveLock / anotherJvmCannotAcquireTheBootLock | PASS | 11 で対象 FS の保証を確認 |
| R64 | mutex 内でも当該 authority のみ許可 | A.callbacksCannotBorrowAnotherRootOrReplaceTheAuthority | PASS | 別 Caller の権限は継承不可 |
| R65 | Local の既知量と不完全な stream を区別 | LocalStreamUsageTest、L.incompleteStreamRetainsKnownParentCostWithoutCertifyingUsage | PASS | 接続別に実測。旧不明分を補完しない |
| R66 | 専用初期化を統一し正規試験を搬送 | A、DelegationLinux、DelegationNative | PASS | Native は静的検証のみ。11 |
| R67 | 単一設置と明示選択を後続の前提に固定 | [Host 契約](parent-host-contract.md)、R108 | PASS | production Host 無効。11 |
| [R68](implementation-progress/review-r68-r72.md) | GrantWriter の旧 writer 排除 | B.detachedWriterCannotChangeReservedOrChargedState、grant-writers.py | PASS | 9-B で全旧接続の停止確認 |
| R69 | GrantProof、履歴と投影・独立証跡の一致 | B.inconsistentHistoryOrProjectionNeverAuthorizesAnotherAttempt | PASS | 片側喪失は保留、9-B |
| R70 | LEGACY_UNRESOLVED の帰属不明を封鎖 | B4、R34.7 | PASS | 9-B の審査と将来許可まで解除不可 |
| R71 | 管理審査と実行 Policy を分離 | B.managementReviewAloneCannotSupplyAnExecutionPolicy / shrinkAtTransportFencePreservesTheSingleDebitAndExposure | PASS | 変更後に再照合が必要 |
| R72 | 原資側と Caller の責務を分離 | R34.5・6、R108 | PASS | 長期負荷は #716 |
| [R73](implementation-progress/review-r73-r77.md) | Goal の元選択と実行 owner | GoalDelegationTest.lostOwnerAndNewBootReconcileWithoutRestoringWork | PASS | 別 boot は自動発行不可 |
| R74 | 再評価と追加発行を区別 | C1 | PASS | 固定列外の動的起票なし |
| R75 | 親と Goal の重複予約を防止 | R108 多層予算、GoalDelegationTest.concurrentOrdinaryCallAndChildCompeteForTheSameFinalGoalSlot | PASS | 実課金の保証は11 |
| R76 | 固定応答の採用と Goal 受領を分離 | GoalDelegationTest.destinationFailureRollsBackTheCheckpointAckAndRedeliveryOnlyReadsTheSavedVersion | PASS | 不整合は再送せず9-Bで照合 |
| R77 | DAG の元 graph と親受付の責務を限定 | C2、A.graphSlotsSurviveRedeliveryAndFenceOneBranchWithoutClosingItsSibling | PASS | Goal 配下並列は対象外。別設計が必要 |
| [R78](implementation-progress/review-r78-r82.md) | 採用済み依存入力は Local に限定 | C2、L.graphGuardsTheOriginalAdmissionBeforeReleasingDependencies | PASS | HTTP 後続は順序制御のみ |
| R79 | 割込に依存せず枝を先に停止 | A.dagStopPrecedesDelayedWorkerEvenWhenItIgnoresInterrupt、L.graphStopsABranchAfterSelectionBeforeClaim | PASS | 稼働中の外部停止は別確認 |
| R80 | graph、受付、実行と証跡を関連付け | L.graphDoesNotIssueAnIndependentChildAfterAnUncertainTransfer | PASS | 片側復元は9-B |
| R81 | 過去完了と現在の証拠を区別 | L.graphHistoryRequiresCurrentEvidenceAcrossAllThreeStores | PASS | 欠損時は保留を維持 |
| R82 | DAG 読取・照合の責務と測定条件 | [検証](implementation-progress/review-r78-r82-verification.md) | PARTIAL | #699・#716 で長期負荷を測定 |
| [R83](implementation-progress/review-r83-r87.md) | C の予定 writer と S 世代を照合 | schedule-writers.py、C3 | PASS | 9-B で旧プロセスを含め確認 |
| R84 | 未受付の拒否と発行後不明を区別 | P.scheduledPlanPinsApprovedContentAndGrant(wrong / disconnect) | PASS | 不明は自動再送不可 |
| R85 | 次回 permit を予定行から再生成しない | C3、L.lostStartHistoryBlocksTheOriginalFiring | PASS | 別 boot の再付与は対象外 |
| R86 | 時刻と先行証拠を直前再確認 | P.scheduledPlanPinsApprovedContentAndGrant(priorSeal / priorParentUsage / priorStop)、[時刻試験](implementation-progress/review-r83-r87-verification.md) | PASS | 実配備時計は11 |
| R87 | 予定管理と共通受付の負荷 | C3、同検証記録 | PARTIAL | #701・#716 で多重発火を測定 |
| [R88](implementation-progress/review-r88-r92.md) | DotHost が拒否と claim 後の不明を区別 | L.dotAdmission / dotFaults | PASS | 実環境での容量は #704 |
| R89 | WAITING と元 Session の再開証拠 | L.dotResumeProof / dotContinuity | PASS | 旧再開との競合は9-B |
| R90 | 否定的判断も独立保全 | L.dotHumanEvidence / dotFacts | PASS | 復元で受領を新設しない |
| R91 | 部分確定と POLL / HOST の所有権 | L.dotOpening / dotRouteFence、dot-writers.py | PASS | 9-B で旧配備と保留を照合 |
| R92 | Dot 履歴・運用費の追跡 | [検証](implementation-progress/review-r88-r92-verification.md) | PARTIAL | #704・#716 で分位を比較 |
| [R93](implementation-progress/review-r93-r97.md) | P/D の効果別に復元を検査 | D3 | PASS | #706 の外部保証が必要 |
| R94 | 採用済みでも提示時に配送証拠を確認 | P.sourceReview | PASS | 実配送は #706 |
| R95 | Policy 再拡大で期限を延ばさない | P.sourceStops | PASS | 実応答先の寿命は #706 |
| R96 | RPC 書込境界で元世代と現在権限を検査 | PlanAppServerRpcTest、D2 | PASS | 実機は #706 まで無効 |
| R97 | 有効化と性能を別管理 | [検証](implementation-progress/review-r93-r97-verification.md) | PARTIAL | #706 は必須、#707 は長期測定 |
| [R98](implementation-progress/review-r98-r102.md) | 指摘別引用、資料版と履歴 ID | ReviewReportTest、P.fixedReview(multi-evidence) | PASS | 全資料の意味検証は R36 |
| R99 | 解消申告と確認履歴を分離 | P.fixedReview(repo-rerun)、[指摘履歴の試験](implementation-progress/review-r98-r102-verification.md) | PASS | 9-A で旧形式を評価 |
| R100 | 過去の受領・停止後も評価証拠を再検査 | P.fixedReview(audit-stop-child / restore-backup) | PASS | 欠損は本文非開示、9-B |
| R101 案B | 宣言 repo SHA と資料 digest を区別 | P.fixedReview(repo-evidence / blank-repo) | PASS | Git 実体との一致は UNVERIFIED。9-Aで比較 |
| R102 | 固定レビュー履歴の長期評価 | 同検証記録 | PARTIAL | #709・#716 |
| [R103](implementation-progress/review-r103-r107.md) | 独立証拠欠損時も停止を保全 | F.stopWithMissingEvidenceClosesAdmissionAndPreservesGap / noSuccessfulAcknowledgementWithoutAnyDurableStop | PASS | 9-B で停止部分確定を復元 |
| R104 | ImplementationLifetime、期限と失効の非復活 | F.observedExpiryCannotBeRolledBack / revokedRunCannotBeResurrectedByPermissionOrClockChange | PASS | 実 Host 時計と失効伝播は11 |
| R105 | 基準・差分・固定検査の根拠必須 | F2、R109 | PASS | 固定 recipe 以外は個別実証 |
| R106 案B | 次版は別登録の合成 repo | F.revisionTwoOwnsAnotherRepositoryAndCannotReplayRevisionOne / nextRevisionCannotClaimRejectedRepository | PASS | 旧 Worktree の処分不可。9-Aで棚卸し |
| R107 | Git・成果と履歴の長期評価 | [検証](implementation-progress/review-r103-r107-verification.md) | PARTIAL | #713・#716 |
| [R108](implementation-progress/review-r108-r112.md) | 同一原資競合、停止と復元 | 横断表の12契約 | PASS | 全組合せ負荷は #716 |
| R109 | 手動固定レビューから合成 Git まで | P.acceptedReviewProceedsToIndependentImplementationAndMerge / stoppingReviewFencesItsApprovedImplementation | PASS | production Host 無効、10-F・11 |
| R110 | 現行契約と当初計画の区別 | 本表、最終総括、リンク照合・再レビュー | PASS | 変更時に対象 SHA を更新 |
| R111 | [9-A〜E の依存と段階](../agent-delegation-phase1/phase1-f/phase-09-roadmap.md) | 上位依頼と個別5件を照合 | PASS | 9 は全て未着手、Release U2 以降 HOLD |
| R112 | [横断評価 #716](https://github.com/mikoto2000/rei/issues/716) | 関連7件と #706 の分離を確認 | PASS | 登録のみ。長期運用は UNVERIFIED |

## 確定方針と過去から引き継いだ条件

[利用者判断](../agent-delegation-phase1/confirmed-decisions.md)、[P8-U1](confirmed-decisions.md) と下記レビュー記録を使用した。同じ試験が複数の既存契約を通る場合は同じ行にまとめた。Phase 8 が呼び出さない機能の追加認定は行わない。

| 要求 | 継承内容・実装根拠 | 検証根拠 V | 判定 | 残件・担当・解除条件 |
|---|---|---|---|---|
| U1=B | 自動委譲は既定無効。明示した用途と Grant だけを有効にする | B3、C1〜C4 | PASS | 実配備は11まで閉鎖 |
| U2=B | Strict は強制できる予約・枠だけ。Observed の欠損は不明 | A2、R65、D3 | PASS | Provider 課金は未実証 |
| U3=B | 元の UNKNOWN を照合、独立新規は別の人間決定 | [Plan の製品契約](../agent-delegation-phase1/implementation-progress/phase-05-product.md)、P の通信断、B4 | PASS | 自動再実行不可。旧所有は9-B |
| U4=C | 共有データ、未確定記録、利用者の成果を保全 | [所有境界](../agent-delegation-phase1/phase1-f/workflow-and-rollout.md)、F1、R111 | PASS | 旧専有物の実処分は9-E後の別承認 |
| P8-U1=C | 別主体の独立評価が必須。異なる実効モデルの要求だけ Policy で調整 | F2、R109 | PASS | 実モデルの証明は11 |
| [R1〜4](../agent-delegation-phase1/review-resolution.md) | R1 不明と曝露、R2 Agent・Role、R3 操作別恒常許可、R4 親子 Run と永続受付 | SqliteDelegationLedgerTest、DelegationConfigTest、B3、A1 | PASS | 新規 Role や実接続は別認定 |
| [R5〜9](../agent-delegation-phase1/phase1-d/review-r5-r9.md) | R5 発行認可、R6 handle 前停止、R7 一系統の観測、R8 外部拘束と追加枠、R9 Java の生成境界 | A2、B1、D3、SqliteDelegationLedgerTest、PackageArchitectureTest | PASS | 実際の停止・費用は11 |
| [R10〜15](../agent-delegation-phase1/phase1-e/review-r10-r15.md) | R10 登録、R11 lifetime、R12 設定失敗・停止、R13 Role 出力、R14 業務入口、R15 モデル取得の副作用分離 | DelegationAdministrationTest、DelegationConfigTest、B2・B3、E1・F2 | PASS | 実利用権の確認は11 |
| [R16〜18](../agent-delegation-phase1/implementation-progress/review-r16-r18.md) | R16 処分範囲、R17 Host 操作、R18 段階別の特性化 | [現行契約](../agent-delegation-phase1/implementation-progress/phase-02.md)、F3、R111 | PASS | 旧機能の切替は9 |
| [R19〜24](../agent-delegation-phase1/implementation-progress/review-r19-r24.md) | R19 登録接続、R20 実行直前の再検査、R21 MigratedAgentIds、R22 直接 FS と Host、R23 共通 CLI、R24 最終版で再検証 | L、DelegationAdministrationTest、D1、V の全体回帰 | PASS | R21 の撤去は9-D、実隔離は11 |
| [R25〜32](../agent-delegation-phase1/implementation-progress/phase-05-product.md) | R25 人間承認、R26 共有予約、R27 保護保存、R28 発行 owner、R29 不明・停止、R30 分割・修復、R31 CLI、R32 回帰 | P.approvedShellPlanUsesClaimedTransportAndNeverReissues、B2、SqlitePlanDispatchOwnershipTest、R109、最終検証 | PASS | 当時の品質記録は履歴。実配備の証明は11 |
| [R33](../agent-delegation-phase1/implementation-progress/review-r33-r36.md) | 使用済み口座・旧領域を拘束 | B4、SqlitePlanDispatchOwnershipTest | PARTIAL | 実移行は9-A〜C。R34 は上の七判断 |
| R35 | FixedSnapshotBackend、FixedSnapshotOperation の共通化 | P の外部5種、[共通範囲](../agent-delegation-phase1/implementation-progress/phase-07-b-backend-sharing.md) | PASS | 個別 transport・停止証明を保持 |
| R36 | グループをまたぐ意味検証 | E1 の資料・引用検査まで | 対象外 | 将来の独立した意味検証が必要 |
| [R38〜40](../agent-delegation-phase1/implementation-progress/review-r37-r40.md) | R38 SnapshotObservation、R39 最短期限、R40 Runtime の同一性。R37 は上の四認可 | P.anApprovedTurnUsesTheShortestRemainingDeadline、P.approvedAppServerTurnUsesOnlyItsOwnedChannel、D3 | PASS | 配布物差替え対策の実証は11 |
| [R41〜45](../agent-delegation-phase1/implementation-progress/review-r41-r45.md) | R41 後着会計、R42 プロセス回収、R43 支払主体、R44 Native 制限、R45 証拠作成支援の留保 | P.copilotDisconnectAfterIdleKeepsEvidenceAndExposure、CopilotRuntimeTest、[検証記録](../agent-delegation-phase1/implementation-progress/review-r41-r45-verification.md) | PARTIAL | R41 限定回帰。R42・43 は実配備前、R44 は11、R45 は将来の UX |
| [R46〜50](../agent-delegation-phase1/implementation-progress/review-r46-r50.md) | R46 隔離証明、R47 入力中失効、R48 子孫、R49 CLI 契約、R50 共通化の境界 | CodexCliProcessTest、CodexCliEventsTest、P.codexCliUsesOnlyItsApprovedProcess | PARTIAL | 管理 Fixture まで。OS・実 CLI の配備条件は11 |
| [R51〜55](../agent-delegation-phase1/implementation-progress/review-r51-r55.md) | R51 usage 単位、R52 証拠、R53 追加実行、R54 購読、R55 単一曝露 | ClaudeCodeEventsTest、P.claudeCodeUsesApprovedSessionAndRetainsUncertainUsage、ClaudeCodeReviewsTest | PARTIAL | 購読同等性は9-A、原資分割と実配備は別証明まで禁止 |

## 六つの Backend と未移行領域

[能力表](backend-capability-matrix.md) の管理経路に限定。ここでの PASS は試験構成での非回帰であり、上位 Caller からの発行許可とは区別する。

| 対象 | 現行根拠・範囲 | 検証根拠 V | 判定 | 差と後続の解除条件 |
|---|---|---|---|---|
| Rei Local | LocalAgentBackend、選択した親・業務、F の提案と評価 | L、F1〜3 | PASS | 任意 Tool なし。11 で実効予算と隔離 |
| Plan HTTP | PlanShellExecution、管理 Grant、固定資料 | P、A1〜E2 該当行 | PASS | 動的資料の自動開示不可。9-B で旧口座を復元 |
| Codex App Server | 手動固定、D は制御 RPC | P.approvedAppServerTurnUsesOnlyItsOwnedChannel、D1〜3 | PASS | 実 Runtime の追加開示は #706 まで無効 |
| Codex CLI | 管理プロセスで固定入力 | P.codexCliUsesOnlyItsApprovedProcess、CodexExternalAgentExecutorTest | PASS | 旧実装委譲や repo 操作と差あり。9-A で比較 |
| Claude Code | 登録 Session の手動固定 | R51〜55 の試験 | PASS | 購読・継続を代替しない。9-A |
| Copilot SDK | JVM 限定、手動固定 | R41〜45 の試験 | PASS | 10-D Tool、10-E 継続・自動、10-F 実装の個別試験と11の Native 採否が必要 |
| 旧入口・実装 Workflow | 旧 owner と記録を維持。新規は個別選択のみ | 旧 Executor、SubAgentDagServiceTest、[移行条件](phase-boundaries.md) | PARTIAL | 9-A〜E で調査・復元・対象別切替・撤去判定・処分準備。別決裁が必要 |
| 実配備・長期運用 | 通常配布で Host を有効化しない | 静的検査と制御試験のみ | UNVERIFIED | 11 の実機・依存・認証・停止検証、#716 の横断測定 |
