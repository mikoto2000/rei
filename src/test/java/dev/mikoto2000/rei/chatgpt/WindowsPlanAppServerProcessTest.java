package dev.mikoto2000.rei.chatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * 判定期間計画アプリケーションサーバープロセスの結果と状態の契約を検証するテスト。
 *
 * <p>No login/Turn: real native launcher and MXC filesystem helper, opt-in locally.
 */
@EnabledOnOs(OS.WINDOWS)
class WindowsPlanAppServerProcessTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** ChatGPTとの連携で、時刻や期限に応じて、待機・実行・保存の扱いを切り替えることを確認する。 */
  @Test
  @EnabledIfEnvironmentVariable(named = "REI_TEST_WINDOWS_CODEX", matches = "(?i)[A-Z]:.+")
  @org.junit.jupiter.api.Tag("integration")
  void nativeProcessHasDeadlineEvenWhenNoRpcIsSent() throws Exception {
    var launcher =
        new WindowsPlanAppServerLauncher(
            new PlanAppServerProperties(
                true, root, null, System.getenv("REI_TEST_WINDOWS_CODEX"), "windows"));
    var token =
        new TokenSet(
            "fixture",
            "fixture",
            "fixture",
            null,
            "dummy-no-inference",
            null,
            Set.of(),
            Instant.now().plusSeconds(60).getEpochSecond());
    var started = launcher.start(token, Duration.ofSeconds(1), () -> false);
    long pid = ((AppServerProcessSession) started.session()).pid();
    var session = started.session();
    try (session) {
      ProcessHandle.of(pid).orElseThrow().onExit().get(4, java.util.concurrent.TimeUnit.SECONDS);
      assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }
    try (var homes = Files.list(root)) {
      assertEquals(0, homes.count());
    }
  }

  /** ChatGPTとの連携で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  @EnabledIfEnvironmentVariable(named = "REI_TEST_WINDOWS_CODEX", matches = "(?i)[A-Z]:.+")
  @org.junit.jupiter.api.Tag("integration")
  void startsNativeRestrictedThreadThenDeletesOwnHome() throws Exception {
    var launcher =
        new WindowsPlanAppServerLauncher(
            new PlanAppServerProperties(
                true, root, null, System.getenv("REI_TEST_WINDOWS_CODEX"), "windows"));
    var token =
        new TokenSet(
            "fixture",
            "fixture",
            "fixture",
            null,
            "dummy-no-inference",
            null,
            Set.of(),
            Instant.now().plusSeconds(60).getEpochSecond());
    var started = launcher.start(token, Duration.ofSeconds(20), () -> false);
    var json = new ObjectMapper();
    long ownedPid = ((AppServerProcessSession) started.session()).pid();
    try (var session = started.session()) {
      session.send(
          json.writeValueAsString(
              Map.of(
                  "id",
                  1,
                  "method",
                  "initialize",
                  "params",
                  Map.of(
                      "clientInfo",
                      Map.of("name", "rei", "version", "1.0"),
                      "capabilities",
                      Map.of("experimentalApi", true)))));
      var init = response(session, 1, json);
      assertTrue(init.path("userAgent").asText().startsWith("rei/" + launcher.version() + " "));
      assertEquals("windows", init.path("platformOs").asText());
      session.send("{\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"id\":6,\"method\":\"account/read\",\"params\":{\"refreshToken\":false}}");
      var account = response(session, 6, json);
      assertFalse(account.path("requiresOpenaiAuth").asBoolean(true));
      assertFalse(account.hasNonNull("workspaceRouting"));
      assertFalse(account.hasNonNull("account"), account.path("account").path("type").asText());
      session.send("{\"id\":10,\"method\":\"model/list\",\"params\":{\"limit\":100}}");
      var models = response(session, 10, json);
      assertTrue(models.path("data").isArray());

      session.send(
          json.writeValueAsString(
              Map.of(
                  "id",
                  2,
                  "method",
                  "thread/start",
                  "params",
                  Map.of(
                      "cwd",
                      started.cwd(),
                      "ephemeral",
                      true,
                      "model",
                      "gpt-5.3-codex",
                      "modelProvider",
                      "rei_plan",
                      "permissions",
                      "rei-read",
                      "approvalPolicy",
                      "untrusted",
                      "approvalsReviewer",
                      "user"))));
      var thread = response(session, 2, json);
      assertEquals(started.cwd(), thread.path("cwd").asText());
      assertEquals("rei-read", thread.path("activePermissionProfile").path("id").asText());
      assertEquals("readOnly", thread.path("sandbox").path("type").asText());
      assertFalse(thread.path("sandbox").path("networkAccess").asBoolean());
      assertEquals(0, thread.path("instructionSources").size());
    }
    try (var homes = Files.list(root)) {
      assertEquals(0, homes.count());
    }
    assertFalse(ProcessHandle.of(ownedPid).map(ProcessHandle::isAlive).orElse(false));
  }

  /** 検証で使用する応答を、指定された条件に合わせて用意する。 */
  private JsonNode response(PlanAppServerRpc.Session session, int id, ObjectMapper json)
      throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (System.nanoTime() < deadline) {
      String line = session.poll(Duration.ofMillis(100));
      if (line == null) fail("Native process ended");
      if (line.isEmpty()) continue;
      var value = json.readTree(line);
      if (value.path("id").asInt() == id) {
        assertFalse(value.has("error"), value.toString());
        return value.get("result");
      }
    }
    throw new AssertionError("Native response deadline");
  }
}
