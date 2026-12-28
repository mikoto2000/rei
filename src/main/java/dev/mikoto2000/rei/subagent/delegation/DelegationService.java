package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.modeloptions.ModelCallReservation;
import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/** Resolves an explicit host request once. Dispatch cannot widen the resulting plan. */
public final class DelegationService {
  @FunctionalInterface
  public interface ProfileResolver {
    AgentBackend.BackendConfig resolve(DelegationDefinitions.Profile profile, String model);
  }

  public record Summary(
      String revision,
      String agent,
      String profile,
      String backend,
      String requestedModel,
      String model,
      List<String> tools,
      String runtimeFilesystem) {
    public Summary {
      tools = List.copyOf(tools);
    }
  }

  public static final class Plan {
    private final DelegationService origin;
    private final Summary summary;
    private final SubAgentDefinition definition;
    private final String task;
    private final AgentBackend.BackendConfig pinned;
    private final boolean textResult;
    private final AtomicBoolean submitted = new AtomicBoolean();

    private Plan(
        DelegationService origin,
        Summary summary,
        SubAgentDefinition definition,
        String task,
        AgentBackend.BackendConfig pinned,
        boolean textResult) {
      this.origin = origin;
      this.summary = summary;
      this.definition = definition;
      this.task = task;
      this.pinned = pinned;
      this.textResult = textResult;
    }

    public Summary summary() {
      return summary;
    }

    SubAgentDefinition definition() {
      return definition;
    }

    String task() {
      return task;
    }

    AgentBackend.BackendConfig pinned() {
      return pinned;
    }

    boolean textResult() {
      return textResult;
    }
  }

  private final BackendRegistry backends;
  private final ProfileResolver resolver;
  private final SubAgentToolPolicy tools;

  public DelegationService(
      BackendRegistry backends, ProfileResolver resolver, SubAgentToolPolicy tools) {
    this.backends = backends;
    this.resolver = resolver;
    this.tools = tools;
  }

  public Plan plan(
      DelegationDefinitions snapshot,
      String agentId,
      String task,
      String requestedProfile,
      String requestedModel) {
    return plan(snapshot, agentId, task, requestedProfile, requestedModel, resolver);
  }

  Plan plan(
      DelegationDefinitions snapshot,
      String agentId,
      String task,
      String requestedProfile,
      String requestedModel,
      ProfileResolver pinnedResolver) {
    if (task == null || task.isBlank() || task.length() > 32_768)
      throw new DelegationProblem(Code.INVALID_TASK);
    var agent = require(snapshot.agents(), agentId, Code.AGENT_UNKNOWN);
    var role = require(snapshot.roles(), agent.role(), Code.ROLE_UNKNOWN);
    var policy = require(snapshot.policies(), agent.policy(), Code.POLICY_UNKNOWN);
    String selected = requestedProfile == null ? agent.defaultProfile() : requestedProfile;
    if (!agent.allowedProfiles().contains(selected))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var profile = require(snapshot.profiles(), selected, Code.PROFILE_UNKNOWN);
    if (!agent.enabled() || !role.enabled() || !policy.enabled() || !profile.enabled())
      throw new DelegationProblem(Code.DISABLED);
    if (requestedModel != null
        && (!agent.modelOverride() || !profile.allowedModels().contains(requestedModel)))
      throw new DelegationProblem(Code.MODEL_DENIED);
    if (policy.filesystem() != DelegationDefinitions.DirectFilesystem.NONE)
      throw new DelegationProblem(Code.DIRECT_FILESYSTEM_UNSUPPORTED);
    var pinned =
        pinnedResolver.resolve(profile, requestedModel == null ? profile.model() : requestedModel);
    backends.validate(profile.type(), pinned);
    if (!profile.allowedModels().isEmpty()
        && !profile.allowedModels().contains(pinned.selectedModel()))
      throw new DelegationProblem(Code.MODEL_DENIED);
    if (!pinned.capabilities().containsAll(role.required()))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);

    var source = role.definition();
    tools.validate(source.requestedTools());
    var effective = source.requestedTools().stream().filter(policy.tools()::contains).toList();
    if (!effective.containsAll(source.evidenceTools())
        || source.requiredToolCalls().stream().anyMatch(call -> !effective.contains(call.tool()))
        || (!effective.isEmpty() && !pinned.capabilities().contains("tool-callback")))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var prompt =
        role.completion() == null
            ? source.systemPrompt()
            : source.systemPrompt() + "\n\nCompletion requirements:\n" + role.completion();
    var definition =
        new SubAgentDefinition(
            agent.id(),
            source.name(),
            source.description(),
            prompt,
            effective,
            pinned.selectedModel(),
            Math.min(source.maxSteps(), policy.maxSteps()),
            source.timeout().compareTo(policy.timeout()) <= 0 ? source.timeout() : policy.timeout(),
            source.source(),
            source.resultSchema(),
            source.evidenceTools(),
            source.maxRepairs(),
            source.requiredToolCalls(),
            source.semanticValidation(),
            source.inheritApprovals() && policy.inheritApprovals());
    var summary =
        new Summary(
            snapshot.revision(),
            agentId,
            selected,
            profile.type(),
            requestedModel,
            pinned.selectedModel(),
            effective,
            "none");
    return new Plan(this, summary, definition, task, pinned, role.textResult());
  }

  public CompletionStage<AgentBackend.Run> start(
      Plan plan,
      ReadingRun manualOwner,
      ReadingRun parent,
      ModelCallReservation budget,
      Runnable checkActive,
      AgentBackend.ObservationSink sink) {
    return startGuarded(
        plan, manualOwner, parent, budget, (names, count) -> checkActive.run(), sink);
  }

  @FunctionalInterface
  interface OperationGuard {
    void check(List<String> tools, int modelCall);

    default boolean allowModelRetries() {
      return true;
    }

    default String childId() {
      return null;
    }

    default void subscribe(Runnable start) {
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    }

    default void usage(String series, dev.mikoto2000.rei.modelmessage.ModelTokenUsage sample) {}

    default void endUsage(boolean completed) {}

    default boolean reserve(java.util.function.BooleanSupplier reserve) {
      return reserve.getAsBoolean();
    }
  }

  CompletionStage<AgentBackend.Run> startGuarded(
      Plan plan,
      ReadingRun manualOwner,
      ReadingRun parent,
      ModelCallReservation budget,
      OperationGuard checkActive,
      AgentBackend.ObservationSink sink) {
    if (plan.origin != this
        || (parent != null && (manualOwner != null || budget == null))
        || (parent != null && parent.conversationId().startsWith("subagent:")))
      throw new DelegationProblem(Code.EXECUTION_OWNER_DENIED);
    checkActive.check(List.of(), 0);
    if (!plan.submitted.compareAndSet(false, true)) throw new DelegationProblem(Code.CONFLICT);
    return backends.start(plan, manualOwner, parent, budget, checkActive, sink);
  }

  private static <V> V require(Map<String, V> values, String key, Code code) {
    V value = values.get(key);
    if (value == null) throw new DelegationProblem(code);
    return value;
  }
}
