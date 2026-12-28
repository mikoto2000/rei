package dev.mikoto2000.rei.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 保存移行の複数の処理を調整する。
 *
 * <p>Runs before ordinary Spring beans. The instance holds a process lease until application
 * shutdown.
 */
public final class StorageMigrationCoordinator implements AutoCloseable {
  /** データ形式形式のバージョン。 */
  public static final int SCHEMA_VERSION = 43;

  /** データ保存の共通処理における段階の選択肢。 */
  public enum Stage {
    /** 内容を複製中の段階。 */
    COPYING,
    /** 複製済み。 */
    COPIED,
    /** 確認済み。 */
    VERIFIED,
    /** 変更を反映中の段階。 */
    APPLYING,
    /** ページ配置を照合済みで、schema更新前の段階。 */
    PAGES_REPACKED,
    /** データ形式WRITTEN。 */
    SCHEMA_WRITTEN,
    /** 行一覧取り込んだ内容。 */
    ROWS_IMPORTED,
    /** 完了。 */
    COMPLETE
  }

  /** データ保存の共通処理に必要な再開用の記録を扱う。 */
  @FunctionalInterface
  interface Checkpoint {
    /** データ保存の共通処理に関するreachedを処理する。 */
    void reached(Stage stage, Path backup) throws IOException, InterruptedException, SQLException;
  }

  /**
   * データ保存の共通処理で受け渡す結果を表す。
   *
   * @param schemaVersion データ形式形式のバージョン
   * @param backup 退避先
   */
  public record Result(int schemaVersion, Path backup) {}

  /** 作業ルート。 */
  private final Path root;

  /** チャネル。 */
  private final FileChannel channel;

  /** 利用権。 */
  private final FileLock lease;

  /** 再開用の記録。 */
  private final Checkpoint checkpoint;

  /** 準備済み。 */
  private Result prepared;

  /** 終了済み。 */
  private boolean closed;

  /** 取得元形式のバージョン。 */
  private int sourceVersion;

  /** main統合前に配布したページ配置のみのversion 17を識別する。 */
  private boolean legacyPageLayout17;

  /** データ保存の共通処理を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public StorageMigrationCoordinator(Path root) throws IOException {
    this(root, (stage, backup) -> {});
  }

  /** 指定された値や利用先を使って、StorageMigrationCoordinatorを初期化する。 */
  StorageMigrationCoordinator(Path supplied, Checkpoint checkpoint) throws IOException {
    root = supplied.toAbsolutePath().normalize();
    this.checkpoint = checkpoint;
    StorageBackup.requireSafePath(root);
    Files.createDirectories(root.resolve(".storage"));
    StorageBackup.requireSafePath(root.resolve(".storage/instance.lock"));
    channel =
        FileChannel.open(
            root.resolve(".storage/instance.lock"),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE);
    FileLock acquired;
    try {
      acquired = channel.tryLock();
    } catch (IOException | OverlappingFileLockException error) {
      var conflict = new StorageInUseException(root, error);
      try {
        channel.close();
      } catch (IOException closeFailure) {
        conflict.addSuppressed(closeFailure);
      }
      throw conflict;
    }
    if (acquired == null) {
      channel.close();
      throw new StorageInUseException(root, null);
    }
    lease = acquired;
  }

  /** データ保存の共通処理で用いる準備を返す。 */
  public Result prepare() throws IOException {
    return prepare(true);
  }

