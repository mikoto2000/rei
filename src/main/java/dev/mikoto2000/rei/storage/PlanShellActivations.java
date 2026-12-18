package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.util.UUID;

/** A manual admission owns exactly one operation. Parent Goal admissions retain their own quota. */
public final class PlanShellActivations {
  public record Activation(
      String attempt, String run, String agent, String profile, String approval) {}

  private final StorageDatabase db;
  private final String boot = UUID.randomUUID().toString();

  public PlanShellActivations(StorageDatabase db) {
    this.db = db;
  }

  public void activate(String scope, String registration, String route) {
    activate(scope, registration, route, false);
  }

  public void activateCopilot(String scope, String registration, String route) {
    if (!scope.matches("copilot-[a-f0-9]{64}"))
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    activate(scope, registration, route, true);
  }

  private void activate(String scope, String registration, String route, boolean copilot) {
    db.transaction(connection -> {
      GrantBook.verify(db, connection, scope);
      if (HostDisclosure.dedicated(connection, scope))
        HostReceipts.requireScope(db, connection, scope);
      try (var origin =
              connection.prepareStatement(
                  "SELECT pristine FROM delegation_rollout_origin WHERE singleton=1");
          var row = origin.executeQuery()) {
        if (!row.next() || !copilot && row.getInt(1) != 1)
          throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
      }
      try (var claim =
          connection.prepareStatement(
              """
              INSERT INTO delegation_dispatch_routes(scope,lane) VALUES(?,'MANAGED')
              ON CONFLICT(scope) DO NOTHING
              """)) {
        claim.setString(1, scope);
        claim.executeUpdate();
      }
      String installation = boot;
      boolean existing = false;
      try (var query =
          connection.prepareStatement(
              "SELECT installation FROM delegation_verified_plan_routes WHERE scope=?")) {
        query.setString(1, scope);
        try (var row = query.executeQuery()) {
          if (row.next()) {
            existing = true;
            installation = row.getString(1);
          }
        }
      }
      // Rotation retires the old authorization while preserving the same payer and durable
      // exposure.
      if (copilot && existing) {
        try (var rotate =
            connection.prepareStatement(
                """
                UPDATE delegation_verified_plan_routes SET registration=?,billing_route=?
                WHERE scope=? AND enabled=0 AND installation=?
                AND NOT EXISTS(SELECT 1 FROM delegation_attempts WHERE exposure_scope=? AND state='ACTIVE')
                """)) {
          rotate.setString(1, registration);
          rotate.setString(2, route);
          rotate.setString(3, scope);
          rotate.setString(4, installation);
          rotate.setString(5, scope);
          rotate.executeUpdate();
        }
      }
      try (var permit =
          connection.prepareStatement(
              """
              INSERT INTO delegation_verified_plan_routes(scope,registration,billing_route,boot,enabled,installation)
              SELECT ?,?,?,?,1,? FROM delegation_dispatch_routes d WHERE d.scope=? AND d.lane='MANAGED'
              ON CONFLICT(scope) DO UPDATE SET boot=excluded.boot,enabled=1
              WHERE registration=excluded.registration AND billing_route=excluded.billing_route AND installation=excluded.installation
              """)) {
        permit.setString(1, scope);
        permit.setString(2, registration);
        permit.setString(3, route);
        permit.setString(4, boot);
        permit.setString(5, installation);
        permit.setString(6, scope);
        if (permit.executeUpdate() != 1) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
        GrantBook.verify(db, connection, scope);
        if (HostDisclosure.dedicated(connection, scope))
          HostReceipts.requireScope(db, connection, scope);
        GrantSchema.ready(connection, scope);
        new PlanRouteWitness(db.planWitnessDirectory(), scope)
            .activate(connection, scope, installation, existing);
      }
      return null;
    });
  }

