package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

@Tag("integration")
class OriginalSelectionComparisonTest {
  @TempDir Path root;

  @Test
  void recordsControlledPathMetricsWithoutClaimingModelQuality() throws Exception {
    var json = new ObjectMapper();
    byte[] fixture;
    try (var stream =
        getClass().getResourceAsStream("/context-selection/importance-comparison.json")) {
      fixture = java.util.Objects.requireNonNull(stream).readAllBytes();
    }
    var data = json.readTree(fixture);
    var results = new ArrayList<Map<String, Object>>();
    for (var scenario : data.path("scenarios")) {
      String name = scenario.path("name").asText();
      var messages = new ArrayList<Message>();
      messages.add(new SystemMessage("policy"));
      long sequence = 0;
      for (var fact : scenario.path("facts")) {
        messages.add(
            ContextHistoryAdvisor.historical(
                new UserMessage(fact.path("text").asText()), ++sequence));
        messages.add(
            ContextHistoryAdvisor.historical(new AssistantMessage("acknowledged"), ++sequence));
      }
      messages.add(
          ContextHistoryAdvisor.historical(
              new UserMessage("repeated obsolete diagnostic ".repeat(600)), ++sequence));
      messages.add(ContextHistoryAdvisor.historical(new AssistantMessage("resolved"), ++sequence));
      messages.add(
          ContextHistoryAdvisor.historical(
              new UserMessage("recent context ".repeat(60)), ++sequence));
      messages.add(
          ContextHistoryAdvisor.historical(
              new AssistantMessage("recent response ".repeat(60)), ++sequence));
      messages.add(new UserMessage("Continue the current task."));
      var prompt = new Prompt(messages);
      var properties = new ContextCompressionProperties();
      properties.setThreshold(256);
      properties.setHardLimit(20000);
      properties.setRecentTokens(128);
      properties.setSummaryTokens(1600);
      properties.setSummaryGenerationReserve(0);
      properties.setSummaryInputTokens(2048);
      properties.setMinimumCompressionGain(0.01);
      var estimator = TokenEstimator.conservative();
      var oldCalls = new AtomicInteger();
      Path oldDir = root.resolve(name + "-old");
      var old =
          new ContextAssembler(
              properties,
              estimator,
              new ConversationSummaryRepository(oldDir),
              new ToolResultCompressor(new RawToolResultStore(oldDir), estimator, 8000, 2000),
              (previous, input, limit, owner) -> {
                oldCalls.incrementAndGet();
                return scenario.path("legacySummary").asText();
              },
              null,
              null);
      long oldStarted = System.nanoTime();
      Prompt oldProjection = old.assemble(prompt, name, "run", () -> {});
      long oldElapsed = System.nanoTime() - oldStarted;
      var newCalls = new AtomicInteger();
      Path selectedDir = root.resolve(name + "-new");
      try (var gate = new StorageMigrationCoordinator(selectedDir)) {
        gate.prepare();
        var repository = ContextCompressionConfiguration.selectedRepository(selectedDir);
        var selected =
            new ContextAssembler(
                properties,
                estimator,
                repository,
                new ToolResultCompressor(
                    new RawToolResultStore(selectedDir), estimator, 8000, 2000),
                (previous, input, limit, owner) -> {
                  throw new AssertionError("Free-text path must be unreachable");
                },
                null,
                null);
        selected.setOriginalSelector(
            new OriginalHistorySelector(
                (blocks, page, output, timeout, owner, budget) -> {
                  newCalls.incrementAndGet();
                  return ContextBlock.encode(
                      blocks.stream()
                          .map(b ->
                              Map.of(
                                  "id",
                                  b.id(),
                                  "score",
                                  scenario.path("facts").findValuesAsText("text").stream()
                                          .anyMatch(text -> b.render().contains(text))
                                      ? 100
                                      : 1))
                          .toList());
                },
                estimator));
        long newStarted = System.nanoTime();
        Prompt newProjection = selected.assemble(prompt, name, "run", () -> {});
        long newElapsed = System.nanoTime() - newStarted;
        var oldRetention = new LinkedHashMap<String, Object>();
        var newRetention = new LinkedHashMap<String, Object>();
        for (var fact : scenario.path("facts")) {
          String text = fact.path("text").asText();
          oldRetention.put(
              fact.path("category").asText(),
              oldProjection.getContents().contains(text) ? 1.0 : 0.0);
          newRetention.put(
              fact.path("category").asText(),
              newProjection.getContents().contains(text) ? 1.0 : 0.0);
        }
        assertThat(newRetention.values()).containsOnly(1.0);
        assertThat(repository.snapshot(name).throughSequence()).isPositive();
        results.add(
            Map.of(
                "scenario",
                name,
                "legacy",
                Map.of(
                    "retention",
                    oldRetention,
                    "projectedTokens",
                    ContextBudgetManager.estimateMessages(
                        oldProjection.getInstructions(), estimator),
                    "calls",
                    oldCalls.get(),
                    "elapsedNanos",
                    oldElapsed),
                "selection",
                Map.of(
                    "retention",
                    newRetention,
                    "projectedTokens",
                    ContextBudgetManager.estimateMessages(
                        newProjection.getInstructions(), estimator),
                    "calls",
                    newCalls.get(),
                    "elapsedNanos",
                    newElapsed)));
      }
    }
    Path output = Path.of("target/issue715/comparison.json");
    Files.createDirectories(output.getParent());
    json.writerWithDefaultPrettyPrinter()
        .writeValue(
            output.toFile(),
            Map.of(
                "mode",
                "controlled-stub",
                "realModelEvaluation",
                false,
                "fixtureSha256",
                ContextBlock.digest(new String(fixture, java.nio.charset.StandardCharsets.UTF_8)),
                "tokenEstimator",
                "conservative",
                "scenarios",
                results));
  }
}
