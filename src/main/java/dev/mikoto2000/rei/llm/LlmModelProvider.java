package dev.mikoto2000.rei.llm;

import dev.mikoto2000.rei.context.RunCancellationStatus;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventPublisher;
import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import dev.mikoto2000.rei.modeloptions.ResponsesConfigurationException;
import io.micrometer.observation.ObservationRegistry;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 言語モデルモデルを用途や設定に応じて提供する窓口。 */
@Component
public class LlmModelProvider implements dev.mikoto2000.rei.secretary.SecretaryPrivateModel {
  private java.util.function.Supplier<ChatConnectionService> chatConnections = () -> null;

  @Autowired(required = false)
  void setChatConnections(
      org.springframework.beans.factory.ObjectProvider<ChatConnectionService> connections) {
    chatConnections = connections::getIfAvailable;
  }

  /** Null means the caller must retain its explicitly configured feature path. */
  public AuxiliaryChatRequest inheritedChatRequest(
      String feature, org.springframework.ai.model.tool.ToolCallingChatOptions parent) {
    return inheritedChatRequest(feature, parent, false);
  }

  private AuxiliaryChatRequest inheritedChatRequest(
      String feature,
      org.springframework.ai.model.tool.ToolCallingChatOptions parent,
      boolean scoring) {
    var server = resolvedServer(feature);
    if (!LlmFeature.CHAT.equals(feature)
        && server != null
        && (server.hasCustomServer() || server.getModel() != null && !server.getModel().isBlank()))
      return null;
    var connections = chatConnections.get();
    if (connections == null) return null;
    var request =
        scoring ? connections.scoringRequest(parent) : connections.auxiliaryRequest(parent);
    var options = request.options();
    if (LlmFeature.AGENT_SKILLS.equals(feature) && options instanceof OpenAiChatOptions chat)
      options = chat.mutate().streamUsage(true).build();
    if (!LlmFeature.CHAT.equals(feature) && server != null) {
      if (server.getMaxOutputTokens() != null)
        options =
            dev.mikoto2000.rei.modeloptions.ModelOptions.capOutputLimit(
                options, server.getMaxOutputTokens());
      if (server.getTemperature() != null)
        options = options.mutate().temperature(server.getTemperature()).build();
    }
    return new AuxiliaryChatRequest(request.model(), options);
  }

  /** 時間計測。 */
  private dev.mikoto2000.rei.timing.TimingExecution timing;

  /** 用途に応じたモデル利用で使用する時間計測を設定する。 */
  @Autowired(required = false)
  void setTiming(dev.mikoto2000.rei.timing.TimingExecution timing) {
    this.timing = timing;
  }

  private RunCancellationStatus runCancellation = runId -> false;

  @Autowired(required = false)
  void setRunCancellationStatus(RunCancellationStatus runCancellation) {
    this.runCancellation = runCancellation;
  }

  /** 取得記録保存先。 */
  private dev.mikoto2000.rei.llm.capture.CaptureStore captureStore;

  /** 取得記録Customizers。 */
  private java.util.List<
          org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
      captureCustomizers = java.util.List.of();

  /** 取得記録観測内容一覧。 */
  private io.micrometer.observation.ObservationRegistry captureObservations =
      ObservationRegistry.NOOP;

  /** 取得記録Meters。 */
  private io.micrometer.core.instrument.MeterRegistry captureMeters;

  /** 用途に応じたモデル利用に関する設定取得記録を処理する。 */
  @Autowired(required = false)
  void configureCapture(
      dev.mikoto2000.rei.llm.capture.CaptureStore store,
      org.springframework.beans.factory.ObjectProvider<
              org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
          customizers,
      org.springframework.beans.factory.ObjectProvider<
              io.micrometer.observation.ObservationRegistry>
          observations,
      org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry>
          meters) {
    captureStore = store;
    captureCustomizers = customizers.orderedStream().toList();
    captureObservations = observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    captureMeters = meters.getIfAvailable();
  }

  /** 後から状況を確認できるよう、モデルを記録する。 */
  private ChatModel captureModel(ChatModel model, boolean custom) {
    if (captureStore == null || !(model instanceof OpenAiChatModel openAi)) return model;
    var configured =
        custom
            ? java.util.List
                .<org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>of(
                    builder ->
                        builder
                            .interceptor(new ChatStreamTimeoutInterceptor(readTimeout.get()))
                            .interceptor(new ShowUiSdkRequestInterceptor()))
            : captureCustomizers;
    return new CapturingChatModel(
        openAi,
        captureStore,
        configured,
        custom ? ObservationRegistry.NOOP : captureObservations,
        custom ? null : captureMeters);
  }

  /** 既定応答生成に使うモデル。 */
  private final ChatModel defaultChatModel;

  /** この機能の動作設定。 */
  private final java.util.function.Function<String, LlmProperties.Server> featureSettings;

