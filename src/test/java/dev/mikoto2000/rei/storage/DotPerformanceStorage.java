package dev.mikoto2000.rei.storage;

import java.io.IOException;
import java.nio.file.Path;

/** Uses the product's verified S backup for a stopped synthetic performance fixture. */
public final class DotPerformanceStorage {
  private DotPerformanceStorage() {}

  public static void backupAndRestore(Path storage, Path backup, Path restored) throws IOException {
    // Work on the disposable image so opening SQLite read-only cannot change its WAL footprint.
    Path image = storage.resolve("storage.db");
    try (var db =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + image.toUri().toASCIIString() + "?mode=rw");
        var statement = db.createStatement();
        var row = statement.executeQuery("PRAGMA journal_mode=DELETE")) {
      if (!row.next() || !"delete".equalsIgnoreCase(row.getString(1))) {
        throw new IOException("Expected a stopped rollback-journal image");
      }
    } catch (java.sql.SQLException error) {
      throw new IOException("Unable to close the scratch image WAL", error);
    }
    StorageBackup.copy(storage, backup);
    StorageBackup.verifySources(storage, backup);
    StorageBackup.verifyCopied(backup);
    StorageBackup.markVerified(backup);
    StorageBackup.restoreToEmptyDirectory(backup, restored);
  }
}
