package dev.mikoto2000.rei.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** バックエンドクライアントの結果と状態の契約を検証するテスト。 */
class BackendClientTest {
  @Test
  void checkpointReconciliationIsRecognizedFromTheExactConflictMessage() throws Exception {
    var reconciliation =
        BackendClient.decodeConflict(
            "{\"message\":\"Checkpoint: RECONCILIATION_REQUIRED\"}"
                .getBytes(StandardCharsets.UTF_8));
    assertEquals(409, reconciliation.status());
    assertTrue(reconciliation.requiresCheckpointReconciliation());
    for (String response :
        new String[] {
          "{\"message\":\"Resource conflict\"}",
          "{\"message\":\"other Checkpoint: RECONCILIATION_REQUIRED\"}",
          "{\"other\":\"Checkpoint: RECONCILIATION_REQUIRED\"}",
          "{"
        }) {
      var conflict = BackendClient.decodeConflict(response.getBytes(StandardCharsets.UTF_8));
      assertEquals(409, conflict.status());
      assertFalse(conflict.requiresCheckpointReconciliation(), response);
      assertEquals("Backend rejected request (HTTP 409)", conflict.getMessage());
    }
  }

  @Test
  void checkpointResumeShowsTypedOperationReviewWithoutEchoingServerDetails() throws Exception {
    var conflict = BackendClient.decodeConflict(
        """
        {"code":"RESUME_CONNECTION_CONFIRMATION_REQUIRED",
         "reason":"OPERATION_REVIEW_REQUIRED","message":"private server detail"}
        """.getBytes(StandardCharsets.UTF_8));
    assertEquals(409, conflict.status());
    assertFalse(conflict.requiresCheckpointReconciliation());
    assertTrue(conflict.getMessage().contains("/resume show"));
    assertFalse(conflict.getMessage().contains("private server detail"));
  }

  @Test
  void publishingErrorBodyDoesNotCancelTheHttpSubscription() throws Exception {
    HttpResponse.BodySubscriber<?> subscriber = BackendClient.responseBodySubscriber(503, 1024);
    var cancelled = new AtomicBoolean();
    subscriber.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long count) {}

