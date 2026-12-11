package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.util.UUID;

/** A manual admission owns exactly one operation. Parent Goal admissions retain their own quota. */
public final class PlanShellActivations {
  public record Activation(String attempt, String run, String agent, String profile, String approval) {}

  private final StorageDatabase db;
  private final String boot = UUID.randomUUID().toString();

  public PlanShellActivations(StorageDatabase db) {
    this.db = db;
  }

  public void activate(String scope,String registration,String route) {
    db.transaction(connection -> {
      try(var origin=connection.prepareStatement("SELECT pristine FROM delegation_rollout_origin WHERE singleton=1");
          var row=origin.executeQuery()) {
        if (!row.next() || row.getInt(1)!=1) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
      }
      try(var claim=connection.prepareStatement("""
          INSERT INTO delegation_dispatch_routes(scope,lane) VALUES(?,'MANAGED')
          ON CONFLICT(scope) DO NOTHING
          """)) { claim.setString(1,scope);claim.executeUpdate(); }
      try(var permit=connection.prepareStatement("""
          INSERT INTO delegation_verified_plan_routes(scope,registration,billing_route,boot,enabled)
          SELECT ?,?,?,?,1 FROM delegation_dispatch_routes d WHERE d.scope=? AND d.lane='MANAGED'
          AND NOT EXISTS(SELECT 1 FROM delegation_attempts a WHERE a.exposure_scope=? AND
            (a.state IN ('ACTIVE','UNKNOWN') OR EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id AND o.state='POSSIBLE')))
          ON CONFLICT(scope) DO UPDATE SET boot=excluded.boot,enabled=1
          WHERE registration=excluded.registration AND billing_route=excluded.billing_route AND boot=excluded.boot
          """)) {
        permit.setString(1,scope);permit.setString(2,registration);permit.setString(3,route);permit.setString(4,boot);
        permit.setString(5,scope);permit.setString(6,scope);
        if(permit.executeUpdate()!=1) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
      }
      return null;
    });
  }

  public void suspend(String scope,boolean rollback) {
    db.transaction(connection -> {
      try(var sql=connection.prepareStatement("UPDATE delegation_verified_plan_routes SET enabled=0 WHERE scope=?")) {
        sql.setString(1,scope); if(sql.executeUpdate()!=1) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
      }
      return null;
    });
    if (!rollback) return;
    db.transaction(connection -> {
      try(var sql=connection.prepareStatement("""
          UPDATE delegation_dispatch_routes SET lane='LEGACY' WHERE scope=? AND lane='MANAGED'
          AND EXISTS(SELECT 1 FROM delegation_verified_plan_routes v WHERE v.scope=? AND v.boot=? AND v.enabled=0)
          AND NOT EXISTS(SELECT 1 FROM delegation_attempts a WHERE a.exposure_scope=? AND
            (a.state NOT IN ('STOPPED','COMPLETE') OR EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id AND o.state='POSSIBLE')))
          """)) {
        sql.setString(1,scope);sql.setString(2,scope);sql.setString(3,boot);sql.setString(4,scope);
        if(sql.executeUpdate()!=1) throw new DelegationProblem(Code.CONFLICT);
      }
      return null;
    });
  }

  public void requireVerified(String scope, String registration, String route) {
    boolean verified = db.read(connection -> {
      try (var query = connection.prepareStatement("""
          SELECT 1 FROM delegation_verified_plan_routes v JOIN delegation_dispatch_routes d USING(scope)
          WHERE v.scope=? AND v.registration=? AND v.billing_route=? AND v.enabled=1 AND v.boot=? AND d.lane='MANAGED'
          """)) {
        query.setString(1, scope);
        query.setString(2, registration);
        query.setString(3, route);
        query.setString(4,boot);
        try (var row = query.executeQuery()) { return row.next(); }
      }
    });
    if (!verified) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
  }

  public void record(Activation activation, String predecessor) {
    db.transaction(connection -> {
      try (var insert = connection.prepareStatement("""
          INSERT INTO delegation_shell_activations(attempt,boot,run,agent,profile,approval,predecessor)
          VALUES(?,?,?,?,?,?,?)
          """)) {
        insert.setString(1, activation.attempt());
        insert.setString(2, boot);
        insert.setString(3, activation.run());
        insert.setString(4, activation.agent());
        insert.setString(5, activation.profile());
        insert.setString(6, activation.approval());
        insert.setString(7, predecessor);
        insert.executeUpdate();
      }
      return null;
    });
  }

  public Activation previous(SqliteDelegationLedger.Scope scope, String attempt) {
    return get(scope, attempt, false);
  }

  public Activation get(SqliteDelegationLedger.Scope scope, String attempt) {
    return get(scope, attempt, true);
  }

  private Activation get(SqliteDelegationLedger.Scope scope, String attempt, boolean currentBoot) {
    return db.read(connection -> {
      try (var query = connection.prepareStatement("""
          SELECT s.run,s.agent,s.profile,s.approval FROM delegation_shell_activations s
          JOIN delegation_attempts a ON s.attempt=a.id
          WHERE s.attempt=? AND (s.boot=? OR ?=0) AND a.project=? AND a.session=? AND a.principal=?
          """)) {
        query.setString(1, attempt);
        query.setString(2, boot);
        query.setInt(3, currentBoot ? 1 : 0);
        query.setString(4, scope.project());
        query.setString(5, scope.session());
        query.setString(6, scope.principal());
        try (var row = query.executeQuery()) {
          if (!row.next()) throw new DelegationProblem(Code.EXECUTION_OWNER_DENIED);
          return new Activation(attempt, row.getString(1), row.getString(2), row.getString(3), row.getString(4));
        }
      }
    });
  }

  /** Excludes adopted groups when an operator proposes an independent U3 attempt. */
  public java.util.Set<Integer> adoptedGroups(SqliteDelegationLedger.Scope scope, String attempt) {
    return db.read(connection -> {
      var groups = new java.util.HashSet<Integer>();
      try (var sql=connection.prepareStatement("""
          SELECT s.cohort FROM delegation_review_steps s JOIN delegation_operations o
          ON s.attempt=o.attempt_id AND s.ordinal=o.ordinal JOIN delegation_attempts a ON a.id=s.attempt
          WHERE s.attempt=? AND a.project=? AND a.session=? AND a.principal=? AND o.validated_ref IS NOT NULL
          """)) {
        sql.setString(1,attempt);sql.setString(2,scope.project());sql.setString(3,scope.session());sql.setString(4,scope.principal());
        try (var rows=sql.executeQuery()) { while(rows.next()) groups.add(rows.getInt(1)); }
      }
      return java.util.Set.copyOf(groups);
    });
  }

  /** Reserve the one call granted to this host activation only after its human approval. */
  public String reserve(Activation activation) {
    db.transaction(connection -> {
      try (var update = connection.prepareStatement("""
          UPDATE delegation_shell_activations SET reserved=1 WHERE attempt=? AND run=? AND boot=? AND approval=?
          AND EXISTS(SELECT 1 FROM delegation_attempts WHERE id=? AND state IN ('PREPARED','READY'))
          """)) {
        update.setString(1, activation.attempt());
        update.setString(2, activation.run());
        update.setString(3, boot);
        update.setString(4, activation.approval());
        update.setString(5, activation.attempt());
        if (update.executeUpdate() != 1) throw new DelegationProblem(Code.CONFLICT);
      }
      return null;
    });
    return activation.run();
  }
}
