package dev.mikoto2000.rei.subagent.inventory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Local observations only. Never add a journal to its mirrored operation value. */
final class UsageInventory {
  private enum Backend {
    HTTP,
    APP,
    HOST,
    CLI,
    CLAUDE,
    COPILOT,
    UNVERIFIED;

    static Backend identify(String ref) {
      if (ref == null || ref.isBlank()) return UNVERIFIED;
      if (ref.startsWith("app-v1:source:")) return HOST;
      if (ref.startsWith("app-v1:")) return APP;
      if (ref.startsWith("cli-v1:")) return CLI;
      if (ref.startsWith("claude-v1:")) return CLAUDE;
      if (ref.startsWith("copilot-v1:")) return COPILOT;
      if (ref.startsWith("review-v1:") || ref.startsWith("fixed-review:") || !ref.contains(":"))
        return HTTP;
      return UNVERIFIED;
    }
  }

  record Summary(
      long operations,
      Long observedSubtotal,
      Long usageUnreported,
      Long missingJournals,
      long unknownUsage,
      long unconfirmedExternal,
      String exposure,
      String certainty) {}

  private static final class Counts {
    long operations, missing, unreported, unknown, external;
    Long subtotal;

    void observe(Long value) {
      if (value != null) subtotal = Math.addExact(subtotal == null ? 0L : subtotal, value);
    }

    Summary summarize(Backend kind, boolean available) {
      return new Summary(
          operations,
          subtotal,
          available ? unreported : null,
          available ? missing : null,
          unknown,
          external,
          kind == Backend.HOST || kind == Backend.UNVERIFIED || !available
              ? "UNVERIFIED"
              : "LOCAL_RECORDS_ONLY",
          unknown > 0 || !available ? "UNVERIFIED" : "REPORTED_ONLY");
    }
  }

  private record Entry(Backend kind, Long tokens, boolean afterClose, int rows) {}

  private final Map<String, Entry> entries = new HashMap<>();
  private final Map<Backend, Counts> counts = new java.util.EnumMap<>(Backend.class);
  private final Set<Backend> absent = java.util.EnumSet.noneOf(Backend.class);
  private long unattributed;
  private long conflicts;

  private void read(Connection db, Backend kind, String query) throws SQLException {
    try (var sql = db.createStatement();
        var rows = sql.executeQuery(query)) {
      while (rows.next()) {
        String operation = rows.getString(1);
        long tokens = rows.getLong(2);
        var entry = new Entry(kind, rows.wasNull() ? null : tokens, rows.getBoolean(3), 1);
        entries.merge(
            operation,
            entry,
            (first, other) ->
                new Entry(
                    Backend.UNVERIFIED,
                    null,
                    first.afterClose() || other.afterClose(),
                    first.rows() + 1));
      }
    } catch (SQLException error) {
      if (error.getErrorCode() != 1) throw error;
      absent.add(kind);
      if (kind == Backend.APP) absent.add(Backend.HOST);
    }
  }

  Map<String, Summary> collect(Connection db, Map<String, Long> metrics, Set<String> missing)
      throws SQLException {
    read(db, Backend.CLI, "SELECT operation,subtotal,0 FROM S.delegation_cli_processes");
    read(db, Backend.CLAUDE, "SELECT operation,subtotal,0 FROM S.delegation_claude_processes");
    read(db, Backend.APP, "SELECT operation,observed_tokens,0 FROM S.delegation_app_sessions");
    read(
        db,
        Backend.COPILOT,
        """
        SELECT operation,observed_tokens,
          (CASE WHEN json_valid(usage_samples) THEN json_type(usage_samples,'$.afterClose') END) IS NOT NULL
        FROM S.delegation_copilot_sessions
        """);
    for (Backend kind : absent) missing.add(kind.name() + "_JOURNAL");
    try (var sql = db.createStatement();
        var row =
            sql.executeQuery(
                """
                SELECT o.id,a.plan_ref,o.ordinal,o.observed_tokens,o.state,o.epoch<=a.epoch
                FROM S.delegation_operations o LEFT JOIN S.delegation_attempts a ON a.id=o.attempt_id
                """)) {
      while (row.next()) {
        long value = row.getLong(4);
        Long observed = row.wasNull() ? null : value;
        accept(
            row.getBoolean(6) ? Backend.identify(row.getString(2)) : Backend.UNVERIFIED,
            row.getInt(3),
            observed,
            !"TERMINAL".equals(row.getString(5)),
            entries.remove(row.getString(1)));
      }
    } catch (SQLException error) {
      if (error.getErrorCode() != 1) throw error;
      missing.addAll(
          java.util.List.of(
              "accounting",
              "observedSubtotal",
              "unknownUsage",
              "unconfirmedExternal",
              "unattributedJournals",
              "missingJournals",
              "usageUnreported",
              "journalConflicts"));
      return Map.of();
    }
    for (var orphan : entries.values()) unattributed += orphan.rows();
    metrics.put("unattributedJournals", unattributed);
    metrics.put("journalConflicts", conflicts);
    var report = new TreeMap<String, Summary>();
    Counts total = new Counts();
    boolean complete = true;
    for (var item : counts.entrySet()) {
      Backend backend = item.getKey();
      Counts part = item.getValue();
      boolean available = !absent.contains(backend) && backend != Backend.UNVERIFIED;
      complete &= available;
      report.put(backend.name(), part.summarize(backend, available));
      total.observe(part.subtotal);
      total.unknown += part.unknown;
      total.external += part.external;
      total.missing += part.missing;
      total.unreported += part.unreported;
    }
    if (total.subtotal != null) metrics.put("observedSubtotal", total.subtotal);
    else missing.add("observedSubtotal");
    metrics.put("unknownUsage", total.unknown);
    metrics.put("unconfirmedExternal", total.external);
    if (complete) {
      metrics.put("usageUnreported", total.unreported);
      metrics.put("missingJournals", total.missing);
    } else missing.addAll(java.util.List.of("usageUnreported", "missingJournals"));
    return report;
  }

  private void accept(Backend kind, int ordinal, Long ledger, boolean possible, Entry journal) {
    boolean host = kind == Backend.HOST;
    boolean response = host && ordinal == 2;
    if (kind == Backend.UNVERIFIED
        || ordinal < 1
        || (host && ordinal > 2)
        || (journal != null && (response || journal.kind() != (host ? Backend.APP : kind)))) {
      if (journal != null) unattributed += journal.rows();
      conflicts++;
      kind = Backend.UNVERIFIED;
    }
    var part = counts.computeIfAbsent(kind, k -> new Counts());
    part.operations++;
    if (possible || (journal != null && journal.afterClose())) part.external++;
    if (kind == Backend.UNVERIFIED) {
      part.unknown++;
      return;
    }
    // A dependent host response is an operation, never another model turn.
    if (response) return;
    boolean expected = kind != Backend.HTTP;
    boolean missing = expected && journal == null;
    if (missing) part.missing++;
    Long sample = journal == null ? null : journal.tokens();
    if (sample != null && ledger != null && !sample.equals(ledger)) conflicts++;
    if (sample == null && (kind == Backend.HTTP || kind == Backend.APP)) sample = ledger;
    if (!missing && sample == null) part.unreported++;
    part.observe(sample);
    if (missing
        || ledger == null
        || (kind != Backend.HTTP && kind != Backend.APP)
        || !ledger.equals(sample)) part.unknown++;
  }
}
