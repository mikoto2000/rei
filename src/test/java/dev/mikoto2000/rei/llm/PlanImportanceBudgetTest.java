package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.contextbudget.ContextAssembler;
import dev.mikoto2000.rei.core.contextbudget.ContextCompressionConfiguration;
import dev.mikoto2000.rei.core.contextbudget.ContextCompressionProperties;
import dev.mikoto2000.rei.core.contextbudget.ContextHistoryAdvisor;
import dev.mikoto2000.rei.core.contextbudget.RawToolResultStore;
import dev.mikoto2000.rei.core.contextbudget.SelectionHistoryRepository;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

@Tag("integration")
class PlanImportanceBudgetTest {
  @TempDir Path root;

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void acceptedPlanWithoutWireOutputLimitCanScoreAndCommitOriginalHistory(boolean oversized)
      throws Exception {
    try (var fixture = new PlanResponsesRequestTest.Fixture();
        var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var options = RunNativeOptions.options(fixture.pin);
      assertThat(fixture.pin.supportsOutputLimit()).isFalse();
      var nativeOptions = (OpenAiResponsesChatOptions) options;
      assertThat(nativeOptions.getMaxOutputTokens()).isNull();
      var provider = mock(LlmModelProvider.class);
      when(provider.scoringRequest(any(), any()))
          .thenReturn(
              new AuxiliaryChatRequest(
                  ResponsesAdapter.createForRun(fixture.pin, nativeOptions, fixture.client),
                  options));
      fixture.replies =
          count -> {
            var matcher =
                java.util.regex.Pattern.compile("candidate id=([0-9a-f]+)")
                    .matcher(fixture.requests.getLast().toString());
            var scores = new ArrayList<Map<String, Object>>();
            var unique = new java.util.LinkedHashSet<String>();
            while (matcher.find()) unique.add(matcher.group(1));
            unique.forEach(id -> scores.add(Map.of("id", id, "score", 80)));
            try {
              var json = new com.fasterxml.jackson.databind.ObjectMapper();
              return PlanResponsesRequestTest.Fixture.event(
                  "response.completed",
                  "\"response\":"
                      + json.writeValueAsString(
                          Map.of(
                              "id",
                              "resp_fixture",
                              "object",
                              "response",
                              "created_at",
                              0,
                              "status",
                              "completed",
                              "model",
                              "fixture-model",
                              "output",
                              List.of(
                                  Map.of(
                                      "type",
                                      "message",
                                      "id",
                                      "msg_fixture",
                                      "role",
                                      "assistant",
                                      "status",
                                      "completed",
                                      "content",
                                      List.of(
                                          Map.of(
                                              "type",
                                              "output_text",
                                              "text",
                                              oversized
                                                  ? "x".repeat(10000)
                                                  : json.writeValueAsString(scores),
                                              "annotations",
                                              List.of())))),
                              "usage",
                              Map.of("input_tokens", 3, "output_tokens", 2, "total_tokens", 5))));
            } catch (java.io.IOException error) {
              throw new java.io.UncheckedIOException(error);
            }
          };
      var configuration = new ContextCompressionConfiguration();
      var repo =
          (SelectionHistoryRepository) configuration.conversationSummaryRepository(root.toString());
      var properties = new ContextCompressionProperties();
      properties.setThreshold(256);
      properties.setHardLimit(20000);
      properties.setRecentTokens(128);
      properties.setSummaryTokens(600);
      properties.setSummaryGenerationReserve(0);
      properties.setSummaryInputTokens(2048);
      properties.setMinimumCompressionGain(0.01);
      var events = new java.util.ArrayList<dev.mikoto2000.rei.event.AgentEvent>();
      var estimator = TokenEstimator.conservative();
      var delivery =
          new dev.mikoto2000.rei.core.contextbudget.ToolResultCompressor(
              new RawToolResultStore(root),
              estimator,
              properties.getToolResultThreshold(),
              properties.getToolResultTokens());
      var beans =
          new org.springframework.beans.factory.support.StaticListableBeanFactory(
              Map.of("provider", provider));
      var constructor =
          dev.mikoto2000.rei.core.contextbudget.LlmConversationCompressor.class
              .getDeclaredConstructor(
                  org.springframework.beans.factory.ObjectProvider.class,
                  ContextCompressionProperties.class,
                  boolean.class);
      constructor.setAccessible(true);
      var transport =
          constructor.newInstance(beans.getBeanProvider(LlmModelProvider.class), properties, true);
      var assembler =
          new ContextAssembler(
              properties,
              estimator,
              repo,
              delivery,
              transport,
              new dev.mikoto2000.rei.event.AgentEventFactory(java.time.Clock.systemUTC()),
              events::add);
      assembler.setOriginalSelector(
          new dev.mikoto2000.rei.core.contextbudget.OriginalHistorySelector(
              org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                  transport, "scorer", estimator),
              estimator));
      var execution = mock(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.class);
      when(execution.userRequest()).thenReturn("current");
      var parentContext = new java.util.HashMap<>(options.getToolContext());
      parentContext.put(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY, execution);
      var parentOptions = options.mutate().toolContext(null).toolContext(parentContext).build();
      var prompt =
          new Prompt(
              List.of(
                  ContextHistoryAdvisor.historical(new UserMessage("hold deployment"), 1),
                  ContextHistoryAdvisor.historical(new AssistantMessage("ack"), 2),
                  ContextHistoryAdvisor.historical(
                      new UserMessage("obsolete diagnostic ".repeat(700)), 3),
                  ContextHistoryAdvisor.historical(new AssistantMessage("resolved"), 4),
                  ContextHistoryAdvisor.historical(new UserMessage("recent ".repeat(100)), 5),
                  ContextHistoryAdvisor.historical(
                      new AssistantMessage("recent answer ".repeat(60)), 6),
                  new UserMessage("current")),
              parentOptions);
      assertThat(assembler.assemble(prompt, "chat", "run", () -> {}).getContents())
          .contains("hold deployment");
      if (oversized) {
        assertThat(repo.snapshot("chat").revision()).isZero();
        assertThat(events.toString()).contains("summary_output_limit");
        assertThat(fixture.requests).hasSize(1);
      } else
        assertThat(repo.snapshot("chat").revision())
            .withFailMessage(events.toString())
            .isPositive();
      org.mockito.Mockito.verify(execution, org.mockito.Mockito.atLeastOnce()).recordTotalTokens(5);
      assertThat(fixture.requests).isNotEmpty();
      assertThat(fixture.requests)
          .allSatisfy(request -> assertThat(request.has("max_output_tokens")).isFalse());
      assertThat(nativeOptions.getMaxOutputTokens()).isNull();
      assertThat(nativeOptions.getReasoningEffort())
          .isEqualTo(
              ((OpenAiResponsesChatOptions) RunNativeOptions.options(fixture.pin))
                  .getReasoningEffort());
    }
  }
}
