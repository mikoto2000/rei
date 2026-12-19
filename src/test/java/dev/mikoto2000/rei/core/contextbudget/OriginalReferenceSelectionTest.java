package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

@Tag("integration")
class OriginalReferenceSelectionTest {
  @TempDir Path root;

  @Test
  void giantOriginalIsScoredInFullButProjectedByVerifiedPinnedReference() throws Exception {
    String original = "important exact tool output\n".repeat(600);
    String key = ConversationSummaryRepository.runKey("conversation", "run");
    String ref;
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var raw = new RawToolResultStore(root, new StorageObjectRegistry(root));
      var tools = new ToolResultCompressor(raw, TokenEstimator.conservative(), 100, 70);
      var input =
          List.of(
              new CandidateBuilder.Positioned(
                  1,
                  AssistantMessage.builder()
                      .content("")
                      .toolCalls(
                          List.of(
                              new AssistantMessage.ToolCall(
                                  "call", "function", "test", "{\"arg\": 1}")))
                      .build()),
              new CandidateBuilder.Positioned(
                  2,
                  ToolResponseMessage.builder()
                      .responses(
                          List.of(new ToolResponseMessage.ToolResponse("call", "test", original)))
                      .build()));
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var pages = new AtomicInteger();
      var selector =
          new OriginalHistorySelector(
              (blocks, data, output, timeout, owner, budget) -> {
                pages.incrementAndGet();
                assertThat(blocks.getFirst().messages().getLast().results().getFirst().text())
                    .isEqualTo(original);
                return ContextBlock.encode(
                    blocks.stream().map(b -> Map.of("id", b.id(), "score", 100)).toList());
              },
              TokenEstimator.conservative(),
              tools::sourceReferences,
              tools::verifySourceReferences);
      var previous = repo.snapshot(key);
      var selected =
          selector.select(
              previous,
              input,
              512,
              900,
              Duration.ofSeconds(10),
              new Prompt("task"),
              null,
              () -> {});
      assertThat(pages.get()).isGreaterThan(1);
      assertThat(selected).hasSize(1);
      assertThat(selected.getFirst().messages().getLast().results().getFirst().text())
          .isEqualTo(original);
      assertThat(selected.getFirst().render())
          .contains("rawResultRef")
          .doesNotContain("important exact tool output");
      assertThat(BlockSelector.tokens(selected, TokenEstimator.conservative()))
          .isLessThanOrEqualTo(900);
      ref = selected.getFirst().references().values().iterator().next();
      assertThat(raw.read("conversation", ref).rawResult()).isEqualTo(original);
      repo.commit(
          key, previous, selected, 2, () -> selected.forEach(tools::verifySourceReferences));
      var saved = repo.snapshot(key);
      assertThatThrownBy(() ->
              repo.commit(
                  key,
                  saved,
                  selected,
                  3,
                  () -> {
                    throw new ContextCompressionException(
                        ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
                  }))
          .isInstanceOf(ContextCompressionException.class);
      assertThat(repo.snapshot(key)).isEqualTo(saved);
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var saved = repo.snapshot(key);
      assertThat(saved.blocks().getFirst().messages().getLast().results().getFirst().text())
          .isEqualTo(original);
      var raw = new RawToolResultStore(root, new StorageObjectRegistry(root));
      var tools = new ToolResultCompressor(raw, TokenEstimator.conservative(), 100, 70);
      tools.verifySourceReferences(saved.blocks().getFirst());
      Files.delete(
          ContextFiles.directory(root, "conversation")
              .resolve("results/" + ContextFiles.key("conversation") + "/" + ref + ".json"));
      var assembler =
          new ContextAssembler(
              new ContextCompressionProperties(),
              TokenEstimator.conservative(),
              repo,
              tools,
              (p, m, l, o) -> {
                throw new AssertionError("Missing sources must stop before scoring");
              },
              null,
              null);
      assertThatThrownBy(() ->
              assembler.assemble(
                  new Prompt(List.of(new SystemMessage("policy"), new UserMessage("current"))),
                  "conversation",
                  "run",
                  () -> {}))
          .isInstanceOf(ContextCompressionException.class)
          .hasMessageContaining("selection_source_unavailable");
      assertThat(repo.snapshot(key)).isEqualTo(saved);
    }
  }
}
