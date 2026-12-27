package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.copilot.CopilotHistory;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

record CopilotContinuation(
    SqliteDelegationLedger.Attempt original,
    Map<String, String> journal,
    CopilotHistory history,
    AtomicBoolean issued) {
  String session() {
    return journal.get("session");
  }

  String goal() {
    return "continue/"
        + original.id()
        + "/"
        + journal.get("instance")
        + "/"
        + session()
        + "/"
        + history.commitment();
  }

  Map<String, String> evidence() {
    return Map.of(
        "parent",
        original.id(),
        "instance",
        journal.get("instance"),
        "turn",
        journal.get("turn"),
        "commitment",
        history.commitment(),
        "operation",
        journal.get("operation"));
  }

  void verify(SqliteDelegationLedger ledger, SqliteDelegationLedger.Scope scope) {
    if (original.state() != SqliteDelegationLedger.State.COMPLETE
        || original.operations().size() != 1
        || !original.operations().getFirst().terminal()
        || original.operations().getFirst().validatedRef() == null
        || !original.operations().getFirst().id().equals(journal.get("operation"))
        || !original.equals(ledger.inspect(scope, original.id()).orElse(null))
        || !"RECEIVED".equals(journal.get("stage"))
        || journal.containsKey("observationAfterClose")
        || !journal.containsKey("idle_event")
        || !journal.equals(ledger.copilotSession(scope, original.id())))
      throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
    ledger.requireCopilotIssue(scope, original.id(), journal.get("operation"));
  }

  void claim() {
    if (!issued.compareAndSet(false, true))
      throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
  }
}
