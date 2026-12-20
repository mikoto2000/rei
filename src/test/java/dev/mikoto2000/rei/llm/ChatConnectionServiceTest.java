package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiConnectionDetails;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class ChatConnectionServiceTest {
  @TempDir Path root;

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void scoringPrefersConfirmedResponsesOnTheSameServerWithoutChangingNormalLow(boolean reject)
      throws Exception {
    try (var fixture = new PinnedChatModelsTest.Fixture()) {
      var requests =
          new java.util.concurrent.CopyOnWriteArrayList<com.fasterxml.jackson.databind.JsonNode>();
      fixture.server.createContext(
          "/v1/responses",
          exchange -> {
            var body =
                new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(exchange.getRequestBody().readAllBytes());
            requests.add(body);
            byte[] bytes =
                (reject
                        ? "{\"error\":{\"message\":\"fixture denial\"}}"
                        : "{\"id\":\"response_fixture\",\"object\":\"response\",\"created_at\":0,\"status\":\"completed\",\"model\":\"first-model\",\"output\":[{\"type\":\"message\",\"id\":\"message_fixture\",\"role\":\"assistant\",\"status\":\"completed\",\"content\":[{\"type\":\"output_text\",\"text\":\"[]\",\"annotations\":[]}]}],\"usage\":{\"input_tokens\":3,\"output_tokens\":2,\"total_tokens\":5}}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reject ? 400 : 200, bytes.length);
            try (var out = exchange.getResponseBody()) {
              out.write(bytes);
            } finally {
              exchange.close();
            }
          });
      String base = fixture.pin("first", "ignored", LlmAuthentication.NONE).endpoint().baseUrl();
      var props = named(base, "http://unrelated.invalid/v1");
      var chat = props.feature("chat");
      var endpoints = chat.getEndpoints();
      var first = endpoints.get("first");
      first.setReasoningReplay(ReasoningReplayMode.NONE);
      first.setServerCapabilities(
          Map.of(
              "chat-completions",
              "supported",
              "streaming",
              "supported",
              "responses",
              "supported",
              "reasoning-effort",
              "supported",
              "reasoning-none",
              "supported",
              "max-output-tokens",
              "supported"));
      first.setModelCapabilities(
          Map.of(
              "responses",
              "supported",
              "reasoning-effort",
              "supported",
              "reasoning-none",
              "supported",
              "max-output-tokens",
              "supported"));
      first.setGeneration(Map.of("reasoning-effort", "low"));
      first.setMaxOutputTokens(400);
      chat.setEndpoints(endpoints);
      props.setFeature("chat", chat);
      try (var service = service(props, new ModelHolderService("ambient"), new ArrayList<>())) {
        var parent = owner("same-route", AgentRunContext.Mode.EXCLUSIVE);
        var accepted = service.accept(parent);
        var normal = service.options(parent);
        var models = new LlmModelProvider(mock(ChatModel.class), props);
        models.setChatConnections(provider(ChatConnectionService.class, service));
        var scoring = models.scoringRequest("chat", normal);
        assertThat(scoring.options())
            .isInstanceOf(org.springframework.ai.openai.responses.OpenAiResponsesChatOptions.class);
        var isolated = scoring.singleRequest(scoring.options(), Map.of());
        Runnable score = () -> scoring.model().call(new Prompt("score fixture", isolated));
        if (reject) assertThatThrownBy(score::run).isInstanceOf(RuntimeException.class);
        else score.run();
        assertThat(requests).hasSize(1);
        assertThat(fixture.bodies).isEmpty();
        var sent = requests.getFirst();
        assertThat(sent.path("model").asText()).isEqualTo("first-model");
        assertThat(sent.path("reasoning").path("effort").asText()).isEqualTo("none");
        assertThat(normal.getModel()).isEqualTo("first-model");
        assertThat(RunNativeOptions.generation(normal)).containsEntry("reasoning_effort", "low");
        assertThat(service.require(parent)).isEqualTo(accepted);
        var normalRequest = service.auxiliaryRequest(normal);
        normalRequest
            .model()
            .call(
                new Prompt(
                    "ordinary", normalRequest.singleRequest(normalRequest.options(), Map.of())));
        assertThat(fixture.bodies).hasSize(1);
        assertThat(fixture.bodies.getFirst().path("reasoning_effort").asText()).isEqualTo("low");
      }
    }
  }

  @Test
  void auxiliaryRequestsFollowSelectionAndKeepAcceptedParentsAcrossSwitches() throws Exception {
    try (var first = new PinnedChatModelsTest.Fixture();
        var second = new PinnedChatModelsTest.Fixture()) {
      var properties =
          named(
              first.pin("first", "ignored", LlmAuthentication.NONE).endpoint().baseUrl(),
              second.pin("second", "ignored", LlmAuthentication.NONE).endpoint().baseUrl());
      var emptySelector = new LlmProperties.Server();
      emptySelector.setBaseUrl("");
      emptySelector.setModel("");
      properties.setFeature("agent-skills", emptySelector);
      try (var service =
          service(properties, new ModelHolderService("ambient"), new ArrayList<>())) {
        var models = new LlmModelProvider(mock(ChatModel.class), properties);
        models.setChatConnections(provider(ChatConnectionService.class, service));
        service.selectModel("picked-first");
        var owner = owner("auxiliary-parent", AgentRunContext.Mode.EXCLUSIVE);
        var accepted = service.accept(owner);
        var parentOptions = service.options(owner);
        service.select("second");
        service.selectModel("picked-second");
        for (String feature : List.of("agent-skills", "chat", "context-summary")) {
          var current = models.inheritedChatRequest(feature, null);
          var currentOptions = current.singleRequest(current.options(), Map.of());
          current.model().call(new Prompt("independent", currentOptions));
          var inherited = models.inheritedChatRequest(feature, parentOptions);
          var inheritedOptions =
              inherited.singleRequest(inherited.options(), parentOptions.getToolContext());
          assertThat(inheritedOptions.getToolContext())
              .containsEntry(
                  dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY, accepted)
              .doesNotContainKeys(
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
          inherited.model().call(new Prompt("parent", inheritedOptions));
        }
        try (var scope = dev.mikoto2000.rei.core.chat.AgentRunScope.open(owner)) {
          var selector = models.inheritedChatRequest("agent-skills", null);
          assertThat(selector.options().getModel()).isEqualTo("picked-first");
        }
        assertThat(first.bodies)
            .hasSize(3)
            .allSatisfy(body -> assertThat(body.path("model").asText()).isEqualTo("picked-first"));
        assertThat(second.bodies)
            .hasSize(3)
            .allSatisfy(body -> assertThat(body.path("model").asText()).isEqualTo("picked-second"));
      }
    }
  }

  @Test
  void localDelegationUsesOnlyTheExplicitLoopbackConnection() throws Exception {
    try (var fixture = new PinnedChatModelsTest.Fixture()) {
      var loopback =
          fixture.pin("fixture", "fixture-model", LlmAuthentication.NONE).endpoint().baseUrl();
      var properties = named(loopback, "http://remote.invalid/v1");
      try (var service =
          service(properties, new ModelHolderService("holder"), new ArrayList<>(), true)) {
        service.select("second");
        assertThatThrownBy(() -> service.captureLocalDelegation("second", null))
            .hasMessageContaining("LOCAL_ENDPOINT_DENIED");
        var pinned = service.captureLocalDelegation("first", null);
        assertThat(pinned.endpoint().model()).isEqualTo("first-model");
        var owner = owner("local-delegation", AgentRunContext.Mode.READ_ONLY);
        var output =
            service
                .localDelegationModel(pinned)
                .call(new Prompt("fixture", service.localDelegationOptions(pinned, owner)));
        assertThat(output.getResult().getOutput().getText()).isEqualTo("fixture-answer");
        assertThat(fixture.headers).containsExactly("<none>");
        assertThat(service.selection().endpoint()).isEqualTo("second");
      }
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"agent-skills", "context-summary"})
  void explicitAuxiliaryConnectionOrModelKeepsItsFeaturePath(String feature) {
    for (boolean endpoint : List.of(false, true)) {
      var properties = new LlmProperties();
      var server = new LlmProperties.Server();
      if (endpoint) server.setBaseUrl("http://dedicated.invalid");
      else server.setModel("dedicated-model");
      properties.setFeature(feature, server);
      var models = new LlmModelProvider(mock(ChatModel.class), properties);
      var connections = mock(ChatConnectionService.class);
      models.setChatConnections(provider(ChatConnectionService.class, connections));
      assertThat(models.inheritedChatRequest(feature, null)).isNull();
      org.mockito.Mockito.verifyNoInteractions(connections);
    }
  }

  @Test
  void independentStaticLocalInferencePreservesItsConfiguredModelAndNoAuth() throws Exception {
    try (var fixture = new PinnedChatModelsTest.Fixture()) {
      var properties = named("http://first.invalid/v1", "http://second.invalid/v1");
      var chat = properties.feature(LlmFeature.CHAT);
      chat.setBaseUrl(
          fixture
              .pin("static", "dedicated-background", LlmAuthentication.NONE)
              .endpoint()
              .baseUrl());
      chat.setModel("dedicated-background");
      properties.setFeature(LlmFeature.CHAT, chat);
      var accounts = mock(dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.class);
      try (var service =
          service(properties, new ModelHolderService("static-holder"), new ArrayList<>(), true)) {
        service.setPlanAccounts(
            provider(dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.class, accounts));
        service.selectModel("normal-chat-choice");
        service.select("second");
        var owner = owner("owned-independent", AgentRunContext.Mode.EXCLUSIVE);
        var pin = service.acceptIndependent(owner);
        assertThat(pin.endpoint().model()).isEqualTo("dedicated-background");
        assertThat(pin.authentication()).isEqualTo(LlmAuthentication.NONE);
        assertThat(
                service
                    .model()
                    .call(new Prompt("fixture", service.options(owner)))
                    .getResult()
                    .getOutput()
                    .getText())
            .isEqualTo("fixture-answer");
        assertThat(fixture.headers).containsExactly("<none>");
        assertThat(fixture.bodies.getFirst().path("model").asText())
            .isEqualTo("dedicated-background");
        org.mockito.Mockito.verifyNoInteractions(accounts);
      }
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"unchanged", "base-url", "api-key", "generation"})
  void restoredIndependentConnectionsRetainTheirBindingInsteadOfTheCurrentSelection(String change) {
    var properties = named("http://first.invalid/v1", "http://second.invalid/v1");
    var chat = properties.feature(LlmFeature.CHAT);
    chat.setBaseUrl("http://static-background.invalid/v1");
    chat.setModel("static-background");
    properties.setFeature(LlmFeature.CHAT, chat);
    RunLlmConnection saved;
    try (var service =
        service(properties, new ModelHolderService("holder"), new ArrayList<>(), true)) {
      saved = service.acceptIndependent(owner("old-independent", AgentRunContext.Mode.EXCLUSIVE));
    }
    if (!change.equals("unchanged")) {
      chat = properties.feature(LlmFeature.CHAT);
      if (change.equals("base-url")) chat.setBaseUrl("http://changed-background.invalid/v1");
      if (change.equals("api-key")) chat.setApiKey("PRIVATE_CHANGED_KEY");
      if (change.equals("generation")) chat.setEndpointGeneration(2);
      properties.setFeature(LlmFeature.CHAT, chat);
    }
    try (var service =
        service(properties, new ModelHolderService("new-holder"), new ArrayList<>(), true)) {
      service.select("second");
      var owner = owner("resumed-independent", AgentRunContext.Mode.EXCLUSIVE);
      if (!change.equals("unchanged")) {
        assertThatThrownBy(() -> service.restore(owner, saved))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("static connection binding")
            .hasMessageNotContaining("PRIVATE_CHANGED_KEY");
        assertThatThrownBy(() -> service.require(owner)).isInstanceOf(IllegalStateException.class);
      } else {
        service.restore(owner, saved);
        assertThat(service.acceptIndependent(owner)).isEqualTo(saved);
        assertThat(service.selection().endpoint()).isEqualTo("second");
      }
    }
  }

  @Test
  void anIndependentEntryCannotRelabelAnAlreadyAcceptedNamedRun() {
    var properties = named("http://first.invalid/v1", "http://second.invalid/v1");
    try (var service = service(properties, new ModelHolderService("holder"), new ArrayList<>())) {
      var owner = owner("already-normal", AgentRunContext.Mode.EXCLUSIVE);
      var pin = service.accept(owner);
      assertThatThrownBy(() -> service.acceptIndependent(owner))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("normal chat Run");
      assertThat(service.require(owner)).isSameAs(pin);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void independentInferenceCannotInheritASelectedLocalOrSubscriptionProfile(boolean plan)
      throws Exception {
    var properties = named("http://first.invalid/v1", "http://second.invalid/v1");
    if (plan) {
      var chat = properties.feature(LlmFeature.CHAT);
      var endpoints = new java.util.HashMap<>(chat.getEndpoints());
      var subscription = new LlmProperties.Server();
      subscription.setProvider("chatgpt-plan");
      subscription.setApi(LlmApiType.RESPONSES);
      subscription.setAccountRef("personal");
      subscription.setModel("plan-model");
      subscription.setServerCapabilities(
          Map.of(
              "responses", "supported", "streaming", "supported", "reasoning-replay", "supported"));
      subscription.setModelCapabilities(Map.of("reasoning-replay", "supported"));
      endpoints.put("second", subscription);
      chat.setEndpoints(endpoints);
      properties.setFeature(LlmFeature.CHAT, chat);
    }
    var accounts = mock(dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.class);
    when(accounts.registration("personal")).thenReturn("fixture-registration");
    try (var service =
        service(properties, new ModelHolderService("static-helper"), new ArrayList<>(), true)) {
      service.setPlanAccounts(
          provider(dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.class, accounts));
      service.select("second");
      var owner = owner("independent", AgentRunContext.Mode.EXCLUSIVE);
      var pin = service.acceptIndependent(owner);
      assertThat(pin.profileId()).isEqualTo("_static-chat");
      assertThat(pin.named()).isFalse();
      assertThat(pin.endpoint().baseUrl()).isEqualTo("http://actual-global.invalid/v1");
      assertThat(pin.endpoint().model()).isEqualTo("static-helper");
      assertThat(pin.authentication()).isEqualTo(LlmAuthentication.API_KEY);
      assertThat(pin.accountRef()).isNull();
      assertThat(pin.accountRegistration()).isNull();
      assertThat(
              new com.fasterxml.jackson.databind.ObjectMapper()
                  .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                  .writeValueAsString(pin))
          .doesNotContain("PRIVATE_");
      assertThat(service.accept(owner)).isSameAs(pin);
      service.select("first");
      assertThat(service.acceptIndependent(owner)).isSameAs(pin);
      assertThat(service.selection().endpoint()).isEqualTo("first");
      org.mockito.Mockito.verifyNoInteractions(accounts);
    }
  }

  @ParameterizedTest
  @EnumSource(AgentRunContext.Mode.class)
  void acceptedOptionsKeepTheirProfileAfterTheGlobalSelectionChanges(AgentRunContext.Mode mode) {
    var properties = named("http://first.invalid/v1", "http://second.invalid/v1");
    try (var service =
        service(properties, new ModelHolderService("holder-model"), new ArrayList<>())) {
      var owner = owner("first", mode);
      var pin = service.accept(owner);
      service.select("second");
      assertThat(service.currentEndpoint().profile().id()).isEqualTo("second");
      assertThat(service.accept(owner)).isSameAs(pin);
      assertThat(service.options(owner).getModel()).isEqualTo("first-model");
      assertThat(service.options(owner).getToolContext())
          .containsEntry(
              dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY, pin);
      assertThat(pin.generation()).isEmpty();
      assertThat(pin.authentication()).isEqualTo(LlmAuthentication.NONE);
      assertThat(service.accept(owner("next", mode)).profileId()).isEqualTo("second");
    }
  }

  @Test
  void flatFeatureModelIsTheInitialModelEvenWhenTheGlobalHolderDiffers() {
    var properties = new LlmProperties();
    var feature = new LlmProperties.Server();
    feature.setModel("feature-model");
    properties.setFeature(LlmFeature.CHAT, feature);
    try (var service =
        service(properties, new ModelHolderService("holder-model"), new ArrayList<>())) {
      var pin = service.accept(owner("legacy", AgentRunContext.Mode.EXCLUSIVE));
      assertThat(pin.endpoint().model()).isEqualTo("feature-model");
      assertThat(pin.endpoint().baseUrl()).isEqualTo("http://actual-global.invalid/v1");
      assertThat(pin.toString()).doesNotContain("PRIVATE_");
    }
  }

  @Test
  void flatSharedConnectionRetainsTheExistingGlobalModelSelection() {
    try (var service =
        service(new LlmProperties(), new ModelHolderService("holder-model"), new ArrayList<>())) {
      assertThat(service.accept(owner("legacy", AgentRunContext.Mode.EXCLUSIVE)).endpoint().model())
          .isEqualTo("holder-model");
    }
  }

  @Test
  void chatModelChoiceDoesNotMutateTheHolderUsedByHelpers() {
    var holder = new ModelHolderService("helper-model");
    try (var service =
        service(
            named("http://first.invalid", "http://second.invalid"), holder, new ArrayList<>())) {
      service.selectModel("chat-only-model");
      assertThat(service.accept(owner("new", AgentRunContext.Mode.EXCLUSIVE)).endpoint().model())
          .isEqualTo("chat-only-model");
      assertThat(holder.get()).isEqualTo("helper-model");
    }
  }

  @Test
  void restoringAConnectionNeverUsesTheNewSelection() {
    var properties = named("http://first.invalid", "http://second.invalid");
    RunLlmConnection saved;
    try (var first = service(properties, new ModelHolderService("root"), new ArrayList<>())) {
      saved = first.accept(owner("old", AgentRunContext.Mode.EXCLUSIVE));
    }
    try (var resumed = service(properties, new ModelHolderService("root"), new ArrayList<>())) {
      resumed.select("second");
      var owner = owner("resumed", AgentRunContext.Mode.EXCLUSIVE);
      resumed.restore(owner, saved);
      assertThat(resumed.accept(owner)).isEqualTo(saved);
      assertThat(resumed.options(owner).getModel()).isEqualTo("first-model");
    }
  }

  @Test
  void actualScopedInferenceRetainsTheExistingOwnedLlmEvents() throws Exception {
    try (var fixture = new PinnedChatModelsTest.Fixture()) {
      var url = fixture.pin("first", "first-model", LlmAuthentication.NONE).endpoint().baseUrl();
      var events = new ArrayList<AgentEvent>();
      try (var service =
          service(named(url, "http://second.invalid"), new ModelHolderService("root"), events)) {
        var owner = owner("owned", AgentRunContext.Mode.CONVERSATION);
        service.accept(owner);
        assertThat(
                service
                    .model()
                    .call(new Prompt("fixture", service.options(owner)))
                    .getResult()
                    .getOutput()
                    .getText())
            .isEqualTo("fixture-answer");
        assertThat(fixture.headers).containsExactly("<none>");
        assertThat(events)
            .extracting(AgentEvent::type)
            .containsExactly(
                AgentEventType.LLM_REQUEST_STARTED, AgentEventType.LLM_RESPONSE_COMPLETED);
        assertThat(events).allSatisfy(event -> assertThat(event.runId()).isEqualTo(owner.runId()));
      }
    }
  }

  @Test
  void releasedConnectionsCannotBeRecreatedByRequestingOptions() {
    try (var service =
        service(
            named("http://first.invalid", "http://second.invalid"),
            new ModelHolderService("root"),
            new ArrayList<>())) {
      var owner = owner("released", AgentRunContext.Mode.READ_ONLY);
      service.accept(owner);
      service.release(owner);
      service.select("second");
      assertThatThrownBy(() -> service.options(owner)).isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void selectionViewFollowsTheEndpointAndRemembersEachEndpointsModel() {
    var holder = new ModelHolderService("static-helper");
    try (var service =
        service(
            named("http://first.invalid", "http://second.invalid"), holder, new ArrayList<>())) {
      assertThat(service.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "first", "first-model"));
      service.selectModel("first-picked");
      service.select("second");
      assertThat(service.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "second", "second-model"));
      service.selectModel("second-picked");
      service.select("first");
      assertThat(service.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "first", "first-picked"));
      assertThat(holder.get()).isEqualTo("static-helper");
    }
  }

  @Test
  void legacySelectionViewUsesItsFeatureModelAndThenItsExplicitChatOverride() {
    var properties = new LlmProperties();
    var feature = new LlmProperties.Server();
    feature.setModel("feature-model");
    properties.setFeature(LlmFeature.CHAT, feature);
    var holder = new ModelHolderService("static-helper");
    try (var service = service(properties, holder, new ArrayList<>())) {
      assertThat(service.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "default", "feature-model"));
      service.selectModel("chosen-chat-model");
      assertThat(service.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "default", "chosen-chat-model"));
      assertThat(
              service.accept(owner("selected", AgentRunContext.Mode.EXCLUSIVE)).endpoint().model())
          .isEqualTo("chosen-chat-model");
      assertThat(holder.get()).isEqualTo("static-helper");
    }
  }

  @Test
  void observingSubscriptionSelectionDoesNotRequireLoginOrReadAmbientModelSettings() {
    var properties =
        new Binder(
                new MapConfigurationPropertySource(
                    Map.of(
                        "rei.llm.features.chat.active", "subscription",
                        "rei.llm.features.chat.endpoints.subscription.provider", "chatgpt-plan",
                        "rei.llm.features.chat.endpoints.subscription.api", "responses",
                        "rei.llm.features.chat.endpoints.subscription.account-ref", "personal",
                        "rei.llm.features.chat.endpoints.subscription.model", "configured-model")))
            .bind("rei.llm", LlmProperties.class)
            .get();
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenThrow(new AssertionError("Selection consulted ambient model"));
    try (var service = service(properties, holder, new ArrayList<>())) {
      assertThat(service.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "subscription", "configured-model"));
    }
  }

  @Test
  void restartRestoresConfiguredEndpointAndModelInsteadOfLastRuntimeChoice() {
    var properties = named("http://first.invalid", "http://second.invalid");
    try (var first = service(properties, new ModelHolderService("helper"), new ArrayList<>())) {
      first.select("second");
      first.selectModel("runtime-model");
      assertThat(first.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "second", "runtime-model"));
    }
    try (var restarted = service(properties, new ModelHolderService("helper"), new ArrayList<>())) {
      assertThat(restarted.selection())
          .isEqualTo(
              new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection(
                  "first", "first-model"));
    }
  }

  private ChatConnectionService service(
      LlmProperties properties, ModelHolderService holder, List<AgentEvent> events) {
    return service(properties, holder, events, false);
  }

  private ChatConnectionService service(
      LlmProperties properties,
      ModelHolderService holder,
      List<AgentEvent> events,
      boolean independentFixture) {
    var nativeModel = mock(ChatModel.class);
    if (new ChatEndpointCatalog(properties).hasNamedProfiles() && !independentFixture)
      when(nativeModel.getOptions())
          .thenThrow(new AssertionError("Named chat read ambient model settings"));
    else
      when(nativeModel.getOptions())
          .thenReturn(
              OpenAiChatOptions.builder()
                  .model("native-default")
                  .baseUrl("http://unrelated-native.invalid/v1")
                  .apiKey("PRIVATE_NATIVE")
                  .topP(0.4)
                  .maxRetries(0)
                  .build());
    var models =
        new LlmModelProvider(
            nativeModel, properties, new AgentEventFactory(Clock.systemUTC()), events::add);
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("protocol.db"));
    models.configureModelMessagePayloads(
        provider(
            dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.class,
            new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore(data)));
    var common = new OpenAiCommonProperties();
    common.setBaseUrl("http://actual-global.invalid");
    common.setApiKey("PRIVATE_GLOBAL");
    return new ChatConnectionService(
        new ChatEndpointCatalog(properties),
        properties,
        models,
        holder,
        provider(OpenAiConnectionDetails.class, null),
        provider(OpenAiCommonProperties.class, common),
        provider(OpenAiChatProperties.class, new OpenAiChatProperties()),
        provider(dev.mikoto2000.rei.llm.capture.CaptureStore.class, null));
  }

  private <T> ObjectProvider<T> provider(Class<T> type, T value) {
    var beans = new StaticListableBeanFactory();
    if (value != null) beans.addBean("value", value);
    return beans.getBeanProvider(type);
  }

  private LlmProperties named(String first, String second) {
    var values = new java.util.HashMap<String, String>();
    values.put("rei.llm.features.chat.active", "first");
    for (var entry : Map.of("first", first, "second", second).entrySet()) {
      var prefix = "rei.llm.features.chat.endpoints." + entry.getKey() + ".";
      values.put(prefix + "base-url", entry.getValue());
      values.put(prefix + "model", entry.getKey() + "-model");
      values.put(prefix + "authentication", "none");
      values.put(prefix + "server-capabilities.chat-completions", "supported");
      values.put(prefix + "server-capabilities.streaming", "supported");
    }
    return new Binder(new MapConfigurationPropertySource(values))
        .bind("rei.llm", LlmProperties.class)
        .get();
  }

  private AgentRunContext owner(String run, AgentRunContext.Mode mode) {
    return new AgentRunContext(
        run, "session", root, "project", AgentRunContext.RequestSource.SHELL, mode, false);
  }
}
