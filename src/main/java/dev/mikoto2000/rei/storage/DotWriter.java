package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** Schema 39. Even a held v38 writer knows the previous grant function. */
final class DotWriter {
  private DotWriter() {}

  private static final String MEMBERS =
      """
      CREATE TABLE dot_members(
      request TEXT PRIMARY KEY NOT NULL REFERENCES dot_requests(id), generation TEXT NOT NULL UNIQUE,
      receipt TEXT NOT NULL UNIQUE, member TEXT NOT NULL, role TEXT NOT NULL, ordinal INTEGER NOT NULL CHECK(ordinal=0),
      definition TEXT NOT NULL, epoch TEXT NOT NULL, checkpoint INTEGER,
      admission TEXT, child TEXT, response TEXT, digest TEXT, proof TEXT,
      reviewed TEXT, adopted TEXT, notified TEXT, stopped INTEGER NOT NULL DEFAULT 0, resumed TEXT)
      """
          .strip();

  private static final Map<String, String> GUARDS = guards();

  private static Map<String, String> guards() {
    var sql = new java.util.LinkedHashMap<String, String>();
    var tables =
        new java.util.ArrayList<>(
            List.of(
                "dot_requests", "dot_receipts", "dot_audit", "dot_resume_intents", "dot_members"));
    for (String name : GrantWriter.protectedTables()) tables.add("delegation_" + name);
    for (String table : tables) {
      for (String action : List.of("INSERT", "UPDATE", "DELETE")) {
        String key = "dot_writer_" + table + "_" + action;
        sql.put(
            key,
            "CREATE TRIGGER "
                + key
                + " BEFORE "
                + action
                + " ON "
                + table
                + " WHEN rei_grant_writer_39() IS NOT 39 BEGIN SELECT RAISE(ABORT,'stale writer'); END");
      }
    }
    sql.put(
        "dot_writer_delivery",
        "CREATE TRIGGER dot_writer_delivery BEFORE UPDATE OF delivery,id ON dot_requests BEGIN SELECT RAISE(ABORT,'immutable delivery'); END");
    sql.put(
        "dot_writer_member",
        "CREATE TRIGGER dot_writer_member BEFORE UPDATE OF request,generation,receipt,member,role,ordinal,definition,epoch ON dot_members BEGIN SELECT RAISE(ABORT,'immutable member'); END");
    return Map.copyOf(sql);
  }

  static void connect(Connection c) throws SQLException {
    org.sqlite.Function.create(
        c.unwrap(org.sqlite.SQLiteConnection.class),
        "rei_grant_writer_39",
        new org.sqlite.Function() {
          @Override
          protected void xFunc() throws SQLException {
            result(39);
          }
        },
        0);
  }

  static void migrate(Connection c) throws SQLException {
    try (var st = c.createStatement()) {
      boolean missing;
      try (var rows =
          st.executeQuery(
              "SELECT count(*) FROM pragma_table_info('dot_requests') WHERE name='delivery'")) {
        missing = rows.next() && rows.getInt(1) == 0;
      }
      if (missing) {
        st.execute(
            "ALTER TABLE dot_requests ADD COLUMN delivery TEXT NOT NULL DEFAULT 'POLL' CHECK(delivery IN ('POLL','HOST'))");
      }
      st.execute("CREATE TABLE IF NOT EXISTS " + MEMBERS.substring("CREATE TABLE ".length()));
      st.execute(
          "CREATE INDEX IF NOT EXISTS dot_request_retention ON dot_requests(created) WHERE publication IS NOT NULL OR review_note IS NOT NULL");
      st.execute(
          "CREATE INDEX IF NOT EXISTS dot_result_retention ON dot_receipts(received) WHERE result IS NOT NULL");
      st.execute("CREATE INDEX IF NOT EXISTS dot_audit_retention ON dot_audit(created)");
      for (var sql : GUARDS.values())
        st.execute("CREATE TRIGGER IF NOT EXISTS " + sql.substring("CREATE TRIGGER ".length()));
    }
    verify(c);
  }

  static void verify(Connection c) throws SQLException {
    try (var st = c.createStatement()) {
      try (var r =
          st.executeQuery(
              "SELECT name,sql FROM sqlite_schema WHERE name='dot_members' OR (type='trigger' AND name GLOB 'dot_writer_*')")) {
        int checked = 0;
        while (r.next()) {
          String name = r.getString(1);
          String sql = "dot_members".equals(name) ? MEMBERS : GUARDS.get(name);
          if (sql == null || !sql.equals(r.getString(2)))
            throw new SQLException("Unexpected Dot schema");
          checked++;
        }
        if (checked != GUARDS.size() + 1) throw new SQLException("Missing Dot writer guard");
      }
      try (var r =
          st.executeQuery(
              "SELECT count(*) FROM dot_requests q LEFT JOIN dot_members m ON m.request=q.id WHERE q.delivery NOT IN ('POLL','HOST') OR (q.delivery='HOST')<>(m.request IS NOT NULL)")) {
        if (!r.next() || r.getInt(1) != 0) throw new SQLException("Inconsistent Dot delivery");
      }
    }
  }
}
