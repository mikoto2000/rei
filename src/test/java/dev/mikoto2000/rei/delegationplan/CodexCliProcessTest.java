package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.mikoto2000.rei.storage.CodexCliJournal;
import dev.mikoto2000.rei.subagent.delegation.CodexCliFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CodexCliProcessTest {
  @TempDir Path root;
  private final CodexCliJournal journal = mock(CodexCliJournal.class);

  private SnapshotObservation run(String mode, byte[] input, BooleanSupplier stopped)
      throws Exception {
    var install = CodexCliFixture.provision(root, mode, "registration", "scope", "review");
    return CodexCliProcess.execute(
        install,
        input,
        "fixture",
        () -> Duration.ofSeconds(15),
        stopped,
        Runnable::run,
        journal,
        262144);
  }

  @Test
  void launchFailureAfterIntentNeverRetries() throws Exception {
    doAnswer(
            call -> {
              var executable =
                  root.resolve("install")
                      .resolve(
                          System.getProperty("os.name").startsWith("Windows")
                              ? "codex.exe"
                              : "codex");
              Files.move(executable, root.resolve("withdrawn"));
              return null;
            })
        .when(journal)
        .launchIntent();
    assertThatThrownBy(() -> run("cli-success", new byte[0], () -> false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Codex exec could not start");
    verify(journal).launchIntent();
    assertThat(root.resolve("issued")).doesNotExist();
  }

  @Test
  void closedStdinRejectsAnOtherwiseSuccessfulChild() throws Exception {
    // Larger than the anonymous pipe on both supported test platforms. The peer exits without
    // reading any bytes, after writing a complete successful JSONL result to its own stdout.
    assertThatThrownBy(() -> run("cli-closed-input", new byte[160 * 1024], () -> false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Incomplete Codex stream");
    verify(journal).exited(anyInt(), eq(false), eq("STDIN_INCOMPLETE"));
    assertThat(Files.readAllLines(root.resolve("issued"))).hasSize(1);
  }

  @Test
  void sendsTheExactFixedBytes() throws Exception {
    byte[] input = new byte[160 * 1024];
    new java.util.Random(47).nextBytes(input);
    assertThat(run("cli-hash", input, () -> false).successful()).isTrue();
    assertThat(Files.readString(root.resolve("digest")))
        .isEqualTo(
            java.util.HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(input)));
  }

  @Test
  void writerRechecksRevocationDuringTheSameSubmission() throws Exception {
    var caller = Thread.currentThread();
    var checks = new java.util.concurrent.atomic.AtomicInteger();
    assertThatThrownBy(() ->
            run(
                "cli-hash",
                new byte[160 * 1024],
                () -> Thread.currentThread() != caller && checks.incrementAndGet() > 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Incomplete Codex stream");
    verify(journal).launchIntent();
    verify(journal).exited(anyInt(), eq(false), eq("STDIN_INCOMPLETE"));
    assertThat(checks.get()).isGreaterThanOrEqualTo(2);
  }

  @Test
  void writerRefusesBeforeTheFirstByte() throws Exception {
    var caller = Thread.currentThread();
    assertThatThrownBy(
            () -> run("cli-hash", new byte[160 * 1024], () -> Thread.currentThread() != caller))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Incomplete Codex stream");
    verify(journal).exited(anyInt(), eq(false), eq("STDIN_INCOMPLETE"));
    if (Files.exists(root.resolve("digest"))) {
      assertThat(Files.readString(root.resolve("digest")))
          .isEqualTo(
              java.util.HexFormat.of()
                  .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest()));
    }
  }

  @Test
  void inheritedPipeDoesNotHoldTheSupervisorOrPretendThatTheWriterFinished() throws Exception {
    var caller = Thread.currentThread();
    var signalled = new AtomicBoolean();
    var published = root.resolve("root-pid");
    var clock = new java.util.concurrent.atomic.AtomicLong();
    BooleanSupplier stop =
        () -> {
          if (Thread.currentThread() != caller
              || !Files.exists(published)
              || !signalled.compareAndSet(false, true)) return false;
          try {
            org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> !Files.readString(published).isBlank());
            var process =
                ProcessHandle.of(Long.parseLong(Files.readString(published))).orElseThrow();
            Files.createFile(root.resolve("fork"));
            process.onExit().get(8, java.util.concurrent.TimeUnit.SECONDS);
            org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> Files.exists(root.resolve("holder")));
            clock.set(System.nanoTime());
            return true;
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        };
    try {
      assertThatThrownBy(() -> run("cli-inherited", new byte[160 * 1024], stop))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Incomplete Codex stream");
      assertThat(clock.get())
          .as("the original process exited with its child holding the pipes")
          .isPositive();
      assertThat(Duration.ofNanos(System.nanoTime() - clock.get()))
          .isLessThan(Duration.ofSeconds(8));
      verify(journal).exited(eq(0), eq(false), eq("STDIN_UNCONFIRMED"));
    } finally {
      Files.createFile(root.resolve("release"));
      if (Files.exists(root.resolve("holder"))) {
        org.awaitility.Awaitility.await()
            .atMost(Duration.ofSeconds(8))
            .until(() -> Files.exists(root.resolve("finished")));
        // This fixture owns these exact paths. Leave any unexpected entry untouched.
        var home = Path.of(Files.readString(root.resolve("issued")).strip());
        if (Files.exists(home)) {
          assertThat(home.toRealPath().getParent().getParent())
              .isEqualTo(Path.of(System.getProperty("java.io.tmpdir")).toRealPath());
          assertThat(home.getParent().getFileName().toString()).startsWith("rei-codex-cli-");
          assertThat(Files.readString(home.resolve("config.toml")))
              .isEqualTo(CodexCliProcess.CONFIG);
          Files.delete(home.resolve("config.toml"));
          Files.delete(home.resolve("workspace"));
          Files.delete(home);
          Files.delete(home.resolveSibling("probe"));
          Files.delete(home.getParent());
        }
      }
    }
  }

  @Test
  void bufferedTerminalAndUsageAreReceivedAfterHostStop() throws Exception {
    var stopped = new AtomicBoolean();
    var lateUsage = new AtomicBoolean();
    doAnswer(
            call -> {
              if (call.getArgument(1) == null) stopped.set(true);
              else if (stopped.get() && Long.valueOf(7).equals(call.getArgument(2)))
                lateUsage.set(true);
              return null;
            })
        .when(journal)
        .observe(any(), any(), any(), any(), isNull());
    var observation =
        run(
            "cli-success",
            "Review sources original".getBytes(StandardCharsets.UTF_8),
            stopped::get);
    assertThat(lateUsage).isTrue();
    assertThat(observation.successful()).isFalse();
    assertThat(observation.confirmsTermination()).isFalse();
    assertThat(observation.text()).isNull();
  }
}
