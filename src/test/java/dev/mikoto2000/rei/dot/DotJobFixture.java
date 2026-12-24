package dev.mikoto2000.rei.dot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.calls;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.application.session.SessionMetadata;
import dev.mikoto2000.rei.application.session.SessionRepository;
import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.CheckpointReconciler;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.chat.RunWaitingException;
import dev.mikoto2000.rei.core.policy.ActionCapability;
import dev.mikoto2000.rei.core.policy.ToolPermissionGuard;
import dev.mikoto2000.rei.core.policy.ToolPermissionPolicy;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.stagnation.ProgressEvaluator;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.temporal.AgentSchedulerProperties;
import dev.mikoto2000.rei.temporal.PersistentAgentScheduler;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

public final class DotJobFixture {
  /** 検証に使う受付台帳。 */
  dev.mikoto2000.rei.conversation.ConversationAdmissionStore admissions;

  /** 検証に使うリポジトリ。 */
  DotRequestRepository repo;

  /** 検証に使うサービス。 */
  DotResumeService service;

  /** 検証に使う再開用の記録一覧。 */
  PersistentCheckpointRepository checkpoints;

  /** 検証に使う再開用の記録サービス。 */
  PersistentCheckpointService checkpointService;

  /** 検証に使う実行予定の管理。 */
  PersistentAgentScheduler scheduler;

  /** 検証に使う依存条件一覧。 */
  dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository dependencies;

  /** 検証に使う実行一覧。 */
  RunRegistry runs;

  /** 検証に使う所有者。 */
  AgentRunContext owner;

  /** 検証に使う識別子。 */
  String id;

  /** 検証に使う実行待ち。 */
  List<Runnable> queue = new ArrayList<>();

  /** 検証に使う開始。 */
  List<AgentRunContext> started = new ArrayList<>();

  /** 検証条件を再現するための検証時刻の取得元。 */
  static final class TestClock extends Clock {
    /** 日時や期限の条件を再現するために使う検証時刻。 */
    Instant now = Instant.parse("2026-10-12T00:00:00Z");

    /** 検証用に、利用者の状態表示で参照するタイムゾーンを返す。 */
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    /** 検証用に、指定されたタイムゾーンを反映した情報を作成する。 */
    public Clock withZone(ZoneId zone) {
      return this;
    }

    /** {@code instant} の条件を再現するための補助情報を返す。 */
    public Instant instant() {
      return now;
    }
  }

  /** 日時や期限の条件を再現するために使う検証時刻。 */
  TestClock clock = new TestClock();

  /** {@code advance} の条件を再現するため、検証用の操作や状態を扱う。 */
  void advance() {
    clock.now = clock.now.plusSeconds(2);
  }

  DotDelegationService delegation;

  private ProjectService projects;
  private Path data;

