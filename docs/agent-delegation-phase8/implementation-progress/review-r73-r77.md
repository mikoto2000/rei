# Phase 8-C1 独立レビュー対応 R73〜R77

[初回実装](phase-08-c1.md)の限定 Goal Caller に適用する。変更前の観測と今回の再試験は [初回検証](phase-08-c1-verification.md) と [再検証](review-r73-r77-verification.md) に分ける。C は Goal と Checkpoint の同じ DataSource、S は storage.db。認可・Grant・Operation・課金原資は 8-A、8-B の正本を継続使用する。実環境は NOT READY。

| 指摘 | 調査結果と今回の判断 |
|---|---|
| R73 | 起票保存後に他の writer が閉鎖しても選択成功が返った。仮登録と永続再検査を分け、失効した permit は閉鎖する |
| R74 | ケース A。元受付の再配送・業務再評価・再開時の権限制約を満たす。動的な追加委譲を提供するとの解釈は採らない |
| R75 | 親 callback が commit 例外を吸収すると PREPARED のまま S の予約が確定し得た。commit 成功後だけ移管済み receipt を渡す |
| R76 | 件数だけでは別版、旧世代、欠けた採用、停止版の混同を検出できなかった。保存時と復元時の両方で照合する |
| R77 | C1 の逐次移管と DAG の並列移管の境界を確定。[8-C2 依頼書](../implementation-briefs/phase-08-c2.md) に反映。DAG は未実装 |

## R73

[GoalDelegations](../../../src/main/java/dev/mikoto2000/rei/goal/GoalDelegations.java)、[GoalRepository](../../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java)、[GoalLoopService](../../../src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java) の順に所有条件を確認した。`selections` は JVM 内で現在の実行能力を保持する。永続起票だけから再構築できない。

| 境界 | 成立条件と停止の効力 |
|---|---|
| 選択前 | 人間所有の新規 READY、attempt 0、期限、固定入力、local-shell、既存の設置と現在 Policy を確認。Goal と Checkpoint の DataSource が同一であることを要求 |
| C 起票 | `goal_delegation_origins` に Goal ID 一意、乱数世代、定義指紋、主体・Policy・期限・世代・入力列を含む revision を保存。元 Goal の一致を同一 transaction 内で検査。競合 writer は SQLite 上で直列化される |
| 公開 | `putIfAbsent` 直後は ready=false。現在権限と設置を再検査し、個別 permit の下で同じ世代・revision、run 未設定、未凍結を条件に更新して Goal・定義・期限を再読する。この最終 C commit が選択確定点。成功時だけ ready、失敗した仮登録は同じインスタンスだけ除去。保存済み起票は再利用しない |
| claim と開始 | 元 Repository の ready かつ非閉鎖 permit、元 Goal、期限と未使用の起票が必要。claim token で親を所有し `beginAttempt` が C で run、attempt 1 を一回だけ結ぶ。別 Repository は選択を検出しても能力を借りられない。再開用の別 Run にも移植しない |
| Dispatch と open | [GoalChatGateway](../../../src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java) から正規の親へ渡す。Project、root パス、Session、親 Run、WEB・EXCLUSIVE、Checkpoint を照合。個別 permit の下で open と commands の保持を一回に制限。root は従来の Goal ID と Project に基づく同じキーを使う |
| root 生成前の停止 | 同一 JVM は closing を設定し、C の未束縛起票を凍結。別 writer の先行凍結も現在性検査と registered の条件更新で検出。遅延 Dispatch は外部発行に到達しない。登録途中で正本が揃わなければ不明として設置を閉じ、別 root を作らない |
| root 生成後の停止 | open との調停後、permit モニタを離して R56 の stop を呼ぶ。独立 pending、C intent、S の epoch 更新と閉鎖・stop version、C 確認、独立 done。S の閉鎖 commit が発行・採用フェンス。既発行は追跡する。別 Repository も C で元 root の停止確認が取れるまで業務凍結を完了できない |
| 現在性喪失 | Dispatch の検査で世代・定義・stage・run・token・期限・親設置・Policy・移管済み枠を確認。失敗は closing に固定する。後から単一 callback が再び成功しても発行不可。root 閉鎖を確認して凍結後にローカル参照を除去する |

最終 C commit 後の停止は正当な後続遷移。先に停止が確定した選択を成功させない。先に commit した起票があっても選択成功は保証されず、能力を失った起票は照合・取消対象となる。別インスタンスが凍結すると元プロセスに参照が残り得るが、C の状態と親設置を通過できない。

