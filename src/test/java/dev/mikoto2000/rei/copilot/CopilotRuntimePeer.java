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

  private static java.nio.file.Path history;
  private static final java.util.ArrayList<Object> events = new java.util.ArrayList<>();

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
    boolean sourceMode = mode.startsWith("product-source-");
    if (mode.startsWith("product-resume-")) history = java.nio.file.Path.of(args[1]);
    boolean resumed = false;
    String user = "msg-fixture";
    String api = "api-fixture";
    boolean issued = false;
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
      if (mode.equals("product-implementation-launch-loss")
          && req.path("method").asText().equals("auth.getStatus")) {
        var route = java.nio.file.Path.of(args[1]);
        if (java.nio.file.Files.isDirectory(route))
          try (var ops = java.nio.file.Files.newDirectoryStream(route, "op-*")) {
            if (ops.iterator().hasNext())
              java.nio.file.Files.move(
                  route.resolve("managed"), route.resolve("lost-during-launch"));
          }
      }
      var params = req.path("params");
      String session = params.path("sessionId").asText();
      boolean resume = req.path("method").asText().equals("session.resume");
      if (resume) {
        if (mode.endsWith("-cut")) return;
        if (history == null
            || params.path("continuePendingWork").asBoolean(true)
            || params.path("allowTranscriptRecovery").asBoolean(true)
            || !session.equals(
                JSON.readTree(java.nio.file.Files.readString(history)).path("session").asText()))
          throw new IllegalStateException("unsafe resume");
        resumed = true;
        user = "msg-next";
        if (!mode.endsWith("-repeat")) api = "api-next";
      }
      if (product && (resume || req.path("method").asText().equals("session.create"))) {
        if (!params.path("model").asText().equals("fixture-model")
            || params.path("enableConfigDiscovery").asBoolean(true)
            || !params.path("tools").path("availableTools").isArray()
            || (sourceMode
                ? !params
                        .path("tools")
                        .path("availableTools")
                        .toString()
                        .equals("[\"rei_read_source\"]")
                    || !params
                        .path("tools")
                        .path("definitions")
                        .path(0)
                        .path("hasHandler")
                        .isBoolean()
                    || params
                        .path("tools")
                        .path("definitions")
                        .path(0)
                        .path("hasHandler")
                        .asBoolean()
                : !params.path("tools").path("availableTools").isEmpty()))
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
            case "session.resume" ->
                Map.of(
                    "sessionId", mode.endsWith("-other") ? UUID.randomUUID().toString() : session);
            case "session.getMessages" ->
                Map.of(
                    "events",
                    mode.endsWith("-missing")
                        ? List.of()
                        : JSON.readTree(java.nio.file.Files.readString(history)).path("events"));
            case "session.send" -> Map.of("messageId", user);
            case "session.tools.handlePendingToolCall" -> Map.of("success", true);
            case "session.detach" -> Map.of("success", true);
            default -> Map.of();
          };
      if ("session.send".equals(req.path("method").asText())) {
        if (mode.startsWith("product-resume-retention-"))
          java.nio.file.Files.writeString(
              history.resolveSibling("retention-send-count"),
              "send\n",
              java.nio.file.StandardOpenOption.CREATE,
              java.nio.file.StandardOpenOption.APPEND);
        if (mode.endsWith("disconnect")) return;
      }
      boolean response = "session.tools.handlePendingToolCall".equals(req.path("method").asText());
      if (response) {
        if (issued
            || !sourceMode
            || delayed == null
            || !session.equals(delayed.path("sessionId").asText())
            || !params.path("requestId").asText().equals("request")
            || !"original"
                .equals(
                    JSON.readTree(params.path("result").asText())
                        .path("source")
                        .path("content")
                        .asText())) throw new IllegalStateException("wrong disclosure");
        issued = true;
        java.nio.file.Files.delete(java.nio.file.Path.of("pending"));
        java.nio.file.Files.writeString(java.nio.file.Path.of("applied"), params.toString());
        if (mode.endsWith("-lost")) return;
        if (!mode.endsWith("-missing-proof"))
          java.nio.file.Files.writeString(
              java.nio.file.Path.of("effects"),
              mode.endsWith("only-d")
                  ? "/api-fixture"
                  : mode.endsWith("only-p") ? "initial/-" : "initial/api-fixture");
        params = delayed;
        delayed = null;
      }
      write(Map.of("jsonrpc", "2.0", "id", req.get("id"), "result", result));
      if (sourceMode && !response && "session.send".equals(req.path("method").asText())) {
        if (delayed != null
            || issued
            || JSON.readTree(params.path("prompt").asText()).path("sources").get(0).has("content"))
          throw new IllegalStateException("manifest");
        delayed = params;
        event(
            session,
            "user.message",
            Map.of(
                "clientTurnId",
                params.path("clientTurnId").asText(),
                "messageId",
                "msg-fixture",
                "turnId",
                "turn-fixture",
                "content",
                params.path("prompt").asText()));
        event(
            session,
            "assistant.turn_start",
            Map.of(
                "turnId",
                "turn-fixture",
                "model",
                "fixture-model",
                "interactionId",
                "interaction-fixture"));
        event(
            session,
            "assistant.usage",
            Map.of(
                "apiCallId",
                "initial",
                "model",
                "fixture-model",
                "inputTokens",
                3,
                "outputTokens",
                2,
                "numToolCalls",
                1,
                "toolCounts",
                Map.of(mode.endsWith("initial-tool") ? "shell" : "rei_read_source", 1)));
        var uuid = UUID.randomUUID().toString();
        java.nio.file.Files.writeString(
            java.nio.file.Path.of("pending"),
            String.join("/", session, "turn-fixture", "call", "request", uuid));
        var toolData =
            Map.of(
                "hasHandler",
                false,
                "sessionId",
                mode.endsWith("-foreign") ? "foreign" : session,
                "toolCallId",
                "call",
                "requestId",
                "request",
                "toolName",
                "rei_read_source",
                "arguments",
                mode.endsWith("-invalid")
                    ? Map.of("sourceId", "source-1", "path", "other")
                    : Map.of("sourceId", "source-1"));
        event(session, "external_tool.requested", toolData, uuid);
        if (mode.endsWith("-duplicate")) event(session, "external_tool.requested", toolData);
        continue;
      }
      if (response) event(session, "external_tool.completed", Map.of("requestId", "request"));
      if ("session.send".equals(req.path("method").asText())
          && (resumed && mode.endsWith("-cancel")
              || mode.endsWith("stop")
              || mode.endsWith("revoked")
              || mode.endsWith("expiry")
              || mode.endsWith("cancel-approval"))) {
        delayed = params;
        continue;
      }
      boolean late = delayed != null && "session.abort".equals(req.path("method").asText());
      if (response || "session.send".equals(req.path("method").asText()) || late) {
        if (late) {
          params = delayed;
          delayed = null;
          session = params.path("sessionId").asText();
        }
        String answer = "fixture answer";
        if (product) {
          var source = JSON.readTree(params.path("prompt").asText()).path("sources").get(0);
          if (!sourceMode && !"original".equals(source.path("content").asText()))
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
                          mode.startsWith("product-implementation-")
                              ? Map.of(
                                  "edits",
                                  List.of(
                                      Map.of(
                                          "path",
                                          mode.endsWith("invalid") ? "other.txt" : "note.txt",
                                          "expectedSha256",
                                          source.path("sha256").asText(),
                                          "replacement",
                                          "after\n")))
                              : Map.of("checked", true),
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
        if (mode.endsWith("permission") && !late) {
          delayed = params;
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
        var turn = resumed ? "turn-next" : "turn-fixture";
        var interaction = "interaction-fixture";
        if (!sourceMode)
          event(
              session,
              "user.message",
              Map.of(
                  "clientTurnId",
                  params.path("clientTurnId").asText(),
                  "messageId",
                  user,
                  "turnId",
                  mode.endsWith("foreign-user-turn") ? "different-turn" : turn,
                  "content",
                  params.path("prompt").asText()));
        if (!sourceMode)
          event(
              session,
              "assistant.turn_start",
              Map.of("turnId", turn, "model", "fixture-model", "interactionId", interaction));
        if (mode.endsWith("model-lifecycle"))
          event(session, "model.call_start", Map.of("turnId", turn, "model", "fixture-model"));
        event(
            session,
            "assistant.message",
            Map.of(
                "turnId",
                mode.endsWith("foreign") ? "foreign-turn" : turn,
                "interactionId",
                interaction,
                "messageId",
                resumed ? "answer-next" : "answer-fixture",
                "apiCallId",
                mode.endsWith("message-call-mismatch") ? "different-call" : api,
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
                    api,
                    "inputTokens",
                    10,
                    "outputTokens",
                    4));
        if (history != null) {
          usage.put(
              "accounting",
              Map.of(
                  "sourceSessionId",
                  session,
                  "usageId",
                  resumed && !mode.endsWith("-usage-id") ? "usage2" : "usage1",
                  "sequence",
                  resumed && !mode.endsWith("-sequence") ? 2 : 1));
          usage.put(
              "providerCallId", resumed && !mode.endsWith("-provider") ? "provider2" : "provider1");
          if (resumed) {
            if (mode.endsWith("-counts")) usage.put("toolCounts", Map.of("shell", 1));
            if (mode.endsWith("-reason")) usage.put("finishReason", "tool_calls");
            usage.put("afterResume", true);
            if (!mode.endsWith("-no-generation"))
              usage.put("resumeGeneration", "resume-generation");
          }
        }
        if (mode.endsWith("no-counters")) {
          usage.remove("inputTokens");
          usage.remove("outputTokens");
        }
        if (mode.endsWith("other-session")) event("other-session", "assistant.usage", usage);
        if (mode.endsWith("late-turn")) {
          event(
              session,
              "assistant.turn_start",
              Map.of("turnId", "second", "model", "fixture-model"));
        }
        if (mode.endsWith("fallback")) usage.put("responseModel", "alternate-model");
        if (mode.endsWith("second-tool")) {
          usage.put("finishReason", "tool_calls");
          usage.put("numToolCalls", 1);
        }
        if (mode.endsWith("tool-usage")) usage.put("numToolCalls", 1);
        if (mode.endsWith("foreign-accounting"))
          usage.put(
              "accounting",
              Map.of("sourceSessionId", "foreign-session", "sequence", 1, "usageId", "foreign"));
        if (!mode.endsWith("no-usage")
            && !mode.endsWith("late-usage")
            && !mode.endsWith("other-session")) event(session, "assistant.usage", usage);
        if (mode.endsWith("old-sample")) {
          for (long seq : List.of(3L, 1L)) {
            usage.put(
                "accounting",
                Map.of("sourceSessionId", session, "usageId", "one", "sequence", seq));
            usage.put("cost", seq);
            event(session, "assistant.usage", usage);
          }
        }
        if (mode.endsWith("duplicate")) {
          var duplicate = UUID.randomUUID().toString();
          event(session, "assistant.usage", usage, duplicate);
          event(session, "assistant.usage", usage, duplicate);
        }
        if (mode.endsWith("model-lifecycle")) {
          event(session, "model.call_finished", Map.of("turnId", turn, "outcome", "success"));
          event(
              session,
              "model.call_final_result",
              Map.of("model", "fixture-model", "result", "success"));
        }
        event(session, "assistant.turn_end", Map.of("turnId", turn));
        event(session, "session.idle", Map.of("aborted", late));
        if (mode.endsWith("tail-eof")) return;
        if (mode.endsWith("late-usage")) event(session, "assistant.usage", usage);
        if (mode.endsWith("late-model"))
          event(session, "session.model_change", Map.of("newModel", "different-model"));
        if (mode.endsWith("checkpoint")) {
          for (long sequence : List.of(3L, 1L)) {
            event(
                session,
                "session.usage_checkpoint",
                Map.of(
                    "totalNanoAiu",
                    sequence * 2,
                    "usageAccountingWatermarks",
                    Map.of(session, sequence)));
          }
        }
        if (mode.endsWith("post-idle-start"))
          event(session, "model.call_start", Map.of("turnId", turn, "model", "fixture-model"));
        if (mode.endsWith("summary-extra"))
          event(
              session,
              "session.usage_checkpoint",
              Map.of(
                  "accountingSnapshot",
                  Map.of(
                      "providerModelMetrics",
                      List.of(
                          Map.of(
                              "modelId",
                              "fixture-model",
                              "metrics",
                              Map.of("requests", Map.of("count", 2)))))));
        if (mode.endsWith("fusion"))
          event(session, "session.fusion_route_started", Map.of("fusionId", "fixture-fusion"));
        if (mode.endsWith("shutdown"))
          event(session, "session.shutdown", Map.of("shutdownType", "error", "totalNanoAiu", 5.0));
        if (mode.endsWith("late-extra")) {
          usage.put("apiCallId", "second-call");
          event(session, "assistant.usage", usage);
        }
      }
    }
  }

  private static void event(String session, String type, Map<String, ?> data) throws Exception {
    event(session, type, data, UUID.randomUUID().toString());
  }

  private static void event(String session, String type, Map<String, ?> data, String id)
      throws Exception {
    var payload = Map.of("id", id, "type", type, "data", data);
    if (history != null) {
      events.add(payload);
      if (type.equals("session.idle") && !java.nio.file.Files.exists(history))
        java.nio.file.Files.writeString(
            history,
            JSON.writeValueAsString(Map.of("session", session, "events", events)),
            java.nio.file.StandardOpenOption.CREATE_NEW);
    }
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
