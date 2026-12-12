package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class GrantBookTest {
  @TempDir Path root;
  private StorageDatabase db;
  private SqliteDelegationLedger ledger;
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String PAYER = "plan-" + "b".repeat(64);
  private static final String PAYLOAD = "a".repeat(64);
  private static final SqliteDelegationLedger.Scope A =
      new SqliteDelegationLedger.Scope("a", "s", "local-shell");

  @BeforeEach
  void open() throws Exception {
    try (var m = new StorageMigrationCoordinator(root)) {
      m.prepare();
    }
    db = new StorageDatabase(root);
    ledger = new SqliteDelegationLedger(db);
    ledger.registerExposureLimit(PAYER, 1);
  }

  private GrantBook.Candidate candidate(
      SqliteDelegationLedger.Scope owner, String name, String task) {
    return new GrantBook.Candidate(
        owner, PAYER, name, "config", "{\"purposes\":[\"" + task + "\"]}", 2);
  }

  @Test
  void oneIndependentReviewWinsTheSameHistoryAndRetainsPriorNames() throws Exception {
    var first = candidate(A, "first", "read");
    var second = candidate(A, "second", "check");
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var races =
          java.util.stream.Stream.of(first, second)
              .map(candidate ->
                  pool.submit(() -> {
                    var book = new GrantBook(new StorageDatabase(root));
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                      book.review(
                          candidate, "independent", null, 0, 0, "operator", "case-01", 4, NOW);
                      return 1;
                    } catch (dev.mikoto2000.rei.toolcontract.DelegationProblem conflict) {
                      return 0;
                    }
                  }))
              .toList();
      assertThat(races.getFirst().get() + races.getLast().get()).isOne();
    }
    assertThat(scalar("SELECT count(*) FROM delegation_grant_authorities")).isEqualTo("1");
    assertThat(scalar("SELECT count(*) FROM delegation_grants")).isEqualTo("0");
    var book = new GrantBook(db);
    var name = scalar("SELECT name FROM delegation_grant_aliases");
    var original = first.name().equals(name) ? first : second;
    var old = scalar("SELECT purpose FROM delegation_grant_authorities");
    var renamed = candidate(A, "renamed", "slight change");
    assertThatThrownBy(
            () -> book.review(original, "independent", null, 1, 0, "operator", "case-02", 4, NOW))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    book.review(renamed, "continue", old, 1, 0, "operator", "case-03", 4, NOW);
    assertThat(scalar("SELECT count(*) FROM delegation_grant_aliases")).isEqualTo("2");
    assertThat(scalar("SELECT purpose FROM delegation_grant_authorities")).isEqualTo(old);
    assertThatThrownBy(() ->
            book.review(
                candidate(
                    new SqliteDelegationLedger.Scope("a", "other", "p"), "third", "slight change"),
                "independent",
                null,
                2,
                0,
                "operator",
                "case-04",
                4,
                NOW))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    assertThat(scalar("SELECT count(*) FROM delegation_operations")).isEqualTo("0");
  }

  private String scalar(String sql) {
    return db.read(c -> {
      try (var st = c.createStatement();
          var r = st.executeQuery(sql)) {
        assertThat(r.next()).isTrue();
        return r.getString(1);
      }
    });
  }

  private SqliteDelegationLedger.Plan plan(String key) {
    return new SqliteDelegationLedger.Plan(
        key,
        "plan",
        PAYLOAD,
        "snapshot",
        "revision",
        "registration",
        PAYER,
        "model",
        NOW.plusSeconds(120),
        java.util.List.of(PAYLOAD));
  }

  @Test
  void migrationKeepsUnattributableDebitsAndUnknownWithoutInventingAVersion() throws Exception {
    var g =
        new SqliteDelegationLedger.StandingGrant(
            "original",
            SqliteDelegationLedger.grantBinding(A, plan("one")),
            "decision",
            1,
            2,
            NOW.plusSeconds(90));
    ledger.registerGrant(g);
    var t = ledger.prepare(A, plan("one"));
    ledger.useGrant(A, t.id(), t.digest(), g.lineage(), "old-run", NOW);
    var lease = ledger.acquire(A, t.id(), "worker", NOW, Duration.ofSeconds(15));
    var op = ledger.claim(lease, 1, PAYLOAD, NOW);
    ledger.revokeGrant("original");
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = c.createStatement()) {
      st.execute(
          "INSERT INTO delegation_grant_requests VALUES('original','a','s','local-shell','former','revision','digest','revoked','revoked',1)");
      st.execute("DELETE FROM storage_migrations WHERE version>36");
      st.execute("PRAGMA user_version=36");
    }
    for (int i = 0; i < 2; i++) {
      try (var m = new StorageMigrationCoordinator(root)) {
        assertThat(m.prepare().backup() != null).isEqualTo(i == 0);
      }
      assertThat(scalar("SELECT state FROM delegation_grant_authorities"))
          .isEqualTo("LEGACY_UNRESOLVED");
      assertThat(scalar("SELECT lineage FROM delegation_grant_aliases WHERE name='former'"))
          .isEqualTo("original");
      assertThat(scalar("SELECT count(*) FROM delegation_grant_versions")).isEqualTo("0");
      assertThat(scalar("SELECT activation FROM delegation_grant_debits")).isEqualTo("old-run");
      assertThat(scalar("SELECT id FROM delegation_operations WHERE state='POSSIBLE'"))
          .isEqualTo(op.id());
      assertThat(scalar("SELECT revoked FROM delegation_grants")).isEqualTo("1");
      assertThat(scalar("SELECT count(*) FROM delegation_grant_manifest")).isEqualTo("1");
    }
    assertThatThrownBy(() -> ledger.prepare(A, plan("other"))).isInstanceOf(RuntimeException.class);
  }
}
