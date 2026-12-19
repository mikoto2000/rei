package dev.mikoto2000.rei.application.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 待機中実行キャンセルの結果と状態の契約を検証するテスト。 */
class QueuedRunCancellationTest {
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(
      value = RunStatus.class,
      names = {"FAILED", "UNKNOWN"})
  void observesExplicitTerminalOutcomeOnlyAfterRunnerReleasesExecution(RunStatus status) {
    var registry = new RunRegistry(Clock.systemUTC());
    var bus = new InMemoryAgentEventBus();
    var owner = new AgentRunContext("run", "session", Path.of("."), "p");
    registry.register(owner);
    try (var runs =
        new RunService(
            registry,
            bus,
            new AgentEventFactory(Clock.systemUTC()),
            new CommandCancellationService(),
            id -> false)) {
      var outcome = runs.terminalOutcome("run").toCompletableFuture();
      var announcement = runs.shellCommandFailureOutcome("run").toCompletableFuture();
      runs.execute(
          owner,
          () -> {
            runs.finishMissingTerminal(owner, status);
            assertEquals(status, runs.get("run").status());
            assertFalse(outcome.isDone());
            assertFalse(announcement.isDone());
          });
      assertEquals(status, outcome.join());
      assertEquals(
          status == RunStatus.FAILED ? Optional.of(true) : Optional.empty(), announcement.join());
    }
  }

  @Test
  void concurrentClaimsAllowOneAnnouncerEvenWhenTheRunAlreadyHasObservers() throws Exception {
    var clock = Clock.systemUTC();
    var registry = new RunRegistry(clock);
    var bus = new InMemoryAgentEventBus();
    var owner = new AgentRunContext("run", "session", Path.of("."), "p");
    registry.register(owner);
    try (var runs =
            new RunService(
                registry,
                bus,
                new AgentEventFactory(clock),
                new CommandCancellationService(),
                id -> false);
        var workers = Executors.newFixedThreadPool(2)) {
      var observer = runs.shellCommandFailureOutcome(owner.runId()).toCompletableFuture();
      var ready = new CyclicBarrier(2);
      java.util.concurrent.Callable<Boolean> claim =
          () -> {
            ready.await(5, TimeUnit.SECONDS);
            return runs.claimShellFailureAnnouncement(owner.runId());
          };
      var first = workers.submit(claim);
      var second = workers.submit(claim);
      assertTrue(first.get(5, TimeUnit.SECONDS) ^ second.get(5, TimeUnit.SECONDS));
      runs.execute(owner, () -> runs.finishMissingTerminal(owner, RunStatus.FAILED));
      assertEquals(Optional.of(true), observer.join());
      assertFalse(runs.claimShellFailureAnnouncement(owner.runId()));
    }
  }

  /** 実行の受付と状態管理で、秘密情報の保護と利用範囲が契約に従うことを確認する。 */
  @Test
  void runnerFailurePreservesRedactedUnderlyingCause() {
    var registry = new RunRegistry(Clock.systemUTC());
    var bus = new InMemoryAgentEventBus();
    var owner = new AgentRunContext("run", "session", Path.of("."), "p");
    registry.register(owner);
    try (var runs =
        new RunService(
            registry,
            bus,
            new AgentEventFactory(Clock.systemUTC()),
            new CommandCancellationService(),
            id -> false)) {
      runs.execute(
          owner,
          () -> {
            throw new IllegalStateException(
                "operation failed", new java.io.IOException("disk full password=hidden"));
          });
      assertEquals(RunStatus.FAILED, runs.get("run").status());
      assertTrue(
          runs.get("run")
              .failure()
              .message()
              .contains("operation failed → disk full password=[REDACTED]"));
    }
  }

  /** 実行の受付と状態管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void terminalCompletionCannotOverwriteAcceptedCancellationOrPublishFalseSuccess() {
    var registry = new RunRegistry(Clock.systemUTC());
    var bus = new InMemoryAgentEventBus();
    var owner = new AgentRunContext("run", "session", Path.of("."), "p");
    registry.register(owner);
    var events = new java.util.ArrayList<AgentEvent>();
    bus.subscribe(events::add);
    try (var runs =
        new RunService(
            registry,
            bus,
            new AgentEventFactory(Clock.systemUTC()),
            new CommandCancellationService(),
            id -> true)) {
      runs.cancel("run");
      runs.finishMissingTerminal(owner, RunStatus.COMPLETED);
      assertEquals(RunStatus.CANCELLED, runs.get("run").status());
      assertTrue(
          events.stream().noneMatch(event -> event.type() == AgentEventType.AGENT_RUN_COMPLETED));
    }
  }

  /** 実行の受付と状態管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancellationAfterQueueDispatchButBeforeLifecycleStartsNotifiesWithoutRunningWork() {
    var registry = new RunRegistry(Clock.systemUTC());
    var bus = new InMemoryAgentEventBus();
    var calls = new AtomicInteger();
    var work = new AtomicInteger();
    var owner = new AgentRunContext("run", "session", Path.of("."), "p");
    registry.register(owner);
    try (var runs =
        new RunService(
            registry,
            bus,
            new AgentEventFactory(Clock.systemUTC()),
            new CommandCancellationService(),
            id -> false)) {
      runs.onQueuedCancellation(
          "run",
          () -> {
            assertFalse(Thread.holdsLock(bus));
            calls.incrementAndGet();
          });
      runs.cancel("run");
      runs.execute(owner, work::incrementAndGet);
      runs.execute(owner, work::incrementAndGet);
      assertEquals(0, work.get());
      assertEquals(1, calls.get());
    }
  }

  /** 実行の受付と状態管理の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void explicitQueuedCancellationNotifiesOnceAfterTerminalStateIsPublished() {
    var registry = new RunRegistry(Clock.systemUTC());
    var bus = new InMemoryAgentEventBus();
    var calls = new AtomicInteger();
    var owner = new AgentRunContext("run", "session", Path.of("."), "p");
    registry.register(owner);
    try (var runs =
        new RunService(
            registry,
            bus,
            new AgentEventFactory(Clock.systemUTC()),
            new CommandCancellationService(),
            id -> true)) {
      runs.onQueuedCancellation(
          "run",
          () -> {
            assertFalse(Thread.holdsLock(bus));
            assertEquals(RunStatus.CANCELLED, runs.get("run").status());
            calls.incrementAndGet();
          });
      assertTrue(runs.cancel("run").accepted());
      assertFalse(runs.cancel("run").accepted());
      assertEquals(1, calls.get());
    }
  }
}
