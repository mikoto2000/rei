package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.modeloptions.ModelOptions;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

class ImportanceScoringFallbackTest {
  @Test
  void failedScoringDoesNotSendToFallbackModelForCallOrStream() {
    var primary = mock(ChatModel.class);
    var fallback = mock(ChatModel.class);
    when(primary.getOptions()).thenReturn(OpenAiChatOptions.builder().model("configured").build());
    var provider = new LlmModelProvider(primary, new LlmProperties());
    var plan = provider.scoringRequest(LlmFeature.CHAT, null);
    var prompt = new Prompt("score", ModelOptions.singleRequest(plan.options()));
    var failure = new IllegalStateException("fixture transport failure");
    when(primary.call(any(Prompt.class))).thenThrow(failure);
    when(primary.stream(any(Prompt.class))).thenReturn(reactor.core.publisher.Flux.error(failure));
    var routed = new FallbackChatModel("chat", primary, fallback, "configured");
    assertThatThrownBy(() -> routed.call(prompt)).isSameAs(failure);
    assertThatThrownBy(() -> routed.stream(prompt).blockLast()).isSameAs(failure);
    verify(fallback, never()).call(any(Prompt.class));
    verify(fallback, never()).stream(any(Prompt.class));
  }
}