  private final java.util.function.Supplier<java.time.Duration> readTimeout;
  private final java.util.function.IntSupplier defaultOutputTokens;
  private final Integer defaultMaxTools;
  private java.util.List<
          org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
      responsesFixtureCustomizers;
  private Map<String, ResolvedLlmEndpoint> responsesAcceptanceEndpoints;
  private java.util.List<
          org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
      responsesProductionTransport = java.util.List.of();

  /** 実行状況の通知を生成する窓口。 */
  private final AgentEventFactory eventFactory;

  /** 実行状況の通知先。 */
  private final AgentEventPublisher eventPublisher;

  /** キャッシュ。 */
  private final Map<String, ChatModel> cache = new ConcurrentHashMap<>();

  private final Map<String, Optional<DedicatedScoringRoute>> dedicatedScoringRoutes =
      new ConcurrentHashMap<>();

  private final Map<String, java.util.Optional<LlmProperties.Server>> resolvedSettings =
      new ConcurrentHashMap<>();

  private LlmProperties.Server resolvedServer(String feature) {
    return resolvedSettings
        .computeIfAbsent(
            feature, name -> java.util.Optional.ofNullable(featureSettings.apply(name)))
        .orElse(null);
  }

  /** Snapshot shared by model/options construction; contains no API key. */
  public ResolvedLlmEndpoint resolvedEndpoint(String feature) {
    requireAvailableProtocol(feature);
    var server = resolvedServer(feature);
    if (server != null && server.getApi() == LlmApiType.RESPONSES)
      return endpoint(server, model(server, null), feature);
    if (LlmFeature.VOICE_CORRECTION.equals(feature)
        && (server == null || !server.hasCustomServer())) {
      var connection = resolvedServer(LlmFeature.CHAT);
      var options = chatOptions(feature, null);
      var resolved = endpoint(connection, options.getModel(), LlmFeature.CHAT);
      return new ResolvedLlmEndpoint(
          resolved.endpointId(),
          resolved.generation(),
          resolved.apiType(),
          resolved.baseUrl(),
          resolved.credentialRef(),
          resolved.model(),
          resolved.capabilities(),
          options.getMaxCompletionTokens() != null
              ? options.getMaxCompletionTokens()
              : options.getMaxTokens(),
          options.getTemperature(),
          resolved.readTimeout());
    }
    return endpoint(server, model(server, null), feature);
  }

  private ResolvedLlmEndpoint endpoint(LlmProperties.Server server, String model, String feature) {
    boolean custom = server != null && server.hasCustomServer();
    String baseUrl = custom ? OpenAiCompatibleEndpoint.baseUrl(server.getBaseUrl()) : null;
    Double temperature = server == null ? null : server.getTemperature();
    if (!custom
        && defaultChatModel != null
        && defaultChatModel.getOptions() instanceof OpenAiChatOptions defaults) {
      baseUrl = defaults.getBaseUrl();
      if (temperature == null) temperature = defaults.getTemperature();
    }
    var api =
        server == null || server.getApi() == null ? LlmApiType.CHAT_COMPLETIONS : server.getApi();
    if (api == LlmApiType.RESPONSES && server.getReasoningReplay() == null)
      throw new IllegalStateException("Responses replay mode is required");
    return new ResolvedLlmEndpoint(
        custom ? feature : "default",
        server == null ? 1 : server.getEndpointGeneration(),
        api,
        baseUrl,
        custom ? "feature:" + feature : "default",
        model,
        new LlmCapabilities(
            api == LlmApiType.RESPONSES ? server.getReasoningReplay() : ReasoningReplayMode.NONE,
            maxTools(server),
            api == LlmApiType.RESPONSES ? server.getSupportedSettings() : java.util.Set.of()),
        maxOutputTokens(server),
        temperature,
        api == LlmApiType.RESPONSES && responsesFixtureCustomizers == null
            ? ResponsesProductionPolicy.readTimeout(readTimeout.get())
            : readTimeout.get());
  }

  private final Map<String, ModelOutageGuard> outageGuards = new ConcurrentHashMap<>();
  private final java.time.Duration outageCooldown;

  /** Owned transport fixture only; never reachable from configuration or production wiring. */
  static LlmModelProvider forResponsesFixture(
      ChatModel defaults,
      LlmProperties properties,
      java.util.List<org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
          customizers) {
    var provider = new LlmModelProvider(defaults, properties);
    provider.responsesFixtureCustomizers = java.util.List.copyOf(customizers);
    return provider;
  }

  /**
   * Isolated acceptance only; never selected by production Spring wiring or external configuration.
   */
  static LlmModelProvider forResponsesAcceptance(
      ChatModel defaults,
      LlmProperties properties,
      java.util.List<org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
          customizers,
      Map<String, ResolvedLlmEndpoint> accepted) {
    if (accepted == null
        || accepted.isEmpty()
        || customizers == null
        || customizers.isEmpty()
        || accepted.values().stream()
            .anyMatch(endpoint -> endpoint == null || endpoint.apiType() != LlmApiType.RESPONSES))
      throw new IllegalArgumentException(
          "Explicit acceptance endpoints and transport policy required");
    var provider = forResponsesFixture(defaults, properties, customizers);
    provider.responsesAcceptanceEndpoints = Map.copyOf(accepted);
    return provider;
  }