  synchronized Result prepare(boolean reportFailureOnConsole) throws IOException {
    if (closed) throw new IOException("Storage migration lease is closed");
    if (prepared != null) return prepared;
    int version = version();
    sourceVersion = version;
    if (version < 0)
      throw new IOException(
          "Unsupported negative storage schema version: " + version + "; source retained");
    if (version > SCHEMA_VERSION)
      throw new IOException("Storage schema is newer than this application: " + version);
    if (version == SCHEMA_VERSION) {
      verifyReady();
      StorageDatabase.grantOwner(root, lease, true);
      return prepared = new Result(version, null);
    }
    if (version > 0) verifyReady(version);
    Path backup = null;
    Stage stage = Stage.COPYING;
    try (var progress = new StorageMigrationProgress(version, SCHEMA_VERSION)) {
      if (StorageBackup.hasSources(root)) {
        backup =
            root.resolve(".storage/backups")
                .resolve(Instant.now().toEpochMilli() + "-" + UUID.randomUUID());
        journal(stage, backup);
        checkpoint.reached(stage, backup);
        progress.step("バックアップを作成中");
        StorageBackup.copy(root, backup);
        stage = Stage.COPIED;
        checkpoint.reached(stage, backup);
        progress.step("バックアップの整合性を確認中");
        StorageBackup.verifyCopied(backup);
        StorageBackup.verifySources(root, backup);
        StorageBackup.markVerified(backup);
        StorageBackup.verify(backup);
        stage = Stage.VERIFIED;
        journal(stage, backup);
        checkpoint.reached(stage, backup);
      }
      stage = Stage.APPLYING;
      journal(stage, backup);
      checkpoint.reached(stage, backup);
      progress.step("保存データを移行中");
      if (backup != null) {
        StorageBackup.verify(backup);
        StorageBackup.verifySources(root, backup);
      }
      initialize(backup);
      stage = Stage.COMPLETE;
      journal(stage, backup);
      checkpoint.reached(stage, backup);
      progress.step("保存データの更新が完了しました");
      StorageDatabase.grantOwner(root, lease, true);
      return prepared = new Result(SCHEMA_VERSION, backup);
    } catch (IOException
        | InterruptedException
        | java.security.NoSuchAlgorithmException
        | SQLException
        | RuntimeException error) {
      if (reportFailureOnConsole) {
        System.err.printf(
            "[storage] 保存データの更新を停止しました（stage=%s）。詳細は起動ログを確認してください。backup=%s%n", stage, backup);
      }
      org.slf4j.LoggerFactory.getLogger(getClass())
          .error(
              "Storage startup stopped: root={}, stage={}, backup={}. Old source data retained; stop other writers and retry. Failure type: {}",
              root,
              stage,
              backup,
              error.getClass().getSimpleName());
      if (error instanceof IOException io) throw io;
      throw new IOException(
          "Storage initialization failed at " + stage + "; source retained; backup=" + backup,
          error);
    }
  }

  /** データ保存の共通処理で用いる形式のバージョンを返す。 */
  private int version() throws IOException {
    Path database = root.resolve("storage.db");
    StorageBackup.requireSafePath(database);
    if (Files.notExists(database, LinkOption.NOFOLLOW_LINKS)) return 0;
    try (var db = StorageBackup.readOnly(database);
        var query = db.createStatement();
        var rows = query.executeQuery("PRAGMA user_version")) {
      rows.next();
      return rows.getInt(1);
    } catch (SQLException error) {
      if (error instanceof org.sqlite.SQLiteException sqlite
          && sqlite.getResultCode() == org.sqlite.SQLiteErrorCode.SQLITE_READONLY_ROLLBACK) {
        recoverOwnedJournal(database);
        try (var db = StorageBackup.readOnly(database);
            var query = db.createStatement();
            var rows = query.executeQuery("PRAGMA user_version")) {
          rows.next();
          return rows.getInt(1);
        } catch (SQLException retry) {
          throw new IOException("Cannot read storage version after journal recovery", retry);
        }
      }
      throw new IOException("Cannot read storage schema version; normal startup stopped", error);
    }
  }

