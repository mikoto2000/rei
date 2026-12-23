package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.CutoverFiles.hash;
import static dev.mikoto2000.rei.storage.CutoverFiles.hex;
import static dev.mikoto2000.rei.storage.CutoverFiles.require;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** The allow-list is intentionally smaller than the legacy schema. No cross-store deletes. */
record CutoverFacts(
    Map<String, Long> counts, String preserved, String before, boolean externalHold, String stop) {
  private static final String REVIEWS = "external_reviews", REQUESTS = "implementation_requests";
  private static final Pattern UUID =
      Pattern.compile(
          "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}", Pattern.CASE_INSENSITIVE);
  private static final String REVIEW_FIELDS =
      "id,project,root,session,run,target,previous,status,created,completed,result,agent";
  private static final String REQUEST_FIELDS =
      "id,version,hash,project,root,session,origin_run,origin_message,source,provider,base,previous,spec,envelope,policy,authorization,status,receipt,result,created,updated,claim_owner";

  static long number(Connection db, String query) throws SQLException {
    try (var s = db.createStatement();
        var r = s.executeQuery(query)) {
      if (!r.next()) throw new SQLException("missing");
      return r.getLong(1);
    }
  }

  static void check(Connection db) throws SQLException, IOException {
    try (var s = db.createStatement()) {
      try (var r = s.executeQuery("pragma integrity_check")) {
        require(r.next() && "ok".equals(r.getString(1)) && !r.next(), "integrity");
      }
      try (var r = s.executeQuery("pragma foreign_key_check")) {
        require(!r.next(), "references");
      }
    }
  }

  private static void shape(Connection c, String table, String columns)
      throws SQLException, IOException {
    try (var q =
        c.prepareStatement(
            "SELECT name,pk,hidden,type,[notnull] FROM pragma_table_xinfo(?) ORDER BY cid")) {
      q.setString(1, table);
      try (var r = q.executeQuery()) {
        var nullable =
            table.equals(REVIEWS)
                ? Set.of("id", "target", "previous", "completed", "result")
                : Set.of("id", "previous", "authorization", "receipt", "result", "claim_owner");
        var numeric = Set.of("created", "completed", "updated", "version");
        for (var col : columns.split(",")) {
          require(
              r.next()
                  && col.equals(r.getString(1))
                  && r.getInt(2) == (col.equals("id") ? 1 : 0)
                  && r.getInt(3) == 0
                  && (numeric.contains(col) ? "INTEGER" : "TEXT").equals(r.getString(4))
                  && r.getInt(5) == (nullable.contains(col) ? 0 : 1),
              "shape");
        }
        require(!r.next(), "shape");
      }
    }
    try (var q =
        c.prepareStatement(
            "SELECT count(*) FROM sqlite_schema WHERE type='table' AND name=? AND sql LIKE 'CREATE TABLE %'")) {
      q.setString(1, table);
      try (var r = q.executeQuery()) {
        require(r.next() && r.getLong(1) == 1, "table");
      }
    }
  }

  static CutoverFacts inspect(Connection s, Connection c, Connection m)
      throws SQLException, IOException {
    for (var db : List.of(s, c, m)) check(db);
    require(
        number(s, "PRAGMA user_version") == 43 && StorageMigrationCoordinator.SCHEMA_VERSION == 43,
        "schema");
    StorageMigrationCoordinator.verifyReadyTables(s, StorageMigrationCoordinator.SCHEMA_VERSION);
    shape(c, REVIEWS, REVIEW_FIELDS);
    shape(c, REQUESTS, REQUEST_FIELDS);
    require(
        number(
                c,
                "SELECT count(*) FROM sqlite_schema WHERE type='trigger' AND lower(tbl_name) IN ('external_reviews','implementation_requests')")
            == 0,
        "trigger");
    var a = new TreeMap<String, Long>();
    a.put("deniedScopes", number(s, "SELECT count(*) FROM delegation_exposure WHERE denied<>0"));
    a.put("operations", number(s, "SELECT count(*) FROM delegation_operations"));
    a.put(
        "possible",
        number(s, "SELECT count(*) FROM delegation_operations WHERE state<>'TERMINAL'"));
    a.put(
        "tokensKnownSubtotal",
        number(s, "SELECT coalesce(sum(observed_tokens),0) FROM delegation_operations"));
    a.put(
        "usageUnknown",
        number(s, "SELECT count(*) FROM delegation_operations WHERE observed_tokens IS NULL"));
    a.put("attempts", number(s, "SELECT count(*) FROM delegation_attempts"));
    a.put(
        "unsettled",
        number(s, "SELECT count(*) FROM delegation_attempts WHERE state IN ('ACTIVE','UNKNOWN')"));
    a.put(
        "approvalConsumed",
        number(s, "SELECT count(*) FROM delegation_attempts WHERE approval_consumed=1"));
    a.put("decisions", number(s, "SELECT count(*) FROM delegation_decisions"));
    a.put("debits", number(s, "SELECT count(*) FROM delegation_grant_debits"));
    a.put(
        "reserved",
        number(s, "SELECT count(*) FROM delegation_shell_activations WHERE reserved<>0"));
    a.put("exposureScopes", number(s, "SELECT count(*) FROM delegation_exposure"));
    a.put("approvals", number(c, "SELECT count(*) FROM tool_approvals"));
    a.put("pending", number(c, "SELECT count(*) FROM tool_approvals WHERE status='PENDING'"));
    a.put(
        "approved",
        number(
            c,
            "SELECT count(*) FROM tool_approvals WHERE status IN ('APPROVED','DELEGATION_PREPARED')"));
    a.put("sharedChanges", number(c, "SELECT count(*) FROM text_change_sets"));
    // Durable was opt-in. Its table is absent on an ordinary installation.
    boolean durable =
        number(m, "SELECT count(*) FROM sqlite_schema WHERE lower(name)='subagent_checkpoints'")
            != 0;
    a.put("durablePresent", durable ? 1L : 0L);
    a.put(
        "legacyCheckpoints", durable ? number(m, "SELECT count(*) FROM subagent_checkpoints") : 0L);
    a.put(
        "uncertainReviews",
        number(
            c,
            "SELECT count(*) FROM external_reviews WHERE status IS NULL OR status NOT IN ('SUCCESS','SUCCESS_WITH_WARNINGS','UNAVAILABLE','REJECTED') OR completed IS NULL OR result IS NULL"));
    a.put(
        "uncertainRequests",
        number(
            c,
            "SELECT count(*) FROM implementation_requests WHERE status IS NULL OR status NOT IN ('NEEDS_CLARIFICATION','AWAITING_APPROVAL','AUTHORIZED','RESULT_AVAILABLE','REJECTED') OR (claim_owner IS NOT NULL AND status<>'RESULT_AVAILABLE')"));
    long witnesses =
        number(
            s,
            """
            SELECT (SELECT count(*) FROM delegation_dispatch_routes)
            + (SELECT count(*) FROM delegation_verified_plan_routes)
            + (SELECT count(*) FROM delegation_parent_roots)
            + (SELECT count(*) FROM delegation_shell_activations)
            + (SELECT count(*) FROM delegation_grant_books)
            + (SELECT count(*) FROM delegation_grant_authorities)
            + (SELECT count(*) FROM delegation_budget_actions)
            + (SELECT count(*) FROM delegation_preparations)
            + (SELECT count(*) FROM delegation_host_limits)
            """);
    a.put("witnessRecords", witnesses);
    var ids = new HashSet<String>();
    long reviews = number(c, "SELECT count(*) FROM external_reviews"),
        requests = number(c, "SELECT count(*) FROM implementation_requests");
    require(reviews + requests <= 50000, "size");
    boolean removeReviews =
        candidates(c, REVIEWS, a, ids)
            && number(c, "SELECT count(*) FROM external_review_continuations") == 0;
    boolean removeRequests =
        candidates(c, REQUESTS, a, ids)
            && number(c, "SELECT count(*) FROM implementation_acceptance_evaluations") == 0;
    boolean shared =
        number(c, "SELECT count(*) FROM tool_discovery_runs") > 0 || referenced(c, ids);
    a.put("reverseOrUnclear", shared ? 1L : 0L);
    a.put("deleteReviews", removeReviews && !shared ? reviews : 0);
    a.put("deleteRequests", removeRequests && !shared ? requests : 0);
    a.put(
        "deleteReviewBytes",
        a.get("deleteReviews") == 0 ? Long.valueOf(0L) : a.get(REVIEWS + "Bytes"));
    a.put(
        "deleteRequestBytes",
        a.get("deleteRequests") == 0 ? Long.valueOf(0L) : a.get(REQUESTS + "Bytes"));
    a.put("retainReviews", reviews - a.get("deleteReviews"));
    a.put("retainRequests", requests - a.get("deleteRequests"));
    var stop =
        a.get("uncertainReviews")
                    + a.get("uncertainRequests")
                    + a.get("legacyCheckpoints")
                    + a.get("unsettled")
                    + a.get("possible")
                > 0
            ? "UNSETTLED"
            : witnesses
                        + a.get("exposureScopes")
                        + a.get("operations")
                        + a.get("attempts")
                        + a.get("debits")
                    > 0
                ? "INDEPENDENT_REQUIRED"
                : "";
    return new CutoverFacts(
        Collections.unmodifiableMap(a),
        retained(c, a),
        retained(c, Map.of("deleteReviews", 0L, "deleteRequests", 0L)),
        reviews + requests > 0
            || number(c, "SELECT count(*) FROM external_review_continuations")
                    + number(c, "SELECT count(*) FROM implementation_acceptance_evaluations")
                > 0,
        stop);
  }

  private static boolean owner(String value) {
    return value != null
        && !value.isBlank()
        && value
            .codePoints()
            .noneMatch(
                ch -> Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT)
        && value.codePoints().anyMatch(ch -> !Character.isSpaceChar(ch));
  }

  private static boolean candidates(
      Connection c, String table, Map<String, Long> a, Set<String> ids) throws SQLException {
    boolean review = table.equals(REVIEWS);
    final String prefix =
        "SELECT *, (typeof(id)='text' AND typeof(project)='text' AND typeof(root)='text' AND typeof(session)='text' AND typeof(created)='integer' AND created>=0 AND previous IS NULL AND ";
    long bytes = 0, rows = 0;
    boolean safe = true;
    try (var s = c.createStatement();
        var r =
            review
                ? s.executeQuery(
                    prefix
                        + "agent IN ('codex','claude') AND typeof(run)='text' AND typeof(completed)='integer' AND typeof(result)='text' AND status IN ('SUCCESS','SUCCESS_WITH_WARNINGS') AND completed>=created AND CASE WHEN json_valid(result) THEN json_extract(result,'$.reviewId')=id AND json_extract(result,'$.status')=status END) FROM external_reviews")
                : s.executeQuery(
                    prefix
                        + "provider IN ('codex','claude') AND typeof(origin_run)='text' AND typeof(origin_message)='text' AND typeof(updated)='integer' AND updated>=created AND typeof(version)='integer' AND version=1 AND typeof(hash)='text' AND length(hash)=64 AND policy='NOT_EVALUATED' AND status='NEEDS_CLARIFICATION' AND authorization IS NULL AND claim_owner IS NULL AND receipt IS NULL AND result IS NULL) FROM implementation_requests")) {
      int cols = r.getMetaData().getColumnCount();
      while (r.next()) {
        rows++;
        String id = r.getString(1);
        safe &=
            id != null
                && UUID.matcher(id).matches()
                && ids.add(id.toLowerCase(Locale.ROOT))
                && r.getInt(cols) == 1
                && owner(r.getString("project"))
                && owner(r.getString("root"))
                && owner(r.getString("session"))
                && (review
                    ? owner(r.getString("run"))
                    : owner(r.getString("origin_run"))
                        && owner(r.getString("origin_message"))
                        && r.getString("hash").matches("[a-f0-9]{64}"));
        for (int k = 1; k < cols; k++) {
          var data = r.getBytes(k);
          if (data != null) bytes = Math.addExact(bytes, data.length);
        }
      }
    }
    a.put(table, rows);
    a.put(table + "Bytes", bytes);
    return safe;
  }

  /** SQLite parameters bind values only. Use identifiers from main.sqlite_schema exclusively. */
  private record SchemaTable(String name) {
    SchemaTable {
      if (!name.matches("[a-zA-Z0-9_]+")) throw new IllegalArgumentException("identifier");
    }

    String toSqlString() {
      return "SELECT * FROM main.\"" + name + "\"";
    }
  }

  private static List<SchemaTable> tables(Connection c) throws SQLException {
    var names = new ArrayList<SchemaTable>();
    try (var s = c.createStatement();
        var r =
            s.executeQuery(
                "SELECT name FROM main.sqlite_schema WHERE type='table' ORDER BY name")) {
      while (r.next()) names.add(new SchemaTable(r.getString(1)));
    }
    return names;
  }

  private static boolean referenced(Connection c, Set<String> ids)
      throws SQLException, IOException {
    if (ids.isEmpty()) return false;
    for (SchemaTable table : tables(c)) {
      var name = table.name();
      try (var q =
          c.prepareStatement(
              "SELECT 1 FROM pragma_foreign_key_list(?) WHERE lower([table]) IN ('external_reviews','implementation_requests') LIMIT 1")) {
        q.setString(1, name);
        try (var refs = q.executeQuery()) {
          if (refs.next()) return true;
        }
      }
      try (var s = c.createStatement();
          var r = s.executeQuery(table.toSqlString())) {
        var meta = r.getMetaData();
        while (r.next()) {
          for (int k = 1; k <= meta.getColumnCount(); k++) {
            if ((name.equals(REVIEWS) || name.equals(REQUESTS)) && k == 1) continue;
            String text = r.getString(k);
            if (text == null) continue;
            var matcher = UUID.matcher(text);
            while (matcher.find()) {
              var found = matcher.group();
              if (name.equals(REVIEWS)
                  && "result".equals(meta.getColumnName(k))
                  && found.equals(r.getString(1))) continue;
              if (ids.contains(found.toLowerCase(Locale.ROOT))) return true;
            }
          }
        }
      }
    }
    return false;
  }

  private static String retained(Connection c, Map<String, Long> a)
      throws SQLException, IOException {
    var h = hash();
    var names = tables(c);
    names.add(new SchemaTable("sqlite_schema"));
    for (SchemaTable table : names) {
      var name = table.name();
      if (name.equals(REVIEWS) && a.get("deleteReviews") > 0
          || name.equals(REQUESTS) && a.get("deleteRequests") > 0) continue;
      h.update((name.length() + ":" + name + ":").getBytes(StandardCharsets.UTF_8));
      var rows = new ArrayList<String>();
      try (var s = c.createStatement();
          var r = s.executeQuery(table.toSqlString())) {
        int n = r.getMetaData().getColumnCount();
        while (r.next()) {
          require(rows.size() < 500000, "size");
          var row = hash();
          for (int k = 1; k <= n; k++) {
            var data = r.getBytes(k);
            row.update(
                ByteBuffer.allocate(8)
                    .putInt(r.getMetaData().getColumnType(k))
                    .putInt(data == null ? -1 : data.length)
                    .array());
            if (data != null) row.update(data);
          }
          rows.add(hex(row));
        }
      }
      h.update(ByteBuffer.allocate(4).putInt(rows.size()).array());
      Collections.sort(rows);
      for (String item : rows) h.update(item.getBytes(StandardCharsets.US_ASCII));
    }
    return hex(h);
  }

  void verify(Connection c) throws SQLException, IOException {
    check(c);
    require(
        number(c, "SELECT count(*) FROM external_reviews")
                == counts.get(REVIEWS) - counts.get("deleteReviews")
            && number(c, "SELECT count(*) FROM implementation_requests")
                == counts.get(REQUESTS) - counts.get("deleteRequests")
            && retained(c, counts).equals(preserved),
        "unexpected change");
  }

  void reset(Connection c) throws SQLException, IOException {
    try (var s = c.createStatement()) {
      if (counts.get("deleteReviews") > 0)
        require(
            s.executeUpdate("DELETE FROM external_reviews") == counts.get("deleteReviews"),
            "review set");
      if (counts.get("deleteRequests") > 0)
        require(
            s.executeUpdate("DELETE FROM implementation_requests") == counts.get("deleteRequests"),
            "request set");
    }
    verify(c);
  }
}
