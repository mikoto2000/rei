package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;

/** Records the dispatch owner independently of local account names and registration refreshes. */
final class PlanDispatchOwnershipMigration {
  private PlanDispatchOwnershipMigration() {}

  static void apply(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.execute(
          """
          CREATE TABLE IF NOT EXISTS delegation_dispatch_routes(
            scope TEXT PRIMARY KEY NOT NULL,
            lane TEXT NOT NULL CHECK(lane IN ('LEGACY','MANAGED'))
          ) STRICT
          """);
    }
    verify(db);
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.executeQuery("SELECT scope,lane FROM delegation_dispatch_routes LIMIT 0").close();
    }
  }
}
