package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.toolcontract.DelegationAttemptControl;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Clock;
import org.springframework.stereotype.Service;

@Service
public final class PlanAttemptAdministration implements DelegationAttemptControl {
  private final SqliteDelegationLedger ledger;
  private final Clock clock;

  public PlanAttemptAdministration(SqliteDelegationLedger ledger, Clock clock) {
    this.ledger = ledger;
    this.clock = clock;
  }

  @Override
  public int prune(ReadingRun owner) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    return ledger.protectedContents().pruneUnreferenced(PlanDisclosure.scope(owner));
  }

  private String summary(SqliteDelegationLedger.Scope scope, String ref) {
    if (ref == null || !ref.matches("[a-f0-9-]{36}:[a-f0-9]{64}")) return null;
    try {
      var protectedRef = dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots.Ref.parse(ref);
      String value =
          dev.mikoto2000.rei.storage.StorageDatabase.JSON.readValue(
              ledger.protectedContents().read(scope, protectedRef), String.class);
      return dev.mikoto2000.rei.toolcontract.CredentialMask.redact(value);
    } catch (java.io.IOException invalid) {
      throw new IllegalStateException("Protected result unreadable", invalid);
    }
  }

  @Override
  public Report apply(ReadingRun owner, String attempt, Action action) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var scope = PlanDisclosure.scope(owner);
    if (ledger.inspect(scope, attempt).isEmpty())
      throw new DelegationProblem(DelegationProblem.Code.EXECUTION_OWNER_DENIED);
    switch (action) {
      case STOP -> ledger.stop(scope, attempt);
      case RECONCILE -> ledger.recoverExpired(scope, attempt, clock.instant());
      case SHOW -> {}
    }
    var result = ledger.inspect(scope, attempt).orElseThrow();
    var runtime = new java.util.LinkedHashMap<String, String>();
    ledger
        .appSession(scope, attempt)
        .ifPresent(session -> {
          runtime.put("instance", session.instance());
          if (session.observedTokens() != null)
            runtime.put("observedTokens", session.observedTokens().toString());
          if (session.terminalStatus() != null)
            runtime.put("terminalStatus", session.terminalStatus());
          if (session.finalItem() != null) runtime.put("finalItem", session.finalItem());
          runtime.put("operation", session.operation());
          runtime.put("stage", session.stage());
          if (session.hostDeadline() != null)
            runtime.put("hostDeadline", session.hostDeadline().toString());
          if (session.thread() != null) runtime.put("thread", session.thread());
          if (session.turn() != null) runtime.put("turn", session.turn());
          runtime.put("interruptRequested", Boolean.toString(session.interruptRequested()));
        });
    var host = ledger.hostStatus(scope, attempt);
    boolean source = !host.isEmpty();
    if (source) {
      runtime.clear();
      runtime.putAll(host);
    }
    if (!source || "MATCHED".equals(host.get("evidence")))
      runtime.putAll(ledger.copilotSession(scope, attempt));
    runtime.putAll(ledger.cliProcess(scope, attempt));
    return new Report(
        result.id(),
        source && !"MATCHED".equals(host.get("evidence")) ? "UNKNOWN" : result.state().name(),
        result.operations().stream()
            .map(op ->
                new Operation(
                    op.ordinal(),
                    (!source || "MATCHED".equals(host.get("evidence"))) && op.terminal(),
                    "copilot".equals(runtime.get("backend")) ? null : op.observedTokens(),
                    !source && op.validatedRef() != null,
                    !source
                            && !ledger.fixedReview(attempt)
                            && result.state() == SqliteDelegationLedger.State.COMPLETE
                        ? summary(scope, op.validatedRef())
                        : null))
            .toList(),
        "copilot".equals(runtime.get("backend"))
            ? "BEST_EFFORT_WHILE_CONNECTED"
            : ("codex-cli".equals(runtime.get("backend"))
                    || "claude-code".equals(runtime.get("backend")))
                ? "LOCAL_PROCESS_ONLY"
                : runtime.isEmpty() ? "UNSUPPORTED" : "LIVE_INTERRUPT_BEST_EFFORT",
        "UNSUPPORTED",
        runtime);
  }
}
