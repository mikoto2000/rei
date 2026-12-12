package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

final class ParentSchema {
  private ParentSchema() {}

  private static final List<String> TABLES =
      List.of(
          """
          delegation_parent_roots(
            root TEXT PRIMARY KEY,project TEXT NOT NULL,session TEXT NOT NULL,principal TEXT NOT NULL,
            parent TEXT NOT NULL,authority TEXT NOT NULL,owner TEXT NOT NULL,boot TEXT NOT NULL,
            epoch INTEGER NOT NULL DEFAULT 1,stop_version INTEGER NOT NULL DEFAULT 0,
            state TEXT NOT NULL CHECK(state IN ('OPEN','CLOSED')), revision INTEGER NOT NULL DEFAULT 0,
            UNIQUE(project,session,principal,parent)
          ) STRICT
          """,
          """
          delegation_parent_admissions(
            receipt TEXT PRIMARY KEY,root TEXT NOT NULL REFERENCES delegation_parent_roots(root),
            path TEXT NOT NULL,slot TEXT NOT NULL,input TEXT NOT NULL,agent TEXT NOT NULL,
            profile TEXT NOT NULL,plan TEXT NOT NULL,child TEXT NOT NULL UNIQUE,
            attempt TEXT UNIQUE REFERENCES delegation_attempts(id),lineage TEXT,grant_digest TEXT,
            local_reserved INTEGER NOT NULL DEFAULT 0,local_calls INTEGER NOT NULL DEFAULT 0,local_tokens INTEGER,local_unknown INTEGER NOT NULL DEFAULT 0,
            adopted INTEGER NOT NULL DEFAULT 0,version INTEGER NOT NULL DEFAULT 0 CHECK(version IN (0,1)),
            response TEXT REFERENCES delegation_snapshots(id),digest TEXT,
            UNIQUE(root,path,slot)
          ) STRICT
          """,
          """
          delegation_parent_stops(
            root TEXT NOT NULL REFERENCES delegation_parent_roots(root),version INTEGER NOT NULL,
            request TEXT NOT NULL UNIQUE,reason TEXT NOT NULL,origin_revision INTEGER NOT NULL,
            committed TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,PRIMARY KEY(root,version)
          ) STRICT
          """,
          """
          delegation_parent_delivery(
            receipt TEXT PRIMARY KEY REFERENCES delegation_parent_admissions(receipt),
            request TEXT NOT NULL REFERENCES delegation_parent_stops(request),state TEXT NOT NULL
          ) STRICT
          """);

  static void migrate(Connection c) throws SQLException {
    try (var s = c.createStatement()) {
      for (String table : TABLES) s.execute("CREATE TABLE IF NOT EXISTS " + table);
    }
    verify(c);
  }

  static void verify(Connection c) throws SQLException {
    try (var q =
        c.prepareStatement("SELECT sql FROM sqlite_schema WHERE type='table' AND name=?")) {
      for (String table : TABLES) {
        q.setString(1, table.substring(0, table.indexOf('(')));
        try (var r = q.executeQuery()) {
          if (!r.next() || !("CREATE TABLE " + table.strip()).equals(r.getString(1).strip()))
            throw new SQLException("Unexpected parent admission schema");
        }
      }
    }
  }
}
