package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClaudeCodeEventsTest {
  private static final String SESSION = "c20c8b7b-2ffa-489a-a450-d28656ae8a06";
  private static final String INIT =
      "{\"type\":\"system\",\"subtype\":\"init\",\"apiKeySource\":\"ANTHROPIC_API_KEY\",\"claude_code_version\":\"2.1.341\",\"skills\":[],\"plugins\":[],\"tools\":[],\"mcp_servers\":[],\"model\":\"pinned\",\"permissionMode\":\"dontAsk\"}";
  private static final String MESSAGE =
      "{\"type\":\"assistant\",\"message\":{\"model\":\"pinned\",\"id\":\"msg_1\",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"result\"}]}}";
  private static final String RESULT =
      "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"uuid\":\"700a4f9b-7587-4900-b483-38aa6f3aa68f\",\"num_turns\":1,\"permission_denials\":[],\"result\":\"result\",\"usage\":{\"input_tokens\":2,\"output_tokens\":3},\"total_cost_usd\":0.01,\"modelUsage\":{\"pinned\":{\"inputTokens\":2,\"outputTokens\":3}}}";

  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  @ParameterizedTest
  @ValueSource(strings = {"-1", "true", "9223372036854775808", "9223372036854775807", "2"})
  void rejectsBadOrContradictoryCountersAndRetainsFirstSample(String count) throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message("msg_one", "req_one", "{\"input_tokens\":9,\"output_tokens\":3}");
    s.message("msg_one", "req_one", "{\"input_tokens\":" + count + ",\"output_tokens\":3}");
    s.send(RESULT, n -> {});
    assertThat(s.events.finish(true, true).successful()).isFalse();
    assertThat(s.subtotal).isEqualTo(12L);
    assertThat(JSON.readTree(s.evidence).at("/messages/0/usage/input_tokens").asLong())
        .isEqualTo(9L);
  }

  @org.junit.jupiter.api.Test
  void boundsAdditionalSeriesAndStillRetainsOriginalTerminalEvidence() throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    for (int i = 0; i < 9; i++) {
      s.message(
          "m".repeat(122) + i, "r".repeat(122) + i, "{\"input_tokens\":1,\"output_tokens\":2}");
    }
    s.send(RESULT, n -> {});
    assertThat(s.events.finish(true, true).successful()).isFalse();
    assertThat(s.evidence.length()).isLessThanOrEqualTo(2048);
    var evidence = JSON.readTree(s.evidence);
    assertThat(evidence.path("truncated").asBoolean()).isTrue();
    assertThat(evidence.path("messages").size()).isBetween(1, 3);
    assertThat(evidence.path("reported_cost_usd").asDouble()).isEqualTo(0.01);
    assertThat(s.subtotal).isEqualTo(5L);
  }

  @org.junit.jupiter.api.Test
  void cannotAssociateNestedForeignOrInvalidRequestWithOwnedUsage() throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message("msg_one", "req_one", "{\"input_tokens\":7,\"output_tokens\":0}");
    for (String field : java.util.List.of("session_id", "parent_tool_use_id", "request_id")) {
      s.send(
          MESSAGE,
          n -> {
            var body = (com.fasterxml.jackson.databind.node.ObjectNode) n.get("message");
            body.put("id", "msg_unowned");
            body.putObject("usage").put("input_tokens", 999);
            n.put(
                field,
                switch (field) {
                  case "session_id" -> "8bb972f6-ace5-4fc2-8132-937e01959dd1";
                  case "request_id" -> "req_synthetic-claude-key";
                  default -> "nested";
                });
          });
    }
    assertThat(s.evidence).doesNotContain("msg_unowned", "999", "synthetic-claude-key");
    assertThat(s.subtotal).isEqualTo(7L);
    assertThat(s.events.finish(true, true).successful()).isFalse();
  }

  @org.junit.jupiter.api.Test
  void supplementsMissingCountersOnlyInTheSameSeriesAndRejectsOverflow() throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message("msg_one", "req_one", "{\"input_tokens\":10}");
    s.message("msg_one", "req_one", "{\"output_tokens\":0}");
    s.send(RESULT, n -> {});
    assertThat(s.events.finish(true, true).successful()).isTrue();
    s.message("msg_two", "req_two", "{\"input_tokens\":9223372036854775807,\"output_tokens\":1}");
    assertThat(JSON.readTree(s.evidence).at("/messages/1/usage").isMissingNode()).isTrue();
    assertThat(s.subtotal).isEqualTo(10L);
  }

  @org.junit.jupiter.api.Test
  void aModelChangeCannotSupplementTheOriginalMessageSeries() throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message("msg_1", "req_one", "{\"input_tokens\":7,\"output_tokens\":0}");
    s.send(
        MESSAGE,
        n -> {
          n.put("request_id", "req_one");
          var body = (com.fasterxml.jackson.databind.node.ObjectNode) n.get("message");
          body.put("model", "different");
          body.putObject("usage").put("input_tokens", 99).put("output_tokens", 1);
        });
    s.send("{\"type\":\"system\",\"subtype\":\"api_retry\"}", n -> {});
    s.send(RESULT, n -> {});
    assertThat(s.events.finish(true, true).successful()).isFalse();
    var ev = JSON.readTree(s.evidence);
    assertThat(ev.at("/messages/1/model_mismatch").asBoolean()).isTrue();
    assertThat(ev.at("/messages/1/usage/input_tokens").asLong()).isEqualTo(99L);
    assertThat(s.evidence).contains("\"retry\"").doesNotContain("different");
    assertThat(s.subtotal).isEqualTo(7L);
  }

  @org.junit.jupiter.api.Test
  void conflictingTerminalCannotSupplyMissingCostAndDistinctDecimalsStayDistinct()
      throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.send(MESSAGE, n -> {});
    s.send(RESULT, n -> n.remove("total_cost_usd"));
    s.send(RESULT, n -> n.put("result", "different"));
    assertThat(JSON.readTree(s.evidence).has("reported_cost_usd")).isFalse();
    s.send(RESULT, n -> n.put("total_cost_usd", new java.math.BigDecimal("0.100000000000000001")));
    s.send(RESULT, n -> n.put("total_cost_usd", new java.math.BigDecimal("0.100000000000000002")));
    assertThat(s.evidence).contains("0.100000000000000001", "inconsistent", "conflicting_result");
    assertThat(s.events.finish(true, true).successful()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ordinary", "fallback", "multiple", "foreign-model"})
  void iterationBreakdownIsEvidenceAndNeverAddsToTurnUsage(String mode) throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.send(MESSAGE, n -> {});
    s.send(
        RESULT,
        n -> {
          var usage = (com.fasterxml.jackson.databind.node.ObjectNode) n.get("usage");
          var it = usage.putArray("iterations");
          it.addObject()
              .put("type", mode.equals("fallback") ? "fallback_message" : "message")
              .put("model", mode.equals("foreign-model") ? "other" : "pinned")
              .put("input_tokens", 2)
              .put("output_tokens", 3);
          if (mode.equals("multiple"))
            it.addObject().put("type", "fallback_message").put("input_tokens", 55);
        });
    assertThat(s.events.finish(true, true).successful()).isEqualTo(mode.equals("ordinary"));
    var evidence = JSON.readTree(s.evidence);
    assertThat(evidence.at("/result_iterations/count").asInt())
        .isEqualTo(mode.equals("multiple") ? 2 : 1);
    assertThat(evidence.at("/result_iterations/samples/0/input_tokens").asInt()).isEqualTo(2);
    assertThat(s.subtotal).isEqualTo(5L);
  }

  private static final class Stream {
    private Long subtotal;
    private String evidence;
    private String anomaly;
    private final ClaudeCodeEvents events =
        new ClaudeCodeEvents(
            "pinned",
            65536,
            "synthetic-claude-key",
            (s, m, t, n, u, a) -> {
              subtotal = n;
              evidence = u;
              anomaly = a;
            });

    void send(
        String template,
        java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> edit)
        throws Exception {
      var node = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(template);
      node.put("session_id", SESSION);
      edit.accept(node);
      events.read(new ByteArrayInputStream((node + "\n").getBytes(StandardCharsets.UTF_8)));
    }

    void message(String message, String request, String usage) throws Exception {
      var counts = JSON.readTree(usage);
      send(
          MESSAGE,
          node -> {
            node.put("request_id", request);
            var body = (com.fasterxml.jackson.databind.node.ObjectNode) node.get("message");
            body.put("id", message);
            body.set("usage", counts);
          });
    }
  }

  @org.junit.jupiter.api.Test
  void retainsKnownCacheAndSeparatesMessageFromMainLoopTotal() throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message(
        "msg_one",
        "req_one",
        "{\"input_tokens\":100,\"output_tokens\":20,\"cache_read_input_tokens\":50}");
    s.message(
        "msg_one",
        "req_one",
        "{\"input_tokens\":100,\"output_tokens\":20,\"cache_read_input_tokens\":null}");
    s.send(RESULT, n -> {});
    assertThat(s.events.finish(true, true).successful()).isTrue();
    var evidence = JSON.readTree(s.evidence);
    assertThat(evidence.at("/messages/0/usage/cache_read_input_tokens").asInt()).isEqualTo(50);
    assertThat(evidence.at("/result_usage/input_tokens").asInt()).isEqualTo(2);
    assertThat(s.subtotal).isEqualTo(170L);
  }

  @org.junit.jupiter.api.Test
  void addsCostModelAndTerminalIdentityWithoutTokenUpdate() throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message("msg_one", "req_one", "{\"input_tokens\":100,\"output_tokens\":20}");
    s.send(
        RESULT,
        n -> {
          n.remove("usage");
          n.remove("total_cost_usd");
        });
    s.send(RESULT, n -> n.remove("usage"));
    s.send(RESULT, n -> n.remove("usage"));
    assertThat(s.events.finish(true, true).successful()).isTrue();
    var evidence = JSON.readTree(s.evidence);
    assertThat(evidence.path("result_uuid").asText()).startsWith("700a4f9b");
    assertThat(evidence.path("reported_cost_usd").asDouble()).isEqualTo(0.01);
    assertThat(evidence.at("/model_usage/inputTokens").asLong()).isEqualTo(2);
    assertThat(s.subtotal).isEqualTo(120L);
    s.send(
        RESULT,
        n -> {
          n.remove("usage");
          n.put("total_cost_usd", 0.02);
        });
    assertThat(s.events.finish(true, true).successful()).isFalse();
    assertThat(JSON.readTree(s.evidence).path("reported_cost_usd").asDouble()).isEqualTo(0.01);
  }

  @ParameterizedTest
  @ValueSource(strings = {"msg_one", "msg_two"})
  void retainsSeparateAdditionalExecutionWithoutSummingOrReopeningAdoption(String other)
      throws Exception {
    var s = new Stream();
    s.send(INIT, n -> {});
    s.message("msg_one", "req_one", "{\"input_tokens\":100,\"output_tokens\":20}");
    for (int i = 0; i < 2; i++)
      s.message(other, "req_two", "{\"input_tokens\":3,\"output_tokens\":4}");
    s.send(RESULT, n -> {});
    assertThat(s.events.finish(true, true).successful()).isFalse();
    var ev = JSON.readTree(s.evidence);
    assertThat(ev.path("messages").size()).isEqualTo(2);
    assertThat(ev.at("/messages/1/request_id").asText()).isEqualTo("req_two");
    assertThat(ev.at("/messages/1/usage/input_tokens").asLong()).isEqualTo(3);
    assertThat(s.subtotal).isEqualTo(120L);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "aborted",
        "reported_failure",
        "nested_init",
        "agent_id",
        "supersedes",
        "resume_reason",
        "stop_reason",
        "extra_model",
        "result_stop",
        "deferred_tool",
        "result_index",
        "terminal_reason",
        "invalid_server_tool",
        "foreign",
        "retry",
        "late_result",
        "tool_context",
        "partial",
        "zero",
        "bad_cost",
        "reordered"
      })
  void violationsCloseAdoptionAndKeepOnlyCorrelatedEvidence(String mode) throws Exception {
    var events = new ArrayList<String>();
    events.add(
        mode.equals("nested_init")
            ? INIT.replace("\"tools\":", "\"agent_id\":\"another\",\"tools\":")
            : mode.equals("tool_context")
                ? INIT.replace("\"tools\":[]", "\"agents\":[\"delegate\"],\"tools\":[]")
                : INIT);
    String msg =
        switch (mode) {
          case "aborted" -> MESSAGE.replace("\"message\":", "\"aborted\":true,\"message\":");
          case "agent_id" ->
              MESSAGE.replace("\"message\":", "\"agent_id\":\"nested\",\"message\":");
          case "supersedes" ->
              MESSAGE.replace("\"message\":", "\"supersedes\":[\"other\"],\"message\":");
          case "resume_reason" ->
              MESSAGE.replace("\"message\":", "\"resume_reason\":\"restart\",\"message\":");
          case "stop_reason" -> MESSAGE.replace("end_turn", "tool_use");
          default -> MESSAGE;
        };
    if (!mode.equals("reordered")) events.add(msg);
    if (mode.equals("retry")) events.add("{\"type\":\"system\",\"subtype\":\"api_retry\"}");
    String end =
        switch (mode) {
          case "result_stop" ->
              RESULT.replace("\"num_turns\":", "\"stop_reason\":\"tool_use\",\"num_turns\":");
          case "result_index" ->
              RESULT.replace("\"num_turns\":", "\"result_index\":1,\"num_turns\":");
          case "terminal_reason" ->
              RESULT.replace(
                  "\"num_turns\":", "\"terminal_reason\":\"aborted_tools\",\"num_turns\":");
          case "deferred_tool" ->
              RESULT.replace("\"num_turns\":", "\"deferred_tool_use\":{},\"num_turns\":");
          case "invalid_server_tool" ->
              RESULT.replace("\"input_tokens\":", "\"server_tool_use\":true,\"input_tokens\":");
          case "reported_failure" ->
              RESULT
                  .replace("\"subtype\":\"success\"", "\"subtype\":\"error_during_execution\"")
                  .replace("\"is_error\":false", "\"is_error\":true");
          case "extra_model" -> RESULT.replace("\"pinned\":{", "\"other\":{");
          case "partial" -> RESULT.replace(",\"output_tokens\":3", "");
          case "zero" ->
              RESULT.replace(
                  "\"input_tokens\":2,\"output_tokens\":3",
                  "\"input_tokens\":0,\"output_tokens\":0");
          case "bad_cost" -> RESULT.replace("0.01", "-1");
          default -> RESULT;
        };
    events.add(end);
    if (mode.equals("late_result")) events.add(end.replace("700a4f9b", "800a4f9b"));
    if (mode.equals("reordered")) events.add(msg);
    var latest = new java.util.concurrent.atomic.AtomicReference<Long>();
    var parsed =
        new ClaudeCodeEvents(
            "pinned", 65536, "synthetic-claude-key", (s, m, t, n, u, a) -> latest.set(n));
    for (String line : events) {
      String id =
          mode.equals("foreign") && line == end ? "db01a399-7195-428c-b0f3-c48167dcca48" : SESSION;
      String scoped = "{\"session_id\":\"" + id + "\"," + line.substring(1) + "\n";
      parsed.read(new ByteArrayInputStream(scoped.getBytes(StandardCharsets.UTF_8)));
    }
    var observation = parsed.finish(true, true);
    if (mode.equals("zero")) assertThat(latest.get()).isZero();
    else if (mode.equals("partial")) assertThat(latest.get()).isEqualTo(2L);
    else if (mode.equals("foreign") || mode.equals("nested_init"))
      assertThat(latest.get()).isNull();
    else assertThat(latest.get()).isEqualTo(5L);
    if (!mode.equals("zero")) {
      assertThat(observation.successful()).isFalse();
      assertThat(observation.confirmsTermination()).isFalse();
    }
    assertThat(observation.totalTokens()).isNull();
  }
}
