package dev.mikoto2000.rei.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint.Operation;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint.OperationStatus;
import dev.mikoto2000.rei.conversation.FileSessionRepository;
import dev.mikoto2000.rei.core.actionplan.ActionPlan;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.checkpoint.CheckpointStore;
import dev.mikoto2000.rei.core.command.UserInputParser;
import dev.mikoto2000.rei.core.command.UserInputService;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.taskstate.TaskState;
import dev.mikoto2000.rei.core.working.WorkingSet;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ErrorInformation;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.SqliteProjectAgentEventStore;
import dev.mikoto2000.rei.event.ToolEventCallbackDecorator;
import dev.mikoto2000.rei.llm.LlmApiType;
import dev.mikoto2000.rei.llm.LlmAuthentication;
import dev.mikoto2000.rei.llm.LlmCapabilities;
import dev.mikoto2000.rei.llm.LlmProvider;
import dev.mikoto2000.rei.llm.ReasoningReplayMode;
import dev.mikoto2000.rei.llm.ResolvedLlmEndpoint;
import dev.mikoto2000.rei.llm.RunLlmConnection;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import dev.mikoto2000.rei.modeloptions.CurrentChatSelection;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.sqlite.SQLiteDataSource;
import picocli.CommandLine;

@Tag("integration")
class CheckpointEventResumeTest {
  @TempDir Path directory;

  private final AgentEventFactory events = new AgentEventFactory(Clock.systemUTC());
  private final ArrayDeque<Runnable> work = new ArrayDeque<>();
  private final AtomicInteger nextEffects = new AtomicInteger();
  private boolean allowNextEffect;
  private Path projectRoot;
  private Path data;
  private ProjectService projects;
  private SessionLifecycle sessions;
  private SqliteProjectAgentEventStore store;
  private StorageObjectRegistry registry;
  private PersistentCheckpointRepository repo;
  private InMemoryAgentEventBus bus;
  private AgentRunContext original;

