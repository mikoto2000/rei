# 永続化・発行順序・復旧

本書の追加名は物理設計案。DDL と migration は未実装。基準は [Phase 1-F](../agent-delegation-phase1/phase1-f/persistence-design.md)と schema 35。DB をまたぐ FK や transport と DB の単一 commit に依存しない。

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
| A / C | 元 DB 内に command receipt (U(owner,source_step,slot))、受領済み結果キー U(destination,attempt,version) | C の親 step、Goal 開始世代と attempt、予定発火 (U(schedule,generation,due))。M の graph / node。S の Dot は request と member。元 owner の CAS と同時記録。旧行を新世代へ自動昇格しない |
| B | S grant_authorities (lineage PK, scope FK exposure, owner, purpose_ref, active_rev)、grant_versions (PK(lineage,rev), FK authority, U(decision))、grant_history (PK(lineage,event_seq)) | 版に設定・承認 digest、境界、承認者、期限、上限、承認決定 FK。失効、更新、目的・別名の関連を追記。現在投影 grants と一括更新。復元不能な旧版は unresolved 参照のまま |
| B | S grant_uses (attempt PK FK, FK(lineage,rev), root_activation FK)、scope_limits (PK(scope,unit,period))、reservations (PK(resource,unit,attempt,slot), U(receipt)) | use は準備した版の固定、消費本体は既存 grant_debits。物理予算の owner ID を resource とする。全期間は period を固定。PREPARED / COMMITTED / SPENT / RELEASED、額、期限、対応 operation、外部 receipt。既存行で表せる枠に並行する残高を作らない |
| C1 | C 既存 goal_delegation_reservations、必要なら usage 補足 (U(receipt,stream,version)) | UNIQUE(attempt,ordinal) を保持。binding と active claim を一致させる。元の reported を書き戻して再計上しない |
| D | S host_tool_calls (id PK, FK operation, U(operation,instance,thread,turn,call_id))、disclosures (call PK FK, U(send_operation), FK operations) | K、RPC id、引数・結果の保護参照、状態、owner epoch。開示に固定 frame digest と決定、D、宛先、別送信 operation。承認更新の履歴は別版、送信は一枠だけ |
| E | C review_requests (id PK)、review_revisions (PK(id,rev))、review_findings (PK(id,rev,finding))、review_attempt_links (U(id,rev,purpose,attempt)) | 旧 review ID は任意参照。前指摘、根拠 digest、評価版、保護参照。accept は結果版を指定して一回、変更は追記 |
| F | C 既存 request に紐付く implementation_revisions、artifacts、evaluations の version 関連、worktree_owners (U(repo,path), U(repo,ref))、git_actions | PK(request,rev)、U(request,rev,artifact_version)。受領・評価・claim を artifact に結ぶ。U(request,rev,artifact,action) に加え active な repo/ref 単位の排他。claim ID、期待 OID、決定、実 OID と照合結果 |

追加表のキーは公開名・JSON の順序・nullable 値に依存させない。既存の `attempts UNIQUE(project,session,principal,admission)` は試行ごとの派生キー、`operations UNIQUE(attempt_id,ordinal)` は個別 intent を守る。上位の安定した admission と原簿の admission 文字列を区別する。保護データは owner 別、容量上限付き、通常の CLI・通知は digest と安全な状態だけ。

### 受付と CAS の補足

- 旧行に新しい外部 ID を捏造しない。activation の origin は予定発火のような複合値も含む固定の元キー。Local は `(admission,seq,child_run,checkpoint_ref)` の専用関連と宛先別の結果版を使い、外部 Attempt FK が必要な表には書かない。owner を特定できない揮発 Run は再開不可。
- 親の停止は起票側で新しい slot の割当を閉じ、S の root 停止版を CAS してから子停止を配送する。途中障害では未反映の停止意図も起動時照合の対象。親状態を確定できない間は発行も採用も禁止。lease と同じく停止版を読んだだけでは競合を防げないので、子の claim と採用は root の現行版条件つきで確定する。
- 新規の口座枠は既存 operation / debit から導出できない単位のみ。既存判定と独立した予約表の両方で同じ SPENT を足さない。複数行の読取り競合では writer 取得後に版を検査し、BUSY や CAS 不一致を残枠ありと解釈しない。再評価は同じ receipt に限り、未確定な発行を反復しない。

## 保存順序

1. 元サービスが現在の親状態・世代と一緒に起票を commit。S の同一キーを検索し、未登録なら受付と適用する経路を確定。計画を固定し準備する。既存 owner への再配送は照会だけ。同一 DB 内でも別 writer を入れ子にしない。
2. C の ToolApprovalRepository は人の決定を `DELEGATION_PREPARED` として固定用途へ隔離する。S の approveProtected / prepareGranted で owner、保護 plan、決定 / Grant 版、残期限、予約 receipt を結合。承認待ち、中間 receipt、初回発行時の approval_consumed、業務受領は異なる。承認済み行を汎用の再利用券に戻さない。
3. S で必要 slot の予約意図を先に固定、親原資の writer で prepare / commit、S で受領して READY にする。C の Goal は prepare 時に同じ connection の reserveLlm、COMMITTED で移管。通常 Run は [PlanShellActivations](../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java).reserve の reserved=0 → 2 → 1 と call_slots を維持。2 の途中で落ちたら tryReserve を繰り返さない。失敗は不足分を勝手に補わず保留。別の物理原資は正規順に確保し、どれかが未確認なら発行なし。
4. [PlanShellExecution](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java) の withExternalFence → [ToolApprovalRepository](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolApprovalRepository.java).withPreparedFence（Grant は withFence）→ S handoff の順序を維持。親停止版・有効性を同じ順序で検査し、停止側は先に当該 owner の発行禁止を確定する。C 内の承認 writer と S の writer lock は開始を直列化する短区間だけ。S を保持したまま別の C writer を待たない。M 側の停止も S の先行フェンスを通らなければ発行不可。DB lock で外部完了・人の応答を待たない。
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

ロールアウト停止下で root / installation、各 DB の世代とスキーマ、owner ごとの最終版・件数、参照 digest、承認失効、全 claim・保護ファイルを manifest にする。複数 Grant・業務発行を開く前に、独立領域へ復元判定用の世代と重要変更（失効・予約移管・受付閉鎖・Git claim）の単調な記録を追加する案。変更前に pending、成功後に対応 digest を記録し、片方だけなら閉鎖する。既存 op-* はこれらを保証しない。全領域が同時に巻き戻された場合は外部の独立証跡か管理者の検証済み復元が必要。未確認なら新規停止を継続。

保持期限後に消去できるのは参照と hold が解決した本文だけ。未確定操作、失効、lineage、残枠、監査・証拠・重複防止キー、未受領成果、Git と checkpoint の参照を retention から保護。運用解除は会計削除と分離。切戻しは新規入口を閉じ既存 owner が照合する。旧バイナリでの書込みや U4 処分は行わない。
