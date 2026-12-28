package dev.mikoto2000.rei.checkpoint;

import dev.mikoto2000.rei.persistence.SqliteSaveBudget;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.JdbcTransactionObjectSupport;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Transaction manager for checkpoint saves on the non-pooled shared SQLite data source. */
final class CheckpointSaveTransaction extends DataSourceTransactionManager {
  @java.io.Serial private static final long serialVersionUID = 1L;

  private static final ScopedValue<Attempt> CURRENT = ScopedValue.newInstance();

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
      throw error;
    }
  }

  @Override
  protected void doCommit(DefaultTransactionStatus status) {
    var attempt = CURRENT.get();
    attempt.stage = "checkpoint.commit";
    attempt.commitStarted = true;
    try {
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
