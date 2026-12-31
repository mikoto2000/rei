package dev.mikoto2000.rei.core.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.toolcontract.HandoffTextSafety;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.chat.messages.Message;

/** A handoff grant requires a bounded, complete human-readable view of the exact input. */
final class HandoffInferenceReview {
  private static final int MAX_PREVIEW_BYTES = 64 * 1024;
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Set<String> PARTS = Set.of("text", "tool_call", "tool_result");

  static void verify(
      Map<String, String> destination,
      List<Message> messages,
      List<ApprovalContinuationStore.InferenceTool> tools) {
    if (destination == null
        || !destination
            .keySet()
            .containsAll(
                Set.of("endpoint", "provider", "api", "authentication", "base_url", "model"))
        || messages.isEmpty()) throw unavailable();
    try {
      var body = JSON.createArrayNode();
      var codec = new dev.mikoto2000.rei.modelmessage.ModelMessageCodec();
      int messageBytes = 0;
      for (var message : messages) {
        var encoded = codec.encode(message);
        if (encoded.length > MAX_PREVIEW_BYTES - messageBytes) throw unavailable();
        messageBytes += encoded.length;
        var node = JSON.readTree(encoded);
        var parts = node.path("parts");
        if (!parts.isArray() || parts.isEmpty()) throw unavailable();
        for (var part : parts)
          if (!PARTS.contains(part.path("type").asText())
              || part.has("payload")
              || !part.path("attributes").isEmpty()) throw unavailable();
        body.add(node);
      }
      var preview = JSON.createObjectNode();
      preview.set("messages", body);
      preview.set("destination", JSON.valueToTree(destination));
      preview.set("tools", JSON.valueToTree(tools));
      if (JSON.writeValueAsBytes(preview).length > MAX_PREVIEW_BYTES) throw unavailable();
      scan(preview);
    } catch (java.io.IOException invalid) {
      throw unavailable();
    }
  }

  private static void scan(JsonNode node) {
    if (node.isTextual()) HandoffTextSafety.requireSafe(node.textValue());
    if (node.isObject())
      node.properties().forEach(property -> HandoffTextSafety.requireSafe(property.getKey()));
    if (node.isContainerNode()) node.forEach(HandoffInferenceReview::scan);
  }

  static IllegalArgumentException unavailable() {
    return new IllegalArgumentException("送信先と入力の全体を安全に確認できないため、引き継ぎの送信を停止しました。");
  }

  private HandoffInferenceReview() {}
}
