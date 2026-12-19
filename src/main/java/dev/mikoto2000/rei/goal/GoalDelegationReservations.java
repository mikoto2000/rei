package dev.mikoto2000.rei.goal;

import dev.mikoto2000.rei.toolcontract.UnissuedDelegationVerifier;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** Restartable external reservations backed by the same quota used by ordinary Goal calls. */
@Repository
public class GoalDelegationReservations {
  public record Binding(String key, String attemptId, int ordinal, String planDigest) {
    public Binding {
      if (key == null
          || !key.matches("[a-zA-Z0-9._-]{1,128}")
          || attemptId == null
          || !attemptId.matches("[a-zA-Z0-9_-]{1,128}")
          || ordinal < 1
          || ordinal > 16
          || planDigest == null
          || !planDigest.matches("[a-f0-9]{64}"))
        throw new IllegalArgumentException("Invalid delegated budget binding");
    }
  }

  public sealed interface Receipt permits OwnedReceipt {
    String project();

    String goal();

    String run();

    Binding binding();
  }

  private record OwnedReceipt(String project, String goal, String run, Binding binding)
      implements Receipt {}

  public record Usage(boolean reported, Long tokens) {}

  private record Reservation(OwnedReceipt receipt, String status, Usage usage) {}

  private final GoalRepository goals;
  private final Optional<UnissuedDelegationVerifier> unissuedVerifier;

  public GoalDelegationReservations(GoalRepository goals) {
    this(goals, Optional.empty());
  }

  @org.springframework.beans.factory.annotation.Autowired
  public GoalDelegationReservations(
      GoalRepository goals, Optional<UnissuedDelegationVerifier> unissuedVerifier) {
    this.goals = goals;
    this.unissuedVerifier = unissuedVerifier;
    goals
        .jdbc()
        .sql(
            """
            CREATE TABLE IF NOT EXISTS goal_delegation_reservations(
              id TEXT PRIMARY KEY, project TEXT NOT NULL, goal TEXT NOT NULL, run TEXT NOT NULL,
              attempt TEXT NOT NULL, ordinal INTEGER NOT NULL CHECK(ordinal BETWEEN 1 AND 16),
              digest TEXT NOT NULL, state TEXT NOT NULL CHECK(state IN ('PREPARED','COMMITTED','RELEASED')),
              reported INTEGER NOT NULL DEFAULT 0 CHECK(reported IN (0,1)),
              observed_tokens INTEGER CHECK(observed_tokens >= 0),
              CHECK(reported=1 OR observed_tokens IS NULL),
              UNIQUE(attempt,ordinal)
            ) STRICT
            """)
        .update();
  }

  /**
   * Holds the existing Goal call slot in its owning transaction. A Plan HTTP operation observes
   * tokens after execution, so any Goal with a strict token ceiling is ineligible.
   */
  public Receipt prepare(GoalRepository.Claim claim, String run, Binding binding) {
    var receipt = identity(claim, run, binding);
    return goals.atomic(() -> {
      // Take the SQLite writer lock before reading shared quota or looking up a competing receipt.
      int added =
          goals
              .jdbc()
              .sql(
                  """
                  INSERT OR IGNORE INTO goal_delegation_reservations(id,project,goal,run,attempt,ordinal,digest,state)
                  VALUES(?,?,?,?,?,?,?,'PREPARED')
                  """)
              .params(
                  binding.key(),
                  receipt.project(),
                  receipt.goal(),
                  run,
                  binding.attemptId(),
                  binding.ordinal(),
                  binding.planDigest())
              .update();
      requireActiveObserved(claim, run);
      var saved = get(receipt);
      if (saved.status().equals("RELEASED")) throw unavailable();
      if (added == 1 && !goals.reserveLlm(claim, run)) throw unavailable();
      return saved.receipt();
    });
  }

  /**
   * Transfers the reserved call slot to dispatch. It remains charged if a later DB or transport
   * operation fails. Recovery can identify this operation without consuming the slot again.
   */
  public void commit(GoalRepository.Claim claim, String run, Receipt receipt) {
    requireIdentity(claim, run, receipt);
    goals.atomic(() -> {
      var saved = get(receipt);
      requireActiveObserved(claim, run);
      if (saved.status().equals("PREPARED")) {
        int changed =
            goals
                .jdbc()
                .sql(
                    """
                    UPDATE goal_delegation_reservations SET state='COMMITTED' WHERE id=? AND state='PREPARED'
                    """)
                .param(receipt.binding().key())
                .update();
        if (changed != 1) throw unavailable();
      } else if (!saved.status().equals("COMMITTED")) {
        throw unavailable();
      }
      return null;
    });
  }

  /**
   * A PREPARED slot has never been transferred to dispatch. Once COMMITTED, this method cannot
   * restore it, including after transport or ledger errors.
   */
  public boolean releaseBeforeCommit(GoalRepository.Claim claim, String run, Receipt receipt) {
    requireIdentity(claim, run, receipt);
    return release(claim, run, receipt, false);
  }

