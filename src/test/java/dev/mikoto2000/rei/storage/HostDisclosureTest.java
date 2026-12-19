package dev.mikoto2000.rei.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HostDisclosureTest {
  @Test
  void oldWriterAndMissingGuardsCannotIssue(@TempDir Path root) throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertEquals(StorageMigrationCoordinator.SCHEMA_VERSION, migration.prepare().schemaVersion());
    }
    try (var c = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var st = c.createStatement()) {
      DotWriter.connect(c);
      assertThrows(
          java.sql.SQLException.class, () -> st.execute("DELETE FROM delegation_host_events"));
      assertThrows(
          java.sql.SQLException.class, () -> st.execute("DELETE FROM delegation_operations"));
      st.execute("DROP TRIGGER host40_delegation_operations_INSERT");
    }
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThrows(Exception.class, migration::prepare);
    }
  }
}
