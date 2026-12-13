package dev.mikoto2000.rei.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Schema 37. Never infer the granting decision of a past attempt from the current projection. */
final class GrantSchema {
  private GrantSchema() {}

  private static final List<String> TABLES =
      List.of(
          """
          delegation_grant_manifest(
            version INTEGER PRIMARY KEY, contents TEXT NOT NULL
          ) STRICT
          """,
          """
          delegation_grant_books(
            scope TEXT PRIMARY KEY, serial INTEGER NOT NULL DEFAULT 0, ceiling INTEGER NOT NULL CHECK(ceiling>=0)
          ) STRICT
          """,
          """
          delegation_grant_authorities(
            lineage TEXT PRIMARY KEY, purpose TEXT UNIQUE NOT NULL, scope TEXT NOT NULL,
            project TEXT NOT NULL, session TEXT NOT NULL, principal TEXT NOT NULL,
            revision INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL, review TEXT,
            UNIQUE(lineage,scope)
          ) STRICT
          """,
          """
          delegation_grant_aliases(
            project TEXT NOT NULL, session TEXT NOT NULL, principal TEXT NOT NULL, name TEXT NOT NULL,
            lineage TEXT NOT NULL REFERENCES delegation_grant_authorities(lineage),
            PRIMARY KEY(project,session,principal,name)
          ) STRICT
          """,
          """
          delegation_grant_history(
            scope TEXT NOT NULL REFERENCES delegation_grant_books(scope), serial INTEGER NOT NULL,
            receipt TEXT NOT NULL UNIQUE, lineage TEXT REFERENCES delegation_grant_authorities(lineage),
            action TEXT NOT NULL, actor TEXT NOT NULL, reason TEXT NOT NULL, at_ms INTEGER NOT NULL,
            evidence TEXT NOT NULL, PRIMARY KEY(scope,serial)
          ) STRICT
          """,
          """
          delegation_grant_reviews(
            receipt TEXT PRIMARY KEY REFERENCES delegation_grant_history(receipt),
            candidate TEXT NOT NULL CHECK(json_valid(candidate)), expected INTEGER NOT NULL, fingerprint TEXT NOT NULL
          ) STRICT
          """,
          """
          delegation_grant_applications(
            review TEXT PRIMARY KEY REFERENCES delegation_grant_reviews(receipt),
            run TEXT NOT NULL UNIQUE, boot TEXT NOT NULL, digest TEXT NOT NULL UNIQUE
          ) STRICT
          """,
          """
          delegation_grant_versions(
            lineage TEXT NOT NULL REFERENCES delegation_grant_authorities(lineage), revision INTEGER NOT NULL,
            review TEXT NOT NULL UNIQUE REFERENCES delegation_grant_applications(review),
            decision TEXT UNIQUE NOT NULL REFERENCES delegation_decisions(decision), digest TEXT NOT NULL,
            per_activation INTEGER NOT NULL, lifetime INTEGER NOT NULL, expires INTEGER NOT NULL,
            PRIMARY KEY(lineage,revision)
          ) STRICT
          """,
          """
          delegation_grant_uses(
            attempt TEXT PRIMARY KEY REFERENCES delegation_attempts(id), lineage TEXT NOT NULL,
            revision INTEGER NOT NULL, activation TEXT NOT NULL,
            FOREIGN KEY(lineage,revision) REFERENCES delegation_grant_versions(lineage,revision)
          ) STRICT
          """);

  private static final List<String> TRIGGERS = triggers();

  private static List<String> triggers() {
    var ddl = new java.util.ArrayList<String>();
    for (String table : TABLES) {
      String name = table.substring(0, table.indexOf('('));
      for (String verb : List.of("UPDATE", "DELETE")) {
        String event = verb;
        if (verb.equals("UPDATE")) {
          if (name.endsWith("_authorities"))
            event += " OF lineage,purpose,scope,project,session,principal";
          if (name.endsWith("_books")) event += " OF scope";
        }
        ddl.add(
            "lock_"
                + name
                + "_"
                + verb
                + " BEFORE "
                + event
                + " ON "
                + name
                + " BEGIN SELECT RAISE(ABORT,'immutable grant record'); END");
      }
    }
    // An earlier writer cannot supply the operation-specific, independently witnessed intent.
    ddl.add(
        """
        require_grant_intent BEFORE INSERT ON delegation_operations
        WHEN EXISTS(SELECT 1 FROM delegation_attempts a JOIN delegation_grant_books b ON b.scope=a.exposure_scope
          WHERE a.id=NEW.attempt_id AND b.ceiling>0 AND NOT EXISTS(
            SELECT 1 FROM delegation_grant_history e WHERE e.scope=b.scope AND e.action='claim'
            AND e.reason=NEW.id AND e.evidence=a.id AND e.serial=b.serial))
        BEGIN SELECT RAISE(ABORT,'missing managed issue intent'); END
        """
            .strip());
    return List.copyOf(ddl);
  }

