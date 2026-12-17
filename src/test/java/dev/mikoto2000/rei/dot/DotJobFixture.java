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

  private void init(Path root, AgentRunContext caller) throws Exception {
    owner = caller;
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("dot.db"));
    var settings = new CheckpointProperties();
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
    repo = new DotRequestRepository(root.resolve("data"), clock);
    var projects = mock(ProjectService.class);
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

  public static void exercise(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      java.util.function.Function<ParentBoot, ParentCommands.Member> select,
      java.util.function.IntSupplier calls,
      String mode,
      boolean external)
      throws Exception {
    var f = new DotJobFixture();
    f.init(root, owner);
    try (var boot =
        new ParentBoot(
            db, f.checkpoints.parentOrigin(), Files.createDirectory(root.resolve("dot-proof")))) {
      var host = new DotHost(f.delegation, f.service, boot);
      var member = select.apply(boot);
      int before = calls.getAsInt();
      f.start(host, member);
      f.check(db, host, member, mode, external);
      assertEquals(1, calls.getAsInt() - before);
    } finally {
      f.checkpointService.close();
      f.admissions.close();
    }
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
    host.request(execution, input, id, member);
    var history =
        List.<org.springframework.ai.chat.messages.Message>of(
            org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                .responses(
                    List.of(
                        new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                            "call", "requestDotResearch", "accepted")))
                .build());
    assertThrows(RunWaitingException.class, () -> execution.suspendIfWaiting(history));

    checkpointService.finish(owner, "WAITING");
    admissions.transition(owner.runId(), RunStatus.WAITING);
  }

  void check(
      StorageDatabase db, DotHost host, ParentCommands.Member member, String mode, boolean external)
      throws Exception {
    String project = owner.projectId();
    assertTrue(repo.list(Set.of(project), "PENDING", null, 20).isEmpty());
    assertThrows(DotException.class, () -> repo.claim(project, id, "poller"));
    host.deliver(id, member);
    host.deliver(id, member);
    assertEquals("PENDING_REVIEW", service.status(project, id).get("validation_status"));
    var yes = Map.<String, Object>of("confirmed", true);
    assertThrows(RuntimeException.class, () -> service.resume(project, id, yes));
    service.verify(
        project,
        id,
        Map.of(
            "confirmed", true, "status", "VERIFIED", "note", "checked", "satisfied", List.of(0)));
    assertEquals("MATCHED", service.status(project, id).get("integrity"));
    service.resume(project, id, yes);
    service.resume(project, id, yes);
    advance();
    var entry = scheduler.claimDue().orElseThrow();
    assertTrue(service.dispatch(entry).success());
    assertEquals(1, queue.size());
    queue.removeFirst().run();
    assertEquals(1, started.size());
    assertEquals(AgentRunContext.Mode.READ_ONLY, started.getFirst().mode());
    assertTrue(scheduler.claimDue().isEmpty());
    assertEquals(
        1,
        rows(
            db,
            "dot_members WHERE adopted IS NOT NULL AND notified IS NOT NULL AND resumed IS NOT NULL"));
    assertEquals(1, rows(db, "dot_receipts"));
    assertEquals(1, rows(db, "dot_resume_intents WHERE status='ADMITTED'"));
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

  static int rows(StorageDatabase db, String table) {
    return db.read(c -> {
      try (var st = c.createStatement();
          var r = st.executeQuery("SELECT count(*) FROM " + table)) {
        return r.getInt(1);
      }
    });
  }
}
