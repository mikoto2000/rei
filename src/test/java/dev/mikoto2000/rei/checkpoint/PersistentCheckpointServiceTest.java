package dev.mikoto2000.rei.checkpoint;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.chat.RunScopedAdvisor;
import dev.mikoto2000.rei.core.policy.InvalidToolArgumentsException;
import dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException;
import dev.mikoto2000.rei.core.stagnation.ProgressEvaluator;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.core.stagnation.StagnationDetector;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.ToolEventCallbackDecorator;
import dev.mikoto2000.rei.llm.LlmApiType;
import dev.mikoto2000.rei.llm.LlmAuthentication;
import dev.mikoto2000.rei.llm.LlmCapabilities;
import dev.mikoto2000.rei.llm.LlmProvider;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.llm.ReasoningReplayMode;
import dev.mikoto2000.rei.llm.ResolvedLlmEndpoint;
import dev.mikoto2000.rei.llm.RunLlmConnection;
import dev.mikoto2000.rei.toolcontract.ArgumentIssue;
import dev.mikoto2000.rei.toolcontract.ToolReadRejectedException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.sqlite.SQLiteDataSource;

/** 保存される再開用の記録サービスの結果と状態の契約を検証するテスト。 */
@Tag("integration")
class PersistentCheckpointServiceTest {
  @Test
  void modelHandoffUsesSavedCountersWithoutSerializingTheConnection() {
    var endpoint =
        new ResolvedLlmEndpoint(
            "fixture",
            1,
            LlmApiType.CHAT_COMPLETIONS,
            "http://localhost",
            "fixture-ref",
            "fixture-model",
            new LlmCapabilities(ReasoningReplayMode.NONE, null),
            null,
            null,
            Duration.ofSeconds(30));
    var connection =
        new RunLlmConnection(
            "fixture",
            true,
            LlmProvider.OPENAI_COMPATIBLE,
            LlmAuthentication.NONE,
            null,
            null,
            endpoint,
            Map.of(),
            Map.of());
    var continuity =
        new RunExecutionContext.Continuity(
            new StagnationDetector.State(2, 0, false, null, null),
            new ProgressEvaluator.State(null, 4, Set.of(), Set.of(), Set.of()),
            0,
            0,
            null,
            List.of(),
            null);
    var task = state().taskId();
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", task, AgentRunContext.RequestSource.SHELL);
    var resumedOwner = new AgentRunContext(resumed.runId(), "session", root, "A");
    service.preserveResults(
        resumedOwner,
        List.of(),
        new RunExecutionContext.ProgressState(
            null,
            new OutputLimitRunBudget.Snapshot(0, 0, 0, false, 3),
            0,
            0,
            0,
            continuity,
            null,
            connection));

    var handoff = service.modelHandoff(resumed.runId()).text();

    assertTrue(handoff.contains("\"noProgress\":2"));
    assertTrue(handoff.contains("\"replansUsed\":3"));
    assertTrue(handoff.contains("\"restorationUsed\":4"));
    assertFalse(handoff.contains("readTimeout"));
    assertFalse(handoff.contains("fixture-model"));
  }

  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** 検証に使う保存と検索の窓口。 */
  PersistentCheckpointRepository repository;

  /** 検証に使う通知の連携先。 */
  InMemoryAgentEventBus bus = new InMemoryAgentEventBus();

  /** 検証に使う実行待ち。 */
  List<Runnable> queue = new ArrayList<>();

  /** 検証に使う開始。 */
  List<String> started = new ArrayList<>();

  /** 検証に使うサービス。 */
  PersistentCheckpointService service;

  /** 検証に使う生成元。 */
  org.springframework.beans.factory.support.StaticListableBeanFactory factory;

  /** 検証に使う設定。 */
  CheckpointProperties settings;

  /** 検証に使う所有者。 */
  AgentRunContext owner;

