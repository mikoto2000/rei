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
        null);
  }

  private ScheduleFixture(
      StorageDatabase db,
      AgentRunContext owner,
      Path proof,
      DriverManagerDataSource source,
      ParentBoot shared)
      throws java.io.IOException {
    this.db = db;
    this.owner = owner;
    viewer = owner;
    this.proof = proof;
    this.source = source;
    c = ScheduleWriter.client(source);
    checkpoints = new PersistentCheckpointRepository(source, new CheckpointProperties());
    boot = shared == null ? new ParentBoot(db, checkpoints.parentOrigin(), proof) : shared;
    timers =
        new PersistentAgentScheduler(
            source,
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
            });
    dispatcher =
        new AgentScheduleDispatcher(
            timers,
            new AgentSchedulerProperties(true),
            new ToolPermissionProperties(true, null, null, null),
            (e, done) -> {
              throw new AssertionError("chat fallback");
            });
    service =
        new ScheduleDelegations(
            timers,
            boot,
            () -> viewer,
            (who, actor, policy) -> {
              if (revoked
                  || !who.equals(owner)
                  || !actor.equals("rei-scheduler")
                  || !policy.equals("policy1")) throw new IllegalStateException("revoked");
            },
            Runnable::run);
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
      timer = new ScheduleFixture(db, owner, null, data, shared);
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
    schedule(fixed);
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
      String mode)
      throws Exception {
    try (var f = new ScheduleFixture(root, db, owner)) {
      var review = ScheduledReview.local(owner, admin, f.boot, "review", "Inspect");
      if (mode.equals("active")) {
        f.holdBeforeSubscription(review);
        assertThat(calls).hasValue(0);
        return;
      }
      if (mode.equals("prior")) {
        f.schedule(
            new dev.mikoto2000.rei.toolcontract.ParentCommands.Review(
                review.owner(),
                review.input(),
                review.binding(),
                review.current(),
                (run, child, current) -> {
                  if (calls.get() == 1) {
                    try {
                      var receipt =
                          f.c
                              .sql(
                                  "SELECT admission FROM agent_schedule_firings WHERE generation=1")
                              .query(String.class)
                              .single();
                      Files.delete(f.proof.resolve("child-" + receipt));
                    } catch (java.io.IOException e) {
                      throw new java.io.UncheckedIOException(e);
                    }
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
      f.cron = mode.equals("cron");
      f.schedule(review);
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
      if(mode.equals("publish") || mode.endsWith("Publish")){
        f.handoffRace(mode,calls);
        return;
      }
      if (mode.equals("reply")) {
        var failure = new java.util.concurrent.atomic.AtomicBoolean();
        f.timers.receipts.tx.setTransactionManager(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(f.source) {
              @Override
              protected void doCommit(
                  org.springframework.transaction.support.DefaultTransactionStatus status) {
                boolean finish = !failure.get()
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

  private void handoffRace(String mode,AtomicInteger calls) throws Exception{
    var committed=new java.util.concurrent.CountDownLatch(1);
    var release=new java.util.concurrent.CompletableFuture<Void>();
    var first=new java.util.concurrent.atomic.AtomicBoolean(true);
    timers.receipts.tx.setTransactionManager(new org.springframework.jdbc.datasource.DataSourceTransactionManager(source){
      @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status){
        boolean finish=first.get() && c.sql("SELECT count(*) FROM agent_schedule_firings WHERE state='COMPLETED'").query(Integer.class).single()==1;
        super.doCommit(status);
        if(finish && first.compareAndSet(true,false)){
          committed.countDown();
          release.join();
        }
      }
    });
    try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
      var work=pool.submit(dispatcher::tick);
      try{
        assertThat(committed.await(30,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(service.show(id)).containsEntry("selected",false).containsEntry("remaining",1);
        now=now.plusSeconds(60);
        switch(mode){
          case "publish" -> {
            var second=new PersistentAgentScheduler(source,timers.receipts.clock);
            second.install(service);
            new AgentScheduleDispatcher(second,new AgentSchedulerProperties(true),new ToolPermissionProperties(true,null,null,null),
              (entry,done)->{throw new AssertionError();}).tick();
            assertThat(calls).hasValue(2);
          }
          case "cancelPublish" -> service.cancel(id);
          case "expirePublish" -> now=now.plusSeconds(3600);
          case "revokePublish" -> revoked=true;
          case "proofPublish" -> c.sql("DELETE FROM agent_schedule_history WHERE status='COMPLETED'").update();
          case "bootPublish" -> {
            boot.close();
            boot=new ParentBoot(db,checkpoints.parentOrigin(),proof);
            service.attach(boot);
          }
          default -> throw new AssertionError(mode);
        }
      } finally { release.complete(null); }
      work.get(30,java.util.concurrent.TimeUnit.SECONDS);
    }
    var run=c.sql(RUN).query(String.class).single();
    if(!mode.equals("proofPublish")) service.reconcile(id,run);
    assertThat(service.show(id)).containsEntry("selected",false);
    dispatcher.tick();
    int expected=mode.equals("publish")?2:1;
    assertThat(calls).hasValue(expected);
    assertThat(count(ROOTS)).isEqualTo(expected);
    assertThat(count(CHILDREN+" AND local_calls=1 AND local_reserved=1 AND adopted=1")).isEqualTo(expected);
    assertThat(timers.receipts.rule(id).remaining()).isEqualTo(2-expected);
  }

  private void checkShell(String run) {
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
    assertThat(shell.execute("show", id, "--format", "json")).isZero();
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
      assertThatThrownBy(() ->
              timers.receipts.tx.executeWithoutResult(status -> {
                timers.claimDue().orElseThrow();
                org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                          @Override
                          public void afterCommit() {
                            throw new IllegalStateException("lost reply");
                          }
                        });
              }))
          .hasMessage("lost reply");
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
      assertThat(timers.receipts.entry(owner.projectId(),id).status()).isEqualTo("ARMED");
      assertThat(c.sql("SELECT count(*) FROM agent_schedule_firings").query(Integer.class).single()).isZero();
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
      assertThat(service.show(id)).containsEntry("status","FAILED").containsEntry("held",false);
      assertThat(service.reconcile(id,run).toString()).contains("NOT_ISSUED");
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
    if (mode.equals("ok")) checkShell(run);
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
