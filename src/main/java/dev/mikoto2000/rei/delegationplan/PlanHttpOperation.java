package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import java.time.Clock;
import java.time.Duration;

/** Host-owned bridge from one approved operation to the existing Plan HTTP request encoder. */
final class PlanHttpOperation extends FixedSnapshotOperation {
  PlanHttpOperation(
      PlanClient client,
      PlanClient.FixedRequest request,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      Outcomes outcomes,
      Clock clock,
      Duration timeout,
      int receiveLimit) {
    this(client, request, ledger, lease, outcomes, clock, timeout, receiveLimit, null);
  }

  PlanHttpOperation(
      PlanClient client,
      PlanClient.FixedRequest request,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      Outcomes outcomes,
      Clock clock,
      Duration timeout,
      int receiveLimit,
      java.util.function.Consumer<Runnable> managedApprovalFence) {
    super(
        request.registration(),
        request.selectedModel(),
        request.payloadDigest(),
        (stopped, handoff) ->
            observe(
                managedApprovalFence == null
                    ? client.inferFixed(request, timeout, receiveLimit, stopped, handoff)
                    : client.inferManagedDelegation(
                        request, timeout, receiveLimit, stopped, handoff)),
        ledger,
        lease,
        outcomes,
        clock,
        managedApprovalFence);
  }

  static SnapshotObservation observe(dev.mikoto2000.rei.chatgpt.PlanSseAssembler.Result result) {
    return new SnapshotObservation(
        result.confirmsTermination(),
        result.state() == dev.mikoto2000.rei.chatgpt.PlanSseAssembler.State.COMPLETED,
        result.text(),
        result.totalTokens() == null ? null : result.totalTokens().longValue(),
        result);
  }
}
