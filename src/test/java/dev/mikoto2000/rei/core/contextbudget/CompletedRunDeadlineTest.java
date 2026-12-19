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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

@Tag("integration")
class CompletedRunDeadlineTest {
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void completedRunChunksShareOneDeadlineAndNextRunGetsItsOwn(boolean honorsTimeout)
      throws Exception {
    Files.writeString(
        root.resolve("sessions.json"),
        "[{\"sessionId\":\"chat\",\"projectId\":\"fixture\",\"title\":\"synthetic\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]");
    var turns = new ConversationTurnStore(root);
    for (var id : List.of("before", "old", "other", "after")) {
      var owner = new AgentRunContext(id, "chat", root);
      turns.start(owner, id + " request", Instant.EPOCH.plusSeconds(turns.read("chat").size()));
      turns.finish(owner, ConversationTurnStore.Status.COMPLETED, id + " final answer");
    }
    new ConversationSummaryRepository(root)
        .save("chat", new ConversationSummary("OLD_PROSE", 12, Instant.EPOCH));
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("memory-consolidation.db"));
    var store = new ModelMessagePayloadStore(data);
    for (var id : List.of("old", "other")) {
      var owner = new AgentRunContext(id, "chat", root);
      var scope = ModelMessagePayloadStore.Scope.forOwner(owner);
      long segment = store.beginContextSegment(scope, id);
      int count = id.equals("old") ? 3 : 1;
      for (int index = 1; index <= count; index++) {
        String request = "request" + index;
        var message = new AssistantMessage("timed source " + id + " " + index);
        store.recordContextRequest(scope, id, request, segment);
        var ref = store.save(scope, id, request + "/ASSISTANT", message);
        store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.CHECKPOINT, "fixture");
        store.recordContextResponse(scope, id, request, "ASSISTANT", ref);
      }
      new ConversationSummaryRepository(root)
          .save(
              ConversationSummaryRepository.runKey("chat", id),
              new ConversationSummary("OLD_RUN_PROSE", 1_000_000_000L + count, Instant.EPOCH));
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var properties = new ContextCompressionProperties();
      properties.setThreshold(1);
      properties.setHardLimit(100000);
      properties.setRecentTokens(1);
      properties.setSummaryTokens(8000);
      properties.setSummaryInputTokens(1024);
      properties.setSummaryTimeoutSeconds(1);
      // Force a bounded one-message prefix; scoring pages remain small. This estimator is
      // deliberate test geometry, independent of model tokenization or performance.
      var conservative = TokenEstimator.conservative();
      TokenEstimator estimator =
          new TokenEstimator() {
            public int text(String text) {
              return conservative.text(text);
            }

            public int message(org.springframework.ai.chat.messages.Message message) {
              return message.getText() != null && message.getText().startsWith("timed source ")
                  ? 5000
                  : TokenEstimator.super.message(message);
            }
          };
      var tools = new ToolResultCompressor(new RawToolResultStore(root), estimator, 8000, 2000);
      var assembler =
          new ContextAssembler(
              properties,
              estimator,
              repo,
              tools,
              (previous, messages, max, prompt) -> {
                throw new AssertionError("No prose fallback");
              },
              null,
              null);
      var now = new AtomicLong();
      assembler.setCompressionNanoTime(now::get);
      var sends = new ArrayList<Send>();
      Duration delay = Duration.ofMillis(600);
      assembler.setOriginalSelector(
          new OriginalHistorySelector(
              (blocks, text, output, remaining, prompt, budget) -> {
                if (budget != null) budget.run();
                String scope = blocks.getFirst().scope();
                if (scope.contains("/run/")) {
                  sends.add(new Send(scope, now.get(), remaining));
                  if (honorsTimeout && remaining.compareTo(delay) < 0) {
                    now.addAndGet(remaining.toNanos());
                    throw new ContextCompressionException(
                        ContextCompressionException.Reason.TIMEOUT);
                  }
                  now.addAndGet(delay.toNanos());
                }
                return ContextBlock.encode(
                    blocks.stream().map(block -> Map.of("id", block.id(), "score", 80)).toList());
              },
              estimator,
              tools::sourceReferences,
              tools::verifySourceReferences));
      String oldKey = ConversationSummaryRepository.runKey("chat", "old");
      String otherKey = ConversationSummaryRepository.runKey("chat", "other");
      var advisor =
          new ContextHistoryAdvisor(
              new SqliteConversationTurnStore(root),
              WindowedConversationMemory.builder().build(),
              repo,
              null,
              () -> store);
      for (int boundary = 0; boundary < 3; boundary++) {
        long started = now.get();
        int sentBefore = sends.size();
        var owner = new AgentRunContext("next-" + boundary, "chat", root);
        var exchange = store.newExchange(owner);
        var options =
            OpenAiChatOptions.builder()
                .model("fixture")
                .toolContext(Map.of(ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY, exchange))
                .build();
        var request =
            ChatClientRequest.builder()
                .prompt(new Prompt("current task", options))
                .context(
                    Map.of(
                        org.springframework.ai.chat.client.advisor.api.MemoryAdvisor
                            .CONVERSATION_ID,
                        "chat",
                        AgentRunContext.class.getName(),
                        owner))
                .build();
        var projected =
            assembler.assemble(
                advisor.before(request, null).prompt(), "chat", owner.runId(), () -> {});
        assertThat(repo.snapshot(oldKey).throughSequence()).isEqualTo(1_000_000_001L + boundary);
        assertThat(
                repo.snapshot(ConversationSummaryRepository.runKey("chat", owner.runId()))
                    .throughSequence())
            .isZero();
        var sent = sends.subList(sentBefore, sends.size());
        assertThat(sent.stream().filter(send -> send.scope().equals(oldKey)))
            .allSatisfy(send -> assertThat(send.started() - started).isLessThan(1_000_000_000L));
        if (boundary < 2) {
          assertThat(sent).hasSize(2);
          assertThat(sent.getLast().remaining()).isLessThan(Duration.ofMillis(401));
          assertThat(repo.snapshot(otherKey).throughSequence()).isZero();
          assertThat(repo.snapshot("chat").throughSequence()).isEqualTo(3);
          assertThat(BlockSelector.render(repo.snapshot("chat").blocks()))
              .doesNotContain("other final answer", "after request");
        } else {
          assertThat(repo.snapshot(otherKey).throughSequence()).isEqualTo(1_000_000_001L);
          var other = sent.stream().filter(send -> send.scope().equals(otherKey)).toList();
          assertThat(other).hasSize(1);
          assertThat(other.getFirst().remaining()).isGreaterThan(Duration.ofMillis(800));
          assertThat(projected.getContents()).contains("after request");
        }
        Files.writeString(
            root.resolve("deadline-observations.jsonl"),
            ContextBlock.encode(
                    Map.of(
                        "boundary",
                        boundary,
                        "startedNanos",
                        started,
                        "finishedNanos",
                        now.get(),
                        "oldThrough",
                        repo.snapshot(oldKey).throughSequence(),
                        "otherThrough",
                        repo.snapshot(otherKey).throughSequence(),
                        "conversationThrough",
                        repo.snapshot("chat").throughSequence(),
                        "sends",
                        sent.stream()
                            .map(send ->
                                Map.of(
                                    "scope",
                                    send.scope(),
                                    "startedNanos",
                                    send.started(),
                                    "remainingNanos",
                                    send.remaining().toNanos()))
                            .toList()))
                + "\n",
            java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.APPEND);
      }
      System.out.println(
          "Deterministic completed-Run deadline: honorsTimeout="
              + honorsTimeout
              + ", sends="
              + sends);
    }
  }

  private record Send(String scope, long started, Duration remaining) {}
}
