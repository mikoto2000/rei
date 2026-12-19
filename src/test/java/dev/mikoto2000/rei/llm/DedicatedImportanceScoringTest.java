package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.modeloptions.ModelOptions;
import dev.mikoto2000.rei.modeloptions.ResponsesConfigurationException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

class DedicatedImportanceScoringTest {
  private static final String FEATURE = "context-summary-fixture";
  private static final String MODEL = "dedicated-model";
  private static final String KEY = "dedicated-fixture-key";
  private static final String RESPONSE =
      """
      {"id":"fixture","object":"response","created_at":0,"status":"completed","model":"dedicated-model","output":[{"type":"message","id":"final","role":"assistant","status":"completed","content":[{"type":"output_text","text":"[]","annotations":[]}]}],"usage":{"input_tokens":3,"output_tokens":2,"total_tokens":5,"input_tokens_details":{"cached_tokens":0},"output_tokens_details":{"reasoning_tokens":0}}}
      """;

  private record Request(String url, String authorization, JsonNode body) {}

  @ParameterizedTest
  @CsvSource({"unknown,supported", "supported,unknown", "supported,unsupported"})
  void canonicalEndpointStillRequiresBothResponsesDeclarations(
      String serverSupport, String modelSupport) {
    var settings =
        ResponsesProductionGateTest.properties(
            FEATURE,
            Map.of(
                "api", "CHAT_COMPLETIONS",
                "api-key", KEY,
                "model", MODEL,
                "server-capabilities.responses", serverSupport,
                "model-capabilities.responses", modelSupport,
                "model-capabilities.reasoning-none", "supported"));
    var provider = new LlmModelProvider(mock(ChatModel.class), settings);
    assertThat(provider.scoringRequest(FEATURE, null).options())
        .isInstanceOf(OpenAiChatOptions.class);
  }

  @ParameterizedTest
  @CsvSource({
    "server-capabilities.responses,unsupported",
    "model-capabilities.responses,unknown",
    "base-url,https://responses.invalid/v1",
    "base-url,''",
    "model,''",
    "api-key,dummy-key",
    "authentication,none",
    "fallback-to-default,true"
  })
  void explicitlyConfiguredResponsesMustPassTheScoringGate(String field, String value) {
    var changes =
        new java.util.HashMap<>(
            Map.of(
                "api", "RESPONSES",
                "api-key", KEY,
                "model", MODEL,
                "server-capabilities.responses", "supported",
                "model-capabilities.responses", "supported"));
    changes.put(field, value);
    var settings = ResponsesProductionGateTest.properties(FEATURE, changes);
    var provider =
        LlmModelProvider.forResponsesProductionTransport(
            mock(ChatModel.class),
            settings,
            List.of(http ->
                http.interceptor(chain -> {
                  throw new AssertionError("An ineligible scoring route must not send a request");
                })));
    assertThatThrownBy(() -> provider.scoringRequest(FEATURE, null))
        .isInstanceOf(ResponsesConfigurationException.class)
        .hasMessageContaining("summary-model-feature")
        .hasMessageContaining("responses（supported）")
        .hasMessageNotContaining(KEY);
  }

  @org.junit.jupiter.api.Test
  void ordinaryPlannerPermissionCannotBypassTheDedicatedScoringGate() {
    var feature = LlmFeature.OUTPUT_LIMIT_PLANNER;
    var settings =
        ResponsesProductionGateTest.properties(
            feature,
            Map.of(
                "server-capabilities.responses", "supported",
                "model-capabilities.responses", "unknown"));
    var provider = new LlmModelProvider(mock(ChatModel.class), settings);
    assertThat(provider.requestOptions(feature, null, false))
        .isInstanceOf(OpenAiResponsesChatOptions.class);
    assertThatThrownBy(() -> provider.scoringRequest(feature, null))
        .isInstanceOf(ResponsesConfigurationException.class);
  }

