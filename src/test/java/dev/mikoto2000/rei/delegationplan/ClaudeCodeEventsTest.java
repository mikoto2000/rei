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
