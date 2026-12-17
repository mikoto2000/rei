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

  static Map<String, String> status(Connection c, String attempt) throws SQLException {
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
      result.put("phase", r.getString(1));
      if (r.getString(2) != null) result.put("requestKey", r.getString(2));
      if (r.getString(3) != null) result.put("responseOperation", r.getString(3));
      if (r.getString(4) != null) result.put("includedInTurn", r.getString(4));
      if (r.getString(5) != null) result.put("waitUntil", r.getString(5));
      result.put("slots", r.getString(6));
      result.put(
          "reservedResponse",
          "ACTIVE".equals(r.getString(7)) && r.getString(3) == null ? "1" : "0");
      if (r.getString(8) != null)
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
    try (var q =
            statement(
                c,
                "SELECT seq,stage,detail,proof FROM delegation_host_events WHERE attempt=? ORDER BY seq",
                attempt);
        var r = q.executeQuery()) {
      while (r.next()) {
        require(r.getInt(1) == ++seen);
        last = r.getString(3);
        proof = digest(List.of(proof, seen, r.getString(2), last));
        require(proof.equals(r.getString(4)));
        String file = "source-" + root + "." + seen;
        boot.checkFile(file, proof);
        expected.add(file);
      }
    }
    require(last.startsWith(image));
    try (var q =
            statement(
                c,
                """
                  SELECT a.project,a.session,a.principal FROM delegation_attempts a JOIN delegation_parent_roots r ON r.root=?
                  WHERE a.id=? AND a.exposure_scope=? AND a.project=r.project AND a.session=r.session AND a.principal=r.principal
                  AND a.admission=r.parent AND r.authority='source/v1/'||a.digest AND r.boot=?
                """,
                root,
                attempt,
                payer,
                h.getString("boot"));
        var r = q.executeQuery()) {
      require(r.next());
      if (h.getString("frame") != null)
        ProtectedDelegationSnapshots.load(
            c,
            new SqliteDelegationLedger.Scope(r.getString(1), r.getString(2), r.getString(3)),
            ProtectedDelegationSnapshots.Ref.parse(h.getString("frame")));
    }
    var witness = new PlanRouteWitness(boot.db.planWitnessDirectory(), payer);
    witness.checkHistory(c, payer);
    try (var q =
            statement(
                c,
                "SELECT id,ordinal,payload_digest FROM delegation_operations WHERE attempt_id=?",
                attempt);
        var r = q.executeQuery()) {
      while (r.next()) {
        witness.requireIssued(r.getString(1));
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
  }
}
