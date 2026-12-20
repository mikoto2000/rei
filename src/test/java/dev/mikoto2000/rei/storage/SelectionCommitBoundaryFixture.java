package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import dev.mikoto2000.rei.core.contextbudget.SelectionHistoryRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Real SQLite and monitor boundaries, with time advanced only at the selected save phase. */
public final class SelectionCommitBoundaryFixture {
  private SelectionCommitBoundaryFixture() {}

  public static SelectionHistoryRepository repository(
      Path root,
      AtomicLong now,
      String phase,
      Runnable reread,
      AtomicReference<String> before,
      AtomicReference<String> after) {
    return repository(root, now, phase, "chat/run/old", reread, before, after);
  }

  public static SelectionHistoryRepository repository(
      Path root,
      AtomicLong now,
      String phase,
      String targetScope,
      Runnable reread,
      AtomicReference<String> before,
      AtomicReference<String> after) {
    var db = new StorageDatabase(root);
    var sqlBoundary = spy(db);
    var attemptedThrough = new AtomicLong();
    doAnswer(
            invocation -> {
              StorageDatabase.Work<Object> work = invocation.getArgument(0);
              Runnable guard = invocation.getArgument(1);
              return db.transactionGuarded(
                  connection -> {
                    Object result = work.run(connection);
                    try (var query =
                        connection.prepareStatement(
                            "SELECT revision,through_sequence FROM context_selections WHERE scope=?")) {
                      query.setString(1, targetScope);
                      try (var rows = query.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getLong(1)).isEqualTo(2);
                        assertThat(rows.getLong(2)).isEqualTo(attemptedThrough.get());
                      }
                    }
                    now.addAndGet(2_000_000_000L);
                    Files.writeString(
                        root.resolve("sql-before-commit-observed.txt"),
                        "Uncommitted revision 2 visible on real transaction connection\n");
                    return result;
                  },
                  guard);
            })
        .when(sqlBoundary)
        .transactionGuarded(any(), any());
    SelectionHistoryRepository.GuardedCommit save =
        (scope,
            expected,
            revision,
            through,
            record,
            legacyPath,
            state,
            conversations,
            verify,
            guard) -> {
          boolean targeted = scope.equals(targetScope) && expected == 1;
          if (!targeted) {
            db.commitContextSelection(
                scope,
                expected,
                revision,
                through,
                record,
                legacyPath,
                state,
                conversations,
                verify,
                guard);
            return;
          }
          attemptedThrough.set(through);
          before.set(state(db, scope));
          try {
            Runnable verification =
                () -> {
                  verify.run();
                  if (phase.equals("source")) {
                    reread.run();
                    now.addAndGet(2_000_000_000L);
                  }
                };
            Runnable operation =
                () ->
                    (phase.equals("sql") ? sqlBoundary : db)
                        .commitContextSelection(
                            scope,
                            expected,
                            revision,
                            through,
                            record,
                            legacyPath,
                            state,
                            conversations,
                            verification,
                            guard);
            if (phase.equals("lock")) contend(db, now, operation, root);
            else operation.run();
          } finally {
            after.set(state(db, scope));
            try {
              Files.writeString(root.resolve("storage-boundary-before.json"), before.get());
              Files.writeString(root.resolve("storage-boundary-after.json"), after.get());
            } catch (java.io.IOException error) {
              throw new IllegalStateException(error);
            }
          }
        };
    return new SelectionHistoryRepository(
        root,
        db::contextSelection,
        db::legacyContextThrough,
        save,
        db::contextSelectionSourceThrough);
  }

  private static void contend(StorageDatabase db, AtomicLong now, Runnable save, Path root) {
    var held = new CountDownLatch(1);
    var failure = new AtomicReference<Throwable>();
    var caller = Thread.currentThread();
    var holder =
        new Thread(
            () -> {
              try {
                db.withWriterLock(() -> {
                  held.countDown();
                  long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                  var threads = java.lang.management.ManagementFactory.getThreadMXBean();
                  while (System.nanoTime() < until) {
                    var info = threads.getThreadInfo(caller.threadId());
                    if (info != null
                        && info.getLockOwnerId() == Thread.currentThread().threadId()) {
                      now.addAndGet(2_000_000_000L);
                      try {
                        Files.writeString(
                            root.resolve("writer-lock-wait-observed.txt"),
                            "Actual caller blocked on storage writer monitor held by fixture thread\n");
                      } catch (java.io.IOException error) {
                        throw new IllegalStateException(error);
                      }
                      return;
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
                  }
                  throw new AssertionError("Caller did not actually contend for the writer lock");
                });
              } catch (Throwable error) {
                failure.set(error);
              }
            },
            "selection-writer-holder");
    holder.start();
    try {
      assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
      save.run();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(error);
    } finally {
      try {
        holder.join(11000);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(error);
      }
      assertThat(holder.isAlive()).isFalse();
      if (failure.get() != null) throw new AssertionError("Writer fixture failed", failure.get());
    }
  }

  private static String state(StorageDatabase db, String scope) {
    return db.read(connection -> {
      var result = new java.util.TreeMap<String, java.util.List<java.util.List<Object>>>();
      for (String table :
          java.util.List.of(
              "context_selections",
              "context_selection_legacy",
              "context_selection_rebuild",
              "object_references")) {
        String field = table.equals("object_references") ? "owner" : "scope";
        var values = new java.util.ArrayList<java.util.List<Object>>();
        try (var query =
            connection.prepareStatement("SELECT * FROM " + table + " WHERE " + field + "=?")) {
          query.setString(1, scope);
          try (var rows = query.executeQuery()) {
            while (rows.next()) {
              var row = new java.util.ArrayList<Object>();
              for (int column = 1; column <= rows.getMetaData().getColumnCount(); column++)
                row.add(rows.getObject(column));
              values.add(row);
            }
          }
        }
        result.put(table, values);
      }
      return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result);
    });
  }
}
