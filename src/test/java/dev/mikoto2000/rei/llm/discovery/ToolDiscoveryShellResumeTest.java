package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.ReiApplication;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.command.UserInputParser;
import dev.mikoto2000.rei.core.command.UserInputService;
import dev.mikoto2000.rei.core.project.ProjectClient;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.llm.ChatConnectionService;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.testsupport.JavaFixtureCommand;
import dev.mikoto2000.rei.ui.shell.RootCommand;
import dev.mikoto2000.rei.ui.shell.ShellProjectCommands;
import dev.mikoto2000.rei.web.WebApplication;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine;

@Tag("integration")
class ToolDiscoveryShellResumeTest {
  private static final String MODEL = "synthetic-resume-model";
  private static final String OTHER_MODEL = "synthetic-changed-model";
  private static final String KEY = "synthetic-resume-api-key";
  private static final String REQUEST = "synthetic-private-user-input";
  @TempDir Path directory;

  @Test
  void shellResumeRequiresAnIdentifiedAccountAndBillingRouteBeforeInference() throws Exception {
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
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/",
          exchange -> {
            requests.incrementAndGet();
            if (exchange.getRequestURI().getPath().equals("/alternative/v1/chat/completions"))
              alternativeRequests.incrementAndGet();
            respond(exchange);
          });
      server.start();
      try (var context = start(log, server.getAddress().getPort())) {
        var fixture = new ShellFixture(context, log, requests);
        fixture.assertHeld("initial", false);
        fixture.assertHeld("legacy discovery row", true);
        context.getBean(ChatConnectionService.class).select("alternative");
        fixture.assertHeld("changed destination", true);
        assertThat(requests).hasValue(0);
        assertThat(alternativeRequests).hasValue(0);
      } finally {
        server.stop(0);
      }
    }

    private static ConfigurableApplicationContext start(Path log, int port) {
      String loopback = "http://127.0.0.1:" + port;
      var arguments =
          new ArrayList<>(
              List.of(
                  "--spring.config.location=classpath:/application.yaml",
                  "--rei.web.bind-address=127.0.0.1",
                  "--rei.web.port=0",
                  "--logging.file.name=" + log,
                  // The fixture's only inference destinations are on loopback.
                  "--rei.tool-permission.auto-approve=READ,NETWORK_WRITE,EXTERNAL_SIDE_EFFECT",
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

    private static void respond(HttpExchange exchange) throws IOException {
      try (exchange) {
        exchange.getRequestBody().readAllBytes();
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
  }
}
