package dev.mikoto2000.rei.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jline.terminal.impl.DumbTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 再開した Run の表示先と追加入力の会話が一致することを検証する。 */
class ResumeSessionClientTest {
  /** 履歴の保存先。 */
  @TempDir Path directory;

  /** 再開の出力を購読し、後続の入力を同じ会話へ送信する。 */
  @Test
  void resumeWatchesOutputAndSelectsSessionForNextInput() throws Exception {
    verifyResume(false);
  }

  /** 再開の受付に失敗した場合は元の会話を維持する。 */
  @Test
  void rejectedResumePreservesSession() throws Exception {
    verifyResume(true);
  }

  @Test
  void reconciliationResponseShowsTheOriginalRevisionAndPreservesSession() throws Exception {
    verifyResume(true, null, false, true);
  }

  @Test
  void keyboardSelectionResumesSecondTaskAndUsesItsSession() throws Exception {
    verifyResume(false, "\033[B\r");
  }

  @Test
  void filteredCrossProjectSelectionUsesOwnerWithoutChangingCurrentProject() throws Exception {
    verifyResume(false, "\r", true);
  }

  @Test
  void filteredBatchListsWithoutResuming() throws Exception {
    verifyResume(false, null, true);
  }

  @Test
  void repeatingAnUnacknowledgedCommandUsesItsOriginalRevision() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var head = new AtomicInteger(7);
    var detailReads = new AtomicInteger();
    var submissions = new CopyOnWriteArrayList<Long>();
    var runs = new CopyOnWriteArrayList<String>();
    var output = new ByteArrayOutputStream();
    server.createContext("/api/v1/cli/catalog", e -> reply(e, "{\"commands\":[]}"));
    server.createContext("/api/v1/models/current", e -> reply(e, "{}"));
    server.createContext("/api/v1/resume-overview", e -> reply(e, "{\"enabled\":false}"));
    server.createContext("/api/v1/sessions", e -> reply(e, "{\"items\":[]}"));
    server.createContext("/api/v1/projects", e -> reply(e, "[{\"id\":\"one\",\"name\":\"One\"}]"));
    String path = "/api/v1/projects/one/checkpoints/task";
    server.createContext(
        path,
        e -> {
          detailReads.incrementAndGet();
          reply(e, "{\"revision\":" + head.get() + "}");
        });
    server.createContext(
        path + "/resume",
        e -> {
          long revision =
              BackendClient.JSON.readTree(e.getRequestBody()).path("expectedRevision").asLong(-1);
          submissions.add(revision);
          if (revision != head.get()) {
            e.sendResponseHeaders(409, -1);
            e.close();
            return;
          }
          String run = "run-" + head.getAndIncrement();
          runs.add(run);
          if (runs.size() == 1) {
            // Persist the synthetic Run, then truncate its receipt on the wire.
            e.sendResponseHeaders(202, 100);
            e.getResponseBody().write('{');
            e.close();
          } else {
            reply(e, "{\"runId\":\"" + run + "\",\"sessionId\":\"target\"}");
          }
        });
    server.createContext(
        "/api/v1/runs/run-8/events",
        e -> {
          e.getResponseHeaders().set("Content-Type", "text/event-stream");
          reply(
              e,
              "id: 1\nevent: agent.run.completed\ndata: {\"runId\":\"run-8\",\"payload\":{}}\n\n");
        });
    server.start();
    try (var backend =
            new BackendClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "fixture");
        var client =
            new TerminalClient(
                backend,
                directory,
                true,
                new DumbTerminal(new ByteArrayInputStream(new byte[0]), output))) {
      client.command("/project select one");
      assertThrows(IllegalArgumentException.class, () -> client.command("/resume task"));
      assertEquals(List.of(), submissions);
      assertThrows(IOException.class, () -> client.command("/resume task --revision 7"));
      var notice = output.toString(StandardCharsets.UTF_8);
      assertTrue(notice.contains("/resume show task"), notice);
      assertTrue(notice.contains("/resume task --revision 7"), notice);
      var stale =
          assertThrows(
              BackendClient.ApiException.class, () -> client.command("/resume task --revision 7"));
      assertEquals(409, stale.status());
      assertEquals(List.of(7L, 7L), submissions);
      assertEquals(List.of("run-7"), runs);
      assertNull(client.sessionId());
      client.command("/resume task --revision 8");
      assertEquals(List.of(7L, 7L, 8L), submissions);
      assertEquals(List.of("run-7", "run-8"), runs);
      assertEquals("target", client.sessionId());
      assertEquals(0, detailReads.get());
    } finally {
      server.stop(0);
    }
  }

  /** HTTP と SSE を使って再開と後続の送信先を確認する。 */
  private void verifyResume(boolean fail) throws Exception {
    verifyResume(fail, null);
  }

  private void verifyResume(boolean fail, String keys) throws Exception {
    verifyResume(fail, keys, false);
  }

  private void verifyResume(boolean fail, String keys, boolean across) throws Exception {
    verifyResume(fail, keys, across, false);
  }

  private void verifyResume(boolean fail, String keys, boolean across, boolean reconciliation)
      throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var submittedSession = new AtomicReference<String>();
    var output = new ByteArrayOutputStream();
    var resumedTask = new AtomicReference<String>();
    var resumedProject = new AtomicReference<String>();
    var submittedRevision = new AtomicReference<Long>();
    server.createContext(
        "/api/v1/checkpoints/candidates",
        e -> {
          assertEquals("status=failed", e.getRequestURI().getQuery());
          reply(
              e,
              "[{\"projectId\":\"two\",\"projectName\":\"Two\",\"taskId\":\"second\",\"status\":\"FAILED\",\"request\":\"Cross"
                  + " project request\",\"revision\":9}]");
        });
    server.createContext("/api/v1/cli/catalog", e -> reply(e, "{\"commands\":[]}"));
    server.createContext("/api/v1/models/current", e -> reply(e, "{}"));
    server.createContext("/api/v1/resume-overview", e -> reply(e, "{\"enabled\":false}"));
    server.createContext(
        "/api/v1/sessions",
        e ->
            reply(
                e,
                e.getRequestURI().getPath().endsWith("/previous")
                    ? "{\"sessionId\":\"previous\",\"projectId\":\"one\"}"
                    : "{\"items\":[]}"));
    server.createContext(
        "/api/v1/projects",
        e -> {
          if (e.getRequestURI().getPath().endsWith("/resume")) {
            resumedProject.set(e.getRequestURI().getPath().split("/")[4]);
            resumedTask.set(e.getRequestURI().getPath().split("/")[6]);
            var revision = BackendClient.JSON.readTree(e.getRequestBody()).path("expectedRevision");
            if (revision.isIntegralNumber()) submittedRevision.set(revision.longValue());
            if (fail) {
              reply(
                  e,
                  409,
                  reconciliation
                      ? "{\"message\":\"Checkpoint: RECONCILIATION_REQUIRED\"}"
                      : "{\"message\":\"Resource conflict\"}");
            } else reply(e, "{\"runId\":\"resumed\",\"sessionId\":\"target\"}");
          } else if (e.getRequestURI().getPath().endsWith("/checkpoints")) {
            reply(
                e,
                "[{\"taskId\":\"first\",\"status\":\"INTERRUPTED\",\"request\":\"First\",\"revision\":3},"
                    + "{\"taskId\":\"second\",\"status\":\"INTERRUPTED\",\"request\":\"Second\",\"revision\":5}]");
          } else reply(e, "[{\"id\":\"one\",\"name\":\"One\"},{\"id\":\"two\",\"name\":\"Two\"}]");
        });
    server.createContext(
        "/api/v1/chat",
        e -> {
          submittedSession.set(
              BackendClient.JSON.readTree(e.getRequestBody()).path("sessionId").asText());
          reply(e, "{\"runId\":\"next\",\"sessionId\":\"" + submittedSession.get() + "\"}");
        });
    server.createContext(
        "/api/v1/runs",
        e -> {
          if (e.getRequestURI().getPath().equals("/api/v1/runs/input-targets")) {
            e.sendResponseHeaders(404, -1);
            e.close();
            return;
          }
          String id = e.getRequestURI().getPath().split("/")[4];
          e.getResponseHeaders().set("Content-Type", "text/event-stream");
          reply(
              e,
              "id: 1\nevent: message.completed\ndata: {\"runId\":\""
                  + id
                  + "\",\"timestamp\":\"2026-10-22T00:00:00Z\",\"payload\":{\"messageId\":\"m\",\"role\":\"assistant\",\"text\":\"resumed output\"}}\n\n"
                  + "id: 2\nevent: agent.run.completed\ndata: {\"runId\":\""
                  + id
                  + "\",\"timestamp\":\"2026-10-22T00:00:00Z\",\"payload\":{}}\n\n");
        });
    server.start();
    try (var backend =
            new BackendClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "fixture");
        var client =
            new TerminalClient(
                backend,
                directory,
                true,
                keys == null
                    ? new DumbTerminal(new ByteArrayInputStream(new byte[0]), output)
                    : interactiveTerminal(keys, output))) {
      client.command("/project select one");
      client.command("/session switch previous");
      if (across && keys == null) {
        client.command("/resume --status failed --all");
        assertNull(resumedTask.get());
        assertNull(submittedRevision.get());
        assertTrue(
            output
                .toString(StandardCharsets.UTF_8)
                .contains("Two / [FAILED] Cross project request"));
        assertEquals("previous", client.sessionId());
        return;
      }
      if (fail) {
        var rejected =
            assertThrows(
                BackendClient.ApiException.class,
                () -> client.command("/resume task --revision 7"));
        assertEquals(409, rejected.status());
        assertEquals(reconciliation, rejected.requiresCheckpointReconciliation());
        assertEquals(7L, submittedRevision.get());
        var notice = output.toString(StandardCharsets.UTF_8);
        assertEquals(reconciliation, notice.contains("サーバーが再開状態の照合を要求しました。"), notice);
        assertEquals(reconciliation, notice.contains("/resume show task"), notice);
        assertEquals(reconciliation, notice.contains("/resume task --revision 7"), notice);
      } else {
        client.command(
            across
                ? "/resume --status failed --all"
                : keys == null ? "/resume task --revision 7" : "/resume");
        assertEquals(across ? "two" : "one", resumedProject.get());
        assertEquals(keys == null ? "task" : "second", resumedTask.get());
        assertEquals(across ? 9L : keys == null ? 7L : 5L, submittedRevision.get());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!output.toString(StandardCharsets.UTF_8).contains("resumed output")
            && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("resumed output"));
      }
      assertEquals(across || fail ? "previous" : "target", client.sessionId());
      assertEquals("one", client.projectId());
      client.command("/chat follow-up");
      assertEquals(across || fail ? "previous" : "target", submittedSession.get());
    } finally {
      server.stop(0);
    }
  }

  /** In-memory input with explicit TTY capability, without opening a real console. */
  private static org.jline.terminal.Terminal interactiveTerminal(
      String keys, ByteArrayOutputStream output) throws IOException {
    var terminal =
        new DumbTerminal(new ByteArrayInputStream(keys.getBytes(StandardCharsets.UTF_8)), output);
    terminal.setSize(org.jline.terminal.Size.of(100, 12));
    var provider =
        java.lang.reflect.Proxy.newProxyInstance(
            ResumeSessionClientTest.class.getClassLoader(),
            new Class<?>[] {org.jline.terminal.spi.TerminalProvider.class},
            (proxy, method, args) -> method.getName().equals("isSystemStream") ? true : null);
    return (org.jline.terminal.Terminal)
        java.lang.reflect.Proxy.newProxyInstance(
            ResumeSessionClientTest.class.getClassLoader(),
            new Class<?>[] {org.jline.terminal.spi.TerminalExt.class},
            (proxy, method, args) -> {
              switch (method.getName()) {
                case "getProvider":
                  return provider;
                case "getSystemStream":
                  return org.jline.terminal.spi.SystemStream.Input;
                case "getType":
                  return "xterm";
                default:
                  try {
                    return method.invoke(terminal, args);
                  } catch (java.lang.reflect.InvocationTargetException error) {
                    throw error.getCause();
                  }
              }
            });
  }

  /** サーバー応答を UTF-8 で返す。 */
  private static void reply(HttpExchange exchange, String body) throws IOException {
    reply(exchange, 200, body);
  }

  private static void reply(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }
}
