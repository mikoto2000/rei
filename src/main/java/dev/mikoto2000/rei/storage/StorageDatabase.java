package dev.mikoto2000.rei.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.mikoto2000.rei.persistence.SqliteSaveBudget;
import java.io.IOException;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * データ保存の共通処理に必要な保存データベースを扱う。
 *
 * <p>Independent commits through one serialized application writer per data directory.
 */
public final class StorageDatabase {
  /** ページを小さくしても自動checkpointの目安は従来の約4 MiBを維持する。 */
  static final int WAL_TARGET_BYTES = 4096 * 1000;

  private static final int BUSY_TIMEOUT_MILLIS = 5000;

  /** 保存や受け渡しに用いるデータ形式の変換。 */
  public static final ObjectMapper JSON =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

  /** データ保存の共通処理に必要な書き込み先状態を扱う。 */
  private static final class WriterState {
    final ReentrantLock writerLock = new ReentrantLock();

    /** 処理中に再利用するデータベース接続。 */
    Connection retained;

    java.nio.channels.FileLock grantOwner;
    final java.util.concurrent.ConcurrentHashMap<String, GrantPolicy> grantPolicies =
        new java.util.concurrent.ConcurrentHashMap<>();

    volatile Path planWitnessDirectory;
    final java.util.concurrent.atomic.AtomicReference<ParentBoot> parentBoot =
        new java.util.concurrent.atomic.AtomicReference<>();

    /** アプリケーションが接続を保持しているか。 */
    volatile boolean keepOpen;

    /** 書き込みトランザクションへの再入を拒否するための状態。 */
    boolean transaction;

    /** 読み取り接続の貸し借りだけを保護し、SQL実行中は保持しない。 */
    private final Object readerLock = new Object();

    /** 待機中の読み取り接続は一つだけ保持する。 */
    Connection reader;

    /** 再起動をまたいで貸出中の接続を再利用しないための所有者。 */
    Object readerOwner;
  }

  /** 書き込み先一覧。 */
  private static final ConcurrentHashMap<Path, WriterState> WRITERS = new ConcurrentHashMap<>();

  /** ファイル。 */
  private final Path file;

  /** 状態。 */
  private final WriterState state;

  /** データ保存の共通処理に必要な作業を扱う。 */
  @FunctionalInterface
  public interface Work<T> {
    /** データ保存の共通処理の操作を実行する。 */
    T run(Connection connection)
        throws IOException, NoSuchAlgorithmException, SQLException, InterruptedException;
  }

  @FunctionalInterface
  interface WorkRunner {
    <T> T run(Work<T> work);
  }

  /** 指定された値や利用先を使って、StorageDatabaseを初期化する。 */
  public StorageDatabase(Path root) {
    file = root.toAbsolutePath().normalize().resolve("storage.db");
    state = WRITERS.computeIfAbsent(file, p -> new WriterState());
    read(connection -> null);
  }

  /** Read the versioned context selection only after the startup gate has prepared storage. */
  public String contextSelection(String scope) {
    return new ContextSelectionStorage(this).read(scope);
  }

  public static void recordContextSourceGap(
      Connection connection, String scope, long safe, long position, String source, String reason)
      throws SQLException, IOException {
    ContextSelectionStorage.recordGap(connection, scope, safe, position, source, reason);
  }

  public long contextSelectionSourceThrough(String scope) {
    return new ContextSelectionStorage(this).sourceThrough(scope);
  }

  /** Legacy positions are inventory metadata, never successful selection positions. */
  public long legacyContextThrough(String relativePath) {
    return new ContextSelectionStorage(this).legacyThrough(relativePath);
  }

  /** Commit the opaque selection record, position, rebuild state and source protection together. */
  public void commitContextSelection(
      String scope,
      long expectedRevision,
      long revision,
      long through,
      String record,
      String legacyPath,
      String state,
      java.util.Map<String, String> conversations,
      Runnable verifySources) {
    commitContextSelection(
        scope,
        expectedRevision,
        revision,
        through,
        record,
        legacyPath,
        state,
        conversations,
        verifySources,
        () -> {});
  }

  /**
   * Selection-specific optional, repeatable validity guard. It must not perform storage work. Other
   * transaction callers keep their original API.
   */
  public void commitContextSelection(
      String scope,
      long expectedRevision,
      long revision,
      long through,
      String record,
      String legacyPath,
      String state,
      java.util.Map<String, String> conversations,
      Runnable verifySources,
      Runnable beforeCommit) {
    new ContextSelectionStorage(this)
        .commit(
            scope,
            expectedRevision,
            revision,
            through,
            record,
            legacyPath,
            state,
            conversations,
            verifySources,
            beforeCommit);
  }