  /**
   * Owned transport fixture retaining the normal production profile gate; no configuration path.
   */
  static LlmModelProvider forResponsesProductionTransport(
      ChatModel defaults,
      LlmProperties properties,
      java.util.List<org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer>
          customizers) {
    if (customizers == null || customizers.isEmpty())
      throw new IllegalArgumentException("Owned production transport fixture required");
    var provider = new LlmModelProvider(defaults, properties);
    provider.responsesProductionTransport = java.util.List.copyOf(customizers);
    return provider;
  }

  /** 用途に応じたモデル利用を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public LlmModelProvider(ChatModel defaultChatModel, LlmProperties properties) {
    this(defaultChatModel, properties, null, null);
  }

  /** 指定された値や利用先を使って、LlmModelProviderを初期化する。 */
  @Autowired
  public LlmModelProvider(
      ChatModel defaultChatModel,
      LlmProperties properties,
      AgentEventFactory eventFactory,
      AgentEventPublisher eventPublisher) {
    this.outageCooldown = properties.getOutageCooldown();
    this.defaultChatModel = defaultChatModel;
    this.featureSettings = feature -> properties.feature(feature);
    var configuredTimeout = properties.getReadTimeout();
    int configuredOutputTokens = properties.getMaxOutputTokens();
    this.readTimeout = () -> configuredTimeout;
    this.defaultOutputTokens = () -> configuredOutputTokens;
    this.defaultMaxTools = properties.getMaxTools();
    this.eventFactory = eventFactory;
    this.eventPublisher = eventPublisher;
  }

  /** 用途に応じたモデル利用で用いる応答生成に使うモデルを返す。 */
  ChatModel decorateRunChatModel(ChatModel model) {
    return eventFactory == null || eventPublisher == null
        ? model
        : new AgentEventChatModel(
            LlmFeature.CHAT,
            model,
            eventFactory,
            eventPublisher,
            timing,
            runCancellation,
            new ModelOutageGuard(java.time.Clock.systemUTC(), outageCooldown));
  }

  /** 用途に応じたモデル利用で用いる応答生成に使うモデルを返す。 */
  public ChatModel chatModel(String feature) {
    requireAvailableProtocol(feature);
    return cache.computeIfAbsent(feature, this::createFeatureModel);
  }

  private void requireAvailableProtocol(String feature) {
    var server = resolvedServer(feature);
    if (LlmFeature.VOICE_CORRECTION.equals(feature)
        && (server == null || !server.hasCustomServer())) {
      if (server != null && server.getApi() == LlmApiType.RESPONSES)
        throw new IllegalStateException("Responses voice correction is unavailable");
      server = resolvedServer(LlmFeature.CHAT);
    }
    if (server != null
        && server.getApi() == LlmApiType.RESPONSES
        && responsesFixtureCustomizers != null) {
      if (responsesAcceptanceEndpoints != null
          && !endpoint(server, model(server, null), feature)
              .equals(responsesAcceptanceEndpoints.get(feature)))
        throw new IllegalStateException("Responses acceptance endpoint does not match approval");
      return;
    }
    if (server != null && server.getApi() == LlmApiType.RESPONSES) {
      ResponsesProductionPolicy.requireConfigured(
          server, endpoint(server, model(server, null), feature), feature);
      return;
    }
    if ((server == null || !server.hasCustomServer() || server.isFallbackToDefault())
        && defaultChatModel != null
        && defaultChatModel.getOptions()
            instanceof org.springframework.ai.openai.responses.OpenAiResponsesChatOptions)
      throw new IllegalStateException(
          "Responses is unavailable until durable agent integration is verified");
  }

  /**
   * 用途に応じたモデル利用で用いる補助エージェント応答生成に使うモデルを返す。
   *
   * <p>Same server/model infrastructure; both primary and fallback must have no ambient tool
   * defaults.
   */
  public ChatModel subAgentChatModel() {
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(defaultChatModel);
    var model = chatModel(LlmFeature.CHAT);
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
    return model;
  }

  /** Explicit definition model; the accepted options must select the same effective endpoint. */
  public ChatModel subAgentChatModel(String model) {
    var configured = subAgentChatModel();
    return configured instanceof ResponsesAdapter responses
        ? responses.forModel(model)
        : configured;
  }