  @BeforeEach
  void setup() throws Exception {
    projectRoot = Files.createDirectory(directory.resolve("project"));
    data = Files.createDirectory(directory.resolve("storage"));
    try (var migration = new StorageMigrationCoordinator(data)) {
      migration.prepare();
    }
    store = new SqliteProjectAgentEventStore(data);
    registry = new StorageObjectRegistry(data);
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("checkpoint.db"));
    repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    repo.setStorageObjectRegistry(registry);
    var sessionFile = new FileSessionRepository(directory.resolve("sessions.json"));
    projects =
        new ProjectService(
            projectRoot, new ProjectRegistry(directory.resolve("projects.json")), sessionFile);
    sessions = new SessionLifecycle(sessionFile, Clock.systemUTC());
    try (var scope = projects.newClient().open()) {
      var project = projects.currentContext();
      original =
          new AgentRunContext(
              "original",
              sessions.create(project, "fixture").sessionId(),
              project.root(),
              project.id());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shellRecoversAfterCheckpointFailureFollowingDurableCompletion(boolean leaveStarted)
      throws Exception {
    var priorCalls = new AtomicInteger();
    String task;
    try (var service = service()) {
      service.start(original, "original work");
      task = service.activeParentTask(original);
      service.preserveResults(original, List.of(), fixtureProgress(null));
      String filter = leaveStarted ? "" : " AND NEW.event NOT LIKE 'terminal:%'";
      checkpointSql(
          "CREATE TRIGGER fail_result BEFORE INSERT ON checkpoint_revisions"
              + " WHEN NEW.revision=4"
              + filter
              + " BEGIN SELECT RAISE(ABORT,'fixture result failure'); END");
      try (var owner = AgentRunScope.open(original)) {
        assertThatThrownBy(() -> call("runCommand", "same-call", priorCalls))
            .isInstanceOf(RuntimeException.class);
      }
      assertThat(priorCalls).hasValue(1);
      if (leaveStarted) {
        assertThatThrownBy(() -> service.finish(original, "INTERRUPTED"))
            .isInstanceOf(RuntimeException.class);
      } else service.finish(original, "INTERRUPTED");
      checkpointSql("DROP TRIGGER fail_result");
    }
    var terminal =
        store.recent(original.projectId(), 20).stream()
            .filter(e -> e.type() == AgentEventType.TOOL_COMPLETED)
            .findFirst()
            .orElseThrow();
    var raw = repo.get(original.projectId(), task);
    assertThat(raw.operations().getFirst().status())
        .isEqualTo(leaveStarted ? OperationStatus.STARTED : OperationStatus.UNKNOWN);
    String reference = "event:" + original.projectId() + ":" + terminal.id();
    int pins = registry.references(reference).size();
    allowNextEffect = true;
    try (var service = service();
        var scope = projects.newClient().open()) {
      var first = shell(service, "/resume show " + task, 0);
      var again = shell(service, "/resume show " + task, 0);
      assertThat(first).contains("SUCCEEDED", "decision=CONTINUE", terminal.id());
      assertThat(again).isEqualTo(first);
      assertThat(repo.get(original.projectId(), task)).isEqualTo(raw);
      assertThat(registry.references(reference)).hasSize(pins);
      shell(service, "/resume " + task, 0);
      var resumed = repo.get(original.projectId(), task);
      assertThat(resumed.reconciliation().decision()).isEqualTo("CONTINUE");
      assertThat(resumed.operations())
          .containsExactly(
              new Operation(
                  "same-call",
                  "runCommand",
                  OperationStatus.SUCCEEDED,
                  terminal.id(),
                  original.runId()));
      assertThat(resumed.evidence().stream().filter(e -> terminal.id().equals(e.eventId())))
          .singleElement()
          .satisfies(e -> assertThat(e.summary()).isEqualTo("fixture tool result"));
      assertThat(registry.references(reference))
          .anyMatch(pin ->
              pin.kind().equals("CHECKPOINT")
                  && pin.owner()
                      .equals(original.projectId() + ":" + task + ":" + resumed.revision()));
      work.removeFirst().run();
      assertThat(nextEffects).hasValue(1);
      assertThat(priorCalls).hasValue(1);
    }
    try (var service = service();
        var scope = projects.newClient().open()) {
      var state = repo.get(original.projectId(), task);
      assertThat(shell(service, "/resume show " + task, 0))
          .contains(terminal.id(), original.runId());
      assertThat(repo.get(original.projectId(), task)).isEqualTo(state);
    }
  }

  @Test
  void checkpointPayloadProtectionFailureAfterToolCommitRecoversThroughShell() throws Exception {
    var source = new SQLiteDataSource();
    Path protocol = directory.resolve("protocol.db");
    source.setUrl("jdbc:sqlite:" + protocol);
    var payloads = new ModelMessagePayloadStore(source);
    var beans = new StaticListableBeanFactory(Map.of("payloads", payloads));
    repo.configureModelMessagePayloads(beans.getBeanProvider(ModelMessagePayloadStore.class));
    var payloadOwner =
        new ModelMessagePayloadStore.Scope(
            "project:" + original.projectId(),
            original.projectRoot().toString(),
            original.conversationId());
    var payload =
        payloads.saveForContinuation(
            payloadOwner,
            original.runId(),
            "one",
            new org.springframework.ai.chat.messages.UserMessage("synthetic"));
    payloads.publish(
        payloadOwner, payload, ModelMessagePayloadStore.ReferenceKind.RUN, original.runId());
    var history =
        new ModelMessagePayloadStore.History(
            1,
            original.runId(),
            new ModelMessagePayloadStore.Origin("owner", "endpoint"),
            List.of(new ModelMessagePayloadStore.History.Entry("one", payload)));
    var calls = new AtomicInteger();
    String task;
    try (var service = service()) {
      service.start(original, "original work");
      task = service.activeParentTask(original);
      service.preserveResults(
          original,
          List.of(),
          fixtureProgress(
              new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
                  null, null, 0, 0, 0, null, history)));
      String blocked = ModelMessagePayloadStore.checkpointOwner(original.projectId(), task, 4);
      execute(
          protocol,
          "CREATE TRIGGER reject_pin BEFORE INSERT ON model_message_references"
              + " WHEN NEW.owner='"
              + blocked
              + "' BEGIN SELECT RAISE(ABORT,'fixture pin failure'); END");
      try (var owner = AgentRunScope.open(original)) {
        assertThatThrownBy(() -> call("runCommand", "same-call", calls))
            .hasMessage("Model message persistence rejected");
      }
      assertThatThrownBy(() -> service.finish(original, "INTERRUPTED"))
          .hasMessage("Model message persistence rejected");
      assertThat(repo.get(original.projectId(), task).revision()).isEqualTo(3);
      execute(protocol, "DROP TRIGGER reject_pin");
    }
    allowNextEffect = true;
    try (var service = service();
        var scope = projects.newClient().open()) {
      assertThat(shell(service, "/resume show " + task, 0)).contains("decision=CONTINUE");
      shell(service, "/resume " + task, 0);
      work.removeFirst().run();
      assertThat(nextEffects).hasValue(1);
      assertThat(calls).hasValue(1);
    }
  }