選択時は個別 permit → C、open 時は permit → ParentBoot → 既存の C / S 処理。C writer から permit モニタや ParentBoot の外側排他を取り直さない。claim は ready / closing の可視性と C の条件を使用。停止の子通知も親排他外で行う。試験 hook は package 内の選択境界のみで、検査の省略や実行能力の注入は行わない。未選択 Goal は通常の Host 選択規則を維持する。

## R74

**判定はケース A。** [正式依頼](../implementation-briefs/phase-08-c1.md)、[Goal 契約](../goal-dag-scheduler-dot-integration.md)、[受け入れ表](../test-strategy.md)、[能力表](../backend-capability-matrix.md)、[工程境界](../phase-boundaries.md)、[依存順](../implementation-roadmap.md)、[8-A](phase-08-a.md)、[8-B](phase-08-b.md) と初回依頼 13.2・19 を照合した。C1 は再評価でも同じ物理予算、起票・受付の継続性、先行 UNKNOWN と達成条件の維持を要求する。元の発行権限を証明できない再開は照合に限る。正規の別要求には別 slot が必要で、同じ Task を含む固定列はこの要件も満たす。別 Run での追加発行や再評価からの自動起票は必須条件に含まれていない。[通常 Goal](../../persistent-goal-loop.md) の反復・修復を限定経路の選択で上書きしない。

| 設計・受け入れ条件 | 実際の挙動 | 試験例 | 判定 |
|---|---|---|---|
| R57 / CX 元受付・応答消失 | 同じ slot と入力、現在権限で同じ採用済み版を再提示。停止後は照合のみ | `destinationFailureRollsBackTheCheckpointAckAndRedeliveryOnlyReadsTheSavedVersion`、`corruptAckCannotBeReplayedAsACompletedTool` | PASS |
| C1 固定順と再評価 | 同じ Task でも正規の次 step は別受付。未達で追加作業が要れば BLOCKED。後日ファイルを検証し、子を増やさず達成可能 | `distinctStepsCanRequestTheSamePurposeButAThirdCannotBeInvented`、`unmetGoalCanVerifyLaterWithoutAnotherDebit` | PASS |
| 先行 UNKNOWN、再起動、取消後 | ファイルが揃っても未受領なら `delegation_reconciliation_required`。権限・使用量・曝露をリセットしない | `goalNeedsExplicitSubjectAndOneDebit` の disconnect / POSSIBLE / stop、`lostOwnerAndNewBootReconcileWithoutRestoringWork` | PASS |
| A2 権限縮小、停止・遅延 | 失効後の開始と受領を拒否。停止後も会計は元枠へ | `aRevokedPermitCannotBeResurrectedByARecoveredCallback`、`cancellationAfterAdoptionFencesGoalReceiptButKeepsLateUsage` | PASS |
| B2 同じ原資・最終一枠・分割 | 親と共通の Goal 枠、Attempt 初回だけ debit、別 Goal にしても Grant lifetime を増やさない | `concurrentOrdinaryCallAndChildCompeteForTheSameFinalGoalSlot`、`goalReservesOneOrdinalPerGroupAndRepair`、last と 8-B の複数目的競合 | PASS |
| 正常達成 | 全件照合後にも既存の file / stage / completion gate を通す | `goalUsesOnePinnedChildBeforeIndependentVerification`、`existingLoopVerifyAndPostChatCompletionBothUseGate` | PASS |
| pause・wait・resume | PAUSED / WAITING_APPROVAL と CANCELLED を区別。別 Run の再開は RECONCILE_ONLY。通常 Goal は既存の待機・明示再開を継続 | `pauseAndWaitPreserveTheOriginalRunWithoutASecondStart`、`waitingRetainsGoalClaimAndOriginalReservationUntilContinuationCompletes`、`shellRequiresAcknowledgementAndResumesUncertainGoalOnlyExplicitly` | PASS |
| 通常の反復と上限 | 未選択時の修復、再開時に枠を戻さない契約を維持 | `failedSavedTestIsClassifiedAndRepairedThroughExistingLoop`、`budgetSurvivesRestartAndExplicitResumeNeverReplenishesIt` | PASS |
| 動的追加起票、複数開始世代、並列 | 固定外の入力、追加開始・並列、Strict token は拒否。通常経路への自動降格なし | `neitherAChangedOrderNorParallelToolsCreateACommand`、`invalidBatchSizeAndStrictTokenLimitCannotSelectTheLimitedHost`、`selectedOnceAndBoundToOriginalOwner` | 能力は非対応。拒否試験 PASS |

