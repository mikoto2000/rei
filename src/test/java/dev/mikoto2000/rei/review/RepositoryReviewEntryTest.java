package dev.mikoto2000.rei.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.core.Tools;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.contextbudget.RawToolResultStore;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@org.junit.jupiter.api.Tag("integration")
class RepositoryReviewEntryTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @CsvSource({
    "WORKTREE,omitted",
    "WORKTREE,empty",
    "WORKTREE,custom",
    "COMMIT,omitted",
    "COMMIT,empty",
    "COMMIT,custom"
  })
  void defaultExclusionsSurviveCustomPatternsAtEveryDepth(String mode, String option)
      throws Exception {
    Path root = Files.createDirectory(temporary.resolve("repository"));
    Files.writeString(root.resolve("source.java"), "source");
    for (var prefix : List.of("", "packages/editor/")) {
      for (var directory : List.of(".worktrees", "node_modules", "target", ".rei")) {
        var ignored = Files.createDirectories(root.resolve(prefix + directory + "/nested"));
        Files.writeString(ignored.resolve("ignored.java"), "must not be captured");
      }
    }
    Files.createDirectory(root.resolve("review"));
    Files.writeString(root.resolve("review/report.md"), "report");
    if (mode.equals("COMMIT")) {
      git(root, "init");
      git(root, "add", ".");
      git(
          root,
          "-c",
          "user.name=Fixture",
          "-c",
          "user.email=fixture@example.invalid",
          "commit",
          "-m",
          "fixture");
    }
    var data = temporary.resolve("data");
    try (var gate = new StorageMigrationCoordinator(data)) {
      gate.prepare();
    }
    var tools =
        new ReviewTools(
            new ReviewCoverageLedger(new StorageDatabase(data)),
            new RawToolResultStore(data),
            new Tools(),
            TokenEstimator.conservative());
    var owner = new AgentRunContext("run", "session", root, "project");
    try (var active = AgentRunScope.open(owner)) {
      var task =
          tools.beginRepositoryReview(
              mode,
              option.equals("omitted")
                  ? null
                  : option.equals("empty") ? List.of() : List.of("review/**"),
              100,
              1048576L);
      for (int n = 0;
          n < 30 && tools.reviewTaskStatus(task.id()).enumeration().equals("SCANNING");
          n++) tools.scanReviewSnapshot(task.id(), 100);
      var status = tools.reviewTaskStatus(task.id());
      assertThat(status.enumeration()).isEqualTo("SEALED");
      assertThat(status.errors()).isZero();
      assertThat(status.unscannedDirectories()).isZero();
      var targets = tools.listReviewTargets(task.id(), null, 100).entries();
      assertThat(targets)
          .filteredOn(e -> e.exclusionReason().isEmpty())
          .extracting(dev.mikoto2000.rei.durable.DurableTaskStore.FileEntry::path)
          .containsExactlyInAnyOrderElementsOf(
              option.equals("custom")
                  ? List.of("source.java")
                  : List.of("source.java", "review/report.md"));
      for (var prefix : List.of("", "packages/editor/")) {
        for (var directory : List.of(".worktrees", "node_modules", "target", ".rei"))
          assertThat(targets)
              .anyMatch(e ->
                  e.path().startsWith(prefix + directory)
                      && e.exclusionReason().startsWith("EXCLUDED:"));
      }
      if (mode.equals("WORKTREE"))
        assertThat(targets).noneMatch(e -> e.path().endsWith("ignored.java"));
    }
  }

  private static void git(Path root, String... arguments) throws Exception {
    var command = new java.util.ArrayList<>(List.of("git"));
    command.addAll(List.of(arguments));
    var process =
        new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
    String output =
        new String(
            process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    assertThat(process.waitFor()).withFailMessage(output).isZero();
  }

  @Test
  void registeredRepositoryReviewBlocksOwningRunEvenAfterInventorySeals() throws Exception {
    Path root = Files.createDirectory(temporary.resolve("repository"));
    Files.writeString(root.resolve("a.java"), "source");
    var data = temporary.resolve("data");
    try (var gate = new StorageMigrationCoordinator(data)) {
      gate.prepare();
    }
    var ledger = new ReviewCoverageLedger(new StorageDatabase(data));
    var tools =
        new ReviewTools(
            ledger, new RawToolResultStore(data), new Tools(), TokenEstimator.conservative());
    var owner = new AgentRunContext("run", "session", root, "project");
    {
      var active = AgentRunScope.open(owner);
      try (active) {
        var task = tools.beginRepositoryReview("WORKTREE", List.of(), 100, 1048576L);
        assertThatThrownBy(() -> tools.requireComplete(owner))
            .isInstanceOf(ExecutionStoppedException.class);
        tools.scanReviewSnapshot(task.id(), 100);
        assertThat(tools.reviewTaskStatus(task.id()).enumeration()).isEqualTo("SEALED");
        assertThat(tools.listReviewTargets(task.id(), null, 100).entries()).hasSize(1);
        assertThatThrownBy(() -> tools.requireComplete(owner))
            .isInstanceOf(ExecutionStoppedException.class);
      }
    }
    var unrelated = new AgentRunContext("another-run", "session", root, "project");
    var active = AgentRunScope.open(unrelated);
    try (active) {
      tools.requireComplete(unrelated);
    }
  }
}
