package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;

import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import dev.mikoto2000.rei.toolcontract.ParentOrigin.Key;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Bounded read of the original S records. Never reserves, adopts, issues or publishes a result. */
final class ParentAdmissionProof {
  private ParentAdmissionProof() {}

  static List<ParentOrigin.Evidence> read(
      StorageDatabase db, Key k, java.util.Set<String> verifyScopes) {
    return read(db, k, verifyScopes, "goal", null);
  }

  static boolean scheduled(Key k) {
    return k.authority().startsWith("scheduler/v1/");
  }

  static boolean dot(Key k) {
    return k.authority().startsWith("dot/v1/");
  }

  static boolean implementation(Key k) {
    return k.authority().startsWith("implementation/v1/");
  }

  static boolean single(Key k) {
    return scheduled(k) || dot(k) || implementation(k);
  }

  static String path(Key k) {
    return implementation(k)
        ? "implementation"
        : dot(k) ? "dot" : scheduled(k) ? "scheduler" : "dag";
  }

  static void verifyBatch(StorageDatabase db, Key k, java.util.Set<String> scopes) {
    read(db, k, scopes, path(k), null);
  }

  static String batch(StorageDatabase db, Key k, java.util.function.Consumer<String> witness) {
    var references = new ArrayList<Object>();
    var evidence = read(db, k, null, path(k), references);
    for (var item : evidence) witness.accept(item.receipt());
    return ParentActivation.digest(List.of(k, evidence, references));
  }

  private static List<ParentOrigin.Evidence> read(
      StorageDatabase db,
      Key k,
      java.util.Set<String> verifyScopes,
      String path,
      List<Object> references) {
    return db.read(c -> {
      var admissions = new ArrayList<ParentOrigin.Evidence>();
      try (var s =
              statement(
                  c,
                  """
                  SELECT a.*,coalesce(s.reserved,a.local_reserved) AS held,coalesce(s.call_slots,1) AS calls,
                         t.state AS outcome,t.exposure_scope AS scope,t.digest AS plan_digest
                  FROM delegation_parent_admissions a
                  LEFT JOIN delegation_shell_activations s ON s.attempt=a.attempt
                  LEFT JOIN delegation_attempts t ON t.id=a.attempt AND t.admission=a.child AND t.project=? AND t.session=? AND t.principal=?
                  WHERE a.root=? ORDER BY a.slot LIMIT 17
                  """,
                  k.project(),
                  k.session(),
                  k.principal(),
                  k.root());
          var r = s.executeQuery()) {
        while (r.next()) {
          var receipt = r.getString("receipt");
          var slot = r.getString("slot");
          require(
              admissions.size() < 16
                  && path.equals(r.getString("path"))
                  && receipt.equals(ParentActivation.digest(List.of(k.root(), path, slot))));
          var attempt = r.getString("attempt");
          var plan = r.getString("plan");
          boolean adopted = r.getInt("adopted") == 1;
          int held = r.getInt("held");
          if (references != null)
            references.add(
                java.util.Arrays.asList(
                    receipt,
                    r.getString("child"),
                    r.getString("agent"),
                    r.getString("profile"),
                    r.getString("lineage"),
                    r.getString("grant_digest"),
                    r.getString("scope"),
                    r.getInt("local_calls"),
                    r.getInt("adopted"),
                    r.getInt("version"),
                    r.getString("response"),
                    r.getString("digest")));
          if (attempt == null) {
            attempt = r.getString("child");
            plan =
                ParentActivation.digest(
                    List.of(
                        r.getString("input"), r.getString("agent"), r.getString("profile"), plan));
            require(!adopted || r.getInt("local_calls") == 1);
            require(r.getInt("local_calls") == 0 || held == 1);
          } else {
            String scope = r.getString("scope");
            require(
                scope != null
                    && plan.equals(r.getString("plan_digest"))
                    && (!adopted || "COMPLETE".equals(r.getString("outcome"))));
            if (verifyScopes != null && verifyScopes.add(scope)) GrantBook.verify(db, c, scope);
            var witness = new PlanRouteWitness(db.planWitnessDirectory(), scope);
            int operations = 0;
            try (var q =
                    statement(
                        c,
                        "SELECT id,ordinal,epoch,payload_digest,intent_at,state,result_ref,validated_ref FROM delegation_operations WHERE attempt_id=? ORDER BY id LIMIT 17",
                        attempt);
                var rows = q.executeQuery()) {
              while (rows.next()) {
                require(++operations <= r.getInt("calls") && held == 1);
                witness.requireIssued(rows.getString(1));
                if (references != null) {
                  references.add(
                      List.of(
                          attempt,
                          rows.getString(1),
                          rows.getString(2),
                          rows.getString(3),
                          rows.getString(4),
                          rows.getString(5)));
                  // Late usage is appendable even after adoption. GrantProof owns its accounting.
                  if (adopted) {
                    require("TERMINAL".equals(rows.getString(6)));
                    references.add(
                        java.util.Arrays.asList(
                            rows.getString(6), rows.getString(7), rows.getString(8)));
                  }
                }
              }
            }
            require(!adopted || operations > 0);
            if (operations > 0)
              require(
                  GrantBook.count(
                          c,
                          """
                          SELECT count(*) FROM delegation_grant_debits d
                          JOIN delegation_grant_uses u ON u.attempt=d.attempt_id AND u.lineage=d.lineage AND u.activation=d.activation
                          JOIN delegation_grant_versions v ON v.lineage=u.lineage AND v.revision=u.revision
                          WHERE d.attempt_id=? AND d.activation=? AND d.lineage=? AND v.digest=?
                          """,
                          attempt,
                          k.root(),
                          r.getString("lineage"),
                          r.getString("grant_digest"))
                      == 1);
          }
          require(!adopted || held == 1);
          String response = "", digest = "";
          if (r.getInt("version") == 1) {
            require(adopted);
            var ref =
                new ProtectedDelegationSnapshots.Ref(
                    r.getString("response"), r.getString("digest"));
            response = ref.encoded();
            byte[] body =
                ProtectedDelegationSnapshots.load(
                    c,
                    new SqliteDelegationLedger.Scope(k.project(), k.session(), k.principal()),
                    ref);
            digest = ParentActivation.digest(new String(body, StandardCharsets.UTF_8));
          }
          admissions.add(
              new ParentOrigin.Evidence(
                  receipt,
                  r.getString("input"),
                  slot,
                  attempt,
                  plan,
                  held,
                  r.getInt("calls"),
                  response,
                  digest));
        }
      }
      return List.copyOf(admissions);
    });
  }
}