  /**
   * Scoring follows the configured feature or the accepted parent connection without model
   * fallback.
   */
  public AuxiliaryChatRequest scoringRequest(
      String feature, org.springframework.ai.model.tool.ToolCallingChatOptions parent) {
    var server = resolvedServer(feature);
    boolean dedicatedFeature = !LlmFeature.CHAT.equals(feature);
    boolean explicitDedicatedResponses =
        dedicatedFeature && server != null && server.getApi() == LlmApiType.RESPONSES;
    var inherited = explicitDedicatedResponses ? null : inheritedChatRequest(feature, parent, true);
    if (inherited == null && dedicatedFeature) {
      var dedicated =
          dedicatedScoringRoutes.computeIfAbsent(
              feature, name -> Optional.ofNullable(dedicatedScoringRoute(name, server)));
      if (dedicated.isPresent()) {
        var route = dedicated.get();
        return scoringRequest(
            route.model(), route.model().getOptions(), route.endpoint(), route.none());
      }
      if (explicitDedicatedResponses) throw ResponsesConfigurationException.forImportanceScoring();
    }
    var model = inherited == null ? chatModel(feature) : inherited.model();
    var options =
        inherited == null
            ? requestOptions(
                feature,
                LlmFeature.CHAT.equals(feature) && parent != null ? parent.getModel() : null,
                false)
            : inherited.options();
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
    var context = new java.util.HashMap<String, Object>();
    if (options.getToolContext() != null) context.putAll(options.getToolContext());
    var bound = context.get(ResolvedLlmEndpoint.CONTEXT_KEY);
    var endpoint = bound instanceof ResolvedLlmEndpoint value ? value : resolvedEndpoint(feature);
    boolean none = false;
    var captured =
        context.get(dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY);
    if (captured instanceof RunLlmConnection connection) {
      none =
          connection.endpoint().equals(endpoint)
              && connection.capabilities().get(LlmEndpointCapabilities.Capability.REASONING_NONE)
                  == LlmEndpointCapabilities.Support.SUPPORTED;
    } else if (server != null && java.util.Objects.equals(server.getModel(), options.getModel())) {
      none =
          LlmEndpointCapabilities.resolve(
                      server,
                      LlmProvider.OPENAI_API,
                      endpoint.apiType(),
                      defaultMaxTools,
                      feature,
                      false)
                  .effective()
                  .get(LlmEndpointCapabilities.Capability.REASONING_NONE)
              == LlmEndpointCapabilities.Support.SUPPORTED;
    }
    return scoringRequest(model, options, endpoint, none);
  }

  private static AuxiliaryChatRequest scoringRequest(
      ChatModel model,
      org.springframework.ai.model.tool.ToolCallingChatOptions options,
      ResolvedLlmEndpoint endpoint,
      boolean none) {
    var context = new java.util.HashMap<String, Object>();
    if (options.getToolContext() != null) context.putAll(options.getToolContext());
    context.put(ImportanceScoringPermit.KEY, new ImportanceScoringPermit(endpoint, none));
    if (options
        instanceof org.springframework.ai.openai.responses.OpenAiResponsesChatOptions responses) {
      var builder = responses.mutate();
      builder.reasoningEffort(none ? "none" : responses.getReasoningEffort());
      builder.toolContext(null);
      builder.toolContext(context);
      options = builder.build();
    } else options = options.mutate().toolContext(null).toolContext(context).build();
    return new AuxiliaryChatRequest(model, options);
  }

  private record DedicatedScoringRoute(
      ResponsesAdapter model, ResolvedLlmEndpoint endpoint, boolean none) {}

  private DedicatedScoringRoute dedicatedScoringRoute(String feature, LlmProperties.Server source) {
    if (source == null
        || source.getReasoningReplay() == null
        || !RunLlmConnectionFactory.declaresResponses(source.getServerCapabilities())) return null;
    boolean explicitModel = source.getModel() != null && !source.getModel().isBlank();
    if (source.getApi() == LlmApiType.RESPONSES && (!source.hasCustomServer() || !explicitModel))
      return null;
    String model = model(source, null);
    var declarations = model == null ? null : source.getModelCapabilitiesByName().get(model);
    if (declarations == null && java.util.Objects.equals(model, source.getModel()))
      declarations = source.getModelCapabilities();
    if (declarations == null || !RunLlmConnectionFactory.declaresResponses(declarations))
      return null;

    var route = source.copy();
    if (!route.hasCustomServer()) {
      if (!explicitModel
          || LlmFeature.VOICE_CORRECTION.equals(feature)
          || !(defaultChatModel instanceof OpenAiChatModel openAi)
          || !canUseDefaultScoringConnection(openAi.getOptions())) return null;
      var defaults = openAi.getOptions();
      route.setBaseUrl(defaults.getBaseUrl());
      route.setApiKey(defaults.getApiKey());
      if (route.getTemperature() == null) route.setTemperature(defaults.getTemperature());
    }
    route.setModel(model);
    route.setApi(LlmApiType.RESPONSES);
    route.setModelCapabilities(declarations);
    var endpoint = endpoint(route, model, feature);
    try {
      var provider = LlmProvider.configured(route.getProvider(), feature);
      var auth = LlmAuthentication.resolve(route, provider, false, feature);
      if (provider == LlmProvider.CHATGPT_PLAN
          || route.getAccountRef() != null
          || auth != LlmAuthentication.API_KEY && auth != LlmAuthentication.LEGACY) return null;
      ResponsesProductionPolicy.requireScoringConfiguration(route, endpoint, feature);
    } catch (ResponsesConfigurationException | IllegalArgumentException unsupported) {
      return null;
    }
    boolean none =
        LlmEndpointCapabilities.resolve(
                    route,
                    LlmProvider.OPENAI_API,
                    LlmApiType.RESPONSES,
                    defaultMaxTools,
                    feature,
                    false)
                .effective()
                .get(LlmEndpointCapabilities.Capability.REASONING_NONE)
            == LlmEndpointCapabilities.Support.SUPPORTED;
    return new DedicatedScoringRoute(
        ResponsesAdapter.createForScoring(
            endpoint, responsesOptions(route, endpoint, true), responsesProductionTransport),
        endpoint,
        none);
  }

