# SQLite の物理設計案

Phase 5 の実装では `storage.db` migration 28〜30 と `memory-consolidation.db` の承認・Goal 予約を使用する。既存計画の提案 DDL、実装済みのテーブル、複数 connection をまたぐ準備・確定、および保持上限は [継続実装の物理境界](../implementation-progress/phase-05-continuation.md#phase-5-i-の物理境界) を参照。

既存ファイルと変更境界を先に固定する。既存 `DataSourceConfiguration.dataSource()` は `ReiPaths.memoryDbPath()` を使い、`StorageDatabase` はデータルートの `storage.db` を管理する。現行にはさらに `memoryConsolidationDataSource` の `memory-consolidation.db` がある。`subagent_checkpoints` は `memory.db`、実行時の永続 `RunRegistry`、persistent checkpoint、Goal、Tool 承認、外部レビューと実装依頼は `memory-consolidation.db`、Project event store は `StorageDatabase` 経由。DB が同じ既存リポジトリ同士も、新規 connection から同一 transaction を共有できると仮定しない。[DB 名](../../../src/main/java/dev/mikoto2000/rei/core/datasource/ReiPaths.java#L107) · [SubAgent の配線](../../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentConfiguration.java#L15) · [既存外部レビュー](../../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L65) · [既存実装依頼](../../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java#L72)`StorageDatabase.transaction` は同一 connection の commit/rollback を提供し、入れ子は拒否する。`StorageMigrationCoordinator` は `storage_migrations`、instance lock、バックアップと schema 版を管理する。実装時には、各 Bean が本当にどの DataSource を参照するかを fixture 検証する。以下のテーブルは新設候補で、実ファイルに変更を加えない。

| 既存資産 | 確認した構造と再利用 |
| --- | --- |
| RunRegistry | `rei_run_registry(run_id, snapshot)`。完了後 `RETENTION=30分` の掃除。既存 Run の投影、所有範囲、相関に利用し、Attempt の FK と長期保全を依存させない。[RunRegistry](../../../src/main/java/dev/mikoto2000/rei/application/run/RunRegistry.java#L102) |
| Checkpoint／durable 子 | `checkpoint_heads/revisions/event_keys` に task・revision・event、`subagent_checkpoints` に ID・revision・JSON snapshot。既存再開と Local 履歴の所有者で、新規外部操作の claim には使わない。[Checkpoint](../../../src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java#L103) · [durable 子](../../../src/main/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepository.java#L144) |
| Goal／承認 | `agent_goals` と `agent_goal_attempts`、使用量・不明の列。`tool_approvals` と `approval_continuations` は既存の主体・digest と判断。既存 continuation の再実行権を新 dispatch へ一般変換しない。[Goal](../../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java#L306) · [既存承認](../../../src/main/java/dev/mikoto2000/rei/core/policy/ToolApprovalRepository.java#L225) · [続行ストア](../../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationStore.java#L380) |
| 旧外部データ・成果 | 外部レビューと継続、実装依頼と評価は既存の専用テーブル。接続先は注入設定の棚卸しで確定する、隔離成果と merge claim はファイル／Git。新基盤は旧フォーマットの読み書きに依存しない。[データ分類と撤去](workflow-and-rollout.md) |
| イベント・資格情報 | 管理された Project event store に投影し EventBus で通知。保護ストアの秘密や暗号化ファイルを複製せず登録世代だけを保存する。[イベント](../../../src/main/java/dev/mikoto2000/rei/event/SqliteProjectAgentEventStore.java) · [資格情報](../../../src/main/java/dev/mikoto2000/rei/chatgpt/ProtectedCredentialStore.java) |

[StorageDatabase](../../../src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java#L244) · [移行管理](../../../src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java#L414) · [現行 DataSource](../../../src/main/java/dev/mikoto2000/rei/core/configuration/DataSourceConfiguration.java#L32)

## 最小の物理集約

```mermaid
erDiagram
    DELEGATIONS ||--o{ DELEGATION_ATTEMPTS : tracks
    DELEGATION_ATTEMPTS ||--o{ DELEGATION_OPERATIONS : captures
    DELEGATION_OPERATIONS ||--o{ DELEGATION_QUOTA_ENTRIES : consumes
    DELEGATION_QUOTA_ACCOUNTS ||--o{ DELEGATION_QUOTA_ENTRIES : accounts
    DELEGATION_ATTEMPTS ||--o{ DELEGATION_NOTICES : publishes
```


| テーブル | 内容・制約・検索 |
| --- | --- |
| `delegations` | 論理 ID、route admission key、Project/Session/principal/親 Run、workflow/node、U3 の旧試行。外部 receipt とは別 owner。受付キーと内容の hash を一意に対応付ける |
| `delegation_attempts` | ID、有効な ownership epoch と lease、revision、固定計画の保護参照、計画 hash、認可・承認参照、結果／検証／Receipt／Evidence は保護参照と版付き JSON、状態と期限。未確定検索 index |
| `delegation_operations` | ID、試行、operation key、owner epoch、境界、immutable payload の指紋、intent・外部受付／停止証拠・照合、外部参照。operation key と approval consumption key の一意性 |
| `delegation_quota_accounts` / `delegation_quota_entries` | 所有スコープ×単位×モデルの世代。grant lineage、予算、外部曝露の上限を別単位で持つ。operation＋account＋event key で予約・報告・非消費・不明・追加枠・拘束解除を一回性管理 |
| `delegation_controls` | 独立 deny overlay 行と admission owner/epoch。カテゴリと scope key の一意性。停止は YAML 再読込・旧バイナリでは取消できない |
| `delegation_notices` | 保存版に固定した未送信通知。再配送可能な投影、回数を減らすための集約。唯一の証拠源にはしない |

物理 join を集約の都合で増やさない。active／unknown 作業だけを索引で検出し、検索先が違うからといって安全データを複製しない。以下の DDL は提案を SQLite にかけられる形にした設計例。既存 DB には適用しない。

```sql
PRAGMA foreign_keys=ON;
CREATE TABLE delegations(
  id TEXT PRIMARY KEY NOT NULL, project TEXT NOT NULL, session_ref TEXT NOT NULL,
  principal_ref TEXT NOT NULL, parent_run_ref TEXT, workflow_ref TEXT,
  route_key TEXT NOT NULL UNIQUE, request_digest TEXT NOT NULL,
  previous_attempt_ref TEXT, created_at INTEGER NOT NULL
);
CREATE TABLE delegation_attempts(
  id TEXT PRIMARY KEY NOT NULL, delegation_id TEXT NOT NULL REFERENCES delegations(id) ON DELETE RESTRICT,
  ordinal INTEGER NOT NULL CHECK(ordinal > 0), child_run_ref TEXT,
  plan_digest TEXT NOT NULL, plan_ref TEXT NOT NULL, auth_ref TEXT NOT NULL, grant_lineage TEXT,
  revision INTEGER NOT NULL CHECK(revision >= 0), epoch INTEGER NOT NULL CHECK(epoch >= 0),
  lease_owner TEXT, lease_until INTEGER, deadline_at INTEGER NOT NULL,
  phase TEXT NOT NULL CHECK(phase IN ('prepared','active','reconcile','terminal')),
  acceptance_fenced INTEGER NOT NULL DEFAULT 0 CHECK(acceptance_fenced IN (0,1)),
  outcome_ref TEXT, receipt_ref TEXT, validation_ref TEXT,
  unresolved INTEGER NOT NULL DEFAULT 0 CHECK(unresolved IN (0,1)),
  updated_at INTEGER NOT NULL, UNIQUE(delegation_id, ordinal)
);
CREATE INDEX delegation_open_attempts ON delegation_attempts(phase, lease_until)
  WHERE phase <> 'terminal' OR unresolved = 1;
CREATE TABLE delegation_operations(
  id TEXT PRIMARY KEY NOT NULL, attempt_id TEXT NOT NULL REFERENCES delegation_attempts(id) ON DELETE RESTRICT,
  operation_key TEXT NOT NULL UNIQUE, approval_consumption_key TEXT UNIQUE,
  dispatch_epoch INTEGER NOT NULL, payload_digest TEXT NOT NULL,
  intent_at INTEGER NOT NULL, external_ref TEXT, evidence_ref TEXT, reconcile_ref TEXT,
  dispatch_state TEXT NOT NULL CHECK(dispatch_state IN ('prepared','possible','accepted','proven_unsent')),
  stop_state TEXT NOT NULL DEFAULT 'none' CHECK(stop_state IN ('none','requested','ack','confirmed','unknown')),
  stop_scope TEXT, CHECK(stop_state <> 'confirmed' OR (evidence_ref IS NOT NULL AND stop_scope IS NOT NULL))
);
CREATE INDEX delegation_operation_recovery ON delegation_operations(attempt_id, dispatch_state);
CREATE TABLE delegation_quota_accounts(
  id TEXT PRIMARY KEY NOT NULL, owner_key TEXT NOT NULL, unit TEXT NOT NULL,
  family TEXT NOT NULL CHECK(family IN ('grant','budget','host-parallel','external-exposure')),
  max_value INTEGER NOT NULL CHECK(max_value >= 0), revision INTEGER NOT NULL DEFAULT 0,
  valid_until INTEGER, UNIQUE(owner_key,unit,family)
);
CREATE TABLE delegation_quota_entries(
  account_id TEXT NOT NULL REFERENCES delegation_quota_accounts(id) ON DELETE RESTRICT,
  operation_id TEXT NOT NULL REFERENCES delegation_operations(id) ON DELETE RESTRICT,
  event_key TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN
    ('reserve','report','unknown','release_nonuse','operational_release','additional','exposure_end')),
  value INTEGER CHECK(value IS NULL OR value >= 0), proof_ref TEXT, expires_at INTEGER,
  PRIMARY KEY(account_id,operation_id,event_key),
  CHECK(kind <> 'unknown' OR value IS NULL)
);
CREATE TABLE delegation_controls(
  scope_key TEXT PRIMARY KEY NOT NULL, owner_lane TEXT, revision INTEGER NOT NULL,
  epoch INTEGER NOT NULL, denied INTEGER NOT NULL CHECK(denied IN (0,1)),
  audit_ref TEXT, changed_at INTEGER NOT NULL
);
CREATE TABLE delegation_notices(
  attempt_id TEXT NOT NULL REFERENCES delegation_attempts(id) ON DELETE RESTRICT,
  revision INTEGER NOT NULL, notice_kind TEXT NOT NULL, payload_ref TEXT NOT NULL,
  published_at INTEGER, PRIMARY KEY(attempt_id,revision,notice_kind)
);
CREATE INDEX delegation_pending_notices ON delegation_notices(published_at)
  WHERE published_at IS NULL;
```

## トランザクションと復旧

1. 受付で `route_key` と digest を保存。同一キー・同一内容は元の receipt に決着し、異なる内容は拒否。Scheduler fire／Dot Job／DAG node の route key は新旧共通の発行元 ID と世代から作り、実装ルート名をキーへ入れて二重受付できないようにする。
2. 発行前に writer 取引内で Attempt の `revision/epoch/lease_until`、`delegation_controls`、計画・承認・登録を照合。予算・grant lineage・曝露の見込消費が上限以下になる条件で予約行を挿入し、`operation_key` と最初の `approval_consumption_key` を確定、同じ取引で `possible` へ進む。例えば `UPDATE ... WHERE id=? AND revision=? AND epoch=? AND lease_until>?` の一行更新を要求。予約合計は同じ排他 writer 下で判定。失敗時には派遣なし。grant の同一 lineage 内の集約は一貫して数え、usage の重複 event key を拒否する。
3. 既存 Goal／承認が別ファイル・connection なら、既存所有者に **idempotent prepare/reservation slot** を追加する。同じ operation ID で一度だけ拘束し、準備 receipt の証明と再取得から新 store に `possible` を確定する。すべての準備が伴う状態を発行条件とする。片側にしか状態がない場合は回収可能を推定せず照会。非消費を確証できるまでは保留。既存 API で予約の照合と一回性を保証できない場合、共有枠を必要とする経路の有効化を止める。
4. gate は確定済み operation だけを一回使う。送信と DB は原子的にできない。`possible` は「外部に届いた可能性」のまま残る。障害後に古い worker の epoch を無効化し新規発行を禁止。照合で得た証拠は追記、支払い／停止／採用を別々に判定。
5. 管理者 deny と実際の外部 adapter handoff を同じ dispatcher fence で順序付ける。fence は送信完了を待たず起動・handoff だけを囲い、deny の受付より先に handoff を越えたものは in-flight として cancel/reconcile に送る。deny が先なら古い receipt を使った adapter 開始を拒否する。複数 worker で順序を保証するには owner process が start と deny を一元化するか、同じ共有 fence を使用し、DB lease の期限だけで遠隔 worker を停止できると仮定しない。証明できるまで外部実行を有効化しない。
6. 保存と同時に `delegation_notices` のキーを確定し、投影の再配送を行う。外部の送信済み判断を通知の有無や epoch の失効から推定しない。

## 保持・容量・移行順

安全記録（未確定操作・usage・曝露・取消・消費済み承認キー・未処理 outbox）は期限で消去しない。確定履歴は初期 90 日候補、通常の保護済み診断本文は 7 日候補。安全照合と成果保全に必要なものには pin を置き、独立の容量枠を使用。大きな結果はアクセス管理された hash 参照で構造化本文から分離し、秘密を通常ログに出さない。容量警戒で新規派遣を止め、保留行の消去で余裕を作らない。orphan blob 回収は reader/claim の lease と参照を照合する。

初期の容量検証は 1 万 Delegation、各 1〜3 Attempt、各 1〜5 Operation と 1〜8 quota transfer を fixture にする。2 KiB の Attempt と 0.5 KiB の operation/quota row を仮定すると主要行は数十〜数百 MiB 規模で、索引・WAL・保護 blob は別枠になる。P5 で実測し、ディスク警戒水位と Project ごとの active cap、保護ファイルの別 quota、バックアップ余裕を確定する。

migration は新テーブル・索引を追加していったん無効、旧 store とバックアップの restore 検証、読取りのみの projection、新規 writer 有効化、別 release の旧専用データ撤去の順。既存 migration の番号は当該フェーズの main で決める。SQLite WAL を含む整合済みバックアップと別ホスト restore を小さな fixture で試す。本番の古いバックアップ復元は、外部操作・消費・deny epoch の喪失を招くので、復元後の照合と派遣停止を解除条件とする。

## Phase 5 の現行差分

migration 28 の実際のテーブル・取引・保持境界は [Phase 5 の物理永続化](../implementation-progress/phase-05.md#物理永続化と所有権) を参照。

スキーマ 31 は既存の承認 DB、Goal 予約と migration 28〜30 を保持し、activation、固定グループ、管理決定、通知のテーブルを加える。管理対象口座の発行記録は資格情報側にも同期して残す。データ DB と承認 DB を同時に復元しても、保存済みの operation ID が台帳から欠けた場合は両経路の発行を拒否する。[対応する復元手順と制限](../implementation-progress/phase-05-product.md)

## R33 移行状態と発行証跡

Phase 9 は既存領域・口座・経路ごとに、移行段階、現在の発行 owner とフェンス世代、旧操作・承認・予算・曝露への参照、保留理由と再開条件を復旧可能にする。領域の schema version だけで移行済みとは判定できない。旧 ID の owner と発行済みの証跡は有効化後も保持する。

SQLite・関連する DB・独立証跡の更新が途中で止まった場合は、受付を閉じて各記録を照合する。復元した DB の状態だけで承認・予算・発行権を解放しない。物理配置と引継方式は Phase 9 の能力調査と復元試験で確定する。[R33 の操作別の条件とデータ保全](../implementation-progress/review-r33-r36.md#r33-既存環境の移行)

## R34 口座と Grant の記録

Phase 8 の設計レビューでは、確認済み口座の会計と外部曝露、個別 Grant の lineage と承認版、ホストが識別した Activation の消費をそれぞれ照合できることを要求する。重複配信や部分失敗の後も、同じ operation と各原資に一回だけ消費を帰属できることを確認する。現在の一系統から移す記録、移せない消費の保留、既存承認の境界は [R34 の移行条件](../implementation-progress/review-r33-r36.md#r34-同一口座の恒常許可) に従う。具体的なテーブルと認可方式は Phase 8 の判断事項とする。

## Phase 9 の旧系列と発行所有権

[schema 38 と旧 writer](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r68)、[独立証跡 v2 と復元](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r69)を前提に、旧 manifest・不変系列・決定 ID・発行と保護参照を比較する。仮の scope、owner、purpose は書き換えず、[将来の解消 receipt](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r70) と不変の対応を検証する。
