package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanSseAssembler;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** The claim, terminal evidence and host adoption are independent of the external transport. */
class FixedSnapshotOperation implements FixedSnapshotBackend.Operation {
  interface Transport {
    PlanSseAssembler.Result execute(
        java.util.function.BooleanSupplier stopped, java.util.function.Consumer<Runnable> handoff);
  }

  interface Outcomes {
    String preserve(PlanSseAssembler.Result result);

    Validation validate(PlanSseAssembler.Result result);
  }

  record Validation(String reference, SubAgentResult result) {}

  private final String registration;
  private final String model;
  private final String digest;
  private final Transport transport;
  private final SqliteDelegationLedger ledger;
  private final SqliteDelegationLedger.Lease lease;
  private final Outcomes outcomes;
  private final Clock clock;
  private final java.util.function.Consumer<Runnable> managedApprovalFence;
  private final AtomicBoolean cancelled = new AtomicBoolean();
  private final AtomicBoolean started = new AtomicBoolean();

  FixedSnapshotOperation(
      String registration,
      String model,
      String digest,
      Transport transport,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      Outcomes outcomes,
      Clock clock,
      java.util.function.Consumer<Runnable> managedApprovalFence) {
    this.registration = registration;
    this.model = model;
    this.digest = digest;
    this.transport = transport;
    this.ledger = ledger;
    this.lease = lease;
    this.outcomes = outcomes;
    this.clock = clock;
    this.managedApprovalFence = managedApprovalFence;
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
                          registration,
                          model,
                          digest,
                          clock,
                          recheck,
                          () -> {
                            if (managedApprovalFence == null) start.run();
                            else managedApprovalFence.accept(start);
                            return null;
                          })
                      .operation());
      var result = transport.execute(cancelled::get, handoff);
      // Preserve terminal evidence even if cancellation raced with receipt. Without a proven
      // terminal response, keep the exposure and usage unresolved.
      var operation = issued.get();
      if (operation == null || !result.confirmsTermination())
        throw new IllegalStateException("External response is not a confirmed terminal result");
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
