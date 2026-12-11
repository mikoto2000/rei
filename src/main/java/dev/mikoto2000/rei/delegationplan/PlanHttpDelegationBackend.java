package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.subagent.SubAgentResult;
import dev.mikoto2000.rei.subagent.delegation.AgentBackend;
import dev.mikoto2000.rei.subagent.delegation.AuthorizedRequest;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** SPI adapter for a host-prepared Plan HTTP operation. It has no unrestricted transport. */
@org.springframework.stereotype.Component
public final class PlanHttpDelegationBackend
    implements AgentBackend<PlanHttpDelegationBackend.Binding> {
  interface Operation {
    SubAgentResult execute(Runnable recheck);

    void stop();
  }

  record Binding(
      String selectedModel,
      String agent,
      String task,
      String project,
      String session,
      Operation operation)
      implements BackendConfig {
    @Override
    public Set<String> capabilities() {
      return Set.of();
    }

    @Override
    public String toString() {
      return "PlanHttpBinding[protected]";
    }
  }

  @Override
  public Descriptor<Binding> descriptor() {
    return new Descriptor<>("plan-http", Binding.class);
  }

  @Override
  public CompletionStage<Run> start(AuthorizedRequest<Binding> request, ObservationSink sink) {
    var plan = request.pinned();
    ReadingRun owner = request.parent() == null ? request.manualOwner() : request.parent();
    if (owner == null
        || (request.parent() != null) != (request.reservation() != null)
        || (request.parent() != null && request.manualOwner() != null)
        || !owner.projectId().equals(plan.project())
        || !owner.conversationId().equals(plan.session())
        || !request.definition().id().equals(plan.agent())
        || !request.task().equals(plan.task())
        || !request.definition().requestedTools().isEmpty())
      throw new DelegationProblem(Code.EXECUTION_OWNER_DENIED);
    request.checkActive();
    var result = new CompletableFuture<SubAgentResult>();
    Thread.ofVirtual()
        .name("rei-plan-http-delegation")
        .start(() -> {
          try {
            sink.observe("ACTIVE");
            result.complete(
                plan.operation().execute(() -> request.checkModel(java.util.List.of(), 1)));
          } catch (RuntimeException | Error problem) {
            result.completeExceptionally(problem);
          }
        });
    return CompletableFuture.completedFuture(new Run(result, plan.operation()::stop));
  }
}
