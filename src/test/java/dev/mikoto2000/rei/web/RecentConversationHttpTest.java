package dev.mikoto2000.rei.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.chatmemory.WindowedConversationMemory;
import dev.mikoto2000.rei.conversation.ConversationLogStore;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.chat.RunScopedAdvisor;
import dev.mikoto2000.rei.core.contextbudget.ContextBudgetManager;
import dev.mikoto2000.rei.core.contextbudget.ContextCompressionConfiguration;
import dev.mikoto2000.rei.core.contextbudget.ContextCompressionProperties;
import dev.mikoto2000.rei.core.contextbudget.RawToolResultStore;
import dev.mikoto2000.rei.core.contextbudget.RecentConversationHistory;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.core.contextbudget.ToolResultDeliveryProperties;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.core.stagnation.StagnationChatModel;
import dev.mikoto2000.rei.event.AgentEventBus;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.InferenceInvestigationCapture;
import dev.mikoto2000.rei.llm.RunAwareToolCallingAdvisor;
import dev.mikoto2000.rei.timing.TimingExecution;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

@Tag("integration")
class RecentConversationHttpTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SEARCH = RecentConversationHistory.SEARCH;
  private static final String READ = RecentConversationHistory.READ;
  private static final String KEYWORD = "archival-needle";
  private static final String DECISION = "old-decision-🧭";
  private static final String CONDITION = "verified-follow-up";
  private static final String INTERVENTION = "intervention-only";
  private static final String FIXTURE_SECRET = "synthetic-body-marker";
  private static final TokenEstimator ESTIMATOR = TokenEstimator.conservative();

  @TempDir Path root;

  @Configuration(proxyBeanMethods = false)
  @Import(WebApiIntegrationTest.Config.class)
  static class Config {
    @Bean
    Fixture fixture() {
      return new Fixture();
    }

    @Bean
    ContextCompressionProperties historyBudget() {
      var properties = new ContextCompressionProperties();
      properties.setRecentTokens(500);
      properties.setThreshold(1000);
      properties.setHardLimit(25000);
      return properties;
    }

    @Bean
    ConversationLogStore historyLogs(@Value("${rei.data-dir}") String root, Clock clock) {
      return new ConversationLogStore(
          Path.of(root).resolve("conversation-log"),
          clock,
          new ObjectMapper()
              .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));
    }

    @Bean
    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore historyPayloads(
        @Value("${rei.data-dir}") String root) {
      var source = new org.sqlite.SQLiteDataSource();
      source.setUrl("jdbc:sqlite:" + Path.of(root).resolve("history-payloads.db"));
      return new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore(source);
    }

    @Bean
    InferenceInvestigationCapture inferenceCapture() {
      return new InferenceInvestigationCapture();
    }

    @Bean
    @Primary
    ConversationInputRouter recentRouter(
        ExecutorService workers,
        AgentEventBus bus,
        AgentEventFactory events,
        ConversationTurnStore turns,
        ConversationLogStore logs,
        CommandCancellationService cancellation,
        Fixture fixture,
        InferenceInvestigationCapture capture,
        ContextCompressionProperties settings,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore payloads,
        @Value("${rei.data-dir}") String root) {
      var config = new ContextCompressionConfiguration();
      var summaries = config.conversationSummaryRepository(root);
      var memory = WindowedConversationMemory.builder().build();
      var raw = new RawToolResultStore(Path.of(root));
      var beans = new StaticListableBeanFactory();
      var assembler =
          config.contextAssembler(
              settings,
              ESTIMATOR,
              summaries,
              raw,
              events,
              bus::publish,
              beans.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
              beans.getBeanProvider(dev.mikoto2000.rei.review.ReviewTools.class),
              new ToolResultDeliveryProperties(),
              null);
      var history =
          new RecentConversationHistory(() -> payloads, ESTIMATOR, config.readingStateStore(root));
      var advisor = config.contextHistoryAdvisor(turns, memory, summaries, logs, history, settings);
      var observed =
          capture.wrap(
              fixture,
              events,
              event -> {
                capture.accept(event);
                bus.publish(event);
              });
      var client =
          ChatClient.builder(new StagnationChatModel(observed, assembler))
              .defaultSystem("Current policy")
              .defaultTools(fixture)
              .defaultAdvisors(new RunAwareToolCallingAdvisor())
              .defaultAdvisors(RunScopedAdvisor.wrap(List.of(advisor)))
              .build();
      var holder = org.mockito.Mockito.mock(ModelHolderService.class);
      org.mockito.Mockito.when(holder.get()).thenReturn("fixture");
      var execution =
          new ChatExecutionService(
              client, holder, cancellation, Optional.empty(), events, bus::publish);
      ReflectionTestUtils.invokeMethod(execution, "setConversationTurnStore", turns);
      ReflectionTestUtils.invokeMethod(execution, "setConversationLogStore", logs);
      ReflectionTestUtils.invokeMethod(execution, "setChatMemory", memory);
      ReflectionTestUtils.invokeMethod(
          execution, "setTiming", new TimingExecution(capture.store()));
      return new ConversationInputRouter(workers, execution::execute);
    }
  }

  static class Fixture implements ChatModel {
    final List<Prompt> inputs = new CopyOnWriteArrayList<>();
    final AtomicInteger largeCalls = new AtomicInteger();
    final AtomicInteger ids = new AtomicInteger();
    volatile String issued;
    Runnable beforeHistorySearch = () -> {};

    @Tool(description = "Returns a large synthetic observation")
    public String fixtureLarge() {
      largeCalls.incrementAndGet();
      return ("synthetic-tool-output ".repeat(4000));
    }

    @Override
    public OpenAiChatOptions getOptions() {
      return OpenAiChatOptions.builder().model("fixture").build();
    }

    @Override
    public ChatResponse call(Prompt input) {
      throw new AssertionError("Unexpected synchronous model call");
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
      inputs.add(prompt);
      assertThat(ContextBudgetManager.estimateMessages(prompt.getInstructions(), ESTIMATOR))
          .isLessThanOrEqualTo(25000);
      var request =
          prompt.getInstructions().stream()
              .filter(UserMessage.class::isInstance)
              .reduce((first, last) -> last)
              .orElseThrow()
              .getText();
      var batches =
          prompt.getInstructions().stream()
              .filter(ToolResponseMessage.class::isInstance)
              .map(ToolResponseMessage.class::cast)
              .toList();
      var last = batches.isEmpty() ? null : batches.getLast().getResponses().getLast();
      var options = (ToolCallingChatOptions) prompt.getOptions();
      if (request.equals("self-contained")) {
        if (last == null) return tool(options, "fixtureLarge", Map.of(), "fixtureLarge", Map.of());
        assertThat(batches.getLast().getResponses()).hasSize(2);
        assertThat(prompt.getContents()).doesNotContain(DECISION);
        return response(new AssistantMessage("standalone answer"));
      }
      if (request.equals("find the earlier decision")) {
        if (last == null) {
          beforeHistorySearch.run();
          return tool(options, SEARCH, Map.of("query", KEYWORD));
        }
        var body = parse(last.responseData());
        if (last.name().equals(SEARCH)) {
          assertThat(body.path("status").asText()).isEqualTo("ok");
          assertThat(body.path("hits")).hasSize(1);
          assertThat(last.responseData())
              .doesNotContain("DECOY", "archived failure", "current input");
          issued = body.path("hits").get(0).path("reference").asText();
          return tool(options, READ, Map.of("reference", issued, "start", 0, "length", 1600));
        }
        assertThat(body.path("excerpt").asText()).contains(DECISION, CONDITION, FIXTURE_SECRET);
        return response(
            new AssistantMessage(
                "Decision and follow-up verified at " + body.path("source").asText()));
      }
      if (request.equals("check stale reference")) {
        if (last == null)
          return tool(options, READ, Map.of("reference", issued, "start", 0, "length", 100));
        assertThat(parse(last.responseData()).path("status").asText()).isEqualTo("unavailable");
        return response(new AssistantMessage("Could not verify earlier evidence"));
      }
      if (request.equals("find saved tool observation")) {
        if (last == null) return tool(options, SEARCH, Map.of("query", "saved-tool-marker"));
        var body = parse(last.responseData());
        if (last.name().equals(SEARCH)) {
          assertThat(body.path("status").asText()).isEqualTo("ok");
          var hit = body.path("hits").get(0);
          assertThat(hit.path("speaker").asText()).isEqualTo("tool");
          return tool(
              options,
              READ,
              Map.of("reference", hit.path("reference").asText(), "start", 0, "length", 700));
        }
        assertThat(body.path("excerpt").asText())
            .contains("saved-tool-marker", "synthetic observation");
        assertThat(largeCalls).hasValue(2);
        return response(new AssistantMessage("Saved observation verified"));
      }
      if (request.equals("check missing evidence")) {
        if (last == null) return tool(options, SEARCH, Map.of("query", "saved-tool-marker"));
        assertThat(parse(last.responseData()).path("status").asText()).isEqualTo("unavailable");
        return response(new AssistantMessage("Saved observation unavailable"));
      }
      if (request.equals("check search limits")) {
        if (batches.size() == 3) {
          assertThat(parse(last.responseData()).path("status").asText()).isEqualTo("limit");
          return response(new AssistantMessage("Search budget exhausted"));
        }
        if (last != null)
          assertThat(parse(last.responseData()).path("status").asText()).isEqualTo("no_match");
        return tool(options, SEARCH, Map.of("query", "no-match-fixture-" + batches.size()));
      }
      if (request.equals("find intervention")) {
        if (last == null) return tool(options, SEARCH, Map.of("query", INTERVENTION));
        assertThat(parse(last.responseData()).path("hits").get(0).path("source").asText())
            .startsWith("log:");
        return response(new AssistantMessage("Intervention verified"));
      }
      return response(new AssistantMessage("initial answer"));
    }

    private Flux<ChatResponse> tool(
        ToolCallingChatOptions options, String name, Map<String, ?> input) {
      return tool(options, name, input, null, Map.of());
    }

    private Flux<ChatResponse> tool(
        ToolCallingChatOptions options,
        String name,
        Map<String, ?> input,
        String sibling,
        Map<String, ?> other) {
      assertThat(options.getToolCallbacks().stream().map(c -> c.getToolDefinition().name()))
          .contains(name);
      var first =
          new AssistantMessage.ToolCall(
              "fixture-" + ids.incrementAndGet(), "function", name, json(input));
      return response(
          AssistantMessage.builder()
              .toolCalls(
                  sibling == null
                      ? List.of(first)
                      : List.of(
                          first,
                          new AssistantMessage.ToolCall(
                              "fixture-" + ids.incrementAndGet(),
                              "function",
                              sibling,
                              json(other))))
              .build());
    }

    private Flux<ChatResponse> response(AssistantMessage message) {
      return Flux.just(
          new ChatResponse(
              List.of(new Generation(message)),
              ChatResponseMetadata.builder().usage(new DefaultUsage(20, 5)).build()));
    }
  }

  @Test
  void nativeChatUsesRecentOriginalsAndRequestsScopedOlderEvidenceOnlyWhenNeeded()
      throws Exception {
    String projectId;
    String sessionId;
    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Ref savedResult;
    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope savedScope;
    try (var server = start();
        var client = HttpClient.newHttpClient()) {
      var project = server.getBean(ProjectRegistry.class).resolve(root);
      projectId = project.id();
      var initial = submit(server, client, projectId, null, "initial question");
      sessionId = initial.path("sessionId").asText();
      events(server, client, initial);

      var turns = server.getBean(ConversationTurnStore.class);
      var logs = server.getBean(ConversationLogStore.class);
      var old = new AgentRunContext("old", sessionId, root, projectId);
      turns.start(
          old,
          KEYWORD + " " + DECISION + " " + "padding ".repeat(90) + CONDITION + " " + FIXTURE_SECRET,
          Instant.parse("2026-01-01T00:00:00Z"));
      var earlyLogs =
          new ConversationLogStore(
              root.resolve("conversation-log"),
              Clock.fixed(Instant.parse("2026-01-01T00:00:01Z"), java.time.ZoneOffset.UTC),
              new ObjectMapper()
                  .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));
      earlyLogs.appendOwned(sessionId, "user", INTERVENTION, old.runId());
      turns.finish(old, ConversationTurnStore.Status.COMPLETED, "earlier decision recorded");
      var toolOwner = new AgentRunContext("old-tool-run", sessionId, root, projectId);
      turns.start(toolOwner, "look up details", Instant.parse("2026-01-01T00:00:02Z"));
      var payloads = server.getBean(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.class);
      savedScope =
          dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(toolOwner);
      savedResult =
          payloads.saveForContinuation(
              savedScope,
              toolOwner.runId(),
              "synthetic-result",
              ToolResponseMessage.builder()
                  .responses(
                      List.of(
                          new ToolResponseMessage.ToolResponse(
                              "synthetic-past-id",
                              "fixtureLarge",
                              "saved-tool-marker synthetic observation")))
                  .build());
      var pointer =
          new java.util.HashMap<>(
              payloads.historyReference(savedScope, savedResult, "turn:" + toolOwner.runId()));
      pointer.put("rei.modelMessage.run", toolOwner.runId());
      pointer.put("rei.modelMessage.role", "tool");
      turns.recordMetadata(
          toolOwner,
          earlyLogs.appendProtocolHistory(sessionId, toolOwner.runId(), List.of(pointer)));
      turns.finish(toolOwner, ConversationTurnStore.Status.COMPLETED, "investigation complete");
      for (int i = 0; i < 105; i++) {
        var filler = new AgentRunContext("filler-" + i, sessionId, root, projectId);
        turns.start(
            filler,
            "recent-original-" + i + " " + "notes ".repeat(27),
            Instant.parse("2026-03-01T00:00:00Z").plusSeconds(i));
        turns.finish(filler, ConversationTurnStore.Status.COMPLETED, "ack-" + i);
      }
      var failed = new AgentRunContext("failed", sessionId, root, projectId);
      turns.start(failed, KEYWORD + " archived failure", Instant.parse("2026-03-02T00:00:00Z"));
      logs.appendOwned(sessionId, "user", KEYWORD + " archived failure", failed.runId());
      turns.finish(failed, ConversationTurnStore.Status.FAILED);
      for (var decoy :
          List.of(
              project.conversationId("chat:decoy"),
              "project:00000000-0000-0000-0000-000000000012:chat:decoy")) {
        var other =
            new AgentRunContext(
                "decoy",
                decoy,
                root,
                dev.mikoto2000.rei.core.project.ProjectStorage.projectId(decoy));
        turns.start(other, KEYWORD + " DECOY", Instant.parse("2026-03-03T00:00:00Z"));
        turns.finish(other, ConversationTurnStore.Status.COMPLETED, "DECOY");
      }
    }
    try (var server = start();
        var client = HttpClient.newHttpClient()) {
      var fixture = server.getBean(Fixture.class);
      String standalone =
          observedTurn(
              server, client, projectId, sessionId, "self-contained", "history-local-batch", 2);
      assertThat(standalone)
          .contains("standalone answer")
          .doesNotContain("context.compression", SEARCH, READ, "searchConversationHistory");
      assertThat(fixture.largeCalls).hasValue(2);
      assertThat(fixture.inputs).hasSize(2);
      assertThat(fixture.inputs.getFirst().getContents()).contains("recent-original-104");
      var recovered =
          observedTurn(
              server,
              client,
              projectId,
              sessionId,
              "find the earlier decision",
              "history-source",
              3);
      assertThat(recovered)
          .contains("Decision and follow-up verified at turn:", SEARCH, READ)
          .doesNotContain(KEYWORD, FIXTURE_SECRET, DECISION, CONDITION, "context.compression");
      assertThat(fixture.inputs).hasSize(5);
      var stale =
          observedTurn(
              server, client, projectId, sessionId, "check stale reference", "history-stale", 2);
      assertThat(stale).contains("Could not verify earlier evidence");
      var intervention =
          observedTurn(
              server, client, projectId, sessionId, "find intervention", "history-excerpt", 2);
      assertThat(intervention)
          .contains("Intervention verified")
          .doesNotContain(INTERVENTION + "\"");
      var archive =
          events(
              server,
              client,
              submit(server, client, projectId, sessionId, "find saved tool observation"));
      assertThat(archive)
          .contains("Saved observation verified")
          .doesNotContain("saved-tool-marker");
      var limits =
          observedTurn(
              server, client, projectId, sessionId, "check search limits", "history-limits", 4);
      assertThat(limits).contains("Search budget exhausted").doesNotContain("no-match-fixture");
      server
          .getBean(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.class)
          .release(
              savedScope,
              savedResult,
              dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.HISTORY,
              "turn:old-tool-run");
      var unavailable =
          events(
              server,
              client,
              submit(server, client, projectId, sessionId, "check missing evidence"));
      assertThat(unavailable)
          .contains("Saved observation unavailable")
          .doesNotContain("saved-tool-marker");
      assertThat(observedTurn(server, client, projectId, sessionId, "hello", "normal", 1))
          .contains("initial answer")
          .doesNotContain("context.compression", SEARCH, READ);
    }
  }

  @Test
  void shellChatKeepsTheAcceptedConversationAfterTheInteractiveProjectChanges() throws Exception {
    try (var server = start()) {
      var registry = server.getBean(ProjectRegistry.class);
      var projects = new dev.mikoto2000.rei.core.project.ProjectService(root, registry);
      var shellClient = projects.newClient();
      var home = registry.resolve(root);
      var otherRoot = java.nio.file.Files.createDirectory(root.resolve("another-project"));
      var other = registry.resolve(otherRoot);
      var lifecycle = server.getBean(dev.mikoto2000.rei.application.session.SessionLifecycle.class);
      var router = server.getBean(ConversationInputRouter.class);
      var submitted = new java.util.concurrent.atomic.AtomicReference<AgentRunContext>();
      var shell =
          new dev.mikoto2000.rei.application.session.ShellConversationService(
              projects,
              lifecycle,
              (owner, text) -> {
                submitted.set(owner);
                router.submit(owner, text);
              });
      var command =
          new dev.mikoto2000.rei.ui.shell.ChatCommand(
              org.mockito.Mockito.mock(ChatExecutionService.class), null);
      command.setShellConversations(shell);
      var fixture = server.getBean(Fixture.class);
      var waiting = new java.util.concurrent.CountDownLatch(1);
      var switched = new java.util.concurrent.CountDownLatch(1);
      fixture.beforeHistorySearch =
          () -> {
            try {
              assertThat(fixture.inputs.getLast().getContents().contains(DECISION))
                  .as("older evidence is outside the first model request")
                  .isFalse();
            } finally {
              waiting.countDown();
            }
            try {
              assertThat(switched.await(8, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              throw new AssertionError(interrupted);
            }
          };
      try (var selected = shellClient.open()) {
        var session = lifecycle.create(home, "retained shell history");
        projects.selectSession(session.sessionId());
        var old = new AgentRunContext("old-shell", session.sessionId(), root, home.id());
        var turns = server.getBean(ConversationTurnStore.class);
        turns.start(
            old,
            KEYWORD
                + " "
                + DECISION
                + " "
                + "padding ".repeat(90)
                + CONDITION
                + " "
                + FIXTURE_SECRET
                + " tail"
                    .repeat(server.getBean(ContextCompressionProperties.class).getRecentTokens()),
            Instant.parse("2026-01-01T00:00:00Z"));
        turns.finish(old, ConversationTurnStore.Status.COMPLETED, "accepted earlier decision");
        assertThat(turns.readOriginals(session.sessionId()))
            .anyMatch(turn ->
                turn.runId().equals(old.runId())
                    && turn.completed()
                    && turn.request().contains(KEYWORD));

        var decoy = new AgentRunContext("other-shell", other, "chat:foreign");
        turns.start(decoy, KEYWORD + " DECOY", Instant.parse("2026-01-01T00:00:01Z"));
        turns.finish(decoy, ConversationTurnStore.Status.COMPLETED, "other project answer");
        assertThat(
                new picocli.CommandLine(command)
                    .execute("--mode", "EXCLUSIVE", "find the earlier decision"))
            .isZero();
        try {
          assertThat(waiting.await(8, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
          projects.cd(otherRoot.toString());
          projects.selectSession(decoy.conversationId());
        } finally {
          switched.countDown();
        }
        var owner = submitted.get();
        assertThat(owner.requestSource()).isEqualTo(AgentRunContext.RequestSource.SHELL);
        assertThat(owner.conversationId()).isEqualTo(session.sessionId());
        var deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        ConversationTurnStore.Turn row;
        do {
          row = turns.findRun(owner.conversationId(), owner.runId()).orElseThrow();
          if (row.status() != ConversationTurnStore.Status.RUNNING) break;
          Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        assertThat(row.completed()).isTrue();
        assertThat(row.assistantMessage()).contains("Decision and follow-up verified at turn:");
        assertThat(fixture.inputs).hasSize(3);
      }
    }
  }

  private org.springframework.context.ConfigurableApplicationContext start() {
    var app = new SpringApplication(Config.class);
    WebApplication.configure(app, "fixture-key");
    return app.run(
        "--rei.web.port=0",
        "--rei.data-dir=" + root,
        "--logging.config=classpath:web-test-logback.xml");
  }

  private static JsonNode submit(
      org.springframework.context.ConfigurableApplicationContext server,
      HttpClient client,
      String project,
      String session,
      String message)
      throws Exception {
    var body = JSON.createObjectNode().put("projectId", project).put("message", message);
    if (session != null) body.put("sessionId", session);
    var response = send(server, client, "/api/v1/chat", body.toString());
    assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(202);
    return parse(response.body());
  }

  private static String observedTurn(
      org.springframework.context.ConfigurableApplicationContext server,
      HttpClient client,
      String projectId,
      String sessionId,
      String message,
      String label,
      int expected)
      throws Exception {
    var fixture = server.getBean(Fixture.class);
    int before = fixture.inputs.size();
    var accepted = submit(server, client, projectId, sessionId, message);
    var response = events(server, client, accepted);
    String runId = accepted.path("runId").asText();
    var capture = server.getBean(InferenceInvestigationCapture.class);
    int calls = fixture.inputs.size() - before;
    assertThat(calls).isEqualTo(expected);
    assertThat(capture.starts(runId)).isEqualTo(expected);
    capture.save(
        label,
        capture.store().snapshot(projectId, sessionId, runId).orElseThrow(),
        Map.of("fakeCalls", calls));
    return response;
  }

  private static String events(
      org.springframework.context.ConfigurableApplicationContext server,
      HttpClient client,
      JsonNode run)
      throws Exception {
    String runId = run.path("runId").asText();
    var response = send(server, client, "/api/v1/runs/" + runId + "/events", null);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("agent.run.completed");
    // The completion event can arrive before RunService releases the session admission.
    var outcome = server.getBean(RunService.class).terminalOutcome(runId);
    assertThat(outcome.toCompletableFuture().get(20, TimeUnit.SECONDS))
        .isEqualTo(RunStatus.COMPLETED);
    return response.body();
  }

  private static HttpResponse<String> send(
      org.springframework.context.ConfigurableApplicationContext server,
      HttpClient client,
      String route,
      String body)
      throws Exception {
    String port = server.getEnvironment().getRequiredProperty("local.server.port");
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + route))
            .timeout(Duration.ofSeconds(20))
            .header("Authorization", "Bearer fixture-key");
    if (body != null)
      request
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body));
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static JsonNode parse(String body) {
    try {
      return JSON.readTree(body);
    } catch (java.io.IOException invalid) {
      throw new AssertionError("Fixture JSON invalid", invalid);
    }
  }

  private static String json(Object body) {
    try {
      return JSON.writeValueAsString(body);
    } catch (java.io.IOException invalid) {
      throw new AssertionError("Fixture JSON invalid", invalid);
    }
  }
}
