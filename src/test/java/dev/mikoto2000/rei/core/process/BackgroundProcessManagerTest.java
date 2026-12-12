package dev.mikoto2000.rei.core.process;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.service.SystemShellService;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.BackgroundProcessFailedPayload;
import dev.mikoto2000.rei.event.BackgroundProcessStartedPayload;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.temporal.ManualMonotonicTimeSource;
import dev.mikoto2000.rei.temporal.MonotonicTimeSource;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** バックグラウンドプロセス管理の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("e2e")
class BackgroundProcessManagerTest {
  /** 検証に使う管理。 */
  private final BackgroundProcessManager manager =
      new BackgroundProcessManager(new SystemShellService());

  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path tempDir;

  /** 次の検証へ状態を持ち越さないよう、利用した資源と保存先を片付ける。 */
  @AfterEach
  void tearDown() {
    manager.shutdown();
  }

  /** 外部プロセスの管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void spawnReturnsImmediatelyAndCapturesOutput() throws Exception {
    long started = System.nanoTime();

    BackgroundProcessSnapshot spawned = manager.spawnCommandLine(javaCommand("run"), tempDir);

    long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
    assertTrue(elapsedMillis < 1000);
    assertNotNull(spawned.processId());
    assertTrue(spawned.pid() > 0);
    assertEquals(BackgroundProcessStatus.RUNNING, spawned.status());

    // The process writes two independent pipes. Either reader can publish its line first.
    var actual =
        org.awaitility.Awaitility.await()
            .atMost(java.time.Duration.ofSeconds(5))
            .until(
                () -> manager.status(spawned.processId(), 100),
                snapshot ->
                    snapshot.stdout().contains("ready") && snapshot.stderr().contains("err-ready"));
    assertEquals(BackgroundProcessStatus.RUNNING, actual.status());
  }

  /** 状態について、終了済みプロセスを伝えることを確認する。 */
  @Test
  void statusReportsExitedProcessAndExitCode() throws Exception {
    BackgroundProcessSnapshot spawned = manager.spawnCommandLine(javaCommand("exit", "7"), tempDir);

    BackgroundProcessSnapshot actual =
        awaitStatus(spawned.processId(), BackgroundProcessStatus.EXITED);

    assertEquals(7, actual.exitCode());
    assertTrue(actual.stdout().contains("fixture stdout"));
    assertTrue(actual.stderr().contains("fixture stderr"));
  }

  /** 外部プロセスの管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void killTerminatesManagedProcessOnly() throws Exception {
    BackgroundProcessSnapshot spawned = manager.spawnCommandLine(javaCommand("run"), tempDir);
    awaitStdout(spawned.processId(), "ready");

    BackgroundProcessSnapshot killed = manager.kill(spawned.processId());
    BackgroundProcessSnapshot actual =
        awaitStatus(spawned.processId(), BackgroundProcessStatus.KILLED);

    assertEquals(BackgroundProcessStatus.KILLED, killed.status());
    assertEquals(BackgroundProcessStatus.KILLED, actual.status());
    assertTrue(killed.message().contains("killed"));
  }

  /** 強制終了について、なし見つかったを返すことを確認する。 */
  @Test
  void killReturnsNotFoundForUnknownProcess() {
    BackgroundProcessSnapshot actual = manager.kill("proc-missing");

    assertEquals(BackgroundProcessStatus.FAILED, actual.status());
    assertEquals(false, actual.found());
  }

