package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.llm.LlmModelProvider;
import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

class ScoringRequestBudgetTest {
  private final TokenEstimator estimator = TokenEstimator.conservative();

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void shortCandidatesSplitByActualPromptAndProviderCappedGeneration(boolean thinking) {
    var provider = mock(LlmModelProvider.class);
    var model = mock(ChatModel.class);
    var base =
        OpenAiResponsesChatOptions.builder()
            .model("small")
            .maxOutputTokens(512)
            .reasoningEffort("low")
            .build();
    when(provider.scoringRequest(any(), any())).thenReturn(new AuxiliaryChatRequest(model, base));
    var properties = new ContextCompressionProperties();
    properties.setModelContextLimit(1400);
    properties.setSafetyMargin(64);
    properties.setSummaryInputTokens(10000);
    properties.setSummaryEnableThinking(thinking);
    properties.setSummaryGenerationReserve(200);
    var sent = new AtomicInteger();
    when(model.stream(any(Prompt.class)))
        .thenAnswer(call -> {
          Prompt request = call.getArgument(0);
          var options = (OpenAiResponsesChatOptions) request.getOptions();
          assertThat(
                  request.getInstructions().stream().mapToLong(estimator::message).sum()
                      + options.getMaxOutputTokens())
              .isLessThanOrEqualTo(1336);
          assertThat(options.getMaxOutputTokens()).isLessThanOrEqualTo(512);
          var ids =
              java.util.regex.Pattern.compile("candidate id=([0-9a-f]+)")
                  .matcher(request.getContents());
          var scores = new ArrayList<Map<String, Object>>();
          while (ids.find()) scores.add(Map.of("id", ids.group(1), "score", 80));
          assertThat(scores).hasSizeBetween(1, 3);
          sent.incrementAndGet();
          return reactor.core.publisher.Flux.just(
              new ChatResponse(
                  List.of(new Generation(new AssistantMessage(ContextBlock.encode(scores))))));
        });
    var input = new ArrayList<CandidateBuilder.Positioned>();
    for (int index = 0; index < 20; index++)
      input.add(new CandidateBuilder.Positioned(index + 1, new AssistantMessage("fact" + index)));
    var selector =
        new OriginalHistorySelector(client(provider, properties).scorer(estimator), estimator);
    var snapshot =
        new ContextSelectionSnapshot(1, "chat", 0, 0, 0, "PENDING", List.of(), Instant.EPOCH);
    assertThat(
            selector.select(
                snapshot,
                input,
                1336,
                20000,
                Duration.ofSeconds(10),
                new Prompt("task"),
                () -> {},
                () -> {}))
        .hasSize(20);
    assertThat(sent.get()).isGreaterThan(1);
    verify(provider, times(1)).scoringRequest(any(), any());
    assertThat(base.getMaxOutputTokens()).isEqualTo(512);
    assertThat(base.getReasoningEffort()).isEqualTo("low");
  }

  @Test
  void exactCombinedBoundaryIncludesCurrentTaskAndRejectsOneTokenLess() {
    var provider = mock(LlmModelProvider.class);
    var model = mock(ChatModel.class);
    var options = OpenAiResponsesChatOptions.builder().model("small").maxOutputTokens(512).build();
    when(provider.scoringRequest(any(), any()))
        .thenReturn(new AuxiliaryChatRequest(model, options));
    var properties = new ContextCompressionProperties();
    properties.setSummaryEnableThinking(false);
    properties.setSafetyMargin(0);
    var execution = mock(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.class);
    when(execution.userRequest()).thenReturn("current task 日本語 ".repeat(40));
    var owner =
        new Prompt(
            "task",
            OpenAiResponsesChatOptions.builder()
                .toolContext(
                    Map.of(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY, execution))
                .build());
    var total = new AtomicInteger();
    when(model.stream(any(Prompt.class)))
        .thenAnswer(call -> {
          Prompt request = call.getArgument(0);
          assertThat(request.getContents()).contains("current task 日本語");
          total.set(
              (int) request.getInstructions().stream().mapToLong(estimator::message).sum() + 160);
          return reactor.core.publisher.Flux.just(
              new ChatResponse(List.of(new Generation(new AssistantMessage("[]")))));
        });
    var transport = client(provider, properties);
    transport
        .scorer(estimator)
        .prepare(owner)
        .score(List.of(), "candidate data", 160, Duration.ofSeconds(5), owner, () -> {});
    properties.setModelContextLimit(total.get());
    assertThat(transport.scorer(estimator).prepare(owner).fits("candidate data", 160, owner))
        .isTrue();
    properties.setModelContextLimit(total.get() - 1);
    var plan = transport.scorer(estimator).prepare(owner);
    assertThat(plan.fits("candidate data", 160, owner)).isFalse();
    assertThatThrownBy(() ->
            plan.score(List.of(), "candidate data", 160, Duration.ofSeconds(5), owner, () -> {}))
        .isInstanceOf(ContextCompressionException.class)
        .hasMessageContaining("summary_input_budget");
    verify(model, times(1)).stream(any(Prompt.class));
  }

  private static LlmConversationCompressor client(
      LlmModelProvider provider, ContextCompressionProperties properties) {
    var beans =
        new org.springframework.beans.factory.support.StaticListableBeanFactory(
            Map.of("provider", provider));
    return new LlmConversationCompressor(
        beans.getBeanProvider(LlmModelProvider.class), properties, true);
  }
}
