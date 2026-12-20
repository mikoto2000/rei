package dev.mikoto2000.rei.storage;

import java.nio.file.*;
import java.util.*;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import static org.assertj.core.api.Assertions.*;

/** Called only by current classes and only against a restored copy. */
final class CurrentChecks {
  static void verify(Path root) throws Exception {
    if (Files.exists(root.resolve(".local-owners"))) {
      dev.mikoto2000.rei.subagent.delegation.OwnerCheck.verify(root);
    }
    var db = new StorageDatabase(root.resolve("site"));
    var ledger = new SqliteDelegationLedger(db);
    var other = new SqliteDelegationLedger.Scope("project", "session", "B");
    var attempts = new LinkedHashMap<String, SqliteDelegationLedger.Scope>();
    db.read(c -> {
      try (var s = c.createStatement(); var rs = s.executeQuery(
          "SELECT id,project,session,principal FROM delegation_attempts")) {
        while (rs.next()) {
          var id = rs.getString(1);
          var owner = new SqliteDelegationLedger.Scope(rs.getString(2), rs.getString(3), rs.getString(4));
          attempts.put(id, owner);
        }
      }
      return null;
    });
    for (var entry : attempts.entrySet()) {
      var owner = entry.getValue();
      var id = entry.getKey();
      assertThat(ledger.inspect(other, id)).isEmpty();
      var original = ledger.inspect(owner, id).orElseThrow();
      assertThatThrownBy(() -> ledger.acquire(owner, id, "duplicate", StoragePeer.CLOCK.instant(),
              java.time.Duration.ofSeconds(1))).isInstanceOfAny(IllegalStateException.class, DelegationProblem.class);
      assertThat(ledger.inspect(owner, id).orElseThrow()).isEqualTo(original);
    }
    var book = new GrantBook(db);
    assertThat(book.list(other, "act", StoragePeer.CLOCK.instant())).isEmpty();
    db.read(conn -> {
      try (var st = conn.createStatement();
          var grants = st.executeQuery("SELECT scope FROM delegation_grant_authorities WHERE state='LEGACY_UNRESOLVED'")) {
        while (grants.next()) {
          var scope = grants.getString(1);
          for (String x : List.of("plan-" + "a".repeat(64), "plan-" + "b".repeat(64))) {
            if (scope.equals("*") || scope.equals(x)) {
              assertThatThrownBy(() -> GrantSchema.ready(conn, x)).isInstanceOf(DelegationProblem.class);
            }
          }
        }
      }
      var payer = "plan-" + "a".repeat(64);
      var w = root.resolve("delegation-witnesses");
      if (attempts.containsKey("pending")) {
        assertThat(((Number) GrantBook.shared(conn, payer).get("reserved")).intValue()).isOne();
      }
      if (Files.exists(w.resolve("copilot-" + "1".repeat(64)))) {
        String renamed = "copilot-" + "2".repeat(64);
        assertThat(w.resolve("verified-copilot-payer")).doesNotExist();
        assertThatThrownBy(() -> new PlanRouteWitness(w, renamed).activate(conn, renamed, "later", false))
            .isInstanceOf(DelegationProblem.class);
        assertThat(w.resolve("verified-copilot-payer")).doesNotExist();
        var api = new PlanRouteWitness(w, "anthropic-api-shared");
        assertThatThrownBy(() -> api.activate(conn, "anthropic-api-shared", "other", false))
            .isInstanceOf(DelegationProblem.class);
      }
      if (Files.isRegularFile(w.resolve(payer).resolve("legacy"))) {
        var barrier = new PlanRouteWitness(w, payer);
        assertThatThrownBy(() -> barrier.activate(conn, payer, "x2", false))
            .isInstanceOf(DelegationProblem.class);
      }
      return null;
    });
    var blocked = db.read(c -> {
      try (var s = c.createStatement(); var r = s.executeQuery(
          "SELECT COUNT(*) FROM delegation_grant_authorities WHERE state='LEGACY_UNRESOLVED'")) {
        return r.next() && r.getLong(1) > 0;
      }
    });
    if (blocked) {
      var successor = new GrantBook.Candidate(other, "plan-" + "a".repeat(64), "alias", "rev", "binding", 1);
      assertThatThrownBy(() -> book.select(successor, "L", "d", true, "boot", StoragePeer.CLOCK.instant()))
          .isInstanceOf(DelegationProblem.class);
    }
    db.transaction(conn -> {
      for (String table : List.of("delegation_operations", "delegation_grant_debits",
          "delegation_parent_admissions", "delegation_parent_stops", "dot_members",
          "dot_receipts", "dot_resume_intents", "delegation_host_calls", "delegation_host_events")) {
        try (var st = conn.createStatement()) {
          // Attempt re-delivery through a current registered connection, not a raw writer.
          try {
            if (st.executeUpdate("INSERT INTO " + table + " SELECT * FROM " + table) != 0)
              throw new AssertionError("second acceptance in " + table);
          } catch (java.sql.SQLException denied) {
            if (table.equals("delegation_operations") && Files.exists(root.resolve(".local-owners"))) {
              assertThat(denied.getMessage()).contains("missing managed issue intent");
            } else {
              assertThat(denied.getMessage()).contains("UNIQUE constraint failed");
            }
          }
        }
      }
      return null;
    });
    var c = StoragePeer.source(root, "memory-consolidation.db");
    if (Files.exists(root.resolve("independent/due"))) {
      dev.mikoto2000.rei.temporal.DueSeed.replay(c);
    }
    if (Files.exists(root.resolve("site/.parent-owner"))) {
      var checkpoints = new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
          c, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
      // Restoring the bytes at a different path cannot confer original boot ownership.
      assertThatThrownBy(() -> {
        try (var ignored = new ParentBoot(db, checkpoints.parentOrigin(), root.resolve("independent"))) {
          throw new AssertionError("relocation was accepted");
        }
      }).isInstanceOf(IllegalStateException.class);
    }
    var reviews = new dev.mikoto2000.rei.externalagent.ExternalReviewRepository(c, StoragePeer.CLOCK);
    if (!reviews.list("project").isEmpty()) {
      var old = reviews.get("project", "old-review");
      assertThat(old.runId()).isEqualTo("run");
      assertThat(old.sessionId()).isEqualTo("session");
      assertThat(old.agent()).isEqualTo("codex");
      assertThat(old.result().findings()).singleElement()
          .satisfies(f -> assertThat(f.reason()).isEqualTo("old reason"));
      assertThat(reviews.list("other")).isEmpty();
    }
  }
}
