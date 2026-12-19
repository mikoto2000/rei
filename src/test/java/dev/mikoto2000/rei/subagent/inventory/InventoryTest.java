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
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + source.resolve("storage.db"));
        var export = db.prepareStatement("VACUUM INTO ?")) {
      export.setString(1, copy.resolve("storage.db").toString());
      export.execute();
    }
    return copy;
  }

  @Test
  void currentStorageImageExposesGenerationAndRolloutWithoutOpeningTheFileInSqlite()
      throws Exception {
    Path file = storage().resolve("storage.db");
    byte[] image = Files.readAllBytes(file);
    try (var db =
            DriverManager.getConnection("jdbc:sqlite::memory:").unwrap(SQLiteConnection.class);
        var sql = db.createStatement()) {
      sql.execute("ATTACH ':memory:' AS s");
      db.deserialize("s", image);
      sql.execute("PRAGMA query_only=ON");
      try (var row =
          sql.executeQuery(
              """
              SELECT pristine,version FROM s.delegation_rollout_origin,s.storage_migrations
              WHERE singleton=1 AND status='COMPLETE' ORDER BY version DESC LIMIT 1
              """)) {
        assertThat(row.next()).isTrue();
        assertThat(row.getInt(1)).isOne();
        assertThat(row.getInt(2)).isEqualTo(40);
      }
    }
    assertThat(Files.readAllBytes(file)).isEqualTo(image);
    assertThat(file.getParent()).isDirectoryContaining("glob:**storage.db");
  }

  private static void restrict(Path file) throws Exception {
    var acl = Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class);
    if (acl == null) {
      Files.setPosixFilePermissions(
          file,
          java.nio.file.attribute.PosixFilePermissions.fromString(
              Files.isDirectory(file) ? "rwx------" : "rw-------"));
    } else {
      acl.setAcl(
          java.util.List.of(
              java.nio.file.attribute.AclEntry.newBuilder()
                  .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                  .setPrincipal(acl.getOwner())
                  .setPermissions(
                      java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class))
                  .build()));
    }
  }

  private static void sql(Path file, String... statements) throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
        var query = db.createStatement()) {
      for (var command : statements) query.execute(command);
    }
  }

  private static void seal(Path copy, int version) throws Exception {
    Files.writeString(copy.resolve("inventory.scope"), "rei-offline-v1:S" + version + "\n");
    try (var walk = Files.walk(copy)) {
      for (var file : walk.sorted(java.util.Comparator.reverseOrder()).toList()) restrict(file);
    }
  }

  private static com.fasterxml.jackson.databind.JsonNode report(Path copy, int version) {
    var result =
        InventoryCommand.inspect(
            "--delegation-inventory", copy.toString(), String.valueOf(version), "--json");
    assertThat(result.exitCode()).isZero();
    return new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(result.envelope().data());
  }

  @Test
  void pre31IsRecognizedEvenWhenHistoryIsIncomplete() throws Exception {
    var copy = Files.createDirectory(temp.resolve("old"));
    sql(
        copy.resolve("storage.db"),
        "PRAGMA user_version=30",
        "CREATE TABLE storage_migrations(version INTEGER,status TEXT)",
        "INSERT INTO storage_migrations VALUES(30,'COMPLETE')");
    seal(copy, 30);
    var result = report(copy, 30);
    assertThat(result.at("/storageOrigin").asText()).isEqualTo("PRE_31");
    assertThat(result.at("/migration").asText()).isEqualTo("HOLD");
    assertThat(result.at("/metrics/operations").isMissingNode()).isTrue();
    assertThat(result.at("/missing").toString()).contains("C", "M", "operations");
    assertThat(report(copy, 30)).isEqualTo(result);
  }

  @Test
  void refusesImplicitTargetsAndDoesNotBootstrapMissingDatabases() throws Exception {
    assertThat(InventoryCommand.inspect("--delegation-inventory").exitCode()).isEqualTo(2);
    assertThat(InventoryCommand.inspect("--delegation-inventory", ".", "40").exitCode())
        .isEqualTo(2);
    assertThat(InventoryCommand.inspect("--delegation-inventory", temp.toString(), "40").exitCode())
        .isEqualTo(3);
    assertThat(temp).isEmptyDirectory();
    seal(temp, 40);
    assertThat(InventoryCommand.inspect("--delegation-inventory", temp.toString(), "40").exitCode())
        .isEqualTo(5);
    assertThat(temp.resolve("storage.db")).doesNotExist();
  }

  @Test
  void requiresMatchingSealedGenerationAndQuiescentImage() throws Exception {
    var copy = storage();
    seal(copy, 40);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "39").exitCode())
        .isEqualTo(3);
    seal(copy, 39);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "39").exitCode())
        .isEqualTo(5);
    seal(copy, 40);
    Files.createFile(copy.resolve("storage.db-wal"));
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "40").exitCode())
        .isEqualTo(5);
  }
}
