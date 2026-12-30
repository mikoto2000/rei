package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.ReiApplication;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.application.session.ShellConversationService;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunContext.Mode;
import dev.mikoto2000.rei.core.command.UserInputParser;
import dev.mikoto2000.rei.core.command.UserInputService;
import dev.mikoto2000.rei.core.project.ProjectClient;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventBus;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ToolCompletedPayload;
import dev.mikoto2000.rei.llm.ChatConnectionService;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.testsupport.JavaFixtureCommand;
import dev.mikoto2000.rei.ui.shell.RootCommand;
import dev.mikoto2000.rei.ui.shell.ShellAgentEventRenderer;
import dev.mikoto2000.rei.ui.shell.ShellEventOutput;
import dev.mikoto2000.rei.ui.shell.ShellProjectCommands;
import dev.mikoto2000.rei.web.WebApplication;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import picocli.CommandLine;

@Tag("integration")
class ToolDiscoveryShellResumeTest {
  private static final String MODEL = "synthetic-resume-model";
  private static final String OTHER_MODEL = "synthetic-changed-model";
  private static final String EXPLICIT_URL =
      "http://synthetic-user:synthetic-password@127.0.0.1:1/v1?token=synthetic-token";
  private static final String KEY = "synthetic-resume-api-key";
  private static final String REQUEST = "synthetic-private-user-input";
  private static final String WARNING = "Saved tool endpoint or mode is incompatible. ";
  private static final String UNAVAILABLE = "Changed settings could not be identified";
  private static final String TIMEOUT = "timeout (saved=PT17S, current=PT19S)";
  private static final String MODE = "mode (saved=READ_ONLY, current=EXCLUSIVE)";

  @TempDir Path directory;

  @Test
  void shellResumeRequiresAnIdentifiedAccountAndBillingRouteBeforeInference() throws Exception {
    runWorker();
  }

  @Test
  void shellChatAndResumeHandleDiscoveryStoreContentionAndDiagnoseSettings() throws Exception {
    runWorker();
  }

