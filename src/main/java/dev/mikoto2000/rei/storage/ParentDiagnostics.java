package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** A local owner-scoped read. Never reopens a worker or returns protected material. */
public final class ParentDiagnostics {
  private ParentDiagnostics() {}

  public static Map<String, Object> show(
      StorageDatabase db, SqliteDelegationLedger.Scope scope, String id) {
    try {
      var result = read(db, scope, id);
      String root = (String) result.get("activation");
      var boot = db.parentBoot().get();
      String request =
          result.get("stopRequest") != null
              ? "REQUESTED"
              : boot == null ? "UNCONFIRMED" : boot.acceptance(root);
      result.put("stopAcceptance", request);
      if ("REQUESTED".equals(request) && result.get("stopRequest") == null) {
        result.put("recovery", "PENDING_STOP_RECONCILE_ONLY");
      }
      if (boot != null) {
        if (result.containsKey("admissionIntegrity"))
          result.put(
              "admissionIntegrity", boot.inspectDag(scope.project(), scope.session(), root, null));
        try {
          result.put("commands", boot.origin.commands(root));
        } catch (RuntimeException unavailable) {
          result.put("checkpoint", "UNCONFIRMED");
        }
      } else result.put("checkpoint", "UNCONFIRMED");
      return result;
    } catch (IllegalStateException error) {
      var problem = DelegationProblem.find(error);
      if (problem != null) throw problem;
      throw error;
    }
  }

  private static Map<String, Object> read(
      StorageDatabase db, SqliteDelegationLedger.Scope scope, String id) {
    return db.read(c -> {
      var result = new LinkedHashMap<String, Object>();
      String root;
      try (var s =
              statement(
                  c,
                  """
                  SELECT r.root,r.parent,r.owner,r.state,r.epoch,r.stop_version,t.request,t.committed,r.authority
                  FROM delegation_parent_roots r LEFT JOIN delegation_parent_stops t ON r.root=t.root
                  WHERE r.project=? AND r.session=? AND r.principal=? AND (r.root=? OR r.parent=? OR
                   EXISTS(SELECT 1 FROM delegation_parent_admissions a WHERE a.root=r.root AND a.receipt=?))
                  """,
                  scope.project(),
                  scope.session(),
                  scope.principal(),
                  id,
                  id,
                  id);
          var row = s.executeQuery()) {
        if (!row.next()) throw new DelegationProblem(DelegationProblem.Code.EXECUTION_OWNER_DENIED);
        root = row.getString(1);
        if (row.getString(9).startsWith("dag/v1/")) result.put("admissionIntegrity", "UNVERIFIED");
        result.put("activation", root);
        result.put("parent", row.getString(2));
        result.put("taskId", row.getString(3));
        result.put("state", row.getString(4));
        result.put("epoch", row.getLong(5));
        result.put("stopVersion", row.getLong(6));
        result.put("stopRequest", row.getString(7));
        result.put("stopFence", row.getString(8) == null ? "NOT_CONFIRMED" : "COMMITTED");
        result.put("committed", row.getString(8));
        if (row.next()) throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
      }
      var children = new ArrayList<Map<String, Object>>();
      try (var s =
              statement(
                  c,
                  """
                  SELECT a.receipt,a.slot,a.child,a.attempt,a.agent,a.profile,a.adopted,a.version,d.state AS delivery,
                  a.path,a.lineage,a.grant_digest,
                    t.state AS outcome,a.local_calls,a.local_tokens,
                    CASE WHEN a.local_calls=1 AND a.plan NOT GLOB 'usage-v2/*' THEN 1 ELSE a.local_unknown END AS local_unknown,
                    coalesce(shell.reserved,a.local_reserved) AS reserved,
                    count(o.id) AS operations,sum(o.observed_tokens) AS subtotal,count(o.id)-count(o.observed_tokens) AS missing,
                    count(CASE WHEN o.state='POSSIBLE' THEN 1 END) AS possible
                  FROM delegation_parent_admissions a LEFT JOIN delegation_parent_delivery d USING(receipt)
                  LEFT JOIN delegation_attempts t ON t.id=a.attempt LEFT JOIN delegation_operations o ON o.attempt_id=a.attempt
                  LEFT JOIN delegation_shell_activations shell ON shell.attempt=a.attempt
                  WHERE a.root=? GROUP BY a.receipt ORDER BY a.slot
                  """,
                  root);
          var row = s.executeQuery()) {
        while (row.next()) {
          var child = new LinkedHashMap<String, Object>();
          for (String name :
              java.util.List.of(
                  "receipt",
                  "slot",
                  "child",
                  "attempt",
                  "agent",
                  "profile",
                  "adopted",
                  "version",
                  "delivery",
                  "reserved")) child.put(name, row.getObject(name));
          if (java.util.Set.of("goal", "dag", "scheduler", "dot").contains(row.getString("path"))) {
            child.put("caller", row.getString("path"));
            child.put("lineage", row.getString("lineage"));
            child.put("grantRevision", row.getString("grant_digest"));
          }
          boolean local = row.getString("attempt") == null;
          if (java.util.Set.of("goal", "dag", "scheduler", "dot").contains(row.getString("path")))
            child.put("backend", local ? "rei-local" : "chatgpt-plan");
          child.put(
              "state",
              local
                  ? (row.getInt("adopted") == 1 ? "COMPLETE" : "UNCONFIRMED")
                  : row.getString("outcome"));
          child.put("observedTokenSubtotal", row.getObject(local ? "local_tokens" : "subtotal"));
          child.put("unknownUsage", row.getLong(local ? "local_unknown" : "missing"));
          if (local) child.put("localCalls", row.getLong("local_calls"));
          else {
            child.put("operations", row.getLong("operations"));
            child.put("unconfirmedExternal", row.getLong("possible"));
            child.put(
                "externalTerminal",
                row.getLong("operations") > 0 && row.getLong("possible") == 0
                    ? "OBSERVED"
                    : "UNCONFIRMED");
            child.put("billingStop", "UNCONFIRMED");
          }
          child.put("recovery", row.getInt("version") == 1 ? "SAVED_RECEIPT" : "RECONCILE_ONLY");
          children.add(child);
        }
      }
      result.put("children", children);
      return result;
    });
  }
}
