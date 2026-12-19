package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.update;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Purpose review and immutable decisions. Balances always come from the operation ledger. */
public final class GrantBook {
  private final StorageDatabase db;

  public GrantBook(StorageDatabase db) {
    this.db = db;
  }

  public record Candidate(
      Scope owner, String scope, String name, String revision, String content, int lifetime) {}

  public record Selection(
      String lineage, String purpose, String receipt, long revision, String digest) {}

  static void check(boolean valid) {
    if (!valid) throw new DelegationProblem(Code.CONFLICT);
  }

  static List<Map<String, Object>> rows(Connection c, String query, Object... args)
      throws SQLException {
    var values = new ArrayList<Map<String, Object>>();
    try (var st = statement(c, query, args);
        var r = st.executeQuery()) {
      var meta = r.getMetaData();
      while (r.next()) {
        var entry = new LinkedHashMap<String, Object>();
        for (int i = 1; i <= meta.getColumnCount(); i++)
          entry.put(meta.getColumnLabel(i), r.getObject(i));
        values.add(entry);
      }
    }
    return values;
  }

  static long count(Connection c, String query, Object... args) throws SQLException {
    try (var st = statement(c, query, args);
        var r = st.executeQuery()) {
      return r.next() ? r.getLong(1) : 0;
    }
  }

  static String text(Connection c, String query, Object... args) throws SQLException {
    try (var st = statement(c, query, args);
        var r = st.executeQuery()) {
      return r.next() ? r.getString(1) : null;
    }
  }

  static long limit(Connection c, String scope) throws SQLException {
    return count(c, "SELECT ceiling FROM delegation_grant_books WHERE scope=?", scope);
  }

