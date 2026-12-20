package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class ContextSelectionMigrationTest {
  @TempDir Path root;

  @Test
  void interruptedInventoryRollsBackAndRetryDoesNotDuplicateOrAlterOldSources() throws Exception {
    Path summaries = Files.createDirectories(root.resolve("state/context/summaries"));
    String key =
        UUID.nameUUIDFromBytes("chat".getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    String original =
        "{\"summary\":\"invented completion\",\"throughSequence\":10,\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
    Path file = summaries.resolve(key + ".json");
    Files.writeString(file, original);
    Files.writeString(
        root.resolve("sessions.json"),
        "[{\"sessionId\":\"chat\",\"projectId\":\"project\",\"title\":\"legacy\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]");
    try (var gate =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.ROWS_IMPORTED)
                throw new java.io.IOException("fixture interruption");
            })) {
      assertThatThrownBy(gate::prepare).isInstanceOf(java.io.IOException.class);
    }
    assertThat(Files.readString(file)).isEqualTo(original);
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      new StorageDatabase(root)
          .read(db -> {
            try (var q = db.createStatement();
                var rows =
                    q.executeQuery(
                        "SELECT scope,legacy_through,status FROM context_selection_legacy")) {
              assertThat(rows.next()).isTrue();
              assertThat(rows.getString(1)).isEqualTo("chat");
              assertThat(rows.getLong(2)).isEqualTo(10);
              assertThat(rows.getString(3)).isEqualTo("PENDING");
              assertThat(rows.next()).isFalse();
            }
            try (var q = db.createStatement();
                var rows = q.executeQuery("SELECT count(*) FROM context_selections")) {
              assertThat(rows.getInt(1)).isZero();
            }
            return null;
          });
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      assertThat(gate.prepare().backup()).isNull();
    }
    assertThat(Files.readString(file)).isEqualTo(original);
  }

  @Test
  void schemaFortyUpgradeBacksUpOldScopeAndLeavesUnknownHashesUnresolved() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
    }
    try (var db =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var q = db.createStatement()) {
      q.execute("DROP TABLE context_selections");
      q.execute("DROP TABLE context_selection_legacy");
      q.execute("DELETE FROM storage_migrations WHERE version>=41");
      q.execute("PRAGMA user_version=40");
    }
    String project = UUID.randomUUID().toString();
    var summaries =
        Files.createDirectories(
            root.resolve("projects").resolve(project).resolve("state/context/summaries"));
    var old = summaries.resolve(UUID.randomUUID() + ".json");
    Files.writeString(old, "{\"summary\":\"unverifiable\",\"throughSequence\":99}");
    Path globalLog =
        Files.createDirectories(root.resolve("conversations")).resolve("2026-01-01.jsonl");
    Files.writeString(
        globalLog,
        "{\"conversationId\":\"chat\",\"speaker\":\"user\",\"content\":\"original root text\",\"sequence\":1}\n");
    Path projectLog =
        Files.createDirectories(root.resolve("projects").resolve(project).resolve("conversations"))
            .resolve("2026-01-01.jsonl");
    Files.writeString(
        projectLog,
        "{\"conversationId\":\"project:"
            + project
            + ":chat:fixture\",\"speaker\":\"user\",\"content\":\"original project text\",\"sequence\":1}\n");
    try (var gate = new StorageMigrationCoordinator(root)) {
      var backup = gate.prepare().backup();
      assertThat(backup).isNotNull();
      assertThat(backup.resolve("files").resolve(root.relativize(old))).exists();
      assertThat(Files.readString(backup.resolve("files").resolve(root.relativize(globalLog))))
          .isEqualTo(Files.readString(globalLog));
      assertThat(Files.readString(backup.resolve("files").resolve(root.relativize(projectLog))))
          .isEqualTo(Files.readString(projectLog));
      new StorageDatabase(root)
          .read(db -> {
            try (var q = db.createStatement();
                var rows = q.executeQuery("SELECT scope,status FROM context_selection_legacy")) {
              assertThat(rows.next()).isTrue();
              assertThat(rows.getString(1)).isNull();
              assertThat(rows.getString(2)).isEqualTo("UNRESOLVED");
            }
            return null;
          });
    }
    assertThat(old).exists();
  }
}
