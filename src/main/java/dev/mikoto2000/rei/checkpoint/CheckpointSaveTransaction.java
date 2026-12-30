package dev.mikoto2000.rei.checkpoint;

import dev.mikoto2000.rei.persistence.SqliteSaveBudget;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.JdbcTransactionObjectSupport;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Transaction manager for checkpoint saves on the non-pooled shared SQLite data source. */
final class CheckpointSaveTransaction extends DataSourceTransactionManager {
  @java.io.Serial private static final long serialVersionUID = 1L;

  private static final ScopedValue<Attempt> CURRENT = ScopedValue.newInstance();
  private static final org.slf4j.Logger LOG =
      org.slf4j.LoggerFactory.getLogger(CheckpointSaveTransaction.class);

  static boolean guardedStatements() {
    if (!CURRENT.isBound()) return false;
    SqliteSaveBudget.checkActive();
    // Spring rounds JDBC query timeouts to seconds; that resets Xerial's native busy handler.
    return true;
  }

  static ConnectionHolder caller(DataSource source) {
    return TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder
            && TransactionSynchronizationManager.isActualTransactionActive()
        ? holder
        : null;
  }

  static long deadline(ConnectionHolder holder) {
    var limit = holder.getDeadline();
    return limit == null ? Long.MAX_VALUE : limit.getTime();
  }

  static void checkCaller(ConnectionHolder holder) {
    if (holder.hasTimeout()) holder.getTimeToLiveInMillis();
  }

  static void guardCallerCommit(ConnectionHolder holder) {
    var token = SqliteSaveBudget.cancellationToken();
    for (var sync : TransactionSynchronizationManager.getSynchronizations()) {
      if (sync instanceof CallerCommit guarded && guarded.holder == holder) {
        guarded.tokens.add(token);
        return;
      }
    }
    TransactionSynchronizationManager.registerSynchronization(new CallerCommit(holder, token));
  }

  private static final class CallerCommit implements TransactionSynchronization {
    private final ConnectionHolder holder;
    private final Set<BooleanSupplier> tokens = new HashSet<>();
    private SqliteSaveBudget.LockWait locks;

    CallerCommit(ConnectionHolder holder, BooleanSupplier token) {
      this.holder = holder;
      tokens.add(token);
    }

    private boolean cancelled() {
      return SqliteSaveBudget.isCancelled()
          || tokens.stream().anyMatch(BooleanSupplier::getAsBoolean);
    }

    private void checkActive() {
      if (cancelled()) throw new CancellationException("Checkpoint save cancelled");
      checkCaller(holder);
    }

    @Override
    public void beforeCommit(boolean readOnly) {
      checkActive();
      if (!holder.hasTimeout()) return;
      try {
        locks =
            SqliteSaveBudget.limitOuterCommit(
                holder.getConnection(), deadline(holder), this::cancelled);
        checkActive();
      } catch (SQLException failure) {
        var budget = new SqliteSaveBudget();
        budget.logFailure(LOG, "checkpoint.outer_commit_prepare", failure, "not_committed");
        throw new TransactionSystemException("Could not prepare the checkpoint transaction commit");
      }
    }

    @Override
    public void beforeCompletion() {
      if (cancelled() || (holder.hasTimeout() && deadline(holder) <= System.currentTimeMillis())) {
        holder.setRollbackOnly();
        discardPendingWrite();
      }
    }

    @Override
    public void afterCompletion(int status) {
      try (var restore = locks) {
        // Spring treats a transaction exception from beforeCommit as an unknown outcome
        // by default. Roll back before its cleanup can reset auto-commit and commit the write.
        if (status == STATUS_UNKNOWN) discardPendingWrite();
      } catch (SQLException | RuntimeException failure) {
        logOuterFailure("checkpoint.outer_commit_cleanup", failure);
      }
    }

    private void discardPendingWrite() {
      var connection = holder.getConnection();
      try {
        connection.rollback();
      } catch (SQLException | RuntimeException failure) {
        logOuterFailure("checkpoint.outer_rollback", failure);
        try {
          connection.close();
        } catch (SQLException | RuntimeException cleanup) {
          logOuterFailure("checkpoint.outer_commit_cleanup", cleanup);
        }
      }
    }

    private static void logOuterFailure(String stage, Throwable failure) {
      new SqliteSaveBudget().logFailure(LOG, stage, failure, "unknown");
    }
  }

  CheckpointSaveTransaction(DataSource source) {
    super(source);
    setRollbackOnCommitFailure(true);
  }