          @Override
          public void cancel() {
            cancelled.set(true);
          }
        });
    subscriber.getBody().toCompletableFuture().get(1, TimeUnit.SECONDS);
    assertFalse(cancelled.get(), "The response body is published before the client closes it.");
    subscriber.onComplete();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {404, 408, 429, 503})
  void errorStatusIsReportedBeforeAnUnfinishedResponseBody(int status) throws Exception {
    var release = new CountDownLatch(1);
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/status",
        exchange -> {
          try (exchange) {
            exchange.sendResponseHeaders(status, 100);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          } catch (java.io.IOException clientClosedResponse) {
            // The client need not consume the rest of a rejected request's body.
          }
        });
    server.start();
    var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    try (var client = new BackendClient(endpoint, "test-key")) {
      var request =
          HttpRequest.newBuilder(endpoint.resolve("/api/v1/status"))
              .timeout(Duration.ofSeconds(2))
              .build();
      var failure = assertThrows(BackendClient.ApiException.class, () -> client.response(request));
      assertEquals(status, failure.status());
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  @Test
  void autonomousMutationUsesItsSuppliedWholeResponseDeadline() throws Exception {
    var release = new CountDownLatch(1);
    var bodyStarted = new CountDownLatch(1);
    var requests = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/autonomous/drafts/generate",
        exchange -> {
          try (exchange) {
            exchange.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            bodyStarted.countDown();
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          } catch (java.io.IOException expectedAfterTimeout) {
            // The response deadline closes the client's socket while this body is incomplete.
          }
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertTimeoutPreemptively(
          Duration.ofSeconds(3),
          () ->
              assertThrows(
                  HttpTimeoutException.class,
                  () ->
                      client.mutation(
                          "POST",
                          "/api/v1/autonomous/drafts/generate",
                          java.util.Map.of(),
                          Duration.ofMillis(500))));
      assertTrue(bodyStarted.await(1, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(1, requests.get());
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"json-body", "sse-headers", "sse-idle"})
  void stalledResponsesReachTheirDeadline(String scenario) throws Exception {
    var release = new CountDownLatch(1);
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/",
        exchange -> {
          try (exchange) {
            if ("json-body".equals(scenario)) {
              exchange.sendResponseHeaders(200, 100);
              exchange.getResponseBody().write('{');
              exchange.getResponseBody().flush();
            } else if ("sse-idle".equals(scenario)) {
              exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
              exchange.sendResponseHeaders(200, 0);
              exchange.getResponseBody().write(": heartbeat\n\n".getBytes());
              exchange.getResponseBody().flush();
            }
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        });
    server.start();
    var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    var deadline = Duration.ofMillis(500);
    try (var client = new BackendClient(endpoint, "test-key", deadline, deadline)) {
      var failure =
          assertTimeoutPreemptively(
              Duration.ofSeconds(5),
              () ->
                  assertThrows(
                      HttpTimeoutException.class,
                      () -> {
                        if ("json-body".equals(scenario)) {
                          client.response(
                              HttpRequest.newBuilder(endpoint.resolve("/api/v1/projects"))
                                  .timeout(deadline)
                                  .build());
                        } else {
                          client.events("run", 3, event -> fail("unexpected event"));
                        }
                      }));
      if ("sse-idle".equals(scenario))
        assertEquals("Backend SSE stream stopped sending data", failure.getMessage());
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  /** 軽量CLIでの対話で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void namedDiagnosticRunRecoversTheSameReceiptWithoutPostingAgain() throws Exception {
    var posts = new AtomicInteger();
    var receipts = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/diagnostics",
        exchange -> {
          assertEquals("diagnostic-key", exchange.getRequestHeaders().getFirst("Idempotency-Key"));
          exchange.getRequestBody().readAllBytes();
          posts.incrementAndGet();
          exchange.close();
        });
    server.createContext(
        "/api/v1/chat/receipts/diagnostic-key",
        exchange -> {
          receipts.incrementAndGet();
          var bytes = "{\"runId\":\"run\",\"sessionId\":\"session\"}".getBytes();
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertEquals(
          "run",
          client
              .submitDiagnostic(
                  java.util.Map.of("projectId", "project", "checks", java.util.List.of("codex")),
                  "diagnostic-key")
              .path("runId")
              .asText());
      assertEquals(1, posts.get());
      assertEquals(1, receipts.get());
    } finally {
      server.stop(0);
    }
  }

  /** 権限の確認を維持することを確認する。 */
  @Test
  void eventSubscriptionNegotiatesSseAndKeepsAuthorization() throws Exception {
    var events = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/runs/run/events",
        exchange -> {
          if (!"text/event-stream".equals(exchange.getRequestHeaders().getFirst("Accept"))) {
            exchange.sendResponseHeaders(406, -1);
            exchange.close();
            return;
          }
          assertEquals("Bearer test-key", exchange.getRequestHeaders().getFirst("Authorization"));
          assertEquals("3", exchange.getRequestHeaders().getFirst("Last-Event-ID"));
          var body = "id: 4\nevent: message.delta\ndata: {}\n\n".getBytes();
          exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertEquals(4, client.events("run", 3, event -> events.incrementAndGet()));
      assertEquals(1, events.get());
    } finally {
      server.stop(0);
    }
  }

  /** 登録を利用することを確認する。 */
  @Test
  void namedModelSelectionCanUsePutWithoutRetrying() throws Exception {
    var requests = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/models/current",
        exchange -> {
          requests.incrementAndGet();
          assertEquals("PUT", exchange.getRequestMethod());
          exchange.getRequestBody().readAllBytes();
          var body = "{\"model\":\"fixture\"}".getBytes();
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertEquals(
          "fixture",
          client
              .mutation("PUT", "/api/v1/models/current", java.util.Map.of("model", "fixture"))
              .path("model")
              .asText());
      assertEquals(1, requests.get());
    } finally {
      server.stop(0);
    }
  }

  /** 軽量CLIでの対話で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"", "not-json", "{\"message\":\"Bearer test-key\"}", "oversized"})
  void unstructuredConflictBodiesAreNotExposed(String body) throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/projects",
        exchange -> {
          var bytes = ("oversized".equals(body) ? "x".repeat(20_000) : body).getBytes();
          exchange.sendResponseHeaders(409, bytes.length == 0 ? -1 : bytes.length);
          if (bytes.length > 0) exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      var error =
          assertThrows(BackendClient.ApiException.class, () -> client.get("/api/v1/projects"));
      assertEquals(409, error.status());
      assertFalse(error.getMessage().contains("test-key"));
    } finally {
      server.stop(0);
    }
  }

  /** 軽量CLIでの対話で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void sessionBusyShowsItsTargetRunWithoutResubmissionOrReceiptLookup() throws Exception {
    var requests = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/chat",
        exchange -> {
          requests.incrementAndGet();
          exchange.getRequestBody().readAllBytes();
          var body =
              "{\"projectId\":\"project\",\"sessionId\":\"project:project:chat:session\",\"runId\":\"busy-run\"}"
                  .getBytes();
          exchange.sendResponseHeaders(409, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      var error =
          assertThrows(
              BackendClient.ApiException.class,
              () -> client.submit("project", "session", "hello", "receipt"));
      assertTrue(error.getMessage().contains("busy-run"));
      assertEquals(1, requests.get());
    } finally {
      server.stop(0);
    }
  }

  /** 軽量CLIでの対話で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void detachWhileWaitingForHeadersCannotAttachAnOldSubscription() throws Exception {
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var events = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/runs/run/events",
        exchange -> {
          entered.countDown();
          try {
            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          var body = "id: 1\nevent: message.delta\ndata: {}\n\n".getBytes();
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try (var client =
            new BackendClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key");
        var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var pending =
          executor.submit(() -> client.events("run", 0, event -> events.incrementAndGet()));
      assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
      client.detach();
      release.countDown();
      pending.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertEquals(0, events.get());
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  /** 軽量CLIでの対話で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void lostAcceptanceResponseLooksUpReceiptWithoutPostingAgain() throws Exception {
    var posts = new AtomicInteger();
    var receipts = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/chat",
        exchange -> {
          assertEquals("Bearer test-key", exchange.getRequestHeaders().getFirst("Authorization"));
          exchange.getRequestBody().readAllBytes();
          if (exchange.getRequestMethod().equals("POST")) {
            posts.incrementAndGet();
            exchange.close();
          } else {
            receipts.incrementAndGet();
            var body = "{\"runId\":\"run\",\"sessionId\":\"session\"}".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          }
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertEquals("run", client.submit("project", null, "hello", "key").path("runId").asText());
      assertEquals(1, posts.get());
      assertEquals(1, receipts.get());
    } finally {
      server.stop(0);
    }
  }

  /** 軽量CLIでの対話で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void missingReceiptAfterLostResponseRemainsUncertain() throws Exception {
    var posts = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/chat",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          if (exchange.getRequestMethod().equals("POST")) {
            posts.incrementAndGet();
            exchange.close();
          } else {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
          }
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertThrows(
          BackendClient.UncertainAcceptanceException.class,
          () -> client.submit("p", null, "message", "key"));
      assertEquals(1, posts.get());
    } finally {
      server.stop(0);
    }
  }

  /** 受付記録を利用することを確認する。 */
  @Test
  void serverFailureAfterAcceptanceAlsoUsesReceiptWithoutResubmitting() throws Exception {
    var posts = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/chat",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          if (exchange.getRequestMethod().equals("POST")) {
            posts.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
          } else {
            var body =
                "{\"runId\":\"run\",\"sessionId\":\"session\",\"status\":\"FAILED\"}".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
          }
          exchange.close();
        });
    server.start();
    try (var client =
        new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key")) {
      assertEquals("FAILED", client.submit("p", null, "message", "key").path("status").asText());
      assertEquals(1, posts.get());
    } finally {
      server.stop(0);
    }
  }
}
