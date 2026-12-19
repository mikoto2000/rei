# 8-A　上位実行と Activation

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

C1 は [単一開始の root](implementation-progress/review-r73-r77.md#r73) を継承し、[C2 の node](implementation-progress/review-r73-r77.md#r77) による発火枠の再作成を禁止する。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。[R64 の呼出経路と排他順序](implementation-progress/review-r63-r67.md#r64)を維持し、任意 callback からの再入を拒否する。

[既存契約](../agent-delegation-phase1/phase1-f/upper-layer-integration.md)を具体化する案。最初は **親 delegateTask → 既存の単一 Grant の Plan HTTP**。既に製品の親予算、固定入力、承認、台帳と SPI が通る。そこで同一受付の再配送を固定し、次に v1 Local の親接続を同じ画面から試す。手動 Local は親 ID 所有権や副作用の耐久化を保証しないため、既存の親 SubAgent を上書きせず明示的な新入口に限定する。新外部候補は [能力表](backend-capability-matrix.md) で絞る。

## 境界と呼出案

| 所有者 | 受け渡す契約 | 拒否点 |
|---|---|---|
| Caller（chat、Goal、業務等） | 目的、Task、必須成果、許可候補、親上限と既存 owner の参照。受付を所有する既存サービス内で起票 | LLM 引数、HTTP body、Tool call ID、イベント本文から principal や予算を生成しない |
| 上位 Adapter | `UpperAdmission.resolve(currentRun, sourceReceipt, request) → BoundCaller`。ホスト側の登録・実行権、親の現在状態、固定チーム、原資参照を検証。コンストラクタを内部に閉じる | 実行主体・承認者・登録主体の混同、旧 ID の横取り、無効設定、非排他・代理承認を拒否 |
| Delegation | `admit(bound, commandKey, inputDigest) → Receipt`、`plan(receipt)`、`authorize / submit(receipt, expectedRevision)`。[DelegationAdministration](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java) と既存計画生成・台帳を使用。`observe / cancel / reconcile` は receipt から owner を引く | 現在の Policy との積、必要能力・課金原資・期限を満たさなければ副作用前に停止。実行直前・各操作・採用時も評価 |
| Backend | 登録済み型と承認済み入力だけを [AgentBackend](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/AgentBackend.java).start へ。開始ハンドルを待つ間の取消も先に記録 | Backend が Grant・親予算や代替モデルを選ばない。観測先は元 Operation |
| Run / Goal / Job | `projectResult(receipt, resultVersion)` で進捗と検証済みの最小結果を送る。権限・状態を再検査。進捗イベントに本文や秘密を含めない | 業務評価・受領を Run 成功から推定しない。親 Tool は request と許可済み参照まで |
| Workflow / 人間 | request revision に成果参照、評価と採否を別記録。人の操作は認証済み操作面と既存承認へ | 外部実行・受領・Git の目的外流用を拒否 |

提案型はアプリケーション内部の小さな値と既存サービスの追加操作。新たな実行エンジンを置かない。chat 側から delegationplan 内の具体クラスを生成せず、既存 StandingPlanDispatch 等の狭い port を拡張する。

## ID と公開範囲

1. owner は Project ID、正規 root と登録世代、Rei Session、権限を負う principal。別途、起票者種別、実行サービス主体、承認者、親 Run、親取消世代、親予算 ID を記録。既存 Shell は local-shell のまま。他 Caller をこの定数へ変換しない。サービス起動は人が委任した owner とサービス ID の双方を確認。本人性を証明できなければ外部自動委譲不可。
2. `Activation` はホストが許可枠を割り当てた一つの起動。下表の元キーに一意な永続 ID を割り当てる。親の内側で DAG や Job を展開した場合、root Activation を継承し、経路固有 ID は枝の識別に使う。子に新しい per-activation 枠を与えない。
3. `admission` はその中の一つの論理委譲。`(rootActivation, callerPath, hostSlot)` を一意にし、要求の canonical digest を別列で比較。各フィールドを型・長さ・版付きで符号化する。slot は起票元が処理開始前に確定する連番か既存の永続 node ID。再配送で採番し直さない。ホストが同じ入力で二件を明示起票した場合に限り別 slot。Task hash、現在時刻、SDK call ID、配送回数、Run の再生成はキーにしない。
4. `Delegation` は受付 receipt に論理的に対応。Agent、Role と成果 schema、Profile / Policy 版、モデル・宛先・登録世代、課金原資、Grant lineage / 承認版または単発 receipt、固定 Task・資料・実効権限・期限を plan digest に結ぶ。再配送で異なる入力は CONFLICT。同じ入力なら認可済みの状態参照だけ返し、候補を選び直さない。
5. `Attempt` は admission 内の試行番号と既存 attempt ID、子 Run ID を持つ。`Operation` はその中の ordinal と payload digest に対応。例として同じ DAG の二 node、一方に修復一回なら Activation 1、受付 2、試行 2、発行最大 3。Grant 消費は最大 2。worker / lease epoch は担当交代用で件数に含めない。

| 起票元 | 元キー（owner・種別を常に含む） | 枝と slot、継続の根拠 |
|---|---|---|
| 手動 | ホストが対話・API で確定した要求 receipt。既存は保存済み plan | 既存 plan ID / 要求内順序。通信再試行は同じ receipt 必須 |
| 親 LLM | ルート Run のホスト受付 ID。継続で Run が替わっても同じ | 保存済み親 step と検証済み Tool 要求順。プロトコルの再配送を親記録へ対応付けられなければ停止 |
| Goal | goal ID と明示開始世代。再評価・修復・pause で更新しない | 保存した Goal attempt / stage / 目的別 slot。再評価が前件の再試行なら同じ受付を参照 |
| DAG | graph ID と最初の実行世代。親配下なら親 root | graph/node、固定 plan 版。resume 用 execution UUID を除く |
| Scheduler | schedule ID、確定した due Instant と予定世代。イベント起点は保存した event receipt | 同じ発火内の手順。実開始時刻・worker を除く |
| Dot / 固定チーム | request ID とホストの依頼世代。親起票時は親 root | 検証済み member ID と依頼内順序。再 claim・再 submit は同一 |
| 業務 | request と固定業務 revision に対する明示の実行決定 | review / 実装 / 評価の別目的。再評価も別決定が必要 |

起票元に durable slot がなければ、**最初の応答・Tool 実行より前**に親の保存済み step へ受付キーを関連付ける。再起動後に対応が一意でないものは照合専用。同一業務の再作成は元参照と未確定副作用を検査し、作り直した ID に枠をコピーしない。別目的の新規開始はホストの正規操作でのみ採番。Grant 全期間、親全体、口座の制限は残る。

## 既存制約への接続

- [PlanShellExecution](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java).offer は owner.runId を admission に使い、[PlanShellMigration](../../src/main/java/dev/mikoto2000/rei/storage/PlanShellMigration.java) の run は UNIQUE。新規の親制御経路だけ、受付に束縛した一意の**子 Run**を実行 owner とする。外側の現行親を requireStandingParent で検証してから、派生を許す内部経路で子へ渡す。子からの再委譲を許可する変更はしない。親 scope と元 Activation は別の参照として保存。旧 Shell 行や `.local-owners` は変更しない。
- [SqliteDelegationLedger](../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).prepareGranted は shell run の一致を前提とする。照合用 run と debit 用 activation を分離し、後者は台帳が保存済み親関連から解決する。旧行だけ従来の run を用いる。boot、実行 owner、承認と予約 receipt の検査は両経路に残す。新旧で同じ要求を選択可能にしない。
- 初回 dispatch は [SubAgentTools](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java) の sharedLlmReservation と checkActive を渡す。分割・修復を含む全必要 slot の確保後にのみ進む。親の token 厳格上限を保証できない外部経路は拒否。Local は登録接続と既存 Run の Tool / call / token 枠、現在の資格、失効を維持。永続化できない Local 副作用は初回の対象外。会計・別 DB は[保存順序](persistence-and-recovery.md)。
- 権限は固定計画 ∩ 現在の管理者設定・登録・認可 ∩ 親と起票元 ∩ Agent / Role / Profile / Policy ∩ 承認または単一 Grant ∩ 実証済み能力。R39 の期限はこれらの最短と残 lease を各発行で検査。停止・drain は延長理由にならない。

## 親子の順序と復旧

| 事象 | ホスト側の確定点 | 子と通知 |
|---|---|---|
| 親稼働中、子の終端 | 観測保存後に検証、同じ epoch・現在権限で採用 CAS | 結果版を一回投影。親への配送失敗は投影だけ再開 |
| 親正常終了 | 必須子を待つ。先に終了したら新規発行・採用を閉じる | 既採用を保持。未完了子は停止を要求し、後着は監査へ |
| 異常、取消、権限縮小 | 受付閉鎖・epoch 更新を永続化し子を列挙、その後 handle / Runtime へ停止 | 未発行なら閉鎖、POSSIBLE なら UNKNOWN。停止確認と課金停止は別。人に保留を通知 |
| 親 detach | 表示切断だけなら永続 owner が継続。実行権の喪失は上と同じ | 整合した owner の明示再接続のみ。親へ遅延した結果を自動注入しない |
| 子 UNKNOWN、親の投影消失 | 必須依存を待機。独立な枝は別判定 | 同じ operation の観測を重複排除。親がなくても証拠・使用量・曝露を保全 |
| 同時停止と採用 | 同じ版への CAS と親停止フェンスで直列化 | 停止先行なら不採用。採用先行なら採用記録を保持し未配送分を現在権限で抑止 |

再起動は元の owner と Checkpoint revision、親 receipt、残枠、witness を先に照合。`reconcile` は照会・反映だけ。`resume` は安全なホスト再開点から未実行の残工程のみ。`continuation` は確認済み外部 Session の新規 turn を伴い別能力・再認可・追加予約が必要。`retry` は未発行証明または既知の安全な終端がある場合だけ同じ受付の新試行。U3 は人がリスクと独立性を確認して旧 UNKNOWN を残す別計画・新規受付で、保留副作用を共有する場合は禁止。いずれも通常の `/resume` の意味を変えない。試験は [A 群](test-strategy.md)。

上表の異常・取消は [R56 の確定順序](persistence-and-recovery.md#r56-停止の確定と排他)で処理する。要求受付、S 閉鎖、子停止、外部終端、課金確認は別々に表示する。

## R57 親の Tool 要求を固定する位置

### 現行経路の調査

| 現行位置 | 保存しているものと限界 |
|---|---|
| [StagnationChatModel](../../src/main/java/dev/mikoto2000/rei/core/stagnation/StagnationChatModel.java) → [ToolLoopSupport](../../src/main/java/dev/mikoto2000/rei/core/chat/ToolLoopSupport.java).executeResumable | 親の応答を確認し planTools。承認継続等では単一 generation の assistant を persist 後、PendingTools を executePending へ。executePendingWithinBudget は保存した assistant と completed prefix の ID、順序、名前、現在の callback を検査し個別に call。承認中断は prefix を保存。再開側 takePendingApprovalTools からも executePending を通る |
| ToolLoopSupport.execute / [BoundedToolLoop](../../src/main/java/dev/mikoto2000/rei/core/chat/BoundedToolLoop.java) | 通常分岐では persist 後 manager.executeToolCalls へ一括委譲。Exchange が不要な場合は参照なしもある。後者の iteration は batchRejection 後 tools.execute、戻った履歴で次の反復。remaining・ループ回数は永続 step ではない。親の全呼出しが BoundedToolLoop とは限らない |
| [RunExecutionContext](../../src/main/java/dev/mikoto2000/rei/core/stagnation/RunExecutionContext.java).beginDurableTool / completeDurableTool | 境界イベントと要約。[PersistentCheckpointService](../../src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointService.java).beforeBoundary は未解決操作を検査。[ChatExecutionService](../../src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java) が設定した preserveResults には preserveToolResults 経由で**実行後**の履歴・進捗、raw 参照等が届く。[PersistentCheckpointRepository](../../src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java).save の期待 revision・event key はあるが委譲ごとの送達 receipt はない |
| [RunRegistry](../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java) と [ApprovalContinuationStore](../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationStore.java) | 永続 Run snapshot の CAS、承認再開の所有者を利用。Run 終端や復旧 UNKNOWN、承認済み prefix だけから未発行とは判断できない。保護プロトコル参照と業務受付の寿命は異なる |
| [SubAgentTools](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java).delegateTask → managed.dispatch → PlanShellExecution.offer | 現行は親 Run、共有予約と生存検査を伝え、plan の admission は owner.runId。複数要求をそのまま表現できない。下記のホスト専用参照を追加して子へ解決する |

[RunLlmConnectionModel](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionModel.java) は transport の解決前に接続を検査し、実行 context があれば preserveInferenceProgress を呼ぶ。これは接続・予約の進捗で、応答の ordinal はまだない。RunExecutionContext.planTools はメモリ上のリストを置換し TOOL_PLANNED を通知、claimToolId は名前と引数が一致する先頭を取り除き、なければ UUID を返す。StagnationChatModel の callback はこの値で toolCallId を設定し、decorator の有無で開始・完了の通知元も変わる。**いずれの ID も slot の採番根拠にしない**。現在の引数検証は個別 callback 直前も通る。新経路ではこれを残した上で全対象の事前検査を追加する。

### 8-A で追加する最小記録と受理点

1. **応答前**。新経路が使える親に限り C の Checkpoint writer 内で、元親受付・枝、期待 head revision と親実行世代を CAS し次のモデル要求に一つの step 番号を割り当てる。StagnationChatModel で当該モデル反復を準備する時点で、transport 解決・購読・再試行より外側に一つ置く。既存 event key と結び、継続で Run が替わっても同じ元 step を参照。進行中 step を並行採番せず、回答消失時に再生成した出力で置換しない。保存済み結果のある正規の次の反復だけ新 step。既存の未確定要求を迂回する反復は禁止。
2. **callback 前**。対象を明示した親は executeResumable で一括 manager への短絡を使わず、単一の完全な応答、登録 Tool・重複 ID・引数・順序を全件検査。保護した assistant の元参照と digest を固定。executePending の個別実行に入る前に **C の step CAS と全対象 slot、command receipt を同時 commit**。ここがホストの Tool 要求受理点。結果保存後の推定は禁止。保護参照が別保存なら先に保管し、保持権・digest が確認できなければ実行しない。初回は保存可能な委譲だけの batch に限定し、不透明な一括実行・揮発親は新経路を公開しない。
3. C に step（U(origin,callerPath,step)、元 Checkpoint と受理 revision・event key、assistant 保護参照、ordered batch digest、状態）と command receipt（FK step、U(step 親キー一式,ordinal)、U(root,callerPath,hostSlot)）を追加。`hostSlot = 版付き(step番号, assistant 内の元の0始まり位置)`。全件中の位置を保持し、継続時に残件を詰め直さない。Tool 名・入力 schema 版、認可済み owner と宛先、明示指定、Task の正確な文字列、資料参照と順序等を型・長さ付きで canonical 化して hash。重複キー・曖昧な正規化を拒否。外部 call ID、配送時刻や再試行数は含めず相関列に残す。解決後の資料内容・選択版は別の固定 plan digest。再配送で再読込しない。
4. **callback 内**。個別 call の直前に当該 ordinal の内部参照をホストの実行 context に限定して渡す。引数や ToolContext の生 ID を信用しない。既存の permission、実行回数、外部委譲後の禁止条件は維持する。再配送なら個別 callback へ入る前に既存 receipt を解決し、Tool 回数も再消費しない。owner・元親・枝・step・入力と R56 を確認し、S で同じキーの admission を検索、なければ一意 INSERT と同じ確定単位で候補・Grant 版・課金原資・保護計画参照を固定。C に S receipt を補記後、子 Run を割り当てる。現行 dispatch は親をそのまま prepare と execute に渡し、execute は frozen.run と owner.runId の一致を検査する。新規受付では親を検証してから保存した子 ID による実行 owner を作り、最初の保護 Snapshot からこの ID と元親関係を固定する。固定後の run の付け替えは禁止。S の Attempt と関連を同時作成し、shell activation・承認・必要な予約が揃うまで claim 不可。既存 receipt は現在権限下の照会のみ。同じ要求の同時配送は一意制約の勝者以外が参照に回る。
5. **応答**。S で元受付に対応する応答版・最小結果参照を固定 → C で command receipt に admission、応答版、保護参照・digest、配送状態を CAS 保存 → callback から返す。親の結果保存で宛先・step・ordinal・応答版に一意な受領を確認し、同じ Checkpoint 更新で prefix と結ぶ。受領前の再取得は現在権限で同じ応答のみ。受領済みなら prefix を再利用。外部通知や次のモデル要求まで exactly-once とはしない。

### 再配送と復旧

| 境界 | 再開時の判断 |
|---|---|
| step のみ、slot 保存失敗 | Tool・親予約・発行 0。元回答を一意に再現できる場合だけ同じ step で受理。別回答・対応不明なら保留 |
| C slot のみ / S 受付のみ | 元の owner、boot の継承根拠、Checkpoint 版系列、event、保護参照・順序・入力を照合。未受付証明と現在権限があれば同じ slot を処理。S 確定済みなら元の固定版を補記。未作成 Attempt の作成は正規 worker が未着手 CAS でのみ行う |
| callback 中断、発行後・応答前 | S receipt → 子・予約・claim・witness を逆引き。reserved=2 は再予約せず、既発行は状態または UNKNOWN の参照を補記。発行・Grant debit・親消費を反復しない |
| 応答保存後・受領不明、承認継続 | completed prefix と C の受領を照合して欠けた応答だけ上記から復元。保存済み protocol と異なる ID への書換えはしない。再生成 ID はホストが元 step と ordinal を証明できる場合だけ状態照会、既存の厳格な replay 検査に通らなければ継続不可 |
| 同じ Task 二件 / 同じキー異 digest | 正規に受理した異なる ordinal は別件で枠を各検査。後者は CONFLICT。類似度で統合・再起票しない。別 owner は存在も非開示 |
| 親停止、古い Checkpoint、対応不明 | 新 slot、実行、採用を拒否。旧 worker は観測のみ。現在権限でローカル照合。Checkpoint / receipt を片側だけ消去しない |

[ToolLoopSupportTest](../../src/test/java/dev/mikoto2000/rei/core/chat/ToolLoopSupportTest.java).assistantPersistenceFailurePreventsToolDispatch と resultPersistenceFailureStopsTheLoopAfterTheExecutedCallback が挟む区間を狭める。[StagnationChatModelTest](../../src/test/java/dev/mikoto2000/rei/core/stagnation/StagnationChatModelTest.java)、[ApprovalContinuationTest](../../src/test/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationTest.java)、[PersistentCheckpointServiceTest](../../src/test/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointServiceTest.java)、[DurableRunRegistryTest](../../src/test/java/dev/mikoto2000/rei/application/run/DurableRunRegistryTest.java)、[SubAgentToolsTest](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentToolsTest.java)、[PlanShellExecutionTest](../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) は既存の比較対象。上記追加記録は 8-A の新規試験対象。
