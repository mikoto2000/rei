package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.GrantBook.count;
import static dev.mikoto2000.rei.storage.ParentActivation.digest;
import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only receipts. Reopening can detect a missing commitment but cannot recreate a channel. */
final class HostReceipts {
  private HostReceipts() {}

  static Map<String, String> status(StorageDatabase db, Connection c, String attempt)
      throws SQLException {
    String root =
        GrantBook.text(c, "SELECT root FROM delegation_host_calls WHERE attempt=?", attempt);
    if (root == null
        && GrantBook.count(
                c,
                "SELECT count(*) FROM delegation_attempts WHERE id=? AND plan_ref LIKE 'app-v1:source:%'",
                attempt)
            == 0) return Map.of();
    var state = new java.util.LinkedHashMap<String, String>();
    var boot = db.parentBoot().get();
    String evidence = "UNVERIFIED";
    if (boot != null && boot.installed()) {
      try {
        boot.verify();
        try (var q = statement(c, "SELECT * FROM delegation_host_calls WHERE attempt=?", attempt);
            var h = q.executeQuery()) {
          require(h.next());
          verify(boot, c, h, new java.util.HashSet<>());
          evidence = "MATCHED";
        }
      } catch (IOException | RuntimeException unavailable) {
        evidence = "INCONSISTENT";
      }
    }
    if (!"MATCHED".equals(evidence) && boot != null && root != null) {
      try {
        String saved = HostState.verifiedSubtotal(boot, c, attempt, root);
        if (!saved.equals("unknown")) state.put("preservedTokens", saved);
      } catch (IllegalStateException damaged) {
        // Never manufacture usage from a missing proof.
      }
    }
    state.put("evidence", evidence);
    Map<String, String> details = details(c, attempt, "MATCHED".equals(evidence));
    if (!"MATCHED".equals(evidence)) {
      details = new java.util.LinkedHashMap<>(details);
      for (String name :
          List.of(
              "requestKey",
              "frameDigest",
              "responseDecision",
              "responseOperation",
              "includedInTurn")) details.remove(name);
      details.put("writeStatus", "UNKNOWN");
    }
    state.putAll(details);
    return Map.copyOf(state);
  }

  static void requireScope(StorageDatabase db, Connection c, String scope)
      throws SQLException, IOException {
    var boot = db.parentBoot().get();
    if (boot == null || !boot.installed()) throw new IllegalStateException("Missing host boot");
    boot.verify();
    require(
        GrantBook.count(
                c,
                "SELECT count(*) FROM delegation_attempts a WHERE a.exposure_scope=? AND EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id) AND NOT EXISTS(SELECT 1 FROM delegation_host_calls h WHERE h.attempt=a.id AND h.payer=a.exposure_scope)",
                scope)
            == 0);
    try (var q = statement(c, "SELECT * FROM delegation_host_calls WHERE payer=?", scope);
        var h = q.executeQuery()) {
      while (h.next()) verify(boot, c, h, new java.util.HashSet<>());
    }
  }

