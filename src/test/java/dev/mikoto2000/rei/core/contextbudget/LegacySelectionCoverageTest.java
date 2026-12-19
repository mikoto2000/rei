package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.chatmemory.WindowedConversationMemory;
import dev.mikoto2000.rei.conversation.ConversationLogEntry;
import dev.mikoto2000.rei.conversation.ConversationLogStore;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

@Tag("integration")
class LegacySelectionCoverageTest {
  @TempDir Path root;

  @Test
  void missingLogPositionStopsBeforeProjectionAndRestoredSourceCanBeReadWithoutLegacyText()
      throws Exception {
    new ConversationSummaryRepository(root)
        .save("conversation/log", new ConversationSummary("INVENTED_COMPLETION", 8, Instant.now()));
    var turns = mock(ConversationTurnStore.class);
    when(turns.read("conversation")).thenReturn(List.of());
    var logs = mock(ConversationLogStore.class);
    when(logs.readConversation("conversation"))
        .thenReturn(List.of(entry(1, "user", "hold deployment"), entry(3, "assistant", "ack")));
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repository = ContextCompressionConfiguration.selectedRepository(root);
      var advisor =
          new ContextHistoryAdvisor(
              turns, WindowedConversationMemory.builder().build(), repository, logs);
      var request =
          ChatClientRequest.builder()
              .prompt(
                  new Prompt(
                      List.of(new UserMessage("current")),
                      OpenAiChatOptions.builder().model("fixture").build()))
              .context(
                  Map.of(
                      org.springframework.ai.chat.client.advisor.api.MemoryAdvisor.CONVERSATION_ID,
                      "conversation"))
              .build();
      assertThatThrownBy(() -> advisor.before(request, null))
          .isInstanceOf(ContextCompressionException.class)
          .hasMessageContaining("selection_source_unavailable");
      assertThat(repository.read("conversation/log").throughSequence()).isZero();
      when(logs.readConversation("conversation"))
          .thenReturn(List.of(entry(1, "user", "hold deployment"), entry(2, "assistant", "ack")));
      assertThat(advisor.before(request, null).prompt().getContents())
          .contains("hold deployment", "current")
          .doesNotContain("INVENTED_COMPLETION");
      assertThat(repository.read("conversation/log").throughSequence()).isZero();
    }
  }

  private static ConversationLogEntry entry(long sequence, String speaker, String text) {
    return new ConversationLogEntry(
        "conversation",
        "chat",
        speaker,
        java.time.OffsetDateTime.parse("2026-01-01T00:00:00Z"),
        text,
        sequence);
  }
}
