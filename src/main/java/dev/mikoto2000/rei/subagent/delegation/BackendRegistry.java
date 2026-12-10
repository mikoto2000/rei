package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget.LlmCallReservation;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** One implementation per type, with its configuration type verified at dispatch. */
public final class BackendRegistry {
  private final Map<String, AgentBackend<?>> backends;

  public BackendRegistry(Collection<? extends AgentBackend<?>> entries) {
    var index = new LinkedHashMap<String, AgentBackend<?>>();
    for (var backend : entries) {
      if (index.putIfAbsent(backend.descriptor().id(), backend) != null)
        throw new IllegalArgumentException("DUPLICATE_BACKEND");
    }
    backends = Map.copyOf(index);
  }

  public List<String> types() {
    return backends.keySet().stream().sorted().toList();
  }

  void validate(String id, AgentBackend.BackendConfig config) {
    if (!backend(id).descriptor().configType().isInstance(config))
      throw new IllegalArgumentException("BACKEND_CONFIG_MISMATCH");
  }

  CompletionStage<AgentBackend.Run> start(
      DelegationService.Plan plan,
      AgentRunContext manualOwner,
      AgentRunContext parent,
      LlmCallReservation budget,
      Runnable checkActive,
      AgentBackend.ObservationSink sink) {
    return start(backend(plan.summary().backend()), plan, manualOwner, parent, budget, checkActive, sink);
  }

  private AgentBackend<?> backend(String id) {
    var backend = backends.get(id);
    if (backend == null) throw new IllegalArgumentException("BACKEND_UNSUPPORTED");
    return backend;
  }

  private static <P extends AgentBackend.BackendConfig> CompletionStage<AgentBackend.Run> start(
      AgentBackend<P> backend,
      DelegationService.Plan plan,
      AgentRunContext manualOwner,
      AgentRunContext parent,
      LlmCallReservation budget,
      Runnable checkActive,
      AgentBackend.ObservationSink sink) {
    P pinned = backend.descriptor().configType().cast(plan.pinned());
    return backend.start(new AuthorizedRequest<>(pinned, plan, manualOwner, parent, budget, checkActive), sink);
  }
}
