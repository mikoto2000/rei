package dev.mikoto2000.rei.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.event.AgentEventBus;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.ErrorInformation;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.sqlite.SQLiteDataSource;

/** 並行チャットHTTP通信の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ConcurrentChatHttpTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path directory;

  /** 検証条件を再現するための制御。 */
  static class Control {
    /** 検証に使う開始、解放。 */
    final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
  }

  /** 検証対象に必要な依存先と設定を組み立てるテスト用構成。 */
  @Configuration(proxyBeanMethods = false)
  @Import(WebApiIntegrationTest.Config.class)
  static class Config {
    /** {@code control} の条件を再現するための補助情報を返す。 */
    @Bean
    Control control() {
      return new Control();
    }

    /** {@code data} の条件を再現するための補助情報を返す。 */
    @Bean("memoryConsolidationDataSource")
    javax.sql.DataSource data(
        @org.springframework.beans.factory.annotation.Value("${rei.data-dir}") String path) {
      var source = new SQLiteDataSource();
      source.setUrl("jdbc:sqlite:" + Path.of(path).resolve("runs.db"));
      return source;
    }

    /** {@code concurrentRouter} の条件を再現するための補助情報を返す。 */
    @Bean
    @Primary
    ConversationInputRouter concurrentRouter(
        ExecutorService executor,
        AgentEventBus bus,
        AgentEventFactory events,
        CommandCancellationService cancellation,
        ConversationTurnStore turns,
        dev.mikoto2000.rei.application.run.RunRegistry registry,
        Control control) {
      var router =
          new ConversationInputRouter(
              executor,
              (owner, prompt, input) -> {
                var binding = AgentRunScope.open(owner);
                try (binding) {
                  cancellation.begin(Thread.currentThread());
                  turns.start(owner, prompt);
                  bus.publish(
                      events.runStarted(owner.runId(), "fixture", null).withOwnership(owner));
                  try {
                    if (prompt.equals("long task")) {
                      control.started.countDown();
                      control.release.await();
                    }
                    input.discardAndFinish();
                    if (prompt.equals("failure")) {
                      turns.finish(owner, ConversationTurnStore.Status.FAILED);
                      bus.publish(
                          events
                              .runFailed(
                                  owner.runId(),
                                  new ErrorInformation("FixtureFailure", "failed", null))
                              .withOwnership(owner));
                    } else {
                      turns.finish(owner, ConversationTurnStore.Status.COMPLETED, "answer");
                      bus.publish(events.runCompleted(owner.runId(), 1).withOwnership(owner));
                    }
                  } catch (InterruptedException stopped) {
                    input.discardAndFinish();
                    turns.finish(owner, ConversationTurnStore.Status.CANCELLED);
                    bus.publish(events.runCancelled(owner.runId(), null).withOwnership(owner));
                  } finally {
                    cancellation.clear();
                  }
                }
              });
      router.setRunningGuidanceCheck(registry::isRunning);
      return router;
    }
  }

  /** Web APIによる操作の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void localHttpSeparatesParallelConversationFailureGuidanceSessionEndCancelAndRestart()
      throws Exception {
    String questionId;
    try (var client = HttpClient.newHttpClient()) {
      var application = new SpringApplication(Config.class);
      WebApplication.configure(application, "integration-key");
      try (var context =
          application.run(
              "--rei.web.port=0",
              "--rei.data-dir=" + directory,
              "--rei.conversation.concurrent-enabled=true",
              "--logging.config=classpath:web-test-logback.xml")) {
        int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
        String project = context.getBean(ProjectRegistry.class).resolve(directory).id();
        var task = chat(client, port, project, null, "long task", "EXCLUSIVE");
        String taskId = task.get("runId").asText(), session = task.get("sessionId").asText();
        assertThat(context.getBean(Control.class).started.await(3, TimeUnit.SECONDS)).isTrue();
        String targetPath = "/api/v1/runs/input-targets?projectId=" + project + "&sessionId=";
        assertThat(send(client, port, targetPath + session, null).body())
            .isEqualTo("[\"" + taskId + "\"]");
        assertThat(send(client, port, targetPath + "other-session", null).body()).isEqualTo("[]");
        assertThat(
                send(client, port, targetPath.replace(project, "other-project") + session, null)
                    .body())
            .isEqualTo("[]");
        var unauthenticated =
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + targetPath + session))
                .build();
        assertThat(
                client.send(unauthenticated, HttpResponse.BodyHandlers.discarding()).statusCode())
            .isEqualTo(401);
        for (String mode : java.util.List.of("EXCLUSIVE", "CONVERSATION", "READ_ONLY")) {
          var request =
              new com.fasterxml.jackson.databind.ObjectMapper()
                  .createObjectNode()
                  .put("projectId", project)
                  .put("sessionId", session)
                  .put("message", "Independent request")
                  .put("mode", mode);
          var conflict = send(client, port, "/api/v1/chat", request.toString());
          assertThat(conflict.statusCode()).isEqualTo(409);
          assertThat(conflict.body()).contains(taskId, session);
        }
        var question = chat(client, port, project, null, "question", "CONVERSATION");
        questionId = question.get("runId").asText();
        assertThat(questionId).isNotEqualTo(taskId);
        awaitStatus(client, port, questionId, "COMPLETED");
        assertThat(send(client, port, "/api/v1/runs/" + taskId, null).body()).contains("RUNNING");
        var failure = chat(client, port, project, null, "failure", "CONVERSATION");
        awaitStatus(client, port, failure.get("runId").asText(), "FAILED");
        assertThat(
                send(
                        client,
                        port,
                        "/api/v1/runs/" + taskId + "/input",
                        "{\"projectId\":\""
                            + project
                            + "\",\"sessionId\":\""
                            + session
                            + "\",\"message\":\"guidance\"}")
                    .statusCode())
            .isEqualTo(202);
        String inputPath = "/api/v1/runs/" + taskId + "/input";
        String message =
            new com.fasterxml.jackson.databind.ObjectMapper()
                .createObjectNode()
                .put("projectId", project)
                .put("sessionId", session)
                .put("message", "guided")
                .toString();
        assertThat(send(client, port, inputPath + "?automatic=true", message).statusCode())
            .isEqualTo(202);
        for (int i = 2; i < 32; i++)
          assertThat(send(client, port, inputPath, message).statusCode()).isEqualTo(202);
        assertThat(send(client, port, inputPath, message).statusCode()).isEqualTo(409);
        assertThat(send(client, port, inputPath + "?automatic=true", message).statusCode())
            .isEqualTo(429);
        assertThat(
                send(
                        client,
                        port,
                        "/api/v1/sessions/" + session + "/end",
                        "{\"projectId\":\"" + project + "\"}")
                    .statusCode())
            .isEqualTo(200);
        assertThat(send(client, port, "/api/v1/runs/" + taskId, null).body()).contains("RUNNING");
        var reader = chat(client, port, project, null, "read", "READ_ONLY");
        String readId = reader.get("runId").asText();
        assertThat(send(client, port, "/api/v1/runs/" + readId, null).body()).contains("QUEUED");
        assertThat(send(client, port, targetPath + reader.get("sessionId").asText(), null).body())
            .isEqualTo("[]");
        assertThat(send(client, port, "/api/v1/runs/" + taskId + "/cancel", "{}").statusCode())
            .isEqualTo(202);
        awaitStatus(client, port, readId, "COMPLETED");
        assertThat(send(client, port, targetPath + session, null).body()).isEqualTo("[]");
        var guidance =
            new com.fasterxml.jackson.databind.ObjectMapper()
                .createObjectNode()
                .put("projectId", project)
                .put("sessionId", session)
                .put("message", "Late guidance");
        assertThat(
                send(client, port, "/api/v1/runs/" + taskId + "/input", guidance.toString())
                    .statusCode())
            .isEqualTo(409);
        assertThat(
                send(client, port, inputPath + "?automatic=true", guidance.toString()).statusCode())
            .isEqualTo(409);
        guidance.put("sessionId", "other-session");
        assertThat(
                send(client, port, "/api/v1/runs/" + taskId + "/input", guidance.toString())
                    .statusCode())
            .isEqualTo(404);
      }
      var reopened = new SpringApplication(Config.class);
      WebApplication.configure(reopened, "integration-key");
      try (var context =
          reopened.run(
              "--rei.web.port=0",
              "--rei.data-dir=" + directory,
              "--rei.conversation.concurrent-enabled=true",
              "--logging.config=classpath:web-test-logback.xml")) {
        int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
        assertThat(send(client, port, "/api/v1/runs/" + questionId, null).body())
            .contains("COMPLETED", "CONVERSATION");
        assertThat(send(client, port, "/api/v1/runs/" + questionId + "/events", null).statusCode())
            .isEqualTo(409);
      }
    }
  }

  /** {@code chat} の条件を再現するための補助情報を返す。 */
  private com.fasterxml.jackson.databind.JsonNode chat(
      HttpClient client, int port, String project, String session, String message, String mode)
      throws Exception {
    var body =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .createObjectNode()
            .put("projectId", project)
            .put("message", message)
            .put("mode", mode);
    if (session != null) body.put("sessionId", session);
    var receipt = send(client, port, "/api/v1/chat", body.toString());
    assertThat(receipt.statusCode()).isEqualTo(202);
    return new com.fasterxml.jackson.databind.ObjectMapper().readTree(receipt.body());
  }

  /** 検証用に、必要な状態が整ってから先へ進むため、状態を待つ。 */
  private void awaitStatus(HttpClient client, int port, String run, String status)
      throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    do {
      if (send(client, port, "/api/v1/runs/" + run, null).body().contains(status)) return;
      Thread.sleep(10);
    } while (System.nanoTime() < end);
    throw new AssertionError("Run did not reach " + status);
  }

  /** {@code send} の条件を再現するための補助情報を返す。 */
  private HttpResponse<String> send(HttpClient client, int port, String path, String body)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(3))
            .header("Authorization", "Bearer integration-key");
    if (body != null)
      request
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body));
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
