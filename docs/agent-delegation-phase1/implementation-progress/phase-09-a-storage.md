# Phase 9-A　データ保全と照合単位

[管理診断](phase-09-a-inventory.md)・[入口と原資](phase-09-a-routes.md)・[復元演習の入力](phase-09-a-scenarios.md)

## 一緒に固定する媒体

[物理設計](../phase1-f/persistence-design.md)と[Phase 8 の保存順](../../agent-delegation-phase8/persistence-and-recovery.md)に対応する。業務側の元 Caller が受付・受領を、S が発行の事実を、独立領域が対応する一方向の記録を担う。別の Connection が同一 commit に参加したと仮定しない。診断時は下表の † も含めて保全対象に数え、† の実体は開かない。後続では旧運用担当と設置管理者が同じ静止点の管理下で照合する。ユーザーの閲覧権・現在権限と操作当時の owner を分ける。

| 媒体・正本 | 突合キーと参照元 | 比較と欠損時の扱い |
|---|---|---|
| C = memory-consolidation.db | memoryConsolidationDataSource。Web/Slack 等の rei_run_registry.run_id と parent、tool_approvals の Project・Session・run・tool・digest・期限、approval_continuations の approval と元 run | 永続化しない構成あり。Run 投影の消滅は未実行の証明にならない。PENDING と APPROVED / DELEGATION_PREPARED を分ける。期限切れでも再利用や再発行不可 |
| C checkpoint_heads / checkpoint_parent_origins / checkpoint_parent_commands | Project・task・revision・lease、root・parent・authority・session・principal・step・停止 intent、ordinal / slot / call_id / input / receipt / admission / response 版 | S root との所有キー不一致を検出。response、承認 continuation、停止版、独立記録と完全一致するまで再配送 HOLD |
| C agent_goals、agent_schedules、agent_schedule_bindings、agent_schedule_firings | Goal ID・開始回と attempts / used、予定 ID・generation・due・run・revision・receipt。発火 admission と root・child は S の親受付へ | 回数と発火行を集計し発火→S の対応を検査。旧予定イベント、停止と再開版を併せて保全。R83 の C writer まで要確認 |
| M = memory.db | dataSource、会話、subagent_checkpoints.id・revision、snapshot の graphId / node・枝・元入力・依存・owner。wave の run 欄に置いた受付 receipt を S.delegation_parent_admissions.receipt と照合。完了投影の receipt.child は同じ受付の S.child と別に照合 | graph と記録数を観測。旧 checkpoint を新しい graph として補完しない。枝の順序、停止後受領、元の公開範囲を別途突合。M 単独復元 HOLD |
| S = storage.db | StorageDatabase、storage_migrations、user_version、conversation_admissions、durable_tasks / durable_attempts、旧 review_jobs（C の同名表と別） | Session / Turn と旧 ID、会話受付、作業履歴の保持。元受付や外部実行を復元先から新規発行しない |
| S delegation_parent_roots / admissions / stops / delivery | root・実行 owner・boot・epoch・停止版、path・slot・receipt・child・attempt・lineage、local_reserved / calls / tokens / unknown、adopted・version・response と digest | 業務の元版、独立 child・停止記録、保護参照、受領 CAS と組で保存。局所的な COMPLETE を親の受領とは扱わない |
| S dot_requests、dot_members、dot_receipts、dot_resume_intents、dot_audit | Project・session・run、request、発行世代・member・role・lease、submission と fingerprint、親再開意図、受領 proof | request と投稿の対応を検査。未投稿、未受領、未通知、未再開を区別して保存。POLL の履歴を HOST に渡さない。R88〜92 |
| C external_reviews / external_review_continuations、implementation_requests | 元 owner・Project/root・Session、ID・previous・対象、仕様 version/hash・origin_run・authorization・result・receipt・claim_owner | 旧保存・継続・再レビューを旧 ID で管理。文字列が同じ新 ID に移さない。旧 status と新受領の対応は未証明 |
| C review_jobs / review_events | owner・Project・session・principal・id・rev、slot・parent・authority・root、各 seq、manifest と規準、result.findings、前回 ID と解消確認 | 最新 seq の REVIEWABLE を未受領として数え、ACCEPTED 事実と区別。review_requests / revisions / findings は view。元記載・提案・独立再評価・人間決定を丸ごと保持。R101 案B |
| C text_change_sets / text_document_change_sets | Project、ID、root、path、前後本文と hash、proposal_hash、status、guard、lease と複数文書の stages | 旧提案と固定レビューが参照する Project 内一置換の選択条件だけ検証。TextChangeSetRepository.get は APPLYING を reconcile し得るため呼ばない。適用中・不明・参照欠損を再適用しない |
| C implementation_events | 元依頼と rev、seq、開始 slot・parent・authority・root、直前 digest、状態・evidence、提案・検査・評価と人間の採否 | 版別に ALLOCATED 以降の未統合、REJECTED、ACCEPTED、commit / merge claim と後続確定、MERGED 記録を区別。ALLOCATING のまま ALLOCATED に至らない中断は unmergedRevisions だけでは拾えない。UNKNOWN / HELD のまま原本と作業実体を突合。R103 の縮小した停止証拠を R104〜107 の操作許可に転用しない |
| † 管理 Git と旧作業領域 | 旧 receipt、専用 Worktree、index・未追跡物、.merge-claim、Git common dir、期待 base・提案・両 ref と OID・到達可能な object、slot と公開証跡 | C の完了行だけでは公開を証明できない。実体との照合まで Git 操作・再開・掃除を保留。R106 案B の次版は別登録 |
| † 制御と構成 | 実効 v1 YAML、旧定義、Role / Profile / Policy、deny、.local-owners、Runtime 配置、登録世代・失効・許可・課金証明と別管理の鍵 | 設定削除でも予約 ID 維持。R21 は旧手動だけのフェンスで、親や旧復旧を巻き込まない。秘密は採取票に含めず既存の限定参照を権限者が照合 |
| † 親・業務独立領域 | installation、排他の実体、child-受付、停止 pending / done、Dot、source-親.連番、レビュー・実装の独立証跡と保護領域 | 元 owner の許可と同一性・世代・末尾の一致が必要。欠損や片側のみ新しい場合は関連 root を隔離。排他ファイルがあるだけでは生存・停止を判定しない |

