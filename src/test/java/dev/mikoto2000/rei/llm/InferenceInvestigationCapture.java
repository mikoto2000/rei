package dev.mikoto2000.rei.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentRunStartedPayload;
import dev.mikoto2000.rei.event.LlmRequestFailedPayload;
import dev.mikoto2000.rei.event.LlmRequestStartedPayload;
import dev.mikoto2000.rei.event.LlmResponseCompletedPayload;
import dev.mikoto2000.rei.event.LlmResponseFirstTokenPayload;
import dev.mikoto2000.rei.timing.TimingExecution;
import dev.mikoto2000.rei.timing.TimingRecorder;
import dev.mikoto2000.rei.timing.TimingStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.ai.chat.model.ChatModel;

/** Allowlisted evidence from synthetic test inputs for issue #769. */
public final class InferenceInvestigationCapture {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final List<ObjectNode> events = new CopyOnWriteArrayList<>();
  private final Clock clock = Clock.systemUTC();
  private final TimingStore store =
      new TimingStore(true, 32, 64, 512, Duration.ofMinutes(5), clock, System::nanoTime);

  public TimingStore store() {
    return store;
  }

  public ChatModel wrap(
      ChatModel delegate,
      AgentEventFactory factory,
      dev.mikoto2000.rei.event.AgentEventPublisher publisher) {
    return wrap(LlmFeature.CHAT, delegate, factory, publisher, runId -> false);
  }

  ChatModel wrap(
      String feature,
      ChatModel delegate,
      AgentEventFactory factory,
      dev.mikoto2000.rei.event.AgentEventPublisher publisher,
      dev.mikoto2000.rei.context.RunCancellationStatus cancellation) {
    return new AgentEventChatModel(
        feature, delegate, factory, publisher, new TimingExecution(store), cancellation);
  }

  public void accept(AgentEvent event) {
    var row = JSON.createObjectNode();
    var data = row.putObject("payload");
    switch (event.payload()) {
      case LlmRequestStartedPayload p ->
          data.put("requestId", p.requestId())
              .put("feature", p.feature())
              .put("requestedModel", p.requestedModel());
      case LlmResponseCompletedPayload p ->
          data.put("requestId", p.requestId())
              .put("model", p.model())
              .put("durationMs", p.durationMs())
              .put("firstResponseMillis", p.firstResponseMillis());
      case LlmRequestFailedPayload p ->
          data.put("requestId", p.requestId())
              .put("model", p.model())
              .put("durationMs", p.durationMs());
      case LlmResponseFirstTokenPayload p ->
          data.put("requestId", p.requestId()).put("durationMs", p.durationMs());
      case AgentRunStartedPayload p -> data.put("parentRunId", p.parentRunId());
      default -> {
        return;
      }
    }
    events.add(
        row.put("id", event.id())
            .put("timestamp", event.timestamp().toString())
            .put("type", event.type().value())
            .put("runId", event.runId())
            .put("sessionId", event.sessionId())
            .put("turnId", event.turnId()));
  }

  public long starts(String runId) {
    return events.stream()
        .filter(row -> row.path("runId").asText().equals(runId))
        .filter(row -> row.path("type").asText().equals("llm.request.started"))
        .count();
  }

  public void save(String label, TimingRecorder.Run run, Map<String, Integer> counters)
      throws IOException {
    String output = System.getProperty("rei.investigation.output");
    if (output == null) return;
    if (run.incomplete()) throw new IllegalStateException("Incomplete synthetic Run");
    var rows = new ArrayList<ObjectNode>();
    var summary =
        JSON.createObjectNode()
            .put("type", "fixture.run")
            .put("case", label)
            .put("runId", run.id())
            .put("sessionId", run.sessionId())
            .put("status", run.status().name())
            .put("elapsedNanos", run.elapsedNanos());
    summary.set("counters", JSON.valueToTree(counters));
    rows.add(summary);
    events.stream().filter(row -> row.path("runId").asText().equals(run.id())).forEach(rows::add);
    for (var span : run.spans()) {
      if (span.category() != TimingRecorder.Category.LLM
          && span.category() != TimingRecorder.Category.RETRY) continue;
      rows.add(
          JSON.createObjectNode()
              .put("type", "fixture.span")
              .put("runId", run.id())
              .put("id", span.id())
              .put("requestId", span.requestId())
              .put("attempt", span.attemptId())
              .put("category", span.category().name())
              .put("status", span.status().name())
              .put("startNanos", span.startNanos())
              .put("endNanos", span.endNanos()));
    }
    Files.write(
        Files.createDirectories(Path.of(output)).resolve(label + ".jsonl"),
        rows.stream().map(ObjectNode::toString).toList());
  }
}