  @Test
  void failedResultKeepsItsFailureEvidence() {
    var start = store.append(start());
    var end =
        store.append(
            events
                .toolFailed(
                    "same-call",
                    "runCommand",
                    new ErrorInformation("Fixture", "partial effect", null))
                .withOwnership(original));
    saveUnresolved(start.id());
    allowNextEffect = true;
    try (var service = service();
        var scope = projects.newClient().open()) {
      assertThat(shell(service, "/resume show task", 0)).contains("TOOL_FAILED", "partial effect");
      shell(service, "/resume task", 0);
      var stored = repo.get(original.projectId(), "task");
      assertThat(stored.operations().getFirst())
          .isEqualTo(
              new Operation(
                  "same-call", "runCommand", OperationStatus.FAILED, end.id(), original.runId()));
      work.removeFirst().run();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "missing",
        "project",
        "session",
        "run",
        "call",
        "tool",
        "start",
        "early",
        "duplicate",
        "conflict",
        "restarted",
        "record",
        "index",
        "registry",
        "version",
        "unavailable"
      })
  void ambiguousAndForeignEvidenceKeepTheMutatingToolGate(String problem) throws Exception {
    if (problem.equals("early")) store.append(completion(original, "same-call", "runCommand"));
    var started = store.append(start());
    saveUnresolved(problem.equals("start") ? "absent" : started.id());
    var terminal = completion(original, "same-call", "runCommand");
    switch (problem) {
      case "missing", "early" -> {}
      case "project" ->
          store.append(
              completion(
                  new AgentRunContext(
                      original.runId(),
                      original.conversationId(),
                      projectRoot,
                      UUID.randomUUID().toString()),
                  "same-call",
                  "runCommand"));
      case "session" ->
          store.append(
              completion(
                  new AgentRunContext(
                      original.runId(), "other-session", projectRoot, original.projectId()),
                  "same-call",
                  "runCommand"));
      case "run" ->
          store.append(
              completion(
                  new AgentRunContext(
                      "other-run", original.conversationId(), projectRoot, original.projectId()),
                  "same-call",
                  "runCommand"));
      case "call" -> store.append(completion(original, "other-call", "runCommand"));
      case "tool" -> store.append(completion(original, "same-call", "otherTool"));
      default -> store.append(terminal);
    }
    switch (problem) {
      case "duplicate" -> store.append(completion(original, "same-call", "runCommand"));
      case "conflict" ->
          store.append(
              events
                  .toolFailed(
                      "same-call", "runCommand", new ErrorInformation("Fixture", "conflict", null))
                  .withOwnership(original));
      case "restarted" -> store.append(start());
      case "record" ->
          storageSql("UPDATE agent_events SET record='{' WHERE event_type='TOOL_COMPLETED'");
      case "index" ->
          storageSql(
              "UPDATE agent_events SET event_type='TASK_COMPLETED' WHERE event_type='TOOL_COMPLETED'");
      case "registry" ->
          storageSql("DELETE FROM stored_objects WHERE id LIKE '%:" + terminal.id() + "'");
      case "version" ->
          storageSql(
              "UPDATE agent_events SET record=json_set(record,'$.version',2) WHERE event_type='TOOL_COMPLETED'");
      case "unavailable" ->
          storageSql(
              "UPDATE stored_objects SET status='PURGED' WHERE id LIKE '%:" + terminal.id() + "'");
      default -> {}
    }
    try (var service = service();
        var scope = projects.newClient().open()) {
      assertThat(shell(service, "/resume show task", 0)).contains("decision=CONFIRMATION_REQUIRED");
      shell(service, "/resume task", 0);
      assertThat(repo.get(original.projectId(), "task").operations().getFirst().status())
          .isEqualTo(OperationStatus.UNKNOWN);
      work.removeFirst().run();
      assertThat(nextEffects).hasValue(0);
    }
  }

