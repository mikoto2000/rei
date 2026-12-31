package dev.mikoto2000.rei.core.policy;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.modeloptions.AcceptedRunOptions;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/** Inference export authority is independent of callback execution authority. */
@org.springframework.stereotype.Component
public final class InferenceExportGuard {
  private static final Set<String> REQUIRED =
      Set.of("endpoint", "provider", "api", "authentication", "model", "base_url");
  private static final Set<String> DESCRIPTION =
      Set.of(
          "endpoint",
          "provider",
          "api",
          "authentication",
          "model",
          "base_url",
          "account",
          "registration");
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper()
          .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
  private final java.util.function.BiFunction<
          String, AgentRunContext, ToolApprovalRepository.Request>
      requestApproval;
  private final java.util.function.BiPredicate<String, AgentRunContext> consumeApproval;
  private final java.util.function.Function<
          String, java.util.function.BiPredicate<String, AgentRunContext>>
      matchApproval;

  private final Clock clock;
  private volatile java.util.function.Function<Boolean, PermissionDecision> inferencePolicy =
      new ToolPermissionPolicy(new ToolPermissionProperties(true, null, null, null))
          ::evaluateInference;

  public InferenceExportGuard(ToolApprovalRepository approvals, Clock clock) {
    java.util.Objects.requireNonNull(approvals);
    this.requestApproval =
        (canonical, owner) -> approvals.request("inferenceExport", canonical, owner);
    this.consumeApproval =
        (canonical, owner) -> approvals.consume("inferenceExport", canonical, owner);
    this.matchApproval =
        id -> (canonical, owner) -> approvals.matches(id, "inferenceExport", canonical, owner);
    this.clock = java.util.Objects.requireNonNull(clock);
  }

  /** Configure the administrator's policy independently of callback execution restrictions. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configurePolicy(ToolPermissionPolicy policy) {
    this.inferencePolicy = java.util.Objects.requireNonNull(policy)::evaluateInference;
  }

  public record Decision(Prompt prompt, String approvalId) {
    public boolean permitted() {
      return approvalId == null;
    }

    @Override
    public String toString() {
      return "InferenceExportDecision[permitted="
          + permitted()
          + ", approvalId="
          + approvalId
          + "]";
    }
  }

  /** Verify a saved input's exact approval binding without granting or consuming authority. */
  public void verifySavedApproval(
      String id,
      AgentRunContext owner,
      AcceptedRunOptions connection,
      ApprovalContinuationStore.InferenceInput input) {
    if (owner == null
        || connection == null
        || !connection.named()
        || input == null
        || !matchApproval
            .apply(id)
            .test(
                canonical(owner, connection, input.contentFingerprint(), input.handoffReview()),
                owner))
      throw new IllegalArgumentException("Saved inference approval binding mismatch");
  }

  public Decision authorize(AgentRunContext owner, AcceptedRunOptions connection, Prompt prompt) {
    return authorize(owner, connection, prompt, false);
  }

  Decision authorize(
      AgentRunContext owner,
      AcceptedRunOptions connection,
      Prompt prompt,
      boolean requireExplicit) {
    return authorize(owner, connection, prompt, requireExplicit, false);
  }