  public boolean releaseClosed(
      GoalRepository.Claim claim, ReadingRun owner, String principal, Binding binding) {
    var receipt = identity(claim, owner.runId(), binding);
    if (!owner.projectId().equals(receipt.project())) throw unavailable();
    unissuedVerifier
        .orElseThrow(GoalDelegationReservations::unavailable)
        .closeUnissued(
            owner.projectId(),
            owner.conversationId(),
            principal,
            binding.attemptId(),
            binding.planDigest());
    return release(claim, owner.runId(), receipt, true);
  }

  private boolean release(GoalRepository.Claim claim, String run, Receipt receipt, boolean closed) {
    return goals.atomic(() -> {
      var saved = find(receipt).orElse(null);
      if (saved == null
          || saved.status().equals("RELEASED")
          || (!closed && !saved.status().equals("PREPARED"))
          || saved.usage().reported()) return false;
      if (!closed) requireActiveObserved(claim, run);
      int released =
          goals
              .jdbc()
              .sql(
                  """
                  UPDATE goal_delegation_reservations SET state='RELEASED' WHERE id=? AND state=? AND reported=0
                  """)
              .params(receipt.binding().key(), saved.status())
              .update();
      int restored =
          goals
              .jdbc()
              .sql(
                  """
                  UPDATE agent_goals SET used=used-1
                  WHERE id=? AND project=? AND used>0 AND max_tokens=0
                    AND (?=1 OR (token=? AND run=? AND status='RUNNING'))
                  """)
              .params(receipt.goal(), receipt.project(), closed ? 1 : 0, claim.token(), run)
              .update();
      if (released != 1 || restored != 1) throw unavailable();
      return true;
    });
  }

  /** Stores observed accounting independently of the call reservation and of Goal termination. */
  public Usage observe(Receipt receipt, Long tokens) {
    if (tokens != null && tokens < 0) throw new IllegalArgumentException("Negative observed usage");
    return goals.atomic(() -> {
      var saved = get(receipt);
      if (!saved.status().equals("COMMITTED")) throw unavailable();
      Long previous = saved.usage().tokens();
      if (previous != null && tokens != null && !previous.equals(tokens))
        throw new IllegalStateException("Observed usage differs from the stored report");
      if (!saved.usage().reported() || (previous == null && tokens != null)) {
        int updated =
            goals
                .jdbc()
                .sql(
                    """
                    UPDATE goal_delegation_reservations SET reported=1, observed_tokens=?
                    WHERE id=? AND state='COMMITTED' AND observed_tokens IS NULL
                    """)
                .param(1, tokens, java.sql.Types.BIGINT)
                .param(2, receipt.binding().key())
                .update();
        if (updated != 1) throw unavailable();
      }
      return get(receipt).usage();
    });
  }

  private void requireActiveObserved(GoalRepository.Claim claim, String run) {
    if (!goals.active(claim, run)
        || goals.get(claim.goal().projectId(), claim.goal().id()).maxTotalTokens() > 0)
      throw unavailable();
  }

  void requireCommitted(Receipt receipt) {
    if (!get(receipt).status().equals("COMMITTED")) throw unavailable();
  }

  private Reservation get(Receipt receipt) {
    return find(receipt).orElseThrow(GoalDelegationReservations::unavailable);
  }

  private Optional<Reservation> find(Receipt receipt) {
    return goals
        .jdbc()
        .sql(
            """
            SELECT * FROM goal_delegation_reservations
            WHERE id=? AND project=? AND goal=? AND run=? AND attempt=? AND ordinal=? AND digest=?
            """)
        .params(
            receipt.binding().key(),
            receipt.project(),
            receipt.goal(),
            receipt.run(),
            receipt.binding().attemptId(),
            receipt.binding().ordinal(),
            receipt.binding().planDigest())
        .query((row, index) ->
            new Reservation(
                new OwnedReceipt(
                    row.getString("project"),
                    row.getString("goal"),
                    row.getString("run"),
                    new Binding(
                        row.getString("id"),
                        row.getString("attempt"),
                        row.getInt("ordinal"),
                        row.getString("digest"))),
                row.getString("state"),
                new Usage(row.getBoolean("reported"), observedTokens(row))))
        .optional();
  }

  private static Long observedTokens(java.sql.ResultSet row) throws java.sql.SQLException {
    long value = row.getLong("observed_tokens");
    return row.wasNull() ? null : value;
  }

  private static OwnedReceipt identity(GoalRepository.Claim claim, String run, Binding binding) {
    return new OwnedReceipt(claim.goal().projectId(), claim.goal().id(), run, binding);
  }

  private static void requireIdentity(GoalRepository.Claim claim, String run, Receipt receipt) {
    if (!Objects.equals(identity(claim, run, receipt.binding()), receipt)) throw unavailable();
  }

  private static IllegalStateException unavailable() {
    return new IllegalStateException(
        "Delegated Goal reservation is not available for this run and plan");
  }
}
