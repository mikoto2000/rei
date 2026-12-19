package dev.mikoto2000.rei.subagent.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConnection;

class InventoryTest {
  @TempDir Path temp;

  private Path storage() throws Exception {
    Path source = temp.resolve("source");
    try (var coordinator = new StorageMigrationCoordinator(source)) {
      coordinator.prepare();
    }
    Path copy = Files.createDirectory(temp.resolve("offline"));
    try (var db=DriverManager.getConnection("jdbc:sqlite:"+source.resolve("storage.db"));
        var export=db.prepareStatement("VACUUM INTO ?")) {
      export.setString(1,copy.resolve("storage.db").toString());
      export.execute();
    }
    return copy;
  }

  @Test
  void currentStorageImageExposesGenerationAndRolloutWithoutOpeningTheFileInSqlite() throws Exception {
    Path file=storage().resolve("storage.db");
    byte[] image=Files.readAllBytes(file);
    try(var db=DriverManager.getConnection("jdbc:sqlite::memory:").unwrap(SQLiteConnection.class);
        var sql=db.createStatement()){
      sql.execute("ATTACH ':memory:' AS s");
      db.deserialize("s",image);
      sql.execute("PRAGMA query_only=ON");
      try(var row=sql.executeQuery("""
          SELECT pristine,version FROM s.delegation_rollout_origin,s.storage_migrations
          WHERE singleton=1 AND status='COMPLETE' ORDER BY version DESC LIMIT 1
          """)){
        assertThat(row.next()).isTrue();
        assertThat(row.getInt(1)).isOne();
        assertThat(row.getInt(2)).isEqualTo(40);
      }
    }
    assertThat(Files.readAllBytes(file)).isEqualTo(image);
    assertThat(file.getParent()).isDirectoryContaining("glob:**storage.db");
  }
}