  /**
   * 処理を継続できる状態に戻すため、自分が所有する対象Journalを復旧する。
   *
   * <p>RW recovery is limited to our interrupted target; legacy databases are never opened RW here.
   */
  private void recoverOwnedJournal(Path database) throws IOException {
    StorageBackup.requireSafePath(Path.of(database + "-journal"));
    var state =
        new ObjectMapper()
            .readTree(StorageBackup.metadata(root.resolve(".storage/migration-state.json")));
    int originalVersion = state.path("sourceVersion").asInt(-1);
    int interruptedTarget = state.path("targetVersion").asInt(-1);
    if (interruptedTarget < 1
        || interruptedTarget > SCHEMA_VERSION
        || originalVersion < 0
        || originalVersion >= interruptedTarget
        || !state.path("stage").asText().equals("APPLYING"))
      throw new IOException(
          "Hot journal is not from a recognized interrupted storage migration; normal startup stopped");
    try (var input = Files.newInputStream(database, LinkOption.NOFOLLOW_LINKS)) {
      byte[] header = input.readNBytes(64);
      // A newly spilled database can still have a sparse header. Fail closed on a
      // newer version field even when the interrupted header is not yet complete.
      if (header.length == 64) {
        int headerVersion = java.nio.ByteBuffer.wrap(header).getInt(60);
        if (headerVersion < 0 || headerVersion > SCHEMA_VERSION)
          throw new IOException(
              "Interrupted storage header is newer or unsupported by this application");
      }
    }
    String relative = state.path("backup").asText();
    boolean existed = state.path("databaseExisted").asBoolean(true);
    if (relative.isEmpty()) {
      if (existed || originalVersion != 0)
        throw new IOException("Interrupted storage database has no verified backup");
    } else {
      Path backup = root.resolve(relative).normalize();
      if (Path.of(relative).isAbsolute() || !backup.startsWith(root.resolve(".storage/backups")))
        throw new IOException("Unsafe migration recovery backup path");
      StorageBackup.verify(backup);
      Path original = backup.resolve("files/storage.db");
      StorageBackup.requireSafePath(original);
      if (Files.exists(original, LinkOption.NOFOLLOW_LINKS) != existed)
        throw new IOException(
            "Interrupted storage backup does not match original database identity");
      if (existed)
        try (var db = StorageBackup.readOnly(original);
            var query = db.createStatement()) {
          try (var rows = query.executeQuery("PRAGMA user_version")) {
            rows.next();
            if (rows.getInt(1) != originalVersion)
              throw new IOException("Unsupported source version for journal recovery");
          }
          if (originalVersion == 0)
            try (var rows =
                query.executeQuery(
                    "SELECT count(*) FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'")) {
              rows.next();
              if (rows.getLong(1) != 0)
                throw new IOException("Cannot recover an unknown unversioned database");
            }
          else
            try (var versionQuery =
                db.prepareStatement("SELECT status FROM storage_migrations WHERE version=?")) {
              versionQuery.setInt(1, originalVersion);
              try (var rows = versionQuery.executeQuery()) {
                if (!rows.next() || !"COMPLETE".equals(rows.getString(1)))
                  throw new IOException("Original storage version has no completion marker");
              }
            }
        } catch (SQLException error) {
          throw new IOException("Cannot validate interrupted migration's original database", error);
        }
    }
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + database);
        var query = db.createStatement();
        var rows = query.executeQuery("PRAGMA user_version")) {
      rows.next();
      if (rows.getInt(1) > SCHEMA_VERSION)
        throw new IOException("Recovered storage schema is newer than this application");
    } catch (SQLException error) {
      throw new IOException(
          "Owned SQLite journal recovery failed; source and backup retained", error);
    }
  }

  /** 要求された条件を満たすか判断するため、準備完了を確認する。 */
  private void verifyReady() throws IOException {
    verifyReady(SCHEMA_VERSION);
  }

  /** 要求された条件を満たすか判断するため、準備完了を確認する。 */
  private void verifyReady(int version) throws IOException {
    try (var db = StorageBackup.readOnly(root.resolve("storage.db"))) {
      verifyReadyTables(db, version);
      if (version == 17) {
        boolean briefingExists;
        try (var sql = db.createStatement();
            var rows =
                sql.executeQuery(
                    "SELECT count(*) FROM sqlite_schema WHERE type='table' AND name='secretary_briefings'")) {
          briefingExists = rows.getInt(1) != 0;
        }
        if (!briefingExists && isLegacyPageLayout17(db)) legacyPageLayout17 = true;
        else SecretaryBriefingMigration.verify(db);
      }
    } catch (SQLException error) {
      throw new IOException("Storage schema is not a verified completed schema", error);
    }
  }

  /** 起動とオフライン診断で同じ接続内の完了印・表・発行制約を検査する。旧版17の物理配置の例外は起動時だけ扱う。 */
  static void verifyReadyTables(java.sql.Connection db, int version)
      throws SQLException, IOException {
    try (var query = db.prepareStatement("SELECT status FROM storage_migrations WHERE version=?")) {
      query.setInt(1, version);
      try (var rows = query.executeQuery()) {
        if (!rows.next() || !"COMPLETE".equals(rows.getString(1)))
          throw new IOException("Storage schema has no completed migration marker");
      }
      if (version >= 2)
        try (var schema = db.createStatement()) {
          schema
              .executeQuery(
                  "SELECT session_id,project_id,created_seconds,created_nanos,updated_sort_seconds,updated_sort_nanos,id_order,record,revision FROM sessions LIMIT 0")
              .close();
          schema
              .executeQuery(
                  "SELECT project_id,conversation_key,ordinal,run_id,run_order,created_seconds,created_nanos,status,source,source_id,record FROM turns LIMIT 0")
              .close();
          schema
              .executeQuery(
                  "SELECT path,source_sha256,records,row_sha256 FROM storage_imports LIMIT 0")
              .close();
          schema
              .executeQuery(
                  "SELECT project_id,conversation_key,path FROM storage_turn_sources LIMIT 0")
              .close();
        }
      if (version >= 3) ReferenceMigration.verify(db);
      if (version >= 4) EventMigration.verify(db);
      if (version >= 5) RetentionExecutionMigration.verify(db);
      if (version >= 6) ConversationAdmissionMigration.verify(db);
      if (version >= 7) McpStorageMigration.verify(db);
      if (version >= 8) DotStorageMigration.verify(db);
      if (version >= 9) ReviewCoverageMigration.verify(db);
      if (version >= 10) ReviewRuntimeMigration.verify(db);
      if (version >= 11) SecretaryMigration.verify(db);
      if (version >= 12) SecretaryFollowupMigration.verify(db);
      if (version >= 13) SecretaryOrchestrationMigration.verify(db);
      if (version >= 14) SecretaryAutonomyMigration.verify(db);
      if (version >= 15) SecretaryConnectionsMigration.verify(db);
      if (version >= 16) LifeContextMigration.verify(db);
      if (version >= 19) ReadingStateMigration.verify(db);
      if (version >= 20) DurableTaskMigration.verify(db);
      if (version >= 21) DurableWorkMigration.verify(db);
      if (version >= 22) RawResultCapacityMigration.verify(db);
      if (version >= 23) AutonomousDraftMigration.verify(db);
      if (version >= 24) AutonomousPublicSourcesMigration.verify(db);
      if (version >= 25) AutonomousRegenerationMigration.verify(db);
      if (version >= 26) AutonomousPublicationMigration.verify(db);
      if (version >= 27) AutonomousNotificationMigration.verify(db);
      if (version >= 28) DelegationExecutionMigration.verify(db);
      if (version >= 29) DelegationSnapshotMigration.verify(db);
      if (version >= 30) PlanDispatchOwnershipMigration.verify(db);
      if (version >= 31) PlanShellMigration.verify(db);
      if (version >= 32) AppServerMigration.verify(db);
      if (version >= 33) CopilotMigration.verify(db);
      if (version >= 34) CodexCliJournal.verify(db);
      if (version >= 35) ClaudeCodeJournal.verify(db);
      if (version >= 36) ParentSchema.verify(db);
      if (version >= 37) GrantSchema.verify(db);
      if (version >= 38) GrantWriter.verify(db);
      if (version >= 39) DotWriter.verify(db);
      if (version >= 40) HostSchema.verify(db);
      if (version >= 41) ContextSelectionMigration.verify(db);
      if (version >= 42) ContextSourceReconciliation.verify(db);
      if (version > 17) SecretaryBriefingMigration.verify(db);
    }
  }

  /** 以前の検証用JARの完了記録と1 KiB配置が揃う場合だけ互換経路を認める。 */
  private boolean isLegacyPageLayout17(java.sql.Connection db) throws IOException, SQLException {
    try (var sql = db.createStatement();
        var rows = sql.executeQuery("PRAGMA page_size")) {
      if (rows.getInt(1) != StoragePageLayout.PAGE_BYTES) return false;
    }
    var state =
        new ObjectMapper()
            .readTree(StorageBackup.metadata(root.resolve(".storage/migration-state.json")));
    int source = state.path("sourceVersion").asInt(-1);
    return state.path("targetVersion").asInt(-1) == 17
        && source >= 0
        && source < 17
        && "COMPLETE".equals(state.path("stage").asText());
  }

  /** 要求された条件を満たすか判断するため、現在準備完了形式のバージョンを確認する。 */
  synchronized void verifyCurrentReadyVersion() throws IOException {
    if (closed) throw new IOException("Storage migration lease is closed");
    int current = version();
    if (current > SCHEMA_VERSION)
      throw new IOException("Storage schema is newer than this application: " + current);
    if (current != SCHEMA_VERSION)
      throw new IOException("Storage schema changed while an application lease is active");
    verifyReady();
  }

  /** データ保存の共通処理に関する初期化を処理する。 */
  private void initialize(Path backup)
      throws IOException,
          InterruptedException,
          java.security.NoSuchAlgorithmException,
          SQLException {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var statement = db.createStatement()) {
      statement.execute("PRAGMA synchronous=FULL");
      db.setAutoCommit(false);
      // Refuse an unknown target before changing even its persistent journal mode.
      if (sourceVersion == 0)
        try (var rows =
            statement.executeQuery(
                "SELECT count(*) FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'")) {
          rows.next();
          if (rows.getLong(1) != 0)
            throw new IOException("Unknown tables in unversioned storage database");
        }
      db.setAutoCommit(true);
      // 通常beanの起動前・排他leaseと検証済みバックアップの下で一度だけ実行する。
      if (sourceVersion < 18) {
        StoragePageLayout.apply(db, root.resolve("storage.db"));
        checkpoint.reached(Stage.PAGES_REPACKED, backup);
      }
      try (var mode = statement.executeQuery("PRAGMA journal_mode=WAL")) {
        if (!mode.next() || !"wal".equalsIgnoreCase(mode.getString(1)))
          throw new IOException("Cannot enable concurrent history reads");
      }
      db.setAutoCommit(false);
      try {
        // A version-zero DB must be empty; never overwrite an unknown application's database.
        if (sourceVersion == 0)
          try (var rows =
              statement.executeQuery(
                  "SELECT count(*) FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'")) {
            rows.next();
            if (rows.getLong(1) != 0)
              throw new IOException("Unknown tables in unversioned storage database");
          }
        if (sourceVersion == 0)
          statement.execute(
              "CREATE TABLE storage_migrations(version INTEGER PRIMARY KEY,status TEXT NOT NULL CHECK(status='COMPLETE'),backup TEXT,completed TEXT NOT NULL)");
        checkpoint.reached(Stage.SCHEMA_WRITTEN, backup);
        if (sourceVersion < 2) SessionTurnMigration.apply(db, root);
        if (sourceVersion < 3) ReferenceMigration.apply(db, root);
        if (sourceVersion < 4) EventMigration.apply(db, root);
        if (sourceVersion < 5) RetentionExecutionMigration.apply(db);
        if (sourceVersion < 6) ConversationAdmissionMigration.apply(db);
        if (sourceVersion < 7) McpStorageMigration.apply(db);
        if (sourceVersion < 8) DotStorageMigration.apply(db);
        if (sourceVersion < 9) ReviewCoverageMigration.apply(db);
        if (sourceVersion < 10) ReviewRuntimeMigration.apply(db);
        if (sourceVersion < 11) SecretaryMigration.apply(db);
        if (sourceVersion < 12) SecretaryFollowupMigration.apply(db);
        if (sourceVersion < 13) SecretaryOrchestrationMigration.apply(db);
        if (sourceVersion < 14) SecretaryAutonomyMigration.apply(db);
        if (sourceVersion < 15) SecretaryConnectionsMigration.apply(db);
        if (sourceVersion < 16) LifeContextMigration.apply(db);
        if (sourceVersion < 17 || legacyPageLayout17) SecretaryBriefingMigration.apply(db);
        if (sourceVersion < 19) ReadingStateMigration.apply(db);
        if (sourceVersion < 20) DurableTaskMigration.apply(db);
        if (sourceVersion < 21) DurableWorkMigration.apply(db);
        if (sourceVersion < 22) RawResultCapacityMigration.apply(db);
        if (sourceVersion < 23) AutonomousDraftMigration.apply(db);
        if (sourceVersion < 24) AutonomousPublicSourcesMigration.apply(db);
        if (sourceVersion < 25) AutonomousRegenerationMigration.apply(db);
        if (sourceVersion < 26) AutonomousPublicationMigration.apply(db);
        if (sourceVersion < 27) AutonomousNotificationMigration.apply(db);
        if (sourceVersion < 28) DelegationExecutionMigration.apply(db);
        if (sourceVersion < 29) DelegationSnapshotMigration.apply(db);
        if (sourceVersion < 30) PlanDispatchOwnershipMigration.apply(db);
        if (sourceVersion < 31) PlanShellMigration.apply(db, sourceVersion == 0 && backup == null);
        if (sourceVersion < 32) AppServerMigration.apply(db);
        if (sourceVersion < 33) CopilotMigration.apply(db);
        if (sourceVersion < 34) CodexCliJournal.migrate(db);
        if (sourceVersion < 35) ClaudeCodeJournal.migrate(db);
        if (sourceVersion < 36) ParentSchema.migrate(db);
        GrantWriter.connect(db);
        if (sourceVersion < 37) GrantSchema.migrate(db);
        if (sourceVersion < 38) GrantWriter.migrate(db);
        if (sourceVersion < 39) DotWriter.migrate(db);
        if (sourceVersion < 40) HostSchema.migrate(db);
        if (sourceVersion < 43) ContextSelectionMigration.apply(db, root);
        checkpoint.reached(Stage.ROWS_IMPORTED, backup);
        if (backup != null) {
          StorageBackup.verify(backup);
          StorageBackup.verifyLegacySources(root, backup);
        }
        try (var insert =
            db.prepareStatement("INSERT INTO storage_migrations VALUES(?, 'COMPLETE', ?, ?)")) {
          insert.setString(2, backup == null ? null : root.relativize(backup).toString());
          insert.setString(3, Instant.now().toString());
          for (int version = sourceVersion + 1; version <= SCHEMA_VERSION; version++) {
            insert.setInt(1, version);
            insert.executeUpdate();
          }
        }
        statement.execute("PRAGMA user_version=" + SCHEMA_VERSION);
        db.commit();
      } catch (IOException
          | InterruptedException
          | java.security.NoSuchAlgorithmException
          | SQLException
          | RuntimeException error) {
        db.rollback();
        throw error;
      }
    }
  }

  /** データ保存の共通処理に関するjournalを処理する。 */
  private void journal(Stage stage, Path backup) throws IOException {
    StorageBackup.writeAtomic(
        root.resolve(".storage/migration-state.json"),
        new ObjectMapper()
            .writeValueAsBytes(
                Map.of(
                    "targetVersion",
                    SCHEMA_VERSION,
                    "sourceVersion",
                    sourceVersion,
                    "databaseExisted",
                    Files.exists(root.resolve("storage.db"), LinkOption.NOFOLLOW_LINKS),
                    "stage",
                    stage.name(),
                    "backup",
                    backup == null ? "" : root.relativize(backup).toString(),
                    "updated",
                    Instant.now().toString())));
  }

  /** データ保存の共通処理で利用した資源や登録を解放し、利用を終了する。 */
  @Override
  public synchronized void close() throws IOException {
    if (!closed) {
      closed = true;
      try {
        StorageDatabase.grantOwner(root, lease, false);
        lease.release();
      } finally {
        channel.close();
      }
    }
  }
}
