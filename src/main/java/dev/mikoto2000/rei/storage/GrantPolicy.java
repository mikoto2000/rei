package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;

/** Host snapshots are live only for their owning storage lease. They confer no approval. */
record GrantPolicy(long revision, int maximum) {
  private static long last(Connection c, String scope) throws SQLException {
    return GrantBook.count(
        c,
        """
        SELECT json_extract(evidence,'$.executionRevision') FROM delegation_grant_history
        WHERE scope=? AND action IN ('policy','continue','independent','unresolved')
        ORDER BY serial DESC LIMIT 1
        """,
        scope);
  }

  static void publish(StorageDatabase db, String scope, long revision, int maximum, Instant now) {
    if (!scope.matches("plan-[0-9a-f]{64}")) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    db.withWriterLock(() -> {
      var previous = db.grantPolicies().remove(scope);
      // No fallback to an old policy if validation, persistence or sync fails.
      db.transaction(c -> {
        GrantWriter.require(db, c);
        GrantBook.verify(db, c, scope);
        GrantBook.check(
            revision > 0
                && maximum >= 0
                && (previous == null || revision > previous.revision())
                && revision > last(c, scope));
        if (GrantBook.limit(c, scope) > 0) {
          String evidence =
              StorageDatabase.JSON.writeValueAsString(
                  Map.of("executionRevision", revision, "executionLimit", maximum));
          GrantBook.append(db, c, scope, null, "policy", "host", "execution policy", now, evidence);
        }
        return null;
      });
      db.grantPolicies().put(scope, new GrantPolicy(revision, maximum));
    });
  }

  static GrantPolicy require(StorageDatabase db, Connection c, String scope) throws SQLException {
    var policy = db.grantPolicies().get(scope);
    if (policy == null || GrantBook.limit(c, scope) > 0 && policy.revision() != last(c, scope))
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    return policy;
  }

  static void describe(StorageDatabase db, Connection c, String scope, Map<String, Object> view)
      throws SQLException {
    long approved = GrantBook.limit(c, scope);
    if (approved == 0) return;
    var policy = db.grantPolicies().get(scope);
    boolean known =
        policy != null && policy.revision() == last(c, scope) && GrantBook.intact(db, c, scope);
    view.put("currentPolicy", known ? "CURRENT" : "UNVERIFIED");
    if (known) {
      long effective = Math.min(approved, policy.maximum());
      view.put("executionLimit", policy.maximum());
      view.put("effectiveCeiling", effective);
      view.put("executionRevision", policy.revision());
      var totals = GrantBook.shared(c, scope);
      view.put(
          "overLimit",
          ((Number) totals.get("spent")).longValue() + ((Number) totals.get("reserved")).longValue()
              > effective);
    }
  }
}
