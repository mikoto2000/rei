package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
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
class OriginalHistoryIntegrationTest {
  @TempDir Path root;
  private final TokenEstimator estimator = TokenEstimator.conservative();

  private ContextCompressionProperties properties() {
    var p = new ContextCompressionProperties();
    p.setThreshold(256);
    p.setHardLimit(20000);
    p.setRecentTokens(128);
    p.setSummaryTokens(600);
    p.setSummaryGenerationReserve(0);
    p.setSummaryInputTokens(2048);
    p.setMinimumCompressionGain(0.01);
    return p;
  }

  private ContextAssembler assembler(SelectionHistoryRepository repo, ImportanceScorer scorer) {
    return assembler(repo, scorer, true);
  }

  private ContextAssembler assembler(
      SelectionHistoryRepository repo, ImportanceScorer scorer, boolean enabled) {
    var p = properties();
    p.setEnabled(enabled);
    var a =
        new ContextAssembler(
            p,
            estimator,
            repo,
            new ToolResultCompressor(new RawToolResultStore(root), estimator, 8000, 2000),
            (previous, messages, limit, request) -> {
              throw new AssertionError("Production cannot generate free-text history");
            },
            null,
            null);
    a.setOriginalSelector(new OriginalHistorySelector(scorer, estimator));
    return a;
  }

  private Prompt history() {
    return new Prompt(
        List.of(
            new SystemMessage("system policy"),
            ContextHistoryAdvisor.historical(new UserMessage("hold deployment until review"), 1),
            ContextHistoryAdvisor.historical(new AssistantMessage("acknowledged"), 2),
            ContextHistoryAdvisor.historical(
                new UserMessage("obsolete diagnostic ".repeat(700)), 3),
            ContextHistoryAdvisor.historical(new AssistantMessage("resolved"), 4),
            ContextHistoryAdvisor.historical(
                new UserMessage("recent important request ".repeat(35)), 5),
            ContextHistoryAdvisor.historical(new AssistantMessage("recent answer ".repeat(35)), 6),
            new UserMessage("current task")));
  }

