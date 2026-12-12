package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Audit authority belongs to the issued operation and instance, even after its lease expires. */
public final class CodexCliJournal {
  private static final String TABLE_DEFINITION =
      """
      delegation_cli_processes(
        operation TEXT PRIMARY KEY NOT NULL REFERENCES delegation_operations(id),
        instance TEXT NOT NULL UNIQUE, thread TEXT, terminal TEXT CHECK(terminal IN ('completed','failed')),
        subtotal INTEGER CHECK(subtotal>0), usage TEXT CHECK(length(usage)<=512), anomaly TEXT, exit_code INTEGER, drained INTEGER CHECK(drained IN (0,1))
      ) STRICT
      """;
  private final StorageDatabase db;
  private final SqliteDelegationLedger.Lease lease;
  private final String instance = UUID.randomUUID().toString();

  public CodexCliJournal(StorageDatabase db, SqliteDelegationLedger.Lease lease) {
    this.db = db;
    this.lease = lease;
  }

  static void migrate(Connection c) throws SQLException {
    try (var sql = c.createStatement()) {
      sql.execute("CREATE TABLE IF NOT EXISTS " + TABLE_DEFINITION);
    }
    verify(c);
  }

  static void verify(Connection c) throws SQLException {
    try (var sql = c.createStatement();
        var row =
            sql.executeQuery(
                "SELECT sql FROM sqlite_schema WHERE type='table' AND name='delegation_cli_processes'")) {
      if (!row.next()
          || !("CREATE TABLE " + TABLE_DEFINITION.strip()).equals(row.getString(1).strip()))
        throw new SQLException("Unexpected Codex CLI journal schema");
    }
  }

  public void launchIntent() {
    update(
        """
        INSERT INTO delegation_cli_processes(instance,operation)
        SELECT ?,o.id FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
        WHERE o.attempt_id=? AND o.epoch=? AND a.plan_ref LIKE 'cli-v1:%' AND o.state='POSSIBLE'
        """,
        instance, lease.attempt(), lease.epoch());
  }

  private static final String OWNER =
      " WHERE instance=? AND operation IN (SELECT id FROM delegation_operations WHERE attempt_id=? AND epoch=?)";

  public void observe(String thread, String terminal, Long subtotal, String usage, String anomaly) {
    update(
        """
        UPDATE delegation_cli_processes SET thread=COALESCE(thread,?),terminal=COALESCE(terminal,?),
        subtotal=CASE WHEN ? IS NULL THEN subtotal ELSE MAX(COALESCE(subtotal,0),?) END, usage=CASE WHEN subtotal IS NULL OR ?>subtotal THEN COALESCE(?,usage) ELSE usage END, anomaly=COALESCE(anomaly,?)
        """
            + OWNER
            + " AND (thread IS NULL OR thread=?)",
        thread,
        terminal,
        subtotal,
        subtotal,
        subtotal,
        usage,
        anomaly,
        instance,
        lease.attempt(),
        lease.epoch(),
        thread);
  }

  public void exited(Integer code, boolean drained) {
    exited(code, drained, null);
  }

  public void exited(Integer code, boolean drained, String inputIssue) {
    update(
        "UPDATE delegation_cli_processes SET exit_code=?,drained=?,anomaly=CASE WHEN ? IS NULL THEN anomaly WHEN anomaly IS NULL THEN ? ELSE anomaly||'/'||? END"
            + OWNER
            + " AND drained IS NULL",
        code,
        drained ? 1 : 0,
        inputIssue,
        inputIssue,
        inputIssue,
        instance,
        lease.attempt(),
        lease.epoch());
  }

  private void update(String sql, Object... args) {
    db.transaction(c -> {
      try (var q = c.prepareStatement(sql)) {
        for (int i = 0; i < args.length; i++) q.setObject(i + 1, args[i]);
        if (q.executeUpdate() != 1) throw new IllegalStateException("Codex CLI operation fenced");
      }
      return null;
    });
  }

  static Map<String, String> read(Connection c, String attempt) throws SQLException {
    try (var q =
        c.prepareStatement(
            """
            SELECT p.* FROM delegation_cli_processes p JOIN delegation_operations o ON o.id=p.operation
            WHERE o.attempt_id=?
            """)) {
      q.setString(1, attempt);
      try (var row = q.executeQuery()) {
        if (!row.next()) return Map.of();
        var result = new LinkedHashMap<String, String>();
        result.put("backend", "codex-cli");
        for (var key :
            java.util.List.of(
                "operation",
                "instance",
                "thread",
                "terminal",
                "subtotal",
                "usage",
                "anomaly",
                "exit_code",
                "drained")) {
          if (row.getString(key) != null) result.put(key, row.getString(key));
        }
        return Map.copyOf(result);
      }
    }
  }
}
