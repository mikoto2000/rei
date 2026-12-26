package dev.mikoto2000.rei.delegationplan;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.chatgpt.PlanDelegationProperties;
import dev.mikoto2000.rei.chatgpt.PlanExecutionProperties;
import dev.mikoto2000.rei.chatgpt.PlanProperties;
import dev.mikoto2000.rei.copilot.CopilotDelegation;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.toolcontract.DelegationApprovalPort;
import dev.mikoto2000.rei.toolcontract.FixedPlanPermissions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Isolated faults applied after the actual adoption transaction or at optional retention. */
public final class RetentionFaultFixture {
  private final String mode;
  private final AtomicBoolean armed = new AtomicBoolean();
  private final AtomicInteger attempts = new AtomicInteger();

  public RetentionFaultFixture(String mode) {
    this.mode = mode;
  }

  public int attempts() {
    return attempts.get();
  }

  public void waitingForOptionalSave() {
    armed.set(!Set.of("ok", "reservation").contains(mode));
  }

  public void disarm() {
    armed.set(false);
  }

  public SqliteDelegationLedger ledger(StorageDatabase db, Path root) {
    var actual = new SqliteDelegationLedger(db);
    if (!Set.of("missing", "session", "validated", "witness", "accounting").contains(mode))
      return actual;
    var ledger = spy(actual);
    doAnswer(
            call -> {
              call.callRealMethod();
              String operation = call.getArgument(1);
              if (Set.of("session", "validated", "accounting").contains(mode)) {
                var sql =
                    switch (mode) {
                      case "session" -> "DELETE FROM delegation_copilot_sessions WHERE operation=?";
                      case "validated" ->
                          "UPDATE delegation_operations SET validated_ref=NULL WHERE id=?";
                      default ->
                          "UPDATE delegation_shell_activations SET reserved=0 WHERE attempt=?";
                    };
                SqliteDelegationLedger.Lease lease = call.getArgument(0);
                db.transaction(connection -> {
                  try (var statement = connection.prepareStatement(sql)) {
                    statement.setString(1, "accounting".equals(mode) ? lease.attempt() : operation);
                    if (statement.executeUpdate() != 1)
                      throw new AssertionError("Missing test row");
                  }
                  return null;
                });
              } else if ("witness".equals(mode)) {
                Path witness;
                try (var paths = Files.walk(root.resolve("credentials/delegation-witnesses"))) {
                  witness =
                      paths
                          .filter(path -> path.getFileName().toString().equals("op-" + operation))
                          .findFirst()
                          .orElseThrow();
                }
                Files.move(witness, root.resolve("removed-test-witness"));
              }
              return null;
            })
        .when(ledger)
        .adoptProtected(any(), anyString(), anyString(), any(), any());
    if ("missing".equals(mode)) {
      doAnswer(
              call -> {
                @SuppressWarnings("unchecked")
                var value = (Optional<SqliteDelegationLedger.Attempt>) call.callRealMethod();
                return armed.get()
                    ? value.filter(a -> a.state() != SqliteDelegationLedger.State.COMPLETE)
                    : value;
              })
          .when(ledger)
          .inspect(any(), anyString());
    }
    return ledger;
  }

  public static PlanShellExecution execution(
      RetentionFaultFixture fault,
      DelegationAdministration administration,
      PlanClient client,
      Optional<CopilotDelegation> copilot,
      SqliteDelegationLedger ledger,
      StorageObjectRegistry storage,
      DelegationApprovalPort approvals,
      FixedPlanPermissions permissions,
      Clock clock,
      SubAgentProperties budgets,
      PlanProperties settings,
      VerifiedPlanRoutes verifiedRoutes,
      PlanExecutionProperties execution,
      PlanDelegationProperties automatic) {
    if (fault == null)
      return new PlanShellExecution(
          administration,
          client,
          copilot,
          ledger,
          storage,
          approvals,
          permissions,
          clock,
          budgets,
          settings,
          verifiedRoutes,
          execution,
          automatic);
    var retentionClock =
        new Clock() {
          @Override
          public ZoneId getZone() {
            return clock.getZone();
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return clock.withZone(zone);
          }

          @Override
          public Instant instant() {
            if (fault.armed.getAndSet(false)) {
              fault.attempts.incrementAndGet();
              throw new IllegalStateException("Injected retention clock failure");
            }
            return clock.instant();
          }
        };
    var delay =
        CompletableFuture.delayedExecutor(CopilotRetention.REAP_INTERVAL_SECONDS, TimeUnit.SECONDS);
    var retention =
        new CopilotRetention(
            retentionClock,
            System::nanoTime,
            task -> {
              if ("reservation".equals(fault.mode)) {
                fault.attempts.incrementAndGet();
                throw new RejectedExecutionException("Injected retention reservation refusal");
              }
              delay.execute(task);
            });
    return new PlanShellExecution(
        administration,
        client,
        copilot,
        ledger,
        storage,
        approvals,
        permissions,
        clock,
        budgets,
        settings,
        verifiedRoutes,
        execution,
        automatic,
        retention);
  }
}
