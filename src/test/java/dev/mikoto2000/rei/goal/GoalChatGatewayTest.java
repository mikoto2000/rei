package dev.mikoto2000.rei.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.calls;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.chat.RunContinuation;
import dev.mikoto2000.rei.core.policy.PermissionDecision;
import dev.mikoto2000.rei.core.policy.ToolPermissionException;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventBus;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.GoalLifecyclePayload;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 目標チャット受付窓口の結果と状態の契約を検証するテスト。 */
@Tag("integration")
class GoalChatGatewayTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path dir;

  /** 検証に使うプロジェクト。 */
  String project = "00000000-0000-0000-0000-000000000001";

  /** 検証に使う目標一覧。 */
  GoalRepository goals;

  /** 検証に使うプロジェクト一覧。 */
  ProjectService projects;

  /** 検証に使うチャット。 */
  ChatExecutionService chat;

  /** 検証に使う実行する作業一覧。 */
  ArrayDeque<Runnable> jobs;

  /** 検証に使う繰り返し。 */
  GoalLoopService loop;

  /** 通知された出来事と順序を検証するための記録。 */
  List<AgentEvent> events;

  /** 検証に使う目標。 */
  GoalRepository.Goal goal;

  /** 検証に使う受付窓口。 */
  GoalChatGateway gateway;

  /** 検証に使う確認の窓口。 */
  FileGoalVerifier verifier;

  /** 検証に使う入力の振り分け。 */
  ConversationInputRouter router;

  /** 検証に使う通知の連携先。 */
  AgentEventBus bus;

  /** 検証に使うtracking。 */
  dev.mikoto2000.rei.application.run.RunService tracking;

  /** 検証に使う登録台帳。 */
  dev.mikoto2000.rei.application.run.RunRegistry registry;

  /** 次の検証へ状態を持ち越さないよう、利用した資源と保存先を片付ける。 */
  @AfterEach
  void closeTracking() {
    if (loop != null) loop.closeStopConfirmations();
    if (tracking != null) tracking.close();
  }

  /** 目標の達成管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void queuedGoalNeverAttachesExternalParentBeforeActualChatStarts() {
    trackRuns();
    var continuation = mock(RunContinuation.class);
    gateway.setContinuations(continuation);
    router.submitOperation(
        new AgentRunContext("block", "other", dir, project), () -> {}, Runnable::run);
    var running = loop.run(project, goal.id());
    verify(continuation, never()).attachParent(any(), any(), any());
    assertTrue(tracking.cancel(running.currentRunId()).accepted());
    jobs.remove().run();
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(chat);
    assertEquals("PAUSED", goals.get(project, goal.id()).status());
  }

  /** 待機中について、目標利用権の確保を保持することを確認する。 */
  @Test
  void waitingRetainsGoalClaimAndOriginalReservationUntilContinuationCompletes() throws Exception {
    trackRuns();
    var continuation = mock(RunContinuation.class);
    gateway.setContinuations(continuation);
    var callback =
        new java.util.concurrent.atomic.AtomicReference<
            java.util.function.Consumer<ChatExecutionResult>>();
    var reservation =
        new java.util.concurrent.atomic.AtomicReference<OutputLimitRunBudget.LlmCallReservation>();
    doAnswer(
            inv -> {
              reservation.set(inv.getArgument(1));
              callback.set(inv.getArgument(2));
              return null;
            })
        .when(continuation)
        .attachParent(any(), any(), any());
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(inv -> {
          var owner = inv.getArgument(0, AgentRunContext.class);
          assertTrue(dev.mikoto2000.rei.toolcontract.ParentCommands.SELECTED.get().isEmpty());
          assertSame(reservation.get(), inv.getArgument(3));
          assertTrue(reservation.get().tryReserve());
          registry.transition(
              owner.runId(), dev.mikoto2000.rei.application.run.RunStatus.WAITING, null);
          return ChatExecutionResult.waiting();
        });
    var running = loop.run(project, goal.id());
    jobs.remove().run();
    assertEquals("RUNNING", goals.get(project, goal.id()).status());
    assertTrue(gateway.isInFlight(goals.get(project, goal.id())));
    verify(continuation, never()).detachParent(any());
    assertEquals(1, goals.get(project, goal.id()).llmCallsUsed());
    Files.writeString(dir.resolve("out.txt"), "correct");
    callback.get().accept(ChatExecutionResult.success("verified result", false));
    assertEquals("COMPLETED", goals.get(project, goal.id()).status());
    assertEquals(running.currentRunId(), goals.attempts(project, goal.id()).getFirst().runId());
    verify(chat, times(1)).executeIndependent(any(), anyString(), any(), any());
  }

  /** 目標の達成管理で、入力や保存形式を契約に従って解釈し、情報を受け渡すことを確認する。 */
  @Test
  void jsonCompletionConditionsReachExistingChatPlanningPrompt() throws Exception {
    var structured =
        loop.create(
            new AgentRunContext("source", "session", dir, project),
            "ready",
            List.of(new GoalRepository.FileCriterion("result.json", null, "/ready", "true")),
            1,
            5);
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          String prompt = invocation.getArgument(1);
          assertTrue(prompt.contains("JSON Pointer"));
          assertTrue(prompt.contains("/ready"));
          assertTrue(prompt.contains("expectedJson=true"));
          return ChatExecutionResult.success("done", false);
        });
    loop.run(project, structured.id());
    jobs.removeFirst().run();
    assertEquals("BLOCKED", goals.get(project, structured.id()).status());
    verify(chat).executeIndependent(any(), anyString(), any(), any());
  }

  /** 目標の達成管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void timingIncludesIndependentFinalVerificationAfterChatReturns() throws Exception {
    var tick = new java.util.concurrent.atomic.AtomicLong();
    var timings =
        new dev.mikoto2000.rei.timing.TimingStore(
            true, 10, 20, 100, Duration.ofHours(1), Clock.systemUTC(), tick::get);
    var execution = new dev.mikoto2000.rei.timing.TimingExecution(timings);
    gateway.setTiming(execution);
    verifier.setTiming(execution);
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          tick.set(10);
          Files.writeString(dir.resolve("out.txt"), "correct");
          return ChatExecutionResult.success("SECRET", false);
        });
    var running = loop.run(project, goal.id());
    jobs.remove().run();
    var recorded = timings.snapshot(project, "session", running.currentRunId()).orElseThrow();
    assertEquals(dev.mikoto2000.rei.timing.TimingRecorder.Status.SUCCESS, recorded.status());
    assertTrue(
        recorded.spans().stream()
                .filter(s ->
                    s.category()
                        == dev.mikoto2000.rei.timing.TimingRecorder.Category.COMPLETION_VALIDATION)
                .count()
            >= 2);
    assertFalse(recorded.toString().contains("SECRET"));
    assertEquals("COMPLETED", goals.get(project, goal.id()).status());
  }

  /** {@code trackRuns} の条件を再現するため、検証用の操作や状態を扱う。 */
  void trackRuns() {
    bus = new InMemoryAgentEventBus();
    registry = new dev.mikoto2000.rei.application.run.RunRegistry(Clock.systemUTC());
    tracking =
        new dev.mikoto2000.rei.application.run.RunService(
            registry,
            bus,
            new AgentEventFactory(Clock.systemUTC()),
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            router::cancelQueued);
    gateway.configureRunTracking(registry, tracking);
  }

  /** 各検証を独立した状態で始められるよう、依存先と検証データを準備する。 */
  @BeforeEach
  void setup() throws Exception {
    goals =
        new GoalRepository(
            new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("goals.db")),
            Clock.systemUTC());
    projects = mock(ProjectService.class);
    var context = new ProjectContext(project, "test", dir);
    when(projects.registeredProjects()).thenReturn(List.of(context));
    when(projects.currentContext()).thenReturn(context);
    when(projects.currentSessionId()).thenReturn("session");
    var sessions = mock(dev.mikoto2000.rei.application.session.SessionRepository.class);
    when(sessions.findById("session"))
        .thenReturn(
            Optional.of(
                new dev.mikoto2000.rei.application.session.SessionMetadata(
                    "session", project, "test", Instant.EPOCH, Instant.EPOCH)));
    chat = mock(ChatExecutionService.class);
    jobs = new ArrayDeque<>();
    events = new ArrayList<>();
    router = new ConversationInputRouter(jobs::add, (owner, prompt, queue) -> {});
    verifier = new FileGoalVerifier();
    gateway =
        new GoalChatGateway(
            goals,
            verifier,
            projects,
            sessions,
            router,
            chat,
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {
              events.add(event);
              if (bus != null) bus.publish(event);
            });
    loop =
        new GoalLoopService(
            goals,
            verifier,
            gateway,
            new ToolPermissionProperties(true, null, null, null),
            new GoalEvents(events::add, Clock.systemUTC()));
    String digest =
        HexFormat.of()
            .formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest("correct".getBytes()));
    goal =
        loop.create(
            new AgentRunContext("source", "session", dir, project),
            "Write correct artifact",
            "out.txt",
            digest,
            3,
            4);
  }

  /** 目標の達成管理で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void actualGatewayPassesCapturedOwnerAndPersistentReservationThroughFifo() throws Exception {
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          var owner = invocation.getArgument(0, AgentRunContext.class);
          assertEquals(project, owner.projectId());
          assertEquals("session", owner.conversationId());
          assertEquals(dir, owner.projectRoot());
          var reservation =
              invocation.getArgument(3, OutputLimitRunBudget.LlmCallReservation.class);
          var budget = new OutputLimitRunBudget(1, 2, reservation);
          assertTrue(budget.tryConsumeLlmCall());
          Files.writeString(dir.resolve("out.txt"), "correct");
          return ChatExecutionResult.success("Done", false);
        });
    assertEquals("RUNNING", loop.run(project, goal.id()).status());
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(chat);
    assertEquals(1, jobs.size());
    jobs.remove().run();
    assertEquals("COMPLETED", goals.get(project, goal.id()).status());
    assertEquals(1, goals.get(project, goal.id()).llmCallsUsed());
    assertTrue(
        events.stream()
            .anyMatch(e ->
                e.payload() instanceof GoalLifecyclePayload p
                    && p.status().equals("COMPLETED")
                    && project.equals(e.projectId())));
  }

  /** 登録済み目標について、会話を保持することを確認する。 */
  @Test
  void trackedGoalRetainsSessionAndReachesTerminalRunWithoutDuplicateExecution() throws Exception {
    trackRuns();
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          var owner = invocation.getArgument(0, AgentRunContext.class);
          assertEquals(
              dev.mikoto2000.rei.application.run.RunStatus.RUNNING,
              tracking.get(owner.runId()).status());
          Files.writeString(dir.resolve("out.txt"), "correct");
          return ChatExecutionResult.success("Done", false);
        });
    var running = loop.run(project, goal.id());
    var queued = tracking.get(running.currentRunId());
    assertEquals(dev.mikoto2000.rei.application.run.RunStatus.QUEUED, queued.status());
    assertEquals("session", queued.context().conversationId());
    assertEquals(project, queued.context().projectId());
    jobs.remove().run();
    assertEquals(
        dev.mikoto2000.rei.application.run.RunStatus.COMPLETED,
        tracking.get(running.currentRunId()).status());
    assertEquals("COMPLETED", goals.get(project, goal.id()).status());
    verify(chat, times(1)).executeIndependent(any(), anyString(), any(), any());
  }

  /** 目標の達成管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void normalRunCancellationPausesQueuedGoalWithoutExecutingChat() {
    trackRuns();
    router.submitOperation(
        new AgentRunContext("block", "other", dir, project), () -> {}, Runnable::run);
    var running = loop.run(project, goal.id());
    assertTrue(tracking.cancel(running.currentRunId()).accepted());
    assertFalse(tracking.cancel(running.currentRunId()).accepted());
    assertEquals("PAUSED", goals.get(project, goal.id()).status());
    assertEquals("CANCELLED", goals.attempts(project, goal.id()).getFirst().status());
    jobs.remove().run();
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(chat);
    assertTrue(jobs.isEmpty());
  }

  /** 目標の達成管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void queuedIndependentVerificationPublishesTerminalWithoutCallingChat() throws Exception {
    trackRuns();
    var running = loop.run(project, goal.id());
    Files.writeString(dir.resolve("out.txt"), "correct");
    jobs.remove().run();
    assertEquals("COMPLETED", goals.get(project, goal.id()).status());
    assertEquals(
        dev.mikoto2000.rei.application.run.RunStatus.COMPLETED,
        tracking.get(running.currentRunId()).status());
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(chat);
  }

  /** 目標の達成管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void restoredGoalWithNoRunEvidenceRequiresReconciliation() {
    trackRuns();
    var claim = goals.claim(project, goal.id());
    String run = goals.beginAttempt(claim);
    var target = goals.stopTarget(project, goal.id());
    var request = java.util.UUID.randomUUID();
    var pending = loop.requestStop(project, goal.id(), request, target);
    assertEquals("ACCEPTED", pending.acceptance());
    assertEquals("UNKNOWN", pending.runState());
    assertEquals("RUNNING", pending.savedGoalState());
    assertEquals("PAUSED", loop.reconcile(project, goal.id(), run).status());
    assertEquals("RECONCILED", loop.stopStatus(project, goal.id(), request).requestResult());
    verifyNoInteractions(chat);
  }

  /** 目標の達成管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void queuedGoalIsCancelledWithoutExecutingOrLeavingAnAttemptRunning() {
    router.submitOperation(
        new AgentRunContext("block", "other", dir, project), () -> {}, Runnable::run);
    loop.run(project, goal.id());
    loop.cancel(project, goal.id());
    jobs.remove().run();
    verifyNoInteractions(chat);
    assertEquals("CANCELLED", goals.get(project, goal.id()).status());
    assertEquals("CANCELLED", goals.attempts(project, goal.id()).getFirst().status());
  }

  @Test
  void shellExecutingRunWithNoRegistryKeepsGoalPendingUntilReconciled() {
    var request = java.util.UUID.randomUUID();
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          var target = goals.stopTarget(project, goal.id());
          var pending = loop.requestStop(project, goal.id(), request, target);
          assertEquals("ACCEPTED", pending.acceptance());
          assertEquals("UNKNOWN", pending.runState());
          assertEquals("RUNNING", pending.savedGoalState());
          return ChatExecutionResult.cancelled();
        });
    var running = loop.run(project, goal.id());
    jobs.remove().run();
    assertEquals("RUNNING", loop.stopStatus(project, goal.id(), request).savedGoalState());
    assertEquals("PAUSED", loop.reconcile(project, goal.id(), running.currentRunId()).status());
    assertEquals("RECONCILED", loop.stopStatus(project, goal.id(), request).requestResult());
    verify(chat, times(1)).executeIndependent(any(), anyString(), any(), any());
  }

  @Test
  void shellStopAndStatusUseTheSavedGenerationForAQueuedRun() {
    trackRuns();
    router.submitOperation(
        new AgentRunContext("block", "other", dir, project), () -> {}, Runnable::run);
    loop.run(project, goal.id());
    var target = goals.stopTarget(project, goal.id());
    String request = java.util.UUID.randomUUID().toString();
    var command = new GoalCommand(goals, loop, projects);
    var text = new java.io.StringWriter();
    command.setShellOutput(new java.io.PrintWriter(text));
    var cli = new picocli.CommandLine(command);
    assertEquals(
        0,
        cli.execute(
            "cancel",
            goal.id(),
            "--stop-request-id",
            request,
            "--stop-generation",
            Long.toString(target.generation()),
            "--run-id",
            target.runId()));
    assertTrue(text.toString().contains("requestResult=CANCELLED"));
    text.getBuffer().setLength(0);
    assertEquals(0, cli.execute("stop-status", goal.id(), "--stop-request-id", request));
    assertTrue(text.toString().contains("runState=CANCELLED"));
    assertEquals(0, cli.execute("show", goal.id()));
    assertEquals(0, cli.execute("history", goal.id()));
    jobs.remove().run();
    verifyNoInteractions(chat);
    assertTrue(jobs.isEmpty());
  }

  /** 目標の達成管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void relocatedProjectIsRecheckedBeforeQueuedExecution() {
    loop.run(project, goal.id());
    when(projects.registeredProjects())
        .thenReturn(List.of(new ProjectContext(project, "moved", dir.resolve("moved"))));
    jobs.remove().run();
    verifyNoInteractions(chat);
    assertEquals("FAILED", goals.get(project, goal.id()).status());
  }

  /** 目標の達成管理の操作が、指定された権限・承認条件に従うことを確認する。 */
  @Test
  void actualPermissionFailureStopsAndShellCannotChangeGoalFromAnotherProject() {
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenThrow(
            new ToolPermissionException("writeMultiFile", PermissionDecision.REQUIRE_APPROVAL));
    loop.run(project, goal.id());
    jobs.remove().run();
    assertEquals("WAITING_APPROVAL", goals.get(project, goal.id()).status());
    assertEquals(1, goals.get(project, goal.id()).attempts());
    var command = new GoalCommand(goals, loop, projects);
    var text = new java.io.StringWriter();
    command.setShellOutput(new java.io.PrintWriter(text));
    var cli = new picocli.CommandLine(command);
    assertEquals(0, cli.execute("show", goal.id()));
    assertTrue(text.toString().contains("WAITING_APPROVAL"));
    when(projects.currentContext())
        .thenReturn(new ProjectContext("00000000-0000-0000-0000-000000000002", "other", dir));
    assertEquals(2, cli.execute("cancel", goal.id()));
    assertEquals("WAITING_APPROVAL", goals.get(project, goal.id()).status());
  }

  /** シェルについて、複数判断基準一覧を作成することを確認する。 */
  @Test
  void shellCreatesMultipleCriteriaAndGatewayRequiresAllBeforeCompletion() throws Exception {
    String hash = goal.sha256();
    var command = new GoalCommand(goals, loop, projects);
    var cli = new picocli.CommandLine(command);
    var text = new java.io.StringWriter();
    command.setShellOutput(new java.io.PrintWriter(text));
    String json =
        "[{\"relativeFile\":\"A.txt\",\"sha256\":\""
            + hash
            + "\"},{\"relativeFile\":\"B.txt\",\"sha256\":\""
            + hash
            + "\"}]";
    assertEquals(0, cli.execute("create", "two files", "--criteria-json", json));
    var multi =
        goals.list(project).stream()
            .filter(g -> g.objective().equals("two files"))
            .findFirst()
            .orElseThrow();
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          String prompt = invocation.getArgument(1);
          assertTrue(prompt.contains("ALL"));
          assertTrue(prompt.contains("A.txt"));
          assertTrue(prompt.contains("B.txt"));
          var reservation =
              invocation.getArgument(3, OutputLimitRunBudget.LlmCallReservation.class);
          assertTrue(reservation.tryReserve());
          Files.writeString(
              dir.resolve(calls.incrementAndGet() == 1 ? "A.txt" : "B.txt"), "correct");
          return ChatExecutionResult.success("Complete", false);
        });
    loop.run(project, multi.id());
    jobs.remove().run();
    assertEquals("RUNNING", goals.get(project, multi.id()).status());
    jobs.remove().run();
    var saved = goals.get(project, multi.id());
    assertEquals("COMPLETED", saved.status());
    assertEquals(2, saved.attempts());
    assertEquals(2, saved.llmCallsUsed());
    assertEquals(
        List.of("UNVERIFIED", "VERIFIED"),
        goals.attempts(project, multi.id()).stream().map(GoalRepository.Attempt::status).toList());
  }

  /** 目標の達成管理で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void shellRejectsMixedMalformedAndTrailingCriteriaWithoutCreatingGoal() {
    String[] values = {
      "[]",
      "null",
      "{}",
      "[] []",
      "[{\"relativeFile\":\"../escape\",\"sha256\":\"" + goal.sha256() + "\"}]"
    };
    for (var value : values) {
      var command = new GoalCommand(goals, loop, projects);
      command.setShellOutput(new java.io.PrintWriter(new java.io.StringWriter()));
      assertEquals(
          2, new picocli.CommandLine(command).execute("create", "bad", "--criteria-json", value));
    }
    var command = new GoalCommand(goals, loop, projects);
    command.setShellOutput(new java.io.PrintWriter(new java.io.StringWriter()));
    assertEquals(
        2,
        new picocli.CommandLine(command)
            .execute(
                "create",
                "bad",
                "--criteria-json",
                "[]",
                "--file",
                "x",
                "--sha256",
                goal.sha256()));
    assertEquals(1, goals.list(project).size());
  }

  /** 目標の達成管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void reconciliationCannotReleaseQueuedOrExecutingGoalRun() {
    loop.run(project, goal.id());
    String run = goals.get(project, goal.id()).currentRunId();
    assertThrows(IllegalStateException.class, () -> loop.reconcile(project, goal.id(), run));
    assertEquals("RUNNING", goals.get(project, goal.id()).status());
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          assertThrows(IllegalStateException.class, () -> loop.reconcile(project, goal.id(), run));
          return ChatExecutionResult.failed("stop");
        });
    jobs.remove().run();
    assertEquals("FAILED", goals.get(project, goal.id()).status());
  }

  /** シェルについて、確認記録を必要とすることを確認する。 */
  @Test
  void shellRequiresAcknowledgementAndResumesUncertainGoalOnlyExplicitly() {
    var claim = goals.claim(project, goal.id());
    String run = goals.beginAttempt(claim);
    assertTrue(goals.reserveLlm(claim));
    var command = new GoalCommand(goals, loop, projects);
    command.setShellOutput(new java.io.PrintWriter(new java.io.StringWriter()));
    var cli = new picocli.CommandLine(command);
    assertEquals(2, cli.execute("reconcile", goal.id(), "--run-id", run));
    assertEquals("RUNNING", goals.get(project, goal.id()).status());
    command = new GoalCommand(goals, loop, projects);
    command.setShellOutput(new java.io.PrintWriter(new java.io.StringWriter()));
    cli = new picocli.CommandLine(command);
    assertEquals(
        0,
        cli.execute(
            "reconcile",
            goal.id(),
            "--run-id",
            run,
            "--stop-generation",
            Long.toString(goals.stopTarget(project, goal.id()).generation()),
            "--acknowledge-uncertain-side-effects"));
    assertEquals("PAUSED", goals.get(project, goal.id()).status());
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(chat);
    assertTrue(jobs.isEmpty());
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(invocation -> {
          assertTrue(invocation.getArgument(1, String.class).contains("unknown side effects"));
          return ChatExecutionResult.failed("stop");
        });
    loop.run(project, goal.id());
    jobs.remove().run();
    assertEquals(2, goals.get(project, goal.id()).attempts());
    assertEquals(1, goals.get(project, goal.id()).llmCallsUsed());
  }

  /** 目標の達成管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void explicitGateReservesRepairCallsAndPassesCurrentUnmetConditionsToPlanner() throws Exception {
    verifier.setCompletionGate(
        new GoalCompletionGate(
            goals,
            (o, r) -> {
              throw new java.io.IOException();
            },
            (o, r) -> {
              throw new java.io.IOException();
            },
            (r, d) -> {
              throw new java.io.IOException();
            },
            Clock.systemUTC(),
            false));
    goal =
        goals.defineCompletion(
            new AgentRunContext("human", "session", dir, project),
            goal.id(),
            new GoalCompletionGate.Definition(goal.criteria(), null, List.of(), List.of(), null));
    var attempts = new java.util.concurrent.atomic.AtomicInteger();
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(inv -> {
          var reservation = inv.getArgument(3, OutputLimitRunBudget.LlmCallReservation.class);
          if (attempts.incrementAndGet() == 1) {
            while (reservation.tryReserve()) {}
            assertEquals(2, goals.get(project, goal.id()).llmCallsUsed());
            return ChatExecutionResult.failed("bounded", "llm_call_budget_exceeded");
          }
          String prompt = inv.getArgument(1);
          assertTrue(prompt.contains("Repair diagnosis"));
          assertTrue(prompt.contains("REQUIREMENT_UNMET"));
          assertTrue(prompt.contains("file-0"));
          assertTrue(reservation.tryReserve());
          Files.writeString(dir.resolve("out.txt"), "correct");
          return ChatExecutionResult.success("done", false);
        });
    loop.run(project, goal.id());
    jobs.removeFirst().run();
    assertEquals("RUNNING", goals.get(project, goal.id()).status());
    jobs.removeFirst().run();
    assertEquals("COMPLETED", goals.get(project, goal.id()).status());
    assertEquals(2, attempts.get());
    assertEquals(3, goals.get(project, goal.id()).llmCallsUsed());
  }

  @Test
  void secretaryPreparationRequiresManagedReadOnlyModeAndPreservesReservation() throws Exception {
    assertFalse(gateway.available());
    trackRuns();
    gateway.setContinuations(mock(RunContinuation.class));
    var field = GoalChatGateway.class.getDeclaredField("secretaryConcurrent");
    field.setAccessible(true);
    field.setBoolean(gateway, true);
    var used = new java.util.concurrent.atomic.AtomicInteger();
    var budget =
        new dev.mikoto2000.rei.secretary.SecretaryPreparationRuntime.CallBudget() {
          public boolean tryReserve() {
            return used.getAndIncrement() < 1;
          }

          public int remaining() {
            return Math.max(0, 1 - used.get());
          }
        };
    var outcome =
        new java.util.concurrent.atomic.AtomicReference<
            dev.mikoto2000.rei.secretary.SecretaryPreparationRuntime.Outcome>();
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(inv -> {
          var owner = inv.getArgument(0, AgentRunContext.class);
          assertEquals(AgentRunContext.Mode.READ_ONLY, owner.mode());
          var reservation = inv.getArgument(3, OutputLimitRunBudget.LlmCallReservation.class);
          assertTrue(reservation.tryReserve());
          assertFalse(reservation.tryReserve());
          return ChatExecutionResult.success("prepared", false);
        });
    gateway.start(
        new dev.mikoto2000.rei.secretary.SecretaryPreparationRuntime.Request(
            "prep", project, "session", "research", "RESEARCH"),
        budget,
        outcome::set);
    jobs.remove().run();
    assertEquals("SUCCESS", outcome.get().status());
    assertFalse(gateway.inspect(project, "session", "prep").active());
    assertThrows(IllegalArgumentException.class, () -> gateway.inspect("other", "session", "prep"));
  }

  @Test
  void secretaryGoalUsesOriginalVerifierAndNeverResetsModelBudget() throws Exception {
    var descriptor = loop.describe(project, goal.id());
    assertFalse(descriptor.verified());
    assertThrows(
        IllegalStateException.class,
        () -> loop.start(project, goal.id(), descriptor.fingerprint(), () -> false));
    verifyNoInteractions(chat);
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(inv -> {
          assertTrue(
              inv.getArgument(3, OutputLimitRunBudget.LlmCallReservation.class).tryReserve());
          Files.writeString(dir.resolve("out.txt"), "correct");
          return ChatExecutionResult.success("done", false);
        });
    loop.start(project, goal.id(), descriptor.fingerprint(), () -> true);
    jobs.remove().run();
    var completed = loop.describe(project, goal.id());
    assertTrue(completed.verified());
    assertEquals(descriptor.fingerprint(), completed.fingerprint());
    assertEquals(1, completed.callsUsed());
  }

  @Test
  void resumedSecretaryGoalCannotLoseItsRevocableAdmissionGate() {
    var claim = goals.claim(project, goal.id());
    String old = goals.beginAttempt(claim);
    loop.reconcile(project, goal.id(), old);
    assertEquals("PAUSED", goals.get(project, goal.id()).status());
    var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
    when(chat.executeIndependent(any(), anyString(), any(), any()))
        .thenAnswer(inv -> {
          allowed.set(false);
          assertFalse(
              inv.getArgument(3, OutputLimitRunBudget.LlmCallReservation.class).tryReserve());
          return ChatExecutionResult.failed("stopped", "llm_call_budget_exceeded");
        });
    loop.start(project, goal.id(), loop.describe(project, goal.id()).fingerprint(), allowed::get);
    jobs.remove().run();
    assertEquals(0, goals.get(project, goal.id()).llmCallsUsed());
  }
}
