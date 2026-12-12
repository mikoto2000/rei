package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Bounded evidence from one owned stream. Message, main-loop and per-model reports may overlap. */
final class ClaudeCodeAccounting {
  private static final List<String> TOKENS =
      List.of(
          "input_tokens",
          "output_tokens",
          "cache_read_input_tokens",
          "cache_creation_input_tokens");
  private static final List<String> MODEL_COUNTS =
      List.of(
          "inputTokens",
          "outputTokens",
          "cacheReadInputTokens",
          "cacheCreationInputTokens",
          "thinkingTokens",
          "cacheCreationEphemeral5mInputTokens",
          "cacheCreationEphemeral1hInputTokens",
          "webSearchRequests");
  private static final int MAX_MESSAGES = 3;
  private final String[] observedModels = new String[MAX_MESSAGES];
  private final java.util.Set<String> signals = new java.util.LinkedHashSet<>();
  private final Consumer<String> fault;
  private ObjectNode evidence = JsonNodeFactory.instance.objectNode().put("version", 2);
  private Long subtotal;
  private boolean conflicting;

  ClaudeCodeAccounting(Consumer<String> fault) {
    this.fault = fault;
  }

  void message(
      String id,
      String request,
      String observedModel,
      boolean expectedModel,
      JsonNode usage,
      boolean primary) {
    var next = evidence.deepCopy();
    var messages = next.withArray("messages");
    int index = find(messages, id, request, observedModel);
    ObjectNode entry;
    if (index == messages.size()) {
      if (messages.size() == MAX_MESSAGES) {
        truncated();
        return;
      }
      observedModels[index] = observedModel;
      entry = messages.addObject().put("message_id", id);
      if (request != null) entry.put("request_id", request);
    } else entry = (ObjectNode) messages.get(index);
    if (!expectedModel) entry.put("model_mismatch", true);
    Long tokens = counters(entry, "usage", usage);
    iterations(entry, "iterations", usage, observedModel);
    // Leave space for terminal identity, result usage, the model breakdown and the cost.
    if (messages.toString().length() > 1050) {
      truncated();
      return;
    }
    retain(next, primary && expectedModel ? tokens : null, "messages/" + index);
  }

  private int find(ArrayNode entries, String message, String request, String observedModel) {
    for (int i = 0; i < entries.size(); i++) {
      var entry = entries.get(i);
      if (message.equals(entry.path("message_id").textValue())
          && Objects.equals(observedModels[i], observedModel)
          && Objects.equals(request, entry.path("request_id").textValue())) return i;
    }
    return entries.size();
  }

  void result(String uuid, JsonNode usage, JsonNode cost, JsonNode models, String model) {
    var next = evidence.deepCopy();
    if (uuid != null) next.put("result_uuid", uuid);
    Long tokens = counters(next, "result_usage", usage);
    cost(next, "reported_cost_usd", cost);
    if (models != null && !models.isNull()) {
      if (!models.isObject() || models.size() != 1 || !models.path(model).isObject())
        fault.accept("MODEL_USAGE_MISMATCH");
      if (models.path(model).isObject()) {
        var breakdown = next.withObjectProperty("model_usage");
        cost(breakdown, "costUSD", models.path(model).get("costUSD"));
        for (String key : MODEL_COUNTS) {
          var count = models.path(model).get(key);
          if (count == null || count.isNull()) continue;
          if (!validCount(count)) fault.accept("INVALID_MODEL_USAGE");
          else {
            merge(breakdown, key, count);
            if ("webSearchRequests".equals(key) && count.longValue() != 0)
              fault.accept("SERVER_TOOL");
          }
        }
      }
    }
    iterations(next, "result_iterations", usage, model);
    retain(next, tokens, "result_usage");
  }

