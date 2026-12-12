# 8-A　上位実行と Activation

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