1〜16 件は一つの開始で事前に固定した入力列の長さ。`max_runs` は Goal の attempt 上限、`max_calls` は親モデルと子が共有する累積呼出上限。Plan の各予約 ordinal も 1〜16 で、入力件数と課金単位は別。C1 は一つのモデル step に一つの `delegateTask` を対応付け、step と ordinal 0 から目的 slot を識別する。最後の成果確認に必要な親呼出も消費する。残りの run や calls は新しい起票許可にならない。固定列を使い切った後の追加要求を拒否し、修復可能な未達の次回開始は `delegation_reevaluation_required` で止まる。他の未達や予算枯渇は既存の理由を保つ。

新しい発行が必要な場合、現行の選択を復活させる操作はない。U3 の独立再実行を再配送で代用しない。将来の追加起票には、正規の発火決定と永続世代、元 root 継承または正当な別発火、固定計画 revision、現在権限、人の新決定または適用可能な Grant、Goal 残枠、Grant lifetime / per-activation、共有原資と先行不明、独立記録、停止・復旧・宛先 receipt の再設計と試験が必要。C2 の並列化で暗黙に解禁しない。

## R75

[親側の実行と停止](../parent-host-contract.md) と [GoalDelegationReservations](../../../src/main/java/dev/mikoto2000/rei/goal/GoalDelegationReservations.java) を維持する。呼出上限の消費、親ラッパーの受理、子の実行開始、Provider の実課金を区別する。C と S をまたぐ分散 transaction はない。

| 保存・実行順 | 部分確定時の扱い |
|---|---|
| 1. 元 command を claim し、子の独立記録、S の admission、C の bind。S で Local は local_reserved、Plan は reserved を 0 → 2 | 2 は準備中。同じ child / Attempt で 0 から取り直せない。予約なし、物理枠消費済み、移管済みのいずれかを C で確認 |
| 2. 親の正規予約 callback から元 Goal モデル予算へ到達。repair 留保と親の独立制限は維持 | callback に到達しない拒否は Goal 消費なし。親ラッパーのメモリ値から C の消費有無を推定しない |
| 3. C の prepare で receipt と元 project / goal / run / attempt / ordinal / digest を固定し、同一 transaction で used を加算 | INSERT または減算直後に transaction が失敗すれば両方 rollback。prepare が確定してから commit が失敗すれば PREPARED のまま既消費。通常呼出も同じ used の条件更新で最終枠を競う |
| 4. 別の C transaction で COMMITTED へ遷移。その成功後にだけ Charge が receipt を保持し、親成功後 `charges.putIfAbsent` | 親が例外を吸収して true を返しても PREPARED は渡さない。commit 後に false / 例外、二回目の transfer、メモリ登録前の中断でも消費を残す。既消費分の再加算・自動返却なし |
| 5. 必要 ordinal の予約が揃って S で 2 → 1。発行前に現在性と元予約を再検査 | S 更新失敗は 2 のまま停止。1 でも権限失効なら新規発行不可。Local の購読、Plan の claim・実送信を区別。Attempt 初回 debit、Operation ごとの記録、独立 op 証拠を従来どおり使用 |
| 6. 後着使用量は元 receipt に反映 | 未報告、報告済み不明、既知量を分ける。Local は累積値を二重転記しない。会計の追記は停止済み成果の受領権限を再開しない |

`ScopedValue` は対象 Repository 内の同期的な一回の予約呼出に限定。claim オブジェクト、親 Run、worker と attempted を検査し、子による再入、同じ口座の別 Goal、別 worker に移管しない。束縛を継承しない executor の通常呼出は普通に一枠消費し得るが、元 worker に必要な receipt は生成されず子開始不可。例外終了後は動的束縛が外れる。receipt キーは admission receipt と 1 起算 ordinal、C は (attempt, ordinal) も一意。先に登録された key を再取得せず、後発 worker は永続記録を照合するだけ。