  @Test
  void ordinaryCompressionSelectsWithinTheRequiredGainBeforeCommitting() throws Exception {
    var preferred = new UserMessage("hold deployment ".repeat(35));
    var firstReply = new AssistantMessage("acknowledged");
    var secondary = new UserMessage("obsolete detail ".repeat(35));
    var secondReply = new AssistantMessage("resolved");
    var old = List.of(preferred, firstReply, secondary, secondReply);
    var prompt =
        new Prompt(
            List.of(
                new SystemMessage("system policy"),
                ContextHistoryAdvisor.historical(preferred, 1),
                ContextHistoryAdvisor.historical(firstReply, 2),
                ContextHistoryAdvisor.historical(secondary, 3),
                ContextHistoryAdvisor.historical(secondReply, 4),
                ContextHistoryAdvisor.historical(new UserMessage("recent request ".repeat(35)), 5),
                ContextHistoryAdvisor.historical(
                    new AssistantMessage("recent answer ".repeat(35)), 6),
                new UserMessage("current task")));
    long before = old.stream().mapToLong(estimator::message).sum();
    int gainLimit = (int) (before * (1 - properties().getMinimumCompressionGain()));
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var assembled =
          assembler(
                  repo,
                  (blocks, data, output, timeout, owner, budget) -> {
                    assertThat(blocks).hasSize(2);
                    assertThat(estimator.text(BlockSelector.render(blocks)))
                        .isGreaterThan(gainLimit);
                    assertThat(BlockSelector.tokens(blocks, estimator))
                        .isLessThanOrEqualTo(properties().getSummaryTokens());
                    return scores(blocks);
                  })
              .assemble(prompt, "conversation", "run", () -> {});
      var snapshot = repo.snapshot("conversation");
      assertThat(snapshot.throughSequence()).isEqualTo(4);
      assertThat(snapshot.blocks()).hasSize(1);
      assertThat(BlockSelector.tokens(snapshot.blocks(), estimator)).isLessThanOrEqualTo(gainLimit);
      assertThat(assembled.getContents())
          .contains(preferred.getText())
          .doesNotContain(secondary.getText());
    }
  }

  @Test
  void firstCompressionSelectsOnlySourceAndProjectsWithoutAnyHistoryAnchorAfterRestart()
      throws Exception {
    new ConversationSummaryRepository(root)
        .save("conversation", new ConversationSummary("INVENTED_DEPLOYMENT", 20, Instant.now()));
    long through;
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var assembled =
          assembler(
                  repo,
                  (blocks, data, output, timeout, owner, budget) -> {
                    assertThat(data).doesNotContain("INVENTED_DEPLOYMENT");
                    return scores(blocks);
                  })
              .assemble(history(), "conversation", "run", () -> {});
      var snapshot = repo.snapshot("conversation");
      through = snapshot.throughSequence();
      assertThat(through).isPositive().isLessThan(20);
      assertThat(snapshot.blocks()).hasSize(1);
      assertThat(snapshot.blocks().getFirst().messages().getFirst().text())
          .isEqualTo("hold deployment until review");
      assertThat(BlockSelector.tokens(snapshot.blocks(), estimator))
          .isLessThanOrEqualTo(properties().getSummaryTokens());
      assertThat(assembled.getContents())
          .contains("hold deployment until review", "source", "current task")
          .doesNotContain("INVENTED_DEPLOYMENT");
      assertThat(snapshot.state()).isEqualTo("PARTIAL");
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var noAnchor =
          assembler(
                  repo,
                  (b, d, o, t, p, u) -> {
                    throw new AssertionError("No compression needed");
                  })
              .assemble(
                  new Prompt(List.of(new SystemMessage("policy"), new UserMessage("next"))),
                  "conversation",
                  "next-run",
                  () -> {});
      assertThat(noAnchor.getContents()).contains("hold deployment until review");
      assertThat(repo.snapshot("conversation").throughSequence()).isEqualTo(through);
    }
  }

  @Test
  void disablingCompressionRetainsCommittedOriginalsWithoutScoringOrDuplicateProjection()
      throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var block =
          CandidateBuilder.build(
                  "conversation",
                  List.of(
                      new CandidateBuilder.Positioned(
                          1, new UserMessage("hold deployment until review")),
                      new CandidateBuilder.Positioned(2, new AssistantMessage("acknowledged"))))
              .getFirst();
      repo.commit("conversation", repo.snapshot("conversation"), List.of(block), 2);
      var before = repo.snapshot("conversation");
      var projection =
          assembler(
                  repo,
                  (b, d, o, t, p, u) -> {
                    throw new AssertionError("Disabled compression must not score");
                  },
                  false)
              .assemble(history(), "conversation", "run", () -> {});
      String text = projection.getContents();
      assertThat(text).contains("hold deployment until review", "current task");
      assertThat(text.indexOf("hold deployment until review"))
          .isEqualTo(text.lastIndexOf("hold deployment until review"));
      assertThat(repo.snapshot("conversation")).isEqualTo(before);
    }
  }

  @Test
  void invalidScoresAndLateCancellationNeverAdvancePosition() throws Exception {
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var repo = ContextCompressionConfiguration.selectedRepository(root);
      var before = repo.snapshot("conversation");
      assembler(repo, (b, d, o, t, p, u) -> "deployed successfully")
          .assemble(history(), "conversation", "one", () -> {});
      assertThat(repo.snapshot("conversation")).isEqualTo(before);
      var cancelled = new AtomicBoolean();
      assertThatThrownBy(() ->
              assembler(
                      repo,
                      (b, d, o, t, p, u) -> {
                        cancelled.set(true);
                        return scores(b);
                      })
                  .assemble(
                      history(),
                      "conversation",
                      "two",
                      () -> {
                        if (cancelled.get()) throw new java.util.concurrent.CancellationException();
                      }))
          .isInstanceOf(java.util.concurrent.CancellationException.class);
      assertThat(repo.snapshot("conversation")).isEqualTo(before);
    }
  }

  @Test
  void giantExchangeUsesBoundedPagesAndRetainsWholeSourceOnlyAfterEveryPageSucceeds() {
    var call =
        AssistantMessage.builder()
            .content("")
            .toolCalls(
                List.of(new AssistantMessage.ToolCall("call", "function", "test", "{\"arg\": 1}")))
            .build();
    var result =
        ToolResponseMessage.builder()
            .responses(
                List.of(
                    new ToolResponseMessage.ToolResponse("call", "test", "detail\n".repeat(600))))
            .build();
    var input =
        List.of(
            new CandidateBuilder.Positioned(1, call), new CandidateBuilder.Positioned(2, result));
    var prior =
        new ContextSelectionSnapshot(
            1, "conversation/run/run", 0, 0, 0, "PENDING", List.of(), Instant.EPOCH);
    var calls = new AtomicInteger();
    var reconstructed = new StringBuilder();
    var selected =
        new OriginalHistorySelector(
                (blocks, data, output, timeout, owner, budget) -> {
                  calls.incrementAndGet();
                  assertThat(data).contains("(partial page of the same source)\n");
                  reconstructed.append(data.substring(data.indexOf('\n') + 1));
                  assertThat(estimator.text(data)).isLessThanOrEqualTo(512);
                  return scores(blocks);
                },
                estimator)
            .select(
                prior,
                input,
                512,
                10000,
                Duration.ofSeconds(5),
                new Prompt("task"),
                null,
                () -> {});
    assertThat(calls.get()).isGreaterThan(1).isLessThanOrEqualTo(64);
    assertThat(selected).hasSize(1);
    assertThat(selected.getFirst().messages().getLast().results().getFirst().text())
        .isEqualTo("detail\n".repeat(600));
    var originalBlock = CandidateBuilder.build(prior.scope(), input).getFirst();
    assertThat(reconstructed.toString())
        .isEqualTo("candidate id=" + originalBlock.id() + "\n" + originalBlock.sourceRender());
    assertThatThrownBy(() ->
            new OriginalHistorySelector((b, d, o, t, p, u) -> scores(b), estimator)
                .select(
                    prior,
                    input,
                    512,
                    64,
                    Duration.ofSeconds(5),
                    new Prompt("task"),
                    null,
                    () -> {}))
        .isInstanceOf(ContextCompressionException.class)
        .hasMessageContaining("summary_too_long");
    calls.set(0);
    assertThatThrownBy(() ->
            new OriginalHistorySelector(
                    (b, d, o, t, p, u) -> calls.incrementAndGet() == 2 ? "[]" : scores(b),
                    estimator)
                .select(
                    prior,
                    input,
                    512,
                    10000,
                    Duration.ofSeconds(5),
                    new Prompt("task"),
                    null,
                    () -> {}))
        .isInstanceOf(ContextCompressionException.class);
  }

  private static String scores(List<ContextBlock> blocks) {
    return ContextBlock.encode(
        blocks.stream()
            .map(b ->
                java.util.Map.of(
                    "id", b.id(), "score", b.render().contains("hold deployment") ? 100 : 1))
            .toList());
  }
}