  @ParameterizedTest
  @CsvSource({
    "CHAT_COMPLETIONS,supported,200,false",
    "CHAT_COMPLETIONS,unsupported,200,false",
    "CHAT_COMPLETIONS,unknown,200,false",
    "CHAT_COMPLETIONS,supported,503,false",
    "CHAT_COMPLETIONS,supported,200,true",
    "RESPONSES,supported,200,false",
    "RESPONSES,unsupported,200,false",
    "RESPONSES,unknown,200,false",
    "RESPONSES,supported,503,false"
  })
  void selectsResponsesForTheDedicatedConfigurationBeforeSending(
      LlmApiType api, String reasoning, int status, boolean modelOnly) throws Exception {
    var changes =
        new java.util.HashMap<>(
            Map.of(
                "api",
                api.name(),
                "api-key",
                KEY,
                "model",
                MODEL,
                "server-capabilities.responses",
                "supported",
                "model-capabilities.responses",
                "supported",
                "model-capabilities.reasoning-none",
                reasoning));
    if (modelOnly) {
      changes.put("base-url", "");
      changes.put("api-key", "unused-feature-fixture-key");
    }
    var settings = ResponsesProductionGateTest.properties(FEATURE, changes);
    var ordinary = settings.feature(FEATURE);
    ordinary.setApi(LlmApiType.RESPONSES);
    ordinary.setBaseUrl("https://api.openai.com");
    ordinary.setApiKey(KEY);
    settings.setFeature(LlmFeature.CHAT, ordinary);
    var wire = new CopyOnWriteArrayList<Request>();
    var json = new ObjectMapper();
    var fallback = mock(ChatModel.class);
    ChatModel defaults =
        modelOnly
            ? OpenAiChatModel.builder()
                .options(
                    OpenAiChatOptions.builder()
                        .baseUrl("https://api.openai.com/v1")
                        .apiKey(KEY)
                        .model("default-model")
                        .build())
                .build()
            : fallback;
    var provider =
        LlmModelProvider.forResponsesProductionTransport(
            defaults,
            settings,
            List.of(http ->
                http.interceptor(chain -> {
                  var bytes = new okio.Buffer();
                  chain.request().body().writeTo(bytes);
                  var body = json.readTree(bytes.readByteArray());
                  wire.add(
                      new Request(
                          chain.request().url().toString(),
                          chain.request().header("Authorization"),
                          body));
                  boolean stream = body.path("stream").asBoolean();
                  String response =
                      status != 200
                          ? "{\"error\":{\"message\":\"fixture\"}}"
                          : stream
                              ? "event: response.completed\ndata: {\"type\":\"response.completed\",\"sequence_number\":1,\"response\":"
                                  + RESPONSE.strip()
                                  + "}\n\n"
                              : RESPONSE;
                  return new okhttp3.Response.Builder()
                      .request(chain.request())
                      .protocol(okhttp3.Protocol.HTTP_1_1)
                      .code(status)
                      .message("owned fixture")
                      .body(
                          okhttp3.ResponseBody.create(
                              response,
                              okhttp3.MediaType.get(
                                  stream && status == 200
                                      ? "text/event-stream"
                                      : "application/json")))
                      .build();
                })));
    var parent =
        OpenAiChatOptions.builder().model("parent-model").apiKey("parent-fixture-key").build();
    var scoring = provider.scoringRequest(FEATURE, parent);
    // Check the route before dispatch so a regression cannot reach the external fixture hostname.
    assertThat(scoring.options()).isInstanceOf(OpenAiResponsesChatOptions.class);
    if (api == LlmApiType.RESPONSES)
      assertThatThrownBy(() -> provider.chatModel(FEATURE))
          .isInstanceOf(ResponsesConfigurationException.class);
    else
      assertThat(provider.requestOptions(FEATURE, null, false))
          .isInstanceOf(OpenAiChatOptions.class);
    assertThat(wire).isEmpty();
    assertThatThrownBy(() -> scoring.model().call(new Prompt("without scoring authority")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            scoring
                .model()
                .call(
                    new Prompt(
                        List.of(
                            new org.springframework.ai.chat.messages.AssistantMessage(
                                "native history")),
                        ModelOptions.singleRequest(scoring.options()))))
        .isInstanceOf(IllegalArgumentException.class);
    var prompt = new Prompt("score", ModelOptions.singleRequest(scoring.options()));
    if (status == 200)
      assertThat(scoring.model().stream(prompt).collectList().block(Duration.ofSeconds(10)))
          .isNotEmpty();
    else
      assertThatThrownBy(() -> scoring.model().stream(prompt).blockLast(Duration.ofSeconds(10)))
          .isInstanceOf(RuntimeException.class);
    assertThat(wire).hasSize(1);
    var request = wire.getFirst();
    assertThat(request.url()).isEqualTo("https://api.openai.com/v1/responses");
    assertThat(request.authorization()).isEqualTo("Bearer " + KEY);
    var body = request.body();
    assertThat(body.path("model").asText()).isEqualTo(MODEL);
    assertThat(body.at("/reasoning/effort").asText())
        .isEqualTo(reasoning.equals("supported") ? "none" : "low");
    assertThat(body.path("tools").isEmpty()).isTrue();
    assertThat(body.path("stream").asBoolean()).isTrue();
    assertThat(body.hasNonNull("previous_response_id") || body.hasNonNull("conversation"))
        .isFalse();
    verify(fallback, never()).call(any(Prompt.class));
    verify(fallback, never()).stream(any(Prompt.class));
    System.out.printf(
        "dedicated scoring configuredApi=%s status=%d modelOnly=%b sends=%d url=%s body=%s%n",
        api, status, modelOnly, wire.size(), request.url(), body);
    if (status == 200) {
      provider
          .chatModel(LlmFeature.CHAT)
          .call(
              new Prompt(
                  "ordinary conversation",
                  ModelOptions.singleRequest(
                      provider.requestOptions(LlmFeature.CHAT, null, false))));
      assertThat(wire).hasSize(2);
      var normal = wire.getLast();
      assertThat(normal.url()).isEqualTo(request.url());
      assertThat(normal.authorization()).isEqualTo(request.authorization());
      assertThat(normal.body().path("model").asText()).isEqualTo(MODEL);
      assertThat(normal.body().at("/reasoning/effort").asText()).isEqualTo("low");
      System.out.printf("ordinary conversation url=%s body=%s%n", normal.url(), normal.body());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "unsupported,supported,200,false",
    "supported,unknown,200,false",
    "supported,supported,200,false",
    "supported,supported,503,true"
  })
  void ineligibleRouteKeepsTheSameCustomChatCompletionsEndpoint(
      String serverSupport, String modelSupport, int status, boolean fallbackEnabled)
      throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var wire = new java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>();
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            wire.add(
                Map.of(
                    "path", exchange.getRequestURI().getPath(),
                    "authorization", exchange.getRequestHeaders().getFirst("Authorization"),
                    "body",
                        new String(
                            exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            byte[] body =
                (status == 200
                        ? "{\"id\":\"fixture\",\"object\":\"chat.completion\",\"created\":0,\"model\":\"dedicated-model\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"[]\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2,\"total_tokens\":5}}"
                        : "{\"error\":{\"message\":\"fixture\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
          }
        });
    server.start();
    try {
      var settings =
          ResponsesProductionGateTest.properties(
              FEATURE,
              Map.of(
                  "api",
                  "CHAT_COMPLETIONS",
                  "base-url",
                  "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                  "api-key",
                  KEY,
                  "model",
                  MODEL,
                  "server-capabilities.responses",
                  serverSupport,
                  "model-capabilities.responses",
                  modelSupport,
                  "model-capabilities.reasoning-none",
                  "supported",
                  "fallback-to-default",
                  Boolean.toString(fallbackEnabled)));
      var fallback = mock(ChatModel.class);
      var provider = new LlmModelProvider(fallback, settings);
      var scoring = provider.scoringRequest(FEATURE, null);
      assertThat(scoring.options()).isInstanceOf(OpenAiChatOptions.class);
      var prompt = new Prompt("score", ModelOptions.singleRequest(scoring.options()));
      if (status == 200) scoring.model().call(prompt);
      else
        assertThatThrownBy(() -> scoring.model().call(prompt)).isInstanceOf(RuntimeException.class);
      assertThat(wire).hasSize(1);
      assertThat(wire.getFirst())
          .containsEntry("path", "/v1/chat/completions")
          .containsEntry("authorization", "Bearer " + KEY);
      var body = new ObjectMapper().readTree(wire.getFirst().get("body"));
      assertThat(body.path("model").asText()).isEqualTo(MODEL);
      assertThat(body.path("reasoning_effort").asText()).isNotEqualTo("none");
      verify(fallback, never()).call(any(Prompt.class));
      verify(fallback, never()).stream(any(Prompt.class));
      System.out.printf(
          "dedicated scoring %s server=%s modelSupport=%s status=%d model=%s sends=%d%n",
          wire.getFirst().get("path"), serverSupport, modelSupport, status, MODEL, wire.size());
    } finally {
      server.stop(0);
    }
  }
}
