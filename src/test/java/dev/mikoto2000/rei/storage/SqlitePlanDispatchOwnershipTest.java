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
