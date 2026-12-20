package dev.mikoto2000.rei.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.goalstop.GoalStop;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** File-backed SQLite with a competing commit at the Goal writer boundary. */
@Tag("integration")
class GoalStopSqliteTest {
  @TempDir Path directory;
  private DriverManagerDataSource second;
  private GoalRepository goals;
  private final AtomicBoolean compete = new AtomicBoolean();
  private final AtomicBoolean loseCommit = new AtomicBoolean();
  private Runnable afterAcceptance = () -> {};
  private final java.util.List<GoalLoopService> runningLoops = new java.util.ArrayList<>();

  @org.junit.jupiter.api.AfterEach
  void closeLoops() {
    runningLoops.forEach(GoalLoopService::closeStopConfirmations);
  }

  @BeforeEach
  void setup() throws SQLException {
    String url = "jdbc:sqlite:" + directory.resolve("goals.db");
    second = new DriverManagerDataSource(url);
    try (var connection = second.getConnection();
        var sql = connection.createStatement()) {
      try (var mode = sql.executeQuery("PRAGMA journal_mode=WAL")) {
        assertTrue(mode.next());
        assertEquals("wal", mode.getString(1));
      }
      sql.execute("CREATE TABLE scheduler_tick(tick INTEGER)");
    }
    goals =
        new GoalRepository(
            new DriverManagerDataSource(url) {
              @Override
              public Connection getConnection() throws SQLException {
                var actual = super.getConnection();
                var finalizing = new AtomicBoolean();
                return (Connection)
                    Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[] {Connection.class},
                        (proxy, method, args) -> {
                          if (method.getName().equals("prepareStatement")
                              && (((String) args[0]).startsWith("UPDATE agent_goals SET")
                                  || ((String) args[0]).startsWith("INSERT INTO agent_goal_stops"))
                              && compete.compareAndSet(true, false)) {
                            try (var peer = second.getConnection();
                                var writer = peer.createStatement()) {
                              writer.executeUpdate("INSERT INTO scheduler_tick VALUES(1)");
                            }
                          }
                          if (method.getName().equals("prepareStatement")
                              && ((String) args[0])
                                  .startsWith("UPDATE agent_goal_stops SET result='CANCELLED'"))
                            finalizing.set(true);
                          try {
                            var result = method.invoke(actual, args);
                            if (method.getName().equals("commit")
                                && finalizing.get()
                                && loseCommit.compareAndSet(true, false))
                              throw new org.sqlite.SQLiteException(
                                  "synthetic lost commit response",
                                  org.sqlite.SQLiteErrorCode.SQLITE_BUSY);
                            return result;
                          } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                          }
                        });
              }
            },
            Clock.systemUTC()) {
          @Override
          StopRequest acceptStop(
              String project, String id, String request, GoalStop.Target target) {
            var saved = super.acceptStop(project, id, request, target);
            if (saved != null && saved.inserted()) afterAcceptance.run();
            return saved;
          }
        };
  }

  private GoalRepository.Goal create() {
    return goals.create(
        new AgentRunContext("source", "session", directory, "project"),
        "Synthetic output",
        "out.txt",
        "a".repeat(64),
        3,
        3);
  }

  private GoalLoopService loop(GoalRepository repository, GoalLoopService.Gateway gateway) {
    var loop =
        new GoalLoopService(
            repository,
            new FileGoalVerifier(),
            gateway,
            new ToolPermissionProperties(true, null, null, null),
            new GoalEvents(event -> {}, Clock.systemUTC()));
    runningLoops.add(loop);
    return loop;
  }

  @Test
  void claimedStopSurvivesCompetingCommit() {
    var goal = create();
    var claim = goals.claim("project", goal.id());
    compete.set(true);
    assertEquals("BLOCKED", goals.stop(claim, "BLOCKED", "synthetic_stop").status());
    assertFalse(compete.get());
    assertEquals("BLOCKED", goals.get("project", goal.id()).status());
  }

  @Test
  void productCancelSurvivesCompetingCommit() {
    var goal = create();
    var loop = loop(goals, (claim, run, done) -> {});
    loop.run("project", goal.id());
    compete.set(true);
    assertEquals("CANCELLED", loop.cancel("project", goal.id()).status());
    assertFalse(compete.get());
    assertEquals("CANCELLED", goals.attempts("project", goal.id()).getFirst().status());
  }

  @Test
  void originalRunCancellationCommitsAttemptAndGoalDespitePeerWriteAndInterrupt() {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    compete.set(true);
    Thread.currentThread().interrupt();
    try {
      gateway.callback.accept(
          new GoalLoopService.Outcome(
              dev.mikoto2000.rei.core.chat.ChatExecutionResult.cancelled()));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
    assertFalse(compete.get());
    assertEquals("PAUSED", goals.get("project", goal.id()).status());
    assertEquals("CANCELLED", goals.attempts("project", goal.id()).getFirst().status());
    assertEquals(1, gateway.dispatches.get());
    assertEquals(0, gateway.notifications.get());
  }

  private static final class SyntheticGateway implements GoalLoopService.Gateway {
    private final AtomicInteger dispatches = new AtomicInteger();
    private final AtomicInteger notifications = new AtomicInteger();
    private final AtomicBoolean ended = new AtomicBoolean();
    private Consumer<GoalLoopService.Outcome> callback;
    private GoalRepository.Claim claim;

    @Override
    public void dispatch(
        GoalRepository.Claim claim, String run, Consumer<GoalLoopService.Outcome> done) {
      dispatches.incrementAndGet();
      callback = done;
      this.claim = claim;
    }

    @Override
    public void cancel(GoalRepository.Goal goal) {
      notifications.incrementAndGet();
    }

    @Override
    public String stopRunState(String project, String session, String run) {
      return ended.get() ? "CANCELLED" : "RUNNING";
    }

    @Override
    public boolean stopReady(GoalRepository.Goal goal, String run) {
      return ended.get();
    }

    @Override
    public boolean isInFlight(GoalRepository.Goal goal) {
      return !ended.get();
    }
  }

  @Test
  void busyBeforeAcceptanceIsQueryableAndSameRequestCanBeSubmittedAfterRelease() throws Exception {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    var target = goals.stopTarget("project", goal.id());
    var request = UUID.randomUUID();
    try (var peer = second.getConnection();
        var writer = peer.createStatement()) {
      writer.execute("BEGIN IMMEDIATE");
      try {
        var result = loop.requestStop("project", goal.id(), request, target);
        assertEquals("UNCONFIRMED", result.acceptance());
        assertEquals("READY", result.savedGoalState());
        assertNull(result.requestResult());
        assertEquals("UNCONFIRMED", loop.stopStatus("project", goal.id(), request).acceptance());
      } finally {
        writer.execute("ROLLBACK");
      }
    }
    assertEquals(
        "CANCELLED", loop.requestStop("project", goal.id(), request, target).requestResult());
    assertEquals(0, gateway.dispatches.get());
    assertEquals(0, gateway.notifications.get());
    var another =
        goals.create(
            new AgentRunContext("other", "other-session", directory, "other-project"),
            "Different owner",
            "out.txt",
            "b".repeat(64),
            3,
            3);
    assertEquals(
        "REJECTED", loop.requestStop("other-project", another.id(), request, target).acceptance());
    assertEquals("READY", goals.get("other-project", another.id()).status());
  }

  @Test
  void pendingStopSurvivesReopeningAndConcurrentResendsCannotSendAgain() throws Exception {
    var goal = create();
    var other = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    var target = goals.stopTarget("project", goal.id());
    var request = UUID.randomUUID();
    try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var start = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.Callable<GoalStop.Result> submit =
          () -> {
            start.await();
            return loop.requestStop("project", goal.id(), request, target);
          };
      var first = workers.submit(submit);
      var duplicate = workers.submit(submit);
      start.countDown();
      for (var response : java.util.List.of(first.get(), duplicate.get())) {
        assertEquals("ACCEPTED", response.acceptance());
        assertEquals("RUNNING", response.savedGoalState());
        assertNull(response.requestResult());
        assertEquals("RUNNING", response.runState());
        assertEquals("UNKNOWN", response.externalState());
      }
    }
    assertThrows(RuntimeException.class, () -> goals.claim("project", other.id()));
    assertFalse(goals.reserveLlm(gateway.claim, target.runId()));
    gateway.callback.accept(
        new GoalLoopService.Outcome(
            dev.mikoto2000.rei.core.chat.ChatExecutionResult.failed("late synthetic response")));
    var reopened = new GoalRepository(second, Clock.systemUTC());
    var restarted = loop(reopened, gateway);
    assertNull(restarted.stopStatus("project", goal.id(), request).requestResult());
    assertThrows(
        IllegalArgumentException.class, () -> restarted.stopStatus("other", goal.id(), request));
    gateway.ended.set(true);
    assertEquals(
        "CANCELLED", restarted.requestStop("project", goal.id(), request, target).requestResult());
    assertEquals("CANCELLED", restarted.stopStatus("project", goal.id(), request).requestResult());
    assertEquals("RUNNING", reopened.claim("project", other.id()).goal().status());
    assertEquals(1, gateway.dispatches.get());
    assertEquals(1, gateway.notifications.get());
    assertEquals(
        1L,
        reopened.history("project", goal.id()).stream()
            .filter(entry -> entry.status().equals("CANCELLED"))
            .count());
  }

  @Test
  void oldGenerationWithoutRunCannotStopNewClaim() {
    var goal = create();
    var first = goals.claim("project", goal.id());
    var stale = goals.stopTarget("project", goal.id());
    goals.stop(first, "PAUSED", "synthetic_stop");
    var next = goals.claim("project", goal.id());
    var gateway = new SyntheticGateway();
    var result = loop(goals, gateway).requestStop("project", goal.id(), UUID.randomUUID(), stale);
    assertEquals("REJECTED", result.acceptance());
    assertTrue(goals.active(next));
    assertEquals(0, gateway.notifications.get());
  }

  @Test
  void reconciliationCannotPauseASecondGenerationBeforeItHasARun() {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    var first = goals.stopTarget("project", goal.id());
    gateway.ended.set(true);
    assertThrows(
        IllegalStateException.class,
        () ->
            loop.reconcile(
                "project", goal.id(), new GoalStop.Target(first.generation() - 1, first.runId())));
    assertEquals("PAUSED", loop.reconcile("project", goal.id(), first).status());
    goals.claim("project", goal.id());
    var second = goals.stopTarget("project", goal.id());
    assertEquals(first.generation() + 1, second.generation());
    assertNull(second.runId());
    assertEquals(first.runId(), goals.get("project", goal.id()).currentRunId());
    assertThrows(IllegalStateException.class, () -> loop.reconcile("project", goal.id(), first));
    assertThrows(
        IllegalStateException.class, () -> loop.reconcile("project", goal.id(), first.runId()));
    assertThrows(
        dev.mikoto2000.rei.application.state.OperationConflictException.class,
        () -> loop.cancel("project", goal.id(), first.runId(), 1L));
    assertEquals("RUNNING", goals.get("project", goal.id()).status());
    assertEquals("PAUSED", loop.reconcile("project", goal.id(), second).status());
  }

  @Test
  void exclusiveReadLockCannotSpendTheWholeSqliteDefaultTimeout() throws Exception {
    var goal = create();
    var loop = loop(goals, new SyntheticGateway());
    var target = goals.stopTarget("project", goal.id());
    var id = UUID.randomUUID();
    try (var peer = second.getConnection();
        var writer = peer.createStatement()) {
      writer.execute("PRAGMA journal_mode=DELETE");
      writer.execute("BEGIN EXCLUSIVE");
      try {
        long started = System.nanoTime();
        var result = loop.requestStop("project", goal.id(), id, target);
        assertEquals("UNCONFIRMED", result.acceptance());
        assertNull(result.requestResult());
        long elapsed =
            java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsed < 2000, "Initial stop response took " + elapsed + " ms");
      } finally {
        writer.execute("ROLLBACK");
      }
    }
    assertEquals("CANCELLED", loop.requestStop("project", goal.id(), id, target).requestResult());
  }

  @Test
  void terminalCallbackFinalizesTheExactReceiptAfterWriterReleaseWithoutResending()
      throws Exception {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    var target = goals.stopTarget("project", goal.id());
    var request = UUID.randomUUID();
    // A saved receipt can outlive the request handler's confirmation worker.
    assertTrue(goals.acceptStop("project", goal.id(), request.toString(), target).inserted());
    gateway.cancel(goals.get("project", goal.id()));
    var restarted = new GoalRepository(second, Clock.systemUTC());
    assertEquals(
        new GoalStop.Receipt(request.toString(), target, null),
        restarted.latestStop("project", goal.id()));
    try (var peer = second.getConnection();
        var writer = peer.createStatement()) {
      writer.execute("BEGIN IMMEDIATE");
      try {
        gateway.ended.set(true);
        gateway.callback.accept(
            new GoalLoopService.Outcome(
                dev.mikoto2000.rei.core.chat.ChatExecutionResult.cancelled()));
        Thread.sleep(1250);
        assertNull(loop.stopStatus("project", goal.id(), request).requestResult());
      } finally {
        writer.execute("ROLLBACK");
      }
    }
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline
        && !"CANCELLED".equals(loop.stopStatus("project", goal.id(), request).requestResult())) {
      Thread.sleep(25);
    }
    assertEquals("CANCELLED", loop.stopStatus("project", goal.id(), request).requestResult());
    assertEquals("CANCELLED", goals.get("project", goal.id()).status());
    assertEquals(
        new GoalStop.Receipt(request.toString(), target, "CANCELLED"),
        restarted.latestStop("project", goal.id()));
    assertEquals(1, gateway.dispatches.get());
    assertEquals(1, gateway.notifications.get());
    assertEquals(
        1L,
        goals.history("project", goal.id()).stream()
            .filter(entry -> entry.status().equals("CANCELLED"))
            .count());
  }

  @Test
  void delegatedStopRecordsClosureAfterWriterReleaseWithoutAnotherDispatch() throws Exception {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    insertDelegation(goal.id(), null);
    var target = goals.stopTarget("project", goal.id());
    var request = UUID.randomUUID();
    try (var peer = second.getConnection();
        var writer = peer.createStatement()) {
      afterAcceptance =
          () -> {
            try {
              writer.execute("BEGIN IMMEDIATE");
            } catch (SQLException failure) {
              throw new IllegalStateException(failure);
            }
          };
      var accepted = loop.requestStop("project", goal.id(), request, target);
      assertEquals("ACCEPTED", accepted.acceptance());
      assertNull(accepted.requestResult());
      assertEquals(1, gateway.notifications.get());
      gateway.ended.set(true);
      gateway.callback.accept(
          new GoalLoopService.Outcome(
              dev.mikoto2000.rei.core.chat.ChatExecutionResult.cancelled()));
      Thread.sleep(1250);
      assertEquals(0, frozen(goal.id()));
      assertNull(loop.stopStatus("project", goal.id(), request).requestResult());
      writer.execute("COMMIT");
    }
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline
        && loop.stopStatus("project", goal.id(), request).requestResult() == null) {
      Thread.sleep(25);
    }
    var finished = loop.stopStatus("project", goal.id(), request);
    assertEquals("CANCELLED", finished.requestResult());
    assertEquals(target, finished.target());
    assertEquals(1, frozen(goal.id()));
    assertEquals(1, gateway.dispatches.get());
    assertEquals(1, gateway.notifications.get());
    assertEquals(
        1L,
        goals.history("project", goal.id()).stream()
            .filter(entry -> entry.status().equals("CANCELLED"))
            .count());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1})
  void terminalRunWithBoundRootAndNoConfirmedStopRemainsPending(int previousFrozen) {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    var target = goals.stopTarget("project", goal.id());
    insertDelegation(goal.id(), "root");
    goals
        .jdbc()
        .sql("UPDATE goal_delegation_origins SET frozen=? WHERE goal=?")
        .params(previousFrozen, goal.id())
        .update();
    goals
        .jdbc()
        .sql(
            """
            CREATE TABLE checkpoint_parent_origins(
              root TEXT PRIMARY KEY, parent TEXT, authority TEXT, intent TEXT, confirmed TEXT)
            """)
        .update();
    goals
        .jdbc()
        .sql(
            "INSERT INTO checkpoint_parent_origins VALUES('root',?,'goal/v1/revision','intent',NULL)")
        .param(target.runId())
        .update();
    gateway.ended.set(true);
    var id = UUID.randomUUID();
    var reply = loop.requestStop("project", goal.id(), id, target);
    assertEquals("stop_evidence_unconfirmed", reply.diagnostic());
    gateway.callback.accept(
        new GoalLoopService.Outcome(dev.mikoto2000.rei.core.chat.ChatExecutionResult.cancelled()));
    var saved = loop.stopStatus("project", goal.id(), id);
    assertEquals("ACCEPTED", saved.acceptance());
    assertEquals("CANCELLED", saved.runState());
    assertEquals("RUNNING", saved.savedGoalState());
    assertNull(saved.requestResult());
    assertEquals(previousFrozen, frozen(goal.id()));
    assertEquals(1, gateway.dispatches.get());
    assertEquals(1, gateway.notifications.get());
  }

  private void insertDelegation(String goal, String root) {
    goals
        .jdbc()
        .sql(
            """
            INSERT INTO goal_delegation_origins(goal,definition,revision,principal,deadline,required,generation,run,root)
            VALUES (?, 'definition', 'revision', 'principal', '2099-01-01T00:00:00Z', 1, 'test-selection', ?, ?)
            """)
        .params(goal, goals.stopTarget("project", goal).runId(), root)
        .update();
  }

  private int frozen(String goal) {
    return goals
        .jdbc()
        .sql("SELECT frozen FROM goal_delegation_origins WHERE goal=?")
        .param(goal)
        .query(Integer.class)
        .single();
  }

  @Test
  void acceptanceAlsoObservesTerminalRunWhenCallbackRacedTheReceipt() throws Exception {
    var goal = create();
    var gateway = new SyntheticGateway();
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    var target = goals.stopTarget("project", goal.id());
    var request = UUID.randomUUID();
    var accepted = loop.requestStop("project", goal.id(), request, target);
    assertEquals("ACCEPTED", accepted.acceptance());
    assertNull(accepted.requestResult());
    // Observe a terminal Run only after the original callback opportunity has passed.
    gateway.ended.set(true);
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline
        && loop.stopStatus("project", goal.id(), request).requestResult() == null) {
      Thread.sleep(25);
    }
    assertEquals("CANCELLED", loop.stopStatus("project", goal.id(), request).requestResult());
    assertEquals(1, gateway.dispatches.get());
    assertEquals(1, gateway.notifications.get());
  }

  @Test
  void acceptedReplyHasDeadlineEvenWhileTheOneRunNotificationIsStillSettling() throws Exception {
    var goal = create();
    var notifications = new AtomicInteger();
    var notified = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var gateway =
        new GoalLoopService.Gateway() {
          @Override
          public void dispatch(
              GoalRepository.Claim claim, String run, Consumer<GoalLoopService.Outcome> done) {}

          @Override
          public boolean requestRunStop(GoalRepository.Goal original, String run) {
            notifications.incrementAndGet();
            notified.countDown();
            try {
              return release.await(3, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              return false;
            }
          }
        };
    var loop = loop(goals, gateway);
    loop.run("project", goal.id());
    var target = goals.stopTarget("project", goal.id());
    var request = UUID.randomUUID();
    long started = System.nanoTime();
    try {
      var result = loop.requestStop("project", goal.id(), request, target);
      assertEquals(0, notified.getCount());
      assertEquals("ACCEPTED", result.acceptance());
      assertNull(result.requestResult());
      assertEquals("stop_response_deadline", result.diagnostic());
      assertTrue(System.nanoTime() - started < java.util.concurrent.TimeUnit.SECONDS.toNanos(2));
    } finally {
      release.countDown();
    }
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
    while (System.nanoTime() < deadline
        && loop.stopStatus("project", goal.id(), request).requestResult() == null) {
      Thread.sleep(25);
    }
    assertEquals("CANCELLED", loop.stopStatus("project", goal.id(), request).requestResult());
    assertEquals(1, notifications.get());
  }

  @Test
  void lostFinalCommitResponseIsResolvedFromReceiptWithoutRepeatingHistory() {
    var goal = create();
    var loop = loop(goals, (claim, run, done) -> {});
    var request = UUID.randomUUID();
    var target = goals.stopTarget("project", goal.id());
    loseCommit.set(true);
    assertEquals(
        "CANCELLED", loop.requestStop("project", goal.id(), request, target).requestResult());
    assertFalse(loseCommit.get());
    assertEquals("CANCELLED", loop.stopStatus("project", goal.id(), request).requestResult());
    assertEquals(
        1L,
        goals.history("project", goal.id()).stream()
            .filter(entry -> entry.status().equals("CANCELLED"))
            .count());
  }
}
