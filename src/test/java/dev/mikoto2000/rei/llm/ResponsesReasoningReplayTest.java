package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.StreamingParts;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesMetadata;

class ResponsesReasoningReplayTest {
  @ParameterizedTest
  @CsvSource({
    "reasoning,Response contains a reasoning part with reasoning replay disabled",
    "partial,Response contains a partial part at completion",
    "status,Response part status is not completed"
  })
  void completionRejectionLogsTheFailedCheckWithoutResponseContent(String defect, String reason) {
    var endpoint =
        new ResolvedLlmEndpoint(
            "deepseek",
            1,
            LlmApiType.RESPONSES,
            "https://example.invalid",
            "fixture-credential",
            "test-model",
            new LlmCapabilities(ReasoningReplayMode.NONE, null),
            null,
            null,
            Duration.ofSeconds(30));
    MessagePart part =
        new ReasoningPart(
            "PRIVATE-REASONING",
            null,
            null,
            defect.equals("status")
                ? Map.of(OpenAiResponsesMetadata.ITEM_STATUS_ATTRIBUTE, "PRIVATE-STATUS")
                : Map.of());
    if (defect.equals("partial")) part = StreamingParts.partial(part, 0);
    var response =
        new ChatResponse(List.of(new Generation(AssistantMessage.builder().part(part).build())));
    var logger = (Logger) LoggerFactory.getLogger(ResponsesReasoningReplay.class);
    var output = new ListAppender<ILoggingEvent>();
    output.start();
    logger.addAppender(output);
    try {
      assertThatThrownBy(
              () -> ResponsesReasoningReplay.validateComplete(response, new Prompt("fixture"), endpoint))
          .isInstanceOf(ResponsesTransportException.class)
          .hasMessageContaining("INVALID_RESPONSE")
          .hasNoCause();
      assertThat(output.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains("endpoint=deepseek", "model=test-model", "reasoningReplay=NONE", reason)
                .doesNotContain("PRIVATE", "fixture-credential");
            assertThat(event.getThrowableProxy()).isNull();
          });
    } finally {
      logger.detachAppender(output);
      output.stop();
    }
  }
}
