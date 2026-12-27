package dev.mikoto2000.rei.temporal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.ScheduledReview;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class ScheduleFixture implements AutoCloseable {
  public static void restoreWithoutTimer(javax.sql.DataSource source) {
    org.junit.jupiter.api.Assertions.assertEquals(
        1,
        ScheduleWriter.client(source)
            .sql("DELETE FROM agent_schedules WHERE action LIKE 'dot-resume:%'")
            .update());
  }

  final StorageDatabase db;
  final AgentRunContext owner;
  final Path proof;
  final DriverManagerDataSource source;
  final JdbcClient c;
  final PersistentCheckpointRepository checkpoints;
  ParentBoot boot;
  final PersistentAgentScheduler timers;
  final AgentScheduleDispatcher dispatcher;
  final ScheduleDelegations service;
  volatile Instant now = Instant.parse("2026-12-17T00:00:00Z");
  private final java.util.concurrent.atomic.AtomicBoolean loseRootReply =
      new java.util.concurrent.atomic.AtomicBoolean();
  boolean cron;
  volatile boolean revoked;
  AgentRunContext viewer;
  String id;

  public ScheduleFixture(Path root, StorageDatabase db, AgentRunContext owner) throws Exception {
    this(
        db,
        owner,
        Files.createDirectory(root.resolve("schedule-proof")),
        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("timer.db")),
        null,
        null,
        java.util.Set.of(owner),
        Runnable::run);
  }

  ScheduleFixture(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      SchedulePerformance performance,
      java.util.Set<AgentRunContext> owners,
      java.util.concurrent.Executor executor)
      throws java.io.IOException {
    this(
        db,
        owner,
        Files.createDirectory(root.resolve("schedule-proof")),
        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("timer.db")),
        null,
        performance,
        owners,
        executor);
  }

  private ScheduleFixture(
      StorageDatabase db,
      AgentRunContext owner,
      Path proof,
      DriverManagerDataSource source,
      ParentBoot shared,
      SchedulePerformance performance,
      java.util.Set<AgentRunContext> owners,
      java.util.concurrent.Executor executor)
      throws java.io.IOException {
    this.db = db;
    this.owner = owner;
    viewer = owner;
    this.proof = proof;
    this.source = source;
    c = ScheduleWriter.client(source);
    checkpoints = new PersistentCheckpointRepository(source, new CheckpointProperties());
    boot = shared == null ? new ParentBoot(db, checkpoints.parentOrigin(), proof) : shared;
    Clock clock =
        new Clock() {
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
          }

          public Instant instant() {
            return now;
          }
        };
    timers =
        performance == null
            ? new PersistentAgentScheduler(source, clock)
            : new PersistentAgentScheduler(source, clock) {
              @Override
              public java.util.Optional<Entry> claimDue() {
                var result = performance.time("claim", super::claimDue);
                result.ifPresent(performance::claimReturned);
                return result;
              }

              @Override
              public void finish(Entry claim, String state, String detail) {
                performance.time("timer.finish", () -> super.finish(claim, state, detail));
              }
            };
    dispatcher =
        new AgentScheduleDispatcher(
            timers,
            new AgentSchedulerProperties(true),
            new ToolPermissionProperties(true, null, null, null),
            (e, done) -> {
              if (performance == null) throw new AssertionError("chat fallback");
              performance.ordinaryFake(e, done);
            });
    service =
        new ScheduleDelegations(
            timers,
            boot,
            () -> viewer,
            (who, actor, policy) -> {
              if (revoked
                  || !owners.contains(who)
                  || !actor.equals("rei-scheduler")
                  || !policy.equals("policy1")) throw new IllegalStateException("revoked");
            },
            executor);
  }

  public static Runnable preparePerformance(
      StorageDatabase db,
      AgentRunContext owner,
      DriverManagerDataSource data,
      ParentBoot boot,
      DelegationAdministration administration,
      String agent)
      throws Exception {
    var timer =
        new ScheduleFixture(
            db, owner, null, data, boot, null, java.util.Set.of(owner), Runnable::run);
    timer.schedule(ScheduledReview.local(owner, administration, boot, agent, "Inspect"));
    return () -> {
      timer.dispatcher.tick();
      assertThat(timer.service.show(timer.id)).containsEntry("status", "ARMED");
      assertThat(
              timer
                  .c
                  .sql("SELECT count(*) FROM agent_schedule_firings WHERE state='COMPLETED'")
                  .query(Integer.class)
                  .single())
          .isOne();
    };
  }

  public static JdbcClient writer(javax.sql.DataSource source) {
    return ScheduleWriter.client(source);
  }

  public static Runnable competitor(
      StorageDatabase db,
      AgentRunContext owner,
      DriverManagerDataSource data,
      ParentBoot shared,
      dev.mikoto2000.rei.toolcontract.ParentCommands.Review review) {
    final ScheduleFixture timer;
    try {
      timer =
          new ScheduleFixture(
              db, owner, null, data, shared, null, java.util.Set.of(owner), Runnable::run);
    } catch (java.io.IOException error) {
      throw new java.io.UncheckedIOException(error);
    }
    timer.schedule(review);
    return () -> {
      timer.dispatcher.tick();
      assertThat(timer.count(ROOTS)).isEqualTo(2);
      assertThat(timer.count(CHILDREN + " AND adopted=1")).isZero();
      assertThat(
              timer.count(
                  "SELECT count(*) FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler')"))
          .isZero();
      assertThat(
              timer.count(
                  "SELECT count(*) FROM delegation_grant_debits WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler')"))
          .isZero();
      assertThat(timer.service.show(timer.id).toString()).contains("UNKNOWN");
    };
  }

  public void close() throws java.io.IOException {
    boot.close();
  }

  int count(String sql) {
    return db.read(connection -> {
      try (var s = connection.createStatement();
          var rows = s.executeQuery(sql)) {
        rows.next();
        return rows.getInt(1);
      }
    });
  }

  void schedule(dev.mikoto2000.rei.toolcontract.ParentCommands.Review review) {
    id =
        service.register(
            review,
            "policy1",
            now.plusSeconds(3600),
            action ->
                cron
                    ? timers.scheduleCron(
                        "0 * * * * *", "Asia/Tokyo", 2, action, owner.conversationId())
                    : timers.scheduleInterval(
                        Duration.ofMinutes(1), 2, action, owner.conversationId()));
    assertThat(timers.list(owner.projectId())).isEmpty();
    assertThatThrownBy(() -> timers.activate(owner.projectId(), id))
        .isInstanceOf(RuntimeException.class);
    viewer = new AgentRunContext("other", "other", owner.projectRoot(), owner.projectId());
    assertThatThrownBy(() -> service.show(id)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> service.activate(id)).isInstanceOf(RuntimeException.class);
    viewer = owner;
    service.activate(id);
    now = now.plusSeconds(600);
  }

  static final String ROOTS = "SELECT count(*) FROM delegation_parent_roots";
  static final String CHILDREN =
      "SELECT count(*) FROM delegation_parent_admissions WHERE path='scheduler'";
  static final String RUN = "SELECT run FROM agent_schedule_firings WHERE generation=1";

  public void http(
      dev.mikoto2000.rei.delegationplan.PlanShellExecution plans,
      dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input,
      Path source,
      java.util.List<String> wire,
      java.util.concurrent.atomic.AtomicReference<Runnable> onReceipt,
      String mode,
      Runnable shrink,
      java.util.concurrent.Callable<?> revoke)
      throws Exception {
    if (mode.equals("wrong")) {
      assertThatThrownBy(() -> plans.scheduled(owner, boot, input))
          .isInstanceOf(RuntimeException.class);
      assertThat(wire).hasSize(2);
      assertThat(count(ROOTS)).isZero();
      return;
    }
    var fixed = plans.scheduled(owner, boot, input);
    if (mode.startsWith("prior")) {
      schedule(
          new dev.mikoto2000.rei.toolcontract.ParentCommands.Review(
              fixed.owner(),
              fixed.input(),
              fixed.binding(),
              fixed.current(),
              (run, child, current) -> {
                if (wire.size() == 3) damage(mode);
                return fixed.execute().run(run, child, current);
              }));
    } else schedule(fixed);
    Files.writeString(source, "changed-after-selection");
    if (mode.equals("policy")) shrink.run();
    if (mode.equals("revoke")) revoke.call();
    if (mode.equals("stop"))
      onReceipt.set(() -> service.stop(id, c.sql(RUN).query(String.class).single()));
    var replay = mode.equals("lifetime") ? timers.claimDue().orElseThrow() : null;
    if (replay == null) dispatcher.tick();
    else service.dispatch(replay, () -> {});
    var run = c.sql(RUN).query(String.class).single();
    var first = service.reconcile(id, run);
    int issued = java.util.Set.of("policy", "revoke").contains(mode) ? 0 : 1;
    assertThat(wire).as(mode + " " + first).hasSize(2 + issued);
    if (issued == 1)
      assertThat(wire.getLast()).contains("original").doesNotContain("changed-after-selection");
    boolean ok = java.util.Set.of("ok", "lifetime").contains(mode);
    if (ok) assertThat(first.toString()).contains("MATCHED", "scheduler", "34");
    if (mode.startsWith("prior")) {
      assertThat(first.toString()).contains("MATCHED", "34");
      now = now.plusSeconds(120);
      dispatcher.tick();
      assertThat(wire).hasSize(3);
      assertThat(count(CHILDREN + " AND adopted=1")).isOne();
      assertThat(
              count(
                  "SELECT count(*) FROM delegation_grant_debits WHERE activation IN (SELECT root FROM delegation_parent_roots)"))
          .isOne();
      assertThat(
              count(
                  "SELECT count(*) FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler')"))
          .isOne();
      return;
    }
    if (mode.equals("disconnect")) {
      assertThat(first.toString()).contains("UNKNOWN", "unconfirmedExternal=1");
      service.acknowledge(id, run);
      assertThat(service.show(id).toString())
          .contains("FAILED", "UNKNOWN", "unconfirmedExternal=1");
    }
    service.reconcile(id, run);
    if (replay != null) service.dispatch(replay, () -> {});
    assertThat(wire).hasSize(2 + issued);
    now = now.plusSeconds(120);
    dispatcher.tick();
    int total = mode.equals("ok") ? 2 : issued;
    assertThat(wire).as(service.show(id).toString()).hasSize(2 + total);
    assertThat(
            count(
                "SELECT count(*) FROM delegation_grant_debits d JOIN delegation_parent_admissions a ON a.attempt=d.attempt_id AND a.root=d.activation WHERE a.path='scheduler'"))
        .isEqualTo(total);
    assertThat(
            count(
                "SELECT count(*) FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler')"))
        .isEqualTo(total);
    assertThat(count(CHILDREN + " AND adopted=1 AND version=1")).isEqualTo(ok ? total : 0);
    assertThat(
            c.sql("SELECT count(*) FROM agent_schedule_history WHERE status='COMPLETED'")
                .query(Integer.class)
                .single())
        .isEqualTo(ok ? total : 0);
  }

  public static void local(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      DelegationAdministration admin,
      AtomicInteger calls,
      String mode,
      java.util.concurrent.atomic.AtomicReference<Runnable> duringStream)
      throws Exception {
    var storage = mode.equals("rootReply") ? org.mockito.Mockito.spy(db) : db;
    try (var f = new ScheduleFixture(root, storage, owner)) {
      if (mode.equals("rootReply")) {
        org.mockito.Mockito.doAnswer(
                call -> {
                  Object result = call.callRealMethod();
                  if (f.loseRootReply.compareAndSet(true, false))
                    throw new IllegalStateException("S reply lost");
                  return result;
                })
            .when(storage)
            .transaction(org.mockito.ArgumentMatchers.any());
      }
      var review = ScheduledReview.local(owner, admin, f.boot, "review", "Inspect");
      if (mode.equals("cSnapshot") || mode.equals("sSnapshot")) {
        f.restoreOneStore(review, root, mode, calls);
        return;
      }
      if (mode.equals("active")) {
        f.holdBeforeSubscription(review);
        assertThat(calls).hasValue(0);
        return;
      }
      if (mode.startsWith("dst")
          || mode.equals("missed")
          || mode.equals("rollback")
          || mode.equals("competing")) {
        f.timeCases(review, mode, calls);
        return;
      }
      if (mode.startsWith("prior")) {
        f.schedule(
            new dev.mikoto2000.rei.toolcontract.ParentCommands.Review(
                review.owner(),
                review.input(),
                review.binding(),
                review.current(),
                (run, child, current) -> {
                  if (calls.get() == 1) {
                    f.damage(mode);
                  }
                  return review.execute().run(run, child, current);
                }));
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        f.now = f.now.plusSeconds(60);
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        assertThat(f.count(CHILDREN + " AND adopted=1")).isOne();
        return;
      }
      if (mode.equals("cancelInFlight")) {
        f.schedule(
            new dev.mikoto2000.rei.toolcontract.ParentCommands.Review(
                review.owner(),
                review.input(),
                review.binding(),
                review.current(),
                (run, child, current) -> {
                  f.cancelDuringCheck(current);
                  return review.execute().run(run, child, current);
                }));
        f.dispatcher.tick();
        f.now = f.now.plusSeconds(120);
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        assertThat(f.count(CHILDREN + " AND adopted=1 AND local_calls=1 AND local_tokens=80"))
            .isOne();
        assertThat(f.service.show(f.id))
            .containsEntry("status", "COMPLETED")
            .containsEntry("futureCancelled", true);
        return;
      }
      if (mode.startsWith("changing")) {
        f.schedule(review);
        int previous = mode.equals("changingNext") ? 1 : 0;
        if (previous == 1) {
          f.dispatcher.tick();
          f.now = f.now.plusSeconds(60);
        }
        var changing = new java.util.concurrent.CountDownLatch(1);
        var done = new java.util.concurrent.CompletableFuture<Void>();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
          var worker =
              pool.submit(() ->
                  f.boot.change(() -> {
                    changing.countDown();
                    done.join();
                    return true;
                  }));
          try {
            assertThat(changing.await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            f.dispatcher.tick();
          } finally {
            done.complete(null);
          }
          assertThat(worker.get(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        assertThat(f.count(ROOTS)).isEqualTo(previous);
        assertThat(calls).hasValue(previous);
        assertThat(f.service.show(f.id))
            .containsEntry("status", "FAILED")
            .containsEntry("held", false);
        f.schedule(review);
        f.dispatcher.tick();
        assertThat(calls).hasValue(previous + 1);
        return;
      }
      if (mode.equals("nestedRegistration")) {
        f.timers.receipts.tx.executeWithoutResult(status -> {
          assertThatThrownBy(() -> f.schedule(review)).isInstanceOf(IllegalStateException.class);
          status.setRollbackOnly();
        });
        assertThat(f.service.list()).isEmpty();
        return;
      }
      f.cron = mode.equals("cron");
      f.schedule(review);
      if (mode.equals("nestedDispatch")) {
        f.timers.receipts.tx.executeWithoutResult(status -> {
          f.dispatcher.tick();
          status.setRollbackOnly();
        });
        assertThat(calls).hasValue(0);
        assertThat(f.count(ROOTS)).isZero();
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        return;
      }
      if (mode.startsWith("closed")) {
        var claim = mode.equals("closedClaim") ? f.timers.claimDue().orElseThrow() : null;
        f.boot.close();
        if (claim == null) {
          f.dispatcher.tick();
          assertThat(f.c.sql("SELECT status FROM agent_schedules").query(String.class).single())
              .isEqualTo("ARMED");
        } else {
          f.service.dispatch(claim, () -> {});
          assertThat(
                  f.c.sql("SELECT state FROM agent_schedule_firings").query(String.class).single())
              .isEqualTo("CLAIMED");
        }
        f.boot = new ParentBoot(f.db, f.checkpoints.parentOrigin(), f.proof);
        f.service.attach(f.boot);
        if (claim == null) f.dispatcher.tick();
        else {
          f.service.stop(f.id, claim.runId());
          f.service.acknowledge(f.id, claim.runId());
        }
        assertThat(f.service.show(f.id)).containsEntry("status", "FAILED");
        assertThat(calls).hasValue(0);
        f.schedule(ScheduledReview.local(owner, admin, f.boot, "review", "Inspect"));
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        return;
      }
      if (mode.startsWith("show") || mode.equals("upgrade")) {
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        assertThat(f.service.show(f.id)).containsEntry("held", false);
        switch (mode) {
          case "showChain" -> f.damage("priorBinding");
          case "showDue" -> f.c.sql("UPDATE agent_schedule_bindings SET due=due+1").update();
          case "showRemaining" ->
              f.c.sql("UPDATE agent_schedule_intervals SET remaining=2").update();
          default -> {
            f.upgrade();
            return;
          }
        }
        assertThat(f.service.show(f.id))
            .containsEntry("held", true)
            .containsEntry("selected", false);
        f.checkShell(f.c.sql(RUN).query(String.class).single(), 6);
        return;
      }
      if (mode.equals("afterSubscription")) {
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        duringStream.set(() -> f.damage("priorSeal"));
        f.now = f.now.plusSeconds(60);
        f.dispatcher.tick();
        assertThat(calls).hasValue(2);
        assertThat(f.count(CHILDREN + " AND adopted=1")).isOne();
        assertThat(f.count(CHILDREN + " AND local_calls=1 AND local_reserved=1")).isEqualTo(2);
        assertThat(f.service.show(f.id)).containsEntry("held", true);
        f.now = f.now.plusSeconds(120);
        f.dispatcher.tick();
        assertThat(calls).hasValue(2);
        return;
      }
      if (mode.equals("cancelLoss")) {
        f.c
            .sql(
                "CREATE TRIGGER fail BEFORE INSERT ON agent_schedule_history WHEN NEW.status='COMPLETED' BEGIN SELECT RAISE(ABORT,'fault'); END")
            .update();
        f.dispatcher.tick();
        var run = f.c.sql(RUN).query(String.class).single();
        f.service.cancel(f.id);
        assertThat(
                f.c
                    .sql("DELETE FROM agent_schedule_history WHERE status='FUTURE_CANCELLED'")
                    .update())
            .isOne();
        f.c.sql("DROP TRIGGER fail").update();
        assertThatThrownBy(() -> f.service.reconcile(f.id, run))
            .isInstanceOf(IllegalStateException.class);
        f.now = f.now.plusSeconds(120);
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        assertThat(f.count(CHILDREN + " AND adopted=1 AND local_tokens=80")).isOne();
        assertThat(f.service.show(f.id))
            .containsEntry("selected", false)
            .containsEntry("held", true);
        return;
      }
      if (java.util.Set.of(
              "restoredRoot",
              "cOnly",
              "sOnly",
              "rootReply",
              "witnessOnly",
              "missingPermit",
              "badService",
              "badDelegator",
              "badPolicy")
          .contains(mode)) {
        f.preOpen(mode, calls);
        return;
      }
      if (mode.equals("denied")) {
        f.revoked = true;
        var claim = f.timers.claimDue().orElseThrow();
        f.service.dispatch(claim, () -> {});
        f.service.dispatch(claim, () -> {});
        assertThat(f.service.show(f.id)).containsEntry("status", "FAILED");
        assertThat(f.count(ROOTS)).isZero();
        assertThat(f.count(CHILDREN)).isZero();
        assertThat(calls).hasValue(0);
        f.revoked = false;
        f.schedule(review);
        f.dispatcher.tick();
        assertThat(calls).hasValue(1);
        return;
      }
      if (mode.equals("publish") || mode.endsWith("Publish")) {
        f.handoffRace(mode, calls);
        return;
      }
      if (mode.equals("reply")) {
        var failure = new java.util.concurrent.atomic.AtomicBoolean();
        f.timers.receipts.tx.setTransactionManager(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(f.source) {
              @Override
              protected void doCommit(
                  org.springframework.transaction.support.DefaultTransactionStatus status) {
                boolean finish =
                    !failure.get()
                        && f.c
                                .sql(
                                    "SELECT count(*) FROM agent_schedule_firings WHERE state='COMPLETED'")
                                .query(Integer.class)
                                .single()
                            == 1;
                super.doCommit(status);
                if (finish) {
                  failure.set(true);
                  throw new IllegalStateException("finish reply lost");
                }
              }
            });
        f.dispatcher.tick();
        assertThat(failure).isTrue();
        var run = f.c.sql(RUN).query(String.class).single();
        f.service.reconcile(f.id, run);
        assertThat(f.service.reconcile(f.id, run))
            .containsEntry("selected", true)
            .containsEntry("remaining", 1);
        f.now = f.now.plusSeconds(60);
        f.dispatcher.tick();
        assertThat(calls).hasValue(2);
        return;
      }
      f.localScenario(mode, calls);
    }
  }

  private void restoreOneStore(
      dev.mikoto2000.rei.toolcontract.ParentCommands.Review review,
      Path root,
      String mode,
      AtomicInteger calls)
      throws Exception {
    schedule(review);
    boolean contextOnly = mode.equals("cSnapshot");
    var base = root.toRealPath();
    var file = contextOnly ? base.resolve("timer.db") : base.resolve("data/storage.db");
    assertThat(Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)).isTrue();
    assertThat(file.toRealPath()).startsWith(base);
    var before = base.resolve("before-" + mode + ".db");
    backupStore(file, before);
    var original = timers.claimDue().orElseThrow();
    service.dispatch(original, () -> {});
    assertThat(service.show(id)).containsEntry("held", false);
    assertThat(calls).hasValue(1);
    assertThat(count(CHILDREN + " AND adopted=1")).isOne();

    boot.close();
    backupStore(file, base.resolve("after-" + mode + ".db"));
    try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file)) {
      var sqlite = connection.unwrap(org.sqlite.SQLiteConnection.class);
      assertThat(sqlite.getDatabase().restore("main", before.toString(), null)).isZero();
    }
    assertThatThrownBy(
            () -> {
              try (var replacement = new ParentBoot(db, checkpoints.parentOrigin(), proof)) {
                assertThat(replacement.installed()).isTrue();
              }
            })
        .isInstanceOf(
            contextOnly
                ? org.springframework.dao.EmptyResultDataAccessException.class
                : IllegalStateException.class);
    assertThat(boot.installed()).isFalse();
    service.dispatch(original, () -> {});
    if (contextOnly) {
      assertThatThrownBy(() -> service.reconcile(id, original.runId()))
          .isInstanceOf(RuntimeException.class);
    } else {
      assertThat(service.reconcile(id, original.runId())).containsEntry("held", true);
    }
    now = now.plusSeconds(60);
    dispatcher.tick();
    assertThat(calls).hasValue(1);
    assertThat(count(CHILDREN + " AND adopted=1")).isEqualTo(contextOnly ? 1 : 0);
    assertThat(count("SELECT count(*) FROM delegation_operations")).isZero();
    assertThat(count("SELECT count(*) FROM delegation_grant_debits")).isZero();
    assertThat(
            c.sql("SELECT count(*) FROM agent_schedule_firings WHERE state='COMPLETED'")
                .query(Integer.class)
                .single())
        .isEqualTo(contextOnly ? 0 : 1);
    try (var files = Files.list(proof)) {
      assertThat(files.filter(path -> path.getFileName().toString().endsWith(".schedule")).count())
          .isOne();
    }
  }

  private static void backupStore(Path source, Path target) throws java.sql.SQLException {
    assertThat(Files.notExists(target)).isTrue();
    try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + source)) {
      var sqlite = connection.unwrap(org.sqlite.SQLiteConnection.class);
      assertThat(sqlite.getDatabase().backup("main", target.toString(), null)).isZero();
    }
  }

  private void damage(String mode) {
    try {
      var receipt =
          c.sql("SELECT admission FROM agent_schedule_firings WHERE generation=1")
              .query(String.class)
              .single();
      switch (mode) {
        case "prior" -> Files.delete(proof.resolve("child-" + receipt));
        case "priorSeal" -> {
          try (var files = Files.list(proof)) {
            Files.delete(
                files.filter(p -> p.toString().endsWith(".schedule")).findFirst().orElseThrow());
          }
        }
        case "priorOrigin" ->
            c.sql("UPDATE checkpoint_parent_commands SET digest='old' WHERE receipt=?")
                .param(receipt)
                .update();
        case "priorBinding" -> c.sql("UPDATE agent_schedule_bindings SET previous='old'").update();
        case "priorReceipt" ->
            c.sql("DELETE FROM agent_schedule_firings WHERE generation=1").update();
        case "priorStart" ->
            c.sql(
                    "DELETE FROM agent_schedule_history WHERE status='RUNNING' AND detail=("
                        + RUN
                        + ")")
                .update();
        case "priorAck" ->
            c.sql("DELETE FROM agent_schedule_history WHERE status='COMPLETED'").update();
        case "priorStop" ->
            storage("UPDATE delegation_parent_roots SET stop_version=0 WHERE state='CLOSED'");
        case "priorParentUsage" -> {
          assertThat(
                  count(
                      "SELECT count(*) FROM delegation_parent_usage WHERE operation IN (SELECT id FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler'))"))
              .isOne();
          storage(
              "DELETE FROM delegation_parent_usage WHERE operation IN (SELECT id FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler'))");
        }
        case "priorUsage" ->
            storage("UPDATE delegation_parent_admissions SET local_tokens=1 WHERE adopted=1");
        case "priorVersion" ->
            storage("UPDATE delegation_parent_admissions SET version=0 WHERE adopted=1");
        default -> throw new AssertionError(mode);
      }
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private void storage(String sql) {
    db.transaction(connection -> {
      try (var cmd = connection.createStatement()) {
        cmd.execute(sql);
      }
      return null;
    });
  }

  private void preOpen(String mode, AtomicInteger calls) throws Exception {
    var claim = timers.claimDue().orElseThrow();
    var receipt = c.sql("SELECT receipt FROM agent_schedule_firings").query(String.class).single();
    switch (mode) {
      case "badService" -> c.sql("UPDATE agent_schedule_bindings SET service='other'").update();
      case "badDelegator" -> c.sql("UPDATE agent_schedule_bindings SET delegator='other'").update();
      case "badPolicy" -> c.sql("UPDATE agent_schedule_bindings SET policy='other'").update();
      case "cOnly" ->
          storage(
              "CREATE TRIGGER fail BEFORE INSERT ON delegation_parent_roots BEGIN SELECT RAISE(ABORT,'S'); END");
      case "witnessOnly" ->
          c.sql(
                  "CREATE TRIGGER fail BEFORE INSERT ON checkpoint_parent_origins BEGIN SELECT RAISE(ABORT,'C'); END")
              .update();
      case "restoredRoot", "sOnly" -> {
        db.transaction(connection -> {
          try (var stmt =
              connection.prepareStatement(
                  "INSERT INTO delegation_parent_roots(root,project,session,principal,parent,authority,owner,boot,state) VALUES(?,'p','s','local-shell',?,'scheduler/v1/test',?,'old','OPEN')")) {
            stmt.setString(1, receipt);
            stmt.setString(2, claim.runId());
            stmt.setString(3, receipt);
            stmt.executeUpdate();
          }
          return null;
        });
        revoked = mode.equals("sOnly");
      }
      case "missingPermit" -> {
        boot.close();
        boot = new ParentBoot(db, checkpoints.parentOrigin(), proof);
        service.attach(boot);
      }
      case "rootReply" -> {
        // Lose the response to the real S root commit before openFiring can publish its handle.
        loseRootReply.set(true);
      }
      default -> throw new AssertionError(mode);
    }
    service.dispatch(claim, () -> {});
    service.dispatch(claim, () -> {});
    now = now.plusSeconds(600);
    assertThat(timers.claimDue()).isEmpty();
    assertThat(calls).hasValue(0);
    assertThat(count(ROOTS))
        .isEqualTo(
            mode.equals("restoredRoot") || mode.equals("sOnly") || mode.equals("rootReply")
                ? 1
                : 0);
    assertThat(
            c.sql("SELECT count(*) FROM checkpoint_parent_origins").query(Integer.class).single())
        .isEqualTo(mode.equals("cOnly") || mode.equals("rootReply") ? 1 : 0);
    if (mode.equals("restoredRoot")) {
      try (var files = Files.list(proof)) {
        assertThat(files.noneMatch(path -> path.getFileName().toString().startsWith("root-")))
            .isTrue();
      }
    }
    assertThat(count(CHILDREN)).isZero();
    for (String table : java.util.List.of("attempts", "operations", "grant_debits", "parent_usage"))
      assertThat(count("SELECT count(*) FROM delegation_" + table)).isZero();
    assertThat(c.sql("SELECT state FROM agent_schedule_firings").query(String.class).single())
        .isEqualTo(mode.equals("missingPermit") ? "REJECTED" : "UNKNOWN");
    assertThat(timers.receipts.rule(id).remaining()).isEqualTo(2);
    var other = new AgentRunContext("creator", "other", owner.projectRoot(), owner.projectId());
    var ordinary =
        PersistentAgentScheduler.inRun(
            other, () -> timers.scheduleAfter(Duration.ZERO, "test", "other"));
    timers.activate(owner.projectId(), ordinary.id());
    assertThat(timers.claimDue().orElseThrow().task().id()).isEqualTo(ordinary.id());
  }

  private void timeCases(
      dev.mikoto2000.rei.toolcontract.ParentCommands.Review review,
      String mode,
      AtomicInteger calls)
      throws Exception {
    boolean spring = mode.equals("dstGap");
    if (mode.startsWith("dst")) {
      now = Instant.parse(spring ? "2026-03-07T08:00:00Z" : "2026-11-01T05:00:00Z");
      id =
          service.register(
              review,
              "policy1",
              now.plus(Duration.ofDays(4)),
              action ->
                  timers.scheduleCron(
                      spring ? "0 30 2 * * *" : "0 30 1 * * *",
                      "America/New_York",
                      2,
                      action,
                      owner.conversationId()));
      service.activate(id);
      now = Instant.parse(spring ? "2026-03-09T06:30:00Z" : "2026-11-01T05:30:00Z");
      assertThat(timers.receipts.binding(id).due()).isEqualTo(now.toEpochMilli());
      measureTick(mode, 1);
      now = Instant.parse(spring ? "2026-03-10T06:30:00Z" : "2026-11-01T06:30:00Z");
    } else {
      schedule(
          new dev.mikoto2000.rei.toolcontract.ParentCommands.Review(
              review.owner(),
              review.input(),
              review.binding(),
              review.current(),
              (run, child, current) -> {
                if (calls.get() == 0) {
                  if (mode.equals("missed")) now = now.plusSeconds(900);
                  if (mode.equals("rollback")) now = now.minusSeconds(600);
                  assertThat(timers.claimDue()).isEmpty();
                }
                return review.execute().run(run, child, current);
              }));
      if (mode.equals("competing")) {
        var second = new PersistentAgentScheduler(source, timers.receipts.clock);
        second.install(service);
        var worker =
            new AgentScheduleDispatcher(
                second,
                new AgentSchedulerProperties(true),
                new ToolPermissionProperties(true, null, null, null),
                (e, done) -> {
                  throw new AssertionError();
                });
        var gate = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
          var one =
              pool.submit(() -> {
                gate.await();
                dispatcher.tick();
                return true;
              });
          var two =
              pool.submit(() -> {
                gate.await();
                worker.tick();
                return true;
              });
          assertThat(one.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
          assertThat(two.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
      } else dispatcher.tick();
      now = now.plusSeconds(mode.equals("rollback") ? 120 : 60);
    }
    assertThat(calls).hasValue(1);
    assertThat(timers.receipts.binding(id).due()).isEqualTo(now.toEpochMilli());
    now = now.minusSeconds(3600);
    dispatcher.tick();
    assertThat(calls).hasValue(1);
    now = now.plusSeconds(3600);
    if (mode.startsWith("dst")) measureTick(mode, 2);
    else dispatcher.tick();
    dispatcher.tick();
    assertThat(calls).hasValue(2);
    assertThat(count(ROOTS + " WHERE state='CLOSED' AND stop_version=1")).isEqualTo(2);
    assertThat(count(CHILDREN + " AND adopted=1 AND local_reserved=1 AND local_calls=1"))
        .isEqualTo(2);
    assertThat(service.show(id)).containsEntry("remaining", 0).containsEntry("held", false);
    assertThat(
            c.sql("SELECT count(DISTINCT due) FROM agent_schedule_firings WHERE state='COMPLETED'")
                .query(Integer.class)
                .single())
        .isEqualTo(2);
  }

  private void cancelDuringCheck(Runnable current) {
    var ready = new java.util.concurrent.CompletableFuture<Void>();
    var resume = new java.util.concurrent.CompletableFuture<Void>();
    var old = timers.receipts.tx.getTransactionManager();
    timers.receipts.tx.setTransactionManager(
        new org.springframework.jdbc.datasource.DataSourceTransactionManager(source) {
          @Override
          protected void doCommit(
              org.springframework.transaction.support.DefaultTransactionStatus status) {
            ready.complete(null);
            resume.orTimeout(30, java.util.concurrent.TimeUnit.SECONDS).join();
            super.doCommit(status);
          }
        });
    try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var done =
          java.util.concurrent.CompletableFuture.runAsync(() -> service.cancel(id), executor);
      try {
        ready.orTimeout(30, java.util.concurrent.TimeUnit.SECONDS).join();
        current.run();
      } finally {
        resume.complete(null);
        done.join();
      }
    } finally {
      timers.receipts.tx.setTransactionManager(old);
    }
  }

  private void measureTick(String mode, int generation) {
    long start = System.nanoTime();
    dispatcher.tick();
    long elapsed = System.nanoTime() - start;
    org.slf4j.LoggerFactory.getLogger(ScheduleFixture.class)
        .info("managed tick {} generation {} ns {}", mode, generation, elapsed);
  }

  private void handoffRace(String mode, AtomicInteger calls) throws Exception {
    var committed = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CompletableFuture<Void>();
    var first = new java.util.concurrent.atomic.AtomicBoolean(true);
    timers.receipts.tx.setTransactionManager(
        new org.springframework.jdbc.datasource.DataSourceTransactionManager(source) {
          @Override
          protected void doCommit(
              org.springframework.transaction.support.DefaultTransactionStatus status) {
            boolean finish =
                first.get()
                    && c.sql("SELECT count(*) FROM agent_schedule_firings WHERE state='COMPLETED'")
                            .query(Integer.class)
                            .single()
                        == 1;
            super.doCommit(status);
            if (finish && first.compareAndSet(true, false)) {
              committed.countDown();
              release.join();
            }
          }
        });
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var work = pool.submit(dispatcher::tick);
      try {
        assertThat(committed.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(service.show(id)).containsEntry("selected", false).containsEntry("remaining", 1);
        now = now.plusSeconds(60);
        switch (mode) {
          case "publish" -> {
            var second = new PersistentAgentScheduler(source, timers.receipts.clock);
            second.install(service);
            new AgentScheduleDispatcher(
                    second,
                    new AgentSchedulerProperties(true),
                    new ToolPermissionProperties(true, null, null, null),
                    (entry, done) -> {
                      throw new AssertionError();
                    })
                .tick();
            assertThat(calls).hasValue(2);
          }
          case "cancelPublish" -> service.cancel(id);
          case "expirePublish" -> now = now.plusSeconds(3600);
          case "revokePublish" -> revoked = true;
          case "proofPublish" ->
              c.sql("DELETE FROM agent_schedule_history WHERE status='COMPLETED'").update();
          case "bootPublish" -> {
            boot.close();
            boot = new ParentBoot(db, checkpoints.parentOrigin(), proof);
            service.attach(boot);
          }
          default -> throw new AssertionError(mode);
        }
      } finally {
        release.complete(null);
      }
      work.get(30, java.util.concurrent.TimeUnit.SECONDS);
    }
    var run = c.sql(RUN).query(String.class).single();
    if (!mode.equals("proofPublish")) service.reconcile(id, run);
    assertThat(service.show(id)).containsEntry("selected", false);
    dispatcher.tick();
    int expected = mode.equals("publish") ? 2 : 1;
    assertThat(calls).hasValue(expected);
    assertThat(count(ROOTS)).isEqualTo(expected);
    assertThat(count(CHILDREN + " AND local_calls=1 AND local_reserved=1 AND adopted=1"))
        .isEqualTo(expected);
    assertThat(timers.receipts.rule(id).remaining()).isEqualTo(2 - expected);
  }

  private void upgrade() throws java.io.IOException {
    var path = proof.getParent().resolve("before-guards.db");
    Files.copy(proof.getParent().resolve("timer.db"), path);
    var copy = new DriverManagerDataSource("jdbc:sqlite:" + path);
    var raw = JdbcClient.create(copy);
    for (var name :
        raw.sql(
                "SELECT name FROM sqlite_schema WHERE type='trigger' AND name GLOB 'schedule_writer_*'")
            .query(String.class)
            .list()) {
      assertThat(name).matches("schedule_writer_[a-zA-Z_]+");
      raw.sql("DROP TRIGGER " + name).update();
    }
    raw.sql("DROP TABLE agent_schedule_writer").update();
    // A surviving second-generation marker is evidence of damage, not an old installation.
    assertThatThrownBy(() -> new PersistentAgentScheduler(copy, timers.receipts.clock))
        .isInstanceOf(IllegalStateException.class);
    raw.sql("DROP TABLE agent_schedule_dot_writer").update();
    var restored = new PersistentAgentScheduler(copy, timers.receipts.clock);
    assertThat(restored.receipts.binding(id)).isEqualTo(timers.receipts.binding(id));
    for (var table :
        java.util.List.of(
            "schedules",
            "schedule_bindings",
            "schedule_firings",
            "schedule_history",
            "schedule_intervals")) {
      String query = "SELECT * FROM agent_" + table + " ORDER BY rowid";
      assertThat(raw.sql(query).query().listOfRows())
          .isNotEmpty()
          .isEqualTo(c.sql(query).query().listOfRows());
    }
    assertThatThrownBy(() -> raw.sql("UPDATE agent_schedule_firings SET state='UNKNOWN'").update())
        .hasStackTraceContaining("rei_schedule_writer");
  }

  private void checkShell(String run, int expected) {
    var projects = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.project.ProjectService.class);
    org.mockito.Mockito.when(projects.currentContext())
        .thenReturn(
            new dev.mikoto2000.rei.core.project.ProjectContext(
                owner.projectId(), "test", owner.projectRoot()));
    org.mockito.Mockito.when(projects.currentSessionId()).thenReturn(owner.conversationId());
    var text = new java.io.StringWriter();
    var shell =
        new picocli.CommandLine(new TimerCommand(timers, projects, dispatcher))
            .setOut(new java.io.PrintWriter(text, true));
    assertThat(shell.execute("show", id, "--format", "json")).isEqualTo(expected);
    assertThat(text.toString())
        .contains("rei.delegation/v1", "MATCHED", run)
        .doesNotContain("Inspect", "summary");
    text.getBuffer().setLength(0);
    org.mockito.Mockito.when(projects.currentSessionId()).thenReturn("other");
    assertThat(shell.execute("history", id, "--format", "json")).isEqualTo(3);
    assertThat(text.toString()).doesNotContain(run, "MATCHED");
  }

  private void holdBeforeSubscription(dev.mikoto2000.rei.toolcontract.ParentCommands.Review review)
      throws Exception {
    var entered = new java.util.concurrent.CountDownLatch(1);
    var resume = new java.util.concurrent.CompletableFuture<Void>();
    schedule(
        new dev.mikoto2000.rei.toolcontract.ParentCommands.Review(
            review.owner(),
            review.input(),
            review.binding(),
            review.current(),
            (run, child, current) -> {
              entered.countDown();
              resume.join();
              return review.execute().run(run, child, current);
            }));
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var work = pool.submit(dispatcher::tick);
      try {
        assertThat(entered.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var run = c.sql(RUN).query(String.class).single();
        service.stop(id, run);
        assertThat(count(ROOTS + " WHERE stop_version=1")).isOne();
      } finally {
        resume.complete(null);
      }
      work.get(20, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(count(CHILDREN)).isZero();
      assertThat(service.show(id).toString()).contains("UNKNOWN");
    }
  }

  private void raceDelivery() throws Exception {
    var e = timers.claimDue().orElseThrow();
    var start = new java.util.concurrent.CyclicBarrier(2);
    var done = new AtomicInteger();
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      java.util.concurrent.Callable<Void> worker =
          () -> {
            start.await(20, java.util.concurrent.TimeUnit.SECONDS);
            service.dispatch(e, done::incrementAndGet);
            return null;
          };
      var a = pool.submit(worker);
      var b = pool.submit(worker);
      a.get(30, java.util.concurrent.TimeUnit.SECONDS);
      b.get(30, java.util.concurrent.TimeUnit.SECONDS);
    }
    service.dispatch(e, done::incrementAndGet);
    assertThat(done).hasValue(3);
    assertThat(count(ROOTS)).isOne();
  }

  private void localScenario(String mode, AtomicInteger calls) throws Exception {
    if (java.util.Set.of("early", "lost", "edited", "origin").contains(mode)) {
      var claim = timers.claimDue().orElseThrow();
      if (mode.equals("origin"))
        c.sql("DELETE FROM agent_schedule_history WHERE status='RUNNING'").update();
      if (mode.equals("early")) service.stop(id, claim.runId());
      else if (mode.equals("edited")) c.sql("UPDATE agent_schedules SET action='other'").update();
      if (mode.equals("lost")) {
        now = now.plusSeconds(3600);
        dispatcher.tick();
        assertThat(service.reconcile(id, claim.runId()).toString()).contains("CLAIMED");
      } else service.dispatch(claim, () -> {});
      if (mode.equals("early")) {
        service.acknowledge(id, claim.runId());
        assertThat(service.show(id)).containsEntry("status", "FAILED").containsEntry("held", true);
      }
      assertThat(count(ROOTS)).isZero();
      assertThat(calls).hasValue(0);
      return;
    }
    if (mode.equals("commit")) {
      timers.receipts.tx.setTransactionManager(
          new org.springframework.jdbc.datasource.DataSourceTransactionManager(source) {
            @Override
            protected void doCommit(
                org.springframework.transaction.support.DefaultTransactionStatus status) {
              super.doCommit(status);
              throw new IllegalStateException("lost reply");
            }
          });
      assertThatThrownBy(timers::claimDue).hasMessage("lost reply");
      var again =
          new PersistentAgentScheduler(source, Clock.fixed(now.plusSeconds(600), ZoneOffset.UTC));
      assertThat(again.claimDue()).isEmpty();
      var original = c.sql(RUN).query(String.class).single();
      assertThat(service.reconcile(id, original).toString()).contains("CLAIMED");
      assertThat(count(ROOTS)).isZero();
      assertThat(calls).hasValue(0);
      return;
    }
    if (mode.equals("expired")) now = now.plusSeconds(3600);
    if (mode.equals("root"))
      c.sql(
              "CREATE TRIGGER fail BEFORE INSERT ON checkpoint_parent_steps BEGIN SELECT RAISE(ABORT,'root'); END")
          .update();
    if (mode.equals("ack") || mode.equals("unsealed"))
      c.sql(
              "CREATE TRIGGER fail BEFORE UPDATE OF state ON agent_schedule_firings WHEN NEW.state='ACK' BEGIN SELECT RAISE(ABORT,'ack'); END")
          .update();
    if (mode.equals("receipt"))
      c.sql(
              "CREATE TRIGGER fail BEFORE INSERT ON agent_schedule_firings BEGIN SELECT RAISE(ABORT,'receipt'); END")
          .update();
    if (mode.equals("usage")) {
      db.transaction(connection -> {
        try (var cmd = connection.createStatement()) {
          cmd.execute(
              "CREATE TRIGGER lost BEFORE UPDATE OF local_tokens ON delegation_parent_admissions BEGIN SELECT RAISE(ABORT,'usage'); END");
        }
        return null;
      });
    }
    if (mode.equals("budget")) {
      db.transaction(connection -> {
        try (var cmd = connection.createStatement()) {
          cmd.execute(
              "CREATE TRIGGER lost BEFORE UPDATE OF local_reserved ON delegation_parent_admissions WHEN NEW.local_reserved=1 BEGIN SELECT RAISE(ABORT,'reserve failed'); END");
        }
        return null;
      });
    }
    if (mode.equals("claim") || mode.equals("finish"))
      c.sql(
              "CREATE TRIGGER fail BEFORE INSERT ON agent_schedule_history WHEN NEW.status='"
                  + (mode.equals("claim") ? "RUNNING" : "COMPLETED")
                  + "' BEGIN SELECT RAISE(ABORT,'fault'); END")
          .update();
    if (mode.equals("policy")) revoked = true;
    if (mode.equals("missing")) {
      new AgentScheduleDispatcher(
              new PersistentAgentScheduler(source, Clock.fixed(now, ZoneOffset.UTC)),
              new AgentSchedulerProperties(true),
              new ToolPermissionProperties(true, null, null, null),
              (e, done) -> {
                throw new AssertionError();
              })
          .tick();
      assertThat(timers.receipts.entry(owner.projectId(), id).status()).isEqualTo("ARMED");
      assertThat(c.sql("SELECT count(*) FROM agent_schedule_firings").query(Integer.class).single())
          .isZero();
      assertThat(count(ROOTS)).isZero();
      assertThat(calls).hasValue(0);
      service.cancel(id);
      return;
    }
    if (mode.equals("future")) {
      var claim = timers.claimDue().orElseThrow();
      service.cancel(id);
      service.dispatch(claim, () -> {});
    } else if (mode.equals("race")) raceDelivery();
    else dispatcher.tick();
    if (mode.equals("claim") || mode.equals("receipt")) {
      assertThat(c.sql("SELECT count(*) FROM agent_schedule_firings").query(Integer.class).single())
          .isZero();
      assertThat(calls).hasValue(0);
      c.sql("DROP TRIGGER fail").update();
      dispatcher.tick();
    }
    var run = c.sql(RUN).query(String.class).single();
    if (mode.equals("budget")) {
      assertThat(calls).hasValue(0);
      assertThat(count(CHILDREN + " AND local_reserved=2 AND local_calls=0")).isOne();
      assertThat(service.reconcile(id, run).toString()).contains("UNKNOWN");
      dispatcher.tick();
      assertThat(count(CHILDREN)).isOne();
      return;
    }
    if (mode.equals("usage") || mode.equals("root")) {
      assertThat(count(ROOTS + " WHERE stop_version=1")).isOne();
      assertThat(service.reconcile(id, run).toString()).contains("UNKNOWN");
      if (mode.equals("usage")) {
        assertThat(calls).hasValue(1);
        assertThat(count(CHILDREN + " AND local_unknown=1 AND adopted=0")).isOne();
      } else assertThat(count(CHILDREN)).isZero();
      now = now.plusSeconds(120);
      dispatcher.tick();
      assertThat(count(ROOTS)).isOne();
      return;
    }
    if (mode.equals("expired") || mode.equals("policy")) {
      assertThat(service.show(id)).containsEntry("status", "FAILED").containsEntry("held", false);
      assertThat(service.reconcile(id, run).toString()).contains("NOT_ISSUED");
      assertThat(calls).hasValue(0);
      assertThat(count(ROOTS)).isZero();
      return;
    }
    assertThat(calls).hasValue(1);
    assertThat(count(ROOTS)).isOne();
    assertThat(
            count(
                CHILDREN
                    + " AND adopted=1 AND local_calls=1 AND local_reserved=1 AND version=1 AND local_tokens=80"))
        .isOne();
    assertThat(count("SELECT count(*) FROM delegation_operations")).isZero();
    assertThat(count("SELECT count(*) FROM delegation_grant_debits")).isZero();
    if (mode.equals("unsealed")) {
      try (var files = Files.list(proof)) {
        Files.delete(
            files.filter(p -> p.toString().endsWith(".schedule")).findFirst().orElseThrow());
      }
      assertThat(service.reconcile(id, run).toString()).contains("UNVERIFIED");
      now = now.plusSeconds(120);
      dispatcher.tick();
      assertThat(calls).hasValue(1);
      assertThat(
              c.sql("SELECT count(*) FROM agent_schedule_history WHERE status='COMPLETED'")
                  .query(Integer.class)
                  .single())
          .isZero();
      return;
    }
    if (mode.equals("finish") || mode.equals("ack")) {
      assertThat(c.sql("SELECT status FROM agent_schedules").query(String.class).single())
          .isEqualTo("RUNNING");
      c.sql("DROP TRIGGER fail").update();
    }
    service.reconcile(id, run);
    service.reconcile(id, run);
    assertThat(calls).hasValue(1);
    assertThat(count(CHILDREN)).isOne();
    assertThat(service.show(id).toString()).contains("MATCHED", "rei-scheduler", "80");
    assertThat(c.sql("SELECT started-due FROM agent_schedule_firings").query(Long.class).single())
        .isEqualTo(540000);
    if (mode.equals("history"))
      c.sql("DELETE FROM agent_schedule_history WHERE status='COMPLETED'").update();
    if (mode.equals("storage"))
      db.transaction(connection -> {
        try (var cmd = connection.createStatement()) {
          cmd.execute("UPDATE delegation_parent_admissions SET version=0");
        }
        return null;
      });
    if (mode.equals("restore"))
      c.sql("UPDATE checkpoint_parent_commands SET digest='tampered'").update();
    if (mode.equals("witness")) {
      var receipt =
          c.sql("SELECT admission FROM agent_schedule_firings").query(String.class).single();
      Files.delete(proof.resolve("child-" + receipt));
    }
    if (mode.equals("boot")) {
      boot.close();
      boot = new ParentBoot(db, checkpoints.parentOrigin(), proof);
      service.attach(boot);
      assertThat(service.show(id).toString()).contains("MATCHED");
    }
    if (mode.equals("future"))
      assertThat(service.show(id))
          .containsEntry("futureCancelled", true)
          .containsEntry("status", "COMPLETED");
    if (mode.equals("ok")) checkShell(run, 0);
    if (mode.equals("stop")) service.cancel(id);
    now = now.plusSeconds(61);
    dispatcher.tick();
    boolean again =
        java.util.Set.of("ok", "finish", "claim", "race", "receipt", "cron", "ack").contains(mode);
    if (java.util.Set.of("restore", "witness", "history", "storage").contains(mode))
      assertThat(service.show(id).toString()).contains("INCONSISTENT");
    assertThat(calls).hasValue(again ? 2 : 1);
    assertThat(count(CHILDREN)).isEqualTo(again ? 2 : 1);
    assertThat(
            c.sql("SELECT count(*) FROM agent_schedule_history WHERE status='COMPLETED'")
                .query(Integer.class)
                .single())
        .isEqualTo(mode.equals("history") ? 0 : again ? 2 : 1);
  }
}
