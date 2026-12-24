package dev.mikoto2000.rei.copilot;

import com.microsoft.copilot.ConnectionState;
import com.microsoft.copilot.CopilotSession;
import com.microsoft.copilot.generated.ExternalToolRequestedEvent;
import com.microsoft.copilot.generated.rpc.SessionToolsHandlePendingToolCallParams;
import com.microsoft.copilot.generated.rpc.SessionToolsHandlePendingToolCallResult;
import com.microsoft.copilot.rpc.ToolDefinition;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * One declaration without an SDK handler. Only the original, still pending call may be answered.
 */
public final class CopilotSource {
  private static final String NAME = "rei_read_source";
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  public interface Host {
    void requested();

    void prepare(
        String session, String turn, String call, String request, Function<String, String> encode);

    boolean advance(Runnable live, BiPredicate<String, Runnable> send);

    void accepted();

    void terminal(boolean initial, boolean response);
  }

  record Request(String session, String turn, String call, String request, String event) {}

  record Effects(String initial, String response) {}

  /**
   * Provided only by the isolated launcher. Bind once, verify the raw request, serialize
   * invalidation with submission and attest both effects independently of SDK completion.
   */
  interface Endpoint {
    void current();

    void submit(String frame, Runnable release);

    Effects effects();
  }

  static ToolDefinition definition() {
    return new ToolDefinition(
        NAME,
        "Read the approved fixed source",
        Map.of(
            "type",
            "object",
            "additionalProperties",
            false,
            "required",
            List.of("sourceId"),
            "properties",
            Map.of("sourceId", Map.of("type", "string", "enum", List.of("source-1")))),
        null,
        false,
        false,
        null);
  }

  private final Host host;
  final CompletableFuture<Request> pending = new CompletableFuture<>();
  private final AtomicBoolean written = new AtomicBoolean();
  private volatile boolean dismissed;
  private volatile CompletableFuture<SessionToolsHandlePendingToolCallResult> reply;
  private Endpoint endpoint;
  private String content;

  CopilotSource(Host host) {
    this.host = host;
  }

  void request(ExternalToolRequestedEvent event, String session, String turn) {
    host.requested();
    var data = event.getData();
    require(
        turn != null
            && NAME.equals(data.toolName())
            && session.equals(data.sessionId())
            && Boolean.FALSE.equals(data.hasHandler())
            && data.providerId() == null
            && id(data.requestId())
            && id(data.toolCallId())
            && JSON.valueToTree(Map.of("sourceId", "source-1"))
                .equals(JSON.valueToTree(data.arguments()))
            && pending.complete(
                new Request(
                    session, turn, data.toolCallId(), data.requestId(), event.getId().toString())));
  }

  private static boolean id(String s) {
    return s != null && s.matches("[A-Za-z0-9_-]{1,128}");
  }

  private static void require(boolean valid) {
    if (!valid) throw CopilotRuntime.unavailable();
  }

  void dismiss(String request) {
    boolean valid = written.get() && !dismissed && pending.join().request().equals(request);
    dismissed = true;
    require(valid);
  }

  private static SessionToolsHandlePendingToolCallParams params(Request r, String body) {
    return SessionToolsHandlePendingToolCallParams.builder()
        .sessionId(r.session())
        .requestId(r.request())
        .result(body)
        .build();
  }

  void respond(
      CopilotDelegation provider, CopilotRuntime runtime, CopilotSession session, Runnable check) {
    var r = pending.join();
    var bound = provider.endpoint(runtime, r);
    if (bound == null) throw CopilotRuntime.unavailable();
    endpoint = bound;
    Runnable live =
        () -> {
          check.run();
          require(
              !dismissed
                  && !written.get()
                  && session.getSessionId().equals(r.session())
                  && runtime.client().getState() == ConnectionState.CONNECTED);
          bound.current();
        };
    live.run();
    host.prepare(
        r.session(),
        r.turn(),
        r.call(),
        r.request(),
        body -> {
          content = body;
          try {
            return JSON.writeValueAsString(params(r, body));
          } catch (java.io.IOException ex) {
            throw CopilotRuntime.unavailable();
          }
        });
    while (!host.advance(
        live,
        (frame, fence) -> {
          bound.submit(
              frame,
              () -> {
                fence.run();
                live.run();
                require(written.compareAndSet(false, true));
                reply = session.getRpc().tools.handlePendingToolCall(params(r, content));
              });
          return reply != null;
        })) {
      java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);
      if (Thread.currentThread().isInterrupted()) throw CopilotRuntime.unavailable();
    }
    require(Boolean.TRUE.equals(runtime.await(reply).success()));
    host.accepted();
  }

  boolean sent() {
    return written.get();
  }

  private String toolCall;
  private final java.util.Set<String> noTool = new java.util.HashSet<>();

  void account(com.microsoft.copilot.generated.AssistantUsageEvent.AssistantUsageEventData usage) {
    String api = usage.apiCallId();
    require(id(api));
    var counts = usage.toolCounts();
    boolean withTool =
        usage.numToolCalls() != null && usage.numToolCalls() != 0
            || counts != null && !counts.isEmpty()
            || "tool_calls".equals(usage.finishReason());
    if (withTool) {
      require(
          (counts == null || Map.of(NAME, 1L).equals(counts))
              && (usage.numToolCalls() == null || usage.numToolCalls() == 1)
              && !noTool.contains(api)
              && (toolCall == null || toolCall.equals(api)));
      toolCall = api;
    } else if (usage.numToolCalls() != null || counts != null) {
      require(!api.equals(toolCall));
      noTool.add(api);
    }
  }

  void verify(String answer, Map<String, CopilotTurn.Usage> samples, CopilotTurn.Journal journal) {
    var bound = endpoint;
    if (bound == null || !dismissed || !sent()) throw CopilotRuntime.unavailable();
    var effects = bound.effects();
    if (effects == null) throw CopilotRuntime.unavailable();
    require(
        (toolCall == null || !id(effects.initial()) || toolCall.equals(effects.initial()))
            && (toolCall == null || !toolCall.equals(effects.response()))
            && !noTool.contains(effects.initial())
            && (effects.response() == null || !effects.response().equals(effects.initial())));
    boolean p = id(effects.initial()) && samples.containsKey("api:" + effects.initial());
    boolean d =
        id(effects.response())
            && effects.response().equals(answer)
            && samples.containsKey("api:" + answer);
    if (!p || !d) {
      journal.evidence(
          "partialEffects", Map.of("request", pending.join().event(), "initial", p, "response", d));
      host.terminal(p, d);
      return;
    }
    require(
        id(effects.initial())
            && id(effects.response())
            && !effects.initial().equals(effects.response())
            && samples.size() == 2);
    journal.evidence(
        "effects",
        Map.of(
            "request", pending.join().event(), "initial", effects.initial(), "response", answer));
    host.terminal(true, true);
  }
}
