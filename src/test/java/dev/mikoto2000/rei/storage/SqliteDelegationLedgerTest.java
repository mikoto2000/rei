package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class SqliteDelegationLedgerTest {
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final SqliteDelegationLedger.Scope OWNER =
      new SqliteDelegationLedger.Scope("project", "session", "operator");
  private static final String PAYLOAD = "b".repeat(64);

  @TempDir Path root;
  private SqliteDelegationLedger ledger;

  @BeforeEach
  void prepareDatabase() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
    ledger = reopen();
    ledger.registerExposureLimit("billing-registration", 1);
  }

  @Test
  void aProtectedAdmissionRequiresOwnedSnapshotAndDurableSourceReceipts() {
    var snapshots = new ProtectedDelegationSnapshots(new StorageDatabase(root));
    var snapshot = snapshots.save(OWNER, new byte[] {42});
    var plan =
        new SqliteDelegationLedger.Plan(
            "protected",
            snapshot.id(),
            snapshot.sha256(),
            snapshot.id(),
            "profile",
            "account",
            "billing-registration",
            "model",
            NOW.plusSeconds(90),
            java.util.List.of(PAYLOAD));
    var other = new SqliteDelegationLedger.Scope("project", "another-session", "operator");
    assertThatThrownBy(() -> ledger.prepareProtected(other, plan))
        .isInstanceOf(IllegalStateException.class);
    var saved = ledger.prepareProtected(OWNER, plan);
    assertThat(reopen().protectedPlan(OWNER, saved.id())).isEqualTo(plan);
    assertThatThrownBy(() -> reopen().prepare(OWNER, plan))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> ledger.approve(OWNER, saved.id(), saved.digest(), "raw", NOW))
        .isInstanceOf(IllegalStateException.class);
    var expires = NOW.plusSeconds(5);
    ledger.approveProtected(
        OWNER, saved.id(), saved.digest(), "approval-receipt", "budget-receipt", expires, NOW);
    var resumed = reopen();
    resumed.approveProtected(
        OWNER, saved.id(), saved.digest(), "approval-receipt", "budget-receipt", expires, NOW);
    var lease = resumed.acquire(OWNER, saved.id(), "worker", NOW, Duration.ofSeconds(15));
    assertThatThrownBy(() -> resumed.claim(lease, 1, PAYLOAD, expires))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("expired");
    assertThat(resumed.inspect(OWNER, saved.id()).orElseThrow().operations()).isEmpty();
    assertThatThrownBy(() ->
            resumed.closeUnissued(
                OWNER.project(), OWNER.session(), OWNER.principal(), saved.id(), "0".repeat(64)))
        .isInstanceOf(IllegalStateException.class);
    resumed.closeUnissued(
        OWNER.project(), OWNER.session(), OWNER.principal(), saved.id(), saved.digest());
    reopen()
        .closeUnissued(
            OWNER.project(), OWNER.session(), OWNER.principal(), saved.id(), saved.digest());
    assertThat(reopen().inspect(OWNER, saved.id()).orElseThrow().state())
        .isEqualTo(SqliteDelegationLedger.State.STOPPED);
    assertThatThrownBy(() -> reopen().claim(lease, 1, PAYLOAD, NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void interruptedReservationCannotChargeTheParentAgain() {
    var db = new StorageDatabase(root);
    var activationStore = new PlanShellActivations(db);
    var snapshot = new ProtectedDelegationSnapshots(db).save(OWNER, new byte[] {42});
    var saved =
        ledger.prepareProtected(
            OWNER,
            new SqliteDelegationLedger.Plan(
                "parent-admission",
                snapshot.id(),
                snapshot.sha256(),
                snapshot.id(),
                "profile",
                "account",
                "billing-registration",
                "model",
                NOW.plusSeconds(90),
                java.util.List.of(PAYLOAD)));
    var activation =
        new PlanShellActivations.Activation(saved.id(), "parent", "review", "profile", "approval");
    activationStore.record(activation, null);
    var parent =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            "parent",
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(0, 2),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new dev.mikoto2000.rei.event.AgentEventFactory(java.time.Clock.systemUTC()),
            event -> {});
    var budget = parent.sharedLlmReservation();
    db.transaction(connection -> {
      try (var statement =
          connection.prepareStatement(
              "UPDATE delegation_shell_activations SET reserved=2,call_slots=1 WHERE attempt=?")) {
        statement.setString(1, saved.id());
        assertThat(statement.executeUpdate()).isOne();
      }
      return null;
    });
    assertThatThrownBy(() -> activationStore.reserve(activation, 1, budget))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(budget.remaining()).isEqualTo(2);
    assertThat(reopen().inspect(OWNER, saved.id()).orElseThrow().operations()).isEmpty();
  }

  @Test
  void hostActivationReservesActualParentRunExactlyOnceAndKeepsAnUncertainDebit() throws Exception {
    var db = new StorageDatabase(root);
    var activationStore = new PlanShellActivations(db);
    var snapshot = new ProtectedDelegationSnapshots(db).save(OWNER, new byte[] {42});
    var saved =
        ledger.prepareProtected(
            OWNER,
            new SqliteDelegationLedger.Plan(
                "parent-admission",
                snapshot.id(),
                snapshot.sha256(),
                snapshot.id(),
                "profile",
                "account",
                "billing-registration",
                "model",
                NOW.plusSeconds(90),
                java.util.List.of(PAYLOAD)));
    var activation =
        new PlanShellActivations.Activation(saved.id(), "parent", "review", "profile", "approval");
    activationStore.record(activation, null);
    var parent =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            "parent",
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(0, 2),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new dev.mikoto2000.rei.event.AgentEventFactory(java.time.Clock.systemUTC()),
            event -> {});
    var budget = parent.sharedLlmReservation();
    assertThat(budget.tryReserve()).isTrue();
    var start = new CountDownLatch(1);
    try (var workers = Executors.newFixedThreadPool(2)) {
      Callable<String> reserve =
          () -> {
            start.await();
            return activationStore.reserve(activation, 1, budget);
          };
      var a = workers.submit(reserve);
      var b = workers.submit(reserve);
      start.countDown();
      assertThat(a.get()).isEqualTo("parent");
      assertThat(b.get()).isEqualTo("parent");
    }
    assertThat(budget.remaining()).isZero();
    assertThatThrownBy(() -> new PlanShellActivations(db).reserve(activation, 1, budget))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(reopen().inspect(OWNER, saved.id()).orElseThrow().operations()).isEmpty();
  }

  @Test
  void repeatsOnlyIdenticalAdmissionsAndKeepsOwnerScopedReads() {
    var first = ledger.prepare(OWNER, plan("click", "profile-1"));
    assertThat(ledger.prepare(OWNER, plan("click", "profile-1"))).isEqualTo(first);
    assertThatThrownBy(() -> ledger.prepare(OWNER, plan("click", "profile-2")))
        .isInstanceOf(IllegalStateException.class);
    assertThat(
            ledger.inspect(
                new SqliteDelegationLedger.Scope("project", "other", "operator"), first.id()))
        .isEmpty();
    assertThat(ledger.inspect(OWNER, first.id())).contains(first);
  }

  @Test
  void aCompetingWorkerCannotReuseTheApprovalOrClaim() throws Exception {
    var first = approve("click");
    var lease = ledger.acquire(OWNER, first.id(), "first-worker", NOW, Duration.ofSeconds(30));
    var go = new CountDownLatch(1);
    Callable<Boolean> issue =
        () -> {
          go.await();
          try {
            return reopen().claim(lease, 1, PAYLOAD, NOW).id() != null;
          } catch (IllegalStateException refused) {
            return false;
          }
        };
    try (var workers = Executors.newFixedThreadPool(2)) {
      var a = workers.submit(issue);
      var b = workers.submit(issue);
      go.countDown();
      assertThat(a.get()).isNotEqualTo(b.get());
    }
    assertThat(reopen().inspect(OWNER, first.id()).orElseThrow().operations()).hasSize(1);
    var other = ledger.prepare(OWNER, plan("other", "profile-1"));
    assertThatThrownBy(() -> ledger.approve(OWNER, other.id(), other.digest(), "human-click", NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void uncertainDispatchSurvivesRestartAndHoldsExposurePastLeaseExpiry() {
    var first = approve("first");
    var lease = ledger.acquire(OWNER, first.id(), "first-worker", NOW, Duration.ofSeconds(15));
    var issued = ledger.claim(lease, 1, PAYLOAD, NOW);
    assertThatThrownBy(() ->
            ledger.closeUnissued(
                OWNER.project(), OWNER.session(), OWNER.principal(), first.id(), first.digest()))
        .isInstanceOf(IllegalStateException.class);
    var reopened = reopen();
    var later = NOW.plusSeconds(30);
    reopened.recoverExpired(OWNER, first.id(), later);
    var snapshot = reopened.inspect(OWNER, first.id()).orElseThrow();
    assertThat(snapshot.state()).isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
    assertThat(snapshot.operations())
        .extracting(SqliteDelegationLedger.Operation::id)
        .containsExactly(issued.id());
    assertThat(snapshot.operations().getFirst().observedTokens()).isNull();

    var second = reopened.prepare(OWNER, plan("second", "profile-1"));
    reopened.approve(OWNER, second.id(), second.digest(), "second-click", later);
    var other = reopened.acquire(OWNER, second.id(), "other-worker", later, Duration.ofSeconds(15));
    assertThatThrownBy(() -> reopened.claim(other, 1, PAYLOAD, later))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exposure");
    assertThatThrownBy(
            () -> reopened.acquire(OWNER, first.id(), "replacement", later, Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> reopened.claim(lease, 2, PAYLOAD, later))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void stoppingFencesAdoptionAndDenyPersistsAcrossReopen() {
    var first = approve("first");
    var lease = ledger.acquire(OWNER, first.id(), "worker", NOW, Duration.ofSeconds(15));
    var operation = ledger.claim(lease, 1, PAYLOAD, NOW);
    ledger.stop(OWNER, first.id());
    assertThat(ledger.observeTerminal(lease, operation.id(), "protected-result", 31L, NOW))
        .isFalse();
    var stopped = ledger.inspect(OWNER, first.id()).orElseThrow();
    assertThat(stopped.state()).isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
    assertThat(stopped.operations().getFirst().observedTokens()).isEqualTo(31L);

    ledger.denyExposureScope("billing-registration");
    var next = reopen().prepare(OWNER, plan("second", "profile-1"));
    assertThatThrownBy(
            () -> reopen().approve(OWNER, next.id(), next.digest(), "later-approval", NOW))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("denied");
  }

  @Test
  void refusesApprovalForTheWrongPlanAndDoesNotClaimBeforeApproval() {
    var attempt = ledger.prepare(OWNER, plan("first", "profile-1"));
    assertThatThrownBy(() -> ledger.approve(OWNER, attempt.id(), "0".repeat(64), "wrong", NOW))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> ledger.acquire(OWNER, attempt.id(), "worker", NOW, Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(ledger.inspect(OWNER, attempt.id()).orElseThrow().operations()).isEmpty();
  }

  @Test
  void anExpiredOrStoppedLeaseCannotBeRenewedByItsOriginalWorker() {
    var attempt = approve("first");
    var duration = Duration.ofSeconds(15);
    var lease = ledger.acquire(OWNER, attempt.id(), "worker", NOW, duration);
    assertThatThrownBy(() -> reopen().renew(lease, NOW.plus(duration), duration))
        .isInstanceOf(IllegalStateException.class);
    reopen().stop(OWNER, attempt.id());
    assertThatThrownBy(() -> ledger.renew(lease, NOW.plusSeconds(1), duration))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void fixedPayloadAndDurableClaimPrecedeTransportAndAdoptionIsSeparate() {
    var attempt = approve("first");
    var clock = java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC);
    var lease = ledger.acquire(OWNER, attempt.id(), "worker", NOW, Duration.ofSeconds(15));
    assertThatThrownBy(() ->
            ledger.handoff(
                lease,
                1,
                "0".repeat(64),
                clock,
                () -> {},
                () -> {
                  throw new AssertionError("Unapproved bytes reached transport");
                }))
        .isInstanceOf(IllegalStateException.class);
    ledger.renew(lease, NOW.plusSeconds(5), Duration.ofSeconds(15));
    var action =
        ledger.handoff(
            lease,
            1,
            PAYLOAD,
            clock,
            () -> {},
            () -> {
              assertThat(reopen().inspect(OWNER, attempt.id()).orElseThrow().operations())
                  .hasSize(1);
              return java.util.concurrent.CompletableFuture.completedFuture("fixture result");
            });
    assertThat(action.started().join()).isEqualTo("fixture result");
    assertThat(ledger.observeTerminal(lease, action.operation().id(), "result-1", null, NOW))
        .isTrue();
    assertThatThrownBy(() -> ledger.claim(lease, 2, PAYLOAD, NOW))
        .isInstanceOf(IllegalStateException.class);
    ledger.adoptValidated(lease, action.operation().id(), "schema-and-evidence-1", NOW);
    ledger.stop(OWNER, attempt.id());
    assertThatThrownBy(() ->
            ledger.handoff(
                lease,
                2,
                PAYLOAD,
                clock,
                () -> {},
                () -> {
                  throw new AssertionError("Fenced operation reached transport");
                }))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aStandingGrantKeepsItsActivationAndLifetimeCapsAcrossReopensAndRevocation() {
    var grant =
        new SqliteDelegationLedger.StandingGrant(
            "lineage",
            SqliteDelegationLedger.grantBinding(OWNER, plan("one", "profile-1")),
            "standing-decision",
            1,
            2,
            NOW.plusSeconds(60));
    ledger.registerGrant(grant);
    var one = grantLease("one", "same-activation", grant.lineage());
    completeFirst(one);
    reopen().registerGrant(grant);
    var repeated = grantLease("repeat", "same-activation", grant.lineage());
    assertThatThrownBy(() -> ledger.claim(repeated, 1, PAYLOAD, NOW))
        .hasMessageContaining("grant cap");
    var two = grantLease("two", "second-activation", grant.lineage());
    completeFirst(two);
    var beyond = grantLease("three", "third-activation", grant.lineage());
    assertThatThrownBy(() -> reopen().claim(beyond, 1, PAYLOAD, NOW))
        .hasMessageContaining("grant cap");
    reopen().revokeGrant(grant.lineage());
    reopen().registerGrant(grant);
    assertThatThrownBy(() -> ledger.claim(two, 2, PAYLOAD, NOW))
        .hasMessageContaining("Standing grant unavailable");
  }

  @Test
  void grantCannotReplaceTheApprovedSnapshotOrReuseAnotherHumanDecision() {
    var first = approve("first");
    var grant =
        new SqliteDelegationLedger.StandingGrant(
            "lineage",
            SqliteDelegationLedger.grantBinding(OWNER, plan("same", "profile-1")),
            "standing-decision",
            1,
            2,
            NOW.plusSeconds(60));
    assertThatThrownBy(() ->
            ledger.registerGrant(
                new SqliteDelegationLedger.StandingGrant(
                    grant.lineage(), grant.bindingDigest(), "human-click", 1, 2, grant.expires())))
        .isInstanceOf(IllegalStateException.class);
    ledger.registerGrant(grant);
    var different = ledger.prepare(OWNER, plan("different", "profile-2"));
    assertThatThrownBy(() ->
            ledger.useGrant(
                OWNER, different.id(), different.digest(), grant.lineage(), "activation", NOW))
        .hasMessageContaining("does not cover");
    assertThat(ledger.inspect(OWNER, first.id()).orElseThrow().state())
        .isEqualTo(SqliteDelegationLedger.State.READY);
  }

  @Test
  void expiryDuringTheCommitCannotStartTheTransport() {
    var attempt = approve("first");
    var lease = ledger.acquire(OWNER, attempt.id(), "worker", NOW, Duration.ofSeconds(15));
    var clock = org.mockito.Mockito.mock(java.time.Clock.class);
    org.mockito.Mockito.when(clock.instant()).thenReturn(NOW, NOW.plusSeconds(16));
    assertThatThrownBy(() ->
            ledger.handoff(
                lease,
                1,
                PAYLOAD,
                clock,
                () -> {},
                () -> {
                  throw new AssertionError("An expired lease reached transport");
                }))
        .hasRootCauseMessage("Lease expired at transport handoff");
    var restarted = reopen();
    restarted.recoverExpired(OWNER, attempt.id(), NOW.plusSeconds(16));
    assertThat(restarted.inspect(OWNER, attempt.id()).orElseThrow().state())
        .isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
  }

  @Test
  void possibleGrantOperationOccupiesTheManualSlotEvenForAnotherOwnerAfterRevoke() {
    var grant =
        new SqliteDelegationLedger.StandingGrant(
            "original",
            SqliteDelegationLedger.grantBinding(OWNER, plan("one", "profile-1")),
            "human-standing",
            1,
            2,
            NOW.plusSeconds(90));
    ledger.registerGrant(grant);
    var lease = grantLease("one", "activation", grant.lineage());
    assertThat(ledger.grantStatus("original", NOW)).containsEntry("consumed", 0);
    ledger.claim(lease, 1, PAYLOAD, NOW);
    reopen().revokeGrant("original");
    var other = new SqliteDelegationLedger.Scope("other", "other-session", "other-principal");
    var candidate = ledger.prepare(other, plan("manual", "other-profile"));
    ledger.approve(other, candidate.id(), candidate.digest(), "manual-click", NOW);
    var manual = ledger.acquire(other, candidate.id(), "manual-worker", NOW, Duration.ofSeconds(5));
    assertThatThrownBy(() -> reopen().claim(manual, 1, PAYLOAD, NOW))
        .hasMessageContaining("exposure");
    assertThat(reopen().inspect(other, candidate.id()).orElseThrow().operations()).isEmpty();
    assertThat(reopen().grantStatus("original", NOW))
        .containsEntry("consumed", 1)
        .containsEntry("exposed", 1)
        .containsEntry("state", "REVOKED");
  }

  private SqliteDelegationLedger.Lease grantLease(String key, String activation, String lineage) {
    var attempt = reopen().prepare(OWNER, plan(key, "profile-1"));
    reopen().useGrant(OWNER, attempt.id(), attempt.digest(), lineage, activation, NOW);
    return reopen().acquire(OWNER, attempt.id(), "worker", NOW, Duration.ofSeconds(15));
  }

  private void completeFirst(SqliteDelegationLedger.Lease lease) {
    var op = ledger.claim(lease, 1, PAYLOAD, NOW);
    ledger.observeTerminal(lease, op.id(), "evidence", null, NOW);
    ledger.adoptValidated(lease, op.id(), "validation", NOW);
  }

  private SqliteDelegationLedger.Attempt approve(String key) {
    var attempt = ledger.prepare(OWNER, plan(key, "profile-1"));
    ledger.approve(OWNER, attempt.id(), attempt.digest(), "human-click", NOW);
    return attempt;
  }

  private SqliteDelegationLedger reopen() {
    return new SqliteDelegationLedger(new StorageDatabase(root));
  }

  private static SqliteDelegationLedger.Plan plan(String key, String revision) {
    return new SqliteDelegationLedger.Plan(
        key,
        "protected-plan",
        "a".repeat(64),
        "snapshot-ref",
        revision,
        "registration",
        "billing-registration",
        "model",
        NOW.plusSeconds(120),
        java.util.List.of(PAYLOAD, PAYLOAD));
  }
}
