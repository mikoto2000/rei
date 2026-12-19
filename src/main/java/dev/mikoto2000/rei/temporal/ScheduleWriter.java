package dev.mikoto2000.rei.temporal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;

/** C is independent of storage.db. Retained SQLite statements must also see this migration. */
final class ScheduleWriter {
  private ScheduleWriter() {}

  // Use the original transaction manager and physical C connection, including nested callers.
  static JdbcClient client(DataSource source) {
    return JdbcClient.create(
        new TransactionAwareDataSourceProxy(source) {
          @Override
          public Connection getConnection() throws SQLException {
            var c = super.getConnection();
            try {
              org.sqlite.Function.create(
                  c.unwrap(org.sqlite.SQLiteConnection.class),
                  "rei_schedule_writer",
                  new org.sqlite.Function() {
                    @Override
                    protected void xFunc() throws SQLException {
                      result(1);
                    }
                  },
                  0);
              org.sqlite.Function.create(
                  c.unwrap(org.sqlite.SQLiteConnection.class),
                  "rei_schedule_writer_dot",
                  new org.sqlite.Function() {
                    @Override
                    protected void xFunc() throws SQLException {
                      result(1);
                    }
                  },
                  0);
              return c;
            } catch (SQLException | RuntimeException failure) {
              c.close();
              throw failure;
            }
          }
        });
  }

  private static final Map<String, String> GUARDS = guards();

  private static Map<String, String> guards() {
    var result = new java.util.LinkedHashMap<String, String>();
    for (var table :
        List.of(
            "schedules",
            "schedule_history",
            "schedule_intervals",
            "schedule_crons",
            "schedule_events",
            "schedule_bindings",
            "schedule_firings")) {
      for (var action : List.of("INSERT", "UPDATE", "DELETE")) {
        var key = "schedule_writer_" + table + "_" + action;
        result.put(
            key,
            "CREATE TRIGGER "
                + key
                + " BEFORE "
                + action
                + " ON agent_"
                + table
                + " WHEN rei_schedule_writer() IS NOT 1 BEGIN SELECT RAISE(ABORT,'unexpected schedule writer'); END");
      }
    }
    return Map.copyOf(result);
  }

  private static final Map<String, String> DOT = dotGuards();

  // The C3 binary already knows rei_schedule_writer. Retained connections must not
  // activate, consume or cancel even a single ordinary Dot resume reservation.
  private static Map<String, String> dotGuards() {
    var result = new java.util.LinkedHashMap<String, String>();
    GUARDS.forEach((name, sql) -> {
      String key = name + "_dot";
      result.put(
          key,
          sql.replace("TRIGGER " + name + " ", "TRIGGER " + key + " ")
              .replace("rei_schedule_writer()", "rei_schedule_writer_dot()"));
    });
    return Map.copyOf(result);
  }

  static void migrate(JdbcClient db) {
    if (!db.sql("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE name='agent_schedule_writer')")
        .query(Boolean.class)
        .single()) {
      db.sql(
              "CREATE TABLE agent_schedule_writer(generation INTEGER PRIMARY KEY CHECK(generation=1)) STRICT")
          .update();
      db.sql("INSERT INTO agent_schedule_writer VALUES(1)").update();
      for (var guard : GUARDS.values()) db.sql(guard).update();
    }
    if (!db.sql("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE name='agent_schedule_dot_writer')")
        .query(Boolean.class)
        .single()) {
      db.sql(
              "CREATE TABLE agent_schedule_dot_writer(generation INTEGER PRIMARY KEY CHECK(generation=1)) STRICT")
          .update();
      db.sql("INSERT INTO agent_schedule_dot_writer VALUES(1)").update();
      for (var guard : DOT.values()) db.sql(guard).update();
    }
    verify(db);
  }

  static void verify(JdbcClient db) {
    ScheduleReceipts.require(
        db.sql("SELECT generation FROM agent_schedule_writer").query(Integer.class).single() == 1);
    var found =
        db.sql(
                "SELECT name,sql FROM sqlite_schema WHERE type='trigger' AND name GLOB 'schedule_writer_*'")
            .query((rs, i) -> Map.entry(rs.getString(1), rs.getString(2)))
            .list();
    ScheduleReceipts.require(
        db.sql("SELECT generation FROM agent_schedule_dot_writer").query(Integer.class).single()
            == 1);
    ScheduleReceipts.require(
        found.size() == GUARDS.size() + DOT.size()
            && found.stream()
                .allMatch(e ->
                    e.getValue().equals(GUARDS.get(e.getKey()))
                        || e.getValue().equals(DOT.get(e.getKey()))));
  }
}
