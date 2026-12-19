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
  private String savingBoundary = "none";

  @org.junit.jupiter.api.Test
  void ordinarySqliteAndCustomCommitContractsRemainAvailable() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var database = new dev.mikoto2000.rei.storage.StorageDatabase(root);
      var verifications = new java.util.concurrent.atomic.AtomicInteger();
      String ordinaryRecord =
          ContextBlock.encode(Map.of("scope", "ordinary", "revision", 1, "throughSequence", 1));
      database.commitContextSelection(
          "ordinary",
          0,
          1,
          1,
          ordinaryRecord,
          "unused",
          "COMPLETE",
          Map.of(),
          verifications::incrementAndGet);
      assertThat(database.contextSelection("ordinary")).isEqualTo(ordinaryRecord);
      assertThat(verifications.get()).isEqualTo(1);
      int ordinaryResult = database.transaction(connection -> 42);
      assertThat(ordinaryResult).isEqualTo(42);
      var encoded = new java.util.concurrent.atomic.AtomicReference<String>();
      var writes = new java.util.concurrent.atomic.AtomicInteger();
      SelectionHistoryRepository.Commit ordinary =
          (scope, expected, revision, through, record, path, state, conversations, verify) -> {
            verify.run();
            encoded.set(record);
            writes.incrementAndGet();
          };
      var repository =
          new SelectionHistoryRepository(root, scope -> encoded.get(), path -> 0, ordinary);
      String scope = "custom";
      var blocks =
          CandidateBuilder.build(
              scope, List.of(new CandidateBuilder.Positioned(1, new AssistantMessage("original"))));
      repository.commit(scope, repository.snapshot(scope), blocks, 1);
      String prior = encoded.get();
      org.assertj.core.api.Assertions.assertThatThrownBy(() ->
              repository.commit(scope, repository.snapshot(scope), blocks, 2, () -> {}, () -> {}))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("guarded commits");
      assertThat(writes.get()).isEqualTo(1);
      assertThat(encoded.get()).isEqualTo(prior);
    }
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"lock", "source", "sql"})
  void savingBoundaryCannotCommitAfterTheSharedDeadline(String phase) throws Exception {
    savingBoundary = phase;
    completedRunChunksShareOneDeadlineAndNextRunGetsItsOwn(false);
  }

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
      var now = new AtomicLong();
      var beforeSave = new java.util.concurrent.atomic.AtomicReference<String>();
      var afterSave = new java.util.concurrent.atomic.AtomicReference<String>();
      var repo =
          savingBoundary.equals("none")
              ? ContextCompressionConfiguration.selectedRepository(root)
              : dev.mikoto2000.rei.storage.SelectionCommitBoundaryFixture.repository(
                  root,
                  now,
                  savingBoundary,
                  () -> {
                    var scope =
                        ModelMessagePayloadStore.Scope.forOwner(
                            new AgentRunContext("old", "chat", root));
                    var original =
                        store.contextPrefix(scope, "old", 1_000_000_003L).sources().get(1);
                    assertThat(original.message().getText()).isEqualTo("timed source old 2");
                    try {
                      Files.writeString(
                          root.resolve("original-reread-observed.txt"),
                          original.message().getText());
                    } catch (java.io.IOException error) {
                      throw new IllegalStateException(error);
                    }
                  },
                  beforeSave,
                  afterSave);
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
      var emitted = new ArrayList<dev.mikoto2000.rei.event.AgentEvent>();
      var assembler =
          new ContextAssembler(
              properties,
              estimator,
              repo,
              tools,
              (previous, messages, max, prompt) -> {
                throw new AssertionError("No prose fallback");
              },
              new dev.mikoto2000.rei.event.AgentEventFactory(java.time.Clock.systemUTC()),
              emitted::add);
      assembler.setCompressionNanoTime(now::get);
      var sends = new ArrayList<Send>();
      Duration delay = savingBoundary.equals("none") ? Duration.ofMillis(600) : Duration.ZERO;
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
        if (!savingBoundary.equals("none")) {
          assertThat(repo.snapshot(oldKey).throughSequence()).isEqualTo(1_000_000_001L);
          assertThat(afterSave.get()).isEqualTo(beforeSave.get()).isNotNull();
          try (var connection =
                  java.sql.DriverManager.getConnection(
                      "jdbc:sqlite:" + root.resolve("storage.db"));
              var query = connection.createStatement();
              var rows =
                  query.executeQuery(
                      "SELECT revision,through_sequence,record FROM context_selections WHERE scope='chat/run/old'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getLong(1)).isEqualTo(1);
            assertThat(rows.getLong(2)).isEqualTo(1_000_000_001L);
            assertThat(rows.getString(3))
                .isEqualTo(
                    new dev.mikoto2000.rei.storage.StorageDatabase(root).contextSelection(oldKey));
          }
          assertThat(repo.snapshot(otherKey).throughSequence()).isZero();
          assertThat(repo.snapshot("chat").throughSequence()).isEqualTo(3);
          var failed =
              emitted.stream()
                  .filter(event ->
                      event.type()
                          == dev.mikoto2000.rei.event.AgentEventType.CONTEXT_COMPRESSION_FAILED)
                  .map(
                      event -> (dev.mikoto2000.rei.event.ContextCompressionPayload) event.payload())
                  .toList();
          assertThat(failed)
              .anySatisfy(payload -> {
                assertThat(payload.summaryThroughSequence()).isEqualTo(1_000_000_002L);
                assertThat(payload.reason()).isEqualTo("summary_timeout");
              });
          assertThat(
                  emitted.stream()
                      .filter(event ->
                          event.type()
                              == dev.mikoto2000.rei.event.AgentEventType
                                  .CONTEXT_COMPRESSION_COMPLETED)
                      .map(event ->
                          (dev.mikoto2000.rei.event.ContextCompressionPayload) event.payload()))
              .noneSatisfy(payload ->
                  assertThat(payload.summaryThroughSequence()).isEqualTo(1_000_000_002L));
          Files.writeString(
              root.resolve("storage-boundary-result.json"),
              ContextBlock.encode(
                  Map.of(
                      "phase",
                      savingBoundary,
                      "oldThrough",
                      repo.snapshot(oldKey).throughSequence(),
                      "conversationThrough",
                      repo.snapshot("chat").throughSequence(),
                      "reason",
                      "summary_timeout",
                      "before",
                      beforeSave.get(),
                      "after",
                      afterSave.get())));
          System.out.println(
              "Saving boundary "
                  + savingBoundary
                  + ": timeout, exact SQLite scope state unchanged, prior cursor retained");
          break;
        }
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