  private static boolean canUseDefaultScoringConnection(OpenAiChatOptions options) {
    var headers = options.getCustomHeaders();
    return "https://api.openai.com/v1".equals(options.getBaseUrl())
        && options.getCredential() == null
        && options.getDeploymentName() == null
        && !options.isMicrosoftFoundry()
        && options.getProxy() == null
        && options.getOrganizationId() == null
        && (headers == null || headers.isEmpty());
  }

  /** Resolve child options only after the caller has assigned the child's own scope. */
  public java.util.function.BiFunction<
          String,
          dev.mikoto2000.rei.tooldelivery.ReadingRun,
          org.springframework.ai.model.tool.ToolCallingChatOptions>
      subAgentOptionsFactory(java.util.function.Supplier<String> selectedModel) {
    return (model, owner) -> {
      var resolved = subAgentChatModel(model).getOptions();
      if (resolved
          instanceof org.springframework.ai.openai.responses.OpenAiResponsesChatOptions options)
        return bindRunOptions(options, owner);
      var options = requestOptions(LlmFeature.CHAT, selectedModel.get(), false, owner);
      return model == null ? options : options.mutate().model(model).build();
    };
  }

  /**
   * 用途に応じたモデル利用で用いる記憶応答生成に使うモデルを返す。
   *
   * <p>Memory extraction has no tools, including fallback model defaults.
   */
  public ChatModel memoryChatModel() {
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(defaultChatModel);
    var model = chatModel(LlmFeature.MEMORY);
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
    return model;
  }

  /** Isolated extraction validates both the selected endpoint and any default fallback. */
  public ChatModel isolatedChatModel(String feature) {
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(defaultChatModel);
    if (LlmFeature.AUTONOMOUS_BLUESKY.equals(feature)) {
      var server = resolvedServer(feature);
      if (server == null || !server.hasCustomServer() || server.isFallbackToDefault())
        AutonomousModelDefaults.requirePublicOnly(defaultChatModel);
    }
    var model = chatModel(feature);
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
    return model;
  }

  /** 新たな対象を利用できるよう、機能モデルを作成する。 */
  private ChatModel createFeatureModel(String feature) {
    var nativeServer = resolvedServer(feature);
    if (nativeServer != null && nativeServer.getApi() == LlmApiType.RESPONSES) {
      if (!nativeServer.hasCustomServer()
          || nativeServer.getModel() == null
          || nativeServer.getModel().isBlank()
          || nativeServer.isFallbackToDefault())
        throw new IllegalStateException(
            "Responses requires an explicit endpoint/model without fallback");
      var endpoint = resolvedEndpoint(feature);
      var host = java.net.URI.create(endpoint.baseUrl()).getHost();
      boolean production = responsesFixtureCustomizers == null;
      if (!production
          && responsesAcceptanceEndpoints == null
          && (host == null
              || !(host.endsWith(".invalid")
                  || java.util.Set.of("localhost", "127.0.0.1", "::1", "[::1]").contains(host))))
        throw new IllegalStateException("Responses fixture endpoint must be owned locally");
      return ResponsesAdapter.create(
          endpoint,
          responsesOptions(nativeServer, endpoint, production),
          production ? responsesProductionTransport : responsesFixtureCustomizers,
          production);
    }
    if (LlmFeature.VOICE_CORRECTION.equals(feature)) {
      // An explicitly selected correction endpoint must never fall back to a different remote
      // server.
      // Reuse CHAT connection settings when no correction endpoint is configured, without its
      // capture wrapper.
      var server = resolvedServer(feature);
      if (server == null || !server.hasCustomServer()) server = resolvedServer(LlmFeature.CHAT);
      var model =
          server != null && server.hasCustomServer()
              ? createOpenAiCompatibleChatModel(server)
              : defaultChatModel;
      dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
      return model; // No Agent lifecycle exception publishing (may contain request/response text).
    }
    if (LlmFeature.COMPUTER_USE.equals(feature)
        || LlmFeature.COMPUTER_USE_PLANNER.equals(feature)
        || LlmFeature.ACTIVITY.equals(feature)
        || LlmFeature.ACTIVITY_BEHAVIOR.equals(feature))
      dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(defaultChatModel);
    LlmProperties.Server server = resolvedServer(feature);
    ChatModel model =
        LlmFeature.CHAT.equals(feature) ? captureModel(defaultChatModel, false) : defaultChatModel;
    if (server != null && server.hasCustomServer()) {
      ChatModel primary = createOpenAiCompatibleChatModel(server);
      if (LlmFeature.CHAT.equals(feature)) primary = captureModel(primary, true);
      model =
          (!server.isFallbackToDefault()
                  || LlmFeature.COMPUTER_USE.equals(feature)
                  || LlmFeature.COMPUTER_USE_PLANNER.equals(feature)
                  || LlmFeature.ACTIVITY.equals(feature)
                  || LlmFeature.ACTIVITY_BEHAVIOR.equals(feature))
              ? primary
              : new FallbackChatModel(feature, primary, model, primary.getOptions().getModel());
    }
    // Public-only generation must not publish request/response bodies through Agent events.
    if (LlmFeature.AUTONOMOUS_BLUESKY.equals(feature)) return model;
    return eventFactory == null || eventPublisher == null
        ? model
        : new AgentEventChatModel(
            feature,
            model,
            eventFactory,
            eventPublisher,
            timing,
            runCancellation,
            outageGuards.computeIfAbsent(
                (server != null && server.hasCustomServer() ? server.getBaseUrl() : "default")
                    + "\n"
                    + model(feature, null),
                key -> new ModelOutageGuard(java.time.Clock.systemUTC(), outageCooldown)));
  }

