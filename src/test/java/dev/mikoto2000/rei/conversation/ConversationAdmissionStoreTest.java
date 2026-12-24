package dev.mikoto2000.rei.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.application.run.IdempotencyConflictException;
import dev.mikoto2000.rei.application.run.IdempotencyExpiredException;
import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.application.run.SessionBusyException;
import dev.mikoto2000.rei.application.session.SessionMetadata;
import dev.mikoto2000.rei.application.state.OperationConflictException;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 会話受付保存先の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ConversationAdmissionStoreTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** 日時や期限の条件を再現するために使う検証時刻。 */
  final Clock clock = Clock.fixed(Instant.parse("2026-10-11T00:00:00Z"), ZoneOffset.UTC);

  /** 検証で使用する会話を、指定された条件に合わせて用意する。 */
  SessionMetadata session(String id) {
    return new SessionMetadata(id, "project", "title", clock.instant(), clock.instant());
  }

  /** 検証用に、会話履歴と受付記録の管理の操作を実行する。 */
  AgentRunContext run(String id, String session) {
    return new AgentRunContext(id, session, root, "project", AgentRunContext.RequestSource.WEB);
  }

  /** 会話履歴と受付記録の管理で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void acceptancePersistsSessionRunAndReceiptTogetherAndReplaysAfterRestart() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        var first = store.accept(session("s"), run("r", "s"), "key", "a".repeat(64));
        assertFalse(first.replay());
        var duplicate =
            store.accept(session("other"), run("other", "other"), "key", "a".repeat(64));
        assertTrue(duplicate.replay());
        assertEquals(first.context(), duplicate.context());
        assertEquals("r", store.lookup("key").orElseThrow().context().runId());
        assertTrue(new SqliteSessionRepository(root).findById("s").isPresent());
        assertTrue(new SqliteSessionRepository(root).findById("other").isEmpty());
      }
      try (var restored = new ConversationAdmissionStore(root, clock)) {
        assertEquals(RunStatus.UNKNOWN, restored.lookup("key").orElseThrow().status());
        assertTrue(
            restored
                .accept(session("other"), run("other", "other"), "key", "a".repeat(64))
                .replay());
      }
    }
  }

  @Test
  void admissionStatusChecksTheExactContextWithoutReservingAnotherRun() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        var context = run("r", "s");
        assertTrue(store.statusFor(context, OperationConflictException::new).isEmpty());
        store.accept(session("s"), context, null, null);
        assertEquals(
            RunStatus.QUEUED,
            store.statusFor(context, OperationConflictException::new).orElseThrow());
        assertThrows(
            OperationConflictException.class,
            () -> store.statusFor(run("r", "other"), OperationConflictException::new));
        assertEquals(context, store.get("r").orElseThrow().context());
        assertTrue(new SqliteSessionRepository(root).findById("other").isEmpty());
      }
    }
  }

  /** 会話履歴と受付記録の管理で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void changedRequestCannotReuseAKeyAndRejectedSessionIsNotPersisted() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        store.accept(session("s"), run("r", "s"), "key", "a".repeat(64));
        assertThrows(
            IdempotencyConflictException.class,
            () -> store.accept(session("other"), run("other", "other"), "key", "b".repeat(64)));
        assertTrue(new SqliteSessionRepository(root).findById("other").isEmpty());
      }
    }
  }

  /** 会話履歴と受付記録の管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void sessionsAreExclusiveUntilActualRunnerCleanupEvenAfterCancellation() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        store.accept(session("s"), run("r", "s"), null, null);
        store.accept(session("other"), run("other", "other"), null, null);
        var conflict =
            assertThrows(
                SessionBusyException.class,
                () -> store.accept(session("s"), run("next", "s"), null, null));
        assertEquals("r", conflict.runId());
        store.transition("r", RunStatus.CANCELLED);
        assertThrows(
            SessionBusyException.class,
            () -> store.accept(session("s"), run("next", "s"), null, null));
        store.release("r");
        assertFalse(store.accept(session("s"), run("next", "s"), null, null).replay());
      }
    }
  }

  /** 会話履歴と受付記録の管理で、時刻や期限に応じて、待機・実行・保存の扱いを切り替えることを確認する。 */
  @Test
  void expiredKeysNeverAutomaticallyCreateAnotherRun() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        store.accept(session("s"), run("r", "s"), "key", "a".repeat(64));
      }
      var later = Clock.fixed(clock.instant().plus(Duration.ofDays(8)), ZoneOffset.UTC);
      try (var store = new ConversationAdmissionStore(root, later)) {
        assertThrows(IdempotencyExpiredException.class, () -> store.lookup("key"));
        assertThrows(
            IdempotencyExpiredException.class,
            () -> store.accept(session("s"), run("next", "s"), "key", "a".repeat(64)));
        assertTrue(store.get("next").isEmpty());
      }
    }
  }

  /** 会話履歴と受付記録の管理で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void concurrentReceiptAndSessionAdmissionProduceOnlyOneRun() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock);
          var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var tasks =
            java.util.stream.IntStream.range(0, 2)
                .mapToObj(i ->
                    executor.submit(() -> {
                      barrier.await();
                      return store.accept(session("s"), run("r" + i, "s"), "key", "a".repeat(64));
                    }))
                .toList();
        var a = tasks.get(0).get(10, java.util.concurrent.TimeUnit.SECONDS);
        var b = tasks.get(1).get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(a.context(), b.context());
        assertNotEquals(a.replay(), b.replay());
      }
    }
  }

  /** 会話履歴と受付記録の管理で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void failedMetadataValidationRollsBackRunLeaseAndReceipt() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        store.accept(session("s"), run("r", "s"), null, null);
        store.release("r");
        var changed =
            new SessionMetadata("s", "project", "changed title", clock.instant(), clock.instant());
        assertThrows(
            IllegalArgumentException.class,
            () -> store.accept(changed, run("next", "s"), "bad", "a".repeat(64)));
        assertTrue(store.get("next").isEmpty());
        assertTrue(store.lookup("bad").isEmpty());
        store.accept(session("s"), run("good", "s"), "good", "a".repeat(64));
      }
    }
  }

  /** 会話履歴と受付記録の管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void anotherStoreCannotReleaseAStillLiveOwnersSession() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var first = new ConversationAdmissionStore(root, clock);
          var other = new ConversationAdmissionStore(root, clock)) {
        first.accept(session("s"), run("r", "s"), null, null);
        other.release("r");
        assertEquals(RunStatus.QUEUED, first.get("r").orElseThrow().status());
        assertThrows(
            SessionBusyException.class,
            () -> other.accept(session("s"), run("next", "s"), null, null));
      }
    }
  }

  /** 旧形式シェルについて、排他入力実行待ちを保持することを確認する。 */
  @Test
  void legacyShellRetainsItsExclusiveInputQueueButOnlyOneRunCanExecute() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        var first =
            new AgentRunContext("first", "s", root, "project", AgentRunContext.RequestSource.SHELL);
        var pending =
            new AgentRunContext(
                "pending", "s", root, "project", AgentRunContext.RequestSource.SHELL);
        store.accept(session("s"), first, null, null);
        store.accept(session("s"), pending, null, null);
        assertThrows(SessionBusyException.class, () -> store.startExecution(pending));
        store.transition("first", RunStatus.COMPLETED);
        store.release("first");
        assertThrows(
            SessionBusyException.class,
            () -> store.accept(session("s"), run("web", "s"), null, null));
        store.startExecution(pending);
        store.transition("pending", RunStatus.RUNNING);
        assertEquals(RunStatus.RUNNING, store.get("pending").orElseThrow().status());
      }
    }
  }

  /** 会話履歴と受付記録の管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void externalReplyWaitRetainsSessionUntilCancellationAndCanResumeSameRun() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        var owner = run("r", "s");
        store.accept(session("s"), owner, null, null);
        store.transition("r", RunStatus.RUNNING);
        store.transition("r", RunStatus.WAITING);
        store.release("r");
        assertEquals(RunStatus.WAITING, store.get("r").orElseThrow().status());
        assertNull(store.get("r").orElseThrow().completedAt());
        assertThrows(
            SessionBusyException.class,
            () -> store.accept(session("s"), run("next", "s"), null, null));
        assertThrows(
            SessionBusyException.class,
            () ->
                store.accept(
                    session("s"),
                    new AgentRunContext(
                        "shell", "s", root, "project", AgentRunContext.RequestSource.SHELL),
                    null,
                    null));
        store.reserveKnownSession(owner);
        store.startExecution(owner);
        store.transition("r", RunStatus.RUNNING);
        store.transition("r", RunStatus.WAITING);
        store.release("r");
        store.transition("r", RunStatus.CANCELLED);
        store.accept(session("s"), run("next", "s"), null, null);
      }
    }
  }

  /** 会話履歴と受付記録の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void waitingSessionRemainsReservedAcrossOwnerShutdown() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      try (var store = new ConversationAdmissionStore(root, clock)) {
        store.accept(session("s"), run("r", "s"), null, null);
        store.transition("r", RunStatus.RUNNING);
        store.transition("r", RunStatus.WAITING);
        store.release("r");
      }
      try (var restored = new ConversationAdmissionStore(root, clock)) {
        assertEquals(RunStatus.WAITING, restored.get("r").orElseThrow().status());
        assertNull(restored.get("r").orElseThrow().completedAt());
        assertThrows(
            SessionBusyException.class,
            () -> restored.accept(session("s"), run("next", "s"), null, null));
      }
    }
  }

  /** 会話履歴と受付記録の管理で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void registryAdoptsWaitingAdmissionOnceAndResumesOriginalReceiptAfterRestart() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var source = new org.sqlite.SQLiteDataSource();
      source.setUrl("jdbc:sqlite:" + root.resolve("runs.db"));
      var owner = run("r", "s");
      try (var store = new ConversationAdmissionStore(root, clock);
          var registry = new RunRegistry(clock, source)) {
        registry.setAdmissions(store);
        store.accept(session("s"), owner, "key", "a".repeat(64));
        registry.register(owner);
        assertTrue(registry.transition("r", RunStatus.RUNNING, null));
        assertTrue(registry.transition("r", RunStatus.WAITING, null));
        store.release("r");
        try (var competing = new ConversationAdmissionStore(root, clock)) {
          assertFalse(competing.claimWaiting(owner));
        }
      }
      try (var store = new ConversationAdmissionStore(root, clock);
          var registry = new RunRegistry(clock, source);
          var competing = new ConversationAdmissionStore(root, clock);
          var competingRegistry = new RunRegistry(clock, source)) {
        registry.setAdmissions(store);
        competingRegistry.setAdmissions(competing);
        assertThrows(
            SessionBusyException.class,
            () -> store.accept(session("s"), run("next", "s"), null, null));
        assertFalse(
            store.claimWaiting(
                new AgentRunContext(
                    "r",
                    "s",
                    root.resolve("different"),
                    "project",
                    AgentRunContext.RequestSource.WEB)));
        assertTrue(registry.claimWaiting(owner));
        assertFalse(competingRegistry.claimWaiting(owner));
        store.startExecution(owner);
        assertTrue(registry.transition("r", RunStatus.RUNNING, null));
        assertEquals(RunStatus.RUNNING, store.lookup("key").orElseThrow().status());
        assertTrue(registry.transition("r", RunStatus.COMPLETED, null));
        store.release("r");
        assertEquals(owner, store.lookup("key").orElseThrow().context());
        store.accept(session("s"), run("next", "s"), null, null);
      }
    }
  }
}