  private void init(Path root, AgentRunContext caller) throws Exception {
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("dot.db"));
    init(root, caller, source);
  }

  private void init(Path root, AgentRunContext caller, javax.sql.DataSource source)
      throws Exception {
    init(root, caller, source, null);
  }

  private void init(
      Path root,
      AgentRunContext caller,
      javax.sql.DataSource source,
      DotRequestRepository repository)
      throws Exception {
    owner = caller;
    var settings = new CheckpointProperties();
    database = source;
    checkpoints = new PersistentCheckpointRepository(source, settings);
    scheduler = new PersistentAgentScheduler(source, clock);
    dependencies =
        new dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository(source, clock);
    runs = new RunRegistry(clock);
    var factory = new StaticListableBeanFactory();
    factory.addBean("runs", runs);
    factory.addBean(
        "router",
        new ConversationInputRouter(
            queue::add, (context, prompt, interventions) -> started.add(context)));
    checkpointService =
        new PersistentCheckpointService(
            checkpoints,
            new CheckpointReconciler(null),
            settings,
            new InMemoryAgentEventBus(),
            factory.getBeanProvider(ConversationInputRouter.class),
            factory.getBeanProvider(RunRegistry.class),
            factory.getBeanProvider(RunService.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.actionplan.ActionPlan.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.taskstate.TaskState.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.checkpoint.CheckpointStore.class));
    admissions =
        new dev.mikoto2000.rei.conversation.ConversationAdmissionStore(root.resolve("data"), clock);
    admissions.accept(
        new SessionMetadata(
            owner.conversationId(),
            owner.projectId(),
            owner.conversationId(),
            clock.instant(),
            clock.instant()),
        owner,
        null,
        null);
    admissions.transition(owner.runId(), RunStatus.RUNNING);
    runs.register(owner);
    runs.transition(owner.runId(), RunStatus.RUNNING, null);
    checkpointService.start(owner, "Original human instruction");
    data = root.resolve("data");
    repo = repository == null ? new DotRequestRepository(data, clock) : repository;
    projects = mock(ProjectService.class);
    when(projects.registeredProjects())
        .thenReturn(List.of(new ProjectContext(owner.projectId(), "project", owner.projectRoot())));
    when(projects.currentContext())
        .thenReturn(new ProjectContext(owner.projectId(), "project", owner.projectRoot()));
    when(projects.currentSessionId()).thenReturn(owner.conversationId());
    var sessions = mock(SessionRepository.class);
    when(sessions.findById(owner.conversationId()))
        .thenReturn(
            Optional.of(
                new SessionMetadata(
                    owner.conversationId(),
                    owner.projectId(),
                    owner.conversationId(),
                    clock.instant(),
                    clock.instant())));
    delegation =
        new DotDelegationService(
            repo,
            new DotProperties(
                true, true, false, Set.of(owner.projectId()), null, 0, 0, null, null, 0, 0),
            projects,
            sessions);
    service =
        new DotResumeService(
            dependencies,
            repo,
            delegation,
            checkpoints,
            checkpointService,
            scheduler,
            factory.getBeanProvider(RunRegistry.class),
            sessions,
            new AgentSchedulerProperties(true),
            new dev.mikoto2000.rei.core.policy.ToolPermissionProperties(true, null, null, null),
            clock);
  }

  /** Runs one genuine HOST request against the synthetic history under the POLL workload. */
  static Map<String, Object> performance(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      java.util.function.Function<ParentBoot, ParentCommands.Member> select,
      java.util.function.IntSupplier calls,
      boolean external,
      DotPerformanceFixture load,
      DotPerformanceEvidence.Trial trace,
      int partials,
      boolean reject)
      throws Exception {
    var f = new DotJobFixture();
    var source =
        new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:sqlite:" + root.resolve("dot.db"));
    // Mirror the application's checkpoint data source without opening the application DB.
    var checkpointConfig = new org.sqlite.SQLiteConfig();
    checkpointConfig.setBusyTimeout(5000);
    source.setConnectionProperties(checkpointConfig.toProperties());
    f.init(root, owner, source, load.repository());
    try {
      var proof = Files.createDirectory(root.resolve("dot-proof"));
      var result = new java.util.LinkedHashMap<String, Object>();
      try (var boot = new ParentBoot(db, f.checkpoints.parentOrigin(), proof);
          var prepared = load.prepareBackground(db, source, boot)) {
        var background = prepared == null ? null : prepared.work();
        load.observeCheckpointSettings(source);
        if (!load.hostsDot()) {
          load.run(null, background);
          assertEquals(6, calls.getAsInt());
          assertEquals(0, rows(db, "dot_members"));
          return Map.of("backgroundFakeCalls", calls.getAsInt());
        }
        var previous = new java.util.concurrent.atomic.AtomicLong();
        var host =
            new DotHost(
                f.delegation,
                f.service,
                boot,
                stage -> {
                  long now = System.nanoTime();
                  long from = previous.getAndSet(now);
                  if (from != 0) trace.add("host.milestone." + stage, from, now, "OK", 1);
                });
        var member = trace.measure("host.select", () -> select.apply(boot));
        String project = owner.projectId();
        trace.run("host.requestAndPublish", () -> f.start(host, member));
        load.assertHostHidden(project, f.id);
        int before = calls.getAsInt();
        load.run(
            () -> {
              f.clock.now = load.currentTime();
              previous.set(System.nanoTime());
              var delivered = trace.measure("host.deliver", () -> host.deliver(f.id, member));
              assertEquals(
                  delivered,
                  trace.measure("host.deliver.replay", () -> host.deliver(f.id, member)));
              assertEquals(
                  "PENDING_REVIEW",
                  trace
                      .measure("host.status.pending", () -> f.service.status(project, f.id))
                      .get("validation_status"));
              assertThrows(DotException.class, () -> f.service.status("wrong-owner", f.id));
              for (int rev = 0; rev < partials; rev++) {
                var partial =
                    Map.<String, Object>of(
                        "confirmed",
                        true,
                        "status",
                        "PARTIALLY_VERIFIED",
                        "note",
                        "Synthetic review revision " + rev);
                trace.measure(
                    "host.verify.partial", () -> f.service.verify(project, f.id, partial));
              }
              var finalReview =
                  Map.<String, Object>of(
                      "confirmed",
                      true,
                      "status",
                      reject ? "REJECTED" : "VERIFIED",
                      "note",
                      "Synthetic final review",
                      "satisfied",
                      reject ? List.of() : List.of(0));
              previous.set(System.nanoTime());
              trace.measure(
                  reject ? "host.verify.rejected" : "host.verify.verified",
                  () -> f.service.verify(project, f.id, finalReview));
              trace.measure(
                  "host.verify.replay", () -> f.service.verify(project, f.id, finalReview));
              if (reject) {
                assertThrows(
                    DotException.class,
                    () -> f.service.resume(project, f.id, Map.of("confirmed", true)));
                assertTrue(f.queue.isEmpty());
                return;
              }
              assertEquals(
                  "MATCHED",
                  trace
                      .measure("host.status.verified", () -> f.service.status(project, f.id))
                      .get("integrity"));

              load.awaitScheduler();
              var confirmed = Map.<String, Object>of("confirmed", true);
              previous.set(System.nanoTime());
              trace.measure(
                  "host.resume.request", () -> f.service.resume(project, f.id, confirmed));
              trace.measure("host.resume.replay", () -> f.service.resume(project, f.id, confirmed));
              f.advance();
              var entry =
                  trace
                      .measure("host.resume.timerClaim", () -> f.scheduler.claimDue())
                      .orElseThrow();
              assertTrue(
                  trace.measure("host.resume.dispatch", () -> f.service.dispatch(entry)).success());
              assertEquals(1, f.queue.size());
              trace.run("host.resume.workerEntry", f.queue.removeFirst());
              assertEquals(1, f.started.size());
              assertTrue(f.scheduler.claimDue().isEmpty());
            },
            background);
        assertEquals(background == null ? 1 : 7, calls.getAsInt() - before);
        assertEquals(1, rows(db, "dot_members"));
        assertEquals(1, rows(db, "dot_receipts JOIN dot_members USING(request)"));
        assertEquals(
            1, rows(db, "dot_audit JOIN dot_members USING(request) WHERE operation='CLAIM'"));
        assertEquals(
            reject ? 0 : 1,
            rows(
                db,
                "dot_members WHERE adopted IS NOT NULL AND notified IS NOT NULL AND resumed IS NOT"
                    + " NULL"));
        assertEquals(
            external ? 1 : 0,
            rows(
                db,
                "delegation_grant_debits WHERE attempt_id IN (SELECT attempt FROM"
                    + " delegation_parent_admissions WHERE path='dot')"));
        if (!external)
          assertEquals(
              1,
              rows(
                  db,
                  "delegation_parent_admissions WHERE path='dot' AND local_calls=1 AND"
                      + " local_reserved=1"));
        result.put("request", f.id);
        result.put("fakeCalls", 1);
        result.put("backgroundFakeCalls", background == null ? 0 : 6);
        result.put("workerEntries", f.started.size());
        result.put("partialRevisions", partials);
        result.put("rejected", reject);
        result.put("state", f.service.status(project, f.id));
        result.put("checkpointFacts", DotPerformanceFixture.checkpointFacts(source));
      }
      if (load.hostRestore())
        result.put("recovery", f.performanceRecovery(root, db, proof, calls, reject));
      return result;
    } finally {
      f.checkpointService.close();
      f.admissions.close();
    }
  }

  private Map<String, Object> performanceRecovery(
      Path root,
      StorageDatabase db,
      Path proof,
      java.util.function.IntSupplier fakeCalls,
      boolean rejected)
      throws Exception {
    var storage = root.resolve("data");
    var checkpoint = root.resolve("dot.db");
    var sourceMedia = DotPerformanceFixture.media(root);
    var archive = Files.createDirectory(root.resolve("recovery"));
    var restored = archive.resolve("restored");
    DotPerformanceFixture.checkpoint(storage.resolve("storage.db"));
    DotPerformanceFixture.checkpoint(checkpoint);
    var image = Files.createDirectory(archive.resolve("stopped-s"));
    Files.copy(storage.resolve("storage.db"), image.resolve("storage.db"));
    assertEquals(
        DotPerformanceFixture.sha256(storage.resolve("storage.db")),
        DotPerformanceFixture.sha256(image.resolve("storage.db")));
    dev.mikoto2000.rei.storage.DotPerformanceStorage.backupAndRestore(
        image, archive.resolve("verified-s"), restored.resolve("data"));
    var hashes = new java.util.LinkedHashMap<String, String>();
    for (String name : sourceMedia.keySet()) {
      if (name.endsWith("-wal") || name.endsWith("-shm")) continue;
      Path original = root.resolve(name);
      Path target = restored.resolve(name);
      if (!name.equals("data/storage.db")) {
        Files.createDirectories(target.getParent());
        Files.copy(original, target);
        assertEquals(DotPerformanceFixture.sha256(original), DotPerformanceFixture.sha256(target));
      }
      hashes.put(name, DotPerformanceFixture.sha256(target));
    }
    assertEquals(
        "ok",
        DotPerformanceFixture.sqlite(
            restored.resolve("data/storage.db"), "PRAGMA integrity_check"));
    assertEquals(
        "ok", DotPerformanceFixture.sqlite(restored.resolve("dot.db"), "PRAGMA integrity_check"));
    var before = performanceAccounting(db);
    assertEquals(before, performanceAccounting(new StorageDatabase(restored.resolve("data"))));
    int sent = fakeCalls.getAsInt();
    int entered = started.size();
    String project = owner.projectId();
    var report = new java.util.LinkedHashMap<String, Object>();
    report.put("stoppedMediaHashes", hashes);
    report.put("stoppedCopyAccounting", before);
    try (var boot = new ParentBoot(db, checkpoints.parentOrigin(), proof)) {
      new DotHost(delegation, service, boot);
      var status = service.status(project, id);
      if (!rejected) assertEquals("MATCHED", status.get("integrity"));
      report.put("sameLocationRestart", status);
    }
    Path missing;
    try (var files = Files.list(proof)) {
      missing =
          files
              .filter(file -> file.getFileName().toString().endsWith(".submission"))
              .findFirst()
              .orElseThrow();
    }
    Path detached = archive.resolve("detached-submission");
    Files.move(missing, detached);
    try (var boot = new ParentBoot(db, checkpoints.parentOrigin(), proof)) {
      new DotHost(delegation, service, boot);
      var status = service.status(project, id);
      assertEquals("INCONSISTENT", status.get("integrity"));
      assertThrows(
          RuntimeException.class, () -> service.resume(project, id, Map.of("confirmed", true)));
      assertThrows(
          RuntimeException.class,
          () ->
              service.verify(
                  project,
                  id,
                  Map.of(
                      "confirmed",
                      true,
                      "status",
                      "VERIFIED",
                      "note",
                      "Synthetic",
                      "satisfied",
                      List.of(0))));
      report.put("missingSubmissionWitness", status);
    } finally {
      Files.move(detached, missing);
    }
    assertTrue(queue.isEmpty());
    assertEquals(entered, started.size());
    assertEquals(sent, fakeCalls.getAsInt());
    assertEquals(before, performanceAccounting(db));
    return report;
  }

  private static Map<String, Integer> performanceAccounting(StorageDatabase db) {
    var counts = new java.util.LinkedHashMap<String, Integer>();
    for (String query :
        List.of(
            "dot_members",
            "dot_receipts JOIN dot_members USING(request)",
            "dot_resume_intents JOIN dot_members USING(request)",
            "dot_members WHERE adopted IS NOT NULL",
            "dot_members WHERE notified IS NOT NULL",
            "dot_members WHERE resumed IS NOT NULL",
            "delegation_parent_admissions WHERE path='dot'",
            "delegation_parent_admissions WHERE path='dot' AND local_calls=1",
            "delegation_operations WHERE attempt_id IN (SELECT attempt FROM"
                + " delegation_parent_admissions WHERE path='dot')",
            "delegation_grant_debits WHERE attempt_id IN (SELECT attempt FROM"
                + " delegation_parent_admissions WHERE path='dot')")) {
      counts.put(query, rows(db, query));
    }
    return counts;
  }

  public static Runnable competitor(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      javax.sql.DataSource source,
      ParentBoot boot,
      ParentCommands.Member member) {
    var f = new DotJobFixture();
    try {
      f.init(root, owner, source);
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
    var host = new DotHost(f.delegation, f.service, boot);
    f.start(host, member);
    return () -> {
      try {
        assertThrows(RuntimeException.class, () -> host.deliver(f.id, member));
        assertEquals(1, rows(db, "delegation_parent_roots WHERE authority LIKE 'dot/%'"));
        assertEquals(
            0,
            rows(
                db,
                "delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='dot')"));
        assertEquals(0, rows(db, "dot_receipts"));
      } finally {
        f.checkpointService.close();
        f.admissions.close();
      }
    };
  }

  public static void exercise(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      java.util.function.Function<ParentBoot, ParentCommands.Member> select,
      java.util.function.IntSupplier calls,
      String mode,
      boolean external,
      java.util.concurrent.atomic.AtomicReference<Runnable> hook,
      Runnable policy)
      throws Exception {
    var f = new DotJobFixture();
    f.init(root, owner);
    try {
      try (var boot =
          new ParentBoot(
              db, f.checkpoints.parentOrigin(), Files.createDirectory(root.resolve("dot-proof")))) {
        var lost = new java.util.concurrent.atomic.AtomicBoolean();
        var host =
            new DotHost(
                f.delegation,
                f.service,
                boot,
                stage -> {
                  if (mode.equals("claimExpired") && stage.equals("claimed"))
                    f.clock.now = f.clock.now.plusSeconds(86401);
                  if (mode.equals("slotRace") && stage.equals("claimReady")) {
                    try (var pool =
                        java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                      try {
                        pool.submit(f::occupySlot).get(10, java.util.concurrent.TimeUnit.SECONDS);
                      } catch (Exception error) {
                        throw new AssertionError(error);
                      }
                    }
                  }
                  if (mode.equals("openRestart") && stage.equals("openOwner"))
                    throw new IllegalStateException("simulated crash");
                  if (mode.equals("replayProofLoss")
                      && stage.equals("reviewed")
                      && !lost.getAndSet(true)) throw new IllegalStateException("ack");
                  if (mode.equals(stage + "Loss") && !lost.getAndSet(true))
                    throw new IllegalStateException("commit response lost");
                  if (mode.equals("approvalOwner") && stage.equals("reviewReady"))
                    when(f.projects.currentSessionId()).thenReturn("wrong-owner");
                  if (mode.equals("partialRevoked") && stage.equals("reviewReady"))
                    f.runs.transition(owner.runId(), RunStatus.CANCELLED, null);
                  if (mode.equals(stage)) {
                    try (var pool =
                        java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                      try {
                        pool.submit(() -> f.delegation.cancel(owner.projectId(), f.id))
                            .get(10, java.util.concurrent.TimeUnit.SECONDS);
                      } catch (Exception error) {
                        throw new AssertionError(error);
                      }
                    }
                  }
                });
        if (mode.equals("wrong")) {
          assertThrows(RuntimeException.class, () -> select.apply(boot));
          assertEquals(0, rows(db, "dot_requests"));
          return;
        }
        var member = select.apply(boot);
        if (external)
          Files.writeString(owner.projectRoot().resolve("docs/a.md"), "changed after selection");
        int before = calls.getAsInt();
        f.mode = mode;
        if (mode.startsWith("orphan")) {
          if (mode.equals("orphanRestore")) {
            f.start(host, member);
            execute(db, "DELETE FROM dot_members");
            execute(db, "DELETE FROM dot_audit");
            execute(db, "DELETE FROM dot_requests");
          } else {
            execute(
                db,
                "CREATE TRIGGER fail_audit BEFORE INSERT ON dot_audit WHEN NEW.operation='CREATE' BEGIN SELECT RAISE(ABORT,'rollback after origin'); END");
            assertThrows(RuntimeException.class, () -> f.start(host, member));
            execute(db, "DROP TRIGGER fail_audit");
          }
          assertEquals(0, rows(db, "dot_requests"));
          try (var witnesses = Files.list(root.resolve("dot-proof"))) {
            assertTrue(witnesses.anyMatch(path -> path.toString().endsWith(".origin")));
          }
          assertEquals(before, calls.getAsInt());
        } else {
          if (mode.equals("requestRollback")) {
            execute(
                db,
                "CREATE TRIGGER fail_create BEFORE INSERT ON dot_members BEGIN SELECT RAISE(ABORT,'request rollback'); END");
            assertThrows(RuntimeException.class, () -> f.start(host, member));
            assertEquals(0, rows(db, "dot_requests"));
            assertEquals(0, rows(db, "dot_members"));
            assertEquals(before, calls.getAsInt());
            return;
          }
          if (mode.equals("forged")) {
            var forged =
                new ParentCommands.Member(
                    member.installation(),
                    member.review(),
                    member.agent(),
                    "wrong-role",
                    member.profile(),
                    member.backend(),
                    member.task(),
                    member.expected(),
                    member.accepting());
            assertThrows(DotException.class, () -> f.start(host, forged));
            assertEquals(0, rows(db, "dot_requests"));
            return;
          }
          if (mode.startsWith("open")) {
            f.opening(db, host, member);
            assertEquals(before, calls.getAsInt());
            if (!mode.equals("openRestart")) return;
          } else {
            f.start(host, member);
            if (mode.equals("requestedLoss")) assertTrue(lost.get());
            if (mode.equals("claimProof")) {
              try (var proofs = Files.list(root.resolve("dot-proof"))) {
                Files.writeString(
                    proofs
                        .filter(path -> path.toString().endsWith(".request"))
                        .findFirst()
                        .orElseThrow(),
                    "broken");
              }
            }
            if (mode.equals("policy")) policy.run();
            if (mode.equals("sent")) hook.set(() -> f.delegation.cancel(owner.projectId(), f.id));
            long begin = System.nanoTime();
            if (Set.of(
                    "slotFull",
                    "slotRace",
                    "claimRollback",
                    "claimWitnessLoss",
                    "claimCommitLoss",
                    "claimExpired",
                    "expiredMaintained")
                .contains(mode)) {
              f.claimFailure(db, host, member);
              assertEquals(before, calls.getAsInt());
              return;
            }
            if (mode.equals("originCancelled")) {
              f.changeC("UPDATE agent_dependencies SET state='CANCELLED',reason='user_cancelled'");
              assertThrows(RuntimeException.class, () -> host.deliver(f.id, member));
              assertEquals(0, rows(db, "delegation_parent_roots"));
              assertEquals(0, rows(db, "dot_receipts"));
              assertEquals(before, calls.getAsInt());
              return;
            }
            f.check(db, host, member, mode, external);
            if (mode.equals("ok"))
              org.slf4j.LoggerFactory.getLogger(DotJobFixture.class)
                  .info(
                      "Dot review external={} hostMillis={} storageBytes={}",
                      external,
                      (System.nanoTime() - begin) / 1000000,
                      Files.size(root.resolve("data/storage.db")));
            assertEquals(
                Set.of(
                            "expired",
                            "rootRollback",
                            "partialRoot",
                            "noEffects",
                            "policy",
                            "before",
                            "claimed",
                            "registered",
                            "claimProof",
                            "parent")
                        .contains(mode)
                    ? 0
                    : 1,
                calls.getAsInt() - before);
          }
        }
      }
      if (mode.startsWith("orphan")) {
        String project = owner.projectId();
        var other = new DotRequestRepository(f.data, f.clock);
        if (mode.equals("orphanParent")) {
          assertThrows(
              RuntimeException.class,
              () ->
                  other.create(
                      project,
                      owner.conversationId(),
                      owner.runId(),
                      owner.projectRoot().toString(),
                      DotPayload.publication(Map.of("instruction", "review")),
                      java.time.Duration.ofMinutes(1)));
        } else {
          assertThrows(
              RuntimeException.class,
              () ->
                  f.delegation.createHuman(
                      project,
                      owner.conversationId(),
                      Map.of("request_id", f.id, "instruction", "review")));
        }
        assertEquals(0, rows(db, "dot_requests"));
        assertThrows(DotException.class, () -> other.claim(project, f.id, "poll"));
        var unrelated =
            f.delegation.createHuman(
                project, owner.conversationId(), Map.of("instruction", "permitted"));
        other.claim(project, (String) unrelated.get("request_id"), "allowed");
        assertEquals(1, rows(db, "dot_requests WHERE delivery='POLL' AND status='CLAIMED'"));
        return;
      }
      if (mode.equals("openRestart")) {
        try (var next =
            new ParentBoot(db, f.checkpoints.parentOrigin(), root.resolve("dot-proof"))) {
          new DotHost(f.delegation, f.service, next);
          assertEquals(true, f.delegation.cancel(owner.projectId(), f.id).get("stopped"));
        }
      }
      if (mode.equals("reboot")) {
        try (var next =
            new ParentBoot(db, f.checkpoints.parentOrigin(), root.resolve("dot-proof"))) {
          var restarted = new DotHost(f.delegation, f.service, next);
          assertEquals("MATCHED", f.service.status(owner.projectId(), f.id).get("integrity"));
          var captured = f.scheduler.claimDue().orElseThrow();
          assertThrows(RuntimeException.class, () -> f.service.dispatch(captured));
          assertThrows(
              RuntimeException.class,
              () -> f.service.resume(owner.projectId(), f.id, Map.of("confirmed", true)));
          assertTrue(f.queue.isEmpty());
          assertTrue(restarted.installed());
          assertEquals(1, rows(db, "dot_resume_intents WHERE status='REQUESTED'"));
        }
      }
    } finally {
      f.checkpointService.close();
      f.admissions.close();
    }
  }

  private Runnable replay;

  private void opening(StorageDatabase db, DotHost host, ParentCommands.Member member)
      throws Exception {
    String project = owner.projectId();
    if (mode.equals("openDependencyRollback"))
      changeC(
          "CREATE TRIGGER fail_create BEFORE INSERT ON agent_dependencies BEGIN SELECT RAISE(ABORT,'dependency'); END");
    if (mode.equals("openBindRollback"))
      execute(
          db,
          "CREATE TRIGGER fail_bind BEFORE UPDATE OF dependency ON dot_requests BEGIN SELECT RAISE(ABORT,'bind'); END");
    if (mode.equals("openPublishRollback"))
      execute(
          db,
          "CREATE TRIGGER fail_publish BEFORE UPDATE OF published ON dot_requests WHEN NEW.published=2 BEGIN SELECT RAISE(ABORT,'publish'); END");
    if (Set.of("openDamaged", "openSideC", "openSideS").contains(mode)) start(host, member);
    else assertThrows(RuntimeException.class, () -> start(host, member));
    assertEquals(1, rows(db, "dot_members"));
    assertEquals(1, rows(db, "dot_requests"));
    assertEquals(1, rows(db, "dot_audit WHERE operation='CREATE'"));
    if (mode.equals("openSideC")) changeC("DELETE FROM agent_dependencies");
    if (mode.equals("openSideS")) execute(db, "UPDATE dot_requests SET published=0");
    if (mode.equals("openDamaged")) {
      try (var stream = Files.list(data.getParent().resolve("dot-proof"))) {
        for (var proof :
            stream
                .filter(path ->
                    path.toString().endsWith(".origin") || path.toString().endsWith(".owner"))
                .toList()) Files.writeString(proof, "broken");
      }
      var status = service.status(project, id);
      assertEquals("ADMIN_RECONCILIATION_REQUIRED", status.get("diagnosis"));
      assertEquals(Set.of("integrity", "delivery", "diagnosis"), status.keySet());
      assertThrows(RuntimeException.class, () -> delegation.cancel(project, id));
      assertEquals(0, rows(db, "dot_members WHERE stopped=1"));
      assertThrows(RuntimeException.class, () -> host.deliver(id, member));
      return;
    }
    when(projects.currentSessionId()).thenReturn("other");
    assertThrows(RuntimeException.class, () -> delegation.cancel(project, id));
    assertThrows(RuntimeException.class, () -> service.status(project, id));
    when(projects.currentSessionId()).thenReturn(owner.conversationId());
    assertThrows(RuntimeException.class, () -> delegation.cancel("other", id));
    var status = service.status(project, id);
    assertTrue(Set.of("INCONSISTENT", "UNVERIFIED").contains(status.get("integrity")));
    assertEquals(id, status.get("request_id"));
    assertThrows(RuntimeException.class, () -> host.deliver(id, member));
    assertThrows(RuntimeException.class, () -> delegation.result(project, id));
    if (mode.equals("openRestart")) return;
    assertEquals(true, delegation.cancel(project, id).get("stopped"));
    assertEquals(true, delegation.cancel(project, id).get("stopped"));
    try {
      replay.run();
    } catch (RuntimeException held) {
      assertTrue(service.status(project, id).containsKey("integrity"));
    }
    assertEquals(1, rows(db, "dot_audit WHERE operation='STOP'"));
    assertEquals(1, rows(db, "dot_requests"));
    assertEquals(1, rows(db, "dot_audit WHERE operation='CREATE'"));
    assertEquals(0, rows(db, "delegation_parent_roots"));
    assertEquals(0, rows(db, "delegation_parent_admissions"));
    assertEquals(0, rows(db, "dot_receipts"));
    assertTrue(queue.isEmpty());
  }

  private String mode;
  private String poll;

  private void occupySlot() {
    var second = new DotRequestRepository(data, clock);
    single(second);
    second.claim(owner.projectId(), poll, "poller");
  }

  private static void single(DotRequestRepository repository) {
    repository.limits(
        1,
        8,
        java.time.Duration.ofHours(1),
        java.time.Duration.ofDays(7),
        java.time.Duration.ofDays(90));
  }

  private void claimFailure(StorageDatabase db, DotHost host, ParentCommands.Member member) {
    String project = owner.projectId();
    if (mode.startsWith("slot")) {
      single(repo);
      poll =
          (String)
              repo.create(
                      project,
                      null,
                      null,
                      owner.projectRoot().toString(),
                      Map.of("instruction", "poll"),
                      java.time.Duration.ofHours(1))
                  .get("request_id");
      if (mode.equals("slotFull")) occupySlot();
    }
    if (mode.equals("claimRollback"))
      execute(
          db,
          "CREATE TRIGGER fail_checkpoint BEFORE UPDATE OF checkpoint ON dot_members BEGIN SELECT RAISE(ABORT,'claim rollback'); END");
    if (mode.equals("expiredMaintained")) {
      clock.now = clock.now.plusSeconds(86401);
      repo.maintain();
    }
    assertThrows(RuntimeException.class, () -> host.deliver(id, member));
    boolean held = Set.of("claimWitnessLoss", "claimCommitLoss", "claimExpired").contains(mode);
    String expected = held ? "UNKNOWN" : mode.equals("expiredMaintained") ? "EXPIRED" : "REJECTED";
    assertEquals(1, rows(db, "dot_requests WHERE delivery='HOST' AND status='" + expected + "'"));
    if (!held) {
      assertEquals(1, rows(db, "dot_audit WHERE operation='UNOPENED'"));
      assertEquals(
          "FAILED",
          dependencies
              .get(
                  project,
                  DotRequestRepository.hosted(id, () -> repo.owner(project, id)).dependency())
              .state()
              .name());
    }
    if (mode.startsWith("slot"))
      assertEquals(1, rows(db, "dot_requests WHERE delivery='POLL' AND status='CLAIMED'"));
    assertThrows(RuntimeException.class, () -> host.deliver(id, member));
    assertEquals(0, rows(db, "delegation_parent_roots"));
    assertEquals(0, rows(db, "delegation_parent_admissions"));
    assertEquals(0, rows(db, "dot_receipts"));
    assertEquals(
        held && !mode.equals("claimWitnessLoss") ? 1 : 0,
        rows(db, "dot_members WHERE checkpoint IS NOT NULL"));
  }

  void start(DotHost host, ParentCommands.Member member) {
    var policy =
        new ToolPermissionPolicy(
            new ToolPermissionProperties(
                true,
                Set.of(ActionCapability.NETWORK_WRITE, ActionCapability.EXTERNAL_SIDE_EFFECT),
                null,
                null));
    delegation.configureRuntime(runs, dependencies, checkpoints, policy);
    var execution =
        new RunExecutionContext(
            owner.runId(),
            new OutputLimitRunBudget(2, 5),
            new ProgressEvaluator(owner.projectRoot(), null),
            new AgentEventFactory(clock),
            e -> {});
    execution.setRunContext(owner);
    execution.setUserRequest("てんてんに技術調査を依頼してください");
    delegation.authoriseHumanInput(owner, execution.userRequest());
    execution.setToolPermissionGuard(
        new ToolPermissionGuard(policy, new AgentEventFactory(clock), e -> {}));

    id = UUID.randomUUID().toString();
    var input =
        Map.<String, Object>of(
            "instruction",
            member.task(),
            "expected_output",
            member.expected(),
            "acceptance_criteria",
            List.of("check source"));
    replay = () -> delegation.requestHosted(execution, input, id, member);
    if ("requestedLoss".equals(mode))
      assertThrows(
          RuntimeException.class, () -> delegation.requestHosted(execution, input, id, member));
    var first = delegation.requestHosted(execution, input, id, member);
    assertEquals(first, delegation.requestHosted(execution, input, id, member));
    assertEquals(1, execution.budgetSnapshot().llmCalls());
    var replacement = new java.util.LinkedHashMap<>(input);
    replacement.put("acceptance_criteria", List.of("different"));
    assertThrows(
        DotException.class, () -> delegation.requestHosted(execution, replacement, id, member));
    var wrong =
        new ParentCommands.Member(
            member.installation(),
            member.review(),
            member.agent(),
            "other",
            member.profile(),
            member.backend(),
            member.task(),
            member.expected(),
            member.accepting());
    assertThrows(DotException.class, () -> delegation.requestHosted(execution, input, id, wrong));
    assertThrows(DotException.class, () -> host.deliver(id, wrong));
    var history =
        List.<org.springframework.ai.chat.messages.Message>of(
            org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                .responses(
                    List.of(
                        new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                            "call", "requestDotResearch", "accepted")))
                .build());
    if ("openWaitRollback".equals(mode)) runs.transition(owner.runId(), RunStatus.CANCELLED, null);
    if (Set.of("openWaitLoss", "openPublishLoss", "openWaitRollback", "openPublishRollback")
        .contains(this.mode == null ? "" : this.mode)) {
      execution.suspendIfWaiting(history);
      throw new IllegalStateException("wait not accepted");
    }
    assertThrows(RunWaitingException.class, () -> execution.suspendIfWaiting(history));

    if ("openCheckpointRollback".equals(mode)) {
      try {
        changeC(
            "CREATE TRIGGER fail_snapshot BEFORE INSERT ON checkpoint_revisions BEGIN SELECT RAISE(ABORT,'no snapshot'); END");
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    }
    checkpointService.finish(owner, "WAITING");
    if ("openCheckpointLoss".equals(mode))
      throw new IllegalStateException("lost checkpoint response");
    admissions.transition(owner.runId(), RunStatus.WAITING);
  }

  void check(
      StorageDatabase db, DotHost host, ParentCommands.Member member, String mode, boolean external)
      throws Exception {
    String project = owner.projectId();
    assertTrue(repo.list(Set.of(project), "PENDING", null, 20).isEmpty());
    assertThrows(DotException.class, () -> repo.claim(project, id, "poller"));
    var other = new DotRequestRepository(data, clock);
    var tools = new DotMcpTools(other, Set.of(project), true);
    for (String action :
        List.of("rei_request_get", "rei_request_claim", "rei_request_result_submit"))
      assertTrue(tools.call(action, Map.of("request_id", id)).isError());
    var verified =
        Map.<String, Object>of(
            "confirmed", true, "status", "VERIFIED", "note", "checked", "satisfied", List.of(0));
    var yes = Map.<String, Object>of("confirmed", true);
    if (mode.equals("noEffects")) {
      runs.transition(owner.runId(), RunStatus.CANCELLED, null);
      assertThrows(RuntimeException.class, () -> host.deliver(id, member));
      assertEquals(1, rows(db, "dot_requests WHERE status='REJECTED'"));
      assertEquals(0, rows(db, "delegation_parent_roots"));
      assertEquals(0, rows(db, "delegation_parent_admissions"));
      return;
    }
    if (mode.equals("submitRollback")) {
      execute(
          db,
          "CREATE TRIGGER fail_submit BEFORE INSERT ON dot_receipts BEGIN SELECT RAISE(ABORT,'submit rollback'); END");
      assertThrows(RuntimeException.class, () -> host.deliver(id, member));
      assertEquals(1, rows(db, "dot_requests WHERE status='UNKNOWN'"));
      assertEquals(0, rows(db, "dot_receipts"));
      assertEquals(1, rows(db, "delegation_parent_admissions WHERE path='dot' AND local_calls=1"));
      host.deliver(id, member);
      return;
    }
    if (mode.equals("partialRoot") || mode.equals("rootRollback")) {
      if (mode.equals("partialRoot"))
        execute(
            db,
            "CREATE TRIGGER fail_root BEFORE INSERT ON delegation_parent_roots BEGIN SELECT RAISE(ABORT,'root rollback'); END");
      else
        changeC(
            "CREATE TRIGGER fail_c BEFORE INSERT ON checkpoint_parent_origins BEGIN SELECT RAISE(ABORT,'origin rollback'); END");
      assertThrows(RuntimeException.class, () -> host.deliver(id, member));
      assertThrows(IllegalStateException.class, () -> host.deliver(id, member));
      assertEquals(1, rows(db, "dot_requests WHERE status='UNKNOWN'"));
      assertEquals(0, rows(db, "delegation_parent_roots"));
      try (var c = database.getConnection();
          var st = c.createStatement();
          var result = st.executeQuery("SELECT count(*) FROM checkpoint_parent_origins")) {
        assertEquals(mode.equals("partialRoot") ? 1 : 0, result.getInt(1));
      }
      return;
    }
    if (mode.equals("before")) delegation.cancel(project, id);
    if (mode.equals("expired")) clock.now = clock.now.plusSeconds(86401);
    if (mode.equals("parent")) runs.transition(owner.runId(), RunStatus.CANCELLED, null);
    if (Set.of(
            "before",
            "claimed",
            "registered",
            "candidate",
            "expired",
            "parent",
            "policy",
            "sent",
            "disconnect",
            "claimProof")
        .contains(mode)) {
      assertThrows(RuntimeException.class, () -> host.deliver(id, member));
      assertEquals(0, rows(db, "dot_receipts"));
      assertEquals(0, rows(db, "dot_members WHERE adopted IS NOT NULL"));
      if (mode.equals("sent") || mode.equals("disconnect")) {
        assertEquals(
            1,
            rows(
                db,
                "delegation_grant_debits WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='dot')"));
        assertEquals(
            1,
            rows(
                db,
                "delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='dot')"));
      }
      assertThrows(RuntimeException.class, () -> other.claim(project, id, "new-worker"));
      return;
    }
    if (mode.equals("ok")) {
      try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
        var barrier = new java.util.concurrent.CyclicBarrier(4);
        var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 4; i++) {
          int index = i;
          tasks.add(
              pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                if (index < 2) host.deliver(id, member);
                else
                  assertThrows(DotException.class, () -> other.claim(project, id, "poll-" + index));
                return null;
              }));
        }
        for (var task : tasks) task.get(30, java.util.concurrent.TimeUnit.SECONDS);
      }
    } else if (mode.equals("submittedLoss"))
      assertThrows(RuntimeException.class, () -> host.deliver(id, member));
    else host.deliver(id, member);
    host.deliver(id, member);
    assertEquals(1, rows(db, "dot_members"));
    assertEquals(1, rows(db, "dot_receipts"));
    assertEquals("PENDING_REVIEW", service.status(project, id).get("validation_status"));
    assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
    assertThrows(DotException.class, () -> other.result(project, id));
    assertThrows(DotException.class, () -> service.status("other", id));
    try (var scope = dev.mikoto2000.rei.core.chat.AgentRunScope.open(owner)) {
      assertThrows(DotException.class, () -> service.verify(project, id, verified));
      assertThrows(DotException.class, () -> delegation.result(project, id));
    }
    assertEquals("PENDING_REVIEW", delegation.result(project, id).get("validation_status"));
    if (mode.equals("cli")) {
      var api = new dev.mikoto2000.rei.web.DotController(delegation, service);
      assertThrows(DotException.class, () -> api.result(project, id));
      assertThrows(DotException.class, () -> api.cancel(project, id));
      assertThrows(
          DotException.class,
          () ->
              api.verify(
                  project,
                  id,
                  new dev.mikoto2000.rei.web.DotController.ReviewRequest(
                      true, "VERIFIED", "forged", List.of(0))));

      for (String verb : List.of("status", "result")) {
        var command = new DotCommand(delegation, projects);
        command.setResumes(service);
        var out = new java.io.StringWriter();
        var cli = new picocli.CommandLine(command).setOut(new java.io.PrintWriter(out, true));
        assertEquals(0, cli.execute(verb, id));
        assertTrue(out.toString().contains("rei.delegation/v1"), out.toString());
      }
      when(projects.currentSessionId()).thenReturn("unrelated");
      assertThrows(DotException.class, () -> delegation.result(project, id));
      assertThrows(DotException.class, () -> service.verify(project, id, verified));
      when(projects.currentSessionId()).thenReturn(owner.conversationId());
    }
    if (Set.of(
            "partialReview",
            "duplicatePartial",
            "partialTerminal",
            "negativeRestore",
            "reviewAltered",
            "historyMissing",
            "historyReuse",
            "negativeLoss",
            "failedReplay",
            "negativeNotify",
            "partialRevoked",
            "decisionStop",
            "duplicateAdoption",
            "refusedRestore")
        .contains(mode)) {
      decisions(db, verified);
      return;
    }
    if (mode.equals("dependencyEnded") || mode.equals("approvalOwner")) {
      if (mode.equals("dependencyEnded"))
        changeC("UPDATE agent_dependencies SET state='CANCELLED',reason='user_cancelled'");
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      assertEquals(0, rows(db, "dot_audit WHERE operation='VERIFY'"));
      assertEquals(0, rows(db, "dot_members WHERE adopted IS NOT NULL"));
      return;
    }
    if (Set.of(
            "negativeFact",
            "positiveFact",
            "lostFact",
            "replayProofLoss",
            "prematureFact",
            "positiveRollback")
        .contains(mode)) {
      var decision =
          mode.equals("negativeFact")
              ? Map.<String, Object>of("confirmed", true, "status", "REJECTED", "note", "rejected")
              : verified;
      if (mode.equals("replayProofLoss")) {
        assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
        execute(db, "UPDATE dot_resume_intents SET status='ADMITTED'");
        assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
        assertEquals(0, rows(db, "dot_members WHERE adopted IS NOT NULL"));
      } else if (mode.equals("prematureFact")) {
        changeC("UPDATE agent_dependencies SET state='COMPLETED', reason='dot_verified'");
      } else if (mode.equals("positiveRollback")) {
        changeC(
            "CREATE TRIGGER abort_fact BEFORE INSERT ON agent_dependency_facts BEGIN SELECT RAISE(ABORT,'lost'); END");
        assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
        changeC("DROP TRIGGER abort_fact");
        assertEquals("UNVERIFIED", service.status(project, id).get("integrity"));
        service.verify(project, id, verified);
        assertEquals(1, rows(db, "dot_audit WHERE operation='NOTIFY'"));
        assertEquals("MATCHED", service.status(project, id).get("integrity"));
        return;
      } else if (mode.equals("lostFact")) {
        service.verify(project, id, decision);
        changeC("UPDATE agent_dependency_facts SET event='other' WHERE state='COMPLETED'");
      } else {
        execute(
            db,
            "CREATE TRIGGER fail_log BEFORE INSERT ON dot_audit WHEN NEW.operation='REVIEW_PARENT' BEGIN SELECT RAISE(ABORT,'audit'); END");
        assertThrows(RuntimeException.class, () -> service.verify(project, id, decision));
        execute(db, "DROP TRIGGER fail_log");
        changeC("DELETE FROM agent_dependency_facts WHERE state IN ('FAILED','COMPLETED')");
        changeC(
            "UPDATE agent_dependencies SET state='WAITING', reason='watch_pending',version=version-1");
        assertThrows(RuntimeException.class, () -> service.verify(project, id, decision));
        assertEquals(0, rows(db, "dot_audit WHERE operation='REVIEW_PARENT'"));
        assertTrue(
            dependencies.pendingFacts().stream()
                .noneMatch(e -> Set.of("FAILED", "COMPLETED").contains(e.state().toString())));
      }
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertTrue(queue.isEmpty());
      return;
    }
    if (mode.equals("notifyExpired")) {
      clock.now = clock.now.plusSeconds(86401);
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      assertEquals(0, rows(db, "dot_members WHERE notified IS NOT NULL"));
      return;
    }
    if (mode.equals("corruptStop")) {
      execute(db, "UPDATE dot_receipts SET result='{}'");
      assertEquals("INCONSISTENT", delegation.cancel(project, id).get("integrity"));
      assertEquals(1, rows(db, "dot_members WHERE stopped=1"));
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      return;
    }
    if (Set.of("cLost", "sLost", "proofLost", "unknownUsage").contains(mode)) {
      if (mode.equals("cLost")) changeC("DELETE FROM checkpoint_parent_commands");
      if (mode.equals("sLost"))
        execute(db, "DELETE FROM delegation_parent_admissions WHERE path='dot'");
      if (mode.equals("proofLost")) {
        try (var files = Files.list(data.getParent().resolve("dot-proof"))) {
          Files.writeString(
              files
                  .filter(path -> path.toString().endsWith(".submission"))
                  .findFirst()
                  .orElseThrow(),
              "missing");
        }
      }
      if (mode.equals("unknownUsage"))
        execute(
            db,
            "UPDATE delegation_parent_admissions SET local_tokens=NULL,local_unknown=1 WHERE path='dot'");
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      assertEquals(0, rows(db, "dot_members WHERE adopted IS NOT NULL"));
      return;
    }
    if (mode.equals("notifyRollback")) {
      execute(
          db,
          "CREATE TRIGGER fail_notify BEFORE UPDATE OF notified ON dot_members BEGIN SELECT RAISE(ABORT,'notification rollback'); END");
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      assertEquals(1, rows(db, "dot_members WHERE adopted IS NOT NULL AND notified IS NULL"));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      return;
    }
    if (mode.equals("reviewRollback")) {
      execute(
          db,
          "CREATE TRIGGER fail_review BEFORE UPDATE OF reviewed ON dot_members BEGIN SELECT RAISE(ABORT,'review rollback'); END");
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      assertEquals(1, rows(db, "dot_requests WHERE validation='PENDING_REVIEW'"));
      assertEquals(0, rows(db, "dot_members WHERE adopted IS NOT NULL"));
      return;
    }
    if (mode.equals("rejected")) {
      service.verify(
          project, id, Map.of("confirmed", true, "status", "REJECTED", "note", "not supported"));
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals(1, rows(db, "dot_members WHERE adopted IS NULL AND notified IS NULL"));
      return;
    }
    if (mode.equals("after")) delegation.cancel(project, id);
    if (mode.equals("restored"))
      execute(db, "UPDATE delegation_parent_roots SET stop_version=0 WHERE state='CLOSED'");
    if (mode.equals("corrupt")) execute(db, "UPDATE dot_receipts SET result='{}'");
    if (mode.equals("revoked")) runs.transition(owner.runId(), RunStatus.CANCELLED, null);
    if (Set.of(
            "after",
            "restored",
            "corrupt",
            "revoked",
            "reviewed",
            "adopted",
            "reviewedLoss",
            "adoptedLoss",
            "notifiedLoss")
        .contains(mode)) {
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      if (mode.endsWith("Loss")) {
        service.verify(project, id, verified);
        assertEquals(1, rows(db, "dot_audit WHERE operation='VERIFY'"));
      } else {
        assertEquals(
            mode.equals("adopted") ? 1 : 0, rows(db, "dot_members WHERE adopted IS NOT NULL"));
        assertEquals(0, rows(db, "dot_members WHERE notified IS NOT NULL"));
        assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
        return;
      }
    } else service.verify(project, id, verified);
    assertEquals("MATCHED", service.status(project, id).get("integrity"));
    if (Set.of("notificationReason", "reviewEpoch", "changedHead").contains(mode)) {
      if (mode.equals("notificationReason"))
        changeC("UPDATE agent_dependencies SET reason='unrelated'");
      if (mode.equals("reviewEpoch")) changeC("UPDATE agent_dependencies SET version=version+1");
      if (mode.equals("changedHead")) changeC("UPDATE checkpoint_heads SET revision=revision+1");
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals(1, rows(db, "dot_resume_intents WHERE status='NOT_REQUESTED'"));
      assertTrue(queue.isEmpty());
      return;
    }
    if (mode.equals("oldLease")) {
      var task = DotRequestRepository.hosted(id, () -> repo.owner(project, id)).task();
      assertTrue(checkpoints.acquire(project, task, "other"));
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals(1, rows(db, "dot_resume_intents WHERE status='NOT_REQUESTED'"));
      return;
    }
    if (mode.equals("notified")) {
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals(0, rows(db, "dot_resume_intents WHERE schedule IS NOT NULL"));
      return;
    }
    if (mode.equals("reviewTamper")) {
      execute(db, "UPDATE dot_requests SET review_note='{}'");
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertTrue(queue.isEmpty());
      return;
    }
    if (mode.equals("intentRollback"))
      execute(
          db,
          "CREATE TRIGGER fail_intent BEFORE UPDATE OF revision ON dot_resume_intents BEGIN SELECT RAISE(ABORT,'intent rollback'); END");
    if (mode.equals("reserveRollback"))
      changeC(
          "CREATE TRIGGER fail_timer BEFORE INSERT ON agent_schedules BEGIN SELECT RAISE(ABORT,'timer rollback'); END");
    if (Set.of("intentRollback", "reserveRollback", "intent", "timer").contains(mode)) {
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals(0, rows(db, "dot_resume_intents WHERE schedule IS NOT NULL"));
      assertTrue(queue.isEmpty());
      return;
    }
    if (Set.of("timerLoss", "intentLoss", "activatedLoss").contains(mode))
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
    service.resume(project, id, yes);
    assertEquals(
        1,
        scheduler
            .createdByRun(
                project, owner.projectRoot().toString(), owner.conversationId(), owner.runId())
            .size());
    service.resume(project, id, yes);
    advance();
    if (mode.equals("missingIntent")) {
      execute(
          db, "UPDATE dot_resume_intents SET status='NOT_REQUESTED',revision=NULL,schedule=NULL");
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      return;
    }
    if (mode.equals("reboot")) return;
    if (mode.equals("timerRestore")) {
      dev.mikoto2000.rei.temporal.ScheduleFixture.restoreWithoutTimer(database);
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertTrue(scheduler.claimDue().isEmpty());
      return;
    }
    var writer = dev.mikoto2000.rei.temporal.ScheduleFixture.writer(database);
    String timerId =
        scheduler
            .createdByRun(
                project, owner.projectRoot().toString(), owner.conversationId(), owner.runId())
            .getFirst()
            .task()
            .id();
    if (Set.of("timerCancelled", "cancelRestore", "cancelSilentRestore").contains(mode)) {
      scheduler.cancel(project, timerId);
      if (!mode.equals("cancelSilentRestore"))
        assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      if (!mode.equals("timerCancelled")) {
        writer.sql("UPDATE agent_schedules SET status='SCHEDULED'").update();
        writer.sql("DELETE FROM agent_schedule_history WHERE status='CANCELLED'").update();
        var restored = scheduler.claimDue().orElseThrow();
        assertThrows(RuntimeException.class, () -> service.dispatch(restored));
      }
      assertTrue(queue.isEmpty());
      return;
    }
    if (Set.of("admittedEarly", "historyRewrite", "receiptRewrite", "sameSize").contains(mode)) {
      if (mode.equals("admittedEarly"))
        execute(db, "UPDATE dot_resume_intents SET status='ADMITTED'");
      if (mode.equals("historyRewrite"))
        writer
            .sql("UPDATE agent_schedule_history SET detail='other' WHERE status='SCHEDULED'")
            .update();
      if (mode.equals("sameSize"))
        writer
            .sql("UPDATE agent_schedule_history SET timestamp=timestamp+1 WHERE status='PENDING'")
            .update();
      if (mode.equals("receiptRewrite"))
        execute(db, "UPDATE dot_receipts SET receipt=json_set(receipt,'$.receipt_id','other')");
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertThrows(
          RuntimeException.class, () -> service.dispatch(scheduler.claimDue().orElseThrow()));
      assertTrue(queue.isEmpty());
      return;
    }
    var entry = scheduler.claimDue().orElseThrow();
    if (mode.equals("queueState"))
      assertEquals("UNVERIFIED", service.status(project, id).get("integrity"));
    if (mode.equals("wrongDelivery")) {
      var task = entry.task();
      var wrong =
          new dev.mikoto2000.rei.temporal.ScheduledAgentTask(
              task.id(),
              task.createdAt(),
              task.executeAt().plusSeconds(1),
              task.action(),
              task.conversationId());
      var changed =
          new PersistentAgentScheduler.Entry(
              wrong,
              entry.projectId(),
              entry.projectRoot(),
              entry.status(),
              entry.runId(),
              entry.outcome());
      assertThrows(RuntimeException.class, () -> service.dispatch(changed));
      assertTrue(queue.isEmpty());
      assertEquals(1, rows(db, "dot_resume_intents WHERE status='REQUESTED' AND run IS NULL"));
      return;
    }
    if (mode.equals("reserved")) {
      delegation.cancel(project, id);
      assertThrows(RuntimeException.class, () -> service.dispatch(entry));
      assertTrue(queue.isEmpty());
      return;
    }
    if (mode.equals("staleTimer")) {
      execute(db, "UPDATE dot_resume_intents SET revision=revision+1");
      assertThrows(RuntimeException.class, () -> service.dispatch(entry));
      assertTrue(queue.isEmpty());
      return;
    }
    assertTrue(service.dispatch(entry).success());
    assertEquals(1, queue.size());
    if (mode.startsWith("lease")) {
      String task = DotRequestRepository.hosted(id, () -> repo.owner(project, id)).task();
      var checkpoint = checkpoints.get(project, task);
      checkpoints.release(project, task, entry.runId());
      if (mode.equals("leaseTransferred")) assertTrue(checkpoints.acquire(project, task, "other"));
      var status = service.status(project, id);
      assertThrows(RuntimeException.class, queue.removeFirst()::run);
      assertEquals("INCONSISTENT", status.get("integrity"));
      assertTrue(started.isEmpty());
      assertEquals(0, rows(db, "dot_members WHERE resumed IS NOT NULL"));
      assertEquals(checkpoint.revision(), checkpoints.get(project, task).revision());
      assertEquals(mode.equals("leaseTransferred"), checkpoints.leased(project, task));
      return;
    }
    if (mode.equals("dispatchTwice")) {
      assertThrows(RuntimeException.class, () -> service.dispatch(entry));
      assertEquals(1, queue.size());
    }
    if (mode.equals("timerCompleted")) scheduler.finish(entry, "COMPLETED", "admitted");
    if (mode.equals("queueState")) {
      assertEquals("UNVERIFIED", service.status(project, id).get("integrity"));
      assertEquals(false, service.status(project, id).get("resumed"));
    }
    if (Set.of(
            "runChanged",
            "timerRewind",
            "oldCheckpoint",
            "newCheckpoint",
            "queueCancel",
            "lostAdmission",
            "lostDispatch",
            "enterRollback")
        .contains(mode)) {
      if (mode.equals("timerRewind")) {
        writer.sql("UPDATE agent_schedules SET status='SCHEDULED',run=NULL").update();
        writer.sql("DELETE FROM agent_schedule_history WHERE status='RUNNING'").update();
      }
      if (mode.equals("runChanged")) {
        writer.sql("UPDATE agent_schedules SET run='other'").update();
        writer
            .sql("UPDATE agent_schedule_history SET detail='other' WHERE status='RUNNING'")
            .update();
      }
      if (mode.equals("lostDispatch"))
        execute(db, "UPDATE dot_resume_intents SET status='REQUESTED',run=NULL");
      if (mode.equals("lostAdmission"))
        execute(db, "UPDATE dot_resume_intents SET status='STARTED'");
      if (mode.equals("queueCancel")) runs.transition(entry.runId(), RunStatus.CANCELLED, null);
      if (mode.equals("enterRollback"))
        execute(
            db,
            "CREATE TRIGGER fail_enter BEFORE UPDATE OF resumed ON dot_members BEGIN SELECT RAISE(ABORT,'no entry'); END");
      if (mode.endsWith("Checkpoint"))
        changeC(
            "UPDATE checkpoint_revisions SET snapshot=snapshot||' ' WHERE revision=(SELECT revision FROM checkpoint_heads)-"
                + (mode.equals("oldCheckpoint") ? "1" : "0"));
      assertThrows(RuntimeException.class, queue.removeFirst()::run);
      assertTrue(started.isEmpty());
      if (!mode.equals("queueCancel"))
        assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.dispatch(entry));
      assertEquals(0, rows(db, "dot_members WHERE resumed IS NOT NULL"));
      assertEquals(1, rows(db, "dot_audit WHERE operation='RESUME' AND outcome='ADMITTED'"));
      return;
    }
    if (mode.equals("workerRestore") || mode.equals("parentCancel")) {
      if (mode.equals("workerRestore"))
        execute(db, "UPDATE dot_resume_intents SET revision=revision+1");
      else runs.transition(owner.runId(), RunStatus.CANCELLED, null);
      assertThrows(RuntimeException.class, queue.removeFirst()::run);
      assertTrue(started.isEmpty());
      return;
    }
    if (mode.equals("lateStop")) {
      delegation.cancel(project, id);
      assertThrows(RuntimeException.class, queue.removeFirst()::run);
      var retained = service.status(project, id);
      assertEquals("ADMITTED", retained.get("resume_status"));
      assertEquals("UNVERIFIED", retained.get("integrity"));
      assertTrue(started.isEmpty());
      return;
    }
    if (mode.equals("enqueued")) {
      delegation.cancel(project, id);
      assertThrows(DotException.class, queue.removeFirst()::run);
      assertTrue(started.isEmpty());
      return;
    }
    queue.removeFirst().run();
    assertEquals(1, started.size());
    if (mode.equals("afterEntry")) {
      assertEquals("MATCHED", service.status(project, id).get("integrity"));
      execute(db, "UPDATE dot_resume_intents SET status='STARTED'");
      assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
      assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
      assertTrue(queue.isEmpty());
    }
    assertEquals(AgentRunContext.Mode.READ_ONLY, started.getFirst().mode());
    assertTrue(scheduler.claimDue().isEmpty());
    assertEquals(
        1,
        rows(
            db,
            "dot_members WHERE adopted IS NOT NULL AND notified IS NOT NULL AND resumed IS NOT NULL"));
    assertEquals(1, rows(db, "dot_receipts"));
    assertEquals(
        1,
        rows(
            db,
            "dot_resume_intents WHERE status='"
                + (mode.equals("afterEntry") ? "STARTED" : "ADMITTED")
                + "'"));
    for (String event : List.of("CLAIM", "VERIFY", "ADOPT", "NOTIFY"))
      assertEquals(1, rows(db, "dot_audit WHERE operation='" + event + "'"), event);
    assertEquals(1, rows(db, "dot_requests"));
    assertEquals(1, rows(db, "dot_members WHERE ordinal=0 AND checkpoint>0"));
    if (!external)
      assertEquals(
          1, rows(db, "delegation_parent_admissions WHERE local_calls=1 AND local_reserved=1"));
    assertEquals(1, rows(db, "delegation_parent_roots WHERE state='CLOSED'"));
    assertEquals(
        1, rows(db, "delegation_parent_admissions WHERE path='dot' AND adopted=1 AND version=1"));
    for (var table :
        List.of(
            "delegation_operations WHERE attempt_id IN ",
            "delegation_grant_debits WHERE attempt_id IN "))
      assertEquals(
          external ? 1 : 0,
          rows(db, table + "(SELECT attempt FROM delegation_parent_admissions WHERE path='dot')"));
  }

  private void decisions(StorageDatabase db, Map<String, Object> verified) throws Exception {
    String project = owner.projectId();
    var partial =
        Map.<String, Object>of(
            "confirmed", true, "status", "PARTIALLY_VERIFIED", "note", "first check");
    var second =
        Map.<String, Object>of(
            "confirmed", true, "status", "PARTIALLY_VERIFIED", "note", "second check");
    var refusal =
        Map.<String, Object>of(
            "confirmed",
            true,
            "status",
            mode.equals("failedReplay") ? "FAILED" : "REJECTED",
            "note",
            "insufficient");
    if (mode.equals("partialRevoked")) {
      assertThrows(RuntimeException.class, () -> service.verify(project, id, partial));
      assertEquals(0, rows(db, "dot_audit WHERE operation='VERIFY'"));
      return;
    }
    if (mode.equals("duplicateAdoption")) {
      service.verify(project, id, verified);
      service.verify(project, id, verified);
      assertEquals(1, rows(db, "dot_audit WHERE operation='VERIFY'"));
      assertEquals(1, rows(db, "dot_audit WHERE operation='ADOPT'"));
      assertEquals(1, rows(db, "dot_audit WHERE operation='NOTIFY'"));
      assertThrows(RuntimeException.class, () -> service.verify(project, id, refusal));
      return;
    }
    if (mode.equals("negativeNotify"))
      changeC(
          "CREATE TRIGGER refuse_notification BEFORE UPDATE OF state ON agent_dependencies BEGIN SELECT RAISE(ABORT,'lost'); END");
    if (Set.of("negativeNotify", "negativeLoss", "failedReplay", "refusedRestore").contains(mode)) {
      if (mode.equals("negativeNotify") || mode.equals("negativeLoss"))
        assertThrows(RuntimeException.class, () -> service.verify(project, id, refusal));
      if (mode.equals("negativeNotify")) changeC("DROP TRIGGER refuse_notification");
      service.verify(project, id, refusal);
      service.verify(project, id, refusal);
      assertEquals(1, rows(db, "dot_audit WHERE operation='VERIFY'"));
      assertEquals(1, rows(db, "dot_audit WHERE operation='REVIEW_PARENT'"));
      assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
      if (!mode.equals("refusedRestore")) return;
    } else {
      service.verify(project, id, partial);
      if (mode.equals("decisionStop")) {
        assertEquals(1, rows(db, "dot_members WHERE stopped=1"));
        assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
        return;
      }
      if (mode.equals("partialTerminal")) {
        service.verify(project, id, refusal);
        assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
        assertEquals(2, rows(db, "dot_audit WHERE operation='VERIFY'"));
        return;
      }
      if (mode.equals("duplicatePartial")) {
        service.verify(project, id, partial);
        service.verify(project, id, second);
        service.verify(project, id, partial);
        assertEquals(2, rows(db, "dot_audit WHERE operation='VERIFY'"));
        assertEquals(
            1, rows(db, "dot_requests WHERE json_extract(review_note,'$.note')='second check'"));
        return;
      }
      if (mode.equals("partialReview")) {
        service.verify(project, id, second);
        service.verify(project, id, verified);
        assertEquals(3, rows(db, "dot_audit WHERE operation='VERIFY'"));
        assertEquals(1, rows(db, "dot_members WHERE adopted IS NOT NULL AND notified IS NOT NULL"));
        assertEquals(3, service.status(project, id).get("review_revision"));
        return;
      }
    }
    if (mode.endsWith("Restore")) {
      execute(
          db,
          "UPDATE dot_requests SET status='RESULT_RECEIVED',validation='PENDING_REVIEW',review_note=NULL");
      execute(db, "UPDATE dot_members SET reviewed=NULL");
    }
    if (mode.equals("reviewAltered"))
      execute(db, "UPDATE dot_requests SET review_note=json_set(review_note,'$.note','forged')");
    if (mode.equals("historyMissing"))
      execute(db, "UPDATE dot_requests SET review_note=json_remove(review_note,'$.history')");
    if (mode.equals("historyReuse")) {
      try (var proofs = Files.list(data.getParent().resolve("dot-proof"))) {
        Files.writeString(
            proofs.filter(path -> path.toString().endsWith(".review1")).findFirst().orElseThrow(),
            "b".repeat(64));
      }
    }
    assertEquals("INCONSISTENT", service.status(project, id).get("integrity"));
    assertThrows(RuntimeException.class, () -> service.verify(project, id, verified));
    assertEquals(0, rows(db, "dot_members WHERE adopted IS NOT NULL OR notified IS NOT NULL"));
  }

  private javax.sql.DataSource database;

  private void changeC(String sql) throws Exception {
    try (var c = database.getConnection();
        var st = c.createStatement()) {
      st.execute(sql);
    }
  }

  static void execute(StorageDatabase db, String sql) {
    db.transaction(c -> {
      try (var st = c.createStatement()) {
        st.execute(sql);
        return null;
      }
    });
  }

  static int rows(StorageDatabase db, String table) {
    return db.read(c -> {
      try (var st = c.createStatement();
          var r = st.executeQuery("SELECT count(*) FROM " + table)) {
        return r.getInt(1);
      }
    });
  }
}
