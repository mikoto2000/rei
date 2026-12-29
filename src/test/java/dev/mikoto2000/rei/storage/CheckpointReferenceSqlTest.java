package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class CheckpointReferenceSqlTest {
  @TempDir Path root;
  private final String project = UUID.randomUUID().toString();

  private StorageObjectRegistry registry() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    return new StorageObjectRegistry(root);
  }

  private PersistentCheckpoint checkpoint(int count, int distinct) {
    var initial = PersistentCheckpoint.initial("task", project, "chat", "run", root, "request");
    var tree =
        (com.fasterxml.jackson.databind.node.ObjectNode) StorageDatabase.JSON.valueToTree(initial);
    var evidence = new ArrayList<Map<String, String>>();
    for (int i = 0; i < count; i++)
      evidence.add(
          Map.of("origin", "EVENT", "summary", "confirmed", "eventId", "e" + i % distinct));
    tree.set("evidence", StorageDatabase.JSON.valueToTree(evidence));
    return StorageDatabase.JSON.convertValue(tree, PersistentCheckpoint.class);
  }

  private Connection counted(Connection db, AtomicInteger prepared) {
    return (Connection)
        java.lang.reflect.Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, arguments) -> {
              if (method.getName().equals("prepareStatement")) prepared.incrementAndGet();
              try {
                return method.invoke(db, arguments);
              } catch (java.lang.reflect.InvocationTargetException error) {
                throw error.getCause();
              }
            });
  }

  @Test
  void hundredsOfRepeatedReferencesPrepareOnlyThreeStatementsAndStayIdempotent() throws Exception {
    var registry = registry();
    var state = checkpoint(500, 100);
    registry.database.transaction(db -> {
      try (var insert =
          db.prepareStatement(
              "INSERT INTO stored_objects(id,kind,scope,relative_path,size,sha256,origin_verified) VALUES(?,'EVENT','','available',1,'hash',1)")) {
        insert.setString(1, "event:" + project + ":e0");
        insert.executeUpdate();
      }
      return null;
    });
    var prepared = new AtomicInteger();
    registry.database.transaction(db -> {
      StorageObjectRegistry.protectCheckpoint(counted(db, prepared), root, state);
      return null;
    });
    assertThat(prepared).hasValue(3);
    for (int i = 0; i < 100; i++)
      assertThat(registry.references("event:" + project + ":e" + i)).hasSize(1);
    registry.protectCheckpoint(state);
    assertThat(registry.references("event:" + project + ":e0")).hasSize(1);
    long revision =
        registry.database.read(db ->
            StorageObjectRegistry.find(db, "event:" + project + ":e0").orElseThrow().revision());
    assertThat(revision).isEqualTo(2);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void callerDeadlineEndsReferenceProtectionWhileSqliteWriterRemainsLocked(boolean retained)
      throws Exception {
    var registry = registry();
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("checkpoints.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            source, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    repo.setStorageObjectRegistry(registry);
    repo.save(checkpoint(0, 1), 0, "initial");
    var pending = checkpoint(1, 1);
    var entered = new java.util.concurrent.CountDownLatch(1);
    try (var wal = retained ? registry.database.keepWalOpen() : null;
        var blocker =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + registry.database.storageFile());
        var lock = blocker.createStatement();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      lock.execute("BEGIN IMMEDIATE");
      try {
        var result =
            executor.submit(() -> {
              var outer =
                  new org.springframework.transaction.support.TransactionTemplate(
                      new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
              outer.setTimeout(1);
              try {
                outer.executeWithoutResult(tx -> {
                  entered.countDown();
                  repo.save(pending, 1, "bounded");
                });
                return null;
              } catch (RuntimeException failure) {
                return failure;
              }
            });
        assertThat(entered.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(result.get(1900, java.util.concurrent.TimeUnit.MILLISECONDS))
            .isInstanceOf(org.springframework.transaction.TransactionTimedOutException.class);
      } finally {
        lock.execute("ROLLBACK");
      }

      if (retained) {
        int timeout =
            registry.database.transaction(db -> {
              try (var statement = db.createStatement();
                  var rows = statement.executeQuery("PRAGMA busy_timeout")) {
                if (!rows.next()) throw new AssertionError("missing busy timeout");
                return rows.getInt(1);
              }
            });
        assertThat(timeout).isEqualTo(5000);
      }
      assertThat(repo.get(project, "task").revision()).isOne();
      assertThat(repo.recordedEvent(project, "task", "bounded")).isFalse();
      assertThat(registry.references("event:" + project + ":e0")).isEmpty();
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void sharedWriterWaitStopsBeforeReleaseOnDeadlineOrInterruption(boolean cancel) throws Exception {
    var registry = registry();
    var peer = new StorageDatabase(root);
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("checkpoints.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            source, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    repo.setStorageObjectRegistry(registry);
    repo.save(checkpoint(1, 1), 0, "initial");
    String existing = "event:" + project + ":e0";
    String newReference = "event:" + project + ":e1";
    var priorReferences = registry.references(existing);
    assertThat(priorReferences).hasSize(1);
    var pending = checkpoint(2, 2);
    var held = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var waitingThread = new CompletableFuture<Thread>();
    try (var wal = registry.database.keepWalOpen();
        var executor = Executors.newFixedThreadPool(2)) {
      var holder =
          executor.submit(() ->
              peer.transaction(db -> {
                held.countDown();
                if (!release.await(10, TimeUnit.SECONDS))
                  throw new IllegalStateException("Shared writer was not released by the test");
                return null;
              }));
      try {
        assertThat(held.await(3, TimeUnit.SECONDS)).isTrue();
        var result =
            executor.submit(() -> {
              var outer =
                  new org.springframework.transaction.support.TransactionTemplate(
                      new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
              if (!cancel) outer.setTimeout(1);
              try {
                outer.executeWithoutResult(tx -> {
                  waitingThread.complete(Thread.currentThread());
                  try {
                    repo.save(pending, 1, "contended");
                  } catch (org.springframework.transaction.TransactionTimedOutException timeout) {
                    assertThat(tx.isRollbackOnly()).isTrue();
                    throw timeout;
                  }
                });
                return null;
              } catch (CancellationException failure) {
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
                return failure;
              } catch (RuntimeException failure) {
                return failure;
              }
            });
        Thread waiter = waitingThread.get(3, TimeUnit.SECONDS);
        if (cancel) {
          long stop = System.nanoTime() + Duration.ofSeconds(2).toNanos();
          while (waiter.getState() == Thread.State.RUNNABLE && System.nanoTime() < stop)
            Thread.sleep(5);
          assertThat(waiter.getState()).isIn(Thread.State.BLOCKED, Thread.State.WAITING);
          assertThat(result.isDone()).isFalse();
          waiter.interrupt();
        }
        assertThat(result.get(1900, TimeUnit.MILLISECONDS))
            .isInstanceOf(
                cancel
                    ? CancellationException.class
                    : org.springframework.transaction.TransactionTimedOutException.class);
        assertThat(holder.isDone()).isFalse();
      } finally {
        release.countDown();
      }
      holder.get(3, TimeUnit.SECONDS);
    }
    assertThat(repo.get(project, "task").revision()).isOne();
    assertThat(repo.recordedEvent(project, "task", "contended")).isFalse();
    assertThat(registry.references(existing)).isEqualTo(priorReferences);
    assertThat(registry.references(newReference)).isEmpty();

    assertThat(repo.save(pending, 1, "contended").revision()).isEqualTo(2);
    assertThat(repo.recordedEvent(project, "task", "contended")).isTrue();
    assertThat(registry.references(newReference)).hasSize(1);
  }

  @Test
  void preInterruptedCheckpointCreatesNeitherARevisionNorAReference() throws Exception {
    var registry = registry();
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("checkpoints.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            source, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    repo.setStorageObjectRegistry(registry);
    repo.save(checkpoint(0, 1), 0, "initial");
    var pending = checkpoint(1, 1);

    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> repo.save(pending, 1, "cancelled"))
          .isInstanceOf(java.util.concurrent.CancellationException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
    assertThat(repo.get(project, "task").revision()).isOne();
    assertThat(repo.recordedEvent(project, "task", "cancelled")).isFalse();
    assertThat(registry.references("event:" + project + ":e0")).isEmpty();
  }

  @Test
  void unavailableLaterReferenceRollsBackEarlierProtection() throws Exception {
    var registry = registry();
    registry.database.transaction(db -> {
      try (var insert =
          db.prepareStatement(
              "INSERT INTO stored_objects(id,kind,scope,relative_path,size,sha256,origin_verified,status) VALUES(?,'EVENT','','purged',1,'hash',1,'PURGED')")) {
        insert.setString(1, "event:" + project + ":e1");
        insert.executeUpdate();
      }
      return null;
    });
    assertThatThrownBy(() -> registry.protectCheckpoint(checkpoint(2, 2)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(registry.references("event:" + project + ":e0")).isEmpty();
    assertThat(registry.references("event:" + project + ":e1")).isEmpty();
    registry.database.transaction(db -> {
      try (var sql = db.createStatement()) {
        sql.execute("UPDATE stored_objects SET status='AVAILABLE',created='invalid-timestamp'");
      }
      return null;
    });
    assertThatThrownBy(() -> registry.protectCheckpoint(checkpoint(2, 2)))
        .isInstanceOf(java.time.format.DateTimeParseException.class);
    assertThat(registry.references("event:" + project + ":e0")).isEmpty();
  }
}