  static final class Attempt {
    final SqliteSaveBudget budget;
    SqliteSaveBudget.LockWait lockWait;
    RuntimeException failure;
    String stage = "checkpoint.open";
    String failureStage;
    boolean cleanupFailed;
    boolean began;
    boolean commitStarted;
    boolean committed;
    boolean rolledBack;
    boolean closed;
    boolean participates;

    Attempt(SqliteSaveBudget budget) {
      this.budget = budget;
    }

    void failed(RuntimeException error) {
      if (failure == null) {
        failure = error;
        failureStage = stage;
      } else if (failure != error) {
        failure.addSuppressed(error);
      }
    }
  }

  <T> T execute(Attempt attempt, java.util.function.Supplier<T> work) {
    return ScopedValue.where(CURRENT, attempt).call(work::get);
  }

  private static final class SaveConnection extends ConnectionHolder {
    SaveConnection(Connection connection) {
      super(connection);
      setTransactionActive(true);
    }
  }

  @Override
  protected void doBegin(Object transaction, TransactionDefinition definition) {
    var source = obtainDataSource();
    var jdbc = (JdbcTransactionObjectSupport) transaction;
    Connection connection = null;
    try {
      var attempt = CURRENT.get();
      connection = attempt.budget.open(source);
      attempt.lockWait = attempt.budget.limitLocks(connection, false);
      attempt.stage = "checkpoint.begin";
      SqliteSaveBudget.checkActive();
      connection.setAutoCommit(false);
      var holder = new SaveConnection(connection);
      holder.setSynchronizedWithTransaction(true);
      TransactionSynchronizationManager.bindResource(source, holder);
      jdbc.setConnectionHolder(holder);
      CURRENT.get().began = true;
    } catch (SQLException | RuntimeException failure) {
      var error = new CannotCreateTransactionException("Could not start checkpoint save", failure);
      var attempt = CURRENT.get();
      attempt.failed(error);
      if (connection != null) close(connection, attempt);
      else attempt.closed = true;
      throw new CannotCreateTransactionException("Could not start checkpoint save");
    }
  }

  @Override
  protected void doCommit(DefaultTransactionStatus status) {
    var attempt = CURRENT.get();
    attempt.stage = "checkpoint.commit";
    try {
      SqliteSaveBudget.checkActive();
      attempt.commitStarted = true;
      super.doCommit(status);
      attempt.committed = true;
    } catch (RuntimeException failure) {
      attempt.failed(failure);
      throw new org.springframework.transaction.TransactionSystemException(
          "Checkpoint commit failed");
    }
  }

  @Override
  protected void doRollback(DefaultTransactionStatus status) {
    var attempt = CURRENT.get();
    attempt.stage = "checkpoint.rollback";
    try {
      super.doRollback(status);
      attempt.rolledBack = true;
    } catch (RuntimeException failure) {
      attempt.failed(failure);
      attempt.budget.logFailure(
          org.slf4j.LoggerFactory.getLogger(CheckpointSaveTransaction.class),
          attempt.stage,
          failure,
          "unknown");
      throw new org.springframework.transaction.TransactionSystemException(
          "Checkpoint rollback failed");
    }
  }

  @Override
  protected void doCleanupAfterCompletion(Object transaction) {
    var holder = ((JdbcTransactionObjectSupport) transaction).getConnectionHolder();
    var attempt = CURRENT.get();
    var connection = holder.getConnection();
    attempt.stage = "checkpoint.reset";
    try {
      TransactionSynchronizationManager.unbindResource(obtainDataSource());
      if (attempt.committed || attempt.rolledBack) connection.setAutoCommit(true);
    } catch (SQLException | RuntimeException failure) {
      attempt.cleanupFailed = true;
      attempt.failed(new IllegalStateException("Could not reset checkpoint writer", failure));
    } finally {
      close(connection, attempt);
      holder.clear();
    }
  }

  private static void close(Connection connection, Attempt attempt) {
    attempt.stage = "checkpoint.close";
    try (connection) {
      if (attempt.lockWait != null) attempt.lockWait.close();
    } catch (SQLException | RuntimeException failure) {
      attempt.cleanupFailed = true;
      attempt.failed(new IllegalStateException("Could not close checkpoint writer", failure));
      attempt.budget.logFailure(
          org.slf4j.LoggerFactory.getLogger(CheckpointSaveTransaction.class),
          attempt.stage,
          failure,
          "unknown");
      try {
        attempt.closed = connection.isClosed();
      } catch (SQLException | RuntimeException check) {
        attempt.failed(
            new IllegalStateException("Could not check checkpoint writer closure", check));
      }
      return;
    }
    attempt.closed = true;
  }
}
