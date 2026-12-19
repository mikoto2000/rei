# 永続化・発行順序・復旧

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

最終版の S は schema 40。以下の 35〜39 は各段階の設計基準や導入当時の世代を表す。C の業務別形式と S の schema 番号は別管理である。

8-E は [R98〜R102 の契約](implementation-progress/review-r98-r102.md) を適用する。S は schema 40。C の形式2・旧 writer 排除・独立評価・停止後の過去受領の再照合を適用する。

schema 40 のまま [R93 の効果別終端と保存順序](implementation-progress/review-r93-r97.md#r93) を適用する。追加開示の旧記録に独立証跡を遡及生成しない。

8-D で S を 39 から 40 に更新する。応答枠の照合と旧 writer 拒否を含む。 [8-D の適用条件](implementation-progress/phase-08-d.md#永続化と復元)

schema 39 の配送・旧 writer 保護と C 側の世代は[8-C4 の実装記録](implementation-progress/phase-08-c4.md#移行と復旧)を参照。実環境 NOT READY。

予約の C writer は [R83 の世代1](implementation-progress/review-r83-r87.md#r83-保存と配備) を使用する。S が同じ版でも旧 JVM と混在させない。静止点を揃えた保全と新しい boot での照合が必要。

8-C3 の [保存順序](implementation-progress/phase-08-c3.md#発火と保存の順序) と [復元](implementation-progress/phase-08-c3.md#db-と切り戻し) を参照。C に定義・発火の二表を追加する。S は schema 38 と既存の独立保管域を使う。

管理 DAG は [部分確定時の正本](implementation-progress/review-r78-r82.md#r80) と [履歴と現在証明](implementation-progress/review-r78-r82.md#r81) を区別する。schema 38 を維持し、独立保管域の .dag を復元対象に含める。

[C1 受領の復元条件](implementation-progress/review-r73-r77.md#r76) を適用する。新規 Goal の ACK 版は通常の履歴整理でも保護し、旧版の不足証拠は補完しない。

8-B は schema 37 の保存構造を維持し、[schema 38](implementation-progress/review-r68-r72.md#r68) で接続世代を検査する。[独立証跡 v2 の保存順序と片側確定](implementation-progress/review-r68-r72.md#r69) と [旧系列を保留する条件](implementation-progress/review-r68-r72.md#r70)を適用する。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。S と C の対応に加え、[R63 の所有実体](implementation-progress/review-r63-r67.md#r63)を検査する。8-A の時点では schema 36 のまま、旧 Local 使用量は小計と不明を表示する。

以下は 8-0 時点の物理設計案。最終回帰は S の schema 40 と業務別の保存形式を使用し、[横断検証](implementation-progress/review-r108-r112.md)で複数媒体を照合した。当初の基準は [Phase 1-F](../agent-delegation-phase1/phase1-f/persistence-design.md)と schema 35。DB をまたぐ FK や transport と DB の単一 commit に依存しない。

## 正本と writer

| DB / root | 既存の正本 | Phase 8 が保つもの |
|---|---|---|
| S = storage.db | [StorageDatabase](../../src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java).transaction の同一 Connection。[StorageMigrationCoordinator](../../src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java) 28 で attempts / operations / grants / exposure / decisions、29 で snapshots / protected_attempts / preparations、30 で dispatch_routes、31 で shell_activations / grant_requests / verified_plan_routes / review_steps / parent_usage / budget_actions / notices（いずれも delegation_ 接頭辞） | 受付、保護入力、発行意図、終端・採用、Grant と原資の検査を既存 ledger に集約。nested transaction は不可。既存 writer 内で Connection を渡す |
| S の Backend 別 | 32 delegation_app_sessions、33 delegation_copilot_sessions、34 delegation_cli_processes、35 delegation_claude_processes。instance、Claude session 等の一意制約 | 実体ごとの相関・usage・有限観測を保持。汎用の上位 receipt を外部 Session ID として扱わない |
| S の上位 | dot_requests / dot_receipts / dot_audit / dot_resume_intents、conversation_admissions、durable_tasks / durable_attempts | Dot の予約と owner、結果・継続。永続作業 ID はタスク進捗。同じファイルでも別 connection は別 commit |
| M = memory.db | [DataSourceConfiguration](../../src/main/java/dev/mikoto2000/rei/core/configuration/DataSourceConfiguration.java) の dataSource、[DurableSubAgentConfiguration](../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentConfiguration.java)、会話と subagent_checkpoints | graph と全子を既存 transaction で確定。version と owner を維持し、S の受領を別途反映 |
| C = memory-consolidation.db | [MemoryDataSourceConfiguration](../../src/main/java/dev/mikoto2000/rei/memory/configuration/MemoryDataSourceConfiguration.java)、rei_run_registry、agent_goals / agent_goal_attempts / goal_delegation_reservations、agent_schedules 系、tool_approvals、approval_continuations、checkpoint_heads / revisions / event_keys | 同じ DB を使う既存 Run・Goal・予定・承認・再開を正本のまま残す。別の TransactionTemplate で同じ transaction とは仮定しない |
| C 業務 | external_reviews / external_review_continuations、implementation_requests / implementation_acceptance_evaluations | 旧履歴・仕様の所有者は既存 Repository。業務 revision と成果の受領はここに追加 |
| SQLite 外 | [PlanRouteWitness](../../src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java) の managed / retired / op-UUID と支払主体拘束、停止記録、Git refs、専用 Worktree、旧 receipt / .merge-claim | witness は再発行防止。外部成功・課金・全 DB の新しさまでは証明しない。旧証跡を上書きしない |

## 追加案と制約

S 内の論理名には delegation_ を付与する案。ID はホスト発行、U は UNIQUE、必須の複合キーは全列 NOT NULL。FK は同一 DB のみ、履歴の連鎖削除不可。異 DB の参照は発行元 DB 識別・世代、owner、ID、revision、digest と照合状態を保持する。

| 作業 | 追加先・キー | 保存する関連と条件 |
|---|---|---|
| A | S activations (id PK, U(owner,kind,origin,generation))、admissions (id PK, FK activation, U(activation,branch,slot)) | owner は Project / Session / principal の衝突しない表現。親 Run・root・祖先予算・権限版・entry owner・停止版。receipt、input hash、呼出元の永続キー、状態と CAS revision |
| A | S admission_attempts (attempt PK FK attempts, FK admission, U(admission,seq), U(child_run))、projection (U(admission,attempt,result_version,destination)) | execution owner と固定計画、予算参照、取消・投影状態。外部は既存 attempt と同じ transaction で関連。Local は既存子 Checkpoint と Run の参照を admissions 配下の Local 用関連に限定し、架空の外部 Operation を作らない |
| A / C | 元 DB 内に command receipt (U(owner,root,branch,source_step,slot))、受領済み結果キー U(destination,attempt,version) | C の親 step、Goal 開始世代と attempt、予定発火 (U(schedule,generation,due))。M の graph / node。S の Dot は request と member。元 owner の CAS と同時記録。旧行を新世代へ自動昇格しない |
| B | S grant_authorities (lineage PK, scope FK exposure, owner, purpose_ref, active_rev)、grant_versions (PK(lineage,rev), FK authority, U(decision))、grant_history (PK(lineage,event_seq)) | 版に設定・承認 digest、境界、承認者、期限、上限、承認決定 FK。失効、更新、目的・別名の関連を追記。現在投影 grants と一括更新。復元不能な旧版は unresolved 参照のまま |
| B | S grant_uses (attempt PK FK, FK(lineage,rev), root_activation FK)、scope_limits (PK(scope,unit,period))、reservations (PK(resource,unit,attempt,slot), U(receipt)) | use は準備した版の固定、消費本体は既存 grant_debits。物理予算の owner ID を resource とする。全期間は period を固定。PREPARED / COMMITTED / SPENT / RELEASED、額、期限、対応 operation、外部 receipt。既存行で表せる枠に並行する残高を作らない |
| C1 | C 既存 goal_delegation_reservations、必要なら usage 補足 (U(receipt,stream,version)) | UNIQUE(attempt,ordinal) を保持。binding と active claim を一致させる。元の reported を書き戻して再計上しない |
| D | S host_tool_calls (id PK, FK operation, U(operation,instance,thread,turn,call_id))、disclosures (call PK FK, U(parent_operation,send_slot))、disclosure_issues (call PK FK, send_operation UNIQUE FK operations) | K、RPC id、引数・結果の保護参照、状態、owner epoch。開示に固定 frame digest と決定、D、宛先、別送信 operation。承認更新の履歴は別版、送信は一枠だけ |
| E | C review_requests (id PK)、review_revisions (PK(id,rev))、review_findings (PK(id,rev,finding))、review_attempt_links (U(id,rev,purpose,attempt)) | 旧 review ID は任意参照。前指摘、根拠 digest、評価版、保護参照。accept は結果版を指定して一回、変更は追記 |
| F | C の implementation_events に業務 revision と判断を追記。S の親受付・保護保存を再利用 | [実装した制約と保存順](implementation-progress/phase-08-f.md#永続化と復旧)。連番、slot、repo 所有と操作の独立証跡、期待両 ref を照合。旧要求とは別の名前空間 |

追加表のキーは公開名・JSON の順序・nullable 値に依存させない。既存の `attempts UNIQUE(project,session,principal,admission)` は試行ごとの派生キー、`operations UNIQUE(attempt_id,ordinal)` は個別 intent を守る。上位の安定した admission と原簿の admission 文字列を区別する。保護データは owner 別、容量上限付き、通常の CLI・通知は digest と安全な状態だけ。

### 受付と CAS の補足

- 旧行に新しい外部 ID を捏造しない。activation の origin は予定発火のような複合値も含む固定の元キー。Local は `(admission,seq,child_run,checkpoint_ref)` の専用関連と宛先別の結果版を使い、外部 Attempt FK が必要な表には書かない。owner を特定できない揮発 Run は再開不可。
- 親の停止は起票側で新しい slot の割当を閉じ、S の root 停止版を CAS してから子停止を配送する。途中障害では未反映の停止意図も起動時照合の対象。親状態を確定できない間は発行も採用も禁止。lease と同じく停止版を読んだだけでは競合を防げないので、子の claim と採用は root の現行版条件つきで確定する。
- 新規の口座枠は既存 operation / debit から導出できない単位のみ。既存判定と独立した予約表の両方で同じ SPENT を足さない。複数行の読取り競合では writer 取得後に版を検査し、BUSY や CAS 不一致を残枠ありと解釈しない。再評価は同じ receipt に限り、未確定な発行を反復しない。

## 保存順序

1. 元サービスが現在の親状態・世代と一緒に起票を commit。S の同一キーを検索し、未登録なら受付と適用する経路を確定。計画を固定し準備する。既存 owner への再配送は照会だけ。同一 DB 内でも別 writer を入れ子にしない。
2. C の ToolApprovalRepository は人の決定を `DELEGATION_PREPARED` として固定用途へ隔離する。S の approveProtected / prepareGranted で owner、保護 plan、決定 / Grant 版、残期限、予約 receipt を結合。承認待ち、中間 receipt、初回発行時の approval_consumed、業務受領は異なる。承認済み行を汎用の再利用券に戻さない。
3. S で必要 slot の予約意図を先に固定、親原資の writer で prepare / commit、S で受領して READY にする。C の Goal は prepare 時に同じ connection の reserveLlm、COMMITTED で移管。通常 Run は [PlanShellActivations](../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java).reserve の reserved=0 → 2 → 1 と call_slots を維持。2 の途中で落ちたら tryReserve を繰り返さない。失敗は不足分を勝手に補わず保留。別の物理原資は正規順に確保し、どれかが未確認なら発行なし。
4. [R56 の排他順](#r56-停止の確定と排他)で S の writer monitor を先に取得する。C の承認 writer を持ってから monitor を取りに行かない。
5. S の claim 内で時刻・lease / worker / epoch、版、現在の scope 制限、他予約、個別枠、payload を検査。Grant 初回 debit、口座予約の消費化、決定消費、POSSIBLE を同じ commit に含める。既に前払いした枠を再減算しない。現行 claim は既に scope 全体の POSSIBLE を数える。U3 の既存 predecessor 調整は承認された例外に限定し、多 Grant の便宜に使わない。
6. commit 後に現在性を再検査し、独立 witness を同期記録。起動直前の期限と epoch も再確認。外部操作は一度のみ。Application の排他が届かない別ホスト・別 writer は有効化しない。lease 切れは所有権の失効であり、未発行の証明にはならない。
7. 同じ operation と instance の証拠を保存。terminal と validated / adopted を分離。親反映は S の投影記録から、宛先に保存した版別 receipt で重複排除する。現行 reportParentUsage は operation 一件の INSERT 後に親へ反映するため、反映不明なら単純再加算しない。後着補足は stream と checkpoint を別記し、総量と内訳を合算しない。

## 障害表

| 切断位置 | 回復と禁止事項 |
|---|---|
| 受付前後、元 DB だけ確定 | 外部副作用なし。元の安定キーで照合し、既存 receipt を返す。発行許可は改めて検査。キーが復元不能なら自動起票しない |
| 承認準備後・予約前 | 同じ binding の期限内 receipt だけを照合。消費記録があるのに予約がなければ破損扱いで停止。別 plan で承認を使わない |
| 予約後・claim 前 | S で以後の発行を閉鎖し、未発行を証明した枠のみ解放。Goal の未移管は releaseBeforeCommit、移管済みは releaseClosed と UnissuedDelegationVerifier。通常 Run の曖昧な消費は保持 |
| claim 後・witness 前または外部開始前 | POSSIBLE と初回 debit を保持し照合。witness の不在だけで返金・再送しない。開始時刻超過でも同じ |
| 発行後・保存前 | UNKNOWN、曝露・既知量・使用量不明、受付と owner を保全。再取得能力が証明できなければ人のローカル照合のみ |
| 結果保存後・親反映前 | 同じ採用版の投影だけ再開。失効・終了済み親には監査参照だけ。通知先が重複排除できない場合は配達不明を記録 |
| Tool 実行中・実行後・送信前 | K と結果保存の有無を照合。実行不明は再実行しない。保存済みでも元 channel、許可、期限を失えば D を発行しない |
| 開示後の切断 | D の POSSIBLE と追加曝露を残す。後着 usage を関連付け、RPC を再接続して再送しない |
| Git 変更後・DB 保存前 | [期待 OID と claim](isolated-implementation-workflow-design.md)から補記だけ行う。食い違えば隔離 |
| C / M / S の一部復元、独立 witness の不一致 | 対象と祖先の新規発行を停止。受付・承認・予約・debit・operation・外部証拠・適用 ref を比較。最新性を確認できないときは保留。過去の有効状態に戻さない |

## 移行、バックアップ、保持

各着手時に番号を採番。S は coordinator の prepare、[StorageBackup](../../src/main/java/dev/mikoto2000/rei/storage/StorageBackup.java)、migration journal、登録と verify に追加。M / C は既存 Repository の初期化と互換性を検証し、該当 writer で冪等に追加、完了版を照合する。S の版だけで他 DB の更新完了を判定しない。破壊的変換を避け、既存 ID と旧 reader を保持する。

ロールアウト停止下で root / installation、各 DB の世代とスキーマ、owner ごとの最終版・件数、参照 digest、承認失効、全 claim・保護ファイルを manifest にする。8-A の上位経路を開く前に、独立領域へ復元判定用の世代と重要変更（失効・予約移管・受付閉鎖・Git claim）の単調な記録を追加する案。変更前に pending、成功後に対応 digest を記録し、片方だけなら閉鎖する。既存 op-* はこれらを保証しない。全領域が同時に巻き戻された場合は外部の独立証跡か管理者の検証済み復元が必要。未確認なら新規停止を継続。

保持期限後に消去できるのは参照と hold が解決した本文だけ。未確定操作、失効、lineage、残枠、監査・証拠・重複防止キー、未受領成果、Git と checkpoint の参照を retention から保護。運用解除は会計削除と分離。切戻しは新規入口を閉じ既存 owner が照合する。旧バイナリでの書込みや U4 処分は行わない。

## R56 停止の確定と排他

**唯一の発行禁止・採用禁止の確定点は S の root Activation の停止 CAS の commit**。業務状態は起票元が所有する。要求受付と確定の間は許可を出せない。子の終了や請求の確定はさらに別。以下は新経路の要件。

### 現行の内側と追加する外側

- [PlanReviewWorkflow](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanReviewWorkflow.java) の inferManagedDelegation と [FixedSnapshotOperation](../../src/main/java/dev/mikoto2000/rei/delegationplan/FixedSnapshotOperation.java) の開始 callback は [SqliteDelegationLedger](../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).handoff（または handoffFixedInference）に入る。**S の withWriterLock は JVM の synchronized(state)**。その中で現在性検査 → S transaction で claim commit → 再検査 → read 内で scope、Grant、receipt、[PlanRouteWitness](../../src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java).issue と lease を確認 → supplier。supplier 内の [PlanShellExecution](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java) の fence は [DelegationAdministration](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java).withExternalFence（config）→ [ToolApprovalRepository](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolApprovalRepository.java).withPreparedFence（C で prepared 行の条件付き UPDATE）または [PlanStandingGrants](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java).withFence → requireLiveLease → start。claim を承認 writer が包むとは仮定しない。appHandoff、adoptProtected、finishReview も S monitor が外側。S transaction と monitor の寿命を区別する。
- 初回は同一 installation・正規 storage root につき **起動中の排他所有者一つ**に制限。DB の外で改変・複製から保護した所有記録、プロセス排他ロックを boot 中保持し、同一 JVM でも別 boot を許さない。別ホスト、旧 writer 混在、ロック喪失、復元・共有 FS の排他未証明は閉鎖。起動時に旧 worker を fence してから復旧。SQLite の writer や op-* 単独に依存しない。
- その所有者内で開始と停止を共通の**短い排他区間**にする。初回は installation 単位の mutex 一つ。全受付、子登録、各 claim、各 handoff、検証の確定・採用、投影、Local 開始、owner 交代、起票元取消・正常終了・権限縮小の全入口で最外側から取得。親権限更新は同じ排他で先に発行を閉じ、新設定の公開と整合させる。既存承認取消は C fence、設定更新は config、原資停止は S の既存直列化も維持。連動する root の閉鎖を内側から呼び返さない。同じ上位経路を変更する承認・登録・設定の失効入口も、S や C の lock より前に外側排他に参加させる。管理上の独立した停止はそれ自体で拒否条件とし、S に記録された設定や承認の旧写しだけで続行しない。排他を適用できない別 writer のある Caller は対象外。
- 順序は **外側排他 → 起票元の短い照合・更新を完了 → S monitor → claim transaction を完了 → 既存の開始 fence**。採用等は外側 → S monitor → config → C 承認 fence → 同一 monitor 内で S transaction。C の起票更新と承認更新を重ねない。S の開いた書込 transaction から C/M を待たず、C/M の writer・Run lock・イベント callback から外側や S monitor へ逆入しない。取消・失効・終了処理は上流入口で取得し、通知は解放後。競合タイムアウト・BUSY は保留。同期再入で停止を追い越さない。長い検証計算・I/O・人待ち・join・drain は区間外。RunExecutionContext の synchronized な進捗保存中に別 lock を取りに戻らず、親の遷移入口で排他を確保する。Worker の交代では owner_epoch を単調増加し、旧版での開始・採用を拒否する。

### 書込条件と順序

1. S activations の root 行に owner、boot、owner_epoch、stop_version、state、authority_rev、revision を置く。子から FK をたどり root を解決する。新規作成時だけ、外側排他内で元起動が有効かつ独立 pending・既存閉鎖行がないときに限り一意 INSERT。停止と競合して既存行になったら状態を引き継ぎ OPEN で上書きしない。起票元の現在版、独立記録、対象 epoch を照合した外側排他内で、**S の各変更と同じ Connection / transaction の先頭**で `UPDATE activations SET revision=revision+1 WHERE id=? AND owner=? AND boot=? AND owner_epoch=? AND stop_version=? AND state='OPEN' AND authority_rev=? AND revision=?` 相当を実施。対象 1 行必須。受付 INSERT、子・枠の確保、claim、成果の有効化、採用、投影許可ごとに適用。子の状態・lease・期限・worker・固定版も同じ transaction で条件化、失敗は全体 rollback。競合後は元キーで読み直すだけ。未登録の子に開始権なし。観測・停止は OPEN 条件から分離し元所有関係で追記。
2. 各送信の不可逆な開始は別の確定点。claim と開始が連続する現行形は外側排他を切らない。この場合、claim 後に到着した停止要求は開始後に確定するか、既に検出した失効・期限で開始を拒否する。停止処理を待たせるための外部応答待ちは禁止。分離する場合は一旦解放し、**同じ排他を取り直し**全条件と witness、未使用の開始権を検査、S に一回限りの開始意図を条件記録してから、排他内の最終 fence で実際の非待機 handoff を開始する。再起動・遅延 callback に権利を持ち越さない。単なる queue 登録なら取り出し側がこの境界。許可だけ先渡ししない。開始前拒否でも claim 済みなら原則 POSSIBLE、debit 維持、再送なし。
3. [ClaimedCliProcess](../../src/main/java/dev/mikoto2000/rei/delegationplan/ClaimedCliProcess.java).execute の launch と send の最大 8192 byte ごとの revoked 検査は別。R47 に従い既に渡した分と後続を分離。上位では各片の引渡しも同じ排他で停止と順序付け、開始済み一片は曝露、次片は禁止。現行 blocking write 前の boolean だけでは厳密な開始を証明できない。非待機の引渡しと残りの遮断を証明できるまで CLI 上位経路は閉じる。OS 起動・RPC も長期 blocking を writer 配下に置く必要がある構成は不可。
4. 停止は同じ外側排他で root・元 owner・停止要求 ID を確定し独立領域に pending を同期追記 → **元 DB** で業務状態の期待版、slot 閉鎖、stop_intent（owner, root, request PK 相当、理由、元版、期待停止版）を一括 commit。ここで「要求受付」。排他を保ったまま **S** で現行 root への CAS により CLOSED、停止版と epoch を増加、stop_receipts（U(root,stop_version)、U(root,request)、元版、理由、確定時刻）を同時 commit。ここで「フェンス確定」。既に CLOSED なら元 receipt を返す。未作成 root は元起動キーに閉鎖行を作り遅延作成も拒否。Dot で同一 writer なら一括可。
5. 元 DB に確定 receipt を CAS 反映し独立記録を完了。排他解放後、S の登録済み全子から未完了を反復走査。U(root,stop_version,child) で配送意図・受付・ローカル終了・外部終端・課金確認を別記録。ledger.stop と handle 取消、Runtime への停止は相関済み対象だけ。重複安全性のない停止 RPC は送達不明なら再送せず照合。S 閉鎖は配送完了に依存しない。

### 競合と障害表

| 観測した順序・切断位置 | 残す状態と次の処理 |
|---|---|
| 停止 intent 前 | 受付成功を返さない。pending のみなら隔離し停止側へ補完。証跡なしでも boot 変更後に旧稼働権を引き継がない |
| 元だけ閉鎖 → S 失敗、worker 競合 | 通常時は排他で入れない。例外時は解放前に閉鎖をラッチし、各入口で pending・元状態も照合。障害後は独占回復で同じ要求から S を閉じるまで全発行・採用禁止 |
| S 確定 → 元反映失敗 | S 優先で元 receipt・独立記録を補記。列挙途中、一部配送後も閉鎖版から全件再照合 |
| 停止先行 / 子登録先行 | 後発 admission・子・claim・採用 CAS は 0 行で拒否。先行登録は列挙対象。古い epoch の動作も拒否 |
| claim → 停止 → 開始 / 開始 → 停止 | 前者は未送信のまま開始拒否。後者は渡した分を撤回せず後続を遮断。送信不明でも枠を返さない |
| 採用 → 停止 → 親配送 | 採用版は不変。親受領 CAS 直前に同じ排他で現在権限を確認、閉鎖後は業務配送を抑止。監査は可 |
| Runtime 停止 → 記録消失、遅延観測 | 外部停止・課金は未確認、終端・使用量を元に追記。採用権を復活させない |
| 片側復元、witness 不一致、別 boot | 起動時と排他再取得時に世代・最新 intent と receipt を照合。不一致は元 owner・最大停止版・全曝露を保全して隔離。正本を証明できた閉鎖のみ補完。OPEN へ戻さない |

### Local への適用

[LocalAgentBackend](../../src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java) と [SubAgentRunner](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java) の既存 Run、親予約、[RunExecutionContext](../../src/main/java/dev/mikoto2000/rei/core/stagnation/RunExecutionContext.java).checkActive、ToolPermissionGuard と Checkpoint を維持する。子 Run 登録、次の LLM 購読開始、許可した Tool の実行開始ごとに外側排他内で root 条件と元の権限・枠を確認し、保存した step の開始境界を一度だけ通す。外部サービス Tool、内部再試行、再委譲、永続化不能・途中停止を保証できない副作用は初回対象外。長い実行は排他外で既存 cancel。停止後も Checkpoint に中断・不明・証拠を保存し、再開時に閉鎖を継承。成果は Local 関連で検証・採用 CAS、親投影は別の現在性検査。外部 Operation や実行済み証明を生成しない。

## 追加記録の確定と復元

以下も物理案。S は同じ StorageDatabase writer、C は所有 Repository の transaction、M は graph の既存 writer を使う。複数 DB の状態は同じ受付・決定・版の receipt で照合する。一方が古ければ記録を進める前に R56 の閉鎖規則を適用する。

| 対象 | 正本・制約・書込順 | 部分確定の扱い |
|---|---|---|
| [R57](upper-execution-and-activation.md#r57-親の-tool-要求を固定する位置) | C checkpoint_heads の期待版と step、各 ordinal の command を同じ writer で確定。S admissions と子関連、S 応答版 U(admission,version)、C command への対応、親受領 U(command,destination,version) の順。保護参照は先に保存 | 一意な元 step と S receipt のみ補記。対応が欠ける旧 Checkpoint は照会専用。未受領の保護参照は保持 |
| [R58](standing-grant-design-r34.md#r58-用途の確定と管理操作) | S 用途審査と保留系列 → C の一回決定 → S で原資履歴版と有効版の CAS、履歴・版・別名・投影を同時更新。失効と更新に独立 pending と完了記録 | C だけの決定は発行不可。重複申請は同じ未有効 ID、照合不能・失効の巻戻しは原資閉鎖 |
| [R59・R60](host-tool-and-disclosure-design-r37.md#r59-同一-turn-の追加発行) | S の実体・turn・曝露・発行枠を unit と slot 別に既存予約へ対応。host_tool_calls の K と実行 CAS、結果保護後に disclosures に親 FK、D、channel、frame、登録世代、期限、待機状態、決定版。C 追加決定 → S で claim・予約変換・子 Operation と disclosure_issues を同時 INSERT → witness → 書込 | 実行不明は K 再実行不可。WAITING で再起動なら閉鎖、C 承認だけでは送れない。子表ありで送達不明は D を再送不可。U(instance,turn,stream,unit,証拠キー) の観測と operation ごとの終端が覆う範囲を追記 |
| [R61・R62](isolated-implementation-workflow-design.md#r61-選定と実効モデルの再照合) | C で U(request,rev,artifact,評価版) に候補版・主体・実装と評価のモデル証拠参照・比較・Policy 版・理由、固定承認 digest を保存。S 受付に結合し、C で評価 Attempt と基準別根拠・結果を一意に追記。受領 CAS 後、commit と merge の claim・独立証跡・ref 更新・結果補記を別々に実行 | 評価後も元 artifact と証拠を再照合。失効・不一致時は保留。未解消 Git claim、旧 Worktree・Session・評価をバックアップ manifest に含め、切替や自動削除を禁止 |

専用枠が B より先に必要なら D の migration で同じ予約キーと writer をその単位に限って導入し、後発側が再利用する。未採用の複数 Grant や第二の残高管理に依存させない。

## 固定 Dot の保存境界

[R91 の保存点と照合手順](implementation-progress/review-r88-r92.md#r91-部分確定と運用) と [R89 の対応表](implementation-progress/review-r88-r92.md#許容する対応) を使う。storage.db と同階層の .dot-host-* は再利用防止用に別途保持し、DB を戻しても巻き戻さない。schema 39 の既存列を使い、旧版の独立証跡が欠ける行を再構成しない。保持期限が過ぎても未確認の発行を解放しない。

## 固定資料の版と受領

C の review_jobs / review_events と読取 view、S schema 40、保護結果の検証と片側復元時の制限は [8-E の記録](implementation-progress/phase-08-e.md) を参照。

## 8-F 独立レビューの反映

[8-F の原本照合と保留条件](implementation-progress/review-r103-r107.md) に従い、世代許可・停止段階・親の pending と業務履歴、保護された旧評価と使用量を区別する。欠損を停止の再提示で作り直さない。
