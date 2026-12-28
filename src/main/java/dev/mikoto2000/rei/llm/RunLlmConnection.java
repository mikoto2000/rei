package dev.mikoto2000.rei.llm;

import java.util.Map;

/** Credential-free connection accepted by one Run; never a credential container. */
public record RunLlmConnection(
    String profileId,
    boolean named,
    LlmProvider provider,
    LlmAuthentication authentication,
    String accountRef,
    String accountRegistration,
    ResolvedLlmEndpoint endpoint,
    Map<LlmEndpointCapabilities.Capability, LlmEndpointCapabilities.Support> capabilities,
    Map<String, Object> generation,
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        Map<String, String> transport)
    implements dev.mikoto2000.rei.modeloptions.AcceptedRunOptions {
  public RunLlmConnection {
    java.util.Objects.requireNonNull(profileId, "profileId");
    java.util.Objects.requireNonNull(provider, "provider");
    java.util.Objects.requireNonNull(authentication, "authentication");
    java.util.Objects.requireNonNull(endpoint, "endpoint");
    capabilities = Map.copyOf(capabilities);
    generation = RunGenerationSettings.copy(generation);
    transport = RunTransportSettings.copy(transport);
  }

  public RunLlmConnection(
      String profileId,
      boolean named,
      LlmProvider provider,
      LlmAuthentication authentication,
      String accountRef,
      String accountRegistration,
      ResolvedLlmEndpoint endpoint,
      Map<LlmEndpointCapabilities.Capability, LlmEndpointCapabilities.Support> capabilities,
      Map<String, Object> generation) {
    this(
        profileId,
        named,
        provider,
        authentication,
        accountRef,
        accountRegistration,
        endpoint,
        capabilities,
        generation,
        Map.of());
  }

  @Override
  public boolean supportsOutputLimit() {
    return capabilities.get(LlmEndpointCapabilities.Capability.MAX_OUTPUT_TOKENS)
        == LlmEndpointCapabilities.Support.SUPPORTED;
  }

  @Override
  public Map<String, String> inferenceDescription() {
    var values = new java.util.LinkedHashMap<String, String>();
    values.put("endpoint", profileId);
    values.put("provider", provider.name());
    values.put("api", endpoint.apiType().name());
    values.put("authentication", authentication.name());
    values.put("base_url", endpoint.baseUrl());
    values.put("model", java.util.Objects.toString(endpoint.model(), ""));
    if (accountRef != null) values.put("account", accountRef);
    if (accountRegistration != null) values.put("registration", accountRegistration);
    return Map.copyOf(values);
  }

  @Override
  public Integer maxOutputTokens() {
    return endpoint.maxOutputTokens();
  }

  public java.time.Duration requestTimeout() {
    var value = transport.get("request_timeout");
    return value == null ? endpoint.readTimeout() : RunTransportSettings.timeout(value);
  }

  @Override
  public Map<LlmEndpointCapabilities.Capability, LlmEndpointCapabilities.Support> capabilities() {
    return Map.copyOf(capabilities);
  }

  @Override
  public Map<String, Object> generation() {
    return java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(generation));
  }

  @Override
  public Map<String, String> transport() {
    return Map.copyOf(transport);
  }

  @Override
  public String toString() {
    return "RunLlmConnection[profileId=" + profileId + "]";
  }

  public String fingerprint() {
    return fingerprint(true);
  }

  /** Exact replay settings, excluding only the three timeouts. This is not an approval key. */
  @Override
  public String replayFingerprint() {
    return fingerprint(false);
  }

  /**
   * The registered plan binding identifies an account and its subscription resource. A named
   * API-key profile or the legacy configuration alone cannot identify the account charged.
   */
  @Override
  public boolean hasIdentifiedResumeDestination() {
    return named
        && provider == LlmProvider.CHATGPT_PLAN
        && authentication == LlmAuthentication.CHATGPT_OAUTH
        && endpoint.apiType() == LlmApiType.RESPONSES
        && "https://api.openai.com/v1".equals(endpoint.baseUrl())
        && accountRef != null
        && !accountRef.isBlank()
        && accountRegistration != null
        && !accountRegistration.isBlank();
  }

  @Override
  public boolean sameIdentifiedResumeDestination(
      dev.mikoto2000.rei.modeloptions.AcceptedRunOptions options) {
    return options instanceof RunLlmConnection other
        && hasIdentifiedResumeDestination()
        && other.hasIdentifiedResumeDestination()
        && profileId.equals(other.profileId)
        && accountRef.equals(other.accountRef)
        && accountRegistration.equals(other.accountRegistration)
        && endpoint.generation() == other.endpoint.generation()
        && RunTransportSettings.binding(transport)
            .equals(RunTransportSettings.binding(other.transport));
  }

  private String fingerprint(boolean includeTimeouts) {
    var values = new java.util.TreeMap<String, Object>();
    values.put("profileId", profileId);
    values.put("named", named);
    values.put("provider", provider.name());
    values.put("authentication", authentication.name());
    values.put("accountRef", accountRef);
    values.put("accountRegistration", accountRegistration);
    var resolved = new java.util.TreeMap<String, Object>();
    resolved.put("id", endpoint.endpointId());
    resolved.put("generation", endpoint.generation());
    resolved.put("api", endpoint.apiType().name());
    resolved.put("baseUrl", endpoint.baseUrl());
    resolved.put("credentialRef", endpoint.credentialRef());
    resolved.put("model", endpoint.model());
    resolved.put("replay", endpoint.capabilities().reasoningReplay().name());
    resolved.put("maxTools", endpoint.capabilities().maxTools());
    resolved.put(
        "supportedSettings",
        endpoint.capabilities().supportedSettings().stream().map(Enum::name).sorted().toList());
    resolved.put("maxOutputTokens", endpoint.maxOutputTokens());
    resolved.put("temperature", endpoint.temperature());
    if (includeTimeouts) resolved.put("readTimeout", endpoint.readTimeout().toString());
    values.put("endpoint", resolved);
    var effective = new java.util.TreeMap<String, String>();
    capabilities.forEach((name, support) -> effective.put(name.name(), support.name()));
    values.put("capabilities", effective);
    values.put("generation", generation);
    var replayTransport = new java.util.TreeMap<>(transport);
    if (!includeTimeouts) {
      replayTransport.remove("connect_timeout");
      replayTransport.remove("request_timeout");
    }
    values.put("transport", replayTransport);
    try {
      var json =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .enable(
                  com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(json.writeValueAsBytes(values)));
    } catch (java.security.NoSuchAlgorithmException
        | com.fasterxml.jackson.core.JsonProcessingException impossible) {
      throw new IllegalStateException("Run connection identity is unavailable");
    }
  }
}
