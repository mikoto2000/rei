package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.LlmRequestFailedPayload;
import dev.mikoto2000.rei.event.LlmRequestStartedPayload;
import dev.mikoto2000.rei.event.LlmResponseCompletedPayload;
import dev.mikoto2000.rei.event.ProfileEventLogStore;
import dev.mikoto2000.rei.modeloptions.LlmModelName;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;

/** Requested model settings and provider-observed identities must remain distinct. */
class AgentEventChatModelIdentityTest {
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void requestOverrideAndProviderModelAreRecordedWithoutUsage(boolean streaming) {
    var delegate = mock(ChatModel.class);
    when(delegate.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("delegate-default").build());
    var prompt = new Prompt("request", OpenAiChatOptions.builder().model("override-model").build());
    var response = response("provider-resolved-model");
    respond(delegate, prompt, response);
    var fixture = fixture(delegate);

    assertThat(invoke(fixture, prompt, streaming)).isSameAs(response);

    assertThat(started(fixture).requestedModel()).isEqualTo("override-model");
    assertThat(completed(fixture).model()).isEqualTo("provider-resolved-model");
    assertThat(completed(fixture).promptTokens()).isNull();
    assertThat(completed(fixture).completionTokens()).isNull();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void configuredDefaultIsRequestedButDoesNotInventAnObservedModel(boolean streaming) {
    var delegate = mock(ChatModel.class);
    when(delegate.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("delegate-default").build());
    var prompt = new Prompt("request");
    respond(delegate, prompt, response(null));
    var fixture = fixture(delegate);

    invoke(fixture, prompt, streaming);

    assertThat(started(fixture).requestedModel()).isEqualTo("delegate-default");
    assertThat(completed(fixture).model()).isEqualTo(LlmModelName.UNKNOWN);
  }

  @Test
  @org.junit.jupiter.api.Tag("integration")
  void historicalProfileKeepsTheRecordedDefaultAfterAConfigurationChange(@TempDir Path dir) {
    var delegate = mock(ChatModel.class);
    when(delegate.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("previous-default").build());
    var prompt = new Prompt("request");
    respond(delegate, prompt, response("provider-model"));
    var fixture = fixture(delegate);
    var store =
        new ProfileEventLogStore(
            dir.resolve("activity.jsonl"), new ObjectMapper().registerModule(new JavaTimeModule()));

    invoke(fixture, prompt, false);
    fixture.events().forEach(store::append);
    var before = store.summarize().durationsByModel();
    assertThat(before).containsOnlyKeys("previous-default");

    when(delegate.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("new-default").build());
    fixture.events().clear();
    invoke(fixture, prompt, false);
    assertThat(started(fixture).requestedModel()).isEqualTo("new-default");

    var after = store.summarize().durationsByModel();
    assertThat(after).containsOnlyKeys("previous-default");
    assertThat(after.get("previous-default").count()).isEqualTo(1);
    assertThat(after.get("previous-default").totalMillis())
        .isEqualTo(before.get("previous-default").totalMillis());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void invalidExplicitModelIsUnknownInsteadOfTheConfiguredDefault(boolean streaming) {
    var delegate = mock(ChatModel.class);
    when(delegate.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("delegate-default").build());
    var prompt =
        new Prompt("request", OpenAiChatOptions.builder().model("invalid explicit model").build());
    var response = response("provider-model");
    respond(delegate, prompt, response);
    var fixture = fixture(delegate);

    assertThat(invoke(fixture, prompt, streaming)).isSameAs(response);

    assertThat(started(fixture).requestedModel()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(completed(fixture).model()).isEqualTo("provider-model");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void unreadableExplicitModelIsUnknownInsteadOfTheConfiguredDefault(boolean streaming) {
    var delegate = mock(ChatModel.class);
    when(delegate.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("delegate-default").build());
    var explicit = mock(ChatOptions.class);
    when(explicit.getModel()).thenThrow(new IllegalStateException("metadata unavailable"));
    var prompt = new Prompt("request", explicit);
    var response = response("provider-model");
    respond(delegate, prompt, response);
    var fixture = fixture(delegate);

    assertThat(invoke(fixture, prompt, streaming)).isSameAs(response);

    assertThat(started(fixture).requestedModel()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(completed(fixture).model()).isEqualTo("provider-model");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void missingRequestAndProviderModelsStayUnknown(boolean streaming) {
    var delegate = mock(ChatModel.class);
    var prompt = new Prompt("request");
    respond(delegate, prompt, response(null));
    var fixture = fixture(delegate);

    invoke(fixture, prompt, streaming);

    assertThat(started(fixture).requestedModel()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(completed(fixture).model()).isEqualTo(LlmModelName.UNKNOWN);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void unavailableDefaultModelObservationDoesNotBreakInference(boolean streaming) {
    var delegate = mock(ChatModel.class);
    when(delegate.getOptions()).thenThrow(new IllegalStateException("metadata unavailable"));
    var prompt = new Prompt("request");
    var response = response("provider-model");
    respond(delegate, prompt, response);
    var fixture = fixture(delegate);

    assertThat(invoke(fixture, prompt, streaming)).isSameAs(response);

    assertThat(started(fixture).requestedModel()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(completed(fixture).model()).isEqualTo("provider-model");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void unavailableResponseModelObservationDoesNotBreakInference(boolean streaming) {
    var delegate = mock(ChatModel.class);
    var prompt =
        new Prompt("request", OpenAiChatOptions.builder().model("requested-model").build());
    var metadata = mock(ChatResponseMetadata.class);
    when(metadata.getModel()).thenThrow(new IllegalStateException("metadata unavailable"));
    var response = mock(ChatResponse.class);
    when(response.getMetadata()).thenReturn(metadata);
    respond(delegate, prompt, response);
    var fixture = fixture(delegate);

    assertThat(invoke(fixture, prompt, streaming)).isSameAs(response);

    assertThat(started(fixture).requestedModel()).isEqualTo("requested-model");
    assertThat(completed(fixture).model()).isEqualTo(LlmModelName.UNKNOWN);
  }

  @Test
  void laterChunksWithoutAModelDoNotEraseTheObservedModel() {
    var delegate = mock(ChatModel.class);
    var prompt = new Prompt("request");
    when(delegate.stream(prompt))
        .thenReturn(Flux.just(response("provider-model"), response(null), response("")));
    var fixture = fixture(delegate);

    invoke(fixture, prompt, true);

    assertThat(completed(fixture).model()).isEqualTo("provider-model");
  }

  @Test
  void repeatedSubscriptionsDoNotShareObservedModelIdentity() {
    var delegate = mock(ChatModel.class);
    var prompt = new Prompt("request");
    when(delegate.stream(prompt))
        .thenReturn(Flux.just(response("first-provider-model")))
        .thenReturn(Flux.just(response(null)));
    var fixture = fixture(delegate);
    var stream = fixture.model().stream(prompt);

    stream.blockLast(Duration.ofSeconds(5));
    var first = completed(fixture);
    stream.blockLast(Duration.ofSeconds(5));
    var second = completed(fixture);

    assertThat(first.model()).isEqualTo("first-provider-model");
    assertThat(second.model()).isEqualTo(LlmModelName.UNKNOWN);
    assertThat(second.requestId()).isNotEqualTo(first.requestId());
  }

  @Test
  void failureAfterAResponseKeepsItsObservedModel() {
    var delegate = mock(ChatModel.class);
    var prompt =
        new Prompt("request", OpenAiChatOptions.builder().model("requested-model").build());
    var failure = new IllegalStateException("connection interrupted");
    when(delegate.stream(prompt))
        .thenReturn(Flux.concat(Flux.just(response("provider-model")), Flux.error(failure)));
    var fixture = fixture(delegate);

    assertThatThrownBy(() -> invoke(fixture, prompt, true)).isSameAs(failure);

    assertThat(started(fixture).requestedModel()).isEqualTo("requested-model");
    assertThat(failed(fixture).model()).isEqualTo("provider-model");
    assertThat(fixture.events().stream().map(AgentEvent::payload))
        .noneMatch(LlmResponseCompletedPayload.class::isInstance);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void failureBeforeAnyResponseDoesNotReportTheRequestedModelAsActual(boolean streaming) {
    var delegate = mock(ChatModel.class);
    var prompt =
        new Prompt("request", OpenAiChatOptions.builder().model("requested-model").build());
    var failure = new IllegalStateException("connection unavailable");
    when(delegate.call(prompt)).thenThrow(failure);
    when(delegate.stream(prompt)).thenReturn(Flux.error(failure));
    var fixture = fixture(delegate);

    assertThatThrownBy(() -> invoke(fixture, prompt, streaming)).isSameAs(failure);

    assertThat(started(fixture).requestedModel()).isEqualTo("requested-model");
    assertThat(failed(fixture).model()).isEqualTo(LlmModelName.UNKNOWN);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void fallbackResponseIdentifiesTheActualProviderInsteadOfThePrimary(boolean streaming) {
    var primary = mock(ChatModel.class);
    var fallback = mock(ChatModel.class);
    when(primary.getOptions())
        .thenReturn(OpenAiChatOptions.builder().model("primary-model").build());
    var prompt = new Prompt("request");
    when(primary.call(prompt)).thenThrow(new IllegalStateException("primary unavailable"));
    when(primary.stream(prompt))
        .thenReturn(Flux.error(new IllegalStateException("primary unavailable")));
    var response = response("fallback-provider-model");
    respond(fallback, prompt, response);
    var fixture =
        fixture(new FallbackChatModel(LlmFeature.MEMORY, primary, fallback, "primary-model"));

    assertThat(invoke(fixture, prompt, streaming)).isSameAs(response);

    assertThat(started(fixture).requestedModel()).isEqualTo("primary-model");
    assertThat(completed(fixture).model()).isEqualTo("fallback-provider-model");
  }

  private static ChatResponse response(String model) {
    var metadata = ChatResponseMetadata.builder();
    if (model != null) metadata.model(model);
    return ChatResponse.builder().metadata(metadata.build()).generations(List.of()).build();
  }

  private static void respond(ChatModel delegate, Prompt prompt, ChatResponse response) {
    when(delegate.call(prompt)).thenReturn(response);
    when(delegate.stream(prompt)).thenReturn(Flux.just(response));
  }

  private static Fixture fixture(ChatModel delegate) {
    var events = new ArrayList<AgentEvent>();
    var bus = new InMemoryAgentEventBus();
    bus.subscribe(events::add);
    return new Fixture(
        new AgentEventChatModel(
            LlmFeature.CHAT, delegate, new AgentEventFactory(Clock.systemUTC()), bus),
        events);
  }

  private static ChatResponse invoke(Fixture fixture, Prompt prompt, boolean streaming) {
    return streaming
        ? fixture.model().stream(prompt).blockLast(Duration.ofSeconds(5))
        : fixture.model().call(prompt);
  }

  private static LlmRequestStartedPayload started(Fixture fixture) {
    return fixture.events().stream()
        .map(AgentEvent::payload)
        .filter(LlmRequestStartedPayload.class::isInstance)
        .map(LlmRequestStartedPayload.class::cast)
        .toList()
        .getLast();
  }

  private static LlmResponseCompletedPayload completed(Fixture fixture) {
    return (LlmResponseCompletedPayload) fixture.events().getLast().payload();
  }

  private static LlmRequestFailedPayload failed(Fixture fixture) {
    return (LlmRequestFailedPayload) fixture.events().getLast().payload();
  }

  private record Fixture(AgentEventChatModel model, List<AgentEvent> events) {}
}
