package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;

@Tag("integration")
class SelectionHistoryRepositoryTest {
  @TempDir Path root;

  @Test
  void startupRetainsLegacyButNeverProjectsItsTextOrCursorAndRestartKeepsNewSnapshot() throws Exception {
    var legacy = new ConversationSummaryRepository(root);
    legacy.save("conversation", new ConversationSummary("UNSUPPORTED_DEPLOYMENT_COMPLETED", 20, Instant.now()));
    var original = Files.readString(ContextFiles.directory(root, "conversation").resolve("summaries/" + ContextFiles.key("conversation") + ".json"));
    try (var gate = new StorageMigrationCoordinator(root)) {
      assertThat(gate.prepare().backup()).isNotNull();
      var repository = new SelectionHistoryRepository(root);
      assertThat(repository.read("conversation")).isEqualTo(ConversationSummary.empty());
      var old = repository.snapshot("conversation");
      assertThat(old.legacyThrough()).isEqualTo(20);
      assertThat(old.throughSequence()).isZero();
      var block = CandidateBuilder.build("conversation", List.of(new CandidateBuilder.Positioned(1, new UserMessage("hold deployment")), new CandidateBuilder.Positioned(2, new AssistantMessage("ack")))).getFirst();
      repository.commit("conversation", old, List.of(block), 2);
      assertThat(repository.snapshot("conversation").state()).isEqualTo("PARTIAL");
      assertThat(repository.read("conversation").summary()).contains("hold deployment").doesNotContain("UNSUPPORTED_DEPLOYMENT_COMPLETED");
      assertThatThrownBy(() -> repository.commit("conversation", old, List.of(block), 3)).isInstanceOf(IllegalStateException.class);
      assertThat(repository.read("conversation").throughSequence()).isEqualTo(2);
      assertThatThrownBy(() -> repository.save("conversation", new ConversationSummary("invented", 99, Instant.now()))).isInstanceOf(IllegalStateException.class);
      assertThat(new StorageDatabase(root).<Integer>read(db -> { try(var q = db.createStatement(); var r = q.executeQuery("SELECT count(*) FROM context_selection_legacy")) { return r.getInt(1); } })).isEqualTo(1);
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      assertThat(gate.prepare().backup()).isNull();
      assertThat(new SelectionHistoryRepository(root).read("conversation").throughSequence()).isEqualTo(2);
    }
    assertThat(Files.readString(ContextFiles.directory(root, "conversation").resolve("summaries/" + ContextFiles.key("conversation") + ".json"))).isEqualTo(original);
  }

  @Test
  void writeFailureRollsBackSelectionPositionAndMigrationTogether() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repository = new SelectionHistoryRepository(root);
      var old = repository.snapshot("scope");
      new StorageDatabase(root).transaction(db -> { try(var q = db.createStatement()) { q.execute("CREATE TRIGGER fail_selection BEFORE INSERT ON context_selections BEGIN SELECT RAISE(ABORT, 'fixture storage failure'); END"); } return null; });
      assertThatThrownBy(() -> repository.commit("scope", old, List.of(), 3)).isInstanceOf(IllegalStateException.class);
      assertThat(repository.snapshot("scope")).isEqualTo(old);
    }
  }
}
