package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.chatgpt.PlanSseAssembler;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Host-owned bridge from one approved operation to the existing Plan HTTP request encoder. */
final class PlanHttpOperation implements PlanHttpDelegationBackend.Operation {
  interface Outcomes {
    String preserve(PlanSseAssembler.Result result);

    Validation validate(PlanSseAssembler.Result result);
  }

  record Validation(String reference, SubAgentResult result) {}

  private final PlanClient client;
  private final PlanClient.FixedRequest request;
  private final SqliteDelegationLedger ledger;
  private final SqliteDelegationLedger.Lease lease;
  private final Outcomes outcomes;
  private final Clock clock;
  private final Duration timeout;
  private final int receiveLimit;
  private final java.util.function.Consumer<Runnable> managedApprovalFence;
  private final AtomicBoolean cancelled = new AtomicBoolean();
  private final AtomicBoolean started = new AtomicBoolean();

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
    this.managedApprovalFence = managedApprovalFence;
    this.client = client;
    this.request = request;
    this.ledger = ledger;
    this.lease = lease;
    this.outcomes = outcomes;
    this.clock = clock;
    this.timeout = timeout;
    this.receiveLimit = receiveLimit;
  }

  @Override
  public SubAgentResult execute(Runnable recheck) {
    if (!started.compareAndSet(false, true)) throw new IllegalStateException("Already submitted");
    var issued = new AtomicReference<SqliteDelegationLedger.Operation>();
    try {
      java.util.function.Consumer<Runnable> handoff =
          start ->
              issued.set(
                  ledger
                      .handoffFixedInference(
                          lease,
                          request.registration(),
                          request.selectedModel(),
                          request.payloadDigest(),
                          clock,
                          recheck,
                          () -> {
                            if (managedApprovalFence == null) start.run();
                            else managedApprovalFence.accept(start);
                            return null;
                          })
                      .operation());
      var result =
          managedApprovalFence != null
              ? client.inferManagedDelegation(
                  request, timeout, receiveLimit, cancelled::get, handoff)
              : client.inferFixed(request, timeout, receiveLimit, cancelled::get, handoff);
      // Preserve terminal evidence even if cancellation raced with receipt. Without a proven
      // terminal response, keep the exposure and usage unresolved.
      var operation = issued.get();
      if (operation == null || !result.confirmsTermination())
        throw new IllegalStateException("Plan response is not a confirmed terminal result");
      String evidence = outcomes.preserve(result);
      var tokens = result.totalTokens() == null ? null : result.totalTokens().longValue();
      if (!ledger.observeTerminal(lease, operation.id(), evidence, tokens, clock.instant()))
        throw new IllegalStateException("Plan result was fenced");
      if (result.state() != PlanSseAssembler.State.COMPLETED)
        throw new IllegalStateException("Provider confirmed unsuccessful review");
      var validated = outcomes.validate(result);
      if (validated.result().status() != SubAgentResult.Status.COMPLETED)
        throw new IllegalStateException("Plan result failed host validation");
      recheck.run();
      if (managedApprovalFence == null) {
        ledger.adoptValidated(lease, operation.id(), validated.reference(), clock.instant());
      } else {
        ledger.adoptProtected(
            lease, operation.id(), validated.reference(), clock, managedApprovalFence);
      }
      return validated.result();
    } catch (RuntimeException | Error failure) {
      try {
        stop();
      } catch (RuntimeException persistenceFailure) {
        failure.addSuppressed(persistenceFailure);
      }
      throw failure;
    }
  }

  @Override
  public void stop() {
    ledger.stop(lease.scope(), lease.attempt());
    cancelled.set(true);
  }
}
