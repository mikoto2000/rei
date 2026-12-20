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
    LOCAL,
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
  private final Map<String, Long> hostOperations = new HashMap<>();

  // Each independent marker can survive the loss of another table. Like HostReceipts.source,
  // keep the hold even if the plan prefix or every operation has disappeared.
  private void sources(Connection db, String query, Set<String> missing) throws SQLException {
    try (var sql = db.createStatement();
        var rows = sql.executeQuery(query)) {
      while (rows.next()) hostOperations.put(rows.getString(1), 0L);
    } catch (SQLException unavailable) {
      if (unavailable.getErrorCode() != 1) throw unavailable;
      missing.add("hostAttribution");
    }
  }

  private void local(
      Connection db, Map<String, Summary> report, Map<String, Long> metrics, Set<String> missing)
      throws SQLException {
    try (var sql = db.createStatement();
        var r =
            sql.executeQuery(
                """
                SELECT count(*),sum(local_tokens),count(*)-count(local_tokens),
                  count(CASE WHEN local_unknown<>0 OR local_tokens IS NULL OR plan NOT GLOB 'usage-v2/*' THEN 1 END)
                FROM S.delegation_parent_admissions WHERE attempt IS NULL AND local_calls=1
                """)) {
      if (!r.next()) throw new SQLException("Missing local count");
      var local = new Counts();
      local.operations = r.getLong(1);
      long tokens = r.getLong(2);
      if (!r.wasNull()) local.observe(tokens);
      local.unreported = r.getLong(3);
      local.unknown = r.getLong(4);
      metrics.put("localUnknown", local.unknown);
      report.put("LOCAL", local.summarize(Backend.LOCAL, true));
    } catch (SQLException unavailable) {
      if (unavailable.getErrorCode() != 1) throw unavailable;
      missing.add("localUnknown");
      missing.add("LOCAL");
    }
  }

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
    var report = new TreeMap<String, Summary>();
    local(db, report, metrics, missing);
    sources(
        db, "SELECT id FROM S.delegation_attempts WHERE plan_ref LIKE 'app-v1:source:%'", missing);
    sources(db, "SELECT attempt FROM S.delegation_host_calls", missing);
    sources(
        db,
        "SELECT a.id FROM S.delegation_attempts a JOIN S.delegation_host_limits l ON l.scope=a.exposure_scope",
        missing);
    sources(
        db,
        "SELECT a.id FROM S.delegation_attempts a JOIN S.delegation_parent_roots r ON r.parent=a.admission WHERE r.authority LIKE 'source/v1/%'",
        missing);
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
                SELECT o.id,a.plan_ref,o.ordinal,o.observed_tokens,o.state,o.epoch<=a.epoch,o.attempt_id
                FROM S.delegation_operations o LEFT JOIN S.delegation_attempts a ON a.id=o.attempt_id
                """)) {
      while (row.next()) {
        long value = row.getLong(4);
        Long observed = row.wasNull() ? null : value;
        var backend = Backend.identify(row.getString(2));
        boolean source =
            hostOperations.computeIfPresent(row.getString(7), (key, n) -> n + 1) != null;
        if (source && backend != Backend.HOST) {
          conflicts++;
          backend = Backend.HOST;
        }
        accept(
            row.getBoolean(6) ? backend : Backend.UNVERIFIED,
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
      return report;
    }
    for (var orphan : entries.values()) unattributed += orphan.rows();
    if (absent.isEmpty() || unattributed > 0) metrics.put("unattributedJournals", unattributed);
    if (!absent.isEmpty()) missing.add("unattributedJournals");
    metrics.put("journalConflicts", conflicts);
    // An offline DB cannot prove a matching independent host receipt. Preserve both slots.
    if (!hostOperations.isEmpty()) {
      var host = counts.computeIfAbsent(Backend.HOST, k -> new Counts());
      host.external = hostOperations.values().stream().mapToLong(n -> Math.max(n, 2)).sum();
      host.unknown = hostOperations.size();
    }
    Counts total = new Counts();
    boolean complete = absent.isEmpty();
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
