package dev.mikoto2000.rei.application.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.mikoto2000.rei.application.project.ProjectQueryService;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.application.session.SessionMetadata;
import dev.mikoto2000.rei.context.TaskProgressStore;
import dev.mikoto2000.rei.conversation.ConversationAdmissionStore;
import dev.mikoto2000.rei.conversation.FileSessionRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ErrorInformation;
import dev.mikoto2000.rei.event.ExecutionProgressPayload;
import dev.mikoto2000.rei.event.RunDiagnosticEvents;
import dev.mikoto2000.rei.event.SqliteProjectAgentEventStore;
import dev.mikoto2000.rei.rundiagnostics.RunDiagnosticsController;
import dev.mikoto2000.rei.rundiagnostics.RunDiagnosticsService;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.timing.TimingRecorder.Category;
import dev.mikoto2000.rei.timing.TimingRecorder.Status;
import dev.mikoto2000.rei.timing.TimingRecorder.Summary;
import dev.mikoto2000.rei.timing.TimingStore;
import dev.mikoto2000.rei.web.ApiExceptionHandler;
import dev.mikoto2000.rei.web.ApiKeyProperties;
import dev.mikoto2000.rei.web.SecurityConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.sqlite.SQLiteDataSource;

@Tag("integration")
class RunDiagnosticsTest {
  private static final Instant START = Instant.parse("2026-10-06T12:00:00Z");
  private static final String SECRET = "DIAGNOSTIC_FIXTURE_SECRET";
  private static final String ROUTE = "/api/v1/run-diagnostics";

  @TempDir Path directory;
  private final TestClock wall = new TestClock();
  private final AtomicLong tick = new AtomicLong();
  private final AgentEventFactory factory = new AgentEventFactory(wall);
  private final TaskProgressStore progress = new TaskProgressStore();
  private ProjectRegistry projects;
  private String project;
  private String otherProject;
  private RunRegistry registry;
  private TimingStore timing;
  private SqliteProjectAgentEventStore events;
  private RunDiagnosticsService diagnostics;

  @BeforeEach
  void setup() throws Exception {
    try (var migration = new StorageMigrationCoordinator(directory)) {
      migration.prepare();
    }
    projects = new ProjectRegistry(directory.resolve("projects.json"));
    project = projects.resolve(Files.createDirectory(directory.resolve("project"))).id();
    otherProject = projects.resolve(Files.createDirectory(directory.resolve("other"))).id();
    registry = new RunRegistry(wall);
    timing = timing(100);
    events = new SqliteProjectAgentEventStore(directory);
    diagnostics = new RunDiagnosticsService(registry, events, timing, progress, wall);
  }

