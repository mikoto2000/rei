package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ContextCompressionPayload;
import dev.mikoto2000.rei.storage.SelectionCommitBoundaryFixture;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

@Tag("integration")
class OrdinaryCompressionDeadlineTest {
  @TempDir Path root;

  @ParameterizedTest
  @CsvSource({"false,lock", "false,source", "false,sql", "true,lock", "true,source", "true,sql"})
  void expiryAtSavingBoundaryLeavesPreviousRevisionAndRecordsTimeout(boolean active, String phase)
      throws Exception {
    String scope = active ? ConversationSummaryRepository.runKey("chat", "current") : "chat";
    var now = new AtomicLong();
    var before = new AtomicReference<String>();
    var after = new AtomicReference<String>();
    var reference = new AtomicReference<String>();
    var events = new ArrayList<AgentEvent>();
    var scoreCalls = new AtomicInteger();
    String original = "exact source before the save boundary\n".repeat(300);
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var raw = new RawToolResultStore(root, new StorageObjectRegistry(root));
      var repository =
          SelectionCommitBoundaryFixture.repository(
              root,
              now,
              phase,
              scope,
              () ->
                  assertThat(raw.readVerifiedSource("chat", reference.get()).rawResult())
                      .isEqualTo(original),
              before,
              after);
      var seed = new AssistantMessage("already selected");
      var previous =
          repository.commit(
              scope,
              repository.snapshot(scope),
              CandidateBuilder.build(scope, List.of(new CandidateBuilder.Positioned(1, seed))),
              1);
      var estimator = TokenEstimator.conservative();
      var properties = new ContextCompressionProperties();
      properties.setThreshold(1);
      properties.setHardLimit(20000);
      properties.setRecentTokens(20);
      properties.setSummaryTokens(600);
      properties.setSummaryInputTokens(12000);
      properties.setSummaryTimeoutSeconds(1);
      var tools = new ToolResultCompressor(raw, estimator, 100, 70);
      var assembler =
          new ContextAssembler(
              properties,
              estimator,
              repository,
              tools,
              (p, m, l, o) -> {
                throw new AssertionError("Unexpected prose compression");
              },
              new AgentEventFactory(Clock.systemUTC()),
              events::add);
      assembler.setCompressionNanoTime(now::get);
      assembler.setCompressionRetryClock(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
      assembler.setOriginalSelector(
          new OriginalHistorySelector(
              (blocks, data, output, remaining, prompt, budget) -> {
                scoreCalls.incrementAndGet();
                now.compareAndSet(0, 250_000_000);
                return ContextBlock.encode(
                    blocks.stream().map(block -> Map.of("id", block.id(), "score", 100)).toList());
              },
              estimator,
              block -> {
                var registered = tools.sourceReferences(block);
                registered.references().values().forEach(reference::set);
                return registered;
              },
              tools::verifySourceReferences));
      var call =
          AssistantMessage.builder()
              .content("")
              .toolCalls(
                  List.of(new AssistantMessage.ToolCall("fixture", "function", "read", "{}")))
              .build();
      var result =
          ToolResponseMessage.builder()
              .responses(List.of(new ToolResponseMessage.ToolResponse("fixture", "read", original)))
              .build();
      List<Message> messages =
          List.of(
              seed,
              call,
              result,
              new AssistantMessage("large old assistant answer ".repeat(200)),
              new AssistantMessage("recent answer ".repeat(20)));
      var history = new ArrayList<Message>();
      for (var message : messages)
        history.add(
            active ? message : ContextHistoryAdvisor.historical(message, history.size() + 1));
      history.add(new UserMessage("continue"));
      var prompt = new Prompt(history);
      assembler.assemble(prompt, "chat", "current", () -> {});

      assertThat(scoreCalls.get()).isPositive();
      assertThat(before.get()).as("save reached for %s %s", scope, events).isNotNull();
      assertThat(repository.snapshot(scope)).isEqualTo(previous);
      assertThat(after.get()).isEqualTo(before.get());
      try (var connection =
              java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
          var query =
              connection.prepareStatement(
                  "SELECT revision, through_sequence FROM context_selections WHERE scope=?")) {
        query.setString(1, scope);
        try (var rows = query.executeQuery()) {
          assertThat(rows.next()).isTrue();
          assertThat(rows.getLong(1)).isEqualTo(1);
          assertThat(rows.getLong(2)).isEqualTo(1);
        }
      }
      assertThat(events)
          .noneMatch(event -> event.type() == AgentEventType.CONTEXT_COMPRESSION_COMPLETED);
      assertThat(events)
          .anySatisfy(event -> {
            assertThat(event.type()).isEqualTo(AgentEventType.CONTEXT_COMPRESSION_FAILED);
            assertThat(((ContextCompressionPayload) event.payload()).reason())
                .isEqualTo("summary_timeout");
          });
      int callsAfterFailure = scoreCalls.get();
      assembler.assemble(prompt, "chat", "current", () -> {});
      assertThat(scoreCalls.get()).isEqualTo(callsAfterFailure);
      assertThat(events)
          .anySatisfy(event -> {
            assertThat(event.type()).isEqualTo(AgentEventType.CONTEXT_COMPRESSION_SKIPPED);
            var payload = (ContextCompressionPayload) event.payload();
            assertThat(payload.reason()).isEqualTo("retry_backoff");
            assertThat(payload.details()).contains("summary_timeout");
          });
      System.out.printf(
          "scope=%s phase=%s revision=1 cursor=1 successes=0 reason=summary_timeout%n",
          scope, phase);
    }
  }
}
