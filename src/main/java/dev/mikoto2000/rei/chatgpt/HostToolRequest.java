package dev.mikoto2000.rei.chatgpt;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;

/** IDs are scoped to the owning managed instance. rpc is a typed JSON scalar. */
public record HostToolRequest(String thread, String turn, String call, String rpc) {
  /** Opt-in by a trusted transport. Ordinary process channels cannot prove request liveness. */
  public interface Channel extends PlanAppServerRpc.Session {
    /**
     * Bind once to the generation captured at poll, never look up a replacement by RPC id. Any
     * invalidation while queued or parsing must make the original reply unavailable.
     */
    Reply bind(HostToolRequest request);
  }

  /** The two independent effects and the subset already included in turn usage. */
  public record Effects(boolean parent, boolean response, Integer includedTokens) {}

  /**
   * One non-transferable generation. The endpoint serializes consumption with invalidation, EOF,
   * disconnect and id reuse. Recheck the host fence inside that boundary. False proves no bytes
   * could have been handed off. A throw (including a lost acknowledgment) is always ambiguous.
   */
  public interface Reply {
    boolean current();

    boolean disconnected();

    boolean submit(String frame, Runnable fence);

    /** Evidence for this submission only, read together under the same generation fence. */
    Effects effects();
  }

  public interface Handler {
    void receive(HostToolRequest request);

    boolean advance(Runnable live, java.util.function.BiPredicate<String, Runnable> write);

    void accepted();

    void completed(boolean parent, boolean response, Integer included);
  }

  private static final ObjectMapper JSON = new ObjectMapper();
  static final String NAME = "rei_read_source";

  static List<Object> declaration() {
    return List.of(
        Map.of(
            "type",
            "function",
            "name",
            NAME,
            "description",
            "Read one untrusted fixed source",
            "inputSchema",
            Map.of(
                "type",
                "object",
                "properties",
                Map.of("sourceId", Map.of("type", "string", "enum", List.of("source-1"))),
                "required",
                List.of("sourceId"),
                "additionalProperties",
                false)));
  }

  static void check(boolean valid) {
    if (!valid) throw ChatGptException.of(ChatGptException.Code.PERMISSION_DENIED);
  }

  static boolean tool(JsonNode p) {
    var args = p.path("arguments");
    return NAME.equals(p.path("tool").textValue())
        && (!p.has("namespace") || p.get("namespace").isNull())
        && args.isObject()
        && args.size() == 1
        && "source-1".equals(args.path("sourceId").textValue());
  }

  static HostToolRequest read(JsonNode frame, String thread, String turn) {
    var p = frame.path("params");
    var id = frame.path("id");
    check(
        frame.size() == 3
            && "item/tool/call".equals(frame.path("method").textValue())
            && p.isObject()
            && p.size() == (p.has("namespace") ? 6 : 5)
            && tool(p)
            && thread.equals(p.path("threadId").textValue())
            && turn.equals(p.path("turnId").textValue())
            && identifier(p.path("callId"))
            && (identifier(id)
                || id.isIntegralNumber() && id.canConvertToLong() && id.longValue() >= 0));
    return new HostToolRequest(thread, turn, p.get("callId").textValue(), id.toString());
  }

  private static boolean identifier(JsonNode n) {
    return n.isTextual() && n.textValue().matches("[A-Za-z0-9_-]{1,128}");
  }

  public String frame(String content) {
    try {
      String reply =
          "{\"id\":"
              + rpc
              + ",\"result\":{\"success\":true,\"contentItems\":[{\"type\":\"inputText\",\"text\":"
              + JSON.writeValueAsString(content)
              + "}]}}";
      check(!content.isBlank() && reply.getBytes(UTF_8).length <= 65536);
      return reply;
    } catch (java.io.IOException bad) {
      throw ChatGptException.of(ChatGptException.Code.PROTOCOL);
    }
  }

  @Override
  public String toString() {
    return "HostToolRequest[protected]";
  }
}
