package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;

import dev.mikoto2000.rei.toolcontract.ParentOrigin.Key;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;

/** One Plan HTTP effect. Pin the actual ownership, terminal observation and protected bytes. */
public final class ReviewEvidence {
  private ReviewEvidence() {}

  public record Result(
      String reference,
      String digest,
      String value,
      String operation,
      Long tokens,
      boolean active) {
    @Override
    public String toString() {
      return "protected review";
    }
  }

  static void requireIssued(StorageDatabase db, Connection c, String attempt, String operation)
      throws SQLException, IOException {
    try (var q =
            statement(
                c,
                """
                SELECT a.exposure_scope,v.installation FROM delegation_attempts a
                JOIN delegation_verified_plan_routes v ON v.scope=a.exposure_scope
                JOIN delegation_operations o ON o.attempt_id=a.id
                WHERE a.id=? AND o.id=? AND o.ordinal=1 AND o.payload_digest=json_extract(a.payload_digests,'$[0]')
                """,
                attempt,
                operation);
        var row = q.executeQuery()) {
      require(row.next());
      var witness = new PlanRouteWitness(db.planWitnessDirectory(), row.getString(1));
      witness.requireManaged(row.getString(2));
      witness.requireIssued(operation);
      witness.checkHistory(c, row.getString(1));
    }
  }

  static void seal(ParentBoot boot, Key key, String receipt) {
    read(boot, key, receipt, true);
  }

  public static Result inspect(ParentBoot boot, Key key, String receipt) {
    return read(boot, key, receipt, false);
  }

  private static Result read(ParentBoot boot, Key key, String receipt, boolean seal) {
    boolean active = boot.reviewActive(key);
    require(!seal || active);
    var scope = new SqliteDelegationLedger.Scope(key.project(), key.session(), key.principal());
    boot.checkFile("child-" + receipt, ParentActivation.digest(key));
    return boot.db.read(c -> {
      try (var q =
              statement(
                  c,
                  """
                  SELECT p.response,p.digest,o.result_ref,o.validated_ref,o.id,o.observed_tokens,
                    r.root,r.parent,r.authority,r.owner,r.boot,p.*,a.*,o.*,x.*,s.*,d.*,b.*,v.installation,v.registration,v.billing_route
                  FROM delegation_parent_admissions p JOIN delegation_parent_roots r USING(root)
                  JOIN delegation_attempts a ON a.id=p.attempt AND a.admission=p.child AND a.digest=p.plan
                  JOIN delegation_operations o ON o.attempt_id=a.id AND o.ordinal=1 AND o.state='TERMINAL'
                  JOIN delegation_parent_usage u ON u.operation=o.id AND u.activation=p.child AND u.tokens IS o.observed_tokens
                  JOIN delegation_protected_attempts x ON x.attempt_id=a.id
                  JOIN delegation_shell_activations s ON s.attempt=a.id AND s.run=p.child AND s.reserved=1 AND s.call_slots=1
                  JOIN delegation_decisions d ON d.target=a.id AND d.kind='ATTEMPT' AND d.decision=a.approval
                  JOIN delegation_preparations b ON b.attempt_id=a.id AND b.budget_receipt=p.child AND b.approval_receipt=s.approval
                  JOIN delegation_verified_plan_routes v ON v.scope=a.exposure_scope AND v.enabled=1
                  WHERE r.root=? AND r.owner=? AND r.parent=? AND r.authority=? AND r.project=? AND r.session=? AND r.principal=?
                    AND r.state=? AND r.stop_version=? AND r.epoch=? AND a.state='COMPLETE' AND a.project=r.project
                    AND a.session=r.session AND a.principal=r.principal AND p.receipt=? AND p.path='review'
                    AND p.adopted=1 AND p.version=1 AND p.lineage IS NULL AND p.grant_digest IS NULL
                    AND (SELECT count(*) FROM delegation_operations WHERE attempt_id=a.id)=1
                  """,
                  key.root(),
                  key.task(),
                  key.parent(),
                  key.authority(),
                  key.project(),
                  key.session(),
                  key.principal(),
                  active ? "OPEN" : "CLOSED",
                  active ? 0 : 1,
                  active ? 1 : 2,
                  receipt);
          var row = q.executeQuery()) {
        require(row.next());
        String operation = row.getString(5);
        requireIssued(boot.db, c, row.getString("attempt"), operation);
        var ref = new ProtectedDelegationSnapshots.Ref(row.getString(1), row.getString(2));
        var bytes = ProtectedDelegationSnapshots.load(c, scope, ref);
        var value = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        ProtectedDelegationSnapshots.load(
            c, scope, ProtectedDelegationSnapshots.Ref.parse(row.getString(3)));
        var validated =
            ProtectedDelegationSnapshots.load(
                c, scope, ProtectedDelegationSnapshots.Ref.parse(row.getString(4)));
        require(value.equals(StorageDatabase.JSON.readValue(validated, String.class)));
        var fields = new ArrayList<String>();
        int size = row.getMetaData().getColumnCount();
        for (int i = 1; i <= size; i++) fields.add(row.getString(i));
        boot.reviewWitness(key.task(), 1_000_000, ParentActivation.digest(fields), seal);
        Long tokens = row.getObject(6) == null ? null : row.getLong(6);
        return new Result(ref.encoded(), ref.sha256(), value, operation, tokens, active);
      }
    });
  }
}