  @Test
  void duplicateArrivingBetweenEvaluationAndPinningPreventsSubmission() {
    var started = store.append(start());
    store.append(completion(original, "same-call", "runCommand"));
    saveUnresolved(started.id());
    // Insert during normal reconciliation, after the initial event read.
    var registryWithRace = org.mockito.Mockito.spy(registry);
    org.mockito.Mockito.doAnswer(
            call -> {
              store.append(completion(original, "same-call", "runCommand"));
              return call.callRealMethod();
            })
        .when(registryWithRace)
        .protectCheckpoint(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.argThat(proof -> !proof.isEmpty()));
    repo.setStorageObjectRegistry(registryWithRace);
    try (var service = service();
        var scope = projects.newClient().open()) {
      assertThat(shell(service, "/resume show task", 0)).contains("decision=CONTINUE");
      assertThat(shell(service, "/resume task", 2)).contains("Checkpoint tool evidence");
      assertThat(work).isEmpty();
      assertThat(repo.get(original.projectId(), "task").revision()).isOne();
      assertThat(repo.leased(original.projectId(), "task")).isFalse();
    }
  }

  @Test
  void registrationOfAnOlderRunsSameCallDoesNotOverrideIndividualConfirmation() {
    var started = store.append(start());
    var end = store.append(completion(original, "same-call", "runCommand"));
    saveUnresolved(started.id());
    var saved = repo.get(original.projectId(), "task");
    var fields = repo.fields(saved);
    fields.put(
        "operations",
        List.of(
            new Operation("same-call", "runCommand", OperationStatus.FAILED, null, "older-run"),
            saved.operations().getFirst()));
    repo.save(repo.fields(fields), saved.revision(), "individual-outcome");
    allowNextEffect = true;
    try (var service = service();
        var scope = projects.newClient().open()) {
      shell(service, "/resume task", 0);
      assertThat(repo.get(original.projectId(), "task").operations())
          .containsExactly(
              new Operation("same-call", "runCommand", OperationStatus.FAILED, null, "older-run"),
              new Operation(
                  "same-call",
                  "runCommand",
                  OperationStatus.SUCCEEDED,
                  end.id(),
                  original.runId()));
      work.removeFirst().run();
    }
  }

