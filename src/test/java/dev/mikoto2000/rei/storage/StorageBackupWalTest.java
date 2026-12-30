package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.sql.DriverManager;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** SQLite の移行元指紋における WAL の同一性と安全停止を検証する。 */
@Tag("integration")
class StorageBackupWalTest {
  @TempDir Path root;

  @Test
  void readOnlyBackupMayCreateAnEmptyWalWithoutChangingTheSnapshot() throws Exception {
    Path database = root.resolve("memory.db");
    Path wal = root.resolve("memory.db-wal");
    createDatabase(database, "WAL");
    String hash = StorageBackup.hash(database);
    long size = Files.size(database);
    assertThat(wal).doesNotExist();

    Path backup = root.resolve("backup");
    StorageBackup.copy(root, backup);

    assertThat(wal).isRegularFile();
    assertThat(Files.size(wal)).isZero();
    assertThat(StorageBackup.hash(database)).isEqualTo(hash);
    assertThat(Files.size(database)).isEqualTo(size);
    StorageBackup.verifyCopied(backup);
    StorageBackup.verifySources(root, backup);
    StorageBackup.verifyLegacySources(root, backup);
    Files.delete(wal);
    StorageBackup.verifySources(root, backup);
    StorageBackup.verifyLegacySources(root, backup);
  }

