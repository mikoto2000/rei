package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException;
import dev.mikoto2000.rei.core.working.WorkingSet;
import dev.mikoto2000.rei.review.ReviewTools;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

@Tag("integration")
class ProductionSelectionWiringTest {
  @TempDir Path root;

  @Test
  void productionProjectionPreservesOldSnapshotsAndOmitsTheirTextOnContinuation() throws Exception {
    String conversation = "fixture";
    String runKey = ConversationSummaryRepository.runKey(conversation, "run");
    var configuration = new ContextCompressionConfiguration();
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var database = new StorageDatabase(root);
      var oldConversation = seed(database, conversation, "old conversation selection");
      var oldRun = seed(database, runKey, "old run selection");
      var summaries =
          (SelectionHistoryRepository) configuration.conversationSummaryRepository(root.toString());
      var assembler = assembler(configuration, summaries);
      var call =
          AssistantMessage.builder()
              .content("")
              .toolCalls(
                  List.of(
                      new AssistantMessage.ToolCall("one", "function", "fixture", "{}"),
                      new AssistantMessage.ToolCall("two", "function", "fixture", "{}")))
              .build();
      var results =
          ToolResponseMessage.builder()
              .responses(
                  List.of(
                      new ToolResponseMessage.ToolResponse("one", "fixture", "first result"),
                      new ToolResponseMessage.ToolResponse("two", "fixture", "second result")))
              .build();
      var workingSet =
          SystemMessage.builder()
              .text("stale working set")
              .metadata(Map.of("rei.workingSet", true))
              .build();
      var recent =
          AssistantMessage.builder()
              .content("recent original")
              .properties(Map.of(RecentConversationHistory.SOURCES, "turn:199:assistant"))
              .build();
      var current = new UserMessage("current request");
      var intervention = new UserMessage("current intervention");
      var prompt =
          new Prompt(
              List.of(
                  new SystemMessage("policy"),
                  workingSet,
                  new SystemMessage(
                      BlockSelector.HEADER
                          + oldConversation.blocks().getFirst().messages().getFirst().text()),
                  new SystemMessage(
                      BlockSelector.HEADER
                          + oldRun.blocks().getFirst().messages().getFirst().text()),
                  ContextHistoryAdvisor.historical(new UserMessage("archived instruction"), 1),
                  recent,
                  current,
                  call,
                  results,
                  intervention));
      var projected = assembler.assemble(prompt, conversation, "run", () -> {});
      assertThat(projected.getInstructions())
          .contains(current, recent, call, results, intervention);
      assertThat(projected.getContents())
          .contains("latest working state")
          .doesNotContain(
              "stale working set",
              "old conversation selection",
              "old run selection",
              "archived instruction");
      assertThat(summaries.snapshot(conversation)).isEqualTo(oldConversation);
      assertThat(summaries.snapshot(runKey)).isEqualTo(oldRun);
    }
  }

  @Test
  void checkpointContinuationReservesSourcePositionsBeyondKnownLegacyFloor() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var owner = new dev.mikoto2000.rei.core.chat.AgentRunContext("run", "chat:fixture", root);
      String scope = ConversationSummaryRepository.runKey(owner.conversationId(), owner.runId());
      String path = "state/context/summaries/" + ContextFiles.key(scope) + ".json";
      new StorageDatabase(root)
          .transaction(connection -> {
            try (var insert =
                connection.prepareStatement(
                    "INSERT INTO context_selection_legacy VALUES(?,?,?,?,?)")) {
              insert.setString(1, path);
              insert.setString(2, "synthetic");
              insert.setLong(3, 3_000_000_000L);
              insert.setString(4, scope);
              insert.setString(5, "COMPLETE");
              insert.executeUpdate();
              return null;
            }
          });
      var source = new org.sqlite.SQLiteDataSource();
      source.setUrl("jdbc:sqlite:" + root.resolve("payloads.db"));
      var payloads = new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore(source);
      var exchange = payloads.newExchange(owner);
      var execution =
          new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
              owner.runId(),
              new dev.mikoto2000.rei.llm.OutputLimitRunBudget(2, 8),
              new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(root),
              new dev.mikoto2000.rei.event.AgentEventFactory(java.time.Clock.systemUTC()),
              event -> {});
      execution.setRunContext(owner);
      execution.beginContextRestoration();
      var options =
          org.springframework.ai.openai.OpenAiChatOptions.builder()
              .toolContext(
                  Map.of(
                      dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY, execution,
                      dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
                          exchange))
              .build();
      var prompt = new Prompt("resumed request", options);
      var config = new ContextCompressionConfiguration();
      var assembler = assembler(config, config.conversationSummaryRepository(root.toString()));
      long offset = payloads.beginContextSegment(exchange.scope(), owner.runId()) * 1_000_000_000L;
      assertThat(offset).isEqualTo(1_000_000_000L);
      assertThat(assembler.reserveContextOffset(prompt, offset)).isEqualTo(4_000_000_000L);
    }
  }

  @Test
  void saturatedEndpointKeepsExistingToolsAndTheirLimit() {
    String project = "00000000-0000-0000-0000-000000000001";
    String conversation = "project:" + project + ":chat:fixture";
    var owner =
        new dev.mikoto2000.rei.core.chat.AgentRunContext("run", conversation, root, project);
    var retrieval =
        new RecentConversationHistory(
            dev.mikoto2000.rei.conversation.ConversationTurnStore.inMemory(),
            new dev.mikoto2000.rei.conversation.ConversationLogStore(
                root,
                java.time.Clock.systemUTC(),
                new com.fasterxml.jackson.databind.ObjectMapper()),
            () -> null,
            TokenEstimator.conservative(),
            null);
    var context = new java.util.HashMap<String, Object>();
    context.put(
        RecentConversationHistory.KEY, retrieval.bind(owner, conversation, List.of(), List.of()));
    var existing = org.mockito.Mockito.mock(org.springframework.ai.tool.ToolCallback.class);
    var callbacks = new java.util.ArrayList<>(List.of(existing));
    RecentConversationHistory.install(context, callbacks, owner, 1, callback -> callback);
    assertThat(callbacks).containsExactly(existing);
    assertThat(RecentConversationHistory.guidance(context).getText())
        .doesNotContain(RecentConversationHistory.SEARCH, RecentConversationHistory.READ);
    RecentConversationHistory.install(context, callbacks, owner, 3, callback -> callback);
    assertThat(callbacks.subList(1, 3))
        .extracting(callback -> callback.getToolDefinition().name())
        .containsExactlyInAnyOrder(
            RecentConversationHistory.SEARCH, RecentConversationHistory.READ);
  }

  @Test
  void protectedInputThatExceedsTheHardLimitStopsBeforeModelDelivery() throws Exception {
    var configuration = new ContextCompressionConfiguration();
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var assembler =
          assembler(configuration, configuration.conversationSummaryRepository(root.toString()));
      var prompt =
          new Prompt(
              List.of(
                  new SystemMessage("policy"),
                  new UserMessage("protected request ".repeat(12000))));
      assertThatThrownBy(() -> assembler.assemble(prompt, "fixture", "run", () -> {}))
          .isInstanceOfSatisfying(
              ExecutionStoppedException.class,
              failure ->
                  assertThat(failure.reason())
                      .isEqualTo(ExecutionStoppedException.Reason.CONTEXT_HARD_LIMIT));
    }
  }

  private ContextAssembler assembler(
      ContextCompressionConfiguration configuration, ConversationSummaryRepository summaries) {
    var settings = new ContextCompressionProperties();
    settings.setThreshold(256);
    settings.setHardLimit(20000);
    settings.setRecentTokens(128);
    var work = org.mockito.Mockito.mock(WorkingSet.class);
    org.mockito.Mockito.when(work.renderForPrompt()).thenReturn("latest working state");
    var beans = new StaticListableBeanFactory(Map.of("working", work));
    return configuration.contextAssembler(
        settings,
        TokenEstimator.conservative(),
        summaries,
        new RawToolResultStore(root),
        null,
        null,
        beans.getBeanProvider(WorkingSet.class),
        beans.getBeanProvider(ReviewTools.class),
        new ToolResultDeliveryProperties(),
        null);
  }

  private static ContextSelectionSnapshot seed(StorageDatabase db, String scope, String text) {
    var block =
        ContextBlock.create(
            scope,
            1,
            1,
            List.of(
                new ContextBlock.OriginalMessage("user", text, List.of(), List.of(), "fixture")));
    var snapshot =
        new ContextSelectionSnapshot(1, scope, 1, 1, 1, "COMPLETE", List.of(block), Instant.EPOCH);
    db.transaction(connection -> {
      try (var insert =
          connection.prepareStatement("INSERT INTO context_selections VALUES(?,?,?,?)")) {
        insert.setString(1, scope);
        insert.setLong(2, snapshot.revision());
        insert.setLong(3, snapshot.throughSequence());
        insert.setString(4, StorageDatabase.JSON.writeValueAsString(snapshot));
        insert.executeUpdate();
        return null;
      }
    });
    return snapshot;
  }
}
