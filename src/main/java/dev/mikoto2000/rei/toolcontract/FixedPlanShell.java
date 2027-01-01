package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;

/** The manual Shell creates a fixed proposal and later submits only its opaque id. */
public interface FixedPlanShell {
  record Review(
      String plan,
      String approval,
      String model,
      String billingRoute,
      String payloadDigest,
      List<String> sources) {
    public Review {
      sources = List.copyOf(sources);
    }
  }

  Review prepare(
      ReadingRun owner,
      String agent,
      String task,
      String profile,
      List<String> sources,
      String expectedResult);

  record WizardLimits(java.time.Instant deadline, int operationSlots) {}

  default void checkWizardTarget(ReadingRun owner, String agent, String profile, String revision) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  default Review prepareWizard(
      ReadingRun owner,
      String agent,
      String task,
      String profile,
      List<String> sources,
      String expectedResult,
      String revision) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  default WizardLimits wizardLimits(ReadingRun owner, String plan) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  default DelegationApprovalPort.WizardApproval wizardApproval(ReadingRun owner, String id) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  default String decideWizardApproval(ReadingRun owner, String id, boolean approved) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  default Object activation(ReadingRun owner, String id) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  Object disclosure(ReadingRun owner, String attempt, String sourceId);

  Object appModels(String environment, String account, boolean refresh, boolean offline);

  Object status(java.util.Map<String, Object> profile);

  Object route(ReadingRun owner, String action, String profile);

  Object safety(ReadingRun owner, String action, String scope, String id, String expectedRevision);

  Object budget(
      ReadingRun owner,
      String action,
      String attempt,
      Integer limit,
      String unit,
      java.time.Instant until,
      String reason);

  record GrantChange(
      String config,
      String kind,
      String purpose,
      String reason,
      Long serial,
      Long version,
      String review,
      String activation,
      Integer limit) {}

  default Object grants(ReadingRun owner, String action, String id, String expect) {
    return manageGrants(
        owner, action, id, new GrantChange(expect, null, null, null, null, null, null, null, null));
  }

  Object manageGrants(ReadingRun owner, String action, String id, GrantChange change);

  Review runAgain(ReadingRun owner, String prior);

  Object execute(ReadingRun owner, String plan);
}
