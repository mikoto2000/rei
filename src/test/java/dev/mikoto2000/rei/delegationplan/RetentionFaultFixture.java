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

/** Isolated faults applied during observation, adoption, or optional retention. */
public final class RetentionFaultFixture {
  private static final String REWRITE_USAGE =
      """
      UPDATE delegation_copilot_sessions
      SET usage_samples=json_set(usage_samples,'$.calls[0].input',11),observed_tokens=15
      """;
  private final String mode;
  private final AtomicBoolean armed = new AtomicBoolean();
  private final AtomicInteger attempts = new AtomicInteger();
  private final AtomicInteger mutations = new AtomicInteger();

  public RetentionFaultFixture(String mode) {
    this.mode = mode;
  }

  public int attempts() {
    return attempts.get();
  }

  public int mutations() {
    return mutations.get();
  }

  private boolean refusesReservation() {
    return "reservation".equals(mode) || mode.endsWith("-reservation");
  }

  public void waitingForOptionalSave() {
    armed.set(!"ok".equals(mode) && !refusesReservation());
  }

  public void disarm() {
    armed.set(false);
  }

  public SqliteDelegationLedger ledger(StorageDatabase db, Path root) {
    var actual = new SqliteDelegationLedger(db);
    if (!Set.of("missing", "session", "validated", "witness", "accounting").contains(mode)
        && !mode.startsWith("usage-")) return actual;
    var ledger = spy(actual);
    if ("usage-before-adoption-clock".equals(mode)) {
      doAnswer(
              call -> {
                call.callRealMethod();
                Long subtotal = call.getArgument(2);
                if (subtotal != null)
                  mutate(db, REWRITE_USAGE + "WHERE instance=?", call.getArgument(1));
                return null;
              })
          .when(ledger)
          .recordCopilot(any(), anyString(), any(), any());
      return ledger;
    }
    doAnswer(
            call -> {
              call.callRealMethod();
              String operation = call.getArgument(1);
              if (Set.of("session", "validated", "accounting").contains(mode)
                  || mode.startsWith("usage-")) {
                var sql =
                    switch (mode) {
                      case "session" -> "DELETE FROM delegation_copilot_sessions WHERE operation=?";
                      case "validated" ->
                          "UPDATE delegation_operations SET validated_ref=NULL WHERE id=?";
                      case "accounting" ->
                          "UPDATE delegation_shell_activations SET reserved=0 WHERE attempt=?";
                      case "usage-malformed-clock" ->
                          "UPDATE delegation_copilot_sessions SET usage_samples='{broken' WHERE operation=?";
                      case "usage-subtotal-clock" ->
                          "UPDATE delegation_copilot_sessions SET observed_tokens=99 WHERE operation=?";
                      case "usage-rewritten-reservation" -> REWRITE_USAGE + "WHERE operation=?";
                      case "usage-confirmed-clock" ->
                          "UPDATE delegation_operations SET observed_tokens=14 WHERE id=?";
                      default -> throw new AssertionError("Unknown test corruption");
                    };
                SqliteDelegationLedger.Lease lease = call.getArgument(0);
                mutate(db, sql, "accounting".equals(mode) ? lease.attempt() : operation);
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

  private void mutate(StorageDatabase db, String sql, String id) {
    db.transaction(connection -> {
      try (var statement = connection.prepareStatement(sql)) {
        statement.setString(1, id);
        if (statement.executeUpdate() != 1) throw new AssertionError("Missing test row");
      }
      return null;
    });
    mutations.incrementAndGet();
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
              if (fault.refusesReservation()) {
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
