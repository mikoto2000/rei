package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class ClaudeCodeEvents implements ClaimedCliProcess.Events {
  interface Receipt {
    void observe(
        String session,
        String message,
        String terminal,
        Long subtotal,
        String usage,
        String anomaly);
  }

  private final String model;
  private final int limit;
  private final String credential;
  private final Receipt receipt;
  private String session;
  private String message;
  private String terminal;
  private String terminalId;
  private String requestId;
  private String terminalUsage;
  private String candidate;
  private String result;
  private String anomaly;
  private Long subtotal;
  private String sample;
  private final Map<String, Long> counters = new java.util.HashMap<>();
  private volatile boolean closed;

  ClaudeCodeEvents(String model, int limit, String credential, Receipt receipt) {
    this.credential = credential;
    this.model = model;
    this.limit = limit;
    this.receipt = receipt;
  }

  public void read(InputStream input) throws IOException {
    CliJsonLines.read(input, limit, this::accept);
  }

  public void closeObservation() {
    closed = true;
  }

  private synchronized void accept(JsonNode event) {
    if (closed) return;
    String type = event.path("type").asText("");
    String id = event.path("session_id").asText("");
    if (!uuid(id)) {
      fault("INVALID_SESSION");
      save();
      return;
    }
    if (event.hasNonNull("parent_tool_use_id") || event.hasNonNull("agent_id")) {
      fault("NESTED_EXECUTION");
      save();
      return;
    }
    if (session == null && type.equals("system") && "init".equals(event.path("subtype").asText())) {
      session = id;
      if (!"ANTHROPIC_API_KEY".equals(event.path("apiKeySource").asText())
          || !ClaudeCodeInstallations.VERSION.equals(event.path("claude_code_version").asText())
          || !model.equals(event.path("model").asText())
          || !empty(event.path("tools"))
          || !empty(event.path("mcp_servers"))
          || !empty(event.path("skills"))
          || !empty(event.path("plugins"))
          || event.has("agents") && !empty(event.path("agents"))
          || !"dontAsk".equals(event.path("permissionMode").asText())) fault("UNVERIFIED_INIT");
    } else if (!id.equals(session)) {
      fault("FOREIGN_SESSION");
    } else if ("assistant".equals(type)) {
      assistant(event);
    } else if ("result".equals(type)) {
      terminal(event);
    } else fault("UNEXPECTED_EVENT");
    save();
  }

  private void assistant(JsonNode event) {
    if (event.path("aborted").asBoolean(false)
        || event.hasNonNull("resume_reason")
        || event.hasNonNull("supersedes")) fault("INTERRUPTED_OR_REPLACED");
    if (event.hasNonNull("request_id")) {
      String idValue = event.path("request_id").asText("");
      if (!reference(idValue) || requestId != null && !requestId.equals(idValue))
        fault("ADDITIONAL_REQUEST");
      else requestId = idValue;
    }
    var msg = event.path("message");
    if (msg.hasNonNull("stop_reason") && !"end_turn".equals(msg.path("stop_reason").asText()))
      fault("UNEXPECTED_STOP_REASON");
    String observed = msg.path("id").asText("");
    if (!reference(observed)) fault("INVALID_MESSAGE_ID");
    else if (message != null && !message.equals(observed)) fault("ADDITIONAL_MESSAGE");
    else {
      message = observed;
      if (!model.equals(msg.path("model").asText())
          || msg.hasNonNull("error")
          || event.hasNonNull("error")) fault("MODEL_OR_PROVIDER_ERROR");
      var content = msg.path("content");
      if (!content.isArray()
          || content.size() != 1
          || !"text".equals(content.path(0).path("type").asText())
          || !content.path(0).path("text").isTextual()) fault("UNEXPECTED_CONTENT");
      else {
        String value = content.path(0).path("text").textValue();
        if (terminal != null || candidate != null && !candidate.equals(value))
          fault("CONFLICTING_MESSAGE");
        candidate = value;
      }
      usage(msg.path("usage"), null, null);
    }
  }

  private void terminal(JsonNode event) {
    String outcome =
        "success".equals(event.path("subtype").asText())
                && event.path("is_error").isBoolean()
                && !event.path("is_error").booleanValue()
            ? "completed"
            : "failed";
    // A local error result can be emitted after an uncertain external send.
    if ("failed".equals(outcome)) fault("UNCONFIRMED_ERROR_RESULT");
    String rawUuid = event.path("uuid").asText("");
    String uuid = uuid(rawUuid) ? rawUuid : null;
    String output = event.path("result").textValue();
    if (event.hasNonNull("deferred_tool_use")
        || event.hasNonNull("resume_reason")
        || event.hasNonNull("local_command")
        || event.hasNonNull("api_error_status")
        || event.hasNonNull("terminal_reason")
            && !"completed".equals(event.path("terminal_reason").asText())
        || event.hasNonNull("stop_reason") && !"end_turn".equals(event.path("stop_reason").asText())
        || event.has("result_index")
            && (!event.path("result_index").isIntegralNumber()
                || !event.path("result_index").canConvertToLong()
                || event.path("result_index").longValue() != 0)) fault("UNEXPECTED_TERMINATION");
    if (uuid == null
        || event.has("queued_turn_count")
            && (!event.path("queued_turn_count").isIntegralNumber()
                || !event.path("queued_turn_count").canConvertToLong()
                || event.path("queued_turn_count").longValue() != 0)
        || !event.path("num_turns").isIntegralNumber()
        || !event.path("num_turns").canConvertToInt()
        || event.path("num_turns").intValue() != 1
        || !empty(event.path("permission_denials"))) fault("UNVERIFIED_RESULT");
    if (terminal != null
        && (!Objects.equals(result, output)
            || !terminal.equals(outcome)
            || !Objects.equals(terminalId, uuid))) fault("CONFLICTING_RESULT");
    if (terminal == null) {
      terminal = outcome;
      terminalId = uuid;
      result = output;
      if (message == null) fault("RESULT_BEFORE_MESSAGE");
    }
    String fingerprint =
        ClaudeCodeSnapshot.digestValue(
            List.of(
                event.path("usage").toString(),
                event.path("modelUsage").toString(),
                event.path("total_cost_usd").toString()));
    if (terminalUsage != null && !terminalUsage.equals(fingerprint))
      fault("CONFLICTING_ACCOUNTING");
    else terminalUsage = fingerprint;
    usage(event.path("usage"), event.get("total_cost_usd"), event.get("modelUsage"));
  }

  private boolean uuid(String value) {
    return value.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        && !value.contains(credential);
  }

  private boolean reference(String value) {
    return value.matches("[A-Za-z0-9_-]{1,128}")
        && !value.contains(credential)
        && !value.contains("sk-ant-");
  }

  private static boolean empty(JsonNode node) {
    return node.isArray() && node.isEmpty();
  }

  private void usage(JsonNode usage, JsonNode cost, JsonNode models) {
    var summary = JsonNodeFactory.instance.objectNode();
    long tokens = 0;
    for (String key :
        java.util.List.of(
            "input_tokens",
            "output_tokens",
            "cache_read_input_tokens",
            "cache_creation_input_tokens")) {
      var n = usage.get(key);
      if (n == null) {
        if (usage.isObject() && !key.startsWith("cache_")) fault("PARTIAL_USAGE");
        continue;
      }
      if (!n.isIntegralNumber()
          || !n.canConvertToLong()
          || n.longValue() < 0
          || n.longValue() > Long.MAX_VALUE - tokens) {
        fault("INVALID_USAGE");
        return;
      }
      if (n.longValue() < counters.getOrDefault(key, 0L)) {
        fault("REGRESSING_USAGE");
        return;
      }
      tokens += n.longValue();
      summary.put(key, n.longValue());
    }
    if (models != null && (!models.isObject() || models.size() != 1 || !models.has(model)))
      fault("MODEL_USAGE_MISMATCH");
    if (models != null && models.path(model).isObject()) {
      var nativeUsage = summary.putObject("model_usage");
      for (String key :
          List.of(
              "inputTokens",
              "outputTokens",
              "thinkingTokens",
              "cacheReadInputTokens",
              "cacheCreationInputTokens",
              "webSearchRequests")) {
        var count = models.path(model).get(key);
        if (count == null) continue;
        if (!count.isIntegralNumber() || !count.canConvertToLong() || count.longValue() < 0)
          fault("INVALID_MODEL_USAGE");
        else {
          nativeUsage.put(key, count.longValue());
          if (key.equals("webSearchRequests") && count.longValue() != 0) fault("SERVER_TOOL");
        }
      }
    }
    if (usage.hasNonNull("server_tool_use") && !usage.path("server_tool_use").isObject())
      fault("INVALID_TOOL_USAGE");
    if (usage.path("server_tool_use").isObject()
        && java.util.stream.StreamSupport.stream(usage.path("server_tool_use").spliterator(), false)
            .anyMatch(n -> !n.isIntegralNumber() || !n.canConvertToLong() || n.longValue() != 0))
      fault("SERVER_TOOL");
    if (requestId != null) summary.put("request_id", requestId);
    if (terminalId != null) summary.put("result_uuid", terminalId);
    if (cost != null
        && (!cost.isNumber() || cost.decimalValue().signum() < 0 || cost.toString().length() >= 64))
      fault("INVALID_REPORTED_COST");
    if (cost != null
        && cost.isNumber()
        && cost.decimalValue().signum() >= 0
        && cost.toString().length() < 64) summary.set("reported_cost_usd", cost);
    if (!usage.isObject()
        || !usage.has("input_tokens")
            && !usage.has("output_tokens")
            && !usage.has("cache_read_input_tokens")
            && !usage.has("cache_creation_input_tokens")) {
      if (sample == null && !summary.isEmpty()) sample = summary.toString();
      return;
    }
    if (subtotal != null && subtotal > tokens) {
      fault("REGRESSING_USAGE");
      return;
    }
    for (String field :
        List.of(
            "input_tokens",
            "output_tokens",
            "cache_read_input_tokens",
            "cache_creation_input_tokens")) {
      if (summary.has(field)) counters.put(field, summary.get(field).longValue());
    }
    subtotal = tokens;
    sample = summary.toString();
  }

  private void fault(String reason) {
    if (anomaly == null) anomaly = reason;
  }

  private void save() {
    receipt.observe(session, message, terminal, subtotal, sample, anomaly);
  }

  public synchronized SnapshotObservation finish(boolean clean, boolean active) {
    boolean confirmed = clean && active && anomaly == null && terminal != null;
    boolean success =
        confirmed && "completed".equals(terminal) && result != null && result.equals(candidate);
    return new SnapshotObservation(
        confirmed,
        success,
        success ? result : null,
        null,
        Map.of(
            "session",
            session == null ? "" : session,
            "message",
            message == null ? "" : message,
            "terminal",
            terminal == null ? "" : terminal,
            "output",
            success ? result : ""));
  }
}