  private void runWorker() throws Exception {
    var output = directory.resolve("worker.log");
    var builder =
        new ProcessBuilder(
                JavaFixtureCommand.command(directory, Worker.class, directory.toString()))
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile());
    builder
        .environment()
        .keySet()
        .removeIf(name -> {
          String upper = name.toUpperCase(Locale.ROOT);
          return upper.startsWith("REI_")
              || upper.startsWith("SPRING_")
              || upper.startsWith("OPENAI_")
              || List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(upper);
        });
    builder.environment().put("REI_DATA_DIR", directory.resolve("data").toString());
    builder
        .environment()
        .put(
            "JDK_JAVA_OPTIONS",
            "--enable-native-access=ALL-UNNAMED -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8");
    var child = builder.start();
    try {
      assertThat(child.waitFor(140, TimeUnit.SECONDS)).as("fixture JVM finished").isTrue();
      if (child.exitValue() != 0) {
        var log = directory.resolve("rei.log");
        var appLog =
            Files.exists(log)
                ? String.join(
                    "\n",
                    Files.readAllLines(log).stream()
                        .filter(line -> !line.startsWith("\t"))
                        .distinct()
                        .limit(40)
                        .toList())
                : "";
        org.junit.jupiter.api.Assertions.fail(
            new String(Files.readAllBytes(output), StandardCharsets.UTF_8) + "\n" + appLog);
      }
    } finally {
      if (child.isAlive()) child.destroyForcibly();
    }
  }

  public static class Worker {
    public static void main(String[] args) {
      try {
        verify(args);
      } catch (Throwable failure) {
        failure.printStackTrace(System.err);
        System.exit(1);
      }
      // The OpenAI streaming SDK can keep a non-daemon thread after the application closes.
      System.exit(0);
    }

    private static void verify(String[] args) throws Exception {
      var directory = Path.of(args[0]);
      var log = directory.resolve("rei.log");
      var data = directory.resolve("data");
      assertThat(System.getenv("REI_DATA_DIR")).isEqualTo(data.toString());
      System.setProperty("rei.data-dir", data.toString());
      System.setProperty("spring.devtools.restart.enabled", "false");

      var requests = new AtomicInteger();
      var alternativeRequests = new AtomicInteger();
      var toolTurns = new AtomicInteger();
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/",
          exchange -> {
            requests.incrementAndGet();
            if (exchange.getRequestURI().getPath().equals("/alternative/v1/chat/completions"))
              alternativeRequests.incrementAndGet();
            respond(exchange, toolTurns.getAndUpdate(turn -> Math.max(0, turn - 1)));
          });
      server.start();
      try (var collisions = new ToolDiscoveryShellSaveCollision();
          var context = start(log, server.getAddress().getPort(), collisions)) {
        var fixture = new ShellFixture(context, log, requests);
        fixture.assertHeld("initial", false);
        fixture.assertHeld("legacy discovery row", true);
        context.getBean(ChatConnectionService.class).select("alternative");
        fixture.assertHeld("changed destination", true);
        assertThat(requests).hasValue(0);
        assertThat(alternativeRequests).hasValue(0);
        context.getBean(ChatConnectionService.class).select("initial");
        fixture.verifyChat(directory, collisions, toolTurns);
        var baseline = fixture.resume("initial checkpoint", null, null);
        assertThat(baseline.endpoint()).isEqualTo(ToolDiscovery.hash(MODEL + "||PT17S|EXCLUSIVE"));
        var inherit = collisions.newLock(1);
        fixture.resume("same settings with inheritance contention", baseline, null, inherit::arm);
        assertThat(inherit.failures()).isOne();
        fixture.resume("legacy match", withDiagnostics(baseline, null), null);

        var connections = context.getBean(ChatConnectionService.class);
        connections.select("model");
        fixture.resume("model", baseline, "Changed settings: model");
        connections.select("timeout");
        fixture.resume("timeout", baseline, "Changed settings: " + TIMEOUT);
        connections.select("initial");

        var explicitUrl =
            new ToolDiscoveryEndpoint(
                MODEL, Mode.EXCLUSIVE, true, EXPLICIT_URL, Duration.ofSeconds(17));
        fixture.resume(
            "explicit baseUrl", withEndpoint(baseline, explicitUrl), "Changed settings: baseUrl");
        var readOnly =
            new ToolDiscoveryEndpoint(MODEL, Mode.READ_ONLY, true, "", Duration.ofSeconds(17));
        fixture.resume("mode", withEndpoint(baseline, readOnly), "Changed settings: " + MODE);

        var changed =
            new ToolDiscoveryEndpoint(
                OTHER_MODEL, Mode.READ_ONLY, true, EXPLICIT_URL, Duration.ofSeconds(19));
        var multiple = withEndpoint(baseline, changed);
        fixture.resume(
            "multiple fields",
            multiple,
            "Changed settings: model, " + MODE + ", baseUrl, timeout (saved=PT19S, current=PT17S)");
        fixture.resume("legacy mismatch", withDiagnostics(multiple, null), UNAVAILABLE);
        var malformed = (ObjectNode) multiple.endpointDiagnostics().deepCopy();
        malformed.put("timeout", REQUEST);
        fixture.resume("malformed mismatch", withDiagnostics(multiple, malformed), UNAVAILABLE);
        fixture.resume("malformed match", withDiagnostics(baseline, malformed), null);
        var malformedMode = (ObjectNode) multiple.endpointDiagnostics().deepCopy();
        malformedMode.put("mode", REQUEST);
        fixture.resume("unknown mode", withDiagnostics(multiple, malformedMode), UNAVAILABLE);
        var future = (ObjectNode) multiple.endpointDiagnostics().deepCopy();
        future.put("version", 100);
        fixture.resume("future diagnostics", withDiagnostics(multiple, future), UNAVAILABLE);

        connections.select("alternative");
        fixture.resume("real connection URL only", baseline, null);
        assertThat(alternativeRequests).hasValue(1);
      } finally {
        server.stop(0);
      }
    }

    private static ConfigurableApplicationContext start(
        Path log, int port, ToolDiscoveryShellSaveCollision collisions) {
      String loopback = "http://127.0.0.1:" + port;
      var arguments =
          new ArrayList<>(
              List.of(
                  "--spring.config.location=classpath:/application.yaml",
                  "--rei.web.bind-address=127.0.0.1",
                  "--rei.web.port=0",
                  "--logging.file.name=" + log,
                  // The fixture's only inference destinations are on loopback.
                  "--rei.tool-permission.auto-approve=READ,LOCAL_WRITE,NETWORK_WRITE,EXTERNAL_SIDE_EFFECT",
                  "--rei.embedding.enabled=false",
                  "--rei.skills.enabled=false",
                  "--rei.google.token-refresh.enabled=false",
                  "--rei.llm.tool-discovery.enabled=true",
                  "--spring.ai.openai.api-key=" + KEY,
                  "--spring.ai.openai.base-url=" + loopback,
                  "--rei.llm.features.chat.active=initial"));
      endpoint(arguments, "initial", loopback + "/v1", MODEL, "17s");
      endpoint(arguments, "model", loopback + "/v1", OTHER_MODEL, "17s");
      endpoint(arguments, "timeout", loopback + "/v1", MODEL, "19s");
      endpoint(arguments, "alternative", loopback + "/alternative/v1", MODEL, "17s");
      var application = new SpringApplication(ReiApplication.class);
      WebApplication.configure(application, KEY);
      application.addInitializers(app -> app.getBeanFactory().addBeanPostProcessor(collisions));
      return application.run(arguments.toArray(String[]::new));
    }

    private static void endpoint(
        List<String> arguments, String id, String url, String model, String timeout) {
      String prefix = "--rei.llm.features.chat.endpoints." + id + ".";
      arguments.addAll(
          List.of(
              prefix + "provider=openai-compatible",
              prefix + "api=chat-completions",
              prefix + "authentication=api-key",
              prefix + "api-key=" + KEY,
              prefix + "base-url=" + url,
              prefix + "model=" + model,
              prefix + "request-timeout=" + timeout,
              prefix + "server-capabilities.chat-completions=supported",
              prefix + "server-capabilities.streaming=supported",
              prefix + "server-capabilities.function-calling=supported",
              prefix + "model-capabilities.function-calling=supported"));
    }

    private static void respond(HttpExchange exchange, int toolTurn) throws IOException {
      try (exchange) {
        if (!("Bearer " + KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
          exchange.sendResponseHeaders(401, -1);
          return;
        }
        exchange.getRequestBody().readAllBytes();
        if (toolTurn > 0) {
          respondWithTool(exchange, toolTurn);
          return;
        }
        var body =
            """
            data: {"id":"fixture","object":"chat.completion.chunk","created":1,"model":"reply","choices":[{"index":0,"delta":{"role":"assistant","content":"Done."},"finish_reason":null}]}

            data: {"id":"fixture","object":"chat.completion.chunk","created":1,"model":"reply","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

            data: [DONE]

            """
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      }
    }

    private static void respondWithTool(HttpExchange exchange, int turn) throws IOException {
      var json = new ObjectMapper();
      var envelope =
          json.createObjectNode()
              .put("id", "tool-" + turn)
              .put("object", "chat.completion.chunk")
              .put("created", 1)
              .put("model", MODEL);
      var choice = envelope.putArray("choices").addObject().put("index", 0);
      var tool =
          choice
              .putObject("delta")
              .put("role", "assistant")
              .putArray("tool_calls")
              .addObject()
              .put("index", 0)
              .put("id", "call-" + turn)
              .put("type", "function")
              .putObject("function");
      if (turn == 2) {
        tool.put("name", "searchTools")
            .put("arguments", "{\"query\":\"proposeTextChangeSet\",\"maxResults\":1}");
      } else {
        tool.put("name", "proposeTextChangeSet")
            .put(
                "arguments",
                """
                {"request":{"path":"fixture.txt","expectedText":"original","replacement":"replacement"}}
                """);
      }
      choice.put("finish_reason", "tool_calls");
      var body = ("data: " + envelope + "\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
    }
  }

  private static ToolDiscoveryStore.Saved withEndpoint(
      ToolDiscoveryStore.Saved saved, ToolDiscoveryEndpoint endpoint) {
    return new ToolDiscoveryStore.Saved(
        saved.availability(),
        saved.definitions(),
        endpoint.fingerprint(),
        saved.references(),
        saved.unresolved(),
        saved.requestDefinitions(),
        endpoint.diagnostics(),
        saved.replayBinding());
  }

  private static ToolDiscoveryStore.Saved withDiagnostics(
      ToolDiscoveryStore.Saved saved, JsonNode diagnostics) {
    return new ToolDiscoveryStore.Saved(
        saved.availability(),
        saved.definitions(),
        saved.endpoint(),
        saved.references(),
        saved.unresolved(),
        saved.requestDefinitions(),
        diagnostics,
        saved.replayBinding());
  }

  private static final class ShellFixture {
    private final ConfigurableApplicationContext context;
    private final Path log;
    private final AtomicInteger requests;
    private final ProjectService projects;
    private final ProjectClient client;
    private final ProjectContext project;
    private final ToolDiscoveryStore store;

    ShellFixture(ConfigurableApplicationContext context, Path log, AtomicInteger requests) {
      this.context = context;
      this.log = log;
      this.requests = requests;
      projects = context.getBean(ProjectService.class);
      client = projects.newClient();
      try (var scope = client.open()) {
        project = projects.currentContext();
      }
      store = context.getBean(ToolDiscoveryStore.class);
    }

    void assertHeld(String label, boolean legacyDiscovery) throws Exception {
      var session = context.getBean(SessionLifecycle.class).create(project, "Resume fixture");
      var owner =
          new AgentRunContext(
              UUID.randomUUID().toString(), session.sessionId(), project.root(), project.id());
      var checkpoints = context.getBean(PersistentCheckpointService.class);
      checkpoints.start(owner, REQUEST);
      checkpoints.preserveResults(
          owner,
          List.of(),
          new RunExecutionContext.ProgressState(
              null, new OutputLimitRunBudget.Snapshot(0, 0, 0, false), 0, 0, 0));
      var task = checkpoints.activeParentTask(owner);
      checkpoints.finish(owner, "INTERRUPTED");
      if (legacyDiscovery)
        store.save(
            owner,
            new ToolDiscoveryStore.Saved(
                new RunToolAvailability.Saved(java.util.Map.of(), 0, 0),
                java.util.Map.of(),
                "synthetic-old-binding",
                java.util.Map.of(),
                java.util.Set.of()));

      int logStart = Files.readString(log).length();
      var shellOutput = new StringWriter();
      var writer = new PrintWriter(shellOutput, true);
      var root = context.getBean(RootCommand.class);
      var shell = new CommandLine(root, context.getBean(CommandLine.IFactory.class));
      root.configureCommands(shell);
      shell.setExecutionStrategy(shell.getExecutionStrategy()::execute);
      shell.setOut(writer);
      shell.setErr(writer);
      ShellProjectCommands.configure(shell, projects, client, null);
      var input = new UserInputService(new UserInputParser()).interpret("/resume " + task);
      assertThat(shell.execute(input.arguments())).as("%s: %s", label, shellOutput).isEqualTo(2);
      assertThat(shellOutput.toString()).contains("アカウントと課金経路を確認できません");
      assertThat(checkpoints.get(project.id(), task).runId()).isEqualTo(owner.runId());
      assertThat(requests).hasValue(0);
      assertThat(Files.readString(log).substring(logStart))
          .contains("route=CONNECTION_CONFIRMATION_REQUIRED reason=DESTINATION_UNVERIFIED")
          .doesNotContain(KEY, REQUEST, "http://127.0.0.1");
    }

    void verifyChat(
        Path directory, ToolDiscoveryShellSaveCollision collisions, AtomicInteger toolTurns)
        throws Exception {
      assertThat(project.root()).isEqualTo(directory);
      var file = Files.writeString(directory.resolve("fixture.txt"), "original");

      String blockedSession = newChat("blocked discovery");
      var blocked = collisions.newLock(3);
      int before = requests.get();
      var blockedTools = new AtomicInteger();
      var failed =
          execute(
              "/chat --mode EXCLUSIVE " + REQUEST,
              blockedSession,
              event -> {
                if (event.type() == AgentEventType.TOOL_STARTED) blockedTools.incrementAndGet();
              },
              blocked::arm);
      assertThat(failed.event().type()).isEqualTo(AgentEventType.AGENT_RUN_FAILED);
      assertThat(failed.output()).contains("[agent] failed: [database_busy]");
      assertThat(requests).hasValue(before);
      assertThat(blockedTools).hasValue(0);
      assertThat(blocked.failures()).isEqualTo(3);
      assertThat(discoveryRows(failed.event().runId())).isZero();

      int baseline = runToolChat("control", toolTurns, null);
      var afterCall = collisions.newLock(1);
      assertThat(runToolChat("afterCall contention", toolTurns, afterCall)).isEqualTo(baseline);
      assertThat(afterCall.failures()).isOne();
      assertThat(Files.readString(file)).isEqualTo("original");
    }

    private int runToolChat(
        String label, AtomicInteger toolTurns, ToolDiscoveryShellSaveCollision.Lock afterCall)
        throws Exception {
      String session = newChat(label);
      int before = requests.get();
      int proposalsBefore = proposals();
      var completed = new AtomicInteger();
      toolTurns.set(2);
      var result =
          execute(
              "/chat --mode EXCLUSIVE " + REQUEST,
              session,
              event -> {
                if (event.payload() instanceof ToolCompletedPayload tool
                    && tool.toolName().equals("proposeTextChangeSet")) {
                  completed.incrementAndGet();
                  if (afterCall != null) afterCall.arm();
                }
              },
              () -> {});
      assertThat(result.event().type())
          .as("%s: %s", label, result.output())
          .isEqualTo(AgentEventType.AGENT_RUN_COMPLETED);
      assertThat(completed).hasValue(1);
      assertThat(proposals() - proposalsBefore).isOne();
      assertThat(discoveryRows(result.event().runId())).isOne();
      assertThat(requests.get() - before).isEqualTo(3);
      return requests.get() - before;
    }

    private int discoveryRows(String run) {
      return database()
          .sql("SELECT count(*) FROM tool_discovery_runs WHERE run=?")
          .param(run)
          .query(Integer.class)
          .single();
    }

    private int proposals() {
      return database().sql("SELECT count(*) FROM text_change_sets").query(Integer.class).single();
    }

    private JdbcClient database() {
      return JdbcClient.create(
          context.getBean("memoryConsolidationDataSource", javax.sql.DataSource.class));
    }

    private String newChat(String title) {
      try (var scope = client.open()) {
        return context.getBean(ShellConversationService.class).newConversation(title).sessionId();
      }
    }

    ToolDiscoveryStore.Saved resume(String label, ToolDiscoveryStore.Saved saved, String warning)
        throws Exception {
      return resume(label, saved, warning, () -> {});
    }

    ToolDiscoveryStore.Saved resume(
        String label, ToolDiscoveryStore.Saved saved, String warning, Runnable beforeDispatch)
        throws Exception {
      var session = context.getBean(SessionLifecycle.class).create(project, "Resume fixture");
      var owner =
          new AgentRunContext(
              UUID.randomUUID().toString(), session.sessionId(), project.root(), project.id());
      var checkpoints = context.getBean(PersistentCheckpointService.class);
      checkpoints.start(owner, REQUEST);
      checkpoints.preserveResults(
          owner,
          List.of(),
          new RunExecutionContext.ProgressState(
              null, new OutputLimitRunBudget.Snapshot(0, 0, 0, false), 0, 0, 0));
      var task = checkpoints.activeParentTask(owner);
      checkpoints.finish(owner, "INTERRUPTED");
      if (saved != null) store.save(owner, saved);

      int before = requests.get();
      int logStart = Files.readString(log).length();
      var result = execute("/resume " + task, owner.conversationId(), event -> {}, beforeDispatch);
      var outcome = result.event();
      String shellOutput = result.output();

      String logs = Files.readString(log).substring(logStart);
      var warnings = logs.lines().filter(line -> line.contains(WARNING)).toList();
      if (warning == null) {
        assertThat(outcome.type())
            .as("%s: %s", label, shellOutput)
            .isEqualTo(AgentEventType.AGENT_RUN_COMPLETED);
        assertThat(requests.get() - before).as(label).isOne();
        assertThat(warnings).as(label).isEmpty();
      } else {
        assertThat(outcome.type()).as(label).isEqualTo(AgentEventType.AGENT_RUN_FAILED);
        assertThat(shellOutput.toString()).as(label).contains("[agent] failed: [invalid_state]");
        assertThat(requests.get() - before).as(label).isZero();
        assertThat(warnings)
            .as(label)
            .singleElement()
            .satisfies(line -> {
              assertThat(line).contains("WARN").endsWith(WARNING + warning);
            });
        assertThat(logs)
            .doesNotContain(
                MODEL,
                OTHER_MODEL,
                KEY,
                EXPLICIT_URL,
                "synthetic-user",
                "synthetic-password",
                "synthetic-token",
                REQUEST,
                saved.endpoint(),
                "\"endpointDiagnostics\"",
                "http://127.0.0.1");
        if (saved.endpointDiagnostics() != null) {
          assertThat(logs)
              .doesNotContain(
                  saved.endpointDiagnostics().path("modelDigest").asText(),
                  saved.endpointDiagnostics().path("baseUrlDigest").asText(),
                  saved.endpointDiagnostics().path("salt").asText());
        }
      }
      System.out.println("Verified " + label);
      var resumed =
          new AgentRunContext(
              outcome.runId(), owner.conversationId(), owner.projectRoot(), owner.projectId());
      return store.load(resumed).orElseThrow();
    }

    private record ShellOutcome(AgentEvent event, String output) {}

    private ShellOutcome execute(
        String command, String session, Consumer<AgentEvent> tap, Runnable beforeDispatch)
        throws Exception {
      var shellOutput = new StringWriter();
      var writer = new PrintWriter(shellOutput, true);
      var terminal = new CompletableFuture<AgentEvent>();
      var renderer =
          new ShellAgentEventRenderer(
              new ShellEventOutput() {
                @Override
                public void print(String text) {
                  writer.print(text);
                }

                @Override
                public void println(String text) {
                  writer.println(text);
                }

                @Override
                public void flush() {
                  writer.flush();
                }
              });
      var subscription =
          context
              .getBean(AgentEventBus.class)
              .subscribe(event -> {
                if (!session.equals(event.sessionId())) return;
                tap.accept(event);
                renderer.onEvent(event);
                if (event.type() == AgentEventType.AGENT_RUN_FAILED
                    || event.type() == AgentEventType.AGENT_RUN_COMPLETED
                    || event.type() == AgentEventType.AGENT_RUN_CANCELLED) terminal.complete(event);
              });

      try {
        var root = context.getBean(RootCommand.class);
        var shell = new CommandLine(root, context.getBean(CommandLine.IFactory.class));
        root.configureCommands(shell);
        shell.setExecutionStrategy(shell.getExecutionStrategy()::execute);
        shell.setOut(writer);
        shell.setErr(writer);
        ShellProjectCommands.configure(shell, projects, client, null);
        var input = new UserInputService(new UserInputParser()).interpret(command);
        beforeDispatch.run();
        assertThat(shell.execute(input.arguments())).as("%s: %s", command, shellOutput).isZero();
        return new ShellOutcome(terminal.get(25, TimeUnit.SECONDS), shellOutput.toString());
      } finally {
        subscription.unsubscribe();
      }
    }
  }
}
