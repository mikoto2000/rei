package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

/** Protected, individually and collectively bounded Plan snapshot payloads. */
final class DelegationSnapshotMigration {
  private DelegationSnapshotMigration() {}

  static void apply(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_snapshots(
            id TEXT PRIMARY KEY NOT NULL,
            project TEXT NOT NULL, session TEXT NOT NULL, principal TEXT NOT NULL,
            digest TEXT NOT NULL CHECK(length(digest)=64),
            size INTEGER NOT NULL CHECK(size BETWEEN 1 AND 262144),
            body BLOB NOT NULL CHECK(length(body)=size),
            UNIQUE(project,session,principal,digest)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_protected_attempts(
            attempt_id TEXT PRIMARY KEY NOT NULL REFERENCES delegation_attempts(id),
            snapshot_id TEXT NOT NULL REFERENCES delegation_snapshots(id)
          ) STRICT
          """);
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_preparations(
            attempt_id TEXT PRIMARY KEY NOT NULL REFERENCES delegation_attempts(id),
            approval_receipt TEXT NOT NULL UNIQUE, budget_receipt TEXT NOT NULL UNIQUE,
            snapshot_id TEXT NOT NULL REFERENCES delegation_snapshots(id),
            valid_until INTEGER NOT NULL
          ) STRICT
          """);
    }
    verify(db);
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.executeQuery("SELECT attempt_id,snapshot_id FROM delegation_protected_attempts LIMIT 0")
          .close();
      sql.executeQuery(
              """
              SELECT id, project, session, principal, digest, size, body FROM delegation_snapshots LIMIT 0
              """)
          .close();
      sql.executeQuery(
              """
              SELECT attempt_id, approval_receipt, budget_receipt, snapshot_id, valid_until
              FROM delegation_preparations LIMIT 0
              """)
          .close();
    }
  }
}