  public void suspend(String scope, boolean rollback) {
    db.transaction(connection -> {
      try (var sql =
          connection.prepareStatement(
              "UPDATE delegation_verified_plan_routes SET enabled=0 WHERE scope=?")) {
        sql.setString(1, scope);
        if (sql.executeUpdate() != 1) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
      }
      return null;
    });
    if (!rollback) return;
    db.transaction(connection -> {
      GrantBook.verify(db, connection, scope);
      GrantBook.check(GrantBook.limit(connection, scope) == 0);
      GrantSchema.ready(connection, scope);
      try (var sql =
          connection.prepareStatement(
              """
              UPDATE delegation_dispatch_routes SET lane='LEGACY' WHERE scope=? AND lane='MANAGED'
              AND EXISTS(SELECT 1 FROM delegation_verified_plan_routes v WHERE v.scope=? AND v.boot=? AND v.enabled=0)
              AND NOT EXISTS(SELECT 1 FROM delegation_attempts a WHERE a.exposure_scope=? AND
                (a.state NOT IN ('STOPPED','COMPLETE') OR EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id AND o.state='POSSIBLE')))
              """)) {
        sql.setString(1, scope);
        sql.setString(2, scope);
        sql.setString(3, boot);
        sql.setString(4, scope);
        if (sql.executeUpdate() != 1) throw new DelegationProblem(Code.CONFLICT);
        new PlanRouteWitness(db.planWitnessDirectory(), scope).retire(connection, scope);
      }
      return null;
    });
  }

  public void requireVerified(String scope, String registration, String route) {
    boolean verified =
        db.read(connection -> {
          try (var query =
              connection.prepareStatement(
                  """
                  SELECT 1 FROM delegation_verified_plan_routes v JOIN delegation_dispatch_routes d USING(scope)
                  WHERE v.scope=? AND v.registration=? AND v.billing_route=? AND v.enabled=1 AND v.boot=? AND d.lane='MANAGED'
                  """)) {
            query.setString(1, scope);
            query.setString(2, registration);
            query.setString(3, route);
            query.setString(4, boot);
            try (var row = query.executeQuery()) {
              return row.next();
            }
          }
        });
    if (!verified) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
  }

  public void record(Activation activation, String predecessor) {
    var command = ParentActivation.current();
    if (command == null) recordHeld(activation, predecessor, null);
    else
      command.fenced(() -> {
        recordHeld(activation, predecessor, command);
        return null;
      });
  }

  private void recordHeld(
      Activation activation, String predecessor, ParentActivation.Command command) {
    db.transaction(connection -> {
      if (command != null) command.check(connection, activation.attempt());
      try (var insert =
          connection.prepareStatement(
              """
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
      try (var query =
          connection.prepareStatement(
              """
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
          return new Activation(
              attempt, row.getString(1), row.getString(2), row.getString(3), row.getString(4));
        }
      }
    });
  }

  /** Excludes adopted groups when an operator proposes an independent U3 attempt. */
  public java.util.Set<Integer> adoptedGroups(SqliteDelegationLedger.Scope scope, String attempt) {
    return db.read(connection -> {
      var groups = new java.util.HashSet<Integer>();
      try (var sql =
          connection.prepareStatement(
              """
              SELECT s.cohort FROM delegation_review_steps s JOIN delegation_operations o
              ON s.attempt=o.attempt_id AND s.ordinal=o.ordinal JOIN delegation_attempts a ON a.id=s.attempt
              WHERE s.attempt=? AND a.project=? AND a.session=? AND a.principal=? AND o.validated_ref IS NOT NULL
              """)) {
        sql.setString(1, attempt);
        sql.setString(2, scope.project());
        sql.setString(3, scope.session());
        sql.setString(4, scope.principal());
        try (var rows = sql.executeQuery()) {
          while (rows.next()) groups.add(rows.getInt(1));
        }
      }
      return java.util.Set.copyOf(groups);
    });
  }

  /** Keep the durable observation when the owning live Run has already ended. */
  public void reportParentUsage(
      Activation activation,
      SqliteDelegationLedger.Attempt attempt,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation parent) {
    for (var operation : attempt.operations()) {
      boolean first =
          db.transaction(c -> {
            try (var insert =
                c.prepareStatement(
                    """
                    INSERT INTO delegation_parent_usage(operation,activation,tokens)
                    SELECT o.id,s.run,o.observed_tokens FROM delegation_operations o JOIN delegation_shell_activations s ON o.attempt_id=s.attempt
                    WHERE s.attempt=? AND s.run=? AND s.boot=? AND o.id=?
                    ON CONFLICT(operation) DO NOTHING
                    """)) {
              insert.setString(1, activation.attempt());
              insert.setString(2, activation.run());
              insert.setString(3, boot);
              insert.setString(4, operation.id());
              return insert.executeUpdate() == 1;
            }
          });
      var command = ParentActivation.current();
      if (command != null) command.observe(operation.ordinal(), operation.observedTokens());
      if (first)
        parent.recordTotalTokens(
            operation.observedTokens() == null
                ? null
                : Math.toIntExact(operation.observedTokens()));
    }
  }

