package dev.mikoto2000.rei.core.contextbudget;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** No coercion, prose, unknown fields, duplicate fields, duplicate IDs or partial results. */
public final class ScoreResponseValidator {
  private static final ObjectMapper JSON =
      new ObjectMapper()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private ScoreResponseValidator() {}

  public static Map<String, Integer> validate(String response, List<ContextBlock> candidates) {
    try {
      if (response == null || response.length() > 4 * 1024 * 1024) throw invalid();
      Set<String> expected = candidates.stream().map(ContextBlock::id).collect(Collectors.toSet());
      if (expected.size() != candidates.size()) throw invalid();
      var tree = JSON.readTree(response);
      if (tree == null || !tree.isArray() || tree.size() != expected.size()) throw invalid();
      var scores = new HashMap<String, Integer>();
      for (var row : tree) {
        if (!row.isObject()
            || row.size() != 2
            || !row.has("id")
            || !row.has("score")
            || !row.get("id").isTextual()
            || !row.get("score").isIntegralNumber()
            || !row.get("score").canConvertToInt()) throw invalid();
        String id = row.get("id").textValue();
        int score = row.get("score").intValue();
        if (!expected.contains(id)
            || score < 0
            || score > 100
            || scores.putIfAbsent(id, score) != null) throw invalid();
      }
      return Map.copyOf(scores);
    } catch (java.io.IOException | IllegalArgumentException error) {
      throw invalid();
    }
  }

  private static ContextCompressionException invalid() {
    return new ContextCompressionException(ContextCompressionException.Reason.INVALID_RESPONSE);
  }
}
