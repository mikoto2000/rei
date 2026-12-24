package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.GrantBook.count;
import static dev.mikoto2000.rei.storage.GrantBook.text;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;

/** Run under the same writer as the reservation intent or the first claim. */
final class GrantReservations {
  private GrantReservations() {}

  private static void available(boolean condition) {
    if (!condition) throw new DelegationProblem(Code.PROFILE_DENIED);
  }

  static void reserve(StorageDatabase storage, Connection c, String attempt)
      throws SQLException, IOException {
    String scope = text(c, "SELECT exposure_scope FROM delegation_attempts WHERE id=?", attempt);
    if (scope == null) throw new DelegationProblem(Code.CONFLICT);
    enforce(storage, c, scope, attempt, false);
    if (HostDisclosure.dedicated(c, scope)) {
      available(
          count(
                  c,
                  "SELECT count(*) FROM delegation_attempts WHERE id=? AND (plan_ref LIKE 'app-v1:source:%' OR plan_ref LIKE 'copilot-v1:source:%')",
                  attempt)
              == 1);
      HostReceipts.requireScope(storage, c, scope);
      HostDisclosure.capacity(c, scope, false);
      available(
          count(
                  c,
                  "SELECT count(*) FROM delegation_attempts a JOIN delegation_shell_activations s ON a.id=s.attempt WHERE a.id<>? AND a.exposure_scope=? AND (s.reserved=2 OR (s.reserved=1 AND a.state IN ('PREPARED','READY','ACTIVE')))",
                  attempt,
                  scope)
              == 0);
    }
    // One pending dispatch already owns the possible exposure, even before its first
    // Operation exists. Do not charge another DAG sibling in this interval.
    if (count(
            c,
            "SELECT count(*) FROM delegation_parent_admissions WHERE attempt=? AND path IN ('dag','scheduler','dot')",
            attempt)
        > 0) {
      available(
          count(
                  c,
                  """
                  SELECT count(*) FROM delegation_attempts a
                  JOIN delegation_shell_activations s ON s.attempt=a.id
                  WHERE a.exposure_scope=? AND a.id<>? AND
                    (s.reserved=2 OR (s.reserved=1 AND a.state IN ('PREPARED','READY','ACTIVE')))
                  """,
                  scope,
                  attempt)
              == 0);
    }
  }

  static void enforce(
      StorageDatabase storage, Connection c, String scope, String attempt, boolean claim)
      throws SQLException, IOException {
    GrantSchema.ready(c, scope);
    GrantBook.verify(storage, c, scope);
    long ceiling = GrantBook.limit(c, scope);
    boolean spent =
        count(c, "SELECT count(*) FROM delegation_operations WHERE attempt_id=?", attempt) > 0;
    String lineage = text(c, "SELECT lineage FROM delegation_grant_uses WHERE attempt=?", attempt);
    if (ceiling > 0) {
      ceiling = Math.min(ceiling, GrantPolicy.require(storage, c, scope).maximum());
      // Include every route and every historical attempt. Never sum the same receipt twice.
      long other =
          count(
              c,
              """
              SELECT count(*) FROM delegation_attempts a LEFT JOIN delegation_shell_activations s ON s.attempt=a.id
              WHERE a.exposure_scope=? AND a.id<>? AND (
                EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id)
                OR s.reserved=2 OR (s.reserved=1 AND a.state IN ('PREPARED','READY','ACTIVE')))
              """,
              scope,
              attempt);
      available(other < ceiling);
      if (claim)
        GrantBook.check(
            count(
                    c,
                    """
                    SELECT count(*) FROM delegation_attempts a JOIN delegation_shell_activations s ON s.attempt=a.id
                    WHERE a.id=? AND s.reserved=1 AND (a.approval IS NOT NULL OR a.grant_lineage=?)
                    """,
                    attempt,
                    lineage)
                == 1);
      if (!claim) {
        // Only the independent U3 path may present a predecessor. Its exact authorization
        // and exposure credit are still checked by the claim transaction.
        available(
            count(
                    c,
                    """
                    SELECT count(*) FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                    WHERE a.exposure_scope=? AND o.state='POSSIBLE'
                    AND NOT EXISTS(SELECT 1 FROM delegation_shell_activations s WHERE s.attempt=? AND s.predecessor=a.id)
                    """,
                    scope,
                    attempt)
                == 0);
      }
    }
    if (lineage == null || spent) return;
    String activation =
        text(c, "SELECT activation FROM delegation_grant_uses WHERE attempt=?", attempt);
    GrantBook.pinned(c, attempt, lineage, activation);
    try (var st =
            SqliteDelegationLedger.statement(
                c,
                """
                WITH charged AS (
                  SELECT attempt_id id,activation FROM delegation_grant_debits WHERE lineage=?
                  UNION
                  SELECT u.attempt,u.activation FROM delegation_grant_uses u JOIN delegation_attempts a ON a.id=u.attempt
                  JOIN delegation_shell_activations s ON s.attempt=u.attempt WHERE u.lineage=? AND u.attempt<>?
                    AND (s.reserved=2 OR (s.reserved=1 AND a.state IN ('PREPARED','READY','ACTIVE')))
                )
                SELECT lifetime>(SELECT count(*) FROM charged),per_activation>(SELECT count(*) FROM charged WHERE activation=?)
                FROM delegation_grants WHERE lineage=? AND revoked=0
                """,
                lineage,
                lineage,
                attempt,
                activation,
                lineage);
        var row = st.executeQuery()) {
      available(row.next() && row.getBoolean(1) && row.getBoolean(2));
    }
  }
}
