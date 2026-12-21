package dev.mikoto2000.rei.modelmessage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.part.TextPart;

/** Host-authored display evidence, with no native response parts or execution authority. */
public final class HistoricalConversationQuote {
  public static final String SOURCE_METADATA = "rei.recentHistorySources";
  private static final String HEADER = "Historical conversation record:\n";
  private static final Pattern SOURCE =
      Pattern.compile("(?:turn:[0-9]+:(?:user|assistant)|log:[1-9][0-9]*)");
  private static final ObjectMapper JSON =
      new ObjectMapper(
              com.fasterxml.jackson.core.JsonFactory.builder()
                  .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private HistoricalConversationQuote() {}

  public static AssistantMessage create(
      String source, String speaker, String timestamp, String text) {
    var fields = JSON.createObjectNode();
    if (!source.equals("legacy")) fields.put("source", source);
    fields.put("speaker", speaker);
    if (!source.equals("legacy")) fields.put("timestamp", timestamp);
    fields.put("excerpt", text);
    return AssistantMessage.builder()
        .content(HEADER + fields)
        .properties(Map.of(SOURCE_METADATA, source))
        .build();
  }

  /** Called only for the leading evidence in a checkpoint loaded through protected references. */
  static boolean isCheckpointPrefixQuote(Message message) {
    if (!(message instanceof AssistantMessage assistant)
        || !(assistant.getMetadata().get(SOURCE_METADATA) instanceof String source)
        || assistant.getMetadata().keySet().stream()
            .anyMatch(key -> !SOURCE_METADATA.equals(key) && !"messageType".equals(key))
        || assistant.getParts().size() != 1
        || !(assistant.getParts().getFirst() instanceof TextPart text)
        || text.payload() != null
        || !text.attributes().isEmpty()
        || text.text() == null
        || !text.text().startsWith(HEADER)) return false;
    try {
      var fields = JSON.readTree(text.text().substring(HEADER.length()));
      if (fields == null
          || !fields.isObject()
          || !fields.path("speaker").isTextual()
          || fields.path("speaker").asText().isBlank()
          || !fields.path("excerpt").isTextual()) return false;
      if ("legacy".equals(source))
        return fields.size() == 2
            && java.util.Set.of("user", "assistant").contains(fields.path("speaker").asText());
      return fields.size() == 4
          && SOURCE.matcher(source).matches()
          && fields.path("source").isTextual()
          && source.equals(fields.path("source").asText())
          && fields.path("timestamp").isTextual();
    } catch (JsonProcessingException malformed) {
      return false;
    }
  }
}