  static void migrate(Connection c) throws SQLException {
    try (var st = c.createStatement()) {
      for (String table : TABLES) st.execute("CREATE TABLE IF NOT EXISTS " + table);
      for (String trigger : TRIGGERS) st.execute("CREATE TRIGGER IF NOT EXISTS " + trigger);
      verify(c);
      var before = manifest(c);
      st.executeUpdate(
          """
          INSERT INTO delegation_grant_authorities(lineage,purpose,scope,project,session,principal,state)
          SELECT old.lineage,'legacy-'||hex(randomblob(16)),
            coalesce((SELECT CASE WHEN count(DISTINCT exposure_scope)=1 THEN min(exposure_scope) END
                FROM delegation_attempts a WHERE a.grant_lineage=old.lineage),'*'),
            coalesce(r.project,''),coalesce(r.session,''),coalesce(r.principal,''),'LEGACY_UNRESOLVED'
          FROM (SELECT lineage FROM delegation_grants UNION SELECT lineage FROM delegation_grant_requests
                UNION SELECT target FROM delegation_decisions WHERE kind='GRANT') old
          LEFT JOIN delegation_grant_requests r USING(lineage)
          WHERE NOT EXISTS(SELECT 1 FROM delegation_grant_authorities h WHERE h.lineage=old.lineage)
          """);
      st.executeUpdate(
          """
          INSERT INTO delegation_grant_aliases SELECT r.project,r.session,r.principal,r.name,r.lineage
          FROM delegation_grant_requests r JOIN delegation_grant_authorities h USING(lineage)
          WHERE h.state='LEGACY_UNRESOLVED' ON CONFLICT DO NOTHING
          """);
      if (!before.equals(manifest(c)))
        throw new SQLException("Grant migration changed source evidence");
      SqliteDelegationLedger.update(
          c, "INSERT INTO delegation_grant_manifest VALUES(37,?) ON CONFLICT DO NOTHING", before);
    }
  }

  static String manifest(Connection c) throws SQLException {
    StringBuilder summary = new StringBuilder();
    for (String name :
        List.of(
            "grants",
            "grant_requests",
            "decisions",
            "grant_debits",
            "attempts",
            "operations",
            "exposure",
            "shell_activations",
            "verified_plan_routes",
            "dispatch_routes",
            "protected_attempts",
            "snapshots",
            "preparations",
            "budget_actions",
            "parent_admissions")) {
      var hash = sha();
      long count = 0;
      try (var st = c.createStatement();
          var r = st.executeQuery("SELECT * FROM delegation_" + name + " ORDER BY rowid")) {
        int columns = r.getMetaData().getColumnCount();
        while (r.next()) {
          count++;
          for (int i = 1; i <= columns; i++) {
            var bytes = r.getBytes(i);
            hash.update(
                java.nio.ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
            if (bytes != null) hash.update(bytes);
          }
        }
      }
      summary
          .append(name)
          .append('=')
          .append(count)
          .append('/')
          .append(java.util.HexFormat.of().formatHex(hash.digest()))
          .append('\n');
    }
    return summary.toString();
  }

  private static java.security.MessageDigest sha() {
    try {
      return java.security.MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static void verify(Connection c) throws SQLException {
    verifyDefinitions(c, "CREATE TABLE ", TABLES);
    verifyDefinitions(c, "CREATE TRIGGER ", TRIGGERS);
  }

  private static void verifyDefinitions(Connection c, String prefix, List<String> definitions)
      throws SQLException {
    try (var q = c.prepareStatement("SELECT sql FROM sqlite_schema WHERE name=?")) {
      for (var definition : definitions) {
        String name = definition.split("[ (]", 2)[0];
        q.setString(1, name);
        try (var r = q.executeQuery()) {
          if (!r.next() || !(prefix + definition.strip()).equals(r.getString(1).strip()))
            throw new SQLException("Unexpected grant schema " + name);
        }
      }
    }
  }

  static void ready(Connection c, String scope) throws SQLException {
    try (var s =
            SqliteDelegationLedger.statement(
                c,
                "SELECT 1 FROM delegation_grant_authorities WHERE state='LEGACY_UNRESOLVED' AND (scope=? OR (scope='*' AND ? LIKE 'plan-%'))",
                scope,
                scope);
        var r = s.executeQuery()) {
      if (r.next())
        throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CONFLICT);
    }
  }
}