  /** 外部プロセスの管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void managesMultipleProcessesIndependently() throws Exception {
    BackgroundProcessSnapshot first = manager.spawnCommandLine(javaCommand("run"), tempDir);
    BackgroundProcessSnapshot second = manager.spawnCommandLine(javaCommand("run"), tempDir);
    awaitStdout(first.processId(), "ready");
    awaitStdout(second.processId(), "ready");

    manager.kill(first.processId());
    BackgroundProcessSnapshot killed =
        awaitStatus(first.processId(), BackgroundProcessStatus.KILLED);
    BackgroundProcessSnapshot stillRunning = manager.status(second.processId(), 100);

    assertEquals(BackgroundProcessStatus.KILLED, killed.status());
    assertEquals(BackgroundProcessStatus.RUNNING, stillRunning.status());
  }

  /** 外部プロセスの管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void elapsedSecondsUsesMonotonicClockInsteadOfWallClock() throws Exception {
    ManualMonotonicTimeSource monotonic = new ManualMonotonicTimeSource(1_000_000_000L);
    BackgroundProcessManager manager =
        new BackgroundProcessManager(
            new SystemShellService(),
            Clock.fixed(Instant.parse("2026-08-16T16:30:00Z"), ZoneId.of("Asia/Tokyo")),
            monotonic);
    try {
      BackgroundProcessSnapshot spawned = manager.spawnCommandLine(javaCommand("run"), tempDir);
      awaitStdout(spawned.processId(), "ready", manager);

      monotonic.advanceNanos(2_500_000_000L);
      BackgroundProcessSnapshot actual = manager.status(spawned.processId(), 100);

      assertEquals(2.5d, actual.elapsedSeconds(), 0.001d);
      assertEquals(Instant.parse("2026-08-16T16:30:00Z"), actual.startedAt());
    } finally {
      manager.shutdown();
    }
  }

  /** 外部プロセスの管理で、時刻や期限に応じて、待機・実行・保存の扱いを切り替えることを確認する。 */
  @Test
  void timeoutBoundaryAlwaysLeavesEitherCompletedOutputOrValidManagedId() throws Exception {
    BackgroundProcessSnapshot spawned = manager.spawnCommandLine(javaCommand("exit", "0"), tempDir);

    BackgroundProcessSnapshot observed =
        manager.await(spawned.processId(), java.time.Duration.ZERO);

    assertTrue(
        observed.status() == BackgroundProcessStatus.RUNNING
            || observed.status() == BackgroundProcessStatus.EXITED);
    assertTrue(manager.status(spawned.processId(), 100).found());
  }

  /** 外部プロセスの管理で、状態の変化と結果を、通知・表示の契約に従って伝えることを確認する。 */
  @Test
  void processLifecyclePublishesEvents() throws Exception {
    InMemoryAgentEventBus bus = new InMemoryAgentEventBus();
    List<AgentEvent> events = new java.util.concurrent.CopyOnWriteArrayList<>();
    bus.subscribe(events::add);
    BackgroundProcessManager manager =
        new BackgroundProcessManager(
            new SystemShellService(),
            Clock.fixed(Instant.parse("2026-08-16T16:30:00Z"), ZoneId.of("Asia/Tokyo")),
            MonotonicTimeSource.system(),
            new AgentEventFactory(Clock.systemUTC()),
            bus);
    try {
      BackgroundProcessSnapshot spawned =
          manager.spawnCommandLine(javaCommand("exit", "0"), tempDir);
      awaitStatus(spawned.processId(), BackgroundProcessStatus.EXITED, manager);

      long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
      while (events.stream()
              .noneMatch(event -> event.type() == AgentEventType.BACKGROUND_PROCESS_COMPLETED)
          && System.nanoTime() < deadline) Thread.sleep(10);

      assertEquals(AgentEventType.BACKGROUND_PROCESS_STARTED, events.get(0).type());
      assertTrue(
          events.stream()
              .anyMatch(event -> event.type() == AgentEventType.BACKGROUND_PROCESS_COMPLETED));
    } finally {
      manager.shutdown();
    }
  }

  /** 符号化された実行引数から秘密を復元できるログを開始時・失敗時とも残さない。 */
  @Test
  void shellLifecycleMasksTheOriginalCommandBeforeEncoding() throws Exception {
    String command = "$password='review-secret-123'; Write-Output ok";
    String encoded = new SystemShellService().shellCommandLine("powershell", command).getLast();
    for (boolean fail : List.of(false, true)) {
      var bus = new InMemoryAgentEventBus();
      List<AgentEvent> events = new java.util.concurrent.CopyOnWriteArrayList<>();
      bus.subscribe(events::add);
      var shell =
          new SystemShellService() {
            @Override
            public List<String> shellCommandLine(String executable, String original) {
              if (original.equals("$PSVersionTable.PSVersion.ToString()"))
                return javaCommand("exit", "0");
              assertTrue(original.contains("FromBase64String") || original.contains(command));
              return fail
                  ? List.of(
                      tempDir.resolve("missing-executable").toString(), "-EncodedCommand", encoded)
                  : javaCommand("exit", "0", encoded);
            }
          };
      var observed =
          new BackgroundProcessManager(
              shell,
              Clock.systemUTC(),
              MonotonicTimeSource.system(),
              new AgentEventFactory(Clock.systemUTC()),
              bus);
      try {
        var run = observed.spawnShell(command, tempDir);
        String logged;
        if (fail) {
          assertEquals(BackgroundProcessStatus.FAILED, run.status());
          logged = ((BackgroundProcessFailedPayload) events.getFirst().payload()).command();
        } else {
          var result = observed.await(run.processId(), java.time.Duration.ofSeconds(5));
          assertEquals(0, result.exitCode());
          assertTrue(result.stdout().contains("fixture stdout"));
          logged = ((BackgroundProcessStartedPayload) events.getFirst().payload()).command();
        }
        assertTrue(logged.contains("[REDACTED]"));
        assertTrue(logged.contains("Write-Output ok"));
        assertFalse(logged.contains("review-secret-123"));
        assertFalse(logged.contains(encoded));
      } finally {
        observed.shutdown();
      }
    }
  }

