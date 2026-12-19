package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.llm.LlmModelProvider;
import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

class ImportanceScorerTransportTest {
  @Test
  void scoringUsesIndependentOptionsAndIgnoresLocalTemplateForResponses() {
    var provider = mock(LlmModelProvider.class);
    var model = mock(ChatModel.class);
    var base =
        OpenAiResponsesChatOptions.builder()
            .model("selected")
            .maxOutputTokens(2048)
            .reasoningEffort("none")
            .build();
    when(provider.scoringRequest(eq("chat"), any()))
        .thenReturn(new AuxiliaryChatRequest(model, base));
    var beans =
        new org.springframework.beans.factory.support.StaticListableBeanFactory(
            Map.of("models", provider));
    var properties = new ContextCompressionProperties();
    properties.setSummaryEnableThinking(false);
    var parent =
        OpenAiResponsesChatOptions.builder()
            .model("parent")
            .maxOutputTokens(512)
            .toolContext(
                Map.of(
                    "rei.llm.replay-owner",
                    "parent-owner",
                    "rei.modelMessageExchange",
                    new Object()))
            .build();
    when(model.stream(any(Prompt.class)))
        .thenAnswer(invocation -> {
          Prompt request = invocation.getArgument(0);
          var sent = (OpenAiResponsesChatOptions) request.getOptions();
          assertThat(request.getContents())
              .contains("integer 0 through 100", "candidate id=fixture")
              .doesNotContain("Previous summary");
          assertThat(sent.getReasoningEffort()).isEqualTo("none");
          assertThat(sent.getMaxOutputTokens()).isEqualTo(128);
          assertThat(sent.getToolContext()).doesNotContainKey("rei.modelMessageExchange");
          assertThat(sent.getToolContext().get("rei.llm.replay-owner"))
              .asString()
              .startsWith("feature:")
              .isNotEqualTo("parent-owner");
          return reactor.core.publisher.Flux.just(
              new ChatResponse(
                  List.of(new Generation(new AssistantMessage("[]"))),
                  ChatResponseMetadata.builder().usage(new DefaultUsage(3, 2)).build()));
        });
    var calls = new AtomicInteger();
    var client =
        new LlmConversationCompressor(
            beans.getBeanProvider(LlmModelProvider.class), properties, true);
    assertThat(
            client.score(
                "candidate id=fixture",
                128,
                Duration.ofSeconds(5),
                new Prompt("task", parent),
                calls::incrementAndGet))
        .isEqualTo("[]");
    assertThat(calls.get()).isEqualTo(1);
    assertThat(parent.getMaxOutputTokens()).isEqualTo(512);
    assertThat(base.getMaxOutputTokens()).isEqualTo(2048);
    when(model.stream(any(Prompt.class)))
        .thenReturn(
            reactor.core.publisher.Flux.just(
                new ChatResponse(
                    List.of(
                        new Generation(
                            new AssistantMessage("["),
                            ChatGenerationMetadata.builder().finishReason("length").build())),
                    ChatResponseMetadata.builder().usage(new DefaultUsage(3, 2)).build())));
    assertThatThrownBy(() ->
            client.score(
                "candidate id=fixture",
                128,
                Duration.ofSeconds(5),
                new Prompt("task", parent),
                calls::incrementAndGet))
        .isInstanceOf(ContextCompressionException.class)
        .hasMessageContaining("summary_output_limit");
    verify(model, times(2)).stream(any(Prompt.class));
  }
}
