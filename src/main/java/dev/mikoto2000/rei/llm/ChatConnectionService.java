package dev.mikoto2000.rei.llm;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import dev.mikoto2000.rei.modeloptions.ChatModelSelection.Selection;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiConnectionDetails;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.ObjectProvider;

/** Host-owned common connection selection, Run snapshots and inference resources. */
@org.springframework.stereotype.Component
public final class ChatConnectionService
    implements AutoCloseable,
        dev.mikoto2000.rei.modeloptions.CurrentChatSelection,
        dev.mikoto2000.rei.modeloptions.LocalDelegationModels,
        dev.mikoto2000.rei.modeloptions.ChatModelSelection,
        dev.mikoto2000.rei.modeloptions.ChatEndpointSelection<ChatConnectionService.Endpoint> {
  public static final String SELECTION_SCOPE =
      "Selection scope: process-wide; next Run only; resets on restart. Inference not verified.";

  private java.util.function.Supplier<dev.mikoto2000.rei.modeloptions.ChatPlanAccounts>
      planAccounts = () -> null;

  @org.springframework.beans.factory.annotation.Autowired
  void setPlanAccounts(ObjectProvider<dev.mikoto2000.rei.modeloptions.ChatPlanAccounts> accounts) {
    this.planAccounts = accounts::getIfAvailable;
  }

  private final ChatEndpointCatalog catalog;
  private final Integer defaultOutputTokens;
  private final java.util.function.BiFunction<
          ToolCallingChatOptions, AgentRunContext, ToolCallingChatOptions>
      bindRunOptions;
  private final LegacyChatConnectionSource legacy;
  private final java.util.function.Supplier<String> legacyModel;
  private final RunLlmConnectionFactory factory;
  private final ChatRunConnections connections;
  private final PinnedChatModels modelCache;
  private final PinnedChatModels localModelCache;
  private final ChatModel routed;
  private final java.util.concurrent.ConcurrentMap<ClientKey, ChatClient> clients =
      new java.util.concurrent.ConcurrentHashMap<>();

  private record ClientKey(AgentRunContext.Mode mode, LlmApiType api, boolean isolatedResume) {}

  public ChatConnectionService(
      ChatEndpointCatalog catalog,
      LlmProperties properties,
      LlmModelProvider models,
      ModelHolderService holder,
      ObjectProvider<OpenAiConnectionDetails> details,
      ObjectProvider<OpenAiCommonProperties> common,
      ObjectProvider<OpenAiChatProperties> chat,
      ObjectProvider<dev.mikoto2000.rei.llm.capture.CaptureStore> captures) {
    this.catalog = catalog;
    this.defaultOutputTokens = properties.getMaxOutputTokens();
    this.bindRunOptions = models::bindRunOptions;
    this.legacy =
        new LegacyChatConnectionSource(
            models,
            properties,
            () -> {
              var commonProperties = common.getIfAvailable();
              var chatProperties = chat.getIfAvailable();
              if (commonProperties == null || chatProperties == null)
                throw new IllegalStateException(
                    "Legacy OpenAI connection settings are unavailable");
              var connectionDetails = details.getIfAvailable();
              return connectionDetails == null
                  ? org.springframework.ai.model.openai.autoconfigure.OpenAiAutoConfigurationUtil
                      .resolveCommonProperties(commonProperties, chatProperties)
                  : org.springframework.ai.model.openai.autoconfigure.OpenAiAutoConfigurationUtil
                      .resolveCommonProperties(connectionDetails, commonProperties, chatProperties);
            },
            () -> System.getenv("OPENAI_API_KEY"));
    var configuredModel = catalog.hasNamedProfiles() ? null : catalog.profiles().getFirst().model();
    this.legacyModel =
        configuredModel == null || configuredModel.isBlank() ? holder::get : () -> configuredModel;
    this.factory =
        RunLlmConnectionFactory.withLegacySettings(
            catalog,
            properties,
            selected ->
                legacy.resolve(
                    selected == null && (configuredModel == null || configuredModel.isBlank())
                        ? holder.get()
                        : selected),
            this::accountRegistration);
    this.connections = new ChatRunConnections(catalog, factory);
    this.modelCache =
        new PinnedChatModels(
            this::credential,
            factory::verifyBinding,
            captures.getIfAvailable(),
            32,
            (connection, model) ->
                models.decorateRunChatModel(
                    connection.authentication() == LlmAuthentication.CHATGPT_OAUTH
                        ? new PlanRequestChatModel(
                            model,
                            () ->
                                requirePlanAccounts()
                                    .begin(
                                        connection.accountRef(),
                                        connection.accountRegistration(),
                                        connection.endpoint().model()),
                            failure -> {
                              if (failure instanceof ResponsesTransportException transport
                                  && transport.confirmedAppUsageLimit())
                                requirePlanAccounts()
                                    .pauseRequests(
                                        connection.accountRef(), connection.accountRegistration());
                            })
                        : model));
    this.localModelCache =
        new PinnedChatModels(
            this::credential,
            this::requireLocalDelegation,
            captures.getIfAvailable(),
            32,
            (connection, model) -> models.decorateRunChatModel(model),
            LocalDelegationNetwork.restrictedDns(okhttp3.Dns.SYSTEM));
    this.routed = new RunLlmConnectionModel(modelCache::model, factory::verifyBinding);
  }

  /** Nonsecret current selection; observing it never dispatches inference. */
  public Selection selection() {
    return selection(connections.selection());
  }

  private Selection selection(ChatRunConnections.Selection selected) {
    var model = selected.models().get(selected.endpoint());
    if (model == null) {
      model =
          catalog.profiles().stream()
              .filter(profile -> profile.id().equals(selected.endpoint()))
              .findFirst()
              .orElseThrow()
              .model();
      if ((model == null || model.isBlank()) && !catalog.hasNamedProfiles())
        model = legacyModel.get();
    }
    return new Selection(selected.endpoint(), model);
  }

  /** Public endpoint projection; no URL, credential reference or native options. */
  public record Endpoint(
      ChatEndpointCatalog.Profile profile,
      boolean active,
      ReasoningReplayMode reasoningReplay,
      String authenticationState,
      String unavailableReason,
      java.util.Map<String, Object> generationSettings,
      java.util.Map<String, String> unappliedSettings,
      java.util.List<String> diagnostics) {
    public Endpoint {
      java.util.Objects.requireNonNull(profile, "profile");
      generationSettings = RunGenerationSettings.copy(generationSettings);
      unappliedSettings = java.util.Map.copyOf(unappliedSettings);
      diagnostics = java.util.List.copyOf(diagnostics);
    }

    @Override
    public java.util.Map<String, Object> generationSettings() {
      return java.util.Collections.unmodifiableMap(
          new java.util.LinkedHashMap<>(generationSettings));
    }

    @com.fasterxml.jackson.annotation.JsonProperty("selectionScope")
    public String selectionScope() {
      return SELECTION_SCOPE;
    }
  }

  @Override
  public Endpoint currentEndpoint() {
    return endpoints().stream()
        .filter(Endpoint::active)
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("Current chat endpoint is unavailable"));
  }

  public java.util.List<Endpoint> endpoints() {
    var selected = connections.selection();
    return catalog.profiles().stream()
        .map(configured -> {
          var model = selected.models().getOrDefault(configured.id(), configured.model());
          if ((model == null || model.isBlank()) && !catalog.hasNamedProfiles())
            model = legacyModel.get();
          var capabilities = catalog.capabilities(configured, model);
          var profile =
              new ChatEndpointCatalog.Profile(
                  configured.id(),
                  model,
                  configured.provider(),
                  configured.api(),
                  configured.authentication(),
                  configured.accountRef(),
                  configured.generation(),
                  configured.usagePath(),
                  capabilities);
          if (!catalog.hasNamedProfiles())
            return legacyEndpoint(profile, profile.id().equals(selected.endpoint()));
          var source = catalog.connection(profile.id());
          var applied = new java.util.LinkedHashMap<String, Object>();
          var unapplied = new java.util.LinkedHashMap<String, String>();
          var reasons = new java.util.ArrayList<String>();
          var diagnostics = new java.util.ArrayList<>(catalog.diagnostics());
          var outputKey =
              profile.api() == LlmApiType.RESPONSES
                  ? "max_output_tokens"
                  : profile.provider() == LlmProvider.OPENAI_API
                      ? "max_completion_tokens"
                      : "max_tokens";
          if (capabilities.effective().get(LlmEndpointCapabilities.Capability.MAX_OUTPUT_TOKENS)
              == LlmEndpointCapabilities.Support.SUPPORTED) {
            applied.put(
                outputKey,
                source.getMaxOutputTokens() == null
                    ? defaultOutputTokens
                    : source.getMaxOutputTokens());
          } else {
            unapplied.put(outputKey, "unsupported or unconfirmed");
            if (source.getMaxOutputTokens() != null)
              reasons.add("max-output-tokens is unsupported or unconfirmed");
            else diagnostics.add("Inherited max-output-tokens omitted: unsupported or unconfirmed");
          }
          if (source.getTemperature() != null) {
            if (capabilities.effective().get(LlmEndpointCapabilities.Capability.TEMPERATURE)
                == LlmEndpointCapabilities.Support.SUPPORTED)
              applied.put("temperature", source.getTemperature());
            else {
              unapplied.put("temperature", "unsupported or unconfirmed");
              reasons.add("temperature is unsupported or unconfirmed");
            }
          }
          try {
            var generation = factory.configuredGeneration(profile.id(), model);
            applied.clear();
            applied.putAll(generation);
          } catch (IllegalArgumentException | IllegalStateException unavailable) {
            for (var setting : source.getGeneration().keySet()) {
              unapplied.put(setting, "unsupported, unconfirmed or invalid for this API");
              reasons.add(setting + " is unsupported, unconfirmed or invalid for this API");
            }
          }
          if (profile.api() == LlmApiType.CHAT_COMPLETIONS) {
            for (var capability :
                java.util.List.of(
                    LlmEndpointCapabilities.Capability.CHAT_COMPLETIONS,
                    LlmEndpointCapabilities.Capability.STREAMING))
              if (capabilities.effective().get(capability)
                  != LlmEndpointCapabilities.Support.SUPPORTED)
                reasons.add(capability + " is unsupported or unconfirmed");
          }
          var replay =
              profile.api() == LlmApiType.CHAT_COMPLETIONS
                  ? ReasoningReplayMode.NONE
                  : source.getReasoningReplay();
          if (replay == null) reasons.add("reasoning-replay must be configured for Responses");
          var authenticationState = authenticationState(profile.authentication());
          if (profile.authentication() == LlmAuthentication.UNCONFIGURED)
            reasons.add("Authentication is not configured");
          if (profile.provider() == LlmProvider.CHATGPT_PLAN) {
            try {
              var registration = accountRegistration(profile.accountRef());
              if (registration == null)
                reasons.add("ChatGPT account registration requires verification");
              else {
                authenticationState = "authorized";
                if (requirePlanAccounts().requestsPaused(profile.accountRef(), registration))
                  reasons.add("ChatGPT app requests paused; check usage and explicitly resume");
              }
            } catch (RuntimeException unavailable) {
              authenticationState = "unavailable";
              reasons.add("ChatGPT account registration is unavailable");
            }
          }
          if (profile.api() == LlmApiType.RESPONSES) {
            for (var capability :
                java.util.List.of(
                    LlmEndpointCapabilities.Capability.RESPONSES,
                    LlmEndpointCapabilities.Capability.STREAMING))
              if (capabilities.effective().get(capability)
                  != LlmEndpointCapabilities.Support.SUPPORTED)
                reasons.add(capability + " is unsupported or unconfirmed");
            if (replay != null
                && replay != ReasoningReplayMode.NONE
                && capabilities.effective().get(LlmEndpointCapabilities.Capability.REASONING_REPLAY)
                    != LlmEndpointCapabilities.Support.SUPPORTED)
              reasons.add("REASONING_REPLAY is unsupported or unconfirmed");
          }
          return new Endpoint(
              profile,
              profile.id().equals(selected.endpoint()),
              replay,
              authenticationState,
              reasons.isEmpty() ? null : String.join("; ", reasons),
              applied,
              unapplied,
              diagnostics);
        })
        .toList();
  }

  @Override
  public dev.mikoto2000.rei.modeloptions.ChatModelSelection.Models models() {
    var selected = selection(connections.selection());
    var profile =
        catalog.profiles().stream()
            .filter(value -> value.id().equals(selected.endpoint()))
            .findFirst()
            .orElseThrow();
    if (profile.provider() == LlmProvider.CHATGPT_PLAN) {
      var accounts = requirePlanAccounts();
      var registration = accounts.registration(profile.accountRef());
      if (registration == null)
        throw new IllegalStateException("ChatGPT account registration is unavailable");
      return new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Models(
          selected, accounts.models(profile.accountRef(), registration));
    }
    var connection = factory.discovery(selected.endpoint(), selected.model());
    return new dev.mikoto2000.rei.modeloptions.ChatModelSelection.Models(
        selected, modelCache.models(connection));
  }

  private Endpoint legacyEndpoint(ChatEndpointCatalog.Profile profile, boolean active) {
    try {
      var connection = factory.capture(profile.id(), profile.model());
      var resolved =
          new ChatEndpointCatalog.Profile(
              profile.id(),
              connection.endpoint().model(),
              profile.provider(),
              connection.endpoint().apiType(),
              connection.authentication(),
              profile.accountRef(),
              profile.generation(),
              profile.usagePath(),
              profile.capabilities());
      return new Endpoint(
          resolved,
          active,
          connection.endpoint().capabilities().reasoningReplay(),
          authenticationState(connection.authentication()),
          null,
          connection.generation(),
          java.util.Map.of(),
          catalog.diagnostics());
    } catch (RuntimeException unavailable) {
      return new Endpoint(
          profile,
          active,
          profile.api() == LlmApiType.CHAT_COMPLETIONS ? ReasoningReplayMode.NONE : null,
          authenticationState(profile.authentication()),
          "Effective legacy settings are unavailable",
          java.util.Map.of(),
          java.util.Map.of(),
          catalog.diagnostics());
    }
  }

  private static String authenticationState(LlmAuthentication authentication) {
    return switch (authentication) {
      case NONE -> "not-required";
      case API_KEY -> "configured";
      case CHATGPT_OAUTH -> "unverified";
      case UNCONFIGURED -> "unconfigured";
      case LEGACY -> "legacy";
    };
  }

  public RunLlmConnection accept(AgentRunContext owner) {
    return connections.accept(owner);
  }

  /** Capture the effective chat selection without admitting a Run or dispatching inference. */
  public RunLlmConnection captureCurrentChat() {
    var connection = connections.snapshot();
    factory.verifyBinding(connection);
    return connection;
  }

  @Override
  public RunLlmConnection captureSavedChat(
      dev.mikoto2000.rei.modeloptions.AcceptedRunOptions saved) {
    if (!(saved instanceof RunLlmConnection connection))
      throw new IllegalStateException("Saved chat connection is unavailable");
    factory.verifyBinding(connection);
    return factory.capture(connection.profileId(), connection.endpoint().model());
  }

  /** Accept an independent background inference without inheriting the normal chat selection. */
  public RunLlmConnection acceptIndependent(AgentRunContext owner) {
    return connections.acceptIndependent(owner);
  }

  public RunLlmConnection require(AgentRunContext owner) {
    return connections.require(owner);
  }

  public ToolCallingChatOptions options(AgentRunContext owner) {
    var options = RunNativeOptions.options(require(owner));
    var context =
        new java.util.HashMap<>(
            java.util.Objects.requireNonNull(
                options.getToolContext(), "Accepted Run request context is unavailable"));
    context.put(AgentRunContext.class.getName(), owner);
    return bindRunOptions.apply(
        options.mutate().toolContext(null).toolContext(context).build(), owner);
  }

  public void restore(AgentRunContext owner, RunLlmConnection saved) {
    connections.restore(owner, saved);
  }

  public void release(AgentRunContext owner) {
    connections.release(owner);
  }

  @Override
  public boolean knowsConnection(String id) {
    return catalog.profiles().stream().anyMatch(profile -> profile.id().equals(id));
  }

  @Override
  public Bound bindLocalModel(String endpoint, String model) {
    var connection = captureLocalDelegation(endpoint, model);
    var capabilities =
        new java.util.HashSet<>(java.util.Set.of("local-only", "structured-result", "cancel"));
    if (connection.capabilities().get(LlmEndpointCapabilities.Capability.FUNCTION_CALLING)
        == LlmEndpointCapabilities.Support.SUPPORTED) capabilities.add("tool-callback");
    return new Bound(
        connection.profileId(),
        connection.endpoint().model(),
        connection.fingerprint(),
        capabilities,
        () -> localDelegationModel(connection),
        owner -> localDelegationOptions(connection, AgentRunContext.class.cast(owner)),
        () -> localDelegationModels(connection));
  }

  /** Resolve an existing named connection without mutating normal chat selection. */
  public RunLlmConnection captureLocalDelegation(String endpoint, String model) {
    var declared =
        catalog.profiles().stream()
            .filter(profile -> profile.id().equals(endpoint))
            .findFirst()
            .orElseThrow(() -> new DelegationProblem(Code.CONNECTION_UNKNOWN));
    if (!catalog.hasNamedProfiles()
        || declared.provider() != LlmProvider.OPENAI_COMPATIBLE
        || declared.authentication() != LlmAuthentication.NONE)
      throw new DelegationProblem(Code.LOCAL_CONNECTION_UNVERIFIED);
    var connection = factory.capture(endpoint, model);
    requireLocalDelegation(connection);
    return connection;
  }

  /** Create the native options for an independently owned Local child. */
  public ToolCallingChatOptions localDelegationOptions(
      RunLlmConnection connection, AgentRunContext owner) {
    requireLocalDelegation(connection);
    return bindRunOptions.apply(RunNativeOptions.options(connection), owner);
  }

  /** Reuse the pinned provider without inheriting today's interactive selection. */
  public ChatModel localDelegationModel(RunLlmConnection connection) {
    requireLocalDelegation(connection);
    return localModelCache.model(connection);
  }

  /** Query only the metadata of a previously validated Local connection. */
  public java.util.List<String> localDelegationModels(RunLlmConnection connection) {
    requireLocalDelegation(connection);
    return localModelCache.models(connection);
  }

  private void requireLocalDelegation(RunLlmConnection connection) {
    var uri = java.net.URI.create(connection.endpoint().baseUrl());
    if (!connection.named()
        || connection.provider() != LlmProvider.OPENAI_COMPATIBLE
        || connection.authentication() != LlmAuthentication.NONE
        || connection.endpoint().apiType() != LlmApiType.CHAT_COMPLETIONS
        || connection.capabilities().get(LlmEndpointCapabilities.Capability.CHAT_COMPLETIONS)
            != LlmEndpointCapabilities.Support.SUPPORTED
        || connection.capabilities().get(LlmEndpointCapabilities.Capability.STREAMING)
            != LlmEndpointCapabilities.Support.SUPPORTED)
      throw new DelegationProblem(Code.LOCAL_CONNECTION_UNVERIFIED);
    if (!LocalDelegationNetwork.permits(uri))
      throw new DelegationProblem(Code.LOCAL_ENDPOINT_DENIED);
    factory.verifyBinding(connection);
  }

  public void select(String endpoint) {
    connections.select(endpoint);
  }

  public void selectModel(String model) {
    connections.selectModel(model);
  }

  @Override
  public void selectModel(String expectedEndpoint, String model) {
    connections.selectModel(expectedEndpoint, model);
  }

  public ChatModel model() {
    return routed;
  }

  /** Auxiliary inference follows the accepted parent, or the current selection without a parent. */
  public AuxiliaryChatRequest auxiliaryRequest(ToolCallingChatOptions parent) {
    return auxiliaryRequest(parent, false);
  }

  public AuxiliaryChatRequest scoringRequest(ToolCallingChatOptions parent) {
    return auxiliaryRequest(parent, true);
  }

  private AuxiliaryChatRequest auxiliaryRequest(ToolCallingChatOptions parent, boolean scoring) {
    var context = parent == null ? null : parent.getToolContext();
    var connection =
        context != null
                && context.get(
                        dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY)
                    instanceof RunLlmConnection captured
            ? captured
            : connections.find(AgentRunContext.current());
    if (connection == null) connection = connections.snapshot();
    factory.verifyBinding(connection);
    if (scoring) {
      var route = factory.scoringConnection(connection);
      if (!route.equals(connection))
        return new AuxiliaryChatRequest(
            modelCache.scoringModel(connection, route), RunNativeOptions.options(route));
    }
    return new AuxiliaryChatRequest(routed, RunNativeOptions.options(connection));
  }

  public ChatClient client(
      LlmChatClientProvider provider, AgentRunContext.Mode mode, RunLlmConnection connection) {
    return client(provider, mode, connection, false);
  }

  public ChatClient client(
      LlmChatClientProvider provider,
      AgentRunContext.Mode mode,
      RunLlmConnection connection,
      boolean isolatedResume) {
    return clients.computeIfAbsent(
        new ClientKey(mode, connection.endpoint().apiType(), isolatedResume),
        key -> provider.runChatClient(key.mode(), key.api(), routed, key.isolatedResume()));
  }

  private String credential(RunLlmConnection connection) {
    factory.verifyBinding(connection);
    if (!connection.named()) return legacy.credential(connection);
    if (connection.authentication() == LlmAuthentication.CHATGPT_OAUTH)
      return requirePlanAccounts()
          .credential(
              connection.accountRef(),
              connection.accountRegistration(),
              connection.endpoint().model());
    if (connection.authentication() != LlmAuthentication.API_KEY)
      throw new IllegalStateException("Accepted inference credentials are unavailable");
    return catalog.connection(connection.profileId()).getApiKey();
  }

  private dev.mikoto2000.rei.modeloptions.ChatPlanAccounts requirePlanAccounts() {
    var accounts = planAccounts.get();
    if (accounts == null) throw new IllegalStateException("ChatGPT account access is unavailable");
    return accounts;
  }

  private String accountRegistration(String account) {
    try {
      var accounts = planAccounts.get();
      return accounts == null ? null : accounts.registration(account);
    } catch (RuntimeException unavailable) {
      throw new IllegalStateException("ChatGPT account registration is unavailable");
    }
  }

  @Override
  @jakarta.annotation.PreDestroy
  public void close() {
    clients.clear();
    modelCache.close();
    localModelCache.close();
  }
}
