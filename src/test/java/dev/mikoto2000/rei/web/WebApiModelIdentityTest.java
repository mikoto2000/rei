package dev.mikoto2000.rei.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.modeloptions.LlmModelName;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** Public events expose bounded model identities while keeping failure details private. */
class WebApiModelIdentityTest {
  private final AgentEventFactory events = new AgentEventFactory(Clock.systemUTC());

  @Test
  void publicLifecycleEventsRetainRequestedAndProviderModels() {
    var started =
        WebApiEventMapper.from(
            events.llmRequestStarted("run", "request", "chat", "requested-model"),
            false,
            "api-secret");
    var completed =
        WebApiEventMapper.from(
            events.llmResponseCompleted("run", "request", 250, 30L, 10, 20, "provider-model"),
            false,
            "api-secret");
    var failed =
        WebApiEventMapper.from(
            events.llmRequestFailed(
                "run",
                "failed",
                350,
                new IllegalStateException("PRIVATE_FAILURE api-secret"),
                "partial-model"),
            false,
            "api-secret");

    assertThat(started.payload())
        .containsEntry("requestedModel", "requested-model")
        .doesNotContainKey("model");
    assertThat(completed.payload())
        .containsEntry("model", "provider-model")
        .containsEntry("durationMs", 250L)
        .doesNotContainKey("requestedModel");
    assertThat(failed.payload())
        .containsEntry("model", "partial-model")
        .containsEntry("durationMs", 350L);
    assertThat(failed.payload().toString()).doesNotContain("PRIVATE_FAILURE", "api-secret");
  }

  @Test
  void publicLegacyEventsReportUnknownWithoutInferringTheRequestedModel() {
    var started =
        WebApiEventMapper.from(
            events.llmRequestStarted("run", "request", "chat", "requested-model"), false, "");
    var completed =
        WebApiEventMapper.from(events.llmResponseCompleted("run", "request", 250), false, "");
    var failed =
        WebApiEventMapper.from(
            events.llmRequestFailed("run", "failed", 350, new IllegalStateException()), false, "");

    assertThat(started.payload()).containsEntry("requestedModel", "requested-model");
    assertThat(completed.payload()).containsEntry("model", LlmModelName.UNKNOWN);
    assertThat(failed.payload()).containsEntry("model", LlmModelName.UNKNOWN);
  }
}
