package dev.mikoto2000.rei.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.core.completion.ApprovalActionMenu;
import java.io.*;
import java.net.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.jline.terminal.impl.DumbTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 終端承認状態の結果と状態の契約を検証するテスト。 */
class TerminalApprovalStateTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path directory;

  /** 軽量CLIでの対話の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void snapshotsFilterDecisionsExpiryCancellationAndOtherSessionsWithoutMutations()
      throws Exception {
    var requests = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var now = Instant.now();
    var json = BackendClient.JSON;
    var rows = json.createArrayNode();
    add(rows, "pending", "s", "PENDING", "WAITING_APPROVAL", now.plusSeconds(120));
    add(rows, "approved", "s", "APPROVED", "WAITING_APPROVAL", now.plusSeconds(120));
    add(rows, "denied", "s", "DENIED", "WAITING_APPROVAL", now.plusSeconds(120));
    add(rows, "cancelled", "s", "PENDING", "CANCELLED", now.plusSeconds(120));
    add(rows, "expired", "s", "PENDING", "WAITING_APPROVAL", now.minusSeconds(1));
    add(rows, "other", "other", "PENDING", "WAITING_APPROVAL", now.plusSeconds(120));
    add(rows, "legacy-cancelled", "s", "PENDING", "UNAVAILABLE", now.plusSeconds(120));
    add(rows, "legacy-waiting", "s", "PENDING", "UNAVAILABLE", now.plusSeconds(120));
    server.createContext(
        "/",
        exchange -> {
          requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
          String response =
              exchange.getRequestURI().getPath().endsWith("/approvals")
                  ? rows.toString()
                  : exchange.getRequestURI().getPath().endsWith("legacy-cancelled")
                      ? "{\"status\":\"CANCELLED\"}"
                      : "{\"status\":\"WAITING_APPROVAL\"}";
          byte[] bytes = response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    try (var terminal =
            new DumbTerminal(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream());
        var backend =
            new BackendClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "fixture");
        var client = new TerminalClient(backend, directory, true, terminal)) {
      assertEquals(
          List.of("pending", "legacy-waiting"),
          client.pendingApprovals(new ApprovalActionMenu.Owner("p", "s")));
      assertEquals(
          List.of(
              "GET /api/v1/projects/p/approvals",
              "GET /api/v1/runs/legacy-cancelled",
              "GET /api/v1/runs/legacy-waiting"),
          requests);
    } finally {
      server.stop(0);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void inferenceApprovalDisplaysOnlyVerifiedInputAndBindsTheDecision(boolean verified) throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var json = BackendClient.JSON;
    var digest = "a".repeat(64);
    var posted = new java.util.concurrent.atomic.AtomicReference<String>();
    String approval = """
        {"id":"request","projectId":"p","sessionId":"s","runId":"r","status":"PENDING",
         "tool":"inferenceExport","argumentsPreview":"untrusted fixture preview",
         "continuationState":"WAITING_APPROVAL"}
        """;
    String preview = """
        {"approvalId":"request","inspectionVerified":%s,"contentFingerprint":"%s",
         "destination":{"endpoint":"fixture","model":"fixture-model","api":"RESPONSES",
         "base_url":"https://fixture.invalid/v1","authentication":"NONE","provider":"FIXTURE"},
         "messages":[{"role":"user","parts":[{"type":"text","text":"Synthetic outbound text"}]}],"tools":[]}
        """.formatted(verified, digest);
    server.createContext("/", exchange -> {
      try (exchange) {
        var path = exchange.getRequestURI().getPath();
        if ("/api/v1/cli/catalog".equals(path)) {
          exchange.sendResponseHeaders(404, -1);
          return;
        }
        String body = switch (path) {
          case "/api/v1/projects/register" -> "{\"id\":\"p\"}";
          case "/api/v1/projects" -> "[{\"id\":\"p\",\"name\":\"Fixture\"}]";
          case "/api/v1/sessions" -> "{\"items\":[]}";
          case "/api/v1/projects/p/approvals/request" -> approval;
          case "/api/v1/projects/p/approvals/request/inference" -> preview;
          case "/api/v1/projects/p/approvals/request/decision" -> {
            posted.set(new String(exchange.getRequestBody().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8));
            yield approval.replace("PENDING", "APPROVED");
          }
          default -> "[]";
        };
        var bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    var output = new ByteArrayOutputStream();
    server.start();
    try (var terminal = new DumbTerminal(new ByteArrayInputStream(new byte[0]), output);
        var backend = new BackendClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "fixture-bearer");
        var client = new TerminalClient(backend, directory, true, terminal)) {
      client.selectInitialProject(directory);
      if (verified) {
        client.command("/approval show request");
        var shown = output.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(shown.contains("https://fixture.invalid/v1"));
        assertTrue(shown.contains("Synthetic outbound text"));
        assertFalse(shown.contains("untrusted fixture preview"));
        assertNull(posted.get());
        client.command("/approval approve request");
        assertEquals(digest, json.readTree(posted.get()).path("reviewedContentFingerprint").asText());
      } else {
        assertThrows(IOException.class, () -> client.command("/approval show request"));
        assertFalse(output.toString(java.nio.charset.StandardCharsets.UTF_8).contains("Synthetic outbound text"));
        assertNull(posted.get());
      }
    } finally {
      server.stop(0);
    }
  }

  /** 検証用に、新たな対象を登録し、後から利用できるようにする。 */
  private static void add(
      com.fasterxml.jackson.databind.node.ArrayNode rows,
      String id,
      String session,
      String status,
      String continuation,
      Instant expires) {
    rows.addObject()
        .put("id", id)
        .put("projectId", "p")
        .put("sessionId", session)
        .put("runId", id)
        .put("status", status)
        .put("continuationState", continuation)
        .put("expiresAt", expires.toString());
  }
}
