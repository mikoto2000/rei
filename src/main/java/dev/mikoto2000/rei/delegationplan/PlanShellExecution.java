package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.policy.ToolPermissionGuard;
import dev.mikoto2000.rei.storage.PlanShellActivations;
import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.toolcontract.DelegationApprovalPort;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.FixedPlanShell;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "rei.chatgpt-plan.enabled", havingValue = "true")
public final class PlanShellExecution implements FixedPlanShell {
  private static final String TOOL = "requestChatGptPlanSubAgent";
  private final DelegationAdministration administration;
  private final PlanClient client;
  private final SqliteDelegationLedger ledger;
  private final ProtectedDelegationSnapshots snapshots;
  private final PlanDisclosure disclosure;
  private final PlanShellActivations activations;
  private final DelegationApprovalPort approvals;
  private final ToolPermissionGuard permissions;
  private final Clock clock;

  public PlanShellExecution(DelegationAdministration administration, PlanClient client,
      SqliteDelegationLedger ledger, StorageObjectRegistry storage, DelegationApprovalPort approvals,
      ToolPermissionGuard permissions, Clock clock) {
    this.administration = administration;
    this.client = client;
    this.ledger = ledger;
    var database = new StorageDatabase(storage.root());
    this.snapshots = new ProtectedDelegationSnapshots(database);
    this.disclosure = new PlanDisclosure(snapshots);
    this.activations = new PlanShellActivations(database);
    this.approvals = approvals;
    this.permissions = permissions;
    this.clock = clock;
  }

