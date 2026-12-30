package dev.mikoto2000.rei.llm.discovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;

/** Inputs to the existing discovery compatibility check. */
record ToolDiscoveryEndpoint(
    String model,
    Enum<?> mode,
    boolean openAi,
    String baseUrl,
    Duration timeout,
    String replayBinding) {
  ToolDiscoveryEndpoint(
      String model, Enum<?> mode, boolean openAi, String baseUrl, Duration timeout) {
    this(model, mode, openAi, baseUrl, timeout, null);
  }

  private static final int DIAGNOSTICS_VERSION = 1;
  private static final Pattern SALT = Pattern.compile("[0-9a-f]{32}");
  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

  static ToolDiscoveryEndpoint from(ChatOptions options, Enum<?> mode) {
    String model = Objects.toString(options.getModel(), "");
    String replayBinding = null;
    boolean openAi = options instanceof OpenAiChatOptions;
    var chat = openAi ? (OpenAiChatOptions) options : null;
    String baseUrl = chat == null ? "" : Objects.toString(chat.getBaseUrl(), "");
    var toolContext =
        options instanceof org.springframework.ai.model.tool.ToolCallingChatOptions tool
            ? tool.getToolContext()
            : null;
    if (toolContext != null
        && toolContext.get(dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.llm.RunLlmConnection connection) {
      if (!model.equals(connection.endpoint().model())
          || !baseUrl.isBlank() && !Objects.equals(baseUrl, connection.endpoint().baseUrl()))
        throw new IllegalStateException("Discovery options disagree with accepted Run connection");
      replayBinding = replayBinding(connection, mode);
    }
    return new ToolDiscoveryEndpoint(
        model, mode, openAi, baseUrl, chat == null ? null : chat.getTimeout(), replayBinding);
  }

  static ToolDiscoveryEndpoint forCheckpoint(
      dev.mikoto2000.rei.llm.RunLlmConnection connection, Enum<?> mode) {
    boolean chat =
        connection.endpoint().apiType() == dev.mikoto2000.rei.llm.LlmApiType.CHAT_COMPLETIONS;
    return new ToolDiscoveryEndpoint(
        connection.endpoint().model(),
        mode,
        chat,
        "",
        chat ? connection.requestTimeout() : null,
        replayBinding(connection, mode));
  }

  private static String replayBinding(
      dev.mikoto2000.rei.llm.RunLlmConnection connection, Enum<?> mode) {
    return "v1:" + ToolDiscovery.hash(connection.replayFingerprint() + "|" + mode.name());
  }

  boolean matches(ToolDiscoveryStore.Saved saved) {
    return saved.replayBinding() == null
        ? saved.endpoint().equals(fingerprint())
        : saved.replayBinding().equals(replayBinding);
  }

  String fingerprint() {
    // Keep the composition used by previously saved discovery metadata.
    String connection =
        openAi ? model + "|" + baseUrl + "|" + Objects.toString(timeout, "") : model;
    return ToolDiscovery.hash(connection + "|" + mode);
  }

  JsonNode diagnostics() {
    String salt = UUID.randomUUID().toString().replace("-", "");
    return JsonNodeFactory.instance
        .objectNode()
        .put("version", DIAGNOSTICS_VERSION)
        .put("salt", salt)
        .put("modelDigest", digest(salt, "model", model))
        .put("mode", mode.name())
        .put("openAi", openAi)
        .put("baseUrlDigest", digest(salt, "baseUrl", baseUrl))
        .put("timeout", Objects.toString(timeout, null));
  }

  List<String> changesFrom(JsonNode saved) {
    if (saved == null
        || !saved.path("version").isInt()
        || saved.path("version").intValue() != DIAGNOSTICS_VERSION) {
      return List.of();
    }
    String salt = saved.path("salt").textValue();
    String modelDigest = saved.path("modelDigest").textValue();
    String baseUrlDigest = saved.path("baseUrlDigest").textValue();
    String savedModeName = saved.path("mode").textValue();
    var savedOpenAi = saved.path("openAi");
    var savedTimeoutNode = saved.path("timeout");
    if (salt == null
        || !SALT.matcher(salt).matches()
        || modelDigest == null
        || !DIGEST.matcher(modelDigest).matches()
        || baseUrlDigest == null
        || !DIGEST.matcher(baseUrlDigest).matches()
        || savedModeName == null
        || !savedOpenAi.isBoolean()
        || !(savedTimeoutNode.isNull() || savedTimeoutNode.isTextual())) {
      return List.of();
    }

    Enum<?> savedMode;
    Duration savedTimeout;
    try {
      savedMode = Enum.valueOf(mode.getDeclaringClass(), savedModeName);
      savedTimeout =
          savedTimeoutNode.isNull() ? null : Duration.parse(savedTimeoutNode.textValue());
    } catch (IllegalArgumentException | DateTimeParseException invalid) {
      return List.of();
    }
    if (!savedOpenAi.booleanValue()
        && (savedTimeout != null || !baseUrlDigest.equals(digest(salt, "baseUrl", "")))) {
      return List.of();
    }

    var changes = new ArrayList<String>();
    if (!modelDigest.equals(digest(salt, "model", model))) changes.add("model");
    if (savedMode != mode) changes.add("mode (saved=" + savedMode + ", current=" + mode + ")");
    if (savedOpenAi.booleanValue() != openAi) changes.add("OpenAI options availability");
    if (!baseUrlDigest.equals(digest(salt, "baseUrl", baseUrl))) changes.add("baseUrl");
    if (!Objects.equals(savedTimeout, timeout)) {
      changes.add(
          "timeout (saved="
              + Objects.toString(savedTimeout, "unset")
              + ", current="
              + Objects.toString(timeout, "unset")
              + ")");
    }
    return changes;
  }

  private static String digest(String salt, String field, String value) {
    return ToolDiscovery.hash(salt + "|" + field + "|" + value);
  }
}
