package dev.mikoto2000.rei.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteDataSource;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;

/** 保存される再開用の記録保存と検索の窓口の結果と状態の契約を検証するテスト。 */
@Tag("integration")
class PersistentCheckpointRepositoryTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path directory;

  /** {@code open} の条件を再現するための補助情報を返す。 */
  PersistentCheckpointRepository open() {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("checkpoint.db"));
    return new PersistentCheckpointRepository(source, new CheckpointProperties());
  }

  @Test
  void committedWriteWithLostResponseIsConfirmedFromAnotherConnection() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    source.failAfterCommit = true;

    assertEquals(2, repo.save(first, 1, "second").revision());
    assertEquals(2, repo.save(first, 1, "second").revision());
    assertEquals(2, repo.historyUsage().revisions());
    assertEquals(List.of("commit", "rollback", "reset", "close"), source.writerCalls);
  }

  @Test
  void busyCommitRollsBackBeforeResetAndRetriesTheSameRevisionAndKey() throws SQLException {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    try (var reader = source.getConnection()) {
      reader.setAutoCommit(false);
      try (var statement = reader.createStatement();
          var rows = statement.executeQuery("SELECT revision FROM checkpoint_heads")) {
        assertTrue(rows.next());
        source.releaseReaderOnCommitError = rows;
        assertEquals(2, repo.save(first, 1, "busy").revision());
      }
    }

    assertEquals(List.of("commit", "rollback", "reset", "close"), source.writerCalls);
    assertTrue(repo.recordedEvent("A", "task", "busy"));
    assertEquals(2, repo.historyUsage().revisions());
    assertEquals(2, repo.save(first, 1, "busy").revision());
  }

  @Test
  void walWriterContentionRetriesOnlyTheUncommittedSave() throws Exception {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("wal-checkpoints.db"));
    try (var blocker = source.getConnection();
        var lock = blocker.createStatement();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      try (var mode = lock.executeQuery("PRAGMA journal_mode=WAL")) {
        assertTrue(mode.next());
        assertEquals("wal", mode.getString(1));
      }
      var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
      var state = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
      repo.save(state, 0, "first");
      var busy = new java.util.concurrent.CountDownLatch(1);
      var log =
          (ch.qos.logback.classic.Logger)
              org.slf4j.LoggerFactory.getLogger(PersistentCheckpointRepository.class);
      var observer =
          new ch.qos.logback.core.AppenderBase<ch.qos.logback.classic.spi.ILoggingEvent>() {
            @Override
            protected void append(ch.qos.logback.classic.spi.ILoggingEvent event) {
              var message = event.getFormattedMessage();
              if (message.contains("sqliteCode=5 ") && message.contains("outcome=not_committed"))
                busy.countDown();
            }
          };
      observer.start();
      log.addAppender(observer);
      try {
        lock.execute("BEGIN IMMEDIATE");
        var saving = executor.submit(() -> repo.save(state, 1, "retry"));
        try {
          assertTrue(busy.await(5, java.util.concurrent.TimeUnit.SECONDS));
          assertFalse(repo.recordedEvent("A", "task", "retry"));
        } finally {
          lock.execute("ROLLBACK");
        }
        assertEquals(2, saving.get(5, java.util.concurrent.TimeUnit.SECONDS).revision());
        assertEquals(2, repo.historyUsage().revisions());
        assertEquals(2, repo.save(state, 1, "retry").revision());
      } finally {
        log.detachAppender(observer);
        observer.stop();
      }
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void staleWalSnapshotRejectsSaveAfterOneAttempt(boolean outerTransaction) throws SQLException {
    var source = new SaveFaultSource();
    try (var writer = source.getConnection();
        var update = writer.createStatement()) {
      try (var mode = update.executeQuery("PRAGMA journal_mode=WAL")) {
        assertTrue(mode.next());
        assertEquals("wal", mode.getString(1));
      }
      update.execute("CREATE TABLE wal_counter(value INTEGER NOT NULL)");
      update.executeUpdate("INSERT INTO wal_counter VALUES(0)");
      var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
      var state = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
      repo.save(state, 0, "first");

      source.advanceWalAfterRead = update;
      int connectionsBeforeAttempt = source.connections;
      IllegalStateException failure;
      if (outerTransaction) {
        var outer = new TransactionTemplate(new DataSourceTransactionManager(source));
        failure =
            outer.execute(tx -> {
              var rejected =
                  assertThrows(IllegalStateException.class, () -> repo.save(state, 1, "stale"));
              assertTrue(tx.isRollbackOnly());
              tx.setRollbackOnly();
              return rejected;
            });
      } else {
        failure = assertThrows(IllegalStateException.class, () -> repo.save(state, 1, "stale"));
      }

      var cause =
          org.junit.jupiter.api.Assertions.assertInstanceOf(
              SQLiteException.class, failure.getCause());
      assertEquals(SQLiteErrorCode.SQLITE_BUSY_SNAPSHOT, cause.getResultCode());
      assertEquals("SQLite save rejected", cause.getMessage());
      assertEquals(connectionsBeforeAttempt + 1, source.connections);
      assertEquals(List.of("rollback", "reset", "close"), source.writerCalls);
      assertEquals(173, source.nativeTimeoutBeforeClose);
      assertEquals(1, repo.get("A", "task").revision());
      assertEquals(1, repo.historyUsage().revisions());
      assertFalse(repo.recordedEvent("A", "task", "stale"));
      assertEquals(2, repo.save(state, 1, "fresh").revision());
    }
  }

  @Test
  void rejectedSaveLogsOnlyDiagnosticFieldsAndReturnsABodyFreeCause() throws SQLException {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var state = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(state, 0, "first");
    try (var connection = source.getConnection();
        var statement = connection.createStatement()) {
      statement.execute(
          "CREATE TRIGGER reject_revision BEFORE INSERT ON checkpoint_revisions"
              + " BEGIN SELECT RAISE(ABORT,'synthetic-private-diagnostic'); END");
    }
    var log =
        (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(PersistentCheckpointRepository.class);
    var observer =
        new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
    observer.start();
    log.addAppender(observer);
    try {
      var failure =
          assertThrows(IllegalStateException.class, () -> repo.save(state, 1, "rejected"));
      assertEquals("Checkpoint persistence rejected", failure.getMessage());
      assertEquals("SQLite save rejected", failure.getCause().getMessage());
      org.junit.jupiter.api.Assertions.assertNull(failure.getCause().getCause());
      org.assertj.core.api.Assertions.assertThat(observer.list)
          .singleElement()
          .satisfies(event -> {
            org.assertj.core.api.Assertions.assertThat(event.getFormattedMessage())
                .contains("stage=checkpoint.write", "sqliteCode=1811", "attempt=1")
                .doesNotContain("synthetic-private-diagnostic", "checkpoint_revisions");
            org.junit.jupiter.api.Assertions.assertNull(event.getThrowableProxy());
          });
    } finally {
      log.detachAppender(observer);
      observer.stop();
    }
    assertEquals(1, repo.get("A", "task").revision());
    assertFalse(repo.recordedEvent("A", "task", "rejected"));
  }

  @Test
  void outerTransactionOwnsCheckpointVisibilityAndRollback() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    var outer = new TransactionTemplate(new DataSourceTransactionManager(source));
    outer.executeWithoutResult(tx -> {
      var holder = TransactionSynchronizationManager.getResource(source);
      int connections = source.connections;
      assertEquals(2, repo.save(first, 1, "outer").revision());
      assertEquals(2, repo.get("A", "task").revision());
      assertEquals(holder, TransactionSynchronizationManager.getResource(source));
      assertEquals(connections, source.connections);
      tx.setRollbackOnly();
    });
    assertEquals(1, repo.get("A", "task").revision());
    assertFalse(repo.recordedEvent("A", "task", "outer"));
    assertFalse(TransactionSynchronizationManager.hasResource(source));
  }

  @Test
  void retryHandlerHonorsAndRestoresTheNativeBusyTimeout() throws SQLException {
    var source = new SaveFaultSource();
    try (var connection = source.getConnection();
        var statement = connection.createStatement();
        var writer = source.getConnection();
        var lock = writer.createStatement()) {
      statement.execute("PRAGMA busy_timeout=173");
      assertEquals(100, connection.unwrap(org.sqlite.SQLiteConnection.class).getBusyTimeout());
      lock.execute("BEGIN EXCLUSIVE");
      var budget = new dev.mikoto2000.rei.persistence.SqliteSaveBudget();
      budget.beginAttempt();
      try (var wait = budget.limitLocks(connection, false)) {
        long start = System.nanoTime();
        assertThrows(SQLException.class, () -> statement.executeUpdate("CREATE TABLE blocked(a)"));
        long millis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(
            millis >= 100 && millis < 900, "native timeout should limit the wait: " + millis);
      } finally {
        lock.execute("ROLLBACK");
      }
      try (var timeout = statement.executeQuery("PRAGMA busy_timeout")) {
        assertTrue(timeout.next());
        assertEquals(173, timeout.getInt(1));
        assertEquals(100, connection.unwrap(org.sqlite.SQLiteConnection.class).getBusyTimeout());
      }
    }
  }

  @Test
  void timedOutCallerCannotCommitTheCheckpointOrItsEventKey() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    var outer = new TransactionTemplate(new DataSourceTransactionManager(source));
    outer.setTimeout(1);
    assertThrows(
        org.springframework.transaction.TransactionTimedOutException.class,
        () ->
            outer.executeWithoutResult(tx -> {
              assertEquals(2, repo.save(first, 1, "expired").revision());
              var holder =
                  (org.springframework.jdbc.datasource.ConnectionHolder)
                      TransactionSynchronizationManager.getResource(source);
              try {
                Thread.sleep(holder.getTimeToLiveInMillis() + 30);
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
              }
            }));
    assertEquals(1, repo.get("A", "task").revision());
    assertFalse(repo.recordedEvent("A", "task", "expired"));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void callerCommitStillObservesTokensFromParticipatingSaveScopes(boolean cancelFirst) {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");

    var firstCancellation = new AtomicBoolean();
    var secondCancellation = new AtomicBoolean();
    var outer = new TransactionTemplate(new DataSourceTransactionManager(source));
    assertThrows(
        java.util.concurrent.CancellationException.class,
        () ->
            outer.executeWithoutResult(tx -> {
              dev.mikoto2000.rei.persistence.SqliteSaveBudget.withCancellation(
                  firstCancellation::get,
                  () -> assertEquals(2, repo.save(first, 1, "outer-first").revision()));
              dev.mikoto2000.rei.persistence.SqliteSaveBudget.withCancellation(
                  secondCancellation::get,
                  () -> assertEquals(3, repo.save(first, 2, "outer-second").revision()));
              (cancelFirst ? firstCancellation : secondCancellation).set(true);
              assertFalse(dev.mikoto2000.rei.persistence.SqliteSaveBudget.isCancelled());
            }));
    assertEquals(1, repo.get("A", "task").revision());
    assertFalse(repo.recordedEvent("A", "task", "outer-first"));
    assertFalse(repo.recordedEvent("A", "task", "outer-second"));
  }

  @Test
  void interruptedCallerBeforeOuterCommitRollsBackParticipatingCheckpoint() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    var outer = new TransactionTemplate(new DataSourceTransactionManager(source));
    try {
      assertThrows(
          java.util.concurrent.CancellationException.class,
          () ->
              outer.executeWithoutResult(tx -> {
                assertEquals(2, repo.save(first, 1, "outer-cancelled").revision());
                Thread.currentThread().interrupt();
              }));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }

    assertEquals(1, repo.get("A", "task").revision());
    assertFalse(repo.recordedEvent("A", "task", "outer-cancelled"));
  }

  @Test
  void cancellationAfterWritingButBeforeCommitRollsBackTheRevision() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    source.cancelAfterInsertingRevision = true;
    try {
      assertThrows(
          java.util.concurrent.CancellationException.class, () -> repo.save(first, 1, "cancelled"));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
    assertEquals(1, repo.get("A", "task").revision());
    assertFalse(repo.recordedEvent("A", "task", "cancelled"));
  }

  @Test
  void rollbackFailureDiscardsWriterWithoutResetAndDoesNotReturnACasConflict() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    source.failBeforeCommit = true;
    source.failRollback = true;

    var failure = assertThrows(CheckpointException.class, () -> repo.save(first, 1, "uncertain"));
    assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, failure.code());
    assertEquals("SQLite save rejected", failure.getCause().getMessage());
    assertEquals(0, failure.getCause().getSuppressed().length);
    org.junit.jupiter.api.Assertions.assertNull(failure.getCause().getCause());
    assertEquals(List.of("commit", "rollback", "close"), source.writerCalls);
    assertFalse(TransactionSynchronizationManager.hasResource(source));
    assertFalse(repo.recordedEvent("A", "task", "uncertain"));
    assertEquals(2, repo.save(first, 1, "retry").revision());
  }

  @Test
  void resetFailureUsesCommittedRevisionAfterClose() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    source.failReset = true;
    int before = source.connections;

    assertEquals(2, repo.save(first, 1, "second").revision());
    assertEquals(List.of("commit", "reset", "close"), source.writerCalls);
    assertEquals(before + 2, source.connections);
    assertFalse(TransactionSynchronizationManager.hasResource(source));
  }

  @Test
  void busyReadBackLeavesTheCommitOutcomeUnconfirmedUntilEvidenceCanBeRead() throws SQLException {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    try (var lock = source.getConnection();
        var statement = lock.createStatement()) {
      source.failAfterCommit = true;
      source.afterWriterClose =
          () -> {
            try {
              statement.execute("BEGIN EXCLUSIVE");
            } catch (SQLException failure) {
              throw new AssertionError("Could not arrange the read-back lock", failure);
            }
          };
      var failure = assertThrows(CheckpointException.class, () -> repo.save(first, 1, "second"));
      assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, failure.code());
      assertEquals("SQLite save rejected", failure.getCause().getMessage());
      assertEquals(0, failure.getCause().getSuppressed().length);
      statement.execute("ROLLBACK");
    }
    assertTrue(repo.recordedEvent("A", "task", "second"));
    assertEquals(2, repo.save(first, 1, "second").revision());
    assertEquals(2, repo.historyUsage().revisions());
  }

  @Test
  void interruptedReadBackPreservesInterruptionAndDoesNotOpenAnotherConnection() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    int before = source.connections;
    source.failAfterCommit = true;
    source.afterWriterClose = Thread.currentThread()::interrupt;
    try {
      var failure = assertThrows(CheckpointException.class, () -> repo.save(first, 1, "second"));
      assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, failure.code());
      assertTrue(Thread.currentThread().isInterrupted());
      assertEquals(before + 1, source.connections);
    } finally {
      Thread.interrupted();
    }
    assertEquals(2, repo.get("A", "task").revision());
  }

  @Test
  void eventKeyWithoutTheExactRevisionDoesNotConfirmALostCommitResponse() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    source.failAfterCommit = true;
    source.afterWriterClose =
        () ->
            JdbcClient.create(source)
                .sql("DELETE FROM checkpoint_revisions WHERE revision=2")
                .update();

    var failure = assertThrows(CheckpointException.class, () -> repo.save(first, 1, "second"));
    assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, failure.code());
    assertTrue(repo.recordedEvent("A", "task", "second"));
    assertEquals(1, repo.get("A", "task").revision());
  }

  @Test
  void parentAckAndGoalReceiptShareTheCheckpointCommit() {
    var source = new SaveFaultSource();
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    repo.parentOrigin();
    var db = JdbcClient.create(source);
    db.sql(
            """
            INSERT INTO checkpoint_parent_origins(root,project,task,parent,authority,session,principal)
            VALUES('root','A','task','run','goal/v1/1','session','owner')
            """)
        .update();
    db.sql(
            """
            INSERT INTO checkpoint_parent_steps(root,step,head,lease,event,accepted)
            VALUES('root',1,1,?,'parent:root:1',1)
            """)
        .param(PersistentCheckpointRepository.OWNER)
        .update();
    db.sql(
            """
            INSERT INTO checkpoint_parent_commands(
              root,step,ordinal,slot,receipt,call_id,input,state,admission,response,digest,version)
            VALUES('root',1,0,'slot','receipt','call','input','SAVED','receipt','response','digest',1)
            """)
        .update();
    db.sql(
            """
            CREATE TABLE goal_delegation_receipts(
              root TEXT,step INTEGER,receipt TEXT,version INTEGER,response TEXT,digest TEXT,
              revision INTEGER,PRIMARY KEY(root,step))
            """)
        .update();
    var failReceipt = new AtomicBoolean(true);
    var ack =
        new ParentOrigin.Ack(
            "root",
            1,
            List.of("digest"),
            true,
            () -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              assertTrue(TransactionSynchronizationManager.hasResource(source));
              db.sql(
                      """
                      INSERT INTO goal_delegation_receipts
                      SELECT c.root,c.step,c.receipt,c.version,c.response,c.digest,s.ack
                      FROM checkpoint_parent_commands c JOIN checkpoint_parent_steps s USING(root,step)
                      WHERE c.root='root' AND c.step=1 AND c.state='ACK'
                      """)
                  .update();
              if (failReceipt.get()) throw new IllegalStateException("Receipt callback failed");
            });
    assertThrows(
        IllegalStateException.class,
        () ->
            ScopedValue.where(ParentOrigin.ACK, ack)
                .run(() -> repo.save(first, 1, "raw-results:one")));
    assertFalse(repo.recordedEvent("A", "task", "raw-results:one"));
    assertEquals(
        0, db.sql("SELECT count(ack) FROM checkpoint_parent_steps").query(Integer.class).single());
    assertEquals(
        0, db.sql("SELECT count(*) FROM goal_delegation_receipts").query(Integer.class).single());

    failReceipt.set(false);
    source.failAfterCommit = true;
    assertEquals(
        2,
        ScopedValue.where(ParentOrigin.ACK, ack)
            .call(() -> repo.save(first, 1, "raw-results:one"))
            .revision());
    assertEquals(
        2,
        ScopedValue.where(ParentOrigin.ACK, ack)
            .call(() -> repo.save(first, 1, "raw-results:one"))
            .revision());
    assertEquals(
        2, db.sql("SELECT ack FROM checkpoint_parent_steps").query(Integer.class).single());
    assertEquals(
        2, db.sql("SELECT revision FROM goal_delegation_receipts").query(Integer.class).single());
  }

  private final class SaveFaultSource extends DriverManagerDataSource {
    private boolean failAfterCommit;
    private boolean failBeforeCommit;
    private boolean failRollback;
    private boolean failReset;
    private boolean cancelAfterInsertingRevision;
    private Runnable afterWriterClose;
    private int connections;
    private java.sql.ResultSet releaseReaderOnCommitError;
    private Statement advanceWalAfterRead;
    private int nativeTimeoutBeforeClose;
    private final List<String> writerCalls = new ArrayList<>();

    private SaveFaultSource() {
      super("jdbc:sqlite:" + directory.resolve("save-fault.db") + "?busy_timeout=100");
    }

    @Override
    public Connection getConnection() throws SQLException {
      var connection = super.getConnection();
      connections++;
      boolean loseResponse = failAfterCommit;
      boolean rejectCommit = failBeforeCommit;
      boolean rejectRollback = failRollback;
      boolean rejectReset = failReset;
      boolean interruptAfterInsert = cancelAfterInsertingRevision;
      var onClose = afterWriterClose;
      var reader = releaseReaderOnCommitError;
      var advanceWal = advanceWalAfterRead;
      failAfterCommit = false;
      failBeforeCommit = false;
      failRollback = false;
      failReset = false;
      afterWriterClose = null;
      releaseReaderOnCommitError = null;
      advanceWalAfterRead = null;
      cancelAfterInsertingRevision = false;
      if (!loseResponse
          && !rejectCommit
          && !rejectRollback
          && !rejectReset
          && reader == null
          && advanceWal == null
          && !interruptAfterInsert) return connection;
      if (advanceWal != null) {
        try (var settings = connection.createStatement()) {
          settings.execute("PRAGMA busy_timeout=173");
        }
      }
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (proxy, method, args) -> {
                String operation = method.getName();
                if (List.of("commit", "rollback", "close").contains(operation))
                  writerCalls.add(operation);
                if (operation.equals("setAutoCommit") && Boolean.TRUE.equals(args[0]))
                  writerCalls.add("reset");
                if (operation.equals("commit") && rejectCommit)
                  throw new SQLException("Commit rejected");
                if (operation.equals("rollback") && rejectRollback)
                  throw new SQLException("Rollback response lost");
                if (operation.equals("setAutoCommit")
                    && Boolean.TRUE.equals(args[0])
                    && rejectReset) throw new SQLException("Reset rejected");
                try {
                  if (advanceWal != null && operation.equals("close")) {
                    try (var settings = connection.createStatement();
                        var result = settings.executeQuery("PRAGMA busy_timeout")) {
                      assertTrue(result.next());
                      nativeTimeoutBeforeClose = result.getInt(1);
                    }
                  }
                  Object result = method.invoke(connection, args);
                  if (advanceWal != null
                      && operation.equals("setAutoCommit")
                      && Boolean.FALSE.equals(args[0])) {
                    try (var snapshot = connection.createStatement();
                        var rows = snapshot.executeQuery("SELECT value FROM wal_counter")) {
                      assertTrue(rows.next());
                      assertEquals(0, rows.getInt(1));
                      assertEquals(
                          1, advanceWal.executeUpdate("UPDATE wal_counter SET value=value+1"));
                    }
                  }
                  if (interruptAfterInsert
                      && operation.equals("prepareStatement")
                      && args[0] instanceof String sql
                      && sql.startsWith("INSERT INTO checkpoint_event_keys")
                      && result instanceof java.sql.PreparedStatement statement) {
                    return Proxy.newProxyInstance(
                        java.sql.PreparedStatement.class.getClassLoader(),
                        new Class<?>[] {java.sql.PreparedStatement.class},
                        (p, m, a) -> {
                          try {
                            var value = m.invoke(statement, a);
                            if (m.getName().equals("executeUpdate"))
                              Thread.currentThread().interrupt();
                            return value;
                          } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                          }
                        });
                  }
                  if (operation.equals("close") && onClose != null) onClose.run();
                  if (operation.equals("commit") && loseResponse)
                    throw new SQLException("Commit response lost");
                  return result;
                } catch (InvocationTargetException failure) {
                  if (operation.equals("commit") && reader != null) {
                    var readConnection = reader.getStatement().getConnection();
                    reader.close();
                    readConnection.rollback();
                  }
                  throw failure.getCause();
                }
              });
    }
  }

  /** 作業の中断と再開で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void restartDeduplicationAndOptimisticUpdates() {
    var repo = open();
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "event");
    assertEquals(1, open().get("A", "task").revision());
    assertTrue(open().list("B").isEmpty());
    repo.save(first, 0, "event");
    assertThrows(ConcurrentModificationException.class, () -> repo.save(first, 0, "other"));
    assertEquals(1, repo.get("A", "task").revision());
  }

  /** 作業の中断と再開で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void onlyOneOwnerCanAcquireAndReleaseDoesNotEraseHistory() {
    var repo = open();
    repo.save(
        PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request"),
        0,
        "event");
    assertTrue(repo.acquire("A", "task", "new-run"));
    assertFalse(open().acquire("A", "task", "other-run"));
    repo.release("A", "task", "other-run");
    assertFalse(repo.acquire("A", "task", "other-run"));
    repo.release("A", "task", "new-run");
    assertTrue(repo.acquire("A", "task", "other-run"));
    assertEquals(1, repo.get("A", "task").revision());
  }

  /** 失敗について、保持する前回改訂番号を書き込むことを確認する。 */
  @Test
  void failedWritePreservesPreviousRevision() throws Exception {
    var repo = open();
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "event");
    try (var c =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + directory.resolve("checkpoint.db"));
        var s = c.createStatement()) {
      s.execute(
          "CREATE TRIGGER inject_failure BEFORE INSERT ON checkpoint_revisions WHEN NEW.revision=2 BEGIN SELECT RAISE(ABORT,'injected'); END");
    }
    assertThrows(RuntimeException.class, () -> repo.save(first, 1, "next"));
    assertEquals(1, open().get("A", "task").revision());
  }

  /** 作業の中断と再開で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void deadOwnerAndReusedPidCannotBlockRecovery() throws Exception {
    var repo = open();
    repo.save(
        PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request"),
        0,
        "start");
    assertTrue(repo.acquire("A", "task", "old"));
    try (var c =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + directory.resolve("checkpoint.db"));
        var s = c.prepareStatement("UPDATE checkpoint_heads SET owner=?")) {
      s.setString(1, ProcessHandle.current().pid() + "@1970-01-01T00:00:00Z");
      s.executeUpdate();
    }
    assertFalse(repo.leased("A", "task"));
    assertTrue(open().acquire("A", "task", "recovered"));
  }

  /** 単一改訂番号上限について、一括反映置換を許可することを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"broken", "null"})
  void singleRevisionLimitAllowsAtomicReplacementAndCorruptionKeepsLatestValidRevision(
      String corruptSnapshot) throws Exception {
    var settings = new CheckpointProperties();
    settings.setMaxRevisions(1);
    var ds = new SQLiteDataSource();
    ds.setUrl("jdbc:sqlite:" + directory.resolve("work.db"));
    var repo = new PersistentCheckpointRepository(ds, settings);
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "start");
    repo.save(first, 1, "next");
    assertEquals(2, repo.get("A", "task").revision());
    settings.setMaxRevisions(10);
    repo.save(first, 2, "third");
    try (var c =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("work.db"));
        var s = c.prepareStatement("UPDATE checkpoint_revisions SET snapshot=? WHERE revision=3")) {
      s.setString(1, corruptSnapshot);
      s.executeUpdate();
    }
    assertEquals(2, repo.get("A", "task").revision());
    assertEquals(List.of("Corrupt checkpoint"), repo.diagnostics("A", "task"));
  }

  /** 作業の中断と再開で、競合する要求でも、実行順序と作業の分離を守ることを確認する。 */
  @Test
  void concurrentWritersHaveExactlyOneWinner() throws Exception {
    var repo = open();
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "start");
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    var successes = new java.util.concurrent.atomic.AtomicInteger();
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var work = new ArrayList<java.util.concurrent.Future<?>>();
      for (int i = 0; i < 2; i++) {
        String event = "event-" + i;
        var writer = open();
        work.add(
            pool.submit(() -> {
              try {
                barrier.await();
                writer.save(first, 1, event);
                successes.incrementAndGet();
              } catch (ConcurrentModificationException expected) {
              } catch (Exception error) {
                throw new RuntimeException(error);
              }
            }));
      }
      for (var result : work) result.get();
    }
    assertEquals(1, successes.get());
    assertEquals(2, open().get("A", "task").revision());
  }

  /** 作業の中断と再開で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void pruningDoesNotAllowAnOldEventToBeSavedAgainOrDiscardLatestValidState() throws Exception {
    var repo = open();
    var first = PersistentCheckpoint.initial("task", "A", "session", "run", directory, "request");
    repo.save(first, 0, "first");
    repo.save(first, 1, "second");
    try (var c =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + directory.resolve("checkpoint.db"));
        var s = c.createStatement()) {
      s.executeUpdate(
          "UPDATE checkpoint_revisions SET created='1970-01-01T00:00:00Z' WHERE revision=1");
    }
    repo.save(first, 2, "third");
    repo.save(first, 0, "first");
    assertEquals(3, repo.get("A", "task").revision());
    try (var c =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + directory.resolve("checkpoint.db"));
        var s = c.createStatement()) {
      s.executeUpdate("UPDATE checkpoint_revisions SET snapshot='corrupt' WHERE revision=3");
      s.executeUpdate(
          "UPDATE checkpoint_revisions SET created='1970-01-01T00:00:00Z' WHERE revision=2");
    }
    var other =
        PersistentCheckpoint.initial(
            "other", "A", "session", "other-run", directory, "other request");
    repo.save(other, 0, "other-start");
    assertEquals(2, repo.get("A", "task").revision());
    assertFalse(repo.diagnostics("A", "task").isEmpty());
  }
}