  @Test
  void scanAboveItsRowBudgetIsNotAcceptedAsUniqueEvidence() {
    var started = store.append(start());
    store.append(completion(original, "same-call", "runCommand"));
    var json = dev.mikoto2000.rei.event.EventJsonCodec.mapper();
    new dev.mikoto2000.rei.storage.StorageDatabase(data)
        .transaction(db -> {
          for (int i = 0; i < 4096; i++) {
            var sample = completion(original, "unrelated-" + i, "runCommand");
            var event =
                new AgentEvent(
                    sample.id(),
                    100_000 + i,
                    sample.timestamp(),
                    sample.type(),
                    sample.version(),
                    sample.sessionId(),
                    sample.turnId(),
                    sample.runId(),
                    sample.correlationId(),
                    sample.parentEventId(),
                    sample.payload(),
                    sample.projectId());
            SqliteProjectAgentEventStore.put(
                db, event, json.writeValueAsString(event), true, null, null);
          }
          return null;
        });
    saveUnresolved(started.id());
    try (var service = service();
        var scope = projects.newClient().open()) {
      assertThat(shell(service, "/resume show task", 0)).contains("decision=CONFIRMATION_REQUIRED");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"run-index", "project-index", "body-owner", "ledger-key", "correlation"})
  void aConflictingSecondTerminalCannotDisappearFromReconciliation(String defect) throws Exception {
    var started = store.append(start());
    store.append(completion(original, "same-call", "runCommand"));
    saveUnresolved(started.id());
    if (defect.equals("correlation")) {
      var alternate = completion(original, "other-call", "runCommand");
      store.append(
          new AgentEvent(
              alternate.id(),
              alternate.sequence(),
              alternate.timestamp(),
              alternate.type(),
              alternate.version(),
              alternate.sessionId(),
              alternate.turnId(),
              alternate.runId(),
              "same-call",
              alternate.parentEventId(),
              alternate.payload(),
              alternate.projectId()));
    } else {
      var duplicate = store.append(completion(original, "same-call", "runCommand"));
      if (defect.equals("project-index") || defect.equals("ledger-key")) {
        storageSql(
            "UPDATE agent_events SET project_id='other-project' WHERE id='" + duplicate.id() + "'");
        if (defect.equals("ledger-key"))
          storageSql(
              "UPDATE stored_objects SET scope='other-project',run_id='other-run' WHERE id LIKE '%:"
                  + duplicate.id()
                  + "'");
      } else {
        storageSql("UPDATE agent_events SET run_id='other-run' WHERE id='" + duplicate.id() + "'");
        if (defect.equals("body-owner"))
          storageSql(
              "UPDATE stored_objects SET run_id='other-run' WHERE id LIKE '%:"
                  + duplicate.id()
                  + "'");
      }
    }
    try (var service = service();
        var scope = projects.newClient().open()) {
      assertThat(shell(service, "/resume show task", 0)).contains("decision=CONFIRMATION_REQUIRED");
      shell(service, "/resume task", 0);
      assertThat(repo.get(original.projectId(), "task").operations().getFirst().status())
          .isEqualTo(OperationStatus.UNKNOWN);
      work.removeFirst().run();
      assertThat(nextEffects).hasValue(0);
    }
  }

  @Test
  void normalEventListenerDoesNotLogCheckpointSqlOrTheDatabaseMessage() throws Exception {
    try (var service = service()) {
      service.start(original, "fixture");
      checkpointSql(
          "CREATE TRIGGER reject_event BEFORE INSERT ON checkpoint_revisions WHEN NEW.revision=2"
              + " BEGIN SELECT RAISE(ABORT,'synthetic-private-event-value'); END");
      var logger =
          (ch.qos.logback.classic.Logger)
              org.slf4j.LoggerFactory.getLogger(InMemoryAgentEventBus.class);
      var appender =
          new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
      appender.start();
      logger.addAppender(appender);
      try {
        bus.publish(
            events
                .intervention(original.runId(), "guidance", "synthetic prompt", false)
                .withOwnership(original));
        assertThat(appender.list)
            .singleElement()
            .satisfies(log -> {
              assertThat(log.getFormattedMessage())
                  .contains("USER_INTERVENTION_RECEIVED")
                  .doesNotContain(
                      "synthetic-private-event-value", "checkpoint_revisions", "synthetic prompt");
              var exception = log.getThrowableProxy();
              assertThat(exception.getMessage()).isEqualTo("Checkpoint persistence rejected");
              assertThat(exception.getCause().getMessage()).isEqualTo("SQLite save rejected");
              assertThat(exception.getCause().getCause()).isNull();
              assertThat(exception.getSuppressed()).isEmpty();
            });
        assertThat(repo.get(original.projectId(), service.activeParentTask(original)).revision())
            .isOne();
      } finally {
        logger.detachAppender(appender);
        appender.stop();
      }
    }
  }

