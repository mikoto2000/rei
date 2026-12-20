package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.fixedreview.ReviewCommand;
import dev.mikoto2000.rei.implementation.ImplementationCommand;
import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import java.nio.file.*;
import java.util.*;
import picocli.CommandLine;
import static org.assertj.core.api.Assertions.*;

/** Current repositories on a detached island. No dispatcher, external caller or new owner. */
final class RestoredChecks {
  static void replay(Path root, String scenario) throws Exception {
    var c = StoragePeer.source(root, "memory-consolidation.db");
    var origin = new PersistentCheckpointRepository(c, new CheckpointProperties()).parentOrigin();
    var clock = StoragePeer.CLOCK;
    switch (scenario) {
      case "split" -> {
        var goals = new dev.mikoto2000.rei.goal.GoalRepository(c, clock);
        var saved = goals.get("project", "goal");
        assertThat(saved.sessionId()).isEqualTo("session");
        assertThat(saved.llmCallsUsed()).isEqualTo(2);
        assertThat(saved.status()).isEqualTo("STOPPED");
        assertThatThrownBy(() -> goals.claim("project", "goal"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("terminal");
        assertThat(goals.get("project", "goal")).isEqualTo(saved);
        var key = new ParentOrigin.Key("root", "project", "session", "A", "parent", "task", "authority");
        var slot = new ParentOrigin.Slot("slot", "child-slot", "input", "call");
        assertThat(origin.commands("root")).isEqualTo(Map.of("child-slot", "SAVED"));
        assertThatThrownBy(() -> origin.claim(key, slot)).isInstanceOf(IllegalStateException.class)
            .hasMessage("Parent checkpoint conflict");
        var children = new dev.mikoto2000.rei.subagent.DurableSubAgentRepository(
            StoragePeer.source(root, "memory.db"), clock);
        var owner = new dev.mikoto2000.rei.core.chat.AgentRunContext("parent", "session", root, "project");
        // Synthetic legacy IDs do not satisfy the current UUID grammar. Never mint replacements.
        for (String id : List.of("child", "second")) {
          assertThatThrownBy(() -> children.claim(owner, id, 2, "again"))
              .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid child ID");
        }
      }
      case "due" -> {
        dev.mikoto2000.rei.temporal.DueSeed.redeliver(c);
        dev.mikoto2000.rei.dot.DotCheck.redeliver(root.resolve("site"));
      }
      case "findings", "pending", "git" -> {
        var db = new StorageDatabase(root.resolve("site"));
        assertThat(root.resolve("site/.parent-owner")).isRegularFile();
        assertThatThrownBy(() -> {
          try (var boot = new ParentBoot(db, origin, root.resolve("independent"))) {
            throw new AssertionError("unexpected authority");
          }
        }).isInstanceOf(IllegalStateException.class).hasMessage("Parent activation closed or inconsistent");
        assertThat(db.parentBoot().get()).isNull();
        // With installation denied only the disabled command surface is available.
        if (scenario.equals("findings")) {
          dev.mikoto2000.rei.fixedreview.ReviewSeed.restored(c);
          disabled(new ReviewCommand(), "accept", "old-review", "--rev", "3", "--digest",
              dev.mikoto2000.rei.fixedreview.ReviewSeed.response());
        } else {
          var requests = new ImplementationRequestRepository(c, clock);
          for (var lane : List.of("DIRECT", "SPEC")) {
            var old = requests.get("old-" + lane);
            assertThat(old.projectId()).isEqualTo("project");
            assertThat(old.sessionId()).isEqualTo("session");
            assertThat(old.originRunId()).isEqualTo("run");
            assertThat(old.specificationVersion()).isOne();
            assertThat(old.receiptId()).isEqualTo("receipt-" + lane);
            assertThat(old.executionStatus()).isEqualTo("RESULT_AVAILABLE");
            assertThat(requests.claim(old.requestId(), "duplicate")).isFalse();
            assertThat(requests.get(old.requestId())).isEqualTo(old);
          }
          for (var op : List.of("accept", "commit", "merge", "reconcile")) {
            disabled(new ImplementationCommand(null, null), op, "impl", "--rev", "2");
          }
        }
      }
      default -> throw new AssertionError(scenario);
    }
  }

  private static void disabled(Object command, String... args) {
    var out = new java.io.StringWriter();
    assertThat(new CommandLine(command).setOut(new java.io.PrintWriter(out)).execute(args)).isEqualTo(4);
    assertThat(out.toString()).contains("CAPABILITY_UNVERIFIED");
  }
}
