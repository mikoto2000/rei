package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 保存移行処理の調整の結果と状態の契約を検証するテスト。 */
@Tag("integration")
class StorageMigrationCoordinatorTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** データ保存の共通処理で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void freshInstallInitializesAndRestartOnlyChecksVersion() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
      assertThat(migration.prepare().backup()).isNull();
    }
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().backup()).isNull();
    }
    assertThat(version(root.resolve("storage.db")))
        .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
  }

  /** データ保存の共通処理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void legacyDataIsBackedUpVerifiedAndNeverChanged() throws Exception {
    String legacy =
        "[{\"sessionId\":\"one\",\"projectId\":\"project\",\"title\":\"れい\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]";
    Files.writeString(root.resolve("sessions.json"), legacy);
    Path turns = Files.createDirectories(root.resolve("state/turns"));
    Files.writeString(
        turns.resolve(
            java.util.UUID.nameUUIDFromBytes(
                    "one".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                + ".json"),
        "[]");
    Path backup;
    try (var migration = new StorageMigrationCoordinator(root)) {
      backup = migration.prepare().backup();
    }
    assertThat(Files.readString(backup.resolve("files/sessions.json"))).isEqualTo(legacy);
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo(legacy);
    StorageBackup.verify(backup);
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().backup()).isNull();
    }
    try (var backups = Files.list(root.resolve(".storage/backups"))) {
      assertThat(backups.count()).isEqualTo(1);
    }
  }

  /** データ保存の共通処理で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void onlineBackupIncludesCommittedWalRowsAndRestoresToEmptyDirectory() throws Exception {
    Path database = root.resolve("memory-consolidation.db");
    try (var writer = DriverManager.getConnection("jdbc:sqlite:" + database);
        var statement = writer.createStatement()) {
      statement.execute("PRAGMA journal_mode=WAL");
      statement.execute("PRAGMA wal_autocheckpoint=0");
      statement.execute("CREATE TABLE facts(id INTEGER PRIMARY KEY,value TEXT)");
      statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
      String databaseHash = StorageBackup.hash(database);
      statement.execute("INSERT INTO facts VALUES(1,'WALにしかない行')");
      assertThat(Files.size(Path.of(database + "-wal"))).isPositive();
      assertThat(StorageBackup.hash(database)).isEqualTo(databaseHash);
      Path backup;
      try (var migration = new StorageMigrationCoordinator(root)) {
        backup = migration.prepare().backup();
      }
      assertCommittedWalRow(backup.resolve("files/memory-consolidation.db"));
      Path restored = root.resolve("restored");
      StorageBackup.restoreToEmptyDirectory(backup, restored);
      assertCommittedWalRow(restored.resolve("memory-consolidation.db"));
      assertThatThrownBy(() -> StorageBackup.restoreToEmptyDirectory(backup, restored))
          .isInstanceOf(IOException.class);
    }
  }

  /** 退避先と復元先の両方から、WAL にしかなかった行を確認する。 */
  private static void assertCommittedWalRow(Path database) throws SQLException {
    try (var copy = StorageBackup.readOnly(database);
        var query = copy.createStatement();
        var result = query.executeQuery("SELECT id, value FROM facts")) {
      assertThat(result.next()).isTrue();
      assertThat(result.getInt(1)).isEqualTo(1);
      assertThat(result.getString(2)).isEqualTo("WALにしかない行");
      assertThat(result.next()).isFalse();
    }
  }

  /** データ保存の共通処理で、入力や保存形式を契約に従って解釈し、情報を受け渡すことを確認する。 */
  @Test
  void memoryDatabaseIsSnapshottedBeforeOrdinaryStartupCanAlterItsSchema() throws Exception {
    Path database = root.resolve("memory.db");
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + database);
        var statement = db.createStatement()) {
      statement.execute(
          "CREATE TABLE SPRING_AI_CHAT_MEMORY(conversation_id TEXT,content TEXT,type TEXT,timestamp TEXT)");
      statement.execute("INSERT INTO SPRING_AI_CHAT_MEMORY VALUES('会話','記憶','USER','2026-01-01')");
    }
    String original = StorageBackup.hash(database);
    Path backup;
    try (var migration = new StorageMigrationCoordinator(root)) {
      backup = migration.prepare().backup();
    }
    assertThat(backup).isNotNull();
    assertThat(backup.resolve("files/memory.db")).exists();
    assertThat(StorageBackup.hash(database)).isEqualTo(original);
    try (var db = StorageBackup.readOnly(backup.resolve("files/memory.db"));
        var statement = db.createStatement();
        var rows = statement.executeQuery("SELECT content FROM SPRING_AI_CHAT_MEMORY")) {
      assertThat(rows.next()).isTrue();
      assertThat(rows.getString(1)).isEqualTo("記憶");
    }
  }

  /** データ保存の共通処理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void sqliteHeaderWithoutDatabaseExtensionStillIncludesWalRows() throws Exception {
    Path database = Files.createDirectories(root.resolve("state")).resolve("cache.snapshot");
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + database);
        var statement = db.createStatement()) {
      statement.execute("PRAGMA journal_mode=WAL");
      statement.execute("PRAGMA wal_autocheckpoint=0");
      statement.execute("CREATE TABLE facts(value TEXT)");
      statement.execute("INSERT INTO facts VALUES('拡張子なしの記憶')");
      Path backup;
      try (var migration = new StorageMigrationCoordinator(root)) {
        backup = migration.prepare().backup();
      }
      try (var copy = StorageBackup.readOnly(backup.resolve("files/state/cache.snapshot"));
          var query = copy.createStatement();
          var rows = query.executeQuery("SELECT value FROM facts")) {
        assertThat(rows.next()).isTrue();
        assertThat(rows.getString(1)).isEqualTo("拡張子なしの記憶");
      }
    }
  }

  /** データ保存の共通処理で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void newerSchemaIsRejectedWithoutTouchingLegacyData() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var statement = db.createStatement()) {
      statement.execute("PRAGMA user_version=99");
    }
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migration::prepare)
          .isInstanceOf(IOException.class)
          .hasMessageContaining("newer");
    }
    assertThat(version(root.resolve("storage.db"))).isEqualTo(99);
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
    assertThat(root.resolve(".storage/backups")).doesNotExist();
  }

  /** 確認済み退避先について、作業状況を復元することを確認する。 */
  @Test
  void verifiedBackupRestoresActivityAndQuarantineAlongsideDatabaseWithoutAdoptingOldLogs()
      throws Exception {
    Path log = root.resolve("logs/activity.jsonl"),
        archive = root.resolve("logs/activity-archives/" + UUID.randomUUID() + ".jsonl"),
        quarantine = root.resolve(".storage/quarantine/" + UUID.randomUUID() + "/0.body");
    Files.createDirectories(archive.getParent());
    Files.createDirectories(quarantine.getParent());
    Files.writeString(log, "legacy unchanged");
    Files.writeString(archive, "closed diagnostic");
    Files.writeString(quarantine, "quarantined body");
    Path backup;
    try (var migration = new StorageMigrationCoordinator(root)) {
      backup = migration.prepare().backup();
    }
    StorageBackup.verify(backup);
    Path restored = root.resolve("restore-test");
    StorageBackup.restoreToEmptyDirectory(backup, restored);
    assertThat(Files.readString(restored.resolve(root.relativize(log))))
        .isEqualTo("legacy unchanged");
    assertThat(Files.readString(restored.resolve(root.relativize(archive))))
        .isEqualTo("closed diagnostic");
    assertThat(Files.readString(restored.resolve(root.relativize(quarantine))))
        .isEqualTo("quarantined body");
    assertThat(new RetentionPlanner(new StorageObjectRegistry(root)).status(null).objects())
        .isEmpty();
  }

  /** 両方退避先一覧を維持することを確認する。 */
  @Test
  void corruptedBackupStopsBeforeSchemaSwitchAndRetryKeepsBothBackups() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.COPIED)
                Files.writeString(backup.resolve("files/sessions.json"), "corrupt");
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(root.resolve("storage.db")).doesNotExist();
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
    try (var backups = Files.list(root.resolve(".storage/backups"))) {
      assertThat(backups.count()).isEqualTo(2);
    }
  }

  /** データ保存の共通処理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void sourceChangedDuringBackupCannotBeAcceptedAsConsistent() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.COPIED)
                Files.writeString(root.resolve("sessions.json"), "[{}]");
            })) {
      assertThatThrownBy(migration::prepare)
          .isInstanceOf(IOException.class)
          .hasMessageContaining("changed");
    }
    assertThat(root.resolve("storage.db")).doesNotExist();
  }

  /** データ保存の共通処理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void backupChangedAfterVerificationIsRecheckedBeforeSwitch() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.APPLYING)
                Files.writeString(backup.resolve("files/sessions.json"), "corrupt");
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(root.resolve("storage.db")).doesNotExist();
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
  }

  /** データ保存の共通処理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void diskFailureAndInterruptedApplyAreRetriedWithoutSuccessMarker() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.COPIED)
                throw new IOException("disk full");
            })) {
      assertThatThrownBy(migration::prepare).hasMessageContaining("disk full");
    }
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.APPLYING)
                throw new InterruptedException("interrupted");
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(root.resolve("storage.db")).doesNotExist();
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
  }

  /** 排他利用権について、別の処理の調整を受け付けないことを確認する。 */
  @Test
  void exclusiveLeaseRejectsAnotherCoordinatorAndReleasesOnClose() throws Exception {
    try (var first = new StorageMigrationCoordinator(root)) {
      first.prepare();
      assertThatThrownBy(() -> new StorageMigrationCoordinator(root))
          .isInstanceOf(StorageInUseException.class)
          .hasMessageContaining("Storage is owned by another application");
    }
    try (var next = new StorageMigrationCoordinator(root)) {
      assertThat(next.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
  }

  /** データ保存の共通処理で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void failureAfterSchemaWritesRollsBackBeforeRetry() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage.name().equals("SCHEMA_WRITTEN"))
                throw new SQLException("injected SQLite write failure");
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(version(root.resolve("storage.db"))).isZero();
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var query = db.createStatement();
        var rows =
            query.executeQuery(
                "SELECT count(*) FROM sqlite_schema WHERE name='storage_migrations'")) {
      rows.next();
      assertThat(rows.getInt(1)).isZero();
    }
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
  }

  /** データ保存の共通処理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void backupMetadataIsBoundedEvenWhenItsJsonRemainsValid() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    Path backup;
    try (var migration = new StorageMigrationCoordinator(root)) {
      backup = migration.prepare().backup();
    }
    Path marker = backup.resolve("verified.json");
    Files.writeString(marker, " ".repeat(70000) + Files.readString(marker));
    assertThatThrownBy(() -> StorageBackup.verify(backup))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("metadata");
  }

  /** データ保存の共通処理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void orphanWalIsNotSilentlyOmittedFromBackup() throws Exception {
    Path state = Files.createDirectories(root.resolve("state"));
    Files.writeString(state.resolve("missing.db-wal"), "unresolved");
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migration::prepare)
          .isInstanceOf(IOException.class)
          .hasMessageContaining("orphan");
    }
    assertThat(root.resolve("storage.db")).doesNotExist();
  }

  /** 複製について、失敗情報なし初期化を書き込むことを確認する。 */
  @Test
  void copyWriteFailureDoesNotInitializeOrModifySource() throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.COPYING)
                Files.createDirectories(backup.resolve("files/sessions.json"));
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(root.resolve("storage.db")).doesNotExist();
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
  }

  /** データ保存の共通処理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void unknownUnversionedDatabaseIsNeverOverwritten() throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var query = db.createStatement()) {
      query.execute("CREATE TABLE foreign_data(value TEXT)");
      query.execute("INSERT INTO foreign_data VALUES('preserve')");
    }
    String before = StorageBackup.hash(root.resolve("storage.db"));
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migration::prepare).hasMessageContaining("Unknown tables");
    }
    assertThat(StorageBackup.hash(root.resolve("storage.db"))).isEqualTo(before);
    assertThat(version(root.resolve("storage.db"))).isZero();
  }

  /** データ保存の共通処理で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void negativeSchemaVersionIsRejectedBeforeChangingDatabaseOrMakingBackups() throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var query = db.createStatement()) {
      query.execute("CREATE TABLE foreign_data(value TEXT)");
      query.execute("INSERT INTO foreign_data VALUES('preserve')");
      query.execute("PRAGMA user_version=-1");
    }
    String original = StorageBackup.hash(root.resolve("storage.db"));
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(StorageBackup.hash(root.resolve("storage.db"))).isEqualTo(original);
    assertThat(root.resolve(".storage/backups")).doesNotExist();
  }

  /** 利用権を解放することを確認する。 */
  @Test
  void forcedProcessTerminationReleasesLeaseAndRetriesVerifiedButUnappliedBackup()
      throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    String executable =
        Path.of(
                System.getProperty("java.home"),
                "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java")
            .toString();
    Path arguments = root.resolve("child-jvm.args");
    String classpath =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    Files.writeString(
        arguments,
        "-cp\n"
            + javaArgument(classpath)
            + "\n"
            + StorageMigrationCrashWorker.class.getName()
            + "\n"
            + javaArgument(root.toString())
            + "\n");
    var child = new ProcessBuilder(executable, "@" + arguments).redirectErrorStream(true).start();
    try {
      var ready =
          java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try (var reader = child.inputReader()) {
              String line;
              while ((line = reader.readLine()) != null) if (line.equals("APPLYING")) return true;
              return false;
            } catch (IOException error) {
              throw new java.io.UncheckedIOException(error);
            }
          });
      assertThat(ready.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThatThrownBy(() -> new StorageMigrationCoordinator(root))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("another");
    } finally {
      child.destroyForcibly();
      assertThat(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
    assertThat(root.resolve("storage.db")).exists();
    assertThat(Files.readString(root.resolve(".storage/migration-state.json")))
        .contains("APPLYING");
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
    try (var backups = Files.list(root.resolve(".storage/backups"))) {
      assertThat(backups.count()).isEqualTo(2);
    }
  }

  /** データ保存の共通処理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {1, 2, 3})
  void hotJournalFromOwnedInterruptedMigrationIsRecoveredBeforeVersionProbe(int interruptedTarget)
      throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.APPLYING)
                throw new IOException("interrupt before database creation");
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    Path stateFile = root.resolve(".storage/migration-state.json");
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var state =
        (com.fasterxml.jackson.databind.node.ObjectNode)
            mapper.readTree(Files.readString(stateFile));
    state.put("targetVersion", interruptedTarget);
    Files.writeString(stateFile, mapper.writeValueAsString(state));
    var child = startHotJournalWorker();
    try {
      var ready =
          java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try (var reader = child.inputReader()) {
              String line;
              while ((line = reader.readLine()) != null) if (line.equals("SPILLED")) return true;
              return false;
            } catch (IOException error) {
              throw new java.io.UncheckedIOException(error);
            }
          });
      assertThat(ready.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    } finally {
      child.destroyForcibly();
      assertThat(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
    assertThat(root.resolve("storage.db-journal")).exists();
    // The ordinary read-only probe cannot resolve this hot journal on its own.
    assertThatThrownBy(
            () -> {
              try (var db = StorageBackup.readOnly(root.resolve("storage.db"));
                  var query = db.createStatement()) {
                query.executeQuery("PRAGMA user_version");
              }
            })
        .isInstanceOf(SQLException.class);
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThat(migration.prepare().schemaVersion())
          .isEqualTo(StorageMigrationCoordinator.SCHEMA_VERSION);
    }
    assertThat(Files.readString(root.resolve("sessions.json"))).isEqualTo("[]");
    try (var db = StorageBackup.readOnly(root.resolve("storage.db"));
        var query = db.createStatement();
        var rows = query.executeQuery("SELECT count(*) FROM sqlite_schema WHERE name='partial'")) {
      rows.next();
      assertThat(rows.getInt(1)).isZero();
    }
  }

  /** データ保存の共通処理で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "missing-state",
        "corrupt-backup",
        "future-schema",
        "negative-schema",
        "future-migration-state"
      })
  void unsafeHotJournalRecoveryIsRefusedWithoutModifyingDatabaseOrJournal(String kind)
      throws Exception {
    Files.writeString(root.resolve("sessions.json"), "[]");
    var backup = new java.util.concurrent.atomic.AtomicReference<Path>();
    try (var migration =
        new StorageMigrationCoordinator(
            root,
            (stage, path) -> {
              if (stage == StorageMigrationCoordinator.Stage.APPLYING) {
                backup.set(path);
                throw new IOException("interrupt");
              }
            })) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    var child = startHotJournalWorker();
    try {
      var ready =
          java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try (var reader = child.inputReader()) {
              String line;
              while ((line = reader.readLine()) != null) if (line.equals("SPILLED")) return true;
              return false;
            } catch (IOException error) {
              throw new java.io.UncheckedIOException(error);
            }
          });
      assertThat(ready.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    } finally {
      child.destroyForcibly();
      assertThat(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
    if (kind.equals("missing-state")) Files.delete(root.resolve(".storage/migration-state.json"));
    if (kind.equals("corrupt-backup"))
      Files.writeString(backup.get().resolve("files/sessions.json"), "corrupt");
    if (kind.equals("future-migration-state")) {
      Path file = root.resolve(".storage/migration-state.json");
      var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
      var state =
          (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(Files.readString(file));
      state.put("targetVersion", 99);
      Files.writeString(file, mapper.writeValueAsString(state));
    }
    if (kind.equals("future-schema"))
      try (var file = new java.io.RandomAccessFile(root.resolve("storage.db").toFile(), "rw")) {
        file.seek(60);
        file.writeInt(99);
      }
    if (kind.equals("negative-schema"))
      try (var file = new java.io.RandomAccessFile(root.resolve("storage.db").toFile(), "rw")) {
        file.seek(60);
        file.writeInt(-1);
      }
    String databaseHash = StorageBackup.hash(root.resolve("storage.db")),
        journalHash = StorageBackup.hash(root.resolve("storage.db-journal"));
    try (var migration = new StorageMigrationCoordinator(root)) {
      assertThatThrownBy(migration::prepare).isInstanceOf(IOException.class);
    }
    assertThat(StorageBackup.hash(root.resolve("storage.db"))).isEqualTo(databaseHash);
    assertThat(StorageBackup.hash(root.resolve("storage.db-journal"))).isEqualTo(journalHash);
  }

  /** {@code startHotJournalWorker} の条件を再現するための補助情報を返す。 */
  private Process startHotJournalWorker() throws Exception {
    Path arguments = root.resolve("hot-journal-child.args");
    String classpath =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    Files.writeString(
        arguments,
        "-cp\n"
            + javaArgument(classpath)
            + "\n"
            + StorageMigrationCrashWorker.class.getName()
            + "\n"
            + javaArgument(root.toString())
            + "\nhot-journal\n");
    return new ProcessBuilder(
            Path.of(
                    System.getProperty("java.home"),
                    "bin",
                    System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java")
                .toString(),
            "@" + arguments)
        .redirectErrorStream(true)
        .start();
  }

  /** {@code javaArgument} の条件を再現するための補助情報を返す。 */
  private static String javaArgument(String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  /** {@code version} の条件を再現するための補助情報を返す。 */
  static int version(Path path) throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + path);
        var statement = db.createStatement();
        var result = statement.executeQuery("PRAGMA user_version")) {
      result.next();
      return result.getInt(1);
    }
  }
}
