package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.EscCancellationMonitor;
import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.command.UserInputParser;
import dev.mikoto2000.rei.core.command.UserInputService;
import dev.mikoto2000.rei.core.policy.ActionCapability;
import dev.mikoto2000.rei.core.policy.ToolApprovalRepository;
import dev.mikoto2000.rei.core.policy.ToolPermissionGuard;
import dev.mikoto2000.rei.core.policy.ToolPermissionPolicy;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.project.ProjectClient;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.modeloptions.LocalDelegationModels;
import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.SubAgentCommand;
import dev.mikoto2000.rei.subagent.SubAgentDefinitionLoader;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.SubAgentRegistry;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import dev.mikoto2000.rei.subagent.TeamCommand;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.ui.shell.CancelCommand;
import dev.mikoto2000.rei.ui.shell.RootCommand;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.sqlite.SQLiteDataSource;
import picocli.CommandLine;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
@Timeout(20)
class TeamShellIntegrationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TASK = "/team run fixture --task \"Review Fixture.java\"";
  private static final String PROJECT = "00000000-0000-4000-8000-000000000711";
  private static final String SESSION = "fixture-session";
  private static final String TOOL = "readMultiFile";
  private static final String INPUT = "{\"files\":[{\"path\":\"Fixture.java\"}]}";
  private static final String QUOTE = "public int size()";
  private static final String TEAM =
      """
      api-version: rei.team/v1
      id: fixture
      name: Fixture Team
      description: Review a synthetic change
      leader: reviewer
      members:
        - id: tester
          agent: tests
        - id: reviewer
          agent: review
      """;
  private static final String AGENTS =
      """
      api-version: rei.delegation/v1
      roles:
        - id: tester
          name: Test engineer
          system-prompt: Inspect the fixture tests.
          tools: []
        - id: reviewer
          name: Reviewer
          system-prompt: Inspect the fixture logic.
          tools: []
      profiles:
        - id: tests-local
          type: rei
          settings: {connection-ref: loopback}
          model: {mode: explicit, id: test-model}
        - id: review-local
          type: rei
          settings: {connection-ref: loopback}
          model: {mode: explicit, id: review-model}
      policies:
        - id: reads
          access: {data-mode: local-only, tool-allow: [readMultiFile]}
      agents:
        - id: tests
          role: tester
          policy: reads
          backend: {default: tests-local}
        - id: review
          role: reviewer
          policy: reads
          backend: {default: review-local}
      """;

  @TempDir Path root;
  private RunRegistry runs;
  private RunService lifecycle;
  private DelegationAdministration delegation;
  private ProjectService projects;
  private CommandCancellationService cancellation;
  private final AtomicBoolean allowLocal = new AtomicBoolean(true);
  private final SubAgentProperties properties = new SubAgentProperties();
  private final AtomicInteger toolCalls = new AtomicInteger();
  private final List<String> models = new CopyOnWriteArrayList<>();
  private final List<String> prompts = new CopyOnWriteArrayList<>();
  private final List<String> runIds = new CopyOnWriteArrayList<>();
  private final List<AgentEventType> boundaryEvents = new CopyOnWriteArrayList<>();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private CommandLine shell;

  private Path agents;
  private Path teams;

  @AfterEach
  void close() {
    if (lifecycle != null) lifecycle.close();
    if (runs != null) runs.close();
  }

  @Test
  void managesAndRunsTheSelectedTeamInYamlOrderWithVerifiedEvidence() throws Exception {
    fixture(withEvidence(), Duration.ofSeconds(10), this::review);
    assertThat(command("/team init draft tests review")).isZero();
    assertThat(Files.readString(teams.resolve("draft.yaml"))).contains("leader: tests");
    assertThat(command("/team init draft tests review")).isEqualTo(6);
    assertThat(command("/team init missing absent")).isEqualTo(2);
    assertThat(command("/team list")).isZero();
    assertThat(result().isEmpty()).isTrue();
    loadTeam();
    assertThat(command("/team list")).isZero();
    assertThat(result().valueStream().map(JsonNode::asString)).containsExactly("draft", "fixture");
    assertThat(command("/team show fixture")).isZero();
    assertThat(result().path("leader").asString()).isEqualTo("reviewer");
    assertThat(models).isEmpty();
    assertThat(command(TASK)).isZero();
    var aggregate = result();
    assertThat(aggregate.path("leader").asString()).isEqualTo("reviewer");
    assertThat(aggregate.path("succeeded").asInt()).isEqualTo(2);
    assertThat(models).containsExactly("test-model", "test-model", "review-model", "review-model");
    assertThat(prompts.getFirst()).contains("Inspect the fixture tests.");
    assertThat(prompts.getLast()).contains("Inspect the fixture logic.");
    assertThat(toolCalls).hasValue(2);
    assertThat(runIds).hasSize(2).doesNotHaveDuplicates();
    assertThat(err.toString()).contains("PREFLIGHT", "STARTING tester", "COMPLETED reviewer");
    assertThat(boundaryEvents.stream().filter(AgentEventType.SUBAGENT_COMPLETED::equals))
        .hasSize(2);
    for (var member : aggregate.path("members")) {
      var evidence =
          JSON.readTree(member.path("output").asString()).path("result").path("evidence").get(0);
      assertThat(evidence.path("quote").asString()).isEqualTo(QUOTE);
      assertThat(evidence.path("evidenceId").asString()).isNotBlank();
      var run = runs.find(member.path("runId").asString()).orElseThrow();
      assertThat(run.context().projectId()).isEqualTo(PROJECT);
      assertThat(run.context().conversationId()).isEqualTo(SESSION);
      assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
    }
    assertThat(aggregate.path("members").get(0).path("runId").asString())
        .isNotEqualTo(aggregate.path("members").get(1).path("runId").asString());
  }

  @Test
  void initRoundTripsValidIdsIncludingYamlScalarsAndWindowsDeviceNames() throws Exception {
    var ids =
        new ArrayList<>(
            List.of(
                "y",
                "n",
                "yes",
                "no",
                "true",
                "false",
                "on",
                "off",
                "null",
                "abcdefghijklmnopqrstuvwxyz0123456789-",
                "a" + "z".repeat(62),
                "con",
                "prn",
                "aux",
                "nul"));
    for (int digit = 0; digit <= 9; digit++) {
      ids.add("com" + digit);
      ids.add("lpt" + digit);
    }
    var definition = new StringBuilder(AGENTS);
    for (String id : ids) {
      definition.append(
          """
            - id: '%s'
              role: tester
              policy: reads
              backend: {default: tests-local}
          """
              .formatted(id));
    }
    fixture(definition.toString(), Duration.ofSeconds(10), this::success);

    for (String id : ids) {
      String members = id.equals("on") ? "tests" : id + " on";
      assertThat(command("/team init " + id + " " + members))
          .withFailMessage(() -> id + ": " + out)
          .isZero();
    }
    assertThat(command("/team validate")).isZero();
    assertThat(command("/team reload")).isZero();
    assertThat(command("/team list")).isZero();
    assertThat(result().valueStream().map(JsonNode::asString))
        .containsExactlyElementsOf(ids.stream().sorted().toList());
    for (String id : ids) {
      assertThat(command("/team show " + id)).isZero();
      var team = result();
      var first = id.equals("on") ? "tests" : id;
      assertThat(team.path("id").asString()).isEqualTo(id);
      assertThat(team.path("name").asString()).isEqualTo(id);
      assertThat(team.path("leader").asString()).isEqualTo(first);
      assertThat(team.path("members").get(0).path("id").asString()).isEqualTo(first);
      assertThat(team.path("members").get(0).path("agent").asString()).isEqualTo(first);
      if (!id.equals("on")) {
        assertThat(team.path("members").get(1).path("id").asString()).isEqualTo("on");
        assertThat(team.path("members").get(1).path("agent").asString()).isEqualTo("on");
      }
    }
    assertThat(models).isEmpty();
  }

  @Test
  void validatesAndRunsTheGuideSample() throws Exception {
    var sample = Path.of("docs/testdata/agent-team");
    fixture(
        Files.readString(sample.resolve("fixture-agents.yaml")),
        Duration.ofSeconds(10),
        this::success);
    Files.createDirectory(teams);
    Files.copy(sample.resolve("fixture-team.yaml"), teams.resolve("fixture.yaml"));
    assertThat(command("/team validate")).isZero();
    assertThat(command("/team reload")).isZero();
    assertThat(command(TASK)).isZero();
    assertThat(models).containsExactly("fixture-test-model", "fixture-review-model");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "duplicate",
        "duplicate-team",
        "unknown",
        "missing-leader",
        "field",
        "anchor",
        "key"
      })
  void rejectsInvalidReloadAndKeepsThePreviousTeam(String defect) throws Exception {
    fixture(AGENTS, Duration.ofSeconds(10), this::success);
    loadTeam();
    String baseline = result().path("effectiveRevision").asString();
    String broken =
        switch (defect) {
          case "duplicate" -> TEAM.replace("id: reviewer", "id: tester");
          case "unknown" -> TEAM.replace("agent: review", "agent: absent");
          case "missing-leader" -> TEAM.replace("leader: reviewer", "leader: absent");
          case "field" -> TEAM + "budget: 999\n";
          case "anchor" -> TEAM.replace("name: Fixture Team", "name: &title Fixture Team");
          case "key" -> TEAM + "name: Duplicate\n";
          default -> TEAM;
        };
    Files.writeString(
        teams.resolve(defect.equals("duplicate-team") ? "second.yaml" : "fixture.yaml"), broken);
    assertThat(command("/team validate")).isEqualTo(2);
    assertThat(result().path("problem").path("file").asString()).endsWith(".yaml");
    assertThat(command("/team reload")).isEqualTo(2);
    assertThat(result().path("effectiveRevision").asString()).isEqualTo(baseline);
    assertThat(command("/team show fixture")).isZero();
    assertThat(result().path("name").asString()).isEqualTo("Fixture Team");
    assertThat(models).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "agent-removed",
        "profile-revoked",
        "local-gate",
        "external-without-plan-hook",
        "no-session"
      })
  void refusesBeforeIssuingAnyMember(String refusal) throws Exception {
    fixture(AGENTS, Duration.ofSeconds(10), this::success);
    loadTeam();
    switch (refusal) {
      case "agent-removed" -> {
        Files.writeString(agents, AGENTS.substring(0, AGENTS.indexOf("  - id: review\n")));
        assertThat(delegation.reload().valid()).isTrue();
      }
      case "profile-revoked" -> delegation.denyProfile("review-local", true);
      case "local-gate" -> {
        var disabled =
            AGENTS.replace(
                "role: reviewer\n    policy: reads",
                "role: reviewer\n    policy: reads\n    enabled: false");
        assertThat(disabled).isNotEqualTo(AGENTS);
        Files.writeString(agents, disabled);
        assertThat(delegation.reload().valid()).isTrue();
        assertThat(delegation.definitions("agents", "review").toString()).contains("enabled=false");
      }
      case "no-session" -> when(projects.currentSessionId()).thenReturn(null);
      case "external-without-plan-hook" -> {
        var changed =
            AGENTS
                .replace(
                    """
                      - id: review-local
                        type: rei
                        settings: {connection-ref: loopback}
                        model: {mode: explicit, id: review-model}
                    """,
                    """
                      - id: review-local
                        type: plan-http
                        auth: {method: plan-registration, ref: fixture}
                        billing-route: fixture
                        model: {mode: explicit, id: review-model}
                    """)
                .replace(
                    """
                      - id: review
                        role: reviewer
                        policy: reads
                    """,
                    """
                      - id: review
                        role: reviewer
                        policy: fixed
                    """)
                .replace(
                    "agents:",
                    """
                      - id: fixed
                        access: {data-mode: fixed-snapshot, paths: [Fixture.java]}
                        approval: {external: per-run}
                    agents:\
                    """);
        Files.writeString(agents, changed);
        var reload = delegation.reload();
        assertThat(reload.valid()).withFailMessage(() -> String.valueOf(reload.problem())).isTrue();
      }
      default -> throw new AssertionError(refusal);
    }

    int teamCode = command(TASK);
    assertThat(teamCode).withFailMessage(() -> out.toString() + err).isPositive();
    assertThat(models).isEmpty();
    if (refusal.equals("no-session")) {
      assertThat(out.toString()).contains("MANUAL_SHELL_OWNER_REQUIRED");
    } else {
      assertThat(result().path("members").valueStream().map(m -> m.path("state").asString()))
          .containsOnly("BLOCKED", "NOT_RUN");
      if (refusal.equals("external-without-plan-hook"))
        assertThat(result().path("code").asString()).isEqualTo("BACKEND_UNSUPPORTED");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"calls", "tokens", "usage-unknown"})
  void sharesTheModelBudgetAcrossMembers(String kind) throws Exception {
    if (kind.equals("calls")) properties.setStandaloneMaxLlmCalls(1);
    else properties.setStandaloneMaxTotalTokens(2);
    fixture(
        AGENTS,
        Duration.ofSeconds(10),
        p ->
            kind.equals("usage-unknown")
                ? Flux.just(
                    response(new AssistantMessage(answer("done")), p.getOptions().getModel(), null))
                : success(p));
    loadTeam();

    assertThat(command(TASK)).isPositive();
    assertThat(models).containsExactly("test-model");
    assertThat(result().path("members").get(1).path("state").asString()).isEqualTo("NOT_RUN");
    assertThat(result().path("succeeded").asInt()).isEqualTo(kind.equals("usage-unknown") ? 0 : 1);
    assertThat(out.toString())
        .contains(kind.equals("usage-unknown") ? "TOKEN_USAGE_UNKNOWN" : "SHARED_BUDGET_EXHAUSTED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"absent", "expired", "one-use", "denied"})
  void enforcesExistingApprovalForEachToolCallback(String approval) throws Exception {
    fixture(withEvidence(), Duration.ofSeconds(10), this::review);
    loadTeam();
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("approvals.db"));
    var current = Clock.systemUTC();
    var approvedAt =
        approval.equals("expired") ? Clock.offset(current, Duration.ofMinutes(-16)) : current;
    var owner = new AgentRunContext("approval-fixture", SESSION, root, PROJECT);
    var repository = new ToolApprovalRepository(source, approvedAt);
    String approvedId = null;
    if (Set.of("expired", "one-use").contains(approval)) {
      var request = repository.request(TOOL, INPUT, owner);
      approvedId = repository.decide(PROJECT, request.id(), true).id();
    }
    var actual = new ToolApprovalRepository(source, current);
    var policy =
        new ToolPermissionProperties(
            true,
            Set.of(),
            approval.equals("denied") ? Set.of(ActionCapability.READ) : Set.of(),
            Map.of());
    var events = new AgentEventFactory(current);
    var permissions = new ToolPermissionGuard(new ToolPermissionPolicy(policy), events, bus);
    permissions.setApprovals(actual);
    runner.setToolPermissionGuard(permissions);

    assertThat(command(TASK)).isPositive();
    boolean oneUse = approval.equals("one-use");
    assertThat(toolCalls).hasValue(oneUse ? 1 : 0);
    assertThat(models).hasSize(oneUse ? 3 : 1);
    assertThat(out.toString())
        .contains(
            approval.equals("denied")
                ? "TOOL_PERMISSION_DENIED"
                : "TOOL_PERMISSION_APPROVAL_REQUIRED");
    if (oneUse) assertThat(actual.get(PROJECT, approvedId).status()).isEqualTo("CONSUMED");
    if (approval.equals("expired"))
      assertThat(actual.get(PROJECT, approvedId).status()).isNotEqualTo("CONSUMED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"agent", "team"})
  void rejectsResultsAfterReloadDuringAMember(String edit) throws Exception {
    fixture(
        AGENTS,
        Duration.ofSeconds(10),
        p -> {
          if (p.getOptions().getModel().equals("review-model")) {
            try {
              if (edit.equals("agent")) {
                Files.writeString(agents, AGENTS.replace("Test engineer", "Updated tester"));
                assertThat(delegation.reload().valid()).isTrue();
              } else {
                Files.writeString(
                    teams.resolve("fixture.yaml"), TEAM.replace("Fixture Team", "Updated Team"));
                assertThat(teamAdmin.reload().valid()).isTrue();
              }
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
          }
          return success(p);
        });
    loadTeam();
    assertThat(command(TASK)).isEqualTo(6);
    assertThat(result().path("succeeded").asInt()).isOne();
    assertThat(result().path("members").get(0).path("output").asString()).contains("test-model");
    assertThat(result().path("members").get(1).path("output").isNull()).isTrue();
    assertThat(result().path("code").asString()).isEqualTo("CONFLICT");
  }

  @Test
  void remembersEscapeDuringSessionSelectionWithoutStoppingTheNextInvocation() throws Exception {
    fixture(AGENTS, Duration.ofSeconds(10), this::success);
    loadTeam();
    var selecting = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(projects.currentSessionId())
        .thenAnswer(ignored -> {
          selecting.countDown();
          if (!release.await(8, TimeUnit.SECONDS))
            throw new AssertionError("Selection did not resume");
          return SESSION;
        });

    var invocation = new TeamCommand.Invocation();
    var running = CompletableFuture.supplyAsync(() -> invocation.execute(() -> command(TASK)));
    try {
      assertThat(selecting.await(5, TimeUnit.SECONDS)).isTrue();
      var monitor = new EscCancellationMonitor();
      assertThat(
              monitor.await(
                  running,
                  ignored -> 27,
                  () -> {
                    assertThat(invocation.cancel()).isTrue();
                    release.countDown();
                  }))
          .isEqualTo(DelegationProblem.Code.CANCEL_REQUESTED.exitCode());
    } finally {
      release.countDown();
    }
    assertThat(models).isEmpty();
    assertThat(runIds).isEmpty();
    assertThat(
            result().path("members").valueStream().map(member -> member.path("state").asString()))
        .containsExactly("NOT_RUN", "NOT_RUN");
    assertThat(err.toString()).doesNotContain("STARTING");
    assertThat(invocation.cancel()).isFalse();

    assertThat(new TeamCommand.Invocation().execute(() -> command(TASK))).isZero();
    assertThat(models).containsExactly("test-model", "review-model");
  }

  @ParameterizedTest
  @ValueSource(strings = {"cancel", "run-id", "esc", "deadline"})
  void keepsSettledResultsAndDiscardsAnInFlightMember(String stop) throws Exception {
    var subscribed = new CountDownLatch(1);
    var disposed = new CountDownLatch(1);
    var late = Sinks.<ChatResponse>one();
    fixture(
        AGENTS,
        Duration.ofSeconds(stop.equals("deadline") ? 2 : 10),
        p ->
            p.getOptions().getModel().equals("test-model")
                ? success(p)
                : late.asMono()
                    .doOnSubscribe(ignored -> subscribed.countDown())
                    .doOnCancel(disposed::countDown)
                    .flux());
    loadTeam();
    Files.writeString(teams.resolve("fixture.yaml"), TEAM + "  - id: later\n    agent: tests\n");
    assertThat(command("/team reload")).isZero();
    var invocation = new TeamCommand.Invocation();
    var running = CompletableFuture.supplyAsync(() -> invocation.execute(() -> command(TASK)));
    assertThat(subscribed.await(5, TimeUnit.SECONDS)).isTrue();
    if (stop.equals("cancel")) {
      assertThat(cancellation.cancelProject(PROJECT)).isTrue();
    } else if (stop.equals("esc")) {
      assertThat(invocation.cancel()).isTrue();
    } else if (stop.equals("run-id")) {
      String id = err.toString().lines().findFirst().orElseThrow().split(" ")[1];
      var cancelOutput = new StringWriter();
      var cancel =
          new CommandLine(new CancelCommand(cancellation)).setOut(new PrintWriter(cancelOutput));
      assertThat(cancel.execute(id)).isZero();
      assertThat(cancellation.isCancellationRequested(id)).isTrue();
    }
    assertThat(running.get(8, TimeUnit.SECONDS)).isEqualTo(5);
    assertThat(disposed.await(5, TimeUnit.SECONDS)).isTrue();
    late.tryEmitValue(response(new AssistantMessage(answer("late arrival")), "review-model", 2));
    assertThat(result().path("succeeded").asInt()).isOne();
    assertThat(result().path("members").get(0).path("state").asString()).isEqualTo("COMPLETED");
    assertThat(result().path("members").get(1).path("state").asString())
        .isEqualTo(stop.equals("deadline") ? "TIMEOUT" : "CANCELLED");
    assertThat(result().path("members").get(2).path("state").asString()).isEqualTo("NOT_RUN");
    assertThat(out.toString()).doesNotContain("late arrival");
    assertThat(models).containsExactly("test-model", "review-model");
  }

  @ParameterizedTest
  @ValueSource(strings = {"invalid", "unknown", "partial", "transport"})
  void separatesUnverifiedAndNonSuccessfulResultsAndDoesNotReissue(String failure)
      throws Exception {
    properties.setMaxTransientModelRetries(3);
    fixture(
        AGENTS,
        Duration.ofSeconds(10),
        p ->
            switch (failure) {
              case "transport" ->
                  Flux.error(new com.openai.errors.OpenAIIoException("fixture transport"));
              case "unknown" ->
                  Flux.error(new DelegationProblem(DelegationProblem.Code.OUTCOME_UNKNOWN));
              case "partial" ->
                  Flux.just(
                      response(
                          new AssistantMessage(
                              answer("partial result").replace("SUCCESS", "PARTIAL")),
                          p.getOptions().getModel(),
                          2));
              default ->
                  Flux.just(
                      response(
                          new AssistantMessage("invalid fixture output"),
                          p.getOptions().getModel(),
                          2));
            });
    loadTeam();

    assertThat(command(TASK)).isPositive();
    var members = result().path("members");
    assertThat(result().path("succeeded").asInt()).isZero();
    assertThat(members.get(1).path("state").asString()).isEqualTo("NOT_RUN");
    switch (failure) {
      case "transport" -> assertThat(members.get(0).path("state").asString()).isEqualTo("FAILED");
      case "unknown" -> assertThat(members.get(0).path("state").asString()).isEqualTo("UNKNOWN");
      case "partial" ->
          assertThat(members.get(0).path("resultStatus").asString()).isEqualTo("PARTIAL");
      default ->
          assertThat(members.get(0).path("detail").asString()).contains("RESULT_VALIDATION_FAILED");
    }
    assertThat(out.toString()).doesNotContain("invalid fixture output");
    assertThat(models).containsExactly("test-model");
  }

  private TeamAdministration teamAdmin;
  private InMemoryAgentEventBus bus;
  private SubAgentRunner runner;

  private void fixture(
      String definition, Duration timeout, Function<Prompt, Flux<ChatResponse>> handler)
      throws Exception {
    Path config = Files.createDirectory(root.resolve("config"));
    agents = Files.createDirectory(config.resolve("delegation")).resolve("agents.yaml");
    teams = config.resolve("teams");
    Files.writeString(agents, definition);
    var clock = Clock.systemUTC();
    var events = new AgentEventFactory(clock);
    bus = new InMemoryAgentEventBus();
    bus.subscribePersistence(event -> boundaryEvents.add(event.type()));
    runs = new RunRegistry(clock);
    cancellation = new CommandCancellationService(clock);
    lifecycle = new RunService(runs, bus, events, cancellation, ignored -> false);
    var toolPolicy = new SubAgentToolPolicy(Set.of(TOOL));
    var loader = new SubAgentDefinitionLoader(toolPolicy, ignored -> false);
    var legacy = new SubAgentRegistry(root.resolve("legacy"), loader);
    var callback = mock(ToolCallback.class);
    when(callback.getToolMetadata()).thenReturn(ToolMetadata.builder().build());
    when(callback.getToolDefinition())
        .thenReturn(
            ToolDefinition.builder()
                .name(TOOL)
                .description("Read the synthetic fixture")
                .inputSchema("{}")
                .build());
    when(callback.call(eq(INPUT), any()))
        .thenAnswer(invocation -> {
          toolCalls.incrementAndGet();
          return QUOTE;
        });
    runner =
        new SubAgentRunner(
            legacy,
            toolPolicy,
            ignored -> {
              throw new AssertionError("Legacy model selected");
            },
            ignored -> {
              throw new AssertionError("Legacy options selected");
            },
            () -> List.of(callback),
            cancellation,
            events,
            bus,
            clock);
    runner.setStandaloneBudgetProperties(properties);
    runner.setTaskTracking(true, runs, lifecycle);

    var model =
        new ChatModel() {
          @Override
          public ChatResponse call(Prompt prompt) {
            throw new AssertionError("Expected streaming model");
          }

          @Override
          public Flux<ChatResponse> stream(Prompt prompt) {
            models.add(prompt.getOptions().getModel());
            prompts.add(prompt.getSystemMessage().getText());
            return handler.apply(prompt);
          }
        };
    var connections = mock(LocalDelegationModels.class);
    when(connections.bindLocalModel(any(), any()))
        .thenAnswer(invocation -> {
          String selected = invocation.getArgument(1);
          return new LocalDelegationModels.Bound(
              invocation.getArgument(0),
              selected,
              "fixture",
              Set.of("local-only", "tool-callback", "cancel", "structured-result"),
              () -> model,
              owner -> {
                runIds.add(owner.runId());
                return ToolCallingChatOptions.builder().model(selected).build();
              },
              List::of);
        });
    runner.install(() -> {
      if (!allowLocal.get()) throw new DelegationProblem(DelegationProblem.Code.EXECUTION_DISABLED);
    });
    var backend = new LocalAgentBackend(runner, connections);
    var backends = new BackendRegistry(List.of(backend));
    var configs =
        new DelegationConfiguration(
            new DelegationConfigLoader(
                agents.getParent(), toolPolicy, Set.of("loopback", "fixture-local")::contains));
    delegation =
        new DelegationAdministration(
            configs,
            new DelegationService(backends, backend::resolve, toolPolicy),
            backends,
            backend::connection,
            clock);
    projects = mock(ProjectService.class);
    when(projects.currentContext()).thenReturn(new ProjectContext(PROJECT, "Fixture", root));
    var client = mock(ProjectClient.class);
    when(projects.currentClient()).thenReturn(client);
    when(projects.currentSessionId()).thenReturn(SESSION);
    var owners = new SubAgentCommand(legacy, loader, toolPolicy);
    owners.configureExecution(runner, projects);
    teamAdmin = new TeamAdministration(teams, configs, delegation, backend, properties, timeout);
    var teamCommand = new TeamCommand();
    teamCommand.configure(teamAdmin, owners);
    var rootCommand = new RootCommand();
    shell =
        new CommandLine(
            rootCommand,
            new CommandLine.IFactory() {
              @Override
              public <K> K create(Class<K> type) throws Exception {
                return type.equals(TeamCommand.class)
                    ? type.cast(teamCommand)
                    : CommandLine.defaultFactory().create(type);
              }
            });
    rootCommand.configureCommands(shell);
    shell.setOut(new PrintWriter(out, true)).setErr(new PrintWriter(err, true));
    var report = delegation.reload();
    assertThat(report.valid()).withFailMessage(() -> String.valueOf(report.problem())).isTrue();
  }

  private void loadTeam() throws Exception {
    if (!Files.exists(teams)) Files.createDirectory(teams);
    Files.writeString(teams.resolve("fixture.yaml"), TEAM);
    assertThat(command("/team validate")).isZero();
    assertThat(command("/team reload")).isZero();
  }

  private int command(String text) {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    var input = new UserInputService(new UserInputParser()).interpret(text);
    assertThat(input.kind()).isEqualTo(UserInputService.Kind.COMMAND);
    return shell.execute(input.arguments());
  }

  private JsonNode result() {
    return JSON.readTree(out.toString());
  }

  private static String withEvidence() {
    return AGENTS.replace(
        "    tools: []",
        "    tools: [readMultiFile]\n    result: {evidence-tools: [readMultiFile]}");
  }

  private Flux<ChatResponse> success(Prompt prompt) {
    String model = prompt.getOptions().getModel();
    return Flux.just(response(new AssistantMessage(answer(model)), model, 2));
  }

  private Flux<ChatResponse> review(Prompt prompt) {
    String model = prompt.getOptions().getModel();
    var toolResult =
        prompt.getInstructions().stream()
            .filter(ToolResponseMessage.class::isInstance)
            .map(ToolResponseMessage.class::cast)
            .findFirst();
    if (toolResult.isEmpty()) {
      return Flux.just(
          response(
              AssistantMessage.builder()
                  .toolCalls(
                      List.of(new AssistantMessage.ToolCall("call", "function", TOOL, INPUT)))
                  .build(),
              model,
              2));
    }
    var observed = JSON.readTree(toolResult.get().getResponses().getFirst().responseData());
    String answer =
        JSON.writeValueAsString(
            Map.of(
                "status",
                "SUCCESS",
                "summary",
                model,
                "warnings",
                List.of(),
                "result",
                Map.of(
                    "evidence",
                    List.of(
                        Map.of(
                            "evidenceId",
                            observed.path("evidenceId").asString(),
                            "tool",
                            TOOL,
                            "outputSha256",
                            observed.path("outputSha256").asString(),
                            "quote",
                            QUOTE)))));
    return Flux.just(response(new AssistantMessage(answer), model, 2));
  }

  private static ChatResponse response(AssistantMessage message, String model, Integer tokens) {
    var metadata = ChatResponseMetadata.builder().model(model);
    if (tokens != null) metadata.usage(new DefaultUsage(tokens, 0));
    return new ChatResponse(List.of(new Generation(message)), metadata.build());
  }

  private static String answer(String summary) {
    return "{\"status\":\"SUCCESS\",\"summary\":\"" + summary + "\",\"result\":{},\"warnings\":[]}";
  }
}
