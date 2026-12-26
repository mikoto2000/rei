package dev.mikoto2000.rei.fixedreview;

import dev.mikoto2000.rei.storage.StorageDatabase;
import java.util.LinkedHashMap;
import java.util.Map;

/** Background rows follow the #716 synthetic ledger distribution. No target review is seeded. */
final class Load709 {
  private Load709() {}

  static Map<String, Long> seed(StorageDatabase db, int count, String mode) {
    if (count < 1 || count > 200_000 || !(mode.equals("same") || mode.equals("other")))
      throw new IllegalArgumentException("Invalid synthetic background cell");
    return db.transaction(c -> {
      String target;
      try (var s = c.createStatement(); var rs = s.executeQuery("""
          SELECT DISTINCT a.exposure_scope FROM delegation_attempts a
          JOIN delegation_parent_admissions p ON a.id=p.attempt
          WHERE p.path='review' AND p.adopted=1
          """)) {
        if (!rs.next()) throw new IllegalStateException("Product target has no exposure scope");
        target = rs.getString(1);
        if (rs.next()) throw new IllegalStateException("Fixture has multiple target exposure scopes");
      }
      String scope = mode.equals("same") ? target : "perf709-other-synthetic-scope";
      try (var sql = c.createStatement()) {
        if (mode.equals("other")) sql.executeUpdate("""
            INSERT INTO delegation_exposure(scope,max_active,denied)
            VALUES('perf709-other-synthetic-scope',32,0)
            """);
        sql.executeUpdate("CREATE TEMP TABLE perf709_sequence(i INTEGER PRIMARY KEY)");
      }
      try (var sql = c.prepareStatement("""
          INSERT INTO perf709_sequence
          WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ids WHERE i<?)
          SELECT i FROM ids
          """)) {
        sql.setInt(1, count);
        sql.executeUpdate();
      }
      try (var sql = c.createStatement()) {
        sql.executeUpdate("""
            INSERT INTO delegation_decisions SELECT 'perf709-decision-'||i,'perf709-bg-'||i,'ATTEMPT'
            FROM perf709_sequence
            """);
        sql.executeUpdate("""
            INSERT INTO delegation_decisions SELECT 'perf709-grant-decision-'||i,'perf709-grant-'||i,'GRANT'
            FROM perf709_sequence WHERE i%100=0
            """);
        sql.executeUpdate("""
            INSERT INTO delegation_grants SELECT 'perf709-grant-'||i,printf('%064x',i),
              'perf709-grant-decision-'||i,1,2,1700000000000,1 FROM perf709_sequence WHERE i%100=0
            """);
      }
      try (var sql = c.prepareStatement("""
          INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,
            plan_ref,snapshot_ref,snapshot_digest,profile_revision,registration,model,exposure_scope,
            deadline,payload_digests,binding_digest,approval,approval_consumed,state,epoch)
            SELECT 'perf709-bg-'||i,'perf709-synthetic','perf709-synthetic','local-shell',
              'perf709-bg-'||i,printf('%064x',i),'synthetic-plan','synthetic-snapshot',printf('%064x',i),
              'synthetic-revision','synthetic-registration','synthetic-model',?,1700000001000,
              json_array(printf('%064x',i)),printf('%064x',i),'perf709-decision-'||i,1,
              CASE WHEN i%10=0 THEN 'UNKNOWN' ELSE 'COMPLETE' END,1 FROM perf709_sequence
          """)) {
        sql.setString(1, scope);
        if (sql.executeUpdate() != count) throw new IllegalStateException("Background count differs");
      }
      try (var sql = c.createStatement()) {
        sql.executeUpdate("""
            INSERT INTO delegation_operations(id,attempt_id,ordinal,epoch,payload_digest,intent_at,
              state,result_ref,observed_tokens,validated_ref)
            SELECT 'perf709-op-'||i,'perf709-bg-'||i,1,1,printf('%064x',i),1,
              CASE WHEN i%10=0 THEN 'POSSIBLE' ELSE 'TERMINAL' END,
              CASE WHEN i%10<>0 THEN 'synthetic-result' END,
              CASE WHEN i%10<>0 THEN 17 END,
              CASE WHEN i%10<>0 THEN 'synthetic-validated' END FROM perf709_sequence
            """);
        sql.executeUpdate("DROP TABLE perf709_sequence");
      }
      try (var sql = c.prepareStatement("""
          SELECT count(*), sum(o.state='POSSIBLE'), coalesce(sum(o.observed_tokens),0),
            sum(a.exposure_scope=?) FROM delegation_operations o
          JOIN delegation_attempts a ON a.id=o.attempt_id WHERE a.project='perf709-synthetic'
          """)) {
        sql.setString(1, target);
        try (var rs = sql.executeQuery()) {
          if (!rs.next() || rs.getLong(1) != count || rs.getLong(2) != count / 10
              || rs.getLong(3) != (count - count / 10) * 17L
              || rs.getLong(4) != (mode.equals("same") ? count : 0))
            throw new IllegalStateException("Background accounting differs");
          var result = new LinkedHashMap<String, Long>();
          result.put("operations", rs.getLong(1));
          result.put("possible", rs.getLong(2));
          result.put("knownTokens", rs.getLong(3));
          result.put("inTargetScope", rs.getLong(4));
          return result;
        }
      }
    });
  }
}
