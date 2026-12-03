package dev.mikoto2000.rei.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.mikoto2000.rei.core.command.ProfileCommand;
import dev.mikoto2000.rei.modeloptions.LlmModelName;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Persisted identities must remain observable without guessing models for historical calls. */
@Tag("integration")
class ProfileModelIdentityTest {
  private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
  private final AgentEventFactory events =
      new AgentEventFactory(Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC));

  @TempDir Path tempDir;

  @Test
  void legacyPayloadConstructorsAndFactoriesKeepModelsUnknown() {
    assertThat(new LlmRequestStartedPayload("request", "chat").requestedModel())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(new LlmResponseCompletedPayload("request", 50).model())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(new LlmResponseCompletedPayload("request", 50, 10L, 20, 30).model())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(new LlmRequestFailedPayload("request", 50, null).model())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(
            ((LlmRequestStartedPayload)
                    events.llmRequestStarted("run", "request", "chat").payload())
                .requestedModel())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(
            ((LlmResponseCompletedPayload)
                    events.llmResponseCompleted("run", "request", 50).payload())
                .model())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(
            ((LlmRequestFailedPayload)
                    events
                        .llmRequestFailed("run", "request", 50, new IllegalStateException())
                        .payload())
                .model())
        .isEqualTo(LlmModelName.UNKNOWN);
  }

  @Test
  void typedHistoricalJsonWithoutNewFieldsRemainsReadable() throws Exception {
    var started =
        mapper.readValue(
            "{\"requestId\":\"old\",\"feature\":\"chat\"}", LlmRequestStartedPayload.class);
    var completed =
        mapper.readValue(
            "{\"requestId\":\"old\",\"durationMs\":125,\"promptTokens\":5}",
            LlmResponseCompletedPayload.class);
    var failed =
        mapper.readValue(
            "{\"requestId\":\"old\",\"durationMs\":250,\"error\":null}",
            LlmRequestFailedPayload.class);

    assertThat(started.requestedModel()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(completed.model()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(completed.durationMs()).isEqualTo(125);
    assertThat(completed.promptTokens()).isEqualTo(5);
    assertThat(failed.model()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(failed.durationMs()).isEqualTo(250);
  }

  @Test
  void diagnosticModelIdentifiersAreBoundedAndRejectUnstructuredContent() {
    for (String invalid :
        Arrays.asList(
            null,
            "",
            "  ",
            "model with spaces",
            "model\nbody",
            "\u001b[31mmodel",
            "日本語",
            "https://host/model",
            "a".repeat(129))) {
      assertThat(LlmModelName.normalize(invalid)).isEqualTo(LlmModelName.UNKNOWN);
      assertThat(new LlmRequestStartedPayload("request", "chat", invalid).requestedModel())
          .isEqualTo(LlmModelName.UNKNOWN);
      assertThat(new LlmResponseCompletedPayload("request", 5, null, null, null, invalid).model())
          .isEqualTo(LlmModelName.UNKNOWN);
      assertThat(new LlmRequestFailedPayload("request", 5, null, invalid).model())
          .isEqualTo(LlmModelName.UNKNOWN);
    }

    assertThat(LlmModelName.normalize(" vendor/model-v2:revision@sha+suffix "))
        .isEqualTo("vendor/model-v2:revision@sha+suffix");
    assertThat(LlmModelName.normalize("a".repeat(128))).hasSize(128);
  }

  @Test
  void legacyRawLogUsesRecordedStartWithoutBackfilling() throws Exception {
    Path file = tempDir.resolve("legacy.jsonl");
    String original =
        rawEntry("old-start", "llm.request.started", Map.of("requestId", "old", "feature", "chat"))
            + rawEntry(
                "known-request",
                "llm.request.started",
                Map.of("requestId", "new", "feature", "chat", "requestedModel", "configured-model"))
            + rawEntry(
                "old-completed",
                "llm.response.completed",
                Map.of("requestId", "new", "durationMs", 3000))
            + rawEntry(
                "old-failed",
                "llm.request.failed",
                Map.of("requestId", "old", "durationMs", 350, "model", "observed"));
    Files.writeString(file, original);
    byte[] before = Files.readAllBytes(file);
    var store = store(file);

    var entries = store.readAll();
    var summary = store.summarize();
    String report = new ProfileCommand(store).renderSummary();

    assertThat(entries).hasSize(4);
    assertThat(entries.getFirst().payload()).containsEntry("requestedModel", LlmModelName.UNKNOWN);
    assertThat(entries.get(1).payload()).containsEntry("requestedModel", "configured-model");
    assertThat(entries.get(2).payload()).containsEntry("model", LlmModelName.UNKNOWN);
    assertThat(entries.get(3).payload()).containsEntry("model", "observed");
    assertThat(summary.durationsByModel())
        .containsOnlyKeys("configured-model", LlmModelName.UNKNOWN);
    assertStats(summary.durationsByModel().get("configured-model"), 1, 3000, 3000, 3000, 3000);
    assertStats(summary.durationsByModel().get(LlmModelName.UNKNOWN), 1, 350, 350, 350, 350);
    assertThat(report).contains("configured-model count=1", "不明 count=1").doesNotContain("UNKNOWN");
    assertThat(Files.readAllBytes(file)).isEqualTo(before);
  }

  @Test
  void modelSummaryUsesRequestedIdentityAndCountsOnlyCompletedOrFailedCalls() {
    var store = store(tempDir.resolve("terminal-events.jsonl"));
    store.append(events.llmRequestStarted("run", "first", "chat", "requested-model"));
    store.append(events.llmResponseFirstToken("run", "first", 25));
    store.append(events.llmResponseCompleted("run", "first", 5000, 25L, 10, 20, "actual-model"));
    store.append(
        events.llmResponseCompleted("run", "second", 300, null, null, null, "actual-model"));
    store.append(events.llmRequestStarted("run", "failed", "chat", "requested-model"));
    store.append(
        events.llmRequestFailed("run", "failed", 200, new IllegalStateException("failure")));
    store.append(events.llmResponseCompleted("run", "legacy", 75));
    store.append(events.runCompleted("run", 10_000));
    store.append(events.toolCompleted("tool", "fetchUrlContent", 900, "result"));

    var summary = store.summarize();

    assertThat(summary.durationsByModel())
        .containsOnlyKeys("requested-model", LlmModelName.UNKNOWN);
    assertStats(summary.durationsByModel().get("requested-model"), 2, 5200, 200, 5000, 2600);
    assertStats(summary.durationsByModel().get(LlmModelName.UNKNOWN), 2, 375, 75, 300, 188);
    assertThat(
            summary.durationsByModel().values().stream()
                .mapToLong(ProfileEventLogStore.DurationStats::count)
                .sum())
        .isEqualTo(4);
    assertThat(
            summary.durationsByModel().values().stream()
                .mapToLong(ProfileEventLogStore.DurationStats::totalMillis)
                .sum())
        .isEqualTo(5575);
    assertThat(summary.countsByType()).containsEntry("llm.response.first_token", 1L);
    assertThat(summary.durationsByType().get("agent.run.completed").totalMillis())
        .isEqualTo(10_000);

    String report = new ProfileCommand(store).renderSummary();
    assertThat(report).containsSubsequence("requested-model count=2", "不明 count=2");
    assertThat(report).doesNotContain("actual-model");
  }

  @Test
  void redactedProfilePreservesRequestedAndObservedModelMetadata() throws Exception {
    Path file = tempDir.resolve("redacted.jsonl");
    var store = store(file);
    store.append(events.llmRequestStarted("run", "request", "chat", "requested-model"));
    store.append(
        events.llmResponseCompleted("run", "request", 50, null, null, null, "provider-model"));
    store.append(
        events.llmRequestFailed(
            "run", "failed", 75, new IllegalStateException("failure"), "partial-model"));
    store.append(events.messageCompleted("answer", "assistant", "PRIVATE_RESPONSE_BODY"));

    var entries = store.readAll();

    assertThat(entries.getFirst().payload()).containsEntry("requestedModel", "requested-model");
    assertThat(entries.get(1).payload()).containsEntry("model", "provider-model");
    assertThat(entries.get(2).payload()).containsEntry("model", "partial-model");
    assertThat(entries.getLast().payload())
        .containsEntry("textLength", "PRIVATE_RESPONSE_BODY".length())
        .doesNotContainKey("text");
    assertThat(Files.readString(file))
        .contains("requested-model", "provider-model", "partial-model")
        .doesNotContain("PRIVATE_RESPONSE_BODY");
  }

  @Test
  void correlatesOutOfOrderCallsAndPreservesRecordedNamesAcrossConnections() throws Exception {
    Path file = tempDir.resolve("parallel.jsonl");
    String historicalName = "  廃止済み Model A  ";
    Files.writeString(
        file,
        rawEntry("end-b", "llm.response.completed", Map.of("requestId", "b", "durationMs", 20))
            + rawEntry(
                "start-a",
                "llm.request.started",
                Map.of("requestId", "a", "requestedModel", historicalName, "connection", "primary"))
            + rawEntry(
                "start-b",
                "llm.request.started",
                Map.of("requestId", "b", "requestedModel", "model"))
            + rawEntry(
                "end-a", "llm.response.completed", Map.of("requestId", "a", "durationMs", 50))
            + rawEntry(
                "end-c", "llm.response.completed", Map.of("requestId", "c", "durationMs", 40))
            + rawEntry(
                "start-c",
                "llm.request.started",
                Map.of(
                    "requestId", "c", "requestedModel", historicalName, "connection", "secondary"))
            + rawEntry(
                "duplicate-start-c",
                "llm.request.started",
                Map.of(
                    "requestId", "c", "requestedModel", historicalName, "connection", "secondary"))
            + rawEntry(
                "start-d",
                "llm.request.started",
                Map.of("requestId", "d", "requestedModel", "Model"))
            + rawEntry(
                "end-d", "llm.response.completed", Map.of("requestId", "d", "durationMs", 30))
            + rawEntry(
                "start-only",
                "llm.request.started",
                Map.of("requestId", "cancelled", "requestedModel", "cancelled")));

    var models = store(file).summarize().durationsByModel();
    assertThat(models).containsOnlyKeys(historicalName, "model", "Model");
    assertStats(models.get(historicalName), 2, 90, 40, 50, 45);
    assertStats(models.get("model"), 1, 20, 20, 20, 20);
    assertStats(models.get("Model"), 1, 30, 30, 30, 30);
  }

  @Test
  void modelLabelEscapesControlsWhileAggregationUsesRecordedValue() throws Exception {
    Path file = tempDir.resolve("control.jsonl");
    String name = "Model\n\u001b[31m";
    Files.writeString(
        file,
        rawEntry(
                "start", "llm.request.started", Map.of("requestId", "call", "requestedModel", name))
            + rawEntry(
                "end", "llm.response.completed", Map.of("requestId", "call", "durationMs", 1)));

    var store = store(file);
    assertThat(store.summarize().durationsByModel()).containsOnlyKeys(name);
    assertThat(new ProfileCommand(store).renderSummary())
        .contains("Model\\u000a\\u001b[31m count=1")
        .doesNotContain(name);
  }

  @ParameterizedTest
  @MethodSource("unusableStarts")
  void ambiguousOrUnusableStartsStayUnknown(List<Object> names) throws Exception {
    Path file = tempDir.resolve("unusable.jsonl");
    StringBuilder input = new StringBuilder();
    for (Object name : names) {
      var payload = new LinkedHashMap<String, Object>();
      payload.put("requestId", "call");
      payload.put("requestedModel", name);
      input.append(rawEntry("start-" + input.length(), "llm.request.started", payload));
    }
    input.append(
        rawEntry(
            "end",
            "llm.response.completed",
            Map.of("requestId", "call", "durationMs", 2, "model", "observed")));
    Files.writeString(file, input);

    var models = store(file).summarize().durationsByModel();
    assertThat(models).containsOnlyKeys(LlmModelName.UNKNOWN);
    assertStats(models.get(LlmModelName.UNKNOWN), 1, 2, 2, 2, 2);
  }

  private static Stream<List<Object>> unusableStarts() {
    return Stream.of(
        List.of(),
        List.of("A", "B"),
        List.of("A", "B", "A"),
        List.of("A", "", "A"),
        Arrays.asList((Object) null),
        List.of(""),
        List.of("  "),
        List.of(42),
        List.of(Map.of("model", "A")),
        List.of("UNKNOWN", "A"));
  }

  @Test
  void doesNotMatchInvalidKeysOrSearchOutsideSelectedLog() throws Exception {
    Path file = tempDir.resolve("selected.jsonl");
    Files.writeString(
        tempDir.resolve("outside.jsonl"),
        rawEntry(
            "outside",
            "llm.request.started",
            Map.of("requestId", "outside", "requestedModel", "A")));
    Files.writeString(
        file,
        rawEntry("start-missing", "llm.request.started", Map.of("requestedModel", "A"))
            + rawEntry(
                "start-empty",
                "llm.request.started",
                Map.of("requestId", "", "requestedModel", "B"))
            + rawEntry(
                "start-blank",
                "llm.request.started",
                Map.of("requestId", " ", "requestedModel", "C"))
            + rawEntry(
                "start-numeric",
                "llm.request.started",
                Map.of("requestId", 12, "requestedModel", "D"))
            + rawEntry(
                "end-missing",
                "llm.response.completed",
                Map.of("durationMs", 1, "model", "observed"))
            + rawEntry(
                "end-empty", "llm.response.completed", Map.of("requestId", "", "durationMs", 2))
            + rawEntry(
                "end-blank", "llm.response.completed", Map.of("requestId", " ", "durationMs", 3))
            + rawEntry(
                "end-numeric", "llm.response.completed", Map.of("requestId", 12, "durationMs", 4))
            + rawEntry(
                "end-outside",
                "llm.response.completed",
                Map.of("requestId", "outside", "durationMs", 5)));

    var models = store(file).summarize().durationsByModel();
    assertThat(models).containsOnlyKeys(LlmModelName.UNKNOWN);
    assertStats(models.get(LlmModelName.UNKNOWN), 5, 15, 1, 5, 3);
  }

  @Test
  void preservesTerminalDurationsCountsAndOtherReports() throws Exception {
    Path file = tempDir.resolve("durations.jsonl");
    String completed =
        rawEntry("end", "llm.response.completed", Map.of("requestId", "call", "durationMs", 5000));
    Files.writeString(
        file,
        completed
            + completed
            + rawEntry("failed", "llm.request.failed", Map.of("duration", 200, "durationMs", 500))
            + rawEntry("invalid", "llm.response.completed", Map.of("durationMs", "300"))
            + rawEntry("missing", "llm.request.failed", Map.of())
            + rawEntry("zero", "llm.response.completed", Map.of("durationMs", 0))
            + rawEntry("negative", "llm.request.failed", Map.of("durationMs", -1))
            + rawEntry("start", "llm.request.started", Map.of("durationMs", 800))
            + rawEntry("first", "llm.response.first_token", Map.of("durationMs", 60))
            + rawEntry("run", "agent.run.completed", Map.of("durationMs", 7000)));
    var store = store(file);
    var summary = store.summarize();

    assertThat(summary.total()).isEqualTo(10);
    assertThat(summary.countsByType())
        .isEqualTo(
            Map.of(
                "llm.response.completed",
                4L,
                "llm.request.failed",
                3L,
                "llm.request.started",
                1L,
                "llm.response.first_token",
                1L,
                "agent.run.completed",
                1L));
    assertThat(summary.durationsByModel()).containsOnlyKeys(LlmModelName.UNKNOWN);
    assertStats(summary.durationsByModel().get(LlmModelName.UNKNOWN), 5, 10199, -1, 5000, 2040);
    assertStats(summary.durationsByType().get("llm.response.completed"), 3, 10000, 0, 5000, 3333);
    assertStats(summary.durationsByType().get("llm.request.failed"), 2, 199, -1, 200, 100);
    assertStats(summary.durationsByType().get("llm.request.started"), 1, 800, 800, 800, 800);
    assertStats(summary.durationsByType().get("llm.response.first_token"), 1, 60, 60, 60, 60);
    assertStats(summary.durationsByType().get("agent.run.completed"), 1, 7000, 7000, 7000, 7000);
    assertThat(store.buckets(Duration.ofMinutes(1)))
        .containsExactly(new ProfileEventLogStore.ProfileBucket(summary.first(), 10));
  }

  private static void assertStats(
      ProfileEventLogStore.DurationStats stats,
      long count,
      long total,
      long min,
      long max,
      long average) {
    assertThat(stats.count()).isEqualTo(count);
    assertThat(stats.totalMillis()).isEqualTo(total);
    assertThat(stats.minMillis()).isEqualTo(min);
    assertThat(stats.maxMillis()).isEqualTo(max);
    assertThat(stats.averageMillis()).isEqualTo(average);
  }

  private ProfileEventLogStore store(Path file) {
    return new ProfileEventLogStore(file, mapper);
  }

  private String rawEntry(String id, String type, Map<String, Object> payload) throws Exception {
    return mapper.writeValueAsString(
            Map.of(
                "id",
                id,
                "timestamp",
                "2026-12-01T10:00:00Z",
                "type",
                type,
                "version",
                1,
                "runId",
                "same-run",
                "payload",
                payload))
        + System.lineSeparator();
  }
}
