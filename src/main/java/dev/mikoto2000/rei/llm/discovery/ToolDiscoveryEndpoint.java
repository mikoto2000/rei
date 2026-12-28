package dev.mikoto2000.rei.llm.discovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.mikoto2000.rei.core.chat.AgentRunContext.Mode;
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
    String model, Mode mode, boolean openAi, String baseUrl, Duration timeout) {
  private static final int DIAGNOSTICS_VERSION = 1;
  private static final Pattern SALT = Pattern.compile("[0-9a-f]{32}");
  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

  static ToolDiscoveryEndpoint from(ChatOptions options, Mode mode) {
    Objects.requireNonNull(options, "Explicit model options required");
    String model = Objects.toString(options.getModel(), "");
    if (options instanceof OpenAiChatOptions chat) {
      return new ToolDiscoveryEndpoint(
          model, mode, true, Objects.toString(chat.getBaseUrl(), ""), chat.getTimeout());
    }
    return new ToolDiscoveryEndpoint(model, mode, false, "", null);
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

    Mode savedMode;
    Duration savedTimeout;
    try {
      savedMode = Mode.valueOf(savedModeName);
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
