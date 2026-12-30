package dev.mikoto2000.rei.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.sqlite.BusyHandler;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteDataSource;
import org.sqlite.SQLiteErrorCode;

/** Monotonic lock-wait and retry budget for an independent SQLite save. */
public final class SqliteSaveBudget {
  private static final int MAX_ATTEMPTS = 3;
  private static final long TOTAL = TimeUnit.SECONDS.toNanos(6);
  private static final long LOCK_SLICE = TimeUnit.SECONDS.toNanos(2);
  private static final long POLL = TimeUnit.MILLISECONDS.toNanos(10);

  private static final ScopedValue<CallerDeadline> CALLER_DEADLINE = ScopedValue.newInstance();
  private static final ScopedValue<BooleanSupplier> CANCELLATION = ScopedValue.newInstance();
  private static final BooleanSupplier NEVER_CANCELLED = () -> false;

  public static void withCancellation(BooleanSupplier cancelled, Runnable work) {
    var previous = cancellationToken();
    ScopedValue.where(CANCELLATION, () -> previous.getAsBoolean() || cancelled.getAsBoolean())
        .run(work);
  }

  /** Capture the live cancellation check for work that finishes outside the current scope. */
  public static BooleanSupplier cancellationToken() {
    return CANCELLATION.orElse(NEVER_CANCELLED);
  }

  public static boolean isCancelled() {
    return Thread.currentThread().isInterrupted() || cancellationToken().getAsBoolean();
  }

  private record CallerDeadline(long millis, Runnable check) {}

  public static <T> T withCallerDeadline(
      long millis, Runnable check, java.util.function.Supplier<T> work) {
    return ScopedValue.where(CALLER_DEADLINE, new CallerDeadline(millis, check)).call(work::get);
  }

  private final long started = System.nanoTime();
  private long attemptDeadline;
  private int attempts;

  public static void checkActive() {
    if (isCancelled())
      throw new java.util.concurrent.CancellationException("SQLite save cancelled");
    if (CALLER_DEADLINE.isBound()) CALLER_DEADLINE.get().check().run();
  }

  public void beginAttempt() {
    checkActive();
    ++attempts;
    long now = System.nanoTime();
    attemptDeadline = now + Math.max(0, Math.min(LOCK_SLICE, TOTAL - (now - started)));
  }

  public Connection open(DataSource source) throws SQLException {
    if (source instanceof SQLiteDataSource sqlite && source.getClass() == SQLiteDataSource.class) {
      // Apply before driver connection initialization can acquire a database lock.
      var properties = new java.util.Properties();
      properties.putAll(sqlite.getConfig().toProperties());
      var config = new SQLiteConfig(properties);
      int configured = config.getBusyTimeout();
      int remaining =
          (int)
              TimeUnit.NANOSECONDS.toMillis(
                  Math.max(0, remainingWait(started + TOTAL, callerDeadline())));

      config.setBusyTimeout(Math.min(configured, remaining));
      var connectionSource = new SQLiteDataSource(config);
      connectionSource.setUrl(sqlite.getUrl());
      var connection = connectionSource.getConnection();
      try {
        connection.unwrap(SQLiteConnection.class).getDatabase().busy_timeout(configured);
        return connection;
      } catch (SQLException | RuntimeException failure) {
        try {
          connection.close();
        } catch (SQLException close) {
          failure.addSuppressed(close);
        }
        throw failure;
      }
    }
    return source.getConnection();
  }

  @FunctionalInterface
  public interface LockWait extends AutoCloseable {
    @Override
    void close() throws SQLException;
  }

  public LockWait limitLocks(Connection connection, boolean readBack) throws SQLException {
    return limit(
        connection,
        readBack ? started + TOTAL : attemptDeadline,
        callerDeadline(),
        SqliteSaveBudget::isCancelled);
  }

  private static long callerDeadline() {
    return CALLER_DEADLINE.isBound() ? CALLER_DEADLINE.get().millis() : Long.MAX_VALUE;
  }

  public static boolean hasCallerDeadline() {
    return callerDeadline() != Long.MAX_VALUE;
  }

  /** Remaining caller time for writer acquisition and native SQLite lock waits. */
  public static long callerRemainingMillis() {
    checkActive();
    return Math.max(0, callerDeadline() - System.currentTimeMillis());
  }

  /** Apply the remaining caller time before opening a connection that may acquire SQLite locks. */
  public static int callerBusyTimeoutMillis(int configured) {
    return (int) Math.min(configured, callerRemainingMillis());
  }

  /**
   * Enforce the caller deadline during SQLite lock waits on a connection owned by another store.
   */
  public static LockWait limitCallerLocks(Connection connection) throws SQLException {
    return limit(
        connection, System.nanoTime() + TOTAL, callerDeadline(), SqliteSaveBudget::isCancelled);
  }

