package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;

class PinnedChatModelsTest {
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"reasoning_effort", "response_format"})
  void confirmedGenerationFieldsUseTheirTypedChatWireShape(String field) throws Exception {
    try (var fixture = new Fixture();
        var models =
            new PinnedChatModels(
                pin -> {
                  throw new AssertionError("No-auth generation read a credential");
                },
                pin -> {},
                null,
                2)) {
      var base = fixture.pin("generation", "fixture-model", LlmAuthentication.NONE);
      var generation = new java.util.HashMap<>(base.generation());
      generation.put(
          field, field.equals("reasoning_effort") ? "low" : Map.of("type", "json_object"));
      var connection =
          new RunLlmConnection(
              base.profileId(),
              true,
              base.provider(),
              base.authentication(),
              null,
              null,
              base.endpoint(),
              Map.of(
                  field.equals("reasoning_effort")
                      ? LlmEndpointCapabilities.Capability.REASONING_EFFORT
                      : LlmEndpointCapabilities.Capability.STRUCTURED_OUTPUT,
                  LlmEndpointCapabilities.Support.SUPPORTED),
              generation);
      models
          .model(connection)
          .call(new Prompt("Return JSON fixture", RunNativeOptions.options(connection)));
      assertThat(fixture.bodies).hasSize(1);
      assertThat(fixture.headers).containsExactly("<none>");
      var sent = fixture.bodies.getFirst().path(field);
      assertThat(field.equals("reasoning_effort") ? sent.asText() : sent.path("type").asText())
          .isEqualTo(field.equals("reasoning_effort") ? "low" : "json_object");
    }
  }

  @Test
  void inferenceAndDiscoveryUseTheConstrainedDnsAndDoNotFollowRedirects() throws Exception {
    try (var fixture = new Fixture();
        var destination = new Fixture()) {
      var blocked = new AtomicBoolean();
      var redirects = new java.util.concurrent.atomic.AtomicInteger();
      fixture.server.createContext(
          "/v1/models",
          exchange -> {
            redirects.incrementAndGet();
            exchange
                .getResponseHeaders()
                .set(
                    "Location",
                    "http://127.0.0.1:"
                        + destination.server.getAddress().getPort()
                        + "/v1/chat/completions");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
          });
      var dns =
          LocalDelegationNetwork.restrictedDns(host -> {
            assertThat(host).isEqualTo("fixture.local");
            return List.of(
                java.net.InetAddress.ofLiteral(blocked.get() ? "203.0.113.7" : "127.0.0.1"));
          });
      try (var models =
          new PinnedChatModels(pin -> null, pin -> {}, null, 2, (pin, model) -> model, dns)) {
        var pin = fixture.pin("local", "fixture-model", LlmAuthentication.NONE, "fixture.local");
        infer(models.model(pin), pin);
        assertThat(fixture.bodies).hasSize(1);
        assertThatThrownBy(() -> models.models(pin)).hasMessageContaining("302");
        assertThat(redirects).hasValue(1);
        assertThat(destination.bodies).isEmpty();
      }
      blocked.set(true);
      try (var models =
          new PinnedChatModels(pin -> null, pin -> {}, null, 2, (pin, model) -> model, dns)) {
        var pin = fixture.pin("local", "fixture-model", LlmAuthentication.NONE, "fixture.local");
        assertThatThrownBy(() -> models.models(pin)).hasMessageContaining("LOCAL_ENDPOINT_DENIED");
        assertThatThrownBy(() -> infer(models.model(pin), pin))
            .isInstanceOf(RuntimeException.class);
        assertThat(fixture.bodies).hasSize(1);
        assertThat(redirects).hasValue(1);
      }
    }
  }

  @Test
  void localTransportBypassesTheSystemProxy() throws Exception {
    var previous = java.net.ProxySelector.getDefault();
    var selected = new java.util.concurrent.atomic.AtomicInteger();
    java.net.ProxySelector.setDefault(
        new java.net.ProxySelector() {
          @Override
          public List<java.net.Proxy> select(java.net.URI uri) {
            if (!"fixture.local".equals(uri.getHost()))
              return previous == null ? List.of(java.net.Proxy.NO_PROXY) : previous.select(uri);
            selected.incrementAndGet();
            return List.of(
                new java.net.Proxy(
                    java.net.Proxy.Type.HTTP, new java.net.InetSocketAddress("127.0.0.1", 1)));
          }

          @Override
          public void connectFailed(
              java.net.URI uri, java.net.SocketAddress address, java.io.IOException failure) {
            if (previous != null) previous.connectFailed(uri, address, failure);
          }
        });
    try (var fixture = new Fixture();
        var models =
            new PinnedChatModels(
                pin -> null,
                pin -> {},
                null,
                2,
                (pin, model) -> model,
                LocalDelegationNetwork.restrictedDns(
                    host -> List.of(java.net.InetAddress.ofLiteral("127.0.0.1"))))) {
      var pin = fixture.pin("local", "fixture-model", LlmAuthentication.NONE, "fixture.local");
      infer(models.model(pin), pin);
      assertThat(fixture.bodies).hasSize(1);
      assertThat(selected).hasValue(0);
    } finally {
      java.net.ProxySelector.setDefault(previous);
    }
  }

  @Test
  void cachedModelsKeepTheirOwnReceiverAndReadTheFreshKey() throws Exception {
    try (var first = new Fixture();
        var second = new Fixture()) {
      var key = new AtomicReference<>("PRIVATE_FIRST");
      try (var models = new PinnedChatModels(pin -> key.get(), pin -> {}, null, 2)) {
        var a = first.pin("first", "model-a", LlmAuthentication.API_KEY);
        var b = second.pin("second", "model-b", LlmAuthentication.NONE);
        var aModel = models.model(a);
        assertThat(models.model(a)).isSameAs(aModel);
        infer(aModel, a);
        infer(models.model(b), b);
        key.set("PRIVATE_REFRESHED");
        infer(aModel, a);
        assertThat(first.headers)
            .containsExactly("Bearer PRIVATE_FIRST", "Bearer PRIVATE_REFRESHED");
        assertThat(second.headers).containsExactly("<none>");
        assertThat(first.bodies)
            .allSatisfy(body -> {
              assertThat(body.path("model").asText()).isEqualTo("model-a");
              assertThat(body.path("max_tokens").asInt()).isEqualTo(60);
            });
        assertThat(second.bodies.getFirst().path("model").asText()).isEqualTo("model-b");
      }
    }
  }

  @Test
  void evictionDoesNotCloseTheTransportOfAnAlreadyDispatchedModel() throws Exception {
    try (var fixture = new Fixture();
        var models = new PinnedChatModels(pin -> null, pin -> {}, null, 1)) {
      var first = fixture.pin("first", "model-a", LlmAuthentication.NONE);
      var held = models.model(first);
      infer(
          models.model(fixture.pin("second", "model-b", LlmAuthentication.NONE)),
          fixture.pin("second", "model-b", LlmAuthentication.NONE));
      assertThat(models.model(first)).isNotSameAs(held);
      infer(held, first);
      assertThat(fixture.bodies).hasSize(2);
    }
  }

  @Test
  void cachedNoAuthModelsStillCheckTheBindingBeforeHttp() throws Exception {
    var valid = new AtomicBoolean(true);
    try (var fixture = new Fixture();
        var models =
            new PinnedChatModels(
                pin -> {
                  throw new AssertionError("No-auth read a credential");
                },
                pin -> {
                  if (!valid.get()) throw new IllegalStateException("Binding removed");
                },
                null,
                2)) {
      var pin = fixture.pin("first", "model-a", LlmAuthentication.NONE);
      var model = models.model(pin);
      valid.set(false);
      assertThatThrownBy(() -> infer(model, pin)).isInstanceOf(RuntimeException.class);
      assertThat(fixture.bodies).isEmpty();
    }
  }

  @Test
  void closedOwnerDoesNotCreateAnotherModel() throws Exception {
    try (var fixture = new Fixture()) {
      var models = new PinnedChatModels(pin -> null, pin -> {}, null, 1);
      models.close();
      assertThatThrownBy(() -> models.model(fixture.pin("first", "model", LlmAuthentication.NONE)))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void legacyResponsesUseTheSameCacheWithoutReadingCredentialsAtConstruction() {
    try (var models =
        new PinnedChatModels(
            pin -> {
              throw new AssertionError("Early credential read");
            },
            pin -> {},
            null,
            2)) {
      var pin = legacyResponses(false);
      var model = models.model(pin);
      assertThat(models.model(pin)).isSameAs(model);
      assertThat(model).isInstanceOf(ResponsesAdapter.class);
      var options =
          (org.springframework.ai.openai.responses.OpenAiResponsesChatOptions) model.getOptions();
      assertThat(options.getModel()).isEqualTo("fixture-model");
      assertThat(options.getBaseUrl()).isNull();
      assertThat(options.getApiKey()).isNull();
      assertThat(options.getMaxRetries()).isZero();
    }
  }

  @Test
  void aNamedProfileCannotBorrowTheLegacyResponsesProductionAcceptance() {
    try (var models =
        new PinnedChatModels(
            pin -> {
              throw new AssertionError("Early credential read");
            },
            pin -> {},
            null,
            2)) {
      assertThatThrownBy(() -> models.model(legacyResponses(true)))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  private RunLlmConnection legacyResponses(boolean named) {
    return new RunLlmConnection(
        "default",
        named,
        LlmProvider.OPENAI_COMPATIBLE,
        LlmAuthentication.API_KEY,
        null,
        null,
        new ResolvedLlmEndpoint(
            LlmFeature.CHAT,
            1,
            LlmApiType.RESPONSES,
            "https://api.openai.com/v1",
            "feature:" + LlmFeature.CHAT,
            "fixture-model",
            new LlmCapabilities(
                ReasoningReplayMode.ENCRYPTED,
                36,
                Set.of(LlmCapabilities.Setting.REASONING_EFFORT)),
            2048,
            null,
            Duration.ofSeconds(120)),
        Map.of(),
        Map.of("max_output_tokens", 2048, "reasoning_effort", "low", "service_tier", "default"));
  }

  private void infer(ChatModel model, RunLlmConnection pin) {
    assertThat(
            model
                .call(
                    new Prompt(List.of(new UserMessage("fixture")), RunNativeOptions.options(pin)))
                .getResult()
                .getOutput()
                .getText())
        .isEqualTo("fixture-answer");
  }

  static final class Fixture implements AutoCloseable {
    final com.sun.net.httpserver.HttpServer server;
    final List<String> headers = new CopyOnWriteArrayList<>();
    final List<JsonNode> bodies = new CopyOnWriteArrayList<>();

    Fixture() throws Exception {
      server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/v1/chat/completions",
          exchange -> {
            headers.add(
                java.util.Objects.toString(
                    exchange.getRequestHeaders().getFirst("Authorization"), "<none>"));
            var request = new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes());
            bodies.add(request);
            boolean streaming = request.path("stream").asBoolean();
            var body =
                (streaming
                        ? "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"fixture\","
                            + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"fixture-answer\"},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2,\"total_tokens\":5}}\n\ndata: [DONE]\n\n"
                        : "{\"id\":\"fixture\",\"object\":\"chat.completion\",\"created\":0,\"model\":\"fixture\","
                            + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"fixture-answer\"},\"finish_reason\":\"stop\"}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange
                .getResponseHeaders()
                .set("Content-Type", streaming ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
              output.write(body);
            } finally {
              exchange.close();
            }
          });
      server.start();
    }

    RunLlmConnection pin(String profile, String model, LlmAuthentication auth) {
      return pin(profile, model, auth, "127.0.0.1");
    }

    RunLlmConnection pin(String profile, String model, LlmAuthentication auth, String host) {
      return new RunLlmConnection(
          profile,
          true,
          LlmProvider.OPENAI_COMPATIBLE,
          auth,
          null,
          null,
          new ResolvedLlmEndpoint(
              profile,
              1,
              LlmApiType.CHAT_COMPLETIONS,
              "http://" + host + ":" + server.getAddress().getPort() + "/v1",
              profile,
              model,
              new LlmCapabilities(ReasoningReplayMode.NONE, 36, Set.of()),
              60,
              null,
              Duration.ofSeconds(5)),
          Map.of(),
          Map.of("max_tokens", 60));
    }

    public void close() {
      server.stop(0);
    }
  }
}