  private void iterations(ObjectNode owner, String key, JsonNode usage, String model) {
    var list = usage.path("iterations");
    if (list.isMissingNode() || list.isNull()) return;
    if (!list.isArray()) {
      fault.accept("UNEXPECTED_ITERATION");
      return;
    }
    if (list.isEmpty()) return;
    var report = JsonNodeFactory.instance.objectNode().put("count", list.size());
    var samples = report.putArray("samples");
    if (list.size() > 1) fault.accept("UNEXPECTED_ITERATION");
    if (list.size() > 2) report.put("truncated", true);
    for (int i = 0; i < Math.min(2, list.size()); i++) {
      var part = list.get(i);
      String type = part.path("type").asText("");
      var sample = samples.addObject();
      sample.put(
          "type",
          switch (type) {
            case "message", "fallback_message", "compaction" -> type;
            default -> "other";
          });
      boolean mismatch = part.hasNonNull("model") && !model.equals(part.path("model").textValue());
      if (mismatch) sample.put("model_mismatch", true);
      if (mismatch || !type.equals("message")) fault.accept("UNEXPECTED_ITERATION");
      for (String field : TOKENS) {
        var count = part.get(field);
        if (count == null || count.isNull()) continue;
        if (validCount(count)) sample.put(field, count.longValue());
        else fault.accept("INVALID_USAGE");
      }
    }
    var previous = owner.get(key);
    if (previous == null) owner.set(key, report);
    else if (!previous.equals(report)) {
      conflicting = true;
      fault.accept("CONFLICTING_ACCOUNTING");
    }
  }

  private void cost(ObjectNode target, String name, JsonNode value) {
    if (value == null || value.isNull()) return;
    if (!value.isNumber() || value.toString().length() >= 64 || value.decimalValue().signum() < 0)
      fault.accept("INVALID_REPORTED_COST");
    else merge(target, name, value);
  }

  private Long counters(ObjectNode owner, String name, JsonNode usage) {
    if (usage == null || usage.isMissingNode() || usage.isNull()) return null;
    if (!usage.isObject()) {
      fault.accept("INVALID_USAGE");
      return null;
    }
    var tools = usage.path("server_tool_use");
    if (!tools.isMissingNode() && !tools.isNull()) {
      if (!tools.isObject()) fault.accept("INVALID_TOOL_USAGE");
      else
        for (var count : tools) {
          if (!validCount(count) || count.longValue() != 0) fault.accept("SERVER_TOOL");
        }
    }
    var counts =
        owner.path(name).isObject()
            ? ((ObjectNode) owner.get(name)).deepCopy()
            : JsonNodeFactory.instance.objectNode();
    for (String key : TOKENS) {
      var count = usage.get(key);
      if (count == null || count.isNull()) continue;
      if (validCount(count)) merge(counts, key, count);
      else fault.accept("INVALID_USAGE");
    }
    if (counts.isEmpty()) return null;
    long sum = 0;
    for (var count : counts) {
      if (count.longValue() > Long.MAX_VALUE - sum) {
        fault.accept("INVALID_USAGE");
        return null;
      }
      sum += count.longValue();
    }
    owner.set(name, counts);
    return sum;
  }

  private static boolean validCount(JsonNode n) {
    return n.isIntegralNumber() && n.canConvertToLong() && n.longValue() >= 0;
  }

  private void merge(ObjectNode target, String key, JsonNode value) {
    var previous = target.get(key);
    if (previous == null) target.set(key, value);
    else if (previous.decimalValue().compareTo(value.decimalValue()) != 0) {
      conflicting = true;
      fault.accept("CONFLICTING_ACCOUNTING");
    }
  }

  private void retain(ObjectNode next, Long tokens, String source) {
    boolean largest = tokens != null && (subtotal == null || tokens >= subtotal);
    if (largest) next.put("subtotal_source", source);
    if (next.toString().length() > 1900) {
      truncated();
      return;
    }
    evidence = next;
    if (largest) subtotal = tokens;
  }

  private void truncated() {
    evidence.put("truncated", true);
    fault.accept("ACCOUNTING_LIMIT");
  }

  boolean partial() {
    if (partial(evidence.path("result_usage"))) return true;
    for (var msg : evidence.path("messages")) {
      if (partial(msg.path("usage"))) return true;
    }
    return false;
  }

  private static boolean partial(JsonNode counts) {
    return counts.isObject() && (!counts.has("input_tokens") || !counts.has("output_tokens"));
  }

  Long subtotal() {
    return subtotal;
  }

  void signal(String name) {
    signals.add(name);
  }

  String sample() {
    var view = evidence.deepCopy();
    if (conflicting) view.put("inconsistent", true);
    if (!signals.isEmpty()) signals.forEach(view.putArray("signals")::add);
    return view.size() == 1 ? null : view.toString();
  }
}