  private static Map<String, String> details(Connection c, String attempt, boolean matched)
      throws SQLException {
    var result = new java.util.LinkedHashMap<String, String>();
    try (var q =
            statement(
                c,
                """
                  SELECT h.stage,h.request,h.child,h.included,h.wait_until,s.call_slots,a.state,h.frame,h.decision
                  FROM delegation_host_calls h JOIN delegation_shell_activations s ON s.attempt=h.attempt
                  JOIN delegation_attempts a ON a.id=h.attempt WHERE h.attempt=?
                """,
                attempt);
        var r = q.executeQuery()) {
      if (!r.next()) return Map.of();
      String phase = r.getString(1);
      result.put(
          "phase",
          Set.of(
                      "RESERVED",
                      "RECEIVED",
                      "EXECUTING",
                      "STORED",
                      "FROZEN",
                      "WAITING",
                      "APPROVED",
                      "CLAIMED",
                      "WRITING",
                      "REFUSED",
                      "WRITTEN",
                      "ACCEPTED",
                      "COVERAGE",
                      "ADOPTED")
                  .contains(phase)
              ? phase
              : "UNKNOWN");
      if (r.getString(2) != null) result.put("requestKey", r.getString(2));
      if (r.getString(3) != null) result.put("responseOperation", r.getString(3));
      if (r.getString(4) != null) result.put("includedInTurn", r.getString(4));
      if (r.getString(5) != null) result.put("waitUntil", r.getString(5));
      result.put("slots", r.getString(6));
      result.put(
          "reservedResponse",
          "ACTIVE".equals(r.getString(7)) && r.getString(3) == null ? "1" : "0");
      if (matched && r.getString(8) != null)
        result.put("frameDigest", ProtectedDelegationSnapshots.Ref.parse(r.getString(8)).sha256());
      if (r.getString(9) != null) result.put("responseDecision", r.getString(9));
    }
    var entries =
        Map.of(
            "requests",
            "RECEIVED",
            "executions",
            "EXECUTING",
            "fetches",
            "STORED",
            "candidates",
            "FROZEN",
            "approvals",
            "APPROVED",
            "claims",
            "CLAIMED",
            "writes",
            "WRITTEN",
            "receipts",
            "ACCEPTED",
            "adoptions",
            "ADOPTED");
    var stages = new java.util.HashSet<String>();
    try (var q = statement(c, "SELECT stage FROM delegation_host_events WHERE attempt=?", attempt);
        var r = q.executeQuery()) {
      while (r.next()) stages.add(r.getString(1));
    }
    entries.forEach((name, stage) -> result.put(name, stages.contains(stage) ? "1" : "0"));
    result.put(
        "grantDebits",
        String.valueOf(
            count(c, "SELECT count(*) FROM delegation_grant_debits WHERE attempt_id=?", attempt)));
    result.put(
        "writeStatus",
        stages.contains("WRITTEN")
            ? "SUBMITTED"
            : stages.contains("CLAIMED") ? "UNKNOWN" : "NOT_CLAIMED");
    result.put("writeAttempts", stages.contains("WRITING") ? "1" : "0");
    if (stages.contains("REFUSED")) result.put("writeStatus", "REFUSED");
    return Map.copyOf(result);
  }

  static void recover(ParentBoot boot, Set<String> expected) {
    boot.db.read(c -> {
      try (var q = c.createStatement();
          var rows = q.executeQuery("SELECT * FROM delegation_host_calls")) {
        while (rows.next()) verify(boot, c, rows, expected);
      }
      return null;
    });
  }

