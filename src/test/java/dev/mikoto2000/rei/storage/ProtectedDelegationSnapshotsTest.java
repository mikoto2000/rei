package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class ProtectedDelegationSnapshotsTest {
  @TempDir Path root;

  @Test
  void exactBytesSurviveReopenAndRemainScopedAndHashChecked() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var database = new StorageDatabase(root);
    var owner = new SqliteDelegationLedger.Scope("project", "session", "local-shell");
    var store = new ProtectedDelegationSnapshots(database);
    byte[] bytes = "fixed snapshot".getBytes(StandardCharsets.UTF_8);
    var ref = store.save(owner, bytes);
    assertThat(store.save(owner, bytes)).isEqualTo(ref);
    bytes[0] = 0;
    assertThat(new ProtectedDelegationSnapshots(new StorageDatabase(root)).read(owner, ref))
        .isEqualTo("fixed snapshot".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() ->
            store.read(new SqliteDelegationLedger.Scope("project", "other", "local-shell"), ref))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> store.read(new SqliteDelegationLedger.Scope("project", "session", "other"), ref))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> store.read(owner, new ProtectedDelegationSnapshots.Ref(ref.id(), "0".repeat(64))))
        .isInstanceOf(IllegalStateException.class);

    database.transaction(connection -> {
      try (var statement =
          connection.prepareStatement("UPDATE delegation_snapshots SET body=? WHERE id=?")) {
        statement.setBytes(1, new byte[refSize()]);
        statement.setString(2, ref.id());
        statement.executeUpdate();
      }
      return null;
    });
    assertThatThrownBy(() -> store.read(owner, ref)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> store.save(owner, new byte[262145]))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void pruningKeepsTheCurrentBootOtherOwnersAndEveryReferencedSnapshot() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var db = new StorageDatabase(root);
    var ledger = new SqliteDelegationLedger(db);
    var store = new ProtectedDelegationSnapshots(db);
    var scope = new SqliteDelegationLedger.Scope("project", "session", "local-shell");
    var other = new SqliteDelegationLedger.Scope("project", "other", "local-shell");
    var live = store.save(scope, new byte[] {1});
    var orphan = store.save(scope, new byte[] {2});
    var outside = store.save(other, new byte[] {3});
    db.transaction(c -> {
      try (var sql = c.createStatement()) {
        sql.executeUpdate("UPDATE delegation_snapshot_writers SET boot='previous'");
      }
      return null;
    });
    var recent = store.save(scope, new byte[] {4});
    var plan =
        new SqliteDelegationLedger.Plan(
            "admission",
            live.id(),
            live.sha256(),
            live.id(),
            "revision",
            "auth",
            "billing",
            "model",
            java.time.Instant.now().plusSeconds(60),
            java.util.List.of("a".repeat(64)));
    var attempt = ledger.prepareProtected(scope, plan);
    assertThat(store.pruneUnreferenced(scope)).isZero();
    ledger.stop(scope, attempt.id());
    assertThat(store.pruneUnreferenced(scope)).isEqualTo(1);
    assertThatThrownBy(() -> store.read(scope, orphan)).isInstanceOf(IllegalStateException.class);
    assertThat(store.read(scope, live)).containsExactly(1);
    assertThat(store.read(scope, recent)).containsExactly(4);
    assertThat(store.read(other, outside)).containsExactly(3);
  }

  private static int refSize() {
    return "fixed snapshot".getBytes(StandardCharsets.UTF_8).length;
  }
}