  /** 各検証を独立した状態で始められるよう、依存先と検証データを準備する。 */
  @Test
  void nativeProgressUsesTheLatestCheckpointRevisionAcrossRepeatedResumes() {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("protocol.db"));
    var payloads = new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore(source);
    factory.addBean("protocolPayloads", payloads);
    repository.configureModelMessagePayloads(
        factory.getBeanProvider(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.class));
    var original = payloads.newExchange(owner);
    var origin =
        new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin(
            original.ownerKey(), "endpoint");
    var input =
        original
            .withKey("input")
            .reference(new org.springframework.ai.chat.messages.UserMessage("original input"));
    var answer =
        original.reference(
            org.springframework.ai.chat.messages.AssistantMessage.builder()
                .content("saved answer")
                .properties(
                    Map.of(
                        "rei.llm.replay-origin-owner",
                        origin.owner(),
                        "rei.llm.replay-origin-endpoint",
                        origin.endpoint()))
                .build());
    var systemRef =
        original
            .withKey("instructions")
            .reference(
                new org.springframework.ai.chat.messages.SystemMessage("original instructions"));
    var history =
        new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History(
            1,
            owner.runId(),
            origin,
            List.of(
                new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry(
                    "input/USER", input),
                new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry(
                    original.key() + "/ASSISTANT", answer)),
            new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Input(
                List.of(
                    new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry(
                        "instructions/SYSTEM", systemRef),
                    new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry(
                        "input/USER", input)),
                1,
                "0".repeat(64)));
    service.preserveResults(
        owner,
        List.of(),
        new RunExecutionContext.ProgressState(
            null, new OutputLimitRunBudget(2, 8).snapshot(), 0, 0, 0, null, history));
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var context = new AgentRunContext(resumed.runId(), "session", root, "A");
    var references = service.protocolReferences(context);
    assertEquals(3, references.size());
    assertTrue(
        references.stream()
            .allMatch(pointer ->
                pointer
                    .owner()
                    .equals(
                        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.checkpointOwner(
                            "A", state().taskId(), state().revision()))));
    var exchange = payloads.newExchange(context);
    var execution =
        new RunExecutionContext(
            context.runId(),
            new OutputLimitRunBudget(2, 8),
            new ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            ignored -> {});
    execution.setRunContext(context);
    execution.setModelOptions(
        org.springframework.ai.model.tool.ToolCallingChatOptions.builder()
            .toolContext(
                Map.of(
                    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
                    exchange,
                    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
                    new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin(
                        exchange.ownerKey(), "endpoint")))
            .build());
    execution.restoreProgress(service.progress(context), references);
    assertEquals(
        List.of("original instructions", "original input", "saved answer"),
        execution.takeResumeMessages().stream()
            .map(org.springframework.ai.chat.messages.Message::getText)
            .toList());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.protocolReferences(
                new AgentRunContext(context.runId(), "wrong-session", root, "A")));

    // The first resume saves history under its own run; the next one fails before saving new input.
    service.preserveResults(context, List.of(), execution.progressSnapshot());
    var task = state().taskId();
    var sourceRun = state().protocolHistory().run();
    assertEquals(context.runId(), sourceRun);
    service.finish(context, "FAILED");
    payloads.releaseRun(exchange.scope(), context.runId());

    var retry = service.resume("A", task, AgentRunContext.RequestSource.SHELL);
    service.finish(new AgentRunContext(retry.runId(), "session", root, "A"), "FAILED");
    assertEquals(sourceRun, state().protocolHistory().run());

    var resumedAgain = service.resume("A", task, AgentRunContext.RequestSource.SHELL);
    var resumedOwner = new AgentRunContext(resumedAgain.runId(), "session", root, "A");
    var transferred = service.protocolReferences(resumedOwner);
    assertEquals(sourceRun, state().protocolHistory().run());
    assertEquals(references.size(), transferred.size());
    var checkpointOwner =
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.checkpointOwner(
            "A", task, state().revision());
    assertTrue(transferred.stream().allMatch(pointer -> checkpointOwner.equals(pointer.owner())));
    for (var pointer : transferred) {
      assertNotNull(
          payloads.load(exchange.scope(), pointer.reference(), pointer.kind(), pointer.owner()));
    }

    var events = new AgentEventFactory(Clock.systemUTC());
    bus.publishBoundary(
        events
            .toolStarted("saved-write", "writeFile", "completed work")
            .withOwnership(resumedOwner));
    bus.publishBoundary(
        events.toolCompleted("saved-write", "writeFile", 1, "saved").withOwnership(resumedOwner));
    service.finish(resumedOwner, "FAILED");
    var previous = state();
    var held =
        assertThrows(
            CheckpointException.class, () -> service.resumeForShell("A", task, ignored -> {}));
    assertEquals("OPERATION_REVIEW_REQUIRED", held.recoveryReason());
    assertEquals(previous.runId(), state().runId());
    assertEquals(previous.revision(), state().revision());
    assertEquals(previous.operations(), state().operations());
    assertEquals(previous.protocolHistory(), state().protocolHistory());
    assertNotNull(
        payloads.load(
            exchange.scope(),
            transferred.getFirst().reference(),
            transferred.getFirst().kind(),
            transferred.getFirst().owner()));
  }

  @Test
  void guardedDiscardRequiresStoppedCurrentRevisionAndKeepsHistory() {
    var running = state();
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () -> service.discardForRun("A", "run", running.taskId(), running.revision(), id -> false));

    service.finish(owner, "FAILED");
    var stopped = state();
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () -> service.discardForRun("A", "run", stopped.taskId(), running.revision(), id -> false));
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () -> service.discardForRun("A", "run", stopped.taskId(), stopped.revision(), id -> true));
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () ->
            service.discardForRun(
                "A", "unrelated", stopped.taskId(), stopped.revision(), id -> false));

    long revisions = service.historyUsage().revisions();
    var abandoned =
        service.discardForRun("A", "run", stopped.taskId(), stopped.revision(), id -> false);
    assertEquals("ABANDONED", service.get("A", stopped.taskId()).status());
    assertEquals(revisions + 1, service.historyUsage().revisions());
    var error =
        assertThrows(
            CheckpointException.class,
            () ->
                service.resumeForUser(
                    "A",
                    stopped.taskId(),
                    AgentRunContext.RequestSource.WEB,
                    abandoned.revision()));
    assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, error.code());
    assertTrue(error.getMessage().contains("Task abandoned"));
  }

  @Test
  void checkpointAssociationSurvivesResumeAndIsScopedByProject() {
    service.finish(owner, "FAILED");
    var stopped = state();
    var resumed = service.resume("A", stopped.taskId(), AgentRunContext.RequestSource.SHELL);
    assertEquals(stopped.taskId(), service.checkpointsForRun("A", "run").getFirst().taskId());
    assertEquals(
        stopped.taskId(), service.checkpointsForRun("A", resumed.runId()).getFirst().taskId());
    assertTrue(service.checkpointsForRun("B", "run").isEmpty());
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () -> service.discardForRun("A", "run", stopped.taskId(), stopped.revision(), id -> false));
  }

  @BeforeEach
  void setup() {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("state.db"));
    settings = new CheckpointProperties();
    repository = new PersistentCheckpointRepository(source, settings);
    factory = new StaticListableBeanFactory();
    factory.addBean(
        "router",
        new ConversationInputRouter(
            queue::add, (context, prompt, interventions) -> started.add(context.runId())));
    service =
        new PersistentCheckpointService(
            repository,
            new CheckpointReconciler(null),
            settings,
            bus,
            factory.getBeanProvider(ConversationInputRouter.class),
            factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
            factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.actionplan.ActionPlan.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.taskstate.TaskState.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.checkpoint.CheckpointStore.class));
    owner = new AgentRunContext("run", "session", root, "A");
    service.start(owner, "original request");
    var connections = org.mockito.Mockito.mock(dev.mikoto2000.rei.llm.ChatConnectionService.class);
    org.mockito.Mockito.when(connections.captureCurrentChat()).thenReturn(currentConnection());
    org.mockito.Mockito.when(connections.captureSavedChat(currentConnection()))
        .thenReturn(currentConnection());
    factory.addBean("chatConnections", connections);
    service.setChatConnections(
        factory.getBeanProvider(dev.mikoto2000.rei.llm.ChatConnectionService.class));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void voiceCheckpointFailureUsesTheSameAudioRouteAsNewShellInput(boolean tracked) {
    var voiceOwner =
        new AgentRunContext(
            "voice-run",
            "voice-session",
            root,
            "A",
            AgentRunContext.RequestSource.SHELL,
            AgentRunContext.Mode.EXCLUSIVE,
            true);
    service.start(voiceOwner, "voice request");
    var task = service.activeParentTask(voiceOwner);
    service.finish(voiceOwner, "FAILED");
    var events = new AgentEventFactory(Clock.systemUTC());
    var execution = org.mockito.Mockito.mock(ChatExecutionService.class);
    org.mockito.Mockito.when(
            execution.execute(
                org.mockito.ArgumentMatchers.any(AgentRunContext.class),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(
                    dev.mikoto2000.rei.core.chat.UserInterventionQueue.class)))
        .thenAnswer(call -> {
          AgentRunContext context = call.getArgument(0);
          assertTrue(context.voiceInput());
          bus.publish(events.runFailed(context.runId(), null).withOwnership(context));
          return dev.mikoto2000.rei.core.chat.ChatExecutionResult.failed("fixture failure");
        });
    var audio = org.mockito.Mockito.mock(java.util.concurrent.ExecutorService.class);
    org.mockito.Mockito.doAnswer(
            call -> {
              queue.add(call.getArgument(0));
              return null;
            })
        .when(audio)
        .execute(org.mockito.ArgumentMatchers.any());
    var playback = org.mockito.Mockito.mock(dev.mikoto2000.rei.voice.VoicePlaybackService.class);
    org.mockito.Mockito.when(playback.enabledFor(org.mockito.ArgumentMatchers.any()))
        .thenAnswer(call -> call.<AgentRunContext>getArgument(0).voiceInput());
    var narrator =
        org.mockito.Mockito.mock(dev.mikoto2000.rei.ui.shell.sound.ChatResponseNarrator.class);
    factory.addBean("playback", playback);
    var config = new dev.mikoto2000.rei.bootstrap.AgentRunConfiguration();
    config.setVoicePlayback(
        factory.getBeanProvider(dev.mikoto2000.rei.voice.VoicePlaybackService.class));
    var inputs = config.conversationInputRouter(audio, execution, narrator, events, bus::publish);
    factory.addBean("router", inputs);
    var registry = new dev.mikoto2000.rei.application.run.RunRegistry(Clock.systemUTC());
    try (var runs =
        new dev.mikoto2000.rei.application.run.RunService(
            registry,
            bus,
            events,
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            inputs::cancelQueued)) {
      if (tracked) {
        factory.addBean("registry", registry);
        factory.addBean("runs", runs);
      }
      config.shellConversations(
          org.mockito.Mockito.mock(dev.mikoto2000.rei.core.project.ProjectService.class),
          org.mockito.Mockito.mock(dev.mikoto2000.rei.application.session.SessionLifecycle.class),
          inputs,
          false,
          tracked,
          false,
          factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
          factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
          audio,
          narrator);
      var outcome = new java.util.concurrent.CompletableFuture<Boolean>();
      var resumed =
          service.resumeForShell(
              "A",
              task,
              ignored -> {},
              (failure, announceFailure) -> {
                assertFalse(announceFailure);
                failure.thenAccept(result -> outcome.complete(result.orElseThrow()));
              });
      assertFalse(outcome.isDone());
      queue.removeFirst().run();
      assertTrue(outcome.join());
      if (tracked)
        assertEquals(
            dev.mikoto2000.rei.application.run.RunStatus.FAILED,
            runs.get(resumed.runId()).status());
      org.mockito.Mockito.verify(playback, org.mockito.Mockito.never())
          .offer(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
      org.mockito.Mockito.verifyNoInteractions(narrator);
      assertTrue(queue.isEmpty());
    }
  }

  private static RunExecutionContext.ProgressState withVerifiedConnection(
      RunExecutionContext.ProgressState progress) {
    return new RunExecutionContext.ProgressState(
        progress.information(),
        progress.budget(),
        progress.acquisitionOnlyIterations(),
        progress.unknownIterations(),
        progress.unknownReplanNotices(),
        progress.continuity(),
        progress.protocolHistory(),
        currentConnection());
  }

  private static RunLlmConnection currentConnection() {
    var endpoint =
        new ResolvedLlmEndpoint(
            "current",
            1,
            LlmApiType.RESPONSES,
            "https://api.openai.com/v1",
            "chat-endpoint:current",
            "fixture-model",
            new LlmCapabilities(ReasoningReplayMode.ENCRYPTED, null),
            null,
            null,
            Duration.ofSeconds(30));
    return new RunLlmConnection(
        "current",
        true,
        LlmProvider.CHATGPT_PLAN,
        LlmAuthentication.CHATGPT_OAUTH,
        "fixture-account",
        "fixture-registration",
        endpoint,
        Map.of(),
        Map.of());
  }

  /** 作業の中断と再開で、条件が変わっても、引き継ぐべき情報や状態を保持することを確認する。 */
  @Test
  void unchangedAutomaticSnapshotsDoNotCreateRevisionsOrSaveNotifications() {
    var before = state();
    var saves = new ArrayList<AgentEvent>();
    bus.subscribe(event -> {
      if (event.type() == AgentEventType.CHECKPOINT_REVISION_SAVED) saves.add(event);
    });
    var events = new AgentEventFactory(Clock.systemUTC());

    for (int index = 0; index < 3; index++)
      bus.publish(events.checkpointSaved(before.taskId(), "automatic", 0).withOwnership(owner));

    assertEquals(before, state());
    assertTrue(saves.isEmpty());
  }

  @Test
  void repeatedProgressSnapshotIsSkippedButChangedProgressIsSaved() {
    var ledger = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    var progress =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(0, 4, 0, false),
            0,
            0);
    service.preserveResults(owner, List.of(), progress);
    var saved = state();

    service.preserveResults(owner, List.of(), progress);
    assertEquals(saved, state());

    ledger.observeRange("changed.txt", "v1", 1, 2);
    var changed =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(0, 3, 0, false),
            0,
            0);
    service.preserveResults(owner, List.of(), changed);
    assertEquals(saved.revision() + 1, state().revision());
    assertEquals(changed, state().progress());
  }

  @Test
  void repairExhaustionPersistsLastToolAndSanitizedValidationReason() {
    var budget = new OutputLimitRunBudget(2, 20, null, 0, 1);
    var execution =
        new RunExecutionContext(
            owner.runId(),
            budget,
            new ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            bus);
    execution.setRunContext(owner);
    var correction =
        execution.argumentCorrection(
            "first",
            "readRawToolResult",
            new InvalidToolArgumentsException(
                "Invalid offset; password=first-secret",
                List.of(new ArgumentIssue("offset", "Use a numeric offset; token=field-secret"))));
    assertFalse(correction.contains("first-secret"));
    assertFalse(correction.contains("field-secret"));
    assertTrue(correction.contains("[REDACTED]"));

    var stopped =
        assertThrows(
            ExecutionStoppedException.class,
            () ->
                execution.toolReadCorrection(
                    "last",
                    "readRawToolResult",
                    new ToolReadRejectedException(
                        "INVALID_CURSOR", "Offset splits a UTF-16 code point; token=last-secret")));
    assertEquals(ExecutionStoppedException.Reason.TOOL_ARGUMENT_REPAIR_EXHAUSTED, stopped.reason());
    assertEquals(1, budget.snapshot().argumentCorrections());
    service.finish(owner, "FAILED");

    var saved = state();
    var operation = saved.operations().getLast();
    assertEquals("last", operation.toolCallId());
    assertEquals("readRawToolResult", operation.toolName());
    var diagnostic =
        saved.evidence().stream()
            .filter(evidence -> "TOOL_FAILED".equals(evidence.origin()))
            .reduce((first, last) -> last)
            .orElseThrow();
    assertEquals("last", diagnostic.toolCallId());
    assertTrue(diagnostic.summary().contains("Offset splits a UTF-16 code point"));
    assertTrue(diagnostic.summary().contains("[REDACTED]"));
    assertFalse(diagnostic.summary().contains("last-secret"));
  }

  @Test
  void explicitSaveStillCreatesADurableRevisionWithoutStateChanges() {
    long before = state().revision();
    service.saveCurrent("A", "session");
    service.saveCurrent("A", "session");
    assertEquals(before + 2, state().revision());
  }

  @Test
  void reviewJobReferencesAndVerifiedCoverageSurviveResume() throws Exception {
    Path data = root.resolve("review-data");
    try (var migration = new dev.mikoto2000.rei.storage.StorageMigrationCoordinator(data)) {
      migration.prepare();
    }
    var ledger =
        new dev.mikoto2000.rei.review.ReviewCoverageLedger(
            new dev.mikoto2000.rei.storage.StorageDatabase(data));
    service.setReviewLedger(ledger);
    var actor = dev.mikoto2000.rei.review.ReviewTools.scope(owner);
    var range =
        new dev.mikoto2000.rei.review.ReviewCoverageLedger.Range(
            "lesson.md",
            "v1",
            new dev.mikoto2000.rei.review.ReviewCoverageLedger.Span(0, 4, 1, 1, 0, 4),
            "hash");
    var job =
        ledger.create(
            actor,
            "correctness",
            "v1",
            List.of(
                new dev.mikoto2000.rei.review.ReviewCoverageLedger.Target(
                    "lesson.md",
                    "v1",
                    1,
                    List.of(
                        new dev.mikoto2000.rei.review.ReviewCoverageLedger.Span(
                            0, 8, 1, 1, 0, 8)))));
    ledger.fetched(job.id(), actor, range);
    ledger.delivered(job.id(), actor, List.of(range));
    ledger.reviewed(job.id(), actor, range, "checked", List.of());
    service.preserveResults(owner, List.of(), null);
    service.finish(owner, "INTERRUPTED");
    assertTrue(
        state().evidence().stream()
            .anyMatch(
                e -> e.origin().equals("REVIEW_JOB_REFERENCE") && e.summary().equals(job.id())));
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    service.start(next, "resume");
    var restored = ledger.get(job.id(), dev.mikoto2000.rei.review.ReviewTools.scope(next));
    assertEquals("REVIEW_PARTIAL", restored.status());
    assertTrue(restored.ranges().getFirst().reviewed());
    assertEquals(range, restored.ranges().getFirst().range());
  }

  /** 進捗について、再開用の記録再開の後も対象の情報が残ることを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "shell,false",
    "client-http,false",
    "shell,true",
    "client-http,true"
  })
  void explicitResumeCanFinishTheSameReviewAfterCommitAttemptsAreExhausted(
      String entry, boolean alreadyAssessed) throws Exception {
    Path data = root.resolve("review-data");
    try (var migration = new dev.mikoto2000.rei.storage.StorageMigrationCoordinator(data)) {
      migration.prepare();
    }
    var ledger =
        new dev.mikoto2000.rei.review.ReviewCoverageLedger(
            new dev.mikoto2000.rei.storage.StorageDatabase(data));
    service.setReviewLedger(ledger);
    var tools =
        new dev.mikoto2000.rei.review.ReviewTools(
            ledger,
            new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(data),
            new dev.mikoto2000.rei.core.Tools(),
            dev.mikoto2000.rei.core.contextbudget.TokenEstimator.conservative());
    java.nio.file.Files.writeString(root.resolve("assessed.md"), "previously assessed\n");
    java.nio.file.Files.writeString(root.resolve("pending.md"), "pending assessment\n");
    java.nio.file.Files.writeString(root.resolve("remaining.md"), "unfinished next target\n");
    dev.mikoto2000.rei.review.ReviewCoverageLedger.Job job;
    dev.mikoto2000.rei.review.ReviewTools.Page pending;
    {
      var scope = AgentRunScope.open(owner);
      try (scope) {
        job =
            tools.beginReview(
                List.of("assessed.md", "pending.md", "remaining.md"), "correctness", "v1");
        var first =
            tools.readReviewFile(
                job.id(), "assessed.md", job.targets().getFirst().version(), 0, 512);
        tools.confirmed(owner, List.of(first));
        tools.submitReviewPage(
            job.id(),
            "assessed.md",
            first.offset(),
            first.nextOffset(),
            "Saved assessment before stopping",
            List.of());
        pending =
            tools.readReviewFile(
                job.id(),
                "pending.md",
                job.targets().stream()
                    .filter(t -> t.path().equals("pending.md"))
                    .findFirst()
                    .orElseThrow()
                    .version(),
                0,
                512);
        tools.confirmed(owner, List.of(pending));
        if (alreadyAssessed)
          tools.submitReviewPage(
              job.id(),
              "pending.md",
              pending.offset(),
              pending.nextOffset(),
              "Previously saved pending-page assessment",
              List.of());
      }
    }
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    String arguments =
        json.writeValueAsString(
            Map.of(
                "reviewJobId",
                job.id(),
                "path",
                "pending.md",
                "version",
                pending.range().version(),
                "offset",
                0,
                "tokenBudget",
                512));
    var saved = exhaustedProgress();
    var fields = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(saved);
    if (alreadyAssessed) {
      var information = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
      information.restore(saved.information());
      information.observeRange(
          "review-chars:pending.md",
          pending.range().version(),
          pending.offset() + 1,
          pending.nextOffset() + 1);
      information.observeRange(
          "reviewed:" + job.id() + ":pending.md",
          pending.range().version(),
          pending.offset() + 1,
          pending.nextOffset() + 1);
      fields.set("information", json.valueToTree(information.snapshot()));
    }
    ((com.fasterxml.jackson.databind.node.ObjectNode) fields.path("continuity"))
        .set(
            "resumeBatch",
            json.valueToTree(
                new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ResumeBatch(
                    8,
                    true,
                    true,
                    4,
                    true,
                    dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.actionKey(
                        "readReviewFile", arguments),
                    arguments)));
    saved =
        json.treeToValue(
            fields, dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState.class);
    service.preserveResults(owner, List.of(), withVerifiedConnection(saved));
    service.finish(owner, "FAILED");
    var stopped = state();
    var resumed = explicitResume(entry, stopped.taskId());
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    service.start(next, "resume");
    assertEquals(stopped.taskId(), state().taskId());
    assertEquals(4, stopped.progress().continuity().resumeBatch().commitAttempts());
    var restored = service.progress(next);
    assertEquals(saved.budget().forExplicitResume(), restored.budget());
    assertEquals(0, restored.continuity().resumeBatch().commitAttempts());
    assertEquals(arguments, restored.continuity().resumeBatch().reviewPageReadArguments());
    assertTrue(restored.continuity().resumeBatch().reviewPagePending());
    assertEquals(8, restored.continuity().resumeBatch().contentReads());
    var execution =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            resumed.runId(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 100),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.setRunContext(next);
    execution.restoreProgress(restored);
    execution.beginContextRestoration();
    assertTrue(execution.needsResumeContentWork());
    assertTrue(execution.resumeAcquisitionBlocked("readMultiFile"));
    assertFalse(execution.resumeAcquisitionBlocked("readReviewFile", arguments));
    {
      var scope = AgentRunScope.open(next);
      try (scope) {
        execution.beginIteration();
        var before = execution.beforeTool("readReviewFile", arguments);
        var page = tools.readReviewFile(job.id(), "pending.md", pending.range().version(), 0, 512);
        tools.confirmed(next, List.of(page));
        execution.recordTool("readReviewFile", arguments, json.writeValueAsString(page), before);
        execution.endIteration();
        assertNull(execution.requestReplan());
        execution.beginIteration();
        before = execution.beforeTool("submitReviewPage", "{}");
        var receipt =
            tools.submitReviewPage(
                job.id(),
                "pending.md",
                page.offset(),
                page.nextOffset(),
                "Assessment saved after resuming the same task",
                List.of());
        execution.recordTool("submitReviewPage", "{}", json.writeValueAsString(receipt), before);
        execution.endIteration();
        assertFalse(execution.hasPendingResumeContentWork());
        if (alreadyAssessed) {
          assertEquals(0, execution.progressVersion());
          assertEquals(2, execution.detector().stagnationCount());
        }
        assertFalse(
            execution.resumeAcquisitionBlocked("readReviewFile", "{\"path\":\"remaining.md\"}"));
        execution.beginIteration();
        before = execution.beforeTool("readReviewFile", "{}");
        var remaining =
            tools.readReviewFile(
                job.id(),
                "remaining.md",
                job.targets().stream()
                    .filter(t -> t.path().equals("remaining.md"))
                    .findFirst()
                    .orElseThrow()
                    .version(),
                0,
                512);
        tools.confirmed(next, List.of(remaining));
        execution.recordTool("readReviewFile", "{}", json.writeValueAsString(remaining), before);
        execution.endIteration();
        assertNull(execution.requestReplan());
        execution.beginIteration();
        before = execution.beforeTool("submitReviewPage", "{}");
        receipt =
            tools.submitReviewPage(
                job.id(),
                "remaining.md",
                remaining.offset(),
                remaining.nextOffset(),
                "Reviewed the next unfinished target",
                List.of());
        execution.recordTool("submitReviewPage", "{}", json.writeValueAsString(receipt), before);
        execution.endIteration();
      }
    }
    assertFalse(execution.hasPendingResumeContentWork());
    assertEquals(saved.budget().forExplicitResume(), execution.budgetSnapshot());
    var complete = ledger.get(job.id(), dev.mikoto2000.rei.review.ReviewTools.scope(next));
    assertEquals("COMPLETE", complete.status());
    assertEquals(3, complete.ranges().size());
    assertTrue(complete.ranges().stream().allMatch(r -> r.reviewed() && !r.stale()));
    assertTrue(
        complete.ranges().stream()
            .anyMatch(r -> r.assessment().equals("Saved assessment before stopping")));
    service.preserveResults(next, List.of(), execution.progressSnapshot());
    assertEquals(stopped.taskId(), state().taskId());
    assertTrue(
        state().evidence().stream()
            .anyMatch(
                e -> e.origin().equals("REVIEW_JOB_REFERENCE") && e.summary().equals(job.id())));
  }

  /** 進捗について、再開用の記録再開の後も対象の情報が残ることを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"shell", "client-http"})
  void completedReviewCanResumeAndCorrectARejectedFindingDismissal(String entry) throws Exception {
    Path data = root.resolve("repair-review-data");
    try (var migration = new dev.mikoto2000.rei.storage.StorageMigrationCoordinator(data)) {
      migration.prepare();
    }
    var ledger =
        new dev.mikoto2000.rei.review.ReviewCoverageLedger(
            new dev.mikoto2000.rei.storage.StorageDatabase(data));
    service.setReviewLedger(ledger);
    var tools =
        new dev.mikoto2000.rei.review.ReviewTools(
            ledger,
            new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(data),
            new dev.mikoto2000.rei.core.Tools(),
            dev.mikoto2000.rei.core.contextbudget.TokenEstimator.conservative());
    java.nio.file.Files.writeString(
        root.resolve("lesson.md"), "original evidence\ncounterevidence\n");
    dev.mikoto2000.rei.review.ReviewCoverageLedger.Job job;
    {
      var scope = AgentRunScope.open(owner);
      try (scope) {
        job = tools.beginReview(List.of("lesson.md"), "correctness", "v1");
        var page =
            tools.readReviewFile(job.id(), "lesson.md", job.targets().getFirst().version(), 0, 512);
        tools.confirmed(owner, List.of(page));
        tools.submitReviewPage(
            job.id(),
            "lesson.md",
            page.offset(),
            page.nextOffset(),
            "reviewed",
            List.of(
                new dev.mikoto2000.rei.review.ReviewTools.PageFinding(
                    "SEC1-01", "P2", "original evidence", "original candidate")));
      }
    }
    var before = ledger.get(job.id(), dev.mikoto2000.rei.review.ReviewTools.scope(owner));
    assertEquals("COMPLETE", before.status());
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    var fields =
        (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(exhaustedProgress());
    ((com.fasterxml.jackson.databind.node.ObjectNode) fields.path("budget"))
        .put("argumentCorrections", 5)
        .put("llmCalls", 262);
    var progress =
        json.treeToValue(
            fields, dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState.class);
    service.preserveResults(owner, List.of(), withVerifiedConnection(progress));
    service.finish(owner, "FAILED");
    String task = state().taskId();
    var resumed = explicitResume(entry, task);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    service.start(next, "resume");
    var budget = new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 1000);
    var execution =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            resumed.runId(),
            budget,
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.setRunContext(next);
    execution.restoreProgress(service.progress(next));
    execution.beginContextRestoration();
    assertEquals(5, budget.snapshot().argumentCorrections());
    assertEquals(5, budget.snapshot().argumentCorrectionBaseline());
    assertEquals(10, budget.remainingArgumentCorrections());
    var continuation = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.chat.RunContinuation.class);
    org.mockito.Mockito.when(
            continuation.prepareInference(
                org.mockito.ArgumentMatchers.same(execution), org.mockito.ArgumentMatchers.any()))
        .thenAnswer(invocation ->
            java.util.Optional.of(
                invocation.getArgument(1, org.springframework.ai.chat.prompt.Prompt.class)));
    execution.setContinuation(continuation);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var model =
        new org.springframework.ai.chat.model.ChatModel() {
          public org.springframework.ai.chat.model.ChatResponse call(
              org.springframework.ai.chat.prompt.Prompt p) {
            throw new UnsupportedOperationException();
          }

          public reactor.core.publisher.Flux<org.springframework.ai.chat.model.ChatResponse> stream(
              org.springframework.ai.chat.prompt.Prompt p) {
            int n = calls.incrementAndGet();
            org.springframework.ai.chat.messages.AssistantMessage reply;
            if (n <= 2) {
              if (n == 2) {
                assertTrue(p.getInstructions().toString().contains("ORIGINAL"));
                assertTrue(p.getInstructions().toString().contains("REVIEW_RESULT_INVALID"));
                assertEquals(
                    "VERIFIED",
                    ledger
                        .get(job.id(), dev.mikoto2000.rei.review.ReviewTools.scope(next))
                        .findings()
                        .getFirst()
                        .verificationStatus());
              }
              var arguments = new java.util.LinkedHashMap<String, Object>();
              arguments.put("reviewJobId", job.id());
              arguments.put("findingId", "SEC1-01");
              arguments.put("path", "lesson.md");
              arguments.put("reason", "counterevidence disproves the candidate");
              if (n == 1) arguments.put("evidence", "counterevidence");
              try {
                reply =
                    org.springframework.ai.chat.messages.AssistantMessage.builder()
                        .toolCalls(
                            List.of(
                                new org.springframework.ai.chat.messages.AssistantMessage.ToolCall(
                                    "dismiss-" + n,
                                    "function",
                                    "dismissReviewFinding",
                                    json.writeValueAsString(arguments))))
                        .build();
              } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
              }
            } else
              reply =
                  new org.springframework.ai.chat.messages.AssistantMessage(
                      "Finding resolved; report can continue.");
            return reactor.core.publisher.Flux.just(
                new org.springframework.ai.chat.model.ChatResponse(
                    List.of(new org.springframework.ai.chat.model.Generation(reply))));
          }
        };
    var options =
        org.springframework.ai.model.tool.ToolCallingChatOptions.builder()
            .toolCallbacks(
                java.util.Arrays.asList(org.springframework.ai.support.ToolCallbacks.from(tools)))
            .toolContext(
                Map.of(
                    dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY,
                    execution,
                    dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY,
                    currentConnection()))
            .build();
    new dev.mikoto2000.rei.core.stagnation.StagnationChatModel(model)
        .stream(
                new org.springframework.ai.chat.prompt.Prompt(
                    List.of(
                        new org.springframework.ai.chat.messages.UserMessage(
                            "Continue the same review and resolve the disproved finding")),
                    options))
            .blockLast();
    assertEquals(3, calls.get());
    var after = ledger.get(job.id(), dev.mikoto2000.rei.review.ReviewTools.scope(next));
    assertEquals("COMPLETE", after.status());
    assertEquals(before.ranges(), after.ranges());
    assertEquals("DISMISSED", after.findings().getFirst().verificationStatus());
    assertEquals("original evidence", after.findings().getFirst().evidence());
    assertEquals(6, budget.snapshot().argumentCorrections());
    assertEquals(9, budget.remainingArgumentCorrections());
    assertEquals(progress.budget().llmCalls() + 2, budget.snapshot().llmCalls());
    assertEquals(progress.budget().stagnationReplans(), budget.snapshot().stagnationReplans());
    assertEquals(progress.budget().totalTokens(), budget.snapshot().totalTokens());
    service.preserveResults(next, List.of(), execution.progressSnapshot());
    assertEquals(task, state().taskId());
  }

  @Test
  void progressSurvivesCheckpointResumeAndStaysIsolated() {
    var ledger = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    ledger.observeRange("docs/A", "v1", 1, 10001);
    var saved =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(0, 4, 0, false),
            12,
            2);
    service.preserveResults(owner, List.of(), saved);
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var context = new AgentRunContext(resumed.runId(), "session", root, "A");
    var restored = service.progress(context);
    assertEquals(saved, restored);
    var other = new AgentRunContext("different", "session", root, "A");
    assertNull(service.progress(other));
    var e = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    e.restore(restored.information());
    assertEquals(
        dev.mikoto2000.rei.core.stagnation.InformationLedger.Status.DUPLICATE,
        e.observeRange("docs/A", "v1", 1, 10001).status());
  }

  /** 進捗を保持することを確認する。 */
  @Test
  void manualHistoryCleanupRetainsProgressAndResumeEvidence() {
    var ledger = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    ledger.observeRange("docs/A", "v1", 1, 200);
    var progress =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(0, 4, 0, false),
            12,
            2);
    var event =
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("call", "deploy", "deployment")
            .withOwnership(owner);
    bus.publishBoundary(event);
    service.preserveResults(owner, List.of(), progress);
    service.finish(owner, "INTERRUPTED");
    var before = state();
    var preview = service.cleanupHistory(false);
    assertTrue(preview.removedRevisions() > 0);
    assertEquals(before, state());
    service.cleanupHistory(true);
    assertEquals(before, state());
    assertEquals(1, service.historyUsage().revisions());
    assertEquals(
        PersistentCheckpoint.OperationStatus.UNKNOWN, state().operations().getFirst().status());
    var resumed = service.resume("A", before.taskId(), AgentRunContext.RequestSource.SHELL);
    assertEquals(
        progress, service.progress(new AgentRunContext(resumed.runId(), "session", root, "A")));
    assertEquals(before.revision(), resumed.checkpointRevision());
  }

  /** 未指定進捗入力先以前の再開用の記録読み取り可能なおよびについて、形式不明を復元することを確認する。 */
  @Test
  void restorationAndRecoveryCountersSurviveSqliteCheckpointResume() {
    var original =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            owner.runId(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 100),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    for (int i = 0; i < 5; i++) recordRead(original);
    assertNotNull(original.requestReplan());
    service.preserveResults(owner, List.of(), original.progressSnapshot());
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var saved = service.progress(new AgentRunContext(resumed.runId(), "session", root, "A"));
    var execution =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            resumed.runId(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 100),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.restoreProgress(saved);
    execution.beginContextRestoration();
    recordRead(execution);
    assertNull(execution.requestReplan());
    assertEquals(1, execution.budgetSnapshot().stagnationReplans());
    assertEquals(1, execution.detector().replanCount());
    assertEquals(1, execution.progressSnapshot().continuity().evaluator().restorationReads());
    assertEquals(0, execution.progressVersion());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"shell", "client-http", "client-current"})
  void explicitResumeRenewsLocalRetryWindowsAndPreservesSharedCounters(String entry)
      throws Exception {
    var saved = withVerifiedConnection(exhaustedProgress());
    service.preserveResults(owner, List.of(), saved);
    service.finish(owner, "FAILED");
    var previous = state();
    var result = explicitResume(entry, previous.taskId());
    assertEquals("RESTORE_ACCEPTED", result.recoveryRoute());
    var nextOwner = new AgentRunContext(result.runId(), "session", root, "A");
    var restored = service.progress(nextOwner);
    assertFalse(restored.rebuildInput());
    assertEquals(0, restored.continuity().detector().stagnationCount());
    assertFalse(restored.continuity().detector().replanRequested());
    assertPreservedExceptExplicitRetryWindows(saved, restored);
    assertEquals(7, previous.progress().continuity().detector().stagnationCount());
    assertEquals(previous.plan(), state().plan());
    assertEquals(previous.files(), state().files());
    var execution =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            result.runId(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 100),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.restoreProgress(restored);
    execution.beginContextRestoration();
    assertEquals(0, execution.progressVersion());
    assertNull(execution.requestReplan());
    for (int i = 1; i <= 4; i++) {
      recordRead(execution);
      assertEquals(i, execution.detector().stagnationCount());
      if (i < 4) assertNull(execution.requestReplan());
    }
    assertEquals(
        dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.REPLAN_BUDGET_EXCEEDED,
        assertThrows(
                dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.class,
                execution::requestReplan)
            .reason());
    assertEquals(saved.budget().forExplicitResume(), execution.budgetSnapshot());
    service.preserveResults(nextOwner, List.of(), execution.progressSnapshot());
    service.finish(nextOwner, "FAILED");
    var second = explicitResume(entry, previous.taskId());
    var secondProgress =
        service.progress(new AgentRunContext(second.runId(), "session", root, "A"));
    assertEquals(0, secondProgress.continuity().detector().stagnationCount());
    assertEquals(saved.budget().forExplicitResume(), secondProgress.budget());
    assertEquals(8, secondProgress.continuity().evaluator().restorationReads());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"SHELL", "WEB", "MCP"})
  void toolResumeDoesNotInferExplicitUserIntentFromRequestSource(String source) {
    var saved = exhaustedProgress();
    service.preserveResults(owner, List.of(), saved);
    service.finish(owner, "FAILED");
    var resumed =
        service.resume("A", state().taskId(), AgentRunContext.RequestSource.valueOf(source));
    assertEquals(
        saved, service.progress(new AgentRunContext(resumed.runId(), "session", root, "A")));
  }

  @Test
  void explicitResumeAcceptsLegacyProgressWithoutInventingContinuity() {
    var saved =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            new dev.mikoto2000.rei.core.stagnation.InformationLedger().snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(1, 20, 400, false, 2, 1),
            12,
            2,
            1);
    service.preserveResults(owner, List.of(), saved);
    service.finish(owner, "FAILED");
    var resumed = service.resumeForShell("A", state().taskId(), session -> {});
    assertEquals("HANDOFF_APPROVAL_REQUIRED", resumed.recoveryRoute());
    assertEquals("MISSING_CONNECTION_PROOF", resumed.recoveryReason());
    var successor = new AgentRunContext(resumed.runId(), "session", root, "A");
    assertEquals(saved.forResumeHandoff(currentConnection()), service.progress(successor));
    assertEquals(
        dev.mikoto2000.rei.modeloptions.ResumeInputPolicy.ISOLATED_WITH_EXPORT_APPROVAL,
        service.resumeInputPolicy(successor));
    assertTrue(service.context(resumed.runId()).contains("original request"));
    assertTrue(service.context(resumed.runId()).contains("recordedCompletionClaims"));
    assertTrue(service.protocolReferences(successor).isEmpty());
  }

  @Test
  void handoffWithinTheSameRegisteredAccountReportsTheRequiredReview() {
    var previous = CheckpointResumeRouteTest.connection("previous", "account", 25, Map.of());
    var current = CheckpointResumeRouteTest.connection("current", "account", 25, Map.of());
    var connections = factory.getBean(dev.mikoto2000.rei.llm.ChatConnectionService.class);
    org.mockito.Mockito.when(connections.captureCurrentChat()).thenReturn(current);
    service.preserveResults(
        owner,
        List.of(),
        new RunExecutionContext.ProgressState(null, null, 0, 0, 0, null, null, previous));
    service.finish(owner, "FAILED");
    var receipt = service.resumeForShell("A", state().taskId(), ignored -> {});
    assertEquals("HANDOFF_APPROVAL_REQUIRED", receipt.recoveryRoute());
    assertEquals("INCOMPATIBLE_CONNECTION", receipt.recoveryReason());
  }

  @Test
  void handoffRejectsCredentialsBeyondTheDisplayBudgetBeforeSavingSuccessor() {
    var source = new AgentRunContext("credential-fixture", "other-session", root, "A");
    service.start(source, "work ".repeat(4000) + "\npassword=synthetic-only-at-the-end");
    service.finish(source, "FAILED");
    var prior = service.checkpointsForRun("A", source.runId()).getFirst();
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.resumeForShell("A", prior.taskId(), ignored -> {}));
    assertFalse(failure.getMessage().contains("synthetic-only-at-the-end"));
    assertEquals(prior.revision(), service.get("A", prior.taskId()).revision());
    assertTrue(queue.isEmpty());
  }

  private PersistentCheckpointService.ResumeResult explicitResume(String entry, String task)
      throws Exception {
    if (entry.equals("shell")) return service.resumeForShell("A", task, session -> {});
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new dev.mikoto2000.rei.web.CheckpointController(service))
            .build();
    var response =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/v1/projects/A/checkpoints/{task}/resume", task)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(
                        "{\"current\":"
                            + entry.equals("client-current")
                            + ",\"expectedRevision\":"
                            + state().revision()
                            + "}"))
            .andReturn()
            .getResponse();
    assertEquals(202, response.getStatus());
    String run =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(response.getContentAsString())
            .path("runId")
            .asText();
    assertEquals(run, state().runId());
    assertEquals(0, state().progress().continuity().detector().stagnationCount());
    return new com.fasterxml.jackson.databind.ObjectMapper()
        .readValue(response.getContentAsString(), PersistentCheckpointService.ResumeResult.class);
  }

  private dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState exhaustedProgress() {
    var baseline =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            "baseline",
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 100),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    recordRead(baseline);
    var information = baseline.progressSnapshot().information();
    var evaluator =
        new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.State(
            information,
            8,
            java.util.Set.of("A:v1"),
            java.util.Set.of("done"),
            java.util.Set.of("active"));
    var detector =
        new dev.mikoto2000.rei.core.stagnation.StagnationDetector.State(
            7, 1, true, "readMultiFile|{}", "earlier-failure");
    return new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
        information,
        new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(1, 20, 400, false, 2, 1),
        12,
        2,
        1,
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.Continuity(
            detector,
            evaluator,
            23,
            17,
            baseline.progressSnapshot().continuity().lastProgress(),
            List.of("attempt-1", "attempt-2"),
            "STEP_STALLED"));
  }

  private void assertPreservedExceptExplicitRetryWindows(
      dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState expected,
      dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState actual) {
    var c = expected.continuity();
    var d = c.detector();
    var resumed =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            expected.information(),
            expected.budget().forExplicitResume(),
            expected.acquisitionOnlyIterations(),
            expected.unknownIterations(),
            expected.unknownReplanNotices(),
            new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.Continuity(
                new dev.mikoto2000.rei.core.stagnation.StagnationDetector.State(
                    0, d.replanCount(), false, d.lastToolFingerprint(), d.lastFailureFingerprint()),
                c.evaluator(),
                c.goalIdleIterations(),
                c.coverageIterations(),
                c.lastProgress(),
                c.recoveries(),
                c.reason()));
    assertEquals(
        new RunExecutionContext.ProgressState(
            resumed.information(),
            resumed.budget(),
            resumed.acquisitionOnlyIterations(),
            resumed.unknownIterations(),
            resumed.unknownReplanNotices(),
            resumed.continuity(),
            expected.protocolHistory(),
            expected.connection()),
        actual);
  }

  private void recordRead(dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution) {
    execution.beginIteration();
    execution.recordTool(
        "readMultiFile",
        "{}",
        "{\"path\":\"A\",\"version\":\"v1\",\"startLine\":1,\"content\":[\"line\"]}",
        execution.beforeTool("readMultiFile", "{}"));
    execution.endIteration();
  }

  @Test
  void missingProgressInOldCheckpointIsReadableAndRestoresAsUnknown() {
    var old = repository.fields(state());
    old.remove("progress");
    assertNull(repository.fields(old).progress());
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var e = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    e.restore(null);
    assertNull(service.progress(new AgentRunContext(resumed.runId(), "session", root, "A")));
    assertEquals(
        dev.mikoto2000.rei.core.stagnation.InformationLedger.Status.UNKNOWN,
        e.observeRange("A", "v1", 1, 2).status());
  }

  /** 作業の中断と再開で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void failedProgressSaveRetainsPreviouslyCommittedProgress() {
    var ledger = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    ledger.observeRange("A", "v1", 1, 2);
    var saved =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(0, 4, 0, false),
            0,
            0);
    service.preserveResults(owner, List.of(), saved);
    settings.setMaxSnapshotBytes(1024);
    for (int i = 0; i < 100; i++) ledger.observe(String.format("%064d", i));
    var larger =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(), saved.budget(), 0, 0);
    assertThrows(
        CheckpointException.class, () -> service.preserveResults(owner, List.of(), larger));
    assertEquals(saved, repository.get("A", state().taskId()).progress());
  }

  /** 次の検証へ状態を持ち越さないよう、利用した資源と保存先を片付ける。 */
  @AfterEach
  void close() {
    service.close();
  }

  /** 動作モードを保持することを確認する。 */
  @Test
  void restrictedRunPreservesModeAcrossResumeWithoutResettingActiveTask() {
    var plan = new dev.mikoto2000.rei.core.actionplan.ActionPlan();
    var task = new dev.mikoto2000.rei.core.taskstate.TaskState();
    task.start("active implementation");
    factory.addBean("plan", plan);
    factory.addBean("task", task);
    var consultation =
        new AgentRunContext(
            "consult",
            "session",
            root,
            "A",
            AgentRunContext.RequestSource.WEB,
            AgentRunContext.Mode.CONVERSATION);
    service.start(consultation, "question");
    assertEquals("active implementation", task.goal());
    service.finish(consultation, "CANCELLED");
    var checkpoint =
        repository.list("A").stream()
            .filter(s -> s.runId().equals("consult"))
            .findFirst()
            .orElseThrow();
    assertEquals(AgentRunContext.Mode.CONVERSATION, checkpoint.mode());
    var resumed = service.resume("A", checkpoint.taskId(), AgentRunContext.RequestSource.WEB);
    assertEquals(
        AgentRunContext.Mode.CONVERSATION,
        repository.list("A").stream()
            .filter(s -> s.runId().equals(resumed.runId()))
            .findFirst()
            .orElseThrow()
            .mode());
  }

  /** {@code state} の条件を再現するための補助情報を返す。 */
  PersistentCheckpoint state() {
    return repository.list("A").getFirst();
  }

  /** 作業の中断と再開で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void forcePreviewDoesNotDisableActiveRunPersistence() {
    var before = repository.historyUsage();
    var preview = service.cleanupHistory(false, true);
    assertTrue(preview.force());
    assertEquals(before, repository.historyUsage());
    var event =
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("read", "readFile", "read")
            .withOwnership(owner);
    bus.publishBoundary(event);
    assertTrue(repository.historyUsage().revisions() > before.revisions());
  }

  /** 作業の中断と再開で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void forceDeleteKeepsLiveProgressWithoutRecreatingHistoryOrClaimingSaves() {
    var ledger = new dev.mikoto2000.rei.core.stagnation.InformationLedger();
    ledger.observeRange("A", "v1", 1, 2);
    var progress =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
            ledger.snapshot(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget.Snapshot(0, 4, 0, false),
            0,
            0);
    service.preserveResults(owner, List.of(), progress);
    var savedEvents = new ArrayList<AgentEvent>();
    var listener =
        bus.subscribe(event -> {
          if (event.type() == AgentEventType.CHECKPOINT_REVISION_SAVED) savedEvents.add(event);
        });
    try {
      service.cleanupHistory(true, true);
      var events = new AgentEventFactory(java.time.Clock.systemUTC());
      bus.publishBoundary(events.toolStarted("read", "readFile", "read").withOwnership(owner));
      var completed =
          events.toolCompleted("read", "readFile", 1, "read result").withOwnership(owner);
      bus.publishBoundary(completed);
      bus.publishBoundary(completed);
      assertEquals(progress, service.progress(owner));
      assertEquals(0, repository.historyUsage().revisions());
      assertTrue(savedEvents.isEmpty());
      assertTrue(
          assertThrows(IllegalStateException.class, () -> service.saveCurrent("A", "session"))
              .getMessage()
              .contains("強制削除"));
      service.finish(owner, "COMPLETED");
      assertTrue(repository.list("A").isEmpty());
      assertTrue(savedEvents.isEmpty());
      var next = new AgentRunContext("new-run", "session", root, "A");
      service.start(next, "new request");
      assertEquals(1, repository.historyUsage().revisions());
      assertEquals("new-run", state().runId());
      service.finish(next, "COMPLETED");
    } finally {
      listener.unsubscribe();
    }
  }

  /** 強制について、保持する不明操作の影響実行可否の判断を削除することを確認する。 */
  @Test
  void forceDeletePreservesUnknownSideEffectGateForAnExecutingResumedRun() {
    var events = new AgentEventFactory(java.time.Clock.systemUTC());
    bus.publishBoundary(events.toolStarted("deploy", "deploy", "deploy").withOwnership(owner));
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    service.start(next, "resume");
    service.cleanupHistory(true, true);
    var effectCalls = new java.util.concurrent.atomic.AtomicInteger();
    var callback =
        new org.springframework.ai.tool.ToolCallback() {
          /** 検証用に、作業の中断と再開で参照するツール定義を返す。 */
          public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name("deploy")
                .description("deploy")
                .inputSchema("{}")
                .build();
          }

          /** 検証用に、作業の中断と再開の要求を実行し、呼び出し元へ結果を返す。 */
          public String call(String input) {
            effectCalls.incrementAndGet();
            return "deployed";
          }
        };
    var scope = AgentRunScope.open(next);
    try (scope) {
      assertThrows(
          IllegalStateException.class,
          () -> new ToolEventCallbackDecorator(callback, events, bus).call("{}"));
      bus.publishBoundary(events.toolStarted("read", "readFile", "read").withOwnership(next));
      bus.publishBoundary(
          events.toolCompleted("read", "readFile", 1, "read result").withOwnership(next));
      assertThrows(
          IllegalStateException.class,
          () -> new ToolEventCallbackDecorator(callback, events, bus).call("{}"));
    }
    assertEquals(0, effectCalls.get());
    assertTrue(service.context(next.runId()).contains("Unknown operations MUST NOT be replayed"));
    assertEquals(0, repository.historyUsage().revisions());
    service.finish(next, "CANCELLED");
    assertEquals(0, repository.historyUsage().revisions());
  }

  /** 失敗強制について、なし無効化活動中実行状態の保存を削除することを確認する。 */
  @Test
  void failedForceDeleteDoesNotDisableActiveRunPersistence() throws Exception {
    var before = repository.historyUsage();
    try (var connection =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("state.db"));
        var statement = connection.createStatement()) {
      statement.execute(
          "CREATE TRIGGER fail_force BEFORE DELETE ON checkpoint_heads BEGIN SELECT RAISE(ABORT,'injected'); END");
    }
    assertThrows(RuntimeException.class, () -> service.cleanupHistory(true, true));
    assertEquals(before, repository.historyUsage());
    bus.publishBoundary(
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("read", "readFile", "read")
            .withOwnership(owner));
    assertTrue(repository.historyUsage().revisions() > before.revisions());
  }

  /** 作業の中断と再開で、競合する要求でも、実行順序と作業の分離を守ることを確認する。 */
  @Test
  void concurrentForceDeleteAndToolBoundaryDoNotRecreateOldCheckpoints() throws Exception {
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var clear =
          pool.submit(() -> {
            barrier.await();
            return service.cleanupHistory(true, true);
          });
      var event =
          pool.submit(() -> {
            barrier.await();
            bus.publishBoundary(
                new AgentEventFactory(java.time.Clock.systemUTC())
                    .toolStarted("read", "readFile", "read")
                    .withOwnership(owner));
            return null;
          });
      clear.get();
      event.get();
    }
    assertEquals(0, repository.historyUsage().revisions());
    service.finish(owner, "COMPLETED");
    assertEquals(0, repository.historyUsage().revisions());
  }

  /** 作業の中断と再開で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void staleTaskProjectionRevisionCannotResumeOrConsumeAnExecutionLease() {
    service.finish(owner, "CANCELLED");
    var saved = state();
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () ->
            service.resume(
                "A", saved.taskId(), AgentRunContext.RequestSource.WEB, saved.revision() - 1));
    assertTrue(queue.isEmpty());
    assertEquals(saved.revision(), state().revision());
    assertFalse(repository.leased("A", saved.taskId()));
  }

  /** 再開先への切り替えが即時に実行される処理より先になることを確認する。 */
  @Test
  void shellSelectsSessionBeforeImmediateExecutionAndReturnsItsIdentity() {
    service.finish(owner, "CANCELLED");
    var selected = new java.util.concurrent.atomic.AtomicReference<String>("other");
    factory.addBean(
        "router",
        new ConversationInputRouter(
            Runnable::run,
            (context, prompt, interventions) -> {
              assertEquals(context.conversationId(), selected.get());
              started.add(context.runId());
            }));
    var resumed = service.resumeForShell("A", state().taskId(), selected::set);
    assertEquals("session", resumed.sessionId());
    assertEquals(List.of(resumed.runId()), started);
  }

  /** 再開の照合に失敗した場合は表示先を切り替えないことを確認する。 */
  @Test
  void rejectedResumeDoesNotSelectSession() {
    assertThrows(
        IllegalStateException.class,
        () ->
            service.resumeForShell(
                "A",
                state().taskId(),
                context -> {
                  throw new AssertionError("Must not change selection for a busy task");
                }));
    assertTrue(queue.isEmpty());
  }

  /** 作業の中断と再開で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void inspectionNeverExecutesAndResumeCreatesNewRunWithLineageAndLease() {
    service.finish(owner, "CANCELLED");
    String task = state().taskId();
    service.list("A");
    service.inspect("A", task);
    assertTrue(queue.isEmpty());
    var resumed = service.resume("A", task, AgentRunContext.RequestSource.SHELL);
    assertNotEquals(owner.runId(), resumed.runId());
    assertEquals(owner.runId(), resumed.previousRunId());
    assertEquals(owner.conversationId(), resumed.sessionId());
    assertEquals("run", state().resumedFromRunId());
    assertEquals(resumed.checkpointRevision(), state().resumedFromRevision());
    assertThrows(
        IllegalStateException.class,
        () -> service.resume("A", task, AgentRunContext.RequestSource.SHELL));
    queue.removeFirst().run();
    assertEquals(List.of(resumed.runId()), started);
    assertFalse(repository.leased("A", task));
  }

  /** 作業の中断と再開で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void sideEffectWithoutSavedResultRemainsUnknownAndCannotAutomaticallyRepeat() {
    var event =
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("call", "deploy", "deployment")
            .withOwnership(owner);
    bus.publishBoundary(event);
    service.finish(owner, "CANCELLED");
    assertEquals(
        PersistentCheckpoint.OperationStatus.UNKNOWN, state().operations().getFirst().status());
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var context = new AgentRunContext(resumed.runId(), "session", root, "A");
    assertThrows(
        IllegalStateException.class,
        () ->
            bus.publishBoundary(
                new AgentEventFactory(java.time.Clock.systemUTC())
                    .toolStarted("retry", "deploy", "deploy")
                    .withOwnership(context)));
    bus.publishBoundary(
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("read", "readFile", "read")
            .withOwnership(context));
    bus.publishBoundary(
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("search", "searchFilePage", "search")
            .withOwnership(context));
    assertTrue(
        service.context(resumed.runId()).contains("Unknown operations MUST NOT be replayed"));
  }

  /** 読み取り中断は版の変わった本文を再取得でき、後続のレビュー確認を妨げない。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"INTERRUPTED", "CANCELLED", "FAILED"})
  void interruptedReadCanReacquireCurrentContentAndContinue(String terminal) throws Exception {
    var file = root.resolve("lesson.md");
    java.nio.file.Files.writeString(file, "before");
    var events = new AgentEventFactory(Clock.systemUTC());
    bus.publishBoundary(
        events.toolStarted("read", "readMultiFile", "lesson.md").withOwnership(owner));
    service.finish(owner, terminal);
    var saved = state();
    assertEquals(
        PersistentCheckpoint.OperationStatus.RETRYABLE, saved.operations().getFirst().status());
    assertTrue(saved.evidence().stream().noneMatch(e -> e.origin().equals("TOOL_CONFIRMED")));
    assertEquals("CONTINUE", service.inspect("A", saved.taskId()).decision());
    assertTrue(service.inspect("A", saved.taskId()).unknownOperations().isEmpty());

    java.nio.file.Files.writeString(file, "after");
    var resumed = service.resume("A", saved.taskId(), AgentRunContext.RequestSource.SHELL);
    var context = new AgentRunContext(resumed.runId(), "session", root, "A");
    String handoff = service.context(resumed.runId());
    assertTrue(handoff.contains("retryableReadCount"));
    assertTrue(handoff.contains("\"retryableReadCount\":1"));
    assertTrue(handoff.contains("confirmedReadExcerpts: []"));
    var callback =
        new org.springframework.ai.tool.ToolCallback() {
          @Override
          public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name("readMultiFile")
                .description("read fixture")
                .inputSchema("{}")
                .build();
          }

          @Override
          public String call(String input) {
            try {
              return java.nio.file.Files.readString(file);
            } catch (java.io.IOException error) {
              throw new java.io.UncheckedIOException(error);
            }
          }
        };
    var scope = AgentRunScope.open(context);
    try (scope) {
      assertEquals("after", new ToolEventCallbackDecorator(callback, events, bus).call("{}"));
    }
    assertDoesNotThrow(() ->
        bus.publishBoundary(
            events.toolStarted("review", "reviewStatus", "review").withOwnership(context)));
    assertTrue(
        repository.get("A", saved.taskId()).operations().stream()
            .anyMatch(o ->
                o.runId().equals(resumed.runId())
                    && o.toolName().equals("readMultiFile")
                    && o.status() == PersistentCheckpoint.OperationStatus.SUCCEEDED));
  }

  /** 旧 UNKNOWN と所有権喪失時の STARTED を、永続化・再開の両経路で救済する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "STARTED,readMultiFile",
    "UNKNOWN,readMultiFile",
    "STARTED,readReviewPages",
    "UNKNOWN,readReviewPages",
    "UNKNOWN,readNextReviewWorkItem"
  })
  void savedInterruptedReadsRecoverWithoutConfirmation(String status, String readTool) {
    service.finish(owner, "INTERRUPTED");
    var saved = state();
    var fields = repository.fields(saved);
    fields.put("status", status.equals("STARTED") ? "RUNNING" : "INTERRUPTED");
    fields.put(
        "operations",
        List.of(
            new PersistentCheckpoint.Operation(
                "read",
                readTool,
                PersistentCheckpoint.OperationStatus.valueOf(status),
                "event",
                "run")));
    repository.save(repository.fields(fields), saved.revision(), "legacy-" + status);
    var recovered = service.get("A", saved.taskId());
    assertEquals("INTERRUPTED", recovered.status());
    assertEquals(
        PersistentCheckpoint.OperationStatus.RETRYABLE, recovered.operations().getFirst().status());
    var inspected = service.inspect("A", saved.taskId());
    assertEquals("CONTINUE", inspected.decision());
    assertTrue(inspected.recheck().stream().anyMatch(s -> s.contains("reacquisition")));
    assertTrue(inspected.unknownOperations().isEmpty());
    var resumed = service.resume("A", saved.taskId(), AgentRunContext.RequestSource.SHELL);
    var persisted = repository.get("A", saved.taskId());
    assertEquals(
        PersistentCheckpoint.OperationStatus.RETRYABLE, persisted.operations().getFirst().status());
    assertTrue(repository.diagnostics("A", saved.taskId()).isEmpty());
    assertDoesNotThrow(() ->
        bus.publishBoundary(
            new AgentEventFactory(Clock.systemUTC())
                .toolStarted("review", "reviewStatus", "review")
                .withOwnership(new AgentRunContext(resumed.runId(), "session", root, "A"))));
  }

  /** 読み取りと変更が混在する中断でも、変更操作の結果不明は解消しない。 */
  @Test
  void retryableReadDoesNotClearUnknownWrite() {
    var events = new AgentEventFactory(Clock.systemUTC());
    bus.publishBoundary(events.toolStarted("read", "readMultiFile", "read").withOwnership(owner));
    bus.publishBoundary(events.toolStarted("write", "deploy", "write").withOwnership(owner));
    service.finish(owner, "INTERRUPTED");
    assertEquals(
        List.of(
            PersistentCheckpoint.OperationStatus.RETRYABLE,
            PersistentCheckpoint.OperationStatus.UNKNOWN),
        state().operations().stream().map(PersistentCheckpoint.Operation::status).toList());
    var check = service.inspect("A", state().taskId());
    assertEquals("CONFIRMATION_REQUIRED", check.decision());
    assertEquals("deploy", check.unknownOperations().getFirst().toolName());
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var context = new AgentRunContext(resumed.runId(), "session", root, "A");
    assertThrows(
        IllegalStateException.class,
        () ->
            bus.publishBoundary(
                events.toolStarted("write-again", "deploy", "write").withOwnership(context)));
    assertDoesNotThrow(() ->
        bus.publishBoundary(
            events.toolStarted("read-again", "readMultiFile", "read").withOwnership(context)));
  }

  /** 重複の有無イベント一覧および結果変更前計画更新について、確認済み根拠を保持することを確認する。 */
  @Test
  void duplicateEventsAndResultBeforePlanUpdatePreserveConfirmedEvidence() {
    var factory = new AgentEventFactory(java.time.Clock.systemUTC());
    var started = factory.toolStarted("call", "writeFile", "write").withOwnership(owner);
    bus.publishBoundary(started);
    long revision = state().revision();
    bus.publishBoundary(started);
    assertEquals(revision, state().revision());
    bus.publishBoundary(
        factory.toolCompleted("call", "writeFile", 1, "wrote result").withOwnership(owner));
    service.finish(owner, "FAILED");
    assertEquals(
        PersistentCheckpoint.OperationStatus.SUCCEEDED, state().operations().getFirst().status());
    assertEquals("TOOL_CONFIRMED", state().evidence().getFirst().origin());
    assertEquals("FAILED", state().status());
  }

  /** 作業の中断と再開の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void queuedResumeCancellationReleasesExecutionRightWithoutRunning() {
    service.finish(owner, "CANCELLED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.WEB);
    var context =
        new AgentRunContext(
            resumed.runId(), "session", root, "A", AgentRunContext.RequestSource.WEB);
    bus.publish(
        new AgentEventFactory(java.time.Clock.systemUTC())
            .runCancelled(resumed.runId(), null)
            .withOwnership(context));
    assertFalse(repository.leased("A", state().taskId()));
    assertEquals("CANCELLED", state().status());
    assertTrue(started.isEmpty());
  }

  /** 最小予算について、不明操作一覧を維持することを確認する。 */
  @Test
  void minimumBudgetKeepsUnknownOperationsAndNextActionBeforeLargeEvidence() {
    settings.setContextCharacters(1024);
    bus.publishBoundary(
        new AgentEventFactory(java.time.Clock.systemUTC())
            .toolStarted("call", "deploy", "deploy")
            .withOwnership(owner));
    service.finish(owner, "CANCELLED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    assertTrue(service.context(resumed.runId()).contains("call"));
    assertTrue(service.context(resumed.runId()).contains("nextAction"));
    assertTrue(service.context(resumed.runId()).length() <= 1024);
  }

  /** 実際のモデルツール呼び出し参照先を保持することを確認する。 */
  @Test
  void rawResultsStayOutsideSnapshotAndPreserveActualModelToolCallReference() {
    var raw = new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root);
    service.setRawResults(raw);
    String body = "large output ".repeat(100000);
    var message =
        org.springframework.ai.chat.messages.ToolResponseMessage.builder()
            .responses(
                List.of(
                    new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                        "actual-model-call", "readMultiFile", body)))
            .build();
    service.preserveResults(owner, List.of(message));
    var ref = state().evidence().getFirst();
    assertEquals("RAW_RESULT_REFERENCE", ref.origin());
    assertEquals("actual-model-call", ref.toolCallId());
    assertEquals(body, raw.read("session", ref.summary()).rawResult());
    assertFalse(repository.encode(state()).contains("large output"));
  }

  /** 取得元参照先を保持することを確認する。 */
  @Test
  void
      rawPagesFromRealCallbacksAndLegacyQuotedPagesPreserveSourceReferenceWithoutSavingAnotherBody()
          throws Exception {
    var raw = new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root);
    service.setRawResults(raw);
    String body = "委譲レビュー🙂\\\"\r\n".repeat(30);
    String reference = raw.save("session", "run", "delegateTask", "child-call", body);
    var callbacks =
        dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.provider(
                new dev.mikoto2000.rei.core.contextbudget.RawToolResultTools(raw))
            .getToolCallbacks();
    String page;
    var scope = AgentRunScope.open(owner);
    try (scope) {
      page =
          callbacks[0].call(
              "{\"rawResultRef\":\"" + reference + "\",\"offset\":0,\"limit\":16000}");
      for (String response :
          List.of(
              page, new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(page))) {
        var message =
            org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                .responses(
                    List.of(
                        new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                            "page-call", "readRawToolResult", response)))
                .metadata(
                    Map.of(
                        "rei.deliveryPolicies",
                        Map.of(
                            "page-call",
                            dev.mikoto2000.rei.core.contextbudget.ResultDelivery.Kind
                                .RAW_RESULT_PAGE)))
                .build();
        assertDoesNotThrow(() -> service.preserveResults(owner, List.of(message)));
      }
    }
    var evidence =
        state().evidence().stream().filter(e -> e.origin().equals("RAW_RESULT_REFERENCE")).toList();
    assertEquals(1, evidence.size());
    assertEquals(reference, evidence.getFirst().summary());
    assertEquals(1, raw.bodyWriteCount());
    assertEquals(body, raw.read("session", reference).rawResult());
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    assertTrue(
        state().evidence().stream()
            .anyMatch(
                e -> e.origin().equals("RAW_RESULT_REFERENCE") && e.summary().equals(reference)));
    assertNotNull(resumed.runId());
  }

  /** 作業の中断と再開の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void resumedLlmCancellationSavesProgressReleasesLeaseAndInjectsReferenceSeparately() {
    service.finish(owner, "CANCELLED");
    var prompts = new ArrayList<org.springframework.ai.chat.prompt.Prompt>();
    var model =
        new org.springframework.ai.chat.model.ChatModel() {
          /** 検証用に、作業の中断と再開で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、作業の中断と再開の要求を実行し、呼び出し元へ結果を返す。 */
          public org.springframework.ai.chat.model.ChatResponse call(
              org.springframework.ai.chat.prompt.Prompt prompt) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public reactor.core.publisher.Flux<org.springframework.ai.chat.model.ChatResponse> stream(
              org.springframework.ai.chat.prompt.Prompt prompt) {
            prompts.add(prompt);
            return reactor.core.publisher.Flux.error(
                new java.util.concurrent.CancellationException());
          }
        };
    var holder = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.service.ModelHolderService.class);
    org.mockito.Mockito.when(holder.get()).thenReturn("test");
    var client =
        org.springframework.ai.chat.client.ChatClient.builder(model)
            .defaultAdvisors(new RunScopedAdvisor(new ResumeContextAdvisor(service)))
            .build();
    var chat =
        new ChatExecutionService(
            client,
            holder,
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            Optional.empty(),
            new AgentEventFactory(java.time.Clock.systemUTC()),
            bus);
    org.springframework.test.util.ReflectionTestUtils.setField(chat, "checkpoints", service);
    factory.addBean(
        "router",
        new ConversationInputRouter(
            queue::add, (context, prompt, input) -> chat.execute(context, prompt, input)));
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    queue.removeFirst().run();
    assertEquals("CANCELLED", state().status());
    assertFalse(repository.leased("A", state().taskId()));
    assertEquals(1, prompts.size());
    assertTrue(prompts.getFirst().getSystemMessage().getText().contains("original request"));
    assertFalse(prompts.getFirst().getUserMessage().getText().contains("original request"));
    assertNotEquals("run", resumed.runId());
  }

  /** 作業の中断と再開で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void crashAfterSideEffectBeforeResultPersistenceCannotRepeat() throws Exception {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var callback =
        new org.springframework.ai.tool.ToolCallback() {
          /** 検証用に、作業の中断と再開で参照するツール定義を返す。 */
          public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name("deploy")
                .description("deploy")
                .inputSchema("{}")
                .build();
          }

          /** 検証用に、作業の中断と再開の要求を実行し、呼び出し元へ結果を返す。 */
          public String call(String input) {
            calls.incrementAndGet();
            return "published";
          }
        };
    // Reject the third revision: initial, STARTED, then result. The side effect has already
    // happened.
    try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("state.db"));
        var s = c.createStatement()) {
      s.execute(
          "CREATE TRIGGER inject_result_failure BEFORE INSERT ON checkpoint_revisions WHEN NEW.revision=3 BEGIN SELECT RAISE(ABORT,'crash after side effect'); END");
    }
    var scope = AgentRunScope.open(owner);
    try (scope) {
      assertThrows(
          RuntimeException.class,
          () ->
              new ToolEventCallbackDecorator(
                      callback, new AgentEventFactory(java.time.Clock.systemUTC()), bus)
                  .call("{}"));
    }
    assertEquals(1, calls.get());
    assertEquals(
        PersistentCheckpoint.OperationStatus.STARTED, state().operations().getFirst().status());
  }

  /** 作業の中断と再開の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancellationAtDurablePreToolBoundaryMustNotStartTheSideEffect() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var events = new AgentEventFactory(java.time.Clock.systemUTC());
    var execution =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            "run",
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(1, 5),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            events,
            bus);
    execution.setRunContext(owner);
    var cancellation =
        bus.subscribe(event -> {
          if (event.type() == AgentEventType.TOOL_STARTED) execution.cancel();
        });
    var callback =
        new org.springframework.ai.tool.ToolCallback() {
          /** 検証用に、作業の中断と再開で参照するツール定義を返す。 */
          public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name("deploy")
                .description("deploy")
                .inputSchema("{}")
                .build();
          }

          /** 検証用に、作業の中断と再開の要求を実行し、呼び出し元へ結果を返す。 */
          public String call(String input) {
            calls.incrementAndGet();
            return "published";
          }
        };
    var context =
        new org.springframework.ai.chat.model.ToolContext(
            Map.of(
                dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY,
                execution,
                AgentRunContext.class.getName(),
                owner));
    try {
      assertThrows(
          java.util.concurrent.CancellationException.class,
          () -> new ToolEventCallbackDecorator(callback, events, bus).call("{}", context));
      assertEquals(0, calls.get());
    } finally {
      cancellation.unsubscribe();
      service.finish(owner, "CANCELLED");
    }
  }

  @Test
  void resumedChatRepairsIgnoredSkillProgressFromConfirmedSqliteResultsBeforeFirstModelCall()
      throws Exception {
    service.setRawResults(new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root));
    var events = new AgentEventFactory(Clock.systemUTC());
    var responses =
        new ArrayList<org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse>();
    for (int i = 0; i < 4; i++) {
      String call = "skill-" + i;
      String body =
          "[{\"path\":\"references/report-format.md\",\"startLine\":"
              + (20 + i)
              + ",\"content\":[\"instruction "
              + i
              + "\"],\"error\":null,\"version\":\"v1\"}]";
      bus.publishBoundary(
          events.toolStarted(call, "readSkillResource", "read").withOwnership(owner));
      bus.publishBoundary(
          events.toolCompleted(call, "readSkillResource", 1, body).withOwnership(owner));
      responses.add(
          new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
              call, "readSkillResource", body));
    }
    dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState legacy;
    try (var input =
        getClass().getResourceAsStream("/checkpoint/skill-read-stalled-progress.json")) {
      legacy =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .readValue(
                  input,
                  dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState.class);
    }
    service.preserveResults(
        owner,
        List.of(
            org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                .responses(responses)
                .build()),
        legacy);
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    assertEquals(4, service.recentSkillResults(next).size());
    var model = org.mockito.Mockito.mock(org.springframework.ai.chat.model.ChatModel.class);
    org.mockito.Mockito.when(model.getOptions())
        .thenReturn(
            org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build());
    org.mockito.Mockito.when(
            model.stream(
                org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenAnswer(invocation -> {
          assertEquals(0, service.progress(next).continuity().detector().stagnationCount());
          String prompt = invocation.getArgument(0).toString();
          assertTrue(prompt.contains("replansUsed"));
          assertTrue(prompt.contains("restorationUsed"));
          assertTrue(prompt.contains("intermediate findings"));
          return reactor.core.publisher.Flux.error(
              new java.util.concurrent.CancellationException());
        });
    var holder = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.service.ModelHolderService.class);
    org.mockito.Mockito.when(holder.get()).thenReturn("test");
    var llmSettings = new dev.mikoto2000.rei.llm.LlmProperties();
    llmSettings.updateOutputLimit(limits -> limits.setMaxLlmCallsPerRun(1000));
    var client =
        org.springframework.ai.chat.client.ChatClient.builder(model)
            .defaultAdvisors(new RunScopedAdvisor(new ResumeContextAdvisor(service)))
            .build();
    var chat =
        new ChatExecutionService(
            new dev.mikoto2000.rei.llm.FixedLlmChatClientProvider(client),
            holder,
            new dev.mikoto2000.rei.llm.FixedLlmModelProvider(),
            llmSettings,
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Clock.systemDefaultZone(),
            Optional.empty(),
            events,
            bus);
    org.springframework.test.util.ReflectionTestUtils.setField(chat, "checkpoints", service);
    chat.execute(next, "resume", new dev.mikoto2000.rei.core.chat.UserInterventionQueue());
    var repaired = repository.get("A", state().taskId()).progress();
    assertEquals(0, repaired.continuity().detector().stagnationCount());
    assertEquals(8, repaired.continuity().evaluator().restorationReads());
    assertEquals(2, repaired.budget().stagnationReplans());
    var again =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            "again",
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 1000),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
            events,
            e -> {});
    again.restoreProgress(repaired);
    for (int i = 0; i < 4; i++) {
      again.beginIteration();
      again.endIteration();
    }
    for (var response : responses)
      assertFalse(again.reconcileSkillProgress(response.responseData()));
    assertThrows(
        dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.class, again::requestReplan);
  }

  @Test
  void historicalProgressRepairRejectsMissingFailedAndMismatchedToolResults() {
    service.setRawResults(new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root));
    var events = new AgentEventFactory(Clock.systemUTC());
    bus.publishBoundary(
        events.toolStarted("wrong", "readSkillResource", "read").withOwnership(owner));
    bus.publishBoundary(
        events.toolCompleted("wrong", "readSkillResource", 1, "done").withOwnership(owner));
    var wrong =
        org.springframework.ai.chat.messages.ToolResponseMessage.builder()
            .responses(
                List.of(
                    new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                        "wrong", "runCommand", "stdout")))
            .build();
    service.preserveResults(owner, List.of(wrong));
    assertTrue(service.recentSkillResults(owner).isEmpty());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.recentSkillResults(new AgentRunContext(owner.runId(), "different", root, "A")));
  }

  @Test
  void resumeRestoresCompletedAndPendingWorkAfterServiceRestart() {
    var task = new dev.mikoto2000.rei.core.taskstate.TaskState();
    factory.addBean("task", task);
    task.start("review and repair docs");
    task.addCompleted("reviewed introduction");
    task.addPending("repair examples");
    {
      var scope = AgentRunScope.open(owner);
      try (scope) {
        service.saveCurrent("A", "session");
      }
    }
    service.finish(owner, "INTERRUPTED");
    String id = state().taskId();
    service.close();
    service =
        new PersistentCheckpointService(
            repository,
            new CheckpointReconciler(null),
            settings,
            bus,
            factory.getBeanProvider(ConversationInputRouter.class),
            factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
            factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.actionplan.ActionPlan.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.taskstate.TaskState.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.checkpoint.CheckpointStore.class));
    task.reset();
    task.start("unrelated session work");
    task.addCompleted("unrelated result");
    var resumed = service.resume("A", id, AgentRunContext.RequestSource.SHELL);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    {
      var scope = AgentRunScope.open(next);
      try (scope) {
        service.start(next, "resume");
        assertEquals("review and repair docs", task.goal());
        assertEquals(List.of("reviewed introduction"), task.completed());
        assertEquals(List.of("repair examples"), task.pending());
        assertEquals(resumed.runId(), task.ownerRunId());
        String handoff = service.context(resumed.runId());
        assertTrue(handoff.contains("reviewed introduction"));
        assertTrue(handoff.contains("repair examples"));
        var request =
            org.springframework.ai.chat.client.ChatClientRequest.builder()
                .prompt(new org.springframework.ai.chat.prompt.Prompt("resume"))
                .build();
        var taskContext =
            new dev.mikoto2000.rei.core.taskstate.TaskStateAdvisor(task).before(request, null);
        var sent = new ResumeContextAdvisor(service).before(taskContext, null).prompt();
        String user = sent.getUserMessage().getText();
        assertTrue(user.contains("Completed:\n- reviewed introduction"));
        assertTrue(user.contains("Pending:\n- repair examples"));
        assertFalse(user.contains("unrelated"));
        service.saveCurrent("A", "session");
      }
    }
    service.finish(next, "INTERRUPTED");
    var again = service.resume("A", id, AgentRunContext.RequestSource.SHELL);
    var againOwner = new AgentRunContext(again.runId(), "session", root, "A");
    var scope = AgentRunScope.open(againOwner);
    try (scope) {
      service.start(againOwner, "resume again");
      assertEquals(List.of("reviewed introduction"), task.completed());
      assertEquals(List.of("repair examples"), task.pending());
    }
  }

  @Test
  void legacyCheckpointRestoresClaimsAndUnfinishedPlanWithoutInventingVerifiedResults() {
    var task = new dev.mikoto2000.rei.core.taskstate.TaskState();
    factory.addBean("task", task);
    var fields = repository.fields(state());
    fields.remove("taskState");
    fields.put(
        "evidence",
        List.of(
            new PersistentCheckpoint.Evidence(
                "ASSISTANT_CLAIM", "reviewed introduction", null, "run", null)));
    fields.put(
        "plan",
        List.of(
            Map.of(
                "id",
                "one",
                "description",
                "reviewed introduction",
                "status",
                "DONE",
                "order",
                1,
                "failureCount",
                0),
            Map.of(
                "id",
                "two",
                "description",
                "repair examples",
                "status",
                "IN_PROGRESS",
                "order",
                2,
                "failureCount",
                0)));
    fields.put("nextAction", "validate repaired examples");
    repository.save(repository.fields(fields), state().revision(), "legacy-progress");
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    var scope = AgentRunScope.open(next);
    try (scope) {
      service.start(next, "resume");
      assertEquals(List.of("reviewed introduction"), task.completed());
      assertEquals(List.of("repair examples", "validate repaired examples"), task.pending());
      assertTrue(service.context(resumed.runId()).contains("not independently verified"));
      assertTrue(state().evidence().stream().noneMatch(e -> "TOOL_CONFIRMED".equals(e.origin())));
    }
  }

  @Test
  void longHistoricalEvidenceCannotHideSavedCompletionAndNextPendingUnit() {
    var task = new dev.mikoto2000.rei.core.taskstate.TaskState();
    factory.addBean("task", task);
    task.start("review docs");
    task.addCompleted("introduction assessment saved");
    task.addPending("repair the remaining examples");
    var scope = AgentRunScope.open(owner);
    try (scope) {
      service.saveCurrent("A", "session");
    }
    var fields = repository.fields(state());
    fields.put(
        "evidence",
        java.util.stream.IntStream.range(0, 100)
            .mapToObj(i ->
                new PersistentCheckpoint.Evidence(
                    "TOOL_CONFIRMED", "old output ".repeat(100), null, "run", "tool-" + i))
            .toList());
    repository.save(repository.fields(fields), state().revision(), "large-history");
    service.finish(owner, "INTERRUPTED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    String handoff = service.context(resumed.runId());
    assertTrue(handoff.contains("introduction assessment saved"));
    assertTrue(handoff.contains("repair the remaining examples"));
    assertTrue(handoff.length() <= settings.getContextCharacters());
  }

  @Test
  void changedFilesDoNotReplaceTheSavedContinuationWithGenericReplanning() throws Exception {
    Path file = root.resolve("changed.md");
    java.nio.file.Files.writeString(file, "before");
    var fields = repository.fields(state());
    fields.put("files", Map.of(file.toString(), CheckpointReconciler.fingerprint(file)));
    fields.put("nextAction", "repair the remaining examples");
    repository.save(repository.fields(fields), state().revision(), "saved-next");
    service.finish(owner, "INTERRUPTED");
    java.nio.file.Files.writeString(file, "after");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    assertFalse(resumed.reconciliation().changed().isEmpty());
    assertEquals("repair the remaining examples", state().nextAction());
    assertTrue(service.context(resumed.runId()).contains("repair the remaining examples"));
  }

  @Test
  void resumedDispatchUsesCompletedHostReconciliationInsteadOfRequestingAnotherInspection() {
    var prompt = new java.util.concurrent.atomic.AtomicReference<String>();
    factory.addBean(
        "router",
        new ConversationInputRouter(
            queue::add, (context, text, interventions) -> prompt.set(text)));
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    queue.removeFirst().run();
    assertEquals("CONTINUE", resumed.reconciliation().decision());
    assertFalse(prompt.get().contains("まず現在の状態を確認し"));
    assertTrue(prompt.get().contains("ホスト照合は完了"));
    assertTrue(prompt.get().contains("保存された残件"));
    assertFalse(prompt.get().contains("最初に、既存の根拠"));
  }

  @Test
  void resumedHandoffPrioritizesLatestGuidanceWithoutDiscardingSavedInstructions() {
    var events = new AgentEventFactory(Clock.systemUTC());
    String old = "Earlier guidance that filled the prompt. ".repeat(100);
    String latest =
        "Latest correction: preserve verified work and use the new validation evidence.";
    bus.publishBoundary(events.intervention(owner.runId(), "old", old, true).withOwnership(owner));
    bus.publishBoundary(
        events.intervention(owner.runId(), "latest", latest, true).withOwnership(owner));
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    String context = service.context(resumed.runId());
    assertTrue(context.contains(latest));
    assertTrue(context.contains("original request"));
    assertTrue(context.length() <= settings.getContextCharacters());
    assertEquals(List.of(old, latest), state().instructions());
  }

  @Test
  void handoffRestoresConfirmedReadExcerptsPastRepeatedMetadataWithoutChangingProgress()
      throws Exception {
    service.setRawResults(new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root));
    var events = new AgentEventFactory(Clock.systemUTC());
    String body =
        "[{\"path\":\"intro.md\",\"startLine\":1,\"version\":\"v1\",\"content\":[\"Observed evidence for the unfinished review\"],\"error\":null}]";
    java.nio.file.Files.writeString(
        root.resolve("intro.md"), "Observed evidence for the unfinished review");
    bus.publishBoundary(
        events.toolStarted("read-proof", "readMultiFile", "read").withOwnership(owner));
    bus.publishBoundary(
        events.toolCompleted("read-proof", "readMultiFile", 1, body).withOwnership(owner));
    service.preserveResults(
        owner,
        List.of(
            org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                .responses(
                    List.of(
                        new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                            "read-proof", "readMultiFile", body)))
                .build()));
    for (int i = 0; i < 12; i++) {
      String call = "metadata-" + i;
      bus.publishBoundary(events.toolStarted(call, "checkpointShow", "show").withOwnership(owner));
      bus.publishBoundary(
          events
              .toolCompleted(
                  call, "checkpointShow", 1, "{\"metadata\":\"self-referential-checkpoint-body\"}")
              .withOwnership(owner));
    }
    dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState saved;
    try (var input =
        getClass().getResourceAsStream("/checkpoint/skill-read-stalled-progress.json")) {
      saved =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .readValue(
                  input,
                  dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState.class);
    }
    service.preserveResults(owner, List.of(), saved);
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    var next = new AgentRunContext(resumed.runId(), "session", root, "A");
    String context = service.context(resumed.runId());
    assertTrue(context.contains("confirmedReadExcerpts"));
    assertTrue(context.contains("Observed evidence for the unfinished review"));
    assertTrue(context.contains("read-proof"));
    assertTrue(context.contains("partial"));
    assertTrue(context.contains("Unknown operations MUST NOT be replayed"));
    assertTrue(context.length() <= settings.getContextCharacters());
    assertEquals(saved, service.progress(next));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"saved", "failed", "mismatch", "outside", "missing", "binary", "oversized"})
  void handoffRestoresLatestWorkAndGapsInsteadOfTheBeginningOfAnAccumulatedReport(String kind)
      throws Exception {
    service.setRawResults(new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root));
    var events = new AgentEventFactory(Clock.systemUTC());
    Path artifact = root.resolve("review.md");
    String content =
        "Obsolete first review unit\n".repeat(9000)
            + "Confirmed current unit: chapter B\nRemaining gap: chapter C, lines 20-80\n";
    java.nio.file.Files.writeString(artifact, content);
    if (kind.equals("missing")) java.nio.file.Files.delete(artifact);
    if (kind.equals("binary")) java.nio.file.Files.write(artifact, new byte[] {(byte) 0xff});
    if (kind.equals("oversized"))
      java.nio.file.Files.writeString(artifact, "x".repeat(1024 * 1024 + 1));
    String body =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .writeValueAsString(
                List.of(
                    Map.of(
                        "path",
                        kind.equals("outside") ? "../review.md" : "review.md",
                        "success",
                        !kind.equals("failed"))));
    bus.publishBoundary(
        events.toolStarted("write-outcome", "writeMultiFile", "write").withOwnership(owner));
    bus.publishBoundary(
        events.toolCompleted("write-outcome", "writeMultiFile", 1, body).withOwnership(owner));
    service.preserveResults(
        owner,
        List.of(
            org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                .responses(
                    List.of(
                        new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                            "write-outcome",
                            kind.equals("mismatch") ? "readMultiFile" : "writeMultiFile",
                            body)))
                .build()));
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    String context = service.context(resumed.runId());
    if (kind.equals("saved")) {
      assertTrue(context.contains("Remaining gap: chapter C, lines 20-80"));
      assertTrue(context.contains("Confirmed current unit: chapter B"));
      assertTrue(context.contains("\"endLine\":9002"));
      assertTrue(context.contains("\"startLine\":"));
      assertTrue(
          context.contains("\"version\":\"" + dev.mikoto2000.rei.review.ReviewTools.hash(content)));
      assertTrue(context.contains("write-outcome"));
    } else {
      assertTrue(
          context.contains(
              "recentWorkArtifacts (current tails; saved claims are not proof of review completion): []"));
      assertFalse(context.contains("Remaining gap: chapter C"));
    }
    assertTrue(context.length() <= settings.getContextCharacters());
    assertEquals("RUNNING", service.get("A", state().taskId()).status());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"mismatch", "failed", "outside", "malformed", "oversized", "missing"})
  void handoffOmitsUnverifiedFailedOutOfScopeAndOversizedReadBodies(String kind) throws Exception {
    service.setRawResults(new dev.mikoto2000.rei.core.contextbudget.RawToolResultStore(root));
    var events = new AgentEventFactory(Clock.systemUTC());
    String body =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .writeValueAsString(
                List.of(
                    Map.of(
                        "path",
                        kind.equals("outside") ? "../outside.md" : "intro.md",
                        "version",
                        "v1",
                        "startLine",
                        1,
                        "content",
                        List.of(
                            kind.equals("oversized") ? "x".repeat(66000) : "unverified payload"))));
    if (kind.equals("malformed")) body = "{";
    bus.publishBoundary(
        events.toolStarted("read-proof", "readMultiFile", "read").withOwnership(owner));
    if (kind.equals("failed"))
      bus.publishBoundary(
          events
              .toolFailed(
                  "read-proof",
                  "readMultiFile",
                  new dev.mikoto2000.rei.event.ErrorInformation("EXPECTED", "read failed", null))
              .withOwnership(owner));
    else
      bus.publishBoundary(
          events.toolCompleted("read-proof", "readMultiFile", 1, body).withOwnership(owner));
    if (!kind.equals("missing"))
      service.preserveResults(
          owner,
          List.of(
              org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                  .responses(
                      List.of(
                          new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                              "read-proof",
                              kind.equals("mismatch") ? "runCommand" : "readMultiFile",
                              body)))
                  .build()));
    service.finish(owner, "FAILED");
    var resumed = service.resume("A", state().taskId(), AgentRunContext.RequestSource.SHELL);
    String context = service.context(resumed.runId());
    assertTrue(context.contains("confirmedReadExcerpts: []"));
    assertTrue(context.length() <= settings.getContextCharacters());
  }
}
