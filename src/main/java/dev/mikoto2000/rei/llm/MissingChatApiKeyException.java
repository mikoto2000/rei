package dev.mikoto2000.rei.llm;

import dev.mikoto2000.rei.launcher.StartupDiagnostic;

/** A chat endpoint requires a credential that could not be resolved from configuration. */
public final class MissingChatApiKeyException extends IllegalArgumentException {
  @java.io.Serial private static final long serialVersionUID = 1L;
  static final String CHAT = "rei.llm.features.chat";
  static final String ENDPOINT_PREFIX = CHAT + ".endpoints.";
  private final String endpoint;

  MissingChatApiKeyException(String endpoint) {
    super(
        (endpoint == null ? CHAT : ENDPOINT_PREFIX + endpoint)
            + ".api-key: must be configured for api-key authentication");
    if (endpoint != null && !StartupDiagnostic.isEndpointName(endpoint))
      throw new IllegalArgumentException("Invalid chat endpoint name");
    this.endpoint = endpoint;
  }

  public String endpoint() {
    return endpoint;
  }
}
