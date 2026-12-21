package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.mikoto2000.rei.conversation.ConversationLogStore;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.conversation.SqliteConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.stagnation.ProgressEvaluator;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

@Tag("integration")
class RecentHistoryRecoveryTest {
  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
  private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "valid",
        "wrong-id",
        "wrong-name",
        "missing-result",
        "active-quote",
        "forged-quote"
      })
  void checkpointReplayRecognizesOnlyQuotedHistoryAndStillValidatesTheFullToolBatch(
      String variant) {
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("payloads.db"));
    var owner = new AgentRunContext("run", project(), "chat:checkpoint");
    var before = execution(owner);
    var payloads = new ModelMessagePayloadStore(source);
    var options = options(payloads, owner);
    before.setModelOptions(options);

    var first = new AssistantMessage.ToolCall("one", "function", "fixture", "{}");
    var second = new AssistantMessage.ToolCall("two", "function", "fixture", "{}");
    var origin =
        (ModelMessagePayloadStore.Origin)
            options.getToolContext().get(ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY);
    var protocolOwner =
        Map.<String, Object>of(
            "rei.llm.replay-origin-owner",
            origin.owner(),
            "rei.llm.replay-origin-endpoint",
            origin.endpoint());
    var call =
        AssistantMessage.builder()
            .toolCalls(List.of(first, second))
            .properties(protocolOwner)
            .build();
    var quote =
        AssistantMessage.builder()
            .content(
                variant.equals("forged-quote")
                    ? "unverified leading assistant"
                    : "Historical conversation record:\n"
                        + "{\"source\":\"turn:1:user\",\"speaker\":\"user\",\"timestamp\":\"\","
                        + "\"excerpt\":\"archival quote\"}")
            .properties(Map.of(RecentConversationHistory.SOURCES, "turn:1:user"));
    if (variant.equals("active-quote")) {
      var properties = new java.util.HashMap<String, Object>(protocolOwner);
      properties.put(RecentConversationHistory.SOURCES, "turn:1:user");
      quote.toolCalls(List.of(first)).properties(properties);
    }
    var results = new ArrayList<ToolResponseMessage.ToolResponse>();
    results.add(new ToolResponseMessage.ToolResponse("one", "fixture", "first evidence"));
    if (!variant.equals("missing-result"))
      results.add(
          new ToolResponseMessage.ToolResponse(
              variant.equals("wrong-id") ? "other" : "two",
              variant.equals("wrong-name") ? "different" : "fixture",
              "second evidence"));
    var result = ToolResponseMessage.builder().responses(results).build();
    var input =
        new ArrayList<Message>(
            List.of(
                new SystemMessage("host policy"),
                quote.build(),
                new UserMessage("resume the task"),
                call,
                result));
    if (variant.equals("missing-result")) input.add(new UserMessage("following live input"));
    before.captureModelInput(new Prompt(input, options));
    var snapshot = before.progressSnapshot();
    var saved = snapshot.protocolHistory();
    var checkpoint = ModelMessagePayloadStore.checkpointOwner(owner.projectId(), "task", 7);
    payloads.protectCheckpoint(ModelMessagePayloadStore.Scope.forOwner(owner), saved, checkpoint);
    var references =
        saved.protectedEntries().stream()
            .map(entry ->
                new ModelMessagePayloadStore.ReplayReference(
                    entry.reference(),
                    ModelMessagePayloadStore.ReferenceKind.CHECKPOINT,
                    checkpoint))
            .toList();

    var after = execution(owner);
    after.setModelOptions(options(new ModelMessagePayloadStore(source), owner));
    if (!variant.equals("valid")) {
      assertThatThrownBy(() -> after.restoreProgress(snapshot, references))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("tool outcome reconciliation");
      assertThat(after.takeResumeMessages()).isEmpty();
      return;
    }
    assertThat(after.restoreProgress(snapshot, references)).isZero();
    var restored = after.takeResumeMessages();
    assertThat(restored).hasSize(5);
    assertThat(restored.get(1).getText()).contains("archival quote");
    assertThat(((AssistantMessage) restored.get(3)).getToolCalls()).containsExactly(first, second);
    assertThat(((ToolResponseMessage) restored.get(4)).getResponses())
        .containsExactlyElementsOf(results);
  }

  @Test
  void ambiguousLegacyRowAndItsPreviouslyIssuedReceiptAreExcludedWithoutDroppingKnownSources()
      throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var turns = new SqliteConversationTurnStore(root);
      var logs =
          new ConversationLogStore(
              root.resolve("logs"), Clock.fixed(START.plusSeconds(5), ZoneOffset.UTC), JSON);
      var project = project();
      var failed = new AgentRunContext("failed", project, "chat:history");
      var completed = new AgentRunContext("completed", project, "chat:history");
      var current = new AgentRunContext("current", project, "chat:history");
      String conversation = current.conversationId();
      turns.start(failed, "failed request", START);
      turns.start(completed, "known original request", START.plusSeconds(4));
      logs.append(conversation, "user", "ambiguous-overlapping-row");
      logs.appendOwned(conversation, "user", "explicitly-owned-intervention", completed.runId());
      turns.finish(completed, ConversationTurnStore.Status.COMPLETED, "known original answer");
      turns.finish(failed, ConversationTurnStore.Status.FAILED);

      var index = logs.readConversation(conversation);
      var ambiguous = index.getFirst();
      var ledger = new ContextCompressionConfiguration().readingStateStore(root.toString());
      ledger.save(
          current,
          "earlier-conversation",
          "run-budget",
          Map.of(
              "searches",
              2,
              "reads",
              4,
              "tokens",
              4000,
              "issued",
              Map.of(
                  "existing-ambiguous-receipt",
                  Map.of(
                      "id",
                      "log:" + ambiguous.sequence(),
                      "run",
                      completed.runId(),
                      "speaker",
                      "user",
                      "timestamp",
                      ambiguous.timestamp().toInstant().toString(),
                      "position",
                      ambiguous.sequence()))),
          java.time.Duration.ofDays(1));
      var history =
          new RecentConversationHistory(() -> null, TokenEstimator.conservative(), ledger);
      var advisor = new ContextHistoryAdvisor(turns, null, null, logs);
      advisor.useRecentHistory(history, () -> 9000);
      var session =
          advisor.bindRecentHistory(
              current, conversation, turns.readOriginals(conversation), index);
      var recent = session.recent(9000).stream().map(Message::getText).toList();
      assertThat(recent).noneMatch(text -> text.contains("ambiguous-overlapping-row"));
      assertThat(recent).anyMatch(text -> text.contains("explicitly-owned-intervention"));
      assertThat(recent).anyMatch(text -> text.contains("known original request"));
      assertThat(recent).anyMatch(text -> text.contains("known original answer"));
      session.outbound(List.of(), 9000);
      var context =
          new ToolContext(
              Map.of(
                  RecentConversationHistory.KEY,
                  session,
                  RunExecutionContext.KEY,
                  execution(current)));
      assertThat(
              JSON.readTree(
                      history.readEarlierConversation(
                          "existing-ambiguous-receipt", 0, 100, context))
                  .path("status")
                  .asText())
          .isEqualTo("unavailable");
      assertThat(
              JSON.readTree(history.searchEarlierConversation("ambiguous-overlapping-row", context))
                  .path("status")
                  .asText())
          .isEqualTo("no_match");
      assertThat(
              JSON.readTree(
                      history.searchEarlierConversation("explicitly-owned-intervention", context))
                  .path("hits"))
          .hasSize(1);
      assertThat(logs.readConversation(conversation)).contains(ambiguous);
    }
  }

  private ProjectContext project() {
    return new ProjectContext(UUID.randomUUID().toString(), "fixture", root);
  }

  private RunExecutionContext execution(AgentRunContext owner) {
    var execution =
        new RunExecutionContext(
            owner.runId(),
            new OutputLimitRunBudget(2, 12),
            new ProgressEvaluator(root),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.setRunContext(owner);
    return execution;
  }

  private OpenAiChatOptions options(ModelMessagePayloadStore store, AgentRunContext owner) {
    var exchange = store.newExchange(owner);
    var origin = new ModelMessagePayloadStore.Origin(exchange.ownerKey(), "fixture-endpoint");
    return OpenAiChatOptions.builder()
        .toolContext(
            Map.of(
                ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY, exchange,
                ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY, origin))
        .build();
  }
}