  private static String hash(String... values) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(
                      String.join("\u0000", values)
                          .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static String fingerprint(Candidate v) {
    return hash(
        v.owner().project(),
        v.owner().session(),
        v.owner().principal(),
        v.scope(),
        v.name(),
        v.revision(),
        v.content());
  }

  private static long serial(Connection c, String scope) throws SQLException {
    return count(c, "SELECT serial FROM delegation_grant_books WHERE scope=?", scope);
  }

  public boolean matches(Candidate v, String lineage) {
    return db.read(c ->
        count(
                c,
                "SELECT count(*) FROM delegation_grant_authorities h JOIN delegation_grant_reviews r ON r.receipt=h.review WHERE h.lineage=? AND r.fingerprint=?",
                lineage,
                fingerprint(v))
            == 1);
  }

  public boolean unassigned(String project, String name) {
    return db.read(c ->
        count(
                c,
                "SELECT count(*) FROM delegation_grant_aliases WHERE project=? AND name=?",
                project,
                name)
            == 0);
  }

  public boolean managed(String scope) {
    return db.read(c -> limit(c, scope) > 0);
  }

  /** Host only. Call through the same authority change fence as revocation. */
  public void publishPolicy(String scope, long revision, int maximum, Instant now) {
    GrantPolicy.publish(db, scope, revision, maximum, now);
  }

  public Map<String, Object> compare(Candidate v) {
    return db.read(c -> {
      Map<String, Object> view =
          new LinkedHashMap<>(
              Map.of(
                  "serial",
                  serial(c, v.scope()),
                  "candidate",
                  v.content(),
                  "prior",
                  comparison(c, v.scope()),
                  "ceiling",
                  limit(c, v.scope())));
      GrantPolicy.describe(db, c, v.scope(), view);
      return view;
    });
  }

  private static Map<String, Object> comparison(Connection c, String scope) throws SQLException {
    return Map.of(
        "authorities",
        rows(
            c,
            """
            SELECT h.*,a.name,(SELECT count(*) FROM delegation_grant_debits d WHERE d.lineage=h.lineage) consumed
            FROM delegation_grant_authorities h LEFT JOIN delegation_grant_aliases a USING(lineage)
            WHERE h.scope IN (?,'*') ORDER BY h.lineage,a.name
            """,
            scope),
        "history",
        rows(
            c,
            """
            SELECT e.serial,e.action,e.actor,e.at_ms,e.reason,e.receipt,e.lineage,r.candidate,v.revision,v.decision
            FROM delegation_grant_history e LEFT JOIN delegation_grant_reviews r USING(receipt)
            LEFT JOIN delegation_grant_versions v ON v.review=e.receipt WHERE e.scope=? ORDER BY e.serial
            """,
            scope),
        "shared",
        shared(c, scope));
  }

  static Map<String, Object> shared(Connection c, String scope) throws SQLException {
    return rows(
            c,
            """
            SELECT count(DISTINCT a.id) spent,count(o.id) operations,
              count(*) FILTER (WHERE o.state='POSSIBLE') possible,
              count(*) FILTER (WHERE o.observed_tokens IS NULL) unknownUsage,
              sum(o.observed_tokens) observedTokens,
              (SELECT count(*) FROM delegation_shell_activations s JOIN delegation_attempts t ON s.attempt=t.id
                WHERE t.exposure_scope=? AND (s.reserved=2 OR (s.reserved=1 AND t.state IN ('PREPARED','READY','ACTIVE')))
                AND NOT EXISTS(SELECT 1 FROM delegation_operations x WHERE x.attempt_id=t.id)) reserved
            FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id WHERE a.exposure_scope=?
            """,
            scope,
            scope)
        .getFirst();
  }

  static void seal(StorageDatabase db, Connection c, String scope)
      throws IOException, SQLException {
    new PlanRouteWitness(db.planWitnessDirectory(), scope).seal(c, scope, serial(c, scope));
  }

  // Inconsistency closes issuance. Revocation and late evidence must not bless the damaged tip.
  static boolean intact(StorageDatabase db, Connection c, String scope) throws SQLException {
    try {
      new PlanRouteWitness(db.planWitnessDirectory(), scope)
          .verifyGrants(c, scope, serial(c, scope));
      return true;
    } catch (IOException | DelegationProblem damaged) {
      return false;
    }
  }

  // Closing issuance and retaining external evidence must still work during witness failure.
  // A missing seal leaves an unmatched serial. No future issue may fill that gap.
  private static void safetySeal(StorageDatabase db, Connection c, String scope)
      throws SQLException {
    try {
      seal(db, c, scope);
    } catch (IOException | DelegationProblem unavailable) {
      // Leave the independent journal untouched. The next verification fails closed.
    }
  }

  static void safetyEvent(
      StorageDatabase db,
      Connection c,
      String scope,
      String lineage,
      String action,
      String reason,
      Instant now,
      String evidence)
      throws SQLException, IOException {
    stage(c, scope, lineage, action, "writer", reason, now, evidence);
    safetySeal(db, c, scope);
  }

  static void append(
      StorageDatabase db,
      Connection c,
      String scope,
      String lineage,
      String action,
      String actor,
      String reason,
      Instant now,
      String evidence)
      throws SQLException, IOException {
    stage(c, scope, lineage, action, actor, reason, now, evidence);
    seal(db, c, scope);
  }

  static String stage(
      Connection c,
      String scope,
      String lineage,
      String action,
      String actor,
      String reason,
      Instant now,
      String evidence)
      throws SQLException, IOException {
    long prior = serial(c, scope);
    var id = UUID.randomUUID().toString();
    check(
        update(
                c,
                "UPDATE delegation_grant_books SET serial=serial+1 WHERE scope=? AND serial=?",
                scope,
                prior)
            == 1);
    update(
        c,
        "INSERT INTO delegation_grant_history VALUES(?,?,?,?,?,?,?,?,?)",
        scope,
        prior + 1,
        id,
        lineage,
        action,
        actor,
        reason,
        now.toEpochMilli(),
        evidence);
    return id;
  }

  public Map<String, Object> review(
      Candidate v,
      String kind,
      String purpose,
      long expectedSerial,
      long expectedRevision,
      String manager,
      String reason,
      int ceiling,
      Instant now) {
    if (!List.of("independent", "continue", "unresolved").contains(kind))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    if (reason == null
        || reason.isBlank()
        || reason.length() > 256
        || manager == null
        || manager.isBlank()
        || !v.scope().matches("plan-[0-9a-f]{64}")
        || ceiling <= 0) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    return db.transaction(c -> {
      GrantWriter.require(db, c);
      GrantSchema.ready(c, v.scope());
      verify(db, c, v.scope());
      check(serial(c, v.scope()) == expectedSerial);
      check(v.lifetime() <= ceiling);
      var policy = GrantPolicy.require(db, c, v.scope());
      var evidence =
          StorageDatabase.JSON.writeValueAsString(
              Map.of(
                  "prior",
                  comparison(c, v.scope()),
                  "executionRevision",
                  policy.revision(),
                  "executionLimit",
                  policy.maximum()));
      update(
          c,
          "INSERT INTO delegation_grant_books(scope,ceiling) VALUES(?,?) ON CONFLICT DO NOTHING",
          v.scope(),
          ceiling);
      check(limit(c, v.scope()) == ceiling || limit(c, v.scope()) == 0);
      if (limit(c, v.scope()) == 0) {
        check("continue".equals(kind));
        update(c, "UPDATE delegation_grant_books SET ceiling=? WHERE scope=?", ceiling, v.scope());
      }
      boolean renewal = purpose != null;
      check(kind.equals("unresolved") || renewal == kind.equals("continue"));
      String lineage =
          renewal
              ? text(c, "SELECT lineage FROM delegation_grant_authorities WHERE purpose=?", purpose)
              : "purpose-line-" + UUID.randomUUID();
      check(lineage != null);
      if (!kind.equals("unresolved")) check(!overlaps(c, v, lineage));
      String receipt =
          record(
              c,
              v,
              lineage,
              renewal ? purpose : UUID.randomUUID().toString(),
              expectedRevision,
              kind,
              manager,
              reason,
              now,
              evidence);
      return Map.of(
          "receipt",
          receipt,
          "state",
          kind.equals("unresolved") ? "HELD" : "REVIEWED",
          "serial",
          expectedSerial + 1,
          "purpose",
          text(c, "SELECT purpose FROM delegation_grant_authorities WHERE lineage=?", lineage),
          "lineage",
          lineage);
    });
  }

  // An exact purpose collision is a veto, never proof of business identity. Include tombstones.
  private static boolean overlaps(Connection c, Candidate v, String lineage) throws SQLException {
    return count(
            c,
            """
            SELECT count(*) FROM delegation_grant_history e JOIN delegation_grant_reviews r USING(receipt),
              json_each(r.candidate,'$.purposes') original,json_each(?,'$.purposes') proposed
            WHERE e.scope=? AND e.lineage<>? AND original.value=proposed.value
            """,
            v.content(),
            v.scope(),
            lineage)
        > 0;
  }

  private String record(
      Connection c,
      Candidate v,
      String lineage,
      String purpose,
      long revision,
      String kind,
      String actor,
      String reason,
      Instant now,
      String evidence)
      throws SQLException, IOException {
    var o = v.owner();
    check(
        count(
                c,
                "SELECT count(*) FROM delegation_grant_aliases WHERE project=? AND session=? AND principal=? AND name=? AND lineage<>?",
                o.project(),
                o.session(),
                o.principal(),
                v.name(),
                lineage)
            == 0);
    update(
        c,
        "INSERT INTO delegation_grant_authorities(lineage,purpose,scope,project,session,principal,state) VALUES(?,?,?,?,?,?,'PENDING') ON CONFLICT(lineage) DO NOTHING",
        lineage,
        purpose,
        v.scope(),
        o.project(),
        o.session(),
        o.principal());
    check(
        count(
                c,
                "SELECT count(*) FROM delegation_grant_authorities WHERE lineage=? AND purpose=? AND scope=? AND project=? AND session=? AND principal=? AND revision=? AND state<>'LEGACY_UNRESOLVED'",
                lineage,
                purpose,
                v.scope(),
                o.project(),
                o.session(),
                o.principal(),
                revision)
            == 1);
    String receipt = stage(c, v.scope(), lineage, kind, actor, reason, now, evidence);
    check(
        update(
                c,
                """
                UPDATE delegation_grant_authorities SET review=?,state=? WHERE lineage=? AND purpose=? AND scope=?
                AND project=? AND session=? AND principal=? AND revision=? AND state<>'LEGACY_UNRESOLVED'
                """,
                receipt,
                kind.equals("unresolved") ? "HELD" : "PENDING",
                lineage,
                purpose,
                v.scope(),
                o.project(),
                o.session(),
                o.principal(),
                revision)
            == 1);
    update(
        c,
        "INSERT INTO delegation_grant_aliases VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING",
        o.project(),
        o.session(),
        o.principal(),
        v.name(),
        lineage);
    update(
        c,
        "INSERT INTO delegation_grant_reviews VALUES(?,?,?,?)",
        receipt,
        v.content(),
        revision,
        fingerprint(v));
    // Changing the selected authority also closes plans pinned before their first reservation.
    retirePinned(c, lineage);
    if ("unresolved".equals(kind)) {
      for (var row :
          rows(
              c,
              "SELECT lineage FROM delegation_grant_authorities WHERE scope=? AND state='ACTIVE'",
              v.scope())) {
        var other = (String) row.get("lineage");
        if (conflict(c, other)) retirePinned(c, other);
      }
    }
    seal(db, c, v.scope());
    return receipt;
  }

  static void verify(StorageDatabase db, Connection c, String scope)
      throws IOException, SQLException {
    if (limit(c, scope) > 0) GrantWriter.require(db, c);
    if (scope.matches("plan-[0-9a-f]{64}"))
      new PlanRouteWitness(db.planWitnessDirectory(), scope)
          .verifyGrants(c, scope, serial(c, scope));
  }

  public Selection select(
      Candidate v, String single, String receipt, boolean create, String boot, Instant now) {
    return db.transaction(c -> {
      GrantSchema.ready(c, v.scope());
      verify(db, c, v.scope());
      boolean multi = limit(c, v.scope()) > 0;
      var o = v.owner();
      String lineage =
          multi
              ? text(
                  c,
                  "SELECT lineage FROM delegation_grant_aliases WHERE project=? AND session=? AND principal=? AND name=?",
                  o.project(),
                  o.session(),
                  o.principal(),
                  v.name())
              : single;
      if (lineage == null || multi && create && receipt == null)
        throw new DelegationProblem(Code.APPROVAL_REQUIRED);
      var purpose =
          text(
              c,
              "SELECT purpose FROM delegation_grant_authorities WHERE lineage=? AND project=? AND session=? AND principal=? AND scope=?",
              lineage,
              o.project(),
              o.session(),
              o.principal(),
              v.scope());
      var rev =
          count(c, "SELECT revision FROM delegation_grant_authorities WHERE lineage=?", lineage);
      var current =
          text(
              c,
              """
              SELECT h.review FROM delegation_grant_authorities h JOIN delegation_grant_reviews r ON r.receipt=h.review
              LEFT JOIN delegation_grant_applications a ON a.review=r.receipt
              WHERE h.lineage=? AND r.fingerprint=? AND (a.boot=? OR a.boot IS NULL)
              AND (h.state='ACTIVE' OR (h.state='PENDING' AND ?=1))
              """,
              lineage,
              fingerprint(v),
              boot,
              create ? 1 : 0);
      if (multi) {
        GrantPolicy.require(db, c, v.scope());
        if (!create && current == null) throw new DelegationProblem(Code.APPROVAL_REQUIRED);
        check(
            purpose != null
                && current != null
                && (!create || current.equals(receipt))
                && !overlaps(c, v, lineage));
      } else {
        check(receipt == null);
        if (current == null || purpose == null) {
          if (!create) throw new DelegationProblem(Code.APPROVAL_REQUIRED);
          if (purpose == null) {
            if (text(c, "SELECT purpose FROM delegation_grant_authorities WHERE lineage=?", lineage)
                != null) throw new IllegalStateException("Grant revision differs");
            purpose = UUID.randomUUID().toString();
          }
          update(
              c,
              "INSERT INTO delegation_grant_books(scope,ceiling) VALUES(?,0) ON CONFLICT DO NOTHING",
              v.scope());
          current =
              record(
                  c,
                  v,
                  lineage,
                  purpose,
                  rev,
                  "single",
                  o.principal(),
                  "one scope lineage",
                  now,
                  "{}");
        }
      }
      return new Selection(
          lineage, purpose, current, rev, hash(lineage, purpose, current, fingerprint(v), boot));
    });
  }

  static void application(
      Connection c, SqliteDelegationLedger.GrantRequest request, String boot, Selection selected)
      throws SQLException {
    check(
        request.lineage().equals(selected.lineage()) && request.digest().equals(selected.digest()));
    check(
        count(
                c,
                "SELECT count(*) FROM delegation_grant_authorities WHERE lineage=? AND review=? AND state IN ('ACTIVE','PENDING')",
                request.lineage(),
                selected.receipt())
            == 1);
    update(
        c,
        "INSERT INTO delegation_grant_applications VALUES(?,?,?,?) ON CONFLICT(review) DO NOTHING",
        selected.receipt(),
        request.run(),
        boot,
        request.digest());
    check(
        count(
                c,
                "SELECT count(*) FROM delegation_grant_applications WHERE review=? AND run=? AND boot=? AND digest=?",
                selected.receipt(),
                request.run(),
                boot,
                request.digest())
            == 1);
  }

  static void confirm(
      StorageDatabase db,
      Connection c,
      SqliteDelegationLedger.StandingGrant g,
      String run,
      Instant now)
      throws SQLException, IOException {
    var scope =
        text(
            c,
            """
            SELECT h.scope FROM delegation_grant_authorities h JOIN delegation_grant_applications a USING(review)
            JOIN delegation_grant_requests q ON q.lineage=h.lineage AND q.run=a.run AND q.digest=a.digest AND q.boot=a.boot
            JOIN delegation_grant_reviews r ON r.receipt=a.review AND r.expected=h.revision
            WHERE h.lineage=? AND a.digest=? AND a.run=? AND h.state='PENDING'
            """,
            g.lineage(),
            g.bindingDigest(),
            run);
    check(scope != null && now.isBefore(g.expires()));
    if (limit(c, scope) > 0) GrantPolicy.require(db, c, scope);
    check(limit(c, scope) == 0 || g.lifetime() <= limit(c, scope));
    check(
        update(
                c,
                """
                INSERT INTO delegation_grant_versions SELECT lineage,revision+1,review,?,?,?,?,?
                  FROM delegation_grant_authorities WHERE lineage=? AND state='PENDING'
                """,
                g.decision(),
                g.bindingDigest(),
                g.perActivation(),
                g.lifetime(),
                g.expires().toEpochMilli(),
                g.lineage())
            == 1);
    check(
        update(
                c,
                "UPDATE delegation_grant_authorities SET revision=revision+1,state='ACTIVE' WHERE lineage=? AND state='PENDING'",
                g.lineage())
            == 1);
    append(
        db, c, scope, g.lineage(), "approve", "local-shell", g.decision(), now, g.bindingDigest());
  }

  static void revoke(StorageDatabase db, Connection c, String lineage, Instant now)
      throws IOException, SQLException {
    String scope =
        text(
            c,
            "SELECT scope FROM delegation_grant_authorities WHERE lineage=? AND state NOT IN ('LEGACY_UNRESOLVED','REVOKED')",
            lineage);
    if (scope == null) return;
    boolean valid = intact(db, c, scope);
    update(c, "UPDATE delegation_grant_authorities SET state='REVOKED' WHERE lineage=?", lineage);
    update(c, "UPDATE delegation_grants SET revoked=1 WHERE lineage=?", lineage);
    retirePinned(c, lineage);
    stage(c, scope, lineage, "revoke", "local-shell", "owner cancellation", now, "{}");
    if (valid) safetySeal(db, c, scope);
  }

  static void retirePinned(Connection c, String lineage) throws SQLException {
    update(
        c,
        """
        UPDATE delegation_attempts AS a SET epoch=epoch+1,worker=NULL,lease_until=NULL,
          state=CASE WHEN EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id AND o.state='POSSIBLE') THEN 'UNKNOWN' ELSE 'STOPPED' END
        WHERE (grant_lineage=? OR id IN (SELECT attempt FROM delegation_grant_uses WHERE lineage=?))
          AND state IN ('PREPARED','READY','ACTIVE')
        """,
        lineage,
        lineage);
  }

  private static boolean conflict(Connection c, String lineage) throws SQLException {
    return count(
            c,
            """
            SELECT count(*) FROM delegation_grant_authorities a
            JOIN delegation_grant_reviews selected ON selected.receipt=a.review
            JOIN delegation_grant_history other ON a.scope=other.scope AND a.lineage<>other.lineage
            JOIN delegation_grant_reviews previous ON previous.receipt=other.receipt,
            json_each(selected.candidate,'$.purposes') x,json_each(previous.candidate,'$.purposes') y
            WHERE a.lineage=? AND x.value=y.value
            """,
            lineage)
        > 0;
  }

  static boolean active(Connection c, String lineage) throws SQLException {
    if (conflict(c, lineage)) return false;
    return count(
            c,
            """
            SELECT count(*) FROM delegation_grant_authorities h WHERE h.lineage=? AND
              (h.state<>'ACTIVE' OR NOT EXISTS(SELECT 1 FROM delegation_grant_versions v JOIN delegation_grants g USING(lineage,decision)
                WHERE v.lineage=h.lineage AND v.revision=h.revision AND v.review=h.review AND v.digest=g.binding_digest
                AND v.lifetime=g.lifetime AND v.per_activation=g.per_activation AND v.expires=g.expires))
            """,
            lineage)
        == 0;
  }

  public void pin(String attempt, String lineage, String decision, String activation) {
    db.transaction(c -> {
      check(
          update(
                  c,
                  """
                  INSERT INTO delegation_grant_uses SELECT t.id,h.lineage,h.revision,?
                  FROM delegation_grant_authorities h JOIN delegation_grant_versions v USING(lineage,revision)
                  JOIN delegation_attempts t ON t.exposure_scope=h.scope AND t.project=h.project AND t.session=h.session AND t.principal=h.principal
                  WHERE t.id=? AND h.lineage=? AND h.state='ACTIVE' AND v.decision=? AND t.state='PREPARED'
                  ON CONFLICT DO NOTHING
                  """,
                  activation,
                  attempt,
                  lineage,
                  decision)
              == 1);
      return null;
    });
  }

  static void pinned(Connection c, String attempt, String lineage, String activation)
      throws SQLException {
    if (text(c, "SELECT state FROM delegation_grant_authorities WHERE lineage=?", lineage) == null)
      return;
    check(
        active(c, lineage)
            && count(
                    c,
                    """
                    SELECT count(*) FROM delegation_grant_uses u JOIN delegation_grant_authorities h USING(lineage,revision)
                    WHERE u.attempt=? AND u.lineage=? AND u.activation=? AND h.state='ACTIVE'
                    """,
                    attempt,
                    lineage,
                    activation)
                == 1);
  }

  public Map<String, Object> changeLimit(
      Candidate v,
      long expected,
      int value,
      int maximum,
      String actor,
      String reason,
      Instant now) {
    if (value < 1 || value > maximum || reason == null || reason.isBlank() || reason.length() > 256)
      throw new DelegationProblem(Code.PROFILE_DENIED);
    return db.transaction(c -> {
      verify(db, c, v.scope());
      GrantPolicy.require(db, c, v.scope());
      check(
          update(
                  c,
                  "UPDATE delegation_grant_books SET ceiling=? WHERE scope=? AND serial=? AND ceiling>0",
                  value,
                  v.scope(),
                  expected)
              == 1);
      append(db, c, v.scope(), null, "limit", actor, reason, now, Integer.toString(value));
      return Map.of("ceiling", value, "serial", expected + 1);
    });
  }

  public String cancellable(Scope owner, String name, String config, Long revision) {
    return db.read(c -> {
      String lineage =
          text(
              c,
              """
              SELECT h.lineage FROM delegation_grant_authorities h JOIN delegation_grant_requests r USING(lineage)
              WHERE h.project=? AND h.session=? AND h.principal=? AND r.name=?
                AND (? IS NULL OR r.revision=?)
                AND (NOT EXISTS(SELECT 1 FROM delegation_grant_books b WHERE b.scope=h.scope AND b.ceiling>0)
                     OR (? IS NOT NULL AND h.revision=?))
              """,
              owner.project(),
              owner.session(),
              owner.principal(),
              name,
              config,
              config,
              config,
              revision);
      check(lineage != null);
      return lineage;
    });
  }

  public List<Map<String, Object>> list(Scope owner, String activation, Instant now) {
    return db.read(c -> {
      var records =
          rows(
              c,
              """
              SELECT h.purpose,h.lineage,h.scope,h.state,h.revision,h.review,
                coalesce(q.name,(SELECT name FROM delegation_grant_aliases x WHERE x.lineage=h.lineage ORDER BY rowid DESC LIMIT 1)) AS grantName,
                q.revision AS config
              FROM delegation_grant_authorities h LEFT JOIN delegation_grant_requests q USING(lineage)
              WHERE h.project=? AND h.session=? AND h.principal=? ORDER BY h.rowid
              """,
              owner.project(),
              owner.session(),
              owner.principal());
      for (var entry : records) {
        String scope = (String) entry.remove("scope");
        String lineage = (String) entry.get("lineage");
        String name = (String) entry.remove("grantName");
        entry.put("grant", name);
        entry.put("overlap", conflict(c, lineage));
        entry.put("currentApproval", active(c, lineage));
        entry.put(
            "aliases",
            rows(c, "SELECT name FROM delegation_grant_aliases WHERE lineage=?", lineage));
        var status = new SqliteDelegationLedger(db).grantStatus(lineage, now);
        entry.put("record", status);
        long used =
            count(
                c,
                "SELECT count(*) FROM delegation_grant_debits WHERE lineage=? AND activation=?",
                lineage,
                activation);
        if (activation != null) {
          entry.put("activationConsumed", used);
          entry.put(
              "activationRemaining",
              Math.max(0, (int) status.getOrDefault("perActivation", 0) - used));
        }
        entry.put(
            "lifetimeRemaining",
            Math.max(
                0,
                (int) status.getOrDefault("lifetime", 0)
                    - (int) status.getOrDefault("consumed", 0)));
        long ceiling = limit(c, scope);
        entry.put("mode", ceiling == 0 ? "single" : "multi");
        entry.put("ceiling", ceiling);
        GrantPolicy.describe(db, c, scope, entry);
        boolean legacy = "LEGACY_UNRESOLVED".equals(entry.get("state"));
        if (legacy) {
          entry.put("mode", "held");
          entry.put("holdReason", "LEGACY_IDENTITY_OR_APPROVAL_UNVERIFIED");
          entry.put("holdScope", "*".equals(scope) ? "ALL_PLAN" : "BILLING_SCOPE");
          entry.put("releaseAvailable", false);
          entry.remove("lifetimeRemaining");
          entry.remove("activationRemaining");
        }
        entry.put(
            "shared", "*".equals(scope) ? Map.of("status", "UNATTRIBUTED") : shared(c, scope));
        entry.put("recovery", legacy ? "offline reconciliation" : "compare / review / revoke");
      }
      return records;
    });
  }
}
