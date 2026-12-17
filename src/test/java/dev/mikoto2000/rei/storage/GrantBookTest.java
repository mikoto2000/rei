package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class GrantBookTest {
  @TempDir Path base;
  private Path root;
  private StorageDatabase db;
  private PlanShellActivations routes;
  private SqliteDelegationLedger ledger;
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String PAYER = "plan-" + "b".repeat(64);
  private static final String PAYLOAD = "a".repeat(64);
  private static final SqliteDelegationLedger.Scope A =
      new SqliteDelegationLedger.Scope("a", "s", "local-shell");

  private StorageMigrationCoordinator gate;

  @org.junit.jupiter.api.AfterEach
  void close() throws Exception {
    if (gate != null) gate.close();
  }

  @BeforeEach
  void open() throws Exception {
    root = base.resolve("data");
    gate = new StorageMigrationCoordinator(root);
    gate.prepare();
    db = new StorageDatabase(root);
    ledger = new SqliteDelegationLedger(db);
    ledger.registerExposureLimit(PAYER, 1);
    routes = new PlanShellActivations(db);
    routes.activate(PAYER, "registration", "verified");
    new GrantBook(db).publishPolicy(PAYER, 1, 10, NOW);
  }

  private GrantBook.Candidate candidate(
      SqliteDelegationLedger.Scope owner, String name, String task) {
    return new GrantBook.Candidate(
        owner, PAYER, name, "config", "{\"purposes\":[\"" + task + "\"]}", 2);
  }

  @Test
  void oneIndependentReviewWinsTheSameHistoryAndRetainsPriorNames() throws Exception {
    var first = candidate(A, "first", "read");
    var second = candidate(A, "second", "check");
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var races =
          java.util.stream.Stream.of(first, second)
              .map(candidate ->
                  pool.submit(() -> {
                    var book = new GrantBook(new StorageDatabase(root));
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                      book.review(
                          candidate, "independent", null, 0, 0, "operator", "case-01", 4, NOW);
                      return 1;
                    } catch (dev.mikoto2000.rei.toolcontract.DelegationProblem conflict) {
                      return 0;
                    }
                  }))
              .toList();
      assertThat(races.getFirst().get() + races.getLast().get()).isOne();
    }
    assertThat(scalar("SELECT count(*) FROM delegation_grant_authorities")).isEqualTo("1");
    assertThat(scalar("SELECT count(*) FROM delegation_grants")).isEqualTo("0");
    var book = new GrantBook(db);
    var name = scalar("SELECT name FROM delegation_grant_aliases");
    var original = first.name().equals(name) ? first : second;
    var old = scalar("SELECT purpose FROM delegation_grant_authorities");
    var renamed = candidate(A, "renamed", "slight change");
    assertThatThrownBy(
            () -> book.review(original, "independent", null, 1, 0, "operator", "case-02", 4, NOW))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    book.review(renamed, "continue", old, 1, 0, "operator", "case-03", 4, NOW);
    assertThat(scalar("SELECT count(*) FROM delegation_grant_aliases")).isEqualTo("2");
    assertThat(scalar("SELECT purpose FROM delegation_grant_authorities")).isEqualTo(old);
    assertThatThrownBy(() ->
            book.review(
                candidate(
                    new SqliteDelegationLedger.Scope("a", "other", "p"), "third", "slight change"),
                "independent",
                null,
                2,
                0,
                "operator",
                "case-04",
                4,
                NOW))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
  }

  private record Bound(
      SqliteDelegationLedger.Scope owner, GrantBook.Selection selection, String decision) {}

  private Bound activate(
      SqliteDelegationLedger.Scope owner, String name, int ceiling, int lifetime) {
    var book = new GrantBook(db);
    var draft = candidate(owner, name, name);
    var v = new GrantBook.Candidate(owner, PAYER, name, "config", draft.content(), lifetime);
    long serial = ((Number) book.compare(v).get("serial")).longValue();
    var reviewed =
        book.review(v, "independent", null, serial, 0, "manager", "evidence-" + name, ceiling, NOW);
    var selected = book.select(v, "single", (String) reviewed.get("receipt"), true, "boot", NOW);
    var request =
        ledger.grantRequest(
            owner,
            new SqliteDelegationLedger.GrantRequest(
                selected.lineage(),
                name,
                "config",
                selected.digest(),
                "grant-" + name,
                NOW.plusSeconds(90)),
            "boot",
            true,
            selected);
    ledger.confirmGrant(
        new SqliteDelegationLedger.StandingGrant(
            selected.lineage(),
            selected.digest(),
            "human-" + name,
            1,
            lifetime,
            request.deadline()),
        request.run(),
        NOW,
        Runnable::run);
    return new Bound(owner, selected, "human-" + name);
  }

  private record Pending(
      PlanShellActivations store,
      PlanShellActivations.Activation activation,
      SqliteDelegationLedger.Attempt attempt,
      Bound bound) {}

  private Pending pending(String key, Bound grant) {
    var owner = grant == null ? A : grant.owner();
    var snapshot = new ProtectedDelegationSnapshots(db).save(owner, new byte[] {1, 2, 3});
    var plan =
        new SqliteDelegationLedger.Plan(
            key,
            snapshot.id(),
            snapshot.sha256(),
            snapshot.id(),
            "revision",
            "registration",
            PAYER,
            "model",
            NOW.plusSeconds(100),
            java.util.List.of(PAYLOAD));
    var cmd = ParentActivation.current();
    var t =
        cmd == null
            ? ledger.prepareProtected(owner, plan)
            : ledger
                .forParent(cmd)
                .prepareParent(
                    owner,
                    plan,
                    "agent",
                    "profile",
                    grant.selection().lineage(),
                    grant.selection().digest());
    var store = routes;
    var activation =
        new PlanShellActivations.Activation(
            t.id(),
            key,
            "agent",
            "profile",
            grant == null ? "manual-" + key : "standing-" + t.id());
    if (grant != null)
      new GrantBook(db)
          .pin(
              t.id(),
              grant.selection().lineage(),
              grant.decision(),
              cmd == null ? key : cmd.rootId());
    store.record(activation, null);
    return new Pending(store, activation, t, grant);
  }

  private SqliteDelegationLedger.Lease reserve(Pending p) {
    var budget = dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget.forFixedPlan(1, 1, 0);
    return reserve(p, budget);
  }

  private SqliteDelegationLedger.Lease reserve(
      Pending p, dev.mikoto2000.rei.modeloptions.ModelCallReservation budget) {
    var run = p.store().reserve(p.activation(), 1, budget);
    var t = p.attempt();
    var g = p.bound();
    var writer = new SqliteDelegationLedger(new StorageDatabase(root));
    if (ParentActivation.current() != null) writer = writer.forParent(ParentActivation.current());
    if (g != null)
      writer.prepareGranted(
          g.owner(),
          t.id(),
          t.digest(),
          g.selection().lineage(),
          g.selection().digest(),
          run,
          run,
          NOW);
    else
      writer.approveProtected(
          A, t.id(), t.digest(), p.activation().approval(), run, NOW.plusSeconds(90), NOW);
    return writer.acquire(g == null ? A : g.owner(), t.id(), "worker", NOW, Duration.ofSeconds(5));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"account", "lifetime", "manual"})
  void losingWriterDoesNotEvenTakeAReservation(String race) throws Exception {
    int ceiling = race.equals("lifetime") ? 4 : 2;
    var first = activate(A, "first", ceiling, race.equals("lifetime") ? 1 : 2);
    var second =
        switch (race) {
          case "lifetime" -> first;
          case "manual" -> null;
          default ->
              activate(new SqliteDelegationLedger.Scope("b", "s2", "second"), "second", ceiling, 2);
        };
    var prior = reserve(pending("spent", null));
    var op = ledger.claim(prior, 1, PAYLOAD, NOW);
    ledger.observeTerminal(prior, op.id(), "evidence", null, NOW);
    var candidates = java.util.List.of(pending("run1", first), pending("run2", second));
    var start = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var futures =
          candidates.stream()
              .map(p ->
                  pool.submit(() -> {
                    start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                      return reserve(p);
                    } catch (dev.mikoto2000.rei.toolcontract.DelegationProblem denied) {
                      return null;
                    }
                  }))
              .toList();
      var winners = new java.util.ArrayList<SqliteDelegationLedger.Lease>();
      for (var f : futures) {
        var result = f.get();
        if (result != null) winners.add(result);
      }
      assertThat(winners).hasSize(1);
      assertThat(scalar("SELECT count(*) FROM delegation_shell_activations WHERE reserved<>0"))
          .isEqualTo("2");
      var winner = winners.getFirst();
      sendOnce(winner);
      assertThatThrownBy(() -> ledger.claim(winner, 1, PAYLOAD, NOW))
          .isInstanceOf(RuntimeException.class);
      assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("2");
      if (!race.equals("manual"))
        assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
    }
  }

  private void sendOnce(SqliteDelegationLedger.Lease winner) throws Exception {
    var received = new java.util.concurrent.atomic.AtomicInteger();
    var server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            received.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
          }
        });
    server.start();
    try (var client = java.net.http.HttpClient.newHttpClient()) {
      var request =
          java.net.http.HttpRequest.newBuilder(
                  java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"))
              .timeout(Duration.ofSeconds(10))
              .POST(java.net.http.HttpRequest.BodyPublishers.ofString(PAYLOAD))
              .build();
      var writer =
          ParentActivation.current() == null
              ? ledger
              : ledger.forParent(ParentActivation.current());
      var dispatched =
          writer.handoff(
              winner,
              1,
              PAYLOAD,
              java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC),
              () -> {},
              () ->
                  client.sendAsync(request, java.net.http.HttpResponse.BodyHandlers.discarding()));
      assertThat(dispatched.started().get(15, java.util.concurrent.TimeUnit.SECONDS).statusCode())
          .isEqualTo(204);
      assertThat(received).hasValue(1);
      assertThat(
              db.planWitnessDirectory().resolve(PAYER).resolve("op-" + dispatched.operation().id()))
          .isRegularFile();
    } finally {
      server.stop(0);
    }
  }

  @Test
  void staleSnapshotBeforeClaimCannotIssueAgainstTheNewerIndependentJournal() throws Exception {
    var first = activate(A, "first", 3, 2);
    var lease = reserve(pending("prior", first));
    Path backup = root.resolve("backup.db");
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var statement = c.prepareStatement("VACUUM INTO ?")) {
      statement.setString(1, backup.toString());
      statement.execute();
    }
    ledger.claim(lease, 1, PAYLOAD, NOW);
    java.nio.file.Files.copy(
        backup, root.resolve("storage.db"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    db.transaction(c -> {
      try (var st = c.createStatement()) {
        assertThatThrownBy(() ->
                st.executeUpdate(
                    """
                    INSERT INTO delegation_operations(id,attempt_id,ordinal,epoch,payload_digest,intent_at,state)
                    SELECT 'old-writer',id,1,epoch,digest,1,'POSSIBLE' FROM delegation_attempts
                    """))
            .isInstanceOf(java.sql.SQLException.class)
            .hasMessageContaining("missing managed issue intent");
      }
      return null;
    });
    var restored = new SqliteDelegationLedger(new StorageDatabase(root));
    assertThatThrownBy(() -> restored.claim(lease, 1, PAYLOAD, NOW))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
  }

  @Test
  void revokeInThePostCommitFencePreventsHandoffAndKeepsTheOtherGrantBlocked() {
    var first = activate(A, "first", 5, 2);
    var other = activate(new SqliteDelegationLedger.Scope("b", "other", "owner"), "second", 5, 2);
    var l = reserve(pending("prior", first));
    var seen = new java.util.concurrent.atomic.AtomicInteger();
    assertThatThrownBy(() ->
            ledger.handoff(
                l,
                1,
                PAYLOAD,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC),
                () -> {
                  if (seen.incrementAndGet() == 2) ledger.revokeGrant(first.selection().lineage());
                },
                () -> {
                  throw new AssertionError("transport must remain closed");
                }))
        .isInstanceOf(RuntimeException.class);
    assertThat(seen).hasValue(2);
    assertThat(scalar("SELECT state FROM delegation_attempts")).isEqualTo("UNKNOWN");
    assertThatThrownBy(() -> reserve(pending("second", other)))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThatThrownBy(() -> reserve(pending("manual", null)))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThat(scalar("SELECT sum(reserved) FROM delegation_shell_activations")).isEqualTo("1");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
    var op = scalar("SELECT id FROM delegation_operations");
    ledger.observeTerminal(l, op, "late", 11L, NOW);
    assertThat(scalar("SELECT observed_tokens FROM delegation_operations")).isEqualTo("11");
    assertThatThrownBy(() -> ledger.requireLiveLease(l, NOW)).isInstanceOf(RuntimeException.class);
    assertThat(ledger.grantActive(other.selection().lineage(), other.selection().digest(), NOW))
        .isTrue();
  }

  @Test
  void staleLimitCasAndRevocationAfterReservationCannotBeSpent() {
    var book = new GrantBook(db);
    var grant = activate(A, "first", 5, 2);
    var manual = reserve(pending("manual", null));
    var leased = reserve(pending("first", grant));
    var candidate = candidate(A, "first", "first");
    long serial = ((Number) book.compare(candidate).get("serial")).longValue();
    book.changeLimit(candidate, serial, 1, 5, "admin", "restrict", NOW);
    assertThatThrownBy(() -> book.changeLimit(candidate, serial, 5, 5, "admin", "stale", NOW))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> ledger.claim(leased, 1, PAYLOAD, NOW))
        .isInstanceOf(RuntimeException.class);
    ledger.revokeGrant(grant.selection().lineage());
    assertThatThrownBy(() -> ledger.claim(leased, 1, PAYLOAD, NOW))
        .isInstanceOf(RuntimeException.class);
    ledger.claim(manual, 1, PAYLOAD, NOW);
    assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("0");
  }

  @Test
  void unresolvedIdentityAndOldApprovalCannotReactivateOrSplit() {
    var book = new GrantBook(db);
    var grant = activate(A, "first", 4, 2);
    var prior = pending("old", grant);
    String purpose = grant.selection().purpose();
    var v = candidate(A, "first", "first");
    var held = book.review(v, "unresolved", purpose, 2, 1, "reviewer", "check-again", 4, NOW);
    assertThat(held).containsEntry("state", "HELD");
    assertThatThrownBy(() -> reserve(prior)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(
            () -> book.select(v, "single", grant.selection().receipt(), true, "boot", NOW))
        .isInstanceOf(RuntimeException.class);
    for (String action : java.util.List.of("split", "merge")) {
      assertThatThrownBy(() -> book.review(v, action, purpose, 3, 1, "reviewer", "no", 4, NOW))
          .isInstanceOf(RuntimeException.class);
    }
    assertThat(scalar("SELECT count(*) FROM delegation_grant_versions")).isEqualTo("1");
    assertThat(scalar("SELECT sum(reserved) FROM delegation_shell_activations")).isEqualTo("0");
  }

  @Test
  void twoStepSlotsRaceOneGrantActivationBeforeDebitingTheSharedParent() throws Exception {
    raceParent(false);
  }

  @Test
  void hostPolicyChangeClosesTheRootBeforeItsPendingReservation() throws Exception {
    raceParent(true);
  }

  private void raceParent(boolean policyChange) throws Exception {
    var grant = activate(A, "first", 5, 4);
    var data =
        new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:sqlite:" + base.resolve("memory.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            data, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    var sql = org.springframework.jdbc.core.simple.JdbcClient.create(data);
    sql.sql("INSERT INTO checkpoint_heads(project,task,revision) VALUES('a','task',1)").update();
    sql.sql(
            "INSERT INTO checkpoint_revisions(project,task,revision,event,snapshot,created) VALUES('a','task',1,'start',?,'now')")
        .param(
            """
            {"sessionId":"s","runId":"parent","originalRunId":"parent","status":"RUNNING"}
            """)
        .update();
    assertThat(repo.acquire("a", "task", "parent")).isTrue();
    try (var boot =
            new ParentBoot(
                db,
                repo.parentOrigin(),
                java.nio.file.Files.createDirectory(base.resolve("lock")));
        var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var run = boot.open("a", "s", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept(
          "ref",
          java.util.List.of("1", "2").stream()
              .map(id ->
                  new dev.mikoto2000.rei.toolcontract.ParentCommands.Call(
                      id,
                      "delegateTask",
                      """
                      {"backendId":"chatgpt-plan","agent":"agent","task":"first","accountRef":"default","modelId":"model","sourceRefs":["a"],"expectedOutput":"ok"}
                      """))
              .toList(),
          java.util.List.of());
      var start = new java.util.concurrent.CyclicBarrier(2);
      var parent = dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget.forFixedPlan(2, 2, 0);
      if (policyChange) {
        var ready = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        var work =
            pool.submit(() ->
                run.invoke(
                    0,
                    () -> {
                      var attempt = pending(ParentActivation.current().child(), grant);
                      ready.countDown();
                      try {
                        if (!resume.await(15, java.util.concurrent.TimeUnit.SECONDS))
                          throw new AssertionError("timed out");
                      } catch (InterruptedException e) {
                        throw new AssertionError(e);
                      }
                      reserve(attempt, parent);
                      throw new AssertionError("closed command admitted");
                    }));
        try {
          assertThat(ready.await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
          boot.change(() -> {
            new GrantBook(db).publishPolicy(PAYER, 2, 0, NOW);
            return null;
          });
        } finally {
          resume.countDown();
        }
        assertThatThrownBy(() -> work.get(15, java.util.concurrent.TimeUnit.SECONDS))
            .isInstanceOf(java.util.concurrent.ExecutionException.class)
            .hasCauseInstanceOf(RuntimeException.class);
        assertThat(parent.remaining()).isEqualTo(2);
        assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("0");
        assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
        verifyHistory();
        return;
      }
      var sent = new java.util.concurrent.atomic.AtomicInteger();
      var tasks =
          java.util.List.of(0, 1).stream()
              .map(i ->
                  pool.submit(() -> {
                    try {
                      run.invoke(
                          i,
                          () -> {
                            var child = ParentActivation.current();
                            var attempt = pending(child.child(), grant);
                            try {
                              start.await(15, java.util.concurrent.TimeUnit.SECONDS);
                            } catch (Exception failure) {
                              throw new AssertionError(failure);
                            }
                            var lease = reserve(attempt, parent);
                            try {
                              sendOnce(lease);
                            } catch (Exception error) {
                              throw new AssertionError(error);
                            }
                            sent.incrementAndGet();
                            throw new java.util.concurrent.CancellationException(
                                "cut after delivery");
                          });
                    } catch (java.util.concurrent.CancellationException
                        | dev.mikoto2000.rei.toolcontract.DelegationProblem expected) {
                      return;
                    }
                  }))
              .toList();
      for (var task : tasks) task.get(30, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(sent).hasValue(1);
      assertThat(parent.remaining()).isEqualTo(1);
      assertThat(scalar("SELECT count(*) FROM delegation_parent_admissions")).isEqualTo("2");
      assertThat(scalar("SELECT sum(reserved) FROM delegation_shell_activations")).isEqualTo("1");
      assertThat(scalar("SELECT activation FROM delegation_grant_debits")).isEqualTo(run.root());
      assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("1");
    }
  }

  @Test
  void conflictingPendingPurposeAlsoClosesAlreadyReservedGrants() {
    var grant = activate(A, "first", 4, 2);
    var lease = reserve(pending("existing", grant));
    var book = new GrantBook(db);
    var v = candidate(A, "overlap", "first");
    long serial = ((Number) book.compare(v).get("serial")).longValue();
    var held =
        book.review(v, "unresolved", null, serial, 0, "reviewer", "possible overlap", 4, NOW);
    assertThat(held).containsEntry("state", "HELD");
    assertThatThrownBy(() -> ledger.claim(lease, 1, PAYLOAD, NOW))
        .isInstanceOf(RuntimeException.class);
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
  }

  @Test
  void versionReplacementCannotSubstituteForAReservedPlanOrReleaseDebit() {
    var grant = activate(A, "first", 4, 2);
    var a = reserve(pending("old", grant));
    var action = ledger.claim(a, 1, PAYLOAD, NOW);
    ledger.observeTerminal(a, action.id(), "proof", 7L, NOW);
    var other = reserve(pending("prior", grant));
    var book = new GrantBook(db);
    var v = candidate(A, "replacement", "revised");
    long serial = ((Number) book.compare(v).get("serial")).longValue();
    var update =
        book.review(
            v, "continue", grant.selection().purpose(), serial, 1, "manager", "same", 4, NOW);
    var next = book.select(v, "single", (String) update.get("receipt"), true, "boot", NOW);
    var req =
        ledger.grantRequest(
            A,
            new SqliteDelegationLedger.GrantRequest(
                next.lineage(), v.name(), "config", next.digest(), "new-run", NOW.plusSeconds(90)),
            "boot",
            true,
            next);
    ledger.confirmGrant(
        new SqliteDelegationLedger.StandingGrant(
            next.lineage(), next.digest(), "next", 1, 1, req.deadline()),
        req.run(),
        NOW,
        Runnable::run);
    assertThatThrownBy(() -> ledger.claim(other, 1, PAYLOAD, NOW))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> ledger.requireLiveLease(a, NOW)).isInstanceOf(RuntimeException.class);
    assertThat(scalar("SELECT count(*) FROM delegation_grant_versions")).isEqualTo("2");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_uses WHERE revision=1"))
        .isEqualTo("2");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
    assertThat(scalar("SELECT state FROM delegation_attempts WHERE admission='prior'"))
        .isEqualTo("STOPPED");
    assertThatThrownBy(() -> reserve(pending("changed", new Bound(A, next, "next"))))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void repairAndSecondGroupUseOneGrantDebitAndOneAccountAttempt() {
    reviewWithShrink(0);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {2, 3})
  void additionalOperationsRespectCurrentPolicy(int ordinal) {
    reviewWithShrink(ordinal);
  }

  private void reviewWithShrink(int shrinkAt) {
    var grant = activate(A, "first", 1, 1);
    var ref = new ProtectedDelegationSnapshots(db).save(A, new byte[] {1, 2, 3});
    var t =
        ledger.prepareReview(
            A,
            new SqliteDelegationLedger.Plan(
                "review",
                "review-v1:" + ref.id(),
                ref.sha256(),
                ref.id(),
                "revision",
                "registration",
                PAYER,
                "model",
                NOW.plusSeconds(100),
                java.util.List.of(PAYLOAD, PAYLOAD, PAYLOAD)));
    new GrantBook(db).pin(t.id(), grant.selection().lineage(), grant.decision(), "root");
    var activation =
        new PlanShellActivations.Activation(
            t.id(), "root", "agent", "profile", "standing-" + t.id());
    routes.record(activation, null);
    var budget = dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget.forFixedPlan(3, 3, 0);
    var run = routes.reserve(activation, 3, budget);
    ledger.prepareGranted(
        A,
        t.id(),
        t.digest(),
        grant.selection().lineage(),
        grant.selection().digest(),
        run,
        run,
        NOW);
    var lease = ledger.acquire(A, t.id(), "worker", NOW, Duration.ofSeconds(15));
    var clock = java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC);
    for (int i = 1; i <= 3; i++) {
      ledger.stageReview(lease, i, i < 3 ? 1 : 2, i == 2, PAYLOAD, PAYLOAD, ref, NOW);
      if (i == shrinkAt) {
        new GrantBook(db).publishPolicy(PAYER, 2, 0, NOW);
        assertThatThrownBy(() -> ledger.claim(lease, shrinkAt, PAYLOAD, NOW))
            .isInstanceOf(RuntimeException.class);
        assertThat(scalar("SELECT count(*) FROM delegation_operations"))
            .isEqualTo(Integer.toString(i - 1));
        assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
        return;
      }
      var op = ledger.claim(lease, i, PAYLOAD, NOW);
      ledger.observeTerminal(lease, op.id(), "proof-" + i, 5L, NOW);
      if (i == 1) ledger.rejectReview(lease, op.id(), NOW);
      else ledger.adoptProtected(lease, op.id(), "validated-" + i, clock, Runnable::run);
    }
    ledger.finishReview(lease, 2, clock, Runnable::run);
    assertThat(budget.remaining()).isZero();
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("3");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
    assertThat(scalar("SELECT state FROM delegation_attempts")).isEqualTo("COMPLETE");
    assertThatThrownBy(() -> reserve(pending("more", null)))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
  }

  private String scalar(String sql) {
    return db.read(c -> {
      try (var st = c.createStatement();
          var r = st.executeQuery(sql)) {
        assertThat(r.next()).isTrue();
        return r.getString(1);
      }
    });
  }

  private SqliteDelegationLedger.Plan plan(String key) {
    return new SqliteDelegationLedger.Plan(
        key,
        "plan",
        PAYLOAD,
        "snapshot",
        "revision",
        "registration",
        PAYER,
        "model",
        NOW.plusSeconds(120),
        java.util.List.of(PAYLOAD));
  }

  @Test
  void migrationKeepsUnattributableDebitsAndUnknownWithoutInventingAVersion() throws Exception {
    var g =
        new SqliteDelegationLedger.StandingGrant(
            "original",
            SqliteDelegationLedger.grantBinding(A, plan("one")),
            "decision",
            1,
            2,
            NOW.plusSeconds(90));
    ledger.registerGrant(g);
    var t = ledger.prepare(A, plan("one"));
    ledger.useGrant(A, t.id(), t.digest(), g.lineage(), "old-run", NOW);
    var lease = ledger.acquire(A, t.id(), "worker", NOW, Duration.ofSeconds(15));
    var op = ledger.claim(lease, 1, PAYLOAD, NOW);
    ledger.revokeGrant("original");
    gate.close();
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = c.createStatement()) {
      GrantWriter.connect(c);
      st.execute(
          "INSERT INTO delegation_grant_requests VALUES('original','a','s','local-shell','former','revision','digest','revoked','revoked',1)");
      st.execute("DELETE FROM storage_migrations WHERE version>36");
      st.execute("PRAGMA user_version=36");
    }
    try (var failed =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.ROWS_IMPORTED)
                throw new java.io.IOException("simulated interruption");
            })) {
      assertThatThrownBy(failed::prepare).isInstanceOf(java.io.IOException.class);
    }
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = c.createStatement();
        var r = st.executeQuery("SELECT count(*) FROM delegation_grant_debits")) {
      assertThat(r.getInt(1)).isOne();
    }
    for (int i = 0; i < 2; i++) {
      try (var m = new StorageMigrationCoordinator(root)) {
        assertThat(m.prepare().backup() != null).isEqualTo(i == 0);
      }
      assertThat(scalar("SELECT state FROM delegation_grant_authorities"))
          .isEqualTo("LEGACY_UNRESOLVED");
      assertThat(scalar("SELECT lineage FROM delegation_grant_aliases WHERE name='former'"))
          .isEqualTo("original");
      assertThat(scalar("SELECT count(*) FROM delegation_grant_versions")).isEqualTo("0");
      assertThat(scalar("SELECT activation FROM delegation_grant_debits")).isEqualTo("old-run");
      assertThat(scalar("SELECT id FROM delegation_operations WHERE state='POSSIBLE'"))
          .isEqualTo(op.id());
      assertThat(scalar("SELECT revoked FROM delegation_grants")).isEqualTo("1");
      assertThat(scalar("SELECT count(*) FROM delegation_grant_manifest")).isEqualTo("1");
    }
    assertThatThrownBy(() -> ledger.prepare(A, plan("other"))).isInstanceOf(RuntimeException.class);
    var book = new GrantBook(db);
    var entry = book.list(A, "old-run", NOW).getFirst();
    assertThat(entry)
        .containsEntry("holdScope", "BILLING_SCOPE")
        .containsEntry("releaseAvailable", false)
        .containsEntry("activationConsumed", 1L);
    assertThat(((java.util.Map<?, ?>) entry.get("shared")).get("possible")).isEqualTo(1);
    ledger.stop(A, t.id());
    ledger.observeTerminal(lease, op.id(), "late", 17L, NOW);
    var updated = book.list(A, null, NOW).getFirst();
    assertThat(updated)
        .containsEntry("state", "LEGACY_UNRESOLVED")
        .containsEntry("currentApproval", false);
    assertThat(((java.util.Map<?, ?>) updated.get("shared")).get("observedTokens")).isEqualTo(17);
    assertThatThrownBy(() -> ledger.requireLiveLease(lease, NOW))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void detachedWriterCannotChangeReservedOrChargedState() throws Exception {
    try (var old = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = old.createStatement()) {
      var g = activate(A, "fresh", 2, 2);
      var l = reserve(pending("paid", g));
      var op = ledger.claim(l, 1, PAYLOAD, NOW);
      pending("next", g);
      for (String sql :
          java.util.List.of(
              "UPDATE delegation_shell_activations SET reserved=2 WHERE reserved=0",
              "UPDATE delegation_shell_activations SET reserved=1 WHERE reserved=2",
              "UPDATE delegation_attempts SET exposure_scope='elsewhere'",
              "UPDATE delegation_grants SET lifetime=999",
              "DELETE FROM delegation_grant_debits",
              "UPDATE delegation_operations SET state='TERMINAL'",
              "UPDATE delegation_exposure SET max_active=2",
              "UPDATE delegation_dispatch_routes SET lane='LEGACY'",
              "DELETE FROM delegation_protected_attempts",
              "UPDATE delegation_grant_books SET ceiling=999",
              "INSERT INTO delegation_operations(id,attempt_id,ordinal,epoch,payload_digest,intent_at,state) SELECT 'old',id,1,epoch,digest,1,'POSSIBLE' FROM delegation_attempts")) {
        assertThatThrownBy(() -> st.executeUpdate(sql))
            .as(sql)
            .isInstanceOf(java.sql.SQLException.class)
            .hasMessageContaining("rei_grant_writer");
      }
      assertThat(scalar("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"))
          .isEqualTo("1");
      assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
      assertThat(scalar("SELECT sum(reserved) FROM delegation_shell_activations")).isEqualTo("1");
      ledger.revokeGrant(g.selection().lineage());
      ledger.observeTerminal(l, op.id(), "late", 11L, NOW);
      assertThat(scalar("SELECT observed_tokens FROM delegation_operations")).isEqualTo("11");
    }
  }

  @Test
  void missingDeploymentLeaseClosesEnrollmentAndClaimButKeepsCancellation() throws Exception {
    var g = activate(A, "first", 2, 2);
    var l = reserve(pending("test", g));
    gate.close();
    assertThatThrownBy(() -> activate(A, "second", 2, 2))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThatThrownBy(() -> ledger.claim(l, 1, PAYLOAD, NOW))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    ledger.revokeGrant(g.selection().lineage());
    assertThat(scalar("SELECT revoked FROM delegation_grants")).isEqualTo("1");
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
  }

  @Test
  void oldWriterCannotRaceTheLastSharedReservation() throws Exception {
    var g = activate(A, "review", 2, 2);
    var stale = pending("stale", g);
    var current = pending("current", g);
    var first = reserve(pending("first", null));
    var op = ledger.claim(first, 1, PAYLOAD, NOW);
    ledger.observeTerminal(first, op.id(), "terminal", 4L, NOW);
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var old =
          pool.submit(() -> {
            try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
                var st = c.createStatement()) {
              barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
              assertThatThrownBy(() ->
                      st.executeUpdate(
                          "UPDATE delegation_shell_activations SET reserved=2 WHERE run='stale'"))
                  .isInstanceOf(java.sql.SQLException.class)
                  .hasMessageContaining("rei_grant_writer");
            }
            return true;
          });
      barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
      sendOnce(reserve(current));
      assertThat(old.get()).isTrue();
    }
    assertThat(scalar("SELECT reserved FROM delegation_shell_activations WHERE run='stale'"))
        .isEqualTo("0");
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("2");
    assertThatThrownBy(() -> reserve(stale))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
  }

  private Path witness(long serial) {
    return db.planWitnessDirectory().resolve(PAYER).resolve("grant-" + serial);
  }

  private void change(String sql) {
    db.transaction(c -> {
      try (var st = c.createStatement()) {
        assertThat(st.executeUpdate(sql)).isPositive();
      }
      return null;
    });
  }

  private void verifyHistory() {
    db.transaction(c -> {
      GrantBook.verify(db, c, PAYER);
      return null;
    });
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ceiling",
        "exposure",
        "route",
        "serial",
        "revision",
        "review",
        "revoked",
        "active",
        "debit",
        "uses",
        "reservation",
        "missingOperation",
        "operation",
        "terminal",
        "content",
        "receipt",
        "legacy",
        "missing",
        "replaced"
      })
  void inconsistentHistoryOrProjectionNeverAuthorizesAnotherAttempt(String failure)
      throws Exception {
    var g = activate(A, "first", 5, 4);
    var lease = reserve(pending("first", g));
    var op = ledger.claim(lease, 1, PAYLOAD, NOW);
    ledger.observeTerminal(lease, op.id(), "receipt", 14L, NOW);
    var next = pending("manual", null);
    verifyHistory();
    verifyHistory();
    long last = Long.parseLong(scalar("SELECT serial FROM delegation_grant_books"));
    switch (failure) {
      case "ceiling" -> change("UPDATE delegation_grant_books SET ceiling=99");
      case "exposure" -> change("UPDATE delegation_exposure SET max_active=99");
      case "route" -> change("UPDATE delegation_verified_plan_routes SET registration='another'");
      case "serial" -> change("UPDATE delegation_grant_books SET serial=serial-1");
      case "revision" -> change("UPDATE delegation_grant_authorities SET revision=0");
      case "review" -> change("UPDATE delegation_grant_authorities SET review=NULL");
      case "revoked" -> change("UPDATE delegation_grants SET revoked=1");
      case "active" -> {
        ledger.revokeGrant(g.selection().lineage());
        change("UPDATE delegation_grant_authorities SET state='ACTIVE'");
        change("UPDATE delegation_grants SET revoked=0");
      }
      case "debit" -> change("DELETE FROM delegation_grant_debits");
      case "reservation" ->
          change("UPDATE delegation_shell_activations SET reserved=0 WHERE reserved=1");
      case "missingOperation" -> change("DELETE FROM delegation_operations");
      case "operation" -> change("UPDATE delegation_operations SET payload_digest='other'");
      case "terminal" -> change("UPDATE delegation_operations SET observed_tokens=NULL");
      case "missing" -> java.nio.file.Files.delete(witness(1));
      case "replaced" -> java.nio.file.Files.writeString(witness(last), "different");
      case "legacy" ->
          java.nio.file.Files.writeString(
              witness(1), scalar("SELECT receipt FROM delegation_grant_history WHERE serial=1"));
      default -> {
        // Simulate a partially restored table in this disposable fixture only. Ordinary
        // UPDATE/DELETE is blocked by the immutable trigger, which is restored before verification.
        String table = failure.equals("uses") ? "uses" : "history";
        String trigger = "lock_delegation_grant_" + table + "_UPDATE";
        String ddl = scalar("SELECT sql FROM sqlite_schema WHERE name='" + trigger + "'");
        db.transaction(c -> {
          try (var st = c.createStatement()) {
            st.execute("DROP TRIGGER " + trigger);
            st.executeUpdate(
                switch (failure) {
                  case "uses" -> "UPDATE delegation_grant_uses SET activation='other'";
                  case "receipt" ->
                      "UPDATE delegation_grant_history SET receipt='other' WHERE action='claim'";
                  default ->
                      "UPDATE delegation_grant_history SET actor='another' WHERE action='claim'";
                });
            st.execute(ddl);
            GrantSchema.verify(c);
          }
          return null;
        });
      }
    }
    assertThatThrownBy(this::verifyHistory)
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThatThrownBy(() -> reserve(next)).isInstanceOf(RuntimeException.class);
    assertThat(scalar("SELECT reserved FROM delegation_shell_activations WHERE run='manual'"))
        .isEqualTo("0");
  }

  @Test
  void databaseFailureAfterWitnessCannotBeRetriedOrResealed() throws Exception {
    var book = new GrantBook(db);
    activate(A, "first", 5, 2);
    var v = candidate(A, "first", "first");
    assertThatThrownBy(() ->
            db.transaction(c -> {
              GrantBook.verify(db, c, PAYER);
              SqliteDelegationLedger.update(c, "UPDATE delegation_grant_books SET ceiling=3");
              GrantBook.append(db, c, PAYER, null, "limit", "manager", "shrink", NOW, "3");
              throw new java.io.IOException("after witness, before commit");
            }))
        .isInstanceOf(IllegalStateException.class);
    String orphan = java.nio.file.Files.readString(witness(3));
    assertThat(scalar("SELECT ceiling FROM delegation_grant_books")).isEqualTo("5");
    assertThatThrownBy(() -> book.changeLimit(v, 2, 3, 5, "manager", "retry", NOW))
        .isInstanceOf(RuntimeException.class);
    assertThat(java.nio.file.Files.readString(witness(3))).isEqualTo(orphan);
    assertThatThrownBy(this::verifyHistory).isInstanceOf(RuntimeException.class);
  }

  @Test
  void mismatchedProofStillAcceptsLateEvidenceAndBlocksAdoption() throws Exception {
    var g = activate(A, "first", 4, 3);
    var l = reserve(pending("prior", g));
    var op = ledger.claim(l, 1, PAYLOAD, NOW);
    change("UPDATE delegation_grant_books SET ceiling=77");
    ledger.observeTerminal(l, op.id(), "evidence", 19L, NOW);
    assertThatThrownBy(() ->
            ledger.adoptProtected(
                l,
                op.id(),
                "validation",
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC),
                Runnable::run))
        .isInstanceOf(RuntimeException.class);
    ledger.stop(A, l.attempt());
    ledger.revokeGrant(g.selection().lineage());
    assertThat(
            scalar(
                "SELECT count(*) FROM delegation_operations WHERE validated_ref IS NULL AND observed_tokens=19"))
        .isEqualTo("1");
    assertThatThrownBy(this::verifyHistory).isInstanceOf(RuntimeException.class);
  }

  @Test
  void managementReviewAloneCannotSupplyAnExecutionPolicy() throws Exception {
    gate.close();
    gate = new StorageMigrationCoordinator(root);
    gate.prepare();
    assertThatThrownBy(() -> activate(A, "first", 8, 2))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThat(scalar("SELECT count(*) FROM delegation_grant_books")).isEqualTo("0");
  }

  @Test
  void reducingAnExecutionCapNeverRewritesApprovedCapacityChargesOrHolds() {
    var book = new GrantBook(db);
    var first = activate(A, "first", 8, 8);
    var v = candidate(A, "first", "first");
    long serial = ((Number) book.compare(v).get("serial")).longValue();
    assertThatThrownBy(() -> book.changeLimit(v, serial, 11, 10, "actor", "raise", NOW))
        .isInstanceOf(RuntimeException.class);
    for (int i = 0; i < 4; i++) {
      var l = reserve(pending("paid-" + i, null));
      var op = ledger.claim(l, 1, PAYLOAD, NOW);
      ledger.observeTerminal(l, op.id(), "proof-" + i, 1L, NOW);
    }
    var ready = reserve(pending("ready", first));
    var manual = reserve(pending("manual", null));
    book.publishPolicy(PAYER, 2, 3, NOW);
    assertThatThrownBy(() -> ledger.claim(ready, 1, PAYLOAD, NOW))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> ledger.claim(manual, 1, PAYLOAD, NOW))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> reserve(pending("extra", null))).isInstanceOf(RuntimeException.class);
    var view = book.list(A, null, NOW).getFirst();
    assertThat(view)
        .containsEntry("overLimit", true)
        .containsEntry("ceiling", 8L)
        .containsEntry("effectiveCeiling", 3L);
    var totals = (java.util.Map<?, ?>) view.get("shared");
    assertThat(totals.get("reserved")).isEqualTo(2);
    assertThat(totals.get("spent")).isEqualTo(4);
    book.publishPolicy(PAYER, 3, 19, NOW);
    assertThat(book.compare(v))
        .containsEntry("effectiveCeiling", 8L)
        .containsEntry("executionLimit", 19);
    verifyHistory();
  }

  @Test
  void rebootAndFailedOrReplayedPolicyUpdatesLeaveNoFallback() throws Exception {
    var book = new GrantBook(db);
    var l = reserve(pending("ready", activate(A, "first", 8, 2)));
    book.publishPolicy(PAYER, 2, 4, NOW);
    gate.close();
    gate = new StorageMigrationCoordinator(root);
    gate.prepare();
    assertThat(book.list(A, null, NOW).getFirst()).containsEntry("currentPolicy", "UNVERIFIED");
    assertThatThrownBy(() -> book.publishPolicy(PAYER, 2, 10, NOW))
        .isInstanceOf(RuntimeException.class);
    book.publishPolicy(PAYER, 3, 4, NOW);
    assertThatThrownBy(() -> book.publishPolicy(PAYER, 1, 9, NOW))
        .isInstanceOf(RuntimeException.class);
    assertThat(book.list(A, null, NOW).getFirst()).containsEntry("currentPolicy", "UNVERIFIED");
    assertThatThrownBy(() -> ledger.claim(l, 1, PAYLOAD, NOW)).isInstanceOf(RuntimeException.class);
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
    verifyHistory();
  }

  @Test
  void shrinkAtTransportFencePreservesTheSingleDebitAndExposure() {
    var l = reserve(pending("ready", activate(A, "first", 8, 2)));
    var seen = new java.util.concurrent.atomic.AtomicInteger();
    assertThatThrownBy(() ->
            ledger.handoff(
                l,
                1,
                PAYLOAD,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC),
                () -> {
                  if (seen.incrementAndGet() == 2)
                    new GrantBook(db).publishPolicy(PAYER, 2, 0, NOW);
                },
                () -> {
                  throw new AssertionError("transport must remain closed");
                }))
        .isInstanceOf(RuntimeException.class);
    assertThat(seen).hasValue(2);
    assertThat(scalar("SELECT state FROM delegation_operations")).isEqualTo("POSSIBLE");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
    verifyHistory();
  }

  @Test
  void shrinkAfterDispatchKeepsTerminalEvidenceWithoutAdopting() throws Exception {
    var l = reserve(pending("ready", activate(A, "first", 8, 2)));
    sendOnce(l);
    new GrantBook(db).publishPolicy(PAYER, 2, 0, NOW);
    String op = scalar("SELECT id FROM delegation_operations");
    ledger.observeTerminal(l, op, "proof", 17L, NOW);
    assertThatThrownBy(() ->
            ledger.adoptProtected(
                l,
                op,
                "validation",
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC),
                Runnable::run))
        .isInstanceOf(RuntimeException.class);
    assertThat(scalar("SELECT observed_tokens FROM delegation_operations")).isEqualTo("17");
    verifyHistory();
  }

  @Test
  void unknownLegacyScopeHoldsEveryPlanRouteEvenAfterOwnerCancellation() throws Exception {
    ledger.registerGrant(
        new SqliteDelegationLedger.StandingGrant(
            "original",
            SqliteDelegationLedger.grantBinding(A, plan("one")),
            "decision",
            1,
            2,
            NOW.plusSeconds(90)));
    change(
        "INSERT INTO delegation_grant_requests VALUES('original','a','s','local-shell','former','revision','digest','boot','run',1)");
    gate.close();
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = c.createStatement()) {
      st.execute("DELETE FROM storage_migrations WHERE version>36");
      st.execute("PRAGMA user_version=36");
    }
    gate = new StorageMigrationCoordinator(root);
    gate.prepare();
    var book = new GrantBook(db);
    var view = book.list(A, null, NOW).getFirst();
    assertThat(view)
        .containsEntry("holdScope", "ALL_PLAN")
        .containsEntry("releaseAvailable", false)
        .containsEntry("shared", java.util.Map.of("status", "UNATTRIBUTED"));
    assertThat(book.list(new SqliteDelegationLedger.Scope("other", "s", "local-shell"), null, NOW))
        .isEmpty();
    assertThatThrownBy(
            () -> book.select(candidate(A, "renamed", "read"), "some", null, true, "boot", NOW))
        .isInstanceOf(RuntimeException.class);
    ledger.revokeGrant(book.cancellable(A, "former", "revision", null));
    book.publishPolicy(PAYER, 1, 10, NOW);
    assertThatThrownBy(() -> activate(A, "alternate", 5, 2)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() ->
            db.transaction(c -> {
              GrantSchema.ready(c, "plan-" + PAYLOAD);
              return null;
            }))
        .isInstanceOf(RuntimeException.class);
    db.transaction(c -> {
      GrantSchema.ready(c, "copilot-" + PAYLOAD);
      GrantSchema.ready(c, "anthropic-api-shared");
      return null;
    });
    assertThat(scalar("SELECT state FROM delegation_grant_authorities"))
        .isEqualTo("LEGACY_UNRESOLVED");
    assertThat(scalar("SELECT revoked FROM delegation_grants")).isEqualTo("1");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_versions")).isEqualTo("0");
  }

  @Test
  void restoredStopCannotReleaseCapacityOrResurrectAnAttempt() {
    var l = reserve(pending("first", activate(A, "first", 1, 1)));
    ledger.stop(A, l.attempt());
    verifyHistory();
    change("UPDATE delegation_attempts SET state='READY'");
    assertThatThrownBy(this::verifyHistory).isInstanceOf(RuntimeException.class);
  }

  @Test
  void emergencyDisableAndDenialPreserveTheVerifiedReservationAndExposure() {
    var l = reserve(pending("ready", activate(A, "first", 5, 2)));
    var op = ledger.claim(l, 1, PAYLOAD, NOW);
    new PlanSafetyControls(db).manage("disable", "external", null, null, () -> "config");
    assertThat(scalar("SELECT state FROM delegation_attempts")).isEqualTo("UNKNOWN");
    assertThat(scalar("SELECT state FROM delegation_operations")).isEqualTo("POSSIBLE");
    verifyHistory();
    ledger.denyExposureScope(PAYER);
    verifyHistory();
    ledger.observeTerminal(l, op.id(), "late", 3L, NOW);
    verifyHistory();
    assertThat(scalar("SELECT observed_tokens FROM delegation_operations")).isEqualTo("3");
    assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
    change("UPDATE delegation_exposure SET denied=0");
    assertThatThrownBy(this::verifyHistory).isInstanceOf(RuntimeException.class);
  }

  @Test
  void oldReceiptOnlyJournalRemainsHeldAfterUpgradeAndReopen() throws Exception {
    var grant = activate(A, "first", 5, 2);
    var lease = reserve(pending("issued", grant));
    var op = ledger.claim(lease, 1, PAYLOAD, NOW);
    var manifest = scalar("SELECT contents FROM delegation_grant_manifest WHERE version=37");
    var receipt = scalar("SELECT receipt FROM delegation_grant_history WHERE serial=1");
    gate.close();
    // Simulate the old, receipt-only proof. The separate JVM probe also uses real v37 DDL.
    java.nio.file.Files.writeString(witness(1), receipt);
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = c.createStatement()) {
      st.execute("DELETE FROM storage_migrations WHERE version>37");
      st.execute("PRAGMA user_version=37");
    }
    for (int n = 0; n < 2; n++) {
      gate = new StorageMigrationCoordinator(root);
      assertThat(gate.prepare().backup() != null).isEqualTo(n == 0);
      assertThatThrownBy(() -> new GrantBook(db).publishPolicy(PAYER, 2, 5, NOW))
          .isInstanceOf(RuntimeException.class);
      assertThat(java.nio.file.Files.readString(witness(1))).isEqualTo(receipt);
      assertThat(scalar("SELECT id FROM delegation_operations WHERE state='POSSIBLE'"))
          .isEqualTo(op.id());
      assertThat(scalar("SELECT decision FROM delegation_grant_versions"))
          .isEqualTo(grant.decision());
      assertThat(scalar("SELECT count(*) FROM delegation_grant_debits")).isEqualTo("1");
      assertThat(scalar("SELECT contents FROM delegation_grant_manifest WHERE version=37"))
          .isEqualTo(manifest);
      gate.close();
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "manual",
        "dag",
        "policy",
        "claimed",
        "late",
        "timer-manual",
        "timer-dag",
        "timer-timer",
        "timer-claimed",
        "timer-late",
        "timer-policy",
        "dot-dot",
        "dot-timer",
        "dot-manual",
        "dot-dag",
        "dot-claimed",
        "dot-late",
        "dot-policy"
      })
  void dagAndConcurrentCallersCannotSplitTheLastSharedSlot(String kind) throws Exception {
    lastSharedSlot(
        kind.startsWith("timer-"),
        kind.startsWith("dot-"),
        kind.replace("timer-", "").replace("dot-", ""));
  }

  private void lastSharedSlot(boolean scheduled, boolean dot, String race) throws Exception {
    var grant = activate(A, "first", 2, 2);
    var second =
        race.equals("timer")
            ? activate(
                new SqliteDelegationLedger.Scope("b", "other", "local-shell"), "second", 2, 2)
            : grant;
    var prior = reserve(pending("spent", null));
    var operation = ledger.claim(prior, 1, PAYLOAD, NOW);
    ledger.observeTerminal(prior, operation.id(), "evidence", null, NOW);
    ledger.stop(A, prior.attempt());
    var data =
        new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:sqlite:" + base.resolve("checkpoint.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            data, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    var sql = dev.mikoto2000.rei.temporal.ScheduleFixture.writer(data);
    var start = new java.util.concurrent.CyclicBarrier(2);
    var sent = new java.util.concurrent.atomic.AtomicInteger();
    var parent = dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget.forFixedPlan(2, 2, 0);
    try (var boot =
            new ParentBoot(
                db,
                repo.parentOrigin(),
                java.nio.file.Files.createDirectory(base.resolve("proof")));
        var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var roots = new java.util.ArrayList<ParentActivation>();
      var closing = new java.util.concurrent.atomic.AtomicBoolean();
      if (scheduled || race.equals("timer"))
        new dev.mikoto2000.rei.temporal.PersistentAgentScheduler(
            data, java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
      for (int i = 0;
          i < (race.equals("dag") || race.equals("timer") || race.equals("dot") ? 2 : 1);
          i++) {
        boolean fixed = dot && (i == 0 || race.equals("dot"));
        var task = "task" + i;
        var run = "run" + i;
        sql.sql("INSERT INTO checkpoint_heads(project,task,revision) VALUES('a',?,1)")
            .param(task)
            .update();
        sql.sql(
                "INSERT INTO checkpoint_revisions(project,task,revision,event,snapshot,created) VALUES('a',?,1,'start',?,'now')")
            .params(
                task,
                "{\"sessionId\":\"s\",\"runId\":\""
                    + run
                    + "\",\"originalRunId\":\""
                    + run
                    + "\",\"status\":\""
                    + (fixed ? "WAITING" : "RUNNING")
                    + "\"}")
            .update();
        if (!fixed) assertThat(repo.acquire("a", task, run)).isTrue();
        var graph =
            fixed
                ? boot.openDot(
                    "a",
                    "s",
                    run,
                    task,
                    ParentActivation.digest(task),
                    ParentActivation.digest(run),
                    () -> {
                      if (closing.get())
                        throw new java.util.concurrent.CancellationException("closing");
                    })
                : scheduled && i == 0 || race.equals("timer")
                    ? firing(boot, sql, i == 0 ? A : second.owner(), run, closing)
                    : boot.openDag(
                        "a",
                        "s",
                        run,
                        task,
                        "graph" + i,
                        "revision",
                        () -> {
                          if (closing.get())
                            throw new java.util.concurrent.CancellationException("closing");
                        });
        graph.registerNodes(
            java.util.List.of(
                new dev.mikoto2000.rei.toolcontract.ParentCommands.Call(
                    "node",
                    "delegateTask",
                    """
                    {"backendId":"chatgpt-plan","agent":"agent","task":"first","accountRef":"default","modelId":"model","sourceRefs":["a"],"expectedOutput":"ok"}
                    """)));
        roots.add(graph);
      }
      java.util.function.Supplier<String> compete =
          () -> {
            var child = ParentActivation.current();
            var attempt =
                child == null
                    ? pending("manual", null)
                    : pending(
                        child.child(),
                        child.rootId().equals(roots.getFirst().root()) ? grant : second);
            try {
              start.await(10, java.util.concurrent.TimeUnit.SECONDS);
              var lease = reserve(attempt, parent);
              if (race.equals("claimed")) {
                var checks = new java.util.concurrent.atomic.AtomicInteger();
                assertThatThrownBy(() ->
                        ledger
                            .forParent(child)
                            .handoff(
                                lease,
                                1,
                                PAYLOAD,
                                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC),
                                () -> {
                                  if (checks.incrementAndGet() == 2) closing.set(true);
                                },
                                sent::incrementAndGet))
                    .isInstanceOf(java.util.concurrent.CancellationException.class);
                assertThat(checks).hasValue(2);
                roots.getFirst().stop();
              } else if (race.equals("policy")) {
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                assertThatThrownBy(() -> sendOnce(lease)).isInstanceOf(RuntimeException.class);
              } else {
                sendOnce(lease);
                sent.incrementAndGet();
                if (race.equals("late")) {
                  roots.getFirst().stop();
                  var id = scalar("SELECT id FROM delegation_operations WHERE state='POSSIBLE'");
                  ledger.observeTerminal(lease, id, "late", 17L, NOW);
                  if (scheduled || dot) ledger.observeTerminal(lease, id, "late", 17L, NOW);
                  assertThat(scalar("SELECT sum(observed_tokens) FROM delegation_operations"))
                      .isEqualTo("17");
                  assertThatThrownBy(child::adopt).isInstanceOf(RuntimeException.class);
                }
              }
            } catch (dev.mikoto2000.rei.toolcontract.DelegationProblem denied) {
              if (race.equals("policy")) throw denied;
            } catch (Exception error) {
              throw new AssertionError(error);
            }
            throw new java.util.concurrent.CancellationException("stop at handoff");
          };
      var workers =
          java.util.List.of(0, 1).stream()
              .map(i ->
                  pool.submit(() -> {
                    try {
                      if (i < roots.size()) roots.get(i).invoke(0, compete);
                      else if (race.equals("manual")) compete.get();
                      else {
                        start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        if (!race.equals("policy")) return null;
                        start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        boot.change(() -> {
                          new GrantBook(db).publishPolicy(PAYER, 2, 0, NOW);
                          return null;
                        });
                        start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                      }
                    } catch (java.util.concurrent.CancellationException expected) {
                      return null;
                    }
                    return null;
                  }))
              .toList();
      for (var worker : workers) worker.get(30, java.util.concurrent.TimeUnit.SECONDS);
      boolean stopped = race.equals("policy");
      assertThat(sent).hasValue(stopped || race.equals("claimed") ? 0 : 1);
      if (race.equals("claimed"))
        assertThat(scalar("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"))
            .isEqualTo("1");
      assertThat(
              scalar(
                  "SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1 OR version=1"))
          .isEqualTo("0");
      assertThat(parent.remaining()).isOne();
      assertThat(scalar("SELECT count(*) FROM delegation_operations"))
          .isEqualTo(stopped ? "1" : "2");
      assertThat(scalar("SELECT count(*) FROM delegation_grant_debits"))
          .isEqualTo(
              scalar(
                  "SELECT count(*) FROM delegation_parent_admissions a JOIN delegation_operations o ON a.attempt=o.attempt_id WHERE a.path IN ('dag','scheduler','dot')"));
      assertThat(scalar("SELECT count(*) FROM delegation_shell_activations WHERE reserved<>0"))
          .isEqualTo("2");
    }
  }

  // Supply the C lease at this boundary. ScheduleFixture covers the corresponding product writer.
  private ParentActivation firing(
      ParentBoot boot,
      org.springframework.jdbc.core.simple.JdbcClient sql,
      SqliteDelegationLedger.Scope scope,
      String run,
      java.util.concurrent.atomic.AtomicBoolean closing) {
    String receipt = ParentActivation.digest(run);
    sql.sql(
            "INSERT INTO agent_schedules(id,created,due,action,session,project,root,status,run) VALUES(?,0,1,'review',?,?,'root','RUNNING',?)")
        .params(run, scope.session(), scope.project(), run)
        .update();
    sql.sql(
            "INSERT INTO agent_schedule_bindings(id,revision,service,delegator,policy,expires,zone,total,due) VALUES(?,'rev','rei-scheduler','local-shell','policy',99,'UTC',2,1)")
        .param(run)
        .update();
    sql.sql(
            "INSERT INTO agent_schedule_firings(id,generation,due,started,run,revision,receipt,state,root) VALUES(?,1,1,1,?,'rev',?,'DISPATCHING',?)")
        .params(run, run, receipt, receipt)
        .update();
    return boot.openFiring(
        scope.project(),
        scope.session(),
        run,
        receipt,
        "scheduler/v1/" + receipt,
        () -> {
          if (closing.get()) throw new java.util.concurrent.CancellationException("closing");
        });
  }
}