  public static LockWait limitOuterCommit(
      Connection connection, long outerDeadlineMillis, BooleanSupplier cancelled)
      throws SQLException {
    return limit(connection, System.nanoTime() + TOTAL, outerDeadlineMillis, cancelled);
  }

  private static LockWait limit(
      Connection connection, long deadline, long outerDeadlineMillis, BooleanSupplier cancelled)
      throws SQLException {
    checkActive();
    SQLiteConnection sqlite =
        connection instanceof SQLiteConnection nativeConnection
            ? nativeConnection
            : connection.unwrap(SQLiteConnection.class);
    int previousTimeout;
    try (var statement = connection.createStatement();
        var row = statement.executeQuery("PRAGMA busy_timeout")) {
      if (!row.next()) throw new SQLException("SQLite busy timeout unavailable");
      previousTimeout = row.getInt(1);
    }
    long now = System.nanoTime();
    long lockDeadline =
        now + Math.max(0, Math.min(deadline - now, TimeUnit.MILLISECONDS.toNanos(previousTimeout)));
    BusyHandler.setHandler(
        sqlite,
        new BusyHandler() {
          @Override
          protected int callback(int entered) {
            long remaining = remainingWait(lockDeadline, outerDeadlineMillis);
            if (remaining <= 0 || cancelled.getAsBoolean()) return 0;
            return pause(Math.min(remaining, POLL))
                    && !cancelled.getAsBoolean()
                    && remainingWait(lockDeadline, outerDeadlineMillis) > 0
                ? 1
                : 0;
          }
        });
    return () -> sqlite.getDatabase().busy_timeout(previousTimeout);
  }

  private static long remainingWait(long deadline, long outerDeadlineMillis) {
    return Math.min(
        deadline - System.nanoTime(),
        TimeUnit.MILLISECONDS.toNanos(outerDeadlineMillis - System.currentTimeMillis()));
  }

  /** Preserve SQLite failure classification without carrying JDBC text or suppressed failures. */
  public static SQLException safeCause(Throwable failure) {
    return switch (sqlCause(failure)) {
      case org.sqlite.SQLiteException sqlite ->
          new org.sqlite.SQLiteException("SQLite save rejected", sqlite.getResultCode());
      case SQLException sql -> new SQLException("SQLite save rejected", null, sql.getErrorCode());
      case null -> null;
    };
  }

  public boolean retry(Throwable failure) {
    if (attempts >= MAX_ATTEMPTS || isCancelled() || !isTransientBusy(sqlCause(failure)))
      return false;
    long delay = TimeUnit.MILLISECONDS.toNanos(25L * attempts);
    long deadline = started + TOTAL;
    return delay < remainingWait(deadline, callerDeadline())
        && pause(delay)
        && !isCancelled()
        && remainingWait(deadline, callerDeadline()) > 0;
  }

  private static boolean isTransientBusy(SQLException failure) {
    if (failure == null) return false;
    return switch (SQLiteErrorCode.getErrorCode(code(failure))) {
      case SQLITE_BUSY, SQLITE_BUSY_RECOVERY, SQLITE_BUSY_TIMEOUT -> true;
      default -> false;
    };
  }

  public void logFailure(Logger log, String stage, Throwable failure, String outcome) {
    var sql = sqlCause(failure);
    var cause = sql == null ? failure.getCause() : sql;
    log.warn(
        "SQLite save failed stage={} exceptionType={} causeType={} sqliteCode={} attempt={} elapsedMillis={} outcome={}",
        stage,
        failure.getClass().getName(),
        cause == null ? null : cause.getClass().getName(),
        sql == null ? null : code(sql),
        attempts,
        TimeUnit.NANOSECONDS.toMillis(elapsed()),
        outcome);
  }

  private static int code(SQLException failure) {
    return failure instanceof org.sqlite.SQLiteException sqlite
        ? sqlite.getResultCode().code
        : failure.getErrorCode();
  }

  private long elapsed() {
    return System.nanoTime() - started;
  }

  private static boolean pause(long nanos) {
    try {
      TimeUnit.NANOSECONDS.sleep(nanos);
      return true;
    } catch (InterruptedException cancelled) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** The primary exception and its JDBC chain only. Cleanup failures cannot trigger retries. */
  private static SQLException sqlCause(Throwable failure) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    var pending = new ArrayDeque<Throwable>();
    pending.add(failure);
    SQLException found = null;
    while (!pending.isEmpty() && seen.size() < 32) {
      var current = pending.removeFirst();
      if (!seen.add(current)) continue;
      if (current instanceof InterruptedException
          || current instanceof java.util.concurrent.CancellationException) return null;
      if (current instanceof SQLException sql) {
        if (sql.getErrorCode() != 0) return sql;
        if (found == null) found = sql;
        if (sql.getNextException() != null) pending.addLast(sql.getNextException());
      }
      if (current.getCause() != null) pending.addFirst(current.getCause());
    }
    return found;
  }
}
