package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class PlanDisclosureTest {
  @TempDir Path root;
  private static final PlanDisclosure.Profile PROFILE =
      new PlanDisclosure.Profile("account", "registration", "model", "v1", "plan-scope");

  @Test
  void restoresTheSameEncodedBytesAfterModificationAndRestart() throws Exception {
    var project = Files.createDirectory(root.resolve("project"));
    var file = Files.writeString(project.resolve("report.md"), "the approved content");
    var owner = new Owner(project);
    var checkedFiles = new ArrayList<String>();
    var frozen =
        reopen()
            .freeze(
                owner,
                "goal",
                PROFILE,
                "review",
                "Review sources",
                "Summarize",
                List.of("report.md"),
                (tool, input) -> {
                  assertThat(tool).isEqualTo("readFile");
                  checkedFiles.add(input);
                });
    assertThat(checkedFiles).containsExactly(file.toRealPath().toString());
    Files.writeString(file, "switched after approval");
    var restored = reopen().restore(owner, frozen.reference());
    assertThat(restored.sources().getFirst().content()).isEqualTo("the approved content");
    assertThat(restored.toString()).doesNotContain("the approved content");
    assertThat(PlanDisclosure.fixed(restored).payloadDigest()).isEqualTo(frozen.payloadDigest());
    var other = new Owner(Files.createDirectory(root.resolve("other")));
    assertThatThrownBy(() -> reopen().restore(other, frozen.reference()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void declinesARejectedReadAndAnOutsidePathBeforeSnapshotCreation() throws Exception {
    var project = Files.createDirectory(root.resolve("project"));
    Files.writeString(project.resolve("report.md"), "read me");
    Files.writeString(root.resolve("outside.md"), "outside");
    var owner = new Owner(project);
    var service = reopen();
    assertThatThrownBy(() ->
            service.freeze(
                owner,
                "goal",
                PROFILE,
                "review",
                "Review",
                "Summarize",
                List.of("report.md"),
                (tool, input) -> {
                  throw new IllegalStateException("denied");
                }))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("denied");
    assertThatThrownBy(() ->
            service.freeze(
                owner,
                "goal",
                PROFILE,
                "review",
                "Review",
                "Summarize",
                List.of("../outside.md"),
                (tool, input) -> {
                  throw new AssertionError("must not authorize an outside path");
                }))
        .isInstanceOf(IllegalStateException.class);
  }

  private PlanDisclosure reopen() throws Exception {
    var db = root.resolve("store");
    try (var migration = new StorageMigrationCoordinator(db)) {
      migration.prepare();
    }
    return new PlanDisclosure(new ProtectedDelegationSnapshots(new StorageDatabase(db)));
  }

  private record Owner(Path projectRoot) implements ReadingRun {
    @Override
    public String runId() {
      return "run";
    }

    @Override
    public String conversationId() {
      return "session";
    }

    @Override
    public String projectId() {
      return "project";
    }

    @Override
    public String sourceName() {
      return "SHELL";
    }

    @Override
    public String modeName() {
      return "CHAT";
    }
  }
}
