package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;

/** Canonical, scoped grant evidence. No plan text or credential leaves SQLite. */
final class GrantProof {
  private GrantProof() {}

  static final String HISTORY =
      """
      SELECT e.serial,e.scope,e.receipt,e.lineage,e.action,e.actor,e.reason,e.at_ms,e.evidence,
        r.candidate,r.expected,r.fingerprint
      FROM delegation_grant_history e LEFT JOIN delegation_grant_reviews r USING(receipt)
      WHERE e.scope=?
      """;

  // The tip binds the current projection. Older links bind their own historical digest.
  static String projection(Connection c, String scope) throws SQLException {
    var digest = sha();
    add(digest, "grant-projection-v2");
    rows(
        digest,
        statement(
            c, "SELECT scope,serial,ceiling FROM delegation_grant_books WHERE scope=?", scope));
    rows(
        digest,
        statement(
            c,
            """
            SELECT h.*,g.* FROM delegation_grant_authorities h LEFT JOIN delegation_grants g USING(lineage)
            WHERE h.scope=? ORDER BY h.lineage
            """,
            scope));
    rows(
        digest,
        statement(
            c,
            """
            SELECT a.* FROM delegation_grant_aliases a JOIN delegation_grant_authorities h USING(lineage)
            WHERE h.scope=? ORDER BY a.lineage,a.name
            """,
            scope));
    rows(
        digest,
        statement(
            c,
            """
            SELECT v.*,p.*,d.* FROM delegation_grant_versions v JOIN delegation_grant_authorities h USING(lineage)
            LEFT JOIN delegation_grant_applications p ON p.review=v.review
            LEFT JOIN delegation_decisions d ON d.decision=v.decision
            WHERE h.scope=? ORDER BY v.lineage,v.revision
            """,
            scope));
    // Only multi journals every reservation and claim. Bind both old and new charged attempts.
    if (GrantBook.limit(c, scope) > 0) {
      rows(
          digest,
          statement(
              c,
              """
              SELECT e.max_active,e.denied,d.lane,v.registration,v.billing_route,v.installation
              FROM delegation_exposure e LEFT JOIN delegation_dispatch_routes d USING(scope)
              LEFT JOIN delegation_verified_plan_routes v USING(scope) WHERE e.scope=?
              """,
              scope));
      rows(
          digest,
          statement(
              c,
              """
              SELECT t.id,t.project,t.session,t.principal,t.digest,t.binding_digest,t.exposure_scope,s.*,u.*,
                CASE WHEN t.state IN ('STOPPED','UNKNOWN','COMPLETE') THEN t.state ELSE 'OPEN' END
              FROM delegation_attempts t LEFT JOIN delegation_shell_activations s ON s.attempt=t.id
              LEFT JOIN delegation_grant_uses u ON u.attempt=t.id
              WHERE t.exposure_scope=? AND (s.reserved<>0 OR EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=t.id))
              ORDER BY t.id
              """,
              scope));
      rows(
          digest,
          statement(
              c,
              """
              SELECT d.* FROM delegation_grant_debits d JOIN delegation_attempts a ON a.id=d.attempt_id
              WHERE a.exposure_scope=? ORDER BY d.attempt_id
              """,
              scope));
      rows(
          digest,
          statement(
              c,
              """
              SELECT o.id,o.attempt_id,o.ordinal,o.epoch,o.payload_digest,o.intent_at,o.state,o.result_ref,o.observed_tokens,o.validated_ref,
                a.approval,a.grant_lineage,a.activation,a.approval_consumed
              FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
              WHERE a.exposure_scope=? ORDER BY o.id
              """,
              scope));
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  static String mark(ResultSet row, String previous, String projection) throws SQLException {
    var digest = sha();
    add(digest, "grant-history-v2");
    add(digest, previous);
    add(digest, projection);
    row(digest, row);
    return "v2:" + projection + ":" + HexFormat.of().formatHex(digest.digest());
  }

  private static void rows(MessageDigest digest, java.sql.PreparedStatement query)
      throws SQLException {
    try (query;
        var r = query.executeQuery()) {
      digest.update((byte) 0);
      while (r.next()) row(digest, r);
    }
  }

  private static void row(MessageDigest digest, ResultSet r) throws SQLException {
    digest.update((byte) 1);
    int count = r.getMetaData().getColumnCount();
    for (int i = 1; i <= count; i++) add(digest, r.getString(i));
  }

  private static void add(MessageDigest digest, String value) {
    byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
    digest.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
    if (bytes != null) digest.update(bytes);
  }

  private static MessageDigest sha() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
