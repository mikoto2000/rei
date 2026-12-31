package dev.mikoto2000.rei.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.CheckpointReconciler;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** 再開用の記録HTTP通信Smokeの結果と状態の契約を検証するテスト。 */
@Tag("integration")
class CheckpointHttpSmokeTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** 検証対象に必要な依存先と設定を組み立てるテスト用構成。 */
  @Configuration(proxyBeanMethods = false)
  @Import({
    WebApiConfiguration.class,
    SecurityConfig.class,
    ChatController.class,
    RunController.class,
    CheckpointController.class,
    CheckpointHistoryController.class,
    ApiExceptionHandler.class,
    PersistentCheckpointRepository.class,
    PersistentCheckpointService.class,
    CheckpointProperties.class
  })
  @ImportAutoConfiguration({
    org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration
        .class,
    org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration.class,
    org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration.class,
    org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration.class
  })
  static class Config {
    /** {@code clock} の条件を再現するための補助情報を返す。 */
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }

    /** {@code events} の条件を再現するための補助情報を返す。 */
    @Bean
    AgentEventFactory events(Clock clock) {
      return new AgentEventFactory(clock);
    }

    /** {@code bus} の条件を再現するための補助情報を返す。 */
    @Bean
    InMemoryAgentEventBus bus() {
      return new InMemoryAgentEventBus();
    }

    /** {@code cancellation} の条件を再現するための補助情報を返す。 */
    @Bean
    CommandCancellationService cancellation() {
      return new CommandCancellationService();
    }

    /** {@code executor} の条件を再現するための補助情報を返す。 */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService executor() {
      return Executors.newVirtualThreadPerTaskExecutor();
    }

    /** {@code terminal} の条件を再現するための補助情報を返す。 */
    @Bean
    CompletableFuture<String> terminal() {
      return new CompletableFuture<>();
    }

    /** 検証で使用する取得元を、指定された条件に合わせて用意する。 */
    @Bean(name = "memoryConsolidationDataSource")
    javax.sql.DataSource source(@Value("${rei.data-dir}") String directory) {
      var source = new org.sqlite.SQLiteDataSource();
      source.setUrl("jdbc:sqlite:" + Path.of(directory).resolve("checkpoint.db"));
      return source;
    }

    /** {@code reconciler} の条件を再現するための補助情報を返す。 */
    @Bean
    CheckpointReconciler reconciler() {
      return new CheckpointReconciler(null);
    }

    /** {@code working} の条件を再現するための補助情報を返す。 */
    @Bean
    dev.mikoto2000.rei.core.working.WorkingSet working() {
      return new dev.mikoto2000.rei.core.working.WorkingSet();
    }

    @Bean
    dev.mikoto2000.rei.modeloptions.CurrentChatSelection connections() {
      return new dev.mikoto2000.rei.modeloptions.CurrentChatSelection() {
        @Override
        public dev.mikoto2000.rei.llm.RunLlmConnection captureCurrentChat() {
          return fixtureConnection("fixture-current-model");
        }

        @Override
        public dev.mikoto2000.rei.modeloptions.AcceptedRunOptions captureSavedChat(
            dev.mikoto2000.rei.modeloptions.AcceptedRunOptions saved) {
          return fixtureConnection("fixture-original-model");
        }
      };
    }

    private static dev.mikoto2000.rei.llm.RunLlmConnection fixtureConnection(String model) {
      return new dev.mikoto2000.rei.llm.RunLlmConnection(
          "fixture",
          true,
          dev.mikoto2000.rei.llm.LlmProvider.CHATGPT_PLAN,
          dev.mikoto2000.rei.llm.LlmAuthentication.CHATGPT_OAUTH,
          "fixture-account",
          "fixture-registration",
          new dev.mikoto2000.rei.llm.ResolvedLlmEndpoint(
              "fixture",
              1,
              dev.mikoto2000.rei.llm.LlmApiType.RESPONSES,
              "https://api.openai.com/v1",
              "chat-endpoint:fixture",
              model,
              new dev.mikoto2000.rei.llm.LlmCapabilities(
                  dev.mikoto2000.rei.llm.ReasoningReplayMode.ENCRYPTED, null),
              null,
              null,
              java.time.Duration.ofSeconds(20)),
          java.util.Map.of(),
          java.util.Map.of());
    }

    /** {@code router} の条件を再現するための補助情報を返す。 */
    @Bean
    ConversationInputRouter router(
        ExecutorService executor,
        PersistentCheckpointService checkpoints,
        InMemoryAgentEventBus bus,
        AgentEventFactory events,
        CompletableFuture<String> terminal,
        dev.mikoto2000.rei.core.working.WorkingSet working,
        dev.mikoto2000.rei.conversation.ConversationTurnStore turns) {
      return new ConversationInputRouter(
          executor,
          (owner, prompt, input) -> {
            try {
              var scope = AgentRunScope.open(owner);
              try (scope) {
                turns.start(owner, prompt);
                checkpoints.start(owner, prompt);
                bus.publish(events.runStarted(owner.runId(), "smoke", null));
                if (checkpoints.context(owner.runId()).isEmpty()) {
                  checkpoints.preserveResults(
                      owner,
                      java.util.List.of(),
                      new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
                          null,
                          null,
                          0,
                          0,
                          0,
                          null,
                          null,
                          fixtureConnection("fixture-original-model")));
                  bus.publishBoundary(events.toolStarted("write", "writeMultiFile", "artifact"));
                  try {
                    Files.writeString(
                        owner.projectRoot().resolve("artifact.txt"), "before interruption");
                  } catch (java.io.IOException e) {
                    throw new RuntimeException(e);
                  }
                  working.recordRead(owner.projectRoot().resolve("artifact.txt"));
                  bus.publishBoundary(
                      events.toolCompleted("write", "writeMultiFile", 0, "artifact saved"));
                  bus.publishBoundary(
                      events.toolStarted(
                          "external",
                          "deploy",
                          "simulated in-flight operation; no real deployment"));
                  turns.finish(
                      owner,
                      dev.mikoto2000.rei.conversation.ConversationTurnStore.Status.CANCELLED);
                  checkpoints.finish(owner, "CANCELLED");
                  bus.publish(events.runCancelled(owner.runId(), null));
                } else {
                  // Resume's safe inspection path, with no repeat of the unknown operation.
                  bus.publishBoundary(events.toolStarted("read", "readMultiFile", "artifact"));
                  bus.publishBoundary(
                      events.toolCompleted("read", "readMultiFile", 0, "artifact inspected"));
                  turns.finish(
                      owner,
                      dev.mikoto2000.rei.conversation.ConversationTurnStore.Status.COMPLETED);
                  checkpoints.finish(owner, "COMPLETED");
                  bus.publish(events.runCompleted(owner.runId(), 0));
                }
                terminal.complete(owner.runId());
              }
            } catch (Throwable error) {
              terminal.completeExceptionally(error);
              throw error;
            }
          });
    }
  }

  /** Web APIによる操作で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void httpAppRestartStateChangeInspectResumeAndAuthentication() throws Exception {
    String project = null, task = null, previousRun = null;
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    for (int restart = 0; restart < 2; restart++) {
      var application = new SpringApplication(Config.class);
      WebApplication.configure(application, "checkpoint-smoke-key");
      try (var context =
              application.run(
                  "--rei.data-dir=" + root,
                  "--rei.web.port=0",
                  "--logging.config=classpath:web-test-logback.xml");
          var client = HttpClient.newHttpClient()) {
        int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
        String history = "/api/v1/checkpoints/history";
        assertEquals(401, request(client, port, history + "/status", null, false).statusCode());
        assertEquals(
            401,
            request(client, port, history + "/cleanup", "{\"apply\":true}", false).statusCode());
        assertEquals(200, request(client, port, history + "/status", null, true).statusCode());
        assertEquals(200, request(client, port, history + "/cleanup", null, true).statusCode());
        assertEquals(400, request(client, port, history + "/cleanup", "{}", true).statusCode());
        assertEquals(
            400,
            request(client, port, history + "/cleanup", "{\"apply\":false}", true).statusCode());
        assertEquals(
            400,
            request(
                    client,
                    port,
                    history + "/cleanup",
                    "{\"apply\":true,\"unexpected\":true}",
                    true)
                .statusCode());
        if (restart == 0) {
          project = context.getBean(ProjectRegistry.class).resolve(root).id();
          var result =
              request(
                  client,
                  port,
                  "/api/v1/chat",
                  "{\"projectId\":\"" + project + "\",\"message\":\"long task\"}",
                  true);
          assertEquals(202, result.statusCode());
          previousRun = json.readTree(result.body()).path("runId").asText();
          assertEquals(
              previousRun, context.getBean(CompletableFuture.class).get(10, TimeUnit.SECONDS));
          task =
              context
                  .getBean(PersistentCheckpointRepository.class)
                  .list(project)
                  .getFirst()
                  .taskId();
        } else {
          String base = "/api/v1/projects/" + project + "/checkpoints";
          assertEquals(401, request(client, port, base, null, false).statusCode());
          var listed = request(client, port, base, null, true);
          assertEquals(200, listed.statusCode());
          var checkpoint = json.readTree(listed.body()).get(0);
          assertEquals(task, checkpoint.path("taskId").asText());
          var inspection = request(client, port, base + "/" + task + "/reconciliation", null, true);
          assertEquals(200, inspection.statusCode());
          var check = json.readTree(inspection.body());
          assertFalse(check.path("changed").isEmpty());
          assertEquals("CONFIRMATION_REQUIRED", check.path("decision").asText());
          assertFalse(context.getBean(CompletableFuture.class).isDone());
          String resume = "{\"expectedRevision\":" + checkpoint.path("revision").longValue() + "}";
          var held =
              request(
                  client,
                  port,
                  base + "/" + task + "/resume",
                  resume.replace("{", "{\"current\":true,"),
                  true);
          assertEquals(409, held.statusCode());
          assertEquals(
              "OPERATION_REVIEW_REQUIRED",
              json.readTree(held.body()).path("reason").asText(),
              held::body);
          assertFalse(context.getBean(CompletableFuture.class).isDone());
          var accepted = request(client, port, base + "/" + task + "/resume", resume, true);
          assertEquals(202, accepted.statusCode(), accepted::body);
          var receipt = json.readTree(accepted.body());
          assertEquals("RESTORE_ACCEPTED", receipt.path("recoveryRoute").asText());
          String resumed = receipt.path("runId").asText();
          assertNotEquals(previousRun, resumed);
          assertEquals(resumed, context.getBean(CompletableFuture.class).get(10, TimeUnit.SECONDS));
          var saved = context.getBean(PersistentCheckpointRepository.class).get(project, task);
          assertEquals(previousRun, saved.resumedFromRunId());
          assertFalse(context.getBean(PersistentCheckpointRepository.class).leased(project, task));
          assertEquals(
              "changed after interruption", Files.readString(root.resolve("artifact.txt")));
          assertEquals(
              1,
              saved.operations().stream()
                  .filter(o -> o.status() == PersistentCheckpoint.OperationStatus.UNKNOWN)
                  .count());
        }
      }
      if (restart == 0)
        Files.writeString(root.resolve("artifact.txt"), "changed after interruption");
    }
  }

  /** 検証で使用する要求を、指定された条件に合わせて用意する。 */
  private HttpResponse<String> request(
      HttpClient client, int port, String path, String body, boolean authenticated)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .timeout(java.time.Duration.ofSeconds(20));
    if (authenticated) request.header("Authorization", "Bearer checkpoint-smoke-key");
    if (body != null)
      request
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body));
    else request.GET();
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
