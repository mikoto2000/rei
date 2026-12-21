package dev.mikoto2000.rei.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.util.ReflectionTestUtils.invokeMethod;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.goal.FileGoalVerifier;
import dev.mikoto2000.rei.goal.GoalCompletionGate;
import dev.mikoto2000.rei.goal.GoalEvents;
import dev.mikoto2000.rei.goal.GoalLoopService;
import dev.mikoto2000.rei.goal.GoalRepository;
import dev.mikoto2000.rei.goal.GoalWaitRepository;
import dev.mikoto2000.rei.goal.GoalWaitService;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** 目標HTTP通信の結果と状態の契約を検証するテスト。 */
@Tag("integration")
class GoalHttpTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path dir;

  private GoalLoopService standaloneLoop;
  private GoalLoopService reopenedStandaloneLoop;

  @AfterEach
  void closeStandaloneLoops() {
    try {
      if (reopenedStandaloneLoop != null)
        invokeMethod(reopenedStandaloneLoop, "closeStopConfirmations");
    } finally {
      if (standaloneLoop != null) invokeMethod(standaloneLoop, "closeStopConfirmations");
    }
  }

  /** 検証条件を再現するための受付窓口。 */
  static class Gateway implements GoalLoopService.Gateway {
    /** 検証に使う引き渡し済み。 */
    final AtomicInteger dispatched = new AtomicInteger();

    /** 検証に使うlive。 */
    final AtomicBoolean live = new AtomicBoolean(true);

    final AtomicInteger stops = new AtomicInteger();

    /** {@code dispatch} の条件を再現するため、検証用の操作や状態を扱う。 */
    public void dispatch(
        GoalRepository.Claim claim,
        String run,
        java.util.function.Consumer<GoalLoopService.Outcome> done) {
      dispatched.incrementAndGet();
    }

    /** 検証用に、web APIによる操作において、入力先Flightかどうかを判定する。 */
    public boolean isInFlight(GoalRepository.Goal goal) {
      return live.get();
    }

    @Override
    public void cancel(GoalRepository.Goal goal) {
      stops.incrementAndGet();
    }

    @Override
    public boolean stopReady(GoalRepository.Goal goal, String run) {
      return !live.get();
    }

    @Override
    public String stopRunState(String project, String session, String run) {
      return live.get() ? "RUNNING" : "CANCELLED";
    }
  }

  @Test
  void pendingCancellationCanBeQueriedAndConfirmedThroughHttpWithoutAnotherNotification()
      throws Exception {
    var repo = new Config().goals(dir.toString());
    var gateway = new Gateway();
    standaloneLoop = new Config().loop(repo, gateway, new FileGoalVerifier());
    var api =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new GoalController(repo, standaloneLoop))
            .build();
    var goal =
        repo.create(
            new AgentRunContext("source", "session", dir, "p"),
            "Synthetic goal",
            "out.txt",
            "a".repeat(64),
            3,
            20);
    String path = "/api/v1/projects/p/goals/" + goal.id();
    assertEquals(200, api.perform(post(path + "/run")).andReturn().getResponse().getStatus());
    var mapper = new tools.jackson.databind.ObjectMapper();
    var details =
        mapper.readTree(api.perform(get(path)).andReturn().getResponse().getContentAsString());
    assertEquals("RUNNING", details.path("status").asString());
    var target = details.path("stopTarget");
    var request = java.util.UUID.randomUUID();
    String body =
        mapper.writeValueAsString(
            java.util.Map.of(
                "requestId",
                request,
                "generation",
                target.path("generation").asLong(),
                "runId",
                target.path("runId").asString()));
    var pending =
        api.perform(post(path + "/cancel").contentType("application/json").content(body))
            .andReturn()
            .getResponse();
    assertEquals(202, pending.getStatus());
    var view = mapper.readTree(pending.getContentAsString());
    assertEquals("RUNNING", view.path("status").asString());
    assertEquals("ACCEPTED", view.path("stop").path("acceptance").asString());
    assertEquals("UNKNOWN", view.path("stop").path("externalState").asString());
    var reopened = new Config().goals(dir.toString());
    reopenedStandaloneLoop = new Config().loop(reopened, gateway, new FileGoalVerifier());
    var reopenedApi =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new GoalController(reopened, reopenedStandaloneLoop))
            .build();
    var restored =
        mapper
            .readTree(reopenedApi.perform(get(path)).andReturn().getResponse().getContentAsString())
            .path("latestStop");
    assertEquals(request.toString(), restored.path("requestId").asString());
    assertEquals(target, restored.path("target"));
    var inquiry = api.perform(get(path + "/stops/" + request)).andReturn().getResponse();
    assertEquals(200, inquiry.getStatus());
    assertEquals(
        "RUNNING", mapper.readTree(inquiry.getContentAsString()).path("runState").asString());
    gateway.live.set(false);
    var finished =
        api.perform(post(path + "/cancel").contentType("application/json").content(body))
            .andReturn()
            .getResponse();
    assertEquals(200, finished.getStatus());
    var receipt = mapper.readTree(finished.getContentAsString()).path("stop");
    assertEquals("CANCELLED", receipt.path("requestResult").asString());
    assertEquals("CANCELLED", receipt.path("runState").asString());
    assertEquals(1, gateway.dispatched.get());
    assertEquals(1, gateway.stops.get());
  }

  /** 検証対象に必要な依存先と設定を組み立てるテスト用構成。 */
  @Configuration(proxyBeanMethods = false)
  @Import({WebApiIntegrationTest.Config.class, GoalController.class})
  static class Config {
    /** {@code goals} の条件を再現するための補助情報を返す。 */
    @Bean
    GoalRepository goals(
        @org.springframework.beans.factory.annotation.Value("${rei.data-dir}") String path) {
      return new GoalRepository(
          new org.springframework.jdbc.datasource.DriverManagerDataSource(
              "jdbc:sqlite:" + Path.of(path).resolve("goals.db")),
          Clock.systemUTC());
    }

    /** {@code gateway} の条件を再現するための補助情報を返す。 */
    @Bean
    Gateway gateway() {
      return new Gateway();
    }

    /** {@code waits} の条件を再現するための補助情報を返す。 */
    @Bean
    GoalWaitService waits() {
      return org.mockito.Mockito.mock(GoalWaitService.class);
    }

    /** {@code verifier} の条件を再現するための補助情報を返す。 */
    @Bean
    FileGoalVerifier verifier() {
      return new FileGoalVerifier();
    }

    /** {@code completionGate} の条件を再現するための補助情報を返す。 */
    @Bean
    GoalCompletionGate completionGate(GoalRepository goals) {
      return new GoalCompletionGate(
          goals,
          (owner, ref) -> {
            throw new java.io.IOException("fixture has no Review");
          },
          (owner, ref) -> {
            throw new java.io.IOException("fixture has no Artifact");
          },
          (root, deadline) -> {
            throw new java.io.IOException("fixture has no patch");
          },
          Clock.systemUTC(),
          false);
    }

    /** {@code loop} の条件を再現するための補助情報を返す。 */
    @Bean
    GoalLoopService loop(GoalRepository repo, Gateway gateway, FileGoalVerifier verifier) {
      return new GoalLoopService(
          repo,
          verifier,
          gateway,
          new dev.mikoto2000.rei.core.policy.ToolPermissionProperties(true, null, null, null),
          org.mockito.Mockito.mock(GoalEvents.class));
    }
  }

  /** 完了定義接続先について、認証厳格なJSON変換を必要とすることを確認する。 */
  @Test
  void completionDefinitionEndpointRequiresAuthenticationStrictJsonAndStoppedGoal()
      throws Exception {
    var app = new SpringApplication(Config.class);
    WebApplication.configure(app, "integration-key");
    try (var context =
            app.run(
                "--rei.web.port=0",
                "--rei.data-dir=" + dir,
                "--logging.config=classpath:web-test-logback.xml");
        var client = HttpClient.newHttpClient()) {
      int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
      var repo = context.getBean(GoalRepository.class);
      java.nio.file.Files.writeString(dir.resolve("out.txt"), "correct");
      String sha =
          context.getBean(FileGoalVerifier.class).fingerprint(dir.toRealPath(), "out.txt").sha256();
      var goal =
          repo.create(
              new AgentRunContext("source", "session", dir, "p"), "result", "out.txt", sha, 2, 5);
      String path = "/projects/p/goals/" + goal.id();
      String json =
          "{\"completionEvidence\":[{\"relativeFile\":\"out.txt\",\"sha256\":\"" + sha + "\"}]}";
      assertEquals(
          401,
          ReadHttpTest.send(client, port, path + "/completion", "PUT", json, false).statusCode());
      assertNull(repo.get("p", goal.id()).completion());
      assertEquals(
          200,
          ReadHttpTest.send(client, port, path + "/completion", "PUT", json, true).statusCode());
      assertNotNull(repo.get("p", goal.id()).completion());
      assertEquals(
          400,
          ReadHttpTest.send(client, port, path + "/completion", "PUT", json + " {}", true)
              .statusCode());
      assertEquals(
          400,
          ReadHttpTest.send(
                  client,
                  port,
                  path + "/completion",
                  "PUT",
                  json.replace(
                      "\"completionEvidence\":", "\"misspelled\":true,\"completionEvidence\":"),
                  true)
              .statusCode());
      repo.claim("p", goal.id());
      assertEquals(
          409,
          ReadHttpTest.send(client, port, path + "/completion", "PUT", json, true).statusCode());
      assertEquals(0, context.getBean(Gateway.class).dispatched.get());
    }
  }

  /** Web APIによる操作で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void optedInPredicateVerifiesThroughAuthenticatedHttpWithoutModelDispatch() throws Exception {
    var app = new SpringApplication(Config.class);
    WebApplication.configure(app, "integration-key");
    try (var context =
            app.run(
                "--rei.web.port=0",
                "--rei.data-dir=" + dir,
                "--rei.predicates.enabled=true",
                "--logging.config=classpath:web-test-logback.xml");
        var client = HttpClient.newHttpClient()) {
      int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
      var repo = context.getBean(GoalRepository.class);
      String predicate =
          "{\"version\":1,\"expression\":{\"op\":\"GTE\",\"pointer\":\"/coverage\",\"value\":80}}";
      var goal =
          repo.create(
              new AgentRunContext("source", "session", dir, "p"),
              "Coverage threshold",
              List.of(new GoalRepository.FileCriterion("report.json", null, null, null, predicate)),
              3,
              20);
      java.nio.file.Files.writeString(dir.resolve("report.json"), "{\"coverage\":90}");
      String path = "/projects/p/goals/" + goal.id();
      assertEquals(
          401, ReadHttpTest.send(client, port, path + "/verify", "POST", "{}", false).statusCode());
      var response = ReadHttpTest.send(client, port, path + "/verify", "POST", "{}", true);
      assertEquals(200, response.statusCode());
      assertTrue(response.body().contains("predicateJson"));
      assertEquals("COMPLETED", repo.get("p", goal.id()).status());
      assertEquals("criteria_verified", repo.get("p", goal.id()).reason());
      assertEquals(0, context.getBean(Gateway.class).dispatched.get());
    }
  }

  /** Web APIによる操作で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void exactRunAcknowledgementAndInFlightCheckGuardRealSavedGoalWithoutReplay() throws Exception {
    var app = new SpringApplication(Config.class);
    WebApplication.configure(app, "integration-key");
    try (var context =
            app.run(
                "--rei.web.port=0",
                "--rei.data-dir=" + dir,
                "--logging.config=classpath:web-test-logback.xml");
        var client = HttpClient.newHttpClient()) {
      int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
      var repo = context.getBean(GoalRepository.class);
      var gateway = context.getBean(Gateway.class);
      var goal =
          repo.create(
              new AgentRunContext("source", "session", dir, "p"),
              "Produce result",
              "out.txt",
              "a".repeat(64),
              3,
              20);
      String path = "/projects/p/goals/" + goal.id();
      assertEquals(401, ReadHttpTest.send(client, port, path, "GET", null, false).statusCode());
      assertEquals(
          200,
          ReadHttpTest.send(client, port, "/projects/p/goals", "GET", null, true).statusCode());
      assertEquals(
          200, ReadHttpTest.send(client, port, path + "/history", "GET", null, true).statusCode());
      assertEquals(0, gateway.dispatched.get());
      assertEquals(
          401, ReadHttpTest.send(client, port, path + "/run", "POST", "{}", false).statusCode());
      assertEquals(
          200, ReadHttpTest.send(client, port, path + "/run", "POST", "{}", true).statusCode());
      assertEquals(1, gateway.dispatched.get());
      String run = repo.get("p", goal.id()).currentRunId();
      String body =
          "{\"expectedRunId\":\""
              + run
              + "\",\"expectedGeneration\":1,\"acknowledgeUncertainSideEffects\":true}";
      assertEquals(
          400,
          ReadHttpTest.send(client, port, path + "/reconcile", "POST", "{}", true).statusCode());
      assertEquals(
          409,
          ReadHttpTest.send(client, port, path + "/reconcile", "POST", body, true).statusCode());
      gateway.live.set(false);
      assertEquals(
          409,
          ReadHttpTest.send(
                  client,
                  port,
                  path + "/reconcile",
                  "POST",
                  "{\"expectedRunId\":\"stale\",\"expectedGeneration\":1,\"acknowledgeUncertainSideEffects\":true}",
                  true)
              .statusCode());
      assertEquals(
          200,
          ReadHttpTest.send(client, port, path + "/reconcile", "POST", body, true).statusCode());
      assertEquals("PAUSED", repo.get("p", goal.id()).status());
      assertEquals(1, repo.get("p", goal.id()).attempts());
      assertEquals(1, gateway.dispatched.get());
      assertEquals(
          409,
          ReadHttpTest.send(client, port, path + "/reconcile", "POST", body, true).statusCode());
      assertEquals(
          400,
          ReadHttpTest.send(client, port, "/projects/other/goals/" + goal.id(), "GET", null, true)
              .statusCode());
    }
  }

  /** 認証を必要とすることを確認する。 */
  @Test
  void waitHttpControlsRequireAuthenticationAndObservedVersionWithoutNormalGoalRun()
      throws Exception {
    var app = new SpringApplication(Config.class);
    WebApplication.configure(app, "integration-key");
    try (var context =
            app.run(
                "--rei.web.port=0",
                "--rei.data-dir=" + dir,
                "--logging.config=classpath:web-test-logback.xml");
        var client = HttpClient.newHttpClient()) {
      int port = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
      var repo = context.getBean(GoalRepository.class);
      var waits = context.getBean(GoalWaitService.class);
      var goal =
          repo.create(
              new AgentRunContext("source", "session", dir, "p"),
              "result",
              "out.txt",
              "a".repeat(64),
              2,
              5);
      String path = "/projects/p/goals/" + goal.id() + "/wait";
      var snapshot =
          new GoalWaitRepository.Snapshot(
              context.getBean(GoalLoopService.class).progress("p", goal.id()),
              null,
              new dev.mikoto2000.rei.core.dependency.DependencySpec(
                  dev.mikoto2000.rei.core.dependency.DependencySpec.Kind.FILE_EXISTS,
                  "ready",
                  null),
              null,
              0,
              List.of(),
              "next");
      var saved =
          new GoalWaitRepository.Wait(
              "wait",
              "p",
              goal.id(),
              null,
              0,
              "job_wait",
              "dep",
              "timer",
              "WAITING",
              "not_observed",
              1,
              null,
              snapshot);
      org.mockito.Mockito.when(waits.waitFor("p", goal.id(), "dep", "job_wait")).thenReturn(saved);
      org.mockito.Mockito.when(waits.show("p", goal.id())).thenReturn(saved);
      assertEquals(
          401,
          ReadHttpTest.send(
                  client,
                  port,
                  path,
                  "POST",
                  "{\"dependencyId\":\"dep\",\"reason\":\"job_wait\"}",
                  false)
              .statusCode());
      org.mockito.Mockito.verifyNoInteractions(waits);
      var created =
          ReadHttpTest.send(
              client,
              port,
              path,
              "POST",
              "{\"dependencyId\":\"dep\",\"reason\":\"job_wait\"}",
              true);
      assertEquals(200, created.statusCode());
      assertTrue(created.body().contains("\"state\":\"WAITING\""));
      assertEquals(200, ReadHttpTest.send(client, port, path, "GET", null, true).statusCode());
      assertEquals(
          400, ReadHttpTest.send(client, port, path + "/resume", "POST", "{}", true).statusCode());
      org.mockito.Mockito.when(waits.resume("p", goal.id(), 1))
          .thenThrow(new IllegalStateException("condition unmet"));
      assertEquals(
          409,
          ReadHttpTest.send(client, port, path + "/resume", "POST", "{\"expectedVersion\":1}", true)
              .statusCode());
      org.mockito.Mockito.verify(waits, org.mockito.Mockito.times(1)).resume("p", goal.id(), 1);
      assertEquals(0, context.getBean(Gateway.class).dispatched.get());
    }
  }
}