  private static org.springframework.ai.openai.responses.OpenAiResponsesChatOptions
      responsesOptions(
          LlmProperties.Server server, ResolvedLlmEndpoint endpoint, boolean production) {
    var builder = org.springframework.ai.openai.responses.OpenAiResponsesChatOptions.builder();
    builder.baseUrl(endpoint.baseUrl());
    builder.apiKey(server.getApiKey() == null ? "fixture-key" : server.getApiKey());
    builder.model(endpoint.model());
    builder.temperature(endpoint.temperature());
    builder.maxOutputTokens(endpoint.maxOutputTokens());
    builder.maxRetries(0);
    builder.timeout(endpoint.readTimeout());
    builder.strict(false);
    if (production) builder.reasoningEffort("low").serviceTier("default");
    var context = new java.util.HashMap<String, Object>();
    context.put(ResolvedLlmEndpoint.CONTEXT_KEY, endpoint);
    if (endpoint.capabilities().maxTools() != null)
      context.put(LlmCapabilities.MAX_TOOLS_CONTEXT_KEY, endpoint.capabilities().maxTools());
    builder.toolContext(context);
    return builder.build();
  }

  /** 用途に応じたモデル利用で用いるモデルを返す。 */
  public String model(String feature, String defaultModel) {
    return model(resolvedServer(feature), defaultModel);
  }

  private String model(LlmProperties.Server server, String defaultModel) {
    if (server == null || server.getModel() == null || server.getModel().isBlank()) {
      return defaultModel != null && !defaultModel.isBlank()
          ? defaultModel
          : configuredDefaultModel();
    }
    return server.getModel();
  }

  /** 用途に応じたモデル利用で用いる音声補正応答生成に使うモデルを返す。 */
  public ChatModel voiceCorrectionChatModel() {
    var model = chatModel(LlmFeature.VOICE_CORRECTION);
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
    return model;
  }

  /** 用途に応じたモデル利用で用いる画面操作利用応答生成に使うモデルを返す。 */
  public ChatModel computerUseChatModel() {
    var model = chatModel(LlmFeature.COMPUTER_USE);
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
    return model;
  }

  @Autowired
  private org.springframework.beans.factory.ObjectProvider<
          dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
      modelPayloads;

  void configureModelMessagePayloads(
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
          payloads) {
    modelPayloads = payloads;
  }

  /** Accepted Run options; no provider state is added to the public Run context. */
  public org.springframework.ai.model.tool.ToolCallingChatOptions requestOptions(
      String feature,
      String selected,
      boolean streamUsage,
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    return bindRunOptions(requestOptions(feature, selected, streamUsage), owner);
  }

