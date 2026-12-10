package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.goal.GoalDelegationReservations;
import dev.mikoto2000.rei.goal.GoalRepository;
import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.toolcontract.DelegationApprovalPort;
import dev.mikoto2000.rei.toolcontract.PlanDispatchOwnership;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;

/** Coordinates the owning repositories for a fixed Plan HTTP operation. */
final class ManagedPlanPreparation {
  record Review(String attempt, String planDigest, String approval) {}

  private final PlanClient client;
  private final PlanDispatchOwnership ownership;
  private final SqliteDelegationLedger ledger;
  private final PlanDisclosure disclosure;
  private final DelegationApprovalPort approvals;
  private final GoalDelegationReservations budget;
  private final Clock clock;

  ManagedPlanPreparation(
      PlanClient client,
      PlanDispatchOwnership ownership,
      SqliteDelegationLedger ledger,
      ProtectedDelegationSnapshots snapshots,
      DelegationApprovalPort approvals,
      GoalDelegationReservations budget,
      Clock clock) {
    this.client = client;
    this.ownership = ownership;
    this.ledger = ledger;
    this.disclosure = new PlanDisclosure(snapshots);
    this.approvals = approvals;
    this.budget = budget;
    this.clock = clock;
  }

  Review request(
      ReadingRun owner,
      GoalRepository.Claim goal,
      String admission,
      String account,
      String model,
      String revision,
      String agent,
      String instructions,
      String task,
      List<String> paths,
      Instant deadline,
      BiConsumer<String, String> authorizeRead) {
    if (!deadline.isAfter(clock.instant()) || deadline.isAfter(clock.instant().plusSeconds(900)))
      throw new IllegalArgumentException("Invalid managed Plan deadline");
    if (!owner.projectId().equals(goal.goal().projectId()))
      throw new IllegalStateException("Goal belongs to another project");
    var accountBinding = client.delegationBinding(account);
    ownership.requireManaged(accountBinding.billingScope());
    var profile =
        new PlanDisclosure.Profile(
            account, accountBinding.registration(), model, revision, accountBinding.billingScope());
    var frozen =
        disclosure.freeze(
            owner, goal.goal().id(), profile, agent, instructions, task, paths, authorizeRead);
    var ref = frozen.reference();
    var plan =
        new SqliteDelegationLedger.Plan(
            admission,
            ref.id(),
            ref.sha256(),
            ref.id(),
            revision,
            profile.registration(),
            profile.billingScope(),
            model,
            deadline,
            List.of(frozen.payloadDigest()));
    var attempt = ledger.prepareProtected(PlanDisclosure.scope(owner), plan);
    String summary =
        "ChatGPT Plan HTTP | account "
            + account
            + " | model "
            + model
            + " | role "
            + agent
            + " | one request from Goal "
            + goal.goal().id()
            + " | payload SHA-256 "
            + frozen.payloadDigest()
            + " | sources "
            + frozen.manifest().stream()
                .map(entry ->
                    entry.path().replaceAll("[\\p{Cntrl}]", "?") + " (" + entry.sha256() + ")")
                .toList();
    String receipt = approvals.requestFixed(owner, binding(attempt, plan), summary);
    return new Review(attempt.id(), attempt.digest(), receipt);
  }

