package dev.mikoto2000.rei.checkpoint;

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
  private final ScopedValue<Attempt> current = ScopedValue.newInstance();

  CheckpointSaveTransaction(DataSource source) {
    super(source);
    setRollbackOnCommitFailure(true);
  }

  static final class Attempt {
    RuntimeException failure;
    boolean began;
    boolean commitStarted;
    boolean committed;
    boolean rolledBack;
    boolean closed;
    boolean participates;

    void failed(RuntimeException error) {
      if (failure == null) failure = error;
      else if (failure != error) failure.addSuppressed(error);
    }
  }

  <T> T execute(Attempt attempt, java.util.function.Supplier<T> work) {
    return ScopedValue.where(current, attempt).call(work::get);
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
      connection = source.getConnection();
      connection.setAutoCommit(false);
      var holder = new SaveConnection(connection);
      holder.setSynchronizedWithTransaction(true);
      TransactionSynchronizationManager.bindResource(source, holder);
      jdbc.setConnectionHolder(holder);
      current.get().began = true;
    } catch (SQLException | RuntimeException failure) {
      var error = new CannotCreateTransactionException("Could not start checkpoint save", failure);
      current.get().failed(error);
      if (connection != null) close(connection, current.get());
      else current.get().closed = true;
      throw error;
    }
  }

  @Override
  protected void doCommit(DefaultTransactionStatus status) {
    var attempt = current.get();
    attempt.commitStarted = true;
    try {
      super.doCommit(status);
      attempt.committed = true;
    } catch (RuntimeException failure) {
      attempt.failed(failure);
      throw failure;
    }
  }

  @Override
  protected void doRollback(DefaultTransactionStatus status) {
    var attempt = current.get();
    try {
      super.doRollback(status);
      attempt.rolledBack = true;
    } catch (RuntimeException failure) {
      attempt.failed(failure);
      throw failure;
    }
  }

  @Override
  protected void doCleanupAfterCompletion(Object transaction) {
    var holder = ((JdbcTransactionObjectSupport) transaction).getConnectionHolder();
    var attempt = current.get();
    var connection = holder.getConnection();
    try {
      TransactionSynchronizationManager.unbindResource(obtainDataSource());
      if (attempt.committed || attempt.rolledBack) connection.setAutoCommit(true);
    } catch (SQLException | RuntimeException failure) {
      attempt.failed(new IllegalStateException("Could not reset checkpoint writer", failure));
    } finally {
      close(connection, attempt);
      holder.clear();
    }
  }

  private static void close(Connection connection, Attempt attempt) {
    try {
      connection.close();
      attempt.closed = true;
    } catch (SQLException | RuntimeException failure) {
      attempt.failed(new IllegalStateException("Could not close checkpoint writer", failure));
      try {
        attempt.closed = connection.isClosed();
      } catch (SQLException | RuntimeException check) {
        attempt.failed(
            new IllegalStateException("Could not check checkpoint writer closure", check));
      }
    }
  }
}