  @Test
  void diagnosticSnapshotsOwnImmutableCopiesOfTheirCollections() {
    var run = new RunDiagnosticState(project, "session", "run", RunStatus.RUNNING, START, null);
    var event =
        new RunDiagnosticEvents.Event(
            "run", AgentEventType.LLM_REQUEST_STARTED, 1, START, "request", null);
    var phase = new RunDiagnosticsService.Phase(event.type().name(), START);
    var category = new RunDiagnosticsService.TimingCategory(Category.LLM, 1, 15);

    var runs = new ArrayList<>(List.of(run));
    var recent = new ArrayList<>(List.of(event));
    var phases = new ArrayList<>(List.of(phase));
    var categories = new ArrayList<>(List.of(category));
    var listed = new RunDiagnosticsService.Listing(project, "session", runs, false);
    var recorded = new RunDiagnosticEvents(null, null, null, recent, false);
    var measured =
        new RunDiagnosticsService.Timing(
            15, false, new Summary(15, 15, Map.of(Category.LLM, 15L), 0, 0, 0), categories);
    var detail =
        new RunDiagnosticsService.Detail(
            project,
            "session",
            "run",
            RunDiagnosticsService.Availability.AVAILABLE,
            START,
            run,
            RunDiagnosticsService.StateSource.LEDGER,
            null,
            null,
            phases,
            false,
            false,
            new RunDiagnosticsService.Activity(1, 0, 0, true),
            null,
            RunDiagnosticsService.TimingAvailability.RECORDED,
            measured,
            null);

    runs.clear();
    recent.clear();
    phases.clear();
    categories.clear();
    assertThat(listed.runs()).containsExactly(run);
    assertThat(recorded.recent()).containsExactly(event);
    assertThat(detail.phases()).containsExactly(phase);
    assertThat(measured.categories()).containsExactly(category);
    assertThatThrownBy(() -> listed.runs().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> recorded.recent().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> detail.phases().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> measured.categories().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void distinguishesEveryLedgerStateAndReportsSilenceWithoutInferringFailure() {
    for (var state : RunStatus.values()) {
      var run = owner(state.name(), "session", project);
      registry.register(run);
      if (state != RunStatus.QUEUED)
        assertThat(registry.transition(run.runId(), RunStatus.RUNNING, null)).isTrue();
      if (state != RunStatus.QUEUED && state != RunStatus.RUNNING)
        assertThat(registry.transition(run.runId(), state, new RunFailure(SECRET, SECRET)))
            .isTrue();
    }
    wall.now = START.plus(Duration.ofMinutes(19));
    assertThat(diagnostics.list(project, "session").runs())
        .extracting(RunDiagnosticState::status)
        .containsExactlyInAnyOrder(RunStatus.values());
    for (var status : RunStatus.values()) {
      var detail = diagnostics.detail(project, "session", status.name());
      assertThat(detail.run().status()).isEqualTo(status);
      assertThat(detail.lastProgress()).isNull();
      assertThat(detail.phases()).isEmpty();
      assertThat(detail.timingAvailability())
          .isEqualTo(RunDiagnosticsService.TimingAvailability.MISSING);
    }
    assertThat(diagnostics.detail(project, "session", "RUNNING").wallElapsedMillis())
        .isEqualTo(1_140_000);
    assertThat(diagnostics.detail(project, "session", "QUEUED").wallElapsedMillis()).isNull();
    assertThat(diagnostics.detail(project, "session", "FAILED").failureCode()).isEqualTo("unknown");
  }

  @Test
  void correlatesParallelEventsInSequenceOrderAndReportsBoundedHistory() {
    var run = running("work", "session", project);
    put(run, factory.runStarted("work", SECRET, null));
    put(run, factory.llmRequestStarted("work", "a", SECRET));
    put(run, factory.llmRequestStarted("work", "b", SECRET));
    put(run, factory.llmRequestStarted("work", "finished", SECRET));
    put(run, factory.llmResponseCompleted("work", "finished", 5));
    wall.now = START.plusSeconds(10);
    put(run, factory.toolStarted("tool", SECRET, SECRET));
    put(run, factory.messageCompleted("message", "assistant", SECRET));
    wall.now = START.plusSeconds(3);
    put(run, factory.llmResponseFirstToken("work", "b", 3));
    put(run, factory.messageDelta("message", SECRET));
    put(run, factory.toolCompleted("unknown-tool", SECRET, 0, SECRET));
    put(run, factory.toolCompleted("unknown-tool", SECRET, 0, SECRET));
    put(
        run,
        factory.executionProgress(
            AgentEventType.PROGRESS_DETECTED,
            "work",
            new ExecutionProgressPayload(null, 0, 0, 0, 0, SECRET, java.util.Map.of())));
    progress.record("work", SECRET, "ACTIVE", List.of(SECRET), List.of("pending " + SECRET));
    var detail = diagnostics.detail(project, "session", "work");
    assertThat(detail.run().status()).isEqualTo(RunStatus.RUNNING);
    assertThat(detail.lastProgress().at()).isEqualTo(START.plusSeconds(3));
    assertThat(detail.lastProgress().type()).isEqualTo(AgentEventType.PROGRESS_DETECTED.name());
    assertThat(detail.activity()).isEqualTo(new RunDiagnosticsService.Activity(1, 1, 1, true));
    assertThat(detail.tasks()).isEqualTo(new RunDiagnosticsService.TaskCounts(1, 1));
    assertThat(detail.phases())
        .noneMatch(phase -> phase.type().equals(AgentEventType.MESSAGE_DELTA.name()));
    assertThat(detail.toString()).doesNotContain(SECRET);
    for (int i = 0; i <= 200; i++) put(run, factory.llmRequestStarted("work", "wait-" + i, SECRET));
    var truncated = diagnostics.detail(project, "session", "work");
    assertThat(truncated.phasesTruncated()).isTrue();
    assertThat(truncated.phases()).hasSize(200);
    assertThat(truncated.lastProgress()).isEqualTo(detail.lastProgress());
    assertThat(truncated.activity()).isEqualTo(new RunDiagnosticsService.Activity(0, 0, 0, true));
  }

  @Test
  void duplicatedStartsDoNotRollBackObservedResponsesOrReopenEndedActivity() {
    var run = running("work", "session", project);
    put(run, factory.runStarted("work", SECRET, null));
    put(run, factory.llmRequestStarted("work", "receiving", SECRET));
    put(run, factory.llmResponseFirstToken("work", "receiving", 1));
    put(run, factory.llmRequestStarted("work", "receiving", SECRET));
    put(run, factory.llmRequestStarted("work", "ended", SECRET));
    put(run, factory.llmResponseCompleted("work", "ended", 1));
    put(run, factory.llmRequestStarted("work", "ended", SECRET));
    put(run, factory.llmResponseFirstToken("work", "ended", 2));
    put(run, factory.toolStarted("tool", SECRET, SECRET));
    put(run, factory.toolCompleted("tool", SECRET, 1, SECRET));
    put(run, factory.toolStarted("tool", SECRET, SECRET));
    put(run, factory.toolStarted("", SECRET, SECRET));
    assertThat(diagnostics.detail(project, "session", "work").activity())
        .isEqualTo(new RunDiagnosticsService.Activity(0, 1, 0, true));
  }

  @Test
  void preservesMonotonicTimingAndDistinguishesExpiryEvictionAndRestart() {
    running("work", "session", project);
    timing.beginRun("work", project, "session");
    begin("a", Category.LLM, 10);
    begin("b", Category.LLM, 30);
    end("a", 40);
    begin("tool", Category.TOOL, 50);
    begin("search", Category.SEARCH, 55);
    end("b", 60);
    end("search", 65);
    end("tool", 90);
    tick.set(100_000_000);
    timing.finishRun("work", Status.SUCCESS);
    wall.now = START.minusSeconds(5);
    var measured = diagnostics.detail(project, "session", "work").timing();
    assertThat(measured.elapsedNanos()).isEqualTo(100_000_000);
    assertThat(measured.summary().workNanos()).isEqualTo(110_000_000);
    assertThat(measured.summary().occupiedNanos()).isEqualTo(80_000_000);
    assertThat(measured.summary().overlapNanos()).isEqualTo(25_000_000);
    assertThat(measured.summary().crossCategoryOverlapNanos()).isEqualTo(15_000_000);
    assertThat(measured.summary().unmeasuredNanos()).isEqualTo(20_000_000);
    assertThat(measured.categories())
        .contains(new RunDiagnosticsService.TimingCategory(Category.LLM, 2, 50_000_000));
    assertThat(measured.incomplete()).isFalse();

    tick.set(Duration.ofSeconds(1).toNanos());
    assertThat(diagnostics.detail(project, "session", "work").timingAvailability())
        .isEqualTo(RunDiagnosticsService.TimingAvailability.EXPIRED);
    // A second diagnostic GET still reads the expired entry. It does not run TimingStore cleanup.
    assertThat(diagnostics.detail(project, "session", "work").timingAvailability())
        .isEqualTo(RunDiagnosticsService.TimingAvailability.EXPIRED);

    var restarted = timing(1);
    var other = new RunDiagnosticsService(registry, events, restarted, progress, wall);
    assertThat(other.detail(project, "session", "work").timingAvailability())
        .isEqualTo(RunDiagnosticsService.TimingAvailability.MISSING);
    assertThat(other.detail(project, "session", "work").wallElapsedMillis()).isNull();
    restarted.beginRun("work", project, "session");
    restarted.beginRun("new", project, "session");
    assertThat(other.detail(project, "session", "work").timingAvailability())
        .isEqualTo(RunDiagnosticsService.TimingAvailability.MISSING);
  }

  @Test
  void obtainsBoundedTerminalFallbackAndExpiresAtTheRetentionBoundary() {
    var old = owner("legacy", "session", project);
    put(old, factory.runStarted("legacy", SECRET, null));
    wall.now = START.plusSeconds(2);
    put(old, factory.runFailed("legacy", new ErrorInformation(SECRET, SECRET, "cancelled")));
    var failed = owner("failed", "session", project);
    put(failed, factory.runFailed("failed", new ErrorInformation(SECRET, SECRET, "run_timeout")));
    var reopened = owner("reopened", "session", project);
    put(reopened, factory.runCompleted("reopened", 1));
    put(reopened, factory.runStarted("reopened", SECRET, null));
    var recorded = running("recorded", "session", project);
    registry.transition(recorded.runId(), RunStatus.COMPLETED, null);
    assertThat(diagnostics.list(project, "session").runs())
        .extracting(RunDiagnosticState::runId)
        .containsExactlyInAnyOrder("legacy", "failed", "recorded");
    var detail = diagnostics.detail(project, "session", "legacy");
    assertThat(detail.run().status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(detail.run().startedAt()).isEqualTo(START);
    assertThat(detail.stateSource()).isEqualTo(RunDiagnosticsService.StateSource.TERMINAL_EVENT);
    assertThat(diagnostics.detail(project, "session", "failed").failureCode())
        .isEqualTo("run_timeout");
    assertThatThrownBy(() -> diagnostics.detail(project, "session", "reopened"))
        .isInstanceOf(RunNotFoundException.class);
    wall.now = START.plusSeconds(2).plus(RunRegistry.RETENTION).minusNanos(1);
    assertThat(diagnostics.list(project, "session").runs()).hasSize(3);
    wall.now = wall.now.plusNanos(1);
    assertThat(diagnostics.list(project, "session").runs()).isEmpty();
    assertThat(diagnostics.detail(project, "session", "legacy").availability())
        .isEqualTo(RunDiagnosticsService.Availability.EXPIRED);
    assertThat(diagnostics.detail(project, "session", "recorded").availability())
        .isEqualTo(RunDiagnosticsService.Availability.EXPIRED);
    assertThat(registry.get("recorded").status()).isEqualTo(RunStatus.COMPLETED);
  }

  @Test
  void terminalFallbackRecognizesRecordedUnknownOutcomeWithoutALedger() {
    var uncertain = owner("uncertain", "session", project);
    put(uncertain, factory.runStarted("uncertain", SECRET, null));
    put(
        uncertain,
        factory.runFailed("uncertain", new ErrorInformation("UnknownOutcome", SECRET, null)));
    assertThat(diagnostics.list(project, "session").runs())
        .singleElement()
        .extracting(RunDiagnosticState::status)
        .isEqualTo(RunStatus.UNKNOWN);
    var detail = diagnostics.detail(project, "session", "uncertain");
    assertThat(detail.stateSource()).isEqualTo(RunDiagnosticsService.StateSource.TERMINAL_EVENT);
    assertThat(detail.run().status()).isEqualTo(RunStatus.UNKNOWN);
    assertThat(detail.failureCode()).isNull();
    assertThat(detail.phases())
        .extracting(RunDiagnosticsService.Phase::type)
        .containsExactly("RUN_OUTCOME_UNKNOWN", "AGENT_RUN_STARTED");
    assertThat(detail.toString()).doesNotContain(SECRET);
  }

  @Test
  void denseRetentionBoundaryKeepsNanosecondNewerEntriesFromBothLedgers() {
    var expired = START.plusNanos(100);
    var retained = expired.plusNanos(1);
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("run-registry.db"));
    var admissionSource = new SQLiteDataSource();
    admissionSource.setUrl("jdbc:sqlite:" + directory.resolve("storage.db"));
    try (var durable = new RunRegistry(wall, source);
        var admissions = new ConversationAdmissionStore(directory, wall)) {
      durable.register(owner("z-registry", "session", project));
      durable.transition("z-registry", RunStatus.RUNNING, null);
      wall.now = retained;
      durable.transition("z-registry", RunStatus.COMPLETED, null);
      var admitted = owner("z-admission", "session", project);
      admissions.accept(session("session", project), admitted, null, null);
      admissions.transition(admitted.runId(), RunStatus.RUNNING);
      admissions.transition(admitted.runId(), RunStatus.COMPLETED);
      durable.setAdmissions(admissions);
      // Dense synthetic rows use the serialized shapes of the two real fixture entries.
      JdbcClient.create(source)
          .sql(
              """
              WITH RECURSIVE ids(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM ids WHERE n<105)
              INSERT INTO rei_run_registry(run_id,snapshot)
              SELECT printf('a-registry-%03d',n),
                json_set(snapshot,'$.runId',printf('a-registry-%03d',n),'$.completedAt',json(:boundary))
              FROM ids, rei_run_registry WHERE run_id='z-registry'
              """)
          .param("boundary", expired.getEpochSecond() + ".000000100")
          .update();
      JdbcClient.create(admissionSource)
          .sql(
              """
              WITH RECURSIVE ids(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM ids WHERE n<105)
              INSERT INTO conversation_admissions(
                run_id,project_id,session_id,context,status,active,owner_instance,owner_pid,
                owner_start,accepted,started,completed)
              SELECT printf('a-admission-%03d',n),project_id,session_id,
                     json_set(context,'$.runId',printf('a-admission-%03d',n)),status,0,owner_instance,
                owner_pid,owner_start,accepted,started,:boundary
              FROM ids, conversation_admissions WHERE run_id='z-admission'
              """)
          .param("boundary", expired.toString())
          .update();
      wall.now = expired.plus(RunRegistry.RETENTION);
      var service = new RunDiagnosticsService(durable, events, timing, progress, wall);
      var list = service.list(project, "session");
      assertThat(list.truncated()).isFalse();
      assertThat(list.runs())
          .extracting(RunDiagnosticState::runId)
          .containsExactly("z-admission", "z-registry");
      assertThat(service.detail(project, "session", "a-admission-001").availability())
          .isEqualTo(RunDiagnosticsService.Availability.EXPIRED);
      assertThat(service.detail(project, "session", "a-registry-001").availability())
          .isEqualTo(RunDiagnosticsService.Availability.EXPIRED);
    }
  }

  @Test
  void fallbackLimitDoesNotCountEventsWhoseAuthoritativeLedgerHasExpired() {
    for (int i = 0; i < 105; i++) {
      var id = "expired-" + i;
      var run = running(id, "session", project);
      registry.transition(id, RunStatus.COMPLETED, null);
    }
    wall.now = START.plusNanos(1);
    put(owner("retained", "session", project), factory.runCompleted("retained", 1));
    wall.now = START.plusNanos(2);
    for (int i = 0; i < 105; i++) {
      var id = "expired-" + i;
      put(owner(id, "session", project), factory.runCompleted(id, 1));
    }
    wall.now = START.plus(RunRegistry.RETENTION);
    var list = diagnostics.list(project, "session");
    assertThat(list.truncated()).isFalse();
    assertThat(list.runs()).extracting(RunDiagnosticState::runId).containsExactly("retained");
  }

  @Test
  void admissionsTakePrecedenceWithoutUpdatingThePersistentMirror() {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("run-registry.db"));
    var jdbc = JdbcClient.create(source);
    try (var durable = new RunRegistry(wall, source);
        var admissions = new ConversationAdmissionStore(directory, wall)) {
      durable.setAdmissions(admissions);
      var run = owner("admitted", "session", project);
      durable.register(run);
      admissions.accept(session("session", project), run, null, null);
      durable.transition(run.runId(), RunStatus.RUNNING, null);
      var before = jdbc.sql("SELECT snapshot FROM rei_run_registry").query(String.class).single();
      admissions.transition(run.runId(), RunStatus.COMPLETED);
      var service = new RunDiagnosticsService(durable, events, timing, progress, wall);
      for (int i = 0; i < 2; i++) {
        assertThat(service.list(project, "session").runs())
            .extracting(RunDiagnosticState::status)
            .containsExactly(RunStatus.COMPLETED);
        assertThat(service.detail(project, "session", run.runId()).run().status())
            .isEqualTo(RunStatus.COMPLETED);
      }
      assertThat(jdbc.sql("SELECT snapshot FROM rei_run_registry").query(String.class).single())
          .isEqualTo(before);
      assertThat(events.lastSequence(project)).isZero();
    }
  }

  @Test
  void authenticatesBothGetsAndIsolatesProjectSessionAndSessionlessRuns() {
    var run = running("same", "session", project);
    put(run, factory.messageCompleted("message", "assistant", SECRET));
    put(run, factory.toolStarted("tool", SECRET, SECRET));
    put(run, factory.toolCompleted("tool", SECRET, 1, SECRET));
    put(run, factory.runFailed("same", new ErrorInformation(SECRET, SECRET, SECRET)));
    registry.transition(run.runId(), RunStatus.FAILED, new RunFailure(SECRET, SECRET));
    put(owner("same", "another", project), factory.runCompleted("same", 1));
    put(owner("same", "foreign", otherProject), factory.runCompleted("same", 1));
    running("background", "", project);
    var sessions = new FileSessionRepository(directory.resolve("sessions.json"));
    sessions.accept(session("session", project), () -> {});
    sessions.accept(session("another", project), () -> {});
    sessions.accept(session("foreign", otherProject), () -> {});
    long sequence = events.lastSequence(project);
    new WebApplicationContextRunner()
        .withPropertyValues("rei.web.enabled=true", "rei.api-key=" + SECRET)
        .withBean(ProjectQueryService.class, () -> new ProjectQueryService(projects))
        .withBean(SessionLifecycle.class, () -> new SessionLifecycle(sessions, wall))
        .withBean(RunRegistry.class, () -> registry)
        .withBean(SqliteProjectAgentEventStore.class, () -> events)
        .withBean(TimingStore.class, () -> timing)
        .withBean(TaskProgressStore.class, () -> progress)
        .withBean(Clock.class, () -> wall)
        .withConfiguration(
            org.springframework.boot.autoconfigure.AutoConfigurations.of(
                JacksonAutoConfiguration.class, WebMvcAutoConfiguration.class))
        .withUserConfiguration(WebConfig.class)
        .run(context -> {
          var mvc =
              MockMvcBuilders.webAppContextSetup(context)
                  .addFilters(
                      context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class))
                  .build();
          mvc.perform(get(ROUTE).param("projectId", project)).andExpect(status().isUnauthorized());
          mvc.perform(get(ROUTE + "/detail").param("projectId", project).param("runId", "same"))
              .andExpect(status().isUnauthorized());
          mvc.perform(
                  post(ROUTE)
                      .param("projectId", project)
                      .header("Authorization", "Bearer " + SECRET))
              .andExpect(status().isMethodNotAllowed());
          var list =
              mvc.perform(
                      get(ROUTE)
                          .param("projectId", project)
                          .header("Authorization", "Bearer " + SECRET))
                  .andExpect(status().isOk())
                  .andExpect(header().string("Cache-Control", "no-store"))
                  .andExpect(jsonPath("$.runs[0].runId").value("background"))
                  .andReturn()
                  .getResponse()
                  .getContentAsString();
          var response =
              mvc.perform(
                      get(ROUTE + "/detail")
                          .param("projectId", project)
                          .param("sessionId", "session")
                          .param("runId", "same")
                          .header("Authorization", "Bearer " + SECRET))
                  .andExpect(status().isOk())
                  .andExpect(jsonPath("$.run.status").value("FAILED"))
                  .andExpect(jsonPath("$.failureCode").value("unknown"))
                  .andExpect(jsonPath("$.observedAt").value(START.toString()))
                  .andReturn()
                  .getResponse()
                  .getContentAsString();
          assertThat(list).doesNotContain(SECRET, "same");
          assertThat(response).doesNotContain(SECRET);
          for (var scope : List.of(session("another", project), session("foreign", otherProject))) {
            var rejected =
                mvc.perform(
                        get(ROUTE + "/detail")
                            .param("projectId", scope.projectId())
                            .param("sessionId", scope.sessionId())
                            .param("runId", "same")
                            .header("Authorization", "Bearer " + SECRET))
                    .andExpect(status().isNotFound())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            var absent =
                mvc.perform(
                        get(ROUTE + "/detail")
                            .param("projectId", scope.projectId())
                            .param("sessionId", scope.sessionId())
                            .param("runId", "absent")
                            .header("Authorization", "Bearer " + SECRET))
                    .andExpect(status().isNotFound())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(rejected).isEqualTo(absent);
            mvc.perform(
                    get(ROUTE)
                        .param("projectId", scope.projectId())
                        .param("sessionId", scope.sessionId())
                        .header("Authorization", "Bearer " + SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runs.length()").value(0));
          }
          mvc.perform(
                  get(ROUTE)
                      .param("projectId", otherProject)
                      .param("sessionId", "session")
                      .header("Authorization", "Bearer " + SECRET))
              .andExpect(status().isConflict());
        });
    assertThat(events.lastSequence(project)).isEqualTo(sequence);
    assertThat(registry.get("same").status()).isEqualTo(RunStatus.FAILED);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(ApiKeyProperties.class)
  @Import({
    SecurityConfig.class,
    RunDiagnosticsController.class,
    RunDiagnosticsService.class,
    ApiExceptionHandler.class
  })
  static class WebConfig {}

  private SessionMetadata session(String session, String projectId) {
    return new SessionMetadata(session, projectId, SECRET, START, START);
  }

  private AgentRunContext owner(String run, String session, String projectId) {
    return new AgentRunContext(run, session, directory, projectId);
  }

  private AgentRunContext running(String run, String session, String projectId) {
    var owner = owner(run, session, projectId);
    registry.register(owner);
    assertThat(registry.transition(run, RunStatus.RUNNING, null)).isTrue();
    return owner;
  }

  private void put(AgentRunContext run, AgentEvent event) {
    events.append(event.withOwnership(run));
  }

  private TimingStore timing(int runs) {
    return new TimingStore(true, runs, 10, 10, Duration.ofSeconds(1), wall, tick::get);
  }

  private void begin(String span, Category category, long millis) {
    tick.set(millis * 1_000_000);
    assertThat(timing.beginSpan("work", span, null, null, null, category)).isTrue();
  }

  private void end(String span, long millis) {
    tick.set(millis * 1_000_000);
    assertThat(timing.endSpan("work", span, Status.SUCCESS)).isTrue();
  }

  private static final class TestClock extends Clock {
    private Instant now = START;

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(now, zone);
    }
  }
}
