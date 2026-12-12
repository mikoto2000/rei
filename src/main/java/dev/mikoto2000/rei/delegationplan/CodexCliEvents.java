package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** One owned stdout, one ephemeral thread, one turn. JSONL has no per-event turn identifier. */
final class CodexCliEvents {
  interface Journal {
    void record(String thread, String terminal, Long subtotal, String usage, String anomaly);
  }

  private static final JsonMapper JSON =
      JsonMapper.builder(
              com.fasterxml.jackson.core.JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNestingDepth(32).build())
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private final Journal journal;
  private final int limit;
  private String thread;
  private boolean started;
  private boolean correlated = true;
  private String terminal;
  private String item;
  private String text;
  private Long tokens;
  private String usageSample;
  private String anomaly;
  private volatile boolean closed;

  void closeObservation() {
    closed = true;
  }

  CodexCliEvents(int limit, Journal journal) {
    this.limit = limit;
    this.journal = journal;
  }

  void read(InputStream pipe) throws IOException {
    try (var input = new BufferedInputStream(pipe)) {
      var line = new ByteArrayOutputStream();
      int total = 0;
      int count = 0;
      int ch;
      while ((ch = input.read()) != -1) {
        if (++total > limit) throw new IOException("Codex stdout limit");
        if (ch != '\n') {
          if (line.size() >= Math.min(limit, 256 * 1024))
            throw new IOException("Codex event limit");
          line.write(ch);
          continue;
        }
        if (++count > 4096) throw new IOException("Codex event count");
        String decoded =
            StandardCharsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(line.toByteArray()))
                .toString();
        line.reset();
        JsonNode event = JSON.readTree(decoded);
        if (event == null || !event.isObject()) throw new IOException("Invalid Codex event");
        accept(event);
      }
      if (line.size() != 0) throw new IOException("Incomplete Codex event");
    }
  }

  private synchronized void accept(JsonNode event) {
    if (closed || !correlated) return;
    String type = event.path("type").asText("");
    if (event.has("turn_id")
        || event.has("session_id")
        || event.has("thread_id") && !"thread.started".equals(type)) {
      correlated = false;
      fault("UNBOUND_CORRELATION");
      return;
    }
    if ("thread.started".equals(type)) {
      String id = event.path("thread_id").asText("");
      if (thread != null || !id.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
        correlated = false;
        fault("THREAD_MISMATCH");
      } else {
        thread = id;
        save();
      }
      return;
    }
    if (thread == null) {
      correlated = false;
      fault("UNBOUND_EVENT");
      return;
    }
    if ("turn.started".equals(type)) {
      if (started || terminal != null) {
        correlated = false;
        fault("ADDITIONAL_TURN");
      }
      started = true;
      return;
    }
    if (!started) {
      fault("MISSING_TURN");
      return;
    }
    if ("turn.completed".equals(type)) {
      var usage = event.path("usage");
      Long subtotal = subtotal(usage);
      var sample = JSON.createObjectNode();
      if (subtotal != null)
        for (var key :
            java.util.List.of(
                "input_tokens",
                "output_tokens",
                "cached_input_tokens",
                "cache_write_input_tokens",
                "reasoning_output_tokens")) {
          if (!usage.has(key)) continue;
          if (!count(usage.get(key))) fault("INVALID_USAGE");
          else sample.put(key, usage.get(key).longValue());
        }
      String detail = subtotal == null ? null : sample.toString();
      if (terminal != null
          && (!"completed".equals(terminal) || !java.util.Objects.equals(detail, usageSample)))
        fault("CONFLICTING_TERMINAL");
      if (subtotal != null && (tokens == null || subtotal > tokens)) {
        tokens = subtotal;
        usageSample = detail;
      }
      if (terminal == null) terminal = "completed";
      save();
      return;
    }
    if ("turn.failed".equals(type)) {
      if (terminal != null) fault("CONFLICTING_TERMINAL");
      if (terminal == null) terminal = "failed";
      save();
      return;
    }
    if (terminal != null
        || !(type.equals("item.started")
            || type.equals("item.updated")
            || type.equals("item.completed"))) {
      fault("UNEXPECTED_EVENT");
      return;
    }
    var entry = event.path("item");
    String kind = entry.path("type").asText("");
    String id = entry.path("id").asText("");
    if (!id.matches("item_[0-9]{1,12}")) {
      fault("INVALID_ITEM");
    } else if (kind.equals("agent_message")) {
      if (item != null && !item.equals(id)) fault("ADDITIONAL_MESSAGE");
      item = id;
      if (type.equals("item.completed")) {
        if (!entry.path("text").isTextual() || text != null) fault("INVALID_MESSAGE");
        else text = entry.get("text").textValue();
      }
    } else if (!kind.equals("reasoning")) fault("UNEXPECTED_ITEM");
  }

  private Long subtotal(JsonNode usage) {
    if (usage.isMissingNode() || usage.isNull()) return null;
    var in = usage.path("input_tokens");
    var out = usage.path("output_tokens");
    if (!count(in) || !count(out) || in.longValue() > Long.MAX_VALUE - out.longValue()) {
      fault("INVALID_USAGE");
      return null;
    }
    long total = in.longValue() + out.longValue();
    // 0.162.1 synthesizes Usage::default when no ThreadTokenUsageUpdated was received.
    return total == 0 ? null : total;
  }

  private static boolean count(JsonNode n) {
    return n.isIntegralNumber() && n.canConvertToLong() && n.longValue() >= 0;
  }

  private void save() {
    journal.record(thread, terminal, tokens, usageSample, anomaly);
  }

  private void fault(String reason) {
    if (anomaly == null) {
      anomaly = reason;
      save();
    }
  }

  synchronized SnapshotObservation finish(boolean clean, boolean active) {
    boolean confirmed = clean && correlated && active && anomaly == null && terminal != null;
    boolean success = confirmed && "completed".equals(terminal) && text != null;
    return new SnapshotObservation(
        confirmed,
        success,
        success ? text : null,
        null,
        Map.of(
            "thread",
            thread == null ? "" : thread,
            "terminal",
            terminal == null ? "" : terminal,
            "item",
            item == null ? "" : item,
            "output",
            success ? text : ""));
  }
}
