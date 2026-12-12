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
    assertThatThrownBy(() -> run("cli-closed-input", new byte[2 * 1024 * 1024], () -> false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Incomplete Codex stream");
    verify(journal).exited(anyInt(), eq(false));
    assertThat(Files.readAllLines(root.resolve("issued"))).hasSize(1);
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
