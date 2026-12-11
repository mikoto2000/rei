package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

final class PlanShellMigration {
  private PlanShellMigration() {}

  static void apply(Connection db, boolean pristine) throws SQLException {
    try (var sql = db.createStatement()) {
      // An older storage version can retain a complete extension. Never recreate its provenance or
      // receipts.
      boolean alreadyPresent;
      try (var table =
          sql.executeQuery(
              "SELECT 1 FROM sqlite_schema WHERE type='table' AND name='delegation_rollout_origin'")) {
        alreadyPresent = table.next();
      }
      if (alreadyPresent) {
        verify(db);
        if (sql.executeUpdate("UPDATE delegation_rollout_origin SET pristine=0 WHERE singleton=1")
            != 1) throw new SQLException("Missing managed Plan installation provenance");
        return;
      }
      sql.execute(
          "CREATE TABLE delegation_rollout_origin(singleton INTEGER PRIMARY KEY CHECK(singleton=1), pristine INTEGER NOT NULL CHECK(pristine IN (0,1))) STRICT");
      try (var origin = db.prepareStatement("INSERT INTO delegation_rollout_origin VALUES(1,?)")) {
        origin.setInt(1, pristine ? 1 : 0);
        origin.executeUpdate();
      }
      sql.execute(
          """
          CREATE TABLE delegation_verified_plan_routes(
            scope TEXT PRIMARY KEY REFERENCES delegation_dispatch_routes(scope),
            registration TEXT NOT NULL, billing_route TEXT NOT NULL, installation TEXT NOT NULL, boot TEXT NOT NULL, enabled INTEGER NOT NULL CHECK(enabled IN (0,1))
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE delegation_grant_requests(
            lineage TEXT PRIMARY KEY, project TEXT NOT NULL, session TEXT NOT NULL, principal TEXT NOT NULL,
            name TEXT NOT NULL, revision TEXT NOT NULL, digest TEXT NOT NULL, run TEXT NOT NULL, boot TEXT NOT NULL,
            deadline INTEGER NOT NULL, UNIQUE(project,session,principal,name)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE delegation_snapshot_writers(
            snapshot TEXT PRIMARY KEY REFERENCES delegation_snapshots(id) ON DELETE CASCADE,
            boot TEXT NOT NULL
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE delegation_review_steps(
            attempt TEXT NOT NULL REFERENCES delegation_protected_attempts(attempt_id),
            ordinal INTEGER NOT NULL, cohort INTEGER NOT NULL CHECK(cohort>0),
            kind TEXT NOT NULL CHECK(kind IN ('REVIEW','REPAIR')),
            digest TEXT NOT NULL, source TEXT NOT NULL REFERENCES delegation_snapshots(id),
            rejected INTEGER NOT NULL DEFAULT 0 CHECK(rejected IN (0,1)),
            PRIMARY KEY(attempt,ordinal)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE delegation_parent_usage(
              operation TEXT PRIMARY KEY REFERENCES delegation_operations(id), activation TEXT NOT NULL,
              tokens INTEGER CHECK(tokens IS NULL OR tokens>=0)) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE delegation_budget_actions(
            id TEXT PRIMARY KEY,attempt TEXT NOT NULL REFERENCES delegation_attempts(id),
            operation TEXT NOT NULL REFERENCES delegation_operations(id),kind TEXT NOT NULL CHECK(kind IN ('release-hold','add-budget','add-parallel')),
            digest TEXT NOT NULL,run TEXT NOT NULL,deadline INTEGER NOT NULL,amount INTEGER NOT NULL,until_ms INTEGER NOT NULL,
            applied INTEGER NOT NULL DEFAULT 0 CHECK(applied IN (0,1)),approval TEXT UNIQUE,child TEXT REFERENCES delegation_attempts(id),
            UNIQUE(attempt,operation,kind)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE delegation_notices(
            attempt TEXT NOT NULL REFERENCES delegation_attempts(id), version INTEGER NOT NULL,
            state TEXT NOT NULL, delivered INTEGER NOT NULL DEFAULT 0 CHECK(delivered IN (0,1)),
            PRIMARY KEY(attempt,version)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TRIGGER delegation_notice_after_fence AFTER UPDATE OF state ON delegation_attempts
          WHEN NEW.state<>OLD.state AND NEW.state IN ('COMPLETE','UNKNOWN','STOPPED')
          BEGIN
            INSERT INTO delegation_notices(attempt,version,state) VALUES(NEW.id,NEW.epoch,NEW.state);
          END
          """);
      sql.execute(
          """
          CREATE INDEX pending_delegation_notices ON delegation_notices(delivered) WHERE delivered=0
          """);
      sql.execute(
          """
          CREATE TABLE delegation_shell_activations(
            attempt TEXT PRIMARY KEY REFERENCES delegation_protected_attempts(attempt_id),
            boot TEXT NOT NULL, run TEXT NOT NULL UNIQUE, agent TEXT NOT NULL, profile TEXT NOT NULL,
            approval TEXT NOT NULL UNIQUE, predecessor TEXT UNIQUE REFERENCES delegation_attempts(id),
            call_slots INTEGER NOT NULL DEFAULT 0 CHECK(call_slots>=0),
            reserved INTEGER NOT NULL DEFAULT 0 CHECK(reserved IN (0,1,2))
          ) STRICT
          """);
    }
    verify(db);
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      try (var required =
          sql.executeQuery(
              """
              SELECT (SELECT count(*) FROM delegation_rollout_origin WHERE singleton=1 AND pristine IN (0,1)) +
                     (SELECT count(*) FROM sqlite_schema WHERE
                       (type='trigger' AND name='delegation_notice_after_fence' AND tbl_name='delegation_attempts') OR
                       (type='index' AND name='pending_delegation_notices' AND tbl_name='delegation_notices'))
              """)) {
        if (!required.next() || required.getInt(1) != 3)
          throw new SQLException("Incomplete managed Plan storage");
      }
      sql.executeQuery(
              """
              SELECT x.pristine, v.boot,v.installation, u.operation,u.activation,u.tokens,
                d.operation,d.approval,d.applied,d.child, g.run,g.revision,g.boot,w.snapshot,w.boot,s.call_slots,s.predecessor
              FROM delegation_rollout_origin x,delegation_verified_plan_routes v,delegation_parent_usage u,
                delegation_budget_actions d,delegation_grant_requests g,delegation_snapshot_writers w,delegation_shell_activations s LIMIT 0
              """)
          .close();
      sql.executeQuery(
              "SELECT attempt,ordinal,cohort,kind,digest,source,rejected FROM delegation_review_steps LIMIT 0")
          .close();
      sql.executeQuery("SELECT attempt,version,state,delivered FROM delegation_notices LIMIT 0")
          .close();
      sql.executeQuery(
              "SELECT scope,registration,billing_route,enabled FROM delegation_verified_plan_routes LIMIT 0")
          .close();
      sql.executeQuery(
              "SELECT attempt,boot,run,agent,profile,approval,reserved FROM delegation_shell_activations LIMIT 0")
          .close();
    }
  }
}
