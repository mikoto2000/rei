package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.databind.JsonNode;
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
  private final String credential;
  private final Receipt receipt;
  private String session;
  private String message;
  private String terminal;
  private String terminalId;
  private String requestId;
  private final ClaudeCodeAccounting accounting = new ClaudeCodeAccounting(this::fault);
  private String candidate;
  private String result;
  private String anomaly;
  private volatile boolean closed;

  ClaudeCodeEvents(String model, int limit, String credential, Receipt receipt) {
    this.credential = credential;
    this.model = model;
    this.limit = limit;
    this.receipt = receipt;
  }

  public void read(InputStream input) throws IOException {
    CliJsonLines.readExactDecimals(input, limit, this::accept);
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
      if (id.equals(session)) accounting.signal("nested");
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
    } else if ("system".equals(type) && "api_retry".equals(event.path("subtype").textValue())) {
      accounting.signal("retry");
      fault("API_RETRY");
    } else fault("UNEXPECTED_EVENT");
    save();
  }

  private void assistant(JsonNode event) {
    if (event.hasNonNull("supersedes")) accounting.signal("replaced");
    if (event.hasNonNull("resume_reason")) accounting.signal("resumed");
    if (event.path("aborted").asBoolean(false)) accounting.signal("aborted");
    if (event.path("aborted").asBoolean(false)
        || event.hasNonNull("resume_reason")
        || event.hasNonNull("supersedes")) fault("INTERRUPTED_OR_REPLACED");
    String request = event.path("request_id").textValue();
    boolean validRequest = !event.hasNonNull("request_id") || request != null && reference(request);
    if (!validRequest) fault("INVALID_REQUEST_ID");
    boolean extraRequest = request != null && requestId != null && !request.equals(requestId);
    if (extraRequest) fault("ADDITIONAL_REQUEST");
    var msg = event.path("message");
    if (msg.hasNonNull("stop_reason") && !"end_turn".equals(msg.path("stop_reason").asText()))
      fault("UNEXPECTED_STOP_REASON");
    String observed = msg.path("id").textValue();
    if (observed == null || !reference(observed)) fault("INVALID_MESSAGE_ID");
    else {
      boolean extraMessage = message != null && !message.equals(observed);
      if (extraMessage) fault("ADDITIONAL_MESSAGE");
      String observedModel = msg.path("model").textValue();
      if (validRequest && observedModel != null && observedModel.length() <= 128)
        accounting.message(
            observed,
            request,
            observedModel,
            model.equals(msg.path("model").asText()),
            msg.path("usage"),
            !extraMessage && !extraRequest);
      if (extraMessage || extraRequest) return;
      if (validRequest && request != null) requestId = request;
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
        if (candidate != null && !candidate.equals(value)) fault("CONFLICTING_MESSAGE");
        candidate = value;
      }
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
            || uuid == null
            || !Objects.equals(terminalId, uuid))) {
      accounting.signal("conflicting_result");
      fault("CONFLICTING_RESULT");
      return;
    }
    if (terminal == null) {
      terminal = outcome;
      terminalId = uuid;
      result = output;
      if (message == null) fault("RESULT_BEFORE_MESSAGE");
    }
    accounting.result(
        uuid, event.path("usage"), event.get("total_cost_usd"), event.get("modelUsage"), model);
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

  private void fault(String reason) {
    if (anomaly == null) anomaly = reason;
  }

  private void save() {
    receipt.observe(
        session, message, terminal, accounting.subtotal(), accounting.sample(), anomaly);
  }

  public synchronized SnapshotObservation finish(boolean clean, boolean active) {
    if (accounting.partial() && anomaly == null) {
      fault("PARTIAL_USAGE");
      save();
    }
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