  /**
   * A live managed account needs an independent installation witness outside the restored data
   * directory.
   */
  public boolean usePlanCredentialDirectory(Path credentials) {
    if (credentials == null || !credentials.isAbsolute()) return false;
    var directory = credentials.toAbsolutePath().normalize().resolve("delegation-witnesses");
    if (directory.startsWith(file.getParent())) return false;
    return withWriterLock(() -> {
      if (state.planWitnessDirectory != null && !directory.equals(state.planWitnessDirectory))
        return false;
      state.planWitnessDirectory = directory;
      return true;
    });
  }

  static void grantOwner(Path root, java.nio.channels.FileLock owner, boolean opening) {
    var shared =
        WRITERS.computeIfAbsent(
            root.toAbsolutePath().normalize().resolve("storage.db"), p -> new WriterState());
    shared.writerLock.lock();
    try {
      if (opening) shared.grantOwner = owner;
      else if (shared.grantOwner == owner) {
        shared.grantOwner = null;
        shared.grantPolicies.clear();
      }
    } finally {
      shared.writerLock.unlock();
    }
  }

  java.util.Map<String, GrantPolicy> grantPolicies() {
    return state.grantPolicies;
  }

  void requireGrantOwner() {
    state.writerLock.lock();
    try {
      if (state.grantOwner == null || !state.grantOwner.isValid())
        throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.OWNERSHIP_UNAVAILABLE);
      var boot = state.parentBoot.get();
      if (boot != null) boot.verify();
    } finally {
      state.writerLock.unlock();
    }
  }

  public boolean ownsInstallation(
      dev.mikoto2000.rei.toolcontract.ParentCommands.Authority expected) {
    return expected != null && state.parentBoot.get() == expected;
  }

  java.util.concurrent.atomic.AtomicReference<ParentBoot> parentBoot() {
    return state.parentBoot;
  }

  Path storageFile() {
    return file;
  }

  Path planWitnessDirectory() {
    return state.planWitnessDirectory != null
        ? state.planWitnessDirectory
        : java.util.Objects.requireNonNull(file.getParent())
            .resolve(".storage/plan-route-witnesses");
  }

  /** 同じ保存先への書き込みと関連する処理を一続きに実行する。 */
  public <T> T withWriterLock(Supplier<T> action) {
    state.writerLock.lock();
    try {
      return action.get();
    } finally {
      state.writerLock.unlock();
    }
  }

  /** 戻り値のない処理を保存先への書き込みと直列化する。 */
  public void withWriterLock(Runnable action) {
    state.writerLock.lock();
    try {
      action.run();
    } finally {
      state.writerLock.unlock();
    }
  }

  /** 必要な対象を利用できるよう、保存データベースの利用を開始する。 */
  private Connection open(boolean readOnly) throws java.io.IOException, SQLException {
    return open(readOnly, false);
  }

  private Connection open(boolean readOnly, boolean callerDeadline)
      throws IOException, SQLException {
    StorageBackup.requireSafePath(file);
    String url =
        "jdbc:sqlite:" + file.toUri().toASCIIString() + (readOnly ? "?mode=ro" : "?mode=rw");
    Connection connection;
    if (callerDeadline) {
      var properties = new java.util.Properties();
      properties.setProperty(
          "busy_timeout",
          Integer.toString(SqliteSaveBudget.callerBusyTimeoutMillis(BUSY_TIMEOUT_MILLIS)));
      connection = DriverManager.getConnection(url, properties);
    } else {
      connection = DriverManager.getConnection(url);
    }
    boolean configured = false;
    try {
      try (var wait = callerDeadline ? SqliteSaveBudget.limitCallerLocks(connection) : null;
          var query = connection.createStatement()) {
        if (!callerDeadline) query.execute("PRAGMA busy_timeout=" + BUSY_TIMEOUT_MILLIS);
        if (!readOnly) {
          query.execute("PRAGMA synchronous=FULL");
          int pageSize;
          try (var rows = query.executeQuery("PRAGMA page_size")) {
            pageSize = rows.getInt(1);
          }
          query.execute("PRAGMA wal_autocheckpoint=" + Math.max(1, WAL_TARGET_BYTES / pageSize));
        }
        requireCurrentSchema(connection);
        if (!readOnly) GrantWriter.connect(connection);
      }
      configured = true;
      return connection;
    } finally {
      if (!configured) connection.close();
    }
  }

  /** SQLiteの共有接続を閉じるための所有権。 */
  interface WalLease extends AutoCloseable {
    @Override
    void close() throws SQLException;
  }

  /**
   * データ保存の共通処理で用いるkeepWal開始を返す。
   *
   * <p>Reuses the writer for the owning application's lifetime without retaining a read snapshot or
   * changing checkpoint/durability settings. Closing the last connection after every event
   * otherwise checkpoints and deletes the WAL. The startup gate must close this handle before
   * releasing its process lease.
   */
  WalLease keepWalOpen() throws java.io.IOException, SQLException {
    state.writerLock.lock();
    try {
      if (state.keepOpen)
        throw new IllegalStateException("Storage writer already has a lifetime owner");
      state.retained = open(false);
      synchronized (state.readerLock) {
        state.readerOwner = new Object();
        state.keepOpen = true;
      }
      return new WalLease() {
        /** 終了済み。 */
        private boolean closed;

        /** データ保存の共通処理で利用した資源や登録を解放し、利用を終了する。 */
        @Override
        public void close() throws SQLException {
          state.writerLock.lock();
          try {
            if (closed) return;
            closed = true;
            state.keepOpen = false;
            var connection = state.retained;
            state.retained = null;
            try {
              synchronized (state.readerLock) {
                state.readerOwner = null;
                var reader = state.reader;
                state.reader = null;
                if (reader != null) reader.close();
              }
            } finally {
              if (connection != null) connection.close();
            }
          } finally {
            state.writerLock.unlock();
          }
        }
      };
    } finally {
      state.writerLock.unlock();
    }
  }

  /** 条件を満たさない操作を拒否するため、現在データ形式の前提条件を確認する。 */
  private static void requireCurrentSchema(Connection connection) throws SQLException {
    try (var query = connection.createStatement();
        var rows = query.executeQuery("PRAGMA user_version")) {
      if (!rows.next() || rows.getInt(1) != StorageMigrationCoordinator.SCHEMA_VERSION)
        throw new SQLException("Storage startup gate has not prepared the supported schema");
    }
  }

  /** 指定された対象の内容を読み取り、後続の処理で参照できるようにする。 */
  public <T> T read(Work<T> work) {
    try (var reader = borrowReader()) {
      // 接続を再利用しても、パスと形式の検証は省略しない。
      if (reader.reused) {
        StorageBackup.requireSafePath(file);
        requireCurrentSchema(reader.connection);
      }
      T result = work.run(reader.connection);
      // 明示的なtransactionや失敗した接続を次の読み取りへ渡さない。
      reader.reusable = reader.connection.getAutoCommit();
      return result;
    } catch (IOException
        | NoSuchAlgorithmException
        | SQLException
        | InterruptedException
        | RuntimeException error) {
      throw new IllegalStateException("Cannot read SQLite storage", error);
    }
  }

  /** 同時読み取りや再入時は接続の空きを待たず、従来どおり別接続を使う。 */
  private ReaderLease borrowReader() throws java.io.IOException, SQLException {
    Connection connection = null;
    Object owner;
    synchronized (state.readerLock) {
      owner = state.readerOwner;
      if (state.keepOpen) {
        connection = state.reader;
        state.reader = null;
      }
    }
    return new ReaderLease(connection == null ? open(true) : connection, connection != null, owner);
  }

  /** SQL実行中に共有ロックを取らず、正常なautocommit接続だけを返却する。 */
  private final class ReaderLease implements AutoCloseable {
    private final Connection connection;
    private final boolean reused;
    private final Object owner;
    private boolean reusable;

    private ReaderLease(Connection connection, boolean reused, Object owner) {
      this.connection = connection;
      this.reused = reused;
      this.owner = owner;
    }

    @Override
    public void close() throws SQLException {
      synchronized (state.readerLock) {
        if (reusable && state.keepOpen && owner == state.readerOwner && state.reader == null) {
          state.reader = connection;
          return;
        }
      }
      connection.close();
    }
  }

  /** データ保存の共通処理で用いる一連の更新を返す。 */
  public <T> T transaction(Work<T> work) {
    return transactionGuarded(work, null);
  }

  <T> T transactionGuarded(Work<T> work, Runnable beforeCommit) {
    state.writerLock.lock();
    try {
      return runTransaction(work, beforeCommit, false);
    } finally {
      state.writerLock.unlock();
    }
  }

  <T> T transactionWithCallerDeadline(Work<T> work, Runnable beforeCommit) {
    boolean callerDeadline = SqliteSaveBudget.hasCallerDeadline();
    try {
      if (callerDeadline) {
        // Recheck Spring's deadline after a timed wait so expiration marks the caller
        // rollback-only.
        boolean acquired;
        do {
          acquired =
              state.writerLock.tryLock(
                  SqliteSaveBudget.callerRemainingMillis(), TimeUnit.MILLISECONDS);
        } while (!acquired);
      } else {
        state.writerLock.lockInterruptibly();
      }
    } catch (InterruptedException cancelled) {
      Thread.currentThread().interrupt();
      throw new CancellationException("SQLite save cancelled");
    }
    try {
      SqliteSaveBudget.checkActive();
      return runTransaction(work, beforeCommit, callerDeadline);
    } finally {
      state.writerLock.unlock();
    }
  }

  private <T> T runTransaction(Work<T> work, Runnable beforeCommit, boolean callerDeadline) {
    if (state.transaction)
      throw new IllegalStateException("Nested storage transactions are not supported");
    state.transaction = true;
    try {
      StorageBackup.requireSafePath(file);
      // An opening timeout is connection-local. Never park a cold, deadline-limited connection
      // in the shared writer slot; when already warm, restore its handler on exit.
      boolean retained = state.keepOpen && (!callerDeadline || state.retained != null);
      if (retained && state.retained == null) state.retained = open(false);
      var connection = retained ? state.retained : open(false, callerDeadline);
      var owned = retained ? null : connection;
      try (owned;
          var wait = callerDeadline ? SqliteSaveBudget.limitCallerLocks(connection) : null) {
        try {
          connection.setAutoCommit(false);
          if (callerDeadline) {
            // SQLite skips the busy handler when a read transaction cannot upgrade to writer.
            // Reserve the writer without changing a row before inspecting the schema.
            try (var reserve = connection.createStatement()) {
              reserve.executeUpdate("UPDATE stored_objects SET revision=revision WHERE 0");
            }
          }
          requireCurrentSchema(connection);
          T result = work.run(connection);
          if (beforeCommit != null) beforeCommit.run();
          connection.commit();
          return result;
        } catch (Exception | Error error) {
          try {
            connection.rollback();
          } catch (SQLException rollback) {
            error.addSuppressed(rollback);
            if (retained) {
              state.retained = null;
              try {
                connection.close();
              } catch (SQLException close) {
                error.addSuppressed(close);
              }
            }
          }
          throw error;
        }
      }
    } catch (IOException | NoSuchAlgorithmException | SQLException | InterruptedException error) {
      if (callerDeadline) SqliteSaveBudget.checkActive();
      throw new IllegalStateException("Cannot persist SQLite storage", error);
    } finally {
      state.transaction = false;
    }
  }

  /**
   * Activity本文とDBの確定中だけ、依頼元の停止割り込みから保存処理を分離する。
   *
   * <p>FileChannel.force is interruptible, but rolling back SQLite cannot undo a file append. Wait
   * for the entire commit/rollback before returning, preserving the caller's interrupt flag. Other
   * I/O and SQL failures still propagate; interrupted or changed files are never adopted.
   */
  <T> T activityTransaction(Work<T> work) {
    if (state.writerLock.isHeldByCurrentThread())
      throw new IllegalStateException("Activity commit cannot start inside a storage operation");
    var observation = StorageIoObservation.current();
    var commit =
        new java.util.concurrent.FutureTask<T>(() -> {
          var scope = observation == null ? null : observation.observe();
          try (scope) {
            return transaction(work);
          }
        });
    Thread.ofVirtual().name("rei-activity-commit").start(commit);
    boolean interrupted = false;
    try {
      while (true) {
        try {
          return commit.get();
        } catch (InterruptedException cancellation) {
          interrupted = true;
        } catch (java.util.concurrent.ExecutionException failure) {
          Throwable cause = failure.getCause();
          if (cause instanceof Error fatal) throw fatal;
          if (cause instanceof ArithmeticException overflow) throw overflow;
          if (cause instanceof IllegalArgumentException invalid) throw invalid;
          if (cause instanceof IllegalStateException stateFailure) throw stateFailure;
          if (cause instanceof java.io.UncheckedIOException ioFailure) throw ioFailure;
          throw new IllegalStateException("Cannot commit Activity storage", cause);
        }
      }
    } finally {
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  /**
   * データ保存の共通処理で用いる保守を返す。
   *
   * <p>Explicit maintenance statements such as VACUUM require autocommit.
   */
  <T> T maintenance(Work<T> work) {
    state.writerLock.lock();
    try {
      try (var connection = open(false)) {
        return work.run(connection);
      } catch (IOException | NoSuchAlgorithmException | SQLException | InterruptedException error) {
        throw new IllegalStateException(
            "SQLite maintenance failed; retry in another window", error);
      }
    } finally {
      state.writerLock.unlock();
    }
  }

  /**
   * データ保存の共通処理で用いる順序キーを返す。
   *
   * <p>SQLite BINARY compares UTF-8; this key preserves String.compareTo's UTF-16 ordering.
   */
  public static byte[] orderKey(String value) {
    byte[] result = new byte[Math.multiplyExact(value.length(), 2)];
    for (int i = 0; i < value.length(); i++) {
      result[2 * i] = (byte) (value.charAt(i) >>> 8);
      result[2 * i + 1] = (byte) value.charAt(i);
    }
    return result;
  }
}
