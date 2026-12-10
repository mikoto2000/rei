package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.core.configuration.DataSourceConfiguration;
import dev.mikoto2000.rei.core.datasource.ReiPaths;
import dev.mikoto2000.rei.memory.configuration.MemoryDataSourceConfiguration;
import java.nio.file.Path;
import java.sql.Connection;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

/** 委譲で再利用する保存先の所有権と commit の境界を確認する。 */
@Tag("integration")
class DelegationStorageBoundaryTest {
  @TempDir Path root;

  @Test
  void legacyBeansUseSeparateDatabasesAndConnections() throws Exception {
    DataSource chat = new DataSourceConfiguration().dataSource();
    DataSource consolidation = new MemoryDataSourceConfiguration().memoryConsolidationDataSource();
    try (var run = consolidation.getConnection();
        var approval = consolidation.getConnection();
        var child = chat.getConnection()) {
      assertThat(mainFile(child)).isEqualTo(ReiPaths.memoryDbPath());
      assertThat(mainFile(run)).isEqualTo(ReiPaths.memoryConsolidationDbPath());
      assertThat(mainFile(approval)).isEqualTo(mainFile(run));
      assertThat(run).isNotSameAs(approval);
      assertThat(mainFile(child)).isNotEqualTo(mainFile(run));
    }
  }

  @Test
  void storageRollbackIsLocalAndNestedWritersAreRejected() {
    try (var context = new AnnotationConfigApplicationContext()) {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource("test", java.util.Map.of("rei.data-dir", root.toString())));
      context.register(StorageMigrationConfiguration.class);
      context.refresh();
      var database = new StorageDatabase(root);

      assertThatThrownBy(
              () ->
                  database.transaction(
                      connection -> {
                        assertThat(mainFile(connection)).isEqualTo(root.resolve("storage.db"));
                        try (var sql = connection.createStatement()) {
                          sql.executeUpdate("INSERT INTO event_sequences VALUES('boundary-test', 1)");
                        }
                        return new StorageDatabase(root).transaction(nested -> null);
                      }))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Nested storage transactions");

      int count = database.read(connection -> {
        try (var sql = connection.createStatement();
            var rows =
                sql.executeQuery(
                    "SELECT count(*) FROM event_sequences WHERE project_id='boundary-test'")) {
          assertThat(rows.next()).isTrue();
          return rows.getInt(1);
        }
      });
      assertThat(count).isZero();
    }
  }

  private static Path mainFile(Connection connection) throws java.sql.SQLException {
    try (var sql = connection.createStatement(); var rows = sql.executeQuery("PRAGMA database_list")) {
      assertThat(rows.next()).isTrue();
      assertThat(rows.getString("name")).isEqualTo("main");
      return Path.of(rows.getString("file")).toAbsolutePath().normalize();
    }
  }
}