  private static void verify(
      ParentBoot boot, Connection c, java.sql.ResultSet h, Set<String> expected)
      throws SQLException, IOException {
    String attempt = h.getString("attempt");
    String root = h.getString("root");
    String payer = h.getString("payer");
    String image =
        digest(
            java.util.Arrays.asList(
                attempt,
                root,
                h.getString("binding"),
                payer,
                h.getString("stage"),
                h.getString("parent"),
                h.getString("request"),
                h.getString("frame"),
                h.getString("decision"),
                h.getString("child"),
                h.getLong("until_ms"),
                h.getObject("included"),
                h.getString("rpc"),
                h.getObject("wait_until")));
    int seen = 0;
    String proof = "";
    String last = "";
    String coverage = "";
    boolean adopted = false;
    try (var q =
            statement(
                c,
                "SELECT seq,stage,detail,proof FROM delegation_host_events WHERE attempt=? AND seq>0 ORDER BY seq",
                attempt);
        var r = q.executeQuery()) {
      while (r.next()) {
        require(r.getInt(1) == ++seen);
        last = r.getString(3);
        if ("COVERAGE".equals(r.getString(2))) coverage = last;
        if ("ADOPTED".equals(r.getString(2))) adopted = true;
        proof = digest(List.of(proof, seen, r.getString(2), last));
        require(proof.equals(r.getString(4)));
        String file = "source-" + root + "." + seen;
        boot.checkFile(file, proof);
        expected.add(file);
      }
    }
    require(last.startsWith(image));
    require(adopted == "ADOPTED".equals(h.getString("stage")));
    boot.requireSourceEnd(root, seen + 1);
    HostState.verify(boot, c, attempt, root, expected);
    SqliteDelegationLedger.Scope scope;
    try (var q =
            statement(
                c,
                """
                  SELECT a.project,a.session,a.principal,a.snapshot_ref,a.snapshot_digest,a.state,r.owner,r.parent,r.authority,r.state FROM delegation_attempts a JOIN delegation_parent_roots r ON r.root=?
                  WHERE a.id=? AND a.exposure_scope=? AND a.project=r.project AND a.session=r.session AND a.principal=r.principal
                  AND ((r.state='OPEN' AND r.epoch=1 AND r.stop_version=0) OR (r.state='CLOSED' AND r.epoch=2 AND r.stop_version=1))
                  AND a.admission=r.parent AND r.authority='source/v1/'||a.digest AND r.boot=?
                """,
                root,
                attempt,
                payer,
                h.getString("boot"));
        var r = q.executeQuery()) {
      require(r.next());
      scope = new SqliteDelegationLedger.Scope(r.getString(1), r.getString(2), r.getString(3));
      require(adopted == "COMPLETE".equals(r.getString(6)));
      var key =
          new dev.mikoto2000.rei.toolcontract.ParentOrigin.Key(
              root,
              scope.project(),
              scope.session(),
              scope.principal(),
              r.getString(8),
              r.getString(7),
              r.getString(9));
      boot.checkSourceRoot(key, r.getString(10));
      ProtectedDelegationSnapshots.load(
          c, scope, new ProtectedDelegationSnapshots.Ref(r.getString(4), r.getString(5)));
      if (h.getString("frame") != null)
        ProtectedDelegationSnapshots.load(
            c,
            new SqliteDelegationLedger.Scope(r.getString(1), r.getString(2), r.getString(3)),
            ProtectedDelegationSnapshots.Ref.parse(h.getString("frame")));
    }
    var witness = new PlanRouteWitness(boot.db.planWitnessDirectory(), payer);
    witness.checkHistory(c, payer);
    boolean both = coverage.endsWith(digest(List.of(true, true).toString()));
    boolean initial = both || coverage.endsWith(digest(List.of(true, false).toString()));
    boolean additional = both || coverage.endsWith(digest(List.of(false, true).toString()));
    int seenOps = 0;
    require(!adopted || both);
    try (var q =
            statement(
                c,
                "SELECT id,ordinal,payload_digest,state,result_ref,validated_ref FROM delegation_operations WHERE attempt_id=? ORDER BY ordinal",
                attempt);
        var r = q.executeQuery()) {
      while (r.next()) {
        witness.requireIssued(r.getString(1));
        require(r.getInt(2) == ++seenOps && seenOps <= 2);
        boolean terminal = "TERMINAL".equals(r.getString(4));
        require(!terminal || (seenOps == 1 ? initial : additional));
        require(terminal == (r.getString(5) != null));
        require((adopted && seenOps == 1) == (r.getString(6) != null));
        if (adopted) require(terminal);
        if (terminal && seenOps == 2) require(r.getString(5).equals(h.getString("frame")));
        for (int i = 5; i <= 6; i++)
          if (r.getString(i) != null)
            ProtectedDelegationSnapshots.load(
                c, scope, ProtectedDelegationSnapshots.Ref.parse(r.getString(i)));
        if (r.getInt(2) == 2)
          require(
              r.getString(1).equals(h.getString("child"))
                  && ProtectedDelegationSnapshots.Ref.parse(h.getString("frame"))
                      .sha256()
                      .equals(r.getString(3)));
        else
          require(
              r.getInt(2) == 1
                  && (h.getString("parent") == null
                      || r.getString(1).equals(h.getString("parent"))));
      }
    }
    require((seenOps == 2) == (h.getString("child") != null));
    if (h.getString("parent") != null) require(seenOps > 0);
  }
}
