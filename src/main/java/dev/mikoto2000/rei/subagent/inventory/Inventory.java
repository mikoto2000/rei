package dev.mikoto2000.rei.subagent.inventory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Only fixed labels and aggregate facts leave the operator's isolated process. */
record Inventory(
    int generation,
    String storageOrigin,
    String migration,
    Map<String, String> media,
    Map<String, Long> metrics,
    List<String> missing) {
  static Inventory assess(Connection db, int version, Map<String, String> media)
      throws SQLException {
    var facts = new Facts(db);
    for (String name : List.of("C", "M")) if (!media.containsKey(name)) facts.missing.add(name);
    facts.measure(
        "migrations",
        "SELECT count(*) FROM S.storage_migrations WHERE version=(SELECT user_version FROM pragma_user_version('S')) AND status='COMPLETE'");
    facts.measure(
        "pristine",
        "SELECT pristine FROM S.delegation_rollout_origin WHERE singleton=1 AND pristine IN (0,1)");
    facts.measure("operations", "SELECT count(*) FROM S.delegation_operations");
    long origin = facts.values.getOrDefault("pristine", -1L);
    String label =
        version < 31
            ? "PRE_31"
            : origin == 0 ? "PRE_EXISTING" : origin == 1 ? "FRESH_AT_31" : "UNVERIFIED";
    return new Inventory(
        version, label, "HOLD", new TreeMap<>(media), facts.values, List.copyOf(facts.missing));
  }

  private static final class Facts {
    private final Connection db;
    private final Map<String, Long> values = new TreeMap<>();
    private final TreeSet<String> missing = new TreeSet<>();

    Facts(Connection db) {
      this.db = db;
    }

    // Each statement is an internal literal. Unavailable historical columns never constitute zero.
    void measure(String key, String query) throws SQLException {
      try (var sql = db.createStatement();
          var row = sql.executeQuery(query)) {
        if (row.next()) {
          long value = row.getLong(1);
          if (!row.wasNull() && value >= 0 && !row.next()) {
            values.put(key, value);
            return;
          }
        }
      } catch (SQLException error) {
        if (error.getErrorCode() != 1) throw error;
      }
      missing.add(key);
    }
  }
}
