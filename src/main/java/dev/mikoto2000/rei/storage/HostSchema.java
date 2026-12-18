package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** Only this writer knows that slot two is reserved exclusively for a dependent response. */
final class HostSchema {
  private HostSchema() {}

  private static final Map<String, String> OBJECTS = definitions();

  private static Map<String, String> definitions() {
    var ddl = new java.util.LinkedHashMap<String, String>();
    ddl.put(
        "delegation_host_limits",
        "CREATE TABLE delegation_host_limits(scope TEXT PRIMARY KEY NOT NULL REFERENCES delegation_exposure(scope), ordinary INTEGER NOT NULL CHECK(ordinary=1))");
    ddl.put(
        "delegation_host_calls",
        """
        CREATE TABLE delegation_host_calls(
        attempt TEXT PRIMARY KEY NOT NULL REFERENCES delegation_attempts(id),
        root TEXT NOT NULL UNIQUE REFERENCES delegation_parent_roots(root),
        boot TEXT NOT NULL, binding TEXT NOT NULL, payer TEXT NOT NULL REFERENCES delegation_host_limits(scope),
        parent TEXT UNIQUE REFERENCES delegation_operations(id), request TEXT UNIQUE, frame TEXT, decision TEXT UNIQUE,
        child TEXT UNIQUE REFERENCES delegation_operations(id),
        stage TEXT NOT NULL, until_ms INTEGER NOT NULL, included INTEGER CHECK(included>=0), rpc TEXT, wait_until INTEGER)
        """
            .strip());
    ddl.put(
        "delegation_host_events",
        """
        CREATE TABLE delegation_host_events(
        attempt TEXT NOT NULL REFERENCES delegation_host_calls(attempt), stage TEXT NOT NULL,
        detail TEXT NOT NULL, proof TEXT NOT NULL, seq INTEGER NOT NULL,
        PRIMARY KEY(attempt,stage), UNIQUE(attempt,seq))
        """
            .strip());
    var tables = new java.util.ArrayList<>(ddl.keySet());
    for (var name : GrantWriter.protectedTables()) tables.add("delegation_" + name);
    tables.addAll(
        List.of(
            "delegation_app_sessions",
            "dot_requests",
            "dot_receipts",
            "dot_resume_intents",
            "dot_audit",
            "dot_members"));
    for (String table : tables)
      for (String op : List.of("INSERT", "UPDATE", "DELETE")) {
        String key = "host40_" + table + "_" + op;
        ddl.put(
            key,
            "CREATE TRIGGER "
                + key
                + " BEFORE "
                + op
                + " ON "
                + table
                + " WHEN rei_grant_writer_40() IS NOT 40 BEGIN SELECT RAISE(ABORT,'stale disclosure writer'); END");
      }
    return java.util.Collections.unmodifiableMap(ddl);
  }

  static void connect(Connection c) throws SQLException {
    org.sqlite.Function.create(
        c.unwrap(org.sqlite.SQLiteConnection.class),
        "rei_grant_writer_40",
        new org.sqlite.Function() {
          @Override
          protected void xFunc() throws SQLException {
            result(40);
          }
        },
        0);
  }

  static void migrate(Connection c) throws SQLException {
    try (var st = c.createStatement()) {
      for (var sql : OBJECTS.values())
        if (sql.startsWith("CREATE TABLE "))
          st.execute("CREATE TABLE IF NOT EXISTS " + sql.substring("CREATE TABLE ".length()));
        else
          st.execute("CREATE TRIGGER IF NOT EXISTS " + sql.substring("CREATE TRIGGER ".length()));
    }
    verify(c);
  }

  static void verify(Connection c) throws SQLException {
    try (var st = c.createStatement();
        var rows =
            st.executeQuery(
                "SELECT name,sql FROM sqlite_schema WHERE name GLOB 'host40_*' OR name GLOB 'delegation_host_*'")) {
      int seen = 0;
      while (rows.next()) {
        if (!rows.getString(2).equals(OBJECTS.get(rows.getString(1))))
          throw new SQLException("Changed host disclosure schema");
        seen++;
      }
      if (seen != OBJECTS.size()) throw new SQLException("Missing host disclosure protection");
    }
  }
}
