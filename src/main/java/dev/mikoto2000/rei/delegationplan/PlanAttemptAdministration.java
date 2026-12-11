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
  public Report apply(ReadingRun owner, String attempt, Action action) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var scope = PlanDisclosure.scope(owner);
    if (ledger.inspect(scope, attempt).isEmpty())
      throw new DelegationProblem(DelegationProblem.Code.EXECUTION_OWNER_DENIED);
    switch (action) {
      case STOP -> ledger.stop(scope, attempt);
      case RECONCILE -> ledger.recoverExpired(scope, attempt, clock.instant());
      case SHOW -> { }
    }
    var result = ledger.inspect(scope, attempt).orElseThrow();
    return new Report(result.id(), result.state().name(),
        result.operations().stream().map(op -> new Operation(op.ordinal(), op.terminal(),
            op.observedTokens(), op.validatedRef() != null)).toList(), "UNSUPPORTED", "UNSUPPORTED");
  }
}