  @Test
  void preInterruptedCheckpointCreatesNeitherAnEventKeyNorAReferencePin() {
    var started = store.append(start());
    saveUnresolved(started.id());
    String id = "event:" + original.projectId() + ":" + started.id();
    var pins = registry.references(id);
    var saved = repo.get(original.projectId(), "task");
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> repo.save(saved, saved.revision(), "interrupted"))
          .isInstanceOf(java.util.concurrent.CancellationException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
    assertThat(repo.recordedEvent(original.projectId(), "task", "interrupted")).isFalse();
    assertThat(registry.references(id)).isEqualTo(pins);
  }

  @Test
  void cancelledToolContextCannotWriteAnOperationOrInvokeItsDelegate() {
    var calls = new AtomicInteger();
    var execution =
        new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
            original.runId(),
            new dev.mikoto2000.rei.llm.OutputLimitRunBudget(1, 5),
            new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(projectRoot),
            events,
            new InMemoryAgentEventBus());
    execution.cancel();
    try (var service = service();
        var scope = AgentRunScope.open(original)) {
      service.start(original, "fixture");
      var task = service.activeParentTask(original);
      var context =
          new ToolContext(
              Map.of(
                  "toolCallId",
                  "cancelled",
                  dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY,
                  execution));
      assertThatThrownBy(() -> call("runCommand", calls, context))
          .isInstanceOf(java.util.concurrent.CancellationException.class);
      assertThat(calls).hasValue(0);
      assertThat(repo.get(original.projectId(), task).revision()).isOne();
      assertThat(repo.get(original.projectId(), task).operations()).isEmpty();
    }
  }

  private PersistentCheckpointService service() {
    bus = new InMemoryAgentEventBus();
    bus.subscribePersistence(store);
    var reconciler = new CheckpointReconciler(null);
    reconciler.setEventStore(store);
    var beans = new StaticListableBeanFactory();
    var service =
        new PersistentCheckpointService(
            repo,
            reconciler,
            new CheckpointProperties(),
            bus,
            beans.getBeanProvider(ConversationInputRouter.class),
            beans.getBeanProvider(RunRegistry.class),
            beans.getBeanProvider(RunService.class),
            beans.getBeanProvider(ActionPlan.class),
            beans.getBeanProvider(WorkingSet.class),
            beans.getBeanProvider(TaskState.class),
            beans.getBeanProvider(CheckpointStore.class));
    RunLlmConnection fixture = fixtureConnection();
    CurrentChatSelection chat =
        new CurrentChatSelection() {
          @Override
          public RunLlmConnection captureCurrentChat() {
            return fixture;
          }

          @Override
          public RunLlmConnection captureSavedChat(
              dev.mikoto2000.rei.modeloptions.AcceptedRunOptions saved) {
            return fixture;
          }
        };
    beans.addBean("chat", chat);
    service.setChatConnections(beans.getBeanProvider(CurrentChatSelection.class));
    // The synthetic responder asks for one new mutating tool through the normal boundary.
    beans.addBean(
        "router",
        new ConversationInputRouter(
            work::add,
            (context, prompt, input) -> {
              try (var owner = AgentRunScope.open(context)) {
                if (allowNextEffect) call("fixtureMutatingTool", "next-call", nextEffects);
                else
                  assertThatThrownBy(() -> call("fixtureMutatingTool", "next-call", nextEffects))
                      .hasMessageContaining("Unknown side effect");
              }
            }));
    return service;
  }

  private static RunLlmConnection fixtureConnection() {
    return new RunLlmConnection(
        "fixture",
        true,
        LlmProvider.CHATGPT_PLAN,
        LlmAuthentication.CHATGPT_OAUTH,
        "fixture-account",
        "fixture-registration",
        new ResolvedLlmEndpoint(
            "fixture",
            1,
            LlmApiType.RESPONSES,
            "https://api.openai.com/v1",
            "chat-endpoint:fixture",
            "fixture-model",
            new LlmCapabilities(ReasoningReplayMode.ENCRYPTED, null),
            null,
            null,
            Duration.ofSeconds(1)),
        Map.of(),
        Map.of());
  }

  private static dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState
      fixtureProgress(
          dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState base) {
    return new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
        base == null ? null : base.information(),
        base == null ? null : base.budget(),
        base == null ? 0 : base.acquisitionOnlyIterations(),
        base == null ? 0 : base.unknownIterations(),
        base == null ? 0 : base.unknownReplanNotices(),
        base == null ? null : base.continuity(),
        base == null ? null : base.protocolHistory(),
        fixtureConnection());
  }

  private AgentEvent start() {
    return events.toolStarted("same-call", "runCommand", "fixture input").withOwnership(original);
  }

  private AgentEvent completion(AgentRunContext owner, String call, String tool) {
    return events.toolCompleted(call, tool, 1, "fixture tool result").withOwnership(owner);
  }

  private void saveUnresolved(String start) {
    var initial =
        PersistentCheckpoint.initial(
            "task",
            original.projectId(),
            original.conversationId(),
            original.runId(),
            original.projectRoot(),
            "fixture request");
    var fields = repo.fields(initial);
    fields.put("status", "INTERRUPTED");
    fields.put("progress", fixtureProgress(null));
    fields.put(
        "operations",
        List.of(
            new Operation(
                "same-call", "runCommand", OperationStatus.UNKNOWN, start, original.runId())));
    repo.save(repo.fields(fields), 0, "fixture");
  }

  private void call(String tool, String call, AtomicInteger calls) {
    call(tool, calls, new ToolContext(Map.of("toolCallId", call)));
  }

  private void call(String tool, AtomicInteger calls, ToolContext context) {
    var delegate =
        new ToolCallback() {
          @Override
          public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder()
                .name(tool)
                .description("fixture")
                .inputSchema("{}")
                .build();
          }

          @Override
          public String call(String input) {
            calls.incrementAndGet();
            return "fixture tool result";
          }
        };
    new ToolEventCallbackDecorator(delegate, events, bus).call("{}", context);
  }

  @CommandLine.Command
  static class ShellEntry {}

  private String shell(PersistentCheckpointService service, String line, int status) {
    var text = new StringWriter();
    var writer = new PrintWriter(text, true);
    var command = new CommandLine(new ShellEntry());
    command.addSubcommand("resume", new ResumeCommand(service, projects));
    command.setOut(writer);
    command.setErr(writer);
    var parsed = new UserInputService(new UserInputParser()).interpret(line);
    assertThat(command.execute(parsed.arguments())).as("%s", text).isEqualTo(status);
    return text.toString();
  }

  private void checkpointSql(String sql) throws Exception {
    execute(directory.resolve("checkpoint.db"), sql);
  }

  private void storageSql(String sql) throws Exception {
    execute(data.resolve("storage.db"), sql);
  }

  private static void execute(Path file, String sql) throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
        var statement = db.createStatement()) {
      statement.execute(sql);
    }
  }
}
