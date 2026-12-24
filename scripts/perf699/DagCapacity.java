package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.storage.StorageDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;

final class DagCapacity {
  private DagCapacity() {}

  static Map<String, Long> snapshot(Path root, StorageDatabase db, DataSource m, DataSource c)
      throws Exception {
    var sizes = files(root);
    try (var mc = m.getConnection(); var cc = c.getConnection()) {
      collect("M", mc, sizes, Map.of(
          "graphs", "SELECT count(*) FROM subagent_checkpoints WHERE json_extract(snapshot,'$.kind')='GRAPH'",
          "children", "SELECT count(*) FROM subagent_checkpoints WHERE json_extract(snapshot,'$.kind')='CHILD'"));
      collect("C", cc, sizes, Map.of(
          "ackSteps", "SELECT count(*) FROM checkpoint_parent_steps WHERE ack IS NOT NULL",
          "ackCommands", "SELECT count(*) FROM checkpoint_parent_commands WHERE state='ACK'",
          "savedCommands", "SELECT count(*) FROM checkpoint_parent_commands WHERE state='SAVED'"));
    }
    db.read(s -> {
      collect("S", s, sizes, Map.of(
          "admissions", "SELECT count(*) FROM delegation_parent_admissions",
          "adopted", "SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1",
          "version1", "SELECT count(*) FROM delegation_parent_admissions WHERE version=1",
          "protectedBytes", "SELECT coalesce(sum(size),0) FROM delegation_snapshots",
          "protectedVersions", "SELECT count(*) FROM delegation_snapshots",
          "operations", "SELECT count(*) FROM delegation_operations",
          "possible", "SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'",
          "grantHistory", "SELECT count(*) FROM delegation_grant_history",
          "debits", "SELECT count(*) FROM delegation_grant_debits"));
      return null;
    });
    return sizes;
  }

  private static void collect(String medium, Connection connection, Map<String, Long> values,
                              Map<String, String> metrics) throws SQLException {
    for (String pragma : new String[]{"page_count", "freelist_count", "page_size"})
      values.put(medium + "." + pragma, number(connection, "PRAGMA " + pragma));
    for (var metric : metrics.entrySet())
      values.put(medium + "." + metric.getKey(), number(connection, metric.getValue()));
    var tables = new ArrayList<String>();
    try (var statement = connection.createStatement();
         var rows = statement.executeQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")) {
      while (rows.next()) tables.add(rows.getString(1));
    }
    for (String table : tables) {
      var fields = new ArrayList<String>();
      try (var st = connection.createStatement();
           var rs = st.executeQuery("PRAGMA table_info(" + quote(table) + ")")) {
        while (rs.next()) fields.add("coalesce(length(CAST(" + quote(rs.getString("name")) + " AS BLOB)),0)");
      }
      String key = medium + ".table." + table;
      values.put(key + ".rows", number(connection, "SELECT count(*) FROM " + quote(table)));
      if (!fields.isEmpty())
        values.put(key + ".logicalBytes", number(connection,
            "SELECT coalesce(sum(" + String.join("+", fields) + "),0) FROM " + quote(table)));
    }
  }

  private static String quote(String id) { return "\"" + id.replace("\"", "\"\"") + "\""; }

  private static long number(Connection connection, String sql) throws SQLException {
    try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
      if (!rows.next()) throw new IllegalStateException("Missing scalar inventory value");
      return rows.getLong(1);
    }
  }

  static Map<String, Long> files(Path root) throws IOException {
    var result = new TreeMap<String, Long>();
    for (var medium : Map.of("M", "m.db", "C", "c.db", "S", "storage/storage.db").entrySet()) {
      for (var ending : Map.of("main", "", "wal", "-wal", "shm", "-shm").entrySet()) {
        var path = root.resolve(medium.getValue() + ending.getValue());
        result.put(medium.getKey() + ".file." + ending.getKey(), Files.exists(path) ? Files.size(path) : 0);
      }
    }
    for (String directory : new String[]{"independent", "grant-proof"}) {
      result.put("proof." + directory + ".files", 0L);
      result.put("proof." + directory + ".bytes", 0L);
      try (var stream = Files.walk(root.resolve(directory))) {
        for (var file : stream.filter(Files::isRegularFile).toList()) {
          String name = file.getFileName().toString();
          String kind = name.matches("grant-[0-9]+") ? "grant-history"
              : name.startsWith("child-") ? "child" : name.endsWith(".done") ? "done"
              : name.endsWith(".pending") ? "pending" : "other";
          long size = Files.size(file);
          for (String key : new String[]{"proof." + directory, "proof." + directory + "." + kind}) {
            result.merge(key + ".files", 1L, Long::sum);
            result.merge(key + ".bytes", size, Long::sum);
          }
        }
      }
    }
    return result;
  }

  static Map<String, String> environment(StorageDatabase database, DataSource m, DataSource c)
      throws SQLException {
    var values = new TreeMap<String, String>();
    values.put("os", System.getProperty("os.name"));
    values.put("arch", System.getProperty("os.arch"));
    values.put("java", System.getProperty("java.runtime.version"));
    values.put("jdbc", org.sqlite.SQLiteJDBCLoader.getVersion());
    values.put("processors", Integer.toString(Runtime.getRuntime().availableProcessors()));
    values.put("heapMaxBytes", Long.toString(Runtime.getRuntime().maxMemory()));
    values.put("gc", java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream()
        .map(java.lang.management.GarbageCollectorMXBean::getName).toList().toString());
    try (var mc = m.getConnection(); var cc = c.getConnection()) {
      pragmas("M", mc, values);
      pragmas("C", cc, values);
    }
    database.read(s -> {
      pragmas("S.read", s, values);
      return null;
    });
    database.transaction(s -> {
      pragmas("S.write", s, values);
      return null;
    });
    return values;
  }

  private static void pragmas(String medium, Connection connection, Map<String, String> values)
      throws SQLException {
    for (String pragma : new String[]{"journal_mode", "synchronous", "busy_timeout", "page_size", "user_version"}) {
      try (var statement = connection.createStatement();
           var rows = statement.executeQuery("PRAGMA " + pragma)) {
        if (rows.next()) values.put(medium + "." + pragma, rows.getString(1));
      }
    }
  }
}
