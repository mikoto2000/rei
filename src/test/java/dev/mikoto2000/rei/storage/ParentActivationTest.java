package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ParentActivationTest {
  @TempDir Path base;
  StorageDatabase db;

  @BeforeEach
  void prepare() throws Exception {
    var root = base.resolve("data");
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    db = new StorageDatabase(root);
  }

  @Test
  void activationTablesSurviveReopen() throws Exception {
    try (var migration = new StorageMigrationCoordinator(base.resolve("data"))) {
      assertThat(migration.prepare().schemaVersion()).isGreaterThanOrEqualTo(36);
    }
    int count =
        db.read(c -> {
          try (var q = c.createStatement();
              var r =
                  q.executeQuery(
                      "SELECT count(*) FROM sqlite_schema WHERE type='table' AND name LIKE 'delegation_parent_%'")) {
            r.next();
            return r.getInt(1);
          }
        });
    assertThat(count).isGreaterThanOrEqualTo(4);
  }
}