## S の世代・会計

以下で S の委譲表は `delegation_` を省略。全 DB、関連する journal/WAL・世代別バックアップと移行進捗 †、業務独立領域、W、設定、保護応答、Git を一つの復元単位とする。診断の単一ファイル制限は復元時の保全範囲を縮小しない。

| S 世代 | 正本と対応 | 判定 |
|---|---|---|
| 〜27、28 | 28 で attempts（Project・Session・principal、admission、profile_revision、registration、明示モデル、plan_ref、epoch）、operations（id・attempt_id・ordinal・epoch・intent・状態）、decisions、grants、grant_debits、exposure | 元 owner・認証世代・原資と承認消費、既消費、停止版、既知小計、UNKNOWN、POSSIBLE が正本。欠ける世代を自動生成しない |
| 29 | snapshots、protected_attempts、preparations | id、所有、digest、サイズ、body 再計算、承認/予算 receipt を保持。result_ref、validated_ref、拒否・不採用も別々に保全 |
| 30〜31 | dispatch_routes の lane、rollout_origin.pristine、verified_plan_routes、shell_activations の boot/run/agent/profile/approval/predecessor/call_slots/reserved、grant_requests、review_steps、parent_usage、budget_actions、notices | R33。31 未満、31 導入時の既存領域、旧 lane を判別。現在版でも pristine=0 は保留。pristine=1 は導入時の記録だけ。利用済み原資の所有権移転を証明しない |
| 32〜35 | app_sessions、copilot_sessions、cli_processes、claude_processes と Operation・instance・Session・turn | 終端・停止証拠と各 Journal の部分使用量。別 registration や Runtime 名の付け直しでは上限を増やさない |
| 36〜38 | 親受付と停止、37 の grant_authorities / aliases / books / history / versions / uses、38 の GrantWriter | 旧系統、Purpose・revision、枠、系列、失効・承認・履歴を保存。旧 writer と保持接続は個別検査 |
| 39〜40 | DotWriter、40 の host_limits / calls / events、App Server 観測と親停止 | [R97](../../agent-delegation-phase8/implementation-progress/review-r93-r97.md) の P と D を別々に扱う。操作・要求・実行・開示・承認、現行像と独立 proof の照合まで未確認。実 Runtime では無効 |

[Inventory](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/Inventory.java) は [PlanBudgetManagement](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanBudgetManagement.java) の区別を維持する。observedSubtotal は Operation ごとに Plan の観測値、App / Copilot の observed_tokens、各 CLI の subtotal のうち該当する一系列を選ぶ。operationSubtotal は生の台帳投影で加算禁止。古い列や小計欠損は missing に残す。S32〜34 では後発の Journal 表が足りず合算できないため、各世代で存在する個別の Journal と生台帳をそのまま保全して別途照合する。unknownUsage は未報告・部分観測を保守的に含む。unconfirmedExternal は S で確認した POSSIBLE と Copilot の終了後矛盾の範囲。独立証明に残る曝露の下限にすぎず、Host の保存済み claim・小計・追加枠の解放判断には使わない。予算の運用拘束解除と課金停止を分ける。localCalls と Grant debit、予約、実測 token、外部原資の請求は単位が異なる。

## R33・R43・R68〜70 の引き渡し

1. W は [PlanRouteWitness](../../../src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java) の旧・管理・退役、scope 内の op-UUID、grant-連番、支払主体拘束。旧 .storage/plan-route-witnesses と独立した delegation-witnesses の由来を分ける。片方だけの履歴をもう一方の不存在の根拠にしない。承認世代と原資にまたがる使い回しを止める。
2. multiRegistrationScopes は複数登録を持つ原資数であり、同一主体の別名か認証更新かは未確定。aliasesBeyondFirst は Grant の別名。支払主体の同一性・別名・移行 lineage と旧利用分を別途証明する。R43 の改名、R54 の購読、R55 の分割によるリセット禁止。
3. [R70 の原契約](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r70)に従い S36 以前は全 Plan を保留。37 の旧系列は grants / grant_requests / GRANT 決定の和集合に由来する。仮 Purpose から業務や旧版を復元しない。LEGACY_UNRESOLVED の帰属候補ありは該当 scope、`*`・証拠不足なら全 Plan 保留。legacyDebits、legacyUnknownAttempts、legacyUnconfirmed を別に保持する。
4. 正規解消には元本人・用途・登録と課金主体、旧決定時刻と本文 digest・版・失効、各 activation / Attempt / claim / debit、共有 ceiling、終端・保護・支払者・独立連鎖と復元証明が必要。既存事実の管理者確認と、将来分の人の許可を分離する。9-A では再配布、解除、承認再発行を行わない。未証明なら元の拘束を保持する。
