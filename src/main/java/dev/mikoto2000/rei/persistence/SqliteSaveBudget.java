package dev.mikoto2000.rei.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.sqlite.BusyHandler;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteDataSource;

/** Monotonic lock-wait and retry budget for an independent SQLite save. */
public final class SqliteSaveBudget {
  private static final int MAX_ATTEMPTS = 3;
  private static final long TOTAL = TimeUnit.SECONDS.toNanos(6);
  private static final long LOCK_SLICE = TimeUnit.SECONDS.toNanos(2);
  private static final long POLL = TimeUnit.MILLISECONDS.toNanos(10);

  private final long started = System.nanoTime();
  private long attemptDeadline;
  private int attempts;

  public void beginAttempt() {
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
      config.setBusyTimeout(0);
      var connectionSource = new SQLiteDataSource(config);
      connectionSource.setUrl(sqlite.getUrl());
      return connectionSource.getConnection();
    }
    return source.getConnection();
  }

  @FunctionalInterface
  public interface LockWait extends AutoCloseable {
    @Override
    void close() throws SQLException;
  }

  public LockWait limitLocks(Connection connection, boolean readBack) throws SQLException {
    SQLiteConnection sqlite =
        connection instanceof SQLiteConnection nativeConnection
            ? nativeConnection
            : connection.unwrap(SQLiteConnection.class);
    int previousTimeout = sqlite.getBusyTimeout();
    long deadline = readBack ? started + TOTAL : attemptDeadline;
    BusyHandler.setHandler(
        sqlite,
        new BusyHandler() {
          @Override
          protected int callback(int entered) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || Thread.currentThread().isInterrupted()) return 0;
            return pause(Math.min(remaining, POLL)) && deadline - System.nanoTime() > 0 ? 1 : 0;
          }
        });
    return () -> sqlite.setBusyTimeout(previousTimeout);
  }

  public boolean retry(Throwable failure) {
    var cause = sqlCause(failure);
    if (cause == null
        || (code(cause) & 0xff) != 5
        || attempts >= MAX_ATTEMPTS
        || Thread.currentThread().isInterrupted()) return false;
    long delay = TimeUnit.MILLISECONDS.toNanos(25L * attempts);
    return delay < TOTAL - elapsed() && pause(delay) && elapsed() < TOTAL;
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
