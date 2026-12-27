package dev.mikoto2000.rei.storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Records intent and evidence for the host. This store does not dispatch operations. */
@org.springframework.stereotype.Component
public final class SqliteDelegationLedger
    implements dev.mikoto2000.rei.toolcontract.UnissuedDelegationVerifier {
  public enum State {
    PREPARED,
    READY,
    ACTIVE,
    STOPPED,
    UNKNOWN,
    COMPLETE
  }

  public record Scope(String project, String session, String principal) {
    public Scope {
      requireReference(project);
      requireReference(session);
      requireReference(principal);
    }
  }

  public record Plan(
      String admissionKey,
      String planRef,
      String snapshotDigest,
      String snapshotRef,
      String profileRevision,
      String registration,
      String exposureScope,
      String model,
      Instant deadline,
      List<String> payloadDigests) {
    public Plan {
      for (var ref :
          List.of(
              admissionKey,
              planRef,
              snapshotRef,
              profileRevision,
              registration,
              exposureScope,
              model)) requireReference(ref);
      requireDigest(snapshotDigest);
      payloadDigests = List.copyOf(payloadDigests);
      if (payloadDigests.isEmpty() || payloadDigests.size() > 16)
        throw new IllegalArgumentException("Invalid operation count");
      payloadDigests.forEach(SqliteDelegationLedger::requireDigest);
      deadline = Instant.ofEpochMilli(deadline.toEpochMilli());
    }
  }

  public record Attempt(String id, String digest, State state, List<Operation> operations) {
    public Attempt {
      operations = List.copyOf(operations);
    }
  }

  public record Lease(Scope scope, String attempt, String worker, long epoch) {}

  public record Operation(
      String id,
      int ordinal,
      boolean terminal,
      String resultRef,
      Long observedTokens,
      String validatedRef) {}

  public record Dispatch<T>(Operation operation, T started) {}

  private record Row(
      String id,
      String digest,
      State state,
      long epoch,
      String worker,
      long leaseUntil,
      long deadline,
      String exposureScope,
      String approval,
      String payloadDigests,
      String binding,
      String grant,
      String activation,
      String registration,
      String model) {}

  /** A human-approved, immutable scope. Reapplying the same lineage cannot renew its limits. */
  public record StandingGrant(
      String lineage,
      String bindingDigest,
      String decision,
      int perActivation,
      int lifetime,
      Instant expires) {
    public StandingGrant {
      requireReference(lineage);
      requireDigest(bindingDigest);
      requireReference(decision);
      if (perActivation <= 0 || lifetime < perActivation)
        throw new IllegalArgumentException("Invalid standing grant cap");
      expires = Instant.ofEpochMilli(expires.toEpochMilli());
    }
  }

  private final StorageDatabase database;

  @org.springframework.beans.factory.annotation.Autowired
  public SqliteDelegationLedger(StorageObjectRegistry registry) {
    this(new StorageDatabase(registry.root()), null, null, true);
  }

  private final boolean installed;

  private void admission() {
    if (installed && !DirectCutover.allowed(database.storageFile().getParent(), true))
      throw refused("Delegation cutover: external issuance on hold");
  }

  private final ParentActivation.Command parent;
  private final HostDisclosure disclosure;

  public void registerResponseScope(String payer) {
    HostDisclosure.configure(database, payer);
  }

  public SqliteDelegationLedger forDisclosure(
      ParentActivation root,
      Lease lease,
      java.time.Clock clock,
      String instance,
      String payer,
      String digest,
      long deadline) {
    if (parent != null || disclosure != null) throw refused("Cannot delegate a disclosure");
    return new SqliteDelegationLedger(
        database,
        null,
        new HostDisclosure(database, root, lease, clock, instance, payer, digest, deadline),
        installed);
  }

  public HostDisclosure disclosure() {
    return java.util.Objects.requireNonNull(disclosure);
  }

  void claimResponse(HostDisclosure original, Lease lease, String digest, Instant now) {
    admission();
    if (disclosure != original) throw refused("Missing source ownership");
    attemptHeld(
        lease.attempt(),
        c -> {
          var row = owned(c, lease.scope(), lease.attempt());
          if (!current(row, lease, now)
              || row.grant() != null
              || row.approval() == null
              || GrantBook.limit(c, row.exposureScope()) > 0)
            throw refused("Missing response reservation");
          GrantReservations.enforce(database, c, row.exposureScope(), row.id(), true);
          requireManagedReceipts(c, row, now);
          original.claim(c, digest, now.toEpochMilli());
          return null;
        });
  }

  public SqliteDelegationLedger(StorageDatabase database) {
    this(database, null, null, false);
  }

  private SqliteDelegationLedger(
      StorageDatabase database,
      ParentActivation.Command parent,
      HostDisclosure disclosure,
      boolean installed) {
    this.installed = installed;
    this.database = database;
    this.parent = parent;
    this.disclosure = disclosure;
  }

  public SqliteDelegationLedger forParent(ParentActivation.Command command) {
    return new SqliteDelegationLedger(
        database, java.util.Objects.requireNonNull(command), null, installed);
  }

  private <T> T startFence(java.util.function.Supplier<T> work) {
    if (disclosure != null) return disclosure.guard(() -> database.withWriterLock(work));
    return parent == null
        ? database.withWriterLock(work)
        : parent.fenced(() -> database.withWriterLock(work));
  }

  private <T> T fencedAttempt(String id, StorageDatabase.Work<T> work) {
    return parent == null ? attemptHeld(id, work) : parent.fenced(() -> attemptHeld(id, work));
  }

  private <T> T hostTransition(String id, StorageDatabase.Work<T> work) {
    return hostTransition(id, null, work);
  }

  private <T> T hostTransition(
      String id, HostState.Observation notice, StorageDatabase.Work<T> work) {
    return database.transaction(
        HostState.transition(database, id, null, false, disclosure != null, notice, work));
  }

  private <T> T attemptHeld(String id, StorageDatabase.Work<T> work) {
    if (parent != null) parent.requireScope();
    return hostTransition(
        id,
        c -> {
          if (parent != null) parent.check(c, id);
          else
            try (var s =
                    statement(c, "SELECT 1 FROM delegation_parent_admissions WHERE attempt=?", id);
                var r = s.executeQuery()) {
              if (r.next()) throw refused("Original parent authority required");
            }
          return work.run(c);
        });
  }

  /** Bind only the originally approved one-shot plan, before its single budget reservation. */
  public void bindFixedReview(Scope scope, String id, String agent, String profile, String digest) {
    bindManual(scope, id, agent, profile, digest, false);
  }

  public void bindProposal(Scope scope, String id, String agent, String profile, String digest) {
    bindManual(scope, id, agent, profile, digest, true);
  }

  private void bindManual(
      Scope scope, String id, String agent, String profile, String digest, boolean proposal) {
    if (parent == null
        || !(proposal
            ? "implementation".equals(parent.subject())
            : parent.subject().startsWith("review/v1/"))) throw refused("Missing review parent");
    parent.fenced(() -> {
      parent.intent();
      database.transaction(c -> {
        parent.opening(c);
        var row = owned(c, scope, id);
        if (row.state() != State.PREPARED
            || !row.digest().equals(digest)
            || GrantBook.count(
                    c,
                    "SELECT count(*) FROM delegation_attempts WHERE id=? AND admission=? AND plan_ref LIKE ?",
                    id,
                    parent.child(),
                    proposal ? "copilot-v1:proposal:%" : "fixed-review:%")
                != 1) throw refused("Invalid fixed review admission");
        parent.bind(c, agent, profile, digest, id, null, null);
        return null;
      });
      parent.bound();
      return null;
    });
  }

  public boolean fixedReview(String id) {
    return database.read(c ->
        GrantBook.count(
                c,
                "SELECT count(*) FROM delegation_attempts WHERE id=? AND plan_ref LIKE 'fixed-review:%'",
                id)
            > 0);
  }

  public Attempt prepareParent(
      Scope scope, Plan plan, String agent, String profile, String lineage, String grant) {
    admission();
    if (parent == null
        || !plan.admissionKey().equals(parent.child())
        || lineage == null
        || grant == null) throw refused("Missing parent or standing grant");
    return parent.fenced(() -> {
      parent.intent();
      var saved = prepare(scope, plan, true, new ParentBinding(agent, profile, lineage, grant));
      parent.bound();
      return saved;
    });
  }

  private record ParentBinding(String agent, String profile, String lineage, String grant) {}

  public ProtectedDelegationSnapshots protectedContents() {
    return new ProtectedDelegationSnapshots(database);
  }

  public void registerExposureLimit(String scope, int limit) {
    requireReference(scope);
    if (limit <= 0) throw new IllegalArgumentException("Invalid exposure cap");
    database.transaction(db -> {
      update(
          db,
          "INSERT INTO delegation_exposure(scope,max_active) VALUES(?,?) ON CONFLICT DO NOTHING",
          scope,
          limit);
      try (var sql =
              statement(db, "SELECT max_active FROM delegation_exposure WHERE scope=?", scope);
          var rows = sql.executeQuery()) {
        if (!rows.next() || rows.getInt(1) != limit) throw refused("Exposure cap differs");
      }
      return null;
    });
  }

  public Attempt prepare(Scope scope, Plan plan) {
    return prepare(scope, plan, false);
  }

  public Attempt prepareProtected(Scope scope, Plan plan) {
    if (plan.payloadDigests().size() != 1)
      throw new IllegalArgumentException("A protected operation needs its own budget receipt");
    return prepare(scope, plan, true);
  }

  /** The ordered slots are approved group and repair rules in the protected workflow manifest. */
  public Attempt prepareReview(Scope scope, Plan plan) {
    if (!plan.planRef().startsWith("review-v1:")) throw refused("Missing review manifest");
    return prepare(scope, plan, true);
  }

  private Attempt prepare(Scope scope, Plan plan, boolean protectedSnapshot) {
    if (parent != null) throw refused("Parent requires fixed binding");
    return prepare(scope, plan, protectedSnapshot, null);
  }

  private Attempt prepare(
      Scope scope, Plan plan, boolean protectedSnapshot, ParentBinding binding) {
    admission();
    var payloads = String.join("\",\"", plan.payloadDigests());
    var payloadJson = "[\"" + payloads + "\"]";
    var digest = digest(scope, plan);
    return database.transaction(db -> {
      if (parent != null) parent.opening(db);
      GrantSchema.ready(db, plan.exposureScope());
      var id = UUID.randomUUID().toString();
      update(
          db,
          """
          INSERT INTO delegation_attempts(
            id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,
            profile_revision,registration,model,exposure_scope,deadline,payload_digests,binding_digest,state)
          VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PREPARED')
          ON CONFLICT(project,session,principal,admission) DO NOTHING
          """,
          id,
          scope.project(),
          scope.session(),
          scope.principal(),
          plan.admissionKey(),
          digest,
          plan.planRef(),
          plan.snapshotRef(),
          plan.snapshotDigest(),
          plan.profileRevision(),
          plan.registration(),
          plan.model(),
          plan.exposureScope(),
          plan.deadline().toEpochMilli(),
          payloadJson,
          grantBinding(scope, plan));
      var row =
          find(db, scope, "admission", plan.admissionKey())
              .orElseThrow(() -> refused("Admission missing"));
      if (!row.digest().equals(digest)) throw refused("Admission digest differs");
      if (protectedSnapshot) {
        boolean alreadyManaged = managed(db, row.id());
        if (!alreadyManaged) {
          if (row.state() != State.PREPARED)
            throw refused("Admission belongs to another execution path");
          requireChanged(
              update(
                  db,
                  """
                  INSERT INTO delegation_protected_attempts(attempt_id,snapshot_id)
                  SELECT ?, id FROM delegation_snapshots
                  WHERE id=? AND digest=? AND project=? AND session=? AND principal=?
                  """,
                  row.id(),
                  plan.snapshotRef(),
                  plan.snapshotDigest(),
                  scope.project(),
                  scope.session(),
                  scope.principal()));
        }
      } else if (managed(db, row.id())) {
        throw refused("Protected delegation requires the managed execution path");
      }
      if (parent != null) {
        if (!id.equals(row.id())) throw refused("Parent attempt exists");
        parent.bind(
            db, binding.agent(), binding.profile(), digest, id, binding.lineage(), binding.grant());
      }
      return view(db, row);
    });
  }

  /**
   * An operational hold blocks ordinary admissions independently of any external concurrency
   * charge.
   */
  public void requireAdmission(Scope owner, String exposure) {
    admission();
    boolean held =
        database.read(db -> {
          try (var sql =
                  statement(
                      db,
                      """
                      SELECT 1 FROM delegation_attempts a JOIN delegation_operations o ON o.attempt_id=a.id
                      WHERE a.project=? AND a.session=? AND a.principal=? AND a.exposure_scope=?
                        AND a.state='UNKNOWN' AND o.state='POSSIBLE'
                        AND NOT EXISTS(SELECT 1 FROM delegation_budget_actions d WHERE d.operation=o.id AND d.kind='release-hold' AND d.applied=1)
                      LIMIT 1
                      """,
                      owner.project(),
                      owner.session(),
                      owner.principal(),
                      exposure);
              var rows = sql.executeQuery()) {
            return rows.next();
          }
        });
    if (held)
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CONFLICT);
  }

  public Optional<Attempt> inspect(Scope scope, String id) {
    return database.read(db -> {
      var row = find(db, scope, "id", id);
      return row.isEmpty() ? Optional.empty() : Optional.of(view(db, row.get()));
    });
  }

  /** Accepts a decision reference from the host's human authorization boundary. */
  public void approve(Scope scope, String id, String digest, String approval, Instant now) {
    admission();
    requireReference(approval);
    database.transaction(db -> {
      var row = owned(db, scope, id);
      requireAllowed(db, row.exposureScope());
      if (managed(db, id)) throw refused("Protected delegation requires source receipts");
      if (!row.digest().equals(digest) || row.deadline() <= now.toEpochMilli())
        throw refused("Plan digest differs or deadline elapsed");
      if (approval.equals(row.approval()) && row.state() == State.READY) return null;
      if (row.state() != State.PREPARED) throw refused("Preparation is no longer approvable");
      recordDecision(db, approval, id, "ATTEMPT");
      requireChanged(
          update(
              db,
              "UPDATE delegation_attempts SET approval=?,state='READY' WHERE id=? AND state='PREPARED'",
              approval,
              id));
      return null;
    });
  }

  /** The persisted plan metadata. Protected content must still be read by owner and hash. */
  public Plan protectedPlan(Scope scope, String id) {
    return database.read(db -> {
      var row = owned(db, scope, id);
      if (!managed(db, id)) throw refused("Protected attempt unavailable");
      try (var sql =
              statement(
                  db,
                  """
                  SELECT admission,plan_ref,snapshot_digest,snapshot_ref,profile_revision
                  FROM delegation_attempts WHERE id=?
                  """,
                  id);
          var fields = sql.executeQuery()) {
        if (!fields.next()) throw refused("Protected attempt unavailable");
        var plan =
            new Plan(
                fields.getString(1),
                fields.getString(2),
                fields.getString(3),
                fields.getString(4),
                fields.getString(5),
                row.registration(),
                row.exposureScope(),
                row.model(),
                Instant.ofEpochMilli(row.deadline()),
                payloads(row));
        if (!row.digest().equals(digest(scope, plan))) throw refused("Stored plan changed");
        return plan;
      }
    });
  }

  /**
   * Attaches already reserved source receipts to this exact plan. The host supplies verified
   * receipts from the owning repositories, on which this local transaction does not depend.
   */
  public void approveProtected(
      Scope scope,
      String id,
      String digest,
      String approvalReceipt,
      String budgetReceipt,
      Instant validUntil,
      Instant now) {
    admission();
    requireReference(approvalReceipt);
    requireReference(budgetReceipt);
    database.transaction(db -> {
      var row = owned(db, scope, id);
      requireAllowed(db, row.exposureScope());
      long until = Math.min(row.deadline(), validUntil.toEpochMilli());
      if (!managed(db, id) || !row.digest().equals(digest) || until <= now.toEpochMilli())
        throw refused("Protected plan or source receipts are unavailable");
      if (row.state() == State.READY) {
        try (var match =
                statement(
                    db,
                    """
                    SELECT 1 FROM delegation_preparations WHERE attempt_id=? AND approval_receipt=?
                      AND budget_receipt=? AND valid_until=?
                    """,
                    id,
                    approvalReceipt,
                    budgetReceipt,
                    until);
            var rows = match.executeQuery()) {
          if (rows.next()) return null;
        }
      }
      if (row.state() != State.PREPARED) throw refused("Protected attempt already decided");
      recordDecision(db, approvalReceipt, id, "ATTEMPT");
      requireChanged(
          update(
              db,
              """
              INSERT INTO delegation_preparations(attempt_id,approval_receipt,budget_receipt,snapshot_id,valid_until)
              SELECT attempt_id,?,?,snapshot_id,? FROM delegation_protected_attempts WHERE attempt_id=?
              """,
              approvalReceipt,
              budgetReceipt,
              until,
              id));
      requireChanged(
          update(
              db,
              """
              UPDATE delegation_attempts SET approval=?,state='READY' WHERE id=? AND state='PREPARED'
              """,
              approvalReceipt,
              id));
      return null;
    });
  }

  private static boolean managed(Connection db, String id) throws SQLException {
    try (var sql =
            statement(db, "SELECT 1 FROM delegation_protected_attempts WHERE attempt_id=?", id);
        var rows = sql.executeQuery()) {
      return rows.next();
    }
  }

  private static void requireManagedReceipts(Connection db, Row row, Instant now)
      throws SQLException {
    if (!managed(db, row.id())) return;
    try (var sql =
            statement(
                db,
                """
                SELECT 1 FROM delegation_preparations WHERE attempt_id=? AND approval_receipt=? AND valid_until>?
                """,
                row.id(),
                row.grant() == null ? row.approval() : "grant-use-" + row.id(),
                now.toEpochMilli());
        var rows = sql.executeQuery()) {
      if (!rows.next()) throw refused("Protected source receipts are missing or expired");
    }
  }

  /** Records a standing decision without resetting previous debits or a revocation. */
  public void registerGrant(StandingGrant grant) {
    database.transaction(db -> {
      var saved = grant(db, grant.lineage(), null);
      if (saved.isPresent()) {
        if (!saved.get().equals(grant)) throw refused("Standing grant lineage differs");
        return null;
      }
      recordDecision(db, grant.decision(), grant.lineage(), "GRANT");
      requireChanged(
          update(
              db,
              """
              INSERT INTO delegation_grants(lineage,binding_digest,decision,per_activation,lifetime,expires)
              VALUES(?,?,?,?,?,?)
              """,
              grant.lineage(),
              grant.bindingDigest(),
              grant.decision(),
              grant.perActivation(),
              grant.lifetime(),
              grant.expires().toEpochMilli()));
      return null;
    });
  }

  public record GrantRequest(
      String lineage, String name, String revision, String digest, String run, Instant deadline) {}

  public GrantRequest grantRequest(
      Scope scope,
      GrantRequest proposed,
      String boot,
      boolean humanRenewal,
      GrantBook.Selection selection) {
    return database.transaction(db -> {
      try (var legacy =
              db.prepareStatement(
                  "SELECT 1 FROM delegation_grant_requests WHERE lineage LIKE 'grant-%' LIMIT 1");
          var former = legacy.executeQuery()) {
        if (former.next())
          throw refused("Prior standing authority requires offline reconciliation");
      }
      update(
          db,
          """
          INSERT INTO delegation_grant_requests(lineage,project,session,principal,name,revision,digest,run,deadline,boot)
          VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(lineage) DO UPDATE SET run=excluded.run,boot=excluded.boot,
            name=excluded.name,revision=excluded.revision,digest=excluded.digest,deadline=excluded.deadline
          WHERE ?=1 AND project=excluded.project AND session=excluded.session AND principal=excluded.principal
            AND (boot<>excluded.boot OR digest<>excluded.digest)
          """,
          proposed.lineage(),
          scope.project(),
          scope.session(),
          scope.principal(),
          proposed.name(),
          proposed.revision(),
          proposed.digest(),
          proposed.run(),
          proposed.deadline().toEpochMilli(),
          boot,
          humanRenewal ? 1 : 0);
      try (var sql =
              statement(
                  db,
                  """
                  SELECT lineage,name,revision,digest,run,deadline FROM delegation_grant_requests
                  WHERE lineage=? AND project=? AND session=? AND principal=? AND name=? AND boot=?
                  """,
                  proposed.lineage(),
                  scope.project(),
                  scope.session(),
                  scope.principal(),
                  proposed.name(),
                  boot);
          var row = sql.executeQuery()) {
        if (!row.next() || !row.getString(4).equals(proposed.digest()))
          throw refused("Grant revision differs");
        var result =
            new GrantRequest(
                row.getString(1),
                row.getString(2),
                row.getString(3),
                row.getString(4),
                row.getString(5),
                Instant.ofEpochMilli(row.getLong(6)));
        GrantBook.application(db, result, boot, selection);
        return result;
      }
    });
  }

  public boolean grantActive(String lineage, String digest, Instant now) {
    return database.read(
        db -> grant(db, lineage, now).filter(g -> g.bindingDigest().equals(digest)).isPresent());
  }

  public boolean grantApproved(String lineage, String digest, String decision, Instant now) {
    return database.read(db ->
        grant(db, lineage, now)
            .filter(g -> g.bindingDigest().equals(digest) && g.decision().equals(decision))
            .isPresent());
  }

  /**
   * Renew the human decision for this boot without resetting historical consumption or a
   * revocation.
   */
  public void confirmGrant(
      StandingGrant g,
      String reviewedRun,
      Instant now,
      java.util.function.Consumer<Runnable> fence) {
    database.withWriterLock(() ->
        fence.accept(() ->
            database.transaction(db -> {
              String payer =
                  GrantBook.text(
                      db,
                      "SELECT scope FROM delegation_grant_authorities WHERE lineage=?",
                      g.lineage());
              if (payer == null) throw refused("Missing grant review");
              GrantBook.verify(database, db, payer);
              recordDecision(db, g.decision(), g.lineage(), "GRANT");
              requireChanged(
                  update(
                      db,
                      """
                      INSERT INTO delegation_grants(lineage,binding_digest,decision,per_activation,lifetime,expires)
                      VALUES(?,?,?,?,?,?) ON CONFLICT(lineage) DO UPDATE SET decision=excluded.decision,
                      binding_digest=excluded.binding_digest,per_activation=excluded.per_activation,lifetime=excluded.lifetime,
                      expires=excluded.expires,revoked=0 WHERE decision<>excluded.decision
                      """,
                      g.lineage(),
                      g.bindingDigest(),
                      g.decision(),
                      g.perActivation(),
                      g.lifetime(),
                      g.expires().toEpochMilli()));
              GrantBook.confirm(database, db, g, reviewedRun, now);
              return null;
            })));
  }

  /**
   * Resolve a reviewed display name from its original Shell independently of YAML or OAuth
   * availability.
   */
  public Optional<String> reviewedGrant(Scope owner, String name, String revision) {
    return database.read(db -> {
      try (var sql =
              statement(
                  db,
                  "SELECT lineage,revision FROM delegation_grant_requests WHERE project=? AND session=? AND principal=? AND name=?",
                  owner.project(),
                  owner.session(),
                  owner.principal(),
                  name);
          var row = sql.executeQuery()) {
        if (!row.next()) return Optional.empty();
        if (revision != null && !revision.equals(row.getString(2)))
          throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
              dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CONFLICT);
        return Optional.of(row.getString(1));
      }
    });
  }

  public void revokeReviewedGrant(Scope owner, String name, String revision) {
    database.withWriterLock(() -> {
      revokeGrant(
          reviewedGrant(owner, name, revision)
              .orElseThrow(() -> refused("No reviewed grant for this owner")));
      return null;
    });
  }

  public java.util.Map<String, Object> grantStatus(String lineage, Instant now) {
    return database.read(db -> {
      try (var sql =
              statement(
                  db,
                  """
                  SELECT g.revoked,g.expires,g.per_activation,g.lifetime,(SELECT COUNT(*) FROM delegation_grant_debits d WHERE d.lineage=g.lineage),
                    (SELECT COUNT(*) FROM delegation_grant_debits d JOIN delegation_operations o ON o.attempt_id=d.attempt_id WHERE d.lineage=g.lineage AND o.state='POSSIBLE')
                  FROM delegation_grants g WHERE g.lineage=?
                  """,
                  lineage);
          var row = sql.executeQuery()) {
        if (!row.next()) return java.util.Map.of("state", "APPROVAL_REQUIRED");
        return java.util.Map.of(
            "state",
            row.getInt(1) != 0
                ? "REVOKED"
                : row.getLong(2) <= now.toEpochMilli() ? "EXPIRED" : "RECORDED",
            "expires",
            Instant.ofEpochMilli(row.getLong(2)).toString(),
            "perActivation",
            row.getInt(3),
            "lifetime",
            row.getInt(4),
            "consumed",
            row.getInt(5),
            "exposed",
            row.getInt(6));
      }
    });
  }

  /** Replace a per-run decision only with an active, separately human-approved host scope. */
  public void prepareGranted(
      Scope scope,
      String id,
      String digest,
      String lineage,
      String scopeDigest,
      String validationRun,
      String budget,
      Instant now) {
    admission();
    fencedAttempt(
        id,
        db -> {
          String activation = parent == null ? validationRun : parent.rootId();
          if (parent != null) {
            if (!validationRun.equals(parent.child()) || !budget.equals(validationRun))
              throw refused("Parent reservation mismatch");
            parent.debit(db, id, lineage, scopeDigest);
          }
          var row = owned(db, scope, id);
          GrantBook.pinned(db, id, lineage, activation);
          var g = grant(db, lineage, now).orElseThrow(() -> refused("Grant unavailable"));
          if (!row.digest().equals(digest)
              || !managed(db, id)
              || !g.bindingDigest().equals(scopeDigest)
              || row.deadline() <= now.toEpochMilli())
            throw refused("Grant differs from frozen authority");
          if (row.state() == State.READY
              && lineage.equals(row.grant())
              && activation.equals(row.activation())) return null;
          if (row.state() != State.PREPARED) throw refused("Attempt already decided");
          int prepared =
              update(
                  db,
                  """
                  INSERT INTO delegation_preparations(attempt_id,approval_receipt,budget_receipt,snapshot_id,valid_until)
                  SELECT p.attempt_id,?,?,p.snapshot_id,? FROM delegation_protected_attempts p
                  JOIN delegation_shell_activations a ON a.attempt=p.attempt_id
                  JOIN delegation_grant_requests r ON r.lineage=? AND r.project=? AND r.session=? AND r.principal=?
                  WHERE p.attempt_id=? AND a.run=? AND a.reserved=1 AND a.predecessor IS NULL
                  """,
                  "grant-use-" + id,
                  budget,
                  Math.min(g.expires().toEpochMilli(), row.deadline()),
                  lineage,
                  scope.project(),
                  scope.session(),
                  scope.principal(),
                  id,
                  validationRun);
          requireChanged(prepared);
          requireChanged(
              update(
                  db,
                  "UPDATE delegation_attempts SET grant_lineage=?,activation=?,state='READY' WHERE id=? AND state='PREPARED'",
                  lineage,
                  activation,
                  id));
          return null;
        });
  }

  /** Binds one prepared attempt to a standing authority and an existing host activation. */
  public void useGrant(
      Scope scope, String id, String digest, String lineage, String activation, Instant now) {
    admission();
    requireReference(activation);
    database.transaction(db -> {
      var row = owned(db, scope, id);
      requireAllowed(db, row.exposureScope());
      if (managed(db, id)) throw refused("Protected standing grant needs a managed budget receipt");
      var grant = grant(db, lineage, now).orElseThrow(() -> refused("Standing grant unavailable"));
      if (!row.digest().equals(digest)
          || !row.binding().equals(grant.bindingDigest())
          || row.state() != State.PREPARED
          || row.deadline() <= now.toEpochMilli())
        throw refused("Standing grant does not cover this plan");
      requireChanged(
          update(
              db,
              """
              UPDATE delegation_attempts SET grant_lineage=?,activation=?,state='READY'
              WHERE id=? AND state='PREPARED'
              """,
              lineage,
              activation,
              id));
      return null;
    });
  }

  public void revokeGrant(String lineage) {
    database.transaction(db -> {
      GrantBook.revoke(database, db, lineage, Instant.now());
      int granted = update(db, "UPDATE delegation_grants SET revoked=1 WHERE lineage=?", lineage);
      int pending =
          update(
              db,
              "UPDATE delegation_grant_requests SET boot='revoked',run='revoked' WHERE lineage=?",
              lineage);
      if (granted == 0 && pending == 0) throw refused("No such grant");
      // Direct ledger grants have no Shell application. Preserve their original lease and
      // let the revoked projection refuse use, as before the managed review path.
      if (pending != 0) GrantBook.retirePinned(db, lineage);
      return null;
    });
  }

  public Lease acquire(Scope scope, String id, String worker, Instant now, Duration duration) {
    admission();
    requireReference(worker);
    if (duration.isZero() || duration.isNegative() || duration.compareTo(Duration.ofMinutes(5)) > 0)
      throw new IllegalArgumentException("Invalid lease duration");
    return fencedAttempt(
        id,
        db -> {
          var row = owned(db, scope, id);
          requireAllowed(db, row.exposureScope());
          long until = Math.min(now.plus(duration).toEpochMilli(), row.deadline());
          requireStillGranted(db, row, now);
          if (row.state() != State.READY || until <= now.toEpochMilli())
            throw refused("Attempt is not available");
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_attempts SET state='ACTIVE',epoch=epoch+1,worker=?,lease_until=?
                  WHERE id=? AND state='READY' AND epoch=?
                  """,
                  worker,
                  until,
                  id,
                  row.epoch()));
          return new Lease(scope, id, worker, row.epoch() + 1);
        });
  }

  /** Renews a current lease without letting a fenced worker regain ownership. */
  public void renew(Lease lease, Instant now, Duration duration) {
    if (duration.isZero() || duration.isNegative() || duration.compareTo(Duration.ofMinutes(5)) > 0)
      throw new IllegalArgumentException("Invalid lease duration");
    fencedAttempt(
        lease.attempt(),
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          requireAllowed(db, row.exposureScope());
          if (GrantBook.count(
                  db,
                  "SELECT count(*) FROM delegation_attempts WHERE id=? AND (plan_ref LIKE 'app-v1:source:%' OR plan_ref LIKE 'copilot-v1:source:%')",
                  row.id())
              != 0) throw refused("Single turn cannot renew its lease");
          if (!current(row, lease, now)) throw refused("Lease is not current");
          requireStillGranted(db, row, now);
          long until = Math.min(now.plus(duration).toEpochMilli(), row.deadline());
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_attempts SET lease_until=max(lease_until,?)
                  WHERE id=? AND epoch=? AND worker=? AND state='ACTIVE'
                  """,
                  until,
                  row.id(),
                  lease.epoch(),
                  lease.worker()));
          return null;
        });
  }

  /**
   * Orders durable claim and asynchronous transport handoff against the same writer as stop and
   * deny. The supplier must start an asynchronous request without waiting for its response.
   */
  public <T> Dispatch<T> handoff(
      Lease lease,
      int ordinal,
      String payloadDigest,
      java.time.Clock clock,
      Runnable checkCurrentPolicy,
      java.util.function.Supplier<T> startTransport) {
    admission();
    return startFence(() -> {
      checkCurrentPolicy.run();
      var operation = claimHeld(lease, ordinal, payloadDigest, clock.instant());
      // The SQLite commit may have crossed the deadline. Preserve its intent without sending.
      checkCurrentPolicy.run();
      database.read(db -> {
        var row = owned(db, lease.scope(), lease.attempt());
        var now = clock.instant();
        GrantReservations.enforce(database, db, row.exposureScope(), row.id(), true);
        requireAllowed(db, row.exposureScope());
        requireStillGranted(db, row, now);
        requireManagedReceipts(db, row, now);
        try (var sql =
                statement(
                    db,
                    """
                    SELECT installation FROM delegation_verified_plan_routes v
                    JOIN delegation_shell_activations s ON s.attempt=? AND s.boot=v.boot
                    WHERE v.scope=? AND v.enabled=1
                    """,
                    row.id(),
                    row.exposureScope());
            var route = sql.executeQuery()) {
          if (route.next())
            new PlanRouteWitness(database.planWitnessDirectory(), row.exposureScope())
                .issue(route.getString(1), operation.id());
          else if (existsShellActivation(db, row.id()))
            throw refused("The activation belongs to a different installation or boot");
        }
        if (!current(row, lease, clock.instant()))
          throw refused("Lease expired at transport handoff");
        return null;
      });
      if (parent != null) {
        parent.beforeHandoff();
        if (parent.subject().startsWith("review/v1/"))
          database.transaction(c -> {
            parent.check(c, lease.attempt());
            ReviewEvidence.requireIssued(database, c, lease.attempt(), operation.id());
            return null;
          });
      }
      return new Dispatch<>(operation, startTransport.get());
    });
  }

  /** Keep subsequent process RPC handoffs under the same parent stop fence as launch. */
  public void withCopilotParent(Lease lease, Runnable issue) {
    if (parent == null) issue.run();
    else
      parent.fenced(() -> {
        database.transaction(c -> {
          parent.check(c, lease.attempt());
          return null;
        });
        // Startup may have taken time. Recheck the original installation and issue mark
        // while this parent still owns the handoff, before create or send.
        requireCopilotIssue(
            lease.scope(),
            lease.attempt(),
            copilotSession(lease.scope(), lease.attempt()).get("operation"));
        issue.run();
        return null;
      });
  }

  /** A dependent SDK response must extend the same independently checked state history. */
  public void recordCopilot(
      Lease lease, String instance, Long subtotal, StorageDatabase.Work<Void> update) {
    if (disclosure == null) {
      database.transaction(c -> {
        requireObservationOwner(c, lease, instance);
        return update.run(c);
      });
      return;
    }
    hostTransition(
        lease.attempt(),
        new HostState.Observation(subtotal),
        c -> {
          requireObservationOwner(c, lease, instance);
          return update.run(c);
        });
  }

  /** Already acquired SDK callback crossed teardown. Preserve adoption, fence further issue. */
  public void quarantineCopilotCallback(Lease lease, String instance, String kind, String event) {
    recordCopilot(
        lease,
        instance,
        null,
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_copilot_sessions SET usage_samples=json_set(COALESCE(usage_samples,'{}'),
                    '$.afterClose',json_object('type',?,'event',?))
                  WHERE instance=? AND operation IN (SELECT id FROM delegation_operations WHERE attempt_id=? AND epoch=?)
                  """,
                  kind,
                  event,
                  instance,
                  lease.attempt(),
                  lease.epoch()));
          requireChanged(
              update(
                  db,
                  "UPDATE delegation_exposure SET denied=1 WHERE scope=?",
                  row.exposureScope()));
          if (row.state() == State.ACTIVE) fence(db, row, State.UNKNOWN);
          return null;
        });
  }

  public java.util.Map<String, String> cliProcess(Scope scope, String attempt) {
    return database.read(db -> {
      var id = owned(db, scope, attempt).id();
      var codex = CodexCliJournal.read(db, id);
      return codex.isEmpty() ? ClaudeCodeJournal.read(db, id) : codex;
    });
  }

  /** Positive proof for the exact operation, including a missing independent-side marker. */
  public void requireCopilotIssue(Scope scope, String attempt, String operation) {
    database.read(c -> {
      var row = owned(c, scope, attempt);
      try (var query =
              statement(
                  c,
                  """
                  SELECT v.installation FROM delegation_verified_plan_routes v
                  JOIN delegation_shell_activations s ON s.boot=v.boot
                  JOIN delegation_operations o ON o.attempt_id=s.attempt
                  JOIN delegation_copilot_sessions cs ON cs.operation=o.id
                  WHERE v.scope=? AND s.attempt=? AND o.id=? AND v.enabled=1
                  """,
                  row.exposureScope(),
                  attempt,
                  operation);
          var result = query.executeQuery()) {
        if (!result.next()) throw refused("Missing originating issue");
        var witness = new PlanRouteWitness(database.planWitnessDirectory(), row.exposureScope());
        witness.requireManaged(result.getString(1));
        witness.requireIssued(operation);
      }
      return null;
    });
  }

  /** A completed manual turn must still own its consumed approval and single-call reservation. */
  public void requireManualCopilotAccounting(Scope scope, String attempt) {
    database.read(c -> {
      var row = owned(c, scope, attempt);
      requireAllowed(c, row.exposureScope());
      try (var query =
              statement(
                  c,
                  """
                  SELECT 1 FROM delegation_attempts a
                  JOIN delegation_shell_activations s ON s.attempt=a.id AND s.reserved=1 AND s.call_slots=1
                  JOIN delegation_preparations p ON p.attempt_id=a.id
                    AND p.approval_receipt=a.approval AND p.budget_receipt=s.run
                  WHERE a.id=? AND a.state='COMPLETE' AND a.approval_consumed=1
                  """,
                  row.id());
          var result = query.executeQuery()) {
        if (!result.next()) throw refused("Missing manual Copilot accounting");
      }
      return null;
    });
  }

  public java.util.Map<String, String> copilotSession(Scope scope, String attempt) {
    return database.read(db -> {
      var row = owned(db, scope, attempt);
      try (var q =
          db.prepareStatement(
              """
              SELECT s.*, CASE WHEN json_valid(s.usage_samples) THEN json_type(s.usage_samples,'$.afterClose') END AS after_close
              FROM delegation_copilot_sessions s JOIN delegation_operations o ON s.operation=o.id
              WHERE o.attempt_id=?
              """)) {
        q.setString(1, row.id());
        try (var r = q.executeQuery()) {
          if (!r.next()) return java.util.Map.of();
          var fields = new java.util.LinkedHashMap<String, String>();
          if (row.state() == State.ACTIVE)
            fields.put("hostDeadline", Instant.ofEpochMilli(row.leaseUntil()).toString());
          fields.put("backend", "copilot");
          if (r.getString("after_close") != null) fields.put("observationAfterClose", "true");
          for (var field :
              java.util.List.of(
                  "operation",
                  "instance",
                  "session",
                  "client_turn",
                  "stage",
                  "message",
                  "turn",
                  "final_message",
                  "usage_samples",
                  "idle_event",
                  "abort_accepted",
                  "observed_tokens",
                  "abort_requested")) {
            var value = r.getString(field);
            if (value != null) fields.put(field, value);
          }
          return java.util.Map.copyOf(fields);
        }
      }
    });
  }

  public java.util.Map<String, String> hostStatus(Scope scope, String id) {
    return database.read(c -> {
      owned(c, scope, id);
      return HostReceipts.status(database, c, id);
    });
  }

  public record AppSession(
      String operation,
      String instance,
      String stage,
      String thread,
      String turn,
      boolean interruptRequested,
      Integer observedTokens,
      String terminalStatus,
      String finalItem,
      Instant hostDeadline) {}

  public java.util.Optional<AppSession> appSession(Scope scope, String attempt) {
    return database.read(db -> {
      var row = owned(db, scope, attempt);
      try (var query =
              statement(
                  db,
                  """
                  SELECT s.operation,s.instance,s.stage,s.thread,s.turn,s.interrupt_requested,s.observed_tokens,s.terminal_status,s.final_item
                  FROM delegation_app_sessions s JOIN delegation_operations o ON o.id=s.operation
                  WHERE o.attempt_id=?
                  """,
                  row.id());
          var result = query.executeQuery()) {
        if (!result.next()) return java.util.Optional.empty();
        return java.util.Optional.of(
            new AppSession(
                result.getString(1),
                result.getString(2),
                result.getString(3),
                result.getString(4),
                result.getString(5),
                result.getBoolean(6),
                result.getObject(7) == null ? null : result.getInt(7),
                result.getString(8),
                result.getString(9),
                row.state() == State.ACTIVE ? Instant.ofEpochMilli(row.leaseUntil()) : null));
      }
    });
  }

  /**
   * Commit the intent before sending each state-changing RPC. The approval lock covers the send
   * only.
   */
  public void appHandoff(
      Lease lease,
      String instance,
      String method,
      java.time.Clock clock,
      java.util.function.Consumer<Runnable> approvalFence,
      Runnable submit) {
    admission();
    database.withWriterLock(() -> {
      approvalFence.accept(() -> {
        requireLiveLease(lease, clock.instant());
        hostTransition(
            lease.attempt(),
            db -> {
              var row = owned(db, lease.scope(), lease.attempt());
              requireObservationOwner(db, lease, instance);
              if (!current(row, lease, clock.instant()))
                throw refused("App Server has no current lease");
              var ops = operations(db, row.id());
              if (ops.size() != 1 || ops.getFirst().terminal())
                throw refused("Missing active operation");
              var op = ops.getFirst().id();
              switch (method) {
                case "launch" ->
                    requireChanged(
                        update(
                            db,
                            "INSERT INTO delegation_app_sessions(operation,instance,stage) SELECT ?,?,'LAUNCH' FROM delegation_attempts WHERE id=? AND plan_ref LIKE 'app-v1:%'",
                            op,
                            instance,
                            row.id()));
                case "thread/start", "turn/start" -> {
                  boolean thread = "thread/start".equals(method);
                  requireChanged(
                      update(
                          db,
                          "UPDATE delegation_app_sessions SET stage=? WHERE operation=? AND instance=? AND stage=?",
                          thread ? "THREAD_INTENT" : "TURN_INTENT",
                          op,
                          instance,
                          thread ? "LAUNCH" : "THREAD"));
                }
                default -> throw refused("Unsupported App Server handoff");
              }
              return null;
            });
        if (disclosure != null)
          database.read(c -> {
            var row = owned(c, lease.scope(), lease.attempt());
            HostReceipts.requireScope(database, c, row.exposureScope());
            return null;
          });
        requireLiveLease(lease, clock.instant());
        submit.run();
      });
      return null;
    });
  }

  /** Observations may arrive after a stop. They cannot change an attempt's lease or adoption. */
  private void requireObservationOwner(Connection c, Lease lease, String instance)
      throws SQLException {
    if ((disclosure != null || HostReceipts.source(c, lease.attempt()))
        && (disclosure == null || !disclosure.owns(lease, instance)))
      throw refused("Missing source ownership");
  }

  public void appReceipt(Lease lease, String instance, String method, String id) {
    if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}")) throw refused("Invalid runtime ID");
    hostTransition(
        lease.attempt(),
        "turn/interrupt".equals(method) ? new HostState.Observation(null) : null,
        db -> {
          owned(db, lease.scope(), lease.attempt());
          requireObservationOwner(db, lease, instance);
          final String owner =
              " AND instance=? AND operation IN (SELECT id FROM delegation_operations WHERE attempt_id=? AND epoch=?)";
          int changed =
              switch (method) {
                case "thread/start" ->
                    update(
                        db,
                        "UPDATE delegation_app_sessions SET stage='THREAD',thread=? WHERE stage='THREAD_INTENT'"
                            + owner,
                        id,
                        instance,
                        lease.attempt(),
                        lease.epoch());
                case "turn/start" ->
                    update(
                        db,
                        "UPDATE delegation_app_sessions SET stage='TURN',turn=? WHERE stage='TURN_INTENT'"
                            + owner,
                        id,
                        instance,
                        lease.attempt(),
                        lease.epoch());
                case "turn/interrupt" ->
                    update(
                        db,
                        "UPDATE delegation_app_sessions SET interrupt_requested=1 WHERE stage='TURN' AND interrupt_requested=0 AND turn=?"
                            + owner,
                        id,
                        instance,
                        lease.attempt(),
                        lease.epoch());
                default -> throw refused("Unsupported receipt");
              };
          requireChanged(changed);
          return null;
        });
  }

  /** Partial usage and runtime status are observations, independent of liability and adoption. */
  public void appObservation(
      Lease lease, String instance, Integer tokens, String terminal, String item) {
    if (tokens != null && tokens < 0
        || terminal != null
            && !java.util.Set.of("completed", "interrupted", "failed").contains(terminal)
        || item != null && !item.matches("[A-Za-z0-9_-]{1,128}"))
      throw refused("Invalid runtime observation");
    hostTransition(
        lease.attempt(),
        new HostState.Observation(tokens == null ? null : tokens.longValue()),
        db -> {
          owned(db, lease.scope(), lease.attempt());
          requireObservationOwner(db, lease, instance);
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_app_sessions SET
                    observed_tokens=CASE WHEN ? IS NULL THEN observed_tokens ELSE MAX(COALESCE(observed_tokens,0),?) END,
                    terminal_status=COALESCE(terminal_status,?), final_item=COALESCE(final_item,?)
                  WHERE instance=? AND stage='TURN' AND (terminal_status IS NULL OR ? IS NULL OR terminal_status=?)
                    AND (final_item IS NULL OR ? IS NULL OR final_item=?)
                    AND operation IN (SELECT id FROM delegation_operations WHERE attempt_id=? AND epoch=?)
                  """,
                  tokens,
                  tokens,
                  terminal,
                  item,
                  instance,
                  terminal,
                  terminal,
                  item,
                  item,
                  lease.attempt(),
                  lease.epoch()));
          return null;
        });
  }

  /** Applies the single-operation adapter's pinned registration and model before handoff. */
  public <T> Dispatch<T> handoffFixedInference(
      Lease lease,
      String registration,
      String model,
      String payloadDigest,
      java.time.Clock clock,
      Runnable recheck,
      java.util.function.Supplier<T> startTransport) {
    return handoff(
        lease,
        1,
        payloadDigest,
        clock,
        () -> {
          database.read(db -> {
            var row = owned(db, lease.scope(), lease.attempt());
            if (!row.registration().equals(registration)
                || !row.model().equals(model)
                || payloads(row).size() != 1)
              throw refused("Inference binding differs from the fixed plan");
            return null;
          });
          recheck.run();
        },
        startTransport);
  }

  /** Bind a derived payload before the only claim that can send it. */
  public void stageReview(
      Lease lease,
      int ordinal,
      int group,
      boolean repair,
      String slot,
      String payload,
      ProtectedDelegationSnapshots.Ref material,
      Instant now) {
    requireDigest(payload);
    fencedAttempt(
        lease.attempt(),
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          var slots = payloads(row);
          var history = operations(db, row.id());
          if (!managed(db, row.id())
              || !current(row, lease, now)
              || ordinal != history.size() + 1
              || ordinal > slots.size()
              || !slots.get(ordinal - 1).equals(slot))
            throw refused("Review step is outside its approved slots");
          requireManagedReceipts(db, row, now);
          requireChanged(
              update(
                  db,
                  """
                  INSERT INTO delegation_review_steps(attempt,ordinal,cohort,kind,digest,source)
                  SELECT ?,?,?,?,?,s.id FROM delegation_snapshots s
                  JOIN delegation_shell_activations a ON a.attempt=? AND a.reserved=1
                  WHERE s.id=? AND s.digest=? AND s.project=? AND s.session=? AND s.principal=?
                  """,
                  row.id(),
                  ordinal,
                  group,
                  repair ? "REPAIR" : "REVIEW",
                  payload,
                  row.id(),
                  material.id(),
                  material.sha256(),
                  lease.scope().project(),
                  lease.scope().session(),
                  lease.scope().principal()));
          return null;
        });
  }

  public void rejectReview(Lease lease, String operation, Instant now) {
    database.transaction(db -> {
      var row = owned(db, lease.scope(), lease.attempt());
      if (!current(row, lease, now)) throw refused("Fenced review");
      requireChanged(
          update(
              db,
              """
              UPDATE delegation_review_steps SET rejected=1 WHERE attempt=? AND ordinal=(
                SELECT ordinal FROM delegation_operations WHERE id=? AND attempt_id=? AND epoch=?
                AND state='TERMINAL' AND validated_ref IS NULL)
              """,
              row.id(),
              operation,
              row.id(),
              lease.epoch()));
      return null;
    });
  }

  public void finishReview(
      Lease lease, int groups, java.time.Clock clock, java.util.function.Consumer<Runnable> fence) {
    startFence(() -> {
      fence.accept(() -> finishReview(lease, groups, clock.instant()));
      return null;
    });
  }

  private void finishReview(Lease lease, int groups, Instant now) {
    attemptHeld(
        lease.attempt(),
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          if (!current(row, lease, now)) throw refused("Fenced review");
          GrantReservations.enforce(database, db, row.exposureScope(), row.id(), true);
          requireAllowed(db, row.exposureScope());
          requireStillGranted(db, row, now);
          requireManagedReceipts(db, row, now);
          try (var sql =
                  statement(
                      db,
                      """
                      SELECT COUNT(DISTINCT s.cohort),MAX(s.cohort),COUNT(*)
                      FROM delegation_review_steps s JOIN delegation_operations o
                      ON o.attempt_id=s.attempt AND o.ordinal=s.ordinal
                      WHERE s.attempt=? AND o.validated_ref IS NOT NULL
                      """,
                      row.id());
              var result = sql.executeQuery()) {
            if (groups < 1
                || !result.next()
                || result.getInt(1) != groups
                || result.getInt(2) != groups
                || result.getInt(3) != groups) throw refused("Missing validated review group");
          }
          fence(db, row, State.COMPLETE);
          if (GrantBook.limit(db, row.exposureScope()) > 0)
            GrantBook.append(
                database,
                db,
                row.exposureScope(),
                row.grant(),
                "finish",
                "writer",
                row.id(),
                now,
                Integer.toString(groups));
          return null;
        });
  }

  private static boolean staged(Connection db, String attempt) throws SQLException {
    try (var sql =
            statement(
                db, "SELECT 1 FROM delegation_review_steps WHERE attempt=? LIMIT 1", attempt);
        var rows = sql.executeQuery()) {
      return rows.next();
    }
  }

  private static boolean matchesStep(Connection db, String attempt, int ordinal, String digest)
      throws SQLException {
    try (var sql =
            statement(
                db,
                """
                SELECT 1 FROM delegation_review_steps s WHERE s.attempt=? AND s.ordinal=? AND s.digest=?
                AND (s.kind='REVIEW' OR EXISTS(SELECT 1 FROM delegation_review_steps p
                    WHERE p.attempt=s.attempt AND p.ordinal=s.ordinal-1 AND p.rejected=1 AND p.cohort=s.cohort))
                AND NOT EXISTS(SELECT 1 FROM delegation_operations o
                    LEFT JOIN delegation_review_steps p ON p.attempt=o.attempt_id AND p.ordinal=o.ordinal
                    WHERE o.attempt_id=s.attempt AND (o.state<>'TERMINAL' OR (o.validated_ref IS NULL AND p.rejected<>1)))
                """,
                attempt,
                ordinal,
                digest);
        var rows = sql.executeQuery()) {
      return rows.next();
    }
  }

  /** Records possible transmission, approval consumption and exposure in the same commit. */
  public Operation claim(Lease lease, int ordinal, String payloadDigest, Instant now) {
    admission();
    return parent == null
        ? claimHeld(lease, ordinal, payloadDigest, now)
        : parent.fenced(() -> claimHeld(lease, ordinal, payloadDigest, now));
  }

  private Operation claimHeld(Lease lease, int ordinal, String payloadDigest, Instant now) {
    requireDigest(payloadDigest);
    return attemptHeld(
        lease.attempt(),
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          if (!current(row, lease, now) || (row.approval() == null && row.grant() == null))
            throw refused("Lease or approval is not current");
          GrantReservations.enforce(database, db, row.exposureScope(), row.id(), true);
          requireStillGranted(db, row, now);
          int cap = requireAllowed(db, row.exposureScope());
          requireManagedReceipts(db, row, now);
          boolean source =
              GrantBook.count(
                      db,
                      "SELECT count(*) FROM delegation_attempts WHERE id=? AND (plan_ref LIKE 'app-v1:source:%' OR plan_ref LIKE 'copilot-v1:source:%')",
                      row.id())
                  == 1;
          if (source != (disclosure != null)) throw refused("Disclosure owner required");
          if (HostDisclosure.dedicated(db, row.exposureScope())) {
            if (!source || ordinal != 1) throw refused("Dedicated route");
            HostDisclosure.capacity(db, row.exposureScope(), false);
            HostReceipts.requireScope(database, db, row.exposureScope());
            disclosure.verify(db, "RESERVED");
            cap = 1;
          } else if (source) throw refused("Response exposure unavailable");
          var allowed = payloads(row);
          var operations = operations(db, row.id());
          if (ordinal <= 0
              || ordinal > allowed.size()
              || ordinal != operations.size() + 1
              || (staged(db, row.id())
                  ? !matchesStep(db, row.id(), ordinal, payloadDigest)
                  : !payloadDigest.equals(allowed.get(ordinal - 1))
                      || operations.stream().anyMatch(previous -> previous.validatedRef() == null)))
            throw refused("Operation is out of sequence or differs from the fixed plan");
          try (var sql =
                  statement(
                      db,
                      """
                      SELECT count(*) - CASE WHEN EXISTS (
                        SELECT 1 FROM delegation_shell_activations s
                        JOIN delegation_attempts old ON old.id=s.predecessor
                        JOIN delegation_operations p ON p.attempt_id=old.id
                        WHERE s.attempt=? AND s.reserved=1 AND old.project=? AND old.session=?
                        AND old.principal=? AND old.exposure_scope=? AND old.state='UNKNOWN' AND p.state='POSSIBLE'
                      ) THEN 1 ELSE 0 END
                      FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                      WHERE a.exposure_scope=? AND o.state='POSSIBLE'
                      """,
                      row.id(),
                      lease.scope().project(),
                      lease.scope().session(),
                      lease.scope().principal(),
                      row.exposureScope(),
                      row.exposureScope());
              var result = sql.executeQuery()) {
            if (!result.next() || result.getInt(1) >= cap)
              throw refused("External exposure exhausted");
          }
          try (var actions =
                  statement(
                      db,
                      """
                      SELECT d.id,d.kind,d.amount,d.until_ms,d.child FROM delegation_shell_activations s
                      JOIN delegation_budget_actions d ON d.attempt=s.predecessor
                      WHERE s.attempt=? AND d.kind IN ('add-budget','add-parallel') AND d.applied=1
                      """,
                      row.id());
              var extras = actions.executeQuery()) {
            while (extras.next()) {
              if (extras.getLong(4) <= now.toEpochMilli()
                  || extras.getString(5) != null && !row.id().equals(extras.getString(5))
                  || "add-budget".equals(extras.getString(2)) && ordinal > extras.getInt(3))
                throw refused("Independent allowance expired or exhausted");
              if (extras.getString(5) == null)
                requireChanged(
                    update(
                        db,
                        "UPDATE delegation_budget_actions SET child=? WHERE id=? AND child IS NULL",
                        row.id(),
                        extras.getString(1)));
            }
          }
          if (row.grant() != null) {
            var grant =
                grant(db, row.grant(), now)
                    .orElseThrow(() -> refused("Standing grant unavailable"));
            if (operations.isEmpty()) debitGrant(db, row, grant);
          }
          var id = UUID.randomUUID().toString();
          if (GrantBook.limit(db, row.exposureScope()) > 0)
            GrantBook.stage(
                db, row.exposureScope(), row.grant(), "claim", "writer", id, now, row.id());
          requireChanged(
              update(
                  db,
                  """
                  INSERT INTO delegation_operations(id,attempt_id,ordinal,epoch,payload_digest,intent_at,state)
                  VALUES(?,?,?,?,?,?,'POSSIBLE')
                  """,
                  id,
                  row.id(),
                  ordinal,
                  lease.epoch(),
                  payloadDigest,
                  now.toEpochMilli()));
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_attempts SET approval_consumed=1
                  WHERE id=? AND epoch=? AND worker=? AND lease_until>? AND state='ACTIVE'
                  """,
                  row.id(),
                  lease.epoch(),
                  lease.worker(),
                  now.toEpochMilli()));
          if (GrantBook.limit(db, row.exposureScope()) > 0)
            GrantBook.seal(database, db, row.exposureScope());
          return new Operation(id, ordinal, false, null, null, null);
        });
  }

  /**
   * Stores independently established terminal evidence. Adoption is a separate guarded update after
   * the host validates the result.
   */
  public boolean observeTerminal(
      Lease lease, String operation, String resultRef, Long tokens, Instant now) {
    requireReference(resultRef);
    if (tokens != null && tokens < 0) throw new IllegalArgumentException("Negative usage");
    return hostTransition(
        lease.attempt(),
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          if (disclosure != null || HostReceipts.source(db, row.id())) {
            if (disclosure == null) throw refused("Response evidence requires original channel");
            disclosure.requireEffect(lease, operation);
            HostReceipts.requireScope(database, db, row.exposureScope());
          }
          var existing =
              operations(db, row.id()).stream()
                  .filter(op -> op.id().equals(operation))
                  .findFirst()
                  .orElseThrow(() -> refused("Operation unavailable"));
          boolean journal =
              GrantBook.limit(db, row.exposureScope()) > 0
                  && GrantBook.intact(database, db, row.exposureScope());
          if (existing.terminal()) {
            if (!resultRef.equals(existing.resultRef())
                || (tokens != null
                    && existing.observedTokens() != null
                    && !tokens.equals(existing.observedTokens())))
              throw refused("Terminal evidence differs");
            if (tokens != null && existing.observedTokens() == null) {
              requireChanged(
                  update(
                      db,
                      """
                      UPDATE delegation_operations SET observed_tokens=?
                      WHERE id=? AND attempt_id=? AND epoch=? AND observed_tokens IS NULL
                      """,
                      tokens,
                      operation,
                      row.id(),
                      lease.epoch()));
              if (journal)
                GrantBook.safetyEvent(
                    database,
                    db,
                    row.exposureScope(),
                    row.grant(),
                    "usage",
                    operation,
                    now,
                    row.id());
            }
            return false;
          }
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_operations SET state='TERMINAL',result_ref=?,observed_tokens=?
                  WHERE id=? AND attempt_id=? AND epoch=? AND state='POSSIBLE'
                  """,
                  resultRef,
                  tokens,
                  operation,
                  row.id(),
                  lease.epoch()));
          if (journal)
            GrantBook.safetyEvent(
                database,
                db,
                row.exposureScope(),
                row.grant(),
                "terminal",
                operation,
                now,
                row.id());
          if (!current(row, lease, now) || exposureLimit(db, row.exposureScope()) == 0) {
            if (row.state() == State.ACTIVE) fence(db, row, State.UNKNOWN);
            return false;
          }
          return true;
        });
  }

  public void requireLiveLease(Lease lease, Instant now) {
    admission();
    database.read(db -> {
      var row = owned(db, lease.scope(), lease.attempt());
      if (!current(row, lease, now)) throw refused("Lease expired before transport or adoption");
      GrantReservations.enforce(database, db, row.exposureScope(), row.id(), true);
      requireAllowed(db, row.exposureScope());
      requireStillGranted(db, row, now);
      requireManagedReceipts(db, row, now);
      return null;
    });
  }

  /** Uses the same lock order as dispatch when checking approval before adoption. */
  public void adoptProtected(
      Lease lease,
      String operation,
      String validationRef,
      java.time.Clock clock,
      java.util.function.Consumer<Runnable> approvalFence) {
    startFence(() -> {
      approvalFence.accept(
          () -> adoptValidated(lease, operation, validationRef, clock.instant(), true));
      return null;
    });
  }

  /** Records a validated result under current ownership before it may be returned to the caller. */
  public void adoptValidated(Lease lease, String operation, String validationRef, Instant now) {
    adoptValidated(lease, operation, validationRef, now, false);
  }

  private void adoptValidated(
      Lease lease, String operation, String validationRef, Instant now, boolean protectedPath) {
    requireReference(validationRef);
    attemptHeld(
        lease.attempt(),
        db -> {
          var row = owned(db, lease.scope(), lease.attempt());
          requireAllowed(db, row.exposureScope());
          GrantReservations.enforce(database, db, row.exposureScope(), row.id(), true);
          if (managed(db, row.id()) != protectedPath) throw refused("Wrong result adoption path");
          if (!current(row, lease, now)) throw refused("Attempt is fenced");
          if (disclosure != null) HostReceipts.requireScope(database, db, row.exposureScope());
          requireStillGranted(db, row, now);
          requireManagedReceipts(db, row, now);
          requireChanged(
              update(
                  db,
                  """
                  UPDATE delegation_operations SET validated_ref=?
                  WHERE id=? AND attempt_id=? AND epoch=? AND state='TERMINAL' AND validated_ref IS NULL
                  """,
                  validationRef,
                  operation,
                  row.id(),
                  lease.epoch()));
          var history = operations(db, row.id());
          boolean source =
              GrantBook.count(
                      db,
                      "SELECT count(*) FROM delegation_attempts WHERE id=? AND (plan_ref LIKE 'app-v1:source:%' OR plan_ref LIKE 'copilot-v1:source:%')",
                      row.id())
                  == 1;
          if (source != (disclosure != null)) throw refused("Disclosure owner required");
          if (disclosure != null) {
            disclosure.adopt(db, operation);
            fence(db, row, State.COMPLETE);
          } else if (history.size() == payloads(row).size() && !staged(db, row.id()))
            fence(db, row, State.COMPLETE);
          if (GrantBook.limit(db, row.exposureScope()) > 0)
            GrantBook.append(
                database,
                db,
                row.exposureScope(),
                row.grant(),
                "adopt",
                "writer",
                operation,
                now,
                validationRef);
          return null;
        });
  }

  /** Permanently fences an owned protected attempt before proving that no request was claimed. */
  @Override
  public void closeUnissued(
      String project, String session, String principal, String id, String digest) {
    var scope = new Scope(project, session, principal);
    database.transaction(
        HostState.transition(
            database,
            id,
            null,
            true,
            false,
            null,
            db -> {
              var row = owned(db, scope, id);
              if (!row.digest().equals(digest)
                  || !managed(db, id)
                  || !operations(db, id).isEmpty()
                  || row.state() == State.UNKNOWN
                  || row.state() == State.COMPLETE)
                throw refused("Cannot prove that this attempt was never issued");
              if (row.state() != State.STOPPED) fence(db, row, State.STOPPED);
              return null;
            }));
  }

  public void stop(Scope scope, String id) {
    stop(scope, id, null);
  }

  void stop(Scope scope, String id, ParentBoot recovering) {
    database.transaction(
        HostState.transition(
            database,
            id,
            recovering,
            true,
            false,
            null,
            db -> {
              var row = owned(db, scope, id);
              if (row.state() == State.PREPARED
                  || row.state() == State.READY
                  || row.state() == State.ACTIVE)
                fence(db, row, hasPossible(db, id) ? State.UNKNOWN : State.STOPPED);
              return null;
            }));
  }

  public void recoverExpired(Scope scope, String id, Instant now) {
    database.transaction(
        HostState.transition(
            database,
            id,
            null,
            true,
            false,
            null,
            db -> {
              var row = owned(db, scope, id);
              if (row.state() == State.ACTIVE && row.leaseUntil() <= now.toEpochMilli()) {
                boolean unresolved =
                    operations(db, id).stream().anyMatch(op -> op.validatedRef() == null);
                State recovered =
                    unresolved
                        ? State.UNKNOWN
                        : row.deadline() <= now.toEpochMilli() ? State.STOPPED : State.READY;
                fence(db, row, recovered);
              }
              return null;
            }));
  }

  public void denyExposureScope(String scope) {
    database.transaction(db -> {
      boolean journal = GrantBook.limit(db, scope) > 0 && GrantBook.intact(database, db, scope);
      requireChanged(update(db, "UPDATE delegation_exposure SET denied=1 WHERE scope=?", scope));
      if (journal)
        GrantBook.safetyEvent(database, db, scope, null, "deny", scope, Instant.now(), "{}");
      return null;
    });
  }

  private static boolean existsShellActivation(Connection db, String id) throws SQLException {
    try (var sql = statement(db, "SELECT 1 FROM delegation_shell_activations WHERE attempt=?", id);
        var rows = sql.executeQuery()) {
      return rows.next();
    }
  }

  private static boolean current(Row row, Lease lease, Instant now) {
    return row.state() == State.ACTIVE
        && row.epoch() == lease.epoch()
        && lease.worker().equals(row.worker())
        && row.leaseUntil() > now.toEpochMilli()
        && row.deadline() > now.toEpochMilli();
  }

  private static int requireAllowed(Connection db, String scope) throws SQLException {
    int limit = exposureLimit(db, scope);
    if (limit == 0) throw refused("Exposure scope is denied or absent");
    return limit;
  }

  private static int exposureLimit(Connection db, String scope) throws SQLException {
    try (var sql =
            statement(
                db,
                "SELECT max_active FROM delegation_exposure WHERE scope=? AND denied=0",
                scope);
        var rows = sql.executeQuery()) {
      return rows.next() ? rows.getInt(1) : 0;
    }
  }

  private static boolean hasPossible(Connection db, String id) throws SQLException {
    try (var sql =
            statement(
                db,
                "SELECT 1 FROM delegation_operations WHERE attempt_id=? AND state='POSSIBLE' LIMIT 1",
                id);
        var rows = sql.executeQuery()) {
      return rows.next();
    }
  }

  private void fence(Connection db, Row row, State next) throws SQLException, java.io.IOException {
    boolean journal =
        (next == State.UNKNOWN || next == State.STOPPED)
            && GrantBook.limit(db, row.exposureScope()) > 0
            && GrantBook.intact(database, db, row.exposureScope());
    requireChanged(
        update(
            db,
            """
            UPDATE delegation_attempts SET state=?,epoch=epoch+1,worker=NULL,lease_until=NULL
            WHERE id=? AND epoch=? AND state=?
            """,
            next.name(),
            row.id(),
            row.epoch(),
            row.state().name()));
    if (journal)
      GrantBook.safetyEvent(
          database,
          db,
          row.exposureScope(),
          row.grant(),
          "fence",
          row.id(),
          Instant.now(),
          next.name());
  }

  private static Row owned(Connection db, Scope scope, String id) throws SQLException {
    return find(db, scope, "id", id).orElseThrow(() -> refused("Attempt unavailable"));
  }

  private static Optional<Row> find(Connection db, Scope scope, String key, String value)
      throws SQLException {
    try (var sql =
            key.equals("id")
                ? statement(
                    db,
                    """
                    SELECT id,digest,state,epoch,worker,lease_until,deadline,exposure_scope,approval,payload_digests,
                      binding_digest,grant_lineage,activation,registration,model
                    FROM delegation_attempts WHERE project=? AND session=? AND principal=? AND id=?
                    """,
                    scope.project(),
                    scope.session(),
                    scope.principal(),
                    value)
                : statement(
                    db,
                    """
                    SELECT id,digest,state,epoch,worker,lease_until,deadline,exposure_scope,approval,payload_digests,
                      binding_digest,grant_lineage,activation,registration,model
                    FROM delegation_attempts WHERE project=? AND session=? AND principal=? AND admission=?
                    """,
                    scope.project(),
                    scope.session(),
                    scope.principal(),
                    value);
        var rows = sql.executeQuery()) {
      if (!rows.next()) return Optional.empty();
      return Optional.of(
          new Row(
              rows.getString(1),
              rows.getString(2),
              State.valueOf(rows.getString(3)),
              rows.getLong(4),
              rows.getString(5),
              rows.getLong(6),
              rows.getLong(7),
              rows.getString(8),
              rows.getString(9),
              rows.getString(10),
              rows.getString(11),
              rows.getString(12),
              rows.getString(13),
              rows.getString(14),
              rows.getString(15)));
    }
  }

  private static void recordDecision(Connection db, String decision, String target, String kind)
      throws SQLException {
    requireChanged(
        update(
            db,
            """
            INSERT INTO delegation_decisions(decision,target,kind) VALUES(?,?,?)
            ON CONFLICT DO NOTHING
            """,
            decision,
            target,
            kind));
  }

  private static Optional<StandingGrant> grant(Connection db, String lineage, Instant now)
      throws SQLException {
    try (var sql =
            statement(
                db,
                """
                SELECT binding_digest,decision,per_activation,lifetime,expires,revoked
                FROM delegation_grants WHERE lineage=?
                """,
                lineage);
        var rows = sql.executeQuery()) {
      if (!rows.next()) return Optional.empty();
      var expiry = Instant.ofEpochMilli(rows.getLong(5));
      if (now != null
          && (!GrantBook.active(db, lineage) || rows.getBoolean(6) || !now.isBefore(expiry)))
        return Optional.empty();
      return Optional.of(
          new StandingGrant(
              lineage,
              rows.getString(1),
              rows.getString(2),
              rows.getInt(3),
              rows.getInt(4),
              expiry));
    }
  }

  private static void requireStillGranted(Connection db, Row row, Instant now) throws SQLException {
    if (row.grant() != null) GrantBook.pinned(db, row.id(), row.grant(), row.activation());
    if (row.grant() != null && grant(db, row.grant(), now).isEmpty())
      throw refused("Standing grant unavailable");
  }

  private static void debitGrant(Connection db, Row row, StandingGrant grant) throws SQLException {
    try (var sql =
            statement(
                db,
                """
                SELECT count(*),count(CASE WHEN activation=? THEN 1 END)
                FROM delegation_grant_debits WHERE lineage=?
                """,
                row.activation(),
                grant.lineage());
        var rows = sql.executeQuery()) {
      if (!rows.next()
          || rows.getInt(1) >= grant.lifetime()
          || rows.getInt(2) >= grant.perActivation()) throw refused("Standing grant cap exhausted");
    }
    requireChanged(
        update(
            db,
            """
            INSERT INTO delegation_grant_debits(attempt_id,lineage,activation) VALUES(?,?,?)
            """,
            row.id(),
            grant.lineage(),
            row.activation()));
  }

  private static List<String> payloads(Row row) {
    var json = row.payloadDigests();
    var digests = List.of(json.substring(2, json.length() - 2).split("\",\""));
    digests.forEach(SqliteDelegationLedger::requireDigest);
    return digests;
  }

  private static Attempt view(Connection db, Row row) throws SQLException {
    return new Attempt(row.id(), row.digest(), row.state(), operations(db, row.id()));
  }

  private static List<Operation> operations(Connection db, String id) throws SQLException {
    var result = new ArrayList<Operation>();
    try (var sql =
            statement(
                db,
                """
                SELECT id,ordinal,state,result_ref,observed_tokens,validated_ref FROM delegation_operations
                WHERE attempt_id=? ORDER BY ordinal
                """,
                id);
        var rows = sql.executeQuery()) {
      while (rows.next()) {
        long tokens = rows.getLong(5);
        Long observed = rows.wasNull() ? null : tokens;
        result.add(
            new Operation(
                rows.getString(1),
                rows.getInt(2),
                "TERMINAL".equals(rows.getString(3)),
                rows.getString(4),
                observed,
                rows.getString(6)));
      }
      return List.copyOf(result);
    }
  }

  static PreparedStatement statement(Connection db, String sql, Object... arguments)
      throws SQLException {
    var result = db.prepareStatement(sql);
    try {
      for (int i = 0; i < arguments.length; i++) result.setObject(i + 1, arguments[i]);
      return result;
    } catch (SQLException failure) {
      try {
        result.close();
      } catch (SQLException closing) {
        failure.addSuppressed(closing);
      }
      throw failure;
    }
  }

  static int update(Connection db, String sql, Object... arguments) throws SQLException {
    try (var statement = statement(db, sql, arguments)) {
      return statement.executeUpdate();
    }
  }

  private static void requireChanged(int changed) {
    if (changed != 1) throw refused("Concurrent delegation update");
  }

  private static void requireReference(String reference) {
    if (reference == null
        || reference.isBlank()
        || reference.length() > 512
        || reference.codePoints().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("Invalid delegation reference");
  }

  private static void requireDigest(String value) {
    if (value == null || !value.matches("[a-f0-9]{64}"))
      throw new IllegalArgumentException("Invalid delegation digest");
  }

  private static String digest(Scope scope, Plan plan) {
    return digestFields(
        List.of(
            "external-delegation-v1",
            grantBinding(scope, plan),
            plan.admissionKey(),
            Long.toString(plan.deadline().toEpochMilli())));
  }

  /** Binds a standing authority to an exact principal, resolved profile and disclosed payloads. */
  public static String grantBinding(Scope scope, Plan plan) {
    return digestFields(
        List.of(
            "external-delegation-grant-v1",
            scope.project(),
            scope.session(),
            scope.principal(),
            plan.planRef(),
            plan.snapshotRef(),
            plan.snapshotDigest(),
            plan.profileRevision(),
            plan.registration(),
            plan.exposureScope(),
            plan.model(),
            String.join(",", plan.payloadDigests())));
  }

  private static String digestFields(List<String> fields) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      for (String field : fields) {
        digest.update(field.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException("SHA-256 unavailable", unavailable);
    }
  }

  private static IllegalStateException refused(String reason) {
    return new IllegalStateException(reason);
  }
}
