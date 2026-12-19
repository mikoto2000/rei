package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

/** Additive schema for prepared, owned external delegation operations. */
final class DelegationExecutionMigration {
  private DelegationExecutionMigration() {}

  static void apply(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_exposure(
            scope TEXT PRIMARY KEY NOT NULL,
            max_active INTEGER NOT NULL CHECK(max_active > 0),
            denied INTEGER NOT NULL DEFAULT 0 CHECK(denied IN (0,1))
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_decisions(
            decision TEXT PRIMARY KEY NOT NULL, target TEXT NOT NULL, kind TEXT NOT NULL
              CHECK(kind IN ('ATTEMPT','GRANT'))
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_grants(
            lineage TEXT PRIMARY KEY NOT NULL, binding_digest TEXT NOT NULL,
            decision TEXT NOT NULL UNIQUE REFERENCES delegation_decisions(decision),
            per_activation INTEGER NOT NULL CHECK(per_activation > 0),
            lifetime INTEGER NOT NULL CHECK(lifetime >= per_activation),
            expires INTEGER NOT NULL,
            revoked INTEGER NOT NULL DEFAULT 0 CHECK(revoked IN (0,1))
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_attempts(
            id TEXT PRIMARY KEY NOT NULL,
            project TEXT NOT NULL, session TEXT NOT NULL, principal TEXT NOT NULL,
            admission TEXT NOT NULL, digest TEXT NOT NULL,
            plan_ref TEXT NOT NULL, snapshot_ref TEXT NOT NULL, snapshot_digest TEXT NOT NULL,
            profile_revision TEXT NOT NULL, registration TEXT NOT NULL, model TEXT NOT NULL,
            exposure_scope TEXT NOT NULL REFERENCES delegation_exposure(scope),
            deadline INTEGER NOT NULL,
            payload_digests TEXT NOT NULL CHECK(json_valid(payload_digests)),
            binding_digest TEXT NOT NULL,
            approval TEXT UNIQUE REFERENCES delegation_decisions(decision),
            grant_lineage TEXT REFERENCES delegation_grants(lineage), activation TEXT,
            approval_consumed INTEGER NOT NULL DEFAULT 0,
            state TEXT NOT NULL CHECK(state IN ('PREPARED','READY','ACTIVE','STOPPED','UNKNOWN','COMPLETE')),
            epoch INTEGER NOT NULL DEFAULT 0 CHECK(epoch >= 0),
            worker TEXT, lease_until INTEGER,
            CHECK(approval_consumed IN (0,1)
              AND (approval_consumed=0 OR approval IS NOT NULL OR grant_lineage IS NOT NULL)),
            CHECK((grant_lineage IS NULL) = (activation IS NULL)),
            CHECK(approval IS NULL OR grant_lineage IS NULL),
            CHECK((worker IS NULL) = (lease_until IS NULL)),
            UNIQUE(project, session, principal, admission)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_grant_debits(
            attempt_id TEXT PRIMARY KEY NOT NULL REFERENCES delegation_attempts(id),
            lineage TEXT NOT NULL REFERENCES delegation_grants(lineage), activation TEXT NOT NULL
          ) STRICT
          """);
      sql.execute(
          """
          CREATE INDEX IF NOT EXISTS delegation_grant_debit_by_activation
          ON delegation_grant_debits(lineage,activation)
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_operations(
            id TEXT PRIMARY KEY NOT NULL,
            attempt_id TEXT NOT NULL REFERENCES delegation_attempts(id),
            ordinal INTEGER NOT NULL CHECK(ordinal > 0),
            epoch INTEGER NOT NULL CHECK(epoch > 0),
            payload_digest TEXT NOT NULL, intent_at INTEGER NOT NULL,
            state TEXT NOT NULL CHECK(state IN ('POSSIBLE','TERMINAL')),
            result_ref TEXT, observed_tokens INTEGER CHECK(observed_tokens >= 0),
            validated_ref TEXT,
            CHECK(state='TERMINAL' OR (result_ref IS NULL AND observed_tokens IS NULL AND validated_ref IS NULL)),
            UNIQUE(attempt_id, ordinal)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE INDEX IF NOT EXISTS delegation_possible_operations
          ON delegation_operations(attempt_id) WHERE state='POSSIBLE'
          """);
      sql.execute(
          """
          CREATE INDEX IF NOT EXISTS delegation_attempts_by_exposure
          ON delegation_attempts(exposure_scope)
          """);
    }
    verify(db);
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.executeQuery("SELECT scope,max_active,denied FROM delegation_exposure LIMIT 0").close();
      sql.executeQuery("SELECT decision,target,kind FROM delegation_decisions LIMIT 0").close();
      sql.executeQuery(
              """
              SELECT lineage,binding_digest,decision,per_activation,lifetime,expires,revoked
              FROM delegation_grants LIMIT 0
              """)
          .close();
      sql.executeQuery("SELECT attempt_id,lineage,activation FROM delegation_grant_debits LIMIT 0")
          .close();
      sql.executeQuery(
              """
              SELECT id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,
                profile_revision,registration,model,exposure_scope,deadline,payload_digests,approval,
                approval_consumed,state,epoch,worker,lease_until,binding_digest,grant_lineage,activation
              FROM delegation_attempts LIMIT 0
              """)
          .close();
      sql.executeQuery(
              """
              SELECT id,attempt_id,ordinal,epoch,payload_digest,intent_at,state,result_ref,observed_tokens,validated_ref
              FROM delegation_operations LIMIT 0
              """)
          .close();
    }
  }
}
