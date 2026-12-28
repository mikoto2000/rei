package dev.mikoto2000.rei.llm.discovery;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.sqlite.BusyHandler;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteException;

/** Bounds SQLite contention for the discovery UPSERT, including waits inside the driver. */
final class ToolDiscoverySave {
  private static final String UPSERT =
      "INSERT INTO tool_discovery_runs(run,project,root,session,metadata)"
          + " VALUES(?,?,?,?,?) ON CONFLICT(run) DO UPDATE SET"
          + " metadata=excluded.metadata WHERE project=excluded.project AND"
          + " root=excluded.root AND session=excluded.session";
  private static final int MAX_ATTEMPTS = 3;
  private static final long BUSY_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(25);
  private static final long RETRY_DELAY_NANOS = TimeUnit.MILLISECONDS.toNanos(25);

  private final DataSource source;
  private final JdbcTemplate jdbc;

  ToolDiscoverySave(DataSource source, JdbcTemplate jdbc) {
    this.source = source;
    this.jdbc = jdbc;
  }

  static long deadline() {
    return System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
  }

  void write(List<String> args, long deadline, Runnable checkActive, BooleanSupplier cancelled) {
    DataAccessException previousBusy = null;
    for (int attempt = 1; ; attempt++) {
      checkReady(deadline, checkActive, previousBusy, boundConnection());
      var busy = writeOnce(args, attempt, deadline, checkActive, cancelled, previousBusy);
      if (busy == null) return;

      checkActive.run();
      long delay = RETRY_DELAY_NANOS * attempt;
      if (attempt == MAX_ATTEMPTS || deadline - System.nanoTime() <= delay) throw busy;
      if (!sleep(delay)) throw new CancellationException();
      previousBusy = busy;
    }
  }

  private DataAccessException writeOnce(
      List<String> args,
      int attempt,
      long deadline,
      Runnable checkActive,
      BooleanSupplier cancelled,
      DataAccessException previousBusy) {
    var connection = DataSourceUtils.getConnection(source);
    SQLException statementFailure = null;
    ConnectionHolder transaction = null;
    boolean callerOwnsTransaction = false;
    boolean updated = false;
    try (SqlCleanup release = () -> DataSourceUtils.doReleaseConnection(connection, source)) {
      transaction = boundConnection();
      checkReady(deadline, checkActive, previousBusy, transaction);
      callerOwnsTransaction = transaction != null || !connection.getAutoCommit();
      var sqlite = connection.unwrap(SQLiteConnection.class);
      int previousTimeout = effectiveBusyTimeout(sqlite);
      int waitMillis =
          Math.min(
              previousTimeout,
              switch (attempt) {
                case 1 -> 5000;
                case 2 -> 250;
                default -> previousTimeout;
              });
      // Use one deadline for all busy callbacks in this attempt, including implicit commit.
      long started = System.nanoTime();
      long attemptDeadline =
          started + Math.min(TimeUnit.MILLISECONDS.toNanos(waitMillis), deadline - started);
      var transactionDeadline = transaction == null ? null : transaction.getDeadline();
      long transactionDeadlineMillis =
          transactionDeadline == null ? Long.MAX_VALUE : transactionDeadline.getTime();
      var handler =
          new BusyHandler() {
            @Override
            protected int callback(int previousCalls) {
              long remaining = remainingWait(attemptDeadline, transactionDeadlineMillis);
              if (remaining <= 0 || cancelled.getAsBoolean()) return 0;
              if (!sleep(Math.min(BUSY_POLL_NANOS, remaining)) || cancelled.getAsBoolean())
                return 0;
              return remainingWait(attemptDeadline, transactionDeadlineMillis) > 0 ? 1 : 0;
            }
          };
      // Restore the native value independently of Xerial's Java-side timeout setting.
      try (SqlCleanup restore = () -> sqlite.getDatabase().busy_timeout(previousTimeout)) {
        BusyHandler.setHandler(sqlite, handler);
        checkReady(deadline, checkActive, previousBusy, transaction);
        try (var statement = connection.prepareStatement(UPSERT)) {
          for (int i = 0; i < args.size(); i++) statement.setString(i + 1, args.get(i));
          checkReady(deadline, checkActive, previousBusy, transaction);
          int count = statement.executeUpdate();
          updated = true;
          checkTransactionDeadline(transaction);
          if (count != 1) throw new IllegalStateException("Tool availability owner mismatch");
          return null;
        } catch (SQLException failure) {
          if (!updated) statementFailure = failure;
          throw failure;
        }
      }
    } catch (SQLException failure) {
      var translated =
          jdbc.getExceptionTranslator().translate("Tool discovery save", UPSERT, failure);
      if (translated == null) {
        translated = new UncategorizedSQLException("Tool discovery save", UPSERT, failure);
      }
      if (failure != statementFailure || !isTransientBusy(translated)) throw translated;
      try {
        checkActive.run();
      } catch (CancellationException stopped) {
        stopped.addSuppressed(translated);
        throw stopped;
      }
      try {
        checkTransactionDeadline(transaction);
      } catch (TransactionTimedOutException timedOut) {
        timedOut.addSuppressed(translated);
        throw timedOut;
      }
      if (callerOwnsTransaction || failure.getSuppressed().length != 0) throw translated;
      return translated;
    }
  }

  private ConnectionHolder boundConnection() {
    return (ConnectionHolder) TransactionSynchronizationManager.getResource(source);
  }

  private static int effectiveBusyTimeout(Connection connection) throws SQLException {
    try (var statement = connection.createStatement();
        var result = statement.executeQuery("PRAGMA busy_timeout")) {
      if (!result.next()) throw new SQLException("SQLite busy timeout unavailable");
      return result.getInt(1);
    }
  }

  private static long remainingWait(long attemptDeadline, long transactionDeadlineMillis) {
    return Math.min(
        attemptDeadline - System.nanoTime(),
        TimeUnit.MILLISECONDS.toNanos(transactionDeadlineMillis - System.currentTimeMillis()));
  }

  private static void checkTransactionDeadline(ConnectionHolder transaction) {
    // This Spring check also marks the transaction rollback-only when the deadline has passed.
    // Applying a JDBC query timeout would replace the SQLite handler during statement execution.
    if (transaction != null && transaction.hasTimeout()) transaction.getTimeToLiveInMillis();
  }

  private static void checkReady(
      long deadline,
      Runnable checkActive,
      DataAccessException previousBusy,
      ConnectionHolder transaction) {
    checkActive.run();
    checkTransactionDeadline(transaction);
    if (deadline - System.nanoTime() > 0) return;
    if (previousBusy != null) throw previousBusy;
    throw new IllegalStateException("Tool discovery save deadline exceeded before UPSERT");
  }

  static boolean isTransientBusy(Throwable failure) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
      if (cause instanceof SQLiteException sqlite) {
        return switch (sqlite.getResultCode()) {
          case SQLITE_BUSY, SQLITE_BUSY_RECOVERY, SQLITE_BUSY_TIMEOUT -> true;
          default -> false;
        };
      }
    }
    return false;
  }

  private static boolean sleep(long nanos) {
    try {
      TimeUnit.NANOSECONDS.sleep(nanos);
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  @FunctionalInterface
  private interface SqlCleanup extends AutoCloseable {
    @Override
    void close() throws SQLException;
  }
}
