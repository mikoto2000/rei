package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

final class AppServerMigration {
  private AppServerMigration() {}

  private static final String SCHEMA =
      """
      CREATE TABLE delegation_app_sessions(
        operation TEXT PRIMARY KEY NOT NULL REFERENCES delegation_operations(id),
        instance TEXT NOT NULL UNIQUE, stage TEXT NOT NULL CHECK(stage IN
          ('LAUNCH','THREAD_INTENT','THREAD','TURN_INTENT','TURN')),
        observed_tokens INTEGER CHECK(observed_tokens>=0), terminal_status TEXT
          CHECK(terminal_status IN ('completed','interrupted','failed')), final_item TEXT,
        thread TEXT, turn TEXT, interrupt_requested INTEGER NOT NULL DEFAULT 0
          CHECK(interrupt_requested IN (0,1)),
        CHECK((thread IS NOT NULL) = (stage IN ('THREAD','TURN_INTENT','TURN'))),
        CHECK((turn IS NOT NULL) = (stage = 'TURN'))
      ) STRICT
      """;

  static void apply(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      boolean exists;
      try (var row =
          sql.executeQuery("SELECT 1 FROM sqlite_schema WHERE name='delegation_app_sessions'")) {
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
                "SELECT sql FROM sqlite_schema WHERE type='table' AND name='delegation_app_sessions'")) {
      if (!row.next() || !SCHEMA.strip().equals(row.getString(1).strip()))
        throw new SQLException("Unexpected App Server journal schema");
    }
  }
}