  /**
   * Mark the admission before touching a caller-owned counter that cannot be retried after a crash.
   */
  public String reserve(
      Activation activation,
      int calls,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation parent) {
    if (calls < 1 || parent == null || parent.tokenLimitEnabled())
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var command = ParentActivation.current();
    return command == null
        ? reserveHeld(activation, calls, parent, null)
        : command.fenced(() -> reserveHeld(activation, calls, parent, command));
  }

  private String reserveHeld(
      Activation activation,
      int calls,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation parent,
      ParentActivation.Command command) {
    return db.withWriterLock(() -> {
      int held =
          db.transaction(connection -> {
            if (command != null) command.check(connection, activation.attempt());
            try (var query =
                connection.prepareStatement(
                    """
                    SELECT reserved,call_slots FROM delegation_shell_activations s JOIN delegation_attempts a ON a.id=s.attempt
                    WHERE s.attempt=? AND s.run=? AND s.boot=? AND s.approval=? AND a.state IN ('PREPARED','READY')
                    """)) {
              query.setString(1, activation.attempt());
              query.setString(2, activation.run());
              query.setString(3, boot);
              query.setString(4, activation.approval());
              try (var row = query.executeQuery()) {
                if (!row.next()
                    || row.getInt(1) == 2
                    || (row.getInt(1) == 1 && row.getInt(2) != calls))
                  throw new DelegationProblem(Code.CONFLICT);
                if (row.getInt(1) == 1) {
                  GrantReservations.reserve(db, connection, activation.attempt());
                  return calls;
                }
              }
            }
            GrantReservations.reserve(db, connection, activation.attempt());
            if (parent.remaining() < calls) throw new DelegationProblem(Code.PROFILE_DENIED);
            try (var begin =
                connection.prepareStatement(
                    "UPDATE delegation_shell_activations SET reserved=2,call_slots=? WHERE attempt=? AND reserved=0")) {
              begin.setInt(1, calls);
              begin.setString(2, activation.attempt());
              if (begin.executeUpdate() != 1) throw new DelegationProblem(Code.CONFLICT);
            }
            String payer =
                GrantBook.text(
                    connection,
                    "SELECT exposure_scope FROM delegation_attempts WHERE id=?",
                    activation.attempt());
            if (GrantBook.limit(connection, payer) > 0)
              GrantBook.append(
                  db,
                  connection,
                  payer,
                  null,
                  "reserve",
                  "writer",
                  activation.attempt(),
                  java.time.Instant.now(),
                  Integer.toString(calls));
            if (command != null) command.transferring(true);
            return 0;
          });
      if (held == 0) {
        if (parent.remaining() < calls) throw new DelegationProblem(Code.PROFILE_DENIED);
        for (int i = 0; i < calls; i++)
          if (!(command == null ? parent.tryReserve() : command.reserve(i + 1, parent::tryReserve)))
            throw new DelegationProblem(Code.PROFILE_DENIED);
        db.transaction(connection -> {
          if (command != null) command.check(connection, activation.attempt());
          var payer =
              GrantBook.text(
                  connection,
                  "SELECT exposure_scope FROM delegation_attempts WHERE id=?",
                  activation.attempt());
          GrantBook.verify(db, connection, payer);
          if (GrantBook.limit(connection, payer) > 0) {
            // The intent holds capacity across the caller counter. A reentrant authority
            // change invalidates this transition. Never debit the parent again.
            GrantPolicy.require(db, connection, payer);
            GrantBook.check(
                GrantBook.count(
                        connection,
                        """
                        SELECT count(*) FROM delegation_grant_history h JOIN delegation_grant_books b USING(scope,serial)
                        WHERE h.scope=? AND h.action='reserve' AND h.reason=?
                        """,
                        payer,
                        activation.attempt())
                    == 1);
          }
          try (var commit =
              connection.prepareStatement(
                  "UPDATE delegation_shell_activations SET reserved=1 WHERE attempt=? AND reserved=2")) {
            commit.setString(1, activation.attempt());
            if (commit.executeUpdate() != 1) throw new DelegationProblem(Code.CONFLICT);
          }
          if (GrantBook.limit(connection, payer) > 0)
            GrantBook.append(
                db,
                connection,
                payer,
                null,
                "reserved",
                "writer",
                activation.attempt(),
                java.time.Instant.now(),
                Integer.toString(calls));
          return null;
        });
        if (command != null) command.transferring(false);
      }
      return activation.run();
    });
  }
}
