package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

final class CopilotMigration {
  private CopilotMigration() {}

  private static final String SCHEMA =
      """
      CREATE TABLE delegation_copilot_sessions(
        operation TEXT PRIMARY KEY NOT NULL REFERENCES delegation_operations(id),
        instance TEXT NOT NULL UNIQUE, session TEXT NOT NULL, client_turn TEXT NOT NULL,
        stage TEXT NOT NULL CHECK(stage IN ('LAUNCH','CREATE_INTENT','CREATED','SEND_INTENT','RECEIVED')),
        message TEXT, turn TEXT, final_message TEXT, observed_tokens INTEGER CHECK(observed_tokens>=0),
        usage_samples TEXT CHECK(usage_samples IS NULL OR length(usage_samples)<=16384),
        idle_event TEXT, abort_accepted INTEGER NOT NULL DEFAULT 0 CHECK(abort_accepted IN (0,1)),
        abort_requested INTEGER NOT NULL DEFAULT 0 CHECK(abort_requested IN (0,1)),
        CHECK((message IS NOT NULL) = (stage='RECEIVED'))
      ) STRICT
      """;

  static void apply(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      boolean exists;
      try (var row =
          sql.executeQuery(
              "SELECT 1 FROM sqlite_schema WHERE name='delegation_copilot_sessions'")) {
        exists = row.next();
      }
      if (!exists) sql.execute(SCHEMA);
    }
    verify(db);
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement();
        var row =
            sql.executeQuery(
                "SELECT sql FROM sqlite_schema WHERE type='table' AND name='delegation_copilot_sessions'")) {
      if (!row.next() || !SCHEMA.strip().equals(row.getString(1).strip()))
        throw new SQLException("Unexpected Copilot journal schema");
    }
  }
}
