package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.modeloptions.ModelOptions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

class ImportanceScoringRequestTest {
  @ParameterizedTest
  @ValueSource(strings = {"supported", "unsupported", "unknown"})
  void noneIsSentOnlyByBoundScoringPlanAndConversationRemainsLow(String support) throws Exception {
    var requests = new CopyOnWriteArrayList<JsonNode>();
    var overlap = new java.util.concurrent.CountDownLatch(2);
    var json = new ObjectMapper();
    var properties =
        ResponsesProductionGateTest.properties(
            LlmFeature.CHAT,
            Map.of(
                "model",
                "gpt-6.2-sol",
                "max-output-tokens",
                "2048",
                "model-capabilities.reasoning-none",
                support));
    var provider =
        LlmModelProvider.forResponsesProductionTransport(
            org.mockito.Mockito.mock(ChatModel.class),
            properties,
            List.of(http ->
                http.interceptor(chain -> {
                  var bytes = new okio.Buffer();
                  chain.request().body().writeTo(bytes);
                  requests.add(json.readTree(bytes.readByteArray()));
                  overlap.countDown();
                  try {
                    if (!overlap.await(10, java.util.concurrent.TimeUnit.SECONDS))
                      throw new java.io.IOException("requests did not overlap");
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(interrupted);
                  }
                  String body =
                      "{\"id\":\"fixture\",\"object\":\"response\",\"created_at\":0,\"status\":\"completed\",\"model\":\"gpt-6.2-sol\",\"output\":[{\"type\":\"message\",\"id\":\"final\",\"role\":\"assistant\",\"status\":\"completed\",\"content\":[{\"type\":\"output_text\",\"text\":\"[]\",\"annotations\":[]}]}],\"usage\":{\"input_tokens\":3,\"output_tokens\":2,\"total_tokens\":5,\"input_tokens_details\":{\"cached_tokens\":0},\"output_tokens_details\":{\"reasoning_tokens\":0}}}";
                  return new okhttp3.Response.Builder()
                      .request(chain.request())
                      .protocol(okhttp3.Protocol.HTTP_1_1)
                      .code(200)
                      .message("owned fixture")
                      .body(
                          okhttp3.ResponseBody.create(
                              body, okhttp3.MediaType.get("application/json")))
                      .build();
                })));
    var normal = (OpenAiResponsesChatOptions) provider.requestOptions(LlmFeature.CHAT, null, false);
    var plan = provider.scoringRequest(LlmFeature.CHAT, null);
    var scoring =
        ModelOptions.singleRequest(
            plan.options(), Map.of("rei.modelCallPurpose", "context-importance"));
    try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var scoringCall =
          executor.submit(() ->
              plan.model().call(new Prompt(List.of(new UserMessage("score candidates")), scoring)));
      var normalCall =
          executor.submit(() ->
              provider
                  .chatModel(LlmFeature.CHAT)
                  .call(
                      new Prompt(
                          List.of(new UserMessage("ordinary")),
                          ModelOptions.singleRequest(normal))));
      scoringCall.get(15, java.util.concurrent.TimeUnit.SECONDS);
      normalCall.get(15, java.util.concurrent.TimeUnit.SECONDS);
    }
    requests.sort(
        java.util.Comparator.comparing(
            request -> !request.toString().contains("score candidates")));
    assertThat(requests).hasSize(2);
    assertThat(requests.getFirst().at("/reasoning/effort").asText())
        .isEqualTo(support.equals("supported") ? "none" : "low");
    assertThat(requests.getLast().at("/reasoning/effort").asText()).isEqualTo("low");
    assertThat(normal.getReasoningEffort()).isEqualTo("low");
    var forged = normal.mutate().reasoningEffort("none").build();
    assertThatThrownBy(() ->
            provider
                .chatModel(LlmFeature.CHAT)
                .call(
                    new Prompt(
                        List.of(new UserMessage("fake")),
                        ModelOptions.singleRequest(
                            forged, Map.of("rei.modelCallPurpose", "context-importance")))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(requests).hasSize(2);
  }
}