  PlanHttpDelegationBackend.Operation prepareOperation(
      ReadingRun owner,
      GoalRepository.Claim goal,
      Review review,
      PlanDisclosure.Profile current,
      String worker,
      Runnable recheck,
      PlanHttpOperation.Outcomes outcomes,
      Duration timeout,
      int receiveLimit) {
    var scope = PlanDisclosure.scope(owner);
    var attempt = ledger.inspect(scope, review.attempt()).orElseThrow();
    var plan = ledger.protectedPlan(scope, review.attempt());
    if (!attempt.digest().equals(review.planDigest())
        || !attempt.operations().isEmpty()
        || (attempt.state() != SqliteDelegationLedger.State.PREPARED
            && attempt.state() != SqliteDelegationLedger.State.READY))
      throw new IllegalStateException("Fixed Plan attempt is unavailable for a new dispatch");
    var snapshot =
        disclosure.restore(
            owner, new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    if (!snapshot.run().equals(owner.runId())
        || !snapshot.goal().equals(goal.goal().id())
        || !snapshot.profile().equals(current)
        || !owner.projectId().equals(goal.goal().projectId()))
      throw new IllegalStateException("Fixed Plan owner, quota or profile changed");
    var request = PlanDisclosure.fixed(snapshot);
    if (!plan.payloadDigests().equals(List.of(request.payloadDigest())))
      throw new IllegalStateException("Fixed Plan payload changed");
    var approvalBinding = binding(attempt, plan);
    Runnable check =
        () -> {
          recheck.run();
          var accountBinding = client.delegationBinding(current.account());
          if (!accountBinding.registration().equals(current.registration())
              || !accountBinding.billingScope().equals(current.billingScope()))
            throw new IllegalStateException("Plan account changed");
          ownership.requireManaged(current.billingScope());
        };
    check.run();
    var approval = approvals.prepareFixed(owner, approvalBinding, review.approval());
    if (!PlanDisclosure.PRINCIPAL.equals(approval.approver()))
      throw new IllegalStateException("Plan requires its owning approver");
    var budgetBinding =
        new GoalDelegationReservations.Binding(
            attempt.id() + "-1", attempt.id(), 1, attempt.digest());
    var reservation = budget.prepare(goal, owner.runId(), budgetBinding);
    budget.commit(goal, owner.runId(), reservation);
    ledger.approveProtected(
        scope,
        attempt.id(),
        attempt.digest(),
        approval.id(),
        reservation.binding().key(),
        approval.deadline(),
        clock.instant());
    var lease =
        ledger.acquire(scope, attempt.id(), worker, clock.instant(), Duration.ofSeconds(30));
    var tracked =
        new PlanHttpOperation.Outcomes() {
          @Override
          public String preserve(dev.mikoto2000.rei.chatgpt.PlanSseAssembler.Result result) {
            String stored = outcomes.preserve(result);
            budget.observe(
                reservation,
                result.totalTokens() == null ? null : result.totalTokens().longValue());
            return stored;
          }

          @Override
          public PlanHttpOperation.Validation validate(
              dev.mikoto2000.rei.chatgpt.PlanSseAssembler.Result result) {
            return outcomes.validate(result);
          }
        };
    var operation =
        new PlanHttpOperation(
            client,
            request,
            ledger,
            lease,
            tracked,
            clock,
            timeout,
            receiveLimit,
            start -> approvals.withPreparedFence(owner, approvalBinding, review.approval(), start));
    return new PlanHttpDelegationBackend.Operation() {
      @Override
      public dev.mikoto2000.rei.subagent.SubAgentResult execute(Runnable requestCheck) {
        return operation.execute(() -> {
          requestCheck.run();
          check.run();
          if (!approvals.prepareFixed(owner, approvalBinding, review.approval()).equals(approval))
            throw new IllegalStateException("Plan approval changed");
          budget.commit(goal, owner.runId(), reservation);
        });
      }

      @Override
      public void stop() {
        operation.stop();
      }
    };
  }

  boolean cancelUnissued(ReadingRun owner, GoalRepository.Claim goal, Review review) {
    var scope = PlanDisclosure.scope(owner);
    var plan = ledger.protectedPlan(scope, review.attempt());
    var snapshot =
        disclosure.restore(
            owner, new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    var saved = ledger.inspect(scope, review.attempt()).orElseThrow();
    if (!snapshot.run().equals(owner.runId())
        || !snapshot.goal().equals(goal.goal().id())
        || !saved.digest().equals(review.planDigest())
        || !owner.projectId().equals(goal.goal().projectId()))
      throw new IllegalStateException("Fixed Plan owner or quota changed");
    var proof = ledger.closeUnissued(scope, review.attempt());
    return budget.releaseClosed(
        goal,
        owner.runId(),
        new GoalDelegationReservations.Binding(saved.id() + "-1", saved.id(), 1, saved.digest()),
        proof);
  }

  private static DelegationApprovalPort.Binding binding(
      SqliteDelegationLedger.Attempt attempt, SqliteDelegationLedger.Plan plan) {
    return new DelegationApprovalPort.Binding(attempt.id(), attempt.digest(), plan.deadline());
  }
}
