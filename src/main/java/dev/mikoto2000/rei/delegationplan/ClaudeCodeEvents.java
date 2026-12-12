package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.io.InputStream;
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
  private final Receipt receipt;
  private String session;
  private String message;
  private String terminal;
  private String terminalId;
  private String candidate;
  private String result;
  private String anomaly;
  private Long subtotal;
  private String sample;
  private volatile boolean closed;

  ClaudeCodeEvents(String model, int limit, Receipt receipt) {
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
    if (!id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
      fault("INVALID_SESSION");
      save();
      return;
    }
    if (session == null && type.equals("system") && "init".equals(event.path("subtype").asText())) {
      session = id;
      if (!model.equals(event.path("model").asText())
          || !empty(event.path("tools"))
          || !empty(event.path("mcp_servers"))
          || !"dontAsk".equals(event.path("permissionMode").asText())) fault("UNVERIFIED_INIT");
    } else if (!id.equals(session)) {
      fault("FOREIGN_SESSION");
    } else if (event.hasNonNull("parent_tool_use_id")) {
      fault("NESTED_EXECUTION");
    } else if ("assistant".equals(type)) {
      var msg = event.path("message");
      String observed = msg.path("id").asText("");
      if (!observed.matches("[A-Za-z0-9_-]{1,128}")) fault("INVALID_MESSAGE_ID");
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
    } else if ("result".equals(type)) {
      String outcome =
          "success".equals(event.path("subtype").asText())
                  && event.path("is_error").isBoolean()
                  && !event.path("is_error").booleanValue()
              ? "completed"
              : "failed";
      String uuid = event.path("uuid").asText("");
      String output = event.path("result").textValue();
      if (uuid.isEmpty()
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
      usage(event.path("usage"), event.get("total_cost_usd"), event.get("modelUsage"));
    } else fault("UNEXPECTED_EVENT");
    save();
  }

  private static boolean empty(JsonNode node) {
    return node.isArray() && node.isEmpty();
  }

  private void usage(JsonNode usage, JsonNode cost, JsonNode models) {
    if (usage.isMissingNode() || usage.isNull()) return;
    var summary = JsonNodeFactory.instance.objectNode();
    long tokens = 0;
    for (String key :
        java.util.List.of(
            "input_tokens",
            "output_tokens",
            "cache_read_input_tokens",
            "cache_creation_input_tokens")) {
      var n = usage.get(key);
      if (n == null && key.startsWith("cache_")) continue;
      if (n == null
          || !n.isIntegralNumber()
          || !n.canConvertToLong()
          || n.longValue() < 0
          || n.longValue() > Long.MAX_VALUE - tokens) {
        fault("INVALID_USAGE");
        return;
      }
      tokens += n.longValue();
      summary.put(key, n.longValue());
    }
    if (models != null && (!models.isObject() || models.size() != 1 || !models.has(model)))
      fault("MODEL_USAGE_MISMATCH");
    if (cost != null
        && cost.isNumber()
        && cost.decimalValue().signum() >= 0
        && cost.toString().length() < 64) summary.set("reported_cost_usd", cost);
    if (subtotal != null && subtotal > tokens) {
      fault("REGRESSING_USAGE");
      return;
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