  @ParameterizedTest
  @EnumSource(
      value = StorageMigrationCoordinator.Stage.class,
      names = {"COPIED", "ROWS_IMPORTED"})
  void emptyWalCanAppearOrDisappearAcrossMigrationScans(StorageMigrationCoordinator.Stage changeAt)
      throws Exception {
    Path database = root.resolve("memory.db");
    Path wal = root.resolve("memory.db-wal");
    boolean createWal = changeAt == StorageMigrationCoordinator.Stage.COPIED;
    createDatabase(database, createWal ? "DELETE" : "WAL");
    String original = StorageBackup.hash(database);

    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage != changeAt) return;
              if (createWal) {
                Files.createFile(wal);
              } else {
                assertThat(Files.size(wal)).isZero();
                Files.delete(wal);
              }
            })) {
      var result = migration.prepare();
      assertThat(result.schemaVersion()).isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
      StorageBackup.verify(result.backup());
    }
    if (createWal) {
      assertThat(Files.size(wal)).isZero();
    } else {
      assertThat(wal).doesNotExist();
    }
    assertThat(StorageBackup.hash(database)).isEqualTo(original);
  }

  @Test
  void committedWalAndSameSizeWalChangesAffectTheSnapshot() throws Exception {
    Path database = root.resolve("memory.db");
    Path wal = root.resolve("memory.db-wal");
    createDatabase(database, "WAL");
    Path beforeCommit = root.resolve("before-commit");
    StorageBackup.copy(root, beforeCommit);
    String databaseHash = StorageBackup.hash(database);

    try (var writer = DriverManager.getConnection("jdbc:sqlite:" + database);
        var sql = writer.createStatement()) {
      sql.execute("PRAGMA wal_autocheckpoint=0");
      sql.execute("UPDATE facts SET value='new'");
      assertThat(StorageBackup.hash(database)).isEqualTo(databaseHash);
      assertThatThrownBy(() -> StorageBackup.verifySources(root, beforeCommit))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("Migration sources changed");

      Path afterCommit = root.resolve("after-commit");
      StorageBackup.copy(root, afterCommit);
      StorageBackup.verifySources(root, afterCommit);
      Path observedRoot = Files.createDirectory(root.resolve("observed"));
      Path observedDatabase = Files.copy(database, observedRoot.resolve("memory.db"));
      Path observedWal = Files.copy(wal, observedRoot.resolve("memory.db-wal"));
      StorageBackup.verifySources(observedRoot, afterCommit);
      byte[] committed = Files.readAllBytes(observedWal);
      assertThat(committed).isNotEmpty();
      byte[] modified = committed.clone();
      modified[modified.length - 1] ^= 1;
      Files.write(observedWal, modified);
      assertThat(Files.size(observedWal)).isEqualTo(committed.length);
      assertThatThrownBy(() -> StorageBackup.verifySources(observedRoot, afterCommit))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("Migration sources changed");

      Files.write(observedWal, new byte[0]);
      assertThatThrownBy(() -> StorageBackup.verifySources(observedRoot, afterCommit))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("Migration sources changed");

      Files.delete(observedWal);
      assertThatThrownBy(() -> StorageBackup.verifySources(observedRoot, afterCommit))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("Migration sources changed");
      assertThat(StorageBackup.hash(observedDatabase)).isEqualTo(databaseHash);
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = StorageMigrationCoordinator.Stage.class,
      names = {"COPIED", "APPLYING", "ROWS_IMPORTED"})
  void sameSizeDatabaseChangesStopMigration(StorageMigrationCoordinator.Stage changeAt)
      throws Exception {
    Path database = root.resolve("memory.db");
    createDatabase(database, "DELETE");
    String originalHash = StorageBackup.hash(database);
    long originalSize = Files.size(database);
    String[] changedHash = {null};

    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage != changeAt) return;
              try (var writer = DriverManager.getConnection("jdbc:sqlite:" + database);
                  var sql = writer.createStatement()) {
                sql.execute("UPDATE facts SET value='new'");
              }
              changedHash[0] = StorageBackup.hash(database);
            })) {
      assertThatThrownBy(migration::prepare)
          .isInstanceOf(IOException.class)
          .hasMessageContaining("sources changed");
    }
    assertThat(changedHash[0]).isNotNull().isNotEqualTo(originalHash);
    assertThat(StorageBackup.hash(database)).isEqualTo(changedHash[0]);
    assertThat(Files.size(database)).isEqualTo(originalSize);
    Path target = root.resolve("storage.db");
    if (changeAt == StorageMigrationCoordinator.Stage.ROWS_IMPORTED) {
      try (var db = StorageBackup.readOnly(target);
          var sql = db.createStatement();
          var version = sql.executeQuery("PRAGMA user_version")) {
        assertThat(version.next()).isTrue();
        assertThat(version.getInt(1)).isZero();
      }
      try (var db = StorageBackup.readOnly(target);
          var sql = db.createStatement();
          var tables =
              sql.executeQuery("SELECT name FROM sqlite_schema WHERE name='storage_migrations'")) {
        assertThat(tables.next()).isFalse();
      }
    } else {
      assertThat(target).doesNotExist();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"memory.db-wal", "state/missing.db-wal"})
  void emptyOrphanWalIsRejected(String location) throws Exception {
    Path wal = root.resolve(location);
    Files.createDirectories(wal.getParent());
    Files.createFile(wal);
    assertThatThrownBy(() -> StorageBackup.hasSources(root))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("orphan");
  }

  @Test
  void directoryInPlaceOfWalIsRejected() throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Files.createDirectory(root.resolve("memory.db-wal"));
    assertThatThrownBy(() -> StorageBackup.hasSources(root))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("Unsupported SQLite WAL");
  }

  @Test
  void specialWalIsRejectedBeforeOpen() throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Path wal = Files.createFile(root.resolve("memory.db-wal"));
    var attributes = mock(BasicFileAttributes.class);
    when(attributes.isOther()).thenReturn(true);
    try (var ignored =
        mockStatic(
            Files.class,
            call -> {
              if (wal.equals(call.getArgument(0))) {
                if (call.getMethod().getName().equals("readAttributes")) return attributes;
                if (call.getMethod().getName().equals("newInputStream"))
                  throw new AssertionError("Special WAL was opened");
              }
              return call.callRealMethod();
            })) {
      assertThatThrownBy(() -> StorageBackup.hasSources(root)).isInstanceOf(IOException.class);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void walSymbolicLinkIsRejected(boolean targetExists) throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Path target = root.resolve("sidecar");
    if (targetExists) Files.createFile(target);
    try {
      Files.createSymbolicLink(root.resolve("memory.db-wal"), target);
    } catch (IOException | UnsupportedOperationException unavailable) {
      assumeTrue(false, "This host cannot create symbolic links: " + unavailable);
    }
    assertThatThrownBy(() -> StorageBackup.hasSources(root)).isInstanceOf(IOException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"readAttributes", "newInputStream", "read"})
  void unreadableEmptyWalStopsTheScan(String failAt) throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Path wal = Files.createFile(root.resolve("memory.db-wal"));
    var denied = new AccessDeniedException(wal.toString(), null, failAt);
    try (var ignored =
        mockStatic(
            Files.class,
            call -> {
              if (!wal.equals(call.getArgument(0))) return call.callRealMethod();
              String method = call.getMethod().getName();
              if (method.equals(failAt)) throw denied;
              if (method.equals("newInputStream") && failAt.equals("read"))
                return new InputStream() {
                  @Override
                  public int read() throws IOException {
                    throw denied;
                  }
                };
              return call.callRealMethod();
            })) {
      assertThatThrownBy(() -> StorageBackup.hasSources(root)).isSameAs(denied);
    }
  }

  @Test
  void unconfirmedWalAbsenceStopsTheScan() throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Path wal = root.resolve("memory.db-wal");
    var missing = new NoSuchFileException(wal.toString());
    try (var ignored =
        mockStatic(
            Files.class,
            call -> {
              if (wal.equals(call.getArgument(0))) {
                if (call.getMethod().getName().equals("readAttributes")) throw missing;
                if (call.getMethod().getName().equals("notExists")) return false;
              }
              return call.callRealMethod();
            })) {
      assertThatThrownBy(() -> StorageBackup.hasSources(root)).isInstanceOf(IOException.class);
    }
  }

  @Test
  void walDisappearingBeforeOpenStopsTheScan() throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Path wal = Files.createFile(root.resolve("memory.db-wal"));
    try (var ignored =
        mockStatic(
            Files.class,
            call -> {
              if (wal.equals(call.getArgument(0))
                  && call.getMethod().getName().equals("newInputStream")) Files.delete(wal);
              return call.callRealMethod();
            })) {
      assertThatThrownBy(() -> StorageBackup.hasSources(root))
          .isInstanceOf(NoSuchFileException.class);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"grow", "truncate", "delete", "replace"})
  void walChangesDuringReadStopTheScan(String change) throws Exception {
    createDatabase(root.resolve("memory.db"), "DELETE");
    Path wal = root.resolve("memory.db-wal");
    Files.write(wal, change.equals("grow") ? new byte[0] : new byte[] {1});
    try (var ignored =
        mockStatic(
            Files.class,
            call -> {
              if (!wal.equals(call.getArgument(0))
                  || !call.getMethod().getName().equals("newInputStream"))
                return call.callRealMethod();
              assertThat((Object[]) call.getRawArguments()[1]).contains(LinkOption.NOFOLLOW_LINKS);
              byte[] contents;
              try (var stream = (InputStream) call.callRealMethod()) {
                contents = stream.readAllBytes();
              }
              return new FilterInputStream(new ByteArrayInputStream(contents)) {
                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                  int count = super.read(buffer, offset, length);
                  if (count == -1) {
                    switch (change) {
                      case "grow" -> Files.write(wal, new byte[] {2});
                      case "truncate" -> Files.write(wal, new byte[0]);
                      case "delete" -> Files.delete(wal);
                      case "replace" -> {
                        Path replacement = Files.write(root.resolve("replacement"), new byte[] {2});
                        Files.setLastModifiedTime(replacement, FileTime.fromMillis(1_000_000_000));
                        Files.move(replacement, wal, StandardCopyOption.REPLACE_EXISTING);
                      }
                      default -> throw new AssertionError(change);
                    }
                  }
                  return count;
                }
              };
            })) {
      assertThatThrownBy(() -> StorageBackup.hasSources(root)).isInstanceOf(IOException.class);
    }
  }

  private static void createDatabase(Path database, String mode) throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + database);
        var sql = db.createStatement()) {
      sql.execute("PRAGMA journal_mode=" + mode);
      sql.execute("CREATE TABLE facts(value TEXT)");
      sql.execute("INSERT INTO facts VALUES('old')");
    }
  }
}
