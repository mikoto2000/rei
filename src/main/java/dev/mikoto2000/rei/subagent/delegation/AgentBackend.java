package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.modeloptions.LlmModelName;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import java.util.Set;
import java.util.concurrent.CompletionStage;

/** Host execution SPI; discovery and configuration are independent of starting a run. */
public interface AgentBackend<P extends AgentBackend.BackendConfig> {
  interface BackendConfig {
    String selectedModel();

    Set<String> capabilities();
  }

  record Descriptor<C extends BackendConfig>(String id, Class<C> configType) {}

  record Run(
      CompletionStage<SubAgentResult> result,
      Runnable cancel,
      java.util.function.Supplier<String> observedModel) {
    public Run(CompletionStage<SubAgentResult> result, Runnable cancel) {
      this(result, cancel, () -> LlmModelName.UNKNOWN);
    }
  }

  @FunctionalInterface
  interface ObservationSink {
    void observe(String state);
  }

  Descriptor<P> descriptor();

  CompletionStage<Run> start(AuthorizedRequest<P> request, ObservationSink sink);
}
