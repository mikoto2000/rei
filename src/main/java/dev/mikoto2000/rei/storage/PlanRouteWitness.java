package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** Append-only local witness outside both SQLite backups. A missing match closes dispatch. */
final class PlanRouteWitness {
  private final Path directory;

  PlanRouteWitness(Path directory, String scope) throws IOException {
    if (!scope.matches("(?:plan|copilot)-[a-f0-9]{64}"))
      throw new IllegalArgumentException("Invalid provider account");
    this.directory = directory.resolve(scope);
    StorageBackup.requireSafePath(this.directory);
  }

  private boolean recorded(String name) throws IOException {
    var path = directory.resolve(name);
    StorageBackup.requireSafePath(path);
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return false;
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Unreadable route witness");
    return true;
  }

  private void mark(String key, String value) throws IOException {
    Files.createDirectories(directory);
    var path = directory.resolve(key);
    StorageBackup.requireSafePath(path);
    if (!recorded(key))
      Files.writeString(
          path,
          value,
          StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE,
          StandardOpenOption.SYNC);
    if (!Files.readString(path).equals(value))
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
  }

  void permitLegacy(boolean alreadyOwned) throws IOException {
    if (recorded("managed") && (!alreadyOwned || !recorded("retired")))
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    mark("legacy", "legacy");
  }

  void activate(Connection db, String scope, String installation, boolean existing)
      throws IOException, SQLException {
    if (recorded("legacy") || recorded("retired") || recorded("managed") != existing)
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    mark("managed", installation);
    checkHistory(db, scope);
  }

  void issue(String installation, String operation) throws IOException {
    if (!recorded("managed")
        || !Files.readString(directory.resolve("managed")).equals(installation)
        || recorded("retired")) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    mark("op-" + UUID.fromString(operation), "issued");
  }

  void retire(Connection db, String scope) throws IOException, SQLException {
    checkHistory(db, scope);
    mark("retired", "retired");
  }

  private void checkHistory(Connection db, String scope) throws SQLException, IOException {
    try (var entries = Files.newDirectoryStream(directory, "op-*");
        var sql =
            db.prepareStatement(
                """
                SELECT 1 FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                WHERE a.exposure_scope=? AND o.id=?
                """)) {
      for (var entry : entries) {
        sql.setString(1, scope);
        sql.setString(
            2, java.util.Objects.requireNonNull(entry.getFileName()).toString().substring(3));
        try (var row = sql.executeQuery()) {
          if (!row.next()) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
        }
      }
    }
  }
}
