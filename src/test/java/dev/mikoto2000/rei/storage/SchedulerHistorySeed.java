package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.GrantBook.count;
import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Plan;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.State;
import dev.mikoto2000.rei.subagent.delegation.ScheduledReview;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/** Seeds the test store through the same protected manual-operation path as perf735. */
public final class SchedulerHistorySeed {
  private static final String PAYLOAD = "a".repeat(64);
  private static final String OTHER_PAYER = "plan-" + "d".repeat(64);

  private SchedulerHistorySeed() {}

  public record Counts(long events, long operations, long terminal, long debits, long attempts) {
    public Counts minus(Counts previous) {
      return new Counts(
          events - previous.events,
          operations - previous.operations,
          terminal - previous.terminal,
          debits - previous.debits,
          attempts - previous.attempts);
    }
  }

  public static Counts counts(StorageDatabase db, String payer) {
    return db.read(
        c ->
            new Counts(
                count(c, "SELECT count(*) FROM delegation_grant_history WHERE scope=?", payer),
                count(
                    c,
                    """
                    SELECT count(*) FROM delegation_operations o
                    JOIN delegation_attempts a ON a.id=o.attempt_id WHERE a.exposure_scope=?
                    """,
                    payer),
                count(
                    c,
                    """
                    SELECT count(*) FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                    WHERE a.exposure_scope=? AND o.state='TERMINAL'
                    """,
                    payer),
                count(
                    c,
                    """
                    SELECT count(*) FROM delegation_grant_debits d
                    JOIN delegation_attempts a ON a.id=d.attempt_id WHERE a.exposure_scope=?
                    """,
                    payer),
                count(
                    c, "SELECT count(*) FROM delegation_attempts WHERE exposure_scope=?", payer)));
  }

  public static void verify(StorageDatabase db, String payer) {
    db.transaction(
        connection -> {
          GrantBook.verify(db, connection, payer);
          return null;
        });
  }

  public static void operations(
      StorageDatabase db,
      String targetPayer,
      String registration,
      boolean samePayer,
      int number,
      Clock clock,
      Path progress)
      throws IOException {
    String payer = samePayer ? targetPayer : OTHER_PAYER;
    assertThat(targetPayer).isNotEqualTo(OTHER_PAYER);
    var ledger = new SqliteDelegationLedger(db);
    var routes = new PlanShellActivations(db);
    if (!samePayer) {
      registration = "fixture-history-registration";
      ledger.registerExposureLimit(payer, 1);
      routes.activate(payer, registration, "fixture-history-route");
      routes.requireVerified(payer, registration, "fixture-history-route");
    }
    var owner = new Scope("perf701-history", "seed", "local-shell");
    var snapshot = new ProtectedDelegationSnapshots(db).save(owner, new byte[] {1, 2, 3});
    var original = counts(db, payer);
    var targetOriginal = counts(db, targetPayer);
    try (var writer =
        Files.newBufferedWriter(
            progress, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      writer.write("completed_fixture_operations\n");
      writer.flush();
      for (int i = 0; i < number; i++) {
        String run = "perf701-history-" + i;
        var now = clock.instant();
        var plan =
            new Plan(
                run,
                snapshot.id(),
                snapshot.sha256(),
                snapshot.id(),
                "fixture-revision",
                registration,
                payer,
                "fixture-model",
                now.plusSeconds(100),
                List.of(PAYLOAD));
        var attempt = ledger.prepareProtected(owner, plan);
        var activation =
            new PlanShellActivations.Activation(
                attempt.id(), run, "fixture-agent", "fixture-profile", "fixture-approval-" + i);
        routes.record(activation, null);
        var reservation = routes.reserve(activation, 1, ScheduledReview.budget());
        ledger.approveProtected(
            owner,
            attempt.id(),
            attempt.digest(),
            activation.approval(),
            reservation,
            now.plusSeconds(90),
            now);
        var lease = ledger.acquire(owner, attempt.id(), run, now, Duration.ofSeconds(60));
        var operation = ledger.claim(lease, 1, PAYLOAD, now);
        assertThat(ledger.observeTerminal(lease, operation.id(), "fixture-terminal", 0L, now))
            .isTrue();
        ledger.adoptProtected(lease, operation.id(), "fixture-adoption", clock, Runnable::run);
        var complete = ledger.inspect(owner, attempt.id()).orElseThrow();
        assertThat(complete.state()).isEqualTo(State.COMPLETE);
        assertThat(complete.operations()).hasSize(1);
        assertThat(complete.operations().getFirst().observedTokens()).isZero();
        if ((i + 1) % 20 == 0 || i + 1 == number) {
          writer.write(Integer.toString(i + 1));
          writer.newLine();
          writer.flush();
        }
      }
    }
    verify(db, payer);
    var added = counts(db, payer).minus(original);
    assertThat(added.operations()).isEqualTo(number);
    assertThat(added.terminal()).isEqualTo(number);
    assertThat(added.attempts()).isEqualTo(number);
    assertThat(added.debits()).isZero();
    if (!samePayer) {
      assertThat(added.events()).isZero();
      assertThat(counts(db, targetPayer)).isEqualTo(targetOriginal);
    }
  }

  public static Counts otherCounts(StorageDatabase db) {
    return counts(db, OTHER_PAYER);
  }
}
