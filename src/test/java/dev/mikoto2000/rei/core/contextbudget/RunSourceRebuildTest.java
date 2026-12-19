package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.chatmemory.WindowedConversationMemory;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.conversation.SqliteConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

@Tag("integration")
class RunSourceRebuildTest {
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void startupAndOrdinarySelectionUseTheSameProvenRunPositions(boolean missingResult)
      throws Exception {
    Files.writeString(
        root.resolve("sessions.json"),
        "[{\"sessionId\":\"chat\",\"projectId\":\"fixture\",\"title\":\"test\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]");
    var owner = new AgentRunContext("legacy", "chat", root);
    new ConversationTurnStore(root)
        .start(owner, "original request", Instant.parse("2026-01-01T00:00:00Z"));
    String scopeKey = ConversationSummaryRepository.runKey("chat", "legacy");
    long required = 1_000_000_003L;
    new ConversationSummaryRepository(root)
        .save(
            scopeKey, new ConversationSummary("INVENTED_OLD_COMPLETION", required, Instant.now()));
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("memory-consolidation.db"));
    var payloads = new ModelMessagePayloadStore(data);
    var scope = ModelMessagePayloadStore.Scope.forOwner(owner);
    long segment = payloads.beginContextSegment(scope, "legacy");
    String originalResult = "exact original result 日本語\n".repeat(1000);
    var originals =
        List.of(
            new AssistantMessage("keep deployment on hold"),
            AssistantMessage.builder()
                .content("")
                .toolCalls(
                    List.of(
                        new AssistantMessage.ToolCall("call", "function", "read", "{\"x\": 1}")))
                .build(),
            ToolResponseMessage.builder()
                .responses(
                    List.of(new ToolResponseMessage.ToolResponse("call", "read", originalResult)))
                .build());
    ModelMessagePayloadStore.Ref last = null;
    for (int index = 0; index < originals.size(); index++) {
      String key = "request" + index;
      var message = originals.get(index);
      payloads.recordContextRequest(scope, "legacy", key, segment);
      var ref =
          payloads.save(scope, "legacy", key + "/" + message.getMessageType().name(), message);
      payloads.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.HISTORY, "turn:legacy");
      payloads.recordContextResponse(scope, "legacy", key, message.getMessageType().name(), ref);
      last = ref;
    }
    if (missingResult)
      try (var db = data.getConnection()) {
        try (var q =
            db.prepareStatement("DELETE FROM model_message_references WHERE payload_id=?")) {
          q.setString(1, last.id());
          q.executeUpdate();
        }
        try (var q = db.prepareStatement("DELETE FROM model_message_payloads WHERE id=?")) {
          q.setString(1, last.id());
          q.executeUpdate();
        }
      }
    long safe = missingResult ? 1_000_000_001L : required;
    var originalPrefix = payloads.contextPrefix(scope, "legacy", required);
    assertThat(originalPrefix.verifiedThrough()).isEqualTo(safe);
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var db = new StorageDatabase(root);
      db.read(connection -> {
        try (var q =
            connection.prepareStatement(
                "SELECT verified_through,gaps FROM context_selection_rebuild WHERE scope=?")) {
          q.setString(1, scopeKey);
          try (var rows = q.executeQuery()) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getLong(1)).isEqualTo(safe);
            if (missingResult)
              assertThat(rows.getString(2))
                  .contains("MISSING_OR_INVALID_CONTEXT_PAYLOAD", "1000000003");
            else assertThat(rows.getString(2)).isEqualTo("[]");
          }
        }
        return null;
      });
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var p = new ContextCompressionProperties();
      p.setThreshold(1);
      p.setHardLimit(20000);
      p.setRecentTokens(1);
      p.setSummaryTokens(1000);
      p.setSummaryGenerationReserve(0);
      p.setSummaryInputTokens(2048);
      var estimator = TokenEstimator.conservative();
      var raw = new RawToolResultStore(root);
      var delivery = new ToolResultCompressor(raw, estimator, 8000, 2000);
      var assembler =
          new ContextAssembler(
              p,
              estimator,
              repo,
              delivery,
              (previous, messages, max, prompt) -> {
                throw new AssertionError("No prose reconstruction");
              },
              null,
              null);
      assembler.setOriginalSelector(
          new OriginalHistorySelector(
              (blocks, text, output, timeout, prompt, budget) -> {
                assertThat(text).doesNotContain("INVENTED_OLD_COMPLETION");
                return ContextBlock.encode(
                    blocks.stream().map(block -> Map.of("id", block.id(), "score", 80)).toList());
              },
              estimator,
              delivery::sourceReferences,
              delivery::verifySourceReferences));
      long next = payloads.beginContextSegment(scope, "legacy") * 1_000_000_000L;
      var options =
          OpenAiChatOptions.builder()
              .model("fixture")
              .toolContext(
                  Map.of(
                      ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
                      new ModelMessagePayloadStore.Exchange(payloads, scope, "legacy", "current"),
                      "rei.contextSequenceOffset",
                      next))
              .build();
      var advisor =
          new ContextHistoryAdvisor(
              new SqliteConversationTurnStore(root),
              WindowedConversationMemory.builder().build(),
              repo);
      var request =
          ChatClientRequest.builder()
              .prompt(new Prompt("current", options))
              .context(
                  Map.of(
                      org.springframework.ai.chat.client.advisor.api.MemoryAdvisor.CONVERSATION_ID,
                      "chat",
                      AgentRunContext.class.getName(),
                      owner))
              .build();
      var result =
          assembler.assemble(advisor.before(request, null).prompt(), "chat", "legacy", () -> {});
      for (int retry = 0; retry < 3 && repo.snapshot(scopeKey).throughSequence() < safe; retry++) {
        long previous = repo.snapshot(scopeKey).throughSequence();
        result =
            assembler.assemble(advisor.before(request, null).prompt(), "chat", "legacy", () -> {});
        assertThat(repo.snapshot(scopeKey).throughSequence())
            .isGreaterThan(previous)
            .isLessThanOrEqualTo(safe);
      }
      assertThat(repo.snapshot(scopeKey).throughSequence()).isEqualTo(safe);
      assertThat(result.getContents())
          .contains("keep deployment on hold")
          .doesNotContain("INVENTED_OLD_COMPLETION");
      if (missingResult) {
        assertThat(repo.snapshot(scopeKey).state()).isEqualTo("PARTIAL");
        assertThat(repo.snapshot(scopeKey).blocks()).hasSize(1);
        assembler.assemble(advisor.before(request, null).prompt(), "chat", "legacy", () -> {});
        assertThat(repo.snapshot(scopeKey).throughSequence()).isEqualTo(safe);
      } else {
        assertThat(repo.snapshot(scopeKey).state()).isEqualTo("COMPLETE");
        assertThat(repo.snapshot(scopeKey).blocks())
            .anySatisfy(block -> {
              assertThat(block.messages()).hasSize(2);
              assertThat(block.messages().getFirst().calls().getFirst().arguments())
                  .isEqualTo("{\"x\": 1}");
              assertThat(block.messages().getLast().results().getFirst().text())
                  .isEqualTo(originalResult);
            });
      }
    }
  }
}
