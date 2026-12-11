package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

final class AppServerMigration {
  private AppServerMigration() {}

  static void apply(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.execute(
          """
          CREATE TABLE delegation_app_sessions(
            operation TEXT PRIMARY KEY NOT NULL REFERENCES delegation_operations(id),
            instance TEXT NOT NULL UNIQUE, stage TEXT NOT NULL CHECK(stage IN
              ('LAUNCH','THREAD_INTENT','THREAD','TURN_INTENT','TURN')),
            thread TEXT, turn TEXT, interrupt_requested INTEGER NOT NULL DEFAULT 0
              CHECK(interrupt_requested IN (0,1)),
            CHECK((thread IS NOT NULL) = (stage IN ('THREAD','TURN_INTENT','TURN'))),
            CHECK((turn IS NOT NULL) = (stage = 'TURN'))
          ) STRICT
          """);
    }
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.executeQuery(
              "SELECT operation,instance,stage,thread,turn,interrupt_requested FROM delegation_app_sessions LIMIT 0")
          .close();
    }
  }
}