**照合手順**　本人が `/goal progress <goal-id>` で `remainingCalls`、世代、run、root、受領、`transfers` を読む。最大 16 step × 16 枠。`UNREPORTED`、`UNKNOWN`、`OBSERVED` を分け、未報告の tokens は null。`remainingCalls` は物理残枠で、新規発行の許可を意味しない。`/subagent activation show <root> --format json` で子 ID、Attempt、reserved、localCalls または operations、停止、部分使用量と未確認外部実行を照合する。Plan は元の Grant と Attempt も確認する。親の一時カウンターは再起動で再構成せず、C・S の記録が優先する。`releaseBeforeCommit` は現役の未報告 PREPARED のみ。`releaseClosed` は既存の verifier が主体・Attempt・計画に対して未発行を不可逆に閉鎖した後、未報告かつ未解放の元枠だけを一回戻す。限定 Caller による自動解放はない。停止、応答損失、タイムアウトは未発行証明にならない。

## R76

### 保存順序と復旧

1. [ParentActivation](../../../src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java) が権限と root を確認し、Local の一購読または Plan の共通 Attempt COMPLETE を条件に S の admission を adopted にする。保護応答を保存し version 0 → 1 を一回だけ確定。C の command に元の参照と本文 digest を保存する。ここで障害があっても Goal 受領は未確定。
2. Checkpoint 保存時に親排他下で S の root、child 証拠と投影権限を再検査する。[PersistentCheckpointRepository](../../../src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java) が head・revision・event key を進め、`raw-results:` の場合だけ [CheckpointParentOrigin](../../../src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java) が同じ C transaction で step.ack、元 SAVED command の ACK、`Dispatch.receive` の Goal receipt を順に確定する。元 token、RUNNING、未凍結、step 前件数を検査する。
3. Checkpoint の transaction manager が返す DataSource と Goal の DataSource のオブジェクト同一性を選択時と reader 接続時に要求する。`receive` は現スレッドの実 transaction とその resource 束縛を要求し、同じ Spring JdbcClient の接続管理に参加する。URL だけ同じ別 DataSource は拒否。receipt 挿入前と挿入後の SQLite 障害の双方で、revision、ACK、Goal 受領がすべて戻ることを試験した。S の採用・固定版は戻さない。
4. 同一の稼働中 root で権限・保護参照と内容が一致する時だけ元版を再提示する。業務側は受領を一意に記録する。別 Run、停止後、片側欠落時は再配送で実行・採用・投影・予約を再開しない。新たな ACK、別回答、別 Grant、別 Backend、UNKNOWN の自動解除を使わない。

### 照合する正本

| 正本 | 比較内容と失敗時の扱い |
|---|---|
| C の Goal・起票・attempt | ID、Project / Session / principal、元 Run、attempt、定義、revision、世代、必要件数。達成の writer 内で現在の Goal・計画定義も再計算。現在の stage と claim token は稼働中に検査。終了後の token を再利用しない |
| C の Checkpoint | 元 task、lease owner、step と前 step の ACK 順、slot、ordinal 0、元 input、command / admission receipt、version、response、digest、ACK revision、`raw-results` の run / session。ACK 数、受領数、S から引ける ACK の一致と連続した prefix を検査。受領のない未確定 CLAIMED / SAVED は完了に数えない |
| S の共通 admission | [GoalAdmissionProof（R81 で ParentAdmissionProof に共通化）](../../../src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java) で root と slot から receipt を再計算。Local の元 child と一購読、または Plan の child・Attempt・計画・完了、Grant 系列・版・発火・debit と発行済み Operation の独立証拠を検査。reserved=1 は対応する全 ordinal の C COMMITTED と照合 |
| S の保護応答 | scope 内の元参照から size・SHA-256 を検査して読み、応答文字列の既存方式の digest を計算し C と照合。採用欠落や version 欠落時は代替版を作らない |
| 独立記録と停止 | [ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) が設置、root / child と Key の hash、pending / done、C の確認と S の epoch・stop version・request・元 revision を照合。復元時は既存 R56 の中断停止を同じ request で確定。S に対応しない独立記録でも設置を拒否。復元と達成判断で Grant の履歴・現在投影・独立証拠を検査 |
| 結果と会計 | 外部終端、観測小計、欠損量、未確認曝露は既存 Operation 台帳と [ParentDiagnostics](../../../src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java) で確認。Goal 受領や親 ACK は Provider 停止・請求確定の証明には使えない |

