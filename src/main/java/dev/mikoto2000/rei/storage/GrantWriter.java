package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Schema 38. A legacy prepared statement cannot acquire the current connection capability. */
final class GrantWriter {
  private GrantWriter() {}

  // Scope the guard to the shared admission, transport, authority and accounting tables.
  private static final List<String> PROTECTED =
      List.of(
          "attempts",
          "operations",
          "exposure",
          "decisions",
          "grants",
          "grant_requests",
          "grant_debits",
          "shell_activations",
          "dispatch_routes",
          "verified_plan_routes",
          "budget_actions",
          "review_steps",
          "protected_attempts",
          "snapshots",
          "snapshot_writers",
          "preparations",
          "parent_roots",
          "parent_admissions",
          "parent_stops",
          "parent_delivery",
          "parent_usage",
          "grant_books",
          "grant_authorities",
          "grant_aliases",
          "grant_history",
          "grant_reviews",
          "grant_applications",
          "grant_versions",
          "grant_uses");

  static List<String> protectedTables() {
    return PROTECTED;
  }

  static void connect(Connection c) throws SQLException {
    DotWriter.connect(c);
    HostSchema.connect(c);
    // Instrumented JDBC connections may wrap the native SQLite handle.
    org.sqlite.Function.create(
        c.unwrap(org.sqlite.SQLiteConnection.class),
        "rei_grant_writer",
        new org.sqlite.Function() {
          @Override
          protected void xFunc() throws SQLException {
            result(38);
          }
        },
        0);
  }

  private static final java.util.Map<String, String> GUARDS = guards();

  private static java.util.Map<String, String> guards() {
    var result = new java.util.LinkedHashMap<String, String>();
    for (String name : PROTECTED) {
      for (String action : List.of("INSERT", "UPDATE", "DELETE")) {
        var key = "grant_writer_" + name + "_" + action;
        result.put(
            key,
            key
                + " BEFORE "
                + action
                + " ON delegation_"
                + name
                + " WHEN rei_grant_writer() IS NOT 38 BEGIN SELECT RAISE(ABORT,'unexpected grant writer'); END");
      }
    }
    return java.util.Collections.unmodifiableMap(result);
  }

  static void migrate(Connection c) throws SQLException {
    try (var st = c.createStatement()) {
      for (var trigger : GUARDS.values()) st.execute("CREATE TRIGGER IF NOT EXISTS " + trigger);
    }
    verify(c);
  }

  static void verify(Connection c) throws SQLException {
    try (var st =
            c.prepareStatement(
                "SELECT name,sql FROM sqlite_schema WHERE type='trigger' AND name GLOB 'grant_writer_*'");
        var r = st.executeQuery()) {
      int checked = 0;
      while (r.next()) {
        var expected = GUARDS.get(r.getString(1));
        if (expected == null || !("CREATE TRIGGER " + expected).equals(r.getString(2)))
          throw new SQLException("Grant writer trigger mismatch");
        checked++;
      }
      if (checked != GUARDS.size()) throw new SQLException("Missing grant writer triggers");
    }
  }

  static void require(StorageDatabase db, Connection c) throws SQLException {
    db.requireGrantOwner();
    try {
      verify(c);
      GrantSchema.verify(c);
    } catch (SQLException mismatch) {
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    }
  }
}
