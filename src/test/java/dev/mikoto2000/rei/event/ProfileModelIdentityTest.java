package dev.mikoto2000.rei.event;

import dev.mikoto2000.rei.modeloptions.LlmModelName;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.mikoto2000.rei.core.command.ProfileCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Persisted identities must remain observable without guessing models for historical calls. */
@Tag("integration")
class ProfileModelIdentityTest {
  private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
  private final AgentEventFactory events =
      new AgentEventFactory(
          Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC));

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
    assertThat(((LlmRequestStartedPayload)
                events.llmRequestStarted("run", "request", "chat").payload())
            .requestedModel())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(((LlmResponseCompletedPayload)
                events.llmResponseCompleted("run", "request", 50).payload())
            .model())
        .isEqualTo(LlmModelName.UNKNOWN);
    assertThat(((LlmRequestFailedPayload)
                events.llmRequestFailed("run", "request", 50, new IllegalStateException()).payload())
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
    for (String invalid : Arrays.asList(null, "", "  ", "model with spaces", "model\nbody",
        "\u001b[31mmodel", "日本語", "https://host/model", "a".repeat(129))) {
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
  void legacyRawLogReadsAsUnknownWithoutBackfillOrRequestModelInference() throws Exception {
    Path file = tempDir.resolve("legacy.jsonl");
    String original =
        rawEntry("old-start", "llm.request.started", Map.of("requestId", "old", "feature", "chat"))
            + rawEntry("known-request", "llm.request.started", Map.of(
                "requestId", "new", "feature", "chat", "requestedModel", "configured-model"))
            + rawEntry("old-completed", "llm.response.completed", Map.of(
                "requestId", "new", "durationMs", 250))
            + rawEntry("old-failed", "llm.request.failed", Map.of(
                "requestId", "old", "durationMs", 350));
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
    assertThat(entries.get(3).payload()).containsEntry("model", LlmModelName.UNKNOWN);
    assertThat(summary.durationsByModel()).containsOnlyKeys(LlmModelName.UNKNOWN);
    assertThat(summary.durationsByModel().get(LlmModelName.UNKNOWN).count()).isEqualTo(2);
    assertThat(summary.durationsByModel().get(LlmModelName.UNKNOWN).totalMillis()).isEqualTo(600);
    assertThat(report).contains("LLM models(ms):", "不明 count=2", "total=600");
    assertThat(report).doesNotContain("configured-model", "UNKNOWN");
    assertThat(Files.readAllBytes(file)).isEqualTo(before);
  }

  @Test
  void modelSummaryUsesTerminalIdentityAndCountsOnlyCompletedOrFailedCalls() {
    var store = store(tempDir.resolve("actual-models.jsonl"));
    store.append(events.llmRequestStarted("run", "first", "chat", "requested-model"));
    store.append(events.llmResponseFirstToken("run", "first", 25));
    store.append(events.llmResponseCompleted("run", "first", 200, 25L, 10, 20, "actual-model"));
    store.append(events.llmResponseCompleted("run", "second", 300, null, null, null, "actual-model"));
    store.append(events.llmRequestStarted("run", "failed", "chat", "requested-model"));
    store.append(events.llmRequestFailed(
        "run", "failed", 100, new IllegalStateException("failure"), "fallback-model"));
    store.append(events.llmResponseCompleted("run", "legacy", 75));
    store.append(events.runCompleted("run", 10_000));
    store.append(events.toolCompleted("tool", "fetchUrlContent", 900, "result"));

    var summary = store.summarize();

    assertThat(summary.durationsByModel())
        .containsOnlyKeys("actual-model", "fallback-model", LlmModelName.UNKNOWN);
    var actual = summary.durationsByModel().get("actual-model");
    assertThat(actual.count()).isEqualTo(2);
    assertThat(actual.totalMillis()).isEqualTo(500);
    assertThat(actual.averageMillis()).isEqualTo(250);
    assertThat(actual.minMillis()).isEqualTo(200);
    assertThat(actual.maxMillis()).isEqualTo(300);
    assertThat(summary.durationsByModel().get("fallback-model").count()).isEqualTo(1);
    assertThat(summary.durationsByModel().get("fallback-model").totalMillis()).isEqualTo(100);
    assertThat(summary.durationsByModel().get(LlmModelName.UNKNOWN).totalMillis()).isEqualTo(75);
    assertThat(summary.durationsByModel().values().stream()
            .mapToLong(ProfileEventLogStore.DurationStats::count).sum())
        .isEqualTo(4);
    assertThat(summary.durationsByModel().values().stream()
            .mapToLong(ProfileEventLogStore.DurationStats::totalMillis).sum())
        .isEqualTo(675);
    assertThat(summary.countsByType()).containsEntry("llm.response.first_token", 1L);
    assertThat(summary.durationsByType().get("agent.run.completed").totalMillis()).isEqualTo(10_000);

    String report = new ProfileCommand(store).renderSummary();
    String models = report.substring(report.indexOf("LLM models(ms):"));
    assertThat(models).containsSubsequence("actual-model count=2", "fallback-model count=1", "不明 count=1");
    assertThat(models).doesNotContain("requested-model", "agent.run", "tool.completed", "first_token");
  }

  @Test
  void redactedProfilePreservesRequestedAndObservedModelMetadata() throws Exception {
    Path file = tempDir.resolve("redacted.jsonl");
    var store = store(file);
    store.append(events.llmRequestStarted("run", "request", "chat", "requested-model"));
    store.append(events.llmResponseCompleted("run", "request", 50, null, null, null, "provider-model"));
    store.append(events.llmRequestFailed(
        "run", "failed", 75, new IllegalStateException("failure"), "partial-model"));
    store.append(events.messageCompleted("answer", "assistant", "PRIVATE_RESPONSE_BODY"));

    var entries = store.readAll();

    assertThat(entries.getFirst().payload()).containsEntry("requestedModel", "requested-model");
    assertThat(entries.get(1).payload()).containsEntry("model", "provider-model");
    assertThat(entries.get(2).payload()).containsEntry("model", "partial-model");
    assertThat(entries.getLast().payload())
        .containsEntry("textLength", "PRIVATE_RESPONSE_BODY".length()).doesNotContainKey("text");
    assertThat(Files.readString(file))
        .contains("requested-model", "provider-model", "partial-model")
        .doesNotContain("PRIVATE_RESPONSE_BODY");
  }

  private ProfileEventLogStore store(Path file) {
    return new ProfileEventLogStore(file, mapper);
  }

  private String rawEntry(String id, String type, Map<String, Object> payload) throws Exception {
    return mapper.writeValueAsString(Map.of(
        "id", id, "timestamp", "2026-12-01T10:00:00Z", "type", type,
        "version", 1, "payload", payload)) + System.lineSeparator();
  }
}