`pending` は受領件数だけで解除しない。停止確認済みの S 証拠を C の業務 writer より先に取得し、最後の C 内容照合を同じ業務 transaction に参加させる。既存の verifier、stage 条件、所有権を満たした場合だけ COMPLETED へ進む。実行中も次モデル、子 callback、応答再提示、ACK 前に既存 prefix を照合する。`progress` は `NONE`（未受領）、`PARTIAL`、`MATCHED`（全件の内容一致）、`UNVERIFIED`（reader 不在）、`INCONSISTENT`（照合失敗）を表示。`frozen`、`recovery` と業務 status / reason を合わせて読む。MATCHED だけで Goal 達成にはならない。保留を読めた照会は 0、別 Run の再開拒否は 6、別 owner は 3。

**再起動と互換性**　元の設置、S、Checkpoint と同じ C を照合し、信頼済みホストが `GoalDelegations.attach` で reader を再接続できる。実行 permit は生成しない。reader なしでは達成に使えない。root の導出は既存 `goal/v1` のまま。新規 authority `goal/v2/` に revision・世代・予定数・Goal ID・定義指紋を含め、独立記録にも結ぶ。旧 v1 は既存の起票・停止履歴を保ち、欠けた世代証拠の補完や新規達成への流用は行わない。通常の Checkpoint 履歴整理では新規管理対象の ACK 版を保護し、旧版の整理済み raw-results を遡及要求しない。全履歴の強制破棄は復旧操作ではない。既存の保存上限内で保護対象が増えるため容量不足時は安全側に停止する。S は schema 38、C は既存テーブルを使用。新規 migration、別台帳、データ変換はない。

**負荷と保証限界**　進捗の S 読み取りは各 root の最大 16 件と各 16 Operation、対応する保護本文・独立ファイル・C の照合まで。上限検出用に次の 1 件を読む。一般の進捗で Grant 全履歴を走査しない。prefix を各段階で再検証するので、逐次列全体での比較数は入力件数の二乗に比例し得る。起動時は既存の全 root 照合で同じ原資の Grant 検査を同一復旧処理内に限りまとめる。発行・投影時の検査を省略しない。DB 間の同時 commit、全 DB と独立領域の同時巻戻し、管理者による全証拠改変への耐性は保証しない。

## R77

### 業務境界

| 責務 | 維持する担当と接続条件 |
|---|---|
| Goal | GoalRepository と既存 loop が業務履歴、attempt・stage、物理枠、達成判定を所有する。GoalDelegations は選択、正規世代、permit、親 Dispatch、現在性、予算移管、停止連携、受領と照会を結ぶ。Goal の正規 receipt を所有する |
| DAG | 既存 SubAgentDagService と DAG 保存先が graph revision、依存関係、実行可能性、部分成功、node の状態と受領を所有する。DAG Caller が node ごとに正規起票し、GoalDelegations に graph 遷移を追加しない |
| 共通 | ParentOrigin・ParentCommands・ParentActivation が元受付・再提示・重複排除を担当。Run / Attempt が子、Grant が認可、Operation が発行・終端、8-B が共有原資と曝露、R56 が停止確定を担当。Goal 型を GrantBook や Backend SPI に持ち込まない |

### C2 の受け入れ条件

1. 単独 DAG の元発火、または Goal 配下なら元 Goal・開始世代・root を識別する。graph ID と固定 revision、node ID と正規起票の世代、callerPath、永続 hostSlot、ordinal、固定計画 digest を関連付ける。別 worker や resume で node の root を作り直さない。同一 node の再配送は一受付、同一キーの別入力は競合。
2. Goal 配下は元の物理予算と親予算を重複排除し、node と ordinal ごとの Goal 予約 receipt、子 Run / Attempt、Grant lineage と承認 revision、Operation へ対応させる。共有原資と Goal の最終一枠を別々に競わせ、C 部分確定、S の予約、後着 usage、別 thread の所有者を検査する。worker 数で枠を増やさない。動的スコープやメモリ Map だけでは証明にならない。
3. 全体停止と node 停止の版、全祖先の閉鎖、採用と応答版、node 受領と Goal 受領の各確定点を区別する。依存先は必須結果の検証後だけ解放。部分成功後の停止では未発行 wave を止め、既発行は会計・照合を継続する。必須 UNKNOWN を飛ばさず、独立枝の続行は現行依存・権限・予算が許す範囲に限定。部分受領だけで Goal を完了しない。
4. 実際に重複する受付、予算移管、応答版照合に限り transaction と所有権を保持した小さな抽出を検討する。C3 の due と C4 の submission も固有の起票と主体を使用する。C1 の local-shell を転用しない。

今回の完了範囲はこの接続契約まで。C1 の最終独立レビューと統合後、別依頼で C2 の実装と並列試験に進む。
