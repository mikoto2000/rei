package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class SqlitePlanDispatchOwnershipTest {
  private static final String SCOPE = "plan-" + "a".repeat(64);

  @TempDir Path root;

  @Test
  void competingOwnersCannotBothActivateAndRestartPreservesTheWinner() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var ownership = reopen();
    assertThatThrownBy(() -> ownership.requireManaged(SCOPE))
        .isInstanceOf(IllegalStateException.class);
    var start = new CountDownLatch(1);
    try (var workers = Executors.newFixedThreadPool(2)) {
      var legacy = workers.submit(assign(start, () -> ownership.requireLegacy(SCOPE)));
      var managed = workers.submit(assign(start, () -> reopen().provisionManaged(SCOPE)));
      start.countDown();
      assertThat(legacy.get()).isNotEqualTo(managed.get());
      if (legacy.get()) {
        reopen().requireLegacy(SCOPE);
        assertThatThrownBy(() -> reopen().provisionManaged(SCOPE))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> reopen().requireManaged(SCOPE))
            .isInstanceOf(IllegalStateException.class);
      } else {
        reopen().requireManaged(SCOPE);
        assertThatThrownBy(() -> reopen().requireLegacy(SCOPE))
            .isInstanceOf(IllegalStateException.class);
      }
    }
  }

  @Test
  void restoringStorageCannotTurnAnIssuedManagedAccountIntoANewOrLegacyAccount() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var original = root.resolve("storage.db");
    var before = root.resolve("before.db");
    java.nio.file.Files.copy(original, before);
    var db = new StorageDatabase(root);
    var first = new PlanShellActivations(db);
    first.activate(SCOPE, "registration", "route");
    var after = root.resolve("active.db");
    java.nio.file.Files.copy(original, after);
    new PlanShellActivations(db).activate(SCOPE, "registration", "route");
    var witness = new PlanRouteWitness(db.planWitnessDirectory(), SCOPE);
    String installation =
        db.read(c -> {
          try (var q = c.createStatement();
              var row =
                  q.executeQuery("SELECT installation FROM delegation_verified_plan_routes")) {
            row.next();
            return row.getString(1);
          }
        });
    witness.issue(installation, java.util.UUID.randomUUID().toString());
    for (var backup : java.util.List.of(after, before)) {
      java.nio.file.Files.copy(backup, original, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      var restored = new StorageDatabase(root);
      assertThatThrownBy(
              () -> new PlanShellActivations(restored).activate(SCOPE, "registration", "route"))
          .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
      assertThatThrownBy(() -> new SqlitePlanDispatchOwnership(restored).requireLegacy(SCOPE))
          .isInstanceOfAny(
              IllegalStateException.class, dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    }
  }

  @Test
  void aRenamedCopilotPayerCannotEscapeTheIndependentWitnessAfterRestore() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var original = root.resolve("storage.db");
    var before = java.nio.file.Files.copy(original, root.resolve("before-copilot.db"));
    var routes = new PlanShellActivations(new StorageDatabase(root));
    String payer = "copilot-" + "a".repeat(64);
    String alias = "copilot-" + "b".repeat(64);
    routes.activateCopilot(payer, "first-generation", "route");
    routes.suspend(payer, false);
    routes.activateCopilot(payer, "second-generation", "route-2");
    assertThatThrownBy(() -> routes.activateCopilot(alias, "second-generation", "route-2"))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    java.nio.file.Files.copy(before, original, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    var restored = new PlanShellActivations(new StorageDatabase(root));
    assertThatThrownBy(() -> restored.activateCopilot(alias, "third-generation", "route-3"))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
  }

  @Test
  void version32UpgradePreservesOwnershipAndRequiresAnIntactCopilotJournal() throws Exception {
    try (var migrations = new StorageMigrationCoordinator(root)) {
      migrations.prepare();
    }
    reopen().requireLegacy(SCOPE);
    String url = "jdbc:sqlite:" + root.resolve("storage.db");
    try (var db = java.sql.DriverManager.getConnection(url);
        var sql = db.createStatement()) {
      sql.execute("DROP TABLE delegation_copilot_sessions");
      sql.execute("DROP TABLE delegation_cli_processes");
      sql.execute("DELETE FROM storage_migrations WHERE version>=33");
      sql.execute("PRAGMA user_version=32");
    }
    try (var migrations = new StorageMigrationCoordinator(root)) {
      assertThat(migrations.prepare().backup()).isNotNull();
    }
    reopen().requireLegacy(SCOPE);
    try (var db = java.sql.DriverManager.getConnection(url);
        var sql = db.createStatement()) {
      CopilotMigration.verify(db);
      try (var rows = sql.executeQuery("SELECT count(*) FROM delegation_copilot_sessions")) {
        assertThat(rows.next()).isTrue();
        assertThat(rows.getInt(1)).isZero();
      }
      sql.execute(
          "ALTER TABLE delegation_copilot_sessions RENAME COLUMN idle_event TO different_event");
    }
    try (var migrations = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migrations::prepare).isInstanceOf(java.io.IOException.class);
    }
  }

  @Test
  void version31UpgradeAddsAnEmptyJournalAndKeepsExistingOwnership() throws Exception {
    try (var migrations = new StorageMigrationCoordinator(root)) {
      migrations.prepare();
    }
    reopen().requireLegacy(SCOPE);
    try (var db =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var sql = db.createStatement()) {
      sql.execute("DROP TABLE delegation_app_sessions");
      sql.execute("DELETE FROM storage_migrations WHERE version>31");
      sql.execute("PRAGMA user_version=31");
    }
    try (var migrations = new StorageMigrationCoordinator(root)) {
      assertThat(migrations.prepare().backup()).isNotNull();
    }
    reopen().requireLegacy(SCOPE);
    try (var db =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var sql = db.createStatement();
        var rows = sql.executeQuery("SELECT count(*) FROM delegation_app_sessions")) {
      assertThat(rows.next()).isTrue();
      assertThat(rows.getInt(1)).isZero();
    }
  }

  @Test
  void upgradingRetainedPlanTablesPreservesLegacyOwnershipAndClosesFreshRollout() throws Exception {
    try (var migrations = new StorageMigrationCoordinator(root)) {
      migrations.prepare();
    }
    reopen().requireLegacy(SCOPE);
    try (var db =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var sql = db.createStatement()) {
      sql.execute("DELETE FROM storage_migrations WHERE version>=31");
      sql.execute("PRAGMA user_version=30");
    }
    try (var migrations = new StorageMigrationCoordinator(root)) {
      assertThat(migrations.prepare().backup()).isNotNull();
    }
    reopen().requireLegacy(SCOPE);
    var original = new StorageDatabase(root);
    var subject = "plan-" + "b".repeat(64);
    assertThatThrownBy(
            () -> new PlanShellActivations(original).activate(subject, "registration", "billing"))
        .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    try (var db =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var sql = db.createStatement()) {
      sql.execute("DROP TRIGGER delegation_notice_after_fence");
    }
    try (var migrations = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migrations::prepare).isInstanceOf(java.io.IOException.class);
    }
  }

  private static Callable<Boolean> assign(CountDownLatch start, Runnable operation) {
    return () -> {
      start.await();
      try {
        operation.run();
        return true;
      } catch (IllegalStateException refused) {
        return false;
      }
    };
  }

  private SqlitePlanDispatchOwnership reopen() {
    return new SqlitePlanDispatchOwnership(new StorageDatabase(root));
  }
}