  Decision authorize(
      AgentRunContext owner,
      AcceptedRunOptions connection,
      Prompt prompt,
      boolean requireExplicit,
      boolean handoff) {
    java.util.Objects.requireNonNull(connection, "Accepted inference connection required");
    if (!connection.named()) {
      if (requireExplicit || handoff)
        throw new IllegalArgumentException("Inference export requires an identified destination");
      return new Decision(prompt, null);
    }
    if (owner == null
        || owner.projectId() == null
        || owner.projectId().isBlank()
        || owner.conversationId().isBlank()
        || owner.runId().isBlank())
      throw new IllegalArgumentException("Inference export requires an owning project/session/Run");
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options))
      throw new IllegalArgumentException("Inference export requires explicit model options");
    var context = options.getToolContext();
    if (context == null
        || !(context.get(dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY)
            instanceof AcceptedRunOptions accepted)
        || !connection.fingerprint().equals(accepted.fingerprint())
        || !connection.fingerprint().matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("Inference export accepted connection mismatch");
    var decision = inferencePolicy.apply(owner.voiceInput());
    if (decision == PermissionDecision.DENY)
      throw new ToolPermissionException("inferenceExport", PermissionDecision.DENY);
    var prepared = InferenceExportRequest.prepare(prompt);
    if (handoff)
      HandoffInferenceReview.verify(
          connection.inferenceDescription(),
          prepared.prompt().getInstructions(),
          prepared.input(true).tools());
    String canonical = canonical(owner, connection, prepared.fingerprint(), handoff);
    if (!requireExplicit && !handoff && decision == PermissionDecision.AUTO_APPROVE)
      return new Decision(prepared.prompt(), null);
    if (consumeApproval.test(canonical, owner)) return new Decision(prepared.prompt(), null);
    var request = requestApproval.apply(canonical, owner);
    if (!clock.instant().isBefore(request.expiresAt()))
      throw new SecurityException("Inference export approval expired");
    if (request.status().equals("APPROVED")) {
      if (consumeApproval.test(canonical, owner)) return new Decision(prepared.prompt(), null);
      throw new SecurityException("Inference export approval was already consumed");
    }
    if (!request.status().equals("PENDING"))
      throw new SecurityException("Inference export approval is unavailable");
    return new Decision(prepared.prompt(), request.id());
  }

  /** A human edit creates a new pending grant; it never transfers the old approval. */
  ToolApprovalRepository.Request requestRevisedApproval(
      AgentRunContext owner,
      AcceptedRunOptions connection,
      ApprovalContinuationStore.InferenceInput input) {
    if (owner == null
        || connection == null
        || !connection.named()
        || input == null
        || !connection.fingerprint().matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid revised inference binding");
    if (inferencePolicy.apply(owner.voiceInput()) == PermissionDecision.DENY)
      throw new ToolPermissionException("inferenceExport", PermissionDecision.DENY);
    return requestApproval.apply(
        canonical(owner, connection, input.contentFingerprint(), input.handoffReview()), owner);
  }

  void requireSharingAllowed(AgentRunContext owner) {
    if (inferencePolicy.apply(owner.voiceInput()) == PermissionDecision.DENY)
      throw new ToolPermissionException("inferenceExport", PermissionDecision.DENY);
  }

  private static String canonical(
      AgentRunContext owner,
      AcceptedRunOptions connection,
      String contentFingerprint,
      boolean handoff) {
    var destination = new TreeMap<>(connection.inferenceDescription());
    if (!destination.keySet().containsAll(REQUIRED)
        || !DESCRIPTION.containsAll(destination.keySet())
        || destination.values().stream()
            .anyMatch(value ->
                value == null
                    || value.isBlank()
                    || value.length() > 4096
                    || value.codePoints().anyMatch(Character::isISOControl)))
      throw new IllegalArgumentException("Inference export destination is incomplete or invalid");
    var identity =
        Map.of(
            "project", owner.projectId(),
            "root", owner.projectRoot().toAbsolutePath().normalize().toString(),
            "session", owner.conversationId(),
            "run", owner.runId(),
            "mode", owner.modeName(),
            "source", owner.sourceName(),
            "voice", owner.voiceInput());
    try {
      return JSON.writeValueAsString(
          Map.of(
              "purpose",
              handoff ? "handoffInferenceExport" : "inferenceExport",
              "version",
              1,
              "owner",
              identity,
              "connection",
              connection.fingerprint(),
              "destination",
              destination,
              "content",
              contentFingerprint));
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      throw new IllegalStateException("Inference export binding could not be encoded");
    }
  }
}
