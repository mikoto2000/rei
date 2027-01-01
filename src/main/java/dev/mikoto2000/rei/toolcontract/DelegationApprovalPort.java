package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Instant;

/** Host-only bridge to the existing human approval repository for fixed disclosure. */
public interface DelegationApprovalPort {
  /** Manual review receipts must join the same C transaction as a revocation. */
  default boolean usesReviewSource(javax.sql.DataSource source) {
    return false;
  }

  record Binding(String attempt, String digest, Instant deadline) {}

  record Receipt(String id, String approver, Instant deadline) {}

  record WizardApproval(String status, Instant expiresAt) {}

  default WizardApproval wizardApproval(ReadingRun owner, String id) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  default String decideWizardApproval(ReadingRun owner, String id, boolean approved) {
    throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  String requestFixed(ReadingRun owner, Binding binding, String disclosureSummary);

  default boolean pendingFixed(ReadingRun owner, Binding binding, String approvalId) {
    return false;
  }

  Receipt prepareFixed(ReadingRun owner, Binding binding, String approvalId);

  /** Reads the authoritative receipt while a managed turn is waiting. */
  void requirePrepared(ReadingRun owner, Binding binding, String approvalId);

  /** Orders the asynchronous start against revocation on the authoritative approval row. */
  void withPreparedFence(ReadingRun owner, Binding binding, String approvalId, Runnable start);
}
