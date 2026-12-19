package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.testsupport.JavaFixtureCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("integration")
class ContextSelectionCrashTest {
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(strings = {"before", "during", "after"})
  void childTerminationExposesWholeOldOrWholeNewSelection(String phase) throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      new StorageDatabase(root)
          .transaction(db -> {
            try (var q = db.createStatement()) {
              q.execute(
                  "INSERT INTO context_selection_legacy VALUES('fixture','hash',6,'chat','PARTIAL')");
              q.execute(
                  "INSERT INTO context_selections VALUES('chat',1,3,'{\"scope\":\"chat\",\"revision\":1,\"throughSequence\":3,\"marker\":\"OLD\"}')");
            }
            return null;
          });
    }
    crash(phase);
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      new StorageDatabase(root)
          .read(db -> {
            try (var q = db.createStatement();
                var rows =
                    q.executeQuery(
                        "SELECT revision,through_sequence,record,status FROM context_selections JOIN context_selection_legacy USING(scope)")) {
              boolean committed = phase.equals("after");
              assertThat(rows.getLong(1)).isEqualTo(committed ? 2 : 1);
              assertThat(rows.getLong(2)).isEqualTo(committed ? 6 : 3);
              assertThat(rows.getString(3)).contains(committed ? "NEW" : "OLD");
              assertThat(rows.getString(4)).isEqualTo(committed ? "COMPLETE" : "PARTIAL");
            }
            return null;
          });
    }
  }

  @Test
  void haltAfterReconciliationBeforeStartupCommitCanBeRetriedWithoutDuplicateState()
      throws Exception {
    Files.writeString(
        root.resolve("sessions.json"),
        "[{\"sessionId\":\"chat\",\"projectId\":\"fixture\",\"title\":\"test\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]");
    var directory = Files.createDirectories(root.resolve("state/context/summaries"));
    Path original =
        directory.resolve(
            java.util.UUID.nameUUIDFromBytes(
                    "chat".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                + ".json");
    Files.writeString(original, "{\"summary\":\"OLD_UNTRUSTED\",\"throughSequence\":9}");
    crash("startup");
    assertThat(Files.readString(original)).contains("OLD_UNTRUSTED");
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      new StorageDatabase(root)
          .read(db -> {
            try (var q = db.createStatement();
                var rows =
                    q.executeQuery(
                        "SELECT count(*),state,gaps FROM context_selection_rebuild WHERE scope='chat'")) {
              assertThat(rows.getInt(1)).isEqualTo(1);
              assertThat(rows.getString(2)).isEqualTo("BLOCKED");
              assertThat(rows.getString(3)).contains("MISSING_TURN_RANGE");
            }
            return null;
          });
    }
  }

  private void crash(String phase) throws Exception {
    Path output = root.resolve("child-" + phase + ".log");
    var command =
        new ArrayList<>(
            JavaFixtureCommand.command(
                root, ContextSelectionCrashWorker.class, root.toString(), phase));
    // The launcher uses the Windows code page for redirected streams by default.
    command.addAll(1, List.of("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"));
    var child =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
    try {
      assertThat(child.waitFor(30, TimeUnit.SECONDS)).isTrue();
      String childOutput = Files.readString(output);
      assertThat(child.exitValue()).withFailMessage(childOutput).isEqualTo(23);
      System.out.println(
          "selection-crash phase=" + phase + " exit=" + child.exitValue() + "\n" + childOutput);
    } finally {
      if (child.isAlive()) child.destroyForcibly();
    }
  }
}
