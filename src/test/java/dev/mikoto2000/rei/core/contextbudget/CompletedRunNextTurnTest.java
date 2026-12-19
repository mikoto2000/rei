package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.chatmemory.WindowedConversationMemory;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.conversation.SqliteConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

@Tag("integration")
class CompletedRunNextTurnTest {
  @TempDir Path root;
  private static final long TARGET = 1_000_000_003L;

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "complete,false,score,false,false",
    "missing-result,false,score,false,false",
    "no-coordinates,false,score,false,false",
    "complete,true,score,false,false",
    "no-coordinates,true,score,false,false",
    "complete,false,below,false,false",
    "complete,true,below,false,false",
    "complete,false,disabled,false,false",
    "no-coordinates,false,disabled,false,false",
    "complete,true,score,true,false",
    "complete,true,below,true,false",
    "no-coordinates,true,score,true,false",
    "complete,false,score,false,true"
  })
  void differentNextRunAndRestartResolveEveryVisibleCompletedRunOrStopAtItsSlot(
      String evidence, boolean nativeLogs, String mode, boolean foreign, boolean blockedLater)
      throws Exception {
    Files.writeString(
        root.resolve("sessions.json"),
        "[{\"sessionId\":\"chat\",\"projectId\":\"fixture\",\"title\":\"synthetic\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]");
    var turns = new ConversationTurnStore(root);
    turn(turns, "before", "earlier request", "earlier answer", 0);
    turn(turns, "old", "old task request", "old final answer", 1);
    if (blockedLater) turn(turns, "blocked", "blocked task request", "blocked final answer", 2);
    turn(turns, "after", "later request", "later answer", blockedLater ? 3 : 2);
    new ConversationSummaryRepository(root)
        .save(
            "chat",
            new ConversationSummary(
                "OLD_CONVERSATION_PROSE", blockedLater ? 12 : 9, Instant.EPOCH));
    String oldKey = ConversationSummaryRepository.runKey("chat", "old");
    new ConversationSummaryRepository(root)
        .save(oldKey, new ConversationSummary("OLD_RUN_PROSE", TARGET, Instant.EPOCH));
    if (blockedLater)
      new ConversationSummaryRepository(root)
          .save(
              ConversationSummaryRepository.runKey("chat", "blocked"),
              new ConversationSummary("BLOCKED_OLD_PROSE", TARGET, Instant.EPOCH));
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("memory-consolidation.db"));
    var store = new ModelMessagePayloadStore(data);
    var oldOwner = new AgentRunContext("old", "chat", root);
    var scope = ModelMessagePayloadStore.Scope.forOwner(oldOwner);
    var oldExchange = store.newExchange(oldOwner);
    var origin = new ModelMessagePayloadStore.Origin(oldExchange.ownerKey(), "fixture-endpoint");
    Map<String, Object> provenance =
        Map.of(
            "rei.llm.replay-origin-owner",
            origin.owner(),
            "rei.llm.replay-origin-endpoint",
            origin.endpoint());
    long segment = store.beginContextSegment(scope, "old");
    var originals =
        List.of(
            AssistantMessage.builder()
                .content("original old decision")
                .properties(provenance)
                .build(),
            AssistantMessage.builder()
                .content("")
                .properties(provenance)
                .toolCalls(
                    List.of(
                        new AssistantMessage.ToolCall(
                            "call", "function", "read", "{\"path\": \"日本語.txt\"}")))
                .build(),
            ToolResponseMessage.builder()
                .responses(
                    List.of(
                        new ToolResponseMessage.ToolResponse(
                            "call", "read", "original full result\n".repeat(250))))
                .build());
    ModelMessagePayloadStore.Ref last = null;
    var historyEntries = new ArrayList<ModelMessagePayloadStore.History.Entry>();
    for (int i = 0; i < originals.size(); i++) {
      String request = "request" + i;
      var message = originals.get(i);
      store.recordContextRequest(scope, "old", request, segment);
      var ref = store.save(scope, "old", request + "/" + message.getMessageType().name(), message);
      store.publish(
          scope, ref, ModelMessagePayloadStore.ReferenceKind.CHECKPOINT, "fixture-checkpoint");
      store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.RUN, "old");
      store.recordContextResponse(scope, "old", request, message.getMessageType().name(), ref);
      last = ref;
      historyEntries.add(
          new ModelMessagePayloadStore.History.Entry(
              request + "/" + message.getMessageType().name(), ref));
    }
    long observationSlot = 5;
    String conversationScope = "chat";
    if (nativeLogs) {
      var finalAnswer =
          AssistantMessage.builder().content("old final answer").properties(provenance).build();
      var finalRef = store.save(scope, "old", "final/ASSISTANT", finalAnswer);
      store.publish(
          scope, finalRef, ModelMessagePayloadStore.ReferenceKind.CHECKPOINT, "fixture-checkpoint");
      store.publish(scope, finalRef, ModelMessagePayloadStore.ReferenceKind.RUN, "old");
      historyEntries.add(new ModelMessagePayloadStore.History.Entry("final/ASSISTANT", finalRef));
      var beforeLogs = logs(0);
      beforeLogs.append("chat", "user", "earlier request");
      beforeLogs.append("chat", "assistant", "earlier answer");
      var oldLogs = logs(1);
      oldLogs.append("chat", "user", "old task request");
      var manifest =
          new java.util.HashMap<>(
              oldLogs.appendProtocolHistory(
                  "chat",
                  "old",
                  store.historyReferences(
                      scope,
                      new ModelMessagePayloadStore.History(1, "old", origin, historyEntries),
                      "turn:old")));
      manifest.put(ModelMessagePayloadStore.HISTORY_ENDPOINT, origin.endpoint());
      turns.recordMetadata(oldOwner, manifest);
      observationSlot =
          Long.parseLong(
                      manifest.get(
                          dev.mikoto2000.rei.conversation.ConversationLogStore.PROTOCOL_LAST))
                  * 3
              + 2;
      var afterLogs = logs(2);
      afterLogs.append("chat", "user", "later request");
      afterLogs.append("chat", "assistant", "later answer");
      conversationScope = "chat/log";
      long lastPosition = afterLogs.readConversation("chat").getLast().sequence() * 3 + 1;
      new ConversationSummaryRepository(root)
          .save(
              conversationScope,
              new ConversationSummary("OLD_CONVERSATION_PROSE", lastPosition, Instant.EPOCH));
    }
    try (var db = data.getConnection();
        var sql = db.createStatement()) {
      if (evidence.equals("missing-result")) {
        try (var query =
            db.prepareStatement("DELETE FROM model_message_references WHERE payload_id=?")) {
          query.setString(1, last.id());
          query.executeUpdate();
        }
        try (var query = db.prepareStatement("DELETE FROM model_message_payloads WHERE id=?")) {
          query.setString(1, last.id());
          query.executeUpdate();
        }
      } else if (evidence.equals("no-coordinates")) {
        for (String table : List.of("segments", "sources", "requests", "terminals"))
          sql.execute("DROP TABLE model_message_context_" + table);
        sql.execute("UPDATE model_message_schema SET version=3");
      }
    }
    var scores = new AtomicInteger();
    var seen = new ArrayList<String>();
    long expected =
        evidence.equals("complete") ? TARGET : evidence.equals("missing-result") ? TARGET - 2 : 0;
    for (int restart = 0; restart < 2; restart++) {
      try (var gate = new StorageMigrationCoordinator(root)) {
        gate.prepare();
        var payloads = new ModelMessagePayloadStore(data);
        var repo = ContextCompressionConfiguration.selectedRepository(root);
        var properties = new ContextCompressionProperties();
        properties.setThreshold(mode.equals("score") ? 1 : 29000);
        properties.setEnabled(!mode.equals("disabled"));
        properties.setHardLimit(30000);
        properties.setRecentTokens(1);
        properties.setSummaryTokens(8000);
        properties.setSummaryGenerationReserve(0);
        properties.setSummaryInputTokens(25000);
        var estimator = TokenEstimator.conservative();
        var delivery =
            new ToolResultCompressor(new RawToolResultStore(root), estimator, 8000, 2000);
        var assembler =
            new ContextAssembler(
                properties,
                estimator,
                repo,
                delivery,
                (previous, messages, max, prompt) -> {
                  throw new AssertionError("No prose fallback");
                },
                null,
                null);
        assembler.setOriginalSelector(
            new OriginalHistorySelector(
                (blocks, text, output, timeout, prompt, budget) -> {
                  assertThat(text)
                      .doesNotContain(
                          "OLD_RUN_PROSE", "OLD_CONVERSATION_PROSE", "BLOCKED_OLD_PROSE");
                  if (budget != null) budget.run();
                  scores.incrementAndGet();
                  seen.add(text);
                  return ContextBlock.encode(
                      blocks.stream().map(b -> Map.of("id", b.id(), "score", 80)).toList());
                },
                estimator,
                delivery::sourceReferences,
                delivery::verifySourceReferences));
        var current = new AgentRunContext("next-" + restart, "chat", root);
        var exchange = payloads.newExchange(current);
        var options =
            OpenAiChatOptions.builder()
                .model("fixture")
                .toolContext(
                    Map.of(
                        ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
                        exchange,
                        ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
                        new ModelMessagePayloadStore.Origin(
                            exchange.ownerKey(),
                            foreign ? "different-endpoint" : "fixture-endpoint")))
                .build();
        var advisor =
            new ContextHistoryAdvisor(
                new SqliteConversationTurnStore(root),
                WindowedConversationMemory.builder().build(),
                repo,
                nativeLogs ? logs(3) : null,
                () -> payloads);
        var request =
            ChatClientRequest.builder()
                .prompt(new Prompt("current task", options))
                .context(
                    Map.of(
                        org.springframework.ai.chat.client.advisor.api.MemoryAdvisor
                            .CONVERSATION_ID,
                        "chat",
                        AgentRunContext.class.getName(),
                        current))
                .build();
        for (int attempt = 0; attempt < 4; attempt++)
          assembler.assemble(
              advisor.before(request, null).prompt(), "chat", current.runId(), () -> {});
        assertThat(repo.snapshot(oldKey).throughSequence())
            .isEqualTo(mode.equals("score") ? expected : 0);
        assertThat(
                repo.snapshot(ConversationSummaryRepository.runKey("chat", current.runId()))
                    .throughSequence())
            .isZero();
        var projected =
            assembler.assemble(
                advisor.before(request, null).prompt(), "chat", current.runId(), () -> {});
        var output =
            projected.getContents()
                + projected.getInstructions().stream()
                    .filter(ToolResponseMessage.class::isInstance)
                    .map(ToolResponseMessage.class::cast)
                    .flatMap(message -> message.getResponses().stream())
                    .map(ToolResponseMessage.ToolResponse::responseData)
                    .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(output).doesNotContain("OLD_RUN_PROSE", "OLD_CONVERSATION_PROSE");
        if (!mode.equals("score")) {
          assertThat(scores.get()).isZero();
          assertThat(repo.snapshot(conversationScope).throughSequence()).isZero();
          if (evidence.equals("complete")) {
            assertThat(output)
                .contains(
                    "original old decision",
                    "original full result",
                    "later request",
                    "later answer");
            assertThat(output.split("original old decision", -1)).hasSize(2);
          } else
            assertThat(output).doesNotContain("later request", "later answer", "old final answer");
        } else if (evidence.equals("complete")) {
          assertThat(output).contains("original old decision", "original full result");
          if (blockedLater) {
            assertThat(output)
                .doesNotContain("blocked final answer", "later request", "later answer");
            assertThat(
                    repo.snapshot(ConversationSummaryRepository.runKey("chat", "blocked"))
                        .throughSequence())
                .isZero();
            assertThat(repo.snapshot(conversationScope).throughSequence()).isBetween(6L, 7L);
          } else {
            assertThat(output).contains("later request", "later answer");
            assertThat(repo.snapshot(conversationScope).throughSequence())
                .isGreaterThanOrEqualTo(observationSlot + 1);
          }
          assertThat(
                  repo.snapshot(conversationScope).blocks().stream()
                      .flatMap(b -> b.messages().stream())
                      .filter(m -> "original old decision".equals(m.text()))
                      .count())
              .isEqualTo(1);
          var conversationOriginals =
              repo.snapshot(conversationScope).blocks().stream()
                  .flatMap(block -> block.messages().stream())
                  .toList();
          int decision = -1, call = -1, result = -1, answer = -1;
          for (int i = 0; i < conversationOriginals.size(); i++) {
            var message = conversationOriginals.get(i);
            if ("original old decision".equals(message.text())) decision = i;
            if (!message.calls().isEmpty()) call = i;
            if (!message.results().isEmpty()) result = i;
            if ("old final answer".equals(message.text())) answer = i;
          }
          assertThat(decision).isGreaterThanOrEqualTo(0);
          assertThat(call).isGreaterThan(decision);
          assertThat(result).isGreaterThan(call);
          assertThat(answer).isGreaterThan(result);
          var originalsAfter =
              repo.snapshot(oldKey).blocks().stream().flatMap(b -> b.messages().stream()).toList();
          assertThat(originalsAfter.getFirst().text()).isEqualTo("original old decision");
          assertThat(originalsAfter.get(1).calls().getFirst().arguments())
              .isEqualTo("{\"path\": \"日本語.txt\"}");
          assertThat(originalsAfter.get(2).results().getFirst().text())
              .isEqualTo("original full result\n".repeat(250));
        } else {
          assertThat(repo.snapshot(conversationScope).throughSequence())
              .isBetween(nativeLogs ? 7L : 3L, observationSlot - 1);
          assertThat(output).doesNotContain("later request", "later answer");
          if (!nativeLogs) assertThat(output).doesNotContain("old final answer");
          assertThat(seen)
              .allSatisfy(text -> assertThat(text).doesNotContain("later request", "later answer"));
        }
        int calls = scores.get();
        assembler.assemble(
            advisor.before(request, null).prompt(), "chat", current.runId(), () -> {});
        assertThat(scores.get()).isEqualTo(calls);
      }
    }
  }

  private dev.mikoto2000.rei.conversation.ConversationLogStore logs(int second) {
    return new dev.mikoto2000.rei.conversation.ConversationLogStore(
        root.resolve("conversations"),
        java.time.Clock.fixed(
            Instant.parse("2026-01-01T00:00:00Z").plusSeconds(second), java.time.ZoneOffset.UTC),
        new com.fasterxml.jackson.databind.ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));
  }

  private void turn(
      ConversationTurnStore turns, String id, String request, String answer, int second) {
    var owner = new AgentRunContext(id, "chat", root);
    turns.start(owner, request, Instant.parse("2026-01-01T00:00:00Z").plusSeconds(second));
    turns.finish(owner, ConversationTurnStore.Status.COMPLETED, answer);
  }
}
