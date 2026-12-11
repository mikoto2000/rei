package dev.mikoto2000.rei.copilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Offline peer for the actual SDK's spawned JSON-RPC connection. */
public final class CopilotRuntimePeer {
  private static final ObjectMapper JSON = new ObjectMapper();

  private CopilotRuntimePeer() {}

  public static void main(String[] args) throws Exception {
    String mode = args[0];
    if (!List.of(args).contains("--no-auto-login")
        || !List.of(args).contains("--no-auto-update")
        || !List.of(args).contains("--stdio")
        || System.getenv("GITHUB_TOKEN") != null)
      throw new IllegalStateException("unsafe fixture launch");
    boolean product = mode.startsWith("product-");
    if (product && !"offline-fixture-token".equals(System.getenv("COPILOT_SDK_AUTH_TOKEN")))
      throw new IllegalStateException("credential");
    var in = new BufferedInputStream(System.in);
    com.fasterxml.jackson.databind.JsonNode delayed = null;
    while (true) {
      var header = new StringBuilder();
      while (header.indexOf("\r\n\r\n") < 0) {
        int next = in.read();
        if (next < 0) return;
        if (header.length() > 256) throw new IllegalArgumentException("header");
        header.append((char) next);
      }
      int length = Integer.parseInt(header.toString().split(":")[1].trim());
      if (length < 0 || length > 1048576) throw new IllegalArgumentException("frame");
      var req = JSON.readTree(in.readNBytes(length));
      if (!req.has("method") || !req.has("id")) continue;
      var params = req.path("params");
      String session = params.path("sessionId").asText();
      if (product && req.path("method").asText().equals("session.create")) {
        if (!params.path("model").asText().equals("fixture-model")
            || params.path("enableConfigDiscovery").asBoolean(true)
            || !params.path("tools").path("availableTools").isArray()
            || !params.path("tools").path("availableTools").isEmpty())
          throw new IllegalArgumentException("invalid session controls");
      }
      Object result =
          switch (req.path("method").asText()) {
            case "connect" -> Map.of("protocolVersion", mode.equals("protocol") ? 999 : 4);
            case "status.get" ->
                Map.of(
                    "version",
                    mode.equals("version") ? "unexpected" : "1.0.125",
                    "protocolVersion",
                    4);
            case "auth.getStatus" ->
                Map.of(
                    "isAuthenticated",
                    !mode.equals("no-auth"),
                    "login",
                    "fixture",
                    "authType",
                    "token",
                    "host",
                    "github.com");
            case "models.list" ->
                Map.of("models", List.of(Map.of("id", "fixture-model", "name", "Fixture")));
            case "session.create" -> Map.of("sessionId", session);
            case "session.send" -> Map.of("messageId", "msg-fixture");
            case "session.detach" -> Map.of("success", true);
            default -> Map.of();
          };
      if ("session.send".equals(req.path("method").asText()) && mode.endsWith("disconnect")) return;
      write(Map.of("jsonrpc", "2.0", "id", req.get("id"), "result", result));
      if ("session.send".equals(req.path("method").asText())
          && (mode.endsWith("stop") || mode.endsWith("revoked"))) {
        delayed = params;
        continue;
      }
      boolean late = delayed != null && "session.abort".equals(req.path("method").asText());
      if ("session.send".equals(req.path("method").asText()) || late) {
        if (late) {
          params = delayed;
          delayed = null;
          session = params.path("sessionId").asText();
        }
        String answer = "fixture answer";
        if (product) {
          var source = JSON.readTree(params.path("prompt").asText()).path("sources").get(0);
          if (!"original".equals(source.path("content").asText()))
            throw new IllegalStateException("snapshot changed");
          answer =
              JSON.writeValueAsString(
                  Map.of(
                      "conclusion",
                      "checked",
                      "subagent",
                      Map.of(
                          "status",
                          "SUCCESS",
                          "summary",
                          "checked",
                          "result",
                          Map.of("checked", true),
                          "warnings",
                          List.of()),
                      "findings",
                      List.of(),
                      "proposals",
                      List.of(),
                      "unverified",
                      List.of(),
                      "scope",
                      List.of(source.path("path").asText()),
                      "references",
                      List.of(
                          Map.of(
                              "referenceId",
                              source.path("referenceId").asText(),
                              "path",
                              source.path("path").asText(),
                              "quote",
                              "original",
                              "sha256",
                              source.path("sha256").asText()))));
        }
        if (mode.endsWith("permission")) {
          write(
              Map.of(
                  "jsonrpc",
                  "2.0",
                  "method",
                  "permission.request",
                  "id",
                  700,
                  "params",
                  Map.of(
                      "sessionId",
                      session,
                      "permissionRequest",
                      Map.of("kind", "shell", "fullCommandText", "fixture"))));
          continue;
        }
        var turn = "turn-fixture";
        var interaction = "interaction-fixture";
        event(
            session,
            "user.message",
            Map.of(
                "clientTurnId",
                params.path("clientTurnId").asText(),
                "messageId",
                "msg-fixture",
                "turnId",
                mode.endsWith("foreign-user-turn") ? "different-turn" : turn,
                "content",
                params.path("prompt").asText()));
        event(
            session,
            "assistant.turn_start",
            Map.of("turnId", turn, "model", "fixture-model", "interactionId", interaction));
        event(
            session,
            "assistant.message",
            Map.of(
                "turnId",
                mode.endsWith("foreign") ? "foreign-turn" : turn,
                "interactionId",
                interaction,
                "messageId",
                "answer-fixture",
                "model",
                "fixture-model",
                "content",
                answer));
        var usage =
            new java.util.HashMap<String, Object>(
                Map.of(
                    "model",
                    "fixture-model",
                    "apiCallId",
                    "api-fixture",
                    "inputTokens",
                    10,
                    "outputTokens",
                    4));
        if (mode.endsWith("fallback")) usage.put("responseModel", "alternate-model");
        if (mode.endsWith("tool-usage")) usage.put("numToolCalls", 1);
        if (!mode.endsWith("no-usage")) event(session, "assistant.usage", usage);
        if (mode.endsWith("duplicate")) event(session, "assistant.usage", usage);
        event(session, "assistant.turn_end", Map.of("turnId", turn));
        event(session, "session.idle", Map.of("aborted", false));
      }
    }
  }

  private static void event(String session, String type, Map<String, ?> data) throws Exception {
    var payload = Map.of("id", UUID.randomUUID().toString(), "type", type, "data", data);
    write(
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session.event",
            "params",
            Map.of("sessionId", session, "event", payload)));
  }

  private static void write(Map<String, ?> response) throws Exception {
    byte[] bytes = JSON.writeValueAsBytes(response);
    System.out.write(
        ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    System.out.write(bytes);
    System.out.flush();
  }
}