  /** Shared protected input ownership; legacy Chat Completions keeps its existing path. */
  org.springframework.ai.model.tool.ToolCallingChatOptions bindRunOptions(
      org.springframework.ai.model.tool.ToolCallingChatOptions options,
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    var context = new java.util.HashMap<String, Object>();
    if (options.getToolContext() != null) context.putAll(options.getToolContext());
    var captured =
        context.get(dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY);
    if (captured != null && !(captured instanceof RunLlmConnection))
      throw new IllegalStateException("Accepted Run connection is unavailable");
    boolean responses =
        options instanceof org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
    var connection = (RunLlmConnection) captured;
    boolean named = connection != null && connection.named();
    if (!responses && !named) return options;
    if (!(context.get(ResolvedLlmEndpoint.CONTEXT_KEY) instanceof ResolvedLlmEndpoint endpoint)
        || endpoint.apiType() != (responses ? LlmApiType.RESPONSES : LlmApiType.CHAT_COMPLETIONS))
      throw new IllegalStateException("Native Run endpoint snapshot is unavailable");
    for (String key :
        java.util.List.of(
            ResponsesReasoningReplay.OWNER_CONTEXT_KEY,
            dev.mikoto2000.rei.modeloptions.ModelOptions.PREPARATION_CONTEXT_KEY,
            dev.mikoto2000.rei.modeloptions.ModelOptions.SINGLE_REQUEST_CONTEXT_KEY,
            dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
            dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
            dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.HISTORY_GRANT_CONTEXT_KEY))
      if (context.containsKey(key))
        throw new IllegalStateException("Native Run options must not inherit protocol authority");
    if (modelPayloads == null)
      throw new IllegalStateException("Native model payload storage is unavailable");
    var exchange = modelPayloads.getObject().newExchange(owner);
    context.put(
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
        new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin(
            exchange.ownerKey(), ResponsesReasoningReplay.identity(options, endpoint)));
    context.put(
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY, exchange);
    return options.mutate().toolContext(null).toolContext(context).build();
  }

  /** Native request options; production availability is checked by the existing provider gate. */
  public org.springframework.ai.model.tool.ToolCallingChatOptions requestOptions(
      String feature, String defaultModel, boolean streamUsage) {
    requireAvailableProtocol(feature);
    var server = resolvedServer(feature);
    if (server != null && server.getApi() == LlmApiType.RESPONSES) {
      if (!(chatModel(feature).getOptions()
          instanceof org.springframework.ai.openai.responses.OpenAiResponsesChatOptions options))
        throw new IllegalStateException("Responses native request options are unavailable");
      return options.mutate().build();
    }
    return chatOptions(feature, defaultModel, streamUsage);
  }

  /** 用途に応じたモデル利用で用いるチャット選択可能な設定を返す。 */
  public OpenAiChatOptions chatOptions(String feature, String defaultModel) {
    return chatOptions(feature, defaultModel, false);
  }

  /** 用途に応じたモデル利用で用いるチャット選択可能な設定を返す。 */
  public OpenAiChatOptions chatOptions(String feature, String defaultModel, boolean streamUsage) {
    requireAvailableProtocol(feature);
    OpenAiChatOptions.Builder options = chatOptionsBuilder(feature, defaultModel);
    if (streamUsage) {
      options.streamUsage(true);
    }
    // Rei owns retry admission and Run/Goal accounting; an SDK-internal replay is invisible.
    return options.maxRetries(0).build();
  }

  @Override
  public dev.mikoto2000.rei.secretary.SecretaryPrivateModel.Descriptor
      privateSecretaryDescriptor() {
    return privateSecretaryDescriptor(featureSettings.apply("secretary-reply"));
  }