  @Override
  public Review prepare(ReadingRun selected, String agent, String task, String profileId,
      List<String> paths) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var owner = (AgentRunContext) selected;
    var resolved = administration.external(agent, profileId);
    var profile = binding(resolved);
    var role = resolved.role();
    String instructions = role.definition().systemPrompt() + "\n" +
        (role.completion() == null ? "" : role.completion()) +
        "\nReturn a JSON review wrapper with subagent, conclusion, findings, proposals, " +
        "references, unverified and scope. Cite each supplied source by referenceId, path, sha256 and literal quote.";
    if (role.definition().resultSchema() != null) instructions += "\nResult schema: " + role.definition().resultSchema().json();
    permissions.checkAuthorizedPlanPolicy(TOOL, profile.model(), owner);
    var frozen = disclosure.freeze(owner, "manual", profile, agent, instructions, task, paths,
        (tool, input) -> {
          String relative = owner.projectRoot().toAbsolutePath().normalize().relativize(java.nio.file.Path.of(input))
              .toString().replace('\\', '/');
          if (!resolved.policy().permitsSource(relative)) throw new DelegationProblem(Code.PROFILE_DENIED);
          permissions.check(tool, input, owner);
        });
    return offer(owner, resolved, profile, frozen, null);
  }

  @Override public Review runAgain(ReadingRun selected, String prior) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var owner = (AgentRunContext) selected;
    var scope = PlanDisclosure.scope(owner);
    var old = activations.previous(scope, prior);
    ledger.recoverExpired(scope, prior, clock.instant());
    var attempt = ledger.inspect(scope, prior).orElseThrow();
    if (attempt.state() != SqliteDelegationLedger.State.UNKNOWN ||
        attempt.operations().stream().noneMatch(op -> !op.terminal()))
      throw new DelegationProblem(Code.CONFLICT);
    var plan = ledger.protectedPlan(scope, prior);
    var document = disclosure.restore(owner, new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    var resolved = administration.external(old.agent(), old.profile());
    var profile = binding(resolved);
    if (!profile.equals(document.profile())) throw new DelegationProblem(Code.PROFILE_REVOKED);
    for (var source : document.sources()) {
      if (!resolved.policy().permitsSource(source.path())) throw new DelegationProblem(Code.PROFILE_DENIED);
      permissions.check("readFile", owner.projectRoot().resolve(source.path()).toString(), owner);
    }
    permissions.checkAuthorizedPlanPolicy(TOOL, profile.model(), owner);
    var copy = new PlanDisclosure.Document(document.root(),owner.runId(),"manual-retry-" + prior,
        profile, document.agent(), document.instructions(), document.task(), document.sources());
    return offer(owner, resolved, profile, disclosure.save(owner, copy), prior);
  }

  private Review offer(AgentRunContext owner, DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile, PlanDisclosure.Frozen frozen, String predecessor) {
    String agent = resolved.agent();
    var ref = frozen.reference();
    var plan = new SqliteDelegationLedger.Plan(owner.runId(), ref.id(), ref.sha256(), ref.id(),
        profile.revision(), profile.registration(), profile.billingScope(), profile.model(),
        clock.instant().plusSeconds(300), List.of(frozen.payloadDigest()));
    var saved = ledger.prepareProtected(PlanDisclosure.scope(owner), plan);
    var sources = frozen.manifest().stream().map(entry -> entry.path() + " [" + entry.sha256() + "]").toList();
    var summary = String.join(" | ", "Plan HTTP", "1 strict call; token usage and cost are observed and may be unknown; no token or cost ceiling", agent, profile.account(),
        resolved.profile().billingRoute(), profile.model(), frozen.payloadDigest(), sources.toString());
    if (predecessor != null) summary += " | INDEPENDENT NEW EXECUTION: previous attempt " + predecessor
        + " may still be running or billed. Accept duplicate execution and ONE additional observed exposure; previous usage stays unknown.";
    String approval = approvals.requestFixed(owner, approval(saved, plan), summary);
    activations.record(new PlanShellActivations.Activation(saved.id(), owner.runId(), agent,
        resolved.profile().id(), approval), predecessor);
    return new Review(saved.id(), approval, profile.model(), resolved.profile().billingRoute(),
        frozen.payloadDigest(), sources);
  }

  private PlanDisclosure.Profile binding(DelegationAdministration.External resolved) {
    var yaml = resolved.profile();
    if (!client.enforcesDelegationOwnership()) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var account = client.delegationBinding(yaml.account());
    activations.requireVerified(account.billingScope(), account.registration(), yaml.billingRoute());
    return new PlanDisclosure.Profile(yaml.account(), account.registration(), yaml.model(),
        resolved.snapshot().revision(), account.billingScope());
  }

  @Override public Object execute(ReadingRun selected, String id) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var scope = PlanDisclosure.scope(selected);
    var activation = activations.get(scope, id);
    var owner = new AgentRunContext(activation.run(), selected.conversationId(), selected.projectRoot(), selected.projectId());
    var plan = ledger.protectedPlan(scope, id);
    var attempt = ledger.inspect(scope, id).orElseThrow();
    if (attempt.state() != SqliteDelegationLedger.State.PREPARED && attempt.state() != SqliteDelegationLedger.State.READY)
      throw new DelegationProblem(Code.CONFLICT);
    var resolved = administration.external(activation.agent(), activation.profile());
    var frozen = disclosure.restore(owner, new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    if (!frozen.run().equals(owner.runId()) || !frozen.agent().equals(activation.agent())
        || !frozen.profile().equals(binding(resolved))) throw new DelegationProblem(Code.PROFILE_REVOKED);
    var request = PlanDisclosure.fixed(frozen);
    if (!plan.payloadDigests().equals(List.of(request.payloadDigest()))) throw new DelegationProblem(Code.CONFLICT);
    var decision = approval(attempt, plan);
    Runnable recheck = () -> {
      administration.requireExternal(resolved);
      if (!frozen.profile().equals(binding(resolved))) throw new DelegationProblem(Code.PROFILE_REVOKED);
      for (var source : frozen.sources()) {
        if (!resolved.policy().permitsSource(source.path())) throw new DelegationProblem(Code.PROFILE_DENIED);
        permissions.checkAuthorizedPlanPolicy("readFile", owner.projectRoot().resolve(source.path()).toString(), owner);
      }
      permissions.checkAuthorizedPlanPolicy(TOOL, request.payloadDigest(), owner);
    };
    recheck.run();
    DelegationApprovalPort.Receipt receipt;
    try {
      receipt = approvals.prepareFixed(owner, decision, activation.approval());
    } catch (IllegalStateException failure) {
      throw new DelegationProblem(Code.APPROVAL_REQUIRED);
    }
    if (!PlanDisclosure.PRINCIPAL.equals(receipt.approver())) throw new DelegationProblem(Code.APPROVAL_REQUIRED);
    String reservation = activations.reserve(activation);
    ledger.approveProtected(scope, id, attempt.digest(), receipt.id(), reservation, receipt.deadline(), clock.instant());
    var timeout = resolved.policy().timeout().compareTo(resolved.role().definition().timeout()) <= 0
        ? resolved.policy().timeout() : resolved.role().definition().timeout();
    if (timeout.compareTo(Duration.ofSeconds(25)) > 0) timeout = Duration.ofSeconds(25);
    var lease = ledger.acquire(scope, id, UUID.randomUUID().toString(), clock.instant(), timeout);
    var operation = new PlanHttpOperation(client, request, ledger, lease,
        new ProtectedPlanOutcomes(snapshots, scope, id, frozen, resolved.role().definition(), clock),
        clock, timeout, ProtectedDelegationSnapshots.MAX_PAYLOAD_BYTES,
        start -> administration.withExternalFence(resolved, () -> {
          recheck.run();
          approvals.withPreparedFence(owner, decision, activation.approval(), start);
        }));
    var bound = new PlanHttpDelegationBackend.Binding(plan.model(), activation.agent(), frozen.task(),
        scope.project(), scope.session(), operation);
    var running = administration.startExternal(resolved, frozen.task(), owner, bound);
    try {
      var result = running.result().toCompletableFuture().get();
      return Map.of("attempt", id, "state", result.status().name(), "summary", result.output());
    } catch (InterruptedException stopped) {
      running.cancel().run();
      Thread.currentThread().interrupt();
      throw new DelegationProblem(Code.CANCEL_REQUESTED);
    } catch (java.util.concurrent.ExecutionException failed) {
      var saved = ledger.inspect(scope, id).orElseThrow();
      throw new DelegationProblem(saved.state() == SqliteDelegationLedger.State.UNKNOWN
          ? Code.OUTCOME_UNKNOWN : Code.UNAVAILABLE);
    }
  }

  private static DelegationApprovalPort.Binding approval(SqliteDelegationLedger.Attempt attempt,
      SqliteDelegationLedger.Plan plan) {
    return new DelegationApprovalPort.Binding(attempt.id(), attempt.digest(), plan.deadline());
  }
}