  /** 検証用に、必要な状態が整ってから先へ進むため、標準出力を待つ。 */
  private BackgroundProcessSnapshot awaitStdout(String processId, String expectedLine)
      throws Exception {
    return awaitStdout(processId, expectedLine, manager);
  }

  /** 検証用に、必要な状態が整ってから先へ進むため、標準出力を待つ。 */
  private BackgroundProcessSnapshot awaitStdout(
      String processId, String expectedLine, BackgroundProcessManager manager) throws Exception {
    long deadline = System.currentTimeMillis() + 5000;
    BackgroundProcessSnapshot snapshot;
    do {
      snapshot = manager.status(processId, 100);
      if (snapshot.stdout().contains(expectedLine)) {
        return snapshot;
      }
      Thread.sleep(50);
    } while (System.currentTimeMillis() < deadline);
    return snapshot;
  }

  /** 検証用に、必要な状態が整ってから先へ進むため、状態を待つ。 */
  private BackgroundProcessSnapshot awaitStatus(
      String processId, BackgroundProcessStatus expectedStatus) throws Exception {
    return awaitStatus(processId, expectedStatus, manager);
  }

  /** 検証用に、必要な状態が整ってから先へ進むため、状態を待つ。 */
  private BackgroundProcessSnapshot awaitStatus(
      String processId, BackgroundProcessStatus expectedStatus, BackgroundProcessManager manager)
      throws Exception {
    long deadline = System.currentTimeMillis() + 5000;
    BackgroundProcessSnapshot snapshot;
    do {
      snapshot = manager.status(processId, 100);
      if (snapshot.status() == expectedStatus) {
        return snapshot;
      }
      Thread.sleep(50);
    } while (System.currentTimeMillis() < deadline);
    return snapshot;
  }

  /** {@code javaCommand} の条件を再現するための補助情報を返す。 */
  private List<String> javaCommand(String... args) {
    return dev.mikoto2000.rei.testsupport.JavaFixtureCommand.command(
        tempDir, LongRunningProcessFixture.class, args);
  }

  /** 検証用に、外部プロセスの管理において、判定期間かどうかを判定する。 */
  private boolean isWindows() {
    return System.getProperty("os.name").toLowerCase().contains("win");
  }

  /** 自分が所有する対象観測内容について、別のプロジェクト会話を受け付けないことを確認する。 */
  @Test
  void ownedObservationRejectsAnotherProjectSessionOrRoot() throws Exception {
    BackgroundProcessSnapshot spawned;
    var scope =
        dev.mikoto2000.rei.core.chat.AgentRunScope.open(
            new dev.mikoto2000.rei.core.chat.AgentRunContext("r", "session", tempDir, "project"));
    try (scope) {
      spawned = manager.spawnCommandLine(javaCommand("exit", "0"), tempDir);
    }
    awaitStatus(spawned.processId(), BackgroundProcessStatus.EXITED);
    assertTrue(manager.statusOwned(spawned.processId(), "project", "session", tempDir).found());
    org.junit.jupiter.api.Assertions.assertFalse(
        manager.statusOwned(spawned.processId(), "other", "session", tempDir).found());
    org.junit.jupiter.api.Assertions.assertFalse(
        manager.statusOwned(spawned.processId(), "project", "other", tempDir).found());
    org.junit.jupiter.api.Assertions.assertFalse(
        manager
            .statusOwned(spawned.processId(), "project", "session", tempDir.resolve("other"))
            .found());
  }
}