  private dev.mikoto2000.rei.secretary.SecretaryPrivateModel.Descriptor privateSecretaryDescriptor(
      LlmProperties.Server server) {
    if (server == null
        || !server.hasCustomServer()
        || server.getApi() == LlmApiType.RESPONSES
        || server.getModel() == null
        || server.getModel().isBlank()) return null;
    try {
      var uri = java.net.URI.create(server.getBaseUrl()).normalize();
      if (uri.getUserInfo() != null
          || uri.getQuery() != null
          || uri.getFragment() != null
          || uri.getHost() == null) return null;
      boolean local =
          java.util.Set.of("localhost", "127.0.0.1", "[::1]", "::1").contains(uri.getHost());
      if (!"https".equals(uri.getScheme()) && !(local && "http".equals(uri.getScheme())))
        return null;
      String endpoint = uri.toASCIIString();
      String identity =
          endpoint
              + "\n"
              + server.getModel()
              + "\n"
              + server.getApiKey()
              + "\n"
              + server.getTemperature()
              + "\n"
              + server.getMaxOutputTokens();
      String fingerprint =
          java.util.HexFormat.of()
              .formatHex(
                  java.security.MessageDigest.getInstance("SHA-256")
                      .digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      return new dev.mikoto2000.rei.secretary.SecretaryPrivateModel.Descriptor(
          endpoint, fingerprint);
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private final Map<String, ChatModel> privateSecretaryModels = new ConcurrentHashMap<>();
  private final Object privateSecretaryModelLock = new Object();

  /** No capture, fallback, memory advisors, observations or tool callbacks for private evidence. */
  public ChatModel privateSecretaryModel(String expectedFingerprint) {
    synchronized (privateSecretaryModelLock) {
      var server = featureSettings.apply("secretary-reply");
      var descriptor = privateSecretaryDescriptor(server);
      if (descriptor == null || !descriptor.fingerprint().equals(expectedFingerprint))
        throw new IllegalStateException("Private model configuration changed or unavailable");
      if (privateSecretaryModels.containsKey(expectedFingerprint))
        return privateSecretaryModels.get(expectedFingerprint);
      if (!privateSecretaryModels.isEmpty())
        throw new IllegalStateException("Private model changes require restarting the application");
      var options =
          chatOptionsBuilder(server, server.getModel())
              .maxRetries(0)
              .timeout(java.time.Duration.ofSeconds(45))
              .baseUrl(OpenAiCompatibleEndpoint.baseUrl(server.getBaseUrl()))
              .apiKey(
                  server.getApiKey() == null || server.getApiKey().isBlank()
                      ? "dummy-key"
                      : server.getApiKey())
              .build();
      var model =
          OpenAiChatModel.builder()
              .options(options)
              .observationRegistry(ObservationRegistry.NOOP)
              .build();
      dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoDefaultTools(model);
      privateSecretaryModels.put(expectedFingerprint, model);
      return model;
    }
  }

  /** 新たな対象を利用できるよう、開始AI互換応答生成に使うモデルを作成する。 */
  private ChatModel createOpenAiCompatibleChatModel(LlmProperties.Server server) {
    OpenAiChatOptions options =
        chatOptionsBuilder(server, modelForServer(server))
            .maxRetries(0)
            .baseUrl(OpenAiCompatibleEndpoint.baseUrl(server.getBaseUrl()))
            .apiKey(
                server.getApiKey() == null || server.getApiKey().isBlank()
                    ? "dummy-key"
                    : server.getApiKey())
            .build();
    return OpenAiChatModel.builder()
        .options(options)
        .httpClientBuilderCustomizer(builder ->
            builder
                .interceptor(new ChatStreamTimeoutInterceptor(readTimeout.get()))
                .interceptor(new ShowUiSdkRequestInterceptor()))
        .observationRegistry(ObservationRegistry.NOOP)
        .build();
  }

  /** 用途に応じたモデル利用で用いる設定済み既定モデルを返す。 */
  private String configuredDefaultModel() {
    return defaultChatModel == null || defaultChatModel.getOptions() == null
        ? null
        : defaultChatModel.getOptions().getModel();
  }

  /** 用途に応じたモデル利用で用いるモデル対象サーバーを返す。 */
  private String modelForServer(LlmProperties.Server server) {
    return server.getModel() == null || server.getModel().isBlank()
        ? configuredDefaultModel()
        : server.getModel();
  }

  /** 用途に応じたモデル利用で用いるチャット選択可能な設定組み立てを返す。 */
  private OpenAiChatOptions.Builder chatOptionsBuilder(String feature, String defaultModel) {
    if (LlmFeature.VOICE_CORRECTION.equals(feature)) {
      var correction = resolvedServer(feature);
      var connection =
          correction != null && correction.hasCustomServer()
              ? correction
              : resolvedServer(LlmFeature.CHAT);
      var options =
          connection != null && connection.hasCustomServer()
              ? chatOptionsBuilder(connection, modelForServer(connection))
                  .baseUrl(OpenAiCompatibleEndpoint.baseUrl(connection.getBaseUrl()))
                  .apiKey(
                      connection.getApiKey() == null || connection.getApiKey().isBlank()
                          ? "dummy-key"
                          : connection.getApiKey())
              : OpenAiChatOptions.builder().combineWith(defaultChatModel.getOptions().mutate());
      if (correction != null && correction.getModel() != null && !correction.getModel().isBlank())
        options.model(correction.getModel());
      if (correction != null && correction.getTemperature() != null)
        options.temperature(correction.getTemperature());
      return options;
    }
    LlmProperties.Server server = resolvedServer(feature);
    var defaults =
        (server == null || !server.hasCustomServer()) && defaultChatModel != null
            ? defaultChatModel.getOptions()
            : null;
    return new ChatCompletionsAdapter()
        .withDefaults(endpoint(server, model(server, defaultModel), feature), defaults);
  }

  /** 用途に応じたモデル利用で用いる最大出力トークン数を返す。 */
  private Integer maxOutputTokens(LlmProperties.Server server) {
    return server != null && server.getMaxOutputTokens() != null
        ? server.getMaxOutputTokens()
        : defaultOutputTokens.getAsInt();
  }

  private Integer maxTools(LlmProperties.Server server) {
    return LlmCapabilities.resolveToolLimit(server, defaultMaxTools);
  }

  /** 用途に応じたモデル利用で用いるチャット選択可能な設定組み立てを返す。 */
  private OpenAiChatOptions.Builder chatOptionsBuilder(LlmProperties.Server server, String model) {
    return new ChatCompletionsAdapter().options(endpoint(server, model, "custom")).mutate();
  }
}
